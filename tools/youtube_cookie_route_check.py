"""Offline checks for VPN-only cookie routing, migration and bundled yt-dlp options."""
import json
import re
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / 'app/src/main/java/com/asghar/downloader'
ARCHIVE = ROOT / 'app/src/main/res/raw/ytdlp'
FAILURES = []


def check(name, condition, detail=''):
    if condition:
        print(f'  ok   {name}')
    else:
        print(f'  FAIL {name} {detail}')
        FAILURES.append(name)


def read(path):
    return (SOURCE / path).read_text(encoding='utf-8')


def constant(source, name):
    return re.search(rf'const val {re.escape(name)}\s*=\s*"([^"]+)"', source).group(1)


def options(client, skip, webpage_skip=False):
    text = f'youtube:player_client={client};player_skip={skip}'
    if webpage_skip:
        text += ';webpage_skip=player_response'
    return text + ';formats=missing_pot'


def main():
    routes = read('utils/YoutubeCookieRoutes.kt')
    policy = read('utils/YoutubePolicy.kt')
    service = read('services/DownloadService.kt')
    verification = read('utils/YoutubeCookieVerification.kt')
    store = read('utils/CookieStore.kt')
    provider = read('utils/CookieProvider.kt')
    remote = read('utils/RemoteConfig.kt')
    primary = constant(routes, 'PRIMARY_CLIENT')
    recovery = constant(routes, 'RECOVERY_CLIENT')

    print('1) authenticated routes are distinct and do not reuse an unavailable webpage player')
    check('token-free TV is primary and embedded is a distinct recovery',
          primary == 'tv_downgraded' and recovery == 'web_embedded' and
          constant(service, 'COOKIE_YOUTUBE_CLIENTS') == primary)
    check('all cookie clients are explicit', all(name in routes for name in ('PRIMARY_CLIENT', 'RECOVERY_CLIENT', 'STANDARD_TV_CLIENT', 'WEB_CLIENT')))
    check('web, embedded and all TV routes explicitly skip the webpage player response',
          'webpage_skip=player_response' in routes and routes.count('webpage_skip=player_response') == 6)
    check('the TV primary retains signed-in watch data without using its stale player response',
          'player_client=$primaryClients;player_skip=configs,initial_data;webpage_skip=player_response' in routes and
          'player_client=$primaryClients;player_skip=configs,webpage' not in routes)
    check('the JS-less retry uses the distinct embedded client without a webpage',
          'route.endsWith(JSLESS_SUFFIX)' in routes and 'player_client=$RECOVERY_CLIENT;player_skip=configs,webpage,initial_data,js' in routes)
    check('download and verification share the same options', 'YoutubeV3CookiePolicy.args(cookieSet)' in service and
          'YoutubeV3CookiePolicy.args(suffix)' in verification and 'primaryClients: String = PRIMARY_CLIENT' in routes)
    check('generic unavailable can retry cookie routes before the bounded anonymous fallback', 'YoutubeErrorCode.UNAVAILABLE -> if (retryableCookieUnavailable(raw))' in routes and
          'YoutubeCookieRoutes.shouldTryAnonymousAfterCookies(activeVpn, source, anonymousAttempted, f.transferStarted, elapsed)' in service and
          'val anonymousRetry = YoutubeDownloadPolicy.retryAnonymous' in service)
    check('anonymous unavailable errors do not retry', 'YoutubeErrorCode.UNAVAILABLE' in read('utils/YoutubeDownloadPolicy.kt') and
          'code in setOf(YoutubeErrorCode.NETWORK, YoutubeErrorCode.JS_CHALLENGE, YoutubeErrorCode.BOT_CHECK)' in read('utils/YoutubeDownloadPolicy.kt') and
          'YoutubeDownloadPolicy.retryCookie(activeVpn, source, f.transferStarted, elapsed, code, raw)' in service)
    check('VPN with missing or unreadable cookies still runs the direct anonymous route',
          'if (activeVpn) {\n                            recordIntended()\n                            cookieSelection = null' in service and
          'cookieSelection = null' in service and 'anonymousAttempted = true' in service and
          'selection = CookieProvider.none()' in service and 'anonymousRoute = NO_COOKIES' in service and
          'No usable YouTube cookies are available while the VPN is connected' not in service)
    check('anonymous success never commits a cookie jar',
          'if (source == YoutubeCookieSource.NONE) {\n                        run?.close()\n                        run = null' in service and
          'return YoutubeOutcome(selection, usedSource, run)' in service)
    check('confirmed removal and 404 are terminal', 'video has been removed' in policy and 'video has been deleted' in policy and
          'video does not exist' in policy and 'http error 404' in policy and 'return !terminal' in policy)
    check('the screenshot error and embedded refusals are recognized', '152' in policy and '18' in policy and
          'playback on other websites has been disabled' in policy and 'embedding has been disabled' in policy)
    check('cookie retries are bounded and never follow transferred bytes', 'elapsed < YoutubeDownloadPolicy.COOKIE_WINDOW_MS' in service and
          '!f.transferStarted' in service and
          'YoutubeDownloadPolicy.retryCookie(activeVpn, source, f.transferStarted, elapsed, code, raw)' in service and
          'cookieRecovery = YoutubeCookieRoutes.RECOVERY_SUFFIX' not in service and 'YoutubeV3CookiePolicy.args(suffix)' in verification)
    check('VPN is checked synchronously by provider, download and verification', 'vpn && isVpnActive(ctx)' in provider and
          'isVpnActive(this)' in service and 'isVpnActive(app)' in verification and 'selection.source != YoutubeCookieSource.NONE' in verification)
    activity = read('YouTubeCookiesActivity.kt')
    layout = (ROOT / 'app/src/main/res/layout/activity_youtube_cookies.xml').read_text(encoding='utf-8')
    check('missing public defaults offer anonymous VPN and optional import', '(not bundled)' in activity and
          'vpn-off downloads use fast direct mode without cookies' in layout.lower() and 'import or paste your own netscape' in layout.lower())

    v3 = read('utils/YoutubeV3CookiePolicy.kt')
    check('only the V3 full route is used for custom and default cookies',
          'youtube:player_client=web,tv_samsung;player_skip=initial_data' in v3 and 'YoutubeV3CookiePolicy.args(cookieSet)' in service and
          'YoutubeV3CookiePolicy.args(suffix)' in verification and 'if (custom.usable)' in provider and 'if (default.usable)' in provider)
    check('V3 full route is bounded to two minutes before anonymous fallback',
          'FAST_TIMEOUT_MS = 120_000L' in v3 and 'YoutubeV3CookiePolicy.timeoutMs(cookieRecovery' in service and
          'shouldStartFull' not in service and 'YoutubeDownloadPolicy.COOKIE_WINDOW_MS' in service)

    print('2) the actual bundled yt-dlp accepts the options and cookie format')
    if str(ARCHIVE) not in sys.path:
        sys.path.insert(0, str(ARCHIVE))
    from yt_dlp import YoutubeDL, parse_options
    from yt_dlp.cookies import YoutubeDLCookieJar
    full_args = constant(v3, 'FAST_ARGS')
    parsed_full = parse_options(['--extractor-args', full_args]).ydl_opts['extractor_args']['youtube']
    check('bundled yt-dlp parses exactly web and Samsung for cookie attempts',
          parsed_full.get('player_client') == ['web', 'tv_samsung'] and
          parsed_full.get('player_skip') == ['initial_data'])
    check('new full cookie route never resumes an old standalone Samsung manifest',
          'V3_FULL_COOKIE_SUFFIX = ":v3-full-quality73"' in service and
          'value == selection.route + V3_FULL_COOKIE_SUFFIX' in service)
    check('V3 full retry and socket settings apply to cookies only',
          'request.addOption("--retries", if (cookieFile != null) "20" else "3")' in service and
          'request.addOption("--fragment-retries", if (cookieFile != null) "20" else "3")' in service and
          'request.addOption("--socket-timeout", if (cookieFile != null) "30" else YoutubeDownloadPolicy.DIRECT_SOCKET_SECONDS.toString())' in service)
    # The selected height must be present; unknown and other heights are not substitutes.
    engine = YoutubeDL({'quiet': True})
    selector = engine.build_format_selector('bestvideo[height=720]+bestaudio/best[height=720]')
    def choose(height):
        fixture = {'formats': [{'format_id': 'fixture', 'ext': 'mp4', 'vcodec': 'avc1',
                                'acodec': 'mp4a', 'height': height, 'url': 'https://example.invalid/video'}],
                   'incomplete_formats': False, 'has_merged_format': False}
        return list(selector(fixture))
    check('exact selected height is accepted', bool(choose(720)))
    check('other or unknown heights are not substituted', not choose(360) and not choose(None))
    check('all platforms enforce an explicit height', 'bestvideo[height=720]+bestaudio/best[height=720]' in service and
          'best[height=$h][protocol^=http]' in service and 'best[height=$h][vcodec!=none]' in service)
    def candidates(height):
        return (f'bv*[height={height}][ext=mp4][vcodec^=avc1]+ba[ext=m4a]/'
                f'bv*[height={height}][ext=mp4]+ba[ext=m4a]/'
                f'b[height={height}][ext=mp4]/bv*[height={height}]+ba/b[height={height}]')
    cookie_selector = engine.build_format_selector(candidates('720') + '/' + candidates('?720'))
    def choose_cookie(heights):
        fixture = {'formats': [{'format_id': str(i), 'ext': 'mp4', 'vcodec': 'avc1',
                                'acodec': 'mp4a', 'height': height, 'url': 'https://example.invalid/video'}
                               for i, height in enumerate(heights)],
                   'incomplete_formats': False, 'has_merged_format': False}
        return list(cookie_selector(fixture))
    check('cookie selector tries exact height before unknown and never known wrong height',
          'candidates("$h") + "/" + candidates("?$h")' in service and
          not choose_cookie([480]) and bool(choose_cookie([None])) and
          choose_cookie([None, 720])[0]['height'] == 720 and
          choose_cookie([480, 720])[0]['height'] == 720)
    check('The cookie route result is verified before publishing and rejects wrong or unreadable height',
          'METADATA_KEY_VIDEO_HEIGHT' in service and 'VideoQualityPolicy.matches(quality, actualHeight)' in service and
          service.index('VideoQualityPolicy.matches(quality, actualHeight)') < service.index('DownloadStorage.publishDownloadedFile') and
          'output.delete()' in service)
    check('custom and default VPN cookie files both reach yt-dlp',
          'if (source != YoutubeCookieSource.NONE)' in service and
          'if (run == null) run = CookieProvider.open(this, selection)' in service and
          'request.addOption("--cookies", cookieFile.absolutePath)' in service and
          'temporary.writeText(validation.normalized' in provider)
    from yt_dlp.extractor.youtube._base import INNERTUBE_CLIENTS, StreamingProtocol
    from yt_dlp.extractor.youtube._video import YoutubeIE
    format_client = constant(routes, 'FORMAT_CLIENT')
    alternate = constant(routes, 'ALTERNATE_FORMAT_CLIENT')
    check('the TV format fallback supports cookies and needs no GVS token', format_client == 'tv_downgraded' and
          INNERTUBE_CLIENTS[format_client]['SUPPORTS_COOKIES'] and
          not INNERTUBE_CLIENTS[format_client]['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required)
    check('Samsung TV is a distinct cookie-capable fallback with no GVS token', alternate == 'tv_samsung' and
          INNERTUBE_CLIENTS[alternate]['SUPPORTS_COOKIES'] and
          not INNERTUBE_CLIENTS[alternate]['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required and
          INNERTUBE_CLIENTS[alternate]['INNERTUBE_CONTEXT']['client']['deviceMake'] == 'Samsung')
    standard = constant(routes, 'STANDARD_TV_CLIENT')
    web = constant(routes, 'WEB_CLIENT')
    check('standard TV is distinct and token-free; web remains a fallback', standard == 'tv' and web == 'web' and
          not INNERTUBE_CLIENTS[standard]['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required and
          INNERTUBE_CLIENTS[web]['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required)
    for client, skip, skip_webpage in ((primary, 'configs,initial_data', True), (recovery, 'configs,initial_data', True),
                                       (recovery, 'configs,webpage,initial_data,js', False),
                                       (format_client, 'configs,initial_data', True), (alternate, 'configs,initial_data', True),
                                       (standard, 'configs,initial_data', True), (web, 'configs,initial_data', True)):
        value = options(client, skip, skip_webpage)
        parsed = parse_options(['--extractor-args', value]).ydl_opts['extractor_args']['youtube']
        check(f'{client} options parse ({skip})', parsed['player_client'] == client.split(',') and
              parsed['player_skip'] == skip.split(',') and parsed['formats'] == ['missing_pot'] and
              parsed.get('webpage_skip') == (['player_response'] if skip_webpage else None))
        check(f'{client} supports cookies', INNERTUBE_CLIENTS[client]['SUPPORTS_COOKIES'])
        if client == primary:
            check('the cookie primary is token-free; mobile and web are not implicitly selected',
                  not INNERTUBE_CLIENTS[primary]['GVS_PO_TOKEN_POLICY'][StreamingProtocol.HTTPS].required and
                  not INNERTUBE_CLIENTS['android']['SUPPORTS_COOKIES'] and not INNERTUBE_CLIENTS['ios']['SUPPORTS_COOKIES'] and
                  INNERTUBE_CLIENTS['web_embedded']['SUPPORTS_COOKIES'] and INNERTUBE_CLIENTS['web']['SUPPORTS_COOKIES'])
    ie = YoutubeIE(YoutubeDL({'quiet': True, 'extractor_args': {'youtube': {'webpage_skip': ['player_response']}}}))
    check('yt-dlp itself skips the webpage player response when requested', 'player_response' in ie._skipped_webpage_data)
    check('no-format failures trigger distinct TV retries before web',
          'YoutubeErrorCode.FORMATS_UNAVAILABLE -> tokenFreeRetry(current)' in routes and
          'SAMSUNG_SUFFIX -> STANDARD_TV_SUFFIX' in routes and 'STANDARD_TV_SUFFIX -> WEB_SUFFIX' in routes and
          'text.contains("requested format is not available")' in policy and 'code == YoutubeErrorCode.FORMATS_UNAVAILABLE' in policy)
    check('152 - 18 retries distinct token-free TV clients and skips embedded when switching clients',
          'youtubePlayerRefusal' in policy and '"", TV_SUFFIX -> SAMSUNG_SUFFIX' in routes and
          'SAMSUNG_SUFFIX -> STANDARD_TV_SUFFIX' in routes and 'STANDARD_TV_SUFFIX -> WEB_SUFFIX' in routes)
    check('HTTP 403 and bot checks have bounded distinct fallbacks',
          'YoutubeErrorCode.BOT_CHECK, YoutubeErrorCode.HTTP_403' in routes and 'SAMSUNG_SUFFIX -> WEB_SUFFIX' in routes and
          'WEB_SUFFIX -> RECOVERY_SUFFIX' in routes and 'RECOVERY_SUFFIX -> STANDARD_TV_SUFFIX' in routes)
    check('a single explicit rotation is retried from the original cookie snapshot',
          'YoutubeErrorCode.COOKIES_ROTATED -> when (current)' in routes and 'fun restore(): Boolean' in provider and
          'file.writeBytes(initial)' in provider and 'if (code == YoutubeErrorCode.COOKIES_ROTATED) run?.restore()' in service and
          'rotationCount >= 2' in service)
    check('route logs never expose the named set', 'YoutubeV3CookiePolicy.client(cookieRecovery)' in service and
          'client=$client' in service and 'selection.name' not in service.split('val client =', 1)[1].split('activeProcesses[id]', 1)[0])
    check('the service imports the concrete player-refusal helper', 'import com.asghar.downloader.utils.youtubePlayerRefusal' in service)
    opts = parse_options(['--simulate', '--skip-download', '--no-check-formats', '-f',
                          'bestvideo[height<=720]+bestaudio/best[height<=720]/best', '--print',
                          'video:ASGHAR_COOKIE_PLAYABLE:%(format_id)s', '--quiet', '--no-warnings']).ydl_opts
    def simulated(formats):
        output = []
        with YoutubeDL(opts) as ydl:
            ydl.to_stdout = lambda text, *args, **kwargs: output.append(str(text))
            try:
                ydl.process_ie_result({'id': 'fixture', 'title': 'fixture', 'extractor': 'fixture',
                                       'webpage_url': 'https://example.invalid/fixture', 'formats': formats})
            except Exception as error:
                return output, str(error)
        return output, ''
    storyboard = {'format_id': 'sb0', 'url': 'https://example.invalid/sb', 'ext': 'mhtml',
                  'protocol': 'mhtml', 'vcodec': 'none', 'acodec': 'none'}
    playable = {'format_id': '18', 'url': 'https://example.invalid/18', 'ext': 'mp4', 'protocol': 'https',
                'vcodec': 'avc1', 'acodec': 'mp4a', 'height': 360}
    check('storyboards alone reproduce the screenshot error and never emit a playable marker',
          simulated([storyboard])[0] == [] and 'Requested format is not available' in simulated([storyboard])[1])
    check('a playable format emits the verification marker even in simulation',
          simulated([playable]) == (['ASGHAR_COOKIE_PLAYABLE:18'], ''))
    header = '# Netscape HTTP Cookie File\n'
    rows = ('#HttpOnly_.youtube.com\tTRUE\t/\tTRUE\t4102444800\tLOGIN_INFO\tfixture-login\n'
            '.youtube.com\tTRUE\t/\tTRUE\t4102444800\tSAPISID\tfixture-auth\n')
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory) / 'cookies.txt'
        path.write_text(header + rows, encoding='utf-8')
        jar = YoutubeDLCookieJar(str(path))
        jar.load(ignore_discard=True, ignore_expires=True)
        ydl = YoutubeDL({'quiet': True})
        ydl.cookiejar = jar
        check('the bundled extractor recognizes a synthetic imported login', YoutubeIE(ydl)._has_auth_cookies)
        check('the explicit cookie option is passed through to bundled yt-dlp',
              parse_options(['--cookies', str(path)]).ydl_opts['cookiefile'] == str(path))
        from types import SimpleNamespace
        for client in (primary, recovery, format_client, standard, alternate, web):
            extractor = YoutubeIE(YoutubeDL({'quiet': True, 'extractor_args': {'youtube': {'player_client': client.split(',')}}}))
            extractor._downloader.cookiejar = jar
            extractor._jsc_director = SimpleNamespace(providers={})
            selected = extractor._get_requested_clients('https://www.youtube.com/watch?v=fixture', {}, False)
            expected = [client]
            check(f'yt-dlp selects the cookie-capable clients from {client}', selected == expected and extractor.is_authenticated)

    print('3) obsolete defaults migrate without affecting named sets or retirement')
    check('a generation invalidates unversioned defaults and the previous public export', 'DEFAULT_GENERATION = 4' in store and 'KEY_DEFAULT_GENERATION' in store and
          'prefs.getInt(KEY_DEFAULT_GENERATION, 0) >= DEFAULT_GENERATION' in store)
    check('a bundled replacement is validated and atomically replaces an existing copy', 'bundledDefault(ctx)' in store and
          'YoutubeCookieFormat.validate(raw.toString(Charsets.UTF_8))' in store and
          'if (current == null || !current.contentEquals(bundled))' in store and 'atomicReplace(target, bundled)' in store)
    check('old default failures are cleared only for the replacement', 'clearDefaultResult(ctx)' in store and
          'remove("$key.refresh")' in store and 'CookieSessionCheck.clearDead(ctx, defaultCookiesFile(ctx))' in store and
          'prefs.getString(KEY_LAST_SOURCE, null) == YoutubeCookieSource.DEFAULT.label' in store)
    check('a missing bundled asset clears only the obsolete default path', 'if (target.exists() && !target.delete()) return false' in store and
          'val target = defaultCookiesFile(ctx)' in store and 'customFilePath' not in store.split('private fun migrateLegacyDefault', 1)[1].split('private fun materializeDefaultCookies', 1)[0])
    check('current retirement and named selection are preserved; prior retirement does not block a replacement',
          'if (isDefaultRetired(ctx))' in store and 'migrateLegacyDefault(ctx)' in store and
          'putBoolean(KEY_DEFAULT_RETIRED, true)' in store and 'putInt(KEY_DEFAULT_RETIRED_GENERATION, DEFAULT_GENERATION)' in store and
          'prefs.getInt(KEY_DEFAULT_RETIRED_GENERATION, 0) < DEFAULT_GENERATION' in store and
          'val name = CookieStore.activeCustomNamePublic(ctx)' in provider and 'if (custom.usable)' in provider)
    check('the public legacy remote asset cannot restore the old default', 'legacyCookieUrl(named)' in remote and
          'COOKIE_URLS_FALLBACK' not in remote and 'path.endsWith("/app/src/main/assets/cookies/default_youtube_cookies.txt")' in remote)
    config = json.loads((ROOT / 'live-settings-v1.json').read_text(encoding='utf-8'))
    check('public settings do not point at account cookies', not config.get('cookies_url'))
    asset = 'app/src/main/assets/cookies/default_youtube_cookies.txt'
    check('the public default is not ignored by Git', asset not in (ROOT / '.gitignore').read_text(encoding='utf-8'))
    check('the public default is present for every build', (ROOT / asset).is_file())

    if FAILURES:
        print(f'FAILED: {len(FAILURES)} check(s): {", ".join(FAILURES)}')
        return 1
    print('All VPN cookie route checks passed (offline).')
    return 0


if __name__ == '__main__':
    sys.exit(main())
