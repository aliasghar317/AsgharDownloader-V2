#!/usr/bin/env bash
#
# The settings of the app live in one file, in one branch.
#
# This script makes the work of changing that file easy. There are three
# things it can do:
#
#   bash tools/settings.sh show        show the file as it is now
#   bash tools/settings.sh edit        open the file in the editor
#   bash tools/settings.sh send        put the file on github
#   bash tools/settings.sh check       make sure the file is still good
#
# The branch is "config-live". The code of the app is not on it.
#
set -euo pipefail

REPO="https://github.com/aliasghar317/AsgharDownloader-V2.git"
BRANCH="config-live"
FILE="remote-config.json"
# The place where the file is worked on. It is kept between the commands,
# so that a change made in the editor is still there when it is sent.
WORK="${SETTINGS_WORK:-$HOME/.asghar-settings}"
mkdir -p "$WORK"

say() { printf '\n\033[1;35m%s\033[0m\n\n' "$*"; }

need() {
  command -v "$1" >/dev/null 2>&1 || {
    echo "This needs $1. Please install it and try again." >&2
    exit 1
  }
}

need git
need python3

# The file that is being worked on stays in one place, so that a change
# made in the editor is not lost before it is sent.
pull() {
  if [ -d "$WORK/repo/.git" ]; then
    cd "$WORK/repo"
    # When a change is waiting to be sent, it is left alone. Only the
    # parts that were not touched are brought up to date.
    if git diff --quiet -- "$FILE" && git diff --cached --quiet -- "$FILE"; then
      git fetch --quiet origin "$BRANCH"
      git reset --quiet --hard "origin/$BRANCH"
    fi
    return
  fi
  git clone --quiet --depth 1 --branch "$BRANCH" "$REPO" "$WORK/repo" 2>/dev/null ||
    git clone --quiet --branch "$BRANCH" "$REPO" "$WORK/repo"
  cd "$WORK/repo"
}

cmd_show() {
  pull
  say "The settings as they are now:"
  cat "$FILE"
  echo
}

cmd_edit() {
  pull
  cd "$WORK/repo"
  ${EDITOR:-nano} "$FILE"
  echo
  say "The file has been changed."
  echo "To see what changed:      bash tools/settings.sh diff"
  echo "To put it on github:      bash tools/settings.sh send"
}

# Shows what changed, so that a wrong change is seen before it is sent.
cmd_diff() {
  pull
  cd "$WORK/repo"
  git --no-pager diff --stat -- "$FILE"
  git --no-pager diff -- "$FILE"
}

