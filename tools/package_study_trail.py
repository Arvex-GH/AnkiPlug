#!/usr/bin/env python3
"""Build the self-contained Study Trail AnkiPlug package."""

from __future__ import annotations

import json
import sys
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
PLUGIN_DIR = ROOT / "plugins" / "study-trail"
PACKAGE_FILES = {
    "manifest.json": PLUGIN_DIR / "manifest.json",
    "main.js": PLUGIN_DIR / "main.js",
    "README.md": PLUGIN_DIR / "README.md",
    "LICENSE": ROOT / "COPYING",
}


def main() -> int:
    if len(sys.argv) != 2:
        print(f"Usage: {Path(sys.argv[0]).name} OUTPUT.zip", file=sys.stderr)
        return 2

    manifest = json.loads(PACKAGE_FILES["manifest.json"].read_text(encoding="utf-8"))
    if manifest.get("type") != "ankiplug" or manifest.get("entry") != "main.js":
        raise ValueError("Study Trail must be packaged as an AnkiPlug JavaScript plugin")

    for name, source in PACKAGE_FILES.items():
        if not source.is_file():
            raise FileNotFoundError(f"Missing package file: {source}")

    output = Path(sys.argv[1]).resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(output, "w", compression=ZIP_DEFLATED, compresslevel=9) as package:
        for name, source in PACKAGE_FILES.items():
            info = ZipInfo(name, date_time=(2020, 1, 1, 0, 0, 0))
            info.compress_type = ZIP_DEFLATED
            info.external_attr = 0o100644 << 16
            package.writestr(info, source.read_bytes(), compress_type=ZIP_DEFLATED, compresslevel=9)

    with ZipFile(output) as package:
        bad_file = package.testzip()
        if bad_file is not None:
            raise OSError(f"Corrupt package entry: {bad_file}")
        if set(package.namelist()) != set(PACKAGE_FILES):
            raise OSError("Package contents do not match the expected file list")

    print(f"Built {output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
