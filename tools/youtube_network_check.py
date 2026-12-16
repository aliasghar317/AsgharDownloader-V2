"""Offline tests for physical Android routing in the separate yt-dlp process."""
import contextlib
import ctypes
import importlib.util
import io
import json
import os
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


def route(directory, handle=(100 << 32) | 0xcafed00d, transport='cellular'):
    directory.mkdir(parents=True, exist_ok=True)
    (directory / '.asghar_network').write_text(json.dumps({'handle': handle, 'transport': transport}), encoding='utf-8')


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
    execute = between(service, 'private fun executeTask(', 'private fun titleFromDownloadFile(')
    run_pass = between(service, 'private fun runPass(', 'private fun smallThumbnail(')
    request = between(service, 'private fun buildRequest(', 'private fun extractRealDetail(')

    print('1) Android selects a physical transport and passes the public NDK handle')
    check('the VPN transport is explicitly excluded', 'cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> null' in network)
    check('Wi-Fi, cellular and Ethernet are supported', all(f'TRANSPORT_{name}' in network for name in ('WIFI', 'CELLULAR', 'ETHERNET')))
    check('the active physical network wins; validated networks are preferred when a VPN masks it',
          'cm.activeNetwork?.let { candidate(cm, it) }' in network and 'NET_CAPABILITY_VALIDATED' in network and
          'compareByDescending<Triple<Route, Boolean, Int>>' in network)
    check('the public Android NDK handle is sent, not the private net ID',
          'route.network.getNetworkHandle()' in network and 'JSONObject().put("handle", handle)' in network and
          'handle <= 0L' in network and 'netId' not in network)
    check('the route is private and per task', 'const val FILE = ".asghar_network"' in network and
          'File(workDir, FILE)' in network and 'temporary.renameTo(file)' in network)
    check('network state permission already exists', 'android.permission.ACCESS_NETWORK_STATE' in manifest and
          'android.permission.INTERNET' in manifest)
    check('selection and preparation happen per pass, not process-wide in Java',
          'YoutubeNetworkRoute.select(this)' in run_pass and 'YoutubeNetworkRoute.prepare(workDir, network)' in run_pass and
          'bindProcessToNetwork' not in service)
    check('a selected route that cannot be written is not silently ignored',
          'if (!YoutubeNetworkRoute.prepare(workDir, network))' in run_pass and
          'NETWORK_FAILURE_MARK:configuration' in run_pass)
    check('VPN with no physical route fails explicitly rather than silently tunnelling',
          'if (network == null && isVpnActive())' in run_pass and 'no-physical-network' in run_pass)
    check('a failure to bind does not retry through cookies or another default route',
          'if (msg.contains(NETWORK_FAILURE_MARK, true)) throw' in execute and
          'networkFailure.set(reason)' in run_pass and 'raise SystemExit(2)' in read(PLUGIN))
    check('the anonymous request explicitly disables cookies and stale environment proxies',
          'if (isNoCookiesAttempt(cookieSet)) request.addOption("--no-cookies")' in request and
          'if (network != null || isNoCookiesAttempt(cookieSet)) request.addOption("--proxy=")' in request)
    check('the plugin must confirm binding before a selected route is accepted',
          'networkConfirmed.set(true)' in run_pass and 'network != null && !networkConfirmed.get()' in run_pass and
          'request.addOption("--plugin-dirs", pluginDir.absolutePath)' in request)

    print('2) the real bundled options parse without cookies or an inherited proxy')
    if str(ARCHIVE) not in sys.path:
        sys.path.insert(0, str(ARCHIVE))
    from yt_dlp import parse_options
    opts = parse_options(['--no-cookies', '--proxy=', '--source-address', '192.0.2.42']).ydl_opts
    check('--no-cookies maps to a missing cookie file', opts.get('cookiefile') is None)
    check('--proxy= is distinct from an absent proxy option', opts.get('proxy') == '' and
          parse_options([]).ydl_opts.get('proxy') is None)
    check('the physical IPv4 is passed to yt-dlp as a source address', opts.get('source_address') == '192.0.2.42')

    print('3) native binding is tested without Android or external network access')
    spec = importlib.util.spec_from_file_location('asghar_network_plugin_test', PLUGIN)
    plugin = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(plugin)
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
        check('another task without a route does not use the previous binding',
              plugin.bind_android_network(['-o', str(work_b / '%(id)s.%(ext)s')], loader) is None and not calls)
        check('no route is a normal default connection when the VPN is not active',
              plugin.bind_android_network(['-o', str(work_b / '%(id)s.%(ext)s')], loader) is None)
        failed_loader, _, _ = fake_library(-1)
        capture = io.StringIO()
        try:
            with contextlib.redirect_stdout(capture):
                plugin.bind_android_network(['-o', output], failed_loader)
        except SystemExit as error:
            check('native errors exit instead of continuing through the default route', error.code == 2 and
                  'ASGHAR_NETWORK:failed:errno:-1' in capture.getvalue(), capture.getvalue())
        else:
            check('native errors exit instead of continuing through the default route', False)
        route(work_a, 0)
        capture = io.StringIO()
        try:
            with contextlib.redirect_stdout(capture):
                plugin.bind_android_network(['-o', output], loader)
        except SystemExit as error:
            check('invalid network handles abort explicitly', error.code == 2 and 'ValueError' in capture.getvalue())
        else:
            check('invalid network handles abort explicitly', False)
        route(work_a)
        capture = io.StringIO()
        with patch('builtins.__import__', side_effect=ImportError('ctypes unavailable')):
            try:
                with contextlib.redirect_stdout(capture):
                    plugin.bind_android_network(['-o', output], loader)
            except SystemExit as error:
                check('a missing ctypes runtime aborts explicitly', error.code == 2 and 'ImportError' in capture.getvalue())
            else:
                check('a missing ctypes runtime aborts explicitly', False)

    if FAILURES:
        print(f'FAILED: {len(FAILURES)} check(s): {", ".join(FAILURES)}')
        return 1
    print('All YouTube physical-network checks passed (offline).')
    return 0


if __name__ == '__main__':
    sys.exit(main())
