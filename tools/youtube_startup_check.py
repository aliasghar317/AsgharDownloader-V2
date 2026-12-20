"""Offline regressions for YouTube VOD startup, ad waits and safe resume manifests."""
import contextlib
import hashlib
import importlib.util
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import types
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
    check('cold init does not launch an extra Python version process',
          'installedFileVersion(app) ?: BUNDLED_VERSION' in manager and 'installedVersion(app)}' not in manager)
    check('cold FFmpeg check is bounded and handles direct and nested native paths',
          'waiter.join(5_000L)' in manager and 'process.destroy()' in manager and
          'val direct = File(app.applicationInfo.nativeLibraryDir' in manager and
          'val nested = File(File(app.applicationInfo.nativeLibraryDir' in manager)
    check('runtime replacement never removes the path before a complete archive is ready',
          'target.copyTo(backup, overwrite = true)' in manager and 'tempTarget.renameTo(target)' in manager and
          'target.renameTo(backup)' not in manager and 'tempTarget.copyTo(target' not in manager)
    check('automatic updates defer while downloads or verification are active',
          'activeOperations.get() > 0' in manager and 'YoutubeDLManager.beginOperation()' in service and
          'YoutubeDLManager.endOperation()' in service and 'automatic = true' in manager and
          'if (!automatic && activeOperations.get() == 0)' in manager and
          'fun beginOperation()' in manager and 'synchronized(RUNTIME_LOCK)' in manager and
          'if (activeOperations.get() > 0) null else installRuntime(temp, runtimeFile)' in manager)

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
          'cookieSet == NO_COOKIES_WEBPAGE' in extractor and
          'val mode = YoutubeDownloadPolicy.mode(activeVpn, selection.source)' in execute)
    check('engine retries are disabled and the working direct watchdog/socket are preserved',
          'timeoutMs ?: YoutubeDownloadPolicy.DIRECT_TIMEOUT_MS' in run_pass and
          'DIRECT_TIMEOUT_MS = 30_000L' in text(SOURCE / 'utils/YoutubeDownloadPolicy.kt') and
          'DIRECT_JS_TIMEOUT_MS = 18_000L' in text(SOURCE / 'utils/YoutubeDownloadPolicy.kt') and
          'YoutubeDownloadPolicy.DIRECT_JS_TIMEOUT_MS, TimeUnit.MILLISECONDS' in run_pass and
          'request.addOption("--extractor-retries", "0")' in request and
          'else YoutubeDownloadPolicy.DIRECT_SOCKET_SECONDS.toString())' in request)
    check('VPN-off bot checks recover inside v0.04 direct mode; cookie retries are bounded',
          'val anonymousRetry = YoutubeDownloadPolicy.retryAnonymous' in execute and
          'anonymousRoute = if (attemptRoute' in execute and 'anonymousRecoveryAttempted = true' in execute and
          'YoutubeDownloadPolicy.retryCookie(activeVpn, source, f.transferStarted, elapsed, code, raw)' in execute and
          'elapsed < YoutubeDownloadPolicy.COOKIE_WINDOW_MS' in execute and 'waitForRetry(delay)' in execute)
    check('YouTube stages no longer update the visible mode every few seconds',
          'lastStage.set(stage)' in run_pass and 'if (previous != stage && !transferStarted.get()) updateTask' not in run_pass and
          'Downloading directly…' in execute and 'Trying YouTube cookies…' in execute and
          'if (platform != "YouTube" && !finished.get()' in run_pass)

    print('2) resume uses the working route and stable partial filenames')
    check('a working route is saved on real bytes and successful completion',
          'rememberWorkingRoute()' in run_pass and 'YoutubeResumeCache.rememberRoute(workDir, attemptRoute, source == YoutubeCookieSource.NONE)' in execute)
    check('resume only uses a manifest matching the selected cookie source and current route',
          'val saved = YoutubeResumeCache.readRoute(workDir)' in execute and 'val info = YoutubeResumeCache.infoRoute(workDir)' in execute and
          'value != null && isNoCookiesAttempt(value) else value == selection.route + V3_FULL_COOKIE_SUFFIX' in execute)
    check('failed info markers cannot pin retries to the last failed cookie client',
          'val usableInfo = info?.takeIf' in execute and 'YoutubeResumeCache.usable(workDir, videoId, route)' in execute and
          'val candidate = usableInfo?.first ?: saved?.takeIf' in execute and 'return usableInfo?.second' in execute)
    check('pause invalidates the old generation and resume gets a fresh process ID',
          'generations.merge(id, 1) { a, b -> a + b }' in service and
          'val processId = "dl-$id-${System.nanoTime()}"' in service and
          'running[id] = processId' in service and 'if (running[id] != processId) return' in service and
          'running.remove(id, process)' in service)
    check('a paused task cannot unbind another task: physical binding is per-task and cookie/VPN-only',
          'YoutubeNetworkRoute.prepare(workDir, null)' in run_pass and
          'cookieFile != null && (vpnAtStart ?: isVpnActive(this))' in run_pass and
          'val physicalRoute: YoutubeNetworkRoute.Route? = null' in run_pass and
          'usePhysicalRoute = physicalRoute != null && YoutubeNetworkRoute.prepare(workDir, physicalRoute)' in run_pass and
          'bindProcessToNetwork' not in service)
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
          'if (pluginDir != null) {' in request and
          'if (cookieFile == null && resumeInfo == null)' in request and
          ';cache=${YoutubeResumeCache.infoFile(workDir).absolutePath}' in request)
    check('cookie route retains format validation and V3 clients',
          'if (cookieFile == null) request.addOption("--no-check-formats")' in request and
          'YoutubeV3CookiePolicy.args(cookieSet)' in service)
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

    print('5) JavaScript work and mobile-data loading are bounded')
    policy = text(SOURCE / 'utils/YoutubePolicy.kt')
    verification = text(SOURCE / 'utils/YoutubeCookieVerification.kt')
    downloads = text(SOURCE / 'MyDownloadsActivity.kt')
    adapter = text(SOURCE / 'adapters/DownloadsAdapter.kt')
    thumbnail = text(SOURCE / 'utils/ThumbnailCache.kt')
    main = text(SOURCE / 'MainActivity.kt')
    plugin_source = text(PLUGIN)
    check('the service and verification are gated by a live VPN; cookie passes tolerate transient disconnects',
          'if (vpnAtStart == true && cookieFile != null && !transferStarted.get())' in run_pass and
          'YoutubeDownloadPolicy.disconnectedFor' in run_pass and 'if (!isVpnActive(app))' in verification and
          'if (!isVpnActive(app)) return false' in verification and 'CookieProvider.forVpn(app, true)' in verification and
          'selection.source == YoutubeCookieSource.NONE || !isVpnActive(ctx)' in text(SOURCE / 'utils/CookieProvider.kt'))
    check('JS failures are distinct from rotation, and timeout guidance is not a cookie diagnosis',
          'watchdogTimeout && jsChallenge -> YoutubeErrorCode.JS_CHALLENGE' in policy and
          'watchdogTimeout -> YoutubeErrorCode.NETWORK' in policy and
          'classifyYoutubeError(it) != YoutubeErrorCode.COOKIES_ROTATED' in policy and
          'This does not mean your cookies expired.' not in policy and
          'YouTube cookie session was not accepted' in policy)
    check('automatic engine downloads respect network preferences and are interrupted by downloads',
          'isVpnActive(app) && !RemoteConfig.ytdlpAutoOnVpn(app)' in manager and 'Automatic engine update deferred on VPN' in manager and
          '!isUnmetered(app) && !RemoteConfig.ytdlpAutoOnMetered(app)' in manager and 'TRANSPORT_CELLULAR)) return false' in manager and
          'Automatic engine update deferred on metered data' in manager and
          'automaticConnections.toList().also { automaticConnections.clear() }' in manager and 'connection.disconnect()' in manager and
          'if (automatic && activeOperations.get() > 0) return false' in manager and
          'fun updateToLatest' in manager and 'fun updateInBackground' in manager)
    check('YouTube thumbnail binds are coalesced and repeated failures do not refetch immediately',
          'thumbnailInFlight[key]' in adapter and 'thumbnailRetryAt[key]' in adapter and
          'youtubeRemoteTasks.putIfAbsent(url, task)' in thumbnail and 'YOUTUBE_RETRY_MS = 5 * 60_000L' in thumbnail)
    check('only YouTube thumbnail bodies are bounded; Facebook keeps its original path',
          'MAX_YOUTUBE_THUMBNAIL_BYTES = 256 * 1024' in thumbnail and
          'if (!isYoutubeThumbnail(url)) return fetchRemote(url, false)' in thumbnail and
          'else input.readBytes()' in thumbnail)
    check('Downloads has one refresh loop and home cookie refresh is VPN-gated',
          'handler.postDelayed(refreshRunnable, 600L)' in downloads and
          'handler.post(refreshRunnable)' not in downloads and
          'if (DownloadService.isVpnConnected(this@MainActivity))' in main)
    check('the player cache, QuickJS limits and final VOD wait guard are installed',
          'install_player_cache()' in plugin_source and 'install_bounded_quickjs()' in plugin_source and
          'install_vod_no_wait()' in plugin_source and 'QUICKJS_TIMEOUT_SECONDS = 15' in plugin_source and
          'ASGHAR_JS_END' in plugin_source and 'routeLine.contains("ASGHAR_JS_START")' in run_pass)

    spec = importlib.util.spec_from_file_location('asghar_startup_plugin_test', PLUGIN)
    plugin = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(plugin)
    from yt_dlp.downloader.http import HttpFD
    with YoutubeDL({'quiet': True}) as ydl:
        downloader = HttpFD(ydl, {'sleep_interval': 0, 'max_sleep_interval': 0})
        downloader.real_download = lambda filename, info: True
        downloader.to_screen = lambda *args, **kwargs: None
        downloader._finish_multiline_status = lambda: None
        with tempfile.TemporaryDirectory() as directory:
            target = str(Path(directory) / 'test.part')
            future = int(time.time()) + 240
            vod = {'extractor_key': 'Youtube', 'live_status': 'not_live', 'available_at': future,
                   'requested_formats': [{'available_at': future}]}
            with patch('yt_dlp.downloader.common.time.sleep') as sleep:
                downloader.download(target, vod)
                check('the final downloader never sleeps for VOD prerolls, even if timing was reintroduced',
                      not sleep.called and 'available_at' not in vod and 'available_at' not in vod['requested_formats'][0])
            live = {'extractor_key': 'Youtube', 'live_status': 'is_live', 'available_at': future,
                    'requested_formats': [{'available_at': future}]}
            with patch('yt_dlp.downloader.common.time.sleep') as sleep:
                downloader.download(target, live)
                check('live scheduling is still honored by the final downloader', sleep.called)
    with tempfile.TemporaryDirectory() as directory:
        cache = plugin.PlayerScriptCache(directory)
        url = 'https://www.youtube.com/s/player/12345678/player_ias.vflset/en_US/base.js'
        alternate = url + '?unrelated=1'
        data = 'var safe = true;\n' + 'x' * 1100
        check('the player cache accepts only public YouTube player scripts',
              cache.path(url) is not None and cache.path('https://example.invalid/s/player/12345678/base.js') is None and
              cache.path('https://www.youtube.com/watch?v=abc') is None)
        cache.store(url, data)
        check('the player script is reused across retries and ignores URL query variation',
              cache.load(alternate) == data and cache.path(url) == cache.path(alternate))
        cache.store('https://www.youtube.com/s/player/12345678/html.js', '<html>' + 'x' * 1100)
        check('HTML failures are never cached as player JavaScript',
              cache.load('https://www.youtube.com/s/player/12345678/html.js') is None)
        os.utime(cache.path(url), (1, 1))
        check('expired player scripts are not reused', cache.load(url) is None)
        for index in range(6):
            cache.store(f'https://www.youtube.com/s/player/{index:08d}/base.js', data)
        check('the player script cache is bounded to four files', len(list(Path(directory).glob('asghar-player/*.js'))) == 4)

    from yt_dlp.extractor.youtube.jsc._builtin import quickjs
    class FakeProcess:
        def __init__(self, command, **kwargs):
            self.command = command
            self.returncode = None
            self.timeout = None
        def __enter__(self):
            return self
        def __exit__(self, *args):
            return False
        def communicate_or_kill(self, timeout=None):
            self.timeout = timeout
            raise subprocess.TimeoutExpired(self.command, timeout)
    process = []
    def popen(command, **kwargs):
        item = FakeProcess(command, **kwargs)
        process.append(item)
        return item
    fake_self = types.SimpleNamespace(
        _QJS_MIN_RECOMMENDED=quickjs.QuickJSJCP._QJS_MIN_RECOMMENDED,
        runtime_info=types.SimpleNamespace(name='quickjs', version_tuple=(2025, 4, 26), path='/fixture/quickjs'),
        logger=types.SimpleNamespace(debug=lambda *_: None, warning=lambda *_: None))
    captured = io.StringIO()
    with patch.object(quickjs, 'Popen', side_effect=popen), contextlib.redirect_stdout(captured):
        try:
            quickjs.QuickJSJCP._run_js_runtime(fake_self, 'fixture JS')
        except quickjs.JsChallengeProviderError as error:
            message = str(error)
        else:
            message = ''
    check('QuickJS is killed after 15 seconds and emits an explicit timeout marker',
          process and process[0].timeout == 15 and 'ASGHAR_JS_TIMEOUT' in message and
          'ASGHAR_JS_START' in captured.getvalue() and 'ASGHAR_JS_TIMEOUT' in captured.getvalue())
    check('the temporary QuickJS script is removed even on timeout',
          process and not Path(process[0].command[-1]).exists())
    class SuccessfulProcess(FakeProcess):
        def communicate_or_kill(self, timeout=None):
            self.timeout = timeout
            self.returncode = 0
            return 'fixture result', ''
    successful = []
    def popen_success(command, **kwargs):
        item = SuccessfulProcess(command, **kwargs)
        successful.append(item)
        return item
    captured = io.StringIO()
    with patch.object(quickjs, 'Popen', side_effect=popen_success), contextlib.redirect_stdout(captured):
        result = quickjs.QuickJSJCP._run_js_runtime(fake_self, 'fixture JS')
    check('QuickJS reports completion so a later network step is not mistaken for a JavaScript hang',
          result == 'fixture result' and 'ASGHAR_JS_END' in captured.getvalue() and
          'ASGHAR_JS_TIMEOUT' not in captured.getvalue() and not Path(successful[0].command[-1]).exists())

    if FAILURES:
        print(f'FAILED: {len(FAILURES)} check(s): {", ".join(FAILURES)}')
        return 1
    print('All YouTube startup checks passed (offline).')
    return 0


if __name__ == '__main__':
    sys.exit(main())
