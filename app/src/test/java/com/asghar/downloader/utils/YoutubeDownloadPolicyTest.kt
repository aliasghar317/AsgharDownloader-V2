package com.asghar.downloader.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubeDownloadPolicyTest {
    @Test fun vpnOffStartsFastAndAnonymousAndMissingCookiesStayDirect() {
        assertEquals("fast", YoutubeDownloadPolicy.mode(false, YoutubeCookieSource.NONE))
        assertEquals("fast", YoutubeDownloadPolicy.mode(true, YoutubeCookieSource.NONE))
        assertEquals("fast", YoutubeDownloadPolicy.mode(false, YoutubeCookieSource.DEFAULT))
        assertEquals("fast", YoutubeDownloadPolicy.mode(false, YoutubeCookieSource.CUSTOM))
        assertEquals(30_000L, YoutubeDownloadPolicy.timeoutMs(false, YoutubeCookieSource.NONE))
        assertEquals(70_000L, YoutubeDownloadPolicy.timeoutMs(true, YoutubeCookieSource.NONE))
        assertEquals(12, YoutubeDownloadPolicy.DIRECT_SOCKET_SECONDS)
        assertEquals(18_000L, YoutubeDownloadPolicy.DIRECT_JS_TIMEOUT_MS)
        assertFalse(YoutubeDownloadPolicy.retryCookie(false, YoutubeCookieSource.NONE, false, 0L,
            YoutubeErrorCode.BOT_CHECK, "Sign in to confirm you're not a bot"))
        assertFalse(YoutubeDownloadPolicy.retryCookie(false, YoutubeCookieSource.CUSTOM, false, 0L,
            YoutubeErrorCode.NETWORK, "timed out"))
        assertFalse(YoutubeDownloadPolicy.anonymousAfterCookies(false, YoutubeCookieSource.CUSTOM, false, false, 70_000L))
    }

    @Test fun v004AnonymousRecoveryRetriesBotNetworkAndJsWithoutCookies() {
        assertTrue(YoutubeDownloadPolicy.retryAnonymous(false, YoutubeCookieSource.NONE, false, false, false, YoutubeErrorCode.BOT_CHECK))
        assertTrue(YoutubeDownloadPolicy.retryAnonymous(false, YoutubeCookieSource.NONE, false, false, false, YoutubeErrorCode.NETWORK))
        assertTrue(YoutubeDownloadPolicy.retryAnonymous(false, YoutubeCookieSource.NONE, false, false, false, YoutubeErrorCode.JS_CHALLENGE))
        assertFalse(YoutubeDownloadPolicy.retryAnonymous(true, YoutubeCookieSource.NONE, false, false, false, YoutubeErrorCode.BOT_CHECK))
        assertFalse(YoutubeDownloadPolicy.retryAnonymous(false, YoutubeCookieSource.NONE, true, false, false, YoutubeErrorCode.BOT_CHECK))
        assertFalse(YoutubeDownloadPolicy.retryAnonymous(false, YoutubeCookieSource.NONE, false, true, false, YoutubeErrorCode.BOT_CHECK))
        assertFalse(YoutubeDownloadPolicy.retryAnonymous(false, YoutubeCookieSource.NONE, false, false, true, YoutubeErrorCode.BOT_CHECK))
        assertFalse(YoutubeDownloadPolicy.retryAnonymous(false, YoutubeCookieSource.DEFAULT, false, false, false, YoutubeErrorCode.BOT_CHECK))
        assertFalse(YoutubeDownloadPolicy.retryAnonymous(false, YoutubeCookieSource.NONE, false, false, false, YoutubeErrorCode.AGE_RESTRICTED))
        assertFalse(YoutubeDownloadPolicy.retryAnonymous(false, YoutubeCookieSource.NONE, false, false, false, YoutubeErrorCode.UNAVAILABLE))
    }

    @Test fun connectedVpnIsDetectedImmediatelyAndLateConnectionsHaveAFourSecondWindow() {
        assertEquals(4_000L, YoutubeDownloadPolicy.VPN_DETECTION_MS)
        assertEquals(250L, YoutubeDownloadPolicy.VPN_POLL_MS)
        assertFalse(YoutubeDownloadPolicy.probeDue(3_999L))
        assertTrue(YoutubeDownloadPolicy.probeDue(4_000L))
        assertEquals(4_000L, YoutubeDownloadPolicy.probeRemaining(0L))
        assertEquals(1L, YoutubeDownloadPolicy.probeRemaining(3_999L))
        assertEquals(0L, YoutubeDownloadPolicy.probeRemaining(4_000L))
        assertTrue(YoutubeDownloadPolicy.handoffToCookies(true, true, false))
        assertFalse(YoutubeDownloadPolicy.handoffToCookies(false, true, false))
        assertFalse(YoutubeDownloadPolicy.handoffToCookies(true, false, false))
        assertFalse(YoutubeDownloadPolicy.handoffToCookies(true, true, true))
        assertFalse(YoutubeDownloadPolicy.handoffToCookies(true, true, false, alreadyTried = true))
    }

    @Test fun vpnCookiesGetTwoMinutesAndNeverSwitchImmediately() {
        assertEquals("full", YoutubeDownloadPolicy.mode(true, YoutubeCookieSource.DEFAULT))
        assertEquals("full", YoutubeDownloadPolicy.mode(true, YoutubeCookieSource.CUSTOM))
        assertEquals(120_000L, YoutubeDownloadPolicy.timeoutMs(true, YoutubeCookieSource.DEFAULT))
        assertEquals(95_000L, YoutubeDownloadPolicy.timeoutMs(true, YoutubeCookieSource.CUSTOM, 25_000L))
        assertEquals(1L, YoutubeDownloadPolicy.timeoutMs(true, YoutubeCookieSource.DEFAULT, 120_000L))
        assertTrue(YoutubeDownloadPolicy.retryCookie(true, YoutubeCookieSource.DEFAULT, false, 0L,
            YoutubeErrorCode.BOT_CHECK, "Sign in to confirm you're not a bot"))
        assertTrue(YoutubeDownloadPolicy.retryCookie(true, YoutubeCookieSource.CUSTOM, false, 20_000L,
            YoutubeErrorCode.HTTP_403, "HTTP Error 403"))
        assertTrue(YoutubeDownloadPolicy.retryCookie(true, YoutubeCookieSource.CUSTOM, false, 10_000L,
            YoutubeErrorCode.RATE_LIMITED, "HTTP Error 429"))
        assertTrue(YoutubeDownloadPolicy.retryCookie(true, YoutubeCookieSource.CUSTOM, false, 10_000L,
            YoutubeErrorCode.OTHER, "Unspecified YouTube error"))
        assertFalse(YoutubeDownloadPolicy.retryCookie(true, YoutubeCookieSource.DEFAULT, true, 0L,
            YoutubeErrorCode.NETWORK, "timed out"))
        assertFalse(YoutubeDownloadPolicy.retryCookie(true, YoutubeCookieSource.DEFAULT, false, 120_000L,
            YoutubeErrorCode.NETWORK, "timed out"))
        assertFalse(YoutubeDownloadPolicy.retryCookie(true, YoutubeCookieSource.DEFAULT, false, 0L,
            YoutubeErrorCode.AGE_RESTRICTED, "Confirm your age"))
        assertFalse(YoutubeDownloadPolicy.retryCookie(true, YoutubeCookieSource.DEFAULT, false, 0L,
            YoutubeErrorCode.UNAVAILABLE, "Video has been removed by the uploader"))
        assertFalse(YoutubeDownloadPolicy.anonymousAfterCookies(true, YoutubeCookieSource.DEFAULT, false, false, 119_999L))
        assertTrue(YoutubeDownloadPolicy.anonymousAfterCookies(true, YoutubeCookieSource.DEFAULT, false, false, 120_000L))
        assertFalse(YoutubeDownloadPolicy.anonymousAfterCookies(true, YoutubeCookieSource.DEFAULT, true, false, 120_000L))
        assertTrue(YoutubeDownloadPolicy.anonymousAfterCookies(true, YoutubeCookieSource.DEFAULT, false, true, 120_000L))
        assertFalse(YoutubeDownloadPolicy.anonymousAfterCookies(true, YoutubeCookieSource.DEFAULT, false, true, 119_999L))
    }

    @Test fun cookieRetriesAreSpacedAndDisconnectMustBeStable() {
        assertEquals(2_000L, YoutubeDownloadPolicy.retryDelayMs(0L))
        assertEquals(10_000L, YoutubeDownloadPolicy.retryDelayMs(0L, YoutubeErrorCode.RATE_LIMITED))
        assertEquals(2_000L, YoutubeDownloadPolicy.retryDelayMs(115_000L))
        assertEquals(0L, YoutubeDownloadPolicy.retryDelayMs(120_000L))
        assertFalse(YoutubeDownloadPolicy.disconnectedFor(null, 10_000L))
        assertFalse(YoutubeDownloadPolicy.disconnectedFor(10_000L, 14_999L))
        assertTrue(YoutubeDownloadPolicy.disconnectedFor(10_000L, 15_000L))
    }
    @Test fun vpnAnonymousRetriesAreBoundedAndDirectUnaffected() {
        assertEquals(70_000L, YoutubeDownloadPolicy.timeoutMs(true, YoutubeCookieSource.NONE))
        assertEquals(1L, YoutubeDownloadPolicy.timeoutMs(true, YoutubeCookieSource.NONE, 0L, 70_000L))
        assertTrue(YoutubeDownloadPolicy.retryVpnAnonymous(true, YoutubeCookieSource.NONE, false, 69_999L, YoutubeErrorCode.NETWORK))
        assertFalse(YoutubeDownloadPolicy.retryVpnAnonymous(true, YoutubeCookieSource.NONE, false, 70_000L, YoutubeErrorCode.NETWORK))
        assertFalse(YoutubeDownloadPolicy.retryVpnAnonymous(false, YoutubeCookieSource.NONE, false, 0L, YoutubeErrorCode.NETWORK))
        assertFalse(YoutubeDownloadPolicy.retryVpnAnonymous(true, YoutubeCookieSource.NONE, true, 0L, YoutubeErrorCode.NETWORK))
        assertFalse(YoutubeDownloadPolicy.retryVpnAnonymous(true, YoutubeCookieSource.NONE, false, 0L, YoutubeErrorCode.AGE_RESTRICTED))
    }
}
