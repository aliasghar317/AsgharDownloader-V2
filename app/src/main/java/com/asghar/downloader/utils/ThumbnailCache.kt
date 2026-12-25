package com.asghar.downloader.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Persistent, small thumbnail cache. It survives activity/app restarts so thumbnails are not re-downloaded. */
object ThumbnailCache {
    private const val DIR = "thumbnail_cache"
    private const val MAX_FILES = 300
    private const val MAX_BYTES = 50L * 1024L * 1024L
    private const val MAX_YOUTUBE_THUMBNAIL_BYTES = 256 * 1024
    private const val YOUTUBE_RETRY_MS = 5 * 60_000L
    private val youtubeRemoteTasks = ConcurrentHashMap<String, FutureTask<Bitmap?>>()
    private val youtubeRemoteRetryAt = ConcurrentHashMap<String, Long>()

    fun isYoutubeThumbnail(url: String): Boolean {
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull().orEmpty()
        return host == "ytimg.com" || host.endsWith(".ytimg.com") || host == "youtube.com" || host.endsWith(".youtube.com")
    }

    private fun file(context: Context, key: String): File {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.jpg")
    }

    fun get(context: Context, key: String): Bitmap? {
        if (key.isBlank()) return null
        val f = file(context, key)
        if (!f.isFile || f.length() == 0L) return null
        runCatching { f.setLastModified(System.currentTimeMillis()) }
        val raw = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull() ?: return null
        val bmp = cropBlackBorders(raw)
        // Self-heal: an old mostly-black frame may already be cached for this
        // video (many Facebook videos fade in from black). Drop it so the
        // caller grabs a real frame instead of showing black forever.
        if (isMostlyBlack(bmp)) {
            runCatching { f.delete() }
            return null
        }
        return bmp
    }

    fun put(context: Context, key: String, bitmap: Bitmap) {
        if (key.isBlank()) return
        // Never store a black frame: it would be shown for this video forever.
        if (isMostlyBlack(bitmap)) return
        val f = file(context, key)
        runCatching {
            FileOutputStream(f).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            f.setLastModified(System.currentTimeMillis())
            trim(context)
        }
    }

    fun loadRemote(context: Context, url: String): Bitmap? {
        if (!isYoutubeThumbnail(url)) return fetchRemote(url, false)
        val now = SystemClock.elapsedRealtime()
        if ((youtubeRemoteRetryAt[url] ?: 0L) > now) return null
        val task = FutureTask<Bitmap?> { fetchRemote(url, true) }
        val existing = youtubeRemoteTasks.putIfAbsent(url, task)
        if (existing != null) return runCatching { existing.get(16, TimeUnit.SECONDS) }.getOrNull()
        return try {
            task.run()
            val bitmap = task.get()
            if (bitmap == null) {
                val current = SystemClock.elapsedRealtime()
                youtubeRemoteRetryAt.entries.removeAll { it.value <= current }
                if (youtubeRemoteRetryAt.size >= 256) youtubeRemoteRetryAt.clear()
                youtubeRemoteRetryAt[url] = current + YOUTUBE_RETRY_MS
            } else youtubeRemoteRetryAt.remove(url)
            bitmap
        } catch (_: Exception) {
            null
        } finally {
            youtubeRemoteTasks.remove(url, task)
        }
    }

