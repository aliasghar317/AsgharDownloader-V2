package com.asghar.downloader.utils

import org.junit.Assert.*
import org.junit.Test

class ClipboardVideoLinkParserTest {
    @Test fun extractsVideoStyleLinksFromTheFourRequestedPlatforms() {
        val links = listOf(
            "https://youtu.be/abc?si=xyz", "https://www.youtube.com/watch?v=abc123",
            "https://youtube.com/shorts/abc", "https://m.youtube.com/live/abc",
            "https://fb.watch/abc/", "https://www.facebook.com/watch/?v=123",
            "https://www.facebook.com/share/v/abc/", "https://m.facebook.com/reel/123/",
            "https://vm.tiktok.com/Zabc/", "https://www.tiktok.com/@user/video/123",
            "https://www.tiktok.com/t/Zabc/", "https://www.instagram.com/reel/abc/",
            "https://instagram.com/p/abc/", "https://instagram.com/tv/abc/"
        )
        links.forEach { assertEquals(it, ClipboardVideoLinkParser.extract("Video: $it")) }
    }

    @Test fun rejectsTextProfilesSpoofedHostsAndInvalidUris() {
        listOf(null, "plain text only", "content://private/file", "https://example.com/movie.mp4",
            "https://youtube.com/@user", "https://www.youtube.com/watch?v=", "https://instagram.com/user/",
            "https://tiktok.com/@user", "https://facebook.com/user", "https://facebook.com.evil.example/reel/123",
            "https://youtube.com@evil.example/watch?v=123", "https://user@youtube.com/watch?v=123",
            "https://www.instagram.com.evil.example/reel/123").forEach {
            assertNull("Should not paste: $it", ClipboardVideoLinkParser.extract(it))
        }
    }

    @Test fun skipsAnUnrelatedFirstUrlAndRemovesCommonPunctuation() {
        assertEquals("https://www.instagram.com/reel/abc/", ClipboardVideoLinkParser.extract(
            "Website https://example.com and video (https://www.instagram.com/reel/abc/)."))
        assertNull(ClipboardVideoLinkParser.extract("a".repeat(32_769) + " https://youtu.be/abc"))
    }
}
