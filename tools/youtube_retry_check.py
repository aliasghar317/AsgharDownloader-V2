"""Offline regression checks for YouTube stream 403s and immediate previews.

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
    execute = between(service, "private fun executeTask(", "private fun runPass(")
    run_pass = between(service, "private fun runPass(", "private fun smallThumbnail(")
    extractor = between(service, "private fun youtubeExtractorArgs(", "private fun versionSupportsVisionOs(")
    request = between(service, "private fun buildRequest(", "private fun extractRealDetail(")

    print("1) a 403 is recovered immediately, without cookies")
    check("the recovery is a separate anonymous sentinel",
          'private const val NO_COOKIES_RECOVERY = "__no_cookies_recovery__"' in service and
          'name == NO_COOKIES_RECOVERY' in service)
    check("HTTP 403 is recognized without matching video IDs containing 403",
          r'\b403\b' in service and 'message.contains("forbidden")' in service)
    check("the primary 403 is remembered so the identical full-route pass is skipped",
          'if (forbidden && setToUse == NO_COOKIES) primaryForbidden = true' in execute and
          'if (mode == "full" && setToUse == NO_COOKIES && (primaryForbidden || primaryTimedOut)) continue' in execute)
    check("recovery is inserted immediately after the failed attempt, once only",
          'if (forbidden && !recoveryAttempted && setToUse != NO_COOKIES_RECOVERY && setToUse != NO_COOKIES_FALLBACK)' in execute and
          'cookieAttempts.add(cookieIndex, NO_COOKIES_RECOVERY)' in execute)
    check("403 can advance after metadata or even after another stream transferred",
          'cookieIndex < cookieAttempts.size && (!f.transferStarted || forbidden)' in execute and
          'index < plan.lastIndex && (!f.transferStarted || forbidden)' in execute)
    check("partial files and UI bytes survive a 403 retry",
          'if (!isResume && !preserve && !forbidden)' in execute and
          'val preserve = f.transferStarted || (seed?.downloadedBytes ?: 0L) > 0L' in execute and
          'downloadedBytes = if (preserve) null else 0L' in execute)
    check("a recovery pass never reads a cookie file",
          'cookieSet != NO_COOKIES_RECOVERY' in request and
          'cookieFile?.let { file -> request.addOption("--cookies", file.absolutePath) }' in request)
    check("cookie session network checks wait until a real cookie attempt",
          'if (platform == "YouTube" && !isNoCookiesAttempt(setToUse))' in execute and
          'CookieStore.scheduleSessionCheck(this@DownloadService, setToUse)' in execute)
    check("a 403 from the stream is not blamed on cookies when no session error is present",
          'youtube && l.contains("unable to download video data") && realDetail.isNotBlank()' in service)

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
          'while (!finished.get() && !transferStarted.get() && current())' in run_pass and
          'if (mode == "fast") 15_000L else 45_000L' in run_pass)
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
    check("privacy-enhanced YouTube embeds use the same platform route", 'youtube-nocookie.com' in parser)

    print("4) bundled yt-dlp token policy and recovery arguments")
    check("the recovery retains the watch page but skips heavy data",
          'player_skip=configs,initial_data' in extractor and 'player_skip=configs,webpage' not in extractor)
    check("the recovery does not opt into known missing-token formats",
          'formats=missing_pot' not in between(extractor, 'cookieSet == NO_COOKIES_RECOVERY', 'cookieSet == NO_COOKIES_FALLBACK'))
    if ARCHIVE not in sys.path:
        sys.path.insert(0, ARCHIVE)
    from yt_dlp import parse_options
    from yt_dlp.extractor.youtube._base import INNERTUBE_CLIENTS, StreamingProtocol
    from yt_dlp.extractor.youtube._video import YoutubeIE
    recovery = 'youtube:player_client=web_embedded;player_skip=configs,initial_data'
    args = parse_options(['--extractor-args', recovery]).ydl_opts['extractor_args']['youtube']
    check("the recovery options are accepted by the actual bundled yt-dlp",
          args == {'player_client': ['web_embedded'], 'player_skip': ['configs', 'initial_data']}, args)
    visionos = INNERTUBE_CLIENTS['visionos']
    check("visionos is the bundled JS-less default and has no GVS token requirement",
          'visionos' in YoutubeIE._DEFAULT_JSLESS_CLIENTS and not visionos['REQUIRE_JS_PLAYER'] and
          not visionos['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required)
    check("the fallback Android/iOS clients do require GVS tokens for HTTPS",
          all(INNERTUBE_CLIENTS[client]['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required
              for client in ('android', 'ios')))
    check("the recovery client also has no GVS token requirement",
          not INNERTUBE_CLIENTS['web_embedded']['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required)

    if FAILURES:
        print(f"FAILED: {len(FAILURES)} check(s): {', '.join(FAILURES)}")
        return 1
    print("All YouTube retry checks passed (offline).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
