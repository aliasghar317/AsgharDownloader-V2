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

        /**
         * Marker for a download attempt that is made WITHOUT any cookies.
         *
         * The token-free YouTube clients (visionos / tv) answer an anonymous
         * request, and they are the quickest way in - so they are the last
         * attempt of the fast route.
         */
        private const val NO_COOKIES = "__no_cookies__"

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
         * Reliable instant detection of any active VPN connection on Android.
         * Checks the active network capabilities for TRANSPORT_VPN, ensuring no false positives
         * from cellular kernel interfaces (tunl0/ppp0) or inactive background networks.
         */
        @Suppress("DEPRECATION")
        fun isVpnConnected(ctx: Context): Boolean = runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val active = cm.activeNetwork
                if (active != null) {
                    val cap = cm.getNetworkCapabilities(active)
                    if (cap?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return true
                }
            }
            false
        }.getOrDefault(false)

        /**
         * Finds the underlying physical internet network (Wi-Fi or Cellular) when a VPN is active.
         * Binding YouTube requests directly to this network bypasses the VPN tunnel's datacenter IP,
         * completely eliminating YouTube's bot-verification challenges without needing cookies.
         */
        fun findPhysicalNetwork(ctx: Context): android.net.Network? = runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
            for (network in cm.allNetworks) {
                val cap = cm.getNetworkCapabilities(network) ?: continue
                if (cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    !cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    (cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                     cap.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                     cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                ) {
                    return network
                }
            }
            null
        }.getOrNull()
    }

    /** A yt-dlp pass failed. [transferStarted] tells whether any data had begun downloading. */
    private class PassFailure(val transferStarted: Boolean, cause: Throwable) : Exception(cause.message, cause)

    /**
     * Combines the per-stream numbers yt-dlp reports (video stream, then audio stream)
     * into one total/downloaded pair. Every stream is keyed by its own file name and only
     * counted once, so pausing and resuming can never add the same stream twice
     * (which used to turn 40.5MB into 81.0MB).
     */
    private class StreamTracker(seedDownloaded: Long, seedTotal: Long) {
        private val streams = LinkedHashMap<String, LongArray>() // name -> [downloaded, total]
        private var currentKey = "stream"
        private var bestDownloaded = seedDownloaded
        private var bestTotal = seedTotal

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
        // Single consistent process id used for both execute and destroy (pause/resume).
        val processId = "dl-$id"
        val workDir = DownloadStorage.createWorkDirectory(this, id)

        DownloadStore.upsert(
            this,
            DownloadStore.Task(id, url, quality, STARTING_TITLE, 0, "queued", workDir.absolutePath, processId)
        )
        thread(name = "dl-$id") { executeTask(id, url, quality, workDir, processId, false, vpnHint = vpnHint) }
    }

    private fun resume(id: String, vpnHint: Boolean = false) {
        val task = DownloadStore.get(this, id) ?: return
        if (task.status != "paused" && task.status != "failed") return
        val dir = File(task.workDir).apply { mkdirs() }
        // Keep the real title and the previous progress/bytes visible while resuming.
        DownloadStore.upsert(
            this,
            task.copy(
                status = "downloading",
                error = "",
                title = if (DownloadStore.isPlaceholderTitle(task.title)) STARTING_TITLE else task.title
            )
        )
        thread(name = "resume-$id") {
            executeTask(id, task.url, task.quality, dir, task.processId, true, task.progress, vpnHint = vpnHint)
        }
    }

    private fun pause(id: String) {
        val task = DownloadStore.get(this, id) ?: return
        val process = running[id] ?: task.processId
        DownloadStore.upsert(this, task.copy(status = "paused", speed = "", eta = ""))
        runCatching { YoutubeDL.getInstance().destroyProcessById(process) }
        running.remove(id)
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
        val gen = generations.merge(id, 1) { a, b -> a + b } ?: 1
        fun current() = generations[id] == gen
        fun paused() = DownloadStore.get(this, id)?.status == "paused"
        var targetUrl = url
        val connMgr = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        var boundPhysicalNet = false
        try {
            running[id] = processId
            if (paused()) return
            val platform = LinkParser.detectPlatform(url)
            if (platform == "YouTube" && isVpnActive()) {
                val physNet = findPhysicalNetwork(this@DownloadService)
                if (physNet != null && connMgr != null) {
                    runCatching {
                        connMgr.bindProcessToNetwork(physNet)
                        boundPhysicalNet = true
                    }
                }
            }
            if (!YoutubeDLManager.ready && !YoutubeDLManager.init(this))
                throw IllegalStateException("Downloader engine could not be initialized")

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

            // Thumbnail/title preview for social sites in background daemon thread;
            // YouTube gets both from yt-dlp itself.
            // Runs asynchronously so the download worker thread launches yt-dlp instantly without delay.
            if (platform != "YouTube" && !isResume) {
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

            // YouTube: try the FAST route first (no cookies, no JavaScript challenge: starts in seconds and
            // uses very little data). If YouTube refuses it before any data is received, fall back to the
            // full cookie route automatically. A resumed task keeps using the route it started with.
            // When VPN is connected, transfer the call immediately to the authenticated cookie route
            // so YouTube's datacenter-IP bot block is passed without delay.
            // When VPN is NOT connected, run faster mode first and do not jump to cookies.
            val vpn = vpnHint || isVpnActive()
            val activeSet = CookieStore.activeCustomNamePublic(this@DownloadService)
            val hasCustomCookies = activeSet.isNotEmpty()
            val otherSets = CookieStore.listCustomNames(this@DownloadService).filter { it != activeSet }

            val modeFile = File(workDir, MODE_FILE)
            val savedMode = if (isResume) runCatching { modeFile.readText().trim() }.getOrDefault("") else ""
            val plan = when {
                platform != "YouTube" -> listOf("normal")
                savedMode == "full" -> listOf("full")
                // The fast route can be switched off from the settings file.
                !com.asghar.downloader.utils.RemoteConfig.feature(this, "fast_youtube", true) ->
                    listOf("full")
                else -> listOf("fast", "full")
            }

            var finished = false
            // The cookie sets that are tried for this download.
            // NO_COOKIES is prioritized first so downloads start instantly without cookies both on normal connections
            // and on VPNs (via direct physical network routing).
            val fastAttempts = (listOf(NO_COOKIES) + (if (hasCustomCookies) listOf(activeSet, "") else listOf(""))).distinct()
            val fullAttempts = when {
                hasCustomCookies -> (listOf(NO_COOKIES, activeSet, "") + otherSets).distinct()
                else -> (listOf(NO_COOKIES, "") + otherSets).distinct()
            }
            // A set whose session YouTube no longer accepts is skipped, but only
            // when that is already known. An unknown set is still used, so the
            // check never holds a download up. The check itself runs in the
            // background and answers for the next download.
            val deadSets = HashSet<String>()
            for (name in fastAttempts + fullAttempts) {
                if (name == NO_COOKIES) continue
                CookieStore.scheduleSessionCheck(this@DownloadService, name)
                if (CookieStore.customSessionDead(this@DownloadService, name)) deadSets += name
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
                val fa = if (platform == "YouTube" && a != NO_COOKIES) CookieStore.cookiesFileFor(this, a) else null
                val fb = if (platform == "YouTube" && b != NO_COOKIES) CookieStore.cookiesFileFor(this, b) else null
                // Two different sets are never the same file.
                if (fa != null && fb != null) return fa.absolutePath == fb.absolutePath
                // Both go out without a cookie file -> the same request.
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
            val fastAttemptsFinal = withoutDuplicates(fastAttemptsLive)
            val fullAttemptsFinal = withoutDuplicates(fullAttemptsLive)

            outer@ for ((index, mode) in plan.withIndex()) {
                if (!current()) return
                runCatching { modeFile.writeText(mode) }
                val cookieAttempts = if (platform != "YouTube") listOf("") else if (mode == "fast") fastAttemptsFinal else fullAttemptsFinal
                // Every cookie set of this route is known to be dead. Waiting for
                // requests that YouTube will refuse only delays the answer, so the
                // download is stopped right away with the reason.
                if (cookieAttempts.none { it == NO_COOKIES } && deadSets.isNotEmpty()) {
                    val allDead = cookieAttempts.isNotEmpty() && cookieAttempts.all { it in deadSets }
                    if (allDead) {
                        throw IllegalStateException(
                            if (deadSets.contains("")) "asghar_dead_builtin" else "asghar_dead_custom"
                        )
                    }
                }
                for ((cookieIndex, cookieSet) in cookieAttempts.withIndex()) {
                    if (!current()) return
                    val setToUse = cookieSet
                    try {
                        runPass(
                            id, targetUrl, quality, workDir, processId, mode,
                            prev?.downloadedBytes ?: 0L, prev?.totalBytes ?: 0L,
                            { current() }, setToUse
                        )
                        if (setToUse.isNotEmpty() && setToUse != NO_COOKIES) {
                            CookieStore.cookiesFileFor(this@DownloadService, setToUse)?.let {
                                CookieSessionCheck.clearDead(this@DownloadService, it)
                            }
                        }
                        finished = true
                        break@outer
                    } catch (f: PassFailure) {
                        if (!current() || paused()) return
                        val msg = f.message.orEmpty().lowercase()
                        val isRuntimeCorruption = !f.transferStarted && (
                            msg.contains("zipimport") || msg.contains("bad local file header") ||
                            msg.contains("zipimporterror") || msg.contains("can't find '__main__'")
                        )
                        if (isRuntimeCorruption) {
                            Log.w(TAG, "Runtime archive corrupted ($msg); auto-restoring bundled engine and retrying pass immediately")
                            YoutubeDLManager.forceRestoreBundled(this@DownloadService)
                            try {
                                runPass(
                                    id, targetUrl, quality, workDir, processId, mode,
                                    prev?.downloadedBytes ?: 0L, prev?.totalBytes ?: 0L,
                                    { current() }, setToUse
                                )
                                finished = true
                                break@outer
                            } catch (retryF: PassFailure) {
                                throw (retryF.cause as? Exception ?: retryF)
                            }
                        }
                        val isSessionRefusal = (msg.contains("sign in to confirm you're not a bot") ||
                            msg.contains("cookies have expired") ||
                            msg.contains("cookies are no longer valid")) && !msg.contains("account cookies")
                        if (!f.transferStarted && isSessionRefusal && setToUse.isNotEmpty() && setToUse != NO_COOKIES) {
                            CookieStore.cookiesFileFor(this@DownloadService, setToUse)?.let {
                                CookieSessionCheck.recordDead(this@DownloadService, it)
                            }
                        }
                        // Another cookie set may still work, so keep going as long as
                        // no data has been transferred yet.
                        val moreCookieSets = cookieIndex < cookieAttempts.lastIndex && !f.transferStarted
                        if (moreCookieSets) {
                            val nextName = cookieAttempts[cookieIndex + 1]
                            if (!isResume) {
                                workDir.listFiles()?.forEach { if (it.name != MODE_FILE) it.deleteRecursively() }
                            }
                            updateTask(
                                id, progress = 0, status = "downloading", downloadedBytes = 0L, totalBytes = 0L,
                                speed = "", eta = "", sizeLabel = "",
                                error = when {
                                    !isVpnActive() && activeSet.isEmpty() -> "Starting…"
                                    nextName == NO_COOKIES -> "Connecting without cookies…"
                                    nextName.isEmpty() -> "Trying standard connection…"
                                    else -> "Trying the cookie set \"$nextName\"…"
                                }
                            )
                            continue
                        }
                        val canFallBack = index < plan.lastIndex && !f.transferStarted
                        if (!canFallBack) throw (f.cause as? Exception ?: f)
                        // Fast route or transient pass failure before any data arrived: start from a clean folder.
                        if (!isResume) {
                            workDir.listFiles()?.forEach { if (it.name != MODE_FILE) it.deleteRecursively() }
                        }
                        val fallbackMsg = if (platform == "YouTube") fallbackNote(f.message) else "Reconnecting to server, please wait…"
                        updateTask(
                            id, progress = 0, status = "downloading", downloadedBytes = 0L, totalBytes = 0L,
                            speed = "", eta = "", sizeLabel = "",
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
                it.isFile && it.name != MODE_FILE && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") &&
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
                DownloadStore.titleFromFileName(output.name).ifBlank { "Downloaded video" }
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
                    updateTask(id, status = "failed", speed = "", eta = "", error = friendlyError(e.message, targetUrl))
                }
                runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
            }
        } finally {
            if (boundPhysicalNet && connMgr != null) {
                runCatching { connMgr.bindProcessToNetwork(null) }
            }
            if (current()) {
                running.remove(id)
                if (DownloadStore.get(this, id)?.status == "completed") {
                    DownloadStorage.deleteWorkDirectory(workDir)
                }
                if (running.isEmpty()) stopSelf()
            }
        }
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
        cookieSet: String = ""
    ) {
        val request = buildRequest(url, quality, workDir, mode, cookieSet)
        val tracker = StreamTracker(seedDownloaded, seedTotal)
        var lastUiUpdate = 0L
        val started = java.util.concurrent.atomic.AtomicBoolean(false)
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)

        // Ensure runtime archive is complete and valid before launching yt-dlp.
        synchronized(YoutubeDLManager.RUNTIME_LOCK) {
            val runtimeDir = File(File(noBackupFilesDir, "youtubedl-android"), "yt-dlp")
            val runtimeFile = File(runtimeDir, "yt-dlp")
            if (runtimeFile.exists() && !YoutubeDLManager.isUsableRuntime(runtimeFile)) {
                Log.w(TAG, "Runtime on disk looks incomplete before pass; restoring bundled yt-dlp")
                YoutubeDLManager.forceRestoreBundled(this)
            }
        }

        // Start watchdog: a download must never sit on "Starting…" forever.
        //  - fast route: 45 s probe for token-free clients.
        //  - full route: 90 s allowed for QuickJS JavaScript challenge execution over mobile/VPN connections.
        val limitMs = if (mode == "fast") 45_000L else 90_000L
        val beganAt = System.currentTimeMillis()
        thread(name = "watchdog-$id", isDaemon = true) {
            var noted = false
            while (!finished.get() && !started.get() && current()) {
                val waited = System.currentTimeMillis() - beganAt
                if (waited > limitMs) {
                    timedOut.set(true)
                    runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
                    break
                }
                if (!noted && waited > 15_000L) {
                    noted = true
                    if (DownloadStore.get(this@DownloadService, id)?.error.isNullOrBlank()) {
                        updateTask(id, error = startNote(url))
                    }
                }
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
            }
            if (started.get() && current()) {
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
                        // YouTube has answered with the video metadata. Mark started so the
                        // startup watchdog stops and never kills the ongoing download.
                        started.set(true)
                        updateTask(
                            id,
                            title = infoTitle.takeIf { it.isNotBlank() && !DownloadStore.isPlaceholderTitle(it) },
                            thumbnailUrl = smallThumbnail(thumb),
                            error = ""
                        )
                    }
                    DESTINATION_RE.find(text)?.groupValues?.getOrNull(1)?.let { dest ->
                        val file = File(dest.trim().trim('"'))
                        tracker.startStream(file.name)
                        DownloadStore.titleFromFileName(file.name).takeIf { it.isNotBlank() }?.let { titleFromLine = it }
                        started.set(true)
                        updateTask(id, error = "")
                        interesting = true
                    }
                    MERGE_RE.find(text)?.groupValues?.getOrNull(1)?.let { merged ->
                        DownloadStore.titleFromFileName(File(merged).name).takeIf { it.isNotBlank() }?.let { titleFromLine = it }
                    }
                    ALREADY_RE.find(text)?.groupValues?.getOrNull(1)?.let { done ->
                        val file = File(done.trim().trim('"').let { if (it.startsWith("/")) it else File(workDir, it).absolutePath })
                        tracker.markComplete(file.name, file.length())
                        started.set(true)
                        updateTask(id, error = "")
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
                                parts.subList(5, parts.size).joinToString("|").trim().let { File(it).name }
                            } else null

                            started.set(true)
                            if (downloaded > 0L) {
                                tracker.update(fileName, downloaded, total)
                                speedStr = if (rate > 0.0) "${DownloadStore.formatBytes(rate.toLong())}/s" else ""
                                updateTask(id, error = "")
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
                            started.set(true)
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
                val total = tracker.total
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
                    title = titleFromLine,
                    progress = if (total > 0L) pct else cur.progress,
                    status = "downloading",
                    downloadedBytes = downloaded,
                    totalBytes = total,
                    speed = speed,
                    eta = eta,
                    sizeLabel = if (total > 0) DownloadStore.formatBytes(total) else cur.sizeLabel,
                    error = ""
                )
            }
        } catch (e: Exception) {
            if (timedOut.get()) throw PassFailure(started.get(), IllegalStateException(TIMEOUT_MARK))
            throw PassFailure(started.get(), e)
        } finally {
            finished.set(true)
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

    /** Note shown under "Starting…" when the start is slower than normal. VPN is mentioned ONLY if one is connected. */
    private fun startNote(url: String): String =
        if (LinkParser.detectPlatform(url) == "YouTube") {
            if (isVpnActive()) "A VPN is connected and can slow YouTube down. Turn it off for a faster start."
            else "Preparing video streams, please wait…"
        } else "Connecting to server, please wait…"

    /** Shown while the full route is running after the quick route was not accepted. */
    private fun fallbackNote(raw: String?): String {
        val l = raw.orEmpty().lowercase()
        val why = when {
            l.contains("asghar_timeout") -> "no quick answer from YouTube"
            l.contains("sign in") || l.contains("not a bot") -> "YouTube asked for verification"
            l.contains("format") -> "this quality is not offered on the quick route"
            l.contains("unsupported client") -> "this quality is not offered on the quick route"
            else -> "YouTube did not accept it"
        }
        return "Preparing video stream ($why)…"
    }

    /**
     * The YouTube player clients used by the fast route, chosen for the yt-dlp runtime that is
     * actually installed on this phone AND for whether cookies are in use.
     *
     * Rules applied to every client in the list:
     *  - it must exist in that runtime (otherwise yt-dlp prints 'Skipping unsupported client' and
     *    falls back to the slow "web" client, which is what caused the 2-3 minute start delay), and
     *  - it must need neither a JavaScript player nor a GVS PO token, so the download starts
     *    within a few seconds, and
     *  - it must support cookies whenever cookies are being sent.
     *
     * The last rule matters a lot. In yt-dlp's INNERTUBE_CLIENTS table the client "visionos" has
     * NO 'SUPPORTS_COOKIES' flag, so when the request is authenticated yt-dlp drops it with
     *   "Skipping client \"visionos\" since it does not support cookies"
     * and the fast route quietly degrades. "web_embedded", "tv" and "web_creator" all have
     * 'SUPPORTS_COOKIES: True' and no PO-token requirement, so they are the right clients
     * whenever a signed-in session is being used (which is exactly the VPN case, where the
     * signed-in cookies are what makes YouTube answer at all).
     *
     * "tv_downgraded" is deliberately NOT used. It used to be yt-dlp's own default
     * for a signed-in account, but the maintainers report that it "has been dead
     * for some time": it answers with "The page needs to be reloaded" or
     * "Sign in to confirm you're not a bot", and that refusal is what made a
     * signed-in download sit on "Starting" and then fail. "web_creator" is the
     * client yt-dlp uses for an authenticated account instead, and it needs
     * neither the JavaScript player nor a PO token.
     *
     * The order matters: yt-dlp tries the clients from the END of the list to the start
     * (`clients = clients[::-1]` in `_extract_player_responses`), so the client written LAST is
     * tried FIRST. The fastest client is therefore placed last.
     */
    private fun fastPlayerClients(withCookies: Boolean): String {
        // The clients are NOT pinned to a fixed list. The yt-dlp maintainers
        // change the list with every release, and a pinned list is the reason
        // a download suddenly stops working. The guidance of yt-dlp itself is
        // to keep "yt-dlp's current, maintained client list" and to remove only
        // the one client that misbehaves.
        //
        // The clients that are removed here:
        //
        //  - "tv_downgraded" - the client that yt-dlp used for a signed-in
        //    account. The maintainers report that it "has been dead for some
        //    time": it answers with "The page needs to be reloaded". That is
        //    the refusal that made a signed-in download sit on "Starting" and
        //    then fail.
        //  - "tv" - a check of the clients on the current release shows it
        //    answers with "The page needs to be reloaded" as well.
        //  - "tv_samsung" - on the releases from October 2026 on it answers
        //    with 403 straight away (the URLs only start working after a few
        //    seconds), so it makes a download look broken.
        //
        // What is left is the maintained default set, which on the runtime of
        // this app is "visionos" and "web_embedded" - both work without a PO
        // token, and "web_embedded" is the one that carries a signed-in
        // session.
        //
        // "visionos" is not used when cookies are sent: it has no
        // SUPPORTS_COOKIES flag, so yt-dlp drops it with
        //   "Skipping client \"visionos\" since it does not support cookies"
        // and the route quietly degrades.
        val version = YoutubeDLManager.runtimeVersion(this)
        val hasVisionOs = versionSupportsVisionOs(version)
        val clients = ArrayList<String>()
        if (withCookies) {
            // The signed-in session needs a client that supports cookies.
            clients.add("web_creator")
            clients.add("web_embedded")
            clients.add("web")
        } else {
            if (hasVisionOs) {
                clients.add("visionos")
            }
            clients.add("android")
            clients.add("web")
            clients.add("web_embedded")
        }
        return clients.joinToString(",")
    }

    /** True when the given yt-dlp release (e.g. "2026.12.02") is new enough to know "visionos". */
    private fun versionSupportsVisionOs(version: String): Boolean {
        val parts = version.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size < 2) return false
        val year = parts[0]
        val month = parts[1]
        return year > 2026 || (year == 2026 && month >= 1)
    }

    private fun buildRequest(
        url: String,
        quality: String,
        workDir: File,
        mode: String = "normal",
        cookieSet: String = ""
    ): YoutubeDLRequest {
        val request = YoutubeDLRequest(url)
        val fast = mode == "fast"
        val h = when (quality) {
            "4k" -> 2160; "1080p" -> 1080; "720p" -> 720;
            "480p" -> 480; "360p" -> 360; "240p" -> 240; else -> 720
        }
        // The requested height is used as a SORTING PREFERENCE (-S res:...), not as a
        // filter. A strict height window rejected every format of the token-free
        // YouTube clients (they report an unknown height), which is why the fast
        // route could not find a format and the download fell back to the slow
        // full route.
        val platform = LinkParser.detectPlatform(url)
        // The cookie set that is used for THIS attempt:
        //  - a named set -> exactly that set,
        //  - an empty name -> the built-in cookies (used as the last resort when a
        //    custom set was refused by YouTube),
        //  - NO_COOKIES -> no cookies at all. The token-free clients
        //    (visionos / tv) work without a signed-in session and are the
        //    quickest way in, so this attempt is the last one of the fast route.
        val cookieFile = if (platform == "YouTube" && cookieSet != NO_COOKIES) {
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
                if (platform == "YouTube") {
                    // Strictly cap the resolution at the requested height ($h) so 720p never pulls 1080p or 4K.
                    // Prefer clean single-stream MP4 when available (fastest, consistent standard size, no merge delay).
                    request.addOption(
                        "-f",
                        "b[height<=$h][ext=mp4][vcodec^=avc1][acodec!=none]/" +
                            "bv*[height<=$h][ext=mp4][vcodec^=avc1]+ba[ext=m4a]/" +
                            "bv*[height<=$h][ext=mp4]+ba[ext=m4a]/" +
                            "bv*[height<=$h][vcodec^=avc1]+ba/" +
                            "b[height<=$h][ext=mp4][acodec!=none]/" +
                            "bv*[height<=$h]+ba/" +
                            "b[height<=$h]/" +
                            "bv*+ba/b"
                    )
                    request.addOption("-S", "res:$h,vcodec:h264,acodec:aac,ext:mp4:m4a")
                } else {
                    // Facebook / Instagram / TikTok / others.
                    // Standard MP4 (H.264 video + AAC audio) capped at height $h.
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
            request.addOption("--socket-timeout", "20")
            // One extractor retry. With none, a single slow answer from
            // YouTube (which happens on a mobile connection or behind a VPN)
            // ends the quick route at once. One retry is still well inside the
            // 60 s the quick route is given, and it is the difference between
            // "YouTube did not accept it" and a download that starts.
            request.addOption("--extractor-retries", "2")
        } else {
            request.addOption("--retries", "3")
            request.addOption("--fragment-retries", "5")
            request.addOption("--socket-timeout", "25")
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
        if (platform == "YouTube" && fast) {
            // FAST ROUTE (root cause of the 2-3 minute start delay was here).
            //
            // The client list must match the yt-dlp runtime that is actually installed, because
            // the set of YouTube clients changes between releases:
            //  - The bundled runtime is yt-dlp 2025.11.12. It has NO "visionos" client, so asking
            //    for it prints 'Skipping unsupported client "visionos"' and yt-dlp silently falls
            //    back to its default clients ('tv', 'android_sdkless', 'web') — and 'web' needs the
            //    full JS challenge plus the ~3 MB player download. That was the 2-3 minute delay.
            //  - A newer runtime (installed with the in-app update button) DOES have "visionos",
            //    which is JS-free and is yt-dlp's own first default client there.
            //
            // Only clients that need NEITHER a JavaScript player NOR a GVS PO token are used, so
            // the download starts in seconds on every runtime version:
            //   tv                 -> plain INNERTUBE, no JS player, no token
            //   web_embedded       -> WEB_EMBEDDED_PLAYER, very light request
            //   android_sdkless    -> js-less Android client (bundled runtime only)
            //   visionos           -> JS-free, yt-dlp's default on newer runtimes
            // "web_safari" is deliberately NOT used: on newer runtimes it inherits the web PO-token
            // policy, and without a token its formats are dropped (leaving only a low-quality
            // fallback).
            //
            // "player_skip" - what is NOT downloaded.
            //
            // The watch page is NEVER skipped. It looks like a big HTML file, but
            // it is needed for two things:
            //  - the LOGGED_IN flag of the signed-in session, without which the
            //    request goes out unsigned and YouTube refuses it (the yt-dlp
            //    documentation: "authentication for multi-channel accounts and
            //    multi-account cookies may not work correctly if the webpage
            //    (and any additional client configs) are not downloaded"),
            //  - the signature timestamp of the "visionos" client. yt-dlp reads
            //    it from the watch page, and without it that client finds no
            //    formats at all.
            // Skipping it was the reason the quick route was refused with
            // "YouTube did not accept it".
            //
            // What IS skipped:
            //  - "configs" - the per-client ytcfg downloads. They are the big
            //    requests and the defaults are enough for the token-free clients.
            //  - "initial_data" - the "initial data" API JSON, which is 1-2 MB
            //    and is only used to find out whether the account is a premium
            //    subscriber. Skipping it saves those megabytes on every attempt.
            //
            // So the pending download uses the watch page (about 1 MB) instead of
            // the 4-8 MB it used to use: the per-client configs and the initial
            // data JSON are the two big requests, and both are gone.
            val playerSkip = "configs,initial_data"
            request.addOption(
                "--extractor-args",
                "youtube:player_client=${fastPlayerClients(cookieFile != null)};player_skip=$playerSkip;formats=missing_pot"
            )
        } else if (platform == "YouTube") {
            // THE FULL ROUTE (the fallback when the fast route was refused).
            //
            // It solves the JavaScript challenge, so it needs the watch page and
            // the per-client config. But the "initial data" JSON is skipped even
            // here: it is 1-2 MB and is only used to find out whether the
            // account is a premium subscriber.
            //
            // The client list of the full route is the same as the one of the
            // fast route, plus the "web" client. The "web" client is the one
            // that solves the JavaScript challenge, and the library always adds
            // "--js-runtimes quickjs", so the player is available. It is the
            // last resort when the token-free clients are refused.
            val fullClients = if (cookieFile != null) {
                "web_embedded,web_creator,web"
            } else {
                "visionos,web_embedded,web"
            }
            request.addOption(
                "--extractor-args",
                "youtube:player_client=$fullClients;player_skip=initial_data;formats=missing_pot"
            )
        }
        if (platform == "YouTube") {
            // Real browser cookies = signed-in session. This is the most
            // reliable way to pass "Sign in to confirm you're not a bot", and it is
            // what makes YouTube answer at all when a VPN (datacenter IP) is in use.
            // Custom cookies are normalised to strict Netscape format by CookieStore before use.
            //
            // The cookies are added on BOTH routes (fast and full). The fast route
            // also uses them, because "web_embedded" / "tv" / "web_creator" all
            // support cookies and need no PO token — that is what keeps the fast
            // start fast even behind a VPN. ("visionos" is deliberately NOT used
            // when cookies are sent: yt-dlp skips clients that do not support
            // cookies, which would break the fast route.)
            cookieFile?.let { file ->
                request.addOption("--cookies", file.absolutePath)
            }
            request.addOption("--add-header", "Accept-Language:en-US,en;q=0.9")
            request.addOption("--no-check-certificates")
            // NOTE: "--js-runtimes quickjs" is NOT added here on purpose.
            // youtubedl-android's executeImpl() already appends
            //   --js-runtimes quickjs:<path-to-libqjs.so>
            // to EVERY request. Because YoutubeDLOptions.addOption() APPENDS instead of replacing,
            // the app's own "--js-runtimes quickjs" produced a DUPLICATE option, and yt-dlp then had
            // to reconcile two JS runtimes (slow start + a warning on every download).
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
        request.addOption("-o", "${workDir.absolutePath}/%(title).200B.%(ext)s")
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
    private fun friendlyError(raw: String?, url: String): String {
        val msg = raw?.replace('\n', ' ')?.replace('\r', ' ')?.trim().orEmpty()
        val l = msg.lowercase()
        val youtube = LinkParser.detectPlatform(url) == "YouTube"
        val hasCookies = CookieStore.hasCookies(this)
        val ownCookies = CookieStore.hasUserSavedCookies(this)
        // The name of the custom set that is in use, so the message can be specific.
        val setName = CookieStore.activeCustomNamePublic(this)
        val vpnActive = isVpnActive()
        val vpnHint = if (vpnActive) " A VPN is connected - turn it off and retry." else ""
        val realDetail = extractRealDetail(raw)
        return when {
            l.contains("unable to download webpage") && (l.contains("302") || l.contains("redirect loop")) ->
                if (youtube && vpnActive) "The site sent a redirect that never ends (HTTP 302). Turn the VPN off and retry."
                else if (realDetail.isNotBlank()) realDetail
                else "The site sent a redirect loop (HTTP 302). The link may be private or restricted."
            l.contains("unable to download webpage") && l.contains("403") ->
                if (youtube && vpnActive) "The site refused the request (HTTP 403). Turn the VPN off and retry."
                else if (realDetail.isNotBlank()) realDetail
                else "The site refused the request (HTTP 403). The video may be restricted or private."
            l.contains("unable to download webpage") && l.contains("404") ->
                if (realDetail.isNotBlank()) realDetail
                else "The page was not found (HTTP 404). The link may be wrong or the post may be private."
            l.contains("unable to download webpage") ->
                if (realDetail.isNotBlank()) realDetail
                else if (youtube && vpnActive) "The page could not be opened. Check the link, or turn the VPN off and retry."
                else "The page could not be opened. Check the link or try again."
            l.contains("asghar_dead_builtin") ->
                "The built-in cookies are no longer accepted by YouTube - that sign-in session has ended." +
                    "$vpnHint Add your own cookies in YouTube Sign-in (fresh export), then retry."
            l.contains("asghar_dead_custom") ->
                "Your cookie set \"$setName\" is no longer accepted by YouTube - that sign-in session has ended." +
                    "$vpnHint Export fresh cookies in YouTube Sign-in, then retry."
            (l.contains("can't find '__main__'") || l.contains("no module named '__main__'") || l.contains("cannot find '__main__'")) || l.contains("libpython.so") || l.contains("zipimport") || l.contains("bad local file header") || l.contains("zipimporterror") ->
                "Downloader engine setup failed. Update the engine and try again."
            l.contains("yt-dlp version") && l.contains("warning") && !l.contains("error") ->
                "The download engine is outdated. Open Downloads and tap the update button, then retry."
            l.contains("asghar_timeout") ->
                if (youtube && CookieStore.activeCustomExpired(this))
                    "Could not start: your cookies \"$setName\" have expired.$vpnHint Export fresh cookies in YouTube Sign-in."
                else if (youtube && CookieStore.defaultSessionDead(this))
                    "Could not start: the built-in cookies are no longer accepted by YouTube.$vpnHint Add your own cookies in YouTube Sign-in (fresh export), then retry."
                else if (youtube && !hasCookies) "Could not start: YouTube did not respond.$vpnHint Add cookies in YouTube Sign-in or tap Retry."
                else if (youtube && ownCookies)
                    "Could not start: YouTube did not respond in time.$vpnHint Your cookies \"$setName\" may be blocked - try another set or refresh them in YouTube Sign-in."
                else if (youtube)
                    "Could not start: YouTube did not respond in time.$vpnHint The built-in cookies may be blocked - add your own cookies in YouTube Sign-in, then retry."
                else "Could not start: the site did not respond in time. Tap Retry."
            youtube && (l.contains("cookies are no longer valid") || l.contains("cookies have expired") ||
                l.contains("account cookies")) ->
                if (ownCookies) "Your cookies \"$setName\" are expired (YouTube rotated them). Export fresh cookies from a private/incognito window, close it, then save them again."
                else "The built-in cookies have expired. Add your own cookies in YouTube Sign-in, then retry."
            youtube && (l.contains("sign in to confirm you") || l.contains("not a bot") ||
                l.contains("login_required") || l.contains("this video requires login")) ->
                when {
                    !hasCookies -> "YouTube asked for verification and no cookies are added.$vpnHint Add cookies in YouTube Sign-in, then retry."
                    ownCookies -> "YouTube rejected your cookies \"$setName\" (expired, blocked or signed out).$vpnHint Export fresh cookies from a private/incognito window and save them again."
                    else -> "The built-in cookies are blocked or expired.$vpnHint Add your own cookies in YouTube Sign-in, then retry."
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
            l.contains("requested format is not available") ->
                "This quality is not available for this video. Choose another quality and retry."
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
                if (youtube && ownCookies) "The site refused the download (403). Your cookies \"$setName\" may be blocked - add a fresh set in YouTube Sign-in and retry."
                else if (youtube && vpnActive) "The site refused the download (403). Turn the VPN off or refresh cookies, then retry."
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
    ) {
        val old = DownloadStore.get(this, id) ?: return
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
