package com.asghar.downloader.utils

import java.net.URI
import java.util.Locale

/** Exact hosts only; do not treat arbitrary YouTube subdomains or lookalikes as YouTube. */
fun isYoutubeUrl(url: String): Boolean = try {
    val uri = URI(url.trim())
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    val host = uri.host?.lowercase(Locale.ROOT)
    (scheme == "http" || scheme == "https") && host in setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com",
        "youtu.be", "www.youtu.be", "youtube-nocookie.com", "www.youtube-nocookie.com"
    )
} catch (_: Exception) {
    false
}

enum class YoutubeErrorCode {
    COOKIES_ROTATED, BOT_CHECK, AGE_RESTRICTED, PRIVATE_OR_MEMBERS, REGION_BLOCKED,
    UNAVAILABLE, FORMATS_UNAVAILABLE, HTTP_403, RATE_LIMITED, JS_CHALLENGE, NETWORK, OTHER
}

/** Ordered classification of raw yt-dlp output; age checks must never become bot retries. */
fun classifyYoutubeError(raw: String?): YoutubeErrorCode {
    val text = raw.orEmpty().lowercase(Locale.ROOT).replace('’', '\'')
    val age = text.contains("confirm your age") || text.contains("age-restricted") ||
        text.contains("age restricted") || text.contains("age verification") || text.contains("age_verification") ||
        text.contains("age_check_required") || text.contains("age gate") || text.contains("age-gated")
    val privateVideo = text.contains("private video") || text.contains("video is private") ||
        text.contains("members-only") || text.contains("members only") || text.contains("join this channel") ||
        text.contains("channel membership") || text.contains("only available to members") || text.contains("subscription required")
    val rotated = text.contains("cookies are no longer valid") ||
        (text.contains("cookies have expired") && !text.contains("not mean") && !text.contains("does not")) ||
        (text.contains("cookie has expired") && !text.contains("not mean") && !text.contains("does not")) ||
        (text.contains("cookie session has expired") && !text.contains("not mean") && !text.contains("does not")) ||
        (text.contains("cookie") && (text.contains("rotated") || text.contains("rotation")) &&
            !text.contains("not mean") && !text.contains("does not")) ||
        text.contains("asghar_dead_custom") || text.contains("asghar_dead_builtin")
    val explicitBot = text.contains("not a bot") || text.contains("not a robot") || text.contains("captcha") ||
        text.contains("bot verification") || text.contains("bot check") || text.contains("human verification")
    val genericLogin = text.contains("login_required") || text.contains("this video requires login") ||
        text.contains("please sign in") || text.contains("sign in to confirm")
    val region = text.contains("not available in your country") || text.contains("not available in your region") ||
        text.contains("unavailable in your country") || text.contains("unavailable in your region") ||
        text.contains("blocked in your country") || text.contains("blocked in your region") ||
        text.contains("geo-restricted") || text.contains("geo restricted") || text.contains("geographic restriction") ||
        text.contains("country restriction") || text.contains("region restriction") || text.contains("not made available in your country")
    val unavailable = text.contains("video unavailable") || text.contains("video is unavailable") ||
        text.contains("video is not available") || text.contains("video has been removed") ||
        text.contains("removed by the uploader") || text.contains("video has been deleted") ||
        text.contains("video does not exist") || text.contains("playback on other websites has been disabled") ||
        text.contains("embedding has been disabled") || youtubePlayerRefusal(text) ||
        text.contains("http error 404") || text.contains("404 not found") ||
        (text.contains("not available") && !text.contains("format"))
    val formatsUnavailable = text.contains("requested format is not available") || text.contains("no video formats found") ||
        text.contains("no playable formats") || text.contains("only images are available") || text.contains("no formats found")
    val forbidden = Regex("""\b403\b""").containsMatchIn(text) || text.contains("forbidden")
    val rate = Regex("""\b429\b""").containsMatchIn(text) || text.contains("too many requests") ||
        text.contains("rate limit") || text.contains("rate-limit") || text.contains("rate_limited") ||
        text.contains("temporarily throttled") || text.contains("slow down") ||
        text.contains("this content isn't available, try again later")
    val watchdogTimeout = text.contains("asghar_timeout")
    val jsChallenge = text.contains("asghar_js_timeout") || (watchdogTimeout &&
        text.contains("asghar_stage:youtube javascript challenge")) || text.contains("n challenge solving failed") ||
        text.contains("signature solving failed") || text.contains("error running quickjs") ||
        (text.contains("quickjs") && (text.contains("timed out") || text.contains("timeout")))
    val network = text.contains("asghar_timeout") || text.contains("timed out") || text.contains("timeout") ||
        text.contains("unable to resolve") || text.contains("name resolution") || text.contains("getaddrinfo") ||
        text.contains("network is unreachable") || text.contains("network unreachable") || text.contains("no route to host") ||
        text.contains("connection reset") || text.contains("connection refused") || text.contains("connection aborted") ||
        text.contains("urlopen error") || text.contains("ssl error") || text.contains("certificate verify failed") ||
        text.contains("no internet") || text.contains("network error") || text.contains("err_network") ||
        text.contains("unable to download webpage") || text.contains("unable to download api page") ||
        text.contains("unable to download video data") || Regex("""\b(?:500|502|503|504)\b""").containsMatchIn(text)
    return when {
        // A watchdog timeout is not evidence that a cookie session rotated, even if a
        // nonfatal warning appeared earlier in the same attempt. Preserve a concrete
        // player refusal if it preceded a timeout or a generic format failure.
        watchdogTimeout && youtubePlayerRefusal(text) -> YoutubeErrorCode.UNAVAILABLE
        watchdogTimeout && jsChallenge -> YoutubeErrorCode.JS_CHALLENGE
        watchdogTimeout -> YoutubeErrorCode.NETWORK
        text.contains("asghar_js_timeout") -> YoutubeErrorCode.JS_CHALLENGE
        youtubePlayerRefusal(text) -> YoutubeErrorCode.UNAVAILABLE
        !age && (explicitBot || (genericLogin && !privateVideo)) -> YoutubeErrorCode.BOT_CHECK
        age -> YoutubeErrorCode.AGE_RESTRICTED
        privateVideo -> YoutubeErrorCode.PRIVATE_OR_MEMBERS
        region -> YoutubeErrorCode.REGION_BLOCKED
        unavailable -> YoutubeErrorCode.UNAVAILABLE
        forbidden -> YoutubeErrorCode.HTTP_403
        rate -> YoutubeErrorCode.RATE_LIMITED
        jsChallenge -> YoutubeErrorCode.JS_CHALLENGE
        network -> YoutubeErrorCode.NETWORK
        formatsUnavailable -> YoutubeErrorCode.FORMATS_UNAVAILABLE
        rotated -> YoutubeErrorCode.COOKIES_ROTATED
        else -> YoutubeErrorCode.OTHER
    }
}

