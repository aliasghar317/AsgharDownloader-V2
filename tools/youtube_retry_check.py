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
    retry_condition = between(execute, 'val cookieRetry =', 'retry = true')
    check("403 can use anonymous immediately after cookies, with bounded cookie routes afterward", 'code == YoutubeErrorCode.BOT_CHECK' in retry_condition and
          'code == YoutubeErrorCode.HTTP_403' not in retry_condition and
          'YoutubeCookieRoutes.retrySuffix(cookieRecovery, cookieCode, cookieRaw)' in retry_condition and
          'shouldTryAnonymousAfterCookies(activeVpn, source, anonymousAttempted, f.transferStarted)' in execute)
    check("age checks are excluded from bot retries", '!age && (explicitBot' in policy and
          'age -> YoutubeErrorCode.AGE_RESTRICTED' in policy)
    check("the bot retry is one immediate attempt", 'retry = true' in execute and 'starting()' in execute and
          'Thread.sleep' not in execute and 'delay(' not in execute)
    check("a cookie-first bot retry retains cookies while offering anonymous with a real VPN",
          'shouldTryAnonymousAfterCookies(activeVpn, source, anonymousAttempted, f.transferStarted)' in execute and
          'if (!activeVpn || cookieSelection == null)' in execute and
          'cookieRecovery = cookieRetry' in execute and 'YoutubeCookieRoutes.retrySuffix' in execute)
    check("a VPN-off anonymous bot retry never selects saved cookies", 'VPN off is always anonymous' in execute and
          'anonymousRoute = if (attemptRoute == NO_COOKIES_RECOVERY)' in execute and
          'selection = available' not in execute)
    check("a retry cannot continue after pause or cancellation", 'if (!current() || paused()) return null' in execute)
    check("a network fallback is distinct, bounded and never retries transferred bytes", 'code == YoutubeErrorCode.NETWORK' in retry_condition and
          'canRetry && !f.transferStarted' in execute and 'cookieRetries < MAX_DOWNLOAD_COOKIE_RETRIES' in execute and
          'anonymousRoute = if (attemptRoute == NO_COOKIES_RECOVERY)' in execute and
          'NO_COOKIES_WEBPAGE else NO_COOKIES_RECOVERY' in execute)
    check("custom cookies are primary only on a real connected VPN", 'CookieProvider.forVpn(this, vpn)' in execute and
          'CookieProvider.forVpn(this, connected)' in execute and 'vpn || CookieStore.activeCustomNamePublic' not in execute)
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
    check("resumed bytes are distinguished from new bytes", 'downloaded > initial' in service and
          'existingFiles.filter { it.isFile }' in service)
    check("the watchdog runs until real bytes and has a short fast limit",
          'if (finished.get() || transferStarted.get() || !current()) return' in run_pass and
          'if (mode == "fast") 12_000L else 30_000L' in run_pass)
    check("the UI size is not announced before bytes", 'val total = if (downloaded > 0L) tracker.total else 0L' in run_pass)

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
