"""Validate the bundled public default without printing cookie values or contacting YouTube."""
import argparse
import hashlib
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ARCHIVE = ROOT / 'app/src/main/res/raw/ytdlp'
ASSET = 'assets/cookies/default_youtube_cookies.txt'
SOURCE = ROOT / 'app/src/main' / ASSET
EXPECTED_SHA256 = '7366c3e794d359e00a8061632c37431828be8823cf5eaf3f51c48a614a4cca56'


def validate(data):
    if not data or len(data) > 2 * 1024 * 1024:
        raise ValueError('Bundled default is missing or too large')
    if hashlib.sha256(data).hexdigest() != EXPECTED_SHA256:
        raise ValueError('Bundled default is not the latest approved replacement')
    try:
        text = data.decode('utf-8-sig')
    except UnicodeDecodeError as error:
        raise ValueError('Bundled default is not UTF-8') from error
    if not text.startswith('# Netscape HTTP Cookie File'):
        raise ValueError('Bundled default is not a Netscape export')
    rows = [line for line in text.splitlines() if line and (not line.startswith('#') or line.startswith('#HttpOnly_'))]
    if not rows or any(len(line.split('\t')) != 7 for line in rows):
        raise ValueError('Bundled default contains malformed rows')
    if str(ARCHIVE) not in sys.path:
        sys.path.insert(0, str(ARCHIVE))
    from yt_dlp import YoutubeDL
    from yt_dlp.cookies import YoutubeDLCookieJar
    from yt_dlp.extractor.youtube._video import YoutubeIE
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory) / 'cookies.txt'
        path.write_bytes(data)
        jar = YoutubeDLCookieJar(str(path))
        jar.load(ignore_discard=True, ignore_expires=False)
        ydl = YoutubeDL({'quiet': True})
        ydl.cookiejar = jar
        if not YoutubeIE(ydl)._has_auth_cookies:
            raise ValueError('Bundled default has no unexpired yt-dlp login pair')
    return len(rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apk', action='append', default=[], type=Path)
    args = parser.parse_args()
    source = SOURCE.read_bytes()
    count = validate(source)
    print(f'Bundled default is valid: {count} Netscape rows; yt-dlp recognizes an unexpired login pair.')
    for apk in args.apk:
        with zipfile.ZipFile(apk) as package:
            if package.testzip() is not None:
                raise ValueError(f'{apk.name}: bad ZIP CRC')
            bundled = package.read(ASSET)
        if bundled != source:
            raise ValueError(f'{apk.name}: bundled default is not identical to the source')
        if validate(bundled) != count:
            raise ValueError(f'{apk.name}: bundled default row count changed')
        print(f'{apk.name}: bundled default matches the source byte for byte.')
    return 0


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except (OSError, ValueError, KeyError, zipfile.BadZipFile) as error:
        print(f'FAILED: {error}', file=sys.stderr)
        raise SystemExit(1)
