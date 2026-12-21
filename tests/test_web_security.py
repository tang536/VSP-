import hashlib
import http.client
import http.server
import json
import os
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.parse
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TOKEN = "web-test-token-42"
TOKEN_HASH = hashlib.sha256(TOKEN.encode("utf-8")).hexdigest()


def _find_backend_dll() -> Path | None:
    override = os.environ.get("VSP_WEB_DLL", "").strip()
    if override and Path(override).is_file():
        return Path(override)
    for config in ("Release", "Debug"):
        candidate = ROOT / "web" / "back" / "bin" / config / "net10.0" / "back.dll"
        if candidate.is_file():
            return candidate
    return None


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


class WebSecurityTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        dll = _find_backend_dll()
        if dll is None:
            raise unittest.SkipTest("web/back not built; run dotnet build web/back/back.csproj first")
        cls.tmp = Path(tempfile.mkdtemp(prefix="vsp_web_sec_"))
        cls.port = _free_port()
        env = dict(os.environ)
        for key in ("ASPNETCORE_URLS", "VSP_WEB_PASSWORD", "VSP_WEB_DLL", "DOTNET_LAUNCH_PROFILE"):
            env.pop(key, None)
        env["VSP_PORT"] = str(cls.port)
        env["VSP_WEB_HOST"] = "127.0.0.1"
        env["VSP_WEB_TOKEN"] = TOKEN
        env["VSP_DATA_DIR"] = str(cls.tmp / "data")
        env["VSP_PYTHON"] = os.environ.get("VSP_PYTHON") or sys.executable
        env["DOTNET_NOLOGO"] = "1"
        log_path = cls.tmp / "server.log"
        cls.log = open(log_path, "w", encoding="utf-8")
        cls.proc = subprocess.Popen(
            ["dotnet", str(dll), "--port", str(cls.port)],
            cwd=str(ROOT / "web" / "back"),
            env=env,
            stdout=cls.log,
            stderr=subprocess.STDOUT,
        )
        deadline = time.time() + 40
        ready = False
        while time.time() < deadline:
            if cls.proc.poll() is not None:
                break
            try:
                with socket.create_connection(("127.0.0.1", cls.port), timeout=0.5):
                    ready = True
                    break
            except OSError:
                time.sleep(0.15)
        if not ready:
            cls.log.flush()
            tail = log_path.read_text(encoding="utf-8", errors="replace")[-2000:]
            cls._stop()
            raise RuntimeError(f"web backend failed to start:\n{tail}")

    @classmethod
    def _stop(cls):
        proc = getattr(cls, "proc", None)
        if proc is not None and proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=10)
        if getattr(cls, "log", None) is not None:
            cls.log.close()
            cls.log = None

    @classmethod
    def tearDownClass(cls):
        cls._stop()
        shutil.rmtree(getattr(cls, "tmp", ""), ignore_errors=True)

    def request(self, method, path, *, headers=None, body=None, token=None, cookie=None):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=15)
        try:
            req_headers = dict(headers or {})
            if token:
                req_headers["Authorization"] = "Bearer " + token
            if cookie:
                req_headers["Cookie"] = "vsp_token=" + cookie
            data = None
            if body is not None:
                data = json.dumps(body).encode("utf-8")
                req_headers.setdefault("Content-Type", "application/json")
            conn.request(method, path, body=data, headers=req_headers)
            res = conn.getresponse()
            raw = res.read()
            res_headers = {}
            for key, value in res.getheaders():
                res_headers.setdefault(key.lower(), []).append(value)
            return res.status, res_headers, raw
        finally:
            conn.close()

    def json_body(self, raw: bytes):
        return json.loads(raw.decode("utf-8"))

    def test_01_security_headers_and_no_cors(self):
        status, headers, raw = self.request("GET", "/")
        self.assertEqual(status, 200, raw[:200])
        self.assertEqual(headers.get("x-content-type-options"), ["nosniff"])
        self.assertEqual(headers.get("x-frame-options"), ["DENY"])
        self.assertEqual(headers.get("referrer-policy"), ["no-referrer"])
        self.assertIn("default-src 'self'", headers.get("content-security-policy", [""])[0])
        self.assertIn("frame-ancestors 'none'", headers.get("content-security-policy", [""])[0])
        self.assertNotIn("access-control-allow-origin", headers)

        status, headers, _ = self.request("OPTIONS", "/api/config", headers={"Origin": "https://evil.example"})
        self.assertNotIn("access-control-allow-origin", headers)
        self.assertNotEqual(status, 200)

    def test_02_token_required_and_query_token_ignored(self):
        status, headers, raw = self.request("GET", "/api/config")
        self.assertEqual(status, 401)
        self.assertEqual(self.json_body(raw).get("authRequired"), True)
        self.assertNotIn("access-control-allow-origin", headers)

        status, _, _ = self.request("GET", f"/api/config?token={TOKEN}")
        self.assertEqual(status, 401)
        status, _, _ = self.request("GET", f"/api/config?access_token={TOKEN}")
        self.assertEqual(status, 401)

    def test_03_bearer_header_sets_httponly_strict_cookie(self):
        status, headers, raw = self.request("GET", "/api/config", token=TOKEN)
        self.assertEqual(status, 200, raw[:400])
        config = self.json_body(raw)
        self.assertIn("saveDir", config)
        cookies = headers.get("set-cookie", [])
        self.assertTrue(cookies, headers)
        cookie = cookies[0].lower()
        self.assertIn(f"vsp_token={TOKEN_HASH}", cookie)
        self.assertIn("httponly", cookie)
        self.assertIn("samesite=strict", cookie)
        self.assertNotIn(TOKEN.lower(), cookie.replace(TOKEN_HASH, ""))

    def test_04_cookie_and_header_variants(self):
        status, _, _ = self.request("GET", "/api/config", cookie=TOKEN_HASH)
        self.assertEqual(status, 200)
        status, _, _ = self.request("GET", "/api/config", headers={"X-VSP-Token": TOKEN})
        self.assertEqual(status, 200)
        status, _, _ = self.request("GET", "/api/config", cookie="0" * 64)
        self.assertEqual(status, 401)
        status, _, _ = self.request("GET", "/api/config", token="wrong-token")
        self.assertEqual(status, 401)

    def test_05_csrf_blocks_cross_site_and_allows_same_origin(self):
        status, _, raw = self.request(
            "POST", "/api/config",
            headers={"Origin": "https://evil.example"},
            body={"maxConcurrentDownloads": 2},
            token=TOKEN,
        )
        self.assertEqual(status, 403)
        self.assertIn("跨站", self.json_body(raw).get("error", ""))

        status, _, _ = self.request(
            "POST", "/api/config",
            headers={"Sec-Fetch-Site": "cross-site"},
            body={"maxConcurrentDownloads": 2},
            token=TOKEN,
        )
        self.assertEqual(status, 403)

        status, _, _ = self.request(
            "POST", "/api/config",
            headers={"Origin": "null"},
            body={"maxConcurrentDownloads": 2},
            token=TOKEN,
        )
        self.assertEqual(status, 403)

        status, _, raw = self.request(
            "POST", "/api/config",
            headers={"Origin": f"http://127.0.0.1:{self.port}", "Sec-Fetch-Site": "same-origin"},
            body={"maxConcurrentDownloads": 2, "theme": "dark"},
            token=TOKEN,
        )
        self.assertEqual(status, 200, raw[:300])
        self.assertEqual(self.json_body(raw).get("ok"), True)

        # 非浏览器客户端不带 Origin / Sec-Fetch-Site，仍可访问（继续受令牌保护）。
        status, _, _ = self.request("POST", "/api/config", body={"maxConcurrentDownloads": 3}, token=TOKEN)
        self.assertEqual(status, 200)

    def test_06_open_folder_rejects_cross_site(self):
        status, _, _ = self.request(
            "GET", "/api/open-folder",
            headers={"Origin": "https://evil.example"},
            token=TOKEN,
        )
        self.assertEqual(status, 403)
        status, _, _ = self.request(
            "GET", "/api/open-folder",
            headers={"Sec-Fetch-Site": "cross-site"},
            token=TOKEN,
        )
        self.assertEqual(status, 403)

    def test_07_cookie_import_stats_clear_and_no_value_leak(self):
        status, _, raw = self.request("GET", "/api/cookies", token=TOKEN)
        self.assertEqual(status, 200, raw[:200])
        stats = self.json_body(raw)
        self.assertEqual(stats.get("count"), 0)
        self.assertEqual(stats.get("domains"), [])

        secret = "cookie-secret-value-7391"
        netscape = (
            "# Netscape HTTP Cookie File\n"
            f"#HttpOnly_.example.com\tTRUE\t/\tTRUE\t0\tsid\t{secret}\n"
            "example.org\tFALSE\t/\tFALSE\t1\told\tother\n"
            "bad-domain\tFALSE\t/\tFALSE\t0\tbroken\n"
        )
        status, _, raw = self.request("POST", "/api/cookies", body={"content": netscape}, token=TOKEN)
        self.assertEqual(status, 200, raw[:300])
        imported = self.json_body(raw)
        self.assertEqual(imported.get("saved"), 2)
        self.assertEqual(imported.get("count"), 2)
        self.assertEqual(imported.get("skipped"), 1)
        self.assertGreaterEqual(imported.get("expired", 0), 1)
        self.assertNotIn(secret, raw.decode("utf-8"))
        domains = {d["domain"]: d["count"] for d in imported.get("domains", [])}
        self.assertEqual(domains.get("example.com"), 1)

        cookie_path = self.tmp / "data" / "cookies.txt"
        self.assertTrue(cookie_path.is_file())
        self.assertIn(secret, cookie_path.read_text(encoding="utf-8"))

        status, _, raw = self.request("GET", "/api/config", token=TOKEN)
        self.assertEqual(status, 200)
        self.assertEqual(self.json_body(raw).get("cookieCount"), 2)

        json_secret = "json-cookie-secret-4422"
        browser_json = {
            "cookies": [
                {
                    "domain": ".bilibili.com",
                    "hostOnly": False,
                    "path": "/",
                    "secure": True,
                    "httpOnly": True,
                    "expirationDate": 4102444800,
                    "name": "SESSDATA",
                    "value": json_secret,
                },
                {"domain": "../escape", "name": "x", "value": "y"},
            ]
        }
        status, _, raw = self.request("POST", "/api/cookies", body={"content": json.dumps(browser_json)}, token=TOKEN)
        self.assertEqual(status, 200, raw[:300])
        imported2 = self.json_body(raw)
        self.assertEqual(imported2.get("saved"), 1)
        self.assertNotIn(json_secret, raw.decode("utf-8"))
        self.assertEqual(imported2.get("domains", [{}])[0].get("domain"), "bilibili.com")

        for bad in ("", "not a cookie file"):
            status, _, _ = self.request("POST", "/api/cookies", body={"content": bad}, token=TOKEN)
            self.assertEqual(status, 400)

        status, _, raw = self.request("DELETE", "/api/cookies", token=TOKEN)
        self.assertEqual(status, 200)
        self.assertEqual(self.json_body(raw).get("count"), 0)
        self.assertFalse(cookie_path.exists())
        self.assertNotIn(json_secret, raw.decode("utf-8"))

    def test_08_subscription_schedule_and_network_config(self):
        status, _, raw = self.request("GET", "/api/subscriptions", token=TOKEN)
        self.assertEqual(status, 200)
        self.assertEqual(self.json_body(raw), [])

        status, _, _ = self.request("POST", "/api/subscriptions", body={"url": "ftp://bad"}, token=TOKEN)
        self.assertEqual(status, 400)

        sub_url = "https://www.youtube.com/@vsp-demo"
        status, _, raw = self.request(
            "POST", "/api/subscriptions",
            body={"url": sub_url, "title": "演示频道", "kind": "audio", "intervalMinutes": 5},
            token=TOKEN,
        )
        self.assertEqual(status, 200, raw[:300])
        sub = self.json_body(raw)
        sub_id = sub.get("id", "")
        self.assertRegex(sub_id, r"^[0-9a-f]{12}$")
        self.assertEqual(sub.get("kind"), "audio")
        self.assertEqual(sub.get("intervalMinutes"), 15)
        self.assertEqual(sub.get("enabled"), True)
        self.assertEqual(sub.get("seenUrls"), [])

        status, _, raw = self.request(
            "POST", "/api/subscriptions",
            body={"url": sub_url, "title": "改名", "kind": "video", "intervalMinutes": 60, "enabled": False},
            token=TOKEN,
        )
        self.assertEqual(status, 200)
        updated = self.json_body(raw)
        self.assertEqual(updated.get("id"), sub_id)
        self.assertEqual(updated.get("title"), "改名")
        self.assertEqual(updated.get("kind"), "video")
        self.assertEqual(updated.get("intervalMinutes"), 60)
        self.assertEqual(updated.get("enabled"), False)

        status, _, raw = self.request("GET", "/api/subscriptions", token=TOKEN)
        self.assertEqual(status, 200)
        self.assertEqual(len(self.json_body(raw)), 1)
        settings_file = self.tmp / "data" / "web-settings.json"
        self.assertTrue(settings_file.is_file())
        self.assertIn(sub_url, settings_file.read_text(encoding="utf-8"))

        status, _, raw = self.request("POST", "/api/subscriptions/run", body={}, token=TOKEN)
        self.assertEqual(status, 200, raw[:200])
        self.assertEqual(self.json_body(raw), [])
        status, _, raw = self.request("POST", "/api/subscriptions/run", body={"id": "000000000000"}, token=TOKEN)
        self.assertEqual(status, 200)
        self.assertEqual(self.json_body(raw), [])

        now_ms = int(time.time() * 1000)
        status, _, _ = self.request("POST", "/api/schedules", body={"url": sub_url, "runAt": 0}, token=TOKEN)
        self.assertEqual(status, 400)
        status, _, raw = self.request(
            "POST", "/api/schedules",
            body={"url": sub_url, "title": "定时", "kind": "audio", "runAt": now_ms + 3600_000},
            token=TOKEN,
        )
        self.assertEqual(status, 200, raw[:300])
        sched = self.json_body(raw)
        sched_id = sched.get("id", "")
        self.assertRegex(sched_id, r"^[0-9a-f]{12}$")
        self.assertEqual(sched.get("status"), "pending")
        status, _, raw = self.request("GET", "/api/schedules", token=TOKEN)
        self.assertEqual(status, 200)
        self.assertEqual(len(self.json_body(raw)), 1)

        status, _, _ = self.request("DELETE", f"/api/schedules/{sched_id}", token=TOKEN)
        self.assertEqual(status, 200)
        status, _, _ = self.request("DELETE", f"/api/schedules/{sched_id}", token=TOKEN)
        self.assertEqual(status, 404)
        status, _, raw = self.request("POST", "/api/schedules/run", token=TOKEN)
        self.assertEqual(status, 200)
        self.assertEqual(self.json_body(raw).get("ran"), 0)

        status, _, raw = self.request(
            "POST", "/api/config", body={"proxyUrl": "socks5://127.0.0.1:1080/"}, token=TOKEN
        )
        self.assertEqual(status, 200, raw[:200])
        self.assertEqual(self.json_body(raw).get("proxyUrl"), "socks5://127.0.0.1:1080")
        status, _, raw = self.request("POST", "/api/config", body={"proxyUrl": "ftp://127.0.0.1"}, token=TOKEN)
        self.assertEqual(status, 400)
        status, _, raw = self.request("POST", "/api/config", body={"proxyUrl": ""}, token=TOKEN)
        self.assertEqual(status, 200)
        self.assertEqual(self.json_body(raw).get("proxyUrl"), "")

        status, _, _ = self.request("DELETE", f"/api/subscriptions/{sub_id}", token=TOKEN)
        self.assertEqual(status, 200)
        status, _, _ = self.request("DELETE", f"/api/subscriptions/{sub_id}", token=TOKEN)
        self.assertEqual(status, 404)
        status, _, raw = self.request("GET", "/api/subscriptions", token=TOKEN)
        self.assertEqual(self.json_body(raw), [])

    def test_09_automation_cron_feed_tokens_openapi(self):
        status, _, raw = self.request("GET", "/api/notifications", token=TOKEN)
        self.assertEqual(status, 200, raw[:200])
        notify = self.json_body(raw)
        self.assertEqual(notify.get("kind"), "off")
        self.assertEqual(notify.get("feedEnabled"), False)
        self.assertEqual(notify.get("feedPath"), "")

        status, _, _ = self.request(
            "POST", "/api/notifications",
            body={"kind": "webhook", "url": "ftp://bad.example/hook"}, token=TOKEN,
        )
        self.assertEqual(status, 400)
        status, _, raw = self.request(
            "POST", "/api/notifications",
            body={"kind": "wecom", "url": "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=demo", "feedEnabled": True},
            token=TOKEN,
        )
        self.assertEqual(status, 200, raw[:300])
        notify = self.json_body(raw)
        self.assertEqual(notify.get("kind"), "wecom")
        self.assertEqual(notify.get("feedEnabled"), True)
        feed_path = notify.get("feedPath", "")
        self.assertRegex(feed_path, r"^/feed/[0-9a-f]{48}\.xml$")

        status, headers, raw = self.request("GET", feed_path)
        self.assertEqual(status, 200, raw[:200])
        self.assertIn("application/rss+xml", headers.get("content-type", [""])[0])
        self.assertIn(b"<rss", raw)
        status, _, _ = self.request("GET", "/feed/" + "0" * 48 + ".xml")
        self.assertEqual(status, 404)

        # 分权限 API 令牌：只读不能写，write 可写；明文只在创建时返回一次。
        status, _, raw = self.request(
            "POST", "/api/api-tokens", body={"name": "reader", "scope": "read"}, token=TOKEN
        )
        self.assertEqual(status, 200, raw[:300])
        created_read = self.json_body(raw)
        read_token = created_read.get("token", "")
        self.assertTrue(read_token.startswith("vsp_"))
        self.assertEqual(created_read.get("entry", {}).get("scope"), "read")

        status, _, raw = self.request("GET", "/api/config", token=read_token)
        self.assertEqual(status, 200, raw[:200])
        status, _, raw = self.request(
            "POST", "/api/config", body={"maxConcurrentDownloads": 2}, token=read_token
        )
        self.assertEqual(status, 403, raw[:200])

        status, _, raw = self.request(
            "POST", "/api/api-tokens", body={"name": "writer", "scope": "write"}, token=TOKEN
        )
        self.assertEqual(status, 200, raw[:300])
        write_token = self.json_body(raw).get("token", "")
        status, _, raw = self.request(
            "POST", "/api/config", body={"maxConcurrentDownloads": 2}, token=write_token
        )
        self.assertEqual(status, 200, raw[:200])

        status, _, raw = self.request("GET", "/api/api-tokens", token=TOKEN)
        self.assertEqual(status, 200)
        tokens = self.json_body(raw)
        self.assertEqual(len(tokens), 2)
        dumped = json.dumps(tokens)
        self.assertNotIn(read_token, dumped)
        self.assertNotIn(write_token, dumped)
        self.assertNotIn("hash", dumped.lower())
        for entry in tokens:
            status, _, _ = self.request("DELETE", f"/api/api-tokens/{entry['id']}", token=TOKEN)
            self.assertEqual(status, 200)
        status, _, _ = self.request("GET", "/api/config", token=read_token)
        self.assertEqual(status, 401)

        # cron 定时任务：校验表达式与时区，计算下一次执行时间。
        now_ms = int(time.time() * 1000)
        status, _, raw = self.request(
            "POST", "/api/schedules",
            body={"url": "https://www.youtube.com/@vsp-demo", "title": "cron", "cron": "*/5 * * * *", "timezone": "Asia/Shanghai"},
            token=TOKEN,
        )
        self.assertEqual(status, 200, raw[:300])
        cron_entry = self.json_body(raw)
        self.assertEqual(cron_entry.get("cron"), "*/5 * * * *")
        self.assertEqual(cron_entry.get("timezone"), "Asia/Shanghai")
        self.assertGreater(cron_entry.get("runAt", 0), now_ms)
        status, _, _ = self.request(
            "POST", "/api/schedules", body={"url": "https://example.com/v", "cron": "bad cron"}, token=TOKEN
        )
        self.assertEqual(status, 400)
        status, _, _ = self.request(
            "POST", "/api/schedules",
            body={"url": "https://example.com/v", "cron": "0 3 * * *", "timezone": "No/Such_Zone"},
            token=TOKEN,
        )
        self.assertEqual(status, 400)
        status, _, _ = self.request("DELETE", f"/api/schedules/{cron_entry['id']}", token=TOKEN)
        self.assertEqual(status, 200)

        status, _, raw = self.request("GET", "/api/openapi.json", token=TOKEN)
        self.assertEqual(status, 200, raw[:200])
        spec = self.json_body(raw)
        self.assertEqual(spec.get("openapi"), "3.0.3")
        self.assertIn("/api/quick-download", spec.get("paths", {}))
        self.assertIn("bearerAuth", spec.get("components", {}).get("securitySchemes", {}))

    def test_10_preview_apis_and_inline_stream_mime(self):
        status, _, raw = self.request("GET", "/api/openapi.json", token=TOKEN)
        self.assertEqual(status, 200, raw[:200])
        paths = self.json_body(raw).get("paths", {})
        for path in ("/api/preview-info", "/api/subtitle-body", "/api/download-stream"):
            self.assertIn(path, paths)

        status, _, _ = self.request("POST", "/api/preview-info", body={}, token=TOKEN)
        self.assertEqual(status, 400)
        hint = "https://cdn.example.com/demo/video.mp4"
        status, _, raw = self.request(
            "POST", "/api/preview-info",
            body={"url": "https://example.com/watch?v=1", "hintUrl": hint, "fallback": False},
            token=TOKEN,
        )
        self.assertEqual(status, 200, raw[:300])
        payload = self.json_body(raw)
        self.assertEqual(payload.get("url"), hint)
        self.assertEqual(payload.get("kind"), "progressive")
        self.assertEqual(payload.get("error"), "")

        status, _, _ = self.request("POST", "/api/subtitle-body", body={}, token=TOKEN)
        self.assertEqual(status, 400)
        status, _, raw = self.request(
            "POST", "/api/subtitle-body", body={"url": "ftp://invalid.example/sub.srt"}, token=TOKEN
        )
        self.assertEqual(status, 400, raw[:300])
        self.assertIn("http(s)", self.json_body(raw).get("detail", ""))

        frames = b"\x00\x00" * 800
        wav = (b"RIFF" + struct.pack("<I", 36 + len(frames)) + b"WAVEfmt "
               + struct.pack("<IHHIIHH", 16, 1, 1, 8000, 16000, 2, 16)
               + b"data" + struct.pack("<I", len(frames)) + frames)

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                self.send_response(200)
                self.send_header("Content-Type", "audio/wav")
                self.send_header("Content-Length", str(len(wav)))
                self.end_headers()
                self.wfile.write(wav)

            def log_message(self, fmt, *args):
                pass

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            media_url = f"http://127.0.0.1:{server.server_address[1]}/tone.wav"
            query = urllib.parse.urlencode({
                "kind": "audio", "url": media_url, "formatId": "",
                "title": "tone", "preview": "1",
            })
            status, headers, raw = self.request("GET", "/api/download-stream?" + query, token=TOKEN)
            self.assertEqual(status, 200, raw[:300])
            self.assertEqual(raw[:4], b"RIFF")
            self.assertEqual(headers.get("content-type", [""])[0], "audio/wav")
            self.assertIn("inline", headers.get("content-disposition", [""])[0])
            self.assertIn("filename*=UTF-8''", headers.get("content-disposition", [""])[0])
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=5)

    def test_99_failed_auth_rate_limited(self):
        for i in range(10):
            status, _, _ = self.request("GET", "/api/config", token=f"bad-{i}")
            self.assertEqual(status, 401, i)
        status, headers, raw = self.request("GET", "/api/config", token=TOKEN)
        self.assertEqual(status, 429, raw[:200])
        retry_after = headers.get("retry-after", [""])[0]
        self.assertTrue(retry_after.isdigit() and int(retry_after) >= 1, retry_after)
        self.assertNotIn("access-control-allow-origin", headers)


if __name__ == "__main__":
    unittest.main()
