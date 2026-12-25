package com.asghar.downloader.utils

import android.content.ContentUris
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Gallery apps (and the phone's file manager) take the frame at time zero
 * for a video's thumbnail. Many Facebook videos fade in from black, so that
 * frame is black there even though the video plays fine and this app's own
 * list (which probes several timestamps) shows the right picture.
 *
 * The fixer works on the file itself:
 *  1. probe the frame at t=0 exactly like a gallery does;
 *  2. if it is dark, find the first bright frame;
 *  3. cut the dark opening off with a stream-copy trim; if the cut still
 *     leaves a dark frame at t=0 (the keyframe sits inside the dark part),
 *     re-encode with MediaCodec starting at the first bright frame.
 * Any failure keeps the original file untouched.
 */
object GalleryThumbnailFixer {
    private const val TAG = "GalleryFixer"
    private const val BRIGHT_LUMINANCE = 35
    private const val MAX_TRANSCODE_DURATION_US = 20L * 60L * 1_000_000L
    private const val REPAIR_INTERVAL_MS = 12L * 60L * 60L * 1000L
    private const val PREFS = "asghar_gallery_fixer"
    private const val KEY_LAST_REPAIR = "last_repair"
    private const val KEY_FAILED = "failed_uris"
    private const val KEY_REPUBLISHED = "republished_files"
    private const val MAX_CODEC_TRANSCODE_US = 90L * 60L * 1_000_000L
    // Mirrors DownloadStorage's published folders.
    private const val ROOT = "AsgharDownloader"
    private const val VIDEO_DIR = "Video"
    private val repairRunning = AtomicBoolean(false)
    private val audioExtensions = setOf("mp3", "m4a", "aac", "opus", "ogg", "flac", "wav")
    private val videoExtensions = setOf("mp4", "mkv", "webm", "mov", "3gp", "avi", "mpg", "mpeg", "ts", "m4v")
    private val goodVideoMimes = setOf("video/avc", "video/hevc")

    private class Probe(val firstLuminance: Double, val firstBrightUs: Long?, val durationUs: Long)

    /**
     * Returns the file that should be published. This is the input itself
     * when its first frame is already bright (the normal case); otherwise
     * a trimmed/re-encoded MP4 next to it whose first frame is bright.
     */
    fun ensureBrightFirstFrame(context: Context, input: File): File {
        if (!input.isFile || input.length() <= 0L) return input
        val ext = input.extension.lowercase()
        if (ext in audioExtensions) return input
        val app = context.applicationContext
        var working = input
        if (ext == "mkv" || ext == "webm") {
            // Same remux the download service does (kept here so the library
            // repair below can reuse it for old MKV files).
            YoutubeDLManager.remuxToMp4(app, working)?.let { remuxed ->
                if (remuxed.absolutePath != working.absolutePath) working = remuxed
            }
        }
        val probe = probe(app, Uri.fromFile(working))
        if (probe.firstLuminance >= BRIGHT_LUMINANCE) return working
        val brightUs = probe.firstBrightUs ?: return working
        Log.i(TAG, "Dark first frame in ${working.name} (lum=${probe.firstLuminance}); first bright frame at ${brightUs}us")

        val seekSeconds = ((brightUs - 150_000L).coerceAtLeast(0L)) / 1_000_000.0
        val trimmed = YoutubeDLManager.trimCopyToMp4(app, working, seekSeconds)
        if (trimmed != null) {
            if (firstFrameLuminance(app, Uri.fromFile(trimmed)) >= BRIGHT_LUMINANCE) {
                Log.i(TAG, "Trimmed the dark opening from ${working.name}")
                return trimmed
            }
            runCatching { trimmed.delete() }
        }

        if (probe.durationUs in 1L..MAX_TRANSCODE_DURATION_US) {
            val parent = working.parentFile ?: app.cacheDir
            val output = File(parent, working.nameWithoutExtension + ".gfix.mp4")
            if (transcodeDroppingDarkIntro(app, Uri.fromFile(working), brightUs, output) &&
                firstFrameLuminance(app, Uri.fromFile(output)) >= BRIGHT_LUMINANCE
            ) {
                Log.i(TAG, "Re-encoded ${working.name} from the first bright frame")
                return output
            }
            runCatching { if (output.exists()) output.delete() }
        }
        return working
    }

    private fun probe(context: Context, uri: Uri): Probe {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L) * 1_000L
            val first = luminanceAt(retriever, 0L)
            if (first >= BRIGHT_LUMINANCE) return Probe(first, 0L, durationUs)
            val times = longArrayOf(
                400_000L, 800_000L, 1_200_000L, 1_800_000L, 2_500_000L, 3_500_000L,
                5_000_000L, 7_000_000L, 10_000_000L, 12_000_000L, 14_000_000L
            )
            for (t in times) {
                if (durationUs > 0L && t >= durationUs) break
                if (luminanceAt(retriever, t) >= BRIGHT_LUMINANCE) return Probe(first, t, durationUs)
            }
            return Probe(first, null, durationUs)
        } catch (e: Throwable) {
            Log.w(TAG, "Probe failed for $uri: ${e.message}")
            return Probe(-1.0, null, 0L)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun luminanceAt(retriever: MediaMetadataRetriever, timeUs: Long): Double {
        val bitmap = try {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (e: Throwable) {
            null
        } ?: return -1.0
        val value = averageLuminance(bitmap)
        runCatching { bitmap.recycle() }
        return value.toDouble()
    }

    private fun firstFrameLuminance(context: Context, uri: Uri): Double {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            luminanceAt(retriever, 0L)
        } catch (e: Throwable) {
            -1.0
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun averageLuminance(bitmap: Bitmap): Int {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return 0
        val stepX = maxOf(1, width / 24)
        val stepY = maxOf(1, height / 24)
        var sum = 0L
        var count = 0L
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val color = bitmap.getPixel(x, y)
                val r = (color shr 16) and 0xff
                val g = (color shr 8) and 0xff
                val b = color and 0xff
                sum += (299L * r + 587L * g + 114L * b) / 1000L
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count == 0L) 0 else (sum / count).toInt()
    }

    /**
     * Re-encodes the video to H.264 MP4 with MediaCodec, dropping every
     * frame before [dropUntilUs] (the first bright frame), and copies the
     * audio from the same point. Returns false on any failure.
     */
    private fun transcodeDroppingDarkIntro(context: Context, uri: Uri, dropUntilUs: Long, output: File, wallClockMs: Long = 10L * 60L * 1000L): Boolean {
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var extractor: MediaExtractor? = null
        var audioExtractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var inputSurface: Surface? = null
        var success = false
        try {
            val videoExtractor = MediaExtractor()
            videoExtractor.setDataSource(context, uri, null)
            extractor = videoExtractor
            var videoTrack = -1
            var audioTrack = -1
            var videoFormat: MediaFormat? = null
            var audioFormat: MediaFormat? = null
            for (i in 0 until videoExtractor.trackCount) {
                val format = videoExtractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoTrack < 0) {
                    videoTrack = i
                    videoFormat = format
                } else if (mime.startsWith("audio/") && audioTrack < 0) {
                    audioTrack = i
                    audioFormat = format
                }
            }
            val sourceFormat = videoFormat ?: return false
            if (videoTrack < 0) return false
            fun evenAtLeast16(value: Int): Int = (if (value % 2 == 0) value else value - 1).coerceAtLeast(16)
            val width = evenAtLeast16(runCatching { sourceFormat.getInteger(MediaFormat.KEY_WIDTH) }.getOrDefault(0))
            val height = evenAtLeast16(runCatching { sourceFormat.getInteger(MediaFormat.KEY_HEIGHT) }.getOrDefault(0))
            if (width < 16 || height < 16) return false
            val frameRate = runCatching { sourceFormat.getInteger(MediaFormat.KEY_FRAME_RATE) }
                .getOrDefault(30).coerceIn(1, 60)
            val sourceBitRate = runCatching { sourceFormat.getInteger(MediaFormat.KEY_BIT_RATE) }.getOrDefault(0)
            val bitRate = if (sourceBitRate > 0) {
                sourceBitRate.coerceIn(400_000, 16_000_000)
            } else {
                (width.toLong() * height.toLong() * frameRate.toLong() / 5L).toInt().coerceIn(400_000, 12_000_000)
            }
            val encoderFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            }
            val createdEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder = createdEncoder
            createdEncoder.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = createdEncoder.createInputSurface()
            inputSurface = surface
            val decoderMime = sourceFormat.getString(MediaFormat.KEY_MIME) ?: return false
            val createdDecoder = MediaCodec.createDecoderByType(decoderMime)
            decoder = createdDecoder
            createdDecoder.configure(sourceFormat, surface, null, 0)
            if (output.exists()) output.delete()
            val createdMuxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = createdMuxer
            runCatching {
                if (sourceFormat.containsKey("rotation")) {
                    val rotation = sourceFormat.getInteger("rotation")
                    if (rotation != 0) createdMuxer.setOrientationHint(rotation)
                }
            }
            videoExtractor.selectTrack(videoTrack)
            val createdAudioExtractor: MediaExtractor? = if (audioTrack >= 0) {
                MediaExtractor().apply {
                    setDataSource(context, uri, null)
                    selectTrack(audioTrack)
                }
            } else null
            audioExtractor = createdAudioExtractor

            createdDecoder.start()
            createdEncoder.start()

            var videoMuxTrack = -1
            var audioMuxTrack = -1
            var muxerStarted = false
            var decoderEos = false
            var encoderEos = false
            var signalledEos = false
            var lastVideoPts = 0L
            var lastAudioPts = 0L
            var haveVideoPts = false
            var haveAudioPts = false
            val decoderInfo = MediaCodec.BufferInfo()
            val encoderInfo = MediaCodec.BufferInfo()
            val audioBuffer = ByteBuffer.allocate(1024 * 1024)
            val deadlineMs = System.currentTimeMillis() + wallClockMs
            while (!encoderEos) {
                if (System.currentTimeMillis() > deadlineMs) {
                    Log.w(TAG, "Transcode timed out for ${output.name}")
                    break
                }
                if (!decoderEos) {
                    val inputIndex = createdDecoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = createdDecoder.getInputBuffer(inputIndex)
                        val sampleSize = if (inputBuffer == null) -1 else videoExtractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            createdDecoder.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            decoderEos = true
                        } else {
                            createdDecoder.queueInputBuffer(inputIndex, 0, sampleSize, videoExtractor.sampleTime, 0)
                            videoExtractor.advance()
                        }
                    }
                }
                val outputIndex = createdDecoder.dequeueOutputBuffer(decoderInfo, 0)
                if (outputIndex >= 0) {
                    val render = decoderInfo.presentationTimeUs >= dropUntilUs
                    createdDecoder.releaseOutputBuffer(outputIndex, render)
                    if ((decoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) decoderEos = true
                }
                if (decoderEos && !signalledEos) {
                    runCatching { createdEncoder.signalEndOfInputStream() }
                    signalledEos = true
                }
                val encoderIndex = createdEncoder.dequeueOutputBuffer(encoderInfo, 10_000)
                if (encoderIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxerStarted) {
                        videoMuxTrack = createdMuxer.addTrack(createdEncoder.outputFormat)
                        if (audioFormat != null && createdAudioExtractor != null) {
                            audioMuxTrack = runCatching { createdMuxer.addTrack(audioFormat) }.getOrDefault(-1)
                        }
                        createdMuxer.start()
                        muxerStarted = true
                    }
                } else if (encoderIndex >= 0) {
                    val eos = (encoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    if (muxerStarted && videoMuxTrack >= 0 && encoderInfo.size > 0) {
                        var pts = encoderInfo.presentationTimeUs - dropUntilUs
                        if (pts < 0L) pts = 0L
                        if (haveVideoPts && pts < lastVideoPts) pts = lastVideoPts
                        encoderInfo.presentationTimeUs = pts
                        lastVideoPts = pts
                        haveVideoPts = true
                        val outBuffer = createdEncoder.getOutputBuffer(encoderIndex)
                        if (outBuffer != null) {
                            outBuffer.position(encoderInfo.offset)
                            outBuffer.limit(encoderInfo.offset + encoderInfo.size)
                            createdMuxer.writeSampleData(videoMuxTrack, outBuffer, encoderInfo)
                        }
                    }
                    createdEncoder.releaseOutputBuffer(encoderIndex, false)
                    if (eos) encoderEos = true
                }
                if (muxerStarted && audioMuxTrack >= 0 && createdAudioExtractor != null) {
                    var copied = 0
                    while (copied < 24) {
                        val size = createdAudioExtractor.readSampleData(audioBuffer, 0)
                        if (size < 0) break
                        val rawPts = createdAudioExtractor.sampleTime
                        createdAudioExtractor.advance()
                        copied++
                        if (rawPts < dropUntilUs) continue
                        var pts = rawPts - dropUntilUs
                        if (pts < 0L) pts = 0L
                        if (haveAudioPts && pts < lastAudioPts) pts = lastAudioPts
                        lastAudioPts = pts
                        haveAudioPts = true
                        audioBuffer.position(0)
                        audioBuffer.limit(size)
                        val aInfo = MediaCodec.BufferInfo()
                        aInfo.offset = 0
                        aInfo.size = size
                        aInfo.presentationTimeUs = pts
                        aInfo.flags = 0
                        createdMuxer.writeSampleData(audioMuxTrack, audioBuffer, aInfo)
                    }
                }
            }
            success = muxerStarted && encoderEos && output.isFile && output.length() > 4096L
        } catch (e: Throwable) {
            Log.w(TAG, "Transcode failed: ${e.message}")
            success = false
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { inputSurface?.release() }
            runCatching { extractor?.release() }
            runCatching { audioExtractor?.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            if (!success) runCatching { if (output.exists()) output.delete() }
        }
        return success
    }

    /** MIME type of the first video track, or null when it cannot be read. */
    private fun videoMime(context: Context, uri: Uri): String? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            var mime: String? = null
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (candidate.startsWith("video/")) {
                    mime = candidate
                    break
                }
            }
            mime
        } catch (e: Throwable) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun copyUriToFile(context: Context, uri: Uri, target: File): Boolean {
        return try {
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { out -> input.copyTo(out) }
            } ?: 0L
            copied > 0L && target.isFile && target.length() > 0L
        } catch (e: Throwable) {
            Log.w(TAG, "Copy failed for $uri: ${e.message}")
            false
        }
    }

    /**
     * Re-encodes a video whose codec gallery thumbnailers often cannot read
     * (VP9/AV1/...) to H.264 MP4, dropping the dark opening when there is one.
     */
    private fun transcodeToAvc(context: Context, input: File, probe: Probe): File? {
        if (probe.durationUs > MAX_CODEC_TRANSCODE_US) return null
        val dropUntil = if (probe.firstLuminance >= BRIGHT_LUMINANCE) 0L else (probe.firstBrightUs ?: 0L)
        val parent = input.parentFile ?: context.cacheDir
        val output = File(parent, input.nameWithoutExtension + ".gfix.mp4")
        val wallClockMs = (probe.durationUs / 1_000_000L * 1_500L)
            .coerceIn(10L * 60L * 1000L, 60L * 60L * 1000L)
        return if (transcodeDroppingDarkIntro(context, Uri.fromFile(input), dropUntil, output, wallClockMs)) output else null
    }

    /**
     * Background pass over the already-downloaded videos: dark first frames
     * are cut, codecs gallery thumbnailers cannot read are re-encoded to
     * H.264, and the rest are re-published once so the gallery drops its
     * cached black thumbnail and builds a new one. Throttled unless forced.
     */
    fun repairExistingVideos(context: Context, force: Boolean = false, onDone: ((String) -> Unit)? = null) {
        val app = context.applicationContext
        if (!repairRunning.compareAndSet(false, true)) {
            onDone?.invoke("Thumbnail repair is already running")
            return
        }
        Thread {
            var summary = "Thumbnail repair finished"
            var ranPass = false
            try {
                val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                if (!force && now - prefs.getLong(KEY_LAST_REPAIR, 0L) < REPAIR_INTERVAL_MS) {
                    summary = "Thumbnail repair already done recently"
                    return@Thread
                }
                if (!waitForEngineIdle(5L * 60L * 1000L)) {
                    summary = "Thumbnail repair postponed: a download is running"
                    return@Thread
                }
                summary = repairLibrary(app, prefs, force)
                ranPass = true
            } catch (e: Throwable) {
                Log.w(TAG, "Library thumbnail repair failed", e)
                summary = "Thumbnail repair failed: ${e.message ?: "unknown error"}"
            } finally {
                if (ranPass) {
                    runCatching {
                        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                            .edit().putLong(KEY_LAST_REPAIR, System.currentTimeMillis()).apply()
                    }
                }
                repairRunning.set(false)
                if (onDone != null) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post { onDone(summary) }
                }
            }
        }.apply { isDaemon = true; name = "gallery-repair" }.start()
    }

    private fun waitForEngineIdle(maxMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + maxMs
        while (YoutubeDLManager.isEngineBusy()) {
            if (System.currentTimeMillis() >= deadline) return false
            Thread.sleep(2_000L)
        }
        return true
    }

    private fun repairLibrary(app: Context, prefs: SharedPreferences, force: Boolean): String {
        publishPending(app)
        val failed = (prefs.getStringSet(KEY_FAILED, emptySet()) ?: emptySet()).toMutableSet()
        val republished = (prefs.getStringSet(KEY_REPUBLISHED, emptySet()) ?: emptySet()).toMutableSet()
        if (force) failed.clear()
        val resolver = app.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val relativePath = "${android.os.Environment.DIRECTORY_DOWNLOADS}/$ROOT/$VIDEO_DIR"
        val rows = mutableListOf<Triple<Uri, String, Long>>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE
            )
            resolver.query(
                collection, projection,
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("$relativePath/%"), null
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameColumn) ?: continue
                    if (File(name).extension.lowercase() !in videoExtensions) continue
                    val size = if (cursor.isNull(sizeColumn)) 0L else cursor.getLong(sizeColumn)
                    rows.add(Triple(ContentUris.withAppendedId(collection, cursor.getLong(idColumn)), name, size))
                }
            }
        } else {
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.SIZE
            )
            resolver.query(
                collection, projection,
                "${MediaStore.MediaColumns.DATA} LIKE ?", arrayOf("%/$relativePath/%"), null
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameColumn) ?: continue
                    if (File(name).extension.lowercase() !in videoExtensions) continue
                    val size = if (cursor.isNull(sizeColumn)) 0L else cursor.getLong(sizeColumn)
                    rows.add(Triple(ContentUris.withAppendedId(collection, cursor.getLong(idColumn)), name, size))
                }
            }
        }
        var fixedCount = 0
        var refreshedCount = 0
        var okCount = 0
        var failedCount = 0
        Log.i(TAG, "Checking ${rows.size} published videos for gallery thumbnails")
        val dir = File(app.cacheDir, "galleryfix").apply { mkdirs() }
        dir.listFiles()?.forEach { existing -> if (existing.isFile) existing.delete() }
        for ((uri, name, size) in rows) {
            try {
                val mime = videoMime(app, uri)
                val needsCodec = mime != null && mime !in goodVideoMimes
                val dark = firstFrameLuminance(app, uri) < BRIGHT_LUMINANCE
                if (!needsCodec && !dark) {
                    val marker = "$name|$size"
                    if (republished.contains(marker)) {
                        okCount++
                        continue
                    }
                    // Codec and first frame are fine, so a black gallery tile
                    // can only be the gallery's cached thumbnail: publish the
                    // same bytes again under a fresh MediaStore entry.
                    if (failed.contains(uri.toString()) && !force) { failedCount++; continue }
                    val temp = File(dir, name)
                    if (!copyUriToFile(app, uri, temp)) {
                        temp.delete(); failed.add(uri.toString()); failedCount++; continue
                    }
                    val tempSize = temp.length()
                    val newUri = runCatching { DownloadStorage.publishDownloadedFile(app, temp) }.getOrNull()
                    if (newUri != null) {
                        runCatching { resolver.delete(uri, null, null) }
                        val newName = DownloadStorage.displayName(app, newUri.toString()).ifBlank { publishName(temp) }
                        republished.add("$newName|$tempSize")
                        refreshedCount++
                    } else {
                        temp.delete(); failed.add(uri.toString()); failedCount++
                    }
                    continue
                }
                if (failed.contains(uri.toString()) && !force) { failedCount++; continue }
                if (!waitForEngineIdle(2L * 60L * 1000L)) break
                Log.i(TAG, "Repairing $name: codec=$mime dark=$dark")
                val temp = File(dir, name)
                if (!copyUriToFile(app, uri, temp)) {
                    temp.delete(); failed.add(uri.toString()); failedCount++; continue
                }
                val fixed: File? = if (needsCodec) {
                    transcodeToAvc(app, temp, probe(app, Uri.fromFile(temp)))
                } else {
                    ensureBrightFirstFrame(app, temp).takeIf { it.absolutePath != temp.absolutePath }
                }
                if (fixed == null) {
                    failed.add(uri.toString()); failedCount++; temp.delete(); continue
                }
                val clean = File(dir, File(name).nameWithoutExtension + ".mp4")
                val publishFile = if (fixed.absolutePath != clean.absolutePath) {
                    if (clean.exists()) clean.delete()
                    if (fixed.renameTo(clean) && clean.exists()) clean else fixed
                } else fixed
                val publishSize = publishFile.length()
                val newUri = runCatching { DownloadStorage.publishDownloadedFile(app, publishFile) }.getOrNull()
                if (newUri != null) {
                    runCatching { resolver.delete(uri, null, null) }
                    val newName = DownloadStorage.displayName(app, newUri.toString()).ifBlank { publishFile.name }
                    republished.add("$newName|$publishSize")
                    failed.remove(uri.toString())
                    fixedCount++
                    Log.i(TAG, "Repaired $name for the gallery")
                } else {
                    val pendingDir = File(app.cacheDir, "galleryfix-pending").apply { mkdirs() }
                    val pending = File(pendingDir, publishFile.name)
                    if (publishFile.absolutePath != pending.absolutePath) {
                        publishFile.copyTo(pending, overwrite = true)
                        publishFile.delete()
                    }
                    failed.add(uri.toString()); failedCount++
                }
                if (temp.exists() && temp.absolutePath != publishFile.absolutePath) temp.delete()
            } catch (e: Throwable) {
                Log.w(TAG, "Repair of $name failed: ${e.message}")
                failed.add(uri.toString()); failedCount++
            }
        }
        prefs.edit().putStringSet(KEY_FAILED, failed).putStringSet(KEY_REPUBLISHED, republished).apply()
        val summary = "Checked ${rows.size} videos: $fixedCount fixed, $refreshedCount thumbnails refreshed, $okCount already OK, $failedCount failed"
        Log.i(TAG, summary)
        return summary
    }

    private fun publishName(file: File): String = file.name

    private fun publishPending(app: Context) {
        val pendingDir = File(app.cacheDir, "galleryfix-pending")
        val files = pendingDir.listFiles() ?: return
        for (file in files) {
            if (!file.isFile || file.length() <= 0L) continue
            val published = runCatching { DownloadStorage.publishDownloadedFile(app, file) }.getOrNull()
            if (published != null) Log.i(TAG, "Published pending repaired video ${file.name}")
        }
    }
}
