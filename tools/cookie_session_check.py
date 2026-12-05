"""
Checks the parts of the app that make a YouTube download fail with a clear
reason instead of sitting on "Starting" for minutes:

  1. the built-in cookies are put through the same repair as a pasted set
  2. a set whose session YouTube no longer accepts is detected and skipped
  3. the start watchdog gives up in a reasonable time and always with a reason
  4. the error message names the reason (built-in vs. own set, VPN, no cookies)

The script reads the real sources, so a change that breaks one of the rules
fails the build before an APK is produced.
"""
import os
import re
import sys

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

    print("1) the built-in cookies are repaired like a pasted set")
    materialize = store[store.find("private fun materializeDefaultCookies"):]
    materialize = materialize[:materialize.find("\n    }")]
    check(
        "the bundled copy is repaired after it is written",
        "repairUserCookiesFile" in materialize,
        materialize[:200],
    )
    check(
        "an old copy on disk is repaired as well",
        materialize.count("repairUserCookiesFile") >= 2,
        materialize.count("repairUserCookiesFile"),
    )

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
    check(
        "the download skips a set that is known to be dead",
        "deadSets" in service and "customSessionDead" in service,
    )
    check(
        "the check runs in the background and never blocks",
        "refreshInBackground" in store and "scheduleSessionCheck" in service,
    )

    print("3) the start watchdog gives up in a reasonable time")
    check("Facebook startup watchdog gives up quickly",
          'platform == "Facebook" -> 20_000L' in service and
          'platform == "Facebook" -> 5_000L' in service)
    check("YouTube quick route hands off within 15 seconds",
          'mode == "fast" -> 15_000L' in service)
    check("YouTube full route stops within 45 seconds",
          'mode == "full" -> 45_000L' in service)

    print("3b) network/VPN errors do not invalidate a signed-in session")
    check(
        "HTTP 401/403 is treated as inconclusive rather than a dead cookie",
        "if (code == 401 || code == 403) return State.DEAD" not in check_file and
        "do not prove that the cookie" in check_file,
    )
    check(
        "explicit sign-in refusals accumulate before a set is marked dead",
        "previousFailures + 1" in check_file and
        "putInt(\"$k.fail\", failures)" in check_file and
        "entry.failures == 0" in check_file,
    )
    check(
        "Facebook uses short startup retries",
        'if (platform == "Facebook")' in service and
        'request.addOption("--retries", "2")' in service and
        'request.addOption("--socket-timeout", "12")' in service and
        'platform != "Facebook" && !isResume' in service,
    )
    check(
        "VPN fast-start skips the redundant anonymous attempt",
        "val vpnConnected = isVpnActive()" in service and
        "if (vpnConnected) {\n                listOf(activeSet, \"\")" in service and
        "listOf(activeSet, \"\", NO_COOKIES)" in service,
    )
    check(
        "the quick route has the 15-second handoff bound",
        'mode == "fast" -> 15_000L' in service,
    )

    print("4) the failure always has a reason")
    check(
        "a dead built-in set has its own message",
        "asghar_dead_builtin" in service,
    )
    check(
        "a dead own set has its own message",
        "asghar_dead_custom" in service,
    )
    check(
        "the timeout message mentions the built-in cookies",
        "defaultSessionDead" in service,
    )
    check(
        "the timeout message mentions a VPN when one is on",
        "isVpnActive()" in service,
    )
    check(
        "the downloads screen shows the cookie state",
        "defaultSessionDead" in downloads and "customSessionDead" in downloads,
    )

    print("4b) download cards keep fixed geometry while task state changes")
    item_download = read(os.path.join(REPO_ROOT, "app", "src", "main", "res", "layout", "item_download.xml"))
    item_folder = read(os.path.join(REPO_ROOT, "app", "src", "main", "res", "layout", "item_folder.xml"))
    folder_row = read(os.path.join(UTILS_DIR, "..", "views", "PlatformFolderCardRow.kt"))
    check("progress cards have a fixed height", 'android:layout_height="116dp"' in item_download)
    check("progress-card status is bounded", 'android:maxLines="2"' in item_download)
    check("folder rows start at the designed 82dp before binding",
          'android:layout_height="82dp"' in item_folder and
          'android:layout_marginStart="16dp"' in item_folder and
          'android:layout_marginEnd="16dp"' in item_folder)
    check("folder rows keep the same 82dp height in every mode",
          "val rowHeight = dp(82f)" in folder_row and
          "if (imageMode)" not in folder_row)

    print("5) the app can be told apart from the old build")
    check("the app shows its own build", "tvAppBuild" in downloads)
    check("the build is written in the layout", "tvAppBuild" in read(
        os.path.join(REPO_ROOT, "app", "src", "main", "res", "layout", "activity_my_downloads.xml")
    ))
    check("the version was raised", re.search(r'versionName\s+"1\.\d+"', gradle) is not None)

    print("6) the small release build is produced by CI")
    check("the release build is minified", "minifyEnabled true" in gradle)
    check("the resources are shrunk", "shrinkResources true" in gradle)
    check("the release build is signed so it can be installed", "signingConfig signingConfigs.debug" in gradle)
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
          "app-release-v${{ steps.version.outputs.name }}" in wf)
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
    # When the route is changed, the number goes away as well.
    check("the size is cleared when the route is changed",
          'sizeLabel = ""' in svc)
    check("the size is shown while the file comes in",
          "sizeLabel = if (total > 0)" in svc)

    print("10) the cookies screen keeps its two buttons together")
    # The Save and the Clear button used to sit inside the scroll area, so
    # on a small phone they went under the navigation buttons of the phone
    # and one of them could not be pressed. They are now in a bar of their
    # own below the scroll area.
    layout = read(os.path.join(REPO_ROOT, "app", "src", "main", "res",
                               "layout", "activity_youtube_cookies.xml"))
    activity = read(os.path.join(SOURCE_DIR, "YouTubeCookiesActivity.kt"))
    check("the cookies screen is in the layout", "@+id/btnSave" in layout)
    check("the clear button is in the layout", "@+id/btnClear" in layout)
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
