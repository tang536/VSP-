import base64
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import unittest
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / ".github" / "scripts" / "gitee_sync.py"
sys.path.insert(0, str(ROOT / ".github" / "scripts"))
import gitee_sync  # noqa: E402

TOKEN = "gitee-sync-secret-token-789"


def _sha(data: bytes) -> str:
    return hashlib.sha1(data).hexdigest()


class _State:
    def __init__(self):
        self.files = {}
        self.requests = []
        self.reject_put = set()
        self.leak_error = {}

    def reset(self):
        self.files = {}
        self.requests = []
        self.reject_put = set()
        self.leak_error = {}


STATE = _State()


class _Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def _send(self, status, payload):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _parse(self):
        parsed = urllib.parse.urlparse(self.path)
        query = urllib.parse.parse_qs(parsed.query)
        prefix = "/api/v5/repos/o/r/contents/"
        path = urllib.parse.unquote(parsed.path[len(prefix):]) if parsed.path.startswith(prefix) else None
        return parsed, query, path

    def do_GET(self):
        parsed, query, path = self._parse()
        STATE.requests.append(("GET", path, query))
        if query.get("access_token") != [TOKEN]:
            self._send(401, {"message": "bad token"})
            return
        if path in STATE.leak_error:
            self._send(STATE.leak_error[path], {"message": f"server echoed {TOKEN} access_token={TOKEN}"})
            return
        entry = STATE.files.get(path)
        if entry is None:
            self._send(404, {"message": "not found"})
            return
        self._send(200, {
            "type": "file",
            "encoding": "base64",
            "path": path,
            "name": path.rsplit("/", 1)[-1],
            "sha": entry["sha"],
            "content": base64.b64encode(entry["content"]).decode("ascii"),
        })

    def do_PUT(self):
        self._write("PUT", 200)

    def do_POST(self):
        self._write("POST", 201)

    def _write(self, method, ok_status):
        parsed, query, path = self._parse()
        length = int(self.headers.get("Content-Length", "0"))
        body = json.loads(self.rfile.read(length).decode("utf-8"))
        STATE.requests.append((method, path, query, body))
        if query.get("access_token") != [TOKEN]:
            self._send(401, {"message": "bad token"})
            return
        if method == "PUT" and path in STATE.reject_put:
            self._send(405, {"message": "method not allowed"})
            return
        content = base64.b64decode(body["content"])
        existing = STATE.files.get(path)
        if method == "PUT":
            if existing is None:
                self._send(404, {"message": "not found"})
                return
            if body.get("sha") != existing["sha"]:
                self._send(400, {"message": "sha mismatch"})
                return
        STATE.files[path] = {"content": content, "sha": _sha(content + method.encode())}
        self._send(ok_status, {"content": {"path": path, "sha": STATE.files[path]["sha"]}})


class GiteeSyncTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        cls.api = f"http://127.0.0.1:{cls.server.server_address[1]}/api/v5"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def setUp(self):
        STATE.reset()
        self.tmp = Path(tempfile.mkdtemp(prefix="vsp_gitee_sync_"))

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def write(self, rel, content: bytes):
        target = self.tmp / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(content)
        return target

    def run_cli(self, *args, token=TOKEN):
        env = {k: v for k, v in os.environ.items() if k not in ("GITEE_TOKEN", "GITHUB_SHA", "GITEE_API")}
        if token is not None:
            env["GITEE_TOKEN"] = token
        proc = subprocess.run(
            [sys.executable, str(SCRIPT), "--root", str(self.tmp),
             "--api", self.api, "--owner", "o", "--repo", "r", *args],
            capture_output=True, text=True, encoding="utf-8", env=env,
        )
        return proc

    def test_default_whitelist_and_path_validation(self):
        self.assertEqual(
            list(gitee_sync.DEFAULT_PATHS),
            ["version.json", "apk/dist/latest.json", "desktop/dist/latest.json", "README.md"],
        )
        for rel in gitee_sync.DEFAULT_PATHS:
            self.assertTrue((ROOT / rel).is_file(), rel)
        for bad in ("../x", "/abs", "C:/x", "a/../b", "", "a\\..\\b", "."):
            with self.assertRaises(ValueError, msg=bad):
                gitee_sync.normalize_repo_path(bad)
        self.assertEqual(gitee_sync.normalize_repo_path("a\\./b"), "a/b")

    def test_cli_updates_creates_and_skips_unchanged(self):
        version = b'{"desktop": {"version": "1.7.1"}}\n'
        apk_local = b'{"version": "1.8.4", "new": true}\n'
        apk_remote_old = b'{"version": "1.8.3"}\n'
        desktop_local = b'{"version": "1.7.1", "signature": {"alg": "ES256"}}\n'
        self.write("version.json", version)
        self.write("apk/dist/latest.json", apk_local)
        self.write("desktop/dist/latest.json", desktop_local)
        STATE.files["version.json"] = {"content": version, "sha": "sha-version"}
        STATE.files["apk/dist/latest.json"] = {"content": apk_remote_old, "sha": "sha-apk-old"}

        proc = self.run_cli("--path", "version.json", "--path", "apk/dist/latest.json",
                            "--path", "desktop/dist/latest.json", "--message", "chore(sync): test")
        self.assertEqual(proc.returncode, 0, proc.stderr + proc.stdout)
        self.assertIn("version.json already in sync", proc.stdout)
        self.assertIn("updated apk/dist/latest.json", proc.stdout)
        self.assertIn("created desktop/dist/latest.json", proc.stdout)
        self.assertIn("1 updated, 1 created, 1 unchanged", proc.stdout)
        self.assertNotIn(TOKEN, proc.stdout + proc.stderr)

        writes = [r for r in STATE.requests if r[0] in ("PUT", "POST")]
        self.assertEqual([(r[0], r[1]) for r in writes], [
            ("PUT", "apk/dist/latest.json"),
            ("POST", "desktop/dist/latest.json"),
        ])
        put_body = writes[0][3]
        self.assertEqual(put_body["sha"], "sha-apk-old")
        self.assertEqual(put_body["branch"], "main")
        self.assertEqual(put_body["message"], "chore(sync): test: update apk/dist/latest.json")
        self.assertEqual(base64.b64decode(put_body["content"]), apk_local)
        post_body = writes[1][3]
        self.assertNotIn("sha", post_body)
        self.assertEqual(base64.b64decode(post_body["content"]), desktop_local)
        self.assertNotIn(TOKEN, json.dumps([r[3] for r in writes]))
        self.assertTrue(all(r[2].get("access_token") == [TOKEN] for r in STATE.requests))
        self.assertTrue(all(r[2].get("ref") == ["main"] for r in STATE.requests if r[0] == "GET"))
        self.assertEqual(STATE.files["apk/dist/latest.json"]["content"], apk_local)
        self.assertEqual(STATE.files["desktop/dist/latest.json"]["content"], desktop_local)

    def test_put_falls_back_to_post(self):
        local = b"hello updated\n"
        self.write("version.json", local)
        STATE.files["version.json"] = {"content": b"old\n", "sha": "sha-old"}
        STATE.reject_put.add("version.json")
        proc = self.run_cli("--path", "version.json")
        self.assertEqual(proc.returncode, 0, proc.stderr + proc.stdout)
        self.assertIn("updated version.json", proc.stdout)
        methods = [r[0] for r in STATE.requests if r[0] in ("PUT", "POST")]
        self.assertEqual(methods, ["PUT", "POST"])
        self.assertEqual(STATE.files["version.json"]["content"], local)

    def test_dry_run_does_not_write(self):
        local = b"changed\n"
        self.write("version.json", local)
        STATE.files["version.json"] = {"content": b"old\n", "sha": "sha-old"}
        proc = self.run_cli("--path", "version.json", "--dry-run")
        self.assertEqual(proc.returncode, 0, proc.stderr + proc.stdout)
        self.assertIn("would update version.json", proc.stdout)
        self.assertIn("(dry run)", proc.stdout)
        self.assertFalse([r for r in STATE.requests if r[0] in ("PUT", "POST")])

    def test_missing_token_and_missing_file_fail(self):
        proc = self.run_cli("--path", "version.json", token=None)
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("GITEE_TOKEN is not set", proc.stderr)
        STATE.requests = []
        proc = self.run_cli("--path", "version.json")
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("local file not found", proc.stderr)
        self.assertEqual(STATE.requests, [])
        proc = self.run_cli("--path", "../outside.json")
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("path traversal", proc.stderr)

    def test_errors_are_redacted(self):
        self.write("version.json", b"{}\n")
        STATE.leak_error["version.json"] = 500
        proc = self.run_cli("--path", "version.json")
        self.assertNotEqual(proc.returncode, 0)
        combined = proc.stdout + proc.stderr
        self.assertNotIn(TOKEN, combined)
        self.assertIn("***", proc.stderr)
        self.assertIn("HTTP 500", proc.stderr)


if __name__ == "__main__":
    unittest.main()