/** yt-dlp has also observed this exact code from web_embedded; it is not a cookie diagnosis. */
fun youtubePlayerRefusal(raw: String?): Boolean =
    Regex("""\b152\s*[-–—]\s*18\b""").containsMatchIn(raw.orEmpty())

/** A generic player refusal can be client-specific. Confirmed removal/404 is not retried. */
fun retryableCookieUnavailable(raw: String?): Boolean {
    val text = raw.orEmpty().lowercase(Locale.ROOT).replace('’', '\'')
    val terminal = text.contains("video has been removed") || text.contains("removed by the uploader") ||
        text.contains("video has been deleted") || text.contains("video does not exist") ||
        text.contains("http error 404") || text.contains("404 not found") || text.contains("private video") ||
        text.contains("video is private") || text.contains("members-only") || text.contains("members only") ||
        text.contains("not available in your country") || text.contains("not available in your region") ||
        text.contains("unavailable in your country") || text.contains("unavailable in your region")
    return !terminal && (text.contains("video unavailable") || text.contains("video is unavailable") ||
        text.contains("video is not available") || text.contains("playback on other websites has been disabled") ||
        text.contains("embedding has been disabled") || youtubePlayerRefusal(text))
}

/** A small allowlist of yt-dlp progress labels; never display arbitrary stdout or cookie data. */
fun youtubeStage(line: String): String? {
    val text = line.lowercase(Locale.ROOT)
    return when {
        (text.contains("downloading") && text.contains("player api json")) ||
            (text.contains("unable to download api page") && text.contains("player")) -> "YouTube player API"
        text.contains("downloading webpage") || text.contains("unable to download webpage") -> "YouTube webpage"
        text.contains("downloading player") || (text.contains("download of") && text.contains("player") && text.contains("failed")) ||
            (text.contains("downloading") && text.contains("player") && text.contains("js")) -> "YouTube player script"
        text.contains("asghar_js_end") -> "YouTube extraction"
        text.contains("jsc") || text.contains("solving js") || text.contains("quickjs") || text.contains("signature solving") ||
            text.contains("signature challenge") || text.contains("signature timestamp") || text.contains("signature function") ||
            text.contains("asghar_js_start") || text.contains("asghar_js_timeout") -> "YouTube JavaScript challenge"
        text.contains("[download]") && text.contains("destination") -> "video stream"
        text.contains("[youtube]") && text.contains("extracting url") -> "YouTube extraction"
        else -> null
    }
}

