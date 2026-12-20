package com.asghar.downloader.utils

import org.junit.Assert.*
import org.junit.Test

class FacebookProgressMetadataTest {
    @Test fun exactSingleAndTitleWithSeparator() {
        val info = FacebookProgressMetadata.parse("ASGHAR_FB_INFO:9000000|8000000|NA|NA|NA|NA|NA|NA|NA|NA|NA|https://example.invalid/t|Title | part")!!
        assertFalse(info.multi)
        assertEquals(9000000L, info.exactTotal)
        assertEquals(0L, info.estimatedTotal)
        assertEquals("Title | part", info.title)
    }
    @Test fun unknownOrEstimatedTotalsAreNeverPretendedExact() {
        val single = FacebookProgressMetadata.parse("ASGHAR_FB_INFO:NA|9000000|NA|NA|NA|NA|NA|NA|NA|NA|NA|NA|Test")!!
        assertEquals(0L, single.exactTotal)
        assertEquals(9000000L, single.estimatedTotal)
        val multi = FacebookProgressMetadata.parse("ASGHAR_FB_INFO:NA|NA|7000000|NA|NA|2000000|audio|NA|NA|NA|NA|NA|Test")!!
        assertTrue(multi.multi)
        assertEquals(0L, multi.exactTotal)
        assertEquals(9000000L, multi.estimatedTotal)
        val incomplete = FacebookProgressMetadata.parse("ASGHAR_FB_INFO:NA|NA|7000000|NA|NA|NA|audio|NA|NA|NA|NA|NA|Test")!!
        assertTrue(incomplete.multi)
        assertEquals(0L, incomplete.exactTotal)
        assertEquals(0L, incomplete.estimatedTotal)
        assertNull(FacebookProgressMetadata.parse("ASGHAR_FB_INFO:malformed"))
    }
    @Test fun bitrateAndDurationCanSupplyClearlyEstimatedTotal() {
        val single = FacebookProgressMetadata.parse("ASGHAR_FB_INFO:NA|NA|NA|NA|NA|NA|NA|60|800|NA|NA|NA|Test")!!
        assertEquals(6000000L, single.estimatedTotal)
        val both = FacebookProgressMetadata.parse("ASGHAR_FB_INFO:NA|NA|NA|NA|NA|NA|audio|60|NA|800|128|NA|Test")!!
        assertEquals(6960000L, both.estimatedTotal)
        val missingAudio = FacebookProgressMetadata.parse("ASGHAR_FB_INFO:NA|NA|NA|NA|NA|NA|audio|60|NA|800|NA|NA|Test")!!
        assertEquals(0L, missingAudio.estimatedTotal)
    }
    @Test fun exactMergedStreamsAndOverflow() {
        val info = FacebookProgressMetadata.parse("ASGHAR_FB_INFO:NA|NA|7000000|NA|2000000|NA|audio|NA|NA|NA|NA|NA|Test")!!
        assertTrue(info.multi)
        assertEquals(9000000L, info.exactTotal)
        val overflow = FacebookProgressMetadata.parse("ASGHAR_FB_INFO:NA|NA|9223372036854775807|NA|100|NA|audio|NA|NA|NA|NA|NA|Test")!!
        assertEquals(0L, overflow.exactTotal)
    }
}
