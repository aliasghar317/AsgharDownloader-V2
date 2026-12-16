"""Keep YouTube VOD downloads from waiting for preroll ads; cache safe resume data."""

import json
import os
import sys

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
FRAGMENT_FIELDS = ('url', 'duration')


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
        if extractor not in {'youtube', 'youtube:tab', 'youtubetab'}:
            return [], info
        if info.get('live_status') in {'is_live', 'is_upcoming', 'post_live'} or info.get('is_live'):
            return [], info

        # yt-dlp's YouTube extractor sets this from preroll ad placements. Its downloader
        # otherwise sleeps before the first byte (and again on resume), even for a VOD.
        info.pop('available_at', None)
        for key in ('formats', 'requested_formats'):
            for fmt in info.get(key) or []:
                if isinstance(fmt, dict):
                    fmt.pop('available_at', None)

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
