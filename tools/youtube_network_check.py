"""Offline regressions for default Android routing and optional YouTube VPN bypass."""
import contextlib
import ctypes
import importlib.util
import io
import json
import sys
import tempfile
import types
from pathlib import Path
from unittest.mock import patch

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / 'app/src/main/java/com/asghar/downloader'
ARCHIVE = ROOT / 'app/src/main/res/raw/ytdlp'
PLUGIN = ROOT / 'app/src/main/assets/yt_dlp_plugins/asghar_no_ad_wait.py'
FAILURES = []


def check(name, condition, detail=''):
    if condition:
        print(f'  ok   {name}')
    else:
        print(f'  FAIL {name} {detail}')
        FAILURES.append(name)


def read(path):
    return path.read_text(encoding='utf-8')


def between(source, start, end):
    left = source.find(start)
    right = source.find(end, left + len(start)) if left >= 0 else -1
    return source[left:right] if left >= 0 and right >= 0 else ''


def route(directory, handle=(100 << 32) | 0xcafed00d, transport='cellular', mode='physical'):
    directory.mkdir(parents=True, exist_ok=True)
    data = {'handle': handle, 'transport': transport}
    if mode is not None:
        data['mode'] = mode
    (directory / '.asghar_network').write_text(json.dumps(data), encoding='utf-8')


def fake_library(result=0):
    calls = []

    def bind(value):
        calls.append(value)
        return result

    def loader(name, use_errno):
        calls.append((name, use_errno))
        return types.SimpleNamespace(android_setprocnetwork=bind)

    return loader, bind, calls


