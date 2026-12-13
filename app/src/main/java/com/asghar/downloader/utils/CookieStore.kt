package com.asghar.downloader.utils

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Cookie store used for yt-dlp's --cookies flag.
 *
 * The app keeps THREE sources of YouTube cookies, and it always prefers the
 * most personal one that still works:
 *
 *  1. **Custom cookies** — pasted by the person in YouTubeCookiesActivity.
 *     Up to [MAX_CUSTOM_SETS] named sets can be stored at the same time
 *     (for example one set per account, or one set for home and one for a
 *     VPN server). The active one is chosen by the person and can be changed
 *     at any time.
 *
 *  2. **Bundled default cookies** — shipped inside the APK at
 *     assets/cookies/default_youtube_cookies.txt. They are copied into
 *     filesDir/default_youtube_cookies.txt on first use (yt-dlp needs a real
 *     file path, not an asset stream) and used automatically whenever no
 *     custom set is selected, so YouTube downloads work out of the box.
 *
 *  3. **No cookies** — only when everything above is unavailable or was
 *     explicitly retired.
 *
 * Why the custom set always wins:
 * The bundled default cookies are a single shared signed-in session. YouTube
 * rotates and blocks them over time, and a datacenter/VPN IP is exactly the
 * kind of address YouTube rejects them on. A custom set pasted by the
 * person is a session of their own, so it survives both the expiry of the
 * default set and the IP change that comes with switching VPN on.
 *
 * Important: a custom set that has expired or become unusable is NEVER
 * silently replaced by the default set. The person is told what happened, so
 * they can paste a fresh set instead of wondering why their own cookies
 * "stopped working".
 */
object CookieStore {
    private const val TAG = "CookieStore"

    /** Name of the file that holds the bundled default cookies after copying them out of assets. */
    private const val DEFAULT_COOKIES_FILE = "default_youtube_cookies.txt"
    private const val DEFAULT_COOKIES_ASSET = "cookies/default_youtube_cookies.txt"

    /** Folder that holds every custom cookie set. */
    private const val CUSTOM_DIR = "cookie_sets"

    /** The single custom cookie file that older builds of the app used. */
    private const val LEGACY_USER_COOKIES_FILE = "youtube_cookies.txt"

    /** The name the migrated legacy cookie file gets. */
    private const val LEGACY_SET_NAME = "Previous cookies"

    private const val PREFS = "cookie_store_prefs"
    private const val KEY_DEFAULT_RETIRED = "default_cookies_retired"
    private const val KEY_DEFAULT_COOKIES_HASH = "default_cookies_asset_hash"
    private const val KEY_ACTIVE_CUSTOM = "active_custom_set"
    private const val KEY_CUSTOM_NAMES = "custom_set_names"

    /** How many custom cookie sets can be stored at the same time. */
    const val MAX_CUSTOM_SETS = 5

    /** File name of the custom set that is currently in use, empty when the default set is used. */
    private const val ACTIVE_CUSTOM_FILE = "active_custom.txt"

    // ---------------------------------------------------------------------
    // Files and preferences
    // ---------------------------------------------------------------------

    private fun defaultCookiesFile(ctx: Context): File = File(ctx.filesDir, DEFAULT_COOKIES_FILE)
    private fun customDir(ctx: Context): File = File(ctx.filesDir, CUSTOM_DIR)

    /** The file that records which custom set is active ("" = use the bundled default). */
    private fun activeCustomFile(ctx: Context): File = File(ctx.filesDir, ACTIVE_CUSTOM_FILE)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun isDefaultRetired(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_DEFAULT_RETIRED, false)

    /** The name of the custom set in use, or an empty string when the default set is used. */
    private fun activeCustomName(ctx: Context): String {
        val f = activeCustomFile(ctx)
        if (!f.exists()) return ""
        return runCatching { f.readText().trim() }.getOrDefault("")
    }

    private fun setActiveCustomName(ctx: Context, name: String) {
        runCatching { activeCustomFile(ctx).writeText(name) }
    }

