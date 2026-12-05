package com.asghar.downloader.utils

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The settings that come from the internet.
 *
 * This is the way the app is kept up to date without a new APK: the app
 * reads a small file from GitHub, and everything that is in that file can
 * be changed on the phones of everybody who has the app - the messages, the
 * list of the qualities, which parts of the home screen are shown and in
 * which order, the fresh cookies and so on.
 *
 * The file looks like this:
 *
 *   {
 *     "message": { "show": true, "text": "Hello", "id": "welcome" },
 *     "popup":   { "show": true, "title": "New", "body": "Text" },
 *     "sections": [
 *       { "id": "url",     "order": 1, "visible": true },
 *       { "id": "quality", "order": 2, "visible": true }
 *     ],
 *     "labels": { "download": "Go", "quality": "Quality" },
 *     "qualities": ["4K", "1080p", "720p", "MP3 Audio"],
 *     "features": { "eq": true },
 *     "cookies_url": "https://raw.githubusercontent.com/.../default_youtube_cookies.txt",
 *     "theme": "dark"
 *   }
 *
 * Everything in it is optional. A missing part simply means that the app
 * keeps what it has.
 *
 * The file is only read once in a while, so that the app does not talk to
 * the internet every time it is opened. When something goes wrong, the
 * settings that are already on the phone are kept - the app must never stop
 * working because a server did not answer.
 */
object RemoteConfig {

    private const val TAG = "RemoteConfig"

    /**
     * The file that holds the settings.
     *
     * It is read from the branch that holds only the settings, so that the
     * code of the app and the settings can be changed apart from each
     * other. The main branch is tried after it, so that the settings keep
     * coming even if that branch is closed:
     *
     *   https://raw.githubusercontent.com/aliasghar317/AsgharDownloader-V3/config-live/remote-config.json
     */
    private const val CONFIG_URL =
        "https://raw.githubusercontent.com/aliasghar317/AsgharDownloader-V3/config-live/remote-config.json"

    /**
     * The same file on the main branch. It is tried after the branch that
     * holds only the settings, so that the settings keep coming even if
     * that branch is closed.
     */
    private const val CONFIG_URL_BRANCH =
        "https://raw.githubusercontent.com/aliasghar317/AsgharDownloader-V3/main/remote-config.json"

    /** The places the file is looked for, in order. */
    private val CONFIG_URLS = listOf(CONFIG_URL, CONFIG_URL_BRANCH)

    /** How long the settings on the phone are used before the file is read again. */
    private const val REFRESH_AFTER_MS = 6L * 60L * 60L * 1000L

    private const val KEY_LAST_CHECK = "remote_config_last_check"
    private const val KEY_LAST_HASH = "remote_config_last_hash"
    private const val KEY_LAST_MESSAGE_ID = "remote_config_last_message_id"
    private const val KEY_LAST_POPUP_ID = "remote_config_last_popup_id"

    private const val CACHE_FILE = "remote_config.json"

    /** True while the file is being read, so that it is not read twice at once. */
    private val running = AtomicBoolean(false)

    // ------------------------------------------------------------------ the file

    /**
     * The settings that are on the phone right now.
     *
     * They are read out of the small file that was saved the last time. If
     * there is no file yet, the built-in ones are used, so the app always
     * has something to work with.
     */
    @Volatile
    private var cached: JSONObject = JSONObject()

    /** The settings that came from the internet the last time. */
    @Volatile
    private var fromInternet: JSONObject = JSONObject()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("remote_config", Context.MODE_PRIVATE)

    private fun cacheFile(context: Context) = File(context.applicationContext.filesDir, CACHE_FILE)

    /**
     * A short mark of the settings file, so that it is known whether the
     * file on github is the same one that is on the phone.
     *
     * The mark is not a secret and it is not a password: it only says
     * whether the two files are the same or not.
     */
    private fun markOf(text: String): String {
        return try {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            digest.update(text.toByteArray(Charsets.UTF_8))
            digest.digest().take(8).joinToString("") { "%02x".format(it) }
        } catch (e: Throwable) {
            ""
        }
    }

