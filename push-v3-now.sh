#!/usr/bin/env bash
#
# Pushes the work of the copy into AsgharDownloader-V3 on github.
#
# Three branches are pushed:
#
#   main                           the new work
#   config-live                    the live settings file
#   arena/4dca2cd3-asghardownloader-v2   the branch of this session
#
# How to use it:
#
#   bash /home/user/AsgharDownloader-V2/push-v3-now.sh
#
# If github asks for a login, give it your own account (aliasghar317) - the
# one that owns AsgharDownloader-V3.
#
# The old repository AsgharDownloader-V2 is not touched in any way.
#
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TARGET_REPO="https://github.com/aliasghar317/AsgharDownloader-V3.git"

cd "$HERE"

echo "== 1) the branches that are already there =="
git ls-remote --heads "$TARGET_REPO" | awk '{print "     "$2"  "$1}'

push_one () {
    local branch="$1"
    echo
    echo "-- $branch --"
    if git push origin "$branch:$branch"; then
        echo "     $branch is on github"
    else
        echo
        echo "The push of $branch was not allowed."
        echo "If github asked for a login, give it your own account"
        echo "(aliasghar317) and run this script again."
        exit 1
    fi
}

push_one main
push_one config-live
push_one arena/4dca2cd3-asghardownloader-v2

echo
echo "== 2) what is on github now =="
git ls-remote --heads "$TARGET_REPO" | awk '{print "     "$2"  "$1}'

echo
echo "Done."
echo
echo "The live settings of the copy are on this page:"
echo "  https://github.com/aliasghar317/AsgharDownloader-V3/blob/config-live/remote-config.json"
