package com.asghar.downloader.services

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat

import com.asghar.downloader.utils.CookieProvider
import com.asghar.downloader.utils.CookieState
import com.asghar.downloader.utils.CookieStore
import com.asghar.downloader.utils.DownloadStorage
import com.asghar.downloader.utils.DownloadStore
import com.asghar.downloader.utils.LinkMetadataFetcher
import com.asghar.downloader.utils.LinkParser
import com.asghar.downloader.utils.ThumbnailCache
import com.asghar.downloader.utils.YoutubeCookieRoutes
import com.asghar.downloader.utils.YoutubeCookieSource
import com.asghar.downloader.utils.YoutubeCookieVerification
import com.asghar.downloader.utils.GalleryThumbnailFixer
import com.asghar.downloader.utils.YoutubeDLManager
import com.asghar.downloader.utils.YoutubeV3CookiePolicy
import com.asghar.downloader.utils.VideoQualityPolicy
import com.asghar.downloader.utils.YoutubeDownloadPolicy
import com.asghar.downloader.utils.YoutubeErrorCode
import com.asghar.downloader.utils.YoutubeNetworkRoute
import com.asghar.downloader.utils.YoutubeResumeCache
import com.asghar.downloader.utils.classifyYoutubeError
import com.asghar.downloader.utils.isVpnActive
import com.asghar.downloader.utils.isYoutubeUrl
import com.asghar.downloader.utils.youtubeDiagnosticRank
import com.asghar.downloader.utils.youtubeFailureMessage
import com.asghar.downloader.utils.youtubePlayerRefusal
import com.asghar.downloader.utils.youtubeStage
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.regex.Pattern
import kotlin.concurrent.thread

class DownloadService : Service() {
    private val running = ConcurrentHashMap<String, String>()
    // Each start/resume of a task gets a new generation number, so a stale thread
    // (killed by Pause) can never mark the freshly resumed download as failed.
    private val generations = ConcurrentHashMap<String, Int>()
    // A retry gets a new process ID so a timed-out child cannot collide with the next pass.
    private val activeProcesses = ConcurrentHashMap<String, String>()

    companion object {
        private const val TAG = "DownloadService"

        /** Direct token-free visionOS: no watch-page request before the player API. */
        private const val NO_COOKIES = "__no_cookies__"
        /** The same token-free client with the watch page, for videos that need its timestamp. */
        private const val NO_COOKIES_WEBPAGE = "__no_cookies_webpage__"
        /** v0.04 token-free recovery for anonymous bot, network and JavaScript failures. */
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
        private const val COOKIE_YOUTUBE_CLIENTS = "tv_downgraded"
        private const val V3_FULL_COOKIE_SUFFIX = ":v3-full-fallback74"
        private const val COOKIE_RECOVERY_SUFFIX = YoutubeCookieRoutes.RECOVERY_SUFFIX
        private const val COOKIE_JSLESS_SUFFIX = YoutubeCookieRoutes.JSLESS_SUFFIX
        private const val COOKIE_TV_SUFFIX = YoutubeCookieRoutes.TV_SUFFIX
        private const val COOKIE_SAMSUNG_SUFFIX = YoutubeCookieRoutes.SAMSUNG_SUFFIX
        private const val COOKIE_STANDARD_TV_SUFFIX = YoutubeCookieRoutes.STANDARD_TV_SUFFIX
        private const val COOKIE_WEB_SUFFIX = YoutubeCookieRoutes.WEB_SUFFIX
        private const val LEGACY_YOUTUBE_CLIENTS = "web"
        // The primary cookie route gets at most two distinct recoveries within the 45-second window.

        private fun isNoCookiesAttempt(name: String) =
            name == NO_COOKIES || name == NO_COOKIES_WEBPAGE || name == NO_COOKIES_RECOVERY ||
                name == NO_COOKIES_MOBILE || name == NO_COOKIES_FALLBACK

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
        // Facebook extraction can legitimately need two page downloads plus
        // the plugin rescue; the generic 30s start watchdog kills slow but
        // healthy extractions on mobile data. 60s gives them room while
        // still failing a truly stuck request.
        private const val FACEBOOK_START_TIMEOUT_MS = 60_000L
        private const val NOTIFICATION_CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 1001
        // Tasks this process is really working on. When the process was
        // killed in the background the set is empty after a restart, which
        // is how the downloads screen tells a stopped download (shown as
        // still "downloading") from a live one.
        private val liveTasks = ConcurrentHashMap.newKeySet<String>()

        fun isTaskLive(id: String): Boolean = liveTasks.contains(id)

        /**
         * Tasks left in "downloading"/"queued" by a killed process can never
         * finish on their own. Mark them failed (keeping their partial file)
         * so the person sees Retry and the download resumes where it stopped.
         */
        fun repairStaleTasks(context: Context) {
            val stale = DownloadStore.all(context).filter {
                (it.status == "downloading" || it.status == "queued") && it.id !in liveTasks
            }
            stale.forEach { task ->
                DownloadStore.upsert(
                    context,
                    task.copy(
                        status = "failed", speed = "", eta = "",
                        error = "Download stopped. Tap Retry to resume from where it stopped."
                    )
                )
            }
            if (stale.isNotEmpty()) {
                Log.i(TAG, "Marked ${stale.size} stopped download(s) as failed so they can be resumed")
            }
        }
        private const val VPN_CHANGED_MARK = "ASGHAR_VPN_CHANGED"
        private const val COOKIE_HANDOFF_MARK = "ASGHAR_COOKIE_HANDOFF"
        private const val MODE_FILE = ".asghar_mode"
        // Facebook extraction result cached by the plugin in the work dir, so
        // a retry/resume loads it directly instead of extracting again.
        private const val FB_INFO_FILE = ".asghar_fb_info.json"

        /** UI compatibility; YouTube downloads detect immediately and watch briefly for a late VPN. */
        fun isVpnConnected(ctx: Context): Boolean = isVpnActive(ctx)
    }

    /** A yt-dlp pass failed. [transferStarted] tells whether any data had begun downloading. */
    private class PassFailure(val transferStarted: Boolean, cause: Throwable) : Exception(cause.message, cause)
    private class YoutubeTaskFailure(
        val raw: String,
        val code: YoutubeErrorCode,
        val source: YoutubeCookieSource,
        val local: CookieStore.CookieHealth? = null,
        val ambiguous: Boolean = false,
        val localSource: YoutubeCookieSource = YoutubeCookieSource.CUSTOM
    ) : Exception(raw)
    private data class YoutubeOutcome(
        val selection: CookieProvider.Selection,
        val usedSource: YoutubeCookieSource,
        val run: CookieProvider.Run?,
        val note: String = ""
    )

    /**
     * Combines the per-stream numbers yt-dlp reports (video stream, then audio stream)
     * into one total/downloaded pair. Every stream is keyed by its own file name and only
     * counted once, so pausing and resuming can never add the same stream twice
     * (which used to turn 40.5MB into 81.0MB).
     */

