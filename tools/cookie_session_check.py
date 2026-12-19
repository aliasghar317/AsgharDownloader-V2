"""
Checks the parts of the app that make a YouTube download fail with a clear
reason instead of sitting on "Starting" for minutes:

  1. the built-in cookies are put through the same repair as a pasted set
  2. a set whose session YouTube no longer accepts is detected and skipped
  3. the start watchdog gives up in a reasonable time and always with a reason
  4. the error message names the reason without requiring a VPN or Wi-Fi

The script reads the real sources, so a change that breaks one of the rules
fails the build before an APK is produced.
"""
import hashlib
import os
import re
import sys
import tempfile

FAILURES = []

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SOURCE_DIR = os.path.join(REPO_ROOT, "app", "src", "main", "java", "com", "asghar", "downloader")
UTILS_DIR = os.path.join(SOURCE_DIR, "utils")


def check(name, condition, detail=""):
    if condition:
        print(f"  ok   {name}")
    else:
        print(f"  FAIL {name} {detail}")
        FAILURES.append(name)


def read(path):
    if not os.path.exists(path):
        return ""
    with open(path, encoding="utf-8") as f:
        return f.read()


def strip_comments(text):
    text = re.sub(r"/\*(?:.|\n)*?\*/", "", text)
    text = re.sub(r"//[^\n]*", "", text)
    return text


