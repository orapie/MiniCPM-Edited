#!/usr/bin/env python3
"""Reject host paths in Android packages, including nested JARs and native code."""
import argparse
import io
from pathlib import Path
import re
from zipfile import ZipFile


# Don't flag Android runtime paths, Java class names, URLs or vocabulary words.
# Include JSON-escaped Windows paths and OpenMP's ';<file>;<function>;...' form.
HOST_DIR = re.compile(
    rb"/(?:Users|home|Volumes|root|private/var|var/folders|(?<!/data/local/)tmp(?=/[^/\x00\n]+/))/(?!:)",
    re.I,
)
DRIVE = re.compile(rb':(?:\\+|/(?!/))[^\\/\x00-\x1f"<>:]{1,255}[\\/]')
ROOTS = (Path(__file__).resolve().parents[1], Path.home())
PREFIXES = {
    value.encode()
    for root in ROOTS if root.parent != root
    for value in (str(root), root.as_posix(), str(root).replace("\\", "\\\\"))
}


def contains_path(data):
    if HOST_DIR.search(data) or any(prefix in data for prefix in PREFIXES):
        return True
    for match in DRIVE.finditer(data):
        pos = match.start()
        if data[pos - 1:pos].isalpha() and not data[pos - 2:pos - 1].isalpha():
            return True
    return False


def has_host_path(data):
    if contains_path(data):
        return True
    # Only decode near plausible UTF-16 paths, including unaligned resources.
    for match in re.finditer(rb"[/:]\x00[A-Za-z/\\]", data):
        pos = match.start()
        for offset, encoding in ((pos, "utf-16le"), (pos - 1, "utf-16be")):
            if offset < 0:
                continue
            start = offset - min(16, offset // 2) * 2
            window = data[start:offset + 640].decode(encoding, errors="ignore")
            if contains_path(window.encode()):
                return True
    return False


def check_archive(archive):
    for entry in archive.infolist():
        if has_host_path(entry.filename.encode()):
            raise ValueError("Host path in archive entry name")
        if entry.is_dir():
            continue
        data = archive.read(entry)
        if entry.filename.lower().endswith((".jar", ".aar", ".apk")):
            with ZipFile(io.BytesIO(data)) as nested:
                check_archive(nested)
        elif has_host_path(data):
            raise ValueError(f"Host path in {entry.filename}")


def verify_paths(package):
    with ZipFile(package) as archive:
        check_archive(archive)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("package", type=Path, help="APK, AAB, AAR, SDK ZIP or Gradle APK output directory")
    path = parser.parse_args().package
    packages = sorted(path.glob("*.apk")) if path.is_dir() else [path]
    if not packages:
        parser.error("No APK found in output directory")
    for package in packages:
        try:
            verify_paths(package)
        except ValueError as error:
            parser.error(f"{package.name}: {error}")
        print(f"HOST_PATH_CHECK_PASSED {package.name}")


if __name__ == "__main__":
    main()
