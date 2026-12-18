package com.asghar.downloader.utils

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Persistent cookie storage. An optional bundled default can replace an obsolete private
 * copy; custom sets keep their existing named locations and selection. Cookie values are
 * never written to SharedPreferences or exposed by the UI.
 */
object CookieStore {
    private const val TAG = "CookieStore"
    private const val DEFAULT_COOKIES_FILE = "default_youtube_cookies.txt"
    private const val DEFAULT_COOKIES_ASSET = "cookies/default_youtube_cookies.bin"
    private const val CUSTOM_DIR = "cookie_sets"
    private const val LEGACY_USER_COOKIES_FILE = "youtube_cookies.txt"
    private const val LEGACY_SET_NAME = "Previous cookies"
    private const val ACTIVE_CUSTOM_FILE = "active_custom.txt"
    private const val PREFS = "cookie_store_prefs"
    private const val KEY_DEFAULT_RETIRED = "default_cookies_retired"
    private const val KEY_DEFAULT_GENERATION = "default_cookie_generation"
    private const val KEY_DEFAULT_RETIRED_GENERATION = "default_cookies_retired_generation"
    private const val DEFAULT_GENERATION = 4
    private const val KEY_ACTIVE_CUSTOM = "active_custom_set"
    private const val KEY_CUSTOM_NAMES = "custom_set_names"
    private const val KEY_LAST_SOURCE = "last_source"
    private const val KEY_LAST_RESULT = "last_result"
    private const val KEY_LAST_TIME = "last_checked_at"
    private const val KEY_REFRESH = "refresh_required"

    const val MAX_CUSTOM_SETS = 5
    val FILE_LOCK = Any()

    data class CookieHealth(
        val exists: Boolean,
        val usable: Boolean,
        val expired: Boolean,
        val signedIn: Boolean,
        val cookieCount: Int,
        val signInExpiry: Long,
        val problem: String,
        val state: CookieState = if (usable) CookieState.OK else if (expired) CookieState.ALL_EXPIRED else CookieState.FILE_MISSING,
        val newestExpiry: Long = 0L,
        val json: Boolean = false,
        val savedAt: Long = 0L,
        val fingerprint: String = ""
    ) {
        fun validation(): CookieValidation = CookieValidation(
            state, cookieCount = cookieCount, earliestLoginExpiry = signInExpiry,
            newestExpiry = newestExpiry, signedIn = signedIn, json = json
        )
    }

    data class SaveResult(val ok: Boolean, val message: String, val health: CookieHealth? = null, val sameAsActive: Boolean = false)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun defaultCookiesFile(ctx: Context): File = File(ctx.filesDir, DEFAULT_COOKIES_FILE)
    private fun customDir(ctx: Context): File = File(ctx.filesDir, CUSTOM_DIR)
    private fun safeName(name: String): Boolean = name.isNotBlank() && name != "." && name != ".." &&
        name.none { it == '/' || it == '\\' || it == '\u0000' }
    private fun customFilePath(ctx: Context, name: String): File =
        File(customDir(ctx), if (safeName(name)) "$name.txt" else ".invalid-cookie-name")
    private fun activeCustomFile(ctx: Context): File = File(ctx.filesDir, ACTIVE_CUSTOM_FILE)

    /** An explicit removal applies to that bundled generation, not a later replacement. */
    fun isDefaultRetired(ctx: Context): Boolean = synchronized(FILE_LOCK) {
        val prefs = prefs(ctx)
        if (prefs.getBoolean(KEY_DEFAULT_RETIRED, false) &&
            prefs.getInt(KEY_DEFAULT_RETIRED_GENERATION, 0) < DEFAULT_GENERATION) {
            prefs.edit().putBoolean(KEY_DEFAULT_RETIRED, false).remove(KEY_DEFAULT_RETIRED_GENERATION).commit()
            false
        } else prefs.getBoolean(KEY_DEFAULT_RETIRED, false)
    }

