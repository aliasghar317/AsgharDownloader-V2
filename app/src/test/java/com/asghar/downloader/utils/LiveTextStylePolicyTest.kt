package com.asghar.downloader.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveTextStylePolicyTest {
    @Test fun missingValuesKeepOriginalLayout() {
        val style = LiveTextStylePolicy.resolve(null, null, null)
        assertNull(style.sizeSp)
        assertEquals(0f, style.offsetXDp, 0f)
        assertEquals(0f, style.offsetYDp, 0f)
    }

    @Test fun validValuesIncludeBothDirections() {
        val style = LiveTextStylePolicy.resolve(18f, -4f, 6f)
        assertEquals(18f, style.sizeSp!!, 0f)
        assertEquals(-4f, style.offsetXDp, 0f)
        assertEquals(6f, style.offsetYDp, 0f)
    }

    @Test fun unsafeAndNonFiniteValuesAreIgnored() {
        val style = LiveTextStylePolicy.resolve(200f, Float.NaN, -100f)
        assertNull(style.sizeSp)
        assertEquals(0f, style.offsetXDp, 0f)
        assertEquals(0f, style.offsetYDp, 0f)
        assertNull(LiveTextStylePolicy.resolve(Float.POSITIVE_INFINITY, null, null).sizeSp)
    }
}
