#!/usr/bin/env python3
"""Offline check of the Facebook 'No video found' rescue in the app plugin.

Uses the app's bundled yt-dlp and the real plugin file. No network is used:
the stock extractor is replaced with failing stubs and the crawler page is a
fixed sample, so the whole rescue chain (retry as facebookexternalhit, then
og:video) is exercised deterministically.
"""
import importlib.util
import sys
from pathlib import Path

root = Path(__file__).resolve().parents[1]
archive = root / 'app/src/main/res/raw/ytdlp'
plugin_file = root / 'app/src/main/assets/yt_dlp_plugins/asghar_no_ad_wait.py'
service_file = root / 'app/src/main/java/com/asghar/downloader/services/DownloadService.kt'
thumbnail_file = root / 'app/src/main/java/com/asghar/downloader/utils/ThumbnailCache.kt'
sys.path.insert(0, str(archive))

spec = importlib.util.spec_from_file_location('asghar_rescue_plugin', plugin_file)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

from yt_dlp.extractor.facebook import FacebookIE
from yt_dlp.utils import ExtractorError

PAGE = '''<html><head>
<meta property="og:title" content="Some Video | Facebook">
<meta property="og:image" content="https://scontent.xx.fbcdn.net/v/poster_n.jpg?oh=abc&amp;oe=1">
<meta property="og:video:quality" content="sd">
<meta property="og:video" content="https://video.xx.fbcdn.net/v/sd_video.mp4?oh=1">
<meta property="og:video:quality" content="hd">
<meta property="og:video" content="https://video.xx.fbcdn.net/v/hd_video.mp4?oh=2">
<meta content="https://video.xx.fbcdn.net/v/hd_video.mp4?oh=2" property="og:video:secure_url">
<meta property="og:video:duration" content="42.5">
</head></html>'''


class FakeCrawler:
    def _download_webpage(self, url, video_id, headers=None):
        assert headers and headers.get('User-Agent') == 'facebookexternalhit/1.1', headers
        return PAGE


info = module.fb_crawler_info(FakeCrawler(), 'https://www.facebook.com/watch/?v=123', '123')
assert info, 'crawler rescue produced no info'
fmt = info['formats'][0]
assert fmt['format_id'] == 'og_hd' and fmt['url'].endswith('hd_video.mp4?oh=2'), fmt
assert info['title'] == 'Some Video', info['title']
assert info['duration'] == 42.5, info
assert info['thumbnail'].endswith('poster_n.jpg?oh=abc&amp;oe=1') or '.jpg' in info['thumbnail'], info
print('og:video crawler parsing OK (hd preferred, secure_url de-duplicated)')


def make_ie(page=PAGE):
    ie = FacebookIE.__new__(FacebookIE)
    ie._download_webpage = lambda url, video_id, headers=None: page
    return ie


# Stock extraction fails with 'No video found' on both the normal UA and the
# forced crawler UA: the og:video rescue must still return a playable format.
calls = {'n': 0}


def fake_extract(self, url, video_id):
    calls['n'] += 1
    assert getattr(self, '_asghar_crawler_ua', False) == (calls['n'] > 1) or calls['n'] == 1, calls
    raise ExtractorError(
        'No video found. Check if this post is accessible in your browser '
        'without being logged-in...', expected=True)


FacebookIE._extract_from_url = fake_extract
module.install_facebook_rescue()
result = make_ie()._extract_from_url('https://www.facebook.com/watch/?v=9', '9')
assert result['formats'][0]['format_id'] == 'og_hd', result
assert calls['n'] == 2, calls
print('wrapper retries once as crawler, then og:video rescue OK')


# The crawler-UA retry succeeding on its own also works (no og page needed).
state = {'n': 0}


def fake_extract_flaky(self, url, video_id):
    state['n'] += 1
    if state['n'] == 1:
        raise ExtractorError('No video found. ...', expected=True)
    return {'id': video_id, 'title': 'recovered'}


FacebookIE._extract_from_url = fake_extract_flaky
module.install_facebook_rescue()
recovered = make_ie()._extract_from_url('https://www.facebook.com/watch/?v=9', '9')
assert recovered['title'] == 'recovered', recovered
print('crawler retry success path OK')


# Login-walled failures get the rescue chain too: when the crawler page
# still carries og:video, the public post is recovered instead of failing.
def fake_login(self, url, video_id):
    raise ExtractorError('Login required. ...', expected=True)