    private fun fetchRemote(url: String, youtube: Boolean): Bitmap? = runCatching {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6_000
            readTimeout = 8_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/140 Mobile Safari/537.36")
        }
        try {
            if (youtube && c.contentLengthLong > MAX_YOUTUBE_THUMBNAIL_BYTES) return@runCatching null
            c.inputStream.use { input ->
                val bytes = if (youtube) {
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_YOUTUBE_THUMBNAIL_BYTES) return@runCatching null
                        out.write(buffer, 0, read)
                    }
                    out.toByteArray()
                } else input.readBytes()
                decodeSampled(bytes)
            }
        } finally { c.disconnect() }
    }.getOrNull()

    /**
     * Bind a remote image URL to an ImageView. Hits the on-disk cache first,
     * falls back to a background fetch. Cancels itself if the view's tag has
     * changed by the time the bitmap returns (i.e. the row was recycled).
     */
    fun loadInto(context: Context, url: String, view: ImageView) {
        if (url.isBlank()) { view.setImageDrawable(null); return }
        val tag = url
        view.tag = tag
        get(context, url)?.let { bmp -> view.setImageBitmap(bmp); return }
        view.setImageDrawable(null)
        IO.execute {
            val bmp = loadRemote(context, url) ?: return@execute
            put(context, url, bmp)
            MAIN.post {
                if (view.tag == tag) view.setImageBitmap(bmp)
            }
        }
    }

    fun loadLocal(context: Context, path: String): Bitmap? = runCatching {
        if (path.isBlank()) return@runCatching null
        val r = MediaMetadataRetriever()
        // Always use the (context, Uri) overload: it works for both content://
        // URIs (MediaStore) and file:// paths on every supported Android version.
        // The (String) overload has historically failed with content URIs and
        // with some file:// paths on Android 11+.
        val uri = if (path.startsWith("content://") || path.startsWith("file://")) {
            Uri.parse(path)
        } else {
            Uri.fromFile(File(path))
        }
        r.setDataSource(context, uri)
        // Probe the opening and several points through the video. Facebook
        // videos very often fade in from black (or stay black while audio
        // starts), so the first seconds alone are not enough the way they
        // are for most YouTube downloads. Take the first frame that really
        // shows something; if every probed frame is dark, keep the brightest.
        val durationUs = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L) * 1_000L
        val times = mutableListOf(1_000_000L)
        if (durationUs > 2_000_000L) {
            for (fraction in doubleArrayOf(0.08, 0.2, 0.35, 0.5)) {
                val t = (durationUs * fraction).toLong()
                if (t > 1_500_000L && times.none { kotlin.math.abs(it - t) < 1_000_000L }) times.add(t)
            }
        }
        var best: Bitmap? = null
        var bestLuminance = -1
        for (time in times) {
            val b = r.getFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
            val luminance = averageLuminance(b)
            if (luminance > bestLuminance) {
                bestLuminance = luminance
                best = b
            }
            if (luminance >= 35) break
        }
        r.release()
        best?.let { cropBlackBorders(scale(it)) }
    }.getOrNull()

    private fun decodeSampled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        return cropBlackBorders(raw)
    }

    /**
     * Strips solid black letterbox (top/bottom) and pillarbox (left/right) bars
     * that frequently exist in YouTube's 4:3 hqdefault thumbnails or windowboxed videos.
     * Trimming the bars allows ImageView centerCrop to fill the entire luxury frame
     * with the real video artwork instead of displaying an ugly shrunken box.
     */
    fun cropBlackBorders(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 40 || h < 40) return src

        fun isDark(color: Int): Boolean {
            val r = (color shr 16) and 0xff
            val g = (color shr 8) and 0xff
            val b = color and 0xff
            return r < 35 && g < 35 && b < 35
        }

        val stepX = (w / 40).coerceAtLeast(1)
        val stepY = (h / 40).coerceAtLeast(1)
        val maxCropY = h / 4 // never crop more than 25% from top or bottom
        val maxCropX = w / 4 // never crop more than 25% from left or right

        var top = 0
        while (top < maxCropY) {
            var darkCount = 0
            var total = 0
            for (x in 0 until w step stepX) {
                total++
                if (isDark(src.getPixel(x, top))) darkCount++
            }
            if (darkCount < total * 0.90) break
            top++
        }

        var bottom = h - 1
        while (bottom > h - 1 - maxCropY) {
            var darkCount = 0
            var total = 0
            for (x in 0 until w step stepX) {
                total++
                if (isDark(src.getPixel(x, bottom))) darkCount++
            }
            if (darkCount < total * 0.90) break
            bottom--
        }

        var left = 0
        while (left < maxCropX) {
            var darkCount = 0
            var total = 0
            for (y in top..bottom step stepY) {
                total++
                if (isDark(src.getPixel(left, y))) darkCount++
            }
            if (darkCount < total * 0.90) break
            left++
        }

        var right = w - 1
        while (right > w - 1 - maxCropX) {
            var darkCount = 0
            var total = 0
            for (y in top..bottom step stepY) {
                total++
                if (isDark(src.getPixel(right, y))) darkCount++
            }
            if (darkCount < total * 0.90) break
            right--
        }

        if (top >= 4 || (h - 1 - bottom) >= 4 || left >= 4 || (w - 1 - right) >= 4) {
            val cropW = (right - left + 1).coerceAtLeast(1)
            val cropH = (bottom - top + 1).coerceAtLeast(1)
            if (cropW < w || cropH < h) {
                return runCatching {
                    Bitmap.createBitmap(src, left, top, cropW, cropH)
                }.getOrDefault(src)
            }
        }
        return src
    }

    private fun scale(bitmap: Bitmap): Bitmap {
        val maxW = 480
        if (bitmap.width <= maxW) return bitmap
        val h = (bitmap.height.toFloat() * maxW / bitmap.width).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, maxW, h, true)
    }

    private fun sampleSize(w: Int, h: Int): Int {
        var s = 1
        while (w / s > 480 || h / s > 480) s *= 2
        return s
    }

    /**
     * Average brightness (0-255) of the WHOLE frame. The old version only
     * sampled the top-left 32x32 corner, which misjudged dark corners and
     * missed real content elsewhere in the picture.
     */
    private fun averageLuminance(bitmap: Bitmap): Int {
        if (bitmap.width <= 0 || bitmap.height <= 0) return 0
        val small = if (bitmap.width <= 48 && bitmap.height <= 48) bitmap else runCatching {
            val h = (bitmap.height.toFloat() * 48f / bitmap.width).toInt().coerceIn(1, 48)
            Bitmap.createScaledBitmap(bitmap, 48, h, true)
        }.getOrDefault(bitmap)
        var sum = 0L
        var count = 0L
        for (x in 0 until small.width) {
            for (y in 0 until small.height) {
                val px = small.getPixel(x, y)
                sum += ((px shr 16) and 255) + ((px shr 8) and 255) + (px and 255)
                count++
            }
        }
        return if (count == 0L) 0 else (sum / count / 3L).toInt().coerceIn(0, 255)
    }

    private fun isMostlyBlack(bitmap: Bitmap): Boolean = averageLuminance(bitmap) < 35

    private fun trim(context: Context) {
        val files = File(context.filesDir, DIR).listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        var count = files.size
        for (f in files) {
            if (count <= MAX_FILES && total <= MAX_BYTES) break
            val size = f.length()
            if (f.delete()) { total -= size; count-- }
        }
    }

    private val IO = Executors.newFixedThreadPool(3)
    private val MAIN = Handler(Looper.getMainLooper())
}
