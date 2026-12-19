#!/usr/bin/env bash
# The old config-live publisher is intentionally disabled: it edits an obsolete
# file and could silently send changes to the wrong repository.
set -euo pipefail
printf '%s\n' \
  'The old settings publisher is disabled; it does not edit the live file.' \
  'Edit the public file on GitHub and commit to main:' \
  'https://github.com/aliasghar317/AsgharDownloader-Settings/blob/main/live-settings-v1.json' \
  'See REMOTE_SETTINGS_GUIDE.md for validation and the supported fields.'
exit 1
