import json
import os
import shutil
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "apk" / "app" / "src" / "main" / "python"))
import vsp  # noqa: E402

PAYLOAD = b"0" * 5000


class _Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        self.send_response(200)
        self.send_header("Content-Type", "video/mp4")
        self.send_header("Content-Length", str(len(PAYLOAD)))
        self.send_header("Accept-Ranges", "bytes")
        self.end_headers()
        self.wfile.write(PAYLOAD)

    def do_HEAD(self):
        self.send_response(200)
        self.send_header("Content-Type", "video/mp4")
        self.send_header("Content-Length", str(len(PAYLOAD)))
        self.send_header("Accept-Ranges", "bytes")
        self.end_headers()


class DownloadNamingTests(unittest.TestCase):
    def test_direct_download_uses_template_subdirectories(self):
        server = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        port = server.server_address[1]
        base = tempfile.mkdtemp(prefix="vsp_dl_")
        try:
            vsp.set_private_dir(os.path.join(base, "state"))
            tid = vsp.start_download(
                f"http://127.0.0.1:{port}/page",
                f"url:http://127.0.0.1:{port}/movie.mp4",
                "测试视频",
                media_id="42",
                uploader="作者",
                source="demo",
                name_template="{site}/{date}/{title} [{quality}]",
            )
            deadline = time.time() + 20
            task = None
            while time.time() < deadline:
                tasks = json.loads(vsp.get_tasks())
                task = next((t for t in tasks if str(t.get("taskId")) == str(tid)), None)
                if task and task.get("status") in ("done", "error"):
                    break
                time.sleep(0.1)
            self.assertIsNotNone(task)
            self.assertEqual(task.get("status"), "done", task)
            path = os.path.join(vsp.get_download_dir(), task["filename"])
            self.assertTrue(os.path.isfile(path), task)
            self.assertEqual(os.path.getsize(path), len(PAYLOAD))
            self.assertTrue(task["filename"].startswith("demo/"), task["filename"])
            self.assertTrue(task["filename"].endswith(".mp4"), task["filename"])
        finally:
            server.shutdown()
            server.server_close()
            vsp.set_private_dir("")
            shutil.rmtree(base, ignore_errors=True)


if __name__ == "__main__":
    unittest.main()