    private fun activeCustomName(ctx: Context): String = synchronized(FILE_LOCK) {
        val file = activeCustomFile(ctx)
        val name = if (file.exists()) runCatching { file.readText().trim() }.getOrDefault("")
            else prefs(ctx).getString(KEY_ACTIVE_CUSTOM, "").orEmpty()
        if (safeName(name)) name else ""
    }

    private fun setActiveCustomName(ctx: Context, name: String) = synchronized(FILE_LOCK) {
        val file = activeCustomFile(ctx)
        if (file.parentFile?.exists() != true) file.parentFile?.mkdirs()
        if (!atomicReplace(file, name.toByteArray(Charsets.UTF_8))) {
            Log.w(TAG, "Could not save the active cookie selection")
        }
        prefs(ctx).edit().putString(KEY_ACTIVE_CUSTOM, name).commit()
    }

    private fun customNames(ctx: Context): List<String> {
        val stored = prefs(ctx).getString(KEY_CUSTOM_NAMES, null)
        if (stored != null) return stored.split('\n').map { it.trim() }.filter { safeName(it) }
        return runCatching {
            customDir(ctx).listFiles { file -> file.isFile && file.extension == "txt" }
                ?.map { it.nameWithoutExtension }?.filter { safeName(it) }?.sorted().orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun saveCustomNames(ctx: Context, names: List<String>) {
        prefs(ctx).edit().putString(KEY_CUSTOM_NAMES, names.joinToString("\n")).commit()
    }

    /** Migrate the legacy custom file without deleting it or overwriting a named set. */
    private fun migrateLegacyCustomSet(ctx: Context) = synchronized(FILE_LOCK) {
        val legacy = File(ctx.filesDir, LEGACY_USER_COOKIES_FILE)
        if (!legacy.isFile || legacy.length() == 0L) return@synchronized
        val names = customNames(ctx)
        if (names.contains(LEGACY_SET_NAME)) return@synchronized
        val target = customFilePath(ctx, LEGACY_SET_NAME)
        if (target.exists()) return@synchronized
        runCatching {
            val bytes = legacy.readBytes()
            if (!atomicCreate(target, bytes)) return@runCatching
            saveCustomNames(ctx, names + LEGACY_SET_NAME)
            if (activeCustomName(ctx).isEmpty()) setActiveCustomName(ctx, LEGACY_SET_NAME)
            legacy.delete()
        }.onFailure { Log.w(TAG, "Could not migrate the legacy cookie file") }
    }

    fun listCustomNames(ctx: Context): List<String> = synchronized(FILE_LOCK) {
        migrateLegacyCustomSet(ctx)
        customNames(ctx)
    }

    fun activeCustomNamePublic(ctx: Context): String = synchronized(FILE_LOCK) {
        migrateLegacyCustomSet(ctx)
        activeCustomName(ctx)
    }

    private fun health(validation: CookieValidation, source: YoutubeCookieSource, exists: Boolean,
        savedAt: Long = 0L): CookieHealth = CookieHealth(
        exists = exists,
        usable = validation.usable,
        expired = validation.state == CookieState.ALL_EXPIRED,
        signedIn = validation.signedIn,
        cookieCount = validation.cookieCount,
        signInExpiry = validation.earliestLoginExpiry,
        problem = if (validation.state == CookieState.OK && !validation.signedIn)
            "No complete sign-in cookie pair was found - these look like signed-out cookies."
        else YoutubeCookieFormat.issue(validation, source),
        state = validation.state,
        newestExpiry = validation.newestExpiry,
        json = validation.json,
        savedAt = savedAt,
        fingerprint = if (validation.usable) YoutubeCookieFormat.fingerprint(validation.normalized) else ""
    )

    fun customHealth(ctx: Context, name: String): CookieHealth = synchronized(FILE_LOCK) {
        if (name.isEmpty()) return@synchronized health(CookieValidation(CookieState.FILE_MISSING), YoutubeCookieSource.CUSTOM, false)
        val file = customFilePath(ctx, name)
        if (!file.isFile) return@synchronized health(CookieValidation(CookieState.FILE_MISSING), YoutubeCookieSource.CUSTOM, false)
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        if (text == null) return@synchronized health(CookieValidation(CookieState.FILE_MISSING), YoutubeCookieSource.CUSTOM, true)
        val key = metadataKey(YoutubeCookieSource.CUSTOM, name)
        val savedAt = prefs(ctx).getLong("$key.imported_at", 0L).takeIf { it > 0L } ?: file.lastModified()
        health(YoutubeCookieFormat.validate(text), YoutubeCookieSource.CUSTOM, true, savedAt)
    }

    fun defaultHealth(ctx: Context): CookieHealth = synchronized(FILE_LOCK) {
        if (isDefaultRetired(ctx)) {
            migrateLegacyDefault(ctx)
            return@synchronized CookieHealth(false, false, false, false, 0, 0L,
                "The built-in cookies are disabled.", CookieState.FILE_MISSING)
        }
        val file = materializeDefaultCookies(ctx)
            ?: return@synchronized health(CookieValidation(CookieState.FILE_MISSING), YoutubeCookieSource.DEFAULT, false)
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        if (text == null) return@synchronized health(CookieValidation(CookieState.FILE_MISSING), YoutubeCookieSource.DEFAULT, true)
        health(YoutubeCookieFormat.validate(text), YoutubeCookieSource.DEFAULT, true)
    }

    /** The public build bundles this default; never log its contents or expose them in the UI. */
    private fun bundledDefault(ctx: Context): ByteArray? {
        val raw = runCatching { ctx.assets.open(DEFAULT_COOKIES_ASSET).use { it.readBytes() } }.getOrNull() ?: return null
        val decrypted = BundledCookieCipher.decrypt(raw) ?: return null
        val validation = YoutubeCookieFormat.validate(decrypted.toString(Charsets.UTF_8))
        return if (validation.usable) validation.normalized.toByteArray(Charsets.UTF_8) else null
    }

    /** A failure of the old default must not poison its replacement. */
    private fun clearDefaultResult(ctx: Context) {
        val prefs = prefs(ctx)
        val key = metadataKey(YoutubeCookieSource.DEFAULT, "")
        val edit = prefs.edit().remove("$key.refresh").remove("$key.result").remove("$key.state")
            .remove("$key.time").remove("$key.imported_at")
        if (prefs.getString(KEY_LAST_SOURCE, null) == YoutubeCookieSource.DEFAULT.label) {
            edit.remove(KEY_LAST_SOURCE).remove(KEY_LAST_RESULT).remove(KEY_LAST_TIME).remove(KEY_REFRESH)
        }
        edit.commit()
        CookieSessionCheck.clearDead(ctx, defaultCookiesFile(ctx))
    }

    /** Drop only the obsolete, unversioned built-in copy. Preserve retirement and named sets. */
    private fun migrateLegacyDefault(ctx: Context): Boolean {
        val prefs = prefs(ctx)
        if (prefs.getInt(KEY_DEFAULT_GENERATION, 0) >= DEFAULT_GENERATION) return true
        val target = defaultCookiesFile(ctx)
        if (target.exists() && !target.delete()) return false
        clearDefaultResult(ctx)
        return prefs.edit().putInt(KEY_DEFAULT_GENERATION, DEFAULT_GENERATION).commit()
    }

    /** Replace old private copies when a new bundled default is supplied; never revive legacy defaults. */
    private fun materializeDefaultCookies(ctx: Context): File? = synchronized(FILE_LOCK) {
        val target = defaultCookiesFile(ctx)
        val bundled = bundledDefault(ctx)
        if (bundled != null) {
            val current = runCatching { if (target.isFile) target.readBytes() else null }.getOrNull()
            if (current == null || !current.contentEquals(bundled)) {
                if (!atomicReplace(target, bundled)) return@synchronized null
                clearDefaultResult(ctx)
            } else if (prefs(ctx).getInt(KEY_DEFAULT_GENERATION, 0) < DEFAULT_GENERATION) {
                clearDefaultResult(ctx)
            }
            prefs(ctx).edit().putInt(KEY_DEFAULT_GENERATION, DEFAULT_GENERATION).commit()
            return@synchronized target
        }
        if (!migrateLegacyDefault(ctx)) return@synchronized null
        target.takeIf { it.isFile }
    }

    fun restoreDefaultCookies(ctx: Context): Boolean = synchronized(FILE_LOCK) {
        prefs(ctx).edit().putBoolean(KEY_DEFAULT_RETIRED, false).remove(KEY_DEFAULT_RETIRED_GENERATION).commit()
        materializeDefaultCookies(ctx) != null
    }

    fun saveCookies(ctx: Context, text: String, name: String = ""): SaveResult = synchronized(FILE_LOCK) {
        if (text.length > 2 * 1024 * 1024) return@synchronized SaveResult(false, "Invalid cookie format. The cookie file is too large.")
        val validation = YoutubeCookieFormat.validate(text)
        if (!validation.usable) return@synchronized SaveResult(false, YoutubeCookieFormat.issue(validation), health(validation, YoutubeCookieSource.CUSTOM, true))
        val names = customNames(ctx).toMutableList()
        val active = activeCustomName(ctx)
        val fingerprint = YoutubeCookieFormat.fingerprint(validation.normalized)
        val sameAsActive = active.isNotEmpty() && fingerprint.isNotEmpty() &&
            customHealth(ctx, active).fingerprint == fingerprint
        var finalName = name.trim().ifEmpty { active.ifEmpty { "Set ${names.size + 1}" } }
        finalName = finalName.replace(Regex("[^A-Za-z0-9 _()-]"), " ").replace(Regex("\\s+"), " ").trim()
        if (finalName.isEmpty()) finalName = active.ifEmpty { "Set ${names.size + 1}" }
        if (active != finalName) {
            var candidate = finalName
            var counter = 2
            while (names.contains(candidate)) {
                candidate = "$finalName ($counter)"
                counter++
            }
            finalName = candidate
        }
        if (names.size >= MAX_CUSTOM_SETS && !names.contains(finalName)) {
            return@synchronized SaveResult(false, "You can keep up to $MAX_CUSTOM_SETS cookie sets. Delete one first, then add this.")
        }
        val file = customFilePath(ctx, finalName)
        if (!atomicReplace(file, validation.normalized.toByteArray(Charsets.UTF_8))) {
            return@synchronized SaveResult(false, "The cookie file could not be saved. Try importing it again.")
        }
        if (!names.contains(finalName)) names += finalName
        saveCustomNames(ctx, names)
        setActiveCustomName(ctx, finalName)
        CookieSessionCheck.clearDead(ctx, file)
        recordResult(ctx, YoutubeCookieSource.CUSTOM, finalName, "IMPORTED", validation, false)
        val expiry = if (validation.earliestLoginExpiry > 0L) YoutubeCookieFormat.formatExpiry(validation.earliestLoginExpiry) else "not available"
        val duplicate = if (sameAsActive) " This export matches your active set \"$active\"; the same browser session can have the same expiry." else ""
        SaveResult(true, "Saved \"$finalName\". ${validation.cookieCount} YouTube/Google cookies; earliest login expiry: $expiry.$duplicate",
            customHealth(ctx, finalName), sameAsActive)
    }

    fun selectCustom(ctx: Context, name: String): Boolean = synchronized(FILE_LOCK) {
        if (name.isEmpty()) {
            setActiveCustomName(ctx, "")
            return@synchronized true
        }
        if (!safeName(name) || !customFilePath(ctx, name).isFile) return@synchronized false
        setActiveCustomName(ctx, name)
        true
    }

    fun useDefaultCookies(ctx: Context) = setActiveCustomName(ctx, "")

    fun deleteCustom(ctx: Context, name: String): Boolean = synchronized(FILE_LOCK) {
        if (!safeName(name)) return@synchronized false
        val names = customNames(ctx).toMutableList()
        if (!names.remove(name)) return@synchronized false
        saveCustomNames(ctx, names)
        runCatching { customFilePath(ctx, name).delete() }
        if (activeCustomName(ctx) == name) setActiveCustomName(ctx, "")
        true
    }

    fun clearCookies(ctx: Context) {
        val name = activeCustomName(ctx)
        if (name.isNotEmpty()) deleteCustom(ctx, name) else retireDefaultCookies(ctx)
    }

    /** Removal is logical for this generation; a later replacement can be offered again. */
    fun retireDefaultCookies(ctx: Context) {
        prefs(ctx).edit().putBoolean(KEY_DEFAULT_RETIRED, true)
            .putInt(KEY_DEFAULT_RETIRED_GENERATION, DEFAULT_GENERATION).commit()
    }

    fun clearAllCookies(ctx: Context) = synchronized(FILE_LOCK) {
        retireDefaultCookies(ctx)
        customNames(ctx).forEach { name -> runCatching { customFilePath(ctx, name).delete() } }
        saveCustomNames(ctx, emptyList())
        setActiveCustomName(ctx, "")
    }

    fun sourceFile(ctx: Context, source: YoutubeCookieSource, name: String): File? = synchronized(FILE_LOCK) {
        when (source) {
            YoutubeCookieSource.CUSTOM -> customFilePath(ctx, name).takeIf { it.isFile }
            YoutubeCookieSource.DEFAULT -> if (isDefaultRetired(ctx)) null else materializeDefaultCookies(ctx)
            YoutubeCookieSource.NONE -> null
        }
    }

    fun cookiesFileFor(ctx: Context, name: String): File? = if (name.isEmpty()) {
        sourceFile(ctx, YoutubeCookieSource.DEFAULT, "")?.takeIf { defaultHealth(ctx).usable }
    } else {
        sourceFile(ctx, YoutubeCookieSource.CUSTOM, name)?.takeIf { customHealth(ctx, name).usable }
    }

    fun activeCookiesFile(ctx: Context): File? {
        val name = activeCustomNamePublic(ctx)
        if (name.isNotEmpty()) cookiesFileFor(ctx, name)?.let { return it }
        return cookiesFileFor(ctx, "")
    }

    fun hasCookies(ctx: Context): Boolean = activeCookiesFile(ctx) != null
    fun hasUserSavedCookies(ctx: Context): Boolean = activeCustomNamePublic(ctx).isNotEmpty()
    fun activeCustomExpired(ctx: Context): Boolean = activeCustomNamePublic(ctx).takeIf { it.isNotEmpty() }
        ?.let { customHealth(ctx, it).expired } ?: false
    fun defaultExpired(ctx: Context): Boolean = defaultHealth(ctx).expired

    /** Only explicit local/rotation confirmations can set this flag; no network probe. */
    fun refreshRequired(ctx: Context, source: YoutubeCookieSource, name: String = ""): Boolean =
        source != YoutubeCookieSource.NONE && prefs(ctx).getBoolean("${metadataKey(source, name)}.refresh", false)

    fun defaultSessionDead(ctx: Context): Boolean = refreshRequired(ctx, YoutubeCookieSource.DEFAULT)
    fun customSessionDead(ctx: Context, name: String): Boolean = if (name.isEmpty()) defaultSessionDead(ctx)
        else refreshRequired(ctx, YoutubeCookieSource.CUSTOM, name)

    /** Kept for compatibility; downloads never schedule a cookie pre-check. */
    fun scheduleSessionCheck(ctx: Context, name: String) { /* intentional no-op */ }

    private fun metadataKey(source: YoutubeCookieSource, name: String): String =
        if (source == YoutubeCookieSource.CUSTOM) "custom:$name" else source.label

    fun recordResult(
        ctx: Context,
        source: YoutubeCookieSource,
        name: String,
        result: String,
        validation: CookieValidation? = null,
        refresh: Boolean? = null
    ) {
        if (source == YoutubeCookieSource.NONE) return
        val key = metadataKey(source, name)
        val previous = refreshRequired(ctx, source, name)
        val flag = refresh ?: (if (result == "OK") false else previous)
        prefs(ctx).edit()
            .putString(KEY_LAST_SOURCE, source.label)
            .putString(KEY_LAST_RESULT, result)
            .putLong(KEY_LAST_TIME, System.currentTimeMillis())
            .putBoolean(KEY_REFRESH, flag)
            .putString("$key.source", source.label)
            .putString("$key.result", result)
            .putLong("$key.time", System.currentTimeMillis())
            .putBoolean("$key.refresh", flag)
            .apply {
                if (result == "IMPORTED") putLong("$key.imported_at", System.currentTimeMillis())
                if (validation != null) {
                    putString("$key.state", validation.state.name)
                    putInt("$key.count", validation.cookieCount)
                    putLong("$key.login_expiry", validation.earliestLoginExpiry)
                    putLong("$key.newest_expiry", validation.newestExpiry)
                    putBoolean("$key.signed_in", validation.signedIn)
                }
            }.commit()
    }

    /** Atomically commit yt-dlp changes only if the stored custom file is still unchanged. */
    fun commitCustomIfUnchanged(ctx: Context, name: String, original: ByteArray, updated: ByteArray): Boolean = synchronized(FILE_LOCK) {
        if (!safeName(name)) return@synchronized false
        val file = customFilePath(ctx, name)
        if (!file.isFile || !runCatching { file.readBytes().contentEquals(original) }.getOrDefault(false)) return@synchronized false
        val validation = YoutubeCookieFormat.validate(updated.toString(Charsets.UTF_8))
        if (!validation.usable) return@synchronized false
        if (!atomicReplace(file, validation.normalized.toByteArray(Charsets.UTF_8))) return@synchronized false
        recordResult(ctx, YoutubeCookieSource.CUSTOM, name, "OK", validation, false)
        true
    }

    /** Optional explicitly configured remote cookies can fill a missing default, never replace it. */
    fun refreshDefaultCookiesFromInternet(ctx: Context): Boolean = synchronized(FILE_LOCK) {
        if (!isVpnActive(ctx)) return@synchronized false
        if (isDefaultRetired(ctx)) {
            migrateLegacyDefault(ctx)
            return@synchronized false
        }
        val target = defaultCookiesFile(ctx)
        if (materializeDefaultCookies(ctx) != null) return@synchronized false
        if (target.exists()) return@synchronized false
        for (url in RemoteConfig.cookiesUrls(ctx.applicationContext)) {
            if (!isVpnActive(ctx)) return@synchronized false
            val good = runCatching {
                val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "AsgharDownloader")
                    setRequestProperty("Accept", "*/*")
                }
                try {
                    if (connection.responseCode !in 200..299) null
                    else connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } finally { runCatching { connection.disconnect() } }
            }.getOrNull() ?: continue
            if (good.length > 2 * 1024 * 1024) continue
            val validation = YoutubeCookieFormat.validate(good)
            if (!validation.usable) continue
            if (!isVpnActive(ctx)) return@synchronized false
            if (atomicCreate(target, validation.normalized.toByteArray(Charsets.UTF_8))) return@synchronized true
        }
        false
    }

    private fun atomicReplace(target: File, bytes: ByteArray): Boolean {
        val parent = target.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs()) return false
        val temporary = runCatching { File.createTempFile(".cookie-", ".tmp", parent) }.getOrNull() ?: return false
        return try {
            temporary.setReadable(true, true)
            temporary.setWritable(true, true)
            temporary.writeBytes(bytes)
            temporary.renameTo(target)
        } catch (_: Exception) {
            Log.w(TAG, "Could not write cookie storage")
            false
        } finally { if (temporary.exists()) temporary.delete() }
    }

    private fun atomicCreate(target: File, bytes: ByteArray): Boolean {
        if (target.exists()) return false
        val parent = target.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs()) return false
        val temporary = runCatching { File.createTempFile(".cookie-", ".tmp", parent) }.getOrNull() ?: return false
        return try {
            temporary.setReadable(true, true)
            temporary.setWritable(true, true)
            temporary.writeBytes(bytes)
            if (target.exists()) false else temporary.renameTo(target)
        } catch (_: Exception) {
            Log.w(TAG, "Could not create cookie storage")
            false
        } finally { if (temporary.exists()) temporary.delete() }
    }
}
