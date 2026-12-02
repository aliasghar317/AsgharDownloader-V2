package com.asghar.downloader.services

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder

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
        private val PROGRESS_RE = Pattern.compile(
            """(\d+(?:\.\d+)?)%\s+of\s+~?\s*([\d.]+)\s*([KMGT]?i?B).*?(?:at\s+([\d.]+)\s*([KMGT]?i?B)/s)?.*?(?:ETA\s+(\d{1,2}:\d{2}(?::\d{2})?))?""",
            Pattern.CASE_INSENSITIVE
        )
        // Exact byte counters emitted by --progress-template (file name is the last field).
        private val EXACT_PROGRESS_RE = Regex(
            """ASGHAR_PROGRESS:([0-9]+)\|([0-9]+|NA)\|([0-9]+|NA)\|([0-9]+(?:\.[0-9]+)?|NA)\|([0-9]+|NA)(?:\|([^\r\n]*))?"""
        )
        private val DESTINATION_RE = Regex("""Destination:\s*(.+?)\s*$""")
        private val MERGE_RE = Regex("""Merging formats into\s+"(.+?)"""")
        private val ALREADY_RE = Regex("""\[download\]\s+(.+?)\s+has already been downloaded""")
        // Printed once by yt-dlp right after the formats are chosen and BEFORE any data is downloaded:
        // single size | first stream size | second stream size | thumbnail | title (title last: it may contain "|").
        private val INFO_RE = Regex("""ASGHAR_INFO:([^|\r\n]*)\|([^|\r\n]*)\|([^|\r\n]*)\|([^|\r\n]*)\|([^\r\n]*)""")
        private const val STARTING_TITLE = "Starting…"
        private const val TIMEOUT_MARK = "ASGHAR_TIMEOUT"
        private const val MODE_FILE = ".asghar_mode"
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

        private fun slot(name: String) = streams.getOrPut(name) { LongArray(2) }

        fun startStream(name: String) { currentKey = name; slot(name) }

        fun markComplete(name: String, size: Long) {
            if (size <= 0L) return
            currentKey = name
            val s = slot(name)
            if (size > s[0]) s[0] = size
            if (size > s[1]) s[1] = size
        }

        fun update(name: String?, downloaded: Long, total: Long) {
            val key = name?.takeIf { it.isNotBlank() } ?: currentKey
            currentKey = key
            val s = slot(key)
            if (downloaded > s[0]) s[0] = downloaded
            if (total > s[1]) s[1] = total
            if (s[1] < s[0]) s[1] = s[0]
        }

        fun setStreamTotal(total: Long) {
            val s = slot(currentKey)
            if (total > s[1]) s[1] = total
        }

        // Real combined size announced by yt-dlp before the download starts (video + audio).
        // When known, the total is fixed from the very first moment, so it can no longer
        // jump while the second stream (or a new estimate) shows up near the end.
        var expectedTotal: Long = 0L

        val hasData: Boolean get() = streams.values.any { it[0] > 0L || it[1] > 0L }

        // Display values never go backward.
        val downloaded: Long
            get() { bestDownloaded = maxOf(bestDownloaded, streams.values.sumOf { it[0] }); return bestDownloaded }
        val total: Long
            get() {
                val d = downloaded
                bestTotal = if (expectedTotal > 0L) maxOf(expectedTotal, d)
                else maxOf(bestTotal, streams.values.sumOf { it[1] }, d)
                return bestTotal
            }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.getStringExtra("ACTION")) {
            "PAUSE" -> pause(intent.getStringExtra("TASK_ID").orEmpty())
            "RESUME" -> resume(intent.getStringExtra("TASK_ID").orEmpty())
            else -> startNew(intent)
        }
        return START_NOT_STICKY
    }

    private fun startNew(intent: Intent?) {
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
        thread(name = "dl-$id") { executeTask(id, url, quality, workDir, processId, false) }
    }

    private fun resume(id: String) {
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
            executeTask(id, task.url, task.quality, dir, task.processId, true, task.progress)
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
        previousProgress: Int = 0
    ) {
        val gen = generations.merge(id, 1) { a, b -> a + b } ?: 1
        fun current() = generations[id] == gen
        fun paused() = DownloadStore.get(this, id)?.status == "paused"
        try {
            running[id] = processId
            if (paused()) return
            val platform = LinkParser.detectPlatform(url)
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

            // Thumbnail/title preview for social sites only; YouTube gets both from yt-dlp itself,
            // so no extra page is downloaded in the background before the real download begins.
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
            val modeFile = File(workDir, MODE_FILE)
            val savedMode = if (isResume) runCatching { modeFile.readText().trim() }.getOrDefault("") else ""
            val plan = when {
                platform != "YouTube" -> listOf("normal")
                savedMode == "full" -> listOf("full")
                else -> listOf("fast", "full")
            }

            var finished = false
            // The cookie sets that are tried for this download. The set that is
            // active is tried first; when YouTube refuses it (which happens when
            // a set was blocked or expired), the other stored sets are tried as
            // well. That is what makes a download keep working behind a VPN even
            // after the built-in cookies went stale.
            val cookieSets = buildList {
                val active = CookieStore.activeCustomNamePublic(this@DownloadService)
                if (active.isNotEmpty()) add(active)
                addAll(CookieStore.listCustomNames(this@DownloadService).filter { it != active })
            }
            // "" means "the built-in cookies" and is always the last resort.
            val cookieAttempts = cookieSets + ""

            outer@ for ((index, mode) in plan.withIndex()) {
                if (!current()) return
                runCatching { modeFile.writeText(mode) }
                for ((cookieIndex, cookieSet) in cookieAttempts.withIndex()) {
                    if (!current()) return
                    // The first attempt of every route uses the set that is active
                    // in the app. Later attempts only happen after a refusal.
                    val setToUse = if (cookieIndex == 0) CookieStore.activeCustomNamePublic(this@DownloadService) else cookieSet
                    try {
                        runPass(
                            id, url, quality, workDir, processId, mode,
                            prev?.downloadedBytes ?: 0L, prev?.totalBytes ?: 0L,
                            { current() }, setToUse
                        )
                        finished = true
                        break@outer
                    } catch (f: PassFailure) {
                        if (!current() || paused()) return
                        // Another cookie set may still work, so keep going as long as
                        // no data has been transferred yet.
                        val moreCookieSets = cookieIndex < cookieAttempts.lastIndex && !f.transferStarted
                        if (moreCookieSets) {
                            val nextName = cookieAttempts[cookieIndex + 1]
                            workDir.listFiles()?.forEach { if (it.name != MODE_FILE) it.deleteRecursively() }
                            updateTask(
                                id, progress = 0, status = "downloading", downloadedBytes = 0L, totalBytes = 0L,
                                speed = "", eta = "",
                                error = if (nextName.isEmpty()) "That cookie set did not work. Trying the built-in cookies…"
                                else "Trying the cookie set \"$nextName\"…"
                            )
                            continue
                        }
                        val canFallBack = index < plan.lastIndex && !f.transferStarted
                        if (!canFallBack) throw (f.cause as? Exception ?: f)
                        // Fast route was refused before any data arrived: start the full route from a clean folder.
                        workDir.listFiles()?.forEach { if (it.name != MODE_FILE) it.deleteRecursively() }
                        updateTask(
                            id, progress = 0, status = "downloading", downloadedBytes = 0L, totalBytes = 0L,
                            speed = "", eta = "", error = fallbackNote(f.message)
                        )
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
                    updateTask(id, status = "failed", speed = "", eta = "", error = friendlyError(e.message, url))
                }
                runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
            }
        } finally {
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

        // Start watchdog: a download must never sit on "Starting…" forever.
        //  - fast route: 60 s, then the full route takes over. The fast route now uses real,
        //    JS-free YouTube clients and normally answers within a few seconds; 60 s leaves room
        //    for a slow mobile network without giving up on the quick route too early.
        //  - full route: after 30 s a helpful note appears, after 240 s it stops with a clear reason.
        val limitMs = if (mode == "fast") 60_000L else 240_000L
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
                if (!noted && waited > 30_000L) {
                    noted = true
                    if (DownloadStore.get(this@DownloadService, id)?.error.isNullOrBlank()) {
                        updateTask(id, error = startNote(url))
                    }
                }
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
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
                        val thumb = info.groupValues[4].trim()
                        val infoTitle = DownloadStore.cleanTitle(info.groupValues[5])
                        val expected = when {
                            first > 0L && second > 0L -> first + second
                            first == 0L && second == 0L && single > 0L -> single
                            else -> 0L
                        }
                        if (expected > 0L) tracker.expectedTotal = expected
                        updateTask(
                            id,
                            title = infoTitle.takeIf { it.isNotBlank() && !DownloadStore.isPlaceholderTitle(it) },
                            totalBytes = if (expected > 0L) expected else null,
                            thumbnailUrl = smallThumbnail(thumb),
                            sizeLabel = if (expected > 0L) DownloadStore.formatBytes(expected) else null
                        )
                    }
                    DESTINATION_RE.find(text)?.groupValues?.getOrNull(1)?.let { dest ->
                        val file = File(dest.trim().trim('"'))
                        tracker.startStream(file.name)
                        DownloadStore.titleFromFileName(file.name).takeIf { it.isNotBlank() }?.let { titleFromLine = it }
                        started.set(true)
                        interesting = true
                    }
                    MERGE_RE.find(text)?.groupValues?.getOrNull(1)?.let { merged ->
                        DownloadStore.titleFromFileName(File(merged).name).takeIf { it.isNotBlank() }?.let { titleFromLine = it }
                    }
                    ALREADY_RE.find(text)?.groupValues?.getOrNull(1)?.let { done ->
                        val file = File(done.trim().trim('"').let { if (it.startsWith("/")) it else File(workDir, it).absolutePath })
                        tracker.markComplete(file.name, file.length())
                        started.set(true)
                        interesting = true
                    }
                    EXACT_PROGRESS_RE.find(text)?.let { exact ->
                        val downloaded = exact.groupValues[1].toLongOrNull() ?: 0L
                        val total = (exact.groupValues[2].toLongOrNull() ?: exact.groupValues[3].toLongOrNull()) ?: 0L
                        val fileName = exact.groupValues.getOrNull(6)?.let { File(it.trim()).name }
                        tracker.update(fileName, downloaded, total)
                        val rate = exact.groupValues[4].toDoubleOrNull() ?: 0.0
                        speedStr = if (rate > 0) "${DownloadStore.formatBytes(rate.toLong())}/s" else ""
                        started.set(true)
                        interesting = true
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
                    progress = maxOf(cur.progress, pct),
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
    @Suppress("DEPRECATION")
    private fun isVpnActive(): Boolean = runCatching {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.allNetworks.any { n -> cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
    }.getOrDefault(false)

    /** Note shown under "Starting…" when the start is slower than normal. VPN is mentioned ONLY if one is connected. */
    private fun startNote(url: String): String =
        if (LinkParser.detectPlatform(url) == "YouTube") {
            if (isVpnActive()) "A VPN is connected and can slow YouTube down. Turn it off for a faster start."
            else "Getting your YouTube video ready. This can take 1-2 minutes, please wait."
        } else "The site is responding slowly. Please check your internet connection."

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
        return "Quick start not available ($why). Using the signed-in route, this takes 1-2 minutes."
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
     * and the fast route quietly degrades. "web_embedded", "tv" and "tv_downgraded" all have
     * 'SUPPORTS_COOKIES: True' and no PO-token requirement, so they are the right clients
     * whenever a signed-in session is being used (which is exactly the VPN case, where the
     * signed-in cookies are what makes YouTube answer at all).
     *
     * The order matters: yt-dlp tries the clients from the END of the list to the start
     * (`clients = clients[::-1]` in `_extract_player_responses`), so the client written LAST is
     * tried FIRST. The fastest client is therefore placed last.
     */
    private fun fastPlayerClients(withCookies: Boolean): String {
        val version = YoutubeDLManager.runtimeVersion(this)
        // "visionos" was added to yt-dlp in 2026.01. It needs no JavaScript player and no PO
        // token, but it does NOT support cookies, so it is only useful when no cookies are sent.
        val hasVisionOs = versionSupportsVisionOs(version)
        return buildList {
            // Tried LAST (slowest but most reliable fallback, token-free in both generations).
            add("web_embedded")
            if (withCookies) {
                // Cookies are being sent: every client here supports them and needs no token.
                // "tv" is tried first because it answers fastest, "tv_downgraded" is the
                // fallback for when YouTube refuses the current TV client version.
                add("tv_downgraded")
                add("tv")
            } else if (hasVisionOs) {
                // Tried FIRST on new runtimes: no JS player, no token, full quality.
                add("visionos")
                add("tv_downgraded")
            } else {
                // The bundled runtime (yt-dlp 2025.11.12) has no "visionos"; "tv" is the
                // fastest token-free client there.
                add("tv")
                add("android_sdkless")
            }
        }.joinToString(",")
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
        // Lowest height accepted by the fast route, so it can never silently give a much lower quality.
        val minH = when (h) { 2160 -> 1800; 1080 -> 900; 720 -> 600; 480 -> 400; 360 -> 300; else -> 200 }
        val platform = LinkParser.detectPlatform(url)
        // The cookie set that is used for THIS attempt:
        //  - a named set -> exactly that set,
        //  - an empty name -> the built-in cookies (used as the last resort when a
        //    custom set was refused by YouTube).
        val cookieFile = if (platform == "YouTube") CookieStore.cookiesFileFor(this, cookieSet) else null
        when (quality) {
            "mp3" -> {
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
                // Keep only the audio track and transcode when the source codec cannot be copied
                // into an MP3 container. "--audio-selector" does not exist in yt-dlp, so the video
                // track is removed by the extract-audio post-processor itself ("-vn").
            }
            else -> {
                if (platform == "YouTube" && fast) {
                    // The fast route uses the tv / android_sdkless / web_safari / web_embedded clients.
                    // Those do NOT all offer avc1 (the Safari client returns VP9/AV1 in HLS), so the
                    // strict avc1-only filter of the old code made the fast route pick nothing.
                    // Now: a combined stream first, then any video+audio pair, with avc1/mp4 only as
                    // a preference. The height window keeps the requested quality.
                    request.addOption(
                        "-f",
                        "b[height<=$h][height>=$minH][vcodec!=none][acodec!=none]/" +
                            "bv[height<=$h][height>=$minH][vcodec!=none]+ba[acodec!=none]/" +
                            "bv*[vcodec^=avc1][height<=$h][height>=$minH]+ba[ext=m4a]/" +
                            "bv*[vcodec^=avc1][height<=$h][height>=$minH]+ba/" +
                            "b[vcodec!=none][acodec!=none]/b"
                    )
                } else if (platform == "YouTube") {
                    // Strict mp4/avc1 preference for YouTube so merge is reliable.
                    request.addOption(
                        "-f",
                        "bv*[ext=mp4][vcodec^=avc1][height<=$h]+ba[ext=m4a]/bv*[ext=mp4][height<=$h]+ba[ext=m4a]/b[ext=mp4][height<=$h]/bv*[height<=$h]+ba/b[height<=$h]/b"
                    )
                } else {
                    // Facebook / Instagram / TikTok / others.
                    // The old string started with "best[height<=H][ext=mp4]" — "best" may resolve to a
                    // VIDEO-ONLY stream, so the merged file ended up without audio, and the mp4 merge of
                    // webm/opus streams failed. Now:
                    //  - a combined stream (video+audio in one file) is preferred,
                    //  - then an explicit video+audio pair where BOTH sides really have a codec,
                    //  - and only then a single stream.
                    // [acodec!=none] / [vcodec!=none] keep the two halves from being swapped.
                    request.addOption(
                        "-f",
                        "b[height<=$h][vcodec!=none][acodec!=none]/b[vcodec!=none][acodec!=none]/" +
                            "bv[height<=$h][vcodec!=none]+ba[acodec!=none]/" +
                            "bv[vcodec!=none]+ba[acodec!=none]/" +
                            "b[vcodec!=none][acodec!=none]/b"
                    )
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
            // Social extractors benefit from a few extra retries on transient blocks.
            request.addOption("--retries", "25")
            request.addOption("--fragment-retries", "25")
            request.addOption("--socket-timeout", "30")
        } else if (fast) {
            request.addOption("--retries", "5")
            request.addOption("--fragment-retries", "10")
            request.addOption("--socket-timeout", "15")
        } else {
            request.addOption("--retries", "20")
            request.addOption("--fragment-retries", "20")
            request.addOption("--socket-timeout", "30")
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
            //   tv / tv_downgraded -> plain INNERTUBE, no JS player, no token
            //   web_embedded       -> WEB_EMBEDDED_PLAYER, very light request
            //   android_sdkless    -> js-less Android client (bundled runtime only)
            //   visionos           -> JS-free, yt-dlp's default on newer runtimes
            // "web_safari" is deliberately NOT used: on newer runtimes it inherits the web PO-token
            // policy, and without a token its formats are dropped (leaving only a low-quality
            // fallback).
            //
            // "player_skip" is chosen depending on whether cookies are being sent:
            //  - WITHOUT cookies the watch page is useless (it only carries the visitor data
            //    of an anonymous session), so it is skipped together with the per-client
            //    ytcfg downloads. That is what keeps the start in seconds.
            //  - WITH cookies the watch page IS fetched, because it is where yt-dlp finds
            //    LOGGED_IN, the visitor data and the session index of the signed-in
            //    session. Without them the request goes out unsigned and YouTube refuses
            //    the download - which is exactly what happens behind a VPN. The page is a
            //    single light HTML request, so the start is still fast.
            // The per-client ytcfg downloads are skipped in both cases: those are the big
            // requests, and the defaults are enough for the token-free clients.
            val playerSkip = if (cookieFile != null) "configs" else "webpage,configs"
            request.addOption(
                "--extractor-args",
                "youtube:player_client=${fastPlayerClients(cookieFile != null)};player_skip=$playerSkip"
            )
        }
        if (platform == "YouTube") {
            // Real browser cookies = signed-in session. This is the most
            // reliable way to pass "Sign in to confirm you're not a bot", and it is
            // what makes YouTube answer at all when a VPN (datacenter IP) is in use.
            // Custom cookies are normalised to strict Netscape format by CookieStore before use.
            //
            // The cookies are added on BOTH routes (fast and full). The fast route
            // also uses them, because "web_embedded" / "tv" / "tv_downgraded" all
            // support cookies and need no PO token — that is what keeps the fast
            // start fast even behind a VPN. ("visionos" is deliberately NOT used
            // when cookies are sent: yt-dlp skips clients that do not support
            // cookies, which would break the fast route.)
            cookieFile?.let { file ->
                request.addOption("--cookies", file.absolutePath)
            }
            request.addOption("--add-header", "Accept-Language:en-US,en;q=0.9")
            request.addOption("--geo-bypass")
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
            "before_dl:ASGHAR_INFO:%(filesize,filesize_approx)s|%(requested_formats.0.filesize,requested_formats.0.filesize_approx)s|%(requested_formats.1.filesize,requested_formats.1.filesize_approx)s|%(thumbnail)s|%(title)s"
        )
        // Emit exact byte counters so the UI never fabricates MB values from %.
        request.addOption(
            "--progress-template",
            "download:ASGHAR_PROGRESS:%(progress.downloaded_bytes)s|%(progress.total_bytes)s|%(progress.total_bytes_estimate)s|%(progress.speed)s|%(progress.eta)s|%(progress.filename)s"
        )
        request.addOption("-o", "${workDir.absolutePath}/%(title).200B.%(ext)s")
        return request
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
        val vpnHint = if (isVpnActive()) " A VPN is connected - turn it off and retry." else ""
        return when {
            l.contains("__main__") || l.contains("libpython.so") ->
                "Downloader engine setup failed. Update the engine and try again."
            l.contains("yt-dlp version") && l.contains("warning") && !l.contains("error") ->
                "The download engine is outdated. Open Downloads and tap the update button, then retry."
            l.contains("asghar_timeout") ->
                if (youtube && CookieStore.activeCustomExpired(this))
                    "Could not start: your cookies \"$setName\" have expired.$vpnHint Export fresh cookies in YouTube Sign-in."
                else if (youtube && !hasCookies) "Could not start: YouTube did not respond.$vpnHint Add cookies in YouTube Sign-in or tap Retry."
                else if (youtube && ownCookies)
                    "Could not start: YouTube did not respond in time.$vpnHint Your cookies \"$setName\" may be blocked - try another set or refresh them in YouTube Sign-in."
                else if (youtube)
                    "Could not start: YouTube did not respond in time.$vpnHint Refresh your cookies (YouTube Sign-in) or tap Retry."
                else "Could not start: the site did not respond in time. Check your internet connection and tap Retry."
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
            l.contains("video unavailable") || (l.contains("is not available") && !l.contains("format")) ->
                "This video is unavailable (removed or blocked in your region)."
            l.contains("requested format is not available") ->
                "This quality is not available for this video. Choose another quality and retry."
            // Audio extraction / muxing problems (the "postprocessing audio codec" error).
            l.contains("unable to obtain file audio codec") ->
                "No audio track could be read from this video. Try a different quality, or download the video instead of the audio."
            l.contains("audio conversion failed") || l.contains("audio conversion") ->
                "The audio could not be converted to MP3. Try a different quality and retry."
            l.contains("ffmpeg") && (l.contains("not found") || l.contains("postprocessing")) ->
                "The audio converter (FFmpeg) is not ready. Open Downloads, tap the update button, then retry."
            l.contains("merging formats into") && (l.contains("error") || l.contains("invalid")) ->
                "The video and audio streams could not be combined. Try another quality and retry."
            l.contains("could not write header") || l.contains("muxer") ->
                "The video and audio streams could not be combined. Try another quality and retry."
            l.contains("http error 403") || l.contains("forbidden") ->
                if (youtube && ownCookies) "The site refused the download (403). Your cookies \"$setName\" may be blocked - add a fresh set in YouTube Sign-in and retry."
                else "The site refused the download (403). Update yt-dlp or refresh cookies, then retry."
            l.contains("http error 429") || l.contains("too many requests") ->
                "Too many requests. Wait a little and retry."
            l.contains("no space left") -> "Not enough storage space on the phone."
            l.contains("unable to resolve host") || l.contains("name resolution") || l.contains("timed out") ||
                l.contains("network is unreachable") || l.contains("connection reset") || l.contains("urlopen error") ->
                "Network problem. Check your internet connection and retry."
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