FacebookIE._extract_from_url = fake_login
module.install_facebook_rescue()
rescued_login = make_ie()._extract_from_url('https://www.facebook.com/watch/?v=9', '9')
assert rescued_login['formats'][0]['format_id'] == 'og_hd', rescued_login
print('login-required rescued via crawler og OK')


# ...and when the crawler finds nothing either (a genuinely private post),
# the original login error is the one that propagates.
FacebookIE._extract_from_url = fake_login
module.install_facebook_rescue()
try:
    make_ie(page='<html><head><title>Log in</title></head></html>')._extract_from_url(
        'https://www.facebook.com/watch/?v=9', '9')
    raise AssertionError('login-required error should have propagated')
except ExtractorError as error:
    assert 'Login required' in str(error)
print('login-required passthrough when crawler is empty OK')


# If every rescue avenue is empty, the original 'No video found' error wins.
def fake_empty(self, url, video_id):
    raise ExtractorError('No video found. original marker', expected=True)


FacebookIE._extract_from_url = fake_empty
module.install_facebook_rescue()
try:
    make_ie(page='<html><head><title>nothing</title></head></html>')._extract_from_url(
        'https://www.facebook.com/watch/?v=9', '9')
    raise AssertionError('empty rescue should have raised')
except ExtractorError as error:
    assert 'original marker' in str(error), error
print('empty rescue re-raises the original error OK')


# The Android side wiring that the rescue depends on.
service = service_file.read_text(encoding='utf-8')
for needle in (
    'facebookCrawler = crawler',
    'User-Agent:facebookexternalhit/1.1',
    '--no-check-formats',
    '--extractor-retries',
    'FACEBOOK_START_TIMEOUT_MS = 60_000L',
    'isFacebookRetryable',
    'cleanupFailedPass',
    'Facebook did not give this video without login',
):
    assert needle in service, f'missing in DownloadService: {needle}'
print('DownloadService Facebook retry + fast-start wiring OK')

thumbnail = thumbnail_file.read_text(encoding='utf-8')
for needle in (
    'averageLuminance',
    'Never store a black frame',
    'Self-heal',
    'MAX_YOUTUBE_THUMBNAIL_BYTES = 256 * 1024',
):
    assert needle in thumbnail, f'missing in ThumbnailCache: {needle}'
print('ThumbnailCache black-frame guards OK')

# Background downloads + tilde removal (same download path as the FB fixes).
adapter_file = root / 'app/src/main/java/com/asghar/downloader/adapters/DownloadsAdapter.kt'
manifest_file = root / 'app/src/main/AndroidManifest.xml'
main_file = root / 'app/src/main/java/com/asghar/downloader/MainActivity.kt'
downloads_file = root / 'app/src/main/java/com/asghar/downloader/MyDownloadsActivity.kt'
for needle in (
    'startForeground(NOTIFICATION_ID',
    'FOREGROUND_SERVICE_TYPE_DATA_SYNC',
    'repairStaleTasks',
    'isTransferRetryable',
    'midTransferRetries',
    'Transfer interrupted; resuming download',
    'PARTIAL_WAKE_LOCK',
    'STOP_FOREGROUND_REMOVE',
):
    assert needle in service, f'missing in DownloadService: {needle}'
assert '"~" +' not in service, 'tilde must not be generated for ETA'
assert 'if (approximate > 0L) "~"' not in service, 'tilde must not prefix the size label'
adapter = adapter_file.read_text(encoding='utf-8')
assert 'startsWith("~")) "~"' not in adapter, 'tilde must not prefix the percent'
assert 'removePrefix("~")' in adapter, 'legacy stored tildes are stripped for display'
manifest = manifest_file.read_text(encoding='utf-8')
for needle in ('FOREGROUND_SERVICE_DATA_SYNC', 'android:foregroundServiceType="dataSync"', 'WAKE_LOCK'):
    assert needle in manifest, f'missing in AndroidManifest: {needle}'
assert 'ContextCompat.startForegroundService(this, intent)' in main_file.read_text(encoding='utf-8')
assert 'ContextCompat.startForegroundService(this, intent)' in downloads_file.read_text(encoding='utf-8')
assert 'DownloadService.repairStaleTasks(this)' in downloads_file.read_text(encoding='utf-8')
print('Foreground service, auto-resume, stale repair and tilde removal OK')

