package com.asghar.downloader.utils

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** Versioned, independent live settings. Invalid downloads never replace the last good copy. */
object RemoteConfig {
    private const val TAG = "RemoteConfig"
    private const val CONFIG_URL = "https://raw.githubusercontent.com/aliasghar317/AsgharDownloader-Settings/main/live-settings-v1.json"
    private const val LEGACY_CACHE_FILE = "live-settings-v2-cache.json"
    private const val MAX_BYTES = 131_072
    private const val KEY_LAST_CHECK = "last_check_v1"
    private const val KEY_LAST_MESSAGE_ID = "message_id_v1"
    private const val KEY_LAST_POPUP_ID = "popup_id_v1"
    private val running = AtomicBoolean(false)
    @Volatile private var cached: JSONObject? = null
    @Volatile private var fromInternet = false
    @Volatile private var encryptedCacheCurrent = false
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("live_settings_v2", Context.MODE_PRIVATE)
    private fun legacyCacheFile(context: Context) = File(context.applicationContext.filesDir, LEGACY_CACHE_FILE)

    private fun parse(text: String): JSONObject? = LiveSettingsCodec.parse(text)

    /** A new cache and schema ensure no stale settings from the old system are reused. */
    fun load(context: Context): JSONObject {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: run {
                val encrypted = SecureSettingsCache.read(context)?.let { parse(it) }
                val legacyFile = legacyCacheFile(context)
                if (encrypted != null) {
                    encryptedCacheCurrent = true
                    // A prior encrypted write succeeded; remove any leftover old plaintext.
                    if (legacyFile.isFile) legacyFile.delete()
                }
                val saved = encrypted ?: run {
                    val text = if (legacyFile.isFile && legacyFile.length() in 1..MAX_BYTES.toLong())
                        runCatching { legacyFile.readText(Charsets.UTF_8) }.getOrNull() else null
                    val old = text?.let { parse(it) }
                    // Never delete the old cache until its encrypted replacement is complete.
                    if (old != null && text != null && SecureSettingsCache.write(context, text)) {
                        encryptedCacheCurrent = true
                        legacyFile.delete()
                    }
                    old
                }
                (saved ?: JSONObject()).also { cached = it }
            }
        }
    }

    /** Non-blocking: fetch once, validate, atomically persist, then notify observers. */
    fun refresh(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        if (!running.compareAndSet(false, true)) return
        Thread {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(CONFIG_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    setRequestProperty("User-Agent", "AsgharDownloader")
                    setRequestProperty("Cache-Control", "no-cache")
                }
                if (connection.responseCode !in 200..299) return@Thread
                val bytes = connection.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (out.size() + n > MAX_BYTES) throw IllegalArgumentException("Settings file is too large")
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                }
                val text = bytes.toString(Charsets.UTF_8)
                val value = parse(text) ?: return@Thread
                val previous = load(app)
                prefs(app).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                fromInternet = true
                if (!force && previous.toString() == value.toString()) {
                    if (!encryptedCacheCurrent && SecureSettingsCache.write(app, text)) {
                        encryptedCacheCurrent = true
                        legacyCacheFile(app).delete()
                    }
                    return@Thread
                }
                // If the Keystore is temporarily unavailable, apply valid settings in memory
                // without ever writing a new plaintext cache. Retry persistence next refresh.
                encryptedCacheCurrent = SecureSettingsCache.write(app, text)
                if (encryptedCacheCurrent) {
                    legacyCacheFile(app).delete()
                } else {
                    Log.w(TAG, "Could not persist encrypted settings; applying for this session")
                }
                synchronized(this) { cached = value }
                tellSettingsChanged()
            } catch (e: Exception) {
                Log.w(TAG, "Live settings update failed; keeping previous settings", e)
            } finally {
                connection?.disconnect()
                running.set(false)
            }
        }.apply { isDaemon = true; name = "live-settings" }.start()
    }

    internal fun screenText(context: Context, screen: String, key: String, fallback: String): String {
        return LiveSettingsCodec.screenText(load(context), screen, key, fallback)
    }

    internal fun textStyle(context: Context, screen: String, key: String): LiveTextStylePolicy.Style {
        val item = load(context).optJSONObject("screen_styles")?.optJSONObject(screen)?.optJSONObject(key)
        fun number(name: String): Float? = (item?.opt(name) as? Number)?.toFloat()
        return LiveTextStylePolicy.resolve(number("size_sp"), number("move_x_dp"), number("move_y_dp"))
    }

    /** Styling for dynamic values such as file size; their text is not a fixed label. */
    internal fun dynamicStyle(context: Context, key: String, defaultSizeSp: Float? = null,
                              defaultXDp: Float = 0f, defaultYDp: Float = 0f): LiveTextStylePolicy.Style {
        val item = load(context).optJSONObject("dynamic_layouts")?.optJSONObject(key)
        fun number(name: String): Float? = (item?.opt(name) as? Number)?.toFloat()
        return LiveTextStylePolicy.resolve(number("size_sp") ?: defaultSizeSp,
            number("move_x_dp") ?: defaultXDp, number("move_y_dp") ?: defaultYDp)
    }

    // ------------------------------------------------------------------ the parts

    /** The text of a message, or null when there is no message for now. */
    fun message(context: Context): String? {
        val json = load(context)
        val part = json.optJSONObject("message") ?: return null
        if (!part.optBoolean("show", false)) return null
        val text = part.optString("text").trim()
        if (text.isEmpty()) return null
        // A message with an id is only shown once. That way a message that
        // was read is not shown again the next day.
        val id = part.optString("id").trim()
        if (id.isNotEmpty()) {
            val app = context.applicationContext
            if (prefs(app).getString(KEY_LAST_MESSAGE_ID, "") == id) return null
            prefs(app).edit().putString(KEY_LAST_MESSAGE_ID, id).apply()
        }
        return text
    }

    /** The title and the text of the pop-up, or null when there is none. */
    fun popup(context: Context): Pair<String, String>? {
        val json = load(context)
        val part = json.optJSONObject("popup") ?: return null
        if (!part.optBoolean("show", false)) return null
        val title = part.optString("title").trim()
        val body = part.optString("body").trim()
        if (body.isEmpty()) return null
        val id = part.optString("id").trim()
        if (id.isNotEmpty()) {
            val app = context.applicationContext
            if (prefs(app).getString(KEY_LAST_POPUP_ID, "") == id) return null
            prefs(app).edit().putString(KEY_LAST_POPUP_ID, id).apply()
        }
        return title to body
    }

    /**
     * The parts of the home screen and the order they are in.
     *
     * The result is a list of the id of the part and whether it is shown.
     * A part that is not in the file is left alone, so that a file that
     * only changes one thing does not hide the rest.
     */
    fun sections(context: Context): List<Pair<String, Boolean>>? {
        val json = load(context)
        val array = json.optJSONArray("sections") ?: return null
        if (array.length() == 0) return null
        val result = ArrayList<Pair<String, Boolean>>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id").trim()
            if (id.isEmpty()) continue
            result.add(id to item.optBoolean("visible", true))
        }
        if (result.isEmpty()) return null
        return result
    }

    /** A text that was changed in the file. Returns null when it is not there. */
    fun label(context: Context, key: String): String? {
        val json = load(context)
        val labels = json.optJSONObject("labels") ?: return null
        val text = labels.optString(key).trim()
        return if (text.isEmpty()) null else text
    }

    /**
     * The list of the qualities.
     *
     * The first one is the one that is used when the app is opened. The
     * names are the ones the app knows: "4k", "1080p", "720p", "480p",
     * "360p", "240p" and "mp3".
     */
    fun qualities(context: Context): List<String>? {
        val json = load(context)
        val array = json.optJSONArray("qualities") ?: return null
        if (array.length() == 0) return null
        val result = ArrayList<String>()
        for (i in 0 until array.length()) {
            val item = array.optString(i).trim()
            if (item.isEmpty()) continue
            result.add(item)
        }
        return if (result.isEmpty()) null else result
    }

    /** True when a feature is switched on. A feature that is not in the file is on. */
    fun feature(context: Context, key: String, default: Boolean = true): Boolean {
        val json = load(context)
        val features = json.optJSONObject("features") ?: return default
        if (!features.has(key)) return default
        return features.optBoolean(key, default)
    }

    // ---------------------------------------------------------- the cookies

    /**
     * A part of the cookies screen, and whether it is shown.
     *
     * The parts are: "help" (the note about the VPN), "badge" (the small
     * badge at the top), "sets" (the list of the own sets), "default"
     * (the built-in set), "form" (the boxes to paste a new set) and
     * "status" (the line that says the cookies were added).
     */
    fun cookiesPart(context: Context, key: String): Boolean? {
        val json = load(context)
        val box = json.optJSONObject("cookies") ?: return null
        // The parts are inside the "parts" box. Before, the name of the
        // part was looked for in the "cookies" box as well, where it
        // never is - so this always gave nothing, and a part that the
        // settings file says is to be hidden was never hidden.
        val parts = box.optJSONObject("parts") ?: return null
        if (!parts.has(key)) return null
        return parts.optBoolean(key, true)
    }

    /**
     * A word for the cookies screen.
     */
    fun cookiesLabel(context: Context, key: String): String? {
        val json = load(context)
        val box = json.optJSONObject("cookies") ?: return null
        val labels = box.optJSONObject("labels") ?: return null
        val text = labels.optString(key).trim()
        return if (text.isEmpty()) null else text
    }

    /**
     * The steps that say how the cookies are taken, one after the other.
     */
    fun cookiesSteps(context: Context): List<String> {
        val json = load(context)
        val box = json.optJSONObject("cookies") ?: return emptyList()
        val array = box.optJSONArray("steps") ?: return emptyList()
        if (array.length() == 0) return emptyList()
        val result = ArrayList<String>()
        for (i in 0 until array.length()) {
            val step = array.optString(i).trim()
            if (step.isEmpty()) continue
            result.add(step)
        }
        return result
    }

    // ------------------------------------------------------------ the folders

    /**
     * A word for the folders in the list of downloads.
     */
    fun folderLabel(context: Context, key: String): String? {
        val json = load(context)
        val box = json.optJSONObject("folders") ?: return null
        val labels = box.optJSONObject("labels") ?: return null
        val text = labels.optString(key).trim()
        return if (text.isEmpty()) null else text
    }

    /** Optional fixed UI copy by its original English text. No URLs or user data are passed here. */
    fun uiText(context: Context, original: String): String {
        val copy = load(context).optJSONObject("messages") ?: return original
        val id = LiveMessageIds.id(original) ?: return original
        val value = copy.opt(id) as? String ?: return original
        return value.trim().takeIf { it.isNotEmpty() && it.length <= 240 } ?: original
    }

    // ---------------------------------------------------------- the links

    /**
     * The address of one of the buttons at the bottom of the home screen.
     */
    fun linkUrl(context: Context, key: String): String? {
        val json = load(context)
        val box = json.optJSONObject("links") ?: return null
        val url = box.optString(key).trim()
        return if (url.isEmpty()) null else url
    }

    // --------------------------------------------------------- the dialogs

    /**
     * A word for a small window that is shown to the person.
     */
    fun dialogLabel(context: Context, key: String): String? {
        val json = load(context)
        val box = json.optJSONObject("dialogs") ?: return null
        val labels = box.optJSONObject("labels") ?: return null
        val text = labels.optString(key).trim()
        return if (text.isEmpty()) null else text
    }

    /**
     * The text of the window that is shown the first time the app is opened.
     */
    fun dialogText(context: Context, key: String): String? {
        val json = load(context)
        val box = json.optJSONObject("dialogs") ?: return null
        val welcome = box.optJSONObject("welcome") ?: return null
        val text = welcome.optString(key).trim()
        return if (text.isEmpty()) null else text
    }

    // ---------------------------------------------------------- the downloads

    /**
     * A part of the downloads screen, and whether it is shown.
     *
     * The parts are: "cookies" (the line that says how the cookies are),
     * "build" (the line that says which build is on the phone),
     * "crash" (the last crash, if there was one) and "empty" (the line
     * that is shown when there is nothing yet).
     */
    fun downloadsPart(context: Context, key: String): Boolean? {
        val json = load(context)
        val box = json.optJSONObject("downloads") ?: return null
        // The parts are inside the "parts" box. Before, the name of the
        // part was looked for in the "downloads" box as well, where it
        // never is - so this always gave nothing, and a line that the
        // settings file says is to be hidden was never hidden.
        val parts = box.optJSONObject("parts") ?: return null
        if (!parts.has(key)) return null
        return parts.optBoolean(key, true)
    }

    /**
     * A line of text that is put in the place of a part that is hidden.
     *
     * The line about the cookies and the line about the build can be
     * hidden from the settings file. When they are hidden and this text
     * is there, the text is put in their place, so that the person sees
     * something instead of an empty space.
     *
     * The text is taken from "downloads.extra_text". The name of the
     * part can be put in front of it, with "{part}" in the text, so that
     * one text can be used for more than one part.
     */
    fun downloadsExtraText(context: Context, key: String): String? {
        val json = load(context)
        val box = json.optJSONObject("downloads") ?: return null
        val extra = box.optJSONObject("extra_text") ?: return null
        var text = extra.optString(key).trim()
        if (text.isEmpty()) return null
        // The name of the part can be put in the text.
        text = text.replace("{part}", key)
        return text
    }

    /**
     * A word for the downloads screen, or for one of the lines in it.
     *
     * The names are: "title", "cookies", "build", "crash", "empty",
     * "pause", "resume", "delete", "retry" and "starting".
     */
    fun downloadsLabel(context: Context, key: String): String? {
        val json = load(context)
        val box = json.optJSONObject("downloads") ?: return null
        val labels = box.optJSONObject("labels") ?: return null
        val text = labels.optString(key).trim()
        return if (text.isEmpty()) null else text
    }

    /**
     * A word that is put in front of the status of a download.
     *
     * The names are: "paused", "failed", "watched" and "not_open".
     */
    fun downloadsStatus(context: Context, key: String): String? {
        val json = load(context)
        val box = json.optJSONObject("downloads") ?: return null
        val labels = box.optJSONObject("status") ?: return null
        val text = labels.optString(key).trim()
        return if (text.isEmpty()) null else text
    }

    /** True when the number of the videos and the size are shown in the list. */
    fun downloadsShowMeta(context: Context, key: String, default: Boolean): Boolean {
        val json = load(context)
        val box = json.optJSONObject("downloads") ?: return default
        val show = box.optJSONObject("show") ?: return default
        if (!show.has(key)) return default
        return show.optBoolean(key, default)
    }

    // --------------------------------------------------------- the engine

    /**
     * How many minutes are waited before the engine is looked at again in
     * the background.
     *
     * A new build of yt-dlp comes out at night. The person can make this
     * time shorter, so that the new build is picked up the same night, or
     * longer, so that the phone asks GitHub less often.
     */
    fun ytdlpIntervalMinutes(context: Context, defaultMinutes: Int): Int {
        val json = load(context)
        val box = json.optJSONObject("ytdlp") ?: return defaultMinutes
        val minutes = box.optInt("interval_minutes", defaultMinutes)
        // The value has to make sense: not zero, and not once a second.
        if (minutes < 5) return 5
        if (minutes > 24 * 60) return 24 * 60
        return minutes
    }

    /** Whether automatic engine checks may use metered or VPN connections. */
    fun ytdlpAutoOnMetered(context: Context): Boolean =
        load(context).optJSONObject("ytdlp")?.optBoolean("auto_on_metered", true) ?: true

    fun ytdlpAutoOnVpn(context: Context): Boolean =
        load(context).optJSONObject("ytdlp")?.optBoolean("auto_on_vpn", true) ?: true

    /**
     * How many minutes are waited before the settings file is read again.
     *
     * The person can make this time shorter, so that a change is seen
     * sooner, or longer, so that the phone asks GitHub less often.
     */
    fun settingsIntervalMinutes(context: Context, defaultMinutes: Int): Int {
        val json = load(context)
        val box = json.optJSONObject("settings") ?: return defaultMinutes
        val minutes = box.optInt("interval_minutes", defaultMinutes)
        if (minutes < 5) return 5
        if (minutes > 24 * 60) return 24 * 60
        return minutes
    }

    /**
     * Whether the build number of the engine is shown together with the
     * date.
     *
     * The date alone cannot tell two builds of the same day apart, so the
     * number is shown when the settings file asks for it.
     */
    fun ytdlpShowBuild(context: Context): Boolean {
        val json = load(context)
        val box = json.optJSONObject("ytdlp") ?: return false
        return box.optBoolean("show_build", false)
    }

    // ------------------------------------------------------------- the player


    /**
     * A part of the player, and whether it is shown.
     *
     * The parts of the player are: "lock", "eq", "resize", "speed",
     * "rotate", "pip" and "audio". A part that is not named is left as it
     * is, so that a file that changes one thing does not change the rest.
     */
    fun playerPart(context: Context, key: String): Boolean? {
        val json = load(context)
        val player = json.optJSONObject("player") ?: return null
        // The parts are inside the "parts" box. Before, the name of the
        // part was looked for in the "player" box as well, where it never
        // is - so this always gave nothing, and a part that the settings
        // file says is to be hidden was never hidden.
        val part = player.optJSONObject("parts") ?: return null
        if (!part.has(key)) return null
        return part.optBoolean(key, true)
    }

    /** The word on a button of the player, or null when it is not named. */
    fun playerLabel(context: Context, key: String): String? {
        val json = load(context)
        val player = json.optJSONObject("player") ?: return null
        val labels = player.optJSONObject("labels") ?: return null
        val text = labels.optString(key).trim()
        return if (text.isEmpty()) null else text
    }

    /**
     * A list of numbers from the file, for the speed of the video and the
     * sizes of the picture.
     */
    fun playerNumbers(context: Context, key: String): FloatArray? {
        val json = load(context)
        val player = json.optJSONObject("player") ?: return null
        val array = player.optJSONArray(key) ?: return null
        if (array.length() == 0) return null
        val result = ArrayList<Float>()
        for (i in 0 until array.length()) {
            val value = array.optDouble(i, -1.0)
            if (value <= 0.0) continue
            result.add(value.toFloat())
        }
        return if (result.isEmpty()) null else result.toFloatArray()
    }

    /**
     * The size of the picture that the video has when it is opened.
     *
     * It comes from "player.default_resize" and it is the number that is
     * shown on the button of the size: 1 is 16:9, 2 is 4:3, 3 is Fit,
     * 4 is Fill - crop, 5 is Zoom 100%, 6 is Stretch.
     *
     * The size that the app uses when the file says nothing is 16:9.
     */
    fun playerDefaultResize(context: Context): Int {
        val json = load(context)
        val player = json.optJSONObject("player") ?: return 4
        val value = player.optInt("default_resize", 4)
        // Only the sizes that the app knows.
        if (value in 1..6) return value
        return 4
    }

    /**
     * A list of names from the file, for the sound settings of the phone.
     *
     * The names are the ones the phone knows. A name that is not there is
     * left out, so that the phone never gets a name it does not have.
     */
    fun playerPresets(context: Context, key: String): List<String>? {
        val json = load(context)
        val player = json.optJSONObject("player") ?: return null
        val array = player.optJSONArray(key) ?: return null
        if (array.length() == 0) return null
        val result = ArrayList<String>()
        for (i in 0 until array.length()) {
            val item = array.optString(i).trim()
            if (item.isEmpty()) continue
            result.add(item)
        }
        return if (result.isEmpty()) null else result
    }

    /** The name of the look of the app: "dark", "purple" or "light". */
    fun theme(context: Context): String? {
        val json = load(context)
        val theme = json.optString("theme").trim()
        return if (theme.isEmpty()) null else theme
    }

    /**
     * The address of the fresh cookies.
     *
     * Returns null when the file does not say anything about them, and the
     * app then keeps the cookies that are on the phone.
     */
    fun cookiesUrl(context: Context): String? = cookiesUrls(context).firstOrNull()

    /** Only an explicitly configured HTTPS source can fill a missing default. */
    fun cookiesUrls(context: Context): List<String> {
        val named = load(context).optString("cookies_url").trim()
        if (!named.startsWith("https://", ignoreCase = true) || legacyCookieUrl(named)) return emptyList()
        return listOf(named)
    }

    /** Old public asset URLs must not silently restore the retired default on upgrades. */
    private fun legacyCookieUrl(value: String): Boolean = runCatching {
        val uri = java.net.URI(value)
        val host = uri.host?.lowercase(java.util.Locale.ROOT).orEmpty()
        val path = uri.path?.lowercase(java.util.Locale.ROOT).orEmpty()
        host in setOf("raw.githubusercontent.com", "github.com") &&
            path.startsWith("/aliasghar317/asghardownloader-v2/") &&
            path.endsWith("/app/src/main/assets/cookies/default_youtube_cookies.txt")
    }.getOrDefault(true)

    /** The time of the last check, for the screen that shows it. */
    fun lastCheck(context: Context): Long =
        prefs(context.applicationContext).getLong(KEY_LAST_CHECK, 0L)

    /**
     * The screens that want to know when new settings have arrived.
     *
     * There can be more than one screen at a time: the home screen and
     * the screen of the downloads can both be open. They are kept in a
     * list, so that one screen does not take the place of another one.
     */
    private val settingsListeners = CopyOnWriteArrayList<(() -> Unit)>()

    /** Adds a screen to the list of those that want to know about new settings. */
    fun addSettingsListener(listener: () -> Unit) {
        settingsListeners.add(listener)
    }

    /**
     * Takes a screen out of the list again, when it is closed.
     *
     * The same thing that was given to [addSettingsListener] has to be
     * given here, so that the screen really goes away.
     */
    fun removeSettingsListener(listener: (() -> Unit)?) {
        if (listener == null) return
        settingsListeners.remove(listener)
    }

    /**
     * Tells every screen that is listening that new settings have arrived.
     *
     * The screens are put on at once, so that the person does not have to
     * wait for the next time the app is opened.
     */
    private fun tellSettingsChanged() {
        for (listener in settingsListeners) {
            runCatching { listener() }
        }
    }

    /** True when the settings that came from the internet are newer than the ones on the phone. */
    fun hasFreshSettings(): Boolean = fromInternet
}
