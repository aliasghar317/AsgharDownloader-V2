package com.asghar.downloader.utils

/** Shared by downloads and metadata verification; never used for anonymous requests. */
object YoutubeCookieRoutes {
    const val PRIMARY_CLIENT = "web"
    const val RECOVERY_CLIENT = "web_embedded"
    const val RECOVERY_SUFFIX = ":recovery"
    const val JSLESS_SUFFIX = ":jsless"

    fun args(route: String): String = when {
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

    fun retrySuffix(current: String, code: YoutubeErrorCode, raw: String): String? = when (code) {
        YoutubeErrorCode.JS_CHALLENGE -> if (current == JSLESS_SUFFIX) "" else JSLESS_SUFFIX
        YoutubeErrorCode.NETWORK, YoutubeErrorCode.BOT_CHECK -> if (current.isEmpty()) RECOVERY_SUFFIX else ""
        YoutubeErrorCode.UNAVAILABLE -> if (retryableCookieUnavailable(raw)) {
            if (current.isEmpty()) RECOVERY_SUFFIX else ""
        } else null
        else -> null
    }
}
