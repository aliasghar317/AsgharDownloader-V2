package com.asghar.downloader.utils

/** Parse selected-format metadata without confusing estimates with exact byte counts. */
internal object FacebookProgressMetadata {
    data class Info(val multi: Boolean, val exactTotal: Long, val estimatedTotal: Long,
                    val thumbnail: String, val title: String)

    fun parse(line: String): Info? {
        val marker = "ASGHAR_FB_INFO:"
        if (!line.contains(marker)) return null
        val fields = line.substringAfter(marker).split('|', limit = 13)
        if (fields.size != 13) return null
        fun size(index: Int): Long = fields[index].trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val single = size(0); val singleEstimate = size(1)
        val first = size(2); val firstEstimate = size(3)
        val second = size(4); val secondEstimate = size(5)
        val id = fields[6].trim()
        val multi = (id.isNotEmpty() && !id.equals("NA", true) && !id.equals("None", true)) || second > 0L || secondEstimate > 0L
        fun add(a: Long, b: Long): Long = if (a > 0 && b > 0 && a <= Long.MAX_VALUE - b) a + b else 0L
        val duration = fields[7].trim().toDoubleOrNull() ?: 0.0
        fun bitrateSize(index: Int): Long {
            val rate = fields[index].trim().toDoubleOrNull() ?: return 0L
            val bytes = duration * rate * 1000.0 / 8.0
            return if (duration > 0 && rate > 0 && bytes.isFinite() && bytes < Long.MAX_VALUE) bytes.toLong() else 0L
        }
        val exact = if (multi) add(first, second) else single
        val estimated = if (exact > 0) 0L else if (multi)
            add(first.takeIf { it > 0 } ?: firstEstimate.takeIf { it > 0 } ?: bitrateSize(9),
                second.takeIf { it > 0 } ?: secondEstimate.takeIf { it > 0 } ?: bitrateSize(10))
        else singleEstimate.takeIf { it > 0 } ?: bitrateSize(8)
        return Info(multi, exact, estimated, fields[11].trim(), fields[12].trim())
    }
}