    /**
     * Reads the settings from the phone and returns them.
     *
     * This is called when the app is opened. It never waits for the
     * internet: the file that is on the phone is used straight away.
     */
    fun load(context: Context): JSONObject {
        val app = context.applicationContext
        synchronized(this) {
            // The file on the phone is read every time. The file is very
            // small, so this costs nothing, and it means that a change
            // that has come from the internet is seen at once - even when
            // the file that is in the memory of the app is an old one.
            //
            // Before, the file was only read once, and the old one was
            // used for the whole time the app was open. That is why a
            // line that the settings file says is to be hidden could
            // stay on the screen.
            val file = cacheFile(app)
            if (file.exists() && file.length() > 0) {
                val fresh = runCatching { JSONObject(file.readText()) }.getOrNull()
                if (fresh != null) {
                    cached = fresh
                    return fresh
                }
            }
            if (cached.length() > 0) return cached
            cached = JSONObject()
            return cached
        }
    }

    /**
     * Reads the settings from GitHub, in the background.
     *
     * The result is saved on the phone and is used from the next time the
     * app is opened. Nothing is shown to the person: a failure here is not
     * an error for them, the settings that are already there keep working.
     */
    fun refresh(context: Context, force: Boolean = false) {
        // The whole remote system can be switched off from the settings
        // file. Nothing is then read from the internet.
        if (!feature(context, "remote_settings", true)) {
            Log.i(TAG, "The settings from the internet are switched off")
            return
        }
        val app = context.applicationContext
        if (!running.compareAndSet(false, true)) return
        Thread {
            try {
                val now = System.currentTimeMillis()
                val last = prefs(app).getLong(KEY_LAST_CHECK, 0L)
                // How long is waited is taken from the settings file, so
                // that a change can be seen sooner when it is wanted.
                val intervalMs = settingsIntervalMinutes(
                    app, (REFRESH_AFTER_MS / 60000L).toInt()
                ).toLong() * 60L * 1000L
                // When there is nothing on the phone yet - a fresh
                // installation, or the data of the app was cleared - the
                // file is read at once. There is nothing to lose by it,
                // and without it the screen would show things that the
                // file says are to be hidden until the next time.
                val nothingOnPhone = !cacheFile(app).exists() || cacheFile(app).length() == 0L
                if (!force && !nothingOnPhone && now - last < intervalMs) {
                    // The file was read a little while ago. The file on
                    // github is still asked, but only to see whether it
                    // has changed: the file is small, and this is what
                    // makes a change show up on the phone right away.
                    val seen = markOf(downloadLatest())
                    if (seen.isNotEmpty() && seen == prefs(app).getString(KEY_LAST_HASH, null)) {
                        Log.i(TAG, "The settings were read recently, and they have not changed")
                        prefs(app).edit().putLong(KEY_LAST_CHECK, now).apply()
                        return@Thread
                    }
                    // The file on github has changed. It is read properly
                    // below, so that everything that is in it comes at
                    // once.
                    // The file on github has changed. It is read properly
                    // below, so that everything that is in it comes at
                    // once.
                    Log.i(TAG, "The settings on github have changed")
                }
                // Every place is tried, so that one broken address does not
                // stop the settings.
                var text: String? = null
                for (url in CONFIG_URLS) {
                    val got = download(url)
                    if (!got.isNullOrBlank()) {
                        text = got
                        break
                    }
                }
                if (text.isNullOrBlank()) {
                    Log.w(TAG, "The settings file did not answer")
                    // A failed check is tried again a little later, but not
                    // on every single start of the app.
                    prefs(app).edit().putLong(KEY_LAST_CHECK, now - intervalMs / 4).apply()
                    return@Thread
                }
                val goodText = text ?: return@Thread
                // When the file on github is the same file that is already
                // on the phone, nothing is changed. When it is a new one,
                // the screen is put on at once. This is what makes a
                // change on github show up on the phone right away.
                val mark = markOf(goodText)
                if (!force && mark.isNotEmpty() && mark == prefs(app).getString(KEY_LAST_HASH, null)) {
                    // The time of the last check is moved forward, so that
                    // the next check is not made too soon.
                    prefs(app).edit().putLong(KEY_LAST_CHECK, now).apply()
                    // The file on the phone is written down as well. It
                    // can be old - for example when the app was updated
                    // and the file that was written by the old app was
                    // still on the phone. Writing it down again makes
                    // sure that the phone and the file on github agree.
                    runCatching { cacheFile(app).writeText(goodText) }
                    Log.i(TAG, "The settings on github are the same as the ones on the phone")
                    return@Thread
                }
                val json = runCatching { JSONObject(goodText) }.getOrNull()
                if (json == null) {
                    Log.w(TAG, "The settings file could not be read")
                    prefs(app).edit().putLong(KEY_LAST_CHECK, now - intervalMs / 4).apply()
                    return@Thread
                }
                // Only a file that really is a settings file is kept. A
                // wrong file must never break the app.
                if (json.length() == 0) {
                    Log.w(TAG, "The settings file is empty")
                    prefs(app).edit().putLong(KEY_LAST_CHECK, now - intervalMs / 4).apply()
                    return@Thread
                }
                runCatching { cacheFile(app).writeText(goodText) }
                fromInternet = json
                cached = json
                prefs(app).edit().putLong(KEY_LAST_CHECK, now).apply()
                if (mark.isNotEmpty()) {
                    prefs(app).edit().putString(KEY_LAST_HASH, mark).apply()
                }
                Log.i(TAG, "The settings were read from the internet")
                // The screen is put on at once, so that the new settings
                // are there without waiting for the next time the app is
                // opened.
                tellSettingsChanged()
            } catch (e: Throwable) {
                Log.w(TAG, "The settings could not be read", e)
            } finally {
                running.set(false)
            }
        }.apply {
            isDaemon = true
            name = "remote-config"
        }.start()
    }

