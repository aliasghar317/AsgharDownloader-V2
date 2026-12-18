"""Validate the bundled public default without printing cookie values or contacting YouTube."""
import argparse
import os
import re
import shutil
import subprocess
import hashlib
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ARCHIVE = ROOT / 'app/src/main/res/raw/ytdlp'
ASSET = 'assets/cookies/default_youtube_cookies.bin'
OLD_ASSET = 'assets/cookies/default_youtube_cookies.txt'
SOURCE = ROOT / 'app/src/main' / ASSET
CIPHER = ROOT / 'app/src/main/java/com/asghar/downloader/utils/BundledCookieCipher.kt'
JAVA_TOOL = ROOT / 'tools/DefaultCookieAsset.java'


def decrypt(data):
    if shutil.which('java'):
        with tempfile.TemporaryDirectory() as directory:
            src, out = Path(directory) / 'input.bin', Path(directory) / 'output.txt'
            src.write_bytes(data)
            subprocess.run(['java', str(JAVA_TOOL), 'decrypt', str(src), str(out)],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=True)
            return out.read_bytes()
    # Local development fallback when JDK is absent. CI runs the Java helper.
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    kotlin = CIPHER.read_text()
    def part(name):
        return bytes(map(int, re.search(rf'private val {name} = intArrayOf\(([^)]*)\)', kotlin).group(1).split(',')))
    if len(data) < 32 or data[:4] != b'ADC1':
        raise ValueError('Invalid asset')
    key = bytes(a ^ b for a, b in zip(part('left'), part('right')))
    return AESGCM(key).decrypt(data[4:16], data[16:], data[:4])


def validate(data):
    if not data or len(data) > 2 * 1024 * 1024:
        raise ValueError('Bundled default is missing or too large')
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
    if not source.startswith(b'ADC1') or b'# Netscape HTTP Cookie File' in source:
        raise ValueError('Bundled asset is not obfuscated')
    plain = decrypt(source)
    count = validate(plain)
    if (ROOT / 'app/src/main/assets/cookies/default_youtube_cookies.txt').exists():
        raise ValueError('Plaintext cookie asset must not be present')
    print(f'Obfuscated default decrypts and validates: {count} Netscape rows; yt-dlp recognizes an unexpired login pair.')
    for apk in args.apk:
        with zipfile.ZipFile(apk) as package:
            if package.testzip() is not None:
                raise ValueError(f'{apk.name}: bad ZIP CRC')
            if OLD_ASSET in package.namelist():
                raise ValueError(f'{apk.name}: plaintext default asset was packaged')
            bundled = package.read(ASSET)
        if bundled != source:
            raise ValueError(f'{apk.name}: bundled default is not identical to the source')
        if validate(decrypt(bundled)) != count:
            raise ValueError(f'{apk.name}: bundled default row count changed')
        print(f'{apk.name}: bundled default matches the source byte for byte.')
    return 0


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except (OSError, ValueError, KeyError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        print(f'FAILED: {error}', file=sys.stderr)
        raise SystemExit(1)
