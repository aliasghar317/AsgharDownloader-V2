package com.asghar.downloader.services

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import android.util.Log

import com.asghar.downloader.utils.CookieSessionCheck
import com.asghar.downloader.utils.CookieStore
import com.asghar.downloader.utils.DownloadStorage
import com.asghar.downloader.utils.DownloadStore
import com.asghar.downloader.utils.LinkMetadataFetcher
import com.asghar.downloader.utils.LinkParser
import com.asghar.downloader.utils.YoutubeDLManager
import com.asghar.downloader.utils.YoutubeNetworkRoute
import com.asghar.downloader.utils.YoutubeResumeCache
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import kotlin.concurrent.thread

class DownloadService : Service() {
    private val running = ConcurrentHashMap<String, String>()
    // Each start/resume of a task gets a new generation number, so a stale thread
    // (killed by Pause) can never mark the freshly resumed download as failed.
    private val generations = ConcurrentHashMap<String, Int>()

    companion object {
        private const val TAG = "DownloadService"

        /** Direct token-free visionOS: no watch-page request before the player API. */
        private const val NO_COOKIES = "__no_cookies__"
        /** The same token-free client with the watch page, for videos that need its timestamp. */
        private const val NO_COOKIES_WEBPAGE = "__no_cookies_webpage__"
        /** A second token-free anonymous client for 403s/verification, before cookies. */
        private const val NO_COOKIES_RECOVERY = "__no_cookies_recovery__"
        /** Android/iOS remain an anonymous fallback, not a second sequential primary request. */
        private const val NO_COOKIES_MOBILE = "__no_cookies_mobile__"
        /** The last anonymous fallback, after cookie sets. */
        private const val NO_COOKIES_FALLBACK = "__no_cookies_fallback__"
        private const val PRIMARY_YOUTUBE_EXTRACTOR_ARGS =
            "youtube:player_client=visionos;player_skip=configs,webpage,initial_data;formats=missing_pot"
        private const val WEBPAGE_YOUTUBE_EXTRACTOR_ARGS =
            "youtube:player_client=visionos;player_skip=configs,initial_data;formats=missing_pot"
        private const val MOBILE_YOUTUBE_EXTRACTOR_ARGS =
            "youtube:player_client=android,ios;player_skip=configs,webpage,initial_data;formats=missing_pot"
        private const val RECOVERY_YOUTUBE_EXTRACTOR_ARGS =
            "youtube:player_client=ios_producer;player_skip=configs,webpage,initial_data"
        private const val LEGACY_RECOVERY_YOUTUBE_EXTRACTOR_ARGS =
            "youtube:player_client=web_embedded;player_skip=configs,initial_data"
        private const val COOKIE_YOUTUBE_CLIENTS = "web_embedded,web_creator,web"
        private const val LEGACY_YOUTUBE_CLIENTS = "web"

        private fun isNoCookiesAttempt(name: String) =
            name == NO_COOKIES || name == NO_COOKIES_WEBPAGE || name == NO_COOKIES_RECOVERY ||
                name == NO_COOKIES_MOBILE || name == NO_COOKIES_FALLBACK

        private val HTTP_403_RE = Regex("""\b403\b""")
        private fun isYoutube403(raw: String?): Boolean {
            val message = raw.orEmpty().lowercase()
            return HTTP_403_RE.containsMatchIn(message) || message.contains("forbidden")
        }

        /** A direct fallback is appropriate only for an explicit YouTube refusal, never DNS/timeout. */
        private fun isExplicitYoutubeRefusal(raw: String?): Boolean {
            val message = raw.orEmpty().lowercase()
            return isYoutube403(message) || (!message.contains("confirm your age") &&
                (message.contains("sign in to confirm") || message.contains("not a bot") ||
                    message.contains("captcha") || message.contains("login_required")))
        }

        private val PROGRESS_RE = Pattern.compile(
            """(\d+(?:\.\d+)?)%\s+of\s+~?\s*([\d.]+)\s*([KMGT]?i?B).*?(?:at\s+([\d.]+)\s*([KMGT]?i?B)/s)?.*?(?:ETA\s+(\d{1,2}:\d{2}(?::\d{2})?))?""",
            Pattern.CASE_INSENSITIVE
        )
        // Exact byte counters emitted by --progress-template (file name is the last field).
        private val EXACT_PROGRESS_RE = Regex(
            """ASGHAR_PROGRESS:([0-9]+(?:\.[0-9]+)?)\|([0-9]+(?:\.[0-9]+)?|NA)\|([0-9]+(?:\.[0-9]+)?|NA)\|([0-9]+(?:\.[0-9]+)?|NA)\|([0-9]+(?:\.[0-9]+)?|NA)(?:\|([^\r\n]*))?"""
        )
        private val DESTINATION_RE = Regex("""Destination:\s*(.+?)\s*$""")
        private val RESUME_RE = Regex("""\[download\]\s+Resuming download at byte\s+([0-9]+)""")
        private val MERGE_RE = Regex("""Merging formats into\s+"(.+?)"""")
        private val ALREADY_RE = Regex("""\[download\]\s+(.+?)\s+has already been downloaded""")
        // Printed once by yt-dlp right after the formats are chosen and BEFORE any data is downloaded:
        // exact single | exact stream 0 | exact stream 1 | duration | total_tbr | tbr0 | tbr1 | approx stream 1 | thumbnail | title (title last: it may contain "|").
        private val INFO_RE = Regex("""ASGHAR_INFO:([^|\r\n]*)\|([^|\r\n]*)\|([^|\r\n]*)\|([^|\r\n]*)\|([^|\r\n]*)\|([^|\r\n]*)\|([^|\r\n]*)\|([^|\r\n]*)\|([^|\r\n]*)\|([^\r\n]*)""")
        private const val STARTING_TITLE = "Starting…"
        private const val TIMEOUT_MARK = "ASGHAR_TIMEOUT"
        private const val MODE_FILE = ".asghar_mode"

        /**
         * VPN detection is for an optional bypass only. It never decides whether the
         * Android default connection (mobile data or Wi-Fi) may be used.
         */
        fun isVpnConnected(ctx: Context): Boolean = runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
                cm.allNetworks.any { network ->
                    cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                }
        }.getOrDefault(false)

        /** The optional physical network is selected separately for each VPN attempt. */
        fun findPhysicalNetwork(ctx: Context): android.net.Network? = YoutubeNetworkRoute.select(ctx)?.network
    }

    /** A yt-dlp pass failed. [transferStarted] tells whether any data had begun downloading. */
    private class PassFailure(val transferStarted: Boolean, cause: Throwable) : Exception(cause.message, cause)

    /**
     * Combines the per-stream numbers yt-dlp reports (video stream, then audio stream)
     * into one total/downloaded pair. Every stream is keyed by its own file name and only
     * counted once, so pausing and resuming can never add the same stream twice
     * (which used to turn 40.5MB into 81.0MB).
     */
    private class StreamTracker(seedDownloaded: Long, seedTotal: Long, existingFiles: List<File>) {
        private val streams = LinkedHashMap<String, LongArray>() // name -> [downloaded, total]
        private var currentKey = "stream"
        private var bestDownloaded = seedDownloaded
        private var bestTotal = seedTotal
        private val initialSizes = existingFiles.filter { it.isFile }.groupBy { normalizeKey(it.name) }
            .mapValues { (_, files) -> files.maxOf { it.length() } }

        private fun normalizeKey(name: String): String {
            var k = File(name.trim()).name
            while (k.endsWith(".part", true) || k.endsWith(".ytdl", true) || k.endsWith(".temp", true)) {
                k = k.substringBeforeLast(".")
            }
            return k.ifBlank { "stream" }
        }

        private fun slot(name: String) = streams.getOrPut(normalizeKey(name)) { LongArray(2) }

        fun startStream(name: String) {
            val k = normalizeKey(name)
            currentKey = k
            slot(k)
        }

        fun markComplete(name: String, size: Long) {
            if (size <= 0L) return
            val k = normalizeKey(name)
            currentKey = k
            val s = slot(k)
            if (size > s[0]) s[0] = size
            if (size > s[1]) s[1] = size
        }

        fun update(name: String?, downloaded: Long, total: Long) {
            val key = name?.let { normalizeKey(it) }?.takeIf { it.isNotBlank() } ?: currentKey
            currentKey = key
            val s = slot(key)
            if (downloaded > s[0]) s[0] = downloaded
            if (exactTotal <= 0L) {
                if (s[1] == 0L && total > 0L) {
                    s[1] = total
                } else if (total > 65536L && s[1] in 1L until total && (total - s[1]) > s[1] / 3) {
                    s[1] = total
                }
            } else {
                s[1] = exactTotal
            }
            if (s[1] in 1L until s[0]) {
                s[1] = s[0]
            }
        }

        fun setStreamTotal(total: Long) {
            if (total <= 65536L) return
            val s = slot(currentKey)
            if (total > s[1]) s[1] = total
        }

        /** A resumed file's old bytes are not a new transfer in this pass. */
        fun hasNewBytes(name: String?, downloaded: Long): Boolean {
            if (downloaded <= 0L) return false
            val initial = name?.let { initialSizes[normalizeKey(it)] } ?: 0L
            return downloaded > initial
        }