    /**
     * Reads the settings file from the internet and gives it back.
     *
     * Every place is tried, so that one broken address does not stop the
     * settings. Nothing is shown to the person when it does not work.
     */
    private fun downloadLatest(): String {
        for (url in CONFIG_URLS) {
            val got = download(url)
            if (!got.isNullOrBlank()) return got
        }
        return ""
    }

    /** Reads a text file from the internet. Returns null when it does not work. */
    private fun download(url: String): String? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "AsgharDownloader")
                setRequestProperty("Accept", "*/*")
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                Log.w(TAG, "The file was refused with the code $code")
                return null
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Throwable) {
            Log.w(TAG, "The file could not be read", e)
            null
        } finally {
            try {
                connection?.disconnect()
            } catch (ignored: Throwable) {
            }
        }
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

    /**
     * Every place the fresh cookies can be taken from.
     *
     * The address that the settings file names comes first. The same file
     * on the main branch is tried after it, so that the cookies keep
     * coming when the branch of the work is closed.
     */
    fun cookiesUrls(context: Context): List<String> {
        val json = load(context)
        val named = json.optString("cookies_url").trim()
        val list = ArrayList<String>()
        if (named.isNotEmpty()) list.add(named)
        for (extra in COOKIE_URLS_FALLBACK) {
            if (!list.contains(extra)) list.add(extra)
        }
        return list
    }

    /** The same cookies file on the main branch, used when the first address fails. */
    private val COOKIE_URLS_FALLBACK = listOf(
        "https://raw.githubusercontent.com/aliasghar317/AsgharDownloader-V3/config-live/app/src/main/assets/cookies/default_youtube_cookies.txt",
        "https://raw.githubusercontent.com/aliasghar317/AsgharDownloader-V3/main/app/src/main/assets/cookies/default_youtube_cookies.txt"
    )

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
    fun hasFreshSettings(): Boolean = fromInternet.length() > 0
}
