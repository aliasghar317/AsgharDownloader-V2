package com.asghar.downloader.utils

import org.junit.Assert.*
import org.junit.Test

class YoutubeV3CookiePolicyTest {
    @Test fun v3FastAndFullRoutesMatchTheTestedBuild() {
        assertEquals("youtube:player_client=tv_samsung;player_skip=configs,initial_data", YoutubeV3CookiePolicy.args(""))
        assertEquals("youtube:player_client=web,tv_samsung;player_skip=initial_data", YoutubeV3CookiePolicy.args(":recovery"))
        assertEquals("tv_samsung", YoutubeV3CookiePolicy.client("custom"))
        assertEquals("web,tv_samsung", YoutubeV3CookiePolicy.client("custom:recovery"))
    }
    @Test fun fullRouteStartsOnlyAfterFastWindowWithoutBytes() {
        assertFalse(YoutubeV3CookiePolicy.shouldStartFull("", 119_999L, false))
        assertTrue(YoutubeV3CookiePolicy.shouldStartFull("", 120_000L, false))
        assertFalse(YoutubeV3CookiePolicy.shouldStartFull("", 120_000L, true))
        assertFalse(YoutubeV3CookiePolicy.shouldStartFull(":recovery", 120_000L, false))
    }
    @Test fun watchdogNeverExceedsV3OrRemainingCookieWindow() {
        assertEquals(120_000L, YoutubeV3CookiePolicy.timeoutMs("", 120_000L))
        assertEquals(60_000L, YoutubeV3CookiePolicy.timeoutMs(":recovery", 60_000L))
        assertEquals(7_000L, YoutubeV3CookiePolicy.timeoutMs(":recovery", 7_000L))
        assertEquals(1L, YoutubeV3CookiePolicy.timeoutMs("", 0L))
    }
}
