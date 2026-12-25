package com.asghar.downloader.utils

import org.junit.Assert.*
import org.junit.Test

class VideoQualityPolicyTest {
    @Test fun fallbackIsDescendingAndNeverExceedsSelection() {
        assertEquals(listOf(1080, 720, 480, 360, 240, 144), VideoQualityPolicy.fallbackHeights("1080p"))
        assertEquals(listOf(720, 480, 360, 240, 144), VideoQualityPolicy.fallbackHeights("720p"))
        assertTrue(VideoQualityPolicy.acceptsFallback("720p", 480))
        assertFalse(VideoQualityPolicy.acceptsFallback("720p", 1080))
        assertFalse(VideoQualityPolicy.acceptsFallback("720p", null))
    }
    @Test fun facebookUsesActualShortEdgeForReels() {
        assertEquals(720, VideoQualityPolicy.facebookResolution(720, 1280))
        assertEquals(720, VideoQualityPolicy.facebookResolution(1280, 720))
        assertEquals(480, VideoQualityPolicy.facebookResolution(480, 854))
        assertTrue(VideoQualityPolicy.acceptsFallback("720p", VideoQualityPolicy.facebookResolution(480, 854)))
        assertFalse(VideoQualityPolicy.acceptsFallback("480p", VideoQualityPolicy.facebookResolution(720, 1280)))
        assertNull(VideoQualityPolicy.facebookResolution(null, 1280))
        assertNull(VideoQualityPolicy.facebookResolution(0, 1280))
    }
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