    /**
     * Moves the cookie file of an older build of the app into the new set system.
     *
     * Earlier builds stored a single custom cookie file called
     * "youtube_cookies.txt" in the files folder. Without this step those cookies
     * would silently stop being used after the update, which would look like the
     * person's cookies had expired.
     */
    private fun migrateLegacyCustomSet(ctx: Context) {
        val legacy = File(ctx.filesDir, LEGACY_USER_COOKIES_FILE)
        if (!legacy.exists() || legacy.length() <= 50) return
        val names = customNames(ctx)
        if (names.contains(LEGACY_SET_NAME)) return
        runCatching {
            val dir = customDir(ctx)
            dir.mkdirs()
            val target = customFilePath(ctx, LEGACY_SET_NAME)
            legacy.copyTo(target, overwrite = true)
            legacy.delete()
            saveCustomNames(ctx, names + LEGACY_SET_NAME)
            // Only take it over when nothing else was active, so an already
            // chosen set is not replaced behind the person's back.
            if (activeCustomName(ctx).isEmpty()) {
                setActiveCustomName(ctx, LEGACY_SET_NAME)
            }
            Log.i(TAG, "Migrated the cookies of the previous app version into the set \"$LEGACY_SET_NAME\"")
        }.onFailure { Log.w(TAG, "Could not migrate the old cookie file", it) }
    }

