package com.asghar.downloader.utils

import org.junit.Assert.*
import org.junit.Test

class VideoQualityPolicyTest {
    @Test fun onlyTheSelectedKnownHeightPasses() {
        for ((quality, height) in listOf("4k" to 2160, "1080p" to 1080, "720p" to 720,
                "480p" to 480, "360p" to 360, "240p" to 240)) {
            assertTrue(VideoQualityPolicy.matches(quality, height))
            assertFalse(VideoQualityPolicy.matches(quality, height + 1))
            assertFalse(VideoQualityPolicy.matches(quality, null))
        }
        assertFalse(VideoQualityPolicy.matches("mp3", 720))
        assertFalse(VideoQualityPolicy.matches("unknown", 720))
    }
}
