
"""Publish or update the matching release on Gitee from a tag-driven workflow.

The token is read from the GITEE_TOKEN environment variable and is never
printed.  The script is intentionally stdlib-only so it also works on the
Windows desktop runner without extra packages.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import mimetypes
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, NoReturn

DEFAULT_API = "https://gitee.com/api/v5"
DEFAULT_OWNER = "tang-rongqiang"
DEFAULT_REPO = "VSP"
CHUNK = 1024 * 1024


def fail(message: str) -> NoReturn:
    print(f"error: {message}", file=sys.stderr)
    raise SystemExit(1)


def redact(text: str, token: str) -> str:
    if token:
        text = text.replace(token, "***")
    return re.sub(r"(access_token=)[^&\s]+", r"\1***", text)


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(CHUNK), b""):
            digest.update(chunk)
    return digest.hexdigest()


class GiteeClient:
    def __init__(self, api: str, owner: str, repo: str, token: str) -> None:
        self.api = api.rstrip("/")
        self.owner = owner
        self.repo = repo
        self.token = token

    @property
    def repo_path(self) -> str:
        return f"{self.api}/repos/{urllib.parse.quote(self.owner)}/{urllib.parse.quote(self.repo)}"

    def _request(
        self,
        method: str,
        url: str,
        *,
        data: bytes | None = None,
        headers: dict[str, str] | None = None,
        timeout: int = 120,
    ) -> tuple[int, Any]:
        request_headers = {"Accept": "application/json", "User-Agent": "VSP-Release-Bot/1.0"}
        request_headers.update(headers or {})
        req = urllib.request.Request(url, data=data, headers=request_headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as response:
                body = response.read()
                status = response.status
        except urllib.error.HTTPError as exc:
            body = exc.read()
            status = exc.code
        except Exception as exc:
            fail(redact(f"Gitee request failed ({method} {url.split('?')[0]}): {exc}", self.token))
        text = body.decode("utf-8", "replace")
        if not text:
            return status, None
        try:
            return status, json.loads(text)
        except json.JSONDecodeError:
            return status, text

    def _token_query(self) -> str:
        return urllib.parse.urlencode({"access_token": self.token})

    def find_release(self, tag: str) -> dict[str, Any] | None:
        url = f"{self.repo_path}/releases/tags/{urllib.parse.quote(tag)}?{self._token_query()}"
        status, data = self._request("GET", url)
        if status == 200 and isinstance(data, dict) and data.get("id"):
            return data
        if status not in (404, 400):


            pass
        page = 1
        while page <= 20:
            query = urllib.parse.urlencode({
                "access_token": self.token,
                "page": page,
                "per_page": 100,
                "direction": "desc",
            })
            status, items = self._request("GET", f"{self.repo_path}/releases?{query}")
            if status != 200 or not isinstance(items, list):
                fail(f"cannot list Gitee releases (HTTP {status}): {redact(str(items)[:300], self.token)}")
            for item in items:
                if isinstance(item, dict) and item.get("tag_name") == tag:
                    return item
            if len(items) < 100:
                break
            page += 1
        return None

    def list_attach_files(self, release_id: int) -> list[dict[str, Any]] | None:
        url = f"{self.repo_path}/releases/{release_id}/attach_files?{self._token_query()}"
        status, items = self._request("GET", url)
        if status == 200 and isinstance(items, list):
            return items
        return None

    def create_release(self, payload: dict[str, Any]) -> dict[str, Any]:
        url = f"{self.repo_path}/releases?{self._token_query()}"
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        status, data = self._request("POST", url, data=body, headers={"Content-Type": "application/json; charset=utf-8"})
        if status not in (200, 201) or not isinstance(data, dict) or not data.get("id"):
            fail(f"creating Gitee release failed (HTTP {status}): {redact(str(data)[:400], self.token)}")
        return data

    def update_release(self, release_id: int, payload: dict[str, Any]) -> dict[str, Any]:
        url = f"{self.repo_path}/releases/{release_id}?{self._token_query()}"
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        status, data = self._request("PATCH", url, data=body, headers={"Content-Type": "application/json; charset=utf-8"})
        if status != 200 or not isinstance(data, dict):
            fail(f"updating Gitee release failed (HTTP {status}): {redact(str(data)[:400], self.token)}")
        return data

    def upload_asset(self, release_id: int, asset: Path) -> dict[str, Any]:
        boundary = "----VSPGiteeBoundary" + hashlib.sha256(os.urandom(24)).hexdigest()[:24]
        mime = mimetypes.guess_type(asset.name)[0] or "application/octet-stream"
        prefix = (
            f"--{boundary}\r\n"
            f'Content-Disposition: form-data; name="file"; filename="{asset.name}"\r\n'
            f"Content-Type: {mime}\r\n\r\n"
        ).encode("utf-8")
        suffix = f"\r\n--{boundary}--\r\n".encode("utf-8")
        length = len(prefix) + asset.stat().st_size + len(suffix)
        url = (
            f"{self.repo_path}/releases/{release_id}/attach_files?"
            f"{self._token_query()}"
        )

        class MultipartBody:
            def __init__(self) -> None:
                self._parts = [prefix]
                self._file = asset.open("rb")
                self._suffix = suffix
                self._stage = 0

            def read(self, size: int = -1) -> bytes:
                if size is None or size < 0:
                    return self.readall()
                while self._stage < 3:
                    if self._stage == 0:
                        piece = self._parts[0][:size]
                        if piece:
                            self._parts[0] = self._parts[0][len(piece):]
                            return piece
                        self._stage = 1
                    if self._stage == 1:
                        piece = self._file.read(size)
                        if piece:
                            return piece
                        self._stage = 2
                    if self._stage == 2:
                        self._suffix = self._suffix
                        piece = self._suffix[:size]
                        self._suffix = self._suffix[len(piece):]
                        if piece:
                            return piece
                        self._stage = 3
                return b""

            def readall(self) -> bytes:
                return prefix + asset.read_bytes() + suffix

            def close(self) -> None:
                self._file.close()

        body = MultipartBody()
        req = urllib.request.Request(
            url,
            data=body,
            headers={
                "Accept": "application/json",
                "User-Agent": "VSP-Release-Bot/1.0",
                "Content-Type": f"multipart/form-data; boundary={boundary}",
                "Content-Length": str(length),
            },
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=600) as response:
                status = response.status
                raw = response.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as exc:
            status = exc.code
            raw = exc.read().decode("utf-8", "replace")
        except Exception as exc:
            fail(redact(f"uploading {asset.name} to Gitee failed: {exc}", self.token))
        finally:
            body.close()
        try:
            data = json.loads(raw) if raw else None
        except json.JSONDecodeError:
            data = raw
        if status not in (200, 201):
            fail(f"uploading {asset.name} to Gitee failed (HTTP {status}): {redact(str(data)[:400], self.token)}")
        return data if isinstance(data, dict) else {"raw": data}

    def delete_asset(self, release_id: int, attach_id: Any) -> None:
        url = (
            f"{self.repo_path}/releases/{release_id}/attach_files/"
            f"{urllib.parse.quote(str(attach_id))}?{self._token_query()}"
        )
        status, data = self._request("DELETE", url)
        if status not in (200, 204):
            print(f"warning: could not delete old Gitee asset {attach_id} (HTTP {status})", file=sys.stderr)


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    if hasattr(sys.stderr, "reconfigure"):
        sys.stderr.reconfigure(encoding="utf-8")

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--notes", required=True, help="release notes markdown file")
    parser.add_argument("--asset", action="append", default=[], help="asset file to attach (repeatable)")
    parser.add_argument("--replace-asset", action="store_true", help="replace an existing same-name asset")
    parser.add_argument("--owner", default=os.environ.get("GITEE_OWNER", DEFAULT_OWNER))
    parser.add_argument("--repo", default=os.environ.get("GITEE_REPO", DEFAULT_REPO))
    parser.add_argument("--api", default=os.environ.get("GITEE_API", DEFAULT_API))
    parser.add_argument("--target-commitish", default="main")
    parser.add_argument("--prerelease", action="store_true")
    args = parser.parse_args()

    token = os.environ.get("GITEE_TOKEN", "").strip()
    if not token:
        fail("GITEE_TOKEN is not set")

    notes_path = Path(args.notes)
    if not notes_path.is_file():
        fail(f"notes file not found: {notes_path}")
    body = notes_path.read_text(encoding="utf-8").strip()
    if not body:
        fail("release notes are empty")

    assets = [Path(p) for p in args.asset]
    for asset in assets:
        if not asset.is_file():
            fail(f"asset not found: {asset}")

    checksum_lines = []
    for asset in assets:
        checksum_lines.append(f"- `{asset.name}` ({asset.stat().st_size} bytes), SHA-256: `{sha256_of(asset)}`")
    if checksum_lines and "### 附件校验" not in body:
        body += "\n\n### 附件校验\n\n" + "\n".join(checksum_lines)

    client = GiteeClient(args.api, args.owner, args.repo, token)
    release = client.find_release(args.tag)
    payload = {
        "tag_name": args.tag,
        "name": args.name,
        "body": body,
        "prerelease": bool(args.prerelease),
        "target_commitish": args.target_commitish,
    }
    if release:
        release_id = int(release["id"])
        release = client.update_release(release_id, payload)
        print(f"updated Gitee release {release_id} for {args.tag}")
    else:
        release = client.create_release(payload)
        release_id = int(release["id"])
        print(f"created Gitee release {release_id} for {args.tag}")

    existing_assets = release.get("assets") or []
    if not isinstance(existing_assets, list):
        existing_assets = []
    if assets and args.replace_asset:
        attached = client.list_attach_files(release_id)
        if attached is not None:
            existing_assets = attached
    for asset in assets:
        same = [
            item for item in existing_assets
            if isinstance(item, dict) and (item.get("name") == asset.name or item.get("file_name") == asset.name)
        ]
        if same and not args.replace_asset:
            print(f"asset {asset.name} already exists on Gitee release, skipping upload")
            continue
        for item in same:
            attach_id = item.get("id") or item.get("attach_file_id")
            if attach_id is not None:
                client.delete_asset(release_id, attach_id)
        uploaded = client.upload_asset(release_id, asset)
        print(f"uploaded {asset.name} to Gitee release {release_id} ({uploaded.get('name') or asset.name})")

    print(f"Gitee release ready: {client.repo_path.replace(client.api + '/repos/', '')}/releases/tag/{urllib.parse.quote(args.tag)}")


if __name__ == "__main__":
    main()
