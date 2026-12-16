package com.asghar.downloader.utils

import android.net.Uri
import android.text.Html
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern

/** Lightweight OpenGraph metadata reader used for title/thumbnail previews and resolving share/canonical URLs. */
object LinkMetadataFetcher {
    data class Metadata(
        val title: String = "",
        val thumbnailUrl: String = "",
        val canonicalUrl: String = ""
    )

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/140 Mobile Safari/537.36"
    private val YOUTUBE_ID = Regex("[A-Za-z0-9_-]{11}")

    /** Standard thumbnails can be shown immediately without waiting for yt-dlp extraction. */
    fun youtubeThumbnail(url: String): String = youtubeVideoId(url)?.let {
        "https://i.ytimg.com/vi/$it/mqdefault.jpg"
    }.orEmpty()

    /** Accepts watch, Shorts, live, embed and youtu.be links without a network request. */
    fun youtubeVideoId(url: String): String? {
        val parsed = runCatching { Uri.parse(url.trim()) }.getOrNull() ?: return null
        val host = parsed.host?.lowercase().orEmpty()
        val scheme = parsed.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val parts = parsed.path.orEmpty().split('/').filter { it.isNotBlank() }
        val candidate = when {
            host == "youtu.be" || host == "www.youtu.be" -> parts.firstOrNull()
            host == "youtube.com" || host.endsWith(".youtube.com") ||
                host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com") -> when {
                parts.firstOrNull() == "watch" -> parsed.getQueryParameter("v")
                parts.firstOrNull() in listOf("shorts", "live", "embed", "v", "e") -> parts.getOrNull(1)
                else -> parsed.getQueryParameter("v")
            }
            else -> null
        }
        return candidate?.takeIf { YOUTUBE_ID.matches(it) }
    }

    /** Lightweight public title lookup; failures are ignored because yt-dlp remains authoritative. */
    fun fetchYoutubeTitle(url: String): String {
        val id = youtubeVideoId(url) ?: return ""
        val video = URLEncoder.encode("https://www.youtube.com/watch?v=$id", "UTF-8")
        val endpoint = "https://www.youtube.com/oembed?url=$video&format=json"
        return runCatching {
            val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2_500
                readTimeout = 3_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            }
            try {
                if (connection.responseCode !in 200..299) return@runCatching ""
                val body = connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                    val out = StringBuilder()
                    val buffer = CharArray(4 * 1024)
                    while (out.length < 16 * 1024) {
                        val length = reader.read(buffer)
                        if (length < 0) break
                        out.append(buffer, 0, minOf(length, 16 * 1024 - out.length))
                    }
                    out.toString()
                }
                clean(JSONObject(body).optString("title"))
            } finally {
                connection.disconnect()
            }
        }.getOrDefault("")
    }

    fun fetch(url: String): Metadata {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6_000
            readTimeout = 6_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        }
        return try {
            val html = connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(8 * 1024)
                while (sb.length < 200_000) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    sb.append(buf, 0, n)
                    if (sb.indexOf("</head>", maxOf(0, sb.length - n - 7), true) >= 0) break
                }
                sb.toString()
            }
            val destinationUrl = connection.url?.toString().orEmpty()
            val ogUrl = findMeta(html, "og:url").ifBlank { findCanonical(html) }
            val canonical = when {
                ogUrl.isNotBlank() && (ogUrl.contains("/reel/") || ogUrl.contains("/watch") || ogUrl.contains("/videos/")) -> ogUrl
                destinationUrl.isNotBlank() && (destinationUrl.contains("/reel/") || destinationUrl.contains("/watch") || destinationUrl.contains("/videos/")) -> destinationUrl
                ogUrl.isNotBlank() -> ogUrl
                destinationUrl.isNotBlank() && destinationUrl != url -> destinationUrl
                else -> ""
            }
            Metadata(
                title = findMeta(html, "og:title")
                    .ifBlank { findMeta(html, "twitter:title") }
                    .ifBlank { findHtmlTitle(html) },
                thumbnailUrl = findMeta(html, "og:image")
                    .ifBlank { findMeta(html, "twitter:image") },
                canonicalUrl = canonical
            ).let { it.copy(title = clean(it.title)) }
        } catch (_: Exception) {
            Metadata()
        } finally {
            connection.disconnect()
        }
    }

    private fun findCanonical(html: String): String {
        val pattern = Pattern.compile("<link[^>]+rel=[\\\"']canonical[\\\"'][^>]+href=[\\\"']([^\\\"']*)[\\\"']", Pattern.CASE_INSENSITIVE)
        val match = pattern.matcher(html)
        return if (match.find()) match.group(1) else ""
    }

    private fun findMeta(html: String, property: String): String {
        val escaped = Pattern.quote(property)
        val patterns = listOf(
            Pattern.compile("<meta[^>]+(?:property|name)=[\\\"']$escaped[\\\"'][^>]+content=[\\\"']([^\\\"']*)[\\\"']", Pattern.CASE_INSENSITIVE),
            Pattern.compile("<meta[^>]+content=[\\\"']([^\\\"']*)[\\\"'][^>]+(?:property|name)=[\\\"']$escaped[\\\"']", Pattern.CASE_INSENSITIVE)
        )
        for (pattern in patterns) {
            val match = pattern.matcher(html)
            if (match.find()) return Html.fromHtml(match.group(1), Html.FROM_HTML_MODE_LEGACY).toString()
        }
        return ""
    }

    private fun findHtmlTitle(html: String): String {
        val match = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE or Pattern.DOTALL).matcher(html)
        return if (match.find()) Html.fromHtml(match.group(1), Html.FROM_HTML_MODE_LEGACY).toString() else ""
    }

    private fun clean(value: String): String =
        value.replace(Regex("\\s+"), " ").trim().take(240)
}