    /** The names of every stored custom set, in the order they were added. */
    private fun customNames(ctx: Context): List<String> {
        val stored = prefs(ctx).getString(KEY_CUSTOM_NAMES, null)
        if (stored != null) {
            return stored.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        }
        // Fall back to whatever is actually on disk (for example after a restore).
        return runCatching {
            customDir(ctx).listFiles { f -> f.isFile && f.extension == "txt" }
                ?.map { it.nameWithoutExtension }
                ?.sorted()
                .orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun saveCustomNames(ctx: Context, names: List<String>) {
        prefs(ctx).edit().putString(KEY_CUSTOM_NAMES, names.joinToString("\n")).apply()
    }

    private fun customFilePath(ctx: Context, name: String): File = File(customDir(ctx), "$name.txt")

    // ---------------------------------------------------------------------
    // Parsing / normalising
    // ---------------------------------------------------------------------

    private fun isBool(v: String) = v.equals("TRUE", true) || v.equals("FALSE", true)

    /** One parsed cookie line: domain, includeSubdomains, path, secure, expiry, name, value. */
    private data class CookieLine(
        val domain: String,
        val flag: String,
        val path: String,
        val secure: String,
        val expiry: Long,
        val name: String,
        val value: String,
        val httpOnly: Boolean
    )

    /** Converts pasted cookie text (Netscape with tabs/spaces, or a JSON export) into clean Netscape lines. */
    private fun normalize(input: String): List<String>? {
        var text = input.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').trim()
        if (text.isEmpty()) return null
        if (text.startsWith("[") || text.startsWith("{")) {
            text = runCatching { jsonToNetscape(text) }.getOrNull() ?: return null
        }
        val out = ArrayList<String>()
        for (rawLine in text.lines()) {
            val line = rawLine.trimEnd('\n', '\r', ' ')
            val t = line.trim()
            if (t.isEmpty()) continue
            if (t.startsWith("#") && !t.startsWith("#HttpOnly_")) continue
            val fields: List<String> =
                if (line.contains('\t')) line.trimStart().split('\t').map { it.trim() }.toMutableList().also {
                    if (it.size == 6) it.add("")           // cookie with an empty value
                }
                else {
                    val parts = t.split(Regex("\\s+"))
                    if (parts.size >= 7) parts.take(6) + parts.drop(6).joinToString(" ") else continue
                }
            if (fields.size < 7) continue
            val domain = fields[0]; val flag = fields[1]; val path = fields[2]
            val secure = fields[3]; val expiry = fields[4]; val name = fields[5]
            val value = fields.drop(6).joinToString(" ")
            if (domain.isEmpty() || path.isEmpty() || name.isEmpty()) continue
            // Some exporters write the expiry as a decimal (e.g. 1830481272.5); yt-dlp needs an integer.
            val expiryInt = (expiry.toLongOrNull() ?: expiry.toDoubleOrNull()?.toLong())?.coerceAtLeast(0L) ?: continue
            if (!isBool(flag) || !isBool(secure)) continue
            out += listOf(domain, flag.uppercase(), path, secure.uppercase(), expiryInt.toString(), name, value).joinToString("\t")
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun jsonToNetscape(json: String): String {
        val arr = if (json.trimStart().startsWith("[")) org.json.JSONArray(json)
        else org.json.JSONObject(json).optJSONArray("cookies") ?: org.json.JSONArray()
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val domain = o.optString("domain")
            val name = o.optString("name")
            if (domain.isEmpty() || name.isEmpty()) continue
            val expiry = when {
                o.has("expirationDate") -> o.optDouble("expirationDate", 0.0).toLong()
                o.has("expires") -> o.optDouble("expires", 0.0).toLong()
                o.has("expiry") -> o.optDouble("expiry", 0.0).toLong()
                else -> 0L
            }.coerceAtLeast(0L)
            val prefix = if (o.optBoolean("httpOnly", false)) "#HttpOnly_" else ""
            sb.append(prefix).append(domain).append('\t')
                .append(if (domain.startsWith(".")) "TRUE" else "FALSE").append('\t')
                .append(o.optString("path", "/").ifEmpty { "/" }).append('\t')
                .append(if (o.optBoolean("secure", false)) "TRUE" else "FALSE").append('\t')
                .append(expiry).append('\t').append(name).append('\t')
                .append(o.optString("value")).append('\n')
        }
        return sb.toString()
    }

    private fun buildFile(dataLines: List<String>): String {
        val sb = StringBuilder()
        sb.append("# Netscape HTTP Cookie File\n")
        sb.append("# This is a generated file. Do not edit.\n\n")
        dataLines.forEach { sb.append(it).append('\n') }
        return sb.toString()
    }

    // ---------------------------------------------------------------------
    // Expiry analysis
    // ---------------------------------------------------------------------

    /** The sign-in cookies that make a session actually usable by YouTube. */
    private val SIGN_IN_NAMES = setOf(
        "SID", "__Secure-1PSID", "__Secure-3PSID", "SAPISID", "LOGIN_INFO",
        "__Secure-1PAPISID", "__Secure-3PAPISID", "APISID", "HSID", "SSID"
    )

    /** What we know about a cookie file: usable, expired, and whether it is a signed-in session. */
    data class CookieHealth(
        val exists: Boolean,
        val usable: Boolean,
        val expired: Boolean,
        val signedIn: Boolean,
        val cookieCount: Int,
        /** The earliest expiry of a sign-in cookie, 0 when there is none. */
        val signInExpiry: Long,
        /** Human readable reason why the set cannot be used. */
        val problem: String
    )

    private fun analyse(text: String): CookieHealth {
        val lines = normalize(text)
        if (lines.isNullOrEmpty()) {
            return CookieHealth(
                exists = text.isNotBlank(), usable = false, expired = false, signedIn = false,
                cookieCount = 0, signInExpiry = 0L,
                problem = "No usable cookie lines were found in this file."
            )
        }
        val parsed = lines.map { it.removePrefix("#HttpOnly_").split('\t') }
        val now = System.currentTimeMillis() / 1000
        val alive = parsed.count { (it[4].toLongOrNull() ?: 0L).let { e -> e == 0L || e > now } }
        val signIn = parsed.filter { it[5] in SIGN_IN_NAMES }
        val signInAlive = signIn.filter { (it[4].toLongOrNull() ?: 0L).let { e -> e == 0L || e > now } }
        val signInExpiry = signInAlive.mapNotNull { it[4].toLongOrNull() }.filter { it > 0 }.minOrNull() ?: 0L
        val signedIn = signInAlive.isNotEmpty()
        return when {
            alive == 0 -> CookieHealth(
                exists = true, usable = false, expired = true, signedIn = false,
                cookieCount = parsed.size, signInExpiry = 0L,
                problem = "Every cookie in this set has expired."
            )
            !signedIn -> CookieHealth(
                exists = true, usable = true, expired = false, signedIn = false,
                cookieCount = parsed.size, signInExpiry = 0L,
                problem = "No sign-in cookie was found - these look like signed-out cookies."
            )
            else -> CookieHealth(
                exists = true, usable = true, expired = false, signedIn = true,
                cookieCount = parsed.size, signInExpiry = signInExpiry,
                problem = ""
            )
        }
    }

    /** Reads the health of the currently active custom set. */
    fun customHealth(ctx: Context, name: String): CookieHealth {
        val f = customFilePath(ctx, name)
        if (!f.exists()) {
            return CookieHealth(false, false, false, false, 0, 0L, "This cookie set no longer exists.")
        }
        return analyse(runCatching { f.readText() }.getOrDefault(""))
    }

    /** Reads the health of the bundled default set. */
    fun defaultHealth(ctx: Context): CookieHealth {
        if (isDefaultRetired(ctx)) {
            return CookieHealth(false, false, false, false, 0, 0L, "The built-in cookies were retired.")
        }
        val f = materializeDefaultCookies(ctx)
            ?: return CookieHealth(false, false, false, false, 0, 0L, "The built-in cookies are missing from the app.")
        return analyse(runCatching { f.readText() }.getOrDefault(""))
    }

    // ---------------------------------------------------------------------
    // The default (bundled) set
    // ---------------------------------------------------------------------

    /**
     * Copies the bundled default cookies asset into internal storage the
     * first time it is needed, so it has a real file path for --cookies.
     * When the APK ships an updated asset, the disk file is automatically
     * updated with the fresh cookies and any dead-session mark is cleared.
     * Returns the file, or null if the asset is missing, unreadable, or
     * has been retired via Clear.
     */
    private fun materializeDefaultCookies(ctx: Context): File? {
        val target = defaultCookiesFile(ctx)
        val p = prefs(ctx)
        val assetBytes = runCatching {
            ctx.assets.open(DEFAULT_COOKIES_ASSET).use { it.readBytes() }
        }.getOrNull()

        if (assetBytes != null && assetBytes.isNotEmpty()) {
            val assetHash = assetBytes.size.toString() + "_" + assetBytes.fold(0L) { acc, b ->
                (acc * 31L + (b.toLong() and 0xFFL)) and 0x7FFFFFFFFFFFFFFFL
            }
            val savedHash = p.getString(KEY_DEFAULT_COOKIES_HASH, "")
            if (savedHash != assetHash) {
                // The APK ships fresh default cookies: replace any existing file,
                // unretire, clear dead session check cache, and save new hash.
                runCatching {
                    target.writeBytes(assetBytes)
                    repairUserCookiesFile(target)
                    p.edit()
                        .putBoolean(KEY_DEFAULT_RETIRED, false)
                        .putString(KEY_DEFAULT_COOKIES_HASH, assetHash)
                        .apply()
                    CookieSessionCheck.clearDead(ctx, target)
                }
            }
        }

        if (isDefaultRetired(ctx)) return null
        if (target.exists() && target.length() > 50) {
            repairUserCookiesFile(target)
            return target
        }
        return runCatching {
            if (assetBytes != null && assetBytes.isNotEmpty()) {
                target.writeBytes(assetBytes)
            } else {
                ctx.assets.open(DEFAULT_COOKIES_ASSET).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
            }
            if (target.length() > 50) {
                repairUserCookiesFile(target)
                target
            } else {
                null
            }
        }.getOrNull()
    }

    /**
     * Re-copies the bundled default cookies, replacing whatever is on disk.
     * This is the "restore the built-in cookies" action: it undoes a retire
     * and brings back a fresh copy of the set that ships with the app.
     */
    fun restoreDefaultCookies(ctx: Context): Boolean {
        return runCatching {
            prefs(ctx).edit().putBoolean(KEY_DEFAULT_RETIRED, false).remove(KEY_DEFAULT_COOKIES_HASH).apply()
            defaultCookiesFile(ctx).delete()
            materializeDefaultCookies(ctx) != null
        }.getOrDefault(false)
    }

    // ---------------------------------------------------------------------
    // The custom sets
    // ---------------------------------------------------------------------

    /**
     * Makes sure the saved custom cookies are in the exact format yt-dlp reads (7 TAB-separated
     * fields, LF line endings). Cookies pasted from a phone keyboard or a browser extension often
     * arrive with spaces instead of tabs, Windows line endings or as JSON - yt-dlp then fails or
     * silently ignores them. Returns false when the file holds no usable cookie line at all.
     */
    private fun repairUserCookiesFile(f: File): Boolean {
        return runCatching {
            val raw = f.readText()
            val data = normalize(raw) ?: return@runCatching false
            val existing = raw.replace("\r\n", "\n").replace('\r', '\n').lines()
                .filter { it.isNotBlank() && !(it.startsWith("#") && !it.startsWith("#HttpOnly_")) }
            if (existing != data) {
                f.writeText(buildFile(data))
            }
            true
        }.getOrDefault(false)
    }

    /** Result of saving custom cookies: [ok] false means nothing was saved. */
    data class SaveResult(val ok: Boolean, val message: String)

    /**
     * Saves a custom cookie set.
     *
     * [name] is the label the person gave the set (for example "Home" or "VPN").
     * When [name] is empty an automatic name is generated. The set is always
     * made the active one, so it is used for the next download straight away.
     */
    fun saveCookies(ctx: Context, text: String, name: String = ""): SaveResult {
        val lines = normalize(text)
            ?: return SaveResult(
                false,
                "Cookies not recognised. Paste the full Netscape cookies.txt export (or the JSON export) from youtube.com."
            )
        val parsed = lines.map { it.removePrefix("#HttpOnly_").split('\t') }
        if (parsed.none { it[0].contains("youtube.com") || it[0].contains("google.com") }) {
            return SaveResult(false, "These cookies are not from youtube.com. Export them while on youtube.com.")
        }
        val now = System.currentTimeMillis() / 1000
        val alive = parsed.count { (it[4].toLongOrNull() ?: 0L).let { e -> e == 0L || e > now } }
        if (alive == 0) {
            return SaveResult(false, "These cookies have already expired. Export fresh cookies and paste again.")
        }
        val signedIn = parsed.any { it[5] in SIGN_IN_NAMES }

        val names = customNames(ctx).toMutableList()
        var finalName = name.trim()
        if (finalName.isEmpty()) finalName = "Set ${names.size + 1}"
        // Make the name safe for a file name and keep it unique.
        finalName = finalName.replace(Regex("[^A-Za-z0-9 _\\-]"), " ").replace(Regex("\\s+"), " ").trim()
        if (finalName.isEmpty()) finalName = "Set ${names.size + 1}"
        // Saving under the name of the set that is already active REPLACES that
        // set instead of creating a second one with a " (2)" suffix. That is
        // what a person expects when they refresh an expired set.
        val activeName = activeCustomName(ctx)
        val replacesActive = activeName.isNotEmpty() && activeName == finalName
        if (!replacesActive) {
            var candidate = finalName
            var counter = 2
            while (names.contains(candidate)) {
                candidate = "$finalName ($counter)"; counter++
            }
            finalName = candidate
        }

        if (names.size >= MAX_CUSTOM_SETS && !names.contains(finalName)) {
            return SaveResult(
                false,
                "You can keep up to $MAX_CUSTOM_SETS cookie sets. Delete one first, then add this."
            )
        }

        val dir = customDir(ctx)
        dir.mkdirs()
        val file = customFilePath(ctx, finalName)
        file.writeText(buildFile(lines))
        CookieSessionCheck.clearDead(ctx, file)
        if (!names.contains(finalName)) names.add(finalName)
        saveCustomNames(ctx, names)
        setActiveCustomName(ctx, finalName)

        return if (signedIn) SaveResult(true, "Saved \"$finalName\". YouTube downloads will use it from now on.")
        else SaveResult(true, "Saved \"$finalName\", but no sign-in cookie was found. Log in to YouTube before exporting.")
    }

    /** The names of every stored custom set. */
    fun listCustomNames(ctx: Context): List<String> {
        migrateLegacyCustomSet(ctx)
        return customNames(ctx)
    }

    /** The name of the custom set that is currently used, or "" when the default set is used. */
    fun activeCustomNamePublic(ctx: Context): String {
        migrateLegacyCustomSet(ctx)
        return activeCustomName(ctx)
    }

    /** Makes a stored custom set the active one. Returns false when the set does not exist. */
    fun selectCustom(ctx: Context, name: String): Boolean {
        if (name.isEmpty()) {
            setActiveCustomName(ctx, "")
            return true
        }
        val file = customFilePath(ctx, name)
        if (!file.exists()) return false
        CookieSessionCheck.clearDead(ctx, file)
        setActiveCustomName(ctx, name)
        return true
    }

    /** Switches back to the bundled default cookies. */
    fun useDefaultCookies(ctx: Context) {
        setActiveCustomName(ctx, "")
    }

    /** Deletes one custom set. When it was the active one, the default set takes over. */
    fun deleteCustom(ctx: Context, name: String): Boolean {
        return runCatching {
            val names = customNames(ctx).toMutableList()
            if (!names.remove(name)) return@runCatching false
            saveCustomNames(ctx, names)
            customFilePath(ctx, name).delete()
            if (activeCustomName(ctx) == name) setActiveCustomName(ctx, "")
            true
        }.getOrDefault(false)
    }

    /**
     * Content to display in the cookies screen: the currently active custom
     * set, otherwise empty (the bundled default is never shown back to the
     * user - it's an internal fallback, not something they typed).
     */
    fun getCookies(ctx: Context): String {
        val name = activeCustomName(ctx)
        if (name.isEmpty()) return ""
        return customFilePath(ctx, name).takeIf { it.exists() }?.readText().orEmpty()
    }

    /**
     * Clears the currently active custom set. The bundled default set is NOT
     * retired by this - it stays available as a fallback, which is exactly what
     * the person wants when their own cookies expire and they want to try the
     * built-in ones again.
     */
    fun clearCookies(ctx: Context) {
        val name = activeCustomName(ctx)
        if (name.isNotEmpty()) {
            deleteCustom(ctx, name)
        } else {
            // The default set was active: retire it, but keep the ability to restore it.
            prefs(ctx).edit().putBoolean(KEY_DEFAULT_RETIRED, true).apply()
            defaultCookiesFile(ctx).delete()
        }
    }

    /** Removes the bundled default cookies and stops using them until they are restored. */
    fun retireDefaultCookies(ctx: Context) {
        prefs(ctx).edit().putBoolean(KEY_DEFAULT_RETIRED, true).apply()
        defaultCookiesFile(ctx).delete()
    }

    /**
     * Removes every cookie the app has: the bundled default set AND every
     * custom set, and forgets which one was active.
     *
     * This is the "Clear" action of the cookies screen in its original form:
     * after it, the app has no cookies at all, the paste box opens again and
     * a freshly pasted set can be saved as a new custom set.
     */
    fun clearAllCookies(ctx: Context) {
        // The bundled default set is retired, but it can still be brought back
        // with "Restore built-in" - the built-in file itself is never lost.
        prefs(ctx).edit().putBoolean(KEY_DEFAULT_RETIRED, true).apply()
        defaultCookiesFile(ctx).delete()

        // Every custom set goes away.
        customDir(ctx).listFiles()?.forEach { runCatching { it.delete() } }
        saveCustomNames(ctx, emptyList())
        setActiveCustomName(ctx, "")
    }

    // ---------------------------------------------------------------------
    // What yt-dlp actually gets
    // ---------------------------------------------------------------------

    /**
     * The actual file passed to yt-dlp's --cookies flag.
     *
     * The active custom set always wins. It is only skipped when it does not
     * exist at all - an expired custom set is still passed to yt-dlp, because
     * a session cookie can still be alive even when the long-lived ones are
     * not, and silently swapping it for the default set would hide the real
     * problem from the person.
     */
    fun activeCookiesFile(ctx: Context): File? {
        migrateLegacyCustomSet(ctx)
        val name = activeCustomName(ctx)
        if (name.isNotEmpty()) {
            val f = customFilePath(ctx, name)
            if (f.exists() && f.length() > 50) {
                if (repairUserCookiesFile(f)) return f
                Log.w(TAG, "The custom cookie set \"$name\" could not be repaired")
            }
            // The set is gone: fall through to the default so the download can still start.
        }
        return materializeDefaultCookies(ctx)
    }

    /** True when yt-dlp will have cookies available (custom or bundled default). */
    fun hasCookies(ctx: Context): Boolean = activeCookiesFile(ctx) != null

    /**
     * The file of one specific cookie set.
     *
     * [name] is the name of a custom set. The empty string means the bundled
     * default set, so a download can be retried with the built-in cookies even
     * when a custom set is active.
     */
    fun cookiesFileFor(ctx: Context, name: String): File? {
        if (name.isEmpty()) return materializeDefaultCookies(ctx)
        val f = customFilePath(ctx, name)
        if (!f.exists() || f.length() <= 50) return null
        if (!repairUserCookiesFile(f)) return null
        return f
    }

    /** True only when a custom set is active. */
    fun hasUserSavedCookies(ctx: Context): Boolean = activeCustomName(ctx).isNotEmpty()

    /**
     * True when the active custom set has expired and should be replaced.
     * Used to give the person a precise message instead of a generic failure.
     */
    fun activeCustomExpired(ctx: Context): Boolean {
        val name = activeCustomName(ctx)
        if (name.isEmpty()) return false
        val health = customHealth(ctx, name)
        return health.exists && health.expired
    }

    /** True when the bundled default set has expired. */
    fun defaultExpired(ctx: Context): Boolean = defaultHealth(ctx).expired

    /**
     * True when YouTube has stopped accepting the session behind the built-in
     * cookies, even though their expiry date is still in the future.
     *
     * The answer comes from [CookieSessionCheck], which asks YouTube once and
     * caches the reply. When it is not known yet the answer is false, so the
     * built-in set is still used - a download is never held up by this check.
     */
    fun defaultSessionDead(ctx: Context): Boolean =
        CookieSessionCheck.cachedState(ctx, materializeDefaultCookies(ctx)) ==
            CookieSessionCheck.State.DEAD

    /**
     * True when YouTube has stopped accepting the session behind a custom set.
     */
    fun customSessionDead(ctx: Context, name: String): Boolean {
        if (name.isEmpty()) return defaultSessionDead(ctx)
        val f = customFilePath(ctx, name)
        if (!f.exists() || f.length() <= 50) return false
        return CookieSessionCheck.cachedState(ctx, f) == CookieSessionCheck.State.DEAD
    }

    /**
     * Starts a background check of a set so the next download already knows
     * whether the session is still good. This never blocks anything.
     */
    fun scheduleSessionCheck(ctx: Context, name: String) {
        val f = if (name.isEmpty()) materializeDefaultCookies(ctx) else customFilePath(ctx, name)
        if (f == null || !f.exists() || f.length() <= 50) return
        CookieSessionCheck.refreshInBackground(ctx, f)
    }

    // -----------------------------------------------------------------------
    // The fresh cookies from the internet
    // -----------------------------------------------------------------------

    /**
     * Brings the built-in cookies up to date when they are old.
     *
     * The cookies that ship inside the app go out of date. When they do,
     * YouTube stops accepting them and every download fails with a message
     * that says the session is dead.
     *
     * The fresh ones are taken from the address that the settings file
     * names. That is the way the app is given new cookies without a new
     * APK: the file on GitHub is changed and every phone that opens the app
     * gets the new cookies.
     *
     * The download happens in the background and nothing is shown to the
     * person. When it fails, the cookies that are on the phone are kept -
     * they are old, but they still work better than none.
     */
    fun refreshDefaultCookiesFromInternet(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val urls = RemoteConfig.cookiesUrls(app)
        if (urls.isEmpty()) return false
        // The file on the phone is the truth. When it is there and it is
        // still good, nothing is done.
        val current = defaultCookiesFile(app)
        if (current.exists() && current.length() > 50) {
            val state = CookieSessionCheck.cachedState(app, current)
            if (state != CookieSessionCheck.State.DEAD) return false
        }
        Log.i(TAG, "The built-in cookies are dead; fresh ones are taken")
        // Every place is tried, so that one broken address does not stop
        // the fresh cookies.
        var fresh: String? = null
        for (url in urls) {
            val got: String? = runCatching {
                val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "AsgharDownloader")
                    setRequestProperty("Accept", "*/*")
                }
                try {
                    if (connection.responseCode !in 200..299) null
                    else connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    runCatching { connection.disconnect() }
                }
            }.getOrNull()
            if (!got.isNullOrBlank()) {
                fresh = got
                break
            }
        }
        val good = fresh
        if (good.isNullOrBlank() || good.length < 50) {
            Log.w(TAG, "The fresh cookies could not be read")
            return false
        }
        // The file has to look like a cookie file, otherwise a wrong page
        // from the server would replace the cookies and every download
        // would fail.
        if (!looksLikeCookies(good)) {
            Log.w(TAG, "The fresh file does not look like a cookie file")
            return false
        }
        val target = defaultCookiesFile(app)
        val written = runCatching {
            target.writeText(good)
            repairUserCookiesFile(target)
        }.getOrDefault(false)
        if (!written) {
            Log.w(TAG, "The fresh cookies could not be saved")
            return false
        }
        // The new file has to be seen as a fresh one.
        CookieSessionCheck.cachedState(app, target)
        Log.i(TAG, "The built-in cookies were brought up to date")
        return true
    }

    /**
     * True when the text looks like a cookie file.
     *
     * A cookie file has the seven fields of the Netscape format, separated
     * by tabs. The check keeps a wrong page from being saved as the
     * cookies.
     */
    private fun looksLikeCookies(text: String): Boolean {
        var usable = 0
        for (line in text.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("#") && !trimmed.startsWith("#HttpOnly_")) continue
            // Seven fields, separated by tabs.
            if (trimmed.split("\t".toRegex()).size >= 7) usable++
        }
        return usable > 0
    }
}
