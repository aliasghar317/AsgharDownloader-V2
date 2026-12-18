package com.asghar.downloader.utils

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** In-memory last failure and one metadata-only verification after a valid import. */
object YoutubeCookieVerification {
    private val lastFailedUrl = AtomicReference<String?>(null)
    private val running = AtomicBoolean(false)
    private val downloads = AtomicInteger(0)
    private val epoch = AtomicInteger(0)
    private val process = AtomicReference<String?>(null)
    private const val TEST_URL = "https://www.youtube.com/watch?v=jNQXAC9IVRw"
    private const val PLAYABLE_MARK = "ASGHAR_COOKIE_PLAYABLE:"

    fun hasLastFailure(): Boolean = !lastFailedUrl.get().isNullOrBlank()

    /** Downloads take priority; simultaneous verification can trigger the same VPN IP twice. */
    fun beginDownload() {
        downloads.incrementAndGet()
        if (running.get()) {
            epoch.incrementAndGet()
            process.get()?.let { id -> runCatching { YoutubeDL.getInstance().destroyProcessById(id) } }
        }
    }

    fun endDownload() { downloads.updateAndGet { (it - 1).coerceAtLeast(0) } }

    fun rememberFailure(url: String) {
        if (isYoutubeUrl(url)) lastFailedUrl.set(url)
    }

    fun clearFailure(url: String) {
        if (isYoutubeUrl(url)) lastFailedUrl.compareAndSet(url, null)
    }

    private data class Attempt(val raw: String, val rotation: String, val warning: String, val stage: String,
        val timedOut: Boolean, val vpnLost: Boolean = false, val success: Boolean = false) {
        fun detail(): String = if (timedOut) {
            val safeRaw = raw.takeUnless { classifyYoutubeError(it) == YoutubeErrorCode.COOKIES_ROTATED }.orEmpty()
            val lastStage = stage.takeIf { it.isNotBlank() }?.let { "ASGHAR_STAGE:$it" }.orEmpty()
            listOf("ASGHAR_TIMEOUT", safeRaw, warning, lastStage).filter { it.isNotBlank() }.joinToString("\n")
        } else listOf(raw, rotation).filter { it.isNotBlank() }.distinct().joinToString("\n")
    }

    /** Consumes the URL once, so rapid imports cannot start duplicate verifications. */
    fun verifyLastFailure(context: Context, callback: (Boolean, String) -> Unit): Boolean {
        if (!isVpnActive(context) || running.get() || downloads.get() > 0) return false
        val url = lastFailedUrl.get() ?: return false
        val started = start(context, url, callback)
        if (started) lastFailedUrl.compareAndSet(url, null)
        return started
    }

    /** Explicit verification uses the last failure if available, otherwise a public YouTube video. */
    fun verifySelected(context: Context, callback: (Boolean, String) -> Unit): Boolean {
        if (!isVpnActive(context)) {
            callback(false, "Connect a VPN to verify YouTube cookies. VPN-off downloads do not use cookies.")
            return false
        }
        if (downloads.get() > 0) {
            callback(false, "A YouTube download is running. Wait for it to finish before verifying cookies.")
            return true
        }
        return start(context, lastFailedUrl.get() ?: TEST_URL, callback)
    }

