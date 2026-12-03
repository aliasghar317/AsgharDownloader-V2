#!/usr/bin/env bash
#
# Makes the backup copy of the app in the repository AsgharDownloader-V3.
#
# The bundle that was made here has the whole history and every branch of
# AsgharDownloader-V2. When the repository AsgharDownloader-V3 exists, this
# script copies all of it into that repository.
#
# How to use it:
#
#   1) make the empty repository AsgharDownloader-V3 on github.com
#   2) run this script
#
# The script does not touch AsgharDownloader-V2 in any way. It only reads
# from the bundle.
#
set -euo pipefail

BUNDLE="${BUNDLE:-/home/user/AsgharDownloader-V3-backup.bundle}"
WORKDIR="${WORKDIR:-/tmp/asghar-v3-copy}"
TARGET_REPO="https://github.com/aliasghar317/AsgharDownloader-V3.git"
SOURCE_REPO="https://github.com/aliasghar317/AsgharDownloader-V2.git"

if [ ! -f "$BUNDLE" ]; then
    echo "The bundle is missing: $BUNDLE"
    exit 1
fi

echo "== 1) the empty repository is checked =="
if ! git ls-remote "$TARGET_REPO" >/dev/null 2>&1; then
    echo "The repository $TARGET_REPO cannot be reached."
    echo "Make it on github.com first (it has to be empty, without a README)."
    exit 1
fi
if [ -n "$(git ls-remote "$TARGET_REPO" 2>/dev/null)" ]; then
    echo "The repository $TARGET_REPO is not empty."
    echo "It has to be empty, so that nothing is overwritten."
    exit 1
fi

echo "== 2) a copy of the code is made =="
rm -rf "$WORKDIR"
mkdir -p "$WORKDIR"
cd "$WORKDIR"
git init -q
git remote add origin "$TARGET_REPO"
git fetch -q "$BUNDLE" "+refs/*:refs/*"

echo "== 3) the branches are put in =="
# The branch of this work and the main branch. The other branches of the
# bundle are kept as well, so that nothing is lost.
for branch in $(git for-each-ref --format='%(refname:short)' refs/heads refs/remotes/origin | sort -u); do
    if git show-ref --verify --quiet "refs/remotes/origin/$branch"; then
        git branch "$branch" "refs/remotes/origin/$branch" 2>/dev/null || true
    fi
done
# The main branch of the old repository is the main branch of the copy.
if git show-ref --verify --quiet refs/remotes/origin/main; then
    git branch -f main refs/remotes/origin/main
fi

echo "== 4) the code is pushed =="
git push -q origin "refs/heads/*:refs/heads/*"
git push -q origin "refs/tags/*:refs/tags/*" || true

echo
echo "Done. The copy is in $TARGET_REPO"
echo "The old repository $SOURCE_REPO was not touched."
