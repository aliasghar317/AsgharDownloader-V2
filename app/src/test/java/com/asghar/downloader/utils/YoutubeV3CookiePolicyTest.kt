package com.asghar.downloader.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class YoutubeV3CookiePolicyTest {
    @Test fun samsungIsTheOnlyCookieClientEvenForOldSavedRoutes() {
        val expected = "youtube:player_client=tv_samsung;player_skip=configs,initial_data"
        assertEquals(expected, YoutubeV3CookiePolicy.args(""))
        assertEquals(expected, YoutubeV3CookiePolicy.args(":recovery"))
        assertEquals("tv_samsung", YoutubeV3CookiePolicy.client("custom:recovery"))
    }
    @Test fun samsungHasAtMostTwoMinutes() {
        assertEquals(120_000L, YoutubeV3CookiePolicy.timeoutMs("", 120_000L))
        assertEquals(7_000L, YoutubeV3CookiePolicy.timeoutMs("", 7_000L))
        assertEquals(1L, YoutubeV3CookiePolicy.timeoutMs("", 0L))
    }
}
