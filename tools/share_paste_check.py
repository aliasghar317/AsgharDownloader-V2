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
share = main[main.index('    override fun onNewIntent'):main.index('    private fun startSelectedDownload')]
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
