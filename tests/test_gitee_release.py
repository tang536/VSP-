import importlib.util
import json
import os
import shutil
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location(
    "gitee_release", ROOT / ".github" / "scripts" / "gitee_release.py")
gitee_release = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(gitee_release)

TOKEN = "very-secret-token-123"


class _Handler(BaseHTTPRequestHandler):
    seen = {}

    def log_message(self, *args):
        pass

    def _json(self, status, payload):
        body = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if "/releases/tags/" in self.path:
            self._json(200, {"id": 7, "tag_name": "v9.9.9", "assets": []})
        else:
            self._json(404, {"message": "not found"})

    def do_PATCH(self):
        length = int(self.headers.get("Content-Length", "0"))
        req = self.rfile.read(length)
        self.assert_ok = b"v9.9.9" in req
        self._json(200, {"id": 7, "tag_name": "v9.9.9", "assets": []})

    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        _Handler.seen["upload"] = self.rfile.read(length)
        _Handler.seen["headers"] = dict(self.headers)
        self._json(201, {"id": 99, "name": "vsp_gitee_test.apk"})

    def do_DELETE(self):
        self._json(204, {})


class GiteeReleaseTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = f"http://127.0.0.1:{cls.server.server_address[1]}/api/v5"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="vsp_gitee_"))

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def test_redact_removes_token_and_query(self):
        text = f"failed https://x/y?access_token={TOKEN}&a=1 token={TOKEN}"
        cleaned = gitee_release.redact(text, TOKEN)
        self.assertNotIn(TOKEN, cleaned)
        self.assertIn("access_token=***", cleaned)

    def test_release_lifecycle_and_multipart_upload(self):
        asset = self.tmp / "vsp_gitee_test.apk"
        asset.write_bytes(b"APKDATA" * 10000)
        client = gitee_release.GiteeClient(self.base, "o", "r", TOKEN)
        release = client.find_release("v9.9.9")
        self.assertEqual(release["id"], 7)
        updated = client.update_release(7, {"tag_name": "v9.9.9", "name": "t", "body": "b"})
        self.assertEqual(updated["id"], 7)
        uploaded = client.upload_asset(7, asset)
        self.assertEqual(uploaded["id"], 99)
        body = _Handler.seen["upload"]
        self.assertTrue(body.startswith(b"--"))
        self.assertIn(b'name="file"; filename="vsp_gitee_test.apk"', body)
        self.assertIn(b"APKDATA" * 10000, body)
        self.assertTrue(body.endswith(b"--\r\n"))
        self.assertIn("multipart/form-data; boundary=", _Handler.seen["headers"].get("Content-Type", ""))

    def test_sha256_of_matches_stdlib(self):
        import hashlib
        asset = self.tmp / "a.bin"
        asset.write_bytes(b"abc" * 100)
        self.assertEqual(gitee_release.sha256_of(asset), hashlib.sha256(b"abc" * 100).hexdigest())


if __name__ == "__main__":
    unittest.main()
