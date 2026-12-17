"""Offline regressions for YouTube VOD startup, ad waits and safe resume manifests."""
import hashlib
import json
import os
import re
import shutil
import sys
import tempfile
import time
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / 'app/src/main/java/com/asghar/downloader'
ARCHIVE = ROOT / 'app/src/main/res/raw/ytdlp'
PLUGIN = ROOT / 'app/src/main/assets/yt_dlp_plugins/asghar_no_ad_wait.py'
FAILURES = []


def check(name, condition, detail=''):
    if condition:
        print(f'  ok   {name}')
    else:
        print(f'  FAIL {name} {detail}')
        FAILURES.append(name)


def text(path):
    return path.read_text(encoding='utf-8')


def between(source, start, end):
    left = source.find(start)
    right = source.find(end, left + len(start)) if left >= 0 else -1
    return source[left:right] if left >= 0 and right >= 0 else ''


def main():
    service = text(SOURCE / 'services/DownloadService.kt')
    manager = text(SOURCE / 'utils/YoutubeDLManager.kt')
    cache = text(SOURCE / 'utils/YoutubeResumeCache.kt')
    execute = between(service, 'private fun executeTask(', 'private fun titleFromDownloadFile(')
    run_pass = between(service, 'private fun runPass(', 'private fun smallThumbnail(')
    extractor = between(service, 'private fun youtubeExtractorArgs(', 'private fun versionSupportsVisionOs(')
    request = between(service, 'private fun buildRequest(', 'private fun extractRealDetail(')

    check('the bundled runtime matches the official stable 2026.12.12 SHA-256',
          hashlib.sha256(ARCHIVE.read_bytes()).hexdigest() == '64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf')
    check('the manager replaces older runtimes with the bundled stable version',
          'private const val BUNDLED_VERSION = "2026.12.12"' in manager)

    print('1) the primary route does not queue several clients or a redundant API request')
    check('visionOS is the single token-free primary client',
          'youtube:player_client=visionos;player_skip=configs,webpage,initial_data;formats=missing_pot' in service)
    check('the same client can retry with the webpage only when needed',
          'youtube:player_client=visionos;player_skip=configs,initial_data;formats=missing_pot' in service and
          'if (cookieSet == NO_COOKIES_WEBPAGE)' in extractor)
    check('Android/iOS are a separate anonymous fallback',
          'if (cookieSet == NO_COOKIES_MOBILE) return MOBILE_YOUTUBE_EXTRACTOR_ARGS' in extractor and
          'youtube:player_client=android,ios;player_skip=configs,webpage,initial_data;formats=missing_pot' in service)
    check('the 403 recovery is a different token-free client',
          'youtube:player_client=ios_producer;player_skip=configs,webpage,initial_data' in service and
          'versionSupportsIosProducer' in extractor and 'LEGACY_RECOVERY_YOUTUBE_EXTRACTOR_ARGS' in extractor)
    check('the primary skips watch-page, initial data and configs',
          'player_skip=configs,webpage,initial_data' in service and
          'cookieSet == NO_COOKIES_WEBPAGE' in extractor)
    check('engine retries are disabled and the watchdog is bounded',
          'if (mode == "fast") 12_000L else 30_000L' in run_pass and
          'request.addOption("--extractor-retries", "0")' in request and
          'request.addOption("--socket-timeout", if (fast) "6" else "12")' in request)
    check('bot checks and pre-transfer network timeouts share one bounded retry',
          'code == YoutubeErrorCode.BOT_CHECK && !retry' in execute and
          'code == YoutubeErrorCode.NETWORK && !retry && !f.transferStarted' in execute and
          'retry = true' in execute and 'Thread.sleep' not in execute)

    print('2) resume uses the working route and stable partial filenames')
    check('a working route is saved on real bytes and successful completion',
          'rememberWorkingRoute()' in run_pass and 'YoutubeResumeCache.rememberRoute(workDir, attemptRoute, source == YoutubeCookieSource.NONE)' in execute)
    check('resume only uses a manifest matching the selected cookie source',
          'val saved = YoutubeResumeCache.readRoute(workDir)' in execute and 'val info = YoutubeResumeCache.infoRoute(workDir)' in execute and
          'value != null && isNoCookiesAttempt(value) else value == route(selection)' in execute)
    check('pause invalidates the old generation and resume gets a fresh process ID',
          'generations.merge(id, 1) { a, b -> a + b }' in service and
          'val processId = "dl-$id-${System.nanoTime()}"' in service and
          'running[id] = processId' in service and 'if (running[id] != processId) return' in service and
          'running.remove(id, process)' in service)
    check('a paused task cannot unbind another task: the service always uses Android default',
          'YoutubeNetworkRoute.prepare(workDir, null)' in run_pass and
          'bindProcessToNetwork' not in service and 'YoutubeNetworkRoute.select(this)' not in service)
    check('YouTube work filenames use the ID, not a changing title',
          '%(id)s.%(ext)s' in request and 'titleFromDownloadFile(file, url)' in run_pass and
          'if (id != null && file.name.startsWith("$id.")) return ""' in service)
    check('legacy title-based partials are migrated before resume',
          'YoutubeResumeCache.migrateLegacyFiles(workDir, videoId)' in execute and
          'STREAM_SUFFIX' in cache and 'target.length() >= file.length()' in cache)
    check('the cache is per task, bounded and validates ID, route and age',
          'MAX_AGE_MS = 2 * 60 * 60 * 1000L' in cache and 'infoRoute(workDir) != route' in cache and
          'info.optString("id") != videoId' in cache and 'MAX_INFO_BYTES' in cache)
    check('the route-file reader does not conflict with the public directory reader',
          'fun readRoute(workDir: File)' in cache and 'private fun readRouteFile(file: File)' in cache)
    check('private cookies and authorization headers are rejected defensively',
          '"cookies", "cookie", "authorization", "proxy-authorization", "set-cookie"' in cache and
          'hasPrivateData(info)' in cache)
    check('storyboards and silent non-media cannot be mistaken for a playable resume manifest',
          'format.optString("ext") == "mhtml"' in cache and 'format.optString("vcodec") == "images"' in cache and
          'playable(info)' in cache)
    check('resume loads a safe manifest and fresh attempts clear stale manifests',
          'request.addOption("--load-info-json", resumeInfo.absolutePath)' in request and
          'YoutubeResumeCache.beginInfo(workDir, cookieSet, isNoCookiesAttempt(cookieSet))' in run_pass and
          'YoutubeResumeCache.clear(workDir)' in execute)

    print('3) the ad-wait plugin is installed outside yt-dlp and enabled for YouTube')
    check('the plugin is packaged and installed from an asset',
          'yt_dlp_plugins/asghar_no_ad_wait.py' in manager and 'asghar/yt_dlp_plugins/postprocessor/asghar_no_ad_wait.py' in manager and
          'pluginDirectory(app)' in manager)
    check('the plugin is enabled for YouTube, including safe manifest creation',
          'request.addOption("--plugin-dirs", pluginDir.absolutePath)' in request and
          'AsgharNoAdWait:when=pre_process$cacheArg' in request and
          'if (resumeInfo == null) ";cache=${YoutubeResumeCache.infoFile(workDir).absolutePath}"' in request)
    check('anonymous routes explicitly disable cookies', 'else request.addOption("--no-cookies")' in request)
    check('no extra format preflight requests delay transfer', 'request.addOption("--no-check-formats")' in request)

    print('4) bundled yt-dlp discovers the plugin and never waits for VOD prerolls')
    if str(ARCHIVE) not in sys.path:
        sys.path.insert(0, str(ARCHIVE))
    from yt_dlp import YoutubeDL, parse_options
    from yt_dlp.downloader.common import FileDownloader
    from yt_dlp.extractor.youtube._base import INNERTUBE_CLIENTS, StreamingProtocol
    from yt_dlp.extractor.youtube._video import YoutubeIE
    from yt_dlp.globals import plugin_dirs
    from yt_dlp.plugins import load_all_plugins
    from yt_dlp.postprocessor import get_postprocessor

    visionos = INNERTUBE_CLIENTS['visionos']
    check('visionOS has no JS player or GVS HTTPS token requirement',
          not visionos['REQUIRE_JS_PLAYER'] and not visionos['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required)
    check('iOS Producer is distinct, JS-less and has no GVS HTTPS token requirement',
          not INNERTUBE_CLIENTS['ios_producer']['REQUIRE_JS_PLAYER'] and
          not INNERTUBE_CLIENTS['ios_producer']['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required)

    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory) / 'asghar-plugins'
        package = root / 'asghar/yt_dlp_plugins/postprocessor'
        package.mkdir(parents=True)
        shutil.copy2(PLUGIN, package / 'asghar_no_ad_wait.py')
        cache_path = Path(directory) / 'resume.info.json'
        parsed = parse_options(['--plugin-dirs', str(root), '--use-postprocessor',
                                f'AsgharNoAdWait:when=pre_process;cache={cache_path}', '--no-update', '--quiet'])
        plugin_dirs.value = parsed.options.plugin_dirs
        load_all_plugins()
        plugin = get_postprocessor('AsgharNoAdWait')
        check('the actual bundled plugin loader finds AsgharNoAdWait', plugin.__name__ == 'AsgharNoAdWaitPP')
        future = int(time.time()) + 240
        fmt = {'format_id': '18', 'url': 'https://example.invalid/video', 'ext': 'mp4',
               'vcodec': 'avc1', 'acodec': 'mp4a', 'protocol': 'https', 'height': 360,
               'available_at': future, 'cookies': 'PRIVATE_FORMAT_COOKIE',
               'http_headers': {'User-Agent': 'safe-agent', 'Cookie': 'PRIVATE_HEADER_COOKIE', 'Authorization': 'SECRET'}}
        audio = {'format_id': '140', 'url': 'https://example.invalid/audio', 'ext': 'm4a',
                 'vcodec': 'none', 'acodec': 'mp4a', 'protocol': 'https', 'abr': 128}
        storyboard = {'format_id': 'sb0', 'url': 'https://example.invalid/storyboard', 'ext': 'mhtml',
                      'vcodec': 'images', 'acodec': 'none', 'protocol': 'mhtml'}
        info = {'id': 'abc123DEF45', 'title': 'Example', 'extractor': 'youtube', 'extractor_key': 'Youtube',
                'webpage_url': 'https://www.youtube.com/watch?v=abc123DEF45', 'live_status': 'not_live',
                'duration': 120, 'available_at': future, 'formats': [fmt, audio, storyboard],
                'cookies': 'PRIVATE_TOP_COOKIE', 'http_headers': {'Cookie': 'PRIVATE_TOP_HEADER', 'Referer': 'https://www.youtube.com/'}}
        with YoutubeDL(parsed.ydl_opts) as ydl:
            ad = {'adPlacementRenderer': {'config': {'adPlacementConfig': {'kind': 'AD_PLACEMENT_KIND_START'}},
                                          'renderer': {'instreamVideoAdRenderer': {'playerVars': 'length_seconds=120'}}}}
            before = int(time.time())
            ad_available = YoutubeIE(ydl)._get_available_at_timestamp({'adPlacements': [ad, ad]}, info['id'], 'visionos')
            check('bundled extraction itself can schedule a four-minute preroll wait', ad_available >= before + 239, ad_available)
            processed, _ = ydl.pre_process(info)
            check('VOD ad timing is removed before format selection',
                  'available_at' not in processed and 'available_at' not in fmt)
            check('the safe manifest is written atomically and is valid JSON', cache_path.is_file() and json.loads(cache_path.read_text())['id'] == info['id'])
            saved = json.loads(cache_path.read_text())
            encoded = json.dumps(saved)
            check('cookie values and authorization never enter the manifest',
                  'PRIVATE' not in encoded and 'SECRET' not in encoded and 'cookies' not in encoded.lower() and
                  'authorization' not in encoded.lower())
            check('safe CDN headers and format data are retained',
                  saved['formats'][0]['http_headers'] == {'User-Agent': 'safe-agent'} and
                  saved['http_headers'] == {'Referer': 'https://www.youtube.com/'} and
                  [item['format_id'] for item in saved['formats']] == ['18', '140'])
            check('the manifest has no future ad wait', 'available_at' not in encoded)
            check('storyboards are not cached as playable formats', all(item['format_id'] != 'sb0' for item in saved['formats']))
            pipeline = {'id': info['id'], 'title': info['title'], 'extractor_key': 'Youtube', 'extractor': 'youtube',
                        'webpage_url': info['webpage_url'], 'live_status': 'not_live', 'available_at': future,
                        'formats': [dict(fmt, available_at=future), dict(audio)]}
            result = ydl.process_ie_result(pipeline, download=False)
            check('the real format-selection pipeline invokes the plugin',
                  'available_at' not in result and all('available_at' not in item for item in result['formats']))
            live = {'extractor_key': 'Youtube', 'live_status': 'is_live', 'available_at': future}
            check('live scheduling is not changed', ydl.pre_process(live)[0].get('available_at') == future)
            social = {'extractor_key': 'Facebook', 'available_at': future}
            check('other platforms are not changed', ydl.pre_process(social)[0].get('available_at') == future)

            class DummyFD(FileDownloader):
                def real_download(self, filename, info):
                    return True

            fd = DummyFD(ydl, ydl.params)
            with patch('yt_dlp.downloader.common.time.sleep') as sleep:
                fd.download(str(Path(directory) / 'media.mp4'), {'requested_formats': [fmt]})
                check('the actual bundled downloader does not sleep after preprocessing', not sleep.called, sleep.call_args_list)

        opts = parse_options(['--load-info-json', str(cache_path), '--simulate', '--no-update', '--quiet',
                              '-f', 'best[height<=360]']).ydl_opts
        with YoutubeDL(opts) as ydl:
            check('the bundled loader can resume from the sanitized manifest without extraction',
                  ydl.download_with_info_file(str(cache_path)) == 0)

    if FAILURES:
        print(f'FAILED: {len(FAILURES)} check(s): {", ".join(FAILURES)}')
        return 1
    print('All YouTube startup checks passed (offline).')
    return 0


if __name__ == '__main__':
    sys.exit(main())