/** Prefer concrete player/server diagnostics over generic format failures or cookie warnings. */
fun youtubeDiagnosticRank(line: String): Int {
    if (youtubePlayerRefusal(line)) return 0
    return when (classifyYoutubeError(line)) {
        YoutubeErrorCode.AGE_RESTRICTED, YoutubeErrorCode.PRIVATE_OR_MEMBERS, YoutubeErrorCode.REGION_BLOCKED -> 1
        YoutubeErrorCode.BOT_CHECK, YoutubeErrorCode.HTTP_403, YoutubeErrorCode.RATE_LIMITED, YoutubeErrorCode.JS_CHALLENGE -> 2
        YoutubeErrorCode.NETWORK -> 3
        YoutubeErrorCode.UNAVAILABLE -> 4
        YoutubeErrorCode.FORMATS_UNAVAILABLE -> 5
        YoutubeErrorCode.COOKIES_ROTATED -> 6
        else -> 7
    }
}

/** Keep bot diagnostics useful without repeating yt-dlp's cookie command-line advice. */
internal fun cleanYoutubeAdvice(text: String, youtube: Boolean = true): String {
    if (!youtube) return text
    val lower = text.lowercase(Locale.ROOT)
    if (!youtubePlayerRefusal(text) && (lower.contains("not a bot") || lower.contains("not a robot") || lower.contains("captcha") ||
        lower.contains("bot verification") || lower.contains("bot check") || lower.contains("human verification"))) {
        return "YouTube is asking for verification on this connection."
    }
    return text.replace(Regex("""(?i)\s*Use\s+--cookies(?:-from-browser)?(?:\s+or\s+--cookies(?:-from-browser)?)?[^.\n]*(?:\.)?"""), "")
        .replace(Regex("""(?i)\s*Cookies are not used without a VPN\.?"""), "")
        .trim()
}

