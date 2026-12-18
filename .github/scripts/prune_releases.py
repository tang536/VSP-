#!/usr/bin/env python3
"""Remove older release entries after a new version has been published.

Only release entries whose tag matches one of the configured platform tag
prefixes plus ``MAJOR.MINOR.PATCH`` are considered.  The current Android and
desktop tags from ``version.json`` plus any unrelated releases are kept.  Tags
themselves are left untouched; only the GitHub/Gitee release objects (and their
attached installers) are deleted.  Tokens are read from the environment and
never printed.
"""
from __future__ import annotations

import argparse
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
VERSION_FILE = ROOT / "version.json"
KINDS = ("android", "desktop")
DEFAULT_OWNER = "tang-rongqiang"
DEFAULT_REPO = "VSP"


def fail(message: str) -> NoReturn:
    print(f"error: {message}", file=sys.stderr)
    raise SystemExit(1)


def redact(text: str, *tokens: str) -> str:
    for token in tokens:
        if token:
            text = text.replace(token, "***")
    return re.sub(r"(access_token=)[^&\s]+", r"\1***", text)


def load_release_config(path: Path) -> tuple[set[str], re.Pattern[str]]:
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        fail(f"cannot read {path.name}: {exc}")
    if not isinstance(data, dict):
        fail(f"{path.name} must contain a JSON object")
    prefixes = data.get("tagPrefix")
    if not isinstance(prefixes, dict):
        fail(f"{path.name} is missing tagPrefix")

    keep: set[str] = set()
    escaped_prefixes: list[str] = []
    for kind in KINDS:
        entry = data.get(kind)
        if not isinstance(entry, dict) or not isinstance(entry.get("version"), str):
            fail(f"{path.name} is missing {kind}.version")
        version = entry["version"].strip()
        prefix = prefixes.get(kind)
        if not isinstance(prefix, str) or not prefix:
            fail(f"{path.name} is missing tagPrefix.{kind}")
        if not re.fullmatch(r"\d+\.\d+\.\d+", version):
            fail(f"{path.name} has invalid {kind}.version: {version!r}")
        keep.add(prefix + version)
        escaped_prefixes.append(re.escape(prefix))

    pattern = re.compile(r"^(?:" + "|".join(escaped_prefixes) + r")\d+\.\d+\.\d+$")
    return keep, pattern


def should_delete(tag: Any, keep: set[str], pattern: re.Pattern[str]) -> bool:
    return isinstance(tag, str) and tag not in keep and bool(pattern.fullmatch(tag))


def _request(
    method: str,
    url: str,
    *,
    headers: dict[str, str] | None = None,
    timeout: int = 60,
    tokens: tuple[str, ...] = (),
) -> tuple[int, Any]:
    request_headers = {
        "Accept": "application/json",
        "User-Agent": "VSP-Release-Pruner/1.0",
    }
    request_headers.update(headers or {})
    request = urllib.request.Request(url, headers=request_headers, method=method)
    safe_url = url.split("?", 1)[0]
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            status = response.status
            body = response.read()
    except urllib.error.HTTPError as exc:
        status = exc.code
        body = exc.read()
    except Exception as exc:
        fail(redact(f"{method} {safe_url} failed: {exc}", *tokens))
    text = body.decode("utf-8", "replace")
    if not text:
        return status, None
    try:
        return status, json.loads(text)
    except json.JSONDecodeError:
        return status, text


def _github_headers(token: str) -> dict[str, str]:
    return {
        "Accept": "application/vnd.github+json",
        "Authorization": f"Bearer {token}",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "VSP-Release-Pruner/1.0",
    }


def _list_github(api: str, owner: str, repo: str, token: str) -> list[dict[str, Any]]:
    base = api.rstrip("/")
    owner_q = urllib.parse.quote(owner)
    repo_q = urllib.parse.quote(repo)
    releases: list[dict[str, Any]] = []
    for page in range(1, 101):
        url = f"{base}/repos/{owner_q}/{repo_q}/releases?per_page=100&page={page}"
        status, items = _request("GET", url, headers=_github_headers(token), tokens=(token,))
        if status != 200 or not isinstance(items, list):
            fail(redact(f"listing GitHub releases failed (HTTP {status}): {str(items)[:300]}", token))
        releases.extend(item for item in items if isinstance(item, dict))
        if len(items) < 100:
            break
    return releases


