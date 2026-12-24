import json
import os
import re
import shutil
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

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


class _RangeHandler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        server = self.server
        server.requests.append((self.path, dict(self.headers)))
        data = server.payload
        etag = server.etag
        rng = self.headers.get("Range")
        if_range = self.headers.get("If-Range")
        if rng and getattr(server, "support_range", True) \
                and (not if_range or if_range == etag):
            m = re.match(r"bytes=(\d+)-(\d*)", rng)
            if m:
                start = int(m.group(1))
                end = int(m.group(2)) if m.group(2) else len(data) - 1
                end = min(end, len(data) - 1)
                if start > end:
                    self.send_response(416)
                    self.end_headers()
                    return
                body = data[start:end + 1]
                self.send_response(206)
                self.send_header("Content-Type", "video/mp4")
                self.send_header("ETag", etag)
                self.send_header("Content-Range",
                                 "bytes %d-%d/%d" % (start, end, len(data)))
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return
        self.send_response(200)
        self.send_header("Content-Type", "video/mp4")
        self.send_header("ETag", etag)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


class DownloadReliabilityTests(unittest.TestCase):
    def setUp(self):
        self.base = tempfile.mkdtemp(prefix="vsp_reli_")
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), _RangeHandler)
        self.server.requests = []
        self.server.support_range = True
        self.payload = b"0123456789" * 1000
        self.server.payload = self.payload
        self.server.etag = '"v1"'
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.port = self.server.server_address[1]
        self.url = "http://127.0.0.1:%d/video.mp4" % self.port

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        shutil.rmtree(self.base, ignore_errors=True)

    def test_http_stream_resume_if_range_and_validator_change_restart(self):
        dest = os.path.join(self.base, "part.bin")
        with open(dest, "wb") as f:
            f.write(self.payload[:1500])
        vsp._save_part_meta(dest, {
            "url": self.url, "etag": '"v1"', "lastModified": "",
            "total": len(self.payload),
        })
        progress = []
        vsp._http_stream(self.url, dest, 987654,
                         on_progress=lambda d, t: progress.append((d, t)),
                         max_stall=2, deadline=10)
        with open(dest, "rb") as f:
            self.assertEqual(f.read(), self.payload)
        self.assertEqual(progress[-1], (len(self.payload), len(self.payload)))
        req = self.server.requests[-1][1]
        self.assertEqual(req.get("Range"), "bytes=1500-")
        self.assertEqual(req.get("If-Range"), '"v1"')
        self.assertFalse(os.path.exists(vsp._part_meta_path(dest)))

        # 源站文件已变化：If-Range 不匹配，服务器回 200 全量，应从头覆盖
        new_payload = b"ABCDEFGH" * 800
        self.server.payload = new_payload
        self.server.etag = '"v2"'
        self.server.requests.clear()
        with open(dest, "wb") as f:
            f.write(self.payload[:1000])
        vsp._save_part_meta(dest, {
            "url": self.url, "etag": '"v1"', "lastModified": "",
            "total": len(self.payload),
        })
        vsp._http_stream(self.url, dest, 987654, max_stall=2, deadline=10)
        with open(dest, "rb") as f:
            self.assertEqual(f.read(), new_payload)
        req = self.server.requests[0][1]
        self.assertEqual(req.get("Range"), "bytes=1000-")
        self.assertEqual(req.get("If-Range"), '"v1"')
        self.assertFalse(os.path.exists(vsp._part_meta_path(dest)))

    def test_multi_download_resumes_parts_with_etag(self):
        payload = bytes((i * 7) % 251 for i in range(12000))
        self.server.payload = payload
        self.server.etag = '"multi-v1"'
        dest = os.path.join(self.base, "multi.bin")
        old_min = vsp._MULTI_MIN_BYTES
        vsp._MULTI_MIN_BYTES = 100
        try:
            with open(dest + ".part0", "wb") as f:
                f.write(payload[:1234])
            vsp._save_multi_meta(dest, {
                "url": self.url, "total": len(payload), "connections": 2,
                "etag": '"multi-v1"', "lastModified": "",
            })
            self.server.requests.clear()
            ok = vsp._http_stream_multi(self.url, dest, 77777)
            self.assertTrue(ok)
            with open(dest, "rb") as f:
                self.assertEqual(f.read(), payload)
            self.assertFalse(os.path.exists(dest + ".part0"))
            self.assertFalse(os.path.exists(dest + ".part1"))
            self.assertFalse(os.path.exists(vsp._multi_meta_path(dest)))
            range_reqs = [h for _, h in self.server.requests
                          if h.get("Range", "").startswith("bytes=1234-")]
            self.assertTrue(range_reqs)
            self.assertEqual(range_reqs[0].get("If-Range"), '"multi-v1"')
            # 全新下载（无历史分段）也能完成并清理临时文件
            dest2 = os.path.join(self.base, "multi2.bin")
            self.assertTrue(vsp._http_stream_multi(self.url, dest2, 77778))
            with open(dest2, "rb") as f:
                self.assertEqual(f.read(), payload)
            self.assertFalse(os.path.exists(vsp._multi_meta_path(dest2)))
        finally:
            vsp._MULTI_MIN_BYTES = old_min

    def test_failure_classification_and_merge_validation(self):
        cases = {
            "磁盘空间不足：x": "space",
            "已取消": "cancelled",
            "HTTP Error 403: Forbidden": "auth",
            "timed out": "timeout",
            "Connection reset by peer": "network",
            "源站限制下载：连续 3 个分片失败": "rate_limit",
            "合并后文件校验未通过": "validation",
            "解析失败：无数据": "parse",
        }
        for text, kind in cases.items():
            self.assertEqual(vsp._classify_download_failure(Exception(text))["kind"],
                             kind, text)
        path = os.path.join(self.base, "merged.mp4")
        with open(path, "wb") as f:
            f.write(b"x" * 4096)
        with mock.patch.object(vsp, "_media_duration_seconds", return_value=100.0):
            res = vsp._validate_merged_output(path, 100, merged=True)
            self.assertEqual(res["status"], "ok")
            res = vsp._validate_merged_output(path, 500, merged=True)
            self.assertEqual(res["status"], "suspect")
            self.assertIn("时长异常", res["note"])
        with mock.patch.object(vsp, "_media_duration_seconds", return_value=0.0):
            res = vsp._validate_merged_output(path, 100, merged=True)
            self.assertEqual(res["status"], "suspect")
        small = os.path.join(self.base, "small.mp4")
        with open(small, "wb") as f:
            f.write(b"x" * 16)
        with mock.patch.object(vsp, "_media_duration_seconds", return_value=3.0):
            self.assertEqual(
                vsp._validate_merged_output(small, 0, merged=True)["status"],
                "suspect")

    def test_retry_waiting_immediate_and_accept_validation(self):
        calls = []

        def fake_start(tid, url, format_id, title, needs_merge, token):
            calls.append((tid, url, format_id, title, needs_merge))

        with mock.patch.object(vsp, "_start_worker", fake_start):
            saved = dict(vsp.tasks)
            with vsp.task_lock:
                vsp.tasks.clear()
                vsp.tasks[901] = {
                    "taskId": "901", "title": "等待重试", "status": "running",
                    "url": "https://example.com/a.mp4", "formatId": "best",
                    "retryWaiting": True, "nextRetryAt": 9999999999999,
                    "retryCount": 1, "retryMax": 2,
                }
                vsp.tasks[902] = {
                    "taskId": "902", "title": "失败", "status": "error",
                    "url": "https://example.com/b.mp4", "formatId": "best",
                    "error": "timed out", "failureKind": "timeout",
                    "failureTitle": "网络连接超时", "failureAction": "检查网络",
                    "retryCount": 1, "retryMax": 2,
                }
                vsp.tasks[903] = {
                    "taskId": "903", "title": "取消", "status": "error",
                    "url": "https://example.com/c.mp4", "formatId": "best",
                    "error": "已取消",
                }
                vsp.tasks[904] = {
                    "taskId": "904", "title": "校验失败", "status": "error",
                    "url": "https://example.com/d.mp4", "formatId": "best",
                    "error": "合并后文件校验未通过", "validationStatus": "suspect",
                    "validationNote": "合并后文件校验未通过",
                }
            try:
                vsp.retry_task(901)
                self.assertIn(901, [c[0] for c in calls])
                with vsp.task_lock:
                    self.assertFalse(vsp.tasks[901]["retryWaiting"])
                    self.assertEqual(vsp.tasks[901]["status"], "running")
                    self.assertEqual(vsp.tasks[901]["retryCount"], 0)
                vsp.accept_task_validation(904)
                with vsp.task_lock:
                    self.assertEqual(vsp.tasks[904]["status"], "done")
                    self.assertEqual(vsp.tasks[904]["validationStatus"], "accepted")
                    self.assertIn("人工确认", vsp.tasks[904]["validationNote"])
                out = json.loads(vsp.retry_failed_tasks())
                self.assertEqual(out["retried"], 1)  # 仅 902，不含已确认 904 / 已取消 903
                self.assertIn(902, [c[0] for c in calls])
                self.assertNotIn(903, [c[0] for c in calls])
            finally:
                with vsp.task_lock:
                    vsp.tasks.clear()
                    vsp.tasks.update(saved)

    def test_validate_merge_option_saved_in_queue_settings(self):
        base = tempfile.mkdtemp(prefix="vsp_qopt_")
        old_state = vsp._state_dir
        vsp.set_state_dir(base)
        try:
            out = json.loads(vsp.set_queue_settings(json.dumps({"validateMerge": True})))
            self.assertTrue(out["validateMerge"])
            self.assertTrue(json.loads(vsp.get_queue_settings())["validateMerge"])
            out2 = json.loads(vsp.set_queue_settings(json.dumps({"validateMerge": False})))
            self.assertFalse(out2["validateMerge"])
            self.assertTrue(out2["concurrency"] >= 1)
        finally:
            vsp.set_state_dir(old_state or "")
            shutil.rmtree(base, ignore_errors=True)


