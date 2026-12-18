package com.asghar.downloader.utils

/** The single V3 Samsung cookie route; anonymous requests never use these options. */
object YoutubeV3CookiePolicy {
    const val FAST_ARGS = "youtube:player_client=tv_samsung;player_skip=configs,initial_data"
    const val FAST_TIMEOUT_MS = 120_000L

    @Suppress("UNUSED_PARAMETER")
    fun args(route: String): String = FAST_ARGS
    @Suppress("UNUSED_PARAMETER")
    fun client(route: String): String = "tv_samsung"
    @Suppress("UNUSED_PARAMETER")
    fun timeoutMs(route: String, remainingMs: Long): Long = minOf(remainingMs, FAST_TIMEOUT_MS).coerceAtLeast(1L)
}
