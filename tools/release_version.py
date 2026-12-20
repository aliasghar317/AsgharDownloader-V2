#!/usr/bin/env python3
"""Allocate an Android release version from this repository's Build workflow run.

A fresh workflow run has a unique increasing run_number. Re-running an older
run is deliberately rejected for releases; start a new run instead. This does
not coordinate versions produced outside this workflow or after its deletion.
"""
import os
import re
from pathlib import Path

MAX_ANDROID_VERSION_CODE = 2_100_000_000
OFFSET = 1_000


def release_code(run_number: str, run_attempt: str, base_code: int) -> int:
    if not re.fullmatch(r'[0-9]+', run_number or '') or not re.fullmatch(r'[0-9]+', run_attempt or ''):
        raise ValueError('A valid GitHub run number and attempt are required')
    number, attempt = int(run_number), int(run_attempt)
    if number < 1 or attempt != 1:
        raise ValueError('Start a fresh workflow run for a release; do not rerun an old one')
    result = OFFSET + number
    if result <= base_code or result > MAX_ANDROID_VERSION_CODE:
        raise ValueError('Automatic version is not greater than the app baseline or is too large')
    return result


def main() -> None:
    gradle = (Path(__file__).resolve().parents[1] / 'app/build.gradle').read_text(encoding='utf-8')
    matches = re.findall(r'^\s*versionCode\s+(\d+)\s*$', gradle, re.MULTILINE)
    if len(matches) != 1:
        raise ValueError('Exactly one numeric baseline versionCode is required')
    code = release_code(os.environ.get('GITHUB_RUN_NUMBER', ''),
                        os.environ.get('GITHUB_RUN_ATTEMPT', ''), int(matches[0]))
    print(code)


if __name__ == '__main__':
    main()
