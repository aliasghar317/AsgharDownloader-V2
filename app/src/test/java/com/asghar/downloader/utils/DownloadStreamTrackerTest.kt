package com.asghar.downloader.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DownloadStreamTrackerTest {
    @Test fun combinedExactTotalIsNotCountedTwice() {
        val tracker = DownloadStreamTracker(0, emptyList()).apply { isMultiStream = true; exactTotal = 20_000_000 }
        tracker.update("video.mp4.part", 9_000_000, 12_000_000)
        assertEquals(20_000_000L, tracker.total)
        tracker.update("audio.m4a.part", 1_000_000, 8_000_000)
        assertEquals(10_000_000L, tracker.downloaded)
        assertEquals(20_000_000L, tracker.total)
    }

    @Test fun unknownSecondStreamDoesNotInventTotal() {
        val tracker = DownloadStreamTracker(0, emptyList()).apply { isMultiStream = true }
        tracker.update("video.part", 9_000_000, 12_000_000)
        assertEquals(0L, tracker.total)
        tracker.update("audio.part", 1_000_000, 0)
        assertEquals(0L, tracker.total)
        tracker.update("audio.part", 1_000_000, 8_000_000)
        assertEquals(20_000_000L, tracker.total)
    }

    @Test fun totalCorrectionsAreAllowedAndImpossibleTotalsAreUnknown() {
        val tracker = DownloadStreamTracker(0, emptyList())
        tracker.update("one.part", 9_000_000, 12_000_000)
        assertEquals(12_000_000L, tracker.total)
        tracker.update("one.part", 9_000_000, 21_000_000)
        assertEquals(21_000_000L, tracker.total)
        tracker.update("one.part", 10_000_000, 8_000_000)
        assertEquals(0L, tracker.total)
    }

    @Test fun estimatesAreSeparateAndMultiStreamWaitsForBothSizes() {
        val tracker = DownloadStreamTracker(0, emptyList()).apply { isMultiStream = true }
        tracker.update("video.part", 100, 0, 1000)
        assertEquals(0L, tracker.total)
        assertEquals(0L, tracker.estimate)
        tracker.update("audio.part", 20, 300, 0)
        assertEquals(0L, tracker.total)
        assertEquals(1300L, tracker.estimate)
        tracker.update("video.part", 100, 900, 1000)
        assertEquals(1200L, tracker.total)
    }

    @Test fun invalidOrExceededEstimateIsNotShown() {
        val tracker = DownloadStreamTracker(0, emptyList())
        tracker.estimatedTotal = 100
        tracker.update("video.part", 110, 0, 100)
        assertEquals(0L, tracker.estimate)
        tracker.estimatedTotal = 200
        assertEquals(200L, tracker.estimate)
    }

    @Test fun resumeDoesNotCountPartialFileTwice() {
        val file = File.createTempFile("progress", ".part")
        try {
            file.writeBytes(ByteArray(10))
            val tracker = DownloadStreamTracker(10, listOf(file))
            assertFalse(tracker.hasNewBytes(file.name, 10))
            assertTrue(tracker.hasNewBytes(file.name, 11))
            tracker.update(file.name, 10, 20)
            tracker.update(file.name.removeSuffix(".part"), 11, 20)
            assertEquals(11L, tracker.downloaded)
            assertEquals(20L, tracker.total)
        } finally { file.delete() }
    }
}
