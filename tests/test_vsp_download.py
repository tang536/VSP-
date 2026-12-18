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


class DownloadStabilityTests(unittest.TestCase):
    def setUp(self):
        self.base = tempfile.mkdtemp(prefix="vsp_stable_")
        self.download_dir = os.path.join(self.base, "download")
        self.state_dir = os.path.join(self.base, "state")
        os.makedirs(self.download_dir)
        os.makedirs(self.state_dir)
        vsp.set_state_dir(self.state_dir)
        vsp.set_private_dir(self.download_dir)
        self.real_http = vsp._http_stream
        self.real_delays = vsp._AUTO_RETRY_DELAYS
        vsp._AUTO_RETRY_DELAYS = (0.05, 0.05)

    def tearDown(self):
        vsp._http_stream = self.real_http
        vsp._AUTO_RETRY_DELAYS = self.real_delays
        vsp.set_state_dir("")
        vsp.set_private_dir("")
        shutil.rmtree(self.base, ignore_errors=True)

    def _wait(self, tid, timeout=8):
        deadline = time.time() + timeout
        task = None
        while time.time() < deadline:
            task = next((t for t in json.loads(vsp.get_tasks())
                         if str(t.get("taskId")) == str(tid)), None)
            if task and task.get("status") in ("done", "error", "paused"):
                return task
            time.sleep(0.05)
        return task

    def _start_direct(self, title="重试视频"):
        return vsp.start_download("http://127.0.0.1:1/page",
                                  "url:http://127.0.0.1:1/movie.mp4", title)

    def test_transient_error_is_auto_retried(self):
        calls = []

        def flaky(url, dest, tid, headers=None, on_progress=None, **kwargs):
            calls.append(1)
            if len(calls) == 1:
                raise Exception("Connection reset by peer")
            with open(dest, "wb") as f:
                f.write(b"x" * 4096)
            if on_progress:
                on_progress(4096, 4096)
            return dest

        vsp._http_stream = flaky
        tid = self._start_direct()
        task = self._wait(tid)
        self.assertIsNotNone(task)
        self.assertEqual(task.get("status"), "done", task)
        self.assertEqual(len(calls), 2)
        path = os.path.join(vsp.get_download_dir(), task["filename"])
        self.assertTrue(os.path.isfile(path), task)

    def test_non_transient_error_is_not_retried(self):
        calls = []

        def no_space(url, dest, tid, headers=None, on_progress=None, **kwargs):
            calls.append(1)
            raise Exception("磁盘空间不足：测试")

        vsp._http_stream = no_space
        tid = self._start_direct("空间不足")
        task = self._wait(tid)
        self.assertEqual(task.get("status"), "error", task)
        self.assertIn("磁盘空间不足", task.get("error", ""))
        time.sleep(0.3)
        self.assertEqual(len(calls), 1)

    def test_auto_retry_gives_up_after_limit(self):
        calls = []

        def always_timeout(url, dest, tid, headers=None, on_progress=None, **kwargs):
            calls.append(1)
            raise Exception("timed out")

        vsp._http_stream = always_timeout
        tid = self._start_direct("重试耗尽")
        task = self._wait(tid, timeout=10)
        self.assertEqual(task.get("status"), "error", task)
        self.assertIn("timed out", task.get("error", ""))
        self.assertEqual(len(calls), 1 + vsp._AUTO_RETRY_MAX)

    def test_cancel_during_retry_wait_stops_retry(self):
        calls = []

        def flaky(url, dest, tid, headers=None, on_progress=None, **kwargs):
            calls.append(1)
            raise Exception("Connection reset by peer")

        vsp._AUTO_RETRY_DELAYS = (1.5,)
        vsp._http_stream = flaky
        tid = self._start_direct("取消重试")
        deadline = time.time() + 5
        while time.time() < deadline:
            task = next((t for t in json.loads(vsp.get_tasks())
                         if str(t.get("taskId")) == str(tid)), None)
            if task and "自动重试" in (task.get("speed") or ""):
                break
            time.sleep(0.05)
        vsp.cancel_task(tid)
        task = self._wait(tid, timeout=4)
        self.assertEqual(task.get("status"), "error", task)
        self.assertEqual(task.get("error"), "已取消")
        time.sleep(0.4)
        self.assertEqual(len(calls), 1)

    def test_transient_error_classifier(self):
        self.assertTrue(vsp._is_transient_download_error(Exception("Connection reset by peer")))
        self.assertTrue(vsp._is_transient_download_error(Exception("timed out")))
        self.assertTrue(vsp._is_transient_download_error(Exception("下载文件为空，请重试")))
        self.assertFalse(vsp._is_transient_download_error(Exception("已取消")))
        self.assertFalse(vsp._is_transient_download_error(Exception("磁盘空间不足：x")))
        self.assertFalse(vsp._is_transient_download_error(Exception("解析失败")))
        self.assertFalse(vsp._is_transient_download_error(Exception("网络长时间无响应，请重试")))

    def test_free_space_check_rejects_impossible_size(self):
        vsp._ensure_free_space(self.download_dir, 1024)
        with self.assertRaises(Exception) as ctx:
            vsp._ensure_free_space(self.download_dir, 10 ** 18)
        self.assertIn("磁盘空间不足", str(ctx.exception))

    def test_multi_connection_count_adapts_to_size(self):
        self.assertEqual(vsp._multi_connection_count(1024), 2)
        self.assertEqual(vsp._multi_connection_count(10 * 1024 * 1024), 4)
        self.assertEqual(vsp._multi_connection_count(60 * 1024 * 1024), 6)
        self.assertEqual(vsp._multi_connection_count(300 * 1024 * 1024), 8)

    def test_cleanup_temp_artifacts_removes_stale_files_only(self):
        old = time.time() - 3 * 3600
        stale_names = ["a.mp4.part", "a.mp4.part1", "a.mp4.ytdl", "a.tmp"]
        fresh_names = ["b.mp4.part", "keep.mp4"]
        for name in stale_names + fresh_names:
            path = os.path.join(self.download_dir, name)
            with open(path, "w", encoding="utf-8") as f:
                f.write("x")
            if name in stale_names:
                os.utime(path, (old, old))
        cache_root = os.path.join(self.state_dir, "hls_cache")
        old_cache = os.path.join(cache_root, "old-cache")
        new_cache = os.path.join(cache_root, "new-cache")
        os.makedirs(old_cache)
        os.makedirs(new_cache)
        os.utime(old_cache, (old, old))
        removed = vsp.cleanup_temp_artifacts(1)
        self.assertGreaterEqual(removed, 5)
        for name in stale_names:
            self.assertFalse(os.path.exists(os.path.join(self.download_dir, name)), name)
        for name in fresh_names:
            self.assertTrue(os.path.exists(os.path.join(self.download_dir, name)), name)
        self.assertFalse(os.path.exists(old_cache))
        self.assertTrue(os.path.exists(new_cache))


if __name__ == "__main__":
    unittest.main()