def main():
    store = read(os.path.join(UTILS_DIR, "CookieStore.kt"))
    check_file = read(os.path.join(UTILS_DIR, "CookieSessionCheck.kt"))
    service = read(os.path.join(SOURCE_DIR, "services", "DownloadService.kt"))
    downloads = read(os.path.join(SOURCE_DIR, "MyDownloadsActivity.kt"))
    gradle = read(os.path.join(REPO_ROOT, "app", "build.gradle"))
    workflow = read(os.path.join(REPO_ROOT, ".github", "workflows", "android.yml"))

    print("1) obsolete defaults migrate and every run gets a normalized private copy")
    provider = read(os.path.join(UTILS_DIR, "CookieProvider.kt"))
    check("only a bundled replacement or legacy migration changes the stored default",
          'if (current == null || !current.contentEquals(bundled))' in store and
          'if (!atomicReplace(target, bundled)) return@synchronized null' in store and
          'if (target.exists()) return@synchronized false' in store and
          'if (target.exists() && !target.delete()) return false' in store)
    check("normalization is applied to each private copy", 'YoutubeCookieFormat.validate' in provider and
          'temporary.writeText(validation.normalized' in provider and 'file.delete()' in provider)

    print("2) a dead session is detected")
    check("the session check file exists", len(check_file) > 0)
    check(
        "the check asks YouTube about the sign-in",
        "accounts.google.com" in check_file and "Location" in check_file,
    )
    check(
        "a live answer is cached",
        "CACHE_MS_ALIVE" in check_file,
    )
    check(
        "an unknown answer does not block a download",
        "State.UNKNOWN" in check_file,
    )
    check(
        "the built-in set has a dead-session helper",
        "fun defaultSessionDead" in store,
    )
    check(
        "a custom set has a dead-session helper",
        "fun customSessionDead" in store,
    )
    check("only local usability selects cookies", 'custom.usable' in provider and 'default.usable' in provider)
    check("downloads never schedule the legacy session probe", 'scheduleSessionCheck' not in service and
          'intentional no-op' in store)

    print("3) the start watchdog gives up in a reasonable time")
    download_policy = read(os.path.join(UTILS_DIR, "YoutubeDownloadPolicy.kt"))
    direct = re.search(r'DIRECT_TIMEOUT_MS = (\d+)_000L', download_policy)
    cookie = re.search(r'COOKIE_WINDOW_MS = (\d+)_000L', download_policy)
    check("the watchdog limits are written down", direct is not None and cookie is not None and
          'timeoutMs ?: YoutubeDownloadPolicy.DIRECT_TIMEOUT_MS' in service and
          'YoutubeDownloadPolicy.timeoutMs(activeVpn, source, cookieElapsed(), anonymousElapsed())' in service)
    if direct and cookie:
        fast_s, full_s = int(direct.group(1)), int(cookie.group(1))
        check("the direct route gives up within a minute", 0 < fast_s <= 60, fast_s)
        check("the cookie route gives up within two minutes", 0 < full_s <= 120, full_s)
        check("the cookie route is not allowed to sit for four minutes", full_s < 240, full_s)

    print("4) the failure always has a reason")
    policy = read(os.path.join(UTILS_DIR, "YoutubePolicy.kt"))
    check("rotation is explicitly classified", 'COOKIES_ROTATED' in policy and 'cookies are no longer valid' in policy)
    check("only repeated explicit rotation sets refresh", 'code == YoutubeErrorCode.COOKIES_ROTATED && rotationCount >= 2) true else null' in service and
          'rotationRoutes.add(cookieRecovery)' in service and 'rotationCount = rotationRoutes.size' in service)
    check("timeouts have a safe network message", 'YouTube did not respond in time.' in policy and 'NETWORK' in policy)
    check("VPN detection is synchronous; physical is cookie-only and direct stays on Android default", 'isVpnActive(this)' in service and
          'val vpnConnected = platform == "YouTube" && cookieFile != null && (vpnAtStart ?: isVpnActive(this))' in service and
          'val physicalRoute: YoutubeNetworkRoute.Route? = null' in service and
          'YoutubeNetworkRoute.prepare(workDir, null)' in service)
    check(
        "the downloads screen shows the cookie state",
        "defaultSessionDead" in downloads and "customSessionDead" in downloads,
    )

    print("4b) local cookie states, import UI and metadata-only verification")
    format_src = read(os.path.join(UTILS_DIR, "YoutubeCookieFormat.kt"))
    verification = read(os.path.join(UTILS_DIR, "YoutubeCookieVerification.kt"))
    activity = read(os.path.join(SOURCE_DIR, "YouTubeCookiesActivity.kt"))
    layout = read(os.path.join(REPO_ROOT, "app", "src", "main", "res", "layout", "activity_youtube_cookies.xml"))
    check("all cookie states are explicit", all(state in format_src for state in
          ('FILE_MISSING', 'EMPTY', 'BAD_FORMAT', 'NO_YOUTUBE_COOKIES', 'ALL_EXPIRED', 'OK')))
    check("JSON is explicitly rejected and Netscape is normalized", 'json = true' in format_src and
          '# Netscape HTTP Cookie File' in format_src and '#HttpOnly_' in format_src and
          r'replace("\r\n", "\n")' in format_src and 'filter { it.isNotBlank() }' in format_src and
          'if (expiryText.isEmpty()) 0L' in format_src and 'expiry == 0L || it.expiry > nowSeconds' in format_src)
    check("the URL classifier is exact and ordered", 'host in setOf(' in policy and
          '"youtube-nocookie.com"' in policy and 'COOKIES_ROTATED, BOT_CHECK, AGE_RESTRICTED, PRIVATE_OR_MEMBERS, REGION_BLOCKED' in policy)
    check("failure details are sanitized and bounded", 'Details: $details' in policy and
          'take(297)' in policy and '[redacted' in policy and 'ERROR:' in policy)
    check("file import and paste share validation", 'OpenDocument' in activity and 'CookieStore.saveCookies' in activity and
          'handleSave' in activity and '@+id/btnImport' in layout and '@+id/btnPaste' in layout and
          'Paste the full Netscape cookies.txt export here' in layout and 'Do not paste only one cookie' in layout)
    check("blank Save after import does not falsely report an empty file", 'if (draft.isBlank())' in activity and
          'Cookies are already saved.' in activity and 'Paste the full Netscape cookies.txt export or tap Import file first.' in activity and
          'Import file saves immediately.' in layout)
    check("unsaved drafts stay visible across verification callbacks", 'forcePasteBoxOpen = true' in activity and
          'etCookies.text.isNullOrBlank()' in activity and 'forcePasteBoxOpen = false' in activity and
          'forcePasteBoxOpen = false\n    }' not in activity)
    check("a transient zero-byte read is not mistaken for an empty import", 'if (read < 0) break' in activity and
          'if (read == 0)' in activity and 'OpenableColumns.SIZE' in activity and 'declaredSize > 0L' in activity)
    check("import timestamp and cookie expiry are separate and identical exports are detectable", 'imported_at' in store and
          'sameAsActive' in store and 'fingerprint(normalized' in format_src and 'sorted()' in format_src and
          'Saved: ${YoutubeCookieFormat.formatExpiry(health.savedAt / 1000L)}' in activity and
          'Earliest login expiry:' in activity and 'Export ID:' in activity)
    check("verification is single-use metadata only and never creates a Downloads row", 'lastFailedUrl.compareAndSet(url, null)' in verification and
          '--simulate' in verification and '--skip-download' in verification and 'DownloadStore' not in verification and
          'Playable video formats found with the selected cookies' in verification and 'generation != verificationGeneration' in activity and
          'video:$PLAYABLE_MARK%(format_id)s' in verification and 'playable.get()' in verification)
    check("verification captures stderr and preserves timeout diagnostics", 'execute(request, processId, true)' in verification and
          'youtubeStage(text)' in verification and 'ASGHAR_STAGE' in verification and 'FutureTask<Unit>' in verification)
    check("downloads cancel verification and block competing requests on the same VPN", 'downloads.get() > 0' in verification and
          'epoch.incrementAndGet()' in verification and 'destroyProcessById(id)' in verification and
          'if (youtube) YoutubeCookieVerification.beginDownload()' in service and
          'if (youtube) YoutubeCookieVerification.endDownload()' in service and 'cancelled()' in verification)
    check("verification shares cookie routes and retries without dropping cookies", 'YoutubeV3CookiePolicy.args(suffix)' in verification and
          'YoutubeCookieRoutes.retrySuffix(suffix, code, detail)' not in verification and
          'selection.source != YoutubeCookieSource.NONE' in verification)
    check("signed-in status matches yt-dlp's LOGIN_INFO plus API SID requirement", 'AUTH_NAMES' in format_src and
          'auth.any { it.name == "LOGIN_INFO" }' in format_src and 'auth.any { it.name in AUTH_NAMES }' in format_src)
    check("the download emits one sanitized summary", 'YT download: vpn=$vpn cookies=${youtubeSource.label} result=' in service and
          'reason=$youtubeReason' in service and service.count('YT download:') == 1 and
          'state == "paused" || state == "cancelled"' in service)
    downloads_layout = read(os.path.join(REPO_ROOT, "app", "src", "main", "res", "layout", "item_download.xml"))
    adapter = read(os.path.join(SOURCE_DIR, "adapters", "DownloadsAdapter.kt"))
    check("Downloads puts the full sanitized failure in the original marquee, not a separate panel", '@+id/tvError' in downloads_layout and
          'android:ellipsize="marquee"' in downloads_layout and 'tvErrorExpanded' not in downloads_layout and
          'statusStrip(task.error, failed = true)' in adapter and 'DownloadStatusText.forRow(text)' in adapter and
          'b.tvError.isSelected = value.isNotBlank()' in adapter and 'b.tvError.text.toString() != value' in adapter)

    print("4c) real bundled Netscape parsing and order-independent export IDs")
    archive = os.path.join(REPO_ROOT, 'app', 'src', 'main', 'res', 'raw', 'ytdlp')
    if archive not in sys.path:
        sys.path.insert(0, archive)
    from yt_dlp.cookies import YoutubeDLCookieJar
    from yt_dlp.extractor.youtube._base import YoutubeBaseInfoExtractor
    import inspect
    auth_source = inspect.getsource(YoutubeBaseInfoExtractor._has_auth_cookies.fget)
    check('the bundled yt-dlp itself requires LOGIN_INFO and an API SID',
          'LOGIN_INFO' in auth_source and 'yt_sapisid or yt_1psapisid or yt_3psapisid' in auth_source)
    header = '# Netscape HTTP Cookie File'
    rows = [
        '#HttpOnly_.youtube.com\tTRUE\t/\tTRUE\t4102444800\tLOGIN_INFO\tfixture-login',
        '.youtube.com\tTRUE\t/\tTRUE\t4102444800\tSAPISID\tfixture-auth',
        '.google.com\tTRUE\t/\tTRUE\t0\tPREF\tfixture-preference',
    ]
    def export_id(content):
        data = [line for line in content.splitlines() if line.strip() and not
                (line.lstrip().startswith('#') and not line.lstrip().lower().startswith('#httponly_'))]
        data = [line for line in data if line.split('\t', 1)[0].removeprefix('#HttpOnly_').lstrip('.') in
                {'youtube.com', 'google.com'} or line.split('\t', 1)[0].removeprefix('#HttpOnly_').endswith(('.youtube.com', '.google.com'))]
        return hashlib.sha256('\n'.join(sorted(data)).encode()).hexdigest()[:8]
    with tempfile.TemporaryDirectory() as directory:
        file = os.path.join(directory, 'cookies.txt')
        with open(file, 'w', encoding='utf-8') as handle:
            handle.write(header + '\n' + '\n'.join(rows) + '\n')
        jar = YoutubeDLCookieJar(file)
        jar.load(ignore_discard=True, ignore_expires=True)
        cookies = {cookie.name: cookie for cookie in jar}
        check('the bundled yt-dlp reads the same HttpOnly, login and session cookie format',
              {'LOGIN_INFO', 'SAPISID', 'PREF'} <= cookies.keys() and cookies['PREF'].expires is None)
    check('export ID ignores comments and row order but detects changed cookie values',
          export_id(header + '\n' + '\n'.join(rows)) == export_id('# another header\n' + '\n'.join(reversed(rows))) and
          export_id(header + '\n' + '\n'.join(rows)) == export_id(header + '\n' + '\n'.join(rows + ['.example.com\tTRUE\t/\tTRUE\t0\tOTHER\tignored'])) and
          export_id(header + '\n' + '\n'.join(rows)) != export_id(header + '\n' + '\n'.join(rows).replace('fixture-auth', 'different-auth')))

    print("5) the app can be told apart from the old build")
    check("the app shows its own build", "tvAppBuild" in downloads)
    check("the build is written in the layout", "tvAppBuild" in read(
        os.path.join(REPO_ROOT, "app", "src", "main", "res", "layout", "activity_my_downloads.xml")
    ))
    check("the version was raised", re.search(r'versionName\s+"[01]\.\d+"', gradle) is not None)

    print("6) the small release build is produced by CI")
    check("the release build is minified", "minifyEnabled true" in gradle)
    check("the resources are shrunk", "shrinkResources true" in gradle)
    check("release uses stable signing with explicit test-only fallback", all(x in gradle for x in ("signingConfig signingConfigs.stableRelease", "ASGHAR_TEST_SIGNING", "signingConfig signingConfigs.debug")))
    check("CI builds the release APK as well", "assembleRelease" in workflow)
    check("the release APK is uploaded", "app-release.apk" in workflow)
    check("the APK sizes are reported", "APK sizes" in workflow)

    print("7) the dead weight is taken out of the runtime archives")
    strip = read(os.path.join(REPO_ROOT, "strip-native.gradle"))
    check("the strip script exists", len(strip) > 0)
    check("the script is applied by the app", "strip-native.gradle" in gradle)
    check(
        "the unused QuickJS archive is removed",
        "usr/lib/quickjs/libquickjs.a" in strip,
    )
    check(
        "the Python runtime archive is rewritten",
        "lib/libpython.zip.so" in strip,
    )
    check(
        "the task runs after the build",
        "finalizedBy" in strip,
    )
    check(
        "a broken result is never put in place of a good one",
        "out.length() < before" in strip and "complete" in strip,
    )

    print("7b) the artifact carries the version of the app")
    # The name of the artifact carries the version, so that an old APK cannot
    # be taken by mistake. The downloads screen of the app shows the same
    # number.
    workflow = os.path.join(REPO_ROOT, ".github", "workflows", "android.yml")
    wf = open(workflow, encoding="utf-8").read() if os.path.exists(workflow) else ""
    check("the version is read out of the build file",
          "Read the version of the app" in wf)
    check("the release artifact carries the version",
          "app-release-v${{ steps.version.outputs.name }}" in wf and "ASGHAR_RELEASE_CERT_SHA256" in wf)
    check("the debug artifact carries the version",
          "app-debug-v${{ steps.version.outputs.name }}" in wf)

    print("8) the size of the video is only shown when it is downloaded")
    # The size of the file is known as soon as the video has been looked at.
    # It was shown at that moment, so the person saw "16.6 MB" and thought
    # the download was nearly done - and then the quick route was refused
    # and the number was gone again.
    service = os.path.join(
        REPO_ROOT, "app", "src", "main", "java", "com", "asghar", "downloader",
        "services", "DownloadService.kt")
    svc = open(service, encoding="utf-8").read() if os.path.exists(service) else ""
    info_block = svc[svc.find("before_dl:ASGHAR_INFO"):]
    info_block = info_block[:info_block.find("DESTINATION_RE.find")] if "DESTINATION_RE.find" in info_block else info_block[:1200]
    check("the size is not shown when the video is only looked at",
          "sizeLabel" not in info_block, info_block[:400])
    # A route change clears an unstarted estimate, but must not erase bytes already received.
    check("the size is cleared when a bot retry starts without data",
          'sizeLabel = if (hasBytes) task?.sizeLabel else ""' in svc and
          'progress = if (hasBytes) task?.progress else 0, status = "downloading"' in svc and
          'downloadedBytes = if (hasBytes) task?.downloadedBytes else 0L' in svc and
          'totalBytes = if (hasBytes) task?.totalBytes else 0L' in svc)
    check("the size is shown while the file comes in",
          "sizeLabel = if (total > 0)" in svc)

    print("10) the cookies screen keeps its action buttons together")
    # The Save and the Clear button used to sit inside the scroll area, so
    # on a small phone they went under the navigation buttons of the phone
    # and one of them could not be pressed. They are now in a bar of their
    # own below the scroll area.
    layout = read(os.path.join(REPO_ROOT, "app", "src", "main", "res",
                               "layout", "activity_youtube_cookies.xml"))
    activity = read(os.path.join(SOURCE_DIR, "YouTubeCookiesActivity.kt"))
    check("the cookies screen is in the layout", "@+id/btnSave" in layout)
    check("the clear button is in the layout", "@+id/btnClear" in layout)
    check("the import button is in the layout", "@+id/btnImport" in layout)
    bar_start = layout.find('@+id/cookieButtonBar')
    bar_end = layout.find("</LinearLayout>", bar_start) if bar_start >= 0 else -1
    check("the two buttons have a bar of their own", bar_start >= 0)
    if bar_start >= 0:
        bar = layout[bar_start:bar_end]
        check("the save button is in that bar", "@+id/btnSave" in bar, bar[:200])
        check("the clear button is in that bar", "@+id/btnClear" in bar, bar[:200])
        # They are next to each other, not one below the other.
        check("the two buttons are side by side",
              bar.find("@+id/btnClear") < bar.find("@+id/btnSave"))
        # The bar is small, so that both of them fit on the screen.
        check("the buttons are not too tall", 'android:layout_height="40dp"' in bar)
    # The bar is lifted above the navigation buttons of the phone.
    check("the bar is moved above the navigation buttons",
          "WindowInsetsCompat.Type.navigationBars()" in activity and
          "R.id.cookieButtonBar" in activity)

    print("11) the sound of the downloaded audio stays the same")
    # FFmpeg keeps the rate of the source when no rate is asked for, and
    # both 44100 Hz and 48000 Hz are rates that MP3 can hold. So nothing
    # must be forced here - asking for a rate resamples the sound and the
    # voice is heard as thinner and a little higher.
    service = read(os.path.join(SOURCE_DIR, "services", "DownloadService.kt"))
    check("the audio is made into an mp3", '--audio-format", "mp3"' in service)
    check("the best quality of mp3 is used", '--audio-quality", "0"' in service)
    check("no rate is forced on the sound", "ExtractAudio:-ar" not in service)
    check("no rate is asked of ffmpeg at all",
          "ExtractAudio:" not in service,
          service[service.find("--audio-format"):][:800])
    check("the sound of the video is used as it is",
          "-ar" not in service[service.find('"mp3"'):][:1200])
    # The sound comes from a real audio track, never from a silent video.
    check("a real audio track is asked for", "acodec!=none" in service)

    print()
    if FAILURES:
        print("FAILED: %d check(s): %s" % (len(FAILURES), ", ".join(FAILURES)))
        return 1
    print("All checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
