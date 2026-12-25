package com.asghar.downloader.utils

import java.io.File

/** Real bytes per selected stream. Unknown totals stay unknown rather than guessing. */
internal class DownloadStreamTracker(seedDownloaded: Long, existingFiles: List<File>) {
    private val streams = LinkedHashMap<String, LongArray>()
    private var currentKey = "stream"
    private var bestDownloaded = seedDownloaded.coerceAtLeast(0L)
    private val initialSizes = existingFiles.filter { it.isFile }.groupBy { normalizeKey(it.name) }
        .mapValues { (_, files) -> files.maxOf { it.length() } }

    private fun normalizeKey(name: String): String {
        var k = File(name.trim()).name
        while (k.endsWith(".part", true) || k.endsWith(".ytdl", true) || k.endsWith(".temp", true))
            k = k.substringBeforeLast(".")
        return k.ifBlank { "stream" }
    }
    // downloaded, exact total, estimated total (last is used only for Facebook).
    private fun slot(name: String) = streams.getOrPut(normalizeKey(name)) { LongArray(3) }
    fun startStream(name: String) { currentKey = normalizeKey(name); slot(currentKey) }
    fun markComplete(name: String, size: Long) {
        if (size <= 0) return
        currentKey = normalizeKey(name)
        val s = slot(currentKey)
        s[0] = maxOf(s[0], size); s[1] = maxOf(s[1], size)
    }
    fun update(name: String?, downloaded: Long, total: Long, estimate: Long = 0L) {
        currentKey = name?.let { normalizeKey(it) }?.takeIf { it.isNotBlank() } ?: currentKey
        val s = slot(currentKey)
        if (downloaded > s[0]) s[0] = downloaded
        if (total > 0) s[1] = total
        if (estimate > 0) s[2] = estimate
    }
    fun setStreamTotal(total: Long) { if (total > 0) slot(currentKey)[1] = total }
    fun hasNewBytes(name: String?, downloaded: Long): Boolean {
        if (downloaded <= 0) return false
        val initial = name?.let { initialSizes[normalizeKey(it)] } ?: 0L
        return downloaded > initial
    }
    var exactTotal: Long = 0L
    var estimatedTotal: Long = 0L
    var isMultiStream: Boolean = false
    val hasData get() = streams.values.any { it[0] > 0 || it[1] > 0 }
    val downloaded: Long get() {
        bestDownloaded = maxOf(bestDownloaded, streams.values.sumOf { it[0] })
        return bestDownloaded
    }
    /** Approximate aggregate only when every selected stream has a known/estimated size. */
    val estimate: Long get() {
        val fromStreams = if (streams.isNotEmpty() && (!isMultiStream || streams.size >= 2) &&
            streams.values.all { it[1] > 0 || it[2] > 0 }) {
            streams.values.sumOf { if (it[1] > 0) it[1] else it[2] }
        } else 0L
        val candidate = if (estimatedTotal > 0) estimatedTotal else fromStreams
        return if (candidate > 0 && candidate >= downloaded) candidate else 0L
    }
    val total: Long get() {
        val known = when {
            exactTotal > 0 -> exactTotal
            streams.isEmpty() || (isMultiStream && streams.size < 2) -> 0L
            streams.values.any { it[1] <= 0 } -> 0L
            else -> streams.values.sumOf { it[1] }
        }
        return if (known > 0 && known >= downloaded) known else 0L
    }
}
