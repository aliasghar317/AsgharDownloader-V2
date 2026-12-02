package com.asghar.downloader.utils

import android.content.Context
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException

/**
 * Owns the youtubedl-android runtime lifecycle.
 *
 * IMPORTANT: yt-dlp is managed by youtubedl-android itself. That library
 * bundles a Python-compatible, Android-prepared yt-dlp package. A generic
 * upstream standalone yt-dlp zipapp must NOT be copied over its private
 * runtime file: doing so breaks the embedded Python launcher and produces
 * errors such as "libpython.so: can't find '__main__' module".
 */
object YoutubeDLManager {
    private const val TAG = "YoutubeDLManager"

    /** The yt-dlp release that ships inside the APK (youtubedl-android 0.18.1). */
    private const val BUNDLED_VERSION = "2025.11.12"

    /**
     * Matches a yt-dlp release date inside a version string, e.g.
     * "yt-dlp nightly 2026.12.02.020153" -> "2026.12.02", "2026.08.19" -> "2026.08.19".
     */
    private val VERSION_RE = Regex("""(\d{4}\.\d{2}\.\d{2})""")

    /**
     * Cached runtime version. Reading it costs one extra yt-dlp process launch, so it is
     * remembered for the lifetime of the app and cleared whenever the engine is updated.
     */
    @Volatile
    private var cachedRuntimeVersion: String = ""

    @Volatile
    var ready: Boolean = false
        private set

    enum class UpdateResult { UPDATED, ALREADY_LATEST, NO_INTERNET, FAILED }

    @Synchronized
    fun init(context: Context): Boolean {
        if (ready) return true
        val app = context.applicationContext
        return try {
            YoutubeDL.getInstance().init(app)
            runCatching { FFmpeg.getInstance().init(app) }
                .onFailure { Log.w(TAG, "FFmpeg initialization failed", it) }
            ready = true
            Log.i(TAG, "youtubedl-android initialized; yt-dlp=${installedVersion(app)}")
            true
        } catch (e: YoutubeDLException) {
            Log.e(TAG, "Downloader initialization failed", e)
            ready = false
            false
        } catch (e: Throwable) {
            Log.e(TAG, "Unexpected downloader initialization failure", e)
            ready = false
            false
        }
    }

    /**
     * The yt-dlp release date of the runtime that is actually installed on this phone,
     * e.g. "2026.12.02" — or an empty string when it cannot be determined.
     *
     * Why this matters: the set of YouTube player clients changes between yt-dlp
     * releases, and some of them only exist in newer versions. The bundled runtime
     * is yt-dlp 2025.11.12 (no "visionos" client), while the in-app updater can
     * install a much newer one (which does have "visionos" and drops it from the
     * default list). The download service uses this to pick a fast client list
     * that is valid for whatever runtime is installed.
     */
    fun runtimeVersion(context: Context): String {
        cachedRuntimeVersion.takeIf { it.isNotBlank() }?.let { return it }
        val app = context.applicationContext

        // 1) The library's own version API. The updater stores the release tag in
        //    SharedPreferences, so this has a value as soon as the in-app update button
        //    has been used. It is empty for the freshly bundled runtime.
        val stored = runCatching { YoutubeDL.getInstance().versionName(app) }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("unknown", true) && !it.equals("null", true) }

        // The stored value looks like "yt-dlp nightly 2026.12.02.020153" or a bare
        // date such as "2026.08.19"; pull the date part out of it.
        val fromStored = stored?.let { VERSION_RE.find(it)?.groupValues?.get(1) }
        if (fromStored != null) {
            cachedRuntimeVersion = fromStored
            return fromStored
        }

        // 2) The runtime that ships inside the APK is a known value for this build, so
        //    nothing has to be launched to find out. (Asking yt-dlp itself would start a
        //    second Python process on every app start for no benefit.)
        cachedRuntimeVersion = BUNDLED_VERSION
        return BUNDLED_VERSION
    }

    /**
     * Returns the actual version reported by the embedded runtime.
     * Tries a few strategies so the UI does not stay on "Version unavailable"
     * when the engine is actually ready.
     */
    fun installedVersion(context: Context): String {
        val app = context.applicationContext
        if (!ready) {
            // Best-effort init so version can be read on the Downloads screen
            // even if MainActivity has not finished prepareEngine yet.
            runCatching { init(app) }
        }
        if (!ready) return "Version unavailable"

        // Primary API from the library.
        val fromApi = runCatching {
            YoutubeDL.getInstance().versionName(app)
                ?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("unknown", true) && !it.equals("null", true) }
        }.getOrNull()
        if (!fromApi.isNullOrBlank()) return fromApi

        // Fallback: some library builds expose version via version() / versionName variants.
        val alt = runCatching {
            val inst = YoutubeDL.getInstance()
            val m = inst.javaClass.methods.firstOrNull {
                it.name.equals("versionName", true) || it.name.equals("version", true) || it.name.equals("getVersionName", true)
            }
            (m?.invoke(inst, app) as? String)?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("unknown", true) && !it.equals("null", true) }
        }.getOrNull()
        if (!alt.isNullOrBlank()) return alt

        Log.w(TAG, "Could not read yt-dlp version after init")
        return "Version unavailable"
    }

    /** Update through the library's supported updater so Python and yt-dlp stay compatible. */
    fun updateToLatest(context: Context): UpdateResult {
        val app = context.applicationContext
        if (!ready && !init(app)) return UpdateResult.FAILED
        if (!hasInternet(app)) return UpdateResult.NO_INTERNET
        // One retry: the first call sometimes fails right after a cold init on slow networks.
        repeat(2) { attempt ->
            try {
                val status = YoutubeDL.getInstance().updateYoutubeDL(
                    app,
                    YoutubeDL.UpdateChannel._NIGHTLY
                )
                when (status.toString()) {
                    "DONE" -> {
                        // The runtime changed: drop the cached version so the next download
                        // picks the player-client list that matches the new yt-dlp.
                        cachedRuntimeVersion = ""
                        return UpdateResult.UPDATED
                    }
                    "ALREADY_UP_TO_DATE" -> return UpdateResult.ALREADY_LATEST
                    else -> {
                        Log.w(TAG, "yt-dlp updater returned (attempt ${attempt + 1}): $status")
                        if (attempt == 0) Thread.sleep(1200)
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "yt-dlp update failed (attempt ${attempt + 1})", e)
                if (attempt == 0) {
                    // Re-init once then retry — clears a stuck internal state after data clear / first open.
                    ready = false
                    init(app)
                    Thread.sleep(800)
                }
            }
        }
        return UpdateResult.FAILED
    }

    private fun hasInternet(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                as android.net.ConnectivityManager
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)
}
