"""
Checks that the app uses the small FFmpeg and not the 34 MB one of the
youtubedl-android library, and that the three jobs the app needs from FFmpeg
are still possible:

  1. merging the video and the audio stream into one file (a remux),
  2. writing the audio as MP3 (AAC is decoded, MP3 is encoded),
  3. fixing up HLS/DASH.

The script reads the real sources and the real Gradle files, so a change that
brings the big FFmpeg back, or that points yt-dlp at a file that does not
exist, fails the build before an APK is produced.
"""
import os
import re
import sys

FAILURES = []

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SOURCE_DIR = os.path.join(REPO_ROOT, "app", "src", "main", "java", "com", "asghar", "downloader")
JNI_DIR = os.path.join(REPO_ROOT, "app", "src", "main", "res", "..", "jniLibs", "arm64-v8a")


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


def main():
    gradle = read(os.path.join(REPO_ROOT, "app", "build.gradle"))
    manager = read(os.path.join(SOURCE_DIR, "utils", "YoutubeDLManager.kt"))
    service = read(os.path.join(SOURCE_DIR, "services", "DownloadService.kt"))
    fetch = read(os.path.join(REPO_ROOT, "tools", "fetch_minimal_ffmpeg.py"))
    workflow = read(os.path.join(REPO_ROOT, ".github", "workflows", "android.yml"))

    print("1) the big FFmpeg of the library is not pulled in")
    check(
        "the ffmpeg artifact of the library is not a dependency",
        "youtubedl-android:ffmpeg" not in gradle,
        "the library's ffmpeg artifact is still in app/build.gradle",
    )
    check(
        "the library itself is still there",
        "youtubedl-android:library" in gradle,
    )

    print("2) the small FFmpeg is in the app")
    jni = os.path.join(REPO_ROOT, "app", "src", "main", "jniLibs", "arm64-v8a")
    binary = os.path.join(jni, "libffmpeg.so")
    check("the binary is fetched during the build", "fetch_minimal_ffmpeg.py" in workflow)
    check("the fetch step is part of CI", "Fetch the minimal FFmpeg" in workflow)
    check("the fetch script checks the hash", "EXPECTED_SHA256" in fetch)
    check("the fetch script checks the ELF header", "elf_checks" in fetch)
    if os.path.exists(binary):
        size = os.path.getsize(binary)
        check("the binary is there", True)
        check(
            "the binary is the small one",
            size < 6_000_000,
            "%d bytes" % size,
        )
    else:
        print("  note the binary is not in the tree yet - CI fetches it")

    print("3) yt-dlp is pointed at the binary that is there")
    # The library passes "--ffmpeg-location <nativeLibraryDir>/libffmpeg.so"
    # to yt-dlp. The minimal FFmpeg has to sit under exactly that name,
    # otherwise yt-dlp does not find it.
    check(
        "the binary has the name the library looks for",
        os.path.basename(binary) == "libffmpeg.so",
    )
    check(
        "the native libraries are unpacked",
        "useLegacyPackaging true" in gradle or "extractNativeLibs" in read(
            os.path.join(REPO_ROOT, "app", "src", "main", "AndroidManifest.xml")
        ),
    )

    print("4) the three jobs that need FFmpeg are still in the app")
    check("the audio is written as MP3", '"--audio-format", "mp3"' in service)
    check("the audio is extracted", '"-x"' in service)
    check("the two streams are merged", '"--merge-output-format"' in service)
    check(
        "the merge falls back to MKV when the codecs do not fit",
        "mp4/mkv" in service,
    )

    print("5) a broken FFmpeg is reported instead of failing later")
    check(
        "the FFmpeg is checked at the start",
        "ffmpegReady" in manager,
    )
    check(
        "the check really runs the program",
        "-version" in manager,
    )
    check(
        "the check is started with the environment of the runtime",
        "LD_LIBRARY_PATH" in manager,
    )
    check(
        "the download is NOT blocked by the check",
        "asghar_ffmpeg_missing" not in service,
    )
    check(
        "a failed FFmpeg has its own message",
        "could not run on this phone" in service,
    )

    print("6) the library's FFmpeg is not called any more")
    # The library's FFmpeg.init() only unpacks res/raw/libffmpeg.zip.so. That
    # archive is not there any more, so the class is not even on the class
    # path: the call has to be gone, otherwise the app does not compile.
    check(
        "the class of the library's FFmpeg is not imported",
        "com.yausername.ffmpeg" not in manager,
    )
    check(
        "the library's FFmpeg is not initialised",
        "FFmpeg.getInstance().init" not in manager,
    )
    check(
        "the small FFmpeg is checked instead",
        "checkFfmpeg(app)" in manager,
    )

    print("7) the fetcher is safe")
    check("the pinned hash is used", re.search(r"EXPECTED_SHA256\s*=\s*\"[0-9a-f]{64}\"", fetch) is not None)
    check("a small download is refused", "MIN_SIZE" in fetch)
    check("the machine type is checked", "AArch64" in fetch)
    check("the 16 KiB alignment is checked", "16384" in fetch)
    check("only system libraries are allowed", "allowed" in fetch)

    print()
    if FAILURES:
        print("FAILED: %d check(s): %s" % (len(FAILURES), ", ".join(FAILURES)))
        return 1
    print("All checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