    private fun destroyTaskProcess(id: String, fallback: String) {
        val active = activeProcesses[id] ?: fallback
        if (active != fallback) runCatching { YoutubeDL.getInstance().destroyProcessById(active) }
        runCatching { YoutubeDL.getInstance().destroyProcessById(fallback) }
        activeProcesses.remove(id, active)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Downloads must keep running while another app is in front. As a plain
     * background service the system freezes/kills this process (the download
     * then stops where it was, e.g. after opening Facebook). A foreground
     * service with a quiet progress notification keeps full priority.
     */
    private fun goForeground() {
        ensureNotificationChannel()
        val notification = buildDownloadNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(NOTIFICATION_CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(NOTIFICATION_CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Shows while a video is downloading" }
        )
    }

    private fun buildDownloadNotification(): android.app.Notification {
        val active = DownloadStore.all(this).filter { it.status == "downloading" || it.status == "queued" }
        val first = active.firstOrNull()
        val title = first?.let { task ->
            DownloadStore.cleanTitle(task.title)
                .takeUnless { DownloadStore.isPlaceholderTitle(it) }
                ?.take(60)
        } ?: "Asghar Downloader"
        val text = when {
            active.isEmpty() -> "Downloading…"
            active.size > 1 -> "Downloading ${active.size} videos…"
            first != null && first.progress > 0 -> "Downloading · ${first.progress}%"
            else -> "Downloading…"
        }
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .apply {
                val p = first?.progress ?: 0
                if (active.size == 1 && p > 0) setProgress(100, p.coerceIn(0, 100), false)
            }
            .build()
    }

    @Volatile
    private var lastNotificationAt = 0L

    private fun refreshForegroundNotification(force: Boolean = false) {
        if (running.isEmpty()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastNotificationAt < 800L) return
        lastNotificationAt = now
        runCatching {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            manager.notify(NOTIFICATION_ID, buildDownloadNotification())
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must happen immediately for startForegroundService callers.
        runCatching { goForeground() }
        val vpnHint = intent?.getBooleanExtra("VPN_ACTIVE", false) ?: false
        when (intent?.getStringExtra("ACTION")) {
            "PAUSE" -> pause(intent.getStringExtra("TASK_ID").orEmpty())
            "CANCEL" -> cancel(intent.getStringExtra("TASK_ID").orEmpty())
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
        liveTasks.add(id)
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
        if (task.status != "paused" && task.status != "failed" && task.status != "cancelled") return
        val dir = File(task.workDir).apply { mkdirs() }
        // The wrapper starts a new Python process; a new ID also prevents a stale process
        // from removing the resumed process from its map when it finishes exiting.
        val processId = "dl-$id-${System.nanoTime()}"
        running[id] = processId
        liveTasks.add(id)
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
        destroyTaskProcess(id, process)
        running.remove(id, process)
    }

    private fun cancel(id: String) {
        val task = DownloadStore.get(this, id)
        val process = running[id] ?: task?.processId ?: return
        generations.merge(id, 1) { a, b -> a + b }
        if (task != null) DownloadStore.upsert(this, task.copy(status = "cancelled", speed = "", eta = ""))
        running.remove(id, process)
        destroyTaskProcess(id, process)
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
        val youtube = isYoutubeUrl(url)
        fun current(): Boolean {
            if (generations[id] != gen || running[id] != processId) return false
            if (!youtube) return true
            val task = DownloadStore.get(this, id) ?: return false
            return task.status != "paused" && task.status != "cancelled"
        }
        fun paused() = DownloadStore.get(this, id)?.status?.let { it == "paused" || it == "cancelled" } ?: false
        // The real Android VPN state, never an intent hint or saved selection, decides the first
        // YouTube request. Selecting cookies is local; a connected VPN must not start anonymously.
        val vpnAtClick = if (youtube) isVpnActive(this) else false
        // Keep the CPU awake while bytes are moving; with the screen off a
        // sleeping phone otherwise stalls the transfer for minutes at a time.
        val wakeLock = runCatching {
            (getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AsgharDownloader:download:$id")
                ?.apply {
                    setReferenceCounted(false)
                    acquire(6L * 60L * 60L * 1000L)
                }
        }.getOrNull()
        var vpn = if (youtube) vpnAtClick else vpnHint || isVpnActive(this)
        val initialSelection = if (youtube && vpnAtClick) CookieProvider.forVpn(this, true) else CookieProvider.none()
        var youtubeSource = YoutubeCookieSource.NONE
        var youtubeReason = YoutubeErrorCode.OTHER.name
        var youtubeSucceeded = false
        var youtubeRun: CookieProvider.Run? = null
        var lastAttempt: String? = null
        YoutubeDLManager.beginOperation()
        if (youtube) YoutubeCookieVerification.beginDownload()
        try {
            if (paused()) return
            val platform = LinkParser.detectPlatform(url)
            val videoId = if (platform == "YouTube") LinkMetadataFetcher.youtubeVideoId(url) else null
            if (isResume && platform == "YouTube") YoutubeResumeCache.migrateLegacyFiles(workDir, videoId)
            val prev = DownloadStore.get(this, id)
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
                if (thumbnail.isNotBlank() && prev?.thumbnailUrl.isNullOrBlank()) updateTask(id, thumbnailUrl = thumbnail)
                if (prev == null || DownloadStore.isPlaceholderTitle(prev.title)) {
                    thread(name = "youtube-meta-$id", isDaemon = true) {
                        val title = DownloadStore.cleanTitle(LinkMetadataFetcher.fetchYoutubeTitle(url))
                        if (title.isNotBlank() && !title.equals("YouTube", true) && current() && !paused()) {
                            synchronized(DownloadStore) {
                                val latest = DownloadStore.get(this, id)
                                if (latest != null && DownloadStore.isPlaceholderTitle(latest.title)) updateTask(id, title = title)
                            }
                        }
                    }
                }
            }

            if (!YoutubeDLManager.ready && !YoutubeDLManager.init(this) && !YoutubeDLManager.init(this)) {
                val detail = YoutubeDLManager.initializationError.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
                throw IllegalStateException("Downloader engine could not be initialized.$detail")
            }

            // Facebook's extractor already returns its title/thumbnail. Keep its old path unchanged.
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

            var note = ""
            if (youtube) {
                val outcome = executeYoutubeTask(id, url, quality, workDir, processId, isResume, vpnAtClick,
                    initialSelection, { current() }, { paused() }, { vpn = it }, { source ->
                        youtubeSource = source
                    }, { route -> lastAttempt = route }) ?: return
                youtubeSource = outcome.usedSource
                youtubeRun = outcome.run
                note = outcome.note
            } else {
                lastAttempt = NO_COOKIES
                if (!executeNonYoutubeTask(id, url, quality, workDir, processId, isResume, { current() }, { paused() })) return
            }
            if (!current() || paused()) return

            val files = workDir.listFiles()?.filter {
                it.isFile && !it.name.startsWith(".asghar_") && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") &&
                    !it.name.endsWith(".jpg", true) && !it.name.endsWith(".webp", true) &&
                    !it.name.endsWith(".png", true) && !it.name.endsWith(".json", true)
            }.orEmpty()
            val output = files.maxByOrNull { it.length() }
                ?: throw IllegalStateException("No downloaded file was produced")
            // YouTube and Facebook can fall back to a lower or initially unknown
            // resolution. Verify the actual file before publishing or labelling it.
            var actualQuality: String? = null
            if ((youtube || platform == "Facebook") && quality != "mp3") {
                val retriever = MediaMetadataRetriever()
                val actualHeight = try {
                    retriever.setDataSource(output.absolutePath)
                    val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                    if (platform == "Facebook") {
                        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                        VideoQualityPolicy.facebookResolution(width, height)
                    } else height
                } catch (_: Exception) {
                    null
                } finally {
                    runCatching { retriever.release() }
                }
                if (!VideoQualityPolicy.acceptsFallback(quality, actualHeight)) {
                    output.delete()
                    throw IllegalStateException("Requested format is not available: selected $quality; " +
                        if (actualHeight == null) "the downloaded resolution could not be verified." else "downloaded height was ${actualHeight}p.")
                }
                actualQuality = "${actualHeight}p"
            }
            val finalSize = output.length()
            val stored = DownloadStore.get(this, id)?.title.orEmpty()
            val finalTitle = if (!DownloadStore.isPlaceholderTitle(stored)) DownloadStore.cleanTitle(stored) else ""
            val title = finalTitle.ifBlank { titleFromDownloadFile(output, url).ifBlank { "Downloaded video" } }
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
            var publishSize = finalSize
            if (quality != "mp3" && fileToPublish.extension.lowercase() in setOf("mp4", "mkv", "webm", "mov")) {
                if (fileToPublish.extension.lowercase() in setOf("mkv", "webm")) {
                    // MKV/WebM files play fine but many gallery apps cannot read
                    // a frame from them, so the video sits there with a black
                    // thumbnail in the gallery. A stream-copy remux to MP4
                    // (faststart) fixes the gallery without touching quality;
                    // on any failure the original file is published as-is.
                    YoutubeDLManager.remuxToMp4(this, fileToPublish)?.let { remuxed ->
                        if (remuxed.absolutePath != fileToPublish.absolutePath) {
                            fileToPublish.delete()
                            fileToPublish = remuxed
                            publishSize = remuxed.length()
                        }
                    }
                }
                // Gallery apps take the frame at t=0 for the thumbnail. Many
                // Facebook videos fade in from black, so that frame is black
                // there even though the video itself is fine. When the first
                // frame is dark, the dark opening is cut off before
                // publishing so the gallery shows the real picture.
                val fixedFile = GalleryThumbnailFixer.ensureBrightFirstFrame(this, fileToPublish)
                if (fixedFile.absolutePath != fileToPublish.absolutePath) {
                    val originalBase = fileToPublish.nameWithoutExtension
                    fileToPublish.delete()
                    val fixedParent = fixedFile.parentFile
                    val cleanTarget = if (fixedParent != null) File(fixedParent, "$originalBase.mp4") else fixedFile
                    val renamed = cleanTarget.absolutePath != fixedFile.absolutePath && !cleanTarget.exists() &&
                        runCatching { fixedFile.renameTo(cleanTarget) }.getOrDefault(false)
                    fileToPublish = if (renamed && cleanTarget.exists()) cleanTarget else fixedFile
                    publishSize = fileToPublish.length()
                }
            }
            val published = DownloadStorage.publishDownloadedFile(this, fileToPublish)
            if (platform != "YouTube" && quality != "mp3") {
                // Make the list thumbnail now, from a real frame of the file.
                // Facebook's stored thumbnail URL is signed and stops working
                // after a while, and its videos often fade in from black -
                // a frame picked here (not the first seconds) keeps the
                // Facebook list looking like the YouTube one. Best effort:
                // a failure here never fails the finished download.
                runCatching {
                    val publishedPath = published?.toString().orEmpty()
                    // Only when the download produced no remote thumbnail at
                    // all: a real poster stays preferred, and the fixed
                    // frame fallback in the lists covers expiring URLs later.
                    if (DownloadStore.get(this, id)?.thumbnailUrl.isNullOrBlank() && publishedPath.isNotBlank()) {
                        ThumbnailCache.loadLocal(this, publishedPath)?.let { ThumbnailCache.put(this, publishedPath, it) }
                    }
                }
            }
            if (youtube) {
                youtubeRun?.commitIfChanged()
                youtubeRun?.selection?.let { selection ->
                    if (selection.source != YoutubeCookieSource.NONE) {
                        CookieStore.recordResult(this, selection.source, selection.name, "OK", selection.health?.validation(), false)
                    }
                }
            }
            updateTask(
                id, title = title, progress = 100, status = "completed", quality = actualQuality,
                outputPath = published?.toString() ?: "",
                downloadedBytes = publishSize, totalBytes = publishSize,
                sizeLabel = DownloadStore.formatBytes(publishSize), speed = "", eta = "", error = note
            )
            if (youtube) {
                youtubeSucceeded = true
                youtubeReason = "OK"
                YoutubeCookieVerification.clearFailure(url)
                if (note.isNotBlank()) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(this, note, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        } catch (e: Exception) {
            if (current()) {
                val cur = DownloadStore.get(this, id)
                if (cur != null && cur.status != "paused") {
                    if (youtube) {
                        val failure = e as? YoutubeTaskFailure
                        val raw = failure?.raw ?: e.message.orEmpty()
                        val code = failure?.code ?: classifyYoutubeError(raw)
                        val local = failure?.local ?: initialSelection.intendedProblem
                        youtubeReason = code.name
                        failure?.source?.let { youtubeSource = it }
                        val message = youtubeFailureMessage(code, raw, local?.validation(), failure?.ambiguous ?: false, vpn,
                            failure?.localSource ?: initialSelection.intendedSource)
                        YoutubeCookieVerification.rememberFailure(url)
                        updateTask(id, status = "failed", speed = "", eta = "", error = message.render())
                    } else {
                        updateTask(id, status = "failed", speed = "", eta = "", error = friendlyError(e.message, url, lastAttempt))
                    }
                }
                destroyTaskProcess(id, processId)
            }
        } finally {
            YoutubeDLManager.endOperation()
            if (youtube) YoutubeCookieVerification.endDownload()
            youtubeRun?.close()
            if (youtube) {
                val state = DownloadStore.get(this, id)?.status
                if (state == "paused" || state == "cancelled") youtubeReason = state?.uppercase() ?: youtubeReason
                val result = if (youtubeSucceeded) "ok" else if (state == "paused" || state == "cancelled") state else "fail"
                Log.i(TAG, "YT download: vpn=$vpn cookies=${youtubeSource.label} result=$result reason=$youtubeReason route=${lastAttempt ?: "none"}")
            }
            if (current()) {
                running.remove(id, processId)
                if (DownloadStore.get(this, id)?.status == "completed") DownloadStorage.deleteWorkDirectory(workDir)
            } else if (youtube && running[id] == processId && DownloadStore.get(this, id) == null) {
                running.remove(id, processId)
                destroyTaskProcess(id, processId)
            }
            liveTasks.remove(id)
            runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
            if (running.isEmpty()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun executeYoutubeTask(
        id: String,
        url: String,
        quality: String,
        workDir: File,
        processId: String,
        isResume: Boolean,
        vpnAtClick: Boolean,
        initial: CookieProvider.Selection,
        current: () -> Boolean,
        paused: () -> Boolean,
        onVpn: (Boolean) -> Unit,
        onSource: (YoutubeCookieSource) -> Unit,
        onRoute: (String) -> Unit
    ): YoutubeOutcome? {
        // Start with cookies immediately if a VPN was already connected. A VPN connected after
        // a direct start is watched separately for four seconds, without delaying direct startup.
        val taskStartedAt = System.nanoTime()
        val videoId = LinkMetadataFetcher.youtubeVideoId(url)
        var activeVpn = isVpnActive(this)
        var selection = if (activeVpn) {
            if (vpnAtClick && initial.source != YoutubeCookieSource.NONE) initial else CookieProvider.forVpn(this, true)
        } else CookieProvider.none()
        var cookieSelection = selection.takeIf { it.source != YoutubeCookieSource.NONE }
        var probeCompleted = activeVpn
        val mode = YoutubeDownloadPolicy.mode(activeVpn, selection.source)
        runCatching { File(workDir, MODE_FILE).writeText(mode) }
        var usedSource = YoutubeCookieSource.NONE
        var intended = selection.intendedProblem
        var intendedSource = selection.intendedSource
        var intendedName = selection.intendedName
        var retry = false
        var cookieRecovery = V3_FULL_COOKIE_SUFFIX
        var anonymousRoute = NO_COOKIES
        var anonymousAttempted = false
        var anonymousRecoveryAttempted = false
        var attemptIndex = 0
        var recordedIntended: String? = null
        var run: CookieProvider.Run? = null
        var handedOff = false
        var bestDiagnostic = ""
        var bestDiagnosticRank = Int.MAX_VALUE
        var cookieStartedAt = 0L
        var anonymousStartedAt = 0L
        var vpnDisconnectedAt: Long? = null
        val rotationRoutes = mutableSetOf<String>()
        var rotationCount = 0

        fun taskElapsed(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - taskStartedAt)

        fun cookieElapsed(): Long = if (cookieStartedAt == 0L) 0L else
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cookieStartedAt)

        fun anonymousElapsed(): Long = if (anonymousStartedAt == 0L) 0L else
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - anonymousStartedAt)

        fun probeVpn(transferred: Boolean): Boolean {
            if (probeCompleted) return false
            val elapsed = taskElapsed()
            // Only a VPN connected after an initially anonymous start reaches this probe.
            // It never delays direct startup; real bytes are allowed to finish uninterrupted.
            val connected = isVpnActive(this)
            if (connected) {
                probeCompleted = true
                activeVpn = true
                onVpn(true)
                cookieSelection = CookieProvider.forVpn(this, true).takeIf { it.source != YoutubeCookieSource.NONE }
                return YoutubeDownloadPolicy.handoffToCookies(true, cookieSelection != null, transferred, anonymousAttempted)
            }
            if (activeVpn) {
                activeVpn = false
                onVpn(false)
            }
            if (YoutubeDownloadPolicy.probeDue(elapsed)) probeCompleted = true
            return false
        }

        fun vpnLost(): Boolean {
            val now = System.nanoTime()
            if (isVpnActive(this)) {
                vpnDisconnectedAt = null
                return false
            }
            if (vpnDisconnectedAt == null) vpnDisconnectedAt = now
            return YoutubeDownloadPolicy.disconnectedFor(vpnDisconnectedAt?.let { TimeUnit.NANOSECONDS.toMillis(it) },
                TimeUnit.NANOSECONDS.toMillis(now))
        }

        fun waitForRetry(delayMs: Long): Boolean {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMs)
            while (current() && !paused()) {
                if (vpnLost()) return true // The caller switches to direct immediately after a sustained loss.
                val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (remaining <= 0L) return true
                Thread.sleep(minOf(250L, remaining))
            }
            return false
        }

        fun vpnStillConnected(): Boolean {
            while (current() && !paused()) {
                if (vpnLost()) return false
                if (vpnDisconnectedAt == null) return true
                Thread.sleep(250L)
            }
            return false
        }

        fun selectForVpn(connected: Boolean) {
            run?.close()
            run = null
            selection = if (connected) cookieSelection ?: CookieProvider.forVpn(this, true) else CookieProvider.none()
            cookieSelection = selection.takeIf { it.source != YoutubeCookieSource.NONE }
            intended = selection.intendedProblem
            intendedSource = selection.intendedSource
            intendedName = selection.intendedName
            cookieRecovery = V3_FULL_COOKIE_SUFFIX
            retry = false
            anonymousRoute = NO_COOKIES
            anonymousAttempted = false
            anonymousRecoveryAttempted = false
            bestDiagnostic = ""
            bestDiagnosticRank = Int.MAX_VALUE
            cookieStartedAt = 0L
            anonymousStartedAt = 0L
            vpnDisconnectedAt = null
            rotationRoutes.clear()
            rotationCount = 0
        }

        fun recordIntended() {
            val problem = intended?.takeUnless { it.usable } ?: return
            val key = "${intendedSource.label}:$intendedName:${problem.state.name}"
            if (recordedIntended == key) return
            recordedIntended = key
            CookieStore.recordResult(this, intendedSource, intendedName, problem.state.name, problem.validation(), true)
        }

        fun route(selection: CookieProvider.Selection): String =
            if (selection.source == YoutubeCookieSource.NONE) anonymousRoute else selection.route + cookieRecovery
        fun cached(selection: CookieProvider.Selection): File? {
            if (!isResume || retry) return null
            val saved = YoutubeResumeCache.readRoute(workDir)
            val info = YoutubeResumeCache.infoRoute(workDir)
            fun matches(value: String?): Boolean = if (selection.source == YoutubeCookieSource.NONE)
                value != null && isNoCookiesAttempt(value) else value == selection.route + V3_FULL_COOKIE_SUFFIX
            val usableInfo = info?.takeIf { matches(it) }?.let { route ->
                YoutubeResumeCache.usable(workDir, videoId, route)?.let { route to it }
            }
            // An info-route marker is written even when extraction fails before bytes.
            // Only a real manifest or a route remembered after bytes may be reused.
            val candidate = usableInfo?.first ?: saved?.takeIf { matches(it) }
            if (selection.source != YoutubeCookieSource.NONE && candidate != null) {
                cookieRecovery = V3_FULL_COOKIE_SUFFIX
            }
            return usableInfo?.second
        }
        fun starting(note: String = "") {
            val task = DownloadStore.get(this, id)
            val hasBytes = (task?.downloadedBytes ?: 0L) > 0L
            updateTask(id, title = if (DownloadStore.isPlaceholderTitle(task?.title)) STARTING_TITLE else null,
                progress = if (hasBytes) task?.progress else 0, status = "downloading",
                downloadedBytes = if (hasBytes) task?.downloadedBytes else 0L,
                totalBytes = if (hasBytes) task?.totalBytes else 0L,
                speed = "", eta = "", sizeLabel = if (hasBytes) task?.sizeLabel else "", error = note)
        }

        try {
            while (true) {
                if (!current() || paused()) return null
                // The click-time selection is reused only while VPN is connected. A direct task
                // never consults a saved selection unless Android actually detects a late VPN.
                if (selection.source == YoutubeCookieSource.NONE && cookieSelection == null && activeVpn && !isVpnActive(this)) {
                    activeVpn = false
                }
                onVpn(activeVpn)
                recordIntended()
                val source = selection.source
                if (source == YoutubeCookieSource.NONE) {
                    if (!activeVpn || cookieSelection == null) {
                        run?.close()
                        run = null
                    }
                } else if (run?.selection?.source != source || run?.selection?.name != selection.name) {
                    run?.close()
                    run = null
                }
                if (source != YoutubeCookieSource.NONE) {
                    // Reuse the private jar across client retries so a server cookie refresh is
                    // retained for the next route, but commit to a named set only on success.
                    if (run == null) run = CookieProvider.open(this, selection)
                    if (run == null && activeVpn && !isVpnActive(this)) {
                        if (!vpnStillConnected()) {
                            selectForVpn(false)
                            activeVpn = false
                            onVpn(false)
                            continue
                        }
                        run = CookieProvider.open(this, selection)
                    }
                    if (run == null) {
                        val checked = if (source == YoutubeCookieSource.CUSTOM) CookieStore.customHealth(this, selection.name)
                            else CookieStore.defaultHealth(this)
                        val health = if (checked.usable) CookieStore.CookieHealth(true, false, false, false, 0, 0L,
                            "The cookie file could not be read or copied. Import it again in YouTube Sign-in.",
                            CookieState.FILE_MISSING) else checked
                        if (intended == null || intended?.usable == true) {
                            intended = health
                            intendedSource = source
                            intendedName = selection.name
                        }
                        if (source == YoutubeCookieSource.CUSTOM && activeVpn) {
                            val fallback = CookieProvider.defaultSelection(this)
                            if (fallback.source == YoutubeCookieSource.DEFAULT) {
                                selection = fallback
                                cookieSelection = fallback
                                continue
                            }
                        }
                        if (activeVpn) {
                            recordIntended()
                            cookieSelection = null
                            anonymousAttempted = true
                            selection = CookieProvider.none()
                            starting("Trying YouTube without cookies…")
                            continue
                        }
                        selection = CookieProvider.none()
                        continue
                    }
                }
                if (source == YoutubeCookieSource.NONE && activeVpn && anonymousStartedAt == 0L) {
                    anonymousStartedAt = System.nanoTime()
                }
                usedSource = source
                onSource(source)
                if (source != YoutubeCookieSource.NONE && activeVpn && cookieStartedAt == 0L) {
                    cookieStartedAt = System.nanoTime()
                } else if (source == YoutubeCookieSource.NONE && DownloadStore.get(this, id)?.error.isNullOrBlank()) {
                    updateTask(id, error = "Downloading directly…")
                }
                val attemptMode = YoutubeDownloadPolicy.mode(activeVpn, source)
                runCatching { File(workDir, MODE_FILE).writeText(attemptMode) }
                val seed = DownloadStore.get(this, id)
                val resumeInfo = cached(selection)
                val attemptRoute = if (resumeInfo != null && source == YoutubeCookieSource.NONE) {
                    YoutubeResumeCache.infoRoute(workDir)?.takeIf { isNoCookiesAttempt(it) } ?: route(selection)
                } else route(selection)
                val attemptId = "$processId-${++attemptIndex}"
                val client = if (source == YoutubeCookieSource.NONE) attemptRoute else YoutubeV3CookiePolicy.client(cookieRecovery)
                onRoute(client)
                if (source != YoutubeCookieSource.NONE && activeVpn) {
                    updateTask(id, error = "Trying YouTube cookies…")
                }
                Log.i(TAG, "YT route: vpn=$activeVpn cookies=${source.label} attempt=$attemptIndex client=$client")
                activeProcesses[id] = attemptId
                try {
                    runPass(id, url, quality, workDir, attemptId, attemptMode,
                        seed?.downloadedBytes ?: 0L, seed?.totalBytes ?: 0L, current, attemptRoute, resumeInfo, run?.file,
                        source != YoutubeCookieSource.NONE && activeVpn,
                        if (source != YoutubeCookieSource.NONE && activeVpn)
                            YoutubeV3CookiePolicy.timeoutMs(cookieRecovery, YoutubeDownloadPolicy.timeoutMs(activeVpn, source, cookieElapsed(), anonymousElapsed()))
                        else YoutubeDownloadPolicy.timeoutMs(activeVpn, source, cookieElapsed(), anonymousElapsed()),
                        if (source == YoutubeCookieSource.NONE && !probeCompleted) ::probeVpn else null)
                    if (!current() || paused()) return null
                    YoutubeResumeCache.rememberRoute(workDir, attemptRoute, source == YoutubeCookieSource.NONE)
                    if (source == YoutubeCookieSource.NONE) {
                        run?.close()
                        run = null
                    }
                    handedOff = true
                    return YoutubeOutcome(selection, usedSource, run)
                } catch (f: PassFailure) {
                    if (!current() || paused()) return null
                    val raw = f.message.orEmpty()
                    if (raw.contains(COOKIE_HANDOFF_MARK)) {
                        if (cookieSelection != null && activeVpn) {
                            selectForVpn(true)
                            YoutubeResumeCache.clear(workDir)
                            starting("Trying YouTube cookies…")
                            continue
                        }
                        throw YoutubeTaskFailure(raw, YoutubeErrorCode.NETWORK, usedSource)
                    }
                    if (raw.contains(VPN_CHANGED_MARK)) {
                        if (activeVpn) {
                            selectForVpn(false)
                            activeVpn = false
                            onVpn(false)
                            YoutubeResumeCache.clear(workDir)
                            starting()
                            continue
                        }
                        throw YoutubeTaskFailure(raw, YoutubeErrorCode.NETWORK, usedSource)
                    }
                    if (source == YoutubeCookieSource.NONE && !anonymousAttempted &&
                        (!probeCompleted || (activeVpn && cookieSelection != null))) {
                        // Check immediately on an early direct error, but never wait four seconds when
                        // VPN is off. The v0.04 anonymous recovery below must start without delay.
                        if (!probeCompleted) probeVpn(false)
                        if (activeVpn && cookieSelection != null && !f.transferStarted) {
                            selectForVpn(true)
                            YoutubeResumeCache.clear(workDir)
                            starting("Trying YouTube cookies…")
                            continue
                        }
                    }
                    val code = classifyYoutubeError(raw)
                    val diagnosticRank = raw.lines().minOfOrNull { youtubeDiagnosticRank(it) } ?: Int.MAX_VALUE
                    if (diagnosticRank < bestDiagnosticRank) {
                        bestDiagnostic = raw
                        bestDiagnosticRank = diagnosticRank
                    }
                    Log.i(TAG, "YT route: vpn=$activeVpn cookies=${source.label} attempt=$attemptIndex client=$client result=failed reason=${code.name}")
                    if (source != YoutubeCookieSource.NONE) {
                        if (code == YoutubeErrorCode.COOKIES_ROTATED) {
                            rotationRoutes.add(cookieRecovery)
                            rotationCount = rotationRoutes.size
                        }
                        CookieStore.recordResult(this, source, selection.name, code.name, selection.health?.validation(),
                            if (code == YoutubeErrorCode.COOKIES_ROTATED && rotationCount >= 2) true else null)
                    }
                    if (resumeInfo != null) YoutubeResumeCache.clear(workDir)
                    val anonymousRetry = YoutubeDownloadPolicy.retryAnonymous(activeVpn, source, cookieSelection != null,
                        f.transferStarted, anonymousRecoveryAttempted, code)
                    if (anonymousRetry) {
                        // Restore v0.04's single token-free recovery. It is still anonymous/direct:
                        // no cookies, no alternate mode, and no delay on a VPN-off bot/network/JS failure.
                        anonymousRecoveryAttempted = true
                        retry = true
                        anonymousRoute = if (attemptRoute == NO_COOKIES_RECOVERY) NO_COOKIES_WEBPAGE else NO_COOKIES_RECOVERY
                        YoutubeResumeCache.clear(workDir)
                        starting()
                        continue
                    }
                    var elapsed = cookieElapsed()
                    val canRetryCookie = YoutubeDownloadPolicy.retryCookie(activeVpn, source, f.transferStarted, elapsed, code, raw)
                    if (source != YoutubeCookieSource.NONE && activeVpn && !anonymousAttempted && elapsed < YoutubeDownloadPolicy.COOKIE_WINDOW_MS) {
                        if (!vpnStillConnected()) {
                            selectForVpn(false)
                            activeVpn = false
                            onVpn(false)
                            YoutubeResumeCache.clear(workDir)
                            starting()
                            continue
                        }
                        // Only transient failures deserve a retry delay; a definitive failure
                        // should not idle for the rest of the two-minute maximum window.
                        val delay = if (canRetryCookie) YoutubeDownloadPolicy.retryDelayMs(elapsed, code) else 0L
                        if (delay > 0L && !waitForRetry(delay)) return null
                        if (!vpnStillConnected()) {
                            selectForVpn(false)
                            activeVpn = false
                            onVpn(false)
                            YoutubeResumeCache.clear(workDir)
                            starting()
                            continue
                        }
                        elapsed = cookieElapsed()
                        if (canRetryCookie && elapsed < YoutubeDownloadPolicy.COOKIE_WINDOW_MS) {
                            // Retry this route only; the next route gets a fresh window below.
                            if (code == YoutubeErrorCode.COOKIES_ROTATED) run?.restore()
                            retry = true
                            YoutubeResumeCache.clear(workDir)
                            continue
                        }
                    }
                    if (YoutubeCookieRoutes.shouldTryAnonymousAfterCookies(activeVpn, source, anonymousAttempted, f.transferStarted, elapsed) ||
                        (activeVpn && source != YoutubeCookieSource.NONE && !anonymousAttempted && !f.transferStarted && !canRetryCookie)) {
                        anonymousAttempted = true
                        selection = CookieProvider.none()
                        cookieSelection = null
                        anonymousRoute = NO_COOKIES
                        run?.close()
                        run = null
                        YoutubeResumeCache.clear(workDir)
                        starting("Trying YouTube without cookies…")
                        continue
                    }
                    if (YoutubeDownloadPolicy.retryVpnAnonymous(activeVpn, source, f.transferStarted, anonymousElapsed(), code)) {
                        val remaining = YoutubeDownloadPolicy.VPN_ANONYMOUS_WINDOW_MS - anonymousElapsed()
                        if (remaining > 0L && !waitForRetry(minOf(YoutubeDownloadPolicy.vpnAnonymousRetryDelayMs(code), remaining))) return null
                        if (!vpnStillConnected()) {
                            selectForVpn(false)
                            activeVpn = false
                            onVpn(false)
                            YoutubeResumeCache.clear(workDir)
                            starting()
                            continue
                        }
                        if (anonymousElapsed() < YoutubeDownloadPolicy.VPN_ANONYMOUS_WINDOW_MS) {
                            retry = true
                            YoutubeResumeCache.clear(workDir)
                            starting("Trying YouTube without cookies…")
                            continue
                        }
                    }
                    recordIntended()
                    val finalRaw = if (bestDiagnostic.isNotBlank() && bestDiagnosticRank < diagnosticRank &&
                        bestDiagnosticRank <= 2 && !(code == YoutubeErrorCode.COOKIES_ROTATED && rotationCount >= 2)) {
                        // Keep a concrete diagnostic from any route when later clients return only
                        // a generic no-format/timeout result; never expose cookie values.
                        listOf(raw, bestDiagnostic).filter { it.isNotBlank() }.distinct().joinToString("\n")
                    } else raw
                    val finalCode = if (finalRaw != raw) classifyYoutubeError(bestDiagnostic) else code
                    throw YoutubeTaskFailure(finalRaw, finalCode, usedSource, intended, retry && code == YoutubeErrorCode.BOT_CHECK, intendedSource)
                } finally {
                    activeProcesses.remove(id, attemptId)
                }
            }
        } finally {
            if (!handedOff) run?.close()
        }
    }

    /** The existing single normal attempt (and runtime repair) for every non-YouTube site. */
    private fun executeNonYoutubeTask(
        id: String, url: String, quality: String, workDir: File, processId: String, isResume: Boolean,
        current: () -> Boolean, paused: () -> Boolean
    ): Boolean {
        val mode = "normal"
        runCatching { File(workDir, MODE_FILE).writeText(mode) }
        val platform = LinkParser.detectPlatform(url)
        val isFacebook = platform == "Facebook"
        // Facebook sometimes answers the first request without any playable
        // data ("No video found") although the post is public. The plugin
        // already retries inside the same process; this is the outer safety
        // net: a pass as Facebook's own crawler, then one plain retry for a
        // transient network failure. The normal working path is unchanged
        // and is never slowed down by these extra passes.
        val variants = mutableListOf(false)
        if (isFacebook && quality != "mp3") variants += true
        if (isFacebook) variants += false
        var restoredRuntime = false
        var midTransferRetries = 0
        var lastFailure: PassFailure? = null
        var variantIndex = 0
        val fbInfoFile = File(workDir, FB_INFO_FILE)
        while (variantIndex < variants.size) {
            if (!current() || paused()) return false
            val crawler = variants[variantIndex]
            val seed = DownloadStore.get(this, id)
            // A previous attempt of this same task already extracted Facebook
            // successfully: load that result instead of paying for the page
            // round-trips again. This is what makes Retry start fast.
            val resumeInfo = if (isFacebook && fbInfoFile.isFile && fbInfoFile.length() > 0) fbInfoFile else null
            try {
                runPass(id, url, quality, workDir, processId, mode, seed?.downloadedBytes ?: 0L,
                    seed?.totalBytes ?: 0L, current, NO_COOKIES, resumeInfo = resumeInfo,
                    timeoutMs = if (isFacebook) FACEBOOK_START_TIMEOUT_MS else null,
                    facebookCrawler = crawler)
                return true
            } catch (f: PassFailure) {
                if (!current() || paused()) return false
                lastFailure = f
                val msg = f.message.orEmpty().lowercase()
                val runtimeCorruption = !f.transferStarted && (msg.contains("zipimport") || msg.contains("bad local file header") ||
                    msg.contains("zipimporterror") || msg.contains("can't find '__main__'"))
                if (runtimeCorruption && !restoredRuntime) {
                    restoredRuntime = true
                    Log.w(TAG, "Runtime archive corrupted; restoring bundled engine and retrying pass immediately")
                    YoutubeDLManager.forceRestoreBundled(this)
                    try {
                        runPass(id, url, quality, workDir, processId, mode, seed?.downloadedBytes ?: 0L,
                            seed?.totalBytes ?: 0L, current, NO_COOKIES, resumeInfo = resumeInfo,
                            timeoutMs = if (isFacebook) FACEBOOK_START_TIMEOUT_MS else null,
                            facebookCrawler = crawler)
                        return true
                    } catch (retry: PassFailure) {
                        if (!current() || paused()) return false
                        lastFailure = retry
                        if (retry.transferStarted || (seed?.downloadedBytes ?: 0L) > 0L) {
                            if (isTransferRetryable(retry.message.orEmpty().lowercase()) && midTransferRetries < 2) {
                                midTransferRetries++
                                Log.w(TAG, "Transfer interrupted; resuming download (${midTransferRetries}/2)")
                                runCatching { Thread.sleep(1_000L) }
                                continue
                            }
                            break
                        }
                        cleanupFailedPass(workDir, isResume)
                        continue
                    }
                }
                if (f.transferStarted || (seed?.downloadedBytes ?: 0L) > 0L) {
                    // The connection dropped mid-transfer (another app took
                    // the network, the server closed a slow download, ...).
                    // yt-dlp already retried internally, so resume the same
                    // file here (--continue keeps the .part) instead of
                    // leaving the task failed exactly where it stopped.
                    if (isTransferRetryable(msg) && midTransferRetries < 2) {
                        midTransferRetries++
                        Log.w(TAG, "Transfer interrupted; resuming download (${midTransferRetries}/2)")
                        runCatching { Thread.sleep(1_000L) }
                        continue
                    }
                    break
                }
                if (resumeInfo != null) {
                    // The cached signed URLs most likely expired; drop the
                    // cache so the next variant extracts fresh instead of
                    // failing on the same dead addresses again.
                    runCatching { fbInfoFile.delete() }
                }
                cleanupFailedPass(workDir, isResume)
                // Only failures before the first byte can be fixed by trying
                // another request shape. Definitive transfer errors stop here.
                if (!isFacebookRetryable(msg)) break
                variantIndex++
            }
        }
        val failure = lastFailure ?: return false
        throw (failure.cause as? Exception ?: failure)
    }

    /** Remove leftovers of a failed pre-transfer pass so the next variant starts clean. */
    private fun cleanupFailedPass(workDir: File, isResume: Boolean) {
        if (isResume) return
        workDir.listFiles()?.forEach {
            if (it.name != MODE_FILE && it.name != FB_INFO_FILE && it.name != YoutubeResumeCache.ROUTE_FILE && it.name != YoutubeNetworkRoute.FILE) it.deleteRecursively()
        }
    }

    /** True when a started transfer died from a dropped connection and a resumed pass can continue it. */
    private fun isTransferRetryable(msg: String): Boolean =
        msg.contains("connection abort") || msg.contains("connection reset") ||
            msg.contains("connection closed") || msg.contains("timed out") ||
            msg.contains("urlopen error") || msg.contains("unable to download") ||
            msg.contains("network is unreachable") || msg.contains("name resolution") ||
            msg.contains("unable to resolve host") || msg.contains("http error 502") ||
            msg.contains("http error 503") || msg.contains("http error 504")

    /**
     * True when a Facebook failure happened during extraction (nothing was
     * downloaded yet) and a fresh pass with another request shape can help:
     * empty Facebook answers, login walls, unreachable pages and timeouts.
     */
    private fun isFacebookRetryable(msg: String): Boolean =
        msg.contains("no video found") || msg.contains("login required") ||
            msg.contains("must log in") || msg.contains("age-restricted") ||
            msg.contains("requires authentication") || msg.contains("unable to download webpage") ||
            msg.contains("unable to download api page") || msg.contains("asghar_timeout") ||
            msg.contains("timed out") || msg.contains("connection reset") ||
            msg.contains("network is unreachable") || msg.contains("urlopen error") ||
            msg.contains("name resolution") || msg.contains("unable to resolve host")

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
        cookieFile: File? = null,
        vpnAtStart: Boolean? = null,
        timeoutMs: Long? = null,
        probeVpn: ((Boolean) -> Boolean)? = null,
        facebookCrawler: Boolean = false
    ) {
        val platform = LinkParser.detectPlatform(url)
        // Anonymous requests always use Android default, just like v0.04; only a cookie pass
        // with a real VPN may select the physical route.
        val vpnConnected = platform == "YouTube" && cookieFile != null && (vpnAtStart ?: isVpnActive(this))
        // V3 used Android's default route, including the connected VPN. Do not bypass it.
        val physicalRoute: YoutubeNetworkRoute.Route? = null
        var usePhysicalRoute = false
        if (platform == "YouTube") {
            usePhysicalRoute = physicalRoute != null && YoutubeNetworkRoute.prepare(workDir, physicalRoute)
            if (!usePhysicalRoute && !YoutubeNetworkRoute.prepare(workDir, null))
                throw IllegalStateException("Cannot clear previous network route")
            if (vpnConnected) Log.i(TAG, "YT network: physical=${physicalRoute?.transport ?: "unavailable"} prepared=$usePhysicalRoute")
            if (resumeInfo == null) YoutubeResumeCache.beginInfo(workDir, cookieSet, isNoCookiesAttempt(cookieSet))
        }
        val request = buildRequest(url, quality, workDir, mode, cookieSet, resumeInfo, cookieFile, usePhysicalRoute, facebookCrawler)
        val existingFiles = workDir.listFiles()?.toList().orEmpty()
        val tracker = com.asghar.downloader.utils.DownloadStreamTracker(seedDownloaded, existingFiles.filter { it.isFile }).apply {
            // Do not assume a single stream before YouTube reports selected formats.
            isMultiStream = platform == "YouTube" || platform == "Facebook"
        }
        var lastUiUpdate = 0L
        val transferStarted = java.util.concurrent.atomic.AtomicBoolean(false)
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        val timeoutAt = java.util.concurrent.atomic.AtomicLong(0L)
        val jsDeadlineScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
        val lastError = java.util.concurrent.atomic.AtomicReference<String>("")
        val lastWarning = java.util.concurrent.atomic.AtomicReference<String>("")
        val lastStage = java.util.concurrent.atomic.AtomicReference<String>("")
        val playerRefusal = java.util.concurrent.atomic.AtomicReference<String>("")
        val rotationWarning = java.util.concurrent.atomic.AtomicReference<String>("")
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
                if (platform != "YouTube") Log.w(TAG, "Runtime on disk looks incomplete before pass; restoring bundled yt-dlp")
                YoutubeDLManager.forceRestoreBundled(this)
            }
        }

        // The watchdog is stopped only by real bytes, never by title/thumbnail or Destination.
        val limitMs = timeoutMs ?: YoutubeDownloadPolicy.DIRECT_TIMEOUT_MS
        val watchdog = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "watchdog-$id").apply { isDaemon = true }
        }
        watchdog.schedule(Runnable {
            if (platform != "YouTube" && !finished.get() && !transferStarted.get() && current() &&
                DownloadStore.get(this@DownloadService, id)?.error.isNullOrBlank()) {
                updateTask(id, error = startNote(url, lastStage.get()))
            }
        }, 5, TimeUnit.SECONDS)
        fun expire() {
            if (finished.get() || transferStarted.get() || !current()) return
            if (timedOut.compareAndSet(false, true)) {
                timeoutAt.set(System.nanoTime())
                runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
            }
        }
        watchdog.schedule(Runnable { expire() }, limitMs, TimeUnit.MILLISECONDS)

        fun executeOutput(callback: (Float, Long, String) -> Unit) {
            if (platform != "YouTube") {
                YoutubeDL.getInstance().execute(request, processId, callback)
                return
            }
            // The library's 0.18.1 overload merges stderr for live warnings. The outer wait
            // also bounds a killed process whose child may still hold a pipe open.
            val result = FutureTask<Unit> {
                if (!finished.get()) YoutubeDL.getInstance().execute(request, processId, true, callback)
                Unit
            }
            thread(name = "youtube-process-$id", isDaemon = true) { result.run() }
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limitMs + 3_000L)
            var vpnDisconnectedAt: Long? = null
            while (true) {
                if (!current()) { result.cancel(true); return }
                if (probeVpn != null && probeVpn(transferStarted.get()) && !transferStarted.get() && !result.isDone) {
                    // Stop the anonymous child before starting cookies, without disturbing real bytes.
                    finished.set(true)
                    runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
                    result.cancel(true)
                    throw IllegalStateException(COOKIE_HANDOFF_MARK)
                }
                if (vpnAtStart == true && cookieFile != null && !transferStarted.get()) {
                    val now = System.nanoTime()
                    if (isVpnActive(this)) vpnDisconnectedAt = null
                    else if (vpnDisconnectedAt == null) vpnDisconnectedAt = now
                    if (YoutubeDownloadPolicy.disconnectedFor(vpnDisconnectedAt?.let { TimeUnit.NANOSECONDS.toMillis(it) },
                            TimeUnit.NANOSECONDS.toMillis(now))) {
                        finished.set(true)
                        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
                        result.cancel(true)
                        throw IllegalStateException(VPN_CHANGED_MARK)
                    }
                }
                try {
                    result.get(if (probeVpn != null) YoutubeDownloadPolicy.VPN_POLL_MS else 1_000L, TimeUnit.MILLISECONDS)
                    return
                } catch (_: TimeoutException) {
                    if (timedOut.get() && (System.nanoTime() >= deadline ||
                            (timeoutAt.get() > 0L && System.nanoTime() >= timeoutAt.get() + TimeUnit.SECONDS.toNanos(3)))) {
                        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
                        result.cancel(true)
                        throw IllegalStateException(TIMEOUT_MARK)
                    }
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
            }
        }

        try {
            executeOutput { _, _, line ->
                if (!current() || (platform == "YouTube" && finished.get())) return@executeOutput
                val text = line.orEmpty()
                var titleFromLine: String? = null
                var speedStr: String? = null
                var facebookEta: String? = null
                var interesting = false

                if (text.isNotBlank()) {
                    val routeLine = text.trim()
                    if (platform == "YouTube") {
                        youtubeStage(routeLine)?.let { stage ->
                            lastStage.set(stage)
                            // Stage names are diagnostics only. The visible mode stays fixed so it
                            // cannot flicker between clients every few seconds.
                            if (cookieFile == null && stage == "YouTube JavaScript challenge" &&
                                (routeLine.contains("ASGHAR_JS_START") || routeLine.contains("Solving JS", true)) &&
                                jsDeadlineScheduled.compareAndSet(false, true)) {
                                watchdog.schedule(Runnable { if (lastStage.get() == stage) expire() },
                                    YoutubeDownloadPolicy.DIRECT_JS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                            }
                        }
                        val warningCode = classifyYoutubeError(routeLine)
                        if ((routeLine.startsWith("WARNING:", true) && warningCode in setOf(YoutubeErrorCode.NETWORK, YoutubeErrorCode.JS_CHALLENGE)) ||
                            routeLine.contains("ASGHAR_JS_TIMEOUT")) {
                            lastWarning.set(routeLine)
                            if (routeLine.contains("ASGHAR_JS_TIMEOUT")) {
                                watchdog.schedule(Runnable { if (!finished.get() && !transferStarted.get()) expire() }, 2, TimeUnit.SECONDS)
                            }
                        }
                    }
                    if (platform == "YouTube" && youtubePlayerRefusal(routeLine)) {
                        playerRefusal.compareAndSet("", if (routeLine.startsWith("ERROR:", true)) routeLine
                            else "ERROR: ${routeLine.removePrefix("WARNING:").trim()}")
                    }
                    if (platform == "YouTube" && cookieFile != null && vpnAtStart == true &&
                        (routeLine.startsWith("WARNING:", true) || routeLine.startsWith("ERROR:", true)) &&
                        classifyYoutubeError(routeLine) == YoutubeErrorCode.COOKIES_ROTATED) {
                        rotationWarning.compareAndSet("", routeLine)
                    }
                    if (!routeLine.startsWith("ASGHAR_NETWORK:") && (text.contains("ERROR:", true) || text.contains("unable to download video data", true) ||
                        (text.contains("HTTP Error 403", true) && !text.contains("WARNING:", true)))) {
                        if (platform == "YouTube") {
                            lastError.updateAndGet { previous ->
                                if (previous.isBlank() || youtubeDiagnosticRank(routeLine) <= youtubeDiagnosticRank(previous)) routeLine else previous
                            }
                        } else lastError.set(routeLine)
                    }
                    if (platform == "Facebook") {
                        com.asghar.downloader.utils.FacebookProgressMetadata.parse(text)?.let { info ->
                            tracker.isMultiStream = info.multi
                            tracker.exactTotal = info.exactTotal
                            tracker.estimatedTotal = info.estimatedTotal
                            val clean = DownloadStore.cleanTitle(info.title)
                                .takeUnless { it.equals("NA", true) || it.equals("None", true) }.orEmpty()
                            updateTask(id, title = clean.takeIf { it.isNotBlank() && !DownloadStore.isPlaceholderTitle(it) },
                                thumbnailUrl = smallThumbnail(info.thumbnail))
                        }
                    }
                    INFO_RE.find(text)?.let { info ->
                        fun size(v: String) = v.trim().toDoubleOrNull()?.toLong() ?: 0L
                        val single = size(info.groupValues[1])
                        val first = size(info.groupValues[2])
                        val second = size(info.groupValues[3])
                        val duration = info.groupValues[4].trim().toDoubleOrNull() ?: 0.0
                        val tbr1 = info.groupValues[7].trim().toDoubleOrNull() ?: 0.0
                        val approxSecond = size(info.groupValues[8])
                        val thumb = info.groupValues[9].trim()
                        val infoTitle = DownloadStore.cleanTitle(info.groupValues[10])
                            .takeUnless { it.equals("NA", true) || it.equals("None", true) }.orEmpty()

                        // Exact combined total is used ONLY when exact sizes are reported by the manifest.
                        // For YouTube DASH streams, exact Content-Length is fetched per-stream over HTTP,
                        // avoiding 2x-3x inflated sizes from nominal manifest bitrates.
                        val isMulti = tbr1 > 0.0 || approxSecond > 0L || (first > 0L && second > 0L)
                        tracker.isMultiStream = isMulti
                        tracker.exactTotal = when {
                            first > 0L && second > 0L -> first + second
                            !isMulti && single > 0L -> single
                            else -> 0L
                        }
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
                            val total = streamTotal // Exact bytes, never silently substitute an estimate.
                            val estimate = if (platform == "Facebook") parts.getOrNull(2)?.trim()?.toDoubleOrNull()?.toLong() ?: 0L else 0L
                            val rate = parts.getOrNull(3)?.trim()?.toDoubleOrNull() ?: 0.0
                            val seconds = parts.getOrNull(4)?.trim()?.toDoubleOrNull()?.toInt()
                            if (platform == "Facebook" && !tracker.isMultiStream && seconds != null && seconds > 0)
                                facebookEta = DownloadStore.formatEta(seconds)
                            val fileName = if (parts.size >= 6) {
                                parts.subList(5, parts.size).joinToString("|").trim().takeIf { it.isNotBlank() && it != "NA" }?.let { File(it).name }
                            } else null

                            if (tracker.hasNewBytes(fileName, downloaded)) {
                                transferStarted.set(true)
                                rememberWorkingRoute()
                            }
                            if (downloaded > 0L) {
                                tracker.update(fileName, downloaded, total, estimate)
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
                            if (value != null && unit != null && !text.contains("of ~", ignoreCase = true)) tracker.setStreamTotal(unitToBytes(value, unit))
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
                if (!interesting) return@executeOutput

                val now = System.currentTimeMillis()
                if (now - lastUiUpdate < 350L && titleFromLine == null) return@executeOutput
                lastUiUpdate = now

                val cur = DownloadStore.get(this, id) ?: return@executeOutput
                if (cur.status == "paused" || cur.status == "cancelled") return@executeOutput

                val downloaded = tracker.downloaded
                val exactTotal = if (downloaded > 0L) tracker.total else 0L
                val approximate = if (platform == "Facebook" && downloaded > 0L && exactTotal <= 0L) tracker.estimate else 0L
                val total = if (exactTotal > 0L) exactTotal else approximate
                val speed = speedStr ?: cur.speed
                // Progress is derived from real bytes (the library's own percentage is not
                // reliable with a custom progress template and restarts for every stream).
                val pct = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 99) else 0
                val eta = if (total > downloaded && speed.isNotBlank()) {
                    val bytesPerSec = speedToBytes(speed)
                    if (bytesPerSec > 0) {
                        val seconds = ((total - downloaded) / bytesPerSec).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        DownloadStore.formatEta(seconds)
                    } else ""
                } else facebookEta.orEmpty()
                updateTask(
                    id,
                    title = titleFromLine?.takeIf { DownloadStore.isPlaceholderTitle(cur.title) },
                    progress = pct,
                    status = "downloading",
                    downloadedBytes = downloaded,
                    totalBytes = total,
                    speed = speed,
                    eta = eta,
                    sizeLabel = if (total > 0) DownloadStore.formatBytes(total) else "",
                    error = if (transferStarted.get()) "" else null
                )
            }
            if (platform == "YouTube" && cookieFile != null && rotationWarning.get().isNotBlank() &&
                !timedOut.get() && !transferStarted.get()) {
                val diagnostic = listOf(playerRefusal.get(), rotationWarning.get()).filter { it.isNotBlank() }.joinToString("\n")
                throw PassFailure(false, IllegalStateException(diagnostic))
            }
            if (platform == "YouTube" && timedOut.get() && !transferStarted.get()) {
                throw IllegalStateException(TIMEOUT_MARK)
            }
        } catch (e: Exception) {
            if (platform == "YouTube" && (e.message == VPN_CHANGED_MARK || e.message == COOKIE_HANDOFF_MARK))
                throw PassFailure(transferStarted.get(), e)
            if (platform == "YouTube" && e.message.isNullOrBlank() && lastWarning.get().isNotBlank()) {
                lastError.compareAndSet("", lastWarning.get())
            }
            if (timedOut.get()) lastError.compareAndSet("", TIMEOUT_MARK)
            val rawError = lastError.get()
            val detail = if (timedOut.get() && classifyYoutubeError(rawError) == YoutubeErrorCode.COOKIES_ROTATED) "" else rawError
            val rotation = if (timedOut.get()) "" else rotationWarning.get()
            val combined = listOf(e.message.orEmpty(), detail, playerRefusal.get(), rotation).filter { it.isNotBlank() }.distinct().joinToString("\n")
            val failure = if (combined.isNotBlank() && combined != e.message.orEmpty())
                IllegalStateException(combined, e) else e
            if (timedOut.get()) {
                val stage = lastStage.get().takeIf { it.isNotBlank() }?.let { "ASGHAR_STAGE:$it" }.orEmpty()
                throw PassFailure(transferStarted.get(), IllegalStateException(
                    listOf(TIMEOUT_MARK, detail, playerRefusal.get(), lastWarning.get(), stage).filter { it.isNotBlank() }.distinct().joinToString("\n"), failure))
            }
            if (platform == "YouTube" && classifyYoutubeError(e.message) == YoutubeErrorCode.OTHER &&
                classifyYoutubeError(lastWarning.get()) == YoutubeErrorCode.JS_CHALLENGE) {
                throw PassFailure(transferStarted.get(), IllegalStateException(listOf(e.message.orEmpty(), lastWarning.get())
                    .filter { it.isNotBlank() }.joinToString("\n"), e))
            }
            throw PassFailure(transferStarted.get(), failure)
        } finally {
            finished.set(true)
            watchdog.shutdownNow()
            if (platform == "YouTube" && ((timedOut.get() && !transferStarted.get()) || !current())) {
                runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
            }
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

    /** Show the actual stage; never leave a generic preparation message running for minutes. */
    private fun startNote(url: String, stage: String = ""): String =
        if (LinkParser.detectPlatform(url) == "YouTube") when (stage) {
            "YouTube player API" -> "Connecting to the YouTube player API…"
            "YouTube webpage" -> "Loading the YouTube webpage…"
            "YouTube player script" -> "Loading the YouTube player script…"
            "YouTube JavaScript challenge" -> "Solving the YouTube player challenge…"
            "video stream" -> "Connecting to the video stream…"
            "YouTube extraction" -> "Connecting to YouTube…"
            else -> "Waiting for YouTube to respond…"
        } else "Connecting to server, please wait…"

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
        if (cookieFile != null) return YoutubeV3CookiePolicy.args(cookieSet)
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
        cookieFile: File? = null,
        usePhysicalRoute: Boolean = false,
        facebookCrawler: Boolean = false
    ): YoutubeDLRequest {
        val request = if (resumeInfo != null) YoutubeDLRequest(emptyList()) else YoutubeDLRequest(url)
        val fast = mode == "fast"
        val h = when (quality) {
            "4k" -> 2160; "1080p" -> 1080; "720p" -> 720;
            "480p" -> 480; "360p" -> 360; "240p" -> 240; else -> 720
        }
        val platform = LinkParser.detectPlatform(url)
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
                        // One extraction: sort all known video heights below the requested
                        // ceiling by resolution first, including nonstandard heights. bv*
                        // includes both progressive and video-only streams.
                        val known = "bv*[height<=$h]+ba/b[height<=$h]"
                        val unknown = "bv*[height=?$h]+ba/b[height=?$h]"
                        val selectedFormat = known + if (cookieFile != null) "/$unknown" else ""
                        request.addOption("-f", selectedFormat)
                        request.addOption("-S", "res:$h,vcodec:h264,acodec:aac,ext:mp4:m4a")
                    }
                    "Facebook" -> {
                        // The pre-selection plugin marks the real shorter dimension;
                        // a portrait 720x1280 reel is 720p, not 1280p. Known lower
                        // resolutions come before unknown ones, in a single extraction.
                        val pluginDir = YoutubeDLManager.pluginDirectory(this)
                        if (pluginDir != null) {
                            request.addOption("--plugin-dirs", pluginDir.absolutePath)
                            request.addOption("--use-postprocessor", "AsgharFacebookResolution:when=pre_process")
                            if (resumeInfo == null) {
                                // Cache this extraction in the work dir: a later
                                // retry/resume loads it directly and starts in
                                // seconds instead of extracting Facebook again.
                                request.addOption("--use-postprocessor",
                                    "AsgharNoAdWait:when=pre_process;cache=${File(workDir, FB_INFO_FILE).absolutePath}")
                            }
                            request.addOption("-f", "bv*[quality<=$h]+ba/b[quality<=$h]/bv*[quality<=?$h]+ba/b[quality<=?$h]")
                        } else {
                            // Safe fallback if plugin installation fails: the actual file
                            // is still verified before publishing or displaying a quality.
                            request.addOption("-f", "bv*[height<=$h]+ba/b[height<=$h]/bv*[height=?$h]+ba/b[height=?$h]")
                        }
                        request.addOption("-S", "res:$h,proto,ext:mp4:m4a,vcodec:h264,acodec:aac")
                        request.addOption("--format-sort-force")
                    }
                    else -> {
                        // Other platforms must also match the selected resolution.
                        request.addOption("-f", "best[height=$h][vcodec!=none][acodec!=none]/bestvideo[height=$h]+bestaudio")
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
            if (platform == "Facebook") {
                // Fastest possible start for Facebook: do not spend seconds
                // HEAD-checking every format before the first byte, and do
                // not retry a dead extraction three times inside one pass.
                // When extraction really fails, the service retries the
                // whole pass (crawler variant, then plain) instead.
                request.addOption("--no-check-formats")
                request.addOption("--extractor-retries", "1")
                request.addOption("--socket-timeout", "10")
                if (facebookCrawler) {
                    // Facebook's own crawler sees a page that still carries
                    // the video even when logged-out browsers get none.
                    request.addOption("--add-header", "User-Agent:facebookexternalhit/1.1")
                }
            } else {
                request.addOption("--socket-timeout", "15")
            }
            request.addOption("--add-header", "Accept-Language:en-US,en;q=0.9")
        } else {
            // YouTube retries are controlled by the service, only for cookies on a connected VPN.
            // Retry transient transfer failures without changing clients or cookie routes.
            // V3 full-route retry options for cookies; anonymous/direct stays unchanged.
            request.addOption("--retries", if (cookieFile != null) "20" else "3")
            request.addOption("--fragment-retries", if (cookieFile != null) "20" else "3")
            request.addOption("--file-access-retries", "0")
            request.addOption("--extractor-retries", "0")
            request.addOption("--retry-sleep", "0")
            request.addOption("--socket-timeout", if (cookieFile != null) "30" else YoutubeDownloadPolicy.DIRECT_SOCKET_SECONDS.toString())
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
            if (usePhysicalRoute) {
                // Do not send a physical-route request through a VPN/default proxy (or inherited proxy).
                request.addOption("--proxy=")
            } else {
                // Keep the working Android default, including carrier/VPN proxies when no physical route is used.
                YoutubeNetworkRoute.defaultProxy(this)?.let { request.addOption("--proxy", it) }
            }
            if (cookieFile == null) request.addOption("--no-check-formats")
            if (cookieFile != null) {
                request.addOption("--cookies", cookieFile.absolutePath)
                request.addOption("--geo-bypass")
            }
            else request.addOption("--no-cookies")
            if (resumeInfo != null) request.addOption("--load-info-json", resumeInfo.absolutePath)
            val pluginDir = YoutubeDLManager.pluginDirectory(this)
            if (pluginDir != null && cookieFile == null) {
                request.addOption("--plugin-dirs", pluginDir.absolutePath)
                val cacheArg = if (resumeInfo == null) ";cache=${YoutubeResumeCache.infoFile(workDir).absolutePath}" else ""
                request.addOption("--use-postprocessor", "AsgharNoAdWait:when=pre_process$cacheArg")
            }
            request.addOption("--add-header", "Accept-Language:en-US,en;q=0.9")
            if (cookieFile == null) request.addOption("--no-check-certificates")
            // youtubedl-android already appends --js-runtimes quickjs:<path-to-libqjs.so>.
            // Do not add it again here: duplicate options slow down the runtime.
        } else if (platform == "Facebook" && quality == "mp3") {
            // Keep the existing MP3 route unchanged; video needs DASH enabled so
            // a closer selected/lower quality isn't hidden by no_dash.
            // The plugin directory is loaded here too so the Facebook rescue
            // in the plugin is installed for audio downloads as well.
            YoutubeDLManager.pluginDirectory(this)?.let { dir ->
                request.addOption("--plugin-dirs", dir.absolutePath)
                if (resumeInfo == null) {
                    request.addOption("--use-postprocessor",
                        "AsgharNoAdWait:when=pre_process;cache=${File(workDir, FB_INFO_FILE).absolutePath}")
                }
            }
            request.addOption("--extractor-args", "facebook:no_dash=1")
        }
        if (platform == "Facebook" && resumeInfo != null) {
            // Retry/resume from the cached extraction: no Facebook page
            // round-trips, the transfer starts almost immediately and the
            // partial file keeps matching the same fragment URLs.
            request.addOption("--load-info-json", resumeInfo.absolutePath)
        }
        // Real sizes are announced once, before any data is downloaded (stable total, title, thumbnail).
        request.addOption("--no-quiet")
        request.addOption(
            "--print",
            if (platform == "Facebook")
                "before_dl:ASGHAR_FB_INFO:%(filesize)s|%(filesize_approx)s|%(requested_formats.0.filesize)s|%(requested_formats.0.filesize_approx)s|%(requested_formats.1.filesize)s|%(requested_formats.1.filesize_approx)s|%(requested_formats.1.format_id)s|%(duration)s|%(tbr)s|%(requested_formats.0.tbr)s|%(requested_formats.1.tbr)s|%(thumbnail)s|%(title)s"
            else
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

    /** Generic failures for non-YouTube sites; YouTube uses the dedicated policy above. */
    private fun friendlyError(raw: String?, url: String, lastRoute: String? = null): String {
        if (isYoutubeUrl(url)) return youtubeFailureMessage(classifyYoutubeError(raw), raw).render()
        val msg = raw?.replace('\n', ' ')?.replace('\r', ' ')?.trim().orEmpty()
        val l = msg.lowercase()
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
            (l.contains("can't find '__main__'") || l.contains("no module named '__main__'") || l.contains("cannot find '__main__'")) || l.contains("libpython.so") || l.contains("zipimport") || l.contains("bad local file header") || l.contains("zipimporterror") ->
                "Downloader engine setup failed. Update the engine and try again."
            l.contains("yt-dlp version") && l.contains("warning") && !l.contains("error") ->
                "The download engine is outdated. Open Downloads and tap the update button, then retry."
            l.contains("asghar_timeout") -> "Could not start: the site did not respond in time. Tap Retry."
            l.contains("netscape format") || l.contains("cookies file") || l.contains("cookiejar") ||
                l.contains("invalid cookie") || l.contains("failed to load cookies") ->
                "Cookies format is invalid. Open YouTube Sign-in, clear and paste cookies again (Netscape format)."
            l.contains("private video") -> "This video is private."
            l.contains("members-only") || l.contains("join this channel") -> "This video is for channel members only."
            l.contains("playback on other websites has been disabled") || l.contains("embedding has been disabled") ->
                "Playback on other websites is disabled by the video owner. Clear cookies in YouTube Sign-in to download it directly."
            l.contains("no video found") ->
                "Facebook did not give this video without login. The post may be private, age-restricted or login-only. " +
                    "Open the post in your browser while logged out to check, or try another link."
            l.contains("login required") || l.contains("must log in") ||
                l.contains("age-restricted") || l.contains("requires authentication") ->
                "This Facebook video needs a Facebook login (private or age-restricted post), so it cannot be downloaded here."
            l.contains("video unavailable") || (l.contains("is not available") && !l.contains("format")) ->
                "This video is unavailable (removed or blocked in your region)."
            l.contains("requested format is not available") || l.contains("no playable formats") ||
                l.contains("no formats found") || l.contains("no video formats") || l.contains("no formats available") ->
                "The selected quality is unavailable or its resolution was not reported. Try another quality."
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
                if (realDetail.isNotBlank()) realDetail
                else "The site refused the download (403). The link may be private or expired."
            l.contains("http error 429") || l.contains("too many requests") ->
                if (realDetail.isNotBlank()) realDetail else "Too many requests from this site. Wait a moment and retry."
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
        thumbnailUrl: String? = null, error: String? = null, quality: String? = null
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
            quality = quality ?: old.quality,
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
        // Keep the foreground notification in step with the list (throttled inside).
        refreshForegroundNotification(force = status != null && status != "downloading")
    }
}
