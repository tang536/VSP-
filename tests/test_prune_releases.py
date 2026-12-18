import contextlib
import importlib.util
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location(
    "prune_releases", ROOT / ".github" / "scripts" / "prune_releases.py")
prune_releases = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(prune_releases)

VERSION_DATA = {
    "desktop": {"version": "1.7.2"},
    "android": {"version": "1.8.5", "versionCode": 11805},
    "tagPrefix": {"desktop": "desktop-v", "android": "v"},
}


class _Handler(BaseHTTPRequestHandler):
    github_releases = []
    gitee_releases = []
    github_not_found = set()
    gitee_not_found = set()
    calls = []

    def log_message(self, *args):
        pass

    def _json(self, status, payload=None):
        body = b"" if payload is None else json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if body:
            self.wfile.write(body)

    def do_GET(self):
        parsed = urlsplit(self.path)
        _Handler.calls.append(("GET", self.path, dict(self.headers)))
        if parsed.path == "/gh/repos/o/r/releases":
            self._json(200, _Handler.github_releases)
        elif parsed.path == "/gitee/repos/o/r/releases":
            self._json(200, _Handler.gitee_releases)
        else:
            self._json(404, {"message": "not found"})

    def do_DELETE(self):
        parsed = urlsplit(self.path)
        _Handler.calls.append(("DELETE", self.path, dict(self.headers)))
        parts = parsed.path.strip("/").split("/")
        if parsed.path.startswith("/gh/repos/o/r/releases/"):
            release_id = int(parts[-1])
            if release_id in _Handler.github_not_found:
                self._json(404, {"message": "Not Found"})
            else:
                self._json(204)
        elif parsed.path.startswith("/gitee/repos/o/r/releases/"):
            release_id = int(parts[-1])
            if release_id in _Handler.gitee_not_found:
                self._json(404, {"message": "not found"})
            else:
                self._json(204)
        else:
            self._json(404, {"message": "not found"})


class PruneReleasesTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = f"http://127.0.0.1:{cls.server.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def setUp(self):
        _Handler.github_releases = []
        _Handler.gitee_releases = []
        _Handler.github_not_found = set()
        _Handler.gitee_not_found = set()
        _Handler.calls = []
        self.tmp = Path(tempfile.mkdtemp(prefix="vsp_prune_"))

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def write_versions(self):
        path = self.tmp / "version.json"
        path.write_text(json.dumps(VERSION_DATA, ensure_ascii=False), encoding="utf-8")
        return path

    def test_tag_filter_keeps_current_and_unrelated_tags(self):
        keep, pattern = prune_releases.load_release_config(self.write_versions())
        self.assertEqual(keep, {"v1.8.5", "desktop-v1.7.2"})
        self.assertTrue(prune_releases.should_delete("v1.8.4", keep, pattern))
        self.assertTrue(prune_releases.should_delete("desktop-v1.7.1", keep, pattern))
        self.assertFalse(prune_releases.should_delete("v1.8.5", keep, pattern))
        self.assertFalse(prune_releases.should_delete("desktop-v1.7.2", keep, pattern))
        self.assertFalse(prune_releases.should_delete("notes-only", keep, pattern))
        self.assertFalse(prune_releases.should_delete("v1.8.5-beta", keep, pattern))

    def test_github_prune_deletes_only_old_managed_releases(self):
        _Handler.github_releases = [
            {"id": 11, "tag_name": "v1.8.5"},
            {"id": 12, "tag_name": "v1.8.4"},
            {"id": 13, "tag_name": "desktop-v1.7.2"},
            {"id": 14, "tag_name": "desktop-v1.7.1"},
            {"id": 15, "tag_name": "notes-only"},
            {"id": 16, "tag_name": "v1.8.3"},
        ]
        keep, pattern = prune_releases.load_release_config(self.write_versions())
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            deleted = prune_releases.prune_github(
                self.base + "/gh", "o", "r", "gh-secret", keep, pattern)
        self.assertEqual(deleted, ["v1.8.4", "desktop-v1.7.1", "v1.8.3"])
        delete_paths = [path for method, path, _ in _Handler.calls if method == "DELETE"]
        self.assertEqual(delete_paths, [
            "/gh/repos/o/r/releases/12",
            "/gh/repos/o/r/releases/14",
            "/gh/repos/o/r/releases/16",
        ])
        auth = [headers.get("Authorization") for method, _, headers in _Handler.calls if method == "DELETE"]
        self.assertTrue(all(value == "Bearer gh-secret" for value in auth))
        self.assertNotIn("gh-secret", out.getvalue())

    def test_gitee_prune_tolerates_already_deleted_and_redacts_token(self):
        _Handler.gitee_releases = [
            {"id": 21, "tag_name": "v1.8.5"},
            {"id": 22, "tag_name": "v1.8.4"},
            {"id": 23, "tag_name": "desktop-v1.7.2"},
            {"id": 24, "tag_name": "desktop-v1.7.1"},
            {"id": 25, "tag_name": "custom"},
        ]
        _Handler.gitee_not_found = {24}
        keep, pattern = prune_releases.load_release_config(self.write_versions())
        out = io.StringIO()
        err = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            deleted = prune_releases.prune_gitee(
                self.base + "/gitee", "o", "r", "gitee-secret", keep, pattern)
        self.assertEqual(deleted, ["v1.8.4"])
        self.assertIn("already deleted", out.getvalue())
        combined = out.getvalue() + err.getvalue()
        self.assertNotIn("gitee-secret", combined)

        list_call = next(call for call in _Handler.calls if call[0] == "GET")
        query = parse_qs(urlsplit(list_call[1]).query)
        self.assertEqual(query["access_token"], ["gitee-secret"])
        delete_paths = [path for method, path, _ in _Handler.calls if method == "DELETE"]
        self.assertEqual(len(delete_paths), 2)
        self.assertTrue(delete_paths[0].startswith("/gitee/repos/o/r/releases/22?"))
        self.assertIn("access_token=gitee-secret", delete_paths[0])

    def test_redact_hides_tokens_and_access_token_query(self):
        text = "failed access_token=abc123&x=1 token=abc123"
        cleaned = prune_releases.redact(text, "abc123")
        self.assertNotIn("abc123", cleaned)
        self.assertIn("access_token=***", cleaned)

    def test_cli_skips_gitee_when_token_missing(self):
        versions = self.write_versions()
        env = {k: v for k, v in os.environ.items() if k not in ("GITEE_TOKEN", "GH_TOKEN", "GITHUB_TOKEN")}
        env["PYTHONIOENCODING"] = "utf-8"
        result = subprocess.run(
            [sys.executable, str(ROOT / ".github" / "scripts" / "prune_releases.py"),
             "--version-file", str(versions), "--skip-github"],
            capture_output=True, text=True, encoding="utf-8", env=env,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("skipping Gitee release cleanup", result.stdout)


if __name__ == "__main__":
    unittest.main()
