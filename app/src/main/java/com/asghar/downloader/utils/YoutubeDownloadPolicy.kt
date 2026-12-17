package com.asghar.downloader.utils

/** The VPN-off route is fixed for a task; cookie work is bounded only when a VPN was actually detected. */
object YoutubeDownloadPolicy {
    const val DIRECT_TIMEOUT_MS = 12_000L
    const val COOKIE_WINDOW_MS = 45_000L
    const val COOKIE_RETRY_DELAY_MS = 10_000L
    const val VPN_DISCONNECT_GRACE_MS = 5_000L

    fun mode(vpn: Boolean, source: YoutubeCookieSource): String =
        if (vpn && source != YoutubeCookieSource.NONE) "full" else "fast"

    fun timeoutMs(vpn: Boolean, source: YoutubeCookieSource, cookieElapsedMs: Long = 0L): Long =
        if (vpn && source != YoutubeCookieSource.NONE) (COOKIE_WINDOW_MS - cookieElapsedMs).coerceIn(1L, COOKIE_WINDOW_MS)
        else DIRECT_TIMEOUT_MS

    fun retryCookie(vpn: Boolean, source: YoutubeCookieSource, transferred: Boolean, elapsedMs: Long,
                    code: YoutubeErrorCode, raw: String): Boolean =
        vpn && source != YoutubeCookieSource.NONE && !transferred && elapsedMs < COOKIE_WINDOW_MS &&
            (code in setOf(YoutubeErrorCode.NETWORK, YoutubeErrorCode.JS_CHALLENGE, YoutubeErrorCode.BOT_CHECK,
                YoutubeErrorCode.HTTP_403, YoutubeErrorCode.RATE_LIMITED, YoutubeErrorCode.FORMATS_UNAVAILABLE,
                YoutubeErrorCode.COOKIES_ROTATED, YoutubeErrorCode.OTHER) ||
                (code == YoutubeErrorCode.UNAVAILABLE && retryableCookieUnavailable(raw)))

    fun retryDelayMs(elapsedMs: Long): Long =
        minOf(COOKIE_RETRY_DELAY_MS, (COOKIE_WINDOW_MS - elapsedMs).coerceAtLeast(0L))

    fun anonymousAfterCookies(vpn: Boolean, source: YoutubeCookieSource, attempted: Boolean, transferred: Boolean,
                              elapsedMs: Long = 0L): Boolean =
        vpn && source != YoutubeCookieSource.NONE && !attempted && !transferred && elapsedMs >= COOKIE_WINDOW_MS

    fun disconnectedFor(disconnectedSince: Long?, now: Long): Boolean =
        disconnectedSince != null && now - disconnectedSince >= VPN_DISCONNECT_GRACE_MS
}
