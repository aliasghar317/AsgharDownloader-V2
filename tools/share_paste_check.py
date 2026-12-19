#!/usr/bin/env python3
"""Regression checks: a share fills the field and never starts a download."""
from pathlib import Path
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parents[1]
main = (root / 'app/src/main/java/com/asghar/downloader/MainActivity.kt').read_text()
manifest = ET.parse(root / 'app/src/main/AndroidManifest.xml').getroot()
ns = '{http://schemas.android.com/apk/res/android}'
activity = next(x for x in manifest.find('application').findall('activity') if x.get(ns + 'name') == '.MainActivity')
assert activity.get(ns+'launchMode') == 'singleTask'
assert activity.get(ns+'documentLaunchMode') == 'never'
filters = activity.findall('intent-filter')
assert any(any(a.get(ns+'name') == 'android.intent.action.SEND' for a in f.findall('action')) and any(d.get(ns+'mimeType') == 'text/plain' for d in f.findall('data')) for f in filters)
assert 'startPendingShare' not in main and 'pendingSharedUrl' not in main
share = main[main.index('    override fun onNewIntent'):main.index('    private fun pasteClipboardVideoLink')]
assert 'acceptSharedIntent(intent)' in share and 'binding.etUrl.setText(url)' in share
assert not any(token in share for token in ('startSelectedDownload(', 'startService(', 'startActivity(', '"720p"'))
assert 'binding.btnDownload.setOnClickListener { onDownloadTapped() }' in main
layout = ET.parse(root / 'app/src/main/res/layout/activity_my_downloads.xml').getroot()
notice = next(x for x in layout.iter() if x.get(ns+'id') == '@+id/downloadNotice')
assert notice.tag == 'TextView' and notice.get(ns+'singleLine') == 'true'
assert notice.get(ns+'text') == 'Download starting…'
assert 'Track its progress in Downloads.' not in ET.tostring(layout, encoding='unicode')
print('Share only pastes; download remains user initiated; confirmation is one line.')

adapter = (root / 'app/src/main/java/com/asghar/downloader/adapters/DownloadsAdapter.kt').read_text()
status = adapter[adapter.index('val live = mutableListOf<String>()'):adapter.index('b.tvStatus.text = live.joinToString')]
assert status.index('task.progress') < status.index('task.speed') < status.index('task.eta')

# Launcher resources preserve both adaptive and legacy paths.
import struct
app = manifest.find('application')
assert app.get(ns+'icon') == '@mipmap/ic_launcher'
adaptive = ET.parse(root / 'app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml').getroot()
assert adaptive.tag == 'adaptive-icon'
assert adaptive.find('foreground').get(ns+'drawable') == '@drawable/ic_launcher_foreground'
foreground = (root / 'app/src/main/res/drawable-nodpi/ic_launcher_foreground.png').read_bytes()
assert foreground[:8] == b'\x89PNG\r\n\x1a\n'
assert struct.unpack('>II', foreground[16:24]) == (864, 864)
for folder, size in [('mdpi',48),('hdpi',72),('xhdpi',96),('xxhdpi',144),('xxxhdpi',192)]:
    data = (root / f'app/src/main/res/mipmap-{folder}/ic_launcher.png').read_bytes()
    assert data[:8] == b'\x89PNG\r\n\x1a\n' and struct.unpack('>II', data[16:24]) == (size, size)

# The art remains untouched: a dedicated hit target reads clipboard only on tap.
home_layout = ET.parse(root / 'app/src/main/res/layout/activity_main.xml').getroot()
paste = next(x for x in home_layout.iter() if x.get(ns+'id') == '@+id/btnPasteUrl')
assert paste.get(ns+'clickable') == 'true' and paste.get(ns+'focusable') == 'true'
assert paste.get(ns+'background') == '@drawable/bg_paste_link_feedback'
assert 'binding.btnPasteUrl.setOnClickListener' in main and 'pasteClipboardVideoLink()' in main
assert 'HomeBgSpec.LINK_TEXT_L, HomeBgSpec.LINK_B - 0.005f' in main
clipboard = main[main.index('    private fun pasteClipboardVideoLink'):main.index('    private fun startSelectedDownload')]
assert 'ClipboardVideoLinkParser.extract' in clipboard and 'clipboard.primaryClip' in clipboard
assert 'binding.etUrl.setText(url)' in clipboard and '"Paste a video link"' in clipboard
assert not any(token in clipboard for token in ('startSelectedDownload(', 'startService(', 'rgQuality.check'))
parser = (root / 'app/src/main/java/com/asghar/downloader/utils/ClipboardVideoLinkParser.kt').read_text()
assert all(domain in parser for domain in ('youtube.com', 'facebook.com', 'tiktok.com', 'instagram.com'))
assert 'uri.userInfo != null' in parser and 'text.take(32_768)' in parser
print('Clipboard chain pastes supported video-shaped links on tap with visual feedback; no auto-download.')
