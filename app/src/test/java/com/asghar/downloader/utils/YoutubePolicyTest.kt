package com.asghar.downloader.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubePolicyTest {
    private val refusal = "ERROR: [youtube] -Ecn2pbTcFU: This video is unavailable. Error code: 152 - 18"

    @Test fun exactRefusalIsRetryableButNotCookieRotation() {
        assertTrue(youtubePlayerRefusal(refusal))
        assertTrue(youtubePlayerRefusal("Error code: 152–18"))
        assertEquals(YoutubeErrorCode.UNAVAILABLE, classifyYoutubeError(refusal))
        assertTrue(retryableCookieUnavailable(refusal))
        val message = youtubeFailureMessage(YoutubeErrorCode.UNAVAILABLE, refusal, vpn = true)
        assertEquals("-Ecn2pbTcFU: This video is unavailable. Error code: 152 - 18", message.details)
        assertTrue(message.action.contains("does not by itself mean your cookies expired"))
        assertFalse(message.action.contains("import fresh cookies"))
        val combined = "$refusal\nERROR: [youtube] No video formats found"
        assertEquals(YoutubeErrorCode.UNAVAILABLE, classifyYoutubeError(combined))
        assertEquals("-Ecn2pbTcFU: This video is unavailable. Error code: 152 - 18", sanitizeYoutubeError(combined))
    }

    @Test fun exactRefusalBypassesEmbeddedAndUsesTwoDistinctTvClients() {
        assertEquals(YoutubeCookieRoutes.TV_SUFFIX, YoutubeCookieRoutes.retrySuffix("", YoutubeErrorCode.UNAVAILABLE, refusal))
        assertEquals(YoutubeCookieRoutes.TV_SUFFIX, YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.RECOVERY_SUFFIX, YoutubeErrorCode.UNAVAILABLE, refusal))
        assertEquals(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.TV_SUFFIX, YoutubeErrorCode.UNAVAILABLE, refusal))
        assertNull(YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeErrorCode.UNAVAILABLE, refusal))
        assertEquals("tv_downgraded", YoutubeCookieRoutes.client(YoutubeCookieRoutes.TV_SUFFIX))
        assertEquals("tv_samsung", YoutubeCookieRoutes.client(YoutubeCookieRoutes.SAMSUNG_SUFFIX))
        assertTrue(YoutubeCookieRoutes.args(YoutubeCookieRoutes.SAMSUNG_SUFFIX).contains("player_client=tv_samsung"))
        assertTrue(YoutubeCookieRoutes.args(YoutubeCookieRoutes.SAMSUNG_SUFFIX).contains("webpage_skip=player_response"))
    }

    @Test fun missingFormatsCanTryBothTvClients() {
        val raw = "Requested format is not available. Use --list-formats"
        assertEquals(YoutubeErrorCode.FORMATS_UNAVAILABLE, classifyYoutubeError(raw))
        assertEquals(YoutubeCookieRoutes.TV_SUFFIX, YoutubeCookieRoutes.retrySuffix("", YoutubeErrorCode.FORMATS_UNAVAILABLE, raw))
        assertEquals(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.TV_SUFFIX, YoutubeErrorCode.FORMATS_UNAVAILABLE, raw))
        assertNull(YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeErrorCode.FORMATS_UNAVAILABLE, raw))
    }

    @Test fun confirmedRemovalAndCookieRotationStayTerminal() {
        assertFalse(retryableCookieUnavailable("Video has been removed by the uploader"))
        assertFalse(retryableCookieUnavailable("HTTP Error 404: Not Found"))
        assertNull(YoutubeCookieRoutes.retrySuffix("", YoutubeErrorCode.UNAVAILABLE, "Video has been removed by the uploader"))
        assertNull(YoutubeCookieRoutes.retrySuffix("", YoutubeErrorCode.COOKIES_ROTATED, "cookies are no longer valid"))
        assertEquals(YoutubeErrorCode.COOKIES_ROTATED, classifyYoutubeError("cookies are no longer valid"))
    }

    @Test fun rowPutsTheActualDiagnosticFirstAndKeepsTheAction() {
        val stored = "Video unavailable\nAction: Try another VPN.\nDetails: -Ecn2pbTcFU: This video is unavailable. Error code: 152 - 18"
        val row = DownloadStatusText.forRow(stored)
        assertTrue(row.startsWith("-Ecn2pbTcFU: This video is unavailable. Error code: 152 - 18"))
        assertTrue(row.contains("Action: Try another VPN."))
        assertFalse(row.contains('\n'))
        assertEquals("Preparing video streams; please wait...", DownloadStatusText.forRow("Preparing video streams; please wait..."))
        assertEquals("Network error • Action: Retry.", DownloadStatusText.forRow("Network error\nAction: Retry.\nDetails: No additional error details were provided."))
        assertEquals("First line second line • Action: Retry later.", DownloadStatusText.forRow("Video unavailable\nDetails: First line\nsecond line\nAction: Retry\nlater."))
        assertEquals("Specific error", DownloadStatusText.forRow("Video unavailable\nDetails: Specific error\nAction: No additional error details were provided."))
        assertEquals("Network error • Action: Retry.", DownloadStatusText.forRow("Network error\nDetails:\nAction: Retry."))
    }

    @Test fun anonymousPolicyAndSanitizationRemainSeparate() {
        assertTrue(isYoutubeUrl("https://www.youtube.com/watch?v=-Ecn2pbTcFU"))
        assertTrue(isYoutubeUrl("https://youtu.be/-Ecn2pbTcFU"))
        assertFalse(isYoutubeUrl("https://youtube.com.example.org/watch?v=-Ecn2pbTcFU"))
        assertFalse(isYoutubeUrl("https://www.facebook.com/video/123"))
        assertEquals("-Ecn2pbTcFU: This video is unavailable. Error code: 152 - 18", sanitizeYoutubeError(refusal))
        assertEquals("token=[redacted]", sanitizeYoutubeError("ERROR: token=secret"))
        assertEquals("https://example.com/video?[redacted]", sanitizeYoutubeError("ERROR: https://example.com/video?token=secret"))
        assertFalse(youtubeFailureMessage(YoutubeErrorCode.UNAVAILABLE, refusal, vpn = false).action.contains("cookies expired"))
        assertNull(YoutubeCookieRoutes.retrySuffix("", YoutubeErrorCode.HTTP_403, "HTTP Error 403: Forbidden"))
    }
}