class QueueEnhancementTests(unittest.TestCase):
    def setUp(self):
        self.base = tempfile.mkdtemp(prefix="vsp_queue_")
        self.state_dir = os.path.join(self.base, "state")
        self.download_dir = os.path.join(self.base, "download")
        os.makedirs(self.state_dir)
        os.makedirs(self.download_dir)
        self.saved_state = vsp._state_dir
        self.saved_private = vsp._private_dir
        self.saved_tasks = dict(vsp.tasks)
        self.saved_task_counter = list(vsp.task_counter)
        self.saved_flags = {
            "cancel": dict(vsp.cancel_flags),
            "pause": dict(vsp.pause_flags),
            "conds": dict(vsp.pause_conds),
            "abort": dict(vsp.abort_flags),
            "activity": dict(vsp.last_activity),
            "ydl": dict(vsp.ydl_instances),
        }
        self.saved_queue = (
            dict(vsp._queue_settings),
            vsp._queue_settings_dir[0],
            vsp._DOWNLOAD_CONCURRENCY,
            list(vsp._speed_limit_kbps),
            vsp._queue_seq[0],
            dict(vsp._queue_active),
            dict(vsp._queue_waiting),
        )
        with vsp.task_lock:
            vsp.tasks.clear()
        vsp.cancel_flags.clear()
        vsp.pause_flags.clear()
        vsp.pause_conds.clear()
        vsp.abort_flags.clear()
        vsp.last_activity.clear()
        vsp.ydl_instances.clear()
        with vsp._queue_cond:
            vsp._queue_active.clear()
            vsp._queue_waiting.clear()
            vsp._queue_seq[0] = 0
        vsp.set_state_dir(self.state_dir)
        vsp.set_private_dir(self.download_dir)
        vsp.set_queue_settings(json.dumps({
            "concurrency": 2, "speedLimitKbps": 0,
            "autoResume": True, "networkRetry": True,
        }))

    def tearDown(self):
        with vsp._queue_cond:
            for lease in list(vsp._queue_active):
                vsp._queue_active[lease] = vsp._queue_active.get(lease)
            lock_tasks = dict(vsp.tasks)
            for tid in lock_tasks:
                vsp.cancel_flags[tid] = True
            vsp._queue_waiting.clear()
            vsp._queue_cond.notify_all()
        vsp.set_state_dir(self.saved_state or "")
        vsp.set_private_dir(self.saved_private or "")
        with vsp.task_lock:
            vsp.tasks.clear()
            vsp.tasks.update(self.saved_tasks)
            vsp.task_counter[:] = self.saved_task_counter
        vsp.cancel_flags.clear()
        vsp.cancel_flags.update(self.saved_flags["cancel"])
        vsp.pause_flags.clear()
        vsp.pause_flags.update(self.saved_flags["pause"])
        vsp.pause_conds.clear()
        vsp.pause_conds.update(self.saved_flags["conds"])
        vsp.abort_flags.clear()
        vsp.abort_flags.update(self.saved_flags["abort"])
        vsp.last_activity.clear()
        vsp.last_activity.update(self.saved_flags["activity"])
        vsp.ydl_instances.clear()
        vsp.ydl_instances.update(self.saved_flags["ydl"])
        (settings, settings_dir, concurrency, speed, seq,
         active, waiting) = self.saved_queue
        with vsp._queue_cond:
            vsp._queue_active.clear()
            vsp._queue_active.update(active)
            vsp._queue_waiting.clear()
            vsp._queue_waiting.update(waiting)
            vsp._queue_seq[0] = seq
        vsp._queue_settings.clear()
        vsp._queue_settings.update(settings)
        vsp._queue_settings_dir[0] = settings_dir
        vsp._DOWNLOAD_CONCURRENCY = concurrency
        vsp._speed_limit_kbps[:] = speed
        shutil.rmtree(self.base, ignore_errors=True)

    def _wait_until(self, predicate, timeout=5.0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if predicate():
                return True
            time.sleep(0.02)
        return predicate()

    def _queue_snapshot(self):
        with vsp._queue_cond:
            return set(vsp._queue_active.values()), len(vsp._queue_waiting)

    def test_queue_settings_persist_clamp_and_apply(self):
        out = json.loads(vsp.set_queue_settings(json.dumps({
            "concurrency": 99,
            "speedLimitKbps": -5,
            "autoResume": False,
            "networkRetry": False,
        })))
        self.assertEqual(out["concurrency"], vsp._QUEUE_CONCURRENCY_MAX)
        self.assertEqual(out["speedLimitKbps"], 0)
        self.assertFalse(out["autoResume"])
        self.assertFalse(out["networkRetry"])
        self.assertEqual(vsp._DOWNLOAD_CONCURRENCY, vsp._QUEUE_CONCURRENCY_MAX)
        self.assertEqual(vsp._speed_limit_kbps[0], 0)
        qpath = os.path.join(self.state_dir, "vsp_queue.json")
        self.assertTrue(os.path.isfile(qpath))
        with open(qpath, "r", encoding="utf-8") as f:
            saved = json.load(f)
        self.assertEqual(saved["concurrency"], vsp._QUEUE_CONCURRENCY_MAX)
        self.assertFalse(saved["autoResume"])

        # 部分更新沿用已保存的其它字段；限速同步到 yt-dlp 选项
        out2 = json.loads(vsp.set_queue_settings(json.dumps({
            "concurrency": 3, "speedLimitKbps": 512,
        })))
        self.assertEqual(out2["concurrency"], 3)
        self.assertEqual(out2["speedLimitKbps"], 512)
        self.assertFalse(out2["autoResume"])
        self.assertFalse(out2["networkRetry"])
        self.assertEqual(vsp._ydl_opts("https://example.com/v")["ratelimit"], 512 * 1024)

        out3 = json.loads(vsp.set_queue_settings(json.dumps({"autoResume": True})))
        self.assertEqual(out3["concurrency"], 3)
        self.assertEqual(out3["speedLimitKbps"], 512)
        self.assertTrue(out3["autoResume"])
        self.assertFalse(out3["networkRetry"])

        out4 = json.loads(vsp.set_queue_settings(json.dumps({
            "concurrency": 0,
            "speedLimitKbps": vsp._QUEUE_SPEED_LIMIT_MAX_KBPS + 999,
        })))
        self.assertEqual(out4["concurrency"], vsp._QUEUE_CONCURRENCY_MIN)
        self.assertEqual(out4["speedLimitKbps"], vsp._QUEUE_SPEED_LIMIT_MAX_KBPS)

        # 损坏配置文件回退默认值
        with open(qpath, "w", encoding="utf-8") as f:
            f.write("{not-json")
        vsp._sync_queue_settings(True)
        loaded = json.loads(vsp.get_queue_settings())
        self.assertEqual(loaded["concurrency"], 2)
        self.assertEqual(loaded["speedLimitKbps"], 0)
        self.assertTrue(loaded["autoResume"])
        self.assertTrue(loaded["networkRetry"])

    def test_priority_scheduler_and_dynamic_concurrency(self):
        vsp.set_queue_settings(json.dumps({"concurrency": 1}))
        for tid, priority in ((11, -1), (12, 0), (13, 0), (14, 1)):
            vsp.tasks[tid] = {
                "taskId": str(tid), "title": "T%d" % tid,
                "status": "running", "priority": priority,
                "url": "https://example.com/%d" % tid, "formatId": "best",
            }
        occupant = object()
        leases = {11: object(), 12: object(), 13: object(), 14: object()}
        with vsp._queue_cond:
            vsp._queue_active[occupant] = 999
        acquired = {}
        threads = []
        for tid, lease in ((11, leases[11]), (12, leases[12]),
                           (13, leases[13]), (14, leases[14])):
            def run(t=tid, l=lease):
                acquired[t] = vsp._take_download_slot(t, l)
            th = threading.Thread(target=run, daemon=True)
            th.start()
            threads.append(th)
            self.assertTrue(self._wait_until(
                lambda l=lease: (lambda: self._wait_contains(l))()), 5.0)

        # 空位只有一个：高优先级先拿，其它继续等
        vsp._release_download_slot(occupant)
        self.assertTrue(self._wait_until(
            lambda: self._queue_snapshot()[0] == {14}, 5.0))
        self.assertTrue(acquired.get(14))

        # 提高并发后立即唤醒下一个等待者（普通优先级中先入队的 12）
        vsp.set_queue_settings(json.dumps({"concurrency": 2}))
        self.assertTrue(self._wait_until(
            lambda: self._queue_snapshot()[0] == {14, 12}, 5.0))
        self.assertTrue(acquired.get(12))

        # 释放高优先级 -> 下一个普通优先级 13 先于低优先级 11
        vsp._release_download_slot(leases[14])
        self.assertTrue(self._wait_until(
            lambda: 13 in self._queue_snapshot()[0], 5.0))
        self.assertTrue(acquired.get(13))
        # 释放普通任务 12 -> 低优先级 11 才能拿到空位
        vsp._release_download_slot(leases[12])
        self.assertTrue(self._wait_until(
            lambda: 11 in self._queue_snapshot()[0], 5.0))
        self.assertTrue(acquired.get(11))
        for lease in leases.values():
            vsp._release_download_slot(lease)
        for th in threads:
            th.join(timeout=3.0)
            self.assertFalse(th.is_alive())
        self.assertEqual(acquired, {11: True, 12: True, 13: True, 14: True})
        self.assertTrue(vsp._queue_waiting == {})

    def _wait_contains(self, lease):
        with vsp._queue_cond:
            return lease in vsp._queue_waiting

    def test_set_task_priority_clamps_and_exposes_snapshot(self):
        vsp.tasks[31] = {
            "taskId": "31", "title": "优先级", "status": "running",
            "url": "https://example.com/p", "formatId": "best",
            "priority": 0,
        }
        self.assertEqual(vsp.set_task_priority(31, 9), "ok")
        self.assertEqual(vsp.tasks[31]["priority"], 1)
        rows = json.loads(vsp.get_tasks())
        self.assertEqual(next(r for r in rows if r["taskId"] == "31")["priority"], 1)
        vsp.set_task_priority(31, -8)
        self.assertEqual(vsp.tasks[31]["priority"], -1)
        vsp.set_task_priority(31, "bad")
        self.assertEqual(vsp.tasks[31]["priority"], 0)
        # 不存在的任务安全返回
        self.assertEqual(vsp.set_task_priority(99999, 1), "ok")

    def test_restore_legacy_tasks_and_startup_resume(self):
        rows = [
            {
                "taskId": "1", "title": "旧下载", "status": "running",
                "source": "demo", "url": "https://example.com/movie.mp4",
                "formatId": "best",
            },
            {
                "taskId": "2", "title": "直播", "status": "paused",
                "source": "record", "url": "https://example.com/live.m3u8",
                "formatId": "", "recordSeconds": 42,
            },
            {
                "taskId": "3", "title": "完成", "status": "done",
                "source": "demo", "url": "https://example.com/done.mp4",
                "formatId": "best", "filename": "done.mp4",
            },
        ]
        with open(os.path.join(self.state_dir, "vsp_tasks.json"), "w",
                  encoding="utf-8") as f:
            json.dump(rows, f, ensure_ascii=False)
        self.assertEqual(vsp.restore_tasks(), "3")
        with vsp.task_lock:
            t1 = dict(vsp.tasks[1])
            t2 = dict(vsp.tasks[2])
            t3 = dict(vsp.tasks[3])
        self.assertEqual(t1["status"], "error")
        self.assertEqual(t1["error"], "应用已退出，下载未完成，请重试")
        self.assertEqual(t1["priority"], 0)
        self.assertEqual(t1["recordSeconds"], 0)
        self.assertEqual(t1["outputFiles"], [])
        self.assertEqual(t1["chapters"], [])
        self.assertIsNone(t1["startSec"])
        self.assertEqual(t2["status"], "error")
        self.assertEqual(t2["error"], "应用已退出，录制已中断")
        self.assertEqual(t2["recordSeconds"], 42)
        self.assertEqual(t3["status"], "done")

        retried = []
        recorded = []

        def fake_retry(tid):
            retried.append(tid)
            with vsp.task_lock:
                t = vsp.tasks.get(tid)
                if t is not None:
                    t.update(status="running", error="")
            return "ok"

        def fake_record(tid, url, format_id, title, seconds, worker_token):
            recorded.append((tid, url, format_id, title, seconds))

        with mock.patch.object(vsp, "retry_task", fake_retry), \
                mock.patch.object(vsp, "_record_worker", fake_record):
            # 关闭自动恢复时不启动任何任务，保留可手动重试的失败态
            vsp.set_queue_settings(json.dumps({"autoResume": False}))
            off = json.loads(vsp.resume_interrupted_tasks())
            self.assertEqual(off["resumed"], 0)
            self.assertEqual(retried, [])
            self.assertEqual(recorded, [])
            self.assertEqual(vsp.tasks[1]["status"], "error")

            vsp.set_queue_settings(json.dumps({"autoResume": True}))
            on = json.loads(vsp.resume_interrupted_tasks())
            self.assertEqual(on["resumed"], 2)
            self.assertEqual(retried, [1])
            self.assertTrue(self._wait_until(lambda: len(recorded) == 1, 3.0))
            self.assertEqual(recorded[0], (
                2, "https://example.com/live.m3u8", "", "直播", 42))
            self.assertEqual(vsp.tasks[1]["status"], "running")
            self.assertEqual(vsp.tasks[2]["status"], "running")

            # force=True 无视开关（先模拟再次中断）
            vsp.set_queue_settings(json.dumps({"autoResume": False}))
            with vsp.task_lock:
                vsp.tasks[1].update(status="error",
                                    error="应用已退出，下载未完成，请重试")
                vsp.tasks[2].update(status="error",
                                    error="应用已退出，录制已中断")
            forced = json.loads(vsp.resume_interrupted_tasks(True))
            self.assertEqual(forced["resumed"], 2)
            self.assertEqual(retried, [1, 1])
            self.assertTrue(self._wait_until(lambda: len(recorded) == 2, 3.0))

    def test_network_retry_respects_setting_classifier_and_cap(self):
        self.assertTrue(vsp._is_network_recoverable_error("网络长时间无响应，请重试"))
        self.assertFalse(vsp._is_transient_download_error(
            Exception("网络长时间无响应，请重试")))
        self.assertTrue(vsp._is_network_recoverable_error("Connection reset by peer"))
        self.assertFalse(vsp._is_network_recoverable_error("磁盘空间不足：x"))
        self.assertFalse(vsp._is_network_recoverable_error("已取消"))
        self.assertFalse(vsp._is_network_recoverable_error("应用已退出，下载未完成，请重试"))

        samples = {
            41: ("demo", "网络长时间无响应，请重试"),
            42: ("demo", "Connection reset by peer"),
            43: ("demo", "磁盘空间不足：x"),
            44: ("demo", "已取消"),
            45: ("record", "网络长时间无响应，请重试"),
            46: ("demo", "应用已退出，下载未完成，请重试"),
        }
        for tid, (source, error) in samples.items():
            vsp.tasks[tid] = {
                "taskId": str(tid), "title": "T%d" % tid, "status": "error",
                "source": source, "error": error, "url": "https://example.com/%d" % tid,
                "formatId": "best", "priority": 0,
            }
        retried = []

        def fake_retry(tid):
            retried.append(tid)
            with vsp.task_lock:
                t = vsp.tasks.get(tid)
                if t is not None:
                    t.update(status="running", error="")
            return "ok"

        with mock.patch.object(vsp, "retry_task", fake_retry):
            vsp.set_queue_settings(json.dumps({"networkRetry": False}))
            off = json.loads(vsp.retry_network_failed_tasks())
            self.assertEqual(off["retried"], 0)
            self.assertEqual(retried, [])

            vsp.set_queue_settings(json.dumps({"networkRetry": True}))
            first = json.loads(vsp.retry_network_failed_tasks())
            self.assertEqual(first["retried"], 2)
            self.assertEqual(retried, [41, 42])
            self.assertEqual(vsp.tasks[41]["_networkRetries"], 1)
            self.assertEqual(vsp.tasks[42]["_networkRetries"], 1)
            self.assertEqual(vsp.tasks[43]["status"], "error")

            # 再次失败后第二次网络恢复仍可重试，第三次达到上限不再重试
            for tid in (41, 42):
                vsp.tasks[tid].update(status="error",
                                      error="网络长时间无响应，请重试")
            second = json.loads(vsp.retry_network_failed_tasks())
            self.assertEqual(second["retried"], 2)
            self.assertEqual(retried, [41, 42, 41, 42])
            for tid in (41, 42):
                vsp.tasks[tid].update(status="error",
                                      error="网络长时间无响应，请重试")
                self.assertEqual(vsp.tasks[tid]["_networkRetries"],
                                 vsp._NETWORK_RETRY_MAX)
            third = json.loads(vsp.retry_network_failed_tasks())
            self.assertEqual(third["retried"], 0)
            self.assertEqual(retried, [41, 42, 41, 42])
            for tid in (43, 44, 45, 46):
                self.assertEqual(vsp.tasks[tid]["status"], "error")


if __name__ == "__main__":
    unittest.main()
