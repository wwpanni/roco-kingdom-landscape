#!/usr/bin/env python3
"""生成应用内更新使用的 update.json。"""

import argparse
import datetime
import hashlib
import json
import os
import re
import sys


def sha256_file(path: str) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(64 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate update.json for the in-app updater")
    parser.add_argument("--apk", required=True, help="Path to the signed release APK")
    parser.add_argument("--version-code", required=True, type=int, help="Monotonic Android versionCode")
    parser.add_argument("--version-name", required=True, help="User-visible versionName")
    parser.add_argument("--notes", default="", help="Short release notes shown in the update dialog")
    parser.add_argument("--output", required=True, help="Output path for update.json")
    args = parser.parse_args()

    apk = os.path.abspath(args.apk)
    if not os.path.isfile(apk):
        print(f"APK not found: {apk}", file=sys.stderr)
        return 1
    if args.version_code <= 0:
        print("version-code must be positive", file=sys.stderr)
        return 1
    if not args.version_name.strip():
        print("version-name must not be empty", file=sys.stderr)
        return 1

    apk_name = os.path.basename(apk)
    if not re.fullmatch(r"[A-Za-z0-9._-]+\.apk", apk_name):
        print(f"Unsafe APK filename: {apk_name}", file=sys.stderr)
        return 1

    size = os.path.getsize(apk)
    data = {
        "versionCode": args.version_code,
        "versionName": args.version_name.strip(),
        "apk": apk_name,
        "size": size,
        "sha256": sha256_file(apk),
        "publishedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "notes": args.notes.strip(),
    }

    output = os.path.abspath(args.output)
    os.makedirs(os.path.dirname(output), exist_ok=True)
    with open(output, "w", encoding="utf-8") as handle:
        json.dump(data, handle, ensure_ascii=False, indent=2)
        handle.write("\n")

    print(
        f"Wrote {output}: versionCode={data['versionCode']} "
        f"versionName={data['versionName']} size={size} sha256={data['sha256']}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
