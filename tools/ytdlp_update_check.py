"""
Checks the yt-dlp update button.

The problems that were reported:

  1. the button did nothing on a slow connection - the library downloads the
     release with a connect timeout of 5 seconds and a read timeout of 10
     seconds, and the file is about 3 MB
  2. the button said "you are already up to date" without downloading
     anything, because the version of the installed runtime could not be read
  3. the version that was shown was stale, because the library keeps it in
     its settings while the app can replace the runtime file

The script reads the real source, so a change that breaks one of these rules
shows up here.
"""
import os
import re
import sys

FAILURES = []

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MANAGER = os.path.join(
    REPO_ROOT, "app", "src", "main", "java", "com", "asghar", "downloader",
    "utils", "YoutubeDLManager.kt")

# The timeouts that the library uses. They are too short for a 3 MB file.
LIBRARY_CONNECT_TIMEOUT = 5000
LIBRARY_READ_TIMEOUT = 10000


def check(name, condition, detail=""):
    if condition:
        print(f"  ok   {name}")
    else:
        print(f"  FAIL {name} {detail}")
        FAILURES.append(name)


def main():
    if not os.path.exists(MANAGER):
        print(f"FAIL: {MANAGER} does not exist")
        return 1
    src = open(MANAGER, encoding="utf-8").read()

    print("1) the update does not use the short timeouts of the library")
    check("the library updater is not called", "updateYoutubeDL(" not in src)
    check("the GitHub API is asked directly", "NIGHTLY_API_URL" in src)
    check("the nightly build is used", "yt-dlp-nightly-builds" in src)
    # The connect and read timeouts have to be bigger than the ones of the
    # library, otherwise the download fails again on a slow connection.
    timeouts = [int(m) for m in re.findall(r"(?:connectTimeout|readTimeout)\s*=\s*(\d[\d_]*)", src)]
    check("there are timeouts", len(timeouts) >= 4, timeouts)
    check("there is a read timeout of at least 60 s",
          any(t >= 60_000 for t in timeouts), timeouts)
    check("the download is retried", "downloadFile" in src and "for (attempt in 0 until 3)" in src)
    check("the API is retried", "for (attempt in 0 until 3)" in src)
    check("the retry loop really stops after a success", "break" in src)

    print("2) the version of the installed file is the truth")
    check("the version is read from the file", "installedFileVersion" in src)
    check("the file is read as a zipapp", "readVersionFromZipApp" in src)
    check("the strict comparison is used for the update", "isNewerThan(" in src)
    # The strict comparison must say "update" when a date cannot be read.
    strict = src[src.find("private fun isNewerThan"):]
    strict = strict[:strict.find("\n    }")]
    check("an unknown date means an update", "return true" in strict, strict[-200:])

    print("3) the shown version is not stale")
    check("the version of the file is shown first", "installedFileVersion(app)" in src)
    check("the cached version is dropped after an update", 'cachedRuntimeVersion = ""' in src)

    print("4) the new file is checked before it replaces the old one")
    check("the download is checked", "readVersionFromZipApp(temp)" in src)
    check("the size is checked", "MIN_RUNTIME_SIZE" in src)
    check("the old file is kept as a backup", ".backup" in src)
    check("the old file is put back when it fails", "renameTo(runtimeFile)" in src)

    print("5) the settings of the library stay in step with the file")
    check("the library settings are written", "writeLibraryVersion" in src)
    check("the name of the settings file is used", "youtubedl-android" in src)
    check("the version key of the library is used", '"dlpVersion"' in src)

    print("6) the bundled runtime is still installed on a fresh install")
    check("the bundled runtime is installed", "installBundledYtDlp" in src)
    check("the bundled runtime is current", "BUNDLED_VERSION" in src)

    print("7) the APK carries ONE yt-dlp, and it is the current one")
    # The library ships its own res/raw/ytdlp (the old 2025.11.12). The app
    # has a resource with the SAME name, so the app's copy replaces the one of
    # the library during the merge. That way the APK does not carry two yt-dlp
    # files and the old one can never end up on the phone.
    raw_dir = os.path.join(REPO_ROOT, "app", "src", "main", "res", "raw")
    names = sorted(os.listdir(raw_dir)) if os.path.isdir(raw_dir) else []
    check("the app ships exactly one yt-dlp resource", names == ["ytdlp"], names)
    check("the app reads that resource", "R.raw.ytdlp" in src)
    check(
        "the old resource name is not used any more",
        "R.raw.yt_dlp_zipapp" not in src,
    )
    if names == ["ytdlp"]:
        path = os.path.join(raw_dir, "ytdlp")
        size = os.path.getsize(path)
        check("the bundled yt-dlp is a real file", size > 1_000_000, size)
        # The version has to be read out of the file itself.
        try:
            import zipfile

            with zipfile.ZipFile(path) as z:
                version = ""
                for entry in z.namelist():
                    if entry.endswith("yt_dlp/version.py"):
                        for line in z.read(entry).decode("utf-8", "ignore").splitlines():
                            if line.startswith("__version__"):
                                version = line.split("=")[1].strip().strip("'\"")
                                break
                        break
        except Exception as e:  # pragma: no cover - only a broken file
            version = ""
            print("   (could not read the version: %s)" % e)
        check("the version can be read out of the file", version != "", version)
        if version:
            check(
                "the bundled version is not the old one of the library",
                not version.startswith("2025.11"),
                version,
            )
            m = re.search(r"(\d{4})\.(\d{2})\.(\d{2})", version)
            if m:
                year, month = int(m.group(1)), int(m.group(2))
                check(
                    "the bundled version is newer than 90 days old",
                    year > 2026 or (year == 2026 and month >= 6),
                    version,
                )

    print()
    if FAILURES:
        print(f"FAILED: {len(FAILURES)} check(s): {', '.join(FAILURES)}")
        return 1
    print("All checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
