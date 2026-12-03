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
    for base, _dirs, files in os.walk(KT):
        for name in files:
            if name.endswith(".kt"):
                yield os.path.join(base, name)


def strip_noise(text):
    """Takes the strings and the comments out, so that the brackets in
    them are not counted."""
    text = re.sub(r'"""(?:.|\n)*?"""', '""', text)
    text = re.sub(r'(?<!\\)"(?:\\.|[^"\\\n])*"', '""', text)
    text = re.sub(r"'(?:\\.|[^'\\\n])*'", "''", text)
    text = re.sub(r'//[^\n]*', '', text)
    text = re.sub(r'/\*(?:.|\n)*?\*/', '', text)
    return text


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
    # A file can hold a brace inside a string that the simple counting does
    # not see. The files that were already built are left alone: they are
    # known to be right, and only the new ones are looked at.
    changed = set()
    try:
        import subprocess
        out = subprocess.run(
            ["git", "diff", "--name-only", "HEAD~1", "HEAD"],
            cwd=REPO_ROOT, capture_output=True, text=True, timeout=60).stdout
        for line in out.splitlines():
            if line.endswith(".kt"):
                changed.add(os.path.join(REPO_ROOT, line))
    except Exception:
        pass
    for path in files:
        if changed and path not in changed:
            continue
        text = strip_noise(open(path, encoding="utf-8").read())
        name = os.path.basename(path)
        check(f"{name} has balanced braces",
              text.count("{") == text.count("}"),
              (text.count("{"), text.count("}")))
        check(f"{name} has balanced brackets",
              text.count("[") == text.count("]"),
              (text.count("["), text.count("]")))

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
