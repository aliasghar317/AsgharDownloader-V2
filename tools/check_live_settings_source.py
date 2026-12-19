"""Check the app's public settings URL and the structure accepted by the app.

No credentials are needed. Use --file for an offline check; it does not contact
or modify either repository. A successful check is not a physical-device test.
"""
import argparse
import json
import re
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / 'app/src/main/java/com/asghar/downloader/utils/RemoteConfig.kt'
EXPECTED = 'https://raw.githubusercontent.com/aliasghar317/AsgharDownloader-Settings/main/live-settings-v1.json'
MAX_BYTES = 131_072


def validate(data):
    if not data or len(data) > MAX_BYTES:
        raise ValueError('Settings file is empty or too large')
    doc = json.loads(data.decode('utf-8'))
    if not isinstance(doc, dict) or type(doc.get('schema_version')) is not int or doc['schema_version'] != 2:
        raise ValueError('Expected schema_version 2')
    screens = doc.get('screens')
    if not isinstance(screens, dict) or not isinstance(screens.get('home'), dict):
        raise ValueError('Missing screens.home')
    for group, entries in screens.items():
        if not isinstance(entries, dict):
            raise ValueError(f'Invalid screen: {group}')
        for name, item in entries.items():
            if isinstance(item, str):
                value = item
            elif isinstance(item, dict):
                value = item.get('text')
                for field in ('size_sp', 'move_x_dp', 'move_y_dp'):
                    v = item.get(field)
                    if v is not None and (not isinstance(v, (float, int)) or isinstance(v, bool)):
                        raise ValueError(f'Invalid style value: {group}.{name}.{field}')
            else:
                raise ValueError(f'Invalid screen entry: {group}.{name}')
            if not isinstance(value, str) or not value.strip() or len(value) > 240:
                raise ValueError(f'Invalid text: {group}.{name}')
            if group == 'home' and not isinstance(item, dict):
                raise ValueError(f'Home item must be an object: {name}')
    for name in ('messages', 'links', 'announcements', 'app_options'):
        if name in doc and not isinstance(doc[name], dict):
            raise ValueError(f'Invalid {name}')
    for key, value in doc.get('messages', {}).items():
        if not isinstance(value, str) or not value.strip() or len(value) > 240:
            raise ValueError(f'Invalid message: {key}')
    return doc


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--file', type=Path, help='check a local JSON file without a network request')
    args = parser.parse_args()
    match = re.search(r'private const val CONFIG_URL = "([^"]+)"', SOURCE.read_text(encoding='utf-8'))
    if not match or match.group(1) != EXPECTED:
        raise ValueError('The app is not configured for the expected public Settings repository')
    if args.file:
        data = args.file.read_bytes()
    else:
        request = urllib.request.Request(EXPECTED, headers={'User-Agent': 'AsgharDownloader-settings-check', 'Cache-Control': 'no-cache'})
        with urllib.request.urlopen(request, timeout=25) as response:
            if response.status != 200:
                raise ValueError('Settings URL did not return HTTP 200')
            data = response.read(MAX_BYTES + 1)
    validate(data)
    print('Settings URL and schema-2 data validated' + (' (local file).' if args.file else ' (public raw URL).'))


if __name__ == '__main__':
    try:
        main()
    except Exception as exc:
        print(f'Settings source check failed: {type(exc).__name__}: {exc}', file=sys.stderr)
        sys.exit(1)
