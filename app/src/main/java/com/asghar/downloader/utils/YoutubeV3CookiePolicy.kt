package com.asghar.downloader.utils

/** Authenticated requests adapted from V3 build 58. Anonymous requests never use these options. */
object YoutubeV3CookiePolicy {
    const val FAST_ARGS = "youtube:player_client=tv_samsung;player_skip=configs,initial_data"
    const val FULL_ARGS = "youtube:player_client=web,tv_samsung;player_skip=initial_data"
    const val FAST_TIMEOUT_MS = 120_000L
    const val FULL_TIMEOUT_MS = 120_000L

    fun full(route: String): Boolean = route.endsWith(YoutubeCookieRoutes.RECOVERY_SUFFIX)
    fun args(route: String): String = if (full(route)) FULL_ARGS else FAST_ARGS
    fun client(route: String): String = if (full(route)) "web,tv_samsung" else "tv_samsung"
    fun shouldStartFull(route: String, elapsedMs: Long, transferred: Boolean): Boolean =
        !full(route) && !transferred && elapsedMs >= FAST_TIMEOUT_MS
    fun timeoutMs(route: String, remainingMs: Long): Long =
        minOf(remainingMs, if (full(route)) FULL_TIMEOUT_MS else FAST_TIMEOUT_MS).coerceAtLeast(1L)
}
