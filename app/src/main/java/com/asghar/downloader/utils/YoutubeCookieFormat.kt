package com.asghar.downloader.utils

import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The logical source, never a cookie value or a file path. */
enum class YoutubeCookieSource(val label: String) {
    CUSTOM("custom"), DEFAULT("default"), NONE("none")
}

/** Local validation only; none of these states require a network request. */
enum class CookieState {
    FILE_MISSING, EMPTY, BAD_FORMAT, NO_YOUTUBE_COOKIES, ALL_EXPIRED, OK
}

/** The normalized data is kept in memory/files only; metadata may be stored in preferences. */
data class CookieValidation(
    val state: CookieState,
    val normalized: String = "",
    val cookieCount: Int = 0,
    val earliestLoginExpiry: Long = 0L,
    val newestExpiry: Long = 0L,
    val signedIn: Boolean = false,
    val json: Boolean = false
) {
    val usable: Boolean get() = state == CookieState.OK
}

/** Pure Netscape parsing/normalization. JSON is deliberately unsupported. */
object YoutubeCookieFormat {
    private const val HEADER = "# Netscape HTTP Cookie File"
    private const val HTTP_ONLY = "#HttpOnly_"
    private val DOMAIN = Regex("""^\.?[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)*$""")
    private val EXPIRY = Regex("""^\d+(?:\.\d+)?$""")
    private val LOGIN_NAMES = setOf(
        "SID", "HSID", "SSID", "APISID", "SAPISID", "LOGIN_INFO", "SIDCC",
        "__Secure-1PSID", "__Secure-3PSID", "__Secure-1PAPISID", "__Secure-3PAPISID",
        "__Secure-1PSIDTS", "__Secure-3PSIDTS", "__Secure-1PSIDCC", "__Secure-3PSIDCC"
    )
    private val AUTH_NAMES = setOf("SAPISID", "__Secure-1PAPISID", "__Secure-3PAPISID")

    private data class Cookie(
        val domain: String,
        val expiry: Long,
        val name: String,
        val value: String,
        val line: String
    )

