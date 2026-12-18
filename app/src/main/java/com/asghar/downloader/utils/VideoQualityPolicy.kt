package com.asghar.downloader.utils

/** Only selected video heights are accepted; MP3 has no video height. */
object VideoQualityPolicy {
    fun height(quality: String): Int? = when (quality.lowercase()) {
        "4k" -> 2160
        "1080p" -> 1080
        "720p" -> 720
        "480p" -> 480
        "360p" -> 360
        "240p" -> 240
        else -> null
    }
    fun fallbackHeights(quality: String): List<Int> {
        val maximum = height(quality) ?: return emptyList()
        return listOf(2160, 1080, 720, 480, 360, 240, 144).filter { it <= maximum }
    }
    fun acceptsFallback(quality: String, actualHeight: Int?): Boolean =
        actualHeight != null && actualHeight > 0 && height(quality)?.let { actualHeight <= it } == true
    fun matches(quality: String, reportedHeight: Int?): Boolean =
        height(quality)?.let { it == reportedHeight } ?: false
}
