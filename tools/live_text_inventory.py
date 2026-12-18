#!/usr/bin/env python3
"""Inventory app-authored UI literals and XML text views for live-text review.

This is a review aid, not a claim that every entry is remotely editable. It
never reads assets, cookie files, preferences, or network data.
"""
import re
from pathlib import Path
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'app/src/main'
NS = '{http://schemas.android.com/apk/res/android}'
# Only direct, fixed UI strings are counted. Dynamic values, bitmap text,
# canvas drawing and third-party errors require separate manual review.
PATTERNS = (
    re.compile(r'\.text\s*=\s*"([^"$\\]+)"'),
    re.compile(r'\.error\s*=\s*"([^"$\\]+)"'),
    re.compile(r'\.set(?:Title|Message|Text)\(\s*"([^"$\\]+)"'),
    re.compile(r'Toast\.makeText\(\s*(?:this(?:@\w+)?|context)\s*,\s*"([^"$\\]+)"'),
)

def inventory():
    for path in sorted((SRC / 'java/com/asghar/downloader').rglob('*.kt')):
        if '/services/' in path.as_posix() or '/utils/' in path.as_posix():
            continue
        for line_no, line in enumerate(path.read_text(encoding='utf-8').splitlines(), 1):
            for pattern in PATTERNS:
                for match in pattern.finditer(line):
                    yield (path.relative_to(ROOT).as_posix(), line_no, match.group(1))
    for path in sorted((SRC / 'res/layout').glob('*.xml')):
        for element in ElementTree.parse(path).iter():
            if 'EditText' in element.tag or 'RadioButton' in element.tag:
                continue
            for attr in ('text', 'hint', 'contentDescription'):
                text = element.get(NS + attr)
                if text and not text.startswith(('@', '?')):
                    yield (path.relative_to(ROOT).as_posix(), element.get(NS + 'id', '(no id)'), text)

if __name__ == '__main__':
    for path, location, value in inventory():
        print(f'{path}:{location}: {value}')
