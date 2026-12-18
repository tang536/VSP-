#!/usr/bin/env python3
"""Mirror selected files on Gitee's `main` branch with the copies on GitHub.

Release workflows commit refreshed update indexes (`apk/dist/latest.json`,
`desktop/dist/latest.json`) straight to GitHub `main`; pushes made with the
default `GITHUB_TOKEN` do not trigger further `push` workflows, so the release
jobs call this script explicitly after publishing the index.  The standalone
`gitee-sync.yml` workflow covers ordinary pushes to `main`.

Only a small whitelist of repository-relative files is synchronised through the
Gitee API v5 contents endpoint.  The token is read from `GITEE_TOKEN` and is
never printed; all error details pass through `redact()`.
"""
from __future__ import annotations

import argparse
import base64
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, NoReturn

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_API = "https://gitee.com/api/v5"
DEFAULT_OWNER = "tang-rongqiang"
DEFAULT_REPO = "VSP"
DEFAULT_PATHS = (
    "version.json",
    "apk/dist/latest.json",
    "desktop/dist/latest.json",
    "README.md",
)


def fail(message: str) -> NoReturn:
    print(f"error: {message}", file=sys.stderr)
    raise SystemExit(1)


def redact(text: str, token: str) -> str:
    if token:
        text = text.replace(token, "***")
    return re.sub(r"(access_token=)[^&\s]+", r"\1***", text)


def normalize_repo_path(raw: str) -> str:
    """Validate a repository-relative POSIX path from the whitelist."""
    path = (raw or "").strip().replace("\\", "/")
    if not path:
        raise ValueError("empty path")
    if path.startswith("/") or re.match(r"^[A-Za-z]:", path):
        raise ValueError(f"absolute path is not allowed: {raw}")
    parts = [part for part in path.split("/") if part not in ("", ".")]
    if any(part == ".." for part in parts):
        raise ValueError(f"path traversal is not allowed: {raw}")
    if not parts:
        raise ValueError(f"invalid path: {raw}")
    return "/".join(parts)


class GiteeContentsClient:
    def __init__(self, api: str, owner: str, repo: str, token: str, branch: str = "main") -> None:
        self.api = api.rstrip("/")
        self.owner = owner
        self.repo = repo
        self.token = token
        self.branch = branch or "main"

    @property
    def repo_path(self) -> str:
        return f"{self.api}/repos/{urllib.parse.quote(self.owner)}/{urllib.parse.quote(self.repo)}"

    def _url(self, path: str, extra: dict[str, Any] | None = None) -> str:
        query = {"access_token": self.token}
        if extra:
            query.update(extra)
        return f"{self.repo_path}/contents/{urllib.parse.quote(path, safe='/')}?{urllib.parse.urlencode(query)}"

    def _request(
        self,
        method: str,
        url: str,
        *,
        data: bytes | None = None,
        headers: dict[str, str] | None = None,
        timeout: int = 60,
    ) -> tuple[int, Any]:
        request_headers = {"Accept": "application/json", "User-Agent": "VSP-Gitee-Sync/1.0"}
        request_headers.update(headers or {})
        req = urllib.request.Request(url, data=data, headers=request_headers, method=method)
        safe_url = url.split("?")[0]
        try:
            with urllib.request.urlopen(req, timeout=timeout) as response:
                status = response.status
                body = response.read()
        except urllib.error.HTTPError as exc:
            status = exc.code
            body = exc.read()
        except Exception as exc:
            fail(redact(f"Gitee request failed ({method} {safe_url}): {exc}", self.token))
        text = body.decode("utf-8", "replace")
        if not text:
            return status, None
        try:
            return status, json.loads(text)
        except json.JSONDecodeError:
            return status, text

    def get_file(self, path: str) -> dict[str, Any] | None:
        status, data = self._request("GET", self._url(path, {"ref": self.branch}))
        if status == 200 and isinstance(data, dict):
            return data
        if status == 404:
            return None
        fail(f"reading {path} from Gitee failed (HTTP {status}): {redact(str(data)[:300], self.token)}")

    def put_file(self, path: str, content: bytes, message: str, sha: str | None = None) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "content": base64.b64encode(content).decode("ascii"),
            "message": message,
            "branch": self.branch,
        }
        if sha:
            payload["sha"] = sha
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        headers = {"Content-Type": "application/json; charset=utf-8"}
        method = "PUT" if sha else "POST"
        status, data = self._request(method, self._url(path), data=body, headers=headers)
        if sha and status in (404, 405):
            # Some Gitee deployments only document POST for contents; retry once.
            status, data = self._request("POST", self._url(path), data=body, headers=headers)
        if status not in (200, 201) or not isinstance(data, dict):
            fail(f"writing {path} to Gitee failed (HTTP {status}): {redact(str(data)[:300], self.token)}")
        return data


