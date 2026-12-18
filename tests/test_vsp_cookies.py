import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APK_PY = ROOT / "apk" / "app" / "src" / "main" / "python"
CLI = ROOT / "web" / "back" / "python" / "vsp_cli.py"
sys.path.insert(0, str(APK_PY))
import vsp  # noqa: E402


class CookieTests(unittest.TestCase):
    def setUp(self):
        self.base = Path(tempfile.mkdtemp(prefix="vsp_cookie_"))
        self.cookie_file = self.base / "cookies.txt"

    def tearDown(self):
        vsp.set_network_options("", "")
        shutil.rmtree(self.base, ignore_errors=True)

    def test_parse_netscape_json_and_stats_do_not_echo_values(self):
        secret = "super-secret-cookie-value-1"
        expired_time = int(time.time()) - 3600
        netscape = (
            "# Netscape HTTP Cookie File\n"
            f"#HttpOnly_.bilibili.com\tTRUE\t/\tTRUE\t0\tSESSDATA\t{secret}\n"
            f"example.com\tFALSE\t/\tFALSE\t{expired_time}\told\tval\n"
            "malformed\tline\n"
        )
        entries, skipped = vsp.parse_cookie_entries(netscape)
        self.assertEqual(len(entries), 2)
        self.assertEqual(skipped, 1)
        self.assertTrue(entries[0]["httponly"])
        self.assertTrue(entries[0]["include_subdomains"])
        stats = json.loads(vsp.cookie_stats(self.cookie_file.parent / "missing.txt"))
        self.assertEqual(stats["count"], 0)
        stats = json.loads(vsp.cookie_stats(netscape))
        self.assertEqual(stats["count"], 2)
        self.assertEqual(stats["expired"], 1)
        self.assertEqual(stats["skipped"], 1)
        domains = {d["domain"]: d["count"] for d in stats["domains"]}
        self.assertEqual(domains.get("bilibili.com"), 1)
        self.assertNotIn(secret, json.dumps(stats))

        exported = {
            "cookies": [
                {
                    "domain": ".example.org",
                    "hostOnly": False,
                    "path": "/",
                    "secure": True,
                    "httpOnly": True,
                    "expirationDate": 4102444800,
                    "name": "sid",
                    "value": "json-secret-value-2",
                },
                {"domain": "../bad", "name": "x", "value": "y"},
            ]
        }
        entries, skipped = vsp.parse_cookie_entries(json.dumps(exported))
        self.assertEqual(len(entries), 1)
        self.assertEqual(skipped, 1)
        normalized, entries, skipped = vsp.normalize_cookie_text(json.dumps(exported))
        self.assertIn("#HttpOnly_.example.org\tTRUE\t/\tTRUE\t4102444800\tsid\tjson-secret-value-2", normalized)
        self.assertNotIn("json-secret-value-2", json.dumps(vsp._cookie_stats_dict(entries, skipped)))

    def test_import_cookie_file_and_cookie_header(self):
        future = int(time.time()) + 3600
        text = (
            f"#HttpOnly_.example.com\tTRUE\t/\tTRUE\t{future}\tsid\tsecret123\n"
            f"other.org\tFALSE\t/\tFALSE\t{future}\tother\tsecret456\n"
        )
        raw = vsp.import_cookies(text, str(self.cookie_file))
        data = json.loads(raw)
        self.assertEqual(data["saved"], 2)
        self.assertEqual(data["count"], 2)
        self.assertNotIn("secret123", raw)
        self.assertTrue(self.cookie_file.is_file())
        on_disk = self.cookie_file.read_text(encoding="utf-8")
        self.assertIn("#HttpOnly_.example.com\tTRUE", on_disk)
        self.assertIn("sid\tsecret123", on_disk)

        vsp.set_network_options("", str(self.cookie_file))
        header = vsp._cookie_header_for("https://sub.example.com/video")
        self.assertEqual(header, "sid=secret123")
        self.assertNotIn("secret456", header)

        with self.assertRaises(Exception):
            vsp.import_cookies("not a cookie file", str(self.cookie_file))

    def test_cli_cookie_import_and_stats(self):
        source = self.base / "source.txt"
        dest = self.base / "dest.txt"
        source.write_text(
            "example.com\tFALSE\t/\tFALSE\t0\tsid\tabc123\n",
            encoding="utf-8",
        )
        env = dict(os.environ)
        env["PYTHONIOENCODING"] = "utf-8"
        imported = subprocess.run(
            [sys.executable, str(CLI), "cookies-import", str(source), str(dest)],
            capture_output=True, text=True, encoding="utf-8", env=env, timeout=60,
        )
        self.assertEqual(imported.returncode, 0, imported.stderr)
        data = json.loads(imported.stdout)
        self.assertEqual(data["saved"], 1)
        self.assertEqual(data["status"], "ok")
        self.assertNotIn("abc123", imported.stdout)
        self.assertTrue(dest.is_file())

        stats = subprocess.run(
            [sys.executable, str(CLI), "cookies-stats", str(dest)],
            capture_output=True, text=True, encoding="utf-8", env=env, timeout=60,
        )
        self.assertEqual(stats.returncode, 0, stats.stderr)
        data = json.loads(stats.stdout)
        self.assertEqual(data["status"], "ok")
        self.assertEqual(data["count"], 1)
        self.assertNotIn("abc123", stats.stdout)


if __name__ == "__main__":
    unittest.main()
