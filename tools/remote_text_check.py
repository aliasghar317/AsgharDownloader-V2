"""Static checks for the fresh live-text schema and connected controls."""
import json
import re
from pathlib import Path
root = Path(__file__).resolve().parents[1]
base = root / 'app/src/main/java/com/asghar/downloader'
config = json.loads((root/'live-settings-v1.json').read_text())
remote = (base/'utils/RemoteConfig.kt').read_text()
codec = (base/'utils/LiveSettingsCodec.kt').read_text()
app = (base/'utils/App.kt').read_text()
home = (base/'MainActivity.kt').read_text()
downloads = (base/'MyDownloadsActivity.kt').read_text()
cookies = (base/'YouTubeCookiesActivity.kt').read_text()
player = (base/'VideoPlayerActivity.kt').read_text()
adapter = (base/'adapters/DownloadsAdapter.kt').read_text()
folder_items = (base/'PlatformVideosActivity.kt').read_text()
ids = (base/'utils/LiveMessageIds.kt').read_text()
assert config['schema_version'] == 2 and 'source.opt("schema_version") != 2' in codec
assert 'https://raw.githubusercontent.com/aliasghar317/AsgharDownloader-Settings/main/live-settings-v1.json' in remote
assert 'https://raw.githubusercontent.com/aliasghar317/AsgharDownloader-V2/main/live-settings-v1.json' not in remote
assert 'handler.postDelayed(this, 60_000L)' in app and 'if (started == 0) handler.removeCallbacks(check)' in app
assert 'ui_text' not in config and 'labels' not in config
for key in ('tagline', 'footer', 'engine_subtitle', 'cookies_subtitle'):
    assert key in config['screens']['home'] and f'"{key}"' in home
assert 'download_starting' in config['screens']['downloads'] and '"download_starting"' in downloads
for key, val in config['messages'].items():
    assert re.fullmatch(r'[a-z0-9_]+', key) and isinstance(val,str) and 0 < len(val) <= 240
    assert f' to "{key}"' in ids, key
assert len(config['messages']) == ids.count(' to "')
for group,source in [('home',home),('downloads',downloads+'\n'+adapter),('download_status',adapter),('folders',adapter),('cookies',cookies),('player',player),('folder_items',folder_items),('download_progress',adapter)]:
    for key,item in config['screens'][group].items():
        if isinstance(item, dict) and 'size_sp' in item:
            assert all(field in item for field in ('text','size_sp','move_x_dp','move_y_dp'))
            # Some action keys are selected dynamically in a when expression.
            assert f'"{key}"' in source, (group,key)
            assert 'liveTextStyler.apply(' in source
            assert (item['size_sp'] is None or 5 <= item['size_sp'] <= 32) and -16 <= item['move_x_dp'] <= 16 and -16 <= item['move_y_dp'] <= 16
            assert isinstance(item['built_in_size_sp'], (int, float)) and item['built_in_size_sp'] > 0
print('Fresh schema, stable message keys, foreground refresh, and declared style bindings checked.')

welcome = (base/'dialogs/WelcomeDialog.kt').read_text()
for key in ('brand_first', 'brand_second', 'banner', 'greeting_prefix', 'greeting_first', 'greeting_second', 'message_line_1', 'message_line_2', 'button'):
    assert key in config['screens']['welcome_dialog'] and f'"{key}"' in welcome
assert 'RemoteConfig.addSettingsListener(settingsListener)' in welcome
assert 'RemoteConfig.removeSettingsListener(settingsListener)' in welcome

# Dynamic counts and sizes are values, not duplicated static text.
for key, item in config['dynamic_layouts'].items():
    if key in ('engine_date', 'home_cookie_status') or key.startswith('quality_dot_'):
        source = home
    elif key.startswith('cookie_page_'):
        source = cookies
    elif key in ('downloads_cookie_status', 'downloads_build_info', 'downloads_crash_info'):
        source = downloads
    elif key in ('platform_page_title', 'video_item_title', 'video_item_quality'):
        source = folder_items
    else:
        source = adapter
    assert f'"{key}"' in source and 'dynamicStyle(' in source
    size = item.get('size_sp')
    assert (size is None or 5 <= size <= 32) and -16 <= item['move_x_dp'] <= 16 and -16 <= item['move_y_dp'] <= 16