def sync_file(client: GiteeContentsClient, root: Path, path: str, message_prefix: str, dry_run: bool = False) -> str:
    rel = normalize_repo_path(path)
    root_resolved = root.resolve()
    local = (root_resolved / rel).resolve()
    try:
        local.relative_to(root_resolved)
    except ValueError:
        fail(f"path escapes repository root: {path}")
    if not local.is_file():
        fail(f"local file not found: {rel}")

    content = local.read_bytes()
    message = f"{message_prefix}: update {rel}"
    remote = client.get_file(rel)
    if remote is None:
        if dry_run:
            print(f"would create {rel} on Gitee {client.branch}")
            return "created"
        client.put_file(rel, content, message)
        print(f"created {rel} on Gitee {client.branch}")
        return "created"

    remote_content = remote.get("content")
    if isinstance(remote_content, str):
        try:
            decoded = base64.b64decode("".join(remote_content.split()), validate=False)
            if decoded == content:
                print(f"{rel} already in sync")
                return "unchanged"
        except Exception:
            pass

    if dry_run:
        print(f"would update {rel} on Gitee {client.branch}")
        return "updated"
    sha = remote.get("sha")
    client.put_file(rel, content, message, sha=str(sha) if sha else None)
    print(f"updated {rel} on Gitee {client.branch}")
    return "updated"


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    if hasattr(sys.stderr, "reconfigure"):
        sys.stderr.reconfigure(encoding="utf-8")

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--path", action="append", default=None,
                        help="repository-relative file to sync (repeatable; defaults to the whitelist)")
    parser.add_argument("--root", default=str(ROOT), help="repository root (defaults to this checkout)")
    parser.add_argument("--owner", default=os.environ.get("GITEE_OWNER", DEFAULT_OWNER))
    parser.add_argument("--repo", default=os.environ.get("GITEE_REPO", DEFAULT_REPO))
    parser.add_argument("--api", default=os.environ.get("GITEE_API", DEFAULT_API))
    parser.add_argument("--branch", default="main")
    parser.add_argument("--message", default="", help="commit message prefix")
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()

    token = os.environ.get("GITEE_TOKEN", "").strip()
    if not token:
        fail("GITEE_TOKEN is not set")

    raw_paths = args.path if args.path else list(DEFAULT_PATHS)
    seen: set[str] = set()
    paths: list[str] = []
    for raw in raw_paths:
        try:
            rel = normalize_repo_path(raw)
        except ValueError as exc:
            fail(str(exc))
        if rel not in seen:
            seen.add(rel)
            paths.append(rel)
    if not paths:
        fail("no paths to sync")

    prefix = args.message.strip()
    if not prefix:
        sha = os.environ.get("GITHUB_SHA", "").strip()[:7]
        prefix = f"chore(sync): mirror GitHub main{(' @' + sha) if sha else ''}"

    client = GiteeContentsClient(args.api, args.owner, args.repo, token, args.branch)
    counts = {"updated": 0, "created": 0, "unchanged": 0}
    root = Path(args.root)
    for rel in paths:
        result = sync_file(client, root, rel, prefix, dry_run=args.dry_run)
        counts[result] += 1
    mode = " (dry run)" if args.dry_run else ""
    print(
        f"Gitee sync complete{mode}: {counts['updated']} updated, "
        f"{counts['created']} created, {counts['unchanged']} unchanged"
    )


if __name__ == "__main__":
    main()
