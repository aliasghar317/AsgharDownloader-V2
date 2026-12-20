package com.asghar.downloader.utils

/** Parse selected-format metadata without confusing estimates with exact byte counts. */
internal object FacebookProgressMetadata {
    data class Info(val multi: Boolean, val exactTotal: Long, val estimatedTotal: Long,
                    val thumbnail: String, val title: String)

    /** Compact countdown fits beside percentage and speed in the existing status row. */
    fun formatEta(seconds: Int): String {
        if (seconds <= 0) return ""
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val remaining = seconds % 60
        return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, remaining)
        else "%d:%02d".format(minutes, remaining)
    }

    fun parse(line: String): Info? {
        val marker = "ASGHAR_FB_INFO:"
        if (!line.contains(marker)) return null
        val fields = line.substringAfter(marker).split('|', limit = 9)
        if (fields.size != 9) return null
        fun size(index: Int): Long = fields[index].trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val single = size(0); val singleEstimate = size(1)
        val first = size(2); val firstEstimate = size(3)
        val second = size(4); val secondEstimate = size(5)
        val id = fields[6].trim()
        val multi = (id.isNotEmpty() && !id.equals("NA", true) && !id.equals("None", true)) || second > 0L || secondEstimate > 0L
        fun add(a: Long, b: Long): Long = if (a > 0 && b > 0 && a <= Long.MAX_VALUE - b) a + b else 0L
        val exact = if (multi) add(first, second) else single
        val estimated = if (exact > 0) 0L else if (multi)
            add(first.takeIf { it > 0 } ?: firstEstimate, second.takeIf { it > 0 } ?: secondEstimate)
        else singleEstimate
        return Info(multi, exact, estimated, fields[7].trim(), fields[8].trim())
    }
}