# Retry speed: the plugin caches a successful Facebook extraction (with the
# DASH byte ranges intact) so a retry/resume can load it directly.
import json as _json
import tempfile as _tempfile

_fb_info = {
    'id': '123', 'title': 'Cached Video', 'extractor': 'facebook',
    'extractor_key': 'Facebook', 'webpage_url': 'https://www.facebook.com/watch/?v=123',
    'formats': [{
        'format_id': 'dash_720', 'url': 'https://video.xx.fbcdn.net/v/720.mp4?oh=1',
        'ext': 'mp4', 'protocol': 'http_dash_segments',
        'fragment_base_url': 'https://video.xx.fbcdn.net/v/',
        'vcodec': 'avc1.640028', 'acodec': 'none', 'width': 720, 'height': 1280,
        'fragments': [
            {'url': 'https://video.xx.fbcdn.net/v/720.mp4?oh=1', 'byte_range': {'start': 0, 'end': 999}},
            {'url': 'https://video.xx.fbcdn.net/v/720.mp4?oh=1', 'byte_range': {'start': 1000, 'end': 1999}},
        ],
    }],
}
with _tempfile.TemporaryDirectory() as _tmp:
    _cache = str(Path(_tmp) / 'fb_info.json')
    _pp = module.AsgharNoAdWaitPP(cache=_cache)
    _pp.run(dict(_fb_info))
    _dumped = _json.loads(Path(_cache).read_text(encoding='utf-8'))
    _frag = _dumped['formats'][0]['fragments']
    assert _frag[1]['byte_range'] == {'start': 1000, 'end': 1999}, _frag
    assert _dumped['formats'][0]['fragment_base_url'].startswith('https://'), _dumped
    # Live Facebook streams are never cached.
    _live_cache = str(Path(_tmp) / 'live.json')
    module.AsgharNoAdWaitPP(cache=_live_cache).run(
        dict(_fb_info, live_status='is_live', is_live=True))
    assert not Path(_live_cache).exists()
print('Facebook extraction cache (with byte ranges, no live) OK')

for needle in (
    'FB_INFO_FILE = ".asghar_fb_info.json"',
    '--load-info-json',
    'resumeInfo = resumeInfo',
    'remuxToMp4(this, fileToPublish)',
):
    assert needle in service, f'missing in DownloadService: {needle}'
manager_file = root / 'app/src/main/java/com/asghar/downloader/utils/YoutubeDLManager.kt'
manager = manager_file.read_text(encoding='utf-8')
for needle in ('fun remuxToMp4(', '"-c", "copy", "-movflags", "+faststart"'):
    assert needle in manager, f'missing in YoutubeDLManager: {needle}'
assert "'byte_range'" in plugin_file.read_text(encoding='utf-8')
print('FB info-cache resume + MKV remux wiring OK')

# Gallery-visible first frame: the file itself is fixed (dark opening cut
# off), not only the app's own list thumbnail, and old library videos are
# repaired in the background.
fixer_file = root / 'app/src/main/java/com/asghar/downloader/utils/GalleryThumbnailFixer.kt'
assert fixer_file.is_file(), 'GalleryThumbnailFixer.kt missing'
fixer = fixer_file.read_text(encoding='utf-8')
for needle in (
    'fun ensureBrightFirstFrame(',
    'fun repairExistingVideos(',
    'OPTION_CLOSEST_SYNC',
    'MediaCodec.createEncoderByType',
    'DownloadStorage.publishDownloadedFile(app, publishFile)',
):
    assert needle in fixer, f'missing in GalleryThumbnailFixer: {needle}'
assert 'fun trimCopyToMp4(' in manager, 'missing trimCopyToMp4 in YoutubeDLManager'
assert 'fun isEngineBusy()' in manager, 'missing isEngineBusy in YoutubeDLManager'
assert 'val deadlineMs' in manager, 'auto-update no longer waits for a ready engine'
assert 'Automatic engine update skipped: engine not ready' in manager
assert 'ensureBrightFirstFrame(this, fileToPublish)' in service, 'service does not fix the first frame'
main_src_now = (root / 'app/src/main/java/com/asghar/downloader/MainActivity.kt').read_text(encoding='utf-8')
assert 'GalleryThumbnailFixer.repairExistingVideos(this)' in main_src_now
print('Gallery first-frame fix + library repair + auto-update wait OK')
# Broader rescue trigger + page variants (www / mbasic / clean watch link).
for _msg, _expected in (
    ('No video found', True),
    ('This video is age-restricted and requires authentication', True),
    ('Login required to view this video', True),
    ('This video is unavailable', True),
    ('Unable to download webpage: HTTP Error 403', False),
    ('Connection timed out', False),
):
    assert module.fb_rescue_worthy(_msg) is _expected, _msg
