#!/usr/bin/env python3
"""Offline test of Facebook Reel selection using the app's actual yt-dlp and plugin."""
import importlib.util
import sys
import tempfile
import shutil
from pathlib import Path

root = Path(__file__).resolve().parents[1]
archive = root / 'app/src/main/res/raw/ytdlp'
plugin_file = root / 'app/src/main/assets/yt_dlp_plugins/asghar_no_ad_wait.py'
sys.path.insert(0, str(archive))
from yt_dlp import YoutubeDL, parse_options
from yt_dlp.globals import plugin_dirs
from yt_dlp.plugins import load_all_plugins
from yt_dlp.postprocessor import get_postprocessor

spec = importlib.util.spec_from_file_location('asghar_facebook_test', plugin_file)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
processor = module.AsgharFacebookResolutionPP()
selector = 'bv*[quality<=720]+ba/b[quality<=720]/bv*[quality<=?720]+ba/b[quality<=?720]'
sort = ['res:720', 'proto', 'ext:mp4:m4a', 'vcodec:h264', 'acodec:aac']

def video(name, width=None, height=None, protocol='https'):
    return {'format_id': name, 'url': 'https://example.invalid/' + name, 'ext': 'mp4',
            'vcodec': 'avc1', 'acodec': 'mp4a', 'protocol': protocol,
            'width': width, 'height': height, 'quality': -3}

def select(formats):
    info = {'extractor_key': 'Facebook', 'formats': formats}
    with YoutubeDL({'quiet': True, 'no_warnings': True, 'format_sort': sort, 'format_sort_force': True}) as ydl:
        # yt-dlp sorts before the pre_process stage and selects afterward.
        ydl.sort_formats(info)
        processor.run(info)
        return ydl._select_formats(info['formats'], ydl.build_format_selector(selector))

def chosen(formats):
    result = select(formats)
    return result[0] if result else None

p720 = video('portrait720', 720, 1280)
p480 = video('portrait480', 480, 854)
landscape = video('landscape360', 640, 360)
unknown = video('unknown')
selected = chosen([p480, landscape, p720, unknown])
assert selected and selected['format_id'] == 'portrait720', selected
assert (p720['width'], p720['height'], p720['quality']) == (720, 1280, 720)
selected = chosen([p480, landscape, unknown])
assert selected and selected['format_id'] == 'portrait480', selected
assert chosen([video('large', 1080, 1920)]) is None
assert chosen([video('unknown')])['format_id'] == 'unknown'
assert chosen([video('landscape720', 1280, 720), video('landscape480', 854, 480)])['format_id'] == 'landscape720'
non_fb = {'extractor_key': 'Youtube', 'formats': [video('yt', 720, 1280)]}
processor.run(non_fb)
assert non_fb['formats'][0]['quality'] == -3
partial = video('partial', 720, None)
processor.run({'extractor_key': 'FacebookReel', 'formats': [partial]})
assert partial['quality'] is None
single = dict(video('single', 720, 1280), extractor_key='FacebookReel')
processor.run(single)
assert single['quality'] == 720 and single['height'] == 1280
audio = {'format_id': 'audio', 'url': 'https://example.invalid/audio', 'vcodec': 'none', 'acodec': 'mp4a', 'quality': 7}
processor.run({'extractor_key': 'Facebook', 'formats': [audio]})
assert audio['quality'] == 7

# Verify the bundled yt-dlp really discovers the same postprocessor on Android's plugin layout.
with tempfile.TemporaryDirectory() as tmp:
    plugin_root = Path(tmp)
    target = plugin_root / 'asghar/yt_dlp_plugins/postprocessor/asghar_no_ad_wait.py'
    target.parent.mkdir(parents=True)
    shutil.copy2(plugin_file, target)
    parsed = parse_options(['--plugin-dirs', str(plugin_root), '--use-postprocessor',
                            'AsgharFacebookResolution:when=pre_process', '--quiet'])
    plugin_dirs.value = parsed.options.plugin_dirs
    load_all_plugins()
    assert get_postprocessor('AsgharFacebookResolution').__name__ == 'AsgharFacebookResolutionPP'
    info = {'extractor_key': 'FacebookReel', 'formats': [video('reel', 480, 854)]}
    with YoutubeDL(parsed.ydl_opts) as ydl:
        processed, _ = ydl.pre_process(info)
    assert processed['formats'][0]['quality'] == 480

service = (root / 'app/src/main/java/com/asghar/downloader/services/DownloadService.kt').read_text()
assert 'AsgharFacebookResolution:when=pre_process' in service
assert 'VideoQualityPolicy.facebookResolution(width, height)' in service
assert 'bv*[quality<=$h]+ba/b[quality<=$h]/bv*[quality<=?$h]+ba/b[quality<=?$h]' in service
assert 'if ((youtube || platform == "Facebook") && quality != "mp3")' in service
assert service.index('VideoQualityPolicy.acceptsFallback(quality, actualHeight)') < service.index('DownloadStorage.publishDownloadedFile')
print('Facebook portrait and landscape selection, plugin loading, verified quality and fallback checked offline.')
