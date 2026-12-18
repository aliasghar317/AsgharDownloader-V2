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
        assertTrue(message.action.contains("Try another VPN/connection"))
        assertFalse(message.action.contains("cookies expired"))
        assertFalse(message.action.contains("import fresh cookies"))
        val combined = "$refusal\nERROR: [youtube] No video formats found"
        assertEquals(YoutubeErrorCode.UNAVAILABLE, classifyYoutubeError(combined))
        assertEquals("-Ecn2pbTcFU: This video is unavailable. Error code: 152 - 18", sanitizeYoutubeError(combined))
        assertEquals(YoutubeErrorCode.UNAVAILABLE, classifyYoutubeError("ASGHAR_TIMEOUT\n$refusal"))
        assertTrue(sanitizeYoutubeError("ASGHAR_TIMEOUT\n$refusal").contains("152 - 18"))
        assertTrue(sanitizeYoutubeError("ASGHAR_TIMEOUT\n$refusal\nASGHAR_STAGE:YouTube JavaScript challenge").contains("152 - 18"))
        assertEquals(YoutubeErrorCode.UNAVAILABLE, classifyYoutubeError("WARNING: cookies are no longer valid\n$refusal"))
    }

    @Test fun exactRefusalRetriesTokenFreeTvAndBypassesEmbedded() {
        assertEquals("tv_downgraded", YoutubeCookieRoutes.client(""))
        assertTrue(YoutubeCookieRoutes.args("").contains("player_client=tv_downgraded"))
        assertEquals("tv_downgraded", YoutubeCookieRoutes.client(YoutubeCookieRoutes.TV_SUFFIX))
        assertTrue(YoutubeCookieRoutes.args(YoutubeCookieRoutes.TV_SUFFIX).contains("player_client=tv_downgraded"))
        assertEquals(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeCookieRoutes.retrySuffix("", YoutubeErrorCode.UNAVAILABLE, refusal))
        assertEquals(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.RECOVERY_SUFFIX, YoutubeErrorCode.UNAVAILABLE, refusal))
        assertEquals(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.TV_SUFFIX, YoutubeErrorCode.UNAVAILABLE, refusal))
        assertEquals(YoutubeCookieRoutes.STANDARD_TV_SUFFIX, YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeErrorCode.UNAVAILABLE, refusal))
        assertEquals(YoutubeCookieRoutes.WEB_SUFFIX, YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.STANDARD_TV_SUFFIX, YoutubeErrorCode.UNAVAILABLE, refusal))
        assertNull(YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.WEB_SUFFIX, YoutubeErrorCode.UNAVAILABLE, refusal))
        assertEquals("tv_samsung", YoutubeCookieRoutes.client(YoutubeCookieRoutes.SAMSUNG_SUFFIX))
        assertEquals("tv", YoutubeCookieRoutes.client(YoutubeCookieRoutes.STANDARD_TV_SUFFIX))
        assertEquals("web", YoutubeCookieRoutes.client(YoutubeCookieRoutes.WEB_SUFFIX))
        assertEquals(YoutubeCookieRoutes.TV_SUFFIX, YoutubeCookieRoutes.legacySuffix(YoutubeCookieRoutes.TV_SUFFIX))
        assertEquals(YoutubeCookieRoutes.WEB_SUFFIX, YoutubeCookieRoutes.legacySuffix(YoutubeCookieRoutes.WEB_SUFFIX))
        assertEquals("", YoutubeCookieRoutes.legacySuffix("unknown"))
        assertTrue(YoutubeCookieRoutes.args(YoutubeCookieRoutes.SAMSUNG_SUFFIX).contains("player_client=tv_samsung"))
        assertTrue(YoutubeCookieRoutes.args(YoutubeCookieRoutes.SAMSUNG_SUFFIX).contains("webpage_skip=player_response"))
    }

    @Test fun missingFormatsCanTryDistinctTvClientsBeforeWeb() {
        val raw = "Requested format is not available. Use --list-formats"
        assertEquals(YoutubeErrorCode.FORMATS_UNAVAILABLE, classifyYoutubeError(raw))
        assertEquals(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeCookieRoutes.retrySuffix("", YoutubeErrorCode.FORMATS_UNAVAILABLE, raw))
        assertEquals(YoutubeCookieRoutes.STANDARD_TV_SUFFIX, YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeErrorCode.FORMATS_UNAVAILABLE, raw))
        assertEquals(YoutubeCookieRoutes.WEB_SUFFIX, YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.STANDARD_TV_SUFFIX, YoutubeErrorCode.FORMATS_UNAVAILABLE, raw))
        assertNull(YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.WEB_SUFFIX, YoutubeErrorCode.FORMATS_UNAVAILABLE, raw))
    }

    @Test fun confirmedRemovalIsTerminalButSingleRotationCanRetry() {
        assertFalse(retryableCookieUnavailable("Video has been removed by the uploader"))
        assertFalse(retryableCookieUnavailable("HTTP Error 404: Not Found"))
        assertNull(YoutubeCookieRoutes.retrySuffix("", YoutubeErrorCode.UNAVAILABLE, "Video has been removed by the uploader"))
        assertEquals(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeCookieRoutes.retrySuffix("", YoutubeErrorCode.COOKIES_ROTATED, "cookies are no longer valid"))
        assertEquals(YoutubeCookieRoutes.WEB_SUFFIX, YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeErrorCode.COOKIES_ROTATED, "cookies are no longer valid"))
        assertNull(YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.WEB_SUFFIX, YoutubeErrorCode.COOKIES_ROTATED, "cookies are no longer valid"))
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

    @Test fun cookieWarningNeverHidesAConcreteFailure() {
        val warning = "WARNING: [youtube] The provided YouTube account cookies are no longer valid. They have likely been rotated in the browser as a security measure."
        assertTrue(youtubeDiagnosticRank("ERROR: HTTP Error 403: Forbidden") < youtubeDiagnosticRank("ERROR: Requested format is not available"))
        assertTrue(youtubeDiagnosticRank("ERROR: Requested format is not available") < youtubeDiagnosticRank(warning))
        assertTrue(youtubeDiagnosticRank("ERROR: Age-restricted video") < youtubeDiagnosticRank("ERROR: Sign in to confirm you're not a bot"))
        assertEquals(YoutubeErrorCode.HTTP_403, classifyYoutubeError("$warning\nERROR: HTTP Error 403: Forbidden"))
        assertEquals(YoutubeErrorCode.FORMATS_UNAVAILABLE, classifyYoutubeError("$warning\nERROR: Requested format is not available"))
        assertEquals(YoutubeErrorCode.NETWORK, classifyYoutubeError("$warning\nERROR: unable to download webpage: timed out"))
        assertEquals(YoutubeErrorCode.BOT_CHECK, classifyYoutubeError("$warning\nERROR: Sign in to confirm you're not a bot"))
        assertEquals("HTTP Error 403: Forbidden", sanitizeYoutubeError("$warning\nERROR: HTTP Error 403: Forbidden\nERROR: No video formats found"))
        assertEquals("yt-dlp reported that the YouTube login cookie was cleared during the request.", sanitizeYoutubeError(warning))
        assertEquals(YoutubeErrorCode.OTHER, classifyYoutubeError("This does not by itself mean your cookies expired."))
        val message = youtubeFailureMessage(YoutubeErrorCode.COOKIES_ROTATED, warning, vpn = true)
        assertFalse(message.title.contains("expired"))
        assertFalse(message.action.contains("expired"))
    }

    @Test fun anonymousFallbackWaitsForTheCookieWindowOnlyOnVpn() {
        assertFalse(YoutubeCookieRoutes.shouldTryAnonymousAfterCookies(true, YoutubeCookieSource.DEFAULT, false, false))
        assertFalse(YoutubeCookieRoutes.shouldTryAnonymousAfterCookies(true, YoutubeCookieSource.DEFAULT, false, false, 10_000L))
        assertTrue(YoutubeCookieRoutes.shouldTryAnonymousAfterCookies(true, YoutubeCookieSource.DEFAULT, false, false, 120_000L))
        assertTrue(YoutubeCookieRoutes.shouldTryAnonymousAfterCookies(true, YoutubeCookieSource.CUSTOM, false, false, 120_000L))
        assertFalse(YoutubeCookieRoutes.shouldTryAnonymousAfterCookies(false, YoutubeCookieSource.CUSTOM, false, false, 120_000L))
        assertFalse(YoutubeCookieRoutes.shouldTryAnonymousAfterCookies(true, YoutubeCookieSource.NONE, false, false, 120_000L))
        assertFalse(YoutubeCookieRoutes.shouldTryAnonymousAfterCookies(true, YoutubeCookieSource.DEFAULT, true, false, 120_000L))
        assertTrue(YoutubeCookieRoutes.shouldTryAnonymousAfterCookies(true, YoutubeCookieSource.DEFAULT, false, true, 120_000L))
        assertTrue(YoutubeCookieRoutes.args("").contains("player_skip=configs,initial_data"))
        assertFalse(YoutubeCookieRoutes.args("").contains("player_skip=configs,webpage,initial_data"))
        assertTrue(YoutubeCookieRoutes.args(YoutubeCookieRoutes.RECOVERY_SUFFIX).contains("player_skip=configs,initial_data"))
    }

    @Test fun directBotErrorsNeverRecommendCookies() {
        val raw = "ERROR: [youtube] abc: Sign in to confirm you're not a bot. Use --cookies-from-browser or --cookies for the authentication. See https://example.invalid/faq"
        val message = youtubeFailureMessage(YoutubeErrorCode.BOT_CHECK, raw, vpn = false)
        assertEquals("YouTube is asking for verification on this connection.", message.details)
        assertEquals("Retry or try another connection.", message.action)
        assertFalse(message.render().contains("--cookies"))
        val refusalWithAdvice = sanitizeYoutubeError("ERROR: [youtube] 152 - 18. Use --cookies for authentication.")
        assertTrue(refusalWithAdvice.contains("152 - 18"))
        assertFalse(refusalWithAdvice.contains("--cookies"))
        assertFalse(refusalWithAdvice.contains("ERROR:"))
        val old = "YouTube verification required\nAction: Retry or try another connection. Cookies are not used without a VPN.\nDetails: $raw"
        val row = DownloadStatusText.forRow(old)
        assertEquals("YouTube is asking for verification on this connection. • Action: Retry or try another connection.", row)
        val facebook = "Facebook download failed\nDetails: ERROR: [facebook] Sign in to confirm you're not a bot. Use --cookies for authentication."
        assertTrue(DownloadStatusText.forRow(facebook).contains("--cookies"))
    }

    @Test fun liveStagesIdentifyTheActualWorkInsteadOfGenericPreparation() {
        assertEquals("YouTube player API", youtubeStage("[youtube] abc: Downloading web embedded player API JSON"))
        assertEquals("YouTube player script", youtubeStage("[youtube] abc: Downloading player 12345678-main"))
        assertEquals("YouTube JavaScript challenge", youtubeStage("ASGHAR_JS_START"))
        assertEquals("YouTube extraction", youtubeStage("ASGHAR_JS_END"))
        assertEquals("video stream", youtubeStage("[download] Destination: video.mp4"))
    }

    @Test fun oldCookieExpiryWordingIsNotDisplayedOnFailedRows() {
        val stored = "Video unavailable\nAction: Try another VPN/connection or retry later; this does not by itself mean your cookies expired.\nDetails: HTTP Error 403: Forbidden"
        val row = DownloadStatusText.forRow(stored)
        assertTrue(row.startsWith("HTTP Error 403: Forbidden"))
        assertTrue(row.contains("Try another VPN/connection"))
        assertFalse(row.contains("cookies expired"))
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
        assertEquals(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeCookieRoutes.retrySuffix("", YoutubeErrorCode.HTTP_403, "HTTP Error 403: Forbidden"))
        assertEquals(YoutubeCookieRoutes.WEB_SUFFIX, YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeErrorCode.HTTP_403, "HTTP Error 403: Forbidden"))
        assertFalse(youtubeFailureMessage(YoutubeErrorCode.HTTP_403, "HTTP Error 403", vpn = true).action.contains("cookies expired"))
        assertTrue(youtubeFailureMessage(YoutubeErrorCode.BOT_CHECK, "Sign in to confirm you're not a bot", vpn = true).action.contains("VPN IP"))
        assertEquals(YoutubeCookieRoutes.JSLESS_SUFFIX, YoutubeCookieRoutes.retrySuffix("", YoutubeErrorCode.NETWORK, "ASGHAR_TIMEOUT"))
        assertEquals(YoutubeCookieRoutes.SAMSUNG_SUFFIX, YoutubeCookieRoutes.retrySuffix(YoutubeCookieRoutes.JSLESS_SUFFIX, YoutubeErrorCode.NETWORK, "ASGHAR_TIMEOUT"))
    }
}