    private fun start(context: Context, url: String, callback: (Boolean, String) -> Unit): Boolean {
        val app = context.applicationContext
        if (downloads.get() > 0) return false
        if (!running.compareAndSet(false, true)) {
            callback(false, "Cookie verification is already running.")
            return true
        }
        val generation = epoch.get()
        if (downloads.get() > 0) {
            running.set(false)
            return false
        }
        val selection = CookieProvider.forVpn(app, true)
        val run = if (selection.source != YoutubeCookieSource.NONE) CookieProvider.open(app, selection) else null
        if (run == null) {
            running.set(false)
            if (!isVpnActive(app)) return false
            callback(false, "Cookies could not be verified. Import a valid Netscape cookies.txt file and try again.")
            return true
        }
        thread(name = "youtube-cookie-verification", isDaemon = true) {
            YoutubeDLManager.beginOperation()
            try {
                if (!YoutubeDLManager.ready && !YoutubeDLManager.init(app) && !YoutubeDLManager.init(app)) {
                    val detail = YoutubeDLManager.initializationError.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
                    callback(false, "The download engine could not be initialized; cookies were saved but could not be verified.$detail")
                    return@thread
                }
                var suffix = ""
                var retries = 0
                var rotationCount = 0
                var previousPlayerRefusal = ""
                while (true) {
                    if (downloads.get() > 0 || epoch.get() != generation) {
                        callback(false, "Cookie verification stopped because a YouTube download started.")
                        return@thread
                    }
                    if (!isVpnActive(app)) {
                        callback(false, "Verification skipped: cookies are only used when a VPN is connected.")
                        return@thread
                    }
                    val attempt = runAttempt(app, url, run, suffix) { downloads.get() > 0 || epoch.get() != generation }
                    if (downloads.get() > 0 || epoch.get() != generation) {
                        callback(false, "Cookie verification stopped because a YouTube download started.")
                        return@thread
                    }
                    if (attempt.vpnLost) {
                        callback(false, "Verification skipped: cookies are only used when a VPN is connected.")
                        return@thread
                    }
                    val detail = attempt.detail()
                    val code = classifyYoutubeError(detail)
                    if (youtubePlayerRefusal(detail) && previousPlayerRefusal.isBlank()) previousPlayerRefusal = detail
                    if (code == YoutubeErrorCode.COOKIES_ROTATED) rotationCount++
                    if (attempt.success) {
                        if (!isVpnActive(app)) {
                            callback(false, "Verification skipped: cookies are only used when a VPN is connected.")
                            return@thread
                        }
                        run.commitIfChanged()
                        CookieStore.recordResult(app, selection.source, selection.name, "OK", selection.health?.validation(), false)
                        callback(true, "Playable video formats found with the selected cookies")
                        return@thread
                    }
                    val next = if (retries < 1 && YoutubeCookieRoutes.retrySuffix(suffix, code, detail) != null)
                        YoutubeCookieRoutes.RECOVERY_SUFFIX else null
                    if (next != null && isVpnActive(app)) {
                        if (code == YoutubeErrorCode.COOKIES_ROTATED) run.restore()
                        retries++
                        suffix = next
                        continue
                    }
                    val finalDetail = if (previousPlayerRefusal.isNotBlank() && !youtubePlayerRefusal(detail) &&
                        (code in setOf(YoutubeErrorCode.FORMATS_UNAVAILABLE, YoutubeErrorCode.OTHER, YoutubeErrorCode.NETWORK) ||
                            (code == YoutubeErrorCode.COOKIES_ROTATED && rotationCount < 2)))
                        listOf(detail, previousPlayerRefusal).filter { it.isNotBlank() }.distinct().joinToString("\n") else detail
                    val finalCode = if (finalDetail != detail) classifyYoutubeError(previousPlayerRefusal) else code
                    CookieStore.recordResult(app, selection.source, selection.name, finalCode.name, selection.health?.validation(),
                        if (finalCode == YoutubeErrorCode.COOKIES_ROTATED && rotationCount >= 2) true else null)
                    callback(false, youtubeFailureMessage(finalCode, finalDetail, vpn = true).render())
                    return@thread
                }
            } catch (e: Exception) {
                callback(false, youtubeFailureMessage(classifyYoutubeError(e.message), e.message, vpn = isVpnActive(app)).render())
            } finally {
                run.close()
                running.set(false)
                YoutubeDLManager.endOperation()
            }
        }
        return true
    }

