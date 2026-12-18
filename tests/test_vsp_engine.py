import json
import os
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "apk" / "app" / "src" / "main" / "python"))
import vsp  # noqa: E402


class EngineNamingAndRulesTests(unittest.TestCase):
    def setUp(self):
        self.base = tempfile.mkdtemp(prefix="vsp_test_")

    def tearDown(self):
        shutil.rmtree(self.base, ignore_errors=True)

    def test_target_name_supports_placeholders_and_subdirs(self):
        rel = vsp._target_name({
            "title": "我的 视频/合集",
            "source": "bilibili",
            "quality": "1080P",
            "uploader": "up",
            "nameTemplate": "{source}/{date}/{title} [{quality}]",
        }, "demo.mp4")
        self.assertTrue(rel.startswith("bilibili/"), rel)
        self.assertTrue(rel.endswith(".mp4"), rel)
        dest = vsp._safe_dest_path(self.base, rel)
        self.assertTrue(os.path.realpath(dest).startswith(os.path.realpath(self.base)))

        rel2 = vsp._target_name({
            "title": "a:b?c*",
            "source": "douyin",
            "uploader": "作者",
            "nameTemplate": "{site}/{uploader}/{title}",
        }, "x.mkv")
        dest2 = vsp._safe_dest_path(self.base, rel2)
        self.assertNotIn(":", os.path.basename(dest2))
        self.assertTrue(dest2.endswith(".mkv"))

        rel3 = vsp._target_name({"title": "ep", "index": 7, "nameTemplate": "{title} {index:02d}"}, "a.mp4")
        self.assertEqual(rel3, "ep 07.mp4")

        rel4 = vsp._target_name({"title": "already", "nameTemplate": "{title}.mp4"}, "x.mp4")
        self.assertEqual(rel4, "already.mp4")

    def test_safe_dest_rejects_traversal_and_absolute_paths(self):
        for bad in ["../x", "/abs", "a/../../b", "C:/x", "\\\\server\\x", "a\x00b"]:
            with self.assertRaises(Exception, msg=bad):
                vsp._safe_dest_path(self.base, bad)

    def test_user_rules_regex_and_json_extraction(self):
        vsp.set_private_dir(os.path.join(self.base, "state"))
        self.addCleanup(lambda: vsp.set_private_dir(""))
        saved = vsp.save_user_rules([
            {"name": "regex rule", "hosts": ["example.com"], "kind": "regex",
             "pattern": r'"video":"(.*?)"', "group": 1, "referer": "https://example.com/"},
            {"name": "json rule", "hosts": ["api.example.com"], "kind": "json",
             "pattern": "data.*.url", "urlTemplate": "https://cdn.example.com/{value}"},
            {"name": "bad", "hosts": []},
        ])
        self.assertEqual(saved, "2")
        self.assertEqual(int(saved), 2)
        rules = vsp._load_user_rules()
        self.assertEqual(len(rules), 2)
        self.assertEqual(rules[0]["kind"], "regex")
        self.assertEqual(rules[1]["kind"], "json")

        url = vsp._rule_value_url(rules[0], "/video/abc.mp4?x=1", "https://example.com/page")
        self.assertEqual(url, "https://example.com/video/abc.mp4?x=1")
        values = vsp._json_path_values({"data": {"x": [{"url": "abc"}]}}, "data.*.url")
        self.assertIn("abc", values)

        found, _title = vsp._rule_extract_url(
            rules[0], "https://example.com/page",
            '<html><title>T</title>{"video":"/media/1.m3u8"}</html>')
        self.assertEqual(found, "https://example.com/media/1.m3u8")
        found2, _title2 = vsp._rule_extract_url(
            rules[1], "https://api.example.com/x", json.dumps({"data": {"a": {"url": "v123"}}}))
        self.assertEqual(found2, "https://cdn.example.com/v123")
        described = vsp.describe_rules()
        self.assertTrue(any(r.get("name") == "regex rule" for r in described))

    def test_state_dir_isolated_from_download_dir_and_cli_control(self):
        import subprocess
        state = os.path.join(self.base, "engine")
        download = os.path.join(self.base, "download")
        os.makedirs(download, exist_ok=True)
        vsp.set_state_dir(state)
        vsp.set_private_dir(download)
        self.addCleanup(lambda: (vsp.set_state_dir(""), vsp.set_private_dir("")))
        vsp.save_user_rules([{"name": "state rule", "hosts": ["example.org"]}])
        self.assertTrue(os.path.isfile(os.path.join(state, "vsp_rules.json")))
        self.assertFalse(os.path.exists(os.path.join(download, "vsp_rules.json")))
        self.assertEqual(vsp._internal_dir(), state)

        cli = ROOT / "web" / "back" / "python" / "vsp_cli.py"
        env = dict(os.environ)
        env["PYTHONIOENCODING"] = "utf-8"
        env["VSP_STATE_DIR"] = state
        proc = subprocess.run(
            [sys.executable, str(cli), "pause", "12345", download],
            capture_output=True, text=True, encoding="utf-8", env=env, timeout=60,
        )
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertTrue(os.path.isfile(os.path.join(state, "vsp_control.json")))
        self.assertFalse(os.path.exists(os.path.join(download, "vsp_control.json")))


if __name__ == "__main__":
    unittest.main()
