#!/usr/bin/env python3
"""Helpers for the tag-driven GitHub Actions release workflows.

`version.json` is the only place where the Android and desktop versions live.
The workflows use this script to reject mistyped tags, build release notes from
the annotated tag (falling back to commit subjects), and rewrite the update
indexes that installed clients read from the `main` branch.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
from datetime import date
from pathlib import Path
from typing import NoReturn

ROOT = Path(__file__).resolve().parents[2]
VERSION_FILE = ROOT / "version.json"
SEMVER = re.compile(r"^\d+\.\d+\.\d+$")
KINDS = ("android", "desktop")


def fail(message: str) -> NoReturn:
    print(f"error: {message}", file=sys.stderr)
    raise SystemExit(1)


def git(*args: str) -> str:
    result = subprocess.run(["git", *args], cwd=ROOT, text=True, encoding="utf-8", capture_output=True)
    if result.returncode != 0:
        fail(f"git {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout


def load_versions() -> dict:
    try:
        data = json.loads(VERSION_FILE.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        fail(f"cannot read {VERSION_FILE.name}: {exc}")
    if not isinstance(data, dict):
        fail("version.json must contain a JSON object")

    prefixes = data.get("tagPrefix")
    if not isinstance(prefixes, dict):
        fail("version.json is missing tagPrefix")
    for kind in KINDS:
        entry = data.get(kind)
        if not isinstance(entry, dict) or not isinstance(entry.get("version"), str):
            fail(f"version.json is missing {kind}.version")
        if not SEMVER.match(entry["version"]):
            fail(f"{kind}.version must be MAJOR.MINOR.PATCH, got {entry['version']!r}")
        prefix = prefixes.get(kind)
        if not isinstance(prefix, str) or not prefix:
            fail(f"version.json is missing tagPrefix.{kind}")

    code = data["android"].get("versionCode")
    if not isinstance(code, int) or isinstance(code, bool) or code <= 0:
        fail("android.versionCode must be a positive integer")

    if (prefixes["desktop"].startswith(prefixes["android"])
            or prefixes["android"].startswith(prefixes["desktop"])):
        fail("tagPrefix.android and tagPrefix.desktop overlap; tag filters would collide")
    return data


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as file:
        for chunk in iter(lambda: file.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def write_json(path: Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def read_notes(path: str) -> str:
    notes = Path(path).read_text(encoding="utf-8").strip()
    if not notes:
        fail("release notes are empty")
    return notes


def validate_tag(tag: str) -> None:
    data = load_versions()
    for kind in KINDS:
        expected = data["tagPrefix"][kind] + data[kind]["version"]
        if tag == expected:
            print(f"kind={kind}")
            print(f"version={data[kind]['version']}")
            if kind == "android":
                print(f"version_code={data['android']['versionCode']}")
            return

    expected = " or ".join(
        f"{data['tagPrefix'][kind]}{data[kind]['version']}" for kind in KINDS
    )
    fail(f"tag {tag!r} does not match version.json (expected {expected}); bump version.json before tagging")


def previous_tag(tag: str, prefix: str) -> str | None:
    result = subprocess.run(
        ["git", "describe", "--tags", "--abbrev=0", "--match", f"{prefix}*", f"{tag}^"],
        cwd=ROOT, text=True, capture_output=True,
    )
    return result.stdout.strip() if result.returncode == 0 else None


def release_notes(tag: str, kind: str) -> None:
    data = load_versions()
    expected = data["tagPrefix"][kind] + data[kind]["version"]
    if tag != expected:
        fail(f"tag {tag!r} is not the {kind} tag from version.json (expected {expected})")

    # Prefer an annotated tag body: `git tag -a v1.8.0 -F notes.md`.
    body = git("tag", "-l", "--format=%(contents:body)", tag).strip()
    if body:
        print(body)
        return

    version = data[kind]["version"]
    prefix = data["tagPrefix"][kind]
    previous = previous_tag(tag, prefix)
    rev = f"{previous}..{tag}" if previous else tag
    log = git("log", "--no-merges", "--pretty=format:- %s", rev)
    subjects = [
        line for line in log.splitlines()
        if line.strip() and "chore: release " not in line
    ]
    print(f"v{version}")
    print()
    print("\n".join(subjects) if subjects else "- 维护更新")


def write_android_index(args: argparse.Namespace) -> None:
    data = load_versions()
    version = data["android"]["version"]
    apk = Path(args.apk)
    if not apk.is_file():
        fail(f"APK not found: {apk}")
    expected = f"VSP-Parse-v{version}.apk"
    if apk.name != expected:
        fail(f"APK asset must be named {expected}")

    index = {
        "version": version,
        "versionCode": data["android"]["versionCode"],
        "apk": f"dist/{apk.name}",
        "size": apk.stat().st_size,
        "sha256": sha256_of(apk),
        "date": date.today().isoformat(),
        "notes": read_notes(args.notes),
    }
    write_json(Path(args.out), index)
    print(f"wrote {args.out} (sha256 {index['sha256']})")


def write_desktop_index(args: argparse.Namespace) -> None:
    data = load_versions()
    version = data["desktop"]["version"]
    index_path = Path(args.index)
    try:
        index = json.loads(index_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        fail(f"cannot read {index_path}: {exc}")
    if index.get("platform") != "desktop":
        fail(f"{index_path} is not a desktop update index")
    if index.get("version") != version:
        fail(f"{index_path} version {index.get('version')!r} != version.json {version!r}")

    msi = Path(args.msi)
    if not msi.is_file():
        fail(f"MSI not found: {msi}")
    expected = f"Toolbox-Setup-v{version}.msi"
    if msi.name != expected:
        fail(f"MSI asset must be named {expected}")
    if index.get("msi") != f"dist/{msi.name}":
        fail(f"{index_path} points at {index.get('msi')!r}, expected dist/{msi.name}")

    # Recompute after an optional Authenticode signing step changed the file.
    index["size"] = msi.stat().st_size
    index["sha256"] = sha256_of(msi)
    index["notes"] = read_notes(args.notes)
    # A previous signature covers the old bytes and must be regenerated by sign-index.
    index.pop("signature", None)
    write_json(index_path, index)
    print(f"updated {index_path} (sha256 {index['sha256']})")


def sign_index(args: argparse.Namespace) -> None:
    script_dir = str(Path(__file__).resolve().parent)
    if script_dir not in sys.path:
        sys.path.insert(0, script_dir)
    from index_signature import parse_private_key, sign_index as sign_payload

    index_path = Path(args.index)
    try:
        index = json.loads(index_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        fail(f"cannot read {index_path}: {exc}")
    if not isinstance(index, dict):
        fail(f"{index_path} must contain a JSON object")

    key = ""
    if args.key_file:
        key_path = Path(args.key_file)
        try:
            key = key_path.read_text(encoding="utf-8")
        except OSError as exc:
            fail(f"cannot read signing key file {key_path}: {exc}")
    else:
        key = os.environ.get("VSP_INDEX_PRIVATE_KEY", "")
    if not key.strip():
        fail("signing key is empty (set VSP_INDEX_PRIVATE_KEY or pass --key-file)")
    try:
        parse_private_key(key)
        signed = sign_payload(index, key)
    except ValueError as exc:
        fail(f"invalid signing key: {exc}")
    write_json(index_path, signed)
    print(f"signed {index_path} with {signed['signature']['alg']}")


def check_versions(_: argparse.Namespace) -> None:
    data = load_versions()
    print(
        "version.json OK: "
        f"Android {data['android']['version']} ({data['android']['versionCode']}), "
        f"desktop {data['desktop']['version']}"
    )


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    p = sub.add_parser("check", help="validate version.json")
    p.set_defaults(func=check_versions)

    p = sub.add_parser("validate", help="validate a release tag against version.json")
    p.add_argument("--tag", required=True)
    p.set_defaults(func=lambda a: validate_tag(a.tag))

    p = sub.add_parser("notes", help="print release notes for a tag")
    p.add_argument("--kind", choices=KINDS, required=True)
    p.add_argument("--tag", required=True)
    p.set_defaults(func=lambda a: release_notes(a.tag, a.kind))

    p = sub.add_parser("android-index", help="write apk/dist/latest.json for a built APK")
    p.add_argument("--apk", required=True)
    p.add_argument("--notes", required=True)
    p.add_argument("--out", required=True)
    p.set_defaults(func=write_android_index)

    p = sub.add_parser("desktop-index", help="refresh desktop/dist/latest.json after signing")
    p.add_argument("--index", required=True)
    p.add_argument("--msi", required=True)
    p.add_argument("--notes", required=True)
    p.set_defaults(func=write_desktop_index)

    p = sub.add_parser("sign-index", help="attach an ES256 signature to an update index")
    p.add_argument("--index", required=True)
    p.add_argument("--key-file", help="PEM/hex signing key file (defaults to VSP_INDEX_PRIVATE_KEY)")
    p.set_defaults(func=sign_index)

    args = parser.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
