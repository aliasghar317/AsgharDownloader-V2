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
    limits = re.findall(r'val limitMs = if \(mode == "fast"\) (\d+)_000L else (\d+)_000L', service)
    check("the watchdog limit is written down", len(limits) == 1, limits)
    if limits:
        fast_s, full_s = int(limits[0][0]), int(limits[0][1])
        check("the fast route gives up within a minute", 0 < fast_s <= 60, fast_s)
        check("the full route gives up within two minutes", 0 < full_s <= 120, full_s)
        check(
            "the full route is not allowed to sit for four minutes",
            full_s < 240,
            full_s,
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

    print()
    if FAILURES:
        print("FAILED: %d check(s): %s" % (len(FAILURES), ", ".join(FAILURES)))
        return 1
    print("All checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
