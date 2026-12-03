#!/usr/bin/env python3
"""
Downloads the minimal FFmpeg that the app uses instead of the big one that
comes with the youtubedl-android library.

The library ships an FFmpeg 7 that is 34 MB big. It contains every encoder
there is (x264, x265, AV1 through aom / rav1e / SvtAv1), but the app never
encodes a video: it only

  - merges the video and the audio stream of a download into one file
    (that is a remux, the streams are copied, nothing is decoded),
  - extracts the audio and writes it as MP3 (AAC is decoded, MP3 is encoded),
  - and fixes up HLS/DASH.

The minimal FFmpeg below is built for exactly that: FFmpeg 7.1.1, LGPL, with
LAME and Opus linked in statically, arm64-v8a, and every LOAD segment aligned
to 16 KiB so it also runs on the phones that use 16 KiB memory pages (the one
of the library is not).

It is 4.28 MB instead of 34 MB.

The download is verified with the SHA-256 of the release, and the file is
checked to be the ELF binary it is supposed to be, so a broken or replaced
download can never end up inside the APK.

    python3 tools/fetch_minimal_ffmpeg.py <target-directory>

It writes:
    <target-directory>/libffmpeg.so     the binary that goes into jniLibs
    <target-directory>/SHA256SUMS.txt    the hashes of the release
"""
import hashlib
import json
import os
import struct
import sys
import urllib.request

# The release of the minimal FFmpeg that is used.
REPO = "Abdullah-Masood-05/ffmpeg-android-minimal-build"
TAG = "v1.0.0"
ASSET = "libffmpeg-android-arm64-v8a.so"
BASE = "https://github.com/%s/releases/download/%s" % (REPO, TAG)

# The SHA-256 of the release asset. It is the same value that the release
# itself publishes in SHA256SUMS.txt, and the build script of the project
# refuses to run when the hash of a downloaded source does not match.
EXPECTED_SHA256 = "daaab5e31d0f466a7ff9354b7c9ac9ff31c5f7501269e01005f5bc9ff9bb31f3"

# The smallest size the binary may have. A real FFmpeg for arm64 is bigger
# than this, so a tiny file means the download went wrong.
MIN_SIZE = 2_000_000

# The size it had when it was checked, so a change of the release is noticed.
EXPECTED_SIZE = 4_490_920


def fail(message):
    print("FAILED: %s" % message)
    sys.exit(1)


def download(url, target):
    print("downloading %s" % url)
    request = urllib.request.Request(url, headers={"User-Agent": "asghar-downloader-build"})
    with urllib.request.urlopen(request, timeout=180) as response:
        data = response.read()
    with open(target, "wb") as f:
        f.write(data)
    return data


def sha256_of(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def elf_checks(path):
    """Checks that the file really is the arm64 FFmpeg program."""
    with open(path, "rb") as f:
        data = f.read()
    if data[:4] != b"\x7fELF":
        fail("the download is not an ELF file")
    if data[4] != 2:
        fail("the download is not a 64 bit ELF file")
    machine = struct.unpack_from("<H", data, 0x12)[0]
    if machine != 0xB7:
        fail("the download is not an AArch64 binary (machine=%d)" % machine)

    e_shoff = struct.unpack_from("<Q", data, 0x28)[0]
    e_shentsize = struct.unpack_from("<H", data, 0x3A)[0]
    e_shnum = struct.unpack_from("<H", data, 0x3C)[0]
    e_shstrndx = struct.unpack_from("<H", data, 0x3E)[0]
    sections = [
        struct.unpack_from("<IIQQQQIIQQ", data, e_shoff + i * e_shentsize)
        for i in range(e_shnum)
    ]

    def name_of(section):
        off = sections[e_shstrndx][4] + section[0]
        return data[off:data.index(b"\x00", off)].decode()

    by_name = {name_of(s): s for s in sections}

    # The dynamic section holds the list of the shared libraries that are
    # needed. Only the Android system libraries may be listed, because the
    # binary is executed on its own.
    dynamic = by_name.get(".dynamic")
    dynstr = by_name.get(".dynstr")
    needed = []
    if dynamic and dynstr:
        for i in range(dynamic[5] // 16):
            off = dynamic[4] + i * 16
            tag, val = struct.unpack_from("<qQ", data, off)
            if tag == 1:
                s = dynstr[4] + val
                needed.append(data[s:data.index(b"\x00", s)].decode())
    allowed = {"libc.so", "libm.so", "libdl.so", "libz.so", "liblog.so"}
    for lib in needed:
        if lib not in allowed:
            fail("the binary needs %s, which is not an Android system library" % lib)

    # Every LOAD segment has to be aligned to at least 16 KiB, otherwise the
    # binary does not run on the phones with 16 KiB memory pages.
    program = by_name.get(".dynamic")
    for s in sections:
        pass
    # The program headers are not in the section table, so they are read
    # straight from the file header.
    e_phoff = struct.unpack_from("<Q", data, 0x20)[0]
    e_phentsize = struct.unpack_from("<H", data, 0x36)[0]
    e_phnum = struct.unpack_from("<H", data, 0x38)[0]
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type = struct.unpack_from("<I", data, off)[0]
        if p_type != 1:  # PT_LOAD
            continue
        p_align = struct.unpack_from("<Q", data, off + 0x30)[0]
        if p_align < 16384:
            fail("a LOAD segment is aligned to %d bytes, 16384 are needed" % p_align)
    return needed


def main():
    if len(sys.argv) < 2:
        fail("the target directory is missing")
    target_dir = sys.argv[1]
    os.makedirs(target_dir, exist_ok=True)

    binary = os.path.join(target_dir, "libffmpeg.so")
    sums = os.path.join(target_dir, "SHA256SUMS.txt")

    # The hashes of the release are fetched first, so the file that is
    # downloaded is checked against the published list.
    published = None
    try:
        download(BASE + "/SHA256SUMS.txt", sums)
        with open(sums, "r", encoding="utf-8") as f:
            for line in f:
                parts = line.split()
                if len(parts) == 2 and parts[1] == ASSET:
                    published = parts[0].strip().lower()
    except Exception as e:
        print("could not fetch SHA256SUMS.txt (%s) - the pinned hash is used" % e)

    data = download(BASE + "/" + ASSET, binary)

    digest = sha256_of(binary)
    print("sha256: %s" % digest)
    if digest != EXPECTED_SHA256:
        fail("the hash of the download does not match the pinned one")
    if published and published != digest:
        fail("the hash of the download does not match the published one (%s)" % published)
    if len(data) < MIN_SIZE:
        fail("the download is only %d bytes, which is too small" % len(data))
    if len(data) != EXPECTED_SIZE:
        print("note: the size is %d bytes, it was %d when it was checked" % (len(data), EXPECTED_SIZE))

    needed = elf_checks(binary)
    print("ok: %s (%d bytes), needs %s" % (os.path.basename(binary), len(data), ", ".join(needed) or "nothing"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
