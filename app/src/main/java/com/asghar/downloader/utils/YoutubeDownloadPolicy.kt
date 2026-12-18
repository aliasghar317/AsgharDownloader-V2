package com.asghar.downloader.utils

/** VPN-off starts direct; an already-connected VPN starts with cookies if locally available. */
object YoutubeDownloadPolicy {
    // The working v0.04 direct request used the normal 30-second watchdog and a 12-second socket.
    // Fast means the token-free direct route, not a shorter timeout on mobile data.
    const val DIRECT_TIMEOUT_MS = 30_000L
    const val DIRECT_SOCKET_SECONDS = 12
    const val DIRECT_JS_TIMEOUT_MS = 18_000L
    const val VPN_DETECTION_MS = 4_000L
    const val VPN_POLL_MS = 250L
    const val COOKIE_WINDOW_MS = 120_000L
    const val VPN_ANONYMOUS_WINDOW_MS = 70_000L
    const val VPN_ANONYMOUS_RETRY_DELAY_MS = 2_000L
    const val COOKIE_RETRY_DELAY_MS = 2_000L
    const val VPN_DISCONNECT_GRACE_MS = 5_000L

    /** The maximum window for a VPN that connects just after the tap; an existing VPN is checked immediately. */
    fun probeDue(elapsedMs: Long): Boolean = elapsedMs >= VPN_DETECTION_MS

    fun probeRemaining(elapsedMs: Long): Long = (VPN_DETECTION_MS - elapsedMs).coerceAtLeast(0L)

    /** Do not interrupt a direct transfer that is already receiving real bytes. */
    fun handoffToCookies(connected: Boolean, cookiesAvailable: Boolean, transferred: Boolean,
                         alreadyTried: Boolean = false): Boolean =
        connected && cookiesAvailable && !transferred && !alreadyTried

    /** The v0.04 anonymous recovery is still direct/no-cookies; it never authorizes a cookie set. */
    fun retryAnonymous(vpn: Boolean, source: YoutubeCookieSource, cookiesAvailable: Boolean, transferred: Boolean,
                       attempted: Boolean, code: YoutubeErrorCode): Boolean =
        !vpn && source == YoutubeCookieSource.NONE && !cookiesAvailable && !transferred && !attempted &&
            code in setOf(YoutubeErrorCode.NETWORK, YoutubeErrorCode.JS_CHALLENGE, YoutubeErrorCode.BOT_CHECK)

    fun mode(vpn: Boolean, source: YoutubeCookieSource): String =
        if (vpn && source != YoutubeCookieSource.NONE) "full" else "fast"

    fun timeoutMs(vpn: Boolean, source: YoutubeCookieSource, cookieElapsedMs: Long = 0L,
                  anonymousElapsedMs: Long = 0L): Long = when {
        vpn && source != YoutubeCookieSource.NONE -> (COOKIE_WINDOW_MS - cookieElapsedMs).coerceIn(1L, COOKIE_WINDOW_MS)
        vpn -> (VPN_ANONYMOUS_WINDOW_MS - anonymousElapsedMs).coerceIn(1L, VPN_ANONYMOUS_WINDOW_MS)
        else -> DIRECT_TIMEOUT_MS
    }

    fun retryVpnAnonymous(vpn: Boolean, source: YoutubeCookieSource, transferred: Boolean,
                          elapsedMs: Long, code: YoutubeErrorCode): Boolean =
        vpn && source == YoutubeCookieSource.NONE && !transferred && elapsedMs < VPN_ANONYMOUS_WINDOW_MS &&
            code in setOf(YoutubeErrorCode.NETWORK, YoutubeErrorCode.JS_CHALLENGE, YoutubeErrorCode.BOT_CHECK,
                YoutubeErrorCode.HTTP_403, YoutubeErrorCode.RATE_LIMITED, YoutubeErrorCode.FORMATS_UNAVAILABLE,
                YoutubeErrorCode.OTHER)

    fun vpnAnonymousRetryDelayMs(code: YoutubeErrorCode): Long =
        if (code == YoutubeErrorCode.NETWORK || code == YoutubeErrorCode.JS_CHALLENGE) VPN_ANONYMOUS_RETRY_DELAY_MS
        else COOKIE_RETRY_DELAY_MS

    fun retryCookie(vpn: Boolean, source: YoutubeCookieSource, transferred: Boolean, elapsedMs: Long,
                    code: YoutubeErrorCode, raw: String): Boolean =
        vpn && source != YoutubeCookieSource.NONE && !transferred && elapsedMs < COOKIE_WINDOW_MS &&
            (code in setOf(YoutubeErrorCode.NETWORK, YoutubeErrorCode.JS_CHALLENGE, YoutubeErrorCode.BOT_CHECK,
                YoutubeErrorCode.HTTP_403, YoutubeErrorCode.RATE_LIMITED, YoutubeErrorCode.FORMATS_UNAVAILABLE,
                YoutubeErrorCode.COOKIES_ROTATED, YoutubeErrorCode.OTHER) ||
                (code == YoutubeErrorCode.UNAVAILABLE && retryableCookieUnavailable(raw)))

    fun retryDelayMs(elapsedMs: Long, code: YoutubeErrorCode = YoutubeErrorCode.NETWORK): Long {
        // Do not hammer services that explicitly rate-limit or forbid requests.
        val delay = if (code == YoutubeErrorCode.RATE_LIMITED || code == YoutubeErrorCode.HTTP_403) 10_000L
            else COOKIE_RETRY_DELAY_MS
        return minOf(delay, (COOKIE_WINDOW_MS - elapsedMs).coerceAtLeast(0L))
    }

    /** Failed cookie transfers can fall back too; existing partial bytes are preserved. */
    fun anonymousAfterCookies(vpn: Boolean, source: YoutubeCookieSource, attempted: Boolean, transferred: Boolean,
                              elapsedMs: Long = 0L): Boolean =
        vpn && source != YoutubeCookieSource.NONE && !attempted && elapsedMs >= COOKIE_WINDOW_MS

    fun disconnectedFor(disconnectedSince: Long?, now: Long): Boolean =
        disconnectedSince != null && now - disconnectedSince >= VPN_DISCONNECT_GRACE_MS
}
