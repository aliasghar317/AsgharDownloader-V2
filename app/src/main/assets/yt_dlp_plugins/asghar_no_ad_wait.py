"""Keep YouTube VOD downloads from waiting for preroll ads; cache safe resume data."""

import hashlib
import json
import os
import re
import pathlib
import shlex
import subprocess
import sys
import tempfile
import time
import urllib.parse

from yt_dlp.postprocessor.common import PostProcessor


NETWORK_FILE = '.asghar_network'


def output_directory(argv):
    directory = None
    for index, value in enumerate(argv):
        if value in ('-o', '--output') and index + 1 < len(argv):
            directory = os.path.dirname(argv[index + 1])
        elif value.startswith('--output='):
            directory = os.path.dirname(value.split('=', 1)[1])
        elif value.startswith('-o') and len(value) > 2 and not value.startswith('--'):
            directory = os.path.dirname(value[2:])
    return directory


def bind_android_network(argv=None, loader=None):
    """Android's Java process binding is not inherited by a new exec'ed Python process."""
    directory = output_directory(sys.argv if argv is None else argv)
    if not directory or not os.path.isdir(directory):
        return None
    route = os.path.join(directory, NETWORK_FILE)
    if not os.path.isfile(route):
        return None
    try:
        with open(route, encoding='utf-8') as handle:
            config = json.load(handle)
        # Old route files without a mode are never reused after an app update.
        if config.get('mode') != 'physical':
            return None
        network = int(config['handle'])
        if not 0 < network < (1 << 63):
            raise ValueError('invalid network handle')
        import ctypes

        library = (loader or ctypes.CDLL)('libandroid.so', use_errno=True)
        bind = library.android_setprocnetwork
        bind.argtypes = [ctypes.c_uint64]
        bind.restype = ctypes.c_int
        result = bind(network)
        if result != 0:
            error = ctypes.get_errno() if loader is None else 0
            reason = f'errno:{error or result}'
        else:
            transport = config.get('transport')
            if transport not in ('wifi', 'cellular', 'ethernet'):
                transport = 'physical'
            print(f'ASGHAR_NETWORK:physical:{transport}', flush=True)
            return transport
    except Exception as error:
        reason = type(error).__name__
    # VPN bypass is optional. Android's default mobile/Wi-Fi route must still work when
    # an OEM or VPN policy refuses native binding, or when ctypes is unavailable.
    print(f'ASGHAR_NETWORK:fallback:{reason}', flush=True)
    return None


# yt-dlp imports postprocessor plugins before extraction or any downloader socket is opened.
# The service passes the per-task work directory through -o; no global process state is used.
bind_android_network()


class PlayerScriptCache:
    """Bounded cache for public YouTube player scripts, not cookies or video data."""

    MAX_FILES = 4
    MAX_BYTES = 3 * 1024 * 1024
    MAX_AGE = 48 * 60 * 60

    def __init__(self, root):
        self.directory = os.path.join(root, 'asghar-player') if isinstance(root, str) and root else None

    def key(self, url):
        if not isinstance(url, str):
            return None
        parsed = urllib.parse.urlsplit(url)
        if parsed.scheme != 'https' or parsed.hostname not in {'www.youtube.com', 'youtube.com'}:
            return None
        if not parsed.path.startswith('/s/player/') or not parsed.path.endswith('.js'):
            return None
        return hashlib.sha256(parsed.path.encode()).hexdigest() + '.js'

    def path(self, url):
        key = self.key(url)
        return os.path.join(self.directory, key) if key and self.directory else None

    def load(self, url):
        path = self.path(url)
        if not path:
            return None
        try:
            stat = os.stat(path)
            if stat.st_size <= 0 or stat.st_size > self.MAX_BYTES or time.time() - stat.st_mtime > self.MAX_AGE:
                os.unlink(path)
                return None
            with open(path, encoding='utf-8') as handle:
                return handle.read()
        except (OSError, UnicodeError):
            return None

    def store(self, url, code):
        path = self.path(url)
        if not path or not isinstance(code, str) or not 1000 < len(code) <= self.MAX_BYTES:
            return
        head = code[:1024].lower()
        if '<html' in head or '<!doctype' in head:
            return
        temporary = None
        try:
            os.makedirs(self.directory, exist_ok=True)
            with tempfile.NamedTemporaryFile(mode='w', encoding='utf-8', dir=self.directory, suffix='.tmp', delete=False) as handle:
                temporary = handle.name
                handle.write(code)
            os.replace(temporary, path)
            temporary = None
            entries = sorted((entry for entry in os.scandir(self.directory) if entry.name.endswith('.js')),
                             key=lambda entry: entry.stat().st_mtime, reverse=True)
            for entry in entries[self.MAX_FILES:]:
                try:
                    os.unlink(entry.path)
                except OSError:
                    pass
        except (OSError, UnicodeError):
            pass
        finally:
            if temporary:
                try:
                    os.unlink(temporary)
                except OSError:
                    pass


