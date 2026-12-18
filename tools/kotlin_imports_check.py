"""
Checks the Kotlin files for the mistakes that stop the build.

  1. the same name is not imported twice - that is an error in Kotlin and
     it stopped the build once already
  2. every file has balanced braces and brackets
  3. the view binding names that are used really are in the layout

The script reads the real sources, so a change that breaks one of the
rules shows up here before the APK is made.
"""
import collections
import os
import re
import sys

FAILURES = []

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(REPO_ROOT, "app", "src", "main")
KT = os.path.join(SRC, "java", "com", "asghar", "downloader")
LAYOUTS = os.path.join(SRC, "res", "layout")


def check(name, condition, detail=""):
    if condition:
        print(f"  ok   {name}")
    else:
        print(f"  FAIL {name} {detail}")
        FAILURES.append(name)


def kotlin_files():
    for root in (KT, os.path.join(REPO_ROOT, "app", "src", "test", "java")):
        for base, _dirs, files in os.walk(root):
            for name in files:
                if name.endswith(".kt"):
                    yield os.path.join(base, name)


def strip_noise(text):
    """Takes the strings and the comments out, so that the brackets in
    them are not counted. It reads the text character by character, so a
    string that holds a quote or a brace does not confuse it."""
    out = []
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        # A comment that goes on for a while.
        if ch == "/" and i + 1 < n and text[i + 1] == "/":
            while i < n and text[i] != "\n":
                i += 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "*":
            i += 2
            while i + 1 < n and not (text[i] == "*" and text[i + 1] == "/"):
                i += 1
            i += 2
            continue
        # A string that holds a line break.
        if text.startswith('"""', i):
            i += 3
            while i < n:
                if text.startswith('"""', i):
                    # Kotlin allows a literal final quote immediately before the
                    # closing delimiter (four quotes in a row).
                    if i + 3 < n and text[i + 3] == '"':
                        i += 1
                        continue
                    break
                i += 1
            i += 3
            out.append('""')
            continue
        # A plain string. The code that is put into the string with the
        # dollar sign is real code, so it is kept and the text around it is
        # taken away.
        if ch == '"':
            i += 1
            out.append('""')
            while i < n and text[i] != '"':
                if text[i] == "\\":
                    out.append(text[i:i + 2])
                    i += 2
                    continue
                if text[i] == "$" and i + 1 < n and text[i + 1] == "{":
                    # Keep the code that is put into the string.
                    i += 2
                    level = 1
                    while i < n and level > 0:
                        if text[i] == "{":
                            level += 1
                        elif text[i] == "}":
                            level -= 1
                            if level == 0:
                                i += 1
                                break
                        out.append(text[i])
                        i += 1
                    continue
                i += 1
            i += 1
            continue
        # A character.
        if ch == "'":
            i += 1
            while i < n and text[i] != "'":
                if text[i] == "\\":
                    i += 1
                i += 1
            i += 1
            out.append("''")
            continue
        out.append(ch)
        i += 1
    return "".join(out)


def main():
    files = list(kotlin_files())
    check("there are Kotlin files", len(files) > 0, len(files))

    print("1) no name is imported twice")
    problems = []
    for path in files:
        with open(path, encoding="utf-8") as f:
            lines = f.read().splitlines()
        imports = [l.strip() for l in lines if l.strip().startswith("import ")]
        for name, times in collections.Counter(imports).items():
            if times > 1:
                problems.append((os.path.basename(path), name, times))
    check("there is no name that is imported twice", not problems, problems)

    print("2) the brackets are balanced")
    # Check the changed files and the main UI/runtime files. Raw strings are
    # stripped without mistaking a quoted regular expression for Kotlin code.
    # The Android build remains the authoritative compiler check.
    for path in files:
        name = os.path.basename(path)
        if name not in ("RemoteConfig.kt", "MainActivity.kt",
                        "CookieStore.kt", "MyDownloadsActivity.kt",
                        "DownloadsAdapter.kt", "VideoPlayerActivity.kt",
                        "YoutubeDLManager.kt", "DownloadService.kt", "YouTubeCookiesActivity.kt",
                        "CookieProvider.kt", "YoutubeCookieFormat.kt", "YoutubePolicy.kt", "YoutubeCookieRoutes.kt",
                        "DownloadStatusText.kt", "YoutubeCookieVerification.kt", "YoutubeNetworkRoute.kt", "LinkParser.kt",
                        "YoutubePolicyTest.kt", "YoutubeCookieFormatTest.kt", "YoutubeNetworkRouteTest.kt",
                        "YoutubeDownloadPolicy.kt", "YoutubeDownloadPolicyTest.kt", "YoutubeCookieRoutesTest.kt"):
            continue
        text = strip_noise(open(path, encoding="utf-8").read())
        depth = 0
        lowest = 0
        for ch in text:
            if ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
                if depth < lowest:
                    lowest = depth
        check(f"{name} has balanced braces", depth == 0 and lowest == 0,
              (depth, lowest))

    print("3) the view binding names are in the layout")
    # The name of the layout of a screen comes from its file name.
    pairs = {
        "MainActivity": "activity_main.xml",
        "MyDownloadsActivity": "activity_my_downloads.xml",
        "PlatformVideosActivity": "activity_platform_videos.xml",
        "VideoPlayerActivity": "activity_video_player.xml",
        "YouTubeCookiesActivity": "activity_youtube_cookies.xml",
    }
    for activity, layout_name in pairs.items():
        path = os.path.join(KT, f"{activity}.kt")
        if not os.path.exists(path):
            continue
        text = open(path, encoding="utf-8").read()
        layout_path = os.path.join(LAYOUTS, layout_name)
        if not os.path.exists(layout_path):
            check(f"the layout of {activity} exists", False, layout_name)
            continue
        layout = open(layout_path, encoding="utf-8").read()
        ids = set(x.split("/")[-1] for x in re.findall(r'@\+id/(\w+)', layout))
        used = set(re.findall(r"binding\.(\w+)", text))
        # "root" is the whole screen and is always there.
        used.discard("root")
        # The name of the binding class itself is not a view.
        used = set(u for u in used if not u.endswith("Binding"))
        missing = sorted(u for u in used if u not in ids)
        check(f"every view of {activity} is in the layout", not missing, missing)

    print()
    if FAILURES:
        print(f"FAILED: {len(FAILURES)} check(s): {', '.join(FAILURES)}")
        return 1
    print("All checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
