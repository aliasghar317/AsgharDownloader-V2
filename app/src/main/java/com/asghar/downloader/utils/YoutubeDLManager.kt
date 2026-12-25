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

    val RUNTIME_LOCK = Any()
    private val PLUGIN_LOCK = Any()

    /**
     * The yt-dlp release that ships inside the APK. This is the file in
     * app/src/main/res/raw/ytdlp — a recent yt-dlp release, NOT the very old one that the
     * youtubedl-android library itself bundles.
     */
    private const val BUNDLED_VERSION = "2026.12.12"

    /** The names of the months, for the short form of the date. */
    private val MONTH_NAMES = listOf(
        "Jan", "Feb", "Mar", "Apr", "May", "Jun",
        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    )

    /** The runtime folder layout that youtubedl-android uses (see YoutubeDL.init()). */
    private const val RUNTIME_BASE_DIR = "youtubedl-android"
    private const val RUNTIME_YTDLP_DIR = "yt-dlp"
    private const val RUNTIME_YTDLP_FILE = "yt-dlp"
    private const val PLUGIN_ASSET = "yt_dlp_plugins/asghar_no_ad_wait.py"
    private const val PLUGIN_ROOT = "asghar-plugins"
    private const val PLUGIN_PATH = "asghar/yt_dlp_plugins/postprocessor/asghar_no_ad_wait.py"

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

    // The settings of the app itself.
    private const val APP_PREFS_NAME = "asghar-downloader"

    /**
     * Matches a yt-dlp release date inside a version string, e.g.
     * "yt-dlp nightly 2026.12.02.020153" -> "2026.12.02", "2026.08.19" -> "2026.08.19".
     */
    private val VERSION_RE = Regex("""(\d{4}\.\d{2}\.\d{2})""")

    // The same as VERSION_RE, but it also takes the build number that a
    // nightly tag carries after the date ("2026.12.02.154008").
    private val VERSION_FULL_RE = Regex("""(\d{4}\.\d{2}\.\d{2}(?:\.\d+)?)""")

    /**
     * The whole version out of the file itself.
     *
     * The version of a nightly build carries a build number after the date
     * ("2026.12.02.233149"). That number is what says which build of the
     * day is really on the phone, so it is read out of the file and not only
     * out of the settings of the library - the settings can be empty after
     * the app was updated.
     */
    private val VERSION_EXACT_RE = Regex("""['"]?(\d{4}\.\d{2}\.\d{2}\.\d+)['"]?""")

    // How long it is waited before the engine is looked at again in the
    // background. A new build comes out once a day, so there is no sense in
    // asking GitHub every time the app is opened.
    // Two hours. A new build of yt-dlp comes out at night, and this way it
    // is picked up during the same day.
    private const val AUTO_UPDATE_INTERVAL_MS = 2L * 60L * 60L * 1000L

    private const val KEY_LAST_AUTO_UPDATE = "ytdlp_last_auto_update"

    // True while the background update is running, so that it does not start
    // a second time.
    private val autoUpdateRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    /** True while a download or an engine check is running. */
    fun isEngineBusy(): Boolean = activeOperations.get() > 0

    private val updateLock = java.util.concurrent.locks.ReentrantLock()
    private val activeOperations = java.util.concurrent.atomic.AtomicInteger(0)
    private val automaticConnections = mutableSetOf<java.net.HttpURLConnection>()

    /** Stop already-started automatic requests as soon as a download or verification starts. */
    fun beginOperation() {
        val pending = synchronized(RUNTIME_LOCK) {
            activeOperations.incrementAndGet()
            automaticConnections.toList().also { automaticConnections.clear() }
        }
        pending.forEach { connection -> runCatching { connection.disconnect() } }
    }
    fun endOperation() { activeOperations.updateAndGet { (it - 1).coerceAtLeast(0) } }

    private fun registerAutomaticConnection(connection: java.net.HttpURLConnection, automatic: Boolean): Boolean =
        synchronized(RUNTIME_LOCK) {
            if (!automatic) true
            else if (activeOperations.get() > 0) false
            else { automaticConnections.add(connection); true }
        }

    private fun releaseAutomaticConnection(connection: java.net.HttpURLConnection) {
        synchronized(RUNTIME_LOCK) { automaticConnections.remove(connection) }
    }

    /**
     * Cached runtime version. Reading it costs one extra yt-dlp process launch, so it is
     * remembered for the lifetime of the app and cleared whenever the engine is updated.
     */
    @Volatile
    private var cachedRuntimeVersion: String = ""
    @Volatile
    private var cachedPluginDir: File? = null

    /** Installs the small yt-dlp plugin outside the runtime so updates cannot erase it. */
    fun pluginDirectory(context: Context): File? = synchronized(PLUGIN_LOCK) {
        val app = context.applicationContext
        val root = File(app.filesDir, PLUGIN_ROOT)
        val target = File(root, PLUGIN_PATH)
        cachedPluginDir?.takeIf { it == root && target.isFile }?.let { return@synchronized it }
        try {
            val asset = app.assets.open(PLUGIN_ASSET).use { it.readBytes() }
            if (!target.isFile || !target.readBytes().contentEquals(asset)) {
                target.parentFile?.mkdirs()
                val temporary = File(target.parentFile, "${target.name}.tmp")
                temporary.writeBytes(asset)
                if (!temporary.renameTo(target)) {
                    temporary.copyTo(target, overwrite = true)
                    temporary.delete()
                }
            }
            cachedPluginDir = root
            root
        } catch (e: Throwable) {
            Log.w(TAG, "Could not install the YouTube startup plugin", e)
            null
        }
    }

    @Volatile
    var ready: Boolean = false
        private set

    @Volatile
    var initializationError: String = ""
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
            val direct = File(app.applicationInfo.nativeLibraryDir, "libffmpeg.so")
            val nested = File(File(app.applicationInfo.nativeLibraryDir, "lib"), "libffmpeg.so")
            val binary = listOf(direct, nested).firstOrNull { it.isFile && it.length() >= 1_000_000L }
            if (binary == null) {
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
            // Process.waitFor(timeout) and destroyForcibly require API 26; keep API 24 working.
            val waiter = Thread { runCatching { process.waitFor() } }.apply {
                isDaemon = true
                name = "ffmpeg-probe"
                start()
            }
            waiter.join(5_000L)
            if (waiter.isAlive) {
                process.destroy()
                waiter.join(1_000L)
                Log.w(TAG, "The FFmpeg check timed out")
                return false
            }
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val ok = process.exitValue() == 0 && output.contains("ffmpeg version")
            if (ok) Log.i(TAG, "FFmpeg is ready: ${output.lineSequence().firstOrNull()}")
            else Log.w(TAG, "The FFmpeg did not answer (${output.take(200)})")
            ok
        } catch (e: Throwable) {
            Log.w(TAG, "The FFmpeg could not be started: ${e.message}", e)
            false
        }
    }

    /**
     * Stream-copy remux of a downloaded video into an MP4 container (with the
     * moov atom at the front). Some merged downloads (typically Facebook HD
     * VP9/Opus pairs) land in MKV, and many gallery apps cannot read a frame
     * from MKV at all — the video then shows as a black thumbnail in the
     * gallery even though it plays. Remuxing changes no pixels and no
     * timestamps; it only changes the container. Returns null on any failure
     * so the caller can simply keep the original file.
     */
    fun remuxToMp4(context: Context, input: File): File? {
        if (!input.isFile || input.length() <= 0L) return null
        if (input.extension.equals("mp4", ignoreCase = true)) return input
        val app = context.applicationContext
        val output = File(input.parentFile, input.nameWithoutExtension + ".mp4")
        val ok = runFfmpegCopy(
            app, input, output,
            emptyList(),
            listOf("-c", "copy", "-movflags", "+faststart")
        )
        return if (ok) {
            Log.i(TAG, "Remuxed ${input.name} to ${output.name} (${output.length()} bytes)")
            output
        } else {
            Log.w(TAG, "Remux failed for ${input.name}")
            null
        }
    }

    /**
     * Stream-copy trim of the dark opening of a video: input seeking drops
     * everything before [seekSeconds] (starting at the keyframe at or
     * before that point) and the result is written as a faststart MP4 whose
     * first frame is the start of the real picture. Returns null on failure.
     */
    fun trimCopyToMp4(context: Context, input: File, seekSeconds: Double): File? {
        if (!input.isFile || input.length() <= 0L || seekSeconds <= 0.0) return null
        val app = context.applicationContext
        val output = File(input.parentFile, input.nameWithoutExtension + ".gfix.mp4")
        val seek = String.format(java.util.Locale.US, "%.3f", seekSeconds)
        val ok = runFfmpegCopy(
            app, input, output,
            listOf("-ss", seek),
            listOf("-c", "copy", "-movflags", "+faststart", "-avoid_negative_ts", "make_zero")
        )
        return if (ok && output.isFile && output.length() > 0L) output else null
    }

    /** Runs the bundled FFmpeg with stream copy and returns true on success. */
    private fun runFfmpegCopy(
        app: Context,
        input: File,
        output: File,
        inputArgs: List<String>,
        outputArgs: List<String>
    ): Boolean {
        val direct = File(app.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val nested = File(File(app.applicationInfo.nativeLibraryDir, "lib"), "libffmpeg.so")
        val binary = listOf(direct, nested).firstOrNull { it.isFile && it.length() >= 1_000_000L }
            ?: return false
        runCatching { if (output.exists()) output.delete() }
        val env = mapOf(
            "PATH" to (System.getenv("PATH") ?: "") + ":" + app.applicationInfo.nativeLibraryDir,
            "LD_LIBRARY_PATH" to ffmpegLibraryPath(app),
            "TMPDIR" to app.cacheDir.absolutePath
        )
        val command = mutableListOf(binary.absolutePath, "-hide_banner", "-loglevel", "error", "-y")
        command.addAll(inputArgs)
        command.addAll(listOf("-i", input.absolutePath))
        command.addAll(outputArgs)
        command.add(output.absolutePath)
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).apply { environment().putAll(env) }.start()
        } catch (e: Throwable) {
            Log.w(TAG, "FFmpeg copy could not start: ${e.message}")
            return false
        }
        // Stream-copy is I/O bound: roughly a second per few MB on eMMC.
        val timeoutMs = (30_000L + input.length() / 1_000_000L * 1_500L).coerceIn(30_000L, 600_000L)
        val outputText = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().use { reader ->
                    val buf = CharArray(4096)
                    while (true) {
                        val read = reader.read(buf)
                        if (read < 0) break
                        synchronized(outputText) { outputText.append(buf, 0, read) }
                    }
                }
            }
        }.apply { isDaemon = true; name = "ffmpeg-copy"; start() }
        val waiter = Thread { runCatching { process.waitFor() } }.apply {
            isDaemon = true
            name = "ffmpeg-copy-wait"
            start()
        }
        waiter.join(timeoutMs)
        if (waiter.isAlive) {
            process.destroy()
            waiter.join(2_000L)
            runCatching { if (output.exists()) output.delete() }
            Log.w(TAG, "FFmpeg copy timed out (${input.name})")
            return false
        }
        reader.join(1_000L)
        val exit = runCatching { process.exitValue() }.getOrDefault(-1)
        if (exit != 0 || !output.isFile || output.length() <= 0L) {
            Log.w(TAG, "FFmpeg copy failed for ${input.name} (exit $exit): ${synchronized(outputText) { outputText.toString().take(300) }}")
            runCatching { if (output.exists()) output.delete() }
            return false
        }
        return true
    }

    /** The folders the shared libraries of the runtime live in. */
    private fun ffmpegLibraryPath(app: Context): String {
        val packages = File(File(app.noBackupFilesDir, "youtubedl-android"), "packages")
        return listOf(
            File(packages, "python/usr/lib").absolutePath,
            File(packages, "ffmpeg/usr/lib").absolutePath
        ).joinToString(":")
    }

    enum class UpdateResult {
        UPDATED,
        ALREADY_LATEST,
        DEFERRED,
        NO_INTERNET,
        FAILED,

        /**
         * The engine itself could not be started, so there was nothing to
         * update. This is not a network problem, and saying that 3 MB were
         * needed would be wrong.
         */
        ENGINE_UNAVAILABLE,

        /**
         * GitHub would not answer - it asks for the release too often from
         * one address, or the connection to it is broken. Nothing was
         * downloaded, so the message about 3 MB would be wrong here too.
         */
        GITHUB_UNREACHABLE
    }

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
            pluginDirectory(app)
            YoutubeDL.getInstance().init(app)
            // The library's own FFmpeg archive is not shipped any more - the app
            // carries a small FFmpeg (4.28 MB instead of 34 MB) that sits in the
            // native library folder under the name the library hands to yt-dlp
            // ("--ffmpeg-location <nativeLibraryDir>/libffmpeg.so"). The library
            // only unpacks its own archive, so there is nothing to unpack now
            // and its init() is not called at all.
            ffmpegReady = checkFfmpeg(app)
            ready = true
            initializationError = ""
            // Reading the zip version does not launch a second Python process on cold start.
            Log.i(TAG, "youtubedl-android initialized; yt-dlp=${installedFileVersion(app) ?: BUNDLED_VERSION}")
            true
        } catch (e: YoutubeDLException) {
            initializationError = sanitizeYoutubeError(e.message ?: e.cause?.message).ifBlank { e.javaClass.simpleName }
            Log.e(TAG, "Downloader initialization failed", e)
            ready = false
            false
        } catch (e: Throwable) {
            initializationError = sanitizeYoutubeError(e.message ?: e.cause?.message).ifBlank { e.javaClass.simpleName }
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
    /** Reinstalls the bundled copy without removing the current path before replacement. */
    fun forceRestoreBundled(context: Context): Boolean = installBundledYtDlp(context.applicationContext, force = true)

    private fun installBundledYtDlp(app: Context, force: Boolean = false): Boolean {
        return synchronized(RUNTIME_LOCK) {
            try {
                val runtimeDir = File(File(app.noBackupFilesDir, RUNTIME_BASE_DIR), RUNTIME_YTDLP_DIR)
                val runtimeFile = File(runtimeDir, RUNTIME_YTDLP_FILE)

                if (!force && runtimeFile.exists() && runtimeFile.length() > MIN_RUNTIME_SIZE) {
                    val installed = readVersionFromZipApp(runtimeFile)
                    if (installed != null && isAtLeastAsNew(installed, BUNDLED_VERSION)) {
                        Log.i(TAG, "yt-dlp runtime already present ($installed, ${runtimeFile.length()} bytes)")
                        return@synchronized true
                    }
                    // Keep the old path until the new archive is complete and can be renamed over it.
                    Log.i(TAG, "Replacing outdated yt-dlp runtime (${installed ?: "unknown"})")
                }

                runtimeDir.mkdirs()
                val tempFile = File(runtimeDir, "${RUNTIME_YTDLP_FILE}.bundled.tmp")
                // The resource is called "ytdlp" on purpose: that is the name the
                // library uses for its own copy (res/raw/ytdlp). The resource of the
                // app replaces the one of the library during the merge, so the APK
                // carries ONE yt-dlp instead of two - the current one, not the old
                // 2025.11.12 of the library. That saves about 3 MB.
                val bundled = app.resources.openRawResource(R.raw.ytdlp)
                bundled.use { input ->
                    tempFile.outputStream().use { output -> input.copyTo(output) }
                }
                val size = tempFile.length()
                if (size < MIN_RUNTIME_SIZE || !isUsableRuntime(tempFile)) {
                    Log.w(TAG, "Bundled yt-dlp looks incomplete ($size bytes)")
                    tempFile.delete()
                    return@synchronized false
                }
                if (!installRuntime(tempFile, runtimeFile)) {
                    tempFile.delete()
                    return@synchronized false
                }
                tempFile.delete()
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
                // The runtime changed, so clear the cached version and update library settings.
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
    }

    /**
     * Reads the yt-dlp release date straight out of an installed runtime by looking at
     * its `yt_dlp/version.py` entry. No process is started and no network is used.
     * Returns e.g. "2026.12.02", or null when it cannot be read.
     *
     * Two shapes of the file have to work here:
     *
     *  - the zipapp ("yt-dlp" asset of a GitHub release and the file that is
     *    bundled with the app): a zip archive that starts with a shebang,
     *    where `yt_dlp/version.py` is a normal entry.
     *  - a one-file build, where the version lives inside the archive that is
     *    appended to the executable and the file therefore does not start with
     *    the zip signature at all.
     *
     * The old code only knew the first shape. When the update button brought
     * down a file of the second shape, the version could not be read, the file
     * was thrown away as "not usable" and the button always said that the
     * update did not go through - even though the download itself was fine.
     */
    private fun readVersionFromZipApp(file: File): String? {
        if (!file.exists() || file.length() <= 0) return null
        // 1) The normal case: a zip archive, with or without a shebang in
        //    front of it.
        readVersionFromZip(file)?.let { return it }
        // 2) A one-file build: an executable with a zip archive stuck to its
        //    end. The archive is not at the front of the file, so it is read
        //    on its own.
        return readVersionFromAppendedZip(file)
    }

    /** Reads `yt_dlp/version.py` out of a file that is a zip archive itself. */
    private fun readVersionFromZip(file: File): String? {
        return try {
            java.util.zip.ZipFile(file).use { zip ->
                val entry = zip.getEntry("yt_dlp/version.py") ?: return null
                val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                // The whole version first - it carries the build number of a
                // nightly build. The date is only used when the file does
                // not carry the number.
                VERSION_EXACT_RE.find(text)?.groupValues?.get(1)
                    ?: VERSION_RE.find(text)?.groupValues?.get(1)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Could not read the version out of the yt-dlp zip", e)
            null
        }
    }

    /**
     * Reads the version out of a one-file build.
     *
     * Such a file is an executable with a zip archive stuck to its end, so
     * the archive does not start at the beginning of the file. The archive
     * itself is cut out and read as a normal zip.
     *
     * The place where the archive starts is taken from the "end of central
     * directory" record at the back of the file: it says how many bytes the
     * central directory takes and where it starts, and the difference
     * between that place and the start of the central directory is the
     * place where the archive begins.
     */
    private fun readVersionFromAppendedZip(file: File): String? {
        return try {
            val bytes = file.readBytes()
            // The end of central directory record starts with "PK\u0005\u0006".
            val end = findEndOfCentralDirectory(bytes)
            if (end < 0) return null
            // Offsets 10 and 12 hold the size of the central directory and
            // the offset of its start, counted from the beginning of the
            // archive.
            val directorySize = readShort(bytes, end + 12)
            val directoryOffset = readInt(bytes, end + 16)
            val start = end - directorySize - directoryOffset
            if (start <= 0 || start >= bytes.size) return null
            java.util.zip.ZipInputStream(
                java.io.ByteArrayInputStream(bytes, start, bytes.size - start)
            ).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (entry.name.endsWith("yt_dlp/version.py")) {
                        val text = zip.bufferedReader().use { it.readText() }
                        return VERSION_RE.find(text)?.groupValues?.get(1)
                    }
                    entry = zip.nextEntry
                }
            }
            null
        } catch (e: Throwable) {
            Log.w(TAG, "Could not read the version out of the yt-dlp one-file build", e)
            null
        }
    }

    /**
     * The place of the end of central directory record.
     *
     * It is looked for from the back of the file, because a comment may sit
     * behind it.
     */
    private fun findEndOfCentralDirectory(bytes: ByteArray): Int {
        val lowest = maxOf(0, bytes.size - 66_000)
        var offset = bytes.size - 22
        while (offset >= lowest) {
            if (isEndOfCentralDirectory(bytes, offset)) return offset
            offset--
        }
        return -1
    }

    /** A number of two bytes, little endian, at [offset]. */
    private fun readShort(bytes: ByteArray, offset: Int): Int {
        if (offset + 2 > bytes.size) return 0
        return (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    /** A number of four bytes, little endian, at [offset]. */
    private fun readInt(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return 0
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }

    /** True when the four bytes at [offset] are the end of central directory marker. */
    private fun isEndOfCentralDirectory(bytes: ByteArray, offset: Int): Boolean {
        return offset >= 0 && offset + 4 <= bytes.size &&
            bytes[offset] == 0x50.toByte() && bytes[offset + 1] == 0x4B.toByte() &&
            bytes[offset + 2] == 0x05.toByte() && bytes[offset + 3] == 0x06.toByte()
    }

    /**
     * Compares two release dates ("2026.12.02" or "2026.12.02.154008").
     *
     * The build number that a nightly tag carries after the date is compared
     * as well, so a nightly build of today is newer than the plain date of
     * today. When the two cannot be compared, the answer is "yes" - a file
     * that is already there must not be thrown away because its date could
     * not be read.
     */
    private fun isAtLeastAsNew(candidate: String, minimum: String): Boolean {
        fun parts(v: String) = v.split('.').mapNotNull { it.toIntOrNull() }
        val c = parts(candidate)
        val m = parts(minimum)
        if (c.size < 3 || m.size < 3) return true // unknown -> keep what is there
        // The version that is read out of the file carries only the date
        // ("2026.12.02"), while the tag of the release carries the build
        // number as well ("2026.12.02.233149"). The date is the same, so
        // the file is the build that is wanted - the number after the date
        // says how late that build was made, not that it is a different
        // release.
        val dateOnly = minOf(c.size, m.size)
        for (i in 0 until dateOnly) {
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
        // The date is compared first. The build number that a nightly tag
        // carries after it ("2026.12.02.154008") is only looked at when
        // both sides carry one: the version that is read out of the
        // installed file has only the date, so a build of the same day
        // counts as the one that is wanted.
        val dateOnly = minOf(c.size, m.size)
        for (i in 0 until dateOnly) {
            if (c[i] != m[i]) return c[i] > m[i]
        }
        // Both sides carry a build number: the smaller one is the older
        // build of that day.
        if (c.size > dateOnly && m.size > dateOnly) {
            for (i in dateOnly until maxOf(c.size, m.size)) {
                val cv = c.getOrNull(i) ?: 0
                val mv = m.getOrNull(i) ?: 0
                if (cv != mv) return cv > mv
            }
            return false
        }
        // One side has a build number and the other does not. The date is
        // the same on both sides, so the side that carries the build number
        // is the newer build of that day.
        if (c.size > dateOnly) return true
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
        if (fromFile != null) {
            // The tag of the release is shown together with the date when it
            // is known, because a nightly build has a build number after the
            // date ("2026.12.02.154008") and that is the number that says
            // which build is really running.
            val tag = runCatching { YoutubeDL.getInstance().version(app) }.getOrNull()?.trim()
            val tagVersion = tag?.let { VERSION_FULL_RE.find(it)?.groupValues?.get(1) }
            return if (!tagVersion.isNullOrBlank() && tagVersion != fromFile) {
                "yt-dlp $tagVersion"
            } else {
                "yt-dlp $fromFile"
            }
        }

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
    fun updateToLatest(context: Context, automatic: Boolean = false): UpdateResult {
        if (!updateLock.tryLock()) return UpdateResult.DEFERRED
        try {
            return updateToLatestLocked(context, automatic)
        } finally {
            updateLock.unlock()
        }
    }

    private fun updateToLatestLocked(context: Context, automatic: Boolean): UpdateResult {
        val app = context.applicationContext
        if (activeOperations.get() > 0) return UpdateResult.DEFERRED
        if (!ready && !init(app)) return UpdateResult.ENGINE_UNAVAILABLE
        if (!hasInternet(app)) return UpdateResult.NO_INTERNET

        // 1) Find the latest nightly release.
        var release: NightlyRelease? = null
        for (attempt in 0 until 3) {
            if (automatic && activeOperations.get() > 0) return UpdateResult.DEFERRED
            release = fetchLatestNightly(app, automatic)
            if (release != null) break
            if (automatic && activeOperations.get() > 0) return UpdateResult.DEFERRED
            Log.w(TAG, "Could not reach GitHub (attempt ${attempt + 1})")
            if (attempt < 2) Thread.sleep(1200L * (attempt + 1))
        }
        if (automatic && activeOperations.get() > 0) return UpdateResult.DEFERRED
        // GitHub was asked and did not answer. Nothing was downloaded, so
        // the message about 3 MB would be wrong here.
        val latest = release ?: return UpdateResult.GITHUB_UNREACHABLE

        // 2) Compare with the version that is really installed.
        //
        //    The file on the phone is the truth, but it carries only the date
        //    of the release. The tag of the release carries the build number
        //    as well, and it is used when it belongs to the file that is
        //    installed - otherwise a build of the same day would be
        //    downloaded again and again.
        //
        //    The file itself is read out fully: a nightly build carries a
        //    build number after the date ("2026.12.02.233149"), and that
        //    number is what says which build of the day is really on the
        //    phone. The tag of the library is only used when the file does
        //    not carry a number.
        val installed = installedFileVersion(app)
        val installedTag = runCatching { YoutubeDL.getInstance().version(app) }.getOrNull()
        val installedFull = installed
            ?.takeIf { VERSION_EXACT_RE.matches(it) }
            ?: installedTag
                ?.let { VERSION_FULL_RE.find(it)?.groupValues?.get(1) }
                ?.takeIf { installed != null && it.startsWith(installed) }
        // The version that is compared against the newest one.
        //
        // Every answer is used, one after the other, so that the app can
        // always say that the engine is already up to date instead of
        // downloading the whole file again and then saying that the
        // update did not go through:
        //
        //   1. the file on the phone, with its build number
        //   2. the tag of the library
        //   3. the version that this build of the app carries
        //
        // The third one is the last answer, and it is always there. Before
        // this it was missing, so a phone where the file could not be read
        // got the message about 3 MB even though the engine was the newest
        // one.
        val bundledFallback = BUNDLED_VERSION
        val installedForCompare = installedFull
            ?: installed
            ?: installedTag?.let { VERSION_FULL_RE.find(it)?.groupValues?.get(1) }
            ?: bundledFallback
        // The newest one on GitHub and the one on the phone are compared.
        //
        // The rule is simple and it is the one that the person sees: the
        // date on the home screen is the version of the engine. When the
        // date on GitHub is the same as the date on the phone, the engine
        // is the newest one and the button says so.
        //
        // Two builds of the same day are told apart by their build number,
        // so that the newer build of that day is fetched when it is really
        // newer.
        //
        // The date on its own is NOT enough. A new nightly of the same day
        // comes out at night, and the phone often still has the older build
        // of that day. When the day was compared alone, the app said "the
        // engine is already up to date" and never fetched the new build.
        // So the build number is compared as well, and the update goes
        // through when the build of that day is newer.
        val latestFull = latest.comparableVersion
        val latestDate = latestFull.split(".").take(3).joinToString(".")
        val installedDate = installedForCompare.split(".").take(3).joinToString(".")
        val sameDay = installedDate == latestDate
        val sameBuild = installedForCompare == latestFull
        val installedIsNewer = isNewerThan(latestFull, installedForCompare)
        if (sameBuild || !installedIsNewer) {
            Log.i(TAG, "yt-dlp is already at $installedForCompare, the latest is ${latest.version}")
            runCatching {
                prefs(app).edit().putString(KEY_LATEST_SEEN, latestFull).apply()
            }
            return UpdateResult.ALREADY_LATEST
        }
        // The tag that the library keeps can also say that the engine is
        // the newest one. It is only used when the file on the phone could
        // not be read, because the file is the truth.
        val libraryTagFull = installedTag?.let { VERSION_FULL_RE.find(it)?.groupValues?.get(1) }
        if (installed == null && libraryTagFull != null) {
            if (!isNewerThan(latestFull, libraryTagFull)) {
                Log.i(TAG, "The library says the engine is at $libraryTagFull, the latest is ${latest.version}")
                return UpdateResult.ALREADY_LATEST
            }
        }
        Log.i(TAG, "Updating yt-dlp: installed=${installed ?: "none"} latest=${latest.comparableVersion}")
        // The number of the newest build is written down, so that the
        // screen can say whether the engine on the phone is the newest
        // one without asking github again.
        runCatching {
            prefs(app).edit().putString(KEY_LATEST_SEEN, latest.comparableVersion).apply()
        }

        // 3) Download it.
        val runtimeDir = File(File(app.noBackupFilesDir, RUNTIME_BASE_DIR), RUNTIME_YTDLP_DIR)
        runtimeDir.mkdirs()
        val runtimeFile = File(runtimeDir, RUNTIME_YTDLP_FILE)
        val temp = File(app.cacheDir, "yt-dlp-update.tmp")
        var downloaded = false
        // The address of the release and the address of the asset itself.
        // The first one is the usual way to get a file from GitHub, the
        // second one is the way of the API of GitHub. They are tried one
        // after the other, so that a failure of one of them does not stop
        // the update.
        val addresses = listOfNotNull(
            latest.url.takeIf { it.isNotBlank() },
            latest.assetApiUrl.takeIf { it.isNotBlank() }
        )
        for (address in addresses) {
            for (attempt in 0 until 3) {
                if (automatic && activeOperations.get() > 0) return UpdateResult.DEFERRED
                if (downloadFile(address, temp, automatic)) {
                    downloaded = true
                    break
                }
                if (automatic && activeOperations.get() > 0) {
                    runCatching { temp.delete() }
                    return UpdateResult.DEFERRED
                }
                Log.w(TAG, "yt-dlp download failed (attempt ${attempt + 1} of ${address})")
                runCatching { temp.delete() }
                if (attempt < 2) Thread.sleep(1500L * (attempt + 1))
            }
            if (downloaded) break
        }
        if (automatic && activeOperations.get() > 0) return UpdateResult.DEFERRED
        if (!downloaded) {
            // The file could not be downloaded. Before it is called a
            // failure, the engine that is really on the phone is looked at
            // once more: when it is already the newest one, the message
            // about 3 MB would be wrong and confusing.
            val stillCurrent = currentInstalledVersion(app)
            if (stillCurrent != null &&
                !isNewerThan(latest.comparableVersion, stillCurrent)
            ) {
                Log.i(TAG, "The download failed but the installed engine is current: $stillCurrent")
                return UpdateResult.ALREADY_LATEST
            }
            return UpdateResult.FAILED
        }

        // 4) Make sure it really is a working yt-dlp before it replaces the
        //    running one - a half downloaded file would break every download.
        //
        //    The check is on the size and on the shape of the file, NOT on the
        //    version. A build whose version cannot be read is still a working
        //    build, and throwing it away because of that was the reason why
        //    the update button always said that the update did not go
        //    through.
        if (!isUsableRuntime(temp)) {
            Log.e(TAG, "The downloaded yt-dlp is not usable (${temp.length()} bytes)")
            runCatching { temp.delete() }
            return UpdateResult.FAILED
        }
        val downloadedVersion = readVersionFromZipApp(temp)
        Log.i(TAG, "Downloaded yt-dlp ${downloadedVersion ?: latest.version} (${temp.length()} bytes)")

        // 5) Put the new file in place. A download may have started while GitHub was being read.
        if (activeOperations.get() > 0) {
            runCatching { temp.delete() }
            return UpdateResult.DEFERRED
        }
        val putInPlace = try {
            synchronized(RUNTIME_LOCK) {
                if (activeOperations.get() > 0) null else installRuntime(temp, runtimeFile)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Could not install the new yt-dlp", e)
            runCatching { temp.delete() }
            return UpdateResult.FAILED
        }
        if (putInPlace == null) {
            runCatching { temp.delete() }
            return UpdateResult.DEFERRED
        }
        if (!putInPlace) {
            Log.e(TAG, "The new yt-dlp could not be put in place")
            runCatching { temp.delete() }
            return UpdateResult.FAILED
        }

        // 6) The settings of the library are brought in line with the file
        //    that is now installed.
        //
        //    This has to happen BEFORE the update of the library is called.
        //    The library compares the tag in its settings with the tag of
        //    GitHub: when the two are the same it says "already up to date"
        //    and downloads nothing. When the settings still carried the old
        //    tag, the library would download the whole file a second time -
        //    with its own short timeouts, so that download would fail, and
        //    the button would say that the update did not go through even
        //    though the new file was already in place. That is exactly what
        //    was seen.
        writeLibraryVersion(app, latest.tag, latest.name)

        // The manual update still calls the library; automatic updates must not let it
        // replace the runtime concurrently with a download or start a second network fetch.
        val libraryStatus = if (!automatic && activeOperations.get() == 0) synchronized(RUNTIME_LOCK) {
            try {
                YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel._NIGHTLY)
            } catch (e: Throwable) {
                Log.w(TAG, "The library could not be brought in line after the update", e)
                null
            }
        } else null
        Log.i(TAG, "The library update returned ${libraryStatus ?: "nothing"}")

        // The library may have put its own copy in place while it was
        // updating. When that happened, the file that is installed now has to
        // be read again, so that the version that is shown is the one that
        // will really be used for the next download.
        //
        // This check matters: when the download of the library fails, it puts
        // the bundled yt-dlp back - and the bundled one is the older release
        // that came with the app. Without this check the button would say
        // "updated successfully" while the phone was left with the old
        // engine, which is exactly what people saw.
        cachedRuntimeVersion = ""
        var versionAfter = installedFileVersion(app)
        val isNewerInstalled = versionAfter != null &&
            isAtLeastAsNew(versionAfter, latest.comparableVersion)
        if (versionAfter == null || !isNewerInstalled) {
            Log.w(TAG, "The library left an older yt-dlp in place ($versionAfter); the downloaded file is put back")
            // The file that was downloaded is put back. It has to be there
            // still: when the library puts the older bundled file back, the
            // file that was just downloaded is the only one that is really
            // the new release.
            var putBack = false
            if (temp.exists() && temp.length() > MIN_RUNTIME_SIZE) {
                putBack = try {
                    installRuntime(temp, runtimeFile)
                } catch (e: Throwable) {
                    Log.e(TAG, "Could not put the downloaded yt-dlp back", e)
                    false
                }
            } else {
                Log.w(TAG, "The downloaded file is gone, so it cannot be put back")
            }
            cachedRuntimeVersion = ""
            versionAfter = installedFileVersion(app)
            if (!putBack || versionAfter == null) {
                // The update really did not go through. But when the engine
                // that is on the phone is at least the one that was wanted
                // before, the person is told that it is up to date and not
                // that something failed - the message about a failure
                // would be wrong, because the phone is left with a working
                // engine.
                val stillCurrent = currentInstalledVersion(app)
                if (stillCurrent != null &&
                    !isNewerThan(latest.comparableVersion, stillCurrent)
                ) {
                    Log.i(TAG, "The file could not be put back, but the engine is current: $stillCurrent")
                    return UpdateResult.ALREADY_LATEST
                }
                runCatching { temp.delete() }
                return UpdateResult.FAILED
            }
        }

        // The library keeps the release tag in its own settings; that is
        // what its own update button compares against. It was written above,
        // but the library may have changed it while it was updating, so it
        // is written once more when it is not the tag that is wanted.
        val stored = runCatching { YoutubeDL.getInstance().version(app) }.getOrNull()
        if (stored.isNullOrBlank() || stored != latest.tag) {
            writeLibraryVersion(app, latest.tag, latest.name)
        }

        Log.i(TAG, "yt-dlp updated to $versionAfter")
        return UpdateResult.UPDATED
    }

    /**
     * Replaces the runtime atomically. The old path stays available until the complete
     * new archive is renamed over it: Python may open it during a cold-start download.
     */
    private fun installRuntime(source: File, target: File): Boolean {
        return synchronized(RUNTIME_LOCK) {
            val backup = File(target.parentFile, "${target.name}.backup")
            val tempTarget = File(target.parentFile, "${target.name}.tmp")
            if (!source.isFile || !isUsableRuntime(source)) return@synchronized false
            if (target.parentFile?.isDirectory != true && target.parentFile?.mkdirs() != true) return@synchronized false
            try {
                if (source.absolutePath != tempTarget.absolutePath) {
                    runCatching { tempTarget.delete() }
                    source.copyTo(tempTarget, overwrite = true)
                }
                if (!isUsableRuntime(tempTarget)) return@synchronized false
                if (target.exists()) target.copyTo(backup, overwrite = true)
                // Same-directory rename replaces the old inode without a missing/partial path.
                // If an OEM refuses replacement, keep the old file; never copy over it in place.
                if (!tempTarget.renameTo(target)) {
                    Log.e(TAG, "The yt-dlp runtime could not be replaced atomically")
                    return@synchronized false
                }
                if (!isUsableRuntime(target)) {
                    Log.e(TAG, "The new yt-dlp is not complete after replacement")
                    if (backup.isFile) backup.renameTo(target)
                    return@synchronized false
                }
                runCatching { backup.delete() }
                cachedRuntimeVersion = ""
                true
            } catch (e: Throwable) {
                Log.e(TAG, "The new yt-dlp could not be copied in place", e)
                if (backup.isFile && !isUsableRuntime(target)) runCatching { backup.renameTo(target) }
                false
            } finally {
                if (tempTarget.isFile) runCatching { tempTarget.delete() }
            }
        }
    }

    /**
     * True when a downloaded file can be used as the yt-dlp runtime.
     *
     * Two things are checked: that the file is big enough to be a real
     * yt-dlp, and that it has the shape of one. A yt-dlp is either a zip
     * archive (the zipapp of a GitHub release) or an executable with a zip
     * archive stuck to its end (a one-file build). Both are accepted, so
     * that the update button does not throw away a good download only
     * because the version could not be read out of it.
     */
    fun isUsableRuntime(file: File): Boolean {
        if (!file.exists() || file.length() < MIN_RUNTIME_SIZE) return false
        return try {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val head = ByteArray(4)
                raf.readFully(head)
                val isZip = head[0] == 0x50.toByte() && head[1] == 0x4B.toByte()
                if (isZip) return@use true
                // Not a zip at the front: it has to be a one-file build, which
                // ends with a zip archive. Looking for the end of central
                // directory marker proves that.
                val length = raf.length()
                val tailLength = minOf(length, 66_000L).toInt()
                val tail = ByteArray(tailLength)
                raf.seek(length - tailLength)
                raf.readFully(tail)
                var i = tailLength - 22
                while (i >= 0) {
                    if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                        tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
                    ) {
                        return@use true
                    }
                    i--
                }
                false
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Could not check the downloaded yt-dlp", e)
            false
        }
    }

    /**
     * Brings the engine up to date in the background, without saying
     * anything to the person.
     *
     * This is called once when the app is opened. The new yt-dlp is only put
     * in place when it really is a newer one; when the network is not there
     * or the download does not work, the engine that is already there keeps
     * running and nothing is said about it.
     *
     * The person sees the result in the version line on the Downloads
     * screen - the date there changes by itself.
     */
    fun updateInBackground(context: Context) {
        val app = context.applicationContext
        if (autoUpdateRunning.getAndSet(true)) return
        Thread {
            try {
                // Wait until the engine is ready and idle instead of giving
                // up. This is called from onStart (before the engine has
                // finished starting) and again right after starting, while
                // a startup check may still be running; returning in those
                // moments meant the automatic update never ran at all,
                // while the manual button worked because it is tapped later.
                val deadlineMs = System.currentTimeMillis() + 180_000L
                while ((!ready || activeOperations.get() > 0) && System.currentTimeMillis() < deadlineMs) {
                    Thread.sleep(1_000L)
                }
                if (!ready) {
                    Log.i(TAG, "Automatic engine update skipped: engine not ready")
                    return@Thread
                }
                if (activeOperations.get() > 0) return@Thread
                if (!hasInternet(app)) {
                    Log.i(TAG, "No internet: the engine is left as it is")
                    return@Thread
                }
                // Respect remotely configurable network preferences. A runtime is several MB.
                // Downloads and cookie checks still take priority on every network.
                if (isVpnActive(app) && !RemoteConfig.ytdlpAutoOnVpn(app)) {
                    Log.i(TAG, "Automatic engine update deferred on VPN")
                    return@Thread
                }
                if (!isUnmetered(app) && !RemoteConfig.ytdlpAutoOnMetered(app)) {
                    Log.i(TAG, "Automatic engine update deferred on metered data")
                    return@Thread
                }
                // Only once a day. A new build of yt-dlp comes out at night,
                // and there is no sense in asking GitHub every time the app is
                // opened.
                val last = prefs(app).getLong(KEY_LAST_AUTO_UPDATE, 0L)
                val now = System.currentTimeMillis()
                // How long is waited is taken from the settings file, so
                // that it can be made shorter when a new build of the
                // evening is wanted.
                val intervalMs = RemoteConfig.ytdlpIntervalMinutes(
                    app, (AUTO_UPDATE_INTERVAL_MS / 60000L).toInt()
                ).toLong() * 60L * 1000L
                if (now - last < intervalMs) {
                    Log.i(TAG, "The engine was checked recently; nothing to do")
                    return@Thread
                }

                val result = updateToLatest(app, automatic = true)
                Log.i(TAG, "The engine was brought up to date in the background: $result")
                if (result == UpdateResult.DEFERRED) return@Thread

                // The time of the last check is only written when the check
                // really went through. Before, it was written before the
                // update, so a single download that did not make it - on a
                // slow connection, for example - kept the engine from being
                // checked again for twelve hours.
                if (result == UpdateResult.UPDATED || result == UpdateResult.ALREADY_LATEST) {
                    prefs(app).edit().putLong(KEY_LAST_AUTO_UPDATE, now).apply()
                } else {
                    // A failed check is tried again a little later, but not
                    // on every single start of the app.
                    prefs(app).edit().putLong(KEY_LAST_AUTO_UPDATE, now - intervalMs / 4).apply()
                }
            } catch (e: Throwable) {
                // Nothing is said to the person: a failed update in the
                // background is not an error for them, the engine that is
                // already there keeps working.
                Log.w(TAG, "The background update did not go through", e)
            } finally {
                autoUpdateRunning.set(false)
            }
        }.apply {
            isDaemon = true
            name = "yt-dlp-auto-update"
        }.start()
    }

    /** A nightly release of yt-dlp. */
    private data class NightlyRelease(
        val tag: String,
        val name: String,
        val version: String,
        val url: String,
        val assetApiUrl: String = ""
    ) {
        /**
         * The version that is compared against the installed one.
         *
         * It is the tag with the dots of the date turned into a form that can
         * be compared part by part, and it keeps the build number of a
         * nightly, so that "2026.12.02.154008" is newer than
         * "2026.12.02.120000".
         */
        val comparableVersion: String
            get() = VERSION_FULL_RE.find(tag)?.groupValues?.get(1) ?: version
    }

    /**
     * Asks GitHub for the latest nightly build of yt-dlp.
     *
     * The timeouts are much bigger than the ones of the library, because a
     * slow connection needs more time for the answer of the API.
     */
    private fun fetchLatestNightly(context: Context, automatic: Boolean = false): NightlyRelease? {
        var conn: java.net.HttpURLConnection? = null
        return try {
            val url = java.net.URL(NIGHTLY_API_URL)
            val connection = (url.openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "AsgharDownloader")
            }
            conn = connection
            if (!registerAutomaticConnection(connection, automatic)) return null
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            val json = org.json.JSONObject(text)
            val tag = json.optString("tag_name")
            val name = json.optString("name", tag)
            val assets = json.optJSONArray("assets") ?: return null
            // The asset that is needed is the zipapp called "yt-dlp". The
            // other assets of the release are either for other systems
            // (windows, macos) or far bigger one-file builds that the
            // library cannot use, so only this one is taken.
            var downloadUrl = ""
            // The address of the asset itself. GitHub answers it with the
            // file and not with a small page, and it does not need a signed
            // address that can go out of date.
            var assetApiUrl = ""
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.optString("name") == "yt-dlp") {
                    downloadUrl = asset.optString("browser_download_url")
                    assetApiUrl = asset.optString("url")
                    break
                }
            }
            if (downloadUrl.isEmpty()) {
                Log.w(TAG, "The release $tag has no yt-dlp asset")
                return null
            }
            // The full tag is kept, including the build number of a nightly
            // ("2026.12.02.154008"). Only the date was kept before, so two
            // nightlies of the same day could not be told apart and the
            // button said "already up to date" for a build that was older.
            val version = VERSION_RE.find(tag)?.groupValues?.get(1) ?: tag
            NightlyRelease(tag, name, version, downloadUrl, assetApiUrl)
        } catch (e: Throwable) {
            if (!automatic || activeOperations.get() == 0) Log.w(TAG, "Could not read the latest yt-dlp release", e)
            null
        } finally {
            conn?.let {
                if (automatic) releaseAutomaticConnection(it)
                runCatching { it.disconnect() }
            }
        }
    }

    /**
     * Downloads a file with timeouts that fit a 3 MB download on a slow
     * connection. The library only allows 5 and 10 seconds, which is what
     * made the update button look broken.
     */
    private fun downloadFile(url: String, target: File, automatic: Boolean = false): Boolean {
        var connection: java.net.HttpURLConnection? = null
        return try {
            if (automatic && activeOperations.get() > 0) return false
            val request = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 45_000
                readTimeout = 180_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "AsgharDownloader")
                // The address of the API of GitHub needs a different header:
                // it then hands over the file itself. The address of the
                // release takes any answer.
                if (url.contains("api.github.com")) {
                    setRequestProperty("Accept", "application/octet-stream")
                } else {
                    setRequestProperty("Accept", "*/*")
                }
            }
            connection = request
            if (!registerAutomaticConnection(request, automatic)) return false
            // A redirect that is not followed would hand over a small page
            // instead of the file, so the answer is checked.
            val code = request.responseCode
            if (code !in 200..299) {
                Log.w(TAG, "The download of yt-dlp was refused with the code $code")
                return false
            }
            request.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (automatic && activeOperations.get() > 0) return false
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                }
            }
            // The file has to be complete. When the server says how big it
            // is, that number is checked; a file that stops in the middle
            // would be a broken runtime.
            val expected = request.getHeaderField("Content-Length")?.toLongOrNull()
            val actual = target.length()
            if (expected != null && expected > 0 && actual != expected) {
                Log.w(TAG, "The download of yt-dlp was cut short ($actual of $expected bytes)")
                return false
            }
            true
        } catch (e: Throwable) {
            if (!automatic || activeOperations.get() == 0) Log.w(TAG, "yt-dlp download failed", e)
            false
        } finally {
            try {
                connection?.let {
                    if (automatic) releaseAutomaticConnection(it)
                    it.disconnect()
                }
            } catch (ignored: Throwable) {
            }
        }
    }

    /**
     * The version of the yt-dlp that is really installed, read straight out
     * of the file. This is the truth; the value in the settings is only a
     * note of what was installed last.
     */
    /**
     * The date of the engine that is really installed, and nothing else.
     *
     * The full version of a nightly build carries a build number after the
     * date ("2026.12.02.154008"), but the date on its own is what the person
     * needs to see: a newer date means a newer engine. The same date is
     * written in a short form as well ("02 Dec 2026"), so that it can be
     * read at a glance.
     */
    /** Where the number of the newest build that was seen is kept. */
    private const val KEY_LATEST_SEEN = "ytdlp_latest_seen"

    /**
     * The number of the newest build that was seen the last time.
     *
     * It is kept on the phone, so that the newest one on github does not
     * have to be asked for every time the app is opened. The background
     * check writes it down when it looks.
     */
    fun latestSeen(context: Context): String {
        val app = context.applicationContext
        return runCatching {
            prefs(app).getString(KEY_LATEST_SEEN, "") ?: ""
        }.getOrDefault("")
    }

    /**
     * Says what the state of the engine is: whether the one that is on
     * the phone is the newest one, or whether a newer one is there.
     *
     * The date alone cannot say this. Two builds of the same day cannot
     * be told apart by the date, and a new build of yt-dlp comes out at
     * night. So the build number of the newest one is compared with the
     * build number that is really on the phone.
     *
     * The answer is one of:
     *   LATEST      the engine on the phone is the newest one
     *   NEWER       a newer engine is there, the phone has an older one
     *   UNKNOWN     it could not be found out (no internet, and so on)
     */
    enum class EngineState { LATEST, NEWER, UNKNOWN }

    /**
     * Compares the engine that is on the phone with the newest one that
     * is on github.
     *
     * Nothing is shown to the person and nothing is written: it only
     * reads. The check is done in the background, so the screen does not
     * wait for it.
     */
    fun engineState(context: Context, onResult: (EngineState) -> Unit) {
        val app = context.applicationContext
        Thread {
            val state = try {
                if (!hasInternet(app)) {
                    EngineState.UNKNOWN
                } else {
                    // The newest one that was seen the last time is used
                    // when it is there. It was written down by the check
                    // in the background, so that github is not asked for
                    // the same thing again and again. When there is none,
                    // github is asked now.
                    val cachedLatest = latestSeen(app)
                    val latestFull = if (cachedLatest.isNotBlank()) {
                        cachedLatest
                    } else if (activeOperations.get() > 0) {
                        ""
                    } else {
                        val latest = fetchLatestNightly(app, automatic = true)
                        if (latest == null) {
                            ""
                        } else {
                            val v = latest.comparableVersion
                            runCatching {
                                prefs(app).edit().putString(KEY_LATEST_SEEN, v).apply()
                            }
                            v
                        }
                    }
                    if (latestFull.isBlank()) {
                        EngineState.UNKNOWN
                    } else {
                        val installed = installedFileVersion(app)
                        val installedFull = installed
                            ?.takeIf { VERSION_EXACT_RE.matches(it) }
                            ?: installed?.takeIf { it.length >= 10 && it.count { ch -> ch == '.' } >= 2 }
                        val installedForCompare = installedFull
                            ?: installed?.let { VERSION_FULL_RE.find(it)?.groupValues?.get(1) }
                            ?: ""
                        if (installedForCompare.isBlank()) {
                            EngineState.UNKNOWN
                        } else if (installedForCompare == latestFull) {
                            EngineState.LATEST
                        } else if (isNewerThan(latestFull, installedForCompare)) {
                            EngineState.NEWER
                        } else {
                            EngineState.LATEST
                        }
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "The state of the engine could not be found out", e)
                EngineState.UNKNOWN
            }
            try {
                onResult(state)
            } catch (e: Throwable) {
                Log.w(TAG, "The state of the engine could not be shown", e)
            }
        }.apply {
            isDaemon = true
            name = "ytdlp-state"
        }.start()
    }

    /**
     * The date of the engine that is on the phone, without the number of
     * the build.
     *
     * The home screen uses this one, because the line has to stay short:
     * the number of the build is only shown when there is something to
     * say about it.
     */
    fun installedEngineDateOnly(context: Context): String {
        return installedEngineVersion(context).let { full ->
            if (full.isBlank()) return ""
            val version = VERSION_FULL_RE.find(full)?.groupValues?.get(1) ?: full.trim()
            val p = version.split(".")
            if (p.size < 3) return version
            val month = MONTH_NAMES.getOrNull(p[1].toIntOrNull()?.minus(1) ?: 0) ?: p[1]
            "${p[2]}/$month/${p[0]}"
        }
    }

    /**
     * The number of the build of the engine that is on the phone, or an
     * empty text when it is not known.
     */
    fun installedEngineBuild(context: Context): String {
        val full = installedEngineVersion(context)
        if (full.isBlank()) return ""
        val version = VERSION_FULL_RE.find(full)?.groupValues?.get(1) ?: full.trim()
        return version.split(".").getOrNull(3).orEmpty()
    }

    /**
     * The full version of the engine that is on the phone, with the number
     * of the build.
     */
    private fun installedEngineVersion(context: Context): String {
        val app = context.applicationContext
        if (!ready) {
            runCatching { init(app) }
        }
        return installedFileVersion(app)
            ?: runCatching { YoutubeDL.getInstance().version(app) }.getOrNull()?.trim()
            ?: runCatching { YoutubeDL.getInstance().versionName(app) }.getOrNull()?.trim()
            ?: ""
    }

    fun installedEngineDate(context: Context): String {
        val app = context.applicationContext
        if (!ready) {
            runCatching { init(app) }
        }
        val full = installedFileVersion(app)
            ?: runCatching { YoutubeDL.getInstance().version(app) }.getOrNull()?.trim()
            ?: runCatching { YoutubeDL.getInstance().versionName(app) }.getOrNull()?.trim()
        if (full.isNullOrBlank()) return ""

        val version = VERSION_FULL_RE.find(full)?.groupValues?.get(1) ?: full.trim()

        // Only the date of the release is shown: the day, the short name of
        // the month and the year - "02/Dec/2026". The build number that a
        // nightly carries after the date is left out, because it is not
        // something that has to be read.
        val date = version.takeIf { it.length >= 10 && it.count { ch -> ch == '.' } >= 2 }
            ?.let { parts ->
                val p = parts.split(".")
                if (p.size >= 3) {
                    val month = MONTH_NAMES.getOrNull(p[1].toIntOrNull()?.minus(1) ?: 0) ?: p[1]
                    "${p[2]}/$month/${p[0]}"
                } else null
            }
        if (date == null) return version
        // The date alone cannot tell two builds of the same day apart. When
        // the settings file asks for it, the build number is written after
        // the date, so that it is clear which build of that day is really
        // on the phone.
        if (!RemoteConfig.ytdlpShowBuild(app)) return date
        val buildNumber = version.split(".").getOrNull(3)
        if (buildNumber.isNullOrBlank()) return date
        return "$date $buildNumber"
    }

    /**
     * The version of the engine that is really on the phone, with the build
     * number when it can be read.
     *
     * Every answer is used: the file on the phone, the tag of the library
     * and the version that this build of the app carries. The last one is
     * always there, so the answer is never empty.
     */
    private fun currentInstalledVersion(context: Context): String? {
        val app = context.applicationContext
        val fromFile = installedFileVersion(app)
        if (fromFile != null) return fromFile
        val fromTag = runCatching { YoutubeDL.getInstance().version(app) }.getOrNull()
        val tagVersion = fromTag?.let { VERSION_FULL_RE.find(it)?.groupValues?.get(1) }
        return tagVersion?.takeIf { it.isNotBlank() } ?: BUNDLED_VERSION
    }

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
    /** The settings of the app itself (not the ones of the library). */
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(APP_PREFS_NAME, Context.MODE_PRIVATE)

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

    /** Automatic large downloads are Wi-Fi/Ethernet only; manual updates remain available. */
    private fun isUnmetered(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            ?: return false
        val active = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(active) ?: return false
        if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) return false
        if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) return true
        if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) {
            val physical = manager.allNetworks.mapNotNull { manager.getNetworkCapabilities(it) }
            return physical.any { it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) } &&
                physical.none { it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) }
        }
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)

    private fun hasInternet(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                as android.net.ConnectivityManager
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)
}
