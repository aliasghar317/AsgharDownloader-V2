package com.asghar.downloader.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedLinkParserTest {
    @Test fun extractsSocialLinksFromSharedText() {
        assertEquals("https://youtu.be/abc?si=xyz", SharedLinkParser.extract("Watch this https://youtu.be/abc?si=xyz"))
        assertEquals("https://www.facebook.com/watch/?v=123", SharedLinkParser.extract("Video: https://www.facebook.com/watch/?v=123\n"))
        assertEquals("https://vm.tiktok.com/abc/", SharedLinkParser.extract("Fun video https://vm.tiktok.com/abc/"))
        assertEquals("https://www.instagram.com/reel/abc/", SharedLinkParser.extract("Check this out (https://www.instagram.com/reel/abc/)."))
    }

    @Test fun ignoresInvalidAndNonHttpContent() {
        assertNull(SharedLinkParser.extract(null))
        assertNull(SharedLinkParser.extract("no link here"))
        assertNull(SharedLinkParser.extract("content://other-app/private"))
        assertNull(SharedLinkParser.extract("https://user@example.com/x"))
        assertEquals("https://example.com/good", SharedLinkParser.extract("https://bad_host/x https://example.com/good"))
    }
}
