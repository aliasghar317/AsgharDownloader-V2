package com.asghar.downloader.utils

import android.content.Context
import android.util.Log
import com.asghar.downloader.R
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
     * The GitHub API that tells which nightly build of yt-dlp is the latest.
     * The same address that the library uses.
     */
    private const val NIGHTLY_API_URL =
        "https://api.github.com/repos/yt-dlp/yt-dlp-nightly-builds/releases/latest"

    /** The name of the preferences file that the library uses for its version. */
    private const val LIBRARY_PREFS_NAME = "youtubedl-android"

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

    /**
     * True when the FFmpeg that is in the app really runs on this phone.
     *
     * The app carries a small FFmpeg instead of the 34 MB one of the library.
     * It is checked once at the start with a real command, so a download never
     * waits for minutes and then fails with "ffmpeg not found". When it does
     * not run, the person is told right away that the MP3 conversion and the
     * merging are not available.
     */
    @Volatile
    var ffmpegReady: Boolean = false
        private set

    /**
     * Runs the FFmpeg of the app once and looks at the answer.
     *
     * The check is a real run of the program ("-version"), because a file that
     * is there can still refuse to start on a phone with an unusual kernel.
     * It is quick and it never touches the network.
     */
    private fun checkFfmpeg(app: Context): Boolean {
        return try {
            val binary = File(File(app.applicationInfo.nativeLibraryDir, "lib"), "libffmpeg.so")
            if (!binary.exists() || binary.length() < 1_000_000L) {
                Log.w(TAG, "No FFmpeg in the native library folder")
                return false
            }
            // The program is started the same way the library starts Python:
            // with the same environment, so the shared libraries of the runtime
            // are found. Without it the program does not even start.
            val env = mapOf(
                "PATH" to (System.getenv("PATH") ?: "") + ":" + app.applicationInfo.nativeLibraryDir,
                "LD_LIBRARY_PATH" to ffmpegLibraryPath(app),
                "TMPDIR" to app.cacheDir.absolutePath
            )
            val process = ProcessBuilder(binary.absolutePath, "-version")
                .redirectErrorStream(true)
                .apply { environment().putAll(env) }
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)
            val ok = output.contains("ffmpeg version")
            if (ok) Log.i(TAG, "FFmpeg is ready: ${output.lineSequence().firstOrNull()}")
            else Log.w(TAG, "The FFmpeg did not answer (${output.take(200)})")
            ok
        } catch (e: Throwable) {
            Log.w(TAG, "The FFmpeg could not be started: ${e.message}", e)
            false
        }
    }

    /** The folders the shared libraries of the runtime live in. */
    private fun ffmpegLibraryPath(app: Context): String {
        val packages = File(File(app.noBackupFilesDir, "youtubedl-android"), "packages")
        return listOf(
            File(packages, "python/usr/lib").absolutePath,
            File(packages, "ffmpeg/usr/lib").absolutePath
        ).joinToString(":")
    }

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
            // The library's own FFmpeg archive is not shipped any more - the app
            // carries a small FFmpeg (4.28 MB instead of 34 MB) that sits in the
            // native library folder under the name the library hands to yt-dlp
            // ("--ffmpeg-location <nativeLibraryDir>/libffmpeg.so"). The library
            // only unpacks its own archive, so there is nothing to unpack now
            // and its init() is not called at all.
            ffmpegReady = checkFfmpeg(app)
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
            // The resource is called "ytdlp" on purpose: that is the name the
            // library uses for its own copy (res/raw/ytdlp). The resource of the
            // app replaces the one of the library during the merge, so the APK
            // carries ONE yt-dlp instead of two - the current one, not the old
            // 2025.11.12 of the library. That saves about 3 MB.
            val bundled = app.resources.openRawResource(R.raw.ytdlp)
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
            // Safety net: the resource of the app has to have replaced the one of
            // the library during the merge. If it did not, the library would put
            // its own old copy (2025.11.12) in place and the person would see the
            // "your yt-dlp is older than 90 days" warning again. The version is
            // read out of the file that was just written, so this costs nothing.
            val writtenVersion = readVersionFromZipApp(runtimeFile)
            if (writtenVersion == null) {
                Log.w(TAG, "The bundled yt-dlp version could not be read")
            } else if (!isAtLeastAsNew(writtenVersion, BUNDLED_VERSION)) {
                Log.w(TAG, "The bundled yt-dlp is older than expected ($writtenVersion)")
            }
            // The runtime changed, so the cached version is dropped and the
            // value that the library keeps in its settings is refreshed -
            // otherwise it would still name the version that was there
            // before, and the update button would compare against the wrong
            // one.
            cachedRuntimeVersion = ""
            val bundledVersion = readVersionFromZipApp(runtimeFile)
            if (bundledVersion != null) {
                writeLibraryVersion(app, bundledVersion, "yt-dlp $bundledVersion")
            }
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
     * True when `candidate` is NEWER than `installed`.
     *
     * This one is used by the update button, and it is strict: when a date
     * cannot be read, the answer is "yes, go and update". The other helper
     * answers "yes" for unknown dates as well, because it is used to decide
     * whether a file that is already there has to be kept - there an unknown
     * date must not throw the file away.
     *
     * Without this difference the update button could say "you are already up
     * to date" without downloading anything, which is exactly what happened
     * to people whose installed version could not be read.
     */
    private fun isNewerThan(candidate: String, installed: String): Boolean {
        fun parts(v: String) = v.split('.').mapNotNull { it.toIntOrNull() }
        val c = parts(candidate)
        val m = parts(installed)
        // A date that cannot be read: go and update, never say "up to date".
        if (c.size < 3 || m.size < 3) return true
        for (i in 0..2) {
            if (c[i] != m[i]) return c[i] > m[i]
        }
        return false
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

        // 1) The version of the file that is really installed. This is the
        //    truth: it is the engine that the next download will use.
        //
        //    The value that the library keeps in its settings is only a note
        //    of what was installed last, and it can be stale - for example
        //    after the app was updated and the bundled runtime replaced the
        //    installed one.
        val fromFile = installedFileVersion(app)
        if (fromFile != null) {
            cachedRuntimeVersion = fromFile
            return fromFile
        }

        // 2) The library's own version API, as a second chance.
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

        // 3) The runtime that ships inside this APK is a known value for this build, so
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

        // 1) The version of the file that is really installed. The value that
        //    the library keeps in its settings can be stale - for example when
        //    the app was updated and the bundled runtime replaced the
        //    installed one. The file is the truth.
        val fromFile = installedFileVersion(app)
        if (fromFile != null) return "yt-dlp $fromFile"

        // 2) Primary API from the library.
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

    /**
     * Updates the yt-dlp runtime to the latest nightly build.
     *
     * WHY THIS IS NOT THE LIBRARY'S UPDATER
     *
     * The library downloads the release with a connect timeout of 5 seconds
     * and a read timeout of 10 seconds. The file is about 3 MB, and on a slow
     * mobile connection that is not enough - the download then fails with a
     * timeout and the update button looks like it did nothing. That is what
     * happened for people who used the app on a slow network.
     *
     * This updater does the same work, but with timeouts that fit a 3 MB
     * file on a slow connection, with retries and with a check that the
     * downloaded file really is a working yt-dlp before it replaces the
     * running one. The file that is installed is exactly the same file that
     * the library installs: the `yt-dlp` asset of the nightly release.
     *
     * The version is compared with the version of the file that is really
     * installed and not with the value in the settings, because the settings
     * are only written when an update goes all the way through. That way the
     * button always does the right thing, even after the app was updated.
     */
    fun updateToLatest(context: Context): UpdateResult {
        val app = context.applicationContext
        if (!ready && !init(app)) return UpdateResult.FAILED
        if (!hasInternet(app)) return UpdateResult.NO_INTERNET

        // 1) Find the latest nightly release.
        var release: NightlyRelease? = null
        for (attempt in 0 until 3) {
            release = fetchLatestNightly(app)
            if (release != null) break
            Log.w(TAG, "Could not reach GitHub (attempt ${attempt + 1})")
            if (attempt < 2) Thread.sleep(1200L * (attempt + 1))
        }
        val latest = release ?: return UpdateResult.FAILED

        // 2) Compare with the version that is really installed.
        val installed = installedFileVersion(app)
        if (installed != null && !isNewerThan(latest.version, installed)) {
            Log.i(TAG, "yt-dlp is already at $installed, the latest is ${latest.version}")
            return UpdateResult.ALREADY_LATEST
        }
        Log.i(TAG, "Updating yt-dlp: installed=${installed ?: "none"} latest=${latest.version}")

        // 3) Download it.
        val runtimeDir = File(File(app.noBackupFilesDir, RUNTIME_BASE_DIR), RUNTIME_YTDLP_DIR)
        runtimeDir.mkdirs()
        val runtimeFile = File(runtimeDir, RUNTIME_YTDLP_FILE)
        val temp = File(app.cacheDir, "yt-dlp-update.tmp")
        var downloaded = false
        for (attempt in 0 until 3) {
            if (downloadFile(latest.url, temp)) {
                downloaded = true
                break
            }
            Log.w(TAG, "yt-dlp download failed (attempt ${attempt + 1})")
            runCatching { temp.delete() }
            if (attempt < 2) Thread.sleep(1500L * (attempt + 1))
        }
        if (!downloaded) return UpdateResult.FAILED

        // 4) Make sure it really is a working yt-dlp before it replaces the
        //    running one - a half downloaded file would break every download.
        val downloadedVersion = readVersionFromZipApp(temp)
        if (downloadedVersion == null || temp.length() < MIN_RUNTIME_SIZE) {
            Log.e(TAG, "The downloaded yt-dlp is not usable (${temp.length()} bytes)")
            runCatching { temp.delete() }
            return UpdateResult.FAILED
        }
        Log.i(TAG, "Downloaded yt-dlp $downloadedVersion (${temp.length()} bytes)")

        // 5) Install it. The old file is only removed once the new one is in
        //    place, so a failure here leaves a working runtime behind.
        return try {
            val backup = File(runtimeDir, "$RUNTIME_YTDLP_FILE.backup")
            runCatching { backup.delete() }
            if (runtimeFile.exists()) {
                runCatching { runtimeFile.renameTo(backup) }
            }
            val copied = temp.copyTo(runtimeFile, overwrite = true)
            copied.delete()
            runCatching { backup.delete() }
            // The version of the runtime changed, so the cached one is dropped.
            cachedRuntimeVersion = ""
            // The library keeps the release tag in its own settings; that is
            // what its own update button compares against, so it is written
            // here as well.
            writeLibraryVersion(app, latest.tag, latest.name)
            Log.i(TAG, "yt-dlp updated to $downloadedVersion")
            UpdateResult.UPDATED
        } catch (e: Throwable) {
            Log.e(TAG, "Could not install the new yt-dlp", e)
            // Put the old one back so the app keeps working.
            val backup = File(runtimeDir, "$RUNTIME_YTDLP_FILE.backup")
            if (backup.exists()) {
                runCatching {
                    runtimeFile.delete()
                    backup.renameTo(runtimeFile)
                }
            }
            runCatching { temp.delete() }
            UpdateResult.FAILED
        }
    }

    /** A nightly release of yt-dlp. */
    private data class NightlyRelease(
        val tag: String,
        val name: String,
        val version: String,
        val url: String
    )

    /**
     * Asks GitHub for the latest nightly build of yt-dlp.
     *
     * The timeouts are much bigger than the ones of the library, because a
     * slow connection needs more time for the answer of the API.
     */
    private fun fetchLatestNightly(context: Context): NightlyRelease? {
        return try {
            val url = java.net.URL(NIGHTLY_API_URL)
            val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "AsgharDownloader")
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val json = org.json.JSONObject(text)
            val tag = json.optString("tag_name")
            val name = json.optString("name", tag)
            val assets = json.optJSONArray("assets") ?: return null
            var downloadUrl = ""
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.optString("name") == "yt-dlp") {
                    downloadUrl = asset.optString("browser_download_url")
                    break
                }
            }
            if (downloadUrl.isEmpty()) return null
            val version = VERSION_RE.find(tag)?.groupValues?.get(1) ?: tag
            NightlyRelease(tag, name, version, downloadUrl)
        } catch (e: Throwable) {
            Log.w(TAG, "Could not read the latest yt-dlp release", e)
            null
        }
    }

    /**
     * Downloads a file with timeouts that fit a 3 MB download on a slow
     * connection. The library only allows 5 and 10 seconds, which is what
     * made the update button look broken.
     */
    private fun downloadFile(url: String, target: File): Boolean {
        return try {
            val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 120_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "AsgharDownloader")
            }
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                }
            }
            connection.disconnect()
            true
        } catch (e: Throwable) {
            Log.w(TAG, "yt-dlp download failed", e)
            false
        }
    }

    /**
     * The version of the yt-dlp that is really installed, read straight out
     * of the file. This is the truth; the value in the settings is only a
     * note of what was installed last.
     */
    private fun installedFileVersion(context: Context): String? {
        val app = context.applicationContext
        val runtimeFile = File(File(File(app.noBackupFilesDir, RUNTIME_BASE_DIR), RUNTIME_YTDLP_DIR), RUNTIME_YTDLP_FILE)
        if (!runtimeFile.exists() || runtimeFile.length() <= MIN_RUNTIME_SIZE) return null
        return readVersionFromZipApp(runtimeFile)
    }

    /**
     * Writes the version into the settings of the library.
     *
     * The library keeps the release tag under the keys "dlpVersion" and
     * "dlpVersionName" in the preferences file "youtubedl-android", and its
     * own update button compares the tag from GitHub against "dlpVersion".
     * The same file is written here, so the library and the app always name
     * the same version.
     */
    private fun writeLibraryVersion(context: Context, tag: String, name: String) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(LIBRARY_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString("dlpVersion", tag)
                .putString("dlpVersionName", name)
                .apply()
        }
    }

    private fun hasInternet(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                as android.net.ConnectivityManager
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)
}
