package com.asghar.downloader.utils

import java.net.URI

/** Finds a web link inside the extra text that social apps include with a share. */
object SharedLinkParser {
    private val webLink = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    fun extract(text: CharSequence?): String? {
        if (text == null) return null
        for (match in webLink.findAll(text)) {
            val candidate = match.value.trimEnd('.', ',', '!', '?', ')', ']', '}', ';')
            val uri = try { URI(candidate) } catch (_: Exception) { continue }
            if ((uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) &&
                !uri.host.isNullOrBlank() && uri.userInfo == null
            ) return candidate
        }
        return null
    }
}
