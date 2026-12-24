#!/usr/bin/env python3
"""Fail unless an APK carries a baseline profile Android can compile its code from at install (ADR 0357).

Android checks the profile against the APK while installing it and drops one that does not match, without telling
anyone: the app then runs uncompiled until the phone's next idle night. This makes the same comparison on the host.
"""

from __future__ import annotations

import struct
import sys
import zipfile
import zlib

PROFILE = "assets/art-profile/baseline.prof"
S_FORMAT = b"pro\x00015\x00"
DEX_FILES, CLASSES = 0, 2
# The app's own profile and its libraries' cover about 8,300 classes; the libraries' alone cover about 3,000. Fewer
# than this means the app's rules are missing, name other code, or were not translated to R8's names.
MINIMUM_CLASSES = 6_000


def sections(profile: bytes) -> dict[int, bytes]:
    if not profile.startswith(S_FORMAT):
        raise ValueError(f"{PROFILE} is not in the format Android 12 and later read at install")
    (count,) = struct.unpack_from("<I", profile, 8)
    found = {}
    for index in range(count):
        kind, offset, size, inflated = struct.unpack_from("<IIII", profile, 12 + 16 * index)
        content = profile[offset:offset + size]
        found[kind] = zlib.decompress(content) if inflated else content
    return found


def dex_checksums(section: bytes) -> dict[str, int]:
    (count,) = struct.unpack_from("<H", section)
    offset, checksums = 2, {}
    for _ in range(count):
        checksum, _types, _methods, length = struct.unpack_from("<IIIH", section, offset)
        offset += 14
        checksums[section[offset:offset + length].decode()] = checksum
        offset += length
    return checksums


def class_count(section: bytes) -> int:
    offset, total = 0, 0
    while offset < len(section):
        _dex, classes = struct.unpack_from("<HH", section, offset)
        total += classes
        offset += 4 + 2 * classes
    if offset != len(section):
        raise ValueError(f"{PROFILE} is damaged: its class list is cut short")
    return total


def verify(apk: str) -> str:
    with zipfile.ZipFile(apk) as archive:
        packaged = {entry.filename: entry.CRC for entry in archive.infolist()
                    if entry.filename.startswith("classes") and entry.filename.endswith(".dex")}
        if PROFILE not in archive.namelist():
            raise ValueError(f"{PROFILE} is missing")
        try:
            profile = sections(archive.read(PROFILE))
            profiled = dex_checksums(profile[DEX_FILES])
            classes = class_count(profile.get(CLASSES, b""))
        except (struct.error, zlib.error, KeyError, UnicodeDecodeError) as error:
            raise ValueError(f"{PROFILE} is damaged: {error!r}") from error
    if not profiled:
        raise ValueError(f"{PROFILE} covers no code")
    stale = sorted(name for name, checksum in profiled.items() if packaged.get(name) != checksum)
    if stale:
        raise ValueError(f"{PROFILE} was made from other code than the APK's {', '.join(stale)}")
    if classes < MINIMUM_CLASSES:
        raise ValueError(f"{PROFILE} covers {classes} classes, fewer than {MINIMUM_CLASSES}: regenerate the "
                         "committed profile (:app:generateReleaseBaselineProfile)")
    return f"{apk}: the install profile matches its code and covers {classes} classes."


def main(apks: list[str]) -> int:
    if not apks:
        print("usage: verify_install_profile.py <apk>...", file=sys.stderr)
        return 2
    failed = False
    for apk in apks:
        try:
            print(verify(apk))
        except (OSError, ValueError, zipfile.BadZipFile) as error:
            failed = True
            print(f"{apk}: {error}", file=sys.stderr)
    return int(failed)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
