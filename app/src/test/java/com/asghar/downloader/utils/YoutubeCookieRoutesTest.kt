package com.asghar.downloader.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubeCookieRoutesTest {
    @Test fun primaryCookieRouteUsesTokenFreeTvWithSignedInWatchData() {
        assertEquals("tv_downgraded", YoutubeCookieRoutes.PRIMARY_CLIENT)
        assertEquals("tv_downgraded", YoutubeCookieRoutes.client(""))
        val args = YoutubeCookieRoutes.args("")
        assertTrue(args.contains("player_client=tv_downgraded"))
        assertTrue(args.contains("player_skip=configs,initial_data"))
        assertTrue(args.contains("webpage_skip=player_response"))
        assertFalse(args.contains("player_skip=configs,webpage"))
    }

    @Test fun distinctCookieRecoveriesRemainAvailable() {
        assertEquals("web_embedded", YoutubeCookieRoutes.client(":recovery"))
        assertEquals("tv_samsung", YoutubeCookieRoutes.client(":samsung"))
        assertEquals("tv", YoutubeCookieRoutes.client(":standard-tv"))
        assertEquals("web", YoutubeCookieRoutes.client(":web"))
        assertTrue(YoutubeCookieRoutes.args(":jsless").contains("player_skip=configs,webpage,initial_data,js"))
    }
}
