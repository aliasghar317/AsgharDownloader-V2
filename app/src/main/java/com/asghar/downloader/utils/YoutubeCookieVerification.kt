package com.asghar.downloader.utils

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** In-memory last failure and one metadata-only verification after a valid import. */
object YoutubeCookieVerification {
    private val lastFailedUrl = AtomicReference<String?>(null)

    fun hasLastFailure(): Boolean = !lastFailedUrl.get().isNullOrBlank()

    fun rememberFailure(url: String) {
        if (isYoutubeUrl(url)) lastFailedUrl.set(url)
    }

    fun clearFailure(url: String) {
        if (isYoutubeUrl(url)) lastFailedUrl.compareAndSet(url, null)
    }

    /** Consumes the URL once, so rapid imports cannot start duplicate verifications. */
    fun verifyLastFailure(context: Context, callback: (Boolean, String) -> Unit): Boolean {
        val app = context.applicationContext
        if (!isVpnActive(app)) return false
        val url = lastFailedUrl.getAndSet(null) ?: return false
        val selection = CookieProvider.forVpn(app, true)
        val run = if (selection.source == YoutubeCookieSource.CUSTOM) CookieProvider.open(app, selection) else null
        if (run == null) {
            if (!isVpnActive(app)) return false
            callback(false, "Cookies could not be verified. Import a valid Netscape cookies.txt file and try again.")
            return true
        }
        thread(name = "youtube-cookie-verification", isDaemon = true) {
            val processId = "cookie-verify-${System.nanoTime()}"
            val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "cookie-verification-watchdog").apply { isDaemon = true }
            }
            val raw = AtomicReference("")
            val warning = AtomicReference("")
            val stage = AtomicReference("")
            val rotation = AtomicReference("")
            val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
            val timeoutAt = java.util.concurrent.atomic.AtomicLong(0L)
            val jsDeadlineScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
            try {
                if (!YoutubeDLManager.ready && !YoutubeDLManager.init(app)) {
                    callback(false, "The download engine could not be initialized; cookies were saved but could not be verified.")
                    return@thread
                }
                if (!isVpnActive(app)) {
                    callback(false, "Verification skipped: cookies are only used when a VPN is connected.")
                    return@thread
                }
                val request = YoutubeDLRequest(url)
                request.addOption("--simulate")
                request.addOption("--skip-download")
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
                request.addOption("--extractor-args", "youtube:player_client=web_embedded;player_skip=configs,initial_data;formats=missing_pot")
                request.addOption("--cache-dir", java.io.File(app.filesDir, "ytdlp-cache").apply { mkdirs() }.absolutePath)
                YoutubeDLManager.pluginDirectory(app)?.let { request.addOption("--plugin-dirs", it.absolutePath) }
                YoutubeNetworkRoute.defaultProxy(app)?.let { request.addOption("--proxy", it) }
                fun expire() {
                    if (timedOut.compareAndSet(false, true)) {
                        timeoutAt.set(System.nanoTime())
                        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
                    }
                }
                scheduler.schedule(Runnable { expire() }, 30, TimeUnit.SECONDS)
                val result = FutureTask<Unit> {
                    YoutubeDL.getInstance().execute(request, processId, true) { _, _, line ->
                        val text = line.orEmpty().trim()
                        if (text.contains("ERROR:", true)) raw.set(text)
                        val code = classifyYoutubeError(text)
                        if ((text.startsWith("WARNING:", true) && code in setOf(YoutubeErrorCode.NETWORK, YoutubeErrorCode.JS_CHALLENGE)) ||
                            text.contains("ASGHAR_JS_TIMEOUT")) warning.set(text)
                        youtubeStage(text)?.let { value ->
                            stage.set(value)
                            if (value == "YouTube JavaScript challenge" && jsDeadlineScheduled.compareAndSet(false, true)) {
                                scheduler.schedule(Runnable { if (stage.get() == value) expire() }, 18, TimeUnit.SECONDS)
                            }
                        }
                        if (text.contains("ASGHAR_JS_TIMEOUT")) {
                            scheduler.schedule(Runnable { expire() }, 2, TimeUnit.SECONDS)
                        }
                        if ((text.startsWith("WARNING:", true) || text.startsWith("ERROR:", true)) &&
                            code == YoutubeErrorCode.COOKIES_ROTATED) rotation.compareAndSet("", text)
                    }
                    Unit
                }
                thread(name = "youtube-cookie-process", isDaemon = true) { result.run() }
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(33)
                while (true) {
                    if (!isVpnActive(app)) {
                        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
                        result.cancel(true)
                        callback(false, "Verification skipped: cookies are only used when a VPN is connected.")
                        return@thread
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
                if (timedOut.get()) {
                    val lastStage = stage.get().takeIf { it.isNotBlank() }?.let { "ASGHAR_STAGE:$it" }.orEmpty()
                    val safeRaw = raw.get().takeUnless { classifyYoutubeError(it) == YoutubeErrorCode.COOKIES_ROTATED }.orEmpty()
                    val detail = listOf("ASGHAR_TIMEOUT", safeRaw, warning.get(), lastStage).filter { it.isNotBlank() }.joinToString("\n")
                    callback(false, youtubeFailureMessage(classifyYoutubeError(detail), detail, vpn = true).render())
                    return@thread
                }
                if (rotation.get().isNotBlank()) {
                    CookieStore.recordResult(app, selection.source, selection.name, YoutubeErrorCode.COOKIES_ROTATED.name,
                        selection.health?.validation(), true)
                    callback(false, youtubeFailureMessage(YoutubeErrorCode.COOKIES_ROTATED, rotation.get(), vpn = true).render())
                    return@thread
                }
                run.commitIfChanged()
                CookieStore.recordResult(app, selection.source, selection.name, "OK", selection.health?.validation(), false)
                callback(true, "Cookies accepted by YouTube")
            } catch (e: Exception) {
                val diagnostic = if (raw.get().isBlank() && e.message.isNullOrBlank()) warning.get() else raw.get()
                val text = listOf(diagnostic, if (timedOut.get()) "" else rotation.get(), e.message.orEmpty()).filter { it.isNotBlank() }.joinToString("\n")
                val lastStage = stage.get().takeIf { it.isNotBlank() }?.let { "ASGHAR_STAGE:$it" }.orEmpty()
                val safeRaw = raw.get().takeUnless { classifyYoutubeError(it) == YoutubeErrorCode.COOKIES_ROTATED }.orEmpty()
                val timeoutDetail = listOf("ASGHAR_TIMEOUT", safeRaw, warning.get(), lastStage).filter { it.isNotBlank() }.joinToString("\n")
                val code = if (timedOut.get()) classifyYoutubeError(timeoutDetail) else classifyYoutubeError(text)
                if (code == YoutubeErrorCode.COOKIES_ROTATED) {
                    CookieStore.recordResult(app, selection.source, selection.name, code.name, selection.health?.validation(), true)
                } else {
                    CookieStore.recordResult(app, selection.source, selection.name, code.name, selection.health?.validation())
                }
                val detail = if (timedOut.get()) timeoutDetail else text
                callback(false, youtubeFailureMessage(code, detail, vpn = true).render())
            } finally {
                scheduler.shutdownNow()
                run.close()
            }
        }
        return true
    }
}