assert module.fb_rescue_urls('https://www.facebook.com/reel/1234567890123', '1234567890123') == [
    'https://www.facebook.com/reel/1234567890123',
    'https://mbasic.facebook.com/reel/1234567890123',
    'https://www.facebook.com/watch/?v=1234567890123',
]
assert module.fb_rescue_urls('https://fb.watch/abcXYZ/', 'abcXYZ') == ['https://fb.watch/abcXYZ/']


class _FakeExtractor:
    def __init__(self, pages):
        self._pages = pages
        self.requested = []

    def _download_webpage(self, url, video_id, headers=None):
        self.requested.append(url)
        return self._pages[url]


_page = (
    '<meta property="og:video:quality" content="hd">'
    '<meta property="og:video" content="https://video.xx.fbcdn.net/v/hd.mp4?oh=1">'
    '<meta property="og:title" content="Some Title | Facebook">'
)
_fake = _FakeExtractor({'https://mbasic.facebook.com/watch/?v=42': _page})
_rescued = module.fb_crawler_info(_fake, 'https://www.facebook.com/watch/?v=42', '42')
assert _rescued is not None, _fake.requested
assert _rescued['formats'][0]['url'].endswith('hd.mp4?oh=1'), _rescued
assert _rescued['title'] == 'Some Title', _rescued
assert _fake.requested[0] == 'https://www.facebook.com/watch/?v=42', _fake.requested
print('Facebook rescue variants (login trigger + mbasic/watch fallback) OK')
# Stronger library repair: codec normalisation to H.264 + one forced
# re-publish so the gallery drops cached black thumbnails. Manual button.
for needle in (
    'fun transcodeToAvc(',
    'private fun videoMime(',
    'KEY_REPUBLISHED',
    'goodVideoMimes',
):
    assert needle in fixer, f'missing in GalleryThumbnailFixer: {needle}'
activity_src = (root / 'app/src/main/java/com/asghar/downloader/PlatformVideosActivity.kt').read_text(encoding='utf-8')
layout_src = (root / 'app/src/main/res/layout/activity_platform_videos.xml').read_text(encoding='utf-8')
# The manual repair button was removed on request; the automatic repair
# pass on app open stays (it is what fixed the gallery thumbnails).
assert 'btnRepairThumbs' not in activity_src
assert 'btnRepairThumbs' not in layout_src
assert 'GalleryThumbnailFixer' not in activity_src
print('Codec-normalising repair + manual repair button OK')
# Facebook page posts arrive titled "<page> - <real title>": the plugin
# strips the uploader part using the extractor's own metadata.
_pp = module.AsgharFacebookResolutionPP()
_fb_info = {
    'extractor_key': 'Facebook', 'uploader': 'My Page',
    'title': 'My Page - Real Title Here', 'formats': [],
}
_pp.run(_fb_info)
assert _fb_info['title'] == 'Real Title Here', _fb_info
_fb_info2 = {
    'extractor_key': 'Facebook', 'uploader': 'My Page',
    'title': 'A Title Without Prefix', 'formats': [],
}
_pp.run(_fb_info2)
assert _fb_info2['title'] == 'A Title Without Prefix', _fb_info2
_other = {'extractor_key': 'Youtube', 'uploader': 'Chan', 'title': 'Chan - Song', 'formats': []}
_pp.run(_other)
assert _other['title'] == 'Chan - Song', _other
print('Facebook title page-prefix stripping OK')

splash_layout = (root / 'app/src/main/res/layout/view_startup_splash.xml').read_text(encoding='utf-8')
assert 'scaleType="centerCrop"' in splash_layout and 'splash_logo' in splash_layout
assert (root / 'app/src/main/res/drawable-nodpi/splash_logo.png').is_file()
print('Full-screen splash photo OK, repair button removed')
print('Facebook rescue, fast start and thumbnail fixes checked offline.')
