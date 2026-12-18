import json
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "apk" / "app" / "src" / "main" / "python"))
import vsp  # noqa: E402


class SubtitleTests(unittest.TestCase):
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
