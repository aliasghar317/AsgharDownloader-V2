"""Check that new remotely editable text is actually connected to UI code."""
import json
from pathlib import Path
root = Path(__file__).resolve().parents[1]
base = root / 'app/src/main/java/com/asghar/downloader'
config = json.loads((root/'live-settings-v1.json').read_text())
remote = (base/'utils/RemoteConfig.kt').read_text()
app = (base/'utils/App.kt').read_text()
home = (base/'MainActivity.kt').read_text()
welcome = (base/'dialogs/WelcomeDialog.kt').read_text()
downloads = (base/'MyDownloadsActivity.kt').read_text()
assert 'schema_version' in config and config['schema_version'] == 1
assert '/main/live-settings-v1.json' in remote
assert 'handler.postDelayed(this, 60_000L)' in app and 'if (started == 0) handler.removeCallbacks(check)' in app
for key in ('tagline', 'footer', 'engine_subtitle', 'cookies_subtitle'):
    assert key in config['labels'] and f'"{key}"' in home
assert 'download_starting' in config['downloads']['labels'] and '"download_starting"' in downloads
assert 'Welcome' in config['ui_text'] and 'RemoteConfig.uiText(context, "Welcome")' in welcome
for k,v in config['ui_text'].items():
    assert isinstance(v,str) and v.strip() and len(v) <= 240
    # Each entry must have an explicit call site; arbitrary JSON keys aren't executable.
    sources = list(base.rglob('*.kt'))
    assert any(('RemoteConfig.uiText(' in p.read_text() and ('"'+k+'"') in p.read_text()) for p in sources), k
print('Main source, foreground refresh and explicit remote text bindings verified.')
