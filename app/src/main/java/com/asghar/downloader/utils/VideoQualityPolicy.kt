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
    fun matches(quality: String, reportedHeight: Int?): Boolean =
        height(quality)?.let { it == reportedHeight } ?: false
}