/** Keep the real ERROR line, but never expose paths, cookie values or tokens. */
fun sanitizeYoutubeError(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val lines = raw.lines().map { it.trim() }.filter { it.isNotBlank() }
    if (lines.any { it == "ASGHAR_TIMEOUT" }) {
        val stage = lines.lastOrNull { it.startsWith("ASGHAR_STAGE:") }?.substringAfter(':')?.takeIf {
            it in setOf("YouTube player API", "YouTube webpage", "YouTube player script", "YouTube JavaScript challenge", "video stream", "YouTube extraction")
        }
        val diagnostic = lines.lastOrNull { youtubePlayerRefusal(it) }
            ?: lines.filter { (it.startsWith("ERROR:", true) || it.startsWith("WARNING:", true)) &&
                !it.contains("ASGHAR_TIMEOUT", true) && classifyYoutubeError(it) != YoutubeErrorCode.COOKIES_ROTATED }
                .minByOrNull { youtubeDiagnosticRank(it) }?.takeIf { youtubeDiagnosticRank(it) < 7 }
        val detail = if (diagnostic != null && youtubePlayerRefusal(diagnostic)) sanitizeYoutubeError(diagnostic)
        else if (stage == "YouTube JavaScript challenge") {
            if (lines.any { it.contains("ASGHAR_JS_TIMEOUT", true) }) "QuickJS did not finish within 15 seconds. Last step: $stage."
            else "Last step: $stage."
        } else if (diagnostic != null) sanitizeYoutubeError(diagnostic) else stage?.let { "Last step: $it." }.orEmpty()
        val message = "YouTube did not respond in time."
        return if (detail.isNotBlank() && detail != message) "$message $detail" else message
    }
    if (lines.any { it.contains("ASGHAR_JS_TIMEOUT", true) }) return "The YouTube JavaScript challenge did not finish in time."
    val diagnostics = lines.filter { it.startsWith("ERROR:", true) || it.startsWith("WARNING:", true) }
    val error = lines.lastOrNull { youtubePlayerRefusal(it) }
        ?: diagnostics.minByOrNull { youtubeDiagnosticRank(it) }?.takeIf { youtubeDiagnosticRank(it) < 7 }
        ?: lines.lastOrNull { it.contains("ERROR:", ignoreCase = true) }
    val rotation = lines.firstOrNull { classifyYoutubeError(it) == YoutubeErrorCode.COOKIES_ROTATED }
    val fallback = lines.firstOrNull { !it.startsWith("WARNING:", true) && !it.startsWith("ASGHAR_", true) }
    var line = error ?: rotation ?: fallback ?: ""
    if (line.isBlank()) return ""
    val advice = cleanYoutubeAdvice(line)
    if (advice == "YouTube is asking for verification on this connection.") return advice
    line = advice
    if (line.isBlank()) return ""
    if (classifyYoutubeError(line) == YoutubeErrorCode.COOKIES_ROTATED &&
        line.contains("cookies are no longer valid", true)) {
        return "yt-dlp reported that the YouTube login cookie was cleared during the request."
    }
    line = line.replace(Regex("""\u001B\[[0-9;]*[A-Za-z]"""), "")
    val errorIndex = line.indexOf("ERROR:", ignoreCase = true)
    if (errorIndex >= 0) line = line.substring(errorIndex + 6)
    line = line.replace(Regex("""^WARNING:\s*""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""^\s*\[[A-Za-z0-9_.:-]+\]\s*"""), "")
        .replace(Regex("""\(caused by.*$""", RegexOption.IGNORE_CASE), "")
    line = line.replace(Regex("""(?i)(?:#HttpOnly_)?\.?[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)+\t(?:TRUE|FALSE)\t[^\t]+\t(?:TRUE|FALSE)\t[^\t]+\t[^\t]+\t[^\r\n]+"""), "[redacted cookie]")
    line = line.replace(Regex("""(?i)\b(?:set-cookie|cookie|authorization|proxy-authorization)\s*:\s*[^\r\n]+"""), "[redacted]")
    line = line.replace(Regex("""(?i)\b(?:token|access_token|refresh_token|id_token|auth_token|signature|sig|sparams|key|cookie|cookies|sid|hsid|ssid|apisid|sapisid|login_info|__secure-[13]psid(?:ts|cc)?|__secure-[13]papisid)\s*[=:]\s*(?:"[^"]*"|'[^']*'|[^\s;&,]+)""")) { match ->
        val key = match.value.substringBefore('=').substringBefore(':').trim()
        "$key=[redacted]"
    }
    line = line.replace(Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+"""), "Bearer [redacted]")
    line = line.replace(Regex("""(?i)\btoken\s+[A-Za-z0-9._~+/=-]{8,}"""), "token [redacted]")
    line = line.replace(Regex("""(?i)file://[^\s"'<>]+|[A-Za-z]:\\[^\s"'<>]+|/(?:data|storage|home|private|tmp|mnt|sdcard|system|android_asset|var|proc)/[^\s"'<>]+|(?<![A-Za-z0-9_:/])/(?:[A-Za-z0-9_.-]+/)+[A-Za-z0-9_.-]+"""), "[redacted path]")
    line = line.replace(Regex("""(?i)https?://[^\s<>"']+""")) { match ->
        val url = match.value
        val query = url.indexOf('?')
        if (query < 0) url else url.substring(0, query) + "?[redacted]"
    }
    line = line.replace(Regex("""[\p{Cntrl}]"""), " ").replace(Regex("""\s+"""), " ").trim()
    if (line == "ASGHAR_TIMEOUT") return "YouTube did not respond in time."
    return if (line.length <= 300) line else line.take(297).trimEnd() + "..."
}

data class YoutubeFailureMessage(val title: String, val action: String, val details: String) {
    fun render(): String = "$title\nAction: $action\nDetails: $details"
}

fun youtubeFailureMessage(
    code: YoutubeErrorCode,
    raw: String?,
    local: CookieValidation? = null,
    ambiguousBot: Boolean = false,
    vpn: Boolean = false,
    localSource: YoutubeCookieSource = YoutubeCookieSource.CUSTOM
): YoutubeFailureMessage {
    val detail = sanitizeYoutubeError(raw)
    val localText = local?.takeIf { !it.usable }?.let { YoutubeCookieFormat.issue(it, localSource) }.orEmpty()
    val localFailure = local?.takeIf { !it.usable }
    val localTitle = when (localFailure?.state) {
        CookieState.FILE_MISSING -> "Cookie file missing"
        CookieState.EMPTY -> "Cookie file is empty"
        CookieState.BAD_FORMAT -> if (localFailure?.json == true) "JSON cookies are not supported" else "Invalid cookie format"
        CookieState.NO_YOUTUBE_COOKIES -> "No YouTube cookies found"
        CookieState.ALL_EXPIRED -> "All YouTube cookies have expired"
        else -> ""
    }
    val (title, action) = when {
        code == YoutubeErrorCode.COOKIES_ROTATED && !vpn -> "YouTube download failed" to
            "Retry or try another connection."
        code == YoutubeErrorCode.COOKIES_ROTATED -> "YouTube cookie session was not accepted" to
            "Try another VPN/connection or retry. If it persists, import a new Netscape export in YouTube Sign-in."
        code == YoutubeErrorCode.BOT_CHECK && ambiguousBot && vpn -> "YouTube verification required" to
            "YouTube may be checking this VPN IP. Try another VPN/connection or retry later."
        code == YoutubeErrorCode.BOT_CHECK -> "YouTube verification required" to
            (if (vpn) "YouTube may be checking this VPN IP. Try another VPN/connection or retry later."
            else "Retry or try another connection.")
        localFailure != null && (detail.isBlank() || code == YoutubeErrorCode.OTHER) -> localTitle to
            (localText.ifBlank { "Import a fresh Netscape cookies.txt file in YouTube Sign-in, then retry." })
        code == YoutubeErrorCode.AGE_RESTRICTED -> "Age-restricted video" to
            (if (vpn) "Sign in to YouTube with an adult account; logged-in cookies may help."
            else "Use an adult account with access.")
        code == YoutubeErrorCode.PRIVATE_OR_MEMBERS -> "Private or members-only video" to
            (if (vpn) "Use an account with access; logged-in cookies may help for a private or members-only video."
            else "Use an account with access.")
        code == YoutubeErrorCode.REGION_BLOCKED -> "Video unavailable in your region" to
            "Try another connection or region, then retry."
        code == YoutubeErrorCode.UNAVAILABLE -> "Video unavailable" to
            (if (vpn && retryableCookieUnavailable(raw)) "YouTube refused this player route. Try another VPN/connection or retry later."
            else "Check the link or try again later.")
        code == YoutubeErrorCode.FORMATS_UNAVAILABLE -> "No playable YouTube format" to
            (if (vpn) "YouTube returned no playable stream on the available routes. Try another VPN/connection or quality."
            else "Retry, or try another quality.")
        code == YoutubeErrorCode.HTTP_403 -> "YouTube refused the request (HTTP 403)" to
            (if (vpn) "This can be a route or VPN IP refusal. Try another VPN/connection or retry later."
            else "Retry or try another connection.")
        code == YoutubeErrorCode.RATE_LIMITED -> "YouTube rate limit reached" to "Wait and retry later."
        code == YoutubeErrorCode.JS_CHALLENGE -> "YouTube JavaScript challenge failed" to
            (if (vpn) "Retry; if it persists, try another connection."
            else "Retry or try another connection.")
        code == YoutubeErrorCode.NETWORK -> "Network error" to
            (if (vpn) "Retry; if it persists, try another VPN or connection. YouTube may be slow or blocking this route."
            else "Retry; if it persists, try another connection. YouTube may be slow or blocking this route.")
        else -> "YouTube download failed" to "Retry, or try another quality."
    }
    val finalAction = if (vpn && localText.isNotBlank() && (detail.isBlank() || code == YoutubeErrorCode.OTHER) &&
        title != localTitle && !action.contains(localText)) "$localText $action" else action
    val details = when {
        detail.isNotBlank() -> detail
        localText.isNotBlank() -> localText
        else -> "No additional error details were provided."
    }
    return YoutubeFailureMessage(title, finalAction, if (details.length <= 300) details else details.take(297).trimEnd() + "...")
}