        // Exact combined size known from manifest (only when exact Content-Length is provided).
        var exactTotal: Long = 0L
        // Whether yt-dlp selected two streams (e.g. video + audio).
        var isMultiStream: Boolean = false
        // Estimated size of the second stream (audio), to provide smooth combined size while stream 1 downloads.
        var secondStreamEstimate: Long = 0L

        val hasData: Boolean get() = streams.values.any { it[0] > 0L || it[1] > 0L }

        // Display values never go backward.
        val downloaded: Long
            get() {
                bestDownloaded = maxOf(bestDownloaded, streams.values.sumOf { it[0] })
                return bestDownloaded
            }
        val total: Long
            get() {
                val d = downloaded
                val streamsTotal = streams.values.sumOf { it[1] }
                val currentRealTotal = when {
                    // Exact total known from manifest (both streams exact, or single stream exact)
                    exactTotal > 0L -> maxOf(exactTotal, streamsTotal)
                    // Multi-stream download where only the first stream (video) has started:
                    // include the second stream's (audio) estimate so total doesn't jump when audio starts
                    isMultiStream && streams.size < 2 && streamsTotal > 0L -> {
                        streamsTotal + secondStreamEstimate
                    }
                    // Multiple streams or single stream with real HTTP total
                    streamsTotal > 65536L -> streamsTotal
                    else -> 0L
                }

                bestTotal = when {
                    currentRealTotal > 65536L -> maxOf(currentRealTotal, d)
                    bestTotal > 65536L -> maxOf(bestTotal, d)
                    else -> 0L
                }
                return bestTotal
            }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val vpnHint = intent?.getBooleanExtra("VPN_ACTIVE", false) ?: false
        when (intent?.getStringExtra("ACTION")) {
            "PAUSE" -> pause(intent.getStringExtra("TASK_ID").orEmpty())
            "RESUME" -> resume(intent.getStringExtra("TASK_ID").orEmpty(), vpnHint)
            else -> startNew(intent, vpnHint)
        }
        return START_NOT_STICKY
    }

    private fun startNew(intent: Intent?, vpnHint: Boolean = false) {
        val url = intent?.getStringExtra("URL") ?: return
        val quality = intent.getStringExtra("QUALITY") ?: "720p"
        val id = "task-${System.currentTimeMillis()}"
        // Register before the worker starts so a queued task can be paused immediately.
        val processId = "dl-$id"
        running[id] = processId
        val workDir = DownloadStorage.createWorkDirectory(this, id)

        val thumbnail = if (LinkParser.detectPlatform(url) == "YouTube") LinkMetadataFetcher.youtubeThumbnail(url) else ""
        DownloadStore.upsert(
            this,
            DownloadStore.Task(id, url, quality, STARTING_TITLE, 0, "queued", workDir.absolutePath, processId,
                thumbnailUrl = thumbnail)
        )
        thread(name = "dl-$id") { executeTask(id, url, quality, workDir, processId, false, vpnHint = vpnHint) }
    }

    private fun resume(id: String, vpnHint: Boolean = false) {
        val task = DownloadStore.get(this, id) ?: return
        if (task.status != "paused" && task.status != "failed") return
        val dir = File(task.workDir).apply { mkdirs() }
        // The wrapper starts a new Python process; a new ID also prevents a stale process
        // from removing the resumed process from its map when it finishes exiting.
        val processId = "dl-$id-${System.nanoTime()}"
        running[id] = processId
        DownloadStore.upsert(
            this,
            task.copy(
                status = "downloading",
                processId = processId,
                error = "",
                title = if (DownloadStore.isPlaceholderTitle(task.title)) STARTING_TITLE else task.title
            )
        )
        thread(name = "resume-$id") {
            executeTask(id, task.url, task.quality, dir, processId, true, task.progress, vpnHint = vpnHint)
        }
    }

    private fun pause(id: String) {
        val task = DownloadStore.get(this, id) ?: return
        val process = running[id] ?: task.processId
        generations.merge(id, 1) { a, b -> a + b }
        DownloadStore.upsert(this, task.copy(status = "paused", speed = "", eta = ""))
        runCatching { YoutubeDL.getInstance().destroyProcessById(process) }
        running.remove(id, process)
    }

