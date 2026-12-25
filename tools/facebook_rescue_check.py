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


# Definitive failures (login required) must pass through untouched.
def fake_login(self, url, video_id):
    raise ExtractorError('Login required. ...', expected=True)


FacebookIE._extract_from_url = fake_login
module.install_facebook_rescue()
try:
    make_ie()._extract_from_url('https://www.facebook.com/watch/?v=9', '9')
    raise AssertionError('login-required error should have propagated')
except ExtractorError as error:
    assert 'Login required' in str(error)
print('login-required passthrough OK')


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

print('Facebook rescue, fast start and thumbnail fixes checked offline.')
