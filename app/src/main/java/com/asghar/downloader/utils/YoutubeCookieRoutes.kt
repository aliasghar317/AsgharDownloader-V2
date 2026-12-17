package com.asghar.downloader.utils

/** Shared by downloads and metadata verification; never used for anonymous requests. */
object YoutubeCookieRoutes {
    const val PRIMARY_CLIENT = "web"
    const val RECOVERY_CLIENT = "web_embedded"
    const val FORMAT_CLIENT = "tv_downgraded"
    const val ALTERNATE_FORMAT_CLIENT = "tv_samsung"
    const val RECOVERY_SUFFIX = ":recovery"
    const val JSLESS_SUFFIX = ":jsless"
    const val TV_SUFFIX = ":tv"
    const val SAMSUNG_SUFFIX = ":samsung"
    const val MAX_COOKIE_RETRIES = 2

    /** Names only; never include the named cookie set or its contents in diagnostics. */
    fun client(route: String): String = when {
        route.endsWith(SAMSUNG_SUFFIX) -> ALTERNATE_FORMAT_CLIENT
        route.endsWith(TV_SUFFIX) -> FORMAT_CLIENT
        route.endsWith(RECOVERY_SUFFIX) || route.endsWith(JSLESS_SUFFIX) -> RECOVERY_CLIENT
        else -> PRIMARY_CLIENT
    }

    fun args(route: String): String = when {
        route.endsWith(SAMSUNG_SUFFIX) ->
            // A distinct Samsung TV identity; it also supports cookies without a GVS token.
            // Keep the watch page for player script/STS, not its potentially stale response.
            "youtube:player_client=$ALTERNATE_FORMAT_CLIENT;player_skip=configs,initial_data;webpage_skip=player_response;formats=missing_pot"
        route.endsWith(TV_SUFFIX) ->
            // The bundled yt-dlp uses this cookie-capable TV client for authenticated
            // sessions. It does not require a GVS token. Keep the watch page for the
            // player script/STS, but never reuse its possibly stale player response.
            "youtube:player_client=$FORMAT_CLIENT;player_skip=configs,initial_data;webpage_skip=player_response;formats=missing_pot"
        route.endsWith(JSLESS_SUFFIX) ->
            // The embedded client is distinct from the standard web primary. No webpage
            // or player script is fetched again after a JavaScript watchdog timeout.
            "youtube:player_client=$RECOVERY_CLIENT;player_skip=configs,webpage,initial_data,js;formats=missing_pot"
        route.endsWith(RECOVERY_SUFFIX) ->
            "youtube:player_client=$RECOVERY_CLIENT;player_skip=configs,initial_data;formats=missing_pot"
        else ->
            // Keep the watch page for cookies/visitor data, but do not reuse its player
            // response: an unavailable or stale webpage response must not suppress the
            // independent standard web player API request.
            "youtube:player_client=$PRIMARY_CLIENT;player_skip=configs,initial_data;webpage_skip=player_response;formats=missing_pot"
    }

    /** Distinct, bounded routes; a no-format result is not evidence of expired cookies. */
    fun retrySuffix(current: String, code: YoutubeErrorCode, raw: String): String? = when (code) {
        YoutubeErrorCode.FORMATS_UNAVAILABLE -> when (current) {
            "", RECOVERY_SUFFIX, JSLESS_SUFFIX -> TV_SUFFIX
            TV_SUFFIX -> SAMSUNG_SUFFIX
            else -> null
        }
        YoutubeErrorCode.JS_CHALLENGE -> when (current) {
            "", RECOVERY_SUFFIX, TV_SUFFIX -> JSLESS_SUFFIX
            else -> null
        }
        YoutubeErrorCode.NETWORK, YoutubeErrorCode.BOT_CHECK -> when (current) {
            "" -> RECOVERY_SUFFIX
            RECOVERY_SUFFIX, JSLESS_SUFFIX -> TV_SUFFIX
            TV_SUFFIX -> SAMSUNG_SUFFIX
            else -> null
        }
        YoutubeErrorCode.UNAVAILABLE -> if (retryableCookieUnavailable(raw)) when (current) {
            // yt-dlp has reported 152 - 18 from web_embedded itself. Do not send
            // that refusal back to embedded: go straight to a cookie-capable TV client.
            "", RECOVERY_SUFFIX, JSLESS_SUFFIX -> TV_SUFFIX
            TV_SUFFIX -> SAMSUNG_SUFFIX
            else -> null
        } else null
        else -> null
    }
}
