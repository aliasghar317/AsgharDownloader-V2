package com.asghar.downloader.utils

import java.net.URI
import java.util.Locale

/** Offline, conservative link-shape check; it cannot prove the remote content is a video. */
object ClipboardVideoLinkParser {
    private val webLink = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private fun domain(host: String, name: String) = host == name || host.endsWith(".$name")

    fun extract(text: CharSequence?): String? {
        if (text.isNullOrBlank()) return null
        // Bound work on a very large clipboard item without reading it until an explicit tap.
        for (match in webLink.findAll(text.take(32_768))) {
            val candidate = match.value.trimEnd('.', ',', '!', '?', ')', ']', '}', ';')
            val uri = try { URI(candidate) } catch (_: Exception) { continue }
            if (uri.userInfo != null || uri.host.isNullOrBlank() ||
                !(uri.scheme.equals("https", true) || uri.scheme.equals("http", true))) continue
            val host = uri.host.lowercase(Locale.ROOT)
            val path = (uri.path ?: "").split('/').filter { it.isNotBlank() }
            val first = path.firstOrNull()?.lowercase(Locale.ROOT).orEmpty()
            fun hasPart(name: String): Boolean = path.indexOfFirst { it.equals(name, true) }
                .let { it >= 0 && it + 1 < path.size }
            val query = uri.rawQuery.orEmpty().split('&')
            fun queryValue(name: String): Boolean = query.any {
                val pair = it.split('=', limit = 2)
                pair.size == 2 && pair[0].equals(name, true) && pair[1].isNotBlank()
            }
            val looksLikeVideo = when {
                host == "youtu.be" -> path.isNotEmpty()
                domain(host, "youtube.com") ->
                    (first == "watch" && queryValue("v")) ||
                        (first in setOf("shorts", "live", "embed", "v") && path.size >= 2)
                host == "fb.watch" -> path.isNotEmpty()
                domain(host, "facebook.com") ->
                    (first == "watch" && (queryValue("v") || queryValue("video_id"))) ||
                        hasPart("videos") || hasPart("video") || hasPart("reel") || hasPart("reels") ||
                        (first == "share" && path.size >= 2) ||
                        (first == "video.php" && queryValue("v"))
                host == "vm.tiktok.com" || host == "vt.tiktok.com" -> path.isNotEmpty()
                domain(host, "tiktok.com") -> hasPart("video") || hasPart("v") ||
                    (first == "t" && path.size >= 2)
                domain(host, "instagram.com") -> first in setOf("reel", "reels", "p", "tv") && path.size >= 2
                else -> false
            }
            if (looksLikeVideo) return candidate
        }
        return null
    }
}
