import contextlib
import importlib.util
import io
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "apk" / "app" / "src" / "main" / "python"))
import vsp  # noqa: E402


def _load_vsp_cli():
    path = ROOT / "web" / "back" / "python" / "vsp_cli.py"
    spec = importlib.util.spec_from_file_location("vsp_cli_for_test", path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class SubtitleTests(unittest.TestCase):
    def test_read_subtitle_text_encodings(self):
        cli = _load_vsp_cli()
        text = "1\n00:00:01,000 --> 00:00:02,000\n中文字幕测试\n"
        with tempfile.TemporaryDirectory(prefix="vsp-sub-enc-") as tmp:
            for label, raw in (
                ("utf-8", text.encode("utf-8")),
                ("utf-8-sig", text.encode("utf-8-sig")),
                ("gb18030", text.encode("gb18030")),
                ("utf-16", text.encode("utf-16")),
                ("utf-16-le-bom", b"\xff\xfe" + text.encode("utf-16-le")),
                ("utf-16-be-bom", b"\xfe\xff" + text.encode("utf-16-be")),
            ):
                path = Path(tmp) / f"{label}.srt"
                path.write_bytes(raw)
                self.assertEqual(cli._read_subtitle_text(str(path)), text, label)

    def test_cli_preview_info_helper(self):
        cli = _load_vsp_cli()
        orig_get = vsp.get_preview_info
        orig_net = vsp.set_network_options
        calls = []

        def fake_get(url, format_id, hint_url, fallback):
            calls.append((url, format_id, hint_url, fallback))
            if "fail" in url:
                raise RuntimeError("解析失败")
            return json.dumps({
                "url": "https://cdn.example/v.mp4",
                "audioUrl": "https://cdn.example/a.m4a",
                "kind": "progressive",
                "ext": "mp4",
                "quality": "1080p",
                "error": "",
            })

        try:
            vsp.set_network_options = lambda *a, **k: None
            vsp.get_preview_info = fake_get
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                code = cli.cmd_preview_info("https://example.com/v", "137",
                                            "https://cdn.example/hint.mp4", "true")
            self.assertEqual(code, 0)
            payload = json.loads(out.getvalue())
            self.assertEqual(payload.get("status"), "ok")
            self.assertEqual(payload.get("url"), "https://cdn.example/v.mp4")
            self.assertEqual(payload.get("audioUrl"), "https://cdn.example/a.m4a")
            self.assertEqual(calls, [("https://example.com/v", "137",
                                      "https://cdn.example/hint.mp4", True)])

            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                code = cli.cmd_preview_info("https://example.com/fail")
            self.assertEqual(code, 2)
            payload = json.loads(out.getvalue())
            self.assertEqual(payload.get("status"), "error")
            self.assertIn("解析失败", payload.get("error", ""))
        finally:
            vsp.get_preview_info = orig_get
            vsp.set_network_options = orig_net

    def test_cli_subtitle_body_helper_reads_and_cleans_temp(self):
        cli = _load_vsp_cli()
        orig_dl = vsp.download_subtitles
        orig_net = vsp.set_network_options
        created_dirs = []

        def fake_dl(url, title, lang, out_dir, *args):
            created_dirs.append(out_dir)
            path = os.path.join(out_dir, "demo.zh.vtt")
            with open(path, "wb") as f:
                f.write(b"WEBVTT\n\n00:00:01.000 --> 00:00:02.000\n\xd6\xd0\xce\xc4\n")
            return json.dumps({"name": "demo.zh.vtt", "path": path, "lang": "zh-CN",
                               "label": "中文", "title": title})

        try:
            vsp.set_network_options = lambda *a, **k: None
            vsp.download_subtitles = fake_dl
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                code = cli.cmd_subtitle_body("https://example.com/v", "标题", "zh-CN")
            self.assertEqual(code, 0)
            payload = json.loads(out.getvalue())
            self.assertEqual(payload.get("status"), "ok")
            self.assertEqual(payload.get("ext"), "vtt")
            self.assertIn("中文", payload.get("body", ""))
            self.assertEqual(len(created_dirs), 1)
            self.assertFalse(os.path.exists(created_dirs[0]))

            def fail_dl(*args):
                raise RuntimeError("没有找到在线字幕")

            vsp.download_subtitles = fail_dl
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                code = cli.cmd_subtitle_body("https://example.com/v", "标题", "zh-CN")
            self.assertEqual(code, 2)
            payload = json.loads(out.getvalue())
            self.assertEqual(payload.get("status"), "error")
            self.assertIn("没有找到在线字幕", payload.get("error", ""))
        finally:
            vsp.download_subtitles = orig_dl
            vsp.set_network_options = orig_net

    def test_bilibili_subtitle_options_dedupe_mark_auto(self):
        orig_api = vsp._bili_api
        orig_cid = vsp._bili_cid_for

        def fake_api(path, **kw):
            if path == "/x/player/v2":
                return {"data": {"subtitle": {"subtitles": [
                    {"lan": "zh-CN", "lan_doc": "中文（简体）", "subtitle_url": "//x/zh.json"},
                    {"lan": "ai-zh", "lan_doc": "中文（AI生成）", "subtitle_url": "//x/ai.json"},
                    {"lan": "en-US", "lan_doc": "English", "subtitle_url": "//x/en.json"},
                    {"lan": "zh-CN", "lan_doc": "重复", "subtitle_url": "//x/dup.json"},
                    {"lan": "empty", "lan_doc": "没有地址"},
                ]}}}
            return {}

        try:
            vsp._bili_api = fake_api
            vsp._bili_cid_for = lambda url: ("BV1test", 123, "t", [{}], 1)
            opts = vsp._bili_subtitle_options("BV1test", 123)
            self.assertEqual([o["code"] for o in opts], ["zh-CN", "ai-zh", "en-US"], opts)
            self.assertEqual([o["auto"] for o in opts], [False, True, False], opts)
            raw = json.loads(vsp.site_subtitles("https://www.bilibili.com/video/BV1test"))
            self.assertEqual(raw["source"], "bilibili")
            self.assertEqual(len(raw["items"]), 3)
        finally:
            vsp._bili_api = orig_api
            vsp._bili_cid_for = orig_cid

    def test_bilibili_parse_embeds_subtitles(self):
        orig_api = vsp._bili_api
        orig_cid = vsp._bili_cid_for

        def fake_api2(path, **kw):
            if path == "/x/web-interface/view":
                return {"data": {"bvid": "BV1xxxxxxxxx", "title": "标题",
                                 "pages": [{"cid": 9}], "owner": {"name": "UP"}, "duration": 10}}
            if path == "/x/player/playurl":
                return {"data": {"quality": 64, "durl": [{"url": "https://cdn/x.mp4"}]}}
            if path == "/x/player/v2":
                return {"data": {"subtitle": {"subtitles": [
                    {"lan": "zh-CN", "lan_doc": "中文", "subtitle_url": "//x/zh.json"}]}}}
            return {}

        try:
            vsp._bili_api = fake_api2
            parsed = vsp._bilibili_parse("https://www.bilibili.com/video/BV1xxxxxxxxx")
            self.assertEqual(parsed["subtitles"], [{"code": "zh-CN", "name": "中文", "auto": False}], parsed)
        finally:
            vsp._bili_api = orig_api
            vsp._bili_cid_for = orig_cid


if __name__ == "__main__":
    unittest.main()