assert 'setQualityOffset(index, style.offsetXDp, style.offsetYDp)' in home
assert 'dynamicStyle(this, "home_cookie_status")' in home
assert 'liveTextStyler.apply(binding.btnOpenCookies' in home
assert 'RemoteConfig.dynamicStyle(this, "cookie_page_status")' in cookies
assert 'RemoteConfig.dynamicStyle(this@PlatformVideosActivity, "video_item_quality")' in folder_items
assert config['screens']['download_progress']['connecting_to_server']['text'] == 'Connecting to server, please wait…'
assert '"connecting_to_server"' in adapter
assert 'RemoteConfig.downloadsStatus(this@PlatformVideosActivity, "not_open")' in folder_items

assert config['screens']['splash']['developer_credit']['text'] == 'Developed By Ali Asghar Jatoi'
assert 'RemoteConfig.screenText(this, "splash", "developer_credit"' in home
assert 'RemoteConfig.textStyle(this, "splash", "developer_credit")' in home
assert '}, 2_000L)' in home and 'startupSplash == null' in home

splash_layout = (root / 'app/src/main/res/layout/view_startup_splash.xml').read_text()
splash_view = (root / 'app/src/main/java/com/asghar/downloader/views/SplashCreditTextView.kt').read_text()
splash_theme = (root / 'app/src/main/res/values-v31/themes.xml').read_text()
assert 'android:maxLines="1"' in splash_layout and 'android:autoSizeTextType="uniform"' in splash_layout
assert 'setShadowLayer' not in splash_view and 'Paint.Style.STROKE' in splash_view
assert 'android:windowSplashScreenAnimatedIcon' in splash_theme and '@android:color/transparent' in splash_theme

assert config['screens']['splash']['credit_ornament']['text'] == '────────── ✦ ──────────'
assert 'RemoteConfig.screenText(this, "splash", "credit_ornament"' in home
assert 'RemoteConfig.textStyle(this, "splash", "credit_ornament")' in home
assert 'startupOrnament' in splash_layout

assert 'android:layout_marginBottom="3dp"' in splash_layout
assert 'if (id != R.id.startupOrnament)' in splash_view

# Rebinding progress must not reset the marquee, while real title and remote style changes remain live.
assert 'if (b.tvFileName.text.toString() != displayedTitle) b.tvFileName.text = displayedTitle' in adapter
assert 'if (titleStyles[b.tvFileName] != titleStyle)' in adapter
assert 'titleStyles[b.tvFileName] = titleStyle' in adapter
assert 'RemoteConfig.dynamicStyle(context, "download_title")' in adapter
assert 'binding.rvMain.itemAnimator = null' in downloads
print('Download title marquee refresh and remote style updates checked.')

# Built-in defaults are obfuscated, but the existing remote JSON still wins.
defaults = (base/'utils/UiTextDefaults.kt').read_text()
codec_source = (base/'utils/LiveSettingsCodec.kt').read_text()
assert 'UiTextDefaults.get("developer_credit")' in home
assert 'android:text="Developed By Ali Asghar Jatoi"' not in splash_layout
assert 'ResourceCodec.decrypt(bytes)' in defaults and 'BuildConfig.UI_DEFAULTS_HEX' in defaults
assert 'LiveSettingsCodec.screenText(load(context), screen, key, fallback)' in remote
assert 'value?.takeIf { it.isNotBlank() && it.length <= 240 } ?: fallback' in codec_source
for key in ('brand_first', 'brand_second', 'banner', 'greeting_prefix', 'greeting_first', 'greeting_second', 'message_line_1', 'message_line_2', 'button'):
    assert f'UiTextDefaults.get("{key}")' in welcome, key
print('Obfuscated defaults and remote override bindings checked.')