def main():
    service = read(SOURCE / 'services/DownloadService.kt')
    network = read(SOURCE / 'utils/YoutubeNetworkRoute.kt')
    manifest = read(ROOT / 'app/src/main/AndroidManifest.xml')
    plugin_source = read(PLUGIN)
    execute = between(service, 'private fun executeTask(', 'private fun titleFromDownloadFile(')
    run_pass = between(service, 'private fun runPass(', 'private fun smallThumbnail(')
    request = between(service, 'private fun buildRequest(', 'private fun extractRealDetail(')

    print('1) Android/VPN is primary; physical fallback is optional and per task')
    check('the VPN transport is explicitly excluded', 'cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> null' in network)
    check('Wi-Fi, cellular and Ethernet are supported', all(f'TRANSPORT_{name}' in network for name in ('WIFI', 'CELLULAR', 'ETHERNET')))
    check('the active physical network wins; validated networks are preferred when a VPN masks it',
          'cm.activeNetwork?.let { candidate(cm, it) }' in network and 'NET_CAPABILITY_VALIDATED' in network and
          'compareByDescending<Triple<Route, Boolean, Int>>' in network)
    check('the public Android NDK handle is sent, not the private net ID',
          'route.network.getNetworkHandle()' in network and 'put("handle", handle)' in network and
          'handle <= 0L' in network and 'netId' not in network)
    check('the route is private and per task', 'const val FILE = ".asghar_network"' in network and
          'File(workDir, FILE)' in network and 'temporary.renameTo(file)' in network)
    check('network state permission already exists', 'android.permission.ACCESS_NETWORK_STATE' in manifest and
          'android.permission.INTERNET' in manifest)
    check('VPN is detected on active and other connected networks',
          'cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }' in service and 'cm.allNetworks.any' in service)
    check('the default VPN/mobile/Wi-Fi route is used unless a physical fallback was explicitly selected',
          'platform == "YouTube" && physicalRoute != null && isVpnActive()' in run_pass and
          'YoutubeNetworkRoute.select(this)' in run_pass and 'bindProcessToNetwork' not in service)
    check('Android proxy settings are honored for VPNs that expose a proxy',
          'getLinkProperties(it)?.httpProxy' in network and 'proxy.host' in network and
          'proxy.port !in 1..65535' in network and 'http://$address:${proxy.port}' in network)
    check('stale routes are cleared when the default connection is used',
          'if (!file.exists() || file.delete())' in network and 'put("mode", "default")' in network and
          'YoutubeNetworkRoute.prepare(workDir, network)' in run_pass and 'YoutubeNetworkRoute.prepare(workDir, null)' in run_pass)
    check('preparation failure falls back instead of stopping a download',
          'if (!YoutubeNetworkRoute.prepare(workDir, network))' in run_pass and 'network = null' in run_pass and
          'NETWORK_FAILURE_MARK' not in service and 'Could not use the direct mobile/Wi-Fi connection' not in service)
    check('native failure is not fatal and later attempts use the default route',
          'ASGHAR_NETWORK:fallback:' in run_pass and 'physicalAttempted.set(true)' in run_pass and
          'NETWORK_FAILURE_MARK' not in service and 'raise SystemExit' not in plugin_source)
    check('an old plugin failure is retried on the default connection',
          'ASGHAR_NETWORK:failed:' in run_pass and 'legacyNetworkFailure.get()' in run_pass and
          'Old optional VPN plugin exited; retrying' in run_pass)
    check('physical fallback is tried once, only after the full VPN/default route is explicitly refused',
          'network == null && platform == "YouTube" && mode == "full" && isVpnActive()' in run_pass and
          'isExplicitYoutubeRefusal(failure.message)' in run_pass and 'seedDownloaded == 0L' in run_pass and
          'physicalAttempted.compareAndSet(false, true)' in run_pass and 'YoutubeNetworkRoute.defaultProxy(this) == null' in run_pass and
          'current, cookieSet, resumeInfo, physicalAttempted, fallback' in run_pass)
    check('DNS/timeouts and format errors never bypass a carrier VPN',
          'TIMEOUT_MARK' not in between(service, 'private fun isExplicitYoutubeRefusal(', 'private val PROGRESS_RE') and
          'unable to resolve' not in between(service, 'private fun isExplicitYoutubeRefusal(', 'private val PROGRESS_RE') and
          'no playable formats' not in between(service, 'private fun isExplicitYoutubeRefusal(', 'private val PROGRESS_RE'))
    check('a failed physical fallback preserves the VPN/default error',
          'throw PassFailure(false, failure)' in run_pass and 'physicalFailure.transferStarted || runtimeCorruption' in run_pass)
    check('a missing plugin is never a download failure and 403 recovery is preserved',
          'Optional YouTube plugin unavailable; continuing' in request and 'else if (network != null)' not in request and
          'if ((forbidden || verification || noFormats' in execute)
    check('the network state is per task and survives a runtime retry',
          'val physicalAttempted = java.util.concurrent.atomic.AtomicBoolean(false)' in execute and
          'setToUse, cachedForAttempt, physicalAttempted' in execute)
    check('anonymous requests disable cookies but honor Android proxy settings by default',
          'if (isNoCookiesAttempt(cookieSet)) request.addOption("--no-cookies")' in request and
          'if (physical) request.addOption("--proxy=")' in request and
          'else YoutubeNetworkRoute.defaultProxy(this)?.let { request.addOption("--proxy", it) }' in request and
          '--source-address' not in service and '--force-ipv4' not in service)

    print('2) the real bundled options preserve Android proxy routing and clear it only for physical fallback')
    if str(ARCHIVE) not in sys.path:
        sys.path.insert(0, str(ARCHIVE))
    from yt_dlp import parse_options
    opts = parse_options(['--no-cookies']).ydl_opts
    check('--no-cookies maps to a missing cookie file', opts.get('cookiefile') is None)
    check('the default request leaves proxy handling to Android/environment', opts.get('proxy') is None)
    check('an explicit Android proxy is passed unchanged',
          parse_options(['--proxy', 'http://192.0.2.1:8080']).ydl_opts.get('proxy') == 'http://192.0.2.1:8080')
    check('--proxy= is distinct from an absent proxy option', parse_options(['--proxy=']).ydl_opts.get('proxy') == '')
    check('the default request does not force a source address', opts.get('source_address') is None)

    print('3) native binding is optional and never aborts the Python plugin')
    spec = importlib.util.spec_from_file_location('asghar_network_plugin_test', PLUGIN)
    plugin = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(plugin)
    check('the plugin still registers the VOD postprocessor', hasattr(plugin, 'AsgharNoAdWaitPP'))
    with tempfile.TemporaryDirectory() as tmp:
        parent = Path(tmp)
        work_a, work_b = parent / 'task-a', parent / 'task-b'
        route(work_a)
        work_b.mkdir()
        output = str(work_a / '%(id)s.%(ext)s')
        loader, native, calls = fake_library()
        capture = io.StringIO()
        with contextlib.redirect_stdout(capture):
            result = plugin.bind_android_network(['yt-dlp', '-o', output], loader)
        check('the public 64-bit handle is passed unchanged', result == 'cellular' and calls ==
              [('libandroid.so', True), (100 << 32) | 0xcafed00d], calls)
        check('the native ABI is explicitly unsigned 64-bit and returns int', native.argtypes == [ctypes.c_uint64] and
              native.restype is ctypes.c_int)
        check('success emits a flushed, parseable confirmation', capture.getvalue().strip() == 'ASGHAR_NETWORK:physical:cellular')
        check('all wrapper output forms resolve to the work directory',
              plugin.output_directory(['-o', output]) == str(work_a) and
              plugin.output_directory([f'--output={output}']) == str(work_a) and
              plugin.output_directory([f'-o{output}']) == str(work_a))
        calls.clear()
        check('another task without a route uses Android default without native calls',
              plugin.bind_android_network(['-o', str(work_b / '%(id)s.%(ext)s')], loader) is None and not calls)
        route(work_b, mode='default')
        check('an explicit default route does not call the native API',
              plugin.bind_android_network(['-o', str(work_b / '%(id)s.%(ext)s')], loader) is None and not calls)
        route(work_b, mode=None)
        check('an old route without a mode is never reused',
              plugin.bind_android_network(['-o', str(work_b / '%(id)s.%(ext)s')], loader) is None and not calls)
        for transport in ('wifi', 'ethernet'):
            route(work_a, transport=transport)
            capture = io.StringIO()
            with contextlib.redirect_stdout(capture):
                result = plugin.bind_android_network(['-o', output], loader)
            check(f'{transport} is a supported optional physical transport',
                  result == transport and f'ASGHAR_NETWORK:physical:{transport}' in capture.getvalue())
        route(work_a)
        failed_loader, _, _ = fake_library(-1)
        capture = io.StringIO()
        with contextlib.redirect_stdout(capture):
            result = plugin.bind_android_network(['-o', output], failed_loader)
        check('native errors continue on the Android default connection', result is None and
              'ASGHAR_NETWORK:fallback:errno:-1' in capture.getvalue(), capture.getvalue())
        route(work_a, 0)
        capture = io.StringIO()
        with contextlib.redirect_stdout(capture):
            result = plugin.bind_android_network(['-o', output], loader)
        check('invalid network handles fall back without stopping', result is None and 'ValueError' in capture.getvalue())
        route(work_a)
        capture = io.StringIO()
        with patch('builtins.__import__', side_effect=ImportError('ctypes unavailable')):
            with contextlib.redirect_stdout(capture):
                result = plugin.bind_android_network(['-o', output], loader)
        check('missing ctypes falls back without stopping', result is None and 'ImportError' in capture.getvalue())
        def broken_loader(*_args, **_kwargs):
            raise RuntimeError('OEM binding unsupported')
        capture = io.StringIO()
        with contextlib.redirect_stdout(capture):
            result = plugin.bind_android_network(['-o', output], broken_loader)
        check('unexpected binding errors cannot prevent the download', result is None and 'RuntimeError' in capture.getvalue())
        check('the plugin still registers after failed binding', hasattr(plugin, 'AsgharNoAdWaitPP'))

    if FAILURES:
        print(f'FAILED: {len(FAILURES)} check(s): {", ".join(FAILURES)}')
        return 1
    print('All YouTube default-network and optional VPN routing checks passed (offline).')
    return 0


if __name__ == '__main__':
    sys.exit(main())
