package com.asghar.downloader.utils

import android.content.Context
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Checks whether a cookie set is still accepted by YouTube.
 *
 * The expiry column in a cookies.txt file only says when the cookie stops being
 * sent by the browser. It does not say whether YouTube still honours the sign-in
 * session behind it. YouTube can end a session at any time (sign out on another
 * device, a password change, a suspicious login, or simply rotating the SID
 * cookies). The cookies then keep their old expiry date but every request comes
 * back as "not signed in", which used to leave a download sitting on "Starting"
 * for four or five minutes with no reason on screen.
 *
 * This check asks YouTube a single, very small question: are you signed in?
 * The answer is cached for a while so the check runs once, not on every
 * download, and it never blocks the download itself - the download only skips
 * a set when the check has already found it to be dead.
 */
object CookieSessionCheck {

    private const val TAG = "CookieSessionCheck"
    private const val PREFS = "asghar_cookie_session"

    /** How long a result is trusted before it is checked again. */
    private const val CACHE_MS = 6 * 60 * 60 * 1000L // 6 hours

    /** How long a successful answer is trusted for longer (a live set stays live). */
    private const val CACHE_MS_ALIVE = 24 * 60 * 60 * 1000L // 1 day

    /** A set is only called dead after this many separate failures. */
    private const val FAILURES_BEFORE_DEAD = 2

    /** The result of a check. */
    enum class State {
        /** Not checked yet - the set may be used. */
        UNKNOWN,

        /** YouTube accepted the session. */
        ALIVE,

        /** YouTube no longer accepts the session. */
        DEAD
    }

    private class Entry(val state: State, val checkedAt: Long, val failures: Int)

    private val cache = ConcurrentHashMap<String, Entry>()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(file: File): String = file.absolutePath

    /**
     * The cached state of a set. [State.UNKNOWN] means "not checked yet", and the
     * set is then used as normal - the check never holds a download up.
     */
    fun cachedState(ctx: Context, file: File?): State {
        if (file == null) return State.UNKNOWN
        val now = System.currentTimeMillis()
        val entry = cache[key(file)]
        if (entry != null) {
            val life = if (entry.state == State.ALIVE) CACHE_MS_ALIVE else CACHE_MS
            if (now - entry.checkedAt < life) return entry.state
        }
        // The cache is also kept on disk, so the answer survives an app restart.
        val stored = prefs(ctx)
        val k = key(file)
        val at = stored.getLong(k + ".at", 0L)
        val st = stored.getString(k + ".st", null)
        val fails = stored.getInt(k + ".fail", 0)
        // Automatically unpoison the default cookies if a previous build marked them dead.
        if (file.name == "default_youtube_cookies.txt" && st == State.DEAD.name) {
            stored.edit().remove(k + ".st").remove(k + ".at").remove(k + ".fail").apply()
            cache.remove(k)
            return State.UNKNOWN
        }
        if (st != null && at > 0L) {
            val state = runCatching { State.valueOf(st) }.getOrDefault(State.UNKNOWN)
            val life = if (state == State.ALIVE) CACHE_MS_ALIVE else CACHE_MS
            if (now - at < life) {
                cache[k] = Entry(state, at, fails)
                return state
            }
        }
        return State.UNKNOWN
    }

    /**
     * Immediately records a cookie set as dead after YouTube has refused it in a real download attempt.
     */
    fun recordDead(ctx: Context, file: File?) {
        if (file == null) return
        if (file.name == "default_youtube_cookies.txt") return
        val k = key(file)
        val now = System.currentTimeMillis()
        val stored = prefs(ctx)
        val fails = stored.getInt("$k.fail", 0) + 1
        val state = if (fails >= FAILURES_BEFORE_DEAD) State.DEAD else State.UNKNOWN
        cache[k] = Entry(state, now, fails)
        stored.edit()
            .putLong("$k.at", now)
            .putString("$k.st", state.name)
            .putInt("$k.fail", fails)
            .apply()
    }

    /**
     * Clears any dead state for a cookie set after a successful download.
     */
    fun clearDead(ctx: Context, file: File?) {
        if (file == null) return
        val k = key(file)
        cache.remove(k)
        prefs(ctx).edit()
            .remove("$k.at")
            .remove("$k.st")
            .remove("$k.fail")
            .apply()
    }