cmd_check() {
  pull
  cd "$WORK/repo"
  python3 - "$FILE" <<'PY'
import json, sys
path = sys.argv[1]
try:
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
except Exception as e:
    print("The file is not good json: %s" % e)
    sys.exit(1)

problems = []

# The parts of the file that the app reads.
for key in ("message", "popup", "sections", "labels", "qualities",
            "features", "theme", "player", "downloads", "cookies",
            "dialogs", "folders", "links", "cookies_url", "ytdlp",
            "settings"):
    if key not in data:
        problems.append("the file has no '%s'" % key)

# The name of the message and the window, so that each is shown once.
for part in ("message", "popup"):
    box = data.get(part)
    if isinstance(box, dict):
        if not str(box.get("id", "")).strip():
            problems.append("the %s has no name, so it would come back every time" % part)
        if not isinstance(box.get("show"), bool):
            problems.append("the %s has no 'show' that is true or false" % part)

# The parts of the home screen.
known_sections = {"url", "quality", "ytdlp", "cookies"}
for item in data.get("sections", []):
    if item.get("id") not in known_sections:
        problems.append("the part '%s' of the home screen is not one the app knows" % item.get("id"))

# The engine of the app.
yt = data.get("ytdlp")
if isinstance(yt, dict):
    minutes = yt.get("interval_minutes")
    if not isinstance(minutes, int) or not (5 <= minutes <= 1440):
        problems.append("the 'interval_minutes' of the engine must be a "
                        "number between 5 and 1440")
    if not isinstance(yt.get("show_build"), bool):
        problems.append("the 'show_build' of the engine must be true or false")

# How the app reads the file.
st = data.get("settings")
if isinstance(st, dict):
    minutes = st.get("interval_minutes")
    if not isinstance(minutes, int) or not (5 <= minutes <= 1440):
        problems.append("the 'interval_minutes' of the settings must be a "
                        "number between 5 and 1440")

# The text that is put in the place of a hidden part of the downloads
# screen.
dl = data.get("downloads")
if isinstance(dl, dict):
    extra = dl.get("extra_text", {})
    if isinstance(extra, dict):
        for k, v in extra.items():
            if k.startswith("_"):
                continue
            if k not in ("cookies", "build"):
                problems.append("the extra text '%s' is not for a part that "
                                "the app knows" % k)
            if not isinstance(v, str) or not v.strip():
                problems.append("the extra text for '%s' is empty" % k)

# The qualities.
known_q = {"4k", "1080p", "720p", "480p", "360p", "240p", "mp3"}
for q in data.get("qualities", []):
    if str(q).lower() not in known_q:
        problems.append("the quality '%s' is not one the app knows" % q)

# The parts of the player.
known_player = {"lock", "eq", "speed", "resize", "rotate", "pip", "audio"}
for k in data.get("player", {}).get("parts", {}):
    if k not in known_player:
        problems.append("the part '%s' of the player is not one the app knows" % k)

# The sizes of the picture: only the six that exist.
for n in data.get("player", {}).get("resize_order", []):
    if n not in (1, 2, 3, 4, 5, 6):
        problems.append("the size '%s' of the picture is not one of the six" % n)

# The parts of the downloads screen.
known_dl = {"cookies", "build", "crash", "empty"}
for k in data.get("downloads", {}).get("parts", {}):
    if k not in known_dl:
        problems.append("the part '%s' of the downloads screen is not one the app knows" % k)

# The parts of the cookies screen.
known_cookies = {"help", "badge", "sets", "default", "form"}
for k in data.get("cookies", {}).get("parts", {}):
    if k not in known_cookies:
        problems.append("the part '%s' of the cookies screen is not one the app knows" % k)

# The names of the folders.
known_folders = {"downloading", "downloaded", "available", "videos",
                 "audios", "other"}
for k in data.get("folders", {}).get("labels", {}):
    if k not in known_folders:
        problems.append("the folder word '%s' is not one the app knows" % k)

# The addresses of the buttons.
for k, v in data.get("links", {}).items():
    if k.startswith("_"):
        continue
    if not str(v).startswith("https://"):
        problems.append("the address of '%s' is not a full address" % k)

# The steps of the cookies must be a list of lines.
if "steps" in data.get("cookies", {}):
    steps = data["cookies"]["steps"]
    if not isinstance(steps, list) or not all(isinstance(x, str) for x in steps):
        problems.append("the steps of the cookies must be a list of lines")

# The optional address of the cookies; do not point at the obsolete public asset.
url = str(data.get("cookies_url", ""))
if url and (not url.startswith("https://") or url.endswith("/app/src/main/assets/cookies/default_youtube_cookies.txt")):
    problems.append("the optional cookie source must be HTTPS and not the obsolete public asset")

if problems:
    print("The file has %d problem(s):" % len(problems))
    for p in problems:
        print("  - %s" % p)
    sys.exit(1)

print("The file is good. Every key is there and every name is one the app knows.")
PY
}

cmd_send() {
  pull
  cd "$WORK/repo"

  # The file has to be good before it goes up.
  python3 - "$FILE" <<'PY'
import json, sys
try:
    json.load(open(sys.argv[1], encoding="utf-8"))
except Exception as e:
    print("The file is not good json, so it was not sent: %s" % e)
    sys.exit(1)
PY

  if git diff --quiet -- "$FILE" && git diff --cached --quiet -- "$FILE"; then
    say "There is nothing to send. The file is already as it should be."
    exit 0
  fi

  git add "$FILE"
  git -c user.name="settings" -c user.email="settings@local" commit --quiet \
    -m "The settings of the app are changed"
  git push --quiet origin "$BRANCH"

  say "The settings are on github now."
  echo "The app will have them the next time it is opened."
  echo "The button 'Updates' on the home screen brings them right now."
}

case "${1:-show}" in
  show)  cmd_show  ;;
  edit)  cmd_edit  ;;
  diff)  cmd_diff  ;;
  send)  cmd_send  ;;
  check) cmd_check ;;
  *)
    echo "Usage: bash tools/settings.sh [show|edit|diff|send|check]" >&2
    exit 1
    ;;
esac