def install_player_cache():
    try:
        from yt_dlp.extractor.youtube._video import YoutubeIE
    except Exception:
        return
    original = getattr(YoutubeIE, '_load_player', None)
    if not original or getattr(original, '_asghar_cached', False):
        return

    def load_player(self, video_id, player_url, fatal=True):
        cache = PlayerScriptCache(self.get_param('cachedir'))
        key = self._player_js_cache_key(player_url)
        if key in self._code_cache:
            return self._code_cache[key]
        code = cache.load(player_url)
        if code:
            self._code_cache[key] = code
            self.write_debug(f'Using cached YouTube player {key}')
            return code
        code = original(self, video_id, player_url, fatal=fatal)
        if code:
            cache.store(player_url, code)
        return code

    load_player._asghar_cached = True
    YoutubeIE._load_player = load_player


QUICKJS_TIMEOUT_SECONDS = 15


def install_bounded_quickjs():
    try:
        from yt_dlp.extractor.youtube.jsc._builtin import quickjs
    except Exception:
        return
    provider = getattr(quickjs, 'QuickJSJCP', None)
    original = getattr(provider, '_run_js_runtime', None) if provider else None
    if not original or getattr(original, '_asghar_bounded', False):
        return

    def run_js(self, stdin):
        minimum = self._QJS_MIN_RECOMMENDED[self.runtime_info.name]
        if self.runtime_info.version_tuple < minimum:
            self.logger.warning(self._QJS_WARNING_TMPL.format(
                name=self.runtime_info.name, version='.'.join(map(str, minimum))))
        temp_file = tempfile.NamedTemporaryFile(mode='w', suffix='.js', delete=False, encoding='utf-8')
        try:
            temp_file.write(stdin)
            temp_file.close()
            command = [self.runtime_info.path, '--script', temp_file.name]
            self.logger.debug(f'Running QuickJS: {shlex.join(command)}')
            print('ASGHAR_JS_START', flush=True)
            with quickjs.Popen(command, text=True, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as proc:
                try:
                    stdout, stderr = proc.communicate_or_kill(timeout=QUICKJS_TIMEOUT_SECONDS)
                except subprocess.TimeoutExpired as error:
                    print(f'ASGHAR_JS_TIMEOUT: QuickJS did not finish within {QUICKJS_TIMEOUT_SECONDS} seconds', flush=True)
                    raise quickjs.JsChallengeProviderError(
                        f'ASGHAR_JS_TIMEOUT: QuickJS did not finish within {QUICKJS_TIMEOUT_SECONDS} seconds') from error
                if proc.returncode or stderr:
                    message = f'Error running QuickJS process (returncode: {proc.returncode})'
                    if stderr:
                        message = f'{message}: {stderr.strip()}'
                    raise quickjs.JsChallengeProviderError(message)
                print('ASGHAR_JS_END', flush=True)
        finally:
            pathlib.Path(temp_file.name).unlink(missing_ok=True)
        return stdout

    run_js._asghar_bounded = True
    provider._run_js_runtime = run_js


def is_youtube_vod(info):
    extractor = str(info.get('extractor_key') or info.get('extractor') or '').lower()
    return (extractor in {'youtube', 'youtube:tab', 'youtubetab'} and
            info.get('live_status') not in {'is_live', 'is_upcoming', 'post_live'} and not info.get('is_live'))


def remove_vod_ad_wait(info):
    if not is_youtube_vod(info):
        return
    info.pop('available_at', None)
    for key in ('formats', 'requested_formats'):
        for fmt in info.get(key) or []:
            if isinstance(fmt, dict):
                fmt.pop('available_at', None)


def install_vod_no_wait():
    """Defend the actual downloader too, in case format selection copied ad timing again."""
    try:
        from yt_dlp.downloader.common import FileDownloader
    except Exception:
        return
    original = getattr(FileDownloader, 'download', None)
    if not original or getattr(original, '_asghar_vod_no_wait', False):
        return

    def download(self, filename, info_dict, subtitle=False):
        remove_vod_ad_wait(info_dict)
        return original(self, filename, info_dict, subtitle)

    download._asghar_vod_no_wait = True
    FileDownloader.download = download


# Optional acceleration must never prevent another guard or the postprocessor from registering.
try:
    install_vod_no_wait()
except Exception:
    pass
try:
    install_player_cache()
except Exception:
    pass
try:
    install_bounded_quickjs()
except Exception:
    pass


SAFE_HEADERS = {'accept', 'accept-encoding', 'accept-language', 'origin', 'referer', 'user-agent'}
INFO_FIELDS = (
    'id', 'title', 'webpage_url', 'extractor', 'extractor_key', 'duration', 'thumbnail',
    'live_status', 'is_live', 'was_live', 'age_limit', '_format_sort_fields',
)
FORMAT_FIELDS = (
    'format_id', 'url', 'ext', 'protocol', 'format', 'format_note', 'width', 'height', 'fps',
    'vcodec', 'acodec', 'abr', 'vbr', 'tbr', 'asr', 'filesize', 'filesize_approx', 'quality',
    'source_preference', 'language', 'language_preference', 'audio_channels', 'container',
    'dynamic_range', 'preference', 'has_drm', 'manifest_url', 'fragment_base_url',
)
FRAGMENT_FIELDS = ('url', 'duration', 'byte_range', 'range')


def safe_headers(headers):
    if not isinstance(headers, dict):
        return {}
    return {key: value for key, value in headers.items()
            if isinstance(key, str) and key.lower() in SAFE_HEADERS and isinstance(value, str)}


def playable_format(fmt):
    if not isinstance(fmt, dict) or not isinstance(fmt.get('url'), str) or not fmt['url'].startswith(('http://', 'https://')):
        return False
    if fmt.get('ext') == 'mhtml' or fmt.get('protocol') == 'mhtml' or str(fmt.get('format_id', '')).startswith('sb'):
        return False
    if fmt.get('vcodec') == 'images' or (fmt.get('vcodec') == 'none' and fmt.get('acodec') == 'none'):
        return False
    return True


def safe_format(fmt):
    if not playable_format(fmt):
        return None
    data = {key: fmt[key] for key in FORMAT_FIELDS if key in fmt and fmt[key] is not None}
    headers = safe_headers(fmt.get('http_headers'))
    if headers:
        data['http_headers'] = headers
    fragments = fmt.get('fragments')
    if isinstance(fragments, (list, tuple)):
        data['fragments'] = [
            {key: fragment[key] for key in FRAGMENT_FIELDS if key in fragment and fragment[key] is not None}
            for fragment in fragments if isinstance(fragment, dict) and isinstance(fragment.get('url'), str)
        ]
    return data


def safe_info(info):
    data = {key: info[key] for key in INFO_FIELDS if key in info and info[key] is not None}
    data['_type'] = 'video'
    headers = safe_headers(info.get('http_headers'))
    if headers:
        data['http_headers'] = headers
    if playable_format(info):
        data['url'] = info['url']
    formats = info.get('formats')
    if formats is None and data.get('url'):
        formats = [info]
    if isinstance(formats, (list, tuple)):
        data['formats'] = [safe for fmt in formats if (safe := safe_format(fmt)) is not None]
    return data


class AsgharNoAdWaitPP(PostProcessor):
    def __init__(self, downloader=None, cache=None):
        super().__init__(downloader)
        self.cache = cache

    def run(self, info):
        extractor = str(info.get('extractor_key') or info.get('extractor') or '').lower()
        is_facebook = extractor.startswith('facebook')
        if is_facebook and (info.get('is_live') or info.get('live_status') in {'is_live', 'is_upcoming', 'post_live'}):
            # A live stream's formats change constantly; never cache them.
            is_facebook = False
        if not is_youtube_vod(info) and not is_facebook:
            return [], info

        # yt-dlp's YouTube extractor sets this from preroll ad placements. Its downloader
        # otherwise sleeps before the first byte (and again on resume), even for a VOD.
        remove_vod_ad_wait(info)

        if self.cache and info.get('id') and info.get('webpage_url'):
            data = safe_info(info)
            if data.get('url') or data.get('formats'):
                temporary = self.cache + '.tmp'
                try:
                    with open(temporary, 'w', encoding='utf-8') as handle:
                        json.dump(data, handle, ensure_ascii=False, separators=(',', ':'))
                    os.replace(temporary, self.cache)
                except OSError:
                    # A cache failure must never prevent the actual transfer.
                    try:
                        os.remove(temporary)
                    except OSError:
                        pass
        return [], info


FB_CRAWLER_UA = 'facebookexternalhit/1.1'


def fb_meta_pairs(webpage):
    """Yield (property, content) for every meta tag, whatever the attribute order."""
    for tag in re.findall(r'<meta\b[^>]*>', webpage or '', re.IGNORECASE):
        attrs = {}
        for match in re.finditer(r'([\w:-]+)\s*=\s*["\']([^"\']*)["\']', tag):
            attrs[match.group(1).lower()] = match.group(2)
        prop = attrs.get('property') or attrs.get('name')
        if prop and attrs.get('content'):
            yield prop.lower(), attrs['content']


FB_RESCUE_MARKERS = (
    'no video found', 'login required', 'log in to', 'must log in',
    'requires authentication', 'age-restricted', 'age restricted',
    'video unavailable', 'is not available', 'unavailable',
    'video is private', 'this post is private',
)


def fb_rescue_worthy(message):
    """True when Facebook refused the page in a way the crawler may bypass."""
    text = (message or '').lower()
    return any(marker in text for marker in FB_RESCUE_MARKERS)


def fb_rescue_urls(url, video_id):
    """Page addresses worth asking Facebook's crawler for, best first."""
    urls = []
    primary = url.replace('://m.facebook.com/', '://www.facebook.com/')
    urls.append(primary)
    mbasic = re.sub(r'://(?:www|m)\.facebook\.com/', '://mbasic.facebook.com/', url)
    if mbasic not in urls:
        urls.append(mbasic)
    if video_id and str(video_id).isdigit():
        watch = 'https://www.facebook.com/watch/?v=%s' % video_id
        if watch not in urls:
            urls.append(watch)
    return urls


def _fb_info_from_page(webpage, url, video_id):
    streams = []
    seen = set()
    pending_quality = None
    meta = {}
    for prop, content in fb_meta_pairs(webpage):
        meta.setdefault(prop, content)
        if prop == 'og:video:quality':
            pending_quality = content.strip().lower()
        elif prop in ('og:video', 'og:video:url', 'og:video:secure_url', 'twitter:player:stream'):
            stream_url = content.strip()
            quality = pending_quality
            pending_quality = None
            path = stream_url.split('?', 1)[0].lower()
            if not stream_url.startswith(('http://', 'https://')) or '.mp4' not in path:
                continue
            if stream_url in seen:
                continue
            seen.add(stream_url)
            streams.append((quality, stream_url))
    if not streams:
        return None
    streams.sort(key=lambda item: 0 if item[0] == 'hd' else 1)
    quality, stream_url = streams[0]
    title = re.sub(r'\s*\|\s*Facebook\s*$', '', meta.get('og:title') or meta.get('twitter:title') or '')
    thumbnail = meta.get('og:image') or meta.get('twitter:image')
    if thumbnail and not re.search(r'\.(?:jpg|png)', thumbnail):
        thumbnail = None
    duration = None
    raw_duration = meta.get('og:video:duration')
    if raw_duration:
        try:
            duration = float(raw_duration)
        except ValueError:
            duration = None
    print('ASGHAR_FB_RESCUE:og_video', flush=True)
    return {
        'id': video_id,
        'title': title.strip() or f'Facebook video #{video_id}',
        'ext': 'mp4',
        'webpage_url': url,
        'duration': duration,
        'thumbnail': thumbnail,
        'formats': [{
            'format_id': 'og_hd' if quality == 'hd' else 'og_sd',
            'url': stream_url,
            'ext': 'mp4',
            'protocol': 'https',
            'quality': 1 if quality == 'hd' else 0,
        }],
    }


def fb_crawler_info(extractor, url, video_id):
    """Last resort for posts where Facebook sends no playable data to browsers.

    Facebook's own crawler page still carries og:video stream URLs even when
    the logged-out browser page contains no VideoConfig at all. The mbasic
    page and the clean watch address are tried as well: for many public
    posts one of them still carries the stream while the others are walled.
    A progressive MP4 from there is far better than failing a public video.
    """
    for variant in fb_rescue_urls(url, video_id):
        try:
            webpage = extractor._download_webpage(
                variant, video_id, headers={'User-Agent': FB_CRAWLER_UA})
        except Exception:
            continue
        info = _fb_info_from_page(webpage, url, video_id)
        if info:
            return info
    return None


def install_facebook_rescue():
    """Retry an empty Facebook extraction as Facebook's crawler, then via og:video.

    yt-dlp's Facebook extractor first parses the logged-out page and then a
    second 'tahoe' endpoint. For some public posts both come back without any
    playable data and it raises 'No video found...' even though the video is
    reachable. This wrapper only changes behaviour for those failures;
    every other result passes through unchanged, and when the crawler also
    finds nothing the original error is raised again.
    """
    try:
        from yt_dlp.extractor.facebook import FacebookIE
        from yt_dlp.utils import ExtractorError
    except Exception:
        return
    original = getattr(FacebookIE, '_extract_from_url', None)
    if not original or getattr(original, '_asghar_fb_rescue', False):
        return
    original_create = FacebookIE._create_request

    def _create_request(self, url_or_request, data=None, headers=None, query=None, extensions=None):
        if getattr(self, '_asghar_crawler_ua', False):
            headers = dict(headers or {})
            headers['User-Agent'] = FB_CRAWLER_UA
        return original_create(
            self, url_or_request, data=data, headers=headers,
            query=query, extensions=extensions)

    def _extract_from_url(self, url, video_id):
        try:
            return original(self, url, video_id)
        except ExtractorError as error:
            first_error = error
            if not fb_rescue_worthy(str(error)):
                raise
        print('ASGHAR_FB_RESCUE:crawler_retry', flush=True)
        self._asghar_crawler_ua = True
        try:
            return original(self, url, video_id)
        except ExtractorError as error:
            if not fb_rescue_worthy(str(error)):
                raise
        finally:
            self._asghar_crawler_ua = False
        try:
            info = fb_crawler_info(self, url, video_id)
        except Exception:
            info = None
        if info:
            return info
        raise first_error

    _extract_from_url._asghar_fb_rescue = True
    FacebookIE._create_request = _create_request
    FacebookIE._extract_from_url = _extract_from_url


try:
    install_facebook_rescue()
except Exception:
    pass


class AsgharFacebookResolutionPP(PostProcessor):
    """Add a selection-only short-edge quality to Facebook video formats.

    Reel dimensions are often portrait: 720x1280 is 720p, not 1280p. Never
    modify width/height used by yt-dlp or infer a missing dimension. This runs
    before selection in the Facebook video route only, without network calls.
    """
    def run(self, info):
        extractor = str(info.get('extractor_key') or info.get('extractor') or '')
        if not extractor.lower().startswith('facebook'):
            return [], info
        # Page posts often arrive titled "<page name> - <real title>". The
        # page name is metadata, not part of the title the user picked.
        creator = (info.get('uploader') or info.get('creator') or info.get('channel') or '').strip()
        title = info.get('title')
        if creator and isinstance(title, str) and title.strip():
            lowered = title.lower()
            for separator in (' - ', ' | ', ' · ', ' • ', ' – ', ': '):
                prefix = (creator + separator).lower()
                if lowered.startswith(prefix):
                    remainder = title[len(prefix):].strip()
                    if remainder:
                        info['title'] = remainder
                    break
        # Some extractors return one playable URL directly, without a formats list.
        for fmt in (info.get('formats') or ([info] if info.get('url') else [])):
            if not isinstance(fmt, dict) or fmt.get('vcodec') == 'none':
                continue
            width, height = fmt.get('width'), fmt.get('height')
            valid = (isinstance(width, int) and not isinstance(width, bool) and width > 0 and
                     isinstance(height, int) and not isinstance(height, bool) and height > 0)
            # yt-dlp supports 'quality' as a numeric selector. Unknown stays
            # unknown rather than guessing from an arbitrary extractor label.
            fmt['quality'] = min(width, height) if valid else None
        return [], info