    fun validate(text: String?, nowSeconds: Long = System.currentTimeMillis() / 1000L): CookieValidation {
        if (text == null) return CookieValidation(CookieState.FILE_MISSING)
        val clean = text.replace("\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n')
        val lines = clean.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return CookieValidation(CookieState.EMPTY)
        val data = lines.filterNot { isComment(it) }
        if (data.isEmpty()) return CookieValidation(CookieState.EMPTY)
        if (data.first().trimStart().startsWith("[") || data.first().trimStart().startsWith("{")) {
            return CookieValidation(CookieState.BAD_FORMAT, json = true)
        }

        val cookies = ArrayList<Cookie>()
        for (raw in data) {
            val cookie = parse(raw) ?: return CookieValidation(CookieState.BAD_FORMAT)
            cookies += cookie
        }
        val relevant = cookies.filter { isYoutubeCookieDomain(it.domain) }
        if (relevant.isEmpty()) return CookieValidation(CookieState.NO_YOUTUBE_COOKIES)
        val alive = relevant.filter { it.expiry == 0L || it.expiry > nowSeconds }
        if (alive.isEmpty()) {
            return CookieValidation(CookieState.ALL_EXPIRED, cookieCount = relevant.size,
                newestExpiry = relevant.maxOf { it.expiry })
        }
        val login = alive.filter { it.name in LOGIN_NAMES && it.value.isNotBlank() }
        val earliest = login.map { it.expiry }.filter { it > 0L }.minOrNull() ?: 0L
        // Match yt-dlp's YouTube authentication check: LOGIN_INFO plus an API SID for www.youtube.com.
        val auth = alive.filter { it.value.isNotBlank() && it.domain.removePrefix(".") in setOf("youtube.com", "www.youtube.com") }
        val signedIn = auth.any { it.name == "LOGIN_INFO" } && auth.any { it.name in AUTH_NAMES }
        val normalized = buildString {
            append(HEADER).append('\n')
            cookies.forEach { append(it.line).append('\n') }
        }
        return CookieValidation(
            CookieState.OK, normalized, relevant.size, earliest,
            relevant.maxOf { it.expiry }, signedIn
        )
    }

    private fun isComment(line: String): Boolean {
        val t = line.trimStart()
        return t.startsWith("#") && !t.startsWith(HTTP_ONLY, ignoreCase = true)
    }

    private fun parse(raw: String): Cookie? {
        val httpOnly = raw.trimStart().startsWith(HTTP_ONLY, ignoreCase = true)
        val line = if (httpOnly) HTTP_ONLY + raw.trimStart().substring(HTTP_ONLY.length) else raw.trimStart()
        val tabFields = if (line.contains('\t')) line.split('\t') else null
        val fields = if (tabFields != null) {
            if (tabFields.size == 6 && line.endsWith('\t')) tabFields + "" else tabFields
        } else line.trim().split(Regex("\\s+"), limit = 7)
        if (fields.size != 7) return null
        val domain = fields[0].removePrefix(HTTP_ONLY).trim().lowercase(Locale.ROOT)
        val flag = fields[1].trim().uppercase(Locale.ROOT)
        val path = fields[2].trim()
        val secure = fields[3].trim().uppercase(Locale.ROOT)
        val expiryText = fields[4].trim()
        val name = fields[5].trim()
        val value = fields[6]
        if (!DOMAIN.matches(domain) || !path.startsWith('/') || name.isEmpty() || name.any { it.isWhitespace() }) return null
        if (flag != "TRUE" && flag != "FALSE") return null
        if (secure != "TRUE" && secure != "FALSE") return null
        if (expiryText.isNotEmpty() && !EXPIRY.matches(expiryText)) return null
        val expiry = if (expiryText.isEmpty()) 0L else (expiryText.toLongOrNull() ?: expiryText.toDoubleOrNull()?.toLong()) ?: return null
        if (expiry > 253402300799L) return null
        val normalizedDomain = if (httpOnly) HTTP_ONLY + domain else domain
        val normalized = listOf(normalizedDomain, flag, path, secure, expiry.toString(), name, value).joinToString("\t")
        return Cookie(domain, expiry, name, value, normalized)
    }

    private fun isYoutubeCookieDomain(domain: String): Boolean =
        domain == "youtube.com" || domain.endsWith(".youtube.com") ||
            domain == "google.com" || domain.endsWith(".google.com")

    fun issue(validation: CookieValidation, source: YoutubeCookieSource = YoutubeCookieSource.CUSTOM): String = when (validation.state) {
        CookieState.FILE_MISSING -> if (source == YoutubeCookieSource.DEFAULT)
            "The built-in cookie file is missing. Import your own Netscape cookies.txt file in YouTube Sign-in."
        else "The custom cookie file is missing. Import a Netscape cookies.txt file in YouTube Sign-in."
        CookieState.EMPTY -> "The cookie file is empty. Export cookies in Netscape format and import them again."
        CookieState.BAD_FORMAT -> if (validation.json)
            "JSON cookie files are not supported. Export cookies in Netscape format and import them again."
        else "Invalid cookie format. Export the full Netscape cookies.txt file and import it again."
        CookieState.NO_YOUTUBE_COOKIES -> "No youtube.com or google.com cookies were found. Export cookies while on youtube.com."
        CookieState.ALL_EXPIRED -> "All YouTube/Google cookies have expired. Newest expiry: ${formatExpiry(validation.newestExpiry)}. Export fresh cookies and import them again."
        CookieState.OK -> ""
    }

    /** A short, non-secret ID for comparing exports; order and comments are not significant. */
    fun fingerprint(normalized: String): String {
        if (normalized.isBlank()) return ""
        val data = normalized.lineSequence().filter { it.isNotBlank() && !isComment(it) }.filter { line ->
            val domain = line.substringBefore('\t').removePrefix(HTTP_ONLY).lowercase(Locale.ROOT)
            isYoutubeCookieDomain(domain)
        }.sorted().joinToString("\n")
        if (data.isEmpty()) return ""
        return MessageDigest.getInstance("SHA-256").digest(data.toByteArray(Charsets.UTF_8))
            .take(4).joinToString("") { "%02x".format(it) }
    }

    fun formatExpiry(seconds: Long): String {
        if (seconds <= 0L) return "not available"
        return SimpleDateFormat("dd MMM yyyy HH:mm 'UTC'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(seconds * 1000L))
    }
}
