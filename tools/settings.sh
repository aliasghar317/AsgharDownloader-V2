#!/usr/bin/env bash
#
# The settings of the app live in ONE file, in ONE repository:
#
#     https://github.com/aliasghar317/AsgharDownloader-Settings
#     file: live-settings-v1.json   branch: main
#
# That repository is public because the installed app downloads the file
# itself; this repository can therefore stay private. This script only edits
# the settings file - it never touches the code of the app.
#
#   bash tools/settings.sh show        show the file as it is now
#   bash tools/settings.sh edit        open the file in the editor
#   bash tools/settings.sh diff        show what was changed
#   bash tools/settings.sh check       validate the file (same check as CI)
#   bash tools/settings.sh send        put the file on github
#
set -euo pipefail

REPO="https://github.com/aliasghar317/AsgharDownloader-Settings.git"
BRANCH="main"
FILE="live-settings-v1.json"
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

# The real validator lives next to the settings file, so the check that is
# run here is the same one that runs in the Settings repository CI.
cmd_check() {
  pull
  cd "$WORK/repo"
  python3 tools/validate.py "$FILE"
}

cmd_send() {
  pull
  cd "$WORK/repo"

  # The file has to be good before it goes up.
  python3 tools/validate.py "$FILE"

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
  echo "Holding the app title on the home screen brings them right now."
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
