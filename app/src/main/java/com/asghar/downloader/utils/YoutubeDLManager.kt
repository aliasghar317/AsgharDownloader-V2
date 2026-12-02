package com.asghar.downloader.utils

import android.content.Context
import android.util.Log
import com.asghar.downloader.R
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import java.io.File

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

    /**
     * The yt-dlp release that ships inside the APK. This is the file in
     * app/src/main/res/raw/ytdlp — a recent yt-dlp release, NOT the very old one that the
     * youtubedl-android library itself bundles.
     */
    private const val BUNDLED_VERSION = "2026.08.30"

    /** The runtime folder layout that youtubedl-android uses (see YoutubeDL.init()). */
    private const val RUNTIME_BASE_DIR = "youtubedl-android"
    private const val RUNTIME_YTDLP_DIR = "yt-dlp"
    private const val RUNTIME_YTDLP_FILE = "yt-dlp"

    /** A real yt-dlp zipapp is around 3 MB; anything smaller is a broken copy. */
    private const val MIN_RUNTIME_SIZE = 1_000_000L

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
            // Install the yt-dlp that ships with this app BEFORE the library initialises.
            // The library's init_ytdlp() only unpacks its own (very old) bundled copy when
            // the runtime file does not exist yet, so pre-seeding the file makes the
            // library use ours and skip the outdated one completely.
            installBundledYtDlp(app)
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
     * Copies the yt-dlp that is bundled in this APK (res/raw/ytdlp) into the runtime
     * folder that youtubedl-android uses, so it is used instead of the very old
     * yt-dlp 2025.11.12 that the library itself ships with.
     *
     * Why this matters:
     *  - The library's bundled yt-dlp (2025.11.12) is more than 90 days old, so
     *    yt-dlp prints "Your yt-dlp version (2025.11.12) is older than 90 days!" and
     *    YouTube's extractor no longer works with it — YouTube downloads simply fail
     *    until the user presses the update button.
     *  - The library only copies its own bundled file when the runtime file is
     *    missing (YoutubeDL.init_ytdlp(): `if (!ytdlpBinary.exists())`), so writing
     *    the file first is enough to take over.
     *
     * An already installed runtime is only kept when it is at least as new as the one this
     * app bundles. That way:
     *  - a yt-dlp installed by the in-app update button always wins, and
     *  - the OUTDATED runtime that older builds of this app left behind is replaced, so
     *    people who never pressed the update button stop seeing the "old version" error.
     */
    private fun installBundledYtDlp(app: Context): Boolean {
        return try {
            val runtimeDir = File(File(app.noBackupFilesDir, RUNTIME_BASE_DIR), RUNTIME_YTDLP_DIR)
            val runtimeFile = File(runtimeDir, RUNTIME_YTDLP_FILE)

            if (runtimeFile.exists() && runtimeFile.length() > MIN_RUNTIME_SIZE) {
                val installed = readVersionFromZipApp(runtimeFile)
                if (installed != null && isAtLeastAsNew(installed, BUNDLED_VERSION)) {
                    Log.i(TAG, "yt-dlp runtime already present ($installed, ${runtimeFile.length()} bytes)")
                    return true
                }
                // The installed runtime is older than the one this app ships (this happens
                // after an app update, when the previous build left the library's own
                // 2025.11.12 behind). Replace it.
                Log.i(TAG, "Replacing outdated yt-dlp runtime (${installed ?: "unknown"})")
                runCatching { runtimeFile.delete() }
            }

            runtimeDir.mkdirs()
            val bundled = app.resources.openRawResource(R.raw.yt_dlp_zipapp)
            bundled.use { input ->
                runtimeFile.outputStream().use { output -> input.copyTo(output) }
            }
            val size = runtimeFile.length()
            if (size < MIN_RUNTIME_SIZE) {
                // Should never happen; if the copy failed the library will fall back to
                // its own bundled copy, which still works for the non-YouTube sites.
                Log.w(TAG, "Bundled yt-dlp looks incomplete ($size bytes)")
                return false
            }
            Log.i(TAG, "Installed bundled yt-dlp into runtime folder ($size bytes)")
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Could not install the bundled yt-dlp; the library copy will be used", e)
            false
        }
    }

    /**
     * Reads the yt-dlp release date straight out of an installed zipapp by looking at its
     * `yt_dlp/version.py` entry. No process is started and no network is used.
     * Returns e.g. "2025.11.12", or null when it cannot be read.
     */
    private fun readVersionFromZipApp(file: File): String? {
        return try {
            java.util.zip.ZipFile(file).use { zip ->
                val entry = zip.getEntry("yt_dlp/version.py") ?: return null
                val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                VERSION_RE.find(text)?.groupValues?.get(1)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Could not read the version of the installed yt-dlp", e)
            null
        }
    }

    /** Compares two "YYYY.MM.DD" release dates. */
    private fun isAtLeastAsNew(candidate: String, minimum: String): Boolean {
        fun parts(v: String) = v.split('.').mapNotNull { it.toIntOrNull() }
        val c = parts(candidate)
        val m = parts(minimum)
        if (c.size < 3 || m.size < 3) return true // unknown -> keep what is there
        for (i in 0..2) {
            if (c[i] != m[i]) return c[i] > m[i]
        }
        return true
    }

    /**
     * The yt-dlp release date of the runtime that is actually installed on this phone,
     * e.g. "2026.12.02" — or an empty string when it cannot be determined.
     *
     * Why this matters: the set of YouTube player clients changes between yt-dlp
     * releases, and some of them only exist in newer versions. The download service
     * uses this to pick a fast client list that is valid for whatever runtime is
     * installed (the app now bundles a 2026 release, and the in-app update button can
     * install an even newer one).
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

        // 2) The runtime that ships inside this APK is a known value for this build, so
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
