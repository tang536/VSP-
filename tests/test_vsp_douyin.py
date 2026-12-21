import json
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "apk" / "app" / "src" / "main" / "python"))
import vsp  # noqa: E402


DETAIL = {
    "desc": "测试作品",
    "author": {"nickname": "tester"},
    "video": {
        "duration": 15200,
        "play_addr": {
            "url_list": ["https://v26-web.douyinvod.com/playwm/demo.mp4"],
            "width": 720,
            "height": 1280,
            "data_size": 2048,
        },
        "bit_rate": [],
        "cover": {"url_list": ["https://p3.douyinpic.com/cover.jpeg"]},
    },
    "music": {"play_url": {"url_list": ["https://sf3.douyin.com/music.mp3"]}},
    "images": [],
}


class DouyinLinkTests(unittest.TestCase):
    def test_extracts_item_id_from_link_forms(self):
        cases = {
            "https://www.douyin.com/video/7585120459717365001": "7585120459717365001",
            "https://www.douyin.com/note/7469411074119322899?foo=1": "7469411074119322899",
            "https://www.douyin.com/slides/7450744229229235491": "7450744229229235491",
            "https://www.iesdouyin.com/share/video/7525538910311632128/?region=CN": "7525538910311632128",
            "https://www.iesdouyin.com/share/note/7469411074119322899/": "7469411074119322899",
            "https://www.iesdouyin.com/share/slides/7450744229229235491/": "7450744229229235491",
            "https://www.douyin.com/share/forward/6792858421352729859/?region=CN": "6792858421352729859",
            "https://www.douyin.com/jingxuan/animal?modal_id=7577705429694680320": "7577705429694680320",
            "https://www.douyin.com/user/self?modal_id=7525538910311632128": "7525538910311632128",
            "https://www.douyin.com/root/search/python?aid=1&modal_id=7525538910311632128&x=2": "7525538910311632128",
            "https://www.douyin.com/root/search/python?vid=7525538910311632128": "7525538910311632128",
            "https://www.douyin.com/discover?aweme_id=7525538910311632128": "7525538910311632128",
            "https://jingxuan.douyin.com/m/video/7574300896016862490?app=yumme": "7574300896016862490",
            "https://www.douyin.com/video/7585120459717365001?vid=7525538910311632128": "7585120459717365001",
            "https://www.douyin.com/user/MS4wLjABAAAA?modal_id=not-a-number": "",
        }
        for url, expected in cases.items():
            with self.subTest(url=url):
                self.assertEqual(vsp._douyin_item_id(url), expected)

    def test_modal_work_link_on_user_page_is_not_channel(self):
        self.assertFalse(vsp._looks_channel_url(
            "https://www.douyin.com/user/self?modal_id=7525538910311632128"))
        self.assertFalse(vsp._looks_channel_url(
            "https://www.douyin.com/user/MS4wLjABAAAA?from_tab_name=main&vid=7525538910311632128"))
        self.assertFalse(vsp._looks_playlist_url(
            "https://www.douyin.com/user/self?modal_id=7525538910311632128"))
        self.assertTrue(vsp._looks_channel_url("https://www.douyin.com/user/MS4wLjABAAAA"))

    def test_jx_short_link_is_resolved(self):
        canonical = "https://www.douyin.com/video/7585120459717365001"
        seen = []

        class _Resp:
            def geturl(self):
                return canonical

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

        orig = vsp.urllib.request.urlopen
        vsp.urllib.request.urlopen = lambda req, timeout=20: seen.append(req.full_url) or _Resp()
        try:
            self.assertEqual(vsp._resolve_short("https://jx.douyin.com/abc123"), canonical)
        finally:
            vsp.urllib.request.urlopen = orig
        self.assertTrue(seen)
        self.assertIn("jx.douyin.com", vsp._SHORT_HOSTS)

    def test_parse_uses_modal_and_slides_ids(self):
        orig = (vsp._douyin_identity, vsp._douyin_signed_detail, vsp._douyin_from_page)
        seen = []

        def fake_identity(item_id, force=False):
            return {"uifid": "test", "ttwid": "test", "full": "", "temp": "test", "web_id": ""}

        def fake_detail(item_id, identity):
            seen.append(item_id)
            return DETAIL

        vsp._douyin_identity = fake_identity
        vsp._douyin_signed_detail = fake_detail
        vsp._douyin_from_page = lambda item_id, real: (_ for _ in ()).throw(AssertionError("page fallback"))
        vsp._parse_cache.clear()
        try:
            for url, expected in (
                ("https://www.douyin.com/user/self?modal_id=7525538910311632128", "7525538910311632128"),
                ("https://www.douyin.com/jingxuan/animal?modal_id=7577705429694680320", "7577705429694680320"),
                ("https://www.douyin.com/slides/7450744229229235491", "7450744229229235491"),
                ("https://www.douyin.com/share/forward/6792858421352729859/?region=CN", "6792858421352729859"),
                ("https://jingxuan.douyin.com/m/video/7574300896016862490?app=yumme", "7574300896016862490"),
            ):
                with self.subTest(url=url):
                    data = json.loads(vsp.parse(url))
                    self.assertEqual(data["source"], "douyin")
                    self.assertEqual(data["id"], expected)
                    self.assertEqual(data["title"], "测试作品")
                    self.assertIn("/play/demo.mp4", data["videos"][0]["url"])
                    self.assertNotIn("/playwm/", data["videos"][0]["url"])
        finally:
            vsp._douyin_identity, vsp._douyin_signed_detail, vsp._douyin_from_page = orig
            vsp._parse_cache.clear()
        self.assertEqual(seen, [
            "7525538910311632128",
            "7577705429694680320",
            "7450744229229235491",
            "6792858421352729859",
            "7574300896016862490",
        ])


if __name__ == "__main__":
    unittest.main()
