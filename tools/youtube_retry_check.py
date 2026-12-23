"""Offline regression checks for YouTube failures and immediate previews.

The app's Kotlin routing is inspected, and the bundled yt-dlp is used to verify
that the recovery client has no GVS token requirement. No YouTube request is made.
"""
import os
import re
import sys

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SOURCE = os.path.join(REPO_ROOT, "app", "src", "main", "java", "com", "asghar", "downloader")
ARCHIVE = os.path.join(REPO_ROOT, "app", "src", "main", "res", "raw", "ytdlp")
FAILURES = []


def check(name, condition, detail=""):
    if condition:
        print(f"  ok   {name}")
    else:
        print(f"  FAIL {name} {detail}")
        FAILURES.append(name)


def source(path):
    with open(os.path.join(SOURCE, path), encoding="utf-8") as handle:
        return handle.read()


def between(text, start, end):
    left = text.find(start)
    right = text.find(end, left + len(start)) if left >= 0 else -1
    return text[left:right] if left >= 0 and right >= 0 else ""


def main():
    service = source("services/DownloadService.kt")
    metadata = source("utils/LinkMetadataFetcher.kt")
    parser = source("utils/LinkParser.kt")
    policy = source("utils/YoutubePolicy.kt")
    execute = between(service, "private fun executeTask(", "private fun runPass(")
    run_pass = between(service, "private fun runPass(", "private fun smallThumbnail(")
    extractor = between(service, "private fun youtubeExtractorArgs(", "private fun versionSupportsVisionOs(")
    request = between(service, "private fun buildRequest(", "private fun extractRealDetail(")

    print("1) bot checks and pre-transfer network timeouts can retry; authenticated 403 has bounded routes and age is terminal")
    check("HTTP 403 is recognized without matching video IDs containing 403",
          r'\b403\b' in policy and 'text.contains("forbidden")' in policy)
    download_policy = source("utils/YoutubeDownloadPolicy.kt")
    check("v0.04 anonymous bot, network and JavaScript recovery is restored without cookies",
          'anonymousRoute = NO_COOKIES' in execute and 'anonymousRoute = if (attemptRoute' in execute and
          'val anonymousRetry = YoutubeDownloadPolicy.retryAnonymous' in execute and
          'anonymousRecoveryAttempted = true' in execute and 'value != null && isNoCookiesAttempt(value)' in execute and
          'YoutubeDownloadPolicy.retryCookie(activeVpn, source, f.transferStarted, elapsed, code, raw)' in execute)
    check("VPN cookie routes each get 120 seconds before anonymous fallback", 'COOKIE_WINDOW_MS = 120_000L' in download_policy and
          'COOKIE_RETRY_DELAY_MS = 2_000L' in download_policy and
          'shouldTryAnonymousAfterCookies(activeVpn, source, anonymousAttempted, f.transferStarted, elapsed)' in execute and
          'elapsedMs >= COOKIE_WINDOW_MS' in download_policy)
    check("VPN anonymous startup has a bounded 70-second window without changing VPN-off", 'VPN_ANONYMOUS_WINDOW_MS = 70_000L' in download_policy and
          'YoutubeDownloadPolicy.retryVpnAnonymous(activeVpn, source, f.transferStarted, anonymousElapsed(), code)' in execute and
          'else -> DIRECT_TIMEOUT_MS' in download_policy)
    check("age checks are excluded from bot retries", '!age && (explicitBot' in policy and
          'age -> YoutubeErrorCode.AGE_RESTRICTED' in policy)
    check("cookie retries are spaced and pause-aware", 'retry = true' in execute and 'waitForRetry(delay)' in execute and
          'Thread.sleep(minOf(250L, remaining))' in execute and 'elapsed < YoutubeDownloadPolicy.COOKIE_WINDOW_MS' in execute)
    check("a cookie bot retry retains cookies and never switches the visible mode",
          'if (code == YoutubeErrorCode.COOKIES_ROTATED) run?.restore()' in execute and
          'cookieRecovery = YoutubeCookieRoutes.RECOVERY_SUFFIX' not in execute and 'YoutubeV3CookiePolicy.args(cookieSet)' in extractor and
          'Trying YouTube cookies…' in execute and 'Trying another YouTube cookie route' not in execute)
    check("a retry cannot continue after pause or cancellation", 'if (!current() || paused()) return null' in execute)
    check("a transient VPN disconnect is tolerated and only a sustained loss switches to direct",
          'VPN_DISCONNECT_GRACE_MS = 5_000L' in download_policy and 'if (vpnLost()) return true' in execute and
          'if (!vpnStillConnected())' in execute and 'if (vpnAtStart == true && cookieFile != null && !transferStarted.get())' in run_pass)
    check("network cookie retries are bounded and never follow transferred bytes", 'YoutubeErrorCode.NETWORK' in download_policy and
          '!transferred' in download_policy and 'elapsed < YoutubeDownloadPolicy.COOKIE_WINDOW_MS' in execute)
    check("custom cookies are primary only for an independently detected real VPN", 'CookieProvider.forVpn(this, true)' in execute and
          'val initialSelection = if (youtube && vpnAtClick) CookieProvider.forVpn(this, true) else CookieProvider.none()' in execute and
          'vpn || CookieStore.activeCustomNamePublic' not in execute and
          'val vpnAtClick = if (youtube) isVpnActive(this) else false' in execute and
          'var probeCompleted = activeVpn' in execute and 'fun probeVpn(transferred: Boolean)' in execute and
          'YoutubeDownloadPolicy.probeDue(elapsed)' in execute)
    check("an existing VPN is detected immediately and a late VPN is watched for four seconds", 'VPN_DETECTION_MS = 4_000L' in download_policy and
          'probeVpn(transferStarted.get())' in run_pass and 'if (!finished.get()) YoutubeDL.getInstance().execute' in run_pass and
          '!transferStarted.get() && !result.isDone' in run_pass and 'COOKIE_HANDOFF_MARK' in execute and
          'if (source == YoutubeCookieSource.NONE && !probeCompleted) ::probeVpn else null' in execute and
          'if (!probeCompleted) probeVpn(false)' in execute and 'awaitVpnProbe' not in execute)
    check("YouTube captures stderr live and bounds a killed process without touching Facebook", 'execute(request, processId, true, callback)' in run_pass and
          'execute(request, processId, callback)' in run_pass and 'if (platform != "YouTube")' in run_pass and
          'FutureTask<Unit>' in run_pass and 'result.cancel(true)' in run_pass)
    check("a 403 from the stream is not blamed on cookies", 'This can be a route or VPN IP refusal.' in policy and
          'does not by itself mean your cookies expired' not in policy and 'code == YoutubeErrorCode.HTTP_403' in policy)
    check("timeout details preserve a safe stage and do not assume the phone internet is down", 'ASGHAR_STAGE:' in policy and
          'Last step: $it.' in policy and 'YouTube may be slow or blocking this route.' in policy)
    check("network warnings are retained if merged stderr has no exception message", 'lastWarning.set(routeLine)' in run_pass and
          'lastError.compareAndSet("", lastWarning.get())' in run_pass and 'unable to download webpage' in policy)
    check("later generic errors cannot replace a concrete YouTube diagnostic",
          'lastError.updateAndGet' in run_pass and 'youtubeDiagnosticRank(routeLine) <= youtubeDiagnosticRank(previous)' in run_pass and
          'bestDiagnosticRank < diagnosticRank' in execute and 'bestDiagnosticRank <= 2' in execute and
          'rotationCount >= 2' in execute)

    print("2) title, thumbnail and Destination do not stop the watchdog")
    info = between(run_pass, 'INFO_RE.find(text)', 'DESTINATION_RE.find(text)')
    destination = between(run_pass, 'DESTINATION_RE.find(text)', 'MERGE_RE.find(text)')
    progress = between(run_pass, 'if (text.contains("ASGHAR_PROGRESS:"))', 'if (!interesting)')
    check("metadata only updates title and thumbnail", 'transferStarted.set(true)' not in info and
          'title = infoTitle' in info and 'thumbnailUrl = smallThumbnail(thumb)' in info)
    check("Destination does not mark a transfer", 'transferStarted.set(true)' not in destination)
    check("zero-byte progress does not mark a transfer", 'if (tracker.hasNewBytes(fileName, downloaded)) {' in progress and
          'transferStarted.set(true)' in progress and 'if (downloaded > 0L)' in progress)
    check("already-downloaded files count only when their bytes are new to the pass",
          'if (tracker.hasNewBytes(file.name, file.length())) {' in run_pass)
    check("legacy percentage progress must be positive", 'if (percent > 0.0) {' in run_pass and
          'transferStarted.set(true)' in run_pass)
    check("resumed bytes are distinguished from new bytes", 'downloaded > initial' in source('utils/DownloadStreamTracker.kt') and
          'existingFiles.filter { it.isFile }' in service)
    check("the watchdog runs until real bytes and preserves the working direct limit",
          'if (finished.get() || transferStarted.get() || !current()) return' in run_pass and
          'timeoutMs ?: YoutubeDownloadPolicy.DIRECT_TIMEOUT_MS' in run_pass and
          'DIRECT_TIMEOUT_MS = 30_000L' in download_policy)
    check("the UI size is not announced before bytes",
          'val exactTotal = if (downloaded > 0L) tracker.total else 0L' in run_pass and
          'platform == "Facebook" && downloaded > 0L && exactTotal <= 0L' in run_pass)

    print("3) previews do not block YouTube extraction or Facebook")
    check("a standard thumbnail is stored when the task is created",
          'LinkMetadataFetcher.youtubeThumbnail(url)' in service and 'thumbnailUrl = thumbnail' in service)
    check("the title lookup runs on its own daemon thread", 'youtube-meta-$id' in execute and
          'LinkMetadataFetcher.fetchYoutubeTitle(url)' in execute and 'isDaemon = true' in execute)
    check("a late oEmbed title cannot overwrite a real yt-dlp title",
          'synchronized(DownloadStore)' in execute and 'DownloadStore.isPlaceholderTitle(latest.title)' in execute)
    check("a filename cannot replace an already known title",
          'titleFromLine?.takeIf { DownloadStore.isPlaceholderTitle(cur.title) }' in run_pass)
    check("Facebook still avoids a competing metadata page request",
          'platform != "YouTube" && platform != "Facebook" && !isResume' in execute)
    check("YouTube IDs are restricted to 11 valid characters", '[A-Za-z0-9_-]{11}' in metadata)
    check("watch, Shorts, live and embed links are supported", '"watch"' in metadata and
          '"shorts", "live", "embed", "v", "e"' in metadata and 'parts.firstOrNull()' in metadata)
    check("the preview endpoint is YouTube oEmbed, not a third-party service",
          'https://www.youtube.com/oembed?url=$video&format=json' in metadata and
          'JSONObject(body).optString("title")' in metadata)
    check("preview requests have short, independent timeouts",
          'connectTimeout = 2_500' in metadata and 'readTimeout = 3_000' in metadata)
    check("privacy-enhanced YouTube embeds use the same platform route", 'youtube-nocookie.com' in policy and 'isYoutubeUrl(url)' in parser)

    print("4) bundled yt-dlp token policy and recovery arguments")
    check("the current recovery skips the watch page; the older fallback retains it",
          'youtube:player_client=ios_producer;player_skip=configs,webpage,initial_data' in service and
          'youtube:player_client=web_embedded;player_skip=configs,initial_data' in service)
    check("the recovery does not opt into known missing-token formats",
          'formats=missing_pot' not in between(service, 'private const val RECOVERY_YOUTUBE_EXTRACTOR_ARGS', 'private const val COOKIE_RECOVERY_SUFFIX'))
    if ARCHIVE not in sys.path:
        sys.path.insert(0, ARCHIVE)
    from yt_dlp import parse_options
    from yt_dlp.extractor.youtube._base import INNERTUBE_CLIENTS, StreamingProtocol
    from yt_dlp.extractor.youtube._video import YoutubeIE
    recovery = 'youtube:player_client=ios_producer;player_skip=configs,webpage,initial_data'
    args = parse_options(['--extractor-args', recovery]).ydl_opts['extractor_args']['youtube']
    check("the recovery options are accepted by the actual bundled yt-dlp",
          args == {'player_client': ['ios_producer'], 'player_skip': ['configs', 'webpage', 'initial_data']}, args)
    visionos = INNERTUBE_CLIENTS['visionos']
    check("visionos is the bundled JS-less default and has no GVS token requirement",
          'visionos' in YoutubeIE._DEFAULT_JSLESS_CLIENTS and not visionos['REQUIRE_JS_PLAYER'] and
          not visionos['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required)
    check("the fallback Android/iOS clients do require GVS tokens for HTTPS",
          all(INNERTUBE_CLIENTS[client]['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required
              for client in ('android', 'ios')))
    check("the recovery client has no GVS token requirement and the web client now requires one",
          not INNERTUBE_CLIENTS['ios_producer']['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required and
          INNERTUBE_CLIENTS['web_embedded']['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required)

    if FAILURES:
        print(f"FAILED: {len(FAILURES)} check(s): {', '.join(FAILURES)}")
        return 1
    print("All YouTube retry checks passed (offline).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
