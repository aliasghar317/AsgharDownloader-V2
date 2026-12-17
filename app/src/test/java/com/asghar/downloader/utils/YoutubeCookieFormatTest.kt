package com.asghar.downloader.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubeCookieFormatTest {
    private val login = ".youtube.com\tTRUE\t/\tTRUE\t2100000000\tLOGIN_INFO\tsynthetic-login"
    private val sid = "#HttpOnly_.youtube.com\tTRUE\t/\tTRUE\t2100000000\tSAPISID\tsynthetic-api"

    @Test fun importNormalizesNetscapeAndPreservesTheLoginPair() {
        val imported = "# Netscape HTTP Cookie File\r\n$sid\r\n$login\r\n"
        val result = YoutubeCookieFormat.validate(imported, nowSeconds = 1_800_000_000)
        assertEquals(CookieState.OK, result.state)
        assertTrue(result.usable)
        assertTrue(result.signedIn)
        assertEquals(2, result.cookieCount)
        assertTrue(result.normalized.contains(sid))
        assertTrue(result.normalized.contains(login))
        assertTrue(result.normalized.startsWith("# Netscape HTTP Cookie File\n"))
    }

    @Test fun exportIdIgnoresOrderAndCommentsButNotValues() {
        val first = YoutubeCookieFormat.validate("# Netscape HTTP Cookie File\n$sid\n$login", 1_800_000_000)
        val reordered = YoutubeCookieFormat.validate("# new comment\n$login\n$sid", 1_800_000_000)
        val changed = YoutubeCookieFormat.validate("# comment\n${sid.replace("synthetic-api", "other-api")}\n$login", 1_800_000_000)
        assertEquals(YoutubeCookieFormat.fingerprint(first.normalized), YoutubeCookieFormat.fingerprint(reordered.normalized))
        assertNotEquals(YoutubeCookieFormat.fingerprint(first.normalized), YoutubeCookieFormat.fingerprint(changed.normalized))
    }

    @Test fun invalidJsonIsRejectedAndExpiredCookiesAreNotSignedIn() {
        val json = YoutubeCookieFormat.validate("[{\"domain\":\"youtube.com\"}]")
        assertEquals(CookieState.BAD_FORMAT, json.state)
        assertTrue(json.json)
        assertFalse(json.usable)
        val expired = YoutubeCookieFormat.validate(login.replace("2100000000", "1"), 1_800_000_000)
        assertEquals(CookieState.ALL_EXPIRED, expired.state)
        assertFalse(expired.signedIn)
    }
}