def prune_github(
    api: str,
    owner: str,
    repo: str,
    token: str,
    keep: set[str],
    pattern: re.Pattern[str],
    *,
    dry_run: bool = False,
) -> list[str]:
    base = api.rstrip("/")
    owner_q = urllib.parse.quote(owner)
    repo_q = urllib.parse.quote(repo)
    deleted: list[str] = []
    for release in _list_github(api, owner, repo, token):
        tag = release.get("tag_name")
        release_id = release.get("id")
        if release_id is None or not should_delete(tag, keep, pattern):
            continue
        tag_text = str(tag)
        if dry_run:
            print(f"would delete GitHub release {tag_text} (id {release_id})")
            deleted.append(tag_text)
            continue
        url = f"{base}/repos/{owner_q}/{repo_q}/releases/{release_id}"
        status, data = _request("DELETE", url, headers=_github_headers(token), tokens=(token,))
        if status in (200, 204):
            print(f"deleted GitHub release {tag_text} (id {release_id})")
            deleted.append(tag_text)
        elif status == 404:
            print(f"GitHub release {tag_text} already deleted")
        else:
            fail(redact(
                f"deleting GitHub release {tag_text} failed (HTTP {status}): {str(data)[:300]}",
                token,
            ))
    return deleted


def _list_gitee(api: str, owner: str, repo: str, token: str) -> list[dict[str, Any]]:
    base = api.rstrip("/")
    owner_q = urllib.parse.quote(owner)
    repo_q = urllib.parse.quote(repo)
    releases: list[dict[str, Any]] = []
    for page in range(1, 101):
        query = urllib.parse.urlencode({
            "access_token": token,
            "page": page,
            "per_page": 100,
            "direction": "desc",
        })
        url = f"{base}/repos/{owner_q}/{repo_q}/releases?{query}"
        status, items = _request("GET", url, tokens=(token,))
        if status != 200 or not isinstance(items, list):
            fail(redact(f"listing Gitee releases failed (HTTP {status}): {str(items)[:300]}", token))
        releases.extend(item for item in items if isinstance(item, dict))
        if len(items) < 100:
            break
    return releases


def prune_gitee(
    api: str,
    owner: str,
    repo: str,
    token: str,
    keep: set[str],
    pattern: re.Pattern[str],
    *,
    dry_run: bool = False,
) -> list[str]:
    base = api.rstrip("/")
    owner_q = urllib.parse.quote(owner)
    repo_q = urllib.parse.quote(repo)
    deleted: list[str] = []
    for release in _list_gitee(api, owner, repo, token):
        tag = release.get("tag_name")
        release_id = release.get("id")
        if release_id is None or not should_delete(tag, keep, pattern):
            continue
        tag_text = str(tag)
        if dry_run:
            print(f"would delete Gitee release {tag_text} (id {release_id})")
            deleted.append(tag_text)
            continue
        query = urllib.parse.urlencode({"access_token": token})
        url = f"{base}/repos/{owner_q}/{repo_q}/releases/{release_id}?{query}"
        status, data = _request("DELETE", url, tokens=(token,))
        if status in (200, 204):
            print(f"deleted Gitee release {tag_text} (id {release_id})")
            deleted.append(tag_text)
        elif status == 404:
            print(f"Gitee release {tag_text} already deleted")
        else:
            fail(redact(
                f"deleting Gitee release {tag_text} failed (HTTP {status}): {str(data)[:300]}",
                token,
            ))
    return deleted


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    if hasattr(sys.stderr, "reconfigure"):
        sys.stderr.reconfigure(encoding="utf-8")

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version-file", default=str(VERSION_FILE))
    parser.add_argument("--github-owner", default="")
    parser.add_argument("--github-repo", default="")
    parser.add_argument("--github-api",
                        default=os.environ.get("GITHUB_API_URL", "https://api.github.com"))
    parser.add_argument("--gitee-owner", default=os.environ.get("GITEE_OWNER", DEFAULT_OWNER))
    parser.add_argument("--gitee-repo", default=os.environ.get("GITEE_REPO", DEFAULT_REPO))
    parser.add_argument("--gitee-api",
                        default=os.environ.get("GITEE_API", "https://gitee.com/api/v5"))
    parser.add_argument("--skip-github", action="store_true")
    parser.add_argument("--skip-gitee", action="store_true")
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()

    keep, pattern = load_release_config(Path(args.version_file))

    if not args.skip_github:
        repo_full = os.environ.get("GITHUB_REPOSITORY", "")
        env_owner, _, env_repo = repo_full.partition("/")
        owner = args.github_owner or env_owner
        repo = args.github_repo or env_repo
        if not owner or not repo:
            fail("GitHub owner/repo is missing (pass --github-owner/--github-repo or set GITHUB_REPOSITORY)")
        token = (os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN") or "").strip()
        if not token:
            fail("GH_TOKEN / GITHUB_TOKEN is not set")
        prune_github(args.github_api, owner, repo, token, keep, pattern, dry_run=args.dry_run)

    if not args.skip_gitee:
        token = os.environ.get("GITEE_TOKEN", "").strip()
        if not token:
            print("GITEE_TOKEN is not set; skipping Gitee release cleanup")
        else:
            prune_gitee(
                args.gitee_api, args.gitee_owner, args.gitee_repo, token,
                keep, pattern, dry_run=args.dry_run,
            )


if __name__ == "__main__":
    main()