    private fun runAttempt(app: Context, url: String, run: CookieProvider.Run, suffix: String,
        cancelled: () -> Boolean): Attempt {
        val processId = "cookie-verify-${System.nanoTime()}"
        process.set(processId)
        val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "cookie-verification-watchdog").apply { isDaemon = true }
        }
        val raw = AtomicReference("")
        val warning = AtomicReference("")
        val stage = AtomicReference("")
        val rotation = AtomicReference("")
        val playerRefusal = AtomicReference("")
        val playable = AtomicBoolean(false)
        val timedOut = AtomicBoolean(false)
        val timeoutAt = AtomicLong(0L)
        val jsDeadlineScheduled = AtomicBoolean(false)
        fun expire() {
            if (timedOut.compareAndSet(false, true)) {
                timeoutAt.set(System.nanoTime())
                runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
            }
        }
        fun outcome(vpnLost: Boolean = false, success: Boolean = false): Attempt =
            Attempt(listOf(raw.get(), playerRefusal.get()).filter { it.isNotBlank() }.distinct().joinToString("\n"),
                if (timedOut.get()) "" else rotation.get(), warning.get(), stage.get(), timedOut.get(), vpnLost, success)
        try {
            val request = YoutubeDLRequest(url)
            request.addOption("--simulate")
            request.addOption("--skip-download")
            request.addOption("-f", "bestvideo[height<=720]+bestaudio/best[height<=720]/best")
            request.addOption("--print", "video:$PLAYABLE_MARK%(format_id)s")
            request.addOption("--no-playlist")
            request.addOption("--no-update")
            request.addOption("--no-check-formats")
            request.addOption("--no-check-certificates")
            request.addOption("--no-colors")
            request.addOption("--newline")
            request.addOption("--retries", "0")
            request.addOption("--fragment-retries", "0")
            request.addOption("--extractor-retries", "0")
            request.addOption("--file-access-retries", "0")
            request.addOption("--retry-sleep", "0")
            request.addOption("--socket-timeout", "12")
            request.addOption("--cookies", run.file.absolutePath)
            request.addOption("--extractor-args", YoutubeV3CookiePolicy.args(suffix))
            request.addOption("--cache-dir", java.io.File(app.filesDir, "ytdlp-cache").apply { mkdirs() }.absolutePath)
            YoutubeDLManager.pluginDirectory(app)?.let { request.addOption("--plugin-dirs", it.absolutePath) }
            YoutubeNetworkRoute.defaultProxy(app)?.let { request.addOption("--proxy", it) }
            scheduler.schedule(Runnable { expire() }, 30, TimeUnit.SECONDS)
            val result = FutureTask<Unit> {
                YoutubeDL.getInstance().execute(request, processId, true) { _, _, line ->
                    val text = line.orEmpty().trim()
                    if (text.startsWith(PLAYABLE_MARK)) {
                        val format = text.removePrefix(PLAYABLE_MARK).trim()
                        if (format.isNotBlank() && format != "NA" && !format.startsWith("sb")) playable.set(true)
                    }
                    if (text.startsWith("ERROR:", true)) raw.set(text)
                    if (youtubePlayerRefusal(text)) playerRefusal.compareAndSet("", if (text.startsWith("ERROR:", true)) text
                        else "ERROR: ${text.removePrefix("WARNING:").trim()}")
                    val code = classifyYoutubeError(text)
                    if ((text.startsWith("WARNING:", true) && code in setOf(YoutubeErrorCode.NETWORK, YoutubeErrorCode.JS_CHALLENGE)) ||
                        text.contains("ASGHAR_JS_TIMEOUT")) warning.set(text)
                    youtubeStage(text)?.let { value ->
                        stage.set(value)
                        if (value == "YouTube JavaScript challenge" && jsDeadlineScheduled.compareAndSet(false, true)) {
                            scheduler.schedule(Runnable { if (stage.get() == value) expire() }, 18, TimeUnit.SECONDS)
                        }
                    }
                    if (text.contains("ASGHAR_JS_TIMEOUT")) scheduler.schedule(Runnable { expire() }, 2, TimeUnit.SECONDS)
                    if ((text.startsWith("WARNING:", true) || text.startsWith("ERROR:", true)) &&
                        code == YoutubeErrorCode.COOKIES_ROTATED) rotation.compareAndSet("", text)
                }
                Unit
            }
            thread(name = "youtube-cookie-process", isDaemon = true) { result.run() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(33)
            while (true) {
                if (cancelled() || !isVpnActive(app)) {
                    runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
                    result.cancel(true)
                    return outcome(vpnLost = true)
                }
                try {
                    result.get(1, TimeUnit.SECONDS)
                    break
                } catch (_: TimeoutException) {
                    if (timedOut.get() && (System.nanoTime() >= deadline ||
                            (timeoutAt.get() > 0L && System.nanoTime() >= timeoutAt.get() + TimeUnit.SECONDS.toNanos(3)))) {
                        result.cancel(true)
                        break
                    }
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
            }
            if (!timedOut.get() && rotation.get().isBlank() && !playable.get() && raw.get().isBlank()) {
                raw.set("Requested format is not available. No playable video format was returned.")
            }
            return outcome(success = !timedOut.get() && rotation.get().isBlank() && playable.get())
        } catch (e: Exception) {
            val diagnostic = if (raw.get().isBlank() && e.message.isNullOrBlank()) warning.get() else raw.get()
            val text = listOf(diagnostic, e.message.orEmpty()).filter { it.isNotBlank() }.distinct().joinToString("\n")
            if (text.isNotBlank()) raw.set(text)
            return outcome()
        } finally {
            scheduler.shutdownNow()
            process.compareAndSet(processId, null)
        }
    }
}