    private fun executeTask(
        id: String,
        url: String,
        quality: String,
        workDir: File,
        processId: String,
        isResume: Boolean,
        previousProgress: Int = 0,
        vpnHint: Boolean = false
    ) {
        if (running[id] != processId) return
        val gen = generations.merge(id, 1) { a, b -> a + b } ?: 1
        fun current() = generations[id] == gen && running[id] == processId
        fun paused() = DownloadStore.get(this, id)?.status == "paused"
        var targetUrl = url
        val vpn = vpnHint || isVpnActive()
        val physicalAttempted = java.util.concurrent.atomic.AtomicBoolean(false)
        var lastAttempt: String? = null
        try {
            if (paused()) return
            val platform = LinkParser.detectPlatform(url)
            val videoId = if (platform == "YouTube") LinkMetadataFetcher.youtubeVideoId(url) else null
            if (isResume && platform == "YouTube") YoutubeResumeCache.migrateLegacyFiles(workDir, videoId)
            val prev = DownloadStore.get(this, id)
            // The only stage text the person sees before the transfer begins is "Starting…".
            updateTask(
                id,
                title = if (prev == null || DownloadStore.isPlaceholderTitle(prev.title)) STARTING_TITLE else prev.title,
                progress = if (isResume) previousProgress else 0,
                status = "downloading",
                downloadedBytes = prev?.downloadedBytes ?: 0L,
                totalBytes = prev?.totalBytes ?: 0L,
                error = ""
            )

            if (platform == "YouTube") {
                val thumbnail = LinkMetadataFetcher.youtubeThumbnail(url)
                if (thumbnail.isNotBlank() && prev?.thumbnailUrl.isNullOrBlank()) {
                    updateTask(id, thumbnailUrl = thumbnail)
                }
                // The thumbnail is known from the ID. Only a small oEmbed request is made for
                // the title; it runs alongside yt-dlp and never gates or retries the download.
                if (prev == null || DownloadStore.isPlaceholderTitle(prev.title)) {
                    thread(name = "youtube-meta-$id", isDaemon = true) {
                        val title = DownloadStore.cleanTitle(LinkMetadataFetcher.fetchYoutubeTitle(url))
                        if (title.isNotBlank() && !title.equals("YouTube", true) && current() && !paused()) {
                            synchronized(DownloadStore) {
                                val latest = DownloadStore.get(this, id)
                                if (latest != null && DownloadStore.isPlaceholderTitle(latest.title)) {
                                    updateTask(id, title = title)
                                }
                            }
                        }
                    }
                }
            }

            if (!YoutubeDLManager.ready && !YoutubeDLManager.init(this))
                throw IllegalStateException("Downloader engine could not be initialized")

            // Facebook's extractor already returns its title/thumbnail. A second page request
            // competes with extraction for the same connection and can delay the download.
            if (platform != "YouTube" && platform != "Facebook" && !isResume) {
                thread(name = "meta-$id", isDaemon = true) {
                    val meta = LinkMetadataFetcher.fetch(url)
                    val cleaned = DownloadStore.cleanTitle(meta.title)
                    val generic = cleaned.equals("facebook", true) || cleaned.equals("instagram", true) ||
                        cleaned.equals("youtube", true) || cleaned.equals("video", true)
                    if (meta.thumbnailUrl.isNotBlank() || (cleaned.isNotBlank() && !generic)) {
                        updateTask(id, title = cleaned.takeIf { it.isNotBlank() && !generic }, thumbnailUrl = meta.thumbnailUrl)
                    }
                }
            }

            // Token-free anonymous clients are primary, including on the full route. Cookies
            // are a fallback, never a prerequisite (also when a VPN is connected).
            val activeSet = if (platform == "YouTube") CookieStore.activeCustomNamePublic(this@DownloadService) else ""
            val hasCustomCookies = activeSet.isNotEmpty()
            val otherSets = if (platform == "YouTube")
                CookieStore.listCustomNames(this@DownloadService).filter { it != activeSet } else emptyList()

            val modeFile = File(workDir, MODE_FILE)
            val savedMode = if (isResume) runCatching { modeFile.readText().trim() }.getOrDefault("") else ""
            val savedRoute = if (isResume && platform == "YouTube") YoutubeResumeCache.readRoute(workDir) else null
            val infoRoute = if (isResume && platform == "YouTube") YoutubeResumeCache.infoRoute(workDir) else null
            fun validRoute(route: String?): Boolean = route != null &&
                (isNoCookiesAttempt(route) || CookieStore.cookiesFileFor(this, route) != null)
            val preferredRoute = when {
                validRoute(savedRoute) && (infoRoute == null || infoRoute == savedRoute) -> savedRoute
                validRoute(infoRoute) && YoutubeResumeCache.usable(workDir, videoId, infoRoute) != null -> infoRoute
                validRoute(savedRoute) -> savedRoute
                else -> null
            }
            var resumeInfo = if (preferredRoute != null) YoutubeResumeCache.usable(workDir, videoId, preferredRoute) else null
            val plan = when {
                platform != "YouTube" -> listOf("normal")
                savedMode == "full" -> listOf("full")
                // The fast route can be switched off from the settings file.
                !com.asghar.downloader.utils.RemoteConfig.feature(this, "fast_youtube", true) ->
                    listOf("full")
                else -> listOf("fast", "full")
            }

            var finished = false
            // The primary anonymous route is one token-free client. Android/iOS are a separate
            // fallback; yt-dlp otherwise requests every listed client sequentially before transfer.
            val supportsVision = versionSupportsVisionOs(YoutubeDLManager.runtimeVersion(this))
            val anonymousAttempts = if (supportsVision) listOf(NO_COOKIES, NO_COOKIES_WEBPAGE, NO_COOKIES_MOBILE)
                else listOf(NO_COOKIES, NO_COOKIES_WEBPAGE)
            val fastAttempts = (anonymousAttempts + (if (hasCustomCookies) listOf(activeSet, "") else listOf(""))).distinct()
            val fullAttempts = when {
                hasCustomCookies -> (anonymousAttempts + listOf(activeSet, "") + otherSets + NO_COOKIES_FALLBACK).distinct()
                else -> (anonymousAttempts + listOf("") + otherSets + NO_COOKIES_FALLBACK).distinct()
            }
            // A known-dead YouTube session is skipped; checks never block a download.
            // Facebook and other platforms must not start a background YouTube cookie probe.
            val deadSets = HashSet<String>()
            if (platform == "YouTube") {
                for (name in fastAttempts + fullAttempts) {
                    if (isNoCookiesAttempt(name)) continue
                    if (CookieStore.customSessionDead(this@DownloadService, name)) deadSets += name
                }
            }
            val fastAttemptsLive = fastAttempts.filter { it !in deadSets }
            val fullAttemptsLive = fullAttempts.filter { it !in deadSets }
            // Two attempts that would send exactly the same cookies are the
            // same attempt - for example when the built-in cookies were
            // removed, the built-in attempt and the no-cookie attempt both go
            // out without a cookie file. Such a duplicate is dropped, so the
            // download does not wait for a request that cannot work.
            fun sameCookies(a: String, b: String): Boolean {
                if (a == b) return true
                // Distinct anonymous clients must not be deduplicated as cookie sets.
                if (a == NO_COOKIES_FALLBACK || b == NO_COOKIES_FALLBACK) return false
                if (a == NO_COOKIES_RECOVERY || b == NO_COOKIES_RECOVERY) return false
                if (a == NO_COOKIES_WEBPAGE || b == NO_COOKIES_WEBPAGE) return false
                if (a == NO_COOKIES_MOBILE || b == NO_COOKIES_MOBILE) return false
                val fa = if (platform == "YouTube" && a != NO_COOKIES) CookieStore.cookiesFileFor(this, a) else null
                val fb = if (platform == "YouTube" && b != NO_COOKIES) CookieStore.cookiesFileFor(this, b) else null
                // Two different sets are never the same file.
                if (fa != null && fb != null) return fa.absolutePath == fb.absolutePath
                // A missing cookie file is equivalent to the primary anonymous attempt, not to the fallback.
                return fa == null && fb == null
            }
            fun withoutDuplicates(list: List<String>): List<String> {
                val result = mutableListOf<String>()
                for (name in list) {
                    if (result.any { sameCookies(it, name) }) continue
                    result.add(name)
                }
                return result
            }
            fun preferRoute(list: List<String>): List<String> {
                val route = preferredRoute ?: return list
                if (route in deadSets) return list
                return listOf(route) + list.filterNot { it == route }
            }
            val fastAttemptsFinal = preferRoute(withoutDuplicates(fastAttemptsLive))
            val fullAttemptsFinal = preferRoute(withoutDuplicates(fullAttemptsLive))
            var primaryRefused = false
            var recoveryAttempted = false
            val triedAnonymous = HashSet<String>()

            outer@ for ((index, mode) in plan.withIndex()) {
                if (!current()) return
                runCatching { modeFile.writeText(mode) }
                val cookieAttempts = (if (platform != "YouTube") listOf(NO_COOKIES) else if (mode == "fast") fastAttemptsFinal else fullAttemptsFinal).toMutableList()
                // Every cookie set of this route is known to be dead. Waiting for
                // requests that YouTube will refuse only delays the answer, so the
                // download is stopped right away with the reason.
                if (cookieAttempts.none { isNoCookiesAttempt(it) } && deadSets.isNotEmpty()) {
                    val allDead = cookieAttempts.isNotEmpty() && cookieAttempts.all { it in deadSets }
                    if (allDead) {
                        throw IllegalStateException(
                            if (deadSets.contains("")) "asghar_dead_builtin" else "asghar_dead_custom"
                        )
                    }
                }
                var cookieIndex = 0
                while (cookieIndex < cookieAttempts.size) {
                    if (!current()) return
                    val setToUse = cookieAttempts[cookieIndex++]
                    if (mode == "full" && setToUse == NO_COOKIES && primaryRefused) continue
                    if (mode == "full" && (setToUse == NO_COOKIES_WEBPAGE || setToUse == NO_COOKIES_MOBILE) && setToUse in triedAnonymous) continue
                    if (platform == "YouTube" && isNoCookiesAttempt(setToUse)) triedAnonymous += setToUse
                    lastAttempt = setToUse
                    if (setToUse == NO_COOKIES_RECOVERY) recoveryAttempted = true
                    if (platform == "YouTube" && !isNoCookiesAttempt(setToUse)) {
                        CookieStore.scheduleSessionCheck(this@DownloadService, setToUse)
                    }
                    val seed = DownloadStore.get(this, id)
                    val cachedForAttempt = if (setToUse == preferredRoute) resumeInfo else null
                    try {
                        runPass(
                            id, targetUrl, quality, workDir, processId, mode,
                            seed?.downloadedBytes ?: 0L, seed?.totalBytes ?: 0L,
                            { current() }, setToUse, cachedForAttempt, physicalAttempted
                        )
                        if (platform == "YouTube") YoutubeResumeCache.rememberRoute(workDir, setToUse, isNoCookiesAttempt(setToUse))
                        if (platform == "YouTube" && setToUse.isNotEmpty() && !isNoCookiesAttempt(setToUse)) {
                            CookieStore.cookiesFileFor(this@DownloadService, setToUse)?.let {
                                CookieSessionCheck.clearDead(this@DownloadService, it)
                            }
                        }
                        finished = true
                        break@outer
                    } catch (f: PassFailure) {
                        if (!current() || paused()) return
                        val msg = f.message.orEmpty().lowercase()
                        val forbidden = platform == "YouTube" && isYoutube403(msg)
                        val verification = platform == "YouTube" && !msg.contains("confirm your age") &&
                            (msg.contains("sign in to confirm") || msg.contains("not a bot") ||
                                msg.contains("captcha") || msg.contains("login_required"))
                        val noFormats = platform == "YouTube" && (msg.contains("requested format is not available") ||
                            msg.contains("no video formats") || msg.contains("no formats found") || msg.contains("no playable formats") ||
                            msg.contains("no formats available") || msg.contains("failed to extract any player response"))
                        if (setToUse == NO_COOKIES && (forbidden || verification || noFormats || msg.contains(TIMEOUT_MARK, true))) primaryRefused = true
                        val isRuntimeCorruption = !f.transferStarted && (
                            msg.contains("zipimport") || msg.contains("bad local file header") ||
                            msg.contains("zipimporterror") || msg.contains("can't find '__main__'")
                        )
                        if (platform == "YouTube" && !isRuntimeCorruption && (cachedForAttempt != null || forbidden || !f.transferStarted)) {
                            YoutubeResumeCache.clear(workDir)
                            resumeInfo = null
                        }
                        if (isRuntimeCorruption) {
                            Log.w(TAG, "Runtime archive corrupted ($msg); auto-restoring bundled engine and retrying pass immediately")
                            YoutubeDLManager.forceRestoreBundled(this@DownloadService)
                            try {
                                runPass(
                                    id, targetUrl, quality, workDir, processId, mode,
                                    seed?.downloadedBytes ?: 0L, seed?.totalBytes ?: 0L,
                                    { current() }, setToUse, cachedForAttempt, physicalAttempted
                                )
                                if (platform == "YouTube") YoutubeResumeCache.rememberRoute(workDir, setToUse, isNoCookiesAttempt(setToUse))
                                finished = true
                                break@outer
                            } catch (retryF: PassFailure) {
                                if (platform == "YouTube") YoutubeResumeCache.clear(workDir)
                                throw (retryF.cause as? Exception ?: retryF)
                            }
                        }
                        val isSessionRefusal = (msg.contains("sign in to confirm you're not a bot") ||
                            msg.contains("cookies have expired") ||
                            msg.contains("cookies are no longer valid")) && !msg.contains("account cookies")
                        if (platform == "YouTube" && !f.transferStarted && isSessionRefusal &&
                            setToUse.isNotEmpty() && !isNoCookiesAttempt(setToUse)) {
                            CookieStore.cookiesFileFor(this@DownloadService, setToUse)?.let {
                                CookieSessionCheck.recordDead(this@DownloadService, it)
                            }
                        }
                        // A 403 from the media URL is not proof that a cookie is bad or that
                        // the task is finished. Immediately try a token-free anonymous client,
                        // even when metadata (or a previous stream) has already arrived.
                        if ((forbidden || verification || noFormats || (platform == "YouTube" && isNoCookiesAttempt(setToUse) && msg.contains(TIMEOUT_MARK, true))) && !recoveryAttempted &&
                            setToUse != NO_COOKIES_RECOVERY && setToUse != NO_COOKIES_FALLBACK) {
                            recoveryAttempted = true
                            cookieAttempts.add(cookieIndex, NO_COOKIES_RECOVERY)
                        }
                        val preserve = f.transferStarted || (seed?.downloadedBytes ?: 0L) > 0L
                        if (!isResume && !preserve && !forbidden) {
                            workDir.listFiles()?.forEach { if (it.name != MODE_FILE && it.name != YoutubeResumeCache.ROUTE_FILE && it.name != YoutubeNetworkRoute.FILE) it.deleteRecursively() }
                        }
                        val moreCookieSets = cookieIndex < cookieAttempts.size && (!f.transferStarted || forbidden)
                        if (moreCookieSets) {
                            val nextName = cookieAttempts[cookieIndex]
                            updateTask(
                                id, progress = if (preserve) null else 0, status = "downloading",
                                downloadedBytes = if (preserve) null else 0L, totalBytes = if (preserve) null else 0L,
                                speed = "", eta = "", sizeLabel = if (preserve) null else "",
                                error = when {
                                    nextName == NO_COOKIES_RECOVERY -> "Trying another YouTube connection…"
                                    nextName == NO_COOKIES_WEBPAGE -> "Trying another YouTube connection…"
                                    nextName == NO_COOKIES_MOBILE -> "Trying another YouTube player…"
                                    nextName == NO_COOKIES_FALLBACK -> "Trying another connection without cookies…"
                                    nextName == NO_COOKIES -> "Connecting without cookies…"
                                    !vpn && activeSet.isEmpty() -> "Starting…"
                                    nextName.isEmpty() -> "Trying standard connection…"
                                    else -> "Trying the cookie set \"$nextName\"…"
                                }
                            )
                            continue
                        }
                        val canFallBack = index < plan.lastIndex && (!f.transferStarted || forbidden)
                        if (!canFallBack) throw (f.cause as? Exception ?: f)
                        val fallbackMsg = if (platform == "YouTube") fallbackNote(f.message) else "Reconnecting to server, please wait…"
                        updateTask(
                            id, progress = if (preserve) null else 0, status = "downloading",
                            downloadedBytes = if (preserve) null else 0L, totalBytes = if (preserve) null else 0L,
                            speed = "", eta = "", sizeLabel = if (preserve) null else "",
                            error = fallbackMsg
                        )
                        if (platform != "YouTube") {
                            try { Thread.sleep(1000) } catch (_: InterruptedException) {}
                        }
                        break
                    }
                }
            }
            if (!finished || !current() || paused()) return

            val files = workDir.listFiles()?.filter {
                it.isFile && !it.name.startsWith(".asghar_") && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") &&
                    !it.name.endsWith(".jpg", true) && !it.name.endsWith(".webp", true) &&
                    !it.name.endsWith(".png", true) && !it.name.endsWith(".json", true)
            }.orEmpty()
            val output = files.maxByOrNull { it.length() }
                ?: throw IllegalStateException("No downloaded file was produced")

            // Size and title are read BEFORE publishing: publishing moves the file out of the
            // work folder, which used to leave the size at 0 (so folders showed no MBs) and
            // sometimes left a status word such as "Merging" as the title.
            val finalSize = output.length()
            val stored = DownloadStore.get(this, id)?.title.orEmpty()
            val finalTitle = if (!DownloadStore.isPlaceholderTitle(stored)) DownloadStore.cleanTitle(stored) else ""
            val title = finalTitle.ifBlank {
                titleFromDownloadFile(output, targetUrl).ifBlank { "Downloaded video" }
            }
            // The saved file gets the same clean title as the app (no "106K views · 7.9K reactions |" prefix).
            var fileToPublish = output
            val cleanName = title.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), " ")
                .replace(Regex("\\s+"), " ").trim().take(150).trim('.', ' ')
            if (cleanName.isNotBlank()) {
                val ext = output.extension.ifBlank { "mp4" }
                var target = File(output.parentFile, "$cleanName.$ext")
                var n = 1
                while (target.exists() && target.absolutePath != output.absolutePath) {
                    target = File(output.parentFile, "$cleanName ($n).$ext"); n++
                }
                if (target.absolutePath != output.absolutePath && output.renameTo(target)) fileToPublish = target
            }
            val published = DownloadStorage.publishDownloadedFile(this, fileToPublish)
            updateTask(
                id, title = title, progress = 100, status = "completed",
                outputPath = published?.toString() ?: "",
                downloadedBytes = finalSize, totalBytes = finalSize,
                sizeLabel = DownloadStore.formatBytes(finalSize),
                speed = "", eta = "", error = ""
            )
        } catch (e: Exception) {
            if (current()) {
                val cur = DownloadStore.get(this, id)
                if (cur != null && cur.status != "paused") {
                    updateTask(id, status = "failed", speed = "", eta = "", error = friendlyError(e.message, targetUrl, lastAttempt))
                }
                runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
            }
        } finally {
            if (current()) {
                running.remove(id, processId)
                if (DownloadStore.get(this, id)?.status == "completed") {
                    DownloadStorage.deleteWorkDirectory(workDir)
                }
            }
            if (running.isEmpty()) stopSelf()
        }
    }

    /** The work filename is a stable YouTube ID, never a title shown to the user. */
    private fun titleFromDownloadFile(file: File, url: String): String {
        val youtube = LinkParser.detectPlatform(url) == "YouTube"
        val id = if (youtube) LinkMetadataFetcher.youtubeVideoId(url) else null
        if (id != null && file.name.startsWith("$id.")) return ""
        if (youtube && file.name.substringBefore('.').matches(Regex("[A-Za-z0-9_-]{11}"))) return ""
        return DownloadStore.titleFromFileName(file.name)
    }

    /** One yt-dlp run. Throws [PassFailure] on any failure (including a start timeout). */
    private fun runPass(
        id: String,
        url: String,
        quality: String,
        workDir: File,
        processId: String,
        mode: String,
        seedDownloaded: Long,
        seedTotal: Long,
        current: () -> Boolean,
        cookieSet: String = NO_COOKIES,
        resumeInfo: File? = null,
        physicalAttempted: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
        physicalRoute: YoutubeNetworkRoute.Route? = null
    ) {
        val platform = LinkParser.detectPlatform(url)
        // Android's default route is primary, including a VPN required by a carrier package.
        // A physical route is passed only by the bounded, explicit-refusal fallback below.
        var network = if (platform == "YouTube" && physicalRoute != null && isVpnActive()) physicalRoute else null
        if (platform == "YouTube") {
            if (!YoutubeNetworkRoute.prepare(workDir, network)) {
                Log.w(TAG, "Could not prepare optional VPN bypass; using Android's default connection")
                if (network != null) {
                    network = null
                    YoutubeNetworkRoute.prepare(workDir, null)
                }
            }
            if (resumeInfo == null) YoutubeResumeCache.beginInfo(workDir, cookieSet, isNoCookiesAttempt(cookieSet))
        }
        val request = buildRequest(url, quality, workDir, mode, cookieSet, resumeInfo, network != null)
        val tracker = StreamTracker(seedDownloaded, seedTotal, workDir.listFiles()?.toList().orEmpty())
        var lastUiUpdate = 0L
        val transferStarted = java.util.concurrent.atomic.AtomicBoolean(false)
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        val networkConfirmed = java.util.concurrent.atomic.AtomicBoolean(false)
        val legacyNetworkFailure = java.util.concurrent.atomic.AtomicBoolean(false)
        val lastError = java.util.concurrent.atomic.AtomicReference<String>("")
        var routeRemembered = false
        fun rememberWorkingRoute() {
            if (platform == "YouTube" && !routeRemembered) {
                routeRemembered = true
                YoutubeResumeCache.rememberRoute(workDir, cookieSet, isNoCookiesAttempt(cookieSet))
            }
        }

        // Ensure runtime archive is complete and valid before launching yt-dlp.
        synchronized(YoutubeDLManager.RUNTIME_LOCK) {
            val runtimeDir = File(File(noBackupFilesDir, "youtubedl-android"), "yt-dlp")
            val runtimeFile = File(runtimeDir, "yt-dlp")
            if (runtimeFile.exists() && !YoutubeDLManager.isUsableRuntime(runtimeFile)) {
                Log.w(TAG, "Runtime on disk looks incomplete before pass; restoring bundled yt-dlp")
                YoutubeDLManager.forceRestoreBundled(this)
            }
        }

        // The watchdog is stopped only by real bytes, never by title/thumbnail or Destination.
        //  - fast route: 12 s probe for one anonymous client.
        //  - full route: 30 s for fallback clients and JavaScript challenges.
        val limitMs = if (mode == "fast") 12_000L else 30_000L
        val beganAt = System.currentTimeMillis()
        thread(name = "watchdog-$id", isDaemon = true) {
            var noted = false
            while (!finished.get() && !transferStarted.get() && current()) {
                val waited = System.currentTimeMillis() - beganAt
                if (waited > limitMs) {
                    timedOut.set(true)
                    runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
                    break
                }
                if (!noted && waited > 10_000L) {
                    noted = true
                    if (DownloadStore.get(this@DownloadService, id)?.error.isNullOrBlank()) {
                        updateTask(id, error = startNote(url))
                    }
                }
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
            }
            if (transferStarted.get() && current()) {
                updateTask(id, error = "")
            }
        }

        try {
            YoutubeDL.getInstance().execute(request, processId) { _, _, line ->
                if (!current()) return@execute
                val text = line.orEmpty()
                var titleFromLine: String? = null
                var speedStr: String? = null
                var interesting = false

                if (text.isNotBlank()) {
                    val routeLine = text.trim()
                    if (routeLine.startsWith("ASGHAR_NETWORK:physical:")) {
                        networkConfirmed.set(true)
                        Log.i(TAG, "yt-dlp $routeLine")
                    } else if (routeLine.startsWith("ASGHAR_NETWORK:fallback:") || routeLine.startsWith("ASGHAR_NETWORK:failed:")) {
                        physicalAttempted.set(true)
                        if (routeLine.startsWith("ASGHAR_NETWORK:failed:")) legacyNetworkFailure.set(true)
                        Log.w(TAG, "Optional VPN bypass unavailable; yt-dlp uses Android's default route: $routeLine")
                    }
                    if (!routeLine.startsWith("ASGHAR_NETWORK:") && (text.contains("ERROR:", true) || text.contains("unable to download video data", true) ||
                        (text.contains("HTTP Error 403", true) && !text.contains("WARNING:", true)))) {
                        lastError.set(text.trim())
                    }
                    INFO_RE.find(text)?.let { info ->
                        fun size(v: String) = v.trim().toDoubleOrNull()?.toLong() ?: 0L
                        val single = size(info.groupValues[1])
                        val first = size(info.groupValues[2])
                        val second = size(info.groupValues[3])
                        val duration = info.groupValues[4].trim().toDoubleOrNull() ?: 0.0
                        val totalTbr = info.groupValues[5].trim().toDoubleOrNull() ?: 0.0
                        val tbr0 = info.groupValues[6].trim().toDoubleOrNull() ?: 0.0
                        val tbr1 = info.groupValues[7].trim().toDoubleOrNull() ?: 0.0
                        val approxSecond = size(info.groupValues[8])
                        val thumb = info.groupValues[9].trim()
                        val infoTitle = DownloadStore.cleanTitle(info.groupValues[10])
                            .takeUnless { it.equals("NA", true) || it.equals("None", true) }.orEmpty()

                        // Exact combined total is used ONLY when exact sizes are reported by the manifest.
                        // For YouTube DASH streams, exact Content-Length is fetched per-stream over HTTP,
                        // avoiding 2x-3x inflated sizes from nominal manifest bitrates.
                        val exactTotal = when {
                            first > 0L && second > 0L -> first + second
                            single > 0L -> single
                            else -> 0L
                        }
                        val isMulti = tbr1 > 0.0 || approxSecond > 0L || (first > 0L && second > 0L)
                        val secondEst = when {
                            second > 0L -> second
                            approxSecond > 0L -> approxSecond
                            duration > 0.0 && tbr1 > 0.0 -> ((tbr1 * 1000.0 / 8.0) * duration).toLong()
                            isMulti && duration > 0.0 -> (16_000.0 * duration).toLong() // 128 kbps audio fallback
                            else -> 0L
                        }

                        if (exactTotal > 0L) tracker.exactTotal = exactTotal
                        tracker.isMultiStream = isMulti
                        tracker.secondStreamEstimate = secondEst
                        // Metadata is useful to display, but it is not proof of a transfer.
                        // Keep the watchdog and 403 recovery active until actual bytes arrive.
                        updateTask(
                            id,
                            title = infoTitle.takeIf { it.isNotBlank() && !DownloadStore.isPlaceholderTitle(it) },
                            thumbnailUrl = smallThumbnail(thumb)
                        )
                    }
                    DESTINATION_RE.find(text)?.groupValues?.getOrNull(1)?.let { dest ->
                        val file = File(dest.trim().trim('"'))
                        tracker.startStream(file.name)
                        titleFromDownloadFile(file, url).takeIf { it.isNotBlank() }?.let { titleFromLine = it }
                        interesting = true
                    }
                    MERGE_RE.find(text)?.groupValues?.getOrNull(1)?.let { merged ->
                        titleFromDownloadFile(File(merged), url).takeIf { it.isNotBlank() }?.let { titleFromLine = it }
                    }
                    ALREADY_RE.find(text)?.groupValues?.getOrNull(1)?.let { done ->
                        val file = File(done.trim().trim('"').let { if (it.startsWith("/")) it else File(workDir, it).absolutePath })
                        tracker.markComplete(file.name, file.length())
                        if (tracker.hasNewBytes(file.name, file.length())) {
                            transferStarted.set(true)
                            rememberWorkingRoute()
                        }
                        interesting = true
                    }
                    if (text.contains("ASGHAR_PROGRESS:")) {
                        val payload = text.substringAfter("ASGHAR_PROGRESS:").trim()
                        val parts = payload.split("|")
                        if (parts.isNotEmpty()) {
                            val downloaded = parts[0].trim().toDoubleOrNull()?.toLong() ?: 0L
                            val streamTotal = parts.getOrNull(1)?.trim()?.toDoubleOrNull()?.toLong() ?: 0L
                            val streamEst = parts.getOrNull(2)?.trim()?.toDoubleOrNull()?.toLong() ?: 0L
                            val total = if (streamTotal > 0L) streamTotal else streamEst
                            val rate = parts.getOrNull(3)?.trim()?.toDoubleOrNull() ?: 0.0
                            val fileName = if (parts.size >= 6) {
                                parts.subList(5, parts.size).joinToString("|").trim().takeIf { it.isNotBlank() && it != "NA" }?.let { File(it).name }
                            } else null

                            if (tracker.hasNewBytes(fileName, downloaded)) {
                                transferStarted.set(true)
                                rememberWorkingRoute()
                            }
                            if (downloaded > 0L) {
                                tracker.update(fileName, downloaded, total)
                                speedStr = if (rate > 0.0) "${DownloadStore.formatBytes(rate.toLong())}/s" else ""
                                interesting = true
                            }
                        }
                    }
                    if (!interesting) {
                        // Fallback for builds that still print the normal "[download]  x% of y" line.
                        PROGRESS_RE.matcher(text).takeIf { it.find() }?.let { m ->
                            val value = m.group(2)?.toDoubleOrNull()
                            val unit = m.group(3)
                            if (value != null && unit != null) tracker.setStreamTotal(unitToBytes(value, unit))
                            val speedVal = m.group(4)?.toDoubleOrNull()
                            val speedUnit = m.group(5)
                            if (speedVal != null && speedUnit != null) speedStr = String.format("%.1f%s/s", speedVal, speedUnit)
                            val percent = m.group(1)?.toDoubleOrNull() ?: 0.0
                            if (percent > 0.0) {
                                transferStarted.set(true)
                                rememberWorkingRoute()
                            }
                            interesting = true
                        }
                    }
                }
                if (!interesting) return@execute

                val now = System.currentTimeMillis()
                if (now - lastUiUpdate < 350L && titleFromLine == null) return@execute
                lastUiUpdate = now

                val cur = DownloadStore.get(this, id) ?: return@execute
                if (cur.status == "paused") return@execute

                val downloaded = tracker.downloaded
                val total = if (downloaded > 0L) tracker.total else 0L
                val speed = speedStr ?: cur.speed
                // Progress is derived from real bytes (the library's own percentage is not
                // reliable with a custom progress template and restarts for every stream).
                val pct = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 99) else cur.progress
                val eta = if (total > downloaded && speed.isNotBlank()) {
                    val bytesPerSec = speedToBytes(speed)
                    if (bytesPerSec > 0) DownloadStore.formatEta(((total - downloaded) / bytesPerSec).toInt()) else ""
                } else ""
                updateTask(
                    id,
                    title = titleFromLine?.takeIf { DownloadStore.isPlaceholderTitle(cur.title) },
                    progress = if (total > 0L) pct else cur.progress,
                    status = "downloading",
                    downloadedBytes = downloaded,
                    totalBytes = total,
                    speed = speed,
                    eta = eta,
                    sizeLabel = if (total > 0) DownloadStore.formatBytes(total) else cur.sizeLabel,
                    error = if (transferStarted.get()) "" else null
                )
            }
        } catch (e: Exception) {
            if (timedOut.get()) lastError.compareAndSet("", TIMEOUT_MARK)
            val detail = lastError.get()
            val failure = if (detail.isNotBlank() && !e.message.orEmpty().contains(detail))
                IllegalStateException("${e.message.orEmpty()}\n$detail".trim(), e) else e
            if (network != null && legacyNetworkFailure.get() && !transferStarted.get() && current()) {
                finished.set(true)
                Log.w(TAG, "Old optional VPN plugin exited; retrying on Android's default connection")
                return runPass(id, url, quality, workDir, processId, mode, seedDownloaded, seedTotal,
                    current, cookieSet, resumeInfo, physicalAttempted)
            }
            if (network != null && networkConfirmed.get()) {
                Log.w(TAG, "Optional physical fallback did not complete; Android's VPN/default route remains primary")
            }
            // A VPN can be the only way to use a carrier's restricted package. Never
            // bypass it for DNS/timeout errors, or after a transfer has started. Only
            // try a physical route once, after the full/default route got an explicit
            // YouTube refusal, and never when Android reports an explicit proxy.
            if (network == null && platform == "YouTube" && mode == "full" && isVpnActive() &&
                !transferStarted.get() && seedDownloaded == 0L && !physicalAttempted.get() &&
                isExplicitYoutubeRefusal(failure.message) && YoutubeNetworkRoute.defaultProxy(this) == null && current()) {
                val fallback = YoutubeNetworkRoute.select(this)
                if (fallback != null && physicalAttempted.compareAndSet(false, true)) {
                    finished.set(true)
                    Log.w(TAG, "VPN/default route was explicitly refused by YouTube; trying one optional physical route")
                    try {
                        return runPass(id, url, quality, workDir, processId, mode, seedDownloaded, seedTotal,
                            current, cookieSet, resumeInfo, physicalAttempted, fallback)
                    } catch (physicalFailure: PassFailure) {
                        val detail = physicalFailure.message.orEmpty().lowercase()
                        val runtimeCorruption = detail.contains("zipimport") || detail.contains("bad local file header") ||
                            detail.contains("can't find '__main__'")
                        if (physicalFailure.transferStarted || runtimeCorruption) throw physicalFailure
                        // The VPN/default failure is the relevant one if the carrier's
                        // physical connection is unavailable without that VPN.
                        throw PassFailure(false, failure)
                    }
                }
            }
            if (timedOut.get()) throw PassFailure(transferStarted.get(), IllegalStateException(TIMEOUT_MARK, failure))
            throw PassFailure(transferStarted.get(), failure)
        } finally {
            finished.set(true)
            if (transferStarted.get()) rememberWorkingRoute()
        }
    }

    /** YouTube's default thumbnail is a big maxres image; the small one looks the same in the list and costs ~10 KB. */
    private fun smallThumbnail(raw: String): String? {
        val t = raw.trim()
        if (!t.startsWith("http")) return null
        return if (t.contains("ytimg.com"))
            t.replace("/vi_webp/", "/vi/").replace(Regex("""/[A-Za-z0-9_]+\.(?:jpg|webp)(?:\?.*)?$"""), "/mqdefault.jpg")
        else t
    }

    /** True only while a VPN connection is really active on this phone. */
    private fun isVpnActive(): Boolean = isVpnConnected(this)

    /** A VPN never blocks use of the normal Android connection. */
    private fun startNote(url: String): String =
        if (LinkParser.detectPlatform(url) == "YouTube") "Preparing video streams, please wait…"
        else "Connecting to server, please wait…"

    /** Shown while the full route is running after the quick route was not accepted. */
    private fun fallbackNote(raw: String?): String {
        val l = raw.orEmpty().lowercase()
        val why = when {
            l.contains("asghar_timeout") -> "no quick answer from YouTube"
            isYoutube403(l) -> "the first stream was refused"
            l.contains("sign in") || l.contains("not a bot") -> "YouTube asked for verification"
            l.contains("requested format is not available") || l.contains("no formats") -> "no playable stream was returned"
            l.contains("unsupported client") -> "this connection did not offer this quality"
            else -> "YouTube did not accept it"
        }
        return "Preparing video stream ($why)…"
    }

    /** One token-free anonymous client is primary; Android/iOS and authenticated clients are separate fallbacks. */
    private fun youtubeExtractorArgs(fast: Boolean, cookieSet: String, cookieFile: File?): String {
        if (cookieSet == NO_COOKIES_RECOVERY) {
            // iOS Producer is a distinct token-free, JS-less client; older runtimes lacked it.
            return if (versionSupportsIosProducer(YoutubeDLManager.runtimeVersion(this))) RECOVERY_YOUTUBE_EXTRACTOR_ARGS
                else LEGACY_RECOVERY_YOUTUBE_EXTRACTOR_ARGS
        }
        if (cookieSet == NO_COOKIES_WEBPAGE) {
            return if (versionSupportsVisionOs(YoutubeDLManager.runtimeVersion(this))) WEBPAGE_YOUTUBE_EXTRACTOR_ARGS
                else LEGACY_RECOVERY_YOUTUBE_EXTRACTOR_ARGS
        }
        if (cookieSet == NO_COOKIES_MOBILE) return MOBILE_YOUTUBE_EXTRACTOR_ARGS
        if (cookieSet == NO_COOKIES_FALLBACK) {
            // The final anonymous fallback keeps the webpage/configs for the web client.
            return "youtube:player_client=$LEGACY_YOUTUBE_CLIENTS;player_skip=initial_data;formats=missing_pot"
        }
        if (cookieFile != null) {
            // The bundled yt-dlp filters android/ios when signed-in cookies are detected.
            // Use cookie-capable clients here instead; retain the webpage for signed-in state.
            val skip = if (fast) "configs,initial_data" else "initial_data"
            return "youtube:player_client=$COOKIE_YOUTUBE_CLIENTS;player_skip=$skip;formats=missing_pot"
        }
        if (versionSupportsVisionOs(YoutubeDLManager.runtimeVersion(this))) return PRIMARY_YOUTUBE_EXTRACTOR_ARGS
        return MOBILE_YOUTUBE_EXTRACTOR_ARGS
    }

    /** True when the given yt-dlp release (e.g. "2026.12.02") is new enough to know "visionos". */
    private fun versionSupportsVisionOs(version: String): Boolean {
        val parts = version.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size < 2) return false
        val year = parts[0]
        val month = parts[1]
        return year > 2026 || (year == 2026 && month >= 1)
    }

    /** The token-free iOS Producer client is present in the bundled December release. */
    private fun versionSupportsIosProducer(version: String): Boolean {
        val parts = version.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size < 2) return false
        val year = parts[0]
        val month = parts[1]
        return year > 2026 || (year == 2026 && month >= 12)
    }

    private fun buildRequest(
        url: String,
        quality: String,
        workDir: File,
        mode: String = "normal",
        cookieSet: String = NO_COOKIES,
        resumeInfo: File? = null,
        physical: Boolean = false
    ): YoutubeDLRequest {
        val request = if (resumeInfo != null) YoutubeDLRequest(emptyList()) else YoutubeDLRequest(url)
        val fast = mode == "fast"
        val h = when (quality) {
            "4k" -> 2160; "1080p" -> 1080; "720p" -> 720;
            "480p" -> 480; "360p" -> 360; "240p" -> 240; else -> 720
        }
        val platform = LinkParser.detectPlatform(url)
        // Named/empty cookie sets are fallbacks; all anonymous attempts never read a cookie file.
        val cookieFile = if (platform == "YouTube" && !isNoCookiesAttempt(cookieSet)) {
            CookieStore.cookiesFileFor(this, cookieSet)
        } else null
        when (quality) {
            "mp3" -> {
                // The MP3 conversion needs FFmpeg. The app carries a small
                // FFmpeg (it replaces the 34 MB one of the library) and it is
                // checked once when the app starts.
                //
                // The download is NOT stopped here. The check only says that the
                // program did not answer; yt-dlp may still be able to do the job
                // (it runs the program with its own environment). When it
                // really cannot, yt-dlp prints the real reason and that reason
                // is shown, which is much more useful than a message that
                // guesses why it failed.
                // Audio-only download.
                // Root cause of the old "postprocessing audio codec" error: the format string was plain
                // "ba/b". "ba" can resolve to a VIDEO-ONLY stream on some sites (Facebook serves the
                // sound as a separate stream, but a plain "b" fallback can be the silent video), so the
                // FFmpegExtractAudio post-processor found NO audio track and failed with
                // "unable to obtain file audio codec with ffprobe".
                // "ba[acodec!=none]" makes sure only a real audio stream is picked, and the m4a (AAC)
                // variant is preferred because the bundled FFmpeg can decode/convert it reliably.
                // This mirrors yt-dlp's own "mp3" preset (ba[acodec^=mp3]/ba/b) but works for every
                // platform, because most sites have no native MP3 stream at all.
                request.addOption(
                    "-f",
                    "ba[acodec!=none][ext=m4a]/ba[acodec!=none]/b[acodec!=none]/ba/b"
                )
                request.addOption("-x")
                request.addOption("--audio-format", "mp3")
                request.addOption("--audio-quality", "0")
                // The sound of the file has to be the sound of the video.
                //
                // FFmpeg keeps the rate of the source when no rate is asked
                // for, and both 44100 Hz and 48000 Hz are rates that MP3 can
                // hold. So the sound is not resampled and the voice stays
                // the voice of the video.
                //
                // Nothing is asked of FFmpeg here. Every extra word (a
                // rate, a number of channels) would change the sound of the
                // voice, and the point of this change is that the voice
                // stays the voice of the video.
                //
                // The best quality of the MP3 encoder is used above, so the
                // sound is not made smaller than it was.
                // Keep only the audio track and transcode when the source codec cannot be copied
                // into an MP3 container. "--audio-selector" does not exist in yt-dlp, so the video
                // track is removed by the extract-audio post-processor itself ("-vn").
            }
            else -> {
                when (platform) {
                    "YouTube" -> {
                        // HD is normally separate video/audio. Pick those first and let FFmpeg mux them.
                        // The explicit height fallback and final best are kept for restricted/unknown formats.
                        val selector = when (h) {
                            2160 -> "bestvideo[height<=2160]+bestaudio/best[height<=2160]/best"
                            1080 -> "bestvideo[height<=1080]+bestaudio/best[height<=1080]/best"
                            720 -> "bestvideo[height<=720]+bestaudio/best[height<=720]/best"
                            480 -> "bestvideo[height<=480]+bestaudio/best[height<=480]/best"
                            360 -> "bestvideo[height<=360]+bestaudio/best[height<=360]/best"
                            240 -> "bestvideo[height<=240]+bestaudio/best[height<=240]/best"
                            else -> "bestvideo[height<=720]+bestaudio/best[height<=720]/best"
                        }
                        request.addOption("-f", selector)
                        request.addOption("-S", "res:$h,vcodec:h264,acodec:aac,ext:mp4:m4a")
                    }
                    "Facebook" -> {
                        // Prefer HTTP progressive formats (the extractor may expose DASH as well).
                        // The bundled extractor does not implement no_dash; protocol sorting also
                        // prioritizes direct https/http over a DASH manifest when both are available.
                        request.addOption("-f", "best[protocol^=http]/best")
                        request.addOption("-S", "proto,quality,res:$h,ext:mp4:m4a,vcodec:h264,acodec:aac")
                    }
                    else -> {
                        // Instagram / TikTok / others: standard MP4 (H.264 + AAC) capped at height $h.
                        request.addOption(
                            "-f",
                            "b[height<=$h][ext=mp4][vcodec^=avc1][acodec!=none]/" +
                                "b[height<=$h][ext=mp4][acodec!=none]/" +
                                "bv*[height<=$h][ext=mp4][vcodec^=avc1]+ba[ext=m4a]/" +
                                "bv*[height<=$h][ext=mp4]+ba[ext=m4a]/" +
                                "b[height<=$h][vcodec!=none][acodec!=none]/" +
                                "bv[height<=$h][vcodec!=none]+ba[acodec!=none]/" +
                                "b[height<=$h]/b"
                        )
                        request.addOption("-S", "res:$h,ext:mp4:m4a,vcodec:h264,acodec:aac")
                    }
                }
            }
        }
        request.addOption("--no-playlist")
        // yt-dlp prints "Your yt-dlp version (...) is older than 90 days!" on every run when
        // it thinks it can update itself. That warning showed up as a confusing message in
        // the app, and checking for an update costs an extra network request per download.
        // The engine is kept current by the in-app update button instead.
        request.addOption("--no-update")
        request.addOption("--cache-dir", File(filesDir, "ytdlp-cache").apply { mkdirs() }.absolutePath)
        request.addOption("--newline")
        request.addOption("--no-colors")
        request.addOption("--continue")
        request.addOption("--no-overwrites")
        request.addOption("--no-mtime")
        if (platform != "YouTube") {
            request.addOption("--no-warnings")
            // Fast responsive timeouts for social networks (stable over mobile/VPN)
            request.addOption("--retries", "3")
            request.addOption("--fragment-retries", "3")
            request.addOption("--socket-timeout", "15")
            request.addOption("--add-header", "Accept-Language:en-US,en;q=0.9")
        } else if (fast) {
            // The fast route must answer quickly, so it does not retry inside
            // yt-dlp. When it is refused the app itself moves on to the next
            // cookie set and then to the full route, which is far more useful
            // than yt-dlp silently retrying the same refused request (that was
            // the wasted data and the long wait).
            request.addOption("--retries", "3")
            request.addOption("--fragment-retries", "5")
            request.addOption("--socket-timeout", "6")
            // The app retries with a different route; repeating a slow client here wastes time.
            request.addOption("--extractor-retries", "0")
        } else {
            request.addOption("--retries", "3")
            request.addOption("--fragment-retries", "5")
            request.addOption("--socket-timeout", "12")
            request.addOption("--extractor-retries", "1")
        }
        request.addOption("--concurrent-fragments", "4")
        if (quality != "mp3") {
            // "mp4/mkv" instead of plain "mp4":
            // yt-dlp's get_compatible_ext() only allows mkv as a fallback when mkv is listed in the
            // preferences. With a plain "mp4" preference a webm/vp9+opus pair (very common on
            // Facebook / Instagram) was forced into an MP4 container, and the FFmpeg merger then
            // produced a file without a usable audio track (or failed outright).
            // With "mp4/mkv" the merge uses MP4 when the codecs fit and falls back to MKV when they
            // do not — the download always keeps its audio.
            request.addOption("--merge-output-format", "mp4/mkv")
        }
        if (platform == "YouTube") {
            request.addOption("--extractor-args", youtubeExtractorArgs(fast, cookieSet, cookieFile))
            // Honor Android's default route, including a VPN/proxy required by a carrier
            // package. Clear inherited proxies only for the explicit physical fallback.
            if (physical) request.addOption("--proxy=")
            else YoutubeNetworkRoute.defaultProxy(this)?.let { request.addOption("--proxy", it) }
            request.addOption("--no-check-formats")
            cookieFile?.let { file -> request.addOption("--cookies", file.absolutePath) }
            if (isNoCookiesAttempt(cookieSet)) request.addOption("--no-cookies")
            if (resumeInfo != null) request.addOption("--load-info-json", resumeInfo.absolutePath)
            val pluginDir = YoutubeDLManager.pluginDirectory(this)
            if (pluginDir != null) {
                request.addOption("--plugin-dirs", pluginDir.absolutePath)
                val cacheArg = if (resumeInfo == null) ";cache=${YoutubeResumeCache.infoFile(workDir).absolutePath}" else ""
                request.addOption("--use-postprocessor", "AsgharNoAdWait:when=pre_process$cacheArg")
            } else {
                Log.w(TAG, "Optional YouTube plugin unavailable; continuing with Android's default connection")
            }
            request.addOption("--add-header", "Accept-Language:en-US,en;q=0.9")
            request.addOption("--no-check-certificates")
            // youtubedl-android already appends --js-runtimes quickjs:<path-to-libqjs.so>.
            // Do not add it again here: duplicate options slow down the runtime.
        } else if (platform == "Facebook") {
            request.addOption("--extractor-args", "facebook:no_dash=1")
        }
        // Real sizes are announced once, before any data is downloaded (stable total, title, thumbnail).
        request.addOption("--no-quiet")
        request.addOption(
            "--print",
            "before_dl:ASGHAR_INFO:%(filesize,filesize_approx)s|%(requested_formats.0.filesize,requested_formats.0.filesize_approx)s|%(requested_formats.1.filesize,requested_formats.1.filesize_approx)s|%(duration)s|%(tbr)s|%(requested_formats.0.tbr)s|%(requested_formats.1.tbr)s|%(requested_formats.1.filesize_approx)s|%(thumbnail)s|%(title)s"
        )
        // Emit exact byte counters so the UI never fabricates MB values from %.
        request.addOption(
            "--progress-template",
            "download:ASGHAR_PROGRESS:%(progress.downloaded_bytes)s|%(progress.total_bytes)s|%(progress.total_bytes_estimate)s|%(progress.speed)s|%(progress.eta)s|%(progress.filename)s"
        )
        if (platform == "YouTube") {
            // A title can change between routes; the video ID keeps .part/.f137 files resumable.
            request.addOption("-o", "${workDir.absolutePath}/%(id)s.%(ext)s")
        } else {
            request.addOption("-o", "${workDir.absolutePath}/%(title).200B.%(ext)s")
        }
        return request
    }

    /** Extracts the real, clean error message from yt-dlp output, stripping internal paths and tags. */
    private fun extractRealDetail(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val line = raw.lines()
            .map { it.trim() }
            .filter { it.startsWith("ERROR:", ignoreCase = true) || it.contains("error:", ignoreCase = true) }
            .lastOrNull() ?: raw.lines().map { it.trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
        return line
            .replace(Regex("^ERROR:\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\[[a-zA-Z0-9_:-]+\\]\\s*"), "")
            .replace(Regex("/data/(?:app|user)/[^\\s]+"), "")
            .replace(Regex("\\(caused by.*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""[\r\n]"""), " ")
            .trim()
            .take(160)
    }

    /** Turns raw yt-dlp errors into a short message that tells the person what to do. */
    private fun friendlyError(raw: String?, url: String, lastRoute: String? = null): String {
        val msg = raw?.replace('\n', ' ')?.replace('\r', ' ')?.trim().orEmpty()
        val l = msg.lowercase()
        val youtube = LinkParser.detectPlatform(url) == "YouTube"
        val anonymous = youtube && lastRoute != null && isNoCookiesAttempt(lastRoute)
        val hasCookies = youtube && CookieStore.hasCookies(this)
        val ownCookies = youtube && CookieStore.hasUserSavedCookies(this)
        // The name of the custom set that is in use, so the message can be specific.
        val setName = if (youtube) CookieStore.activeCustomNamePublic(this) else ""
        val realDetail = extractRealDetail(raw)
        return when {
            l.contains("unable to download webpage") && (l.contains("302") || l.contains("redirect loop")) ->
                if (realDetail.isNotBlank()) realDetail
                else "The site sent a redirect loop (HTTP 302). The link may be private or restricted."
            l.contains("unable to download webpage") && l.contains("403") ->
                if (realDetail.isNotBlank()) realDetail
                else "The site refused the request (HTTP 403). The video may be restricted or private."
            l.contains("unable to download webpage") && l.contains("404") ->
                if (realDetail.isNotBlank()) realDetail
                else "The page was not found (HTTP 404). The link may be wrong or the post may be private."
            l.contains("unable to download webpage") ->
                if (realDetail.isNotBlank()) realDetail
                else "The page could not be opened. Check the link or try again."
            l.contains("asghar_dead_builtin") ->
                "The built-in cookies are no longer accepted by YouTube - that sign-in session has ended." +
                    " Add your own cookies in YouTube Sign-in (fresh export), then retry."
            l.contains("asghar_dead_custom") ->
                "Your cookie set \"$setName\" is no longer accepted by YouTube - that sign-in session has ended." +
                    " Export fresh cookies in YouTube Sign-in, then retry."
            (l.contains("can't find '__main__'") || l.contains("no module named '__main__'") || l.contains("cannot find '__main__'")) || l.contains("libpython.so") || l.contains("zipimport") || l.contains("bad local file header") || l.contains("zipimporterror") ->
                "Downloader engine setup failed. Update the engine and try again."
            l.contains("yt-dlp version") && l.contains("warning") && !l.contains("error") ->
                "The download engine is outdated. Open Downloads and tap the update button, then retry."
            l.contains("asghar_timeout") ->
                if (anonymous) "YouTube did not respond. Tap Retry to try again."
                else if (youtube && CookieStore.activeCustomExpired(this))
                    "Could not start: your cookies \"$setName\" have expired. Export fresh cookies in YouTube Sign-in."
                else if (youtube && CookieStore.defaultSessionDead(this))
                    "Could not start: the built-in cookies are no longer accepted by YouTube. Add your own cookies in YouTube Sign-in (fresh export), then retry."
                else if (youtube && !hasCookies) "Could not start: YouTube did not respond. Tap Retry to try again."
                else if (youtube && ownCookies)
                    "Could not start: YouTube did not respond in time. Your cookies \"$setName\" may be blocked - try another set or refresh them in YouTube Sign-in."
                else if (youtube)
                    "Could not start: YouTube did not respond in time. The built-in cookies may be blocked - add your own cookies in YouTube Sign-in, then retry."
                else "Could not start: the site did not respond in time. Tap Retry."
            youtube && (l.contains("cookies are no longer valid") || l.contains("cookies have expired") ||
                l.contains("account cookies")) ->
                if (ownCookies) "Your cookies \"$setName\" are expired (YouTube rotated them). Export fresh cookies from a private/incognito window, close it, then save them again."
                else "The built-in cookies have expired. Add your own cookies in YouTube Sign-in, then retry."
            youtube && !l.contains("confirm your age") && (l.contains("sign in to confirm you") || l.contains("not a bot") ||
                l.contains("login_required") || l.contains("this video requires login")) ->
                when {
                    anonymous -> "YouTube asked for verification on the last no-cookie connection. Tap Retry to try again."
                    !hasCookies -> "YouTube asked for verification and no cookies are added. Add cookies in YouTube Sign-in, then retry."
                    ownCookies -> "YouTube rejected your cookies \"$setName\" (expired, blocked or signed out). Export fresh cookies from a private/incognito window and save them again."
                    else -> "The built-in cookies are blocked or expired. Add your own cookies in YouTube Sign-in, then retry."
                }
            l.contains("netscape format") || l.contains("cookies file") || l.contains("cookiejar") ||
                l.contains("invalid cookie") || l.contains("failed to load cookies") ->
                "Cookies format is invalid. Open YouTube Sign-in, clear and paste cookies again (Netscape format)."
            youtube && l.contains("confirm your age") ->
                if (hasCookies) "This video is age-restricted. Add cookies from a signed-in adult account."
                else "This video is age-restricted. Add cookies from a signed-in account first."
            l.contains("private video") -> "This video is private."
            l.contains("members-only") || l.contains("join this channel") -> "This video is for channel members only."
            l.contains("playback on other websites has been disabled") || l.contains("embedding has been disabled") ->
                "Playback on other websites is disabled by the video owner. Clear cookies in YouTube Sign-in to download it directly."
            l.contains("video unavailable") || (l.contains("is not available") && !l.contains("format")) ->
                if (hasCookies) "This video is unavailable with these cookies (region restriction or embedding disabled). Clear cookies in YouTube Sign-in to download directly."
                else "This video is unavailable (removed or blocked in your region)."
            l.contains("requested format is not available") || l.contains("no playable formats") ||
                l.contains("no formats found") || l.contains("no video formats") || l.contains("no formats available") ->
                if (youtube) "YouTube did not return a playable stream for this quality. Try another quality or connection."
                else "No playable stream was returned. Try another quality and retry."
            // Audio extraction / muxing problems (the "postprocessing audio codec" error).
            l.contains("unable to obtain file audio codec") ->
                "No audio track could be read from this video. Try a different quality, or download the video instead of the audio."
            l.contains("audio conversion failed") || l.contains("audio conversion") ->
                "The audio could not be converted to MP3. Try a different quality and retry."
            l.contains("ffmpeg") && (l.contains("not found") || l.contains("postprocessing")) ->
                "The audio converter (FFmpeg) could not run on this phone, so the MP3 could not be made. " +
                    "Download the video instead, or reinstall the app from the Downloads screen."
            l.contains("ffmpeg") && (l.contains("permission") || l.contains("exec") || l.contains("enoexec")) ->
                "The audio converter (FFmpeg) could not be started on this phone. " +
                    "Download the video instead, or reinstall the app from the Downloads screen."
            l.contains("merging formats into") && (l.contains("error") || l.contains("invalid")) ->
                "The video and audio streams could not be combined. Try another quality and retry."
            l.contains("could not write header") || l.contains("muxer") ->
                "The video and audio streams could not be combined. Try another quality and retry."
            l.contains("http error 403") || l.contains("forbidden") ->
                if (youtube && l.contains("unable to download video data") && realDetail.isNotBlank()) realDetail
                else if (anonymous) "YouTube refused this connection (HTTP 403). Tap Retry to try again."
                else if (youtube && ownCookies && l.contains("cookies")) "The site refused the download (403). Your cookies \"$setName\" may be blocked - add a fresh set in YouTube Sign-in and retry."
                else if (realDetail.isNotBlank()) realDetail
                else "The site refused the download (403). The link may be private or expired."
            l.contains("http error 429") || l.contains("too many requests") ->
                if (realDetail.isNotBlank()) realDetail
                else "Too many requests from this site. Wait a moment and retry."
            l.contains("no space left") -> "Not enough storage space on the phone."
            l.contains("unable to resolve host") || l.contains("name resolution") ||
                l.contains("network is unreachable") || l.contains("connection reset") || l.contains("urlopen error") ->
                if (realDetail.isNotBlank()) realDetail
                else "Connection problem. Check your internet connection and retry."
            l.contains("timed out") ->
                if (realDetail.isNotBlank()) "$realDetail. Tap Retry."
                else "Connection timed out. Tap Retry to try again."
            realDetail.isNotBlank() -> realDetail
            msg.isBlank() -> "Download failed. Please try again."
            else -> msg.replace(Regex("/data/(?:app|user)/[^\\s]+"), "app runtime")
                .removePrefix("ERROR:").trim().take(150)
        }
    }

    private fun speedToBytes(value: String): Long {
        val m = Regex("([0-9.]+)\\s*([KMGT]?i?B)/s", RegexOption.IGNORE_CASE).find(value) ?: return 0L
        val number = m.groupValues[1].toDoubleOrNull() ?: return 0L
        return unitToBytes(number, m.groupValues[2])
    }

    private fun unitToBytes(value: Double, unit: String): Long = when (val u = unit.uppercase()) {
        "GB" -> (value * 1024 * 1024 * 1024).toLong()
        "MB" -> (value * 1024 * 1024).toLong()
        "KB" -> (value * 1024).toLong()
        "TB" -> (value * 1024L * 1024 * 1024 * 1024).toLong()
        else -> if (u.startsWith("GI")) (value * 1024 * 1024 * 1024).toLong()
        else if (u.startsWith("MI")) (value * 1024 * 1024).toLong()
        else if (u.startsWith("KI")) (value * 1024).toLong()
        else if (u.startsWith("TI")) (value * 1024L * 1024 * 1024 * 1024).toLong()
        else value.toLong()
    }

    private fun updateTask(
        id: String, title: String? = null, progress: Int? = null, status: String? = null,
        outputPath: String? = null, downloadedBytes: Long? = null, totalBytes: Long? = null,
        speed: String? = null, eta: String? = null, sizeLabel: String? = null,
        thumbnailUrl: String? = null, error: String? = null
    ) = synchronized(DownloadStore) {
        val old = DownloadStore.get(this, id) ?: return@synchronized
        // Never let a blank, WARNING or status-word title (e.g. "Merging") overwrite a real title.
        val safeTitle = when {
            title == null -> old.title
            title.isBlank() -> old.title
            DownloadStore.isPlaceholderTitle(title) && !DownloadStore.isPlaceholderTitle(old.title) -> old.title
            else -> title
        }
        DownloadStore.upsert(this, old.copy(
            title = safeTitle,
            progress = progress ?: old.progress,
            status = status ?: old.status,
            outputPath = outputPath ?: old.outputPath,
            downloadedBytes = downloadedBytes ?: old.downloadedBytes,
            totalBytes = totalBytes ?: old.totalBytes,
            speed = speed ?: old.speed,
            eta = eta ?: old.eta,
            sizeLabel = sizeLabel ?: old.sizeLabel,
            thumbnailUrl = thumbnailUrl ?: old.thumbnailUrl,
            error = error ?: old.error
        ))
    }
}