    /**
     * Runs the check in the background and stores the answer for the next time.
     * Safe to call often - it does nothing while a fresh answer is cached.
     */
    fun refreshInBackground(ctx: Context, file: File?) {
        if (file == null) return
        if (cachedState(ctx, file) != State.UNKNOWN) return
        val appContext = ctx.applicationContext
        Thread({
            val result = probe(appContext, file)
            if (result == null) return@Thread
            val k = key(file)
            val now = System.currentTimeMillis()
            val stored = prefs(appContext)
            val previousFailures = stored.getInt("$k.fail", 0)
            // A set is only called dead after it has failed twice in a row. One
            // odd answer from YouTube (a hiccup, a rate limit, a wrong page) is
            // not enough to throw a working set away.
            val finalState = if (result == State.DEAD && previousFailures + 1 < FAILURES_BEFORE_DEAD) {
                Log.d(TAG, "one refusal for $k - not calling it dead yet")
                State.ALIVE
            } else {
                result
            }
            val failures = if (finalState == State.DEAD) previousFailures + 1 else 0
            val entry = Entry(finalState, now, failures)
            cache[k] = entry
            stored.edit()
                .putLong("$k.at", now)
                .putString("$k.st", finalState.name)
                .putInt("$k.fail", failures)
                .apply()
        }, "cookie-session-check").apply { isDaemon = true }.start()
    }

    /**
     * Asks YouTube whether the session behind this cookie file is still signed in.
     *
     * The request goes to the YouTube account page. When the cookies are no
     * longer accepted, YouTube answers with the "accounts.google.com" sign-in
     * redirect instead of the account page, and the account page itself then
     * shows the sign-in prompt. Both are the signal.
     */
    private fun probe(ctx: Context, file: File): State? {
        val cookieHeader = buildCookieHeader(file) ?: return null
        for (url in PROBE_URLS) {
            val answer = try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                    instanceFollowRedirects = false
                    setRequestProperty("Cookie", cookieHeader)
                    setRequestProperty("User-Agent", UA)
                    setRequestProperty("Accept", "text/html")
                    setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                }
                val code = conn.responseCode
                val location = conn.getHeaderField("Location").orEmpty()
                val body = if (code == 200) {
                    runCatching {
                        conn.inputStream.bufferedReader().use { it.readText() }
                    }.getOrDefault("")
                } else ""
                conn.disconnect()
                // A redirect to the sign-in page means the session is gone.
                if (code in 300..399 && location.contains("accounts.google.com", ignoreCase = true)) {
                    return State.DEAD
                }
                if (code == 401 || code == 403) return State.DEAD
                if (code == 200) {
                    // The account page of a signed-out visitor asks for a
                    // sign-in. A signed-in one shows the account menu instead.
                    if (body.contains("accounts.google.com/ServiceLogin", ignoreCase = true) ||
                        body.contains("\"signIn\"", ignoreCase = true) && body.contains("Sign in", ignoreCase = true)
                    ) {
                        return State.DEAD
                    }
                    if (body.contains("\"account\"", ignoreCase = true) ||
                        body.contains("LOGGED_IN", ignoreCase = true)
                    ) {
                        return State.ALIVE
                    }
                    // The page did not say anything clear - try the next URL.
                    null
                } else {
                    null
                }
            } catch (e: Exception) {
                Log.d(TAG, "probe failed for $url: ${e.message}")
                null
            }
            if (answer == State.DEAD || answer == State.ALIVE) return answer
        }
        // Every URL failed on the network level - we learned nothing.
        return null
    }

    /** Builds a "name=value; name=value" header from a Netscape cookie file. */
    private fun buildCookieHeader(file: File): String? {
        val text = runCatching { file.readText() }.getOrDefault("")
        if (text.isBlank()) return null
        val pairs = ArrayList<String>()
        val now = System.currentTimeMillis() / 1000
        for (line in text.replace("\r\n", "\n").replace('\r', '\n').lines()) {
            if (line.isBlank()) continue
            val clean = line.removePrefix("#HttpOnly_")
            if (clean.startsWith("#")) continue
            val p = clean.split('\t')
            if (p.size < 7) continue
            val expiry = p[4].toLongOrNull() ?: 0L
            if (expiry != 0L && expiry <= now) continue
            pairs += "${p[5]}=${p[6]}"
        }
        return if (pairs.isEmpty()) null else pairs.joinToString("; ")
    }

    /** Forgets every cached answer, so the next check runs again. */
    fun clearCache(ctx: Context) {
        cache.clear()
        prefs(ctx).edit().clear().apply()
    }

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Safari/537.36"

    private val PROBE_URLS = listOf(
        "https://www.youtube.com/account_?hl=en",
        "https://www.youtube.com/feed/account_?hl=en"
    )
}
