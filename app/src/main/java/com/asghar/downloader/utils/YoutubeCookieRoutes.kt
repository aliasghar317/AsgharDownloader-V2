package com.asghar.downloader.utils

/** Shared by downloads and metadata verification; never used for anonymous requests. */
object YoutubeCookieRoutes {
    // Mobile and web are requested together. Bundled yt-dlp filters Android/iOS when
    // cookies are present; embedded and web remain cookie-capable, followed by TV fallbacks.
    const val PRIMARY_CLIENT = "android,ios,web_embedded,web"
    const val RECOVERY_CLIENT = "web_embedded"
    const val FORMAT_CLIENT = "tv_downgraded"
    const val ALTERNATE_FORMAT_CLIENT = "tv_samsung"
    const val STANDARD_TV_CLIENT = "tv"
    const val WEB_CLIENT = "web"
    const val RECOVERY_SUFFIX = ":recovery"
    const val JSLESS_SUFFIX = ":jsless"
    const val TV_SUFFIX = ":tv" // legacy saved route for tv_downgraded
    const val SAMSUNG_SUFFIX = ":samsung"
    const val STANDARD_TV_SUFFIX = ":standard-tv"
    const val WEB_SUFFIX = ":web"
    const val MAX_COOKIE_RETRIES = 3

    /** Anonymous fallback is available after the VPN cookie window; never retry transferred bytes. */
    fun shouldTryAnonymousAfterCookies(vpn: Boolean, source: YoutubeCookieSource, attempted: Boolean, transferred: Boolean,
                                       elapsedMs: Long = 0L): Boolean =
        YoutubeDownloadPolicy.anonymousAfterCookies(vpn, source, attempted, transferred, elapsedMs)

    /** Names only; never include the named cookie set or its contents in diagnostics. */
    fun client(route: String): String = when {
        route.endsWith(STANDARD_TV_SUFFIX) -> STANDARD_TV_CLIENT
        route.endsWith(WEB_SUFFIX) -> WEB_CLIENT
        route.endsWith(SAMSUNG_SUFFIX) -> ALTERNATE_FORMAT_CLIENT
        route.endsWith(TV_SUFFIX) -> FORMAT_CLIENT
        route.endsWith(RECOVERY_SUFFIX) || route.endsWith(JSLESS_SUFFIX) -> RECOVERY_CLIENT
        else -> PRIMARY_CLIENT
    }

    fun args(route: String, primaryClients: String = PRIMARY_CLIENT): String = when {
        route.endsWith(STANDARD_TV_SUFFIX) ->
            "youtube:player_client=$STANDARD_TV_CLIENT;player_skip=configs,initial_data;webpage_skip=player_response;formats=missing_pot"
        route.endsWith(WEB_SUFFIX) ->
            "youtube:player_client=$WEB_CLIENT;player_skip=configs,initial_data;webpage_skip=player_response;formats=missing_pot"
        route.endsWith(SAMSUNG_SUFFIX) ->
            "youtube:player_client=$ALTERNATE_FORMAT_CLIENT;player_skip=configs,initial_data;webpage_skip=player_response;formats=missing_pot"
        route.endsWith(TV_SUFFIX) ->
            "youtube:player_client=$FORMAT_CLIENT;player_skip=configs,initial_data;webpage_skip=player_response;formats=missing_pot"
        route.endsWith(JSLESS_SUFFIX) ->
            // Direct embedded API: no webpage or player script after a network/JS failure.
            "youtube:player_client=$RECOVERY_CLIENT;player_skip=configs,webpage,initial_data,js;formats=missing_pot"
        route.endsWith(RECOVERY_SUFFIX) ->
            "youtube:player_client=$RECOVERY_CLIENT;player_skip=configs,initial_data;webpage_skip=player_response;formats=missing_pot"
        else ->
            // Start with the signed-in player APIs only. The watch page can be several MB
            // and is not a preflight for every download; the distinct recovery retains it.
            // Never reuse its potentially stale player response when a fallback needs it.
            "youtube:player_client=$primaryClients;player_skip=configs,webpage,initial_data;webpage_skip=player_response;formats=missing_pot"
    }

    /** The suffix to use when a previous build saved the downgraded TV route explicitly. */
    fun legacySuffix(route: String): String = when (route) {
        TV_SUFFIX -> TV_SUFFIX
        SAMSUNG_SUFFIX -> SAMSUNG_SUFFIX
        STANDARD_TV_SUFFIX -> STANDARD_TV_SUFFIX
        WEB_SUFFIX -> WEB_SUFFIX
        RECOVERY_SUFFIX -> RECOVERY_SUFFIX
        JSLESS_SUFFIX -> JSLESS_SUFFIX
        else -> ""
    }

    private fun tokenFreeRetry(current: String): String? = when (current) {
        "", TV_SUFFIX -> SAMSUNG_SUFFIX
        SAMSUNG_SUFFIX -> STANDARD_TV_SUFFIX
        STANDARD_TV_SUFFIX -> WEB_SUFFIX
        RECOVERY_SUFFIX, JSLESS_SUFFIX -> SAMSUNG_SUFFIX
        else -> null
    }

    /** Distinct, bounded routes; failures here are not evidence of expired cookies. */
    fun retrySuffix(current: String, code: YoutubeErrorCode, raw: String): String? = when (code) {
        YoutubeErrorCode.FORMATS_UNAVAILABLE -> tokenFreeRetry(current)
        YoutubeErrorCode.JS_CHALLENGE -> when (current) {
            "", TV_SUFFIX, SAMSUNG_SUFFIX, STANDARD_TV_SUFFIX -> JSLESS_SUFFIX
            JSLESS_SUFFIX -> WEB_SUFFIX
            else -> null
        }
        YoutubeErrorCode.NETWORK -> when (current) {
            "", TV_SUFFIX -> JSLESS_SUFFIX
            JSLESS_SUFFIX -> SAMSUNG_SUFFIX
            SAMSUNG_SUFFIX -> STANDARD_TV_SUFFIX
            STANDARD_TV_SUFFIX -> WEB_SUFFIX
            WEB_SUFFIX -> RECOVERY_SUFFIX
            else -> null
        }
        YoutubeErrorCode.BOT_CHECK, YoutubeErrorCode.HTTP_403 -> if (youtubePlayerRefusal(raw)) tokenFreeRetry(current) else when (current) {
            "", TV_SUFFIX -> SAMSUNG_SUFFIX
            SAMSUNG_SUFFIX -> WEB_SUFFIX
            WEB_SUFFIX -> RECOVERY_SUFFIX
            RECOVERY_SUFFIX -> STANDARD_TV_SUFFIX
            JSLESS_SUFFIX -> SAMSUNG_SUFFIX
            else -> null
        }
        YoutubeErrorCode.UNAVAILABLE -> if (retryableCookieUnavailable(raw)) tokenFreeRetry(current) else null
        YoutubeErrorCode.COOKIES_ROTATED -> when (current) {
            "", TV_SUFFIX -> SAMSUNG_SUFFIX
            SAMSUNG_SUFFIX -> WEB_SUFFIX
            else -> null
        }
        else -> null
    }
}
