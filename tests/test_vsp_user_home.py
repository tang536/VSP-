import hashlib
import io
import json
import sys
import unittest
import urllib.error
import urllib.parse
from contextlib import contextmanager
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "apk" / "app" / "src" / "main" / "python"))
import vsp  # noqa: E402

SEC = "MS4wLjABAAAAEc8EKgWVEpEQoDRRp8_M53psgc-BoKqre-jICyt6aBA"


DETAIL = {
    "desc": "主页预览作品",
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


@contextmanager
def patched(obj, **attrs):
    missing = object()
    old = {name: getattr(obj, name, missing) for name in attrs}
    try:
        for name, value in attrs.items():
            setattr(obj, name, value)
        yield
    finally:
        for name, value in old.items():
            if value is missing:
                delattr(obj, name)
            else:
                setattr(obj, name, value)


class _FakeResponse:
    def __init__(self, payload):
        self._raw = json.dumps(payload).encode("utf-8")
        self.headers = {}

    def read(self):
        return self._raw

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False


class DouyinUserHomeTests(unittest.TestCase):
    def tearDown(self):
        vsp._parse_cache.clear()

    def test_user_sec_uid_link_forms(self):
        cases = {
            "https://www.douyin.com/user/" + SEC: SEC,
            "https://www.iesdouyin.com/share/user/" + SEC + "/?from=web": SEC,
            "https://www.douyin.com/user/" + SEC + "?from_tab_name=main": SEC,
            "https://www.douyin.com/?sec_uid=" + urllib.parse.quote(SEC, safe=""): SEC,
            "https://www.douyin.com/user/self": "",
            "https://www.douyin.com/video/7525538910311632128": "",
            "https://space.bilibili.com/8047632": "",
        }
        for url, expected in cases.items():
            with self.subTest(url=url):
                self.assertEqual(vsp._douyin_user_sec_uid(url), expected)

    def test_user_entries_paginates_dedupes_and_limits(self):
        pages = {
            "0": {
                "status_code": 0,
                "has_more": 1,
                "max_cursor": 111,
                "aweme_list": [
                    {"aweme_id": "7000000000000000001", "desc": "  第一 条\n作品 ", "aweme_type": 0},
                    {"aweme_id": "7000000000000000002", "desc": "图集", "images": [{"url": "x"}]},
                    {"aweme_id": "7000000000000000002", "desc": "重复", "aweme_type": 0},
                    {"aweme_id": "bad", "desc": "无效 ID"},
                    {"aweme_id": "7000000000000000003", "desc": "", "aweme_type": "68"},
                ],
            },
            "111": {
                "status_code": 0,
                "has_more": 0,
                "max_cursor": 222,
                "aweme_list": [
                    {"aweme_id": "7000000000000000004", "desc": "第四条", "aweme_type": 0},
                    {"aweme_id": "7000000000000000001", "desc": "跨页重复"},
                ],
            },
        }
        identity = {"uifid": "sig", "ttwid": "tw", "full": "", "temp": "", "web_id": ""}
        calls = []

        def fake_page(sec_uid, cursor, ident):
            calls.append((sec_uid, cursor, ident["uifid"]))
            return pages[str(cursor)]

        with patched(
            vsp,
            _douyin_identity=lambda item_id, force=False: identity,
            _douyin_user_posts_page=fake_page,
        ):
            items = vsp._douyin_user_entries(SEC, 4)
        self.assertEqual([it["url"] for it in items], [
            "https://www.douyin.com/video/7000000000000000001",
            "https://www.douyin.com/note/7000000000000000002",
            "https://www.douyin.com/note/7000000000000000003",
            "https://www.douyin.com/video/7000000000000000004",
        ])
        self.assertEqual(items[0]["title"], "第一 条 作品")
        self.assertEqual(items[2]["title"], "抖音作品 7000000000000000003")
        self.assertTrue(all(it["source"] == "douyin" for it in items))
        self.assertEqual(calls, [(SEC, "0", "sig"), (SEC, "111", "sig")])

        calls.clear()
        with patched(
            vsp,
            _douyin_identity=lambda item_id, force=False: identity,
            _douyin_user_posts_page=fake_page,
        ):
            limited = vsp._douyin_user_entries(SEC, 2)
        self.assertEqual(len(limited), 2)
        self.assertEqual(calls, [(SEC, "0", "sig")])

    def test_user_entries_returns_first_page_when_next_page_refused(self):
        identity = {"uifid": "sig", "ttwid": "tw", "full": "", "temp": "", "web_id": ""}
        pages = [
            {
                "status_code": 0,
                "has_more": 1,
                "max_cursor": 111,
                "aweme_list": [{"aweme_id": "7000000000000000001", "desc": "作品"}],
            },
            {"status_code": 0},
        ]
        calls = []

        def fake_page(sec_uid, cursor, ident):
            calls.append(cursor)
            return pages[min(len(calls) - 1, len(pages) - 1)]

        with patched(
            vsp,
            _douyin_identity=lambda item_id, force=False: identity,
            _douyin_user_posts_page=fake_page,
        ):
            items = vsp._douyin_user_entries(SEC, 200)
        self.assertEqual(len(items), 1)
        self.assertEqual(calls, ["0", "111"])

        calls.clear()

        def exploding_second_page(sec_uid, cursor, ident):
            calls.append(cursor)
            if cursor == "0":
                return {"status_code": 0, "has_more": 1, "max_cursor": 111,
                        "aweme_list": [{"aweme_id": "7000000000000000001", "desc": "作品"}]}
            raise Exception("HTTP 403")

        with patched(
            vsp,
            _douyin_identity=lambda item_id, force=False: identity,
            _douyin_user_posts_page=exploding_second_page,
        ):
            items = vsp._douyin_user_entries(SEC, 200)
        self.assertEqual(len(items), 1)
        self.assertEqual(calls, ["0", "111"])

        calls.clear()

        def error_second_page(sec_uid, cursor, ident):
            calls.append(cursor)
            if cursor == "0":
                return {"status_code": 0, "has_more": 1, "max_cursor": 111,
                        "aweme_list": [{"aweme_id": "7000000000000000001", "desc": "作品"}]}
            return {"status_code": 8, "status_msg": "登录后查看"}

        with patched(
            vsp,
            _douyin_identity=lambda item_id, force=False: identity,
            _douyin_user_posts_page=error_second_page,
        ):
            items = vsp._douyin_user_entries(SEC, 200)
        self.assertEqual(len(items), 1)
        self.assertEqual(calls, ["0", "111"])

    def test_user_entries_reports_api_error_and_empty_home(self):
        identity = {"uifid": "sig", "ttwid": "tw", "full": "", "temp": "", "web_id": ""}
        calls = []

        def denied_page(sec_uid, cursor, ident):
            calls.append(ident["uifid"])
            return {"status_code": 8, "status_msg": "私密账号"}

        with patched(
            vsp,
            _douyin_identity=lambda item_id, force=False: identity,
            _douyin_user_posts_page=denied_page,
        ):
            with self.assertRaises(Exception) as ctx:
                vsp._douyin_user_entries(SEC, 20)
        self.assertIn("私密账号", str(ctx.exception))
        self.assertEqual(len(calls), 2)

        with patched(
            vsp,
            _douyin_identity=lambda item_id, force=False: identity,
            _douyin_user_posts_page=lambda *a: {"status_code": 0, "aweme_list": []},
        ):
            with self.assertRaises(Exception) as ctx:
                vsp._douyin_user_entries(SEC, 20)
        self.assertIn("没有可列出的公开作品", str(ctx.exception))

    def test_playlist_entries_routes_douyin_user_home(self):
        seen = []

        def fake_entries(sec_uid, limit):
            seen.append((sec_uid, limit))
            return [{"url": "https://www.douyin.com/video/7000000000000000001",
                     "title": "作品", "source": "douyin"}]

        with patched(vsp, _douyin_user_entries=fake_entries):
            items = vsp.playlist_entries("https://www.douyin.com/user/" + SEC, 150)
        self.assertEqual(len(items), 1)
        self.assertEqual(seen, [(SEC, 150)])
        with patched(vsp, _douyin_user_entries=fake_entries):
            with self.assertRaises(Exception) as ctx:
                vsp.playlist_entries("https://www.douyin.com/user/self", 20)
        self.assertIn("缺少用户 ID", str(ctx.exception))

    def test_parse_douyin_user_home_and_short_link_preview(self):
        identity = {"uifid": "sig", "ttwid": "tw", "full": "", "temp": "", "web_id": ""}
        pages = [{
            "status_code": 0,
            "has_more": 0,
            "aweme_list": [
                {"aweme_id": "7000000000000000001", "desc": "第一集", "aweme_type": 0},
                {"aweme_id": "7000000000000000002", "desc": "第二集", "aweme_type": 0},
            ],
        }]
        detail_ids = []

        def fake_detail(item_id, ident):
            detail_ids.append(item_id)
            return DETAIL

        home = "https://www.douyin.com/user/" + SEC
        share = "https://www.iesdouyin.com/share/user/" + SEC + "/?from=web"
        short = "https://v.douyin.com/abc123/"
        with patched(
            vsp,
            _douyin_identity=lambda item_id, force=False: identity,
            _douyin_user_posts_page=lambda sec, cursor, ident: pages[0],
            _douyin_signed_detail=fake_detail,
            _resolve_short=lambda url: share if url == short else url,
        ):
            vsp._parse_cache.clear()
            data = json.loads(vsp.parse(home))
            self.assertEqual(data["source"], "douyin")
            self.assertEqual(data["webpageUrl"], home)
            self.assertEqual(data["playlistCount"], 2)
            self.assertEqual(data["id"], "7000000000000000001")
            self.assertEqual(data["title"], "主页预览作品")

            vsp._parse_cache.clear()
            data2 = json.loads(vsp.parse(short))
            self.assertEqual(data2["source"], "douyin")
            self.assertEqual(data2["webpageUrl"], short)
            self.assertEqual(data2["playlistCount"], 2)
            self.assertEqual(data2["id"], "7000000000000000001")
        self.assertEqual(detail_ids, ["7000000000000000001", "7000000000000000001"])

    def test_signed_json_merges_imported_cookies_and_identity(self):
        captured = {}

        def fake_http(url, jar=None, extra=None, read_limit=None):
            captured["url"] = url
            captured["jar"] = dict(jar or {})
            return 200, b'{"status_code": 0}', {}

        identity = {
            "uifid": "sig-id", "full": "new-full", "temp": "new-temp",
            "ttwid": "new-ttwid", "web_id": "new-web-id",
        }
        with patched(
            vsp,
            _douyin_imported_cookies=lambda: {
                "sessionid": "login-session", "UIFID": "old-full", "ttwid": "old-ttwid",
            },
            _douyin_http=fake_http,
        ):
            obj = vsp._douyin_signed_json(
                "/aweme/v1/web/aweme/post/",
                vsp._douyin_user_post_params(SEC, "0", 20),
                identity, "https://www.douyin.com/user/" + SEC, "测试接口")
        self.assertEqual(obj["status_code"], 0)
        self.assertIn("/aweme/v1/web/aweme/post/?", captured["url"])
        self.assertIn("x-secsdk-web-signature=", captured["url"])
        self.assertEqual(captured["jar"]["sessionid"], "login-session")
        self.assertEqual(captured["jar"]["UIFID"], "new-full")
        self.assertEqual(captured["jar"]["ttwid"], "new-ttwid")
        self.assertEqual(captured["jar"]["UIFID_TEMP"], "new-temp")
        self.assertEqual(captured["jar"]["s_v_web_id"], "new-web-id")

    def test_imported_identity_preferred_and_mint_uses_home_first(self):
        imported = {
            "UIFID": "imported-id", "UIFID_TEMP": "", "ttwid": "imported-ttwid",
            "s_v_web_id": "imported-web",
        }
        with patched(
            vsp,
            _douyin_imported_cookies=lambda: imported,
            _douyin_load_identity=lambda: (_ for _ in ()).throw(AssertionError("cached")),
        ):
            ident = vsp._douyin_identity("", force=False)
        self.assertTrue(ident["imported"])
        self.assertEqual(ident["uifid"], "imported-id")
        self.assertEqual(ident["ttwid"], "imported-ttwid")

        class _Headers:
            def __init__(self, cookies):
                self._cookies = cookies

            def get_all(self, name):
                return self._cookies if name == "Set-Cookie" else []

        seen = []

        def fake_http(url, jar=None, extra=None, read_limit=None):
            seen.append(url)
            return 200, b"<html></html>", _Headers([
                "UIFID_TEMP=temp-id; Path=/",
                "ttwid=tw-id; Path=/",
                "s_v_web_id=web-id; Path=/",
            ])

        with patched(
            vsp,
            _douyin_http=fake_http,
            _douyin_save_identity=lambda ident: None,
            _douyin_load_identity=lambda: None,
            _douyin_imported_cookies=lambda: {},
        ):
            ident = vsp._douyin_mint_identity("7000000000000000001")
        self.assertEqual(seen, ["https://www.douyin.com/"])
        self.assertEqual(ident["uifid"], "temp-id")
        self.assertEqual(ident["ttwid"], "tw-id")
        self.assertEqual(ident["web_id"], "web-id")


class BilibiliSpaceTests(unittest.TestCase):
    def tearDown(self):
        vsp._parse_cache.clear()

    def test_space_mid_and_channel_detection(self):
        cases = {
            "https://space.bilibili.com/8047632": "8047632",
            "https://space.bilibili.com/8047632/video?tid=0": "8047632",
            "https://space.bilibili.com/8047632?spm_id_from=333": "8047632",
            "https://m.bilibili.com/space/546195": "546195",
            "https://www.bilibili.com/space/2": "2",
            "https://www.bilibili.com/video/BV1xx411c7mD": "",
            "https://space.bilibili.com/not-a-mid": "",
        }
        for url, expected in cases.items():
            with self.subTest(url=url):
                self.assertEqual(vsp._bili_space_mid(url), expected)
        self.assertTrue(vsp._looks_channel_url("https://space.bilibili.com/8047632/video"))
        self.assertTrue(vsp._looks_channel_url("https://www.bilibili.com/space/8047632"))
        self.assertTrue(vsp._looks_channel_url("https://m.bilibili.com/space/8047632"))
        self.assertFalse(vsp._looks_like_playlist_url(
            "https://www.douyin.com/user/self?modal_id=7525538910311632128"))
        self.assertTrue(vsp._looks_like_playlist_url("https://space.bilibili.com/8047632"))

    def test_wbi_mixin_and_signature(self):
        nav_data = {
            "data": {"wbi_img": {
                "img_url": "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
                "sub_url": "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png",
            }}
        }
        with patched(vsp, _bili_api=lambda path, **params: nav_data):
            mixin = vsp._bili_wbi_mixin()
        self.assertEqual(mixin, "ea1db124af3c7062474693fa704f4ff8")

        signed = vsp._bili_wbi_sign(
            {"mid": "2", "keyword": "a!'()* b", "foo": "中文"}, mixin, timestamp=1700000000)
        self.assertEqual(signed["wts"], "1700000000")
        self.assertEqual(signed["keyword"], "a b")
        raw = dict(signed)
        raw.pop("w_rid")
        query = urllib.parse.urlencode(sorted(raw.items()))
        expected = hashlib.md5((query + mixin).encode("utf-8")).hexdigest()
        self.assertEqual(signed["w_rid"], expected)

    def test_space_cookie_header_merges_without_duplicates(self):
        with patched(vsp, _cookie_header_for=lambda url: "SESSDATA=a; buvid3=old"):
            header = vsp._bili_space_cookie_header("buvid3=new; buvid4=b4; b_nut=1")
        self.assertEqual(header, "SESSDATA=a; buvid3=old; buvid4=b4; b_nut=1")
        with patched(vsp, _cookie_header_for=lambda url: ""):
            self.assertEqual(
                vsp._bili_space_cookie_header("buvid3=new; buvid4=b4"), "buvid3=new; buvid4=b4")

    def test_space_page_retries_after_http_412(self):
        calls = []
        seen_headers = []
        ok_payload = {
            "code": 0,
            "data": {"page": {"count": 1}, "list": {"vlist": [{"bvid": "BV1xx411c7mD", "title": "x"}]}},
        }

        def fake_urlopen(req, timeout=20):
            calls.append(req.full_url)
            seen_headers.append(dict(req.header_items()))
            if len(calls) == 1:
                body = b'{"code":-412,"message":"request was banned","ttl":1}'
                raise urllib.error.HTTPError(
                    req.full_url, 412, "Precondition Failed", {}, io.BytesIO(body))
            return _FakeResponse(ok_payload)

        sleeps = []
        orig_sleep = vsp.time.sleep
        orig_urlopen = vsp.urllib.request.urlopen
        vsp.time.sleep = sleeps.append
        vsp.urllib.request.urlopen = fake_urlopen
        try:
            with patched(vsp, _cookie_header_for=lambda url: "SESSDATA=a; buvid3=old"):
                result = vsp._bili_space_page("8047632", 1, 30, "m" * 32, "")
        finally:
            vsp.time.sleep = orig_sleep
            vsp.urllib.request.urlopen = orig_urlopen
        self.assertEqual(result["code"], 0)
        self.assertEqual(len(calls), 2)
        self.assertTrue(sleeps and sleeps[0] > 0)
        self.assertIn("/x/space/wbi/arc/search?", calls[0])
        self.assertIn("w_rid=", calls[0])
        self.assertEqual(seen_headers[0].get("Cookie"), "SESSDATA=a; buvid3=old")

    def test_space_entries_paginates_dedupes_and_limits(self):
        page_calls = []

        def fake_page(mid, pn, ps, mixin, cookie=""):
            page_calls.append((mid, pn, ps, mixin, cookie))
            if pn == 1:
                vlist = [
                    {"bvid": "BV%010d" % i, "title": " 视频 &amp; %d " % i}
                    for i in range(1, 31)
                ]
                return {"code": 0, "data": {"page": {"count": 100}, "list": {"vlist": vlist}}}
            return {"code": 0, "data": {"page": {"count": 100}, "list": {"vlist": [
                {"bvid": "BV0000000001", "title": "跨页重复"},
                {"bvid": "BV0000000031", "title": "第三十一 &amp; 个"},
                {"bvid": "BV0000000032", "title": ""},
            ]}}}

        sleeps = []
        orig_sleep = vsp.time.sleep
        vsp.time.sleep = sleeps.append
        try:
            with patched(
                vsp,
                _bili_wbi_mixin=lambda: "m" * 32,
                _bili_space_cookie=lambda: "buvid3=test",
                _bili_space_page=fake_page,
            ):
                items = vsp._bili_space_entries("8047632", 35)
                self.assertEqual(len(items), 32)
                self.assertEqual(items[0]["url"], "https://www.bilibili.com/video/BV0000000001")
                self.assertEqual(items[0]["title"], "视频 & 1")
                self.assertEqual(items[29]["title"], "视频 & 30")
                self.assertEqual(items[30]["url"], "https://www.bilibili.com/video/BV0000000031")
                self.assertEqual(items[30]["title"], "第三十一 & 个")
                self.assertEqual(items[31]["title"], "B 站视频")
                self.assertTrue(all(it["source"] == "bilibili" for it in items))
                self.assertEqual([c[1] for c in page_calls], [1, 2])
                self.assertEqual(page_calls[0], ("8047632", 1, 30, "m" * 32, "buvid3=test"))

                page_calls.clear()
                limited = vsp._bili_space_entries("8047632", 5)
                self.assertEqual(len(limited), 5)
                self.assertEqual([c[1] for c in page_calls], [1])

                page_calls.clear()
                with patched(vsp, _bili_space_page=lambda *a, **k: {
                    "code": 0,
                    "data": {"page": {"count": 30}, "list": {"vlist": [
                        {"bvid": "BV%010d" % i, "title": "x"} for i in range(1, 31)
                    ]}},
                }):
                    exact = vsp._bili_space_entries("8047632", 35)
                self.assertEqual(len(exact), 30)
        finally:
            vsp.time.sleep = orig_sleep

    def test_space_entries_reports_empty_home(self):
        with patched(
            vsp,
            _bili_wbi_mixin=lambda: "m" * 32,
            _bili_space_cookie=lambda: "",
            _bili_space_page=lambda *a, **k: {
                "code": 0, "data": {"page": {"count": 0}, "list": {"vlist": []}},
            },
        ):
            with self.assertRaises(Exception) as ctx:
                vsp._bili_space_entries("8047632", 20)
        self.assertIn("没有找到公开投稿", str(ctx.exception))

    def test_playlist_entries_routes_bilibili_space(self):
        seen = []

        def fake_entries(mid, limit):
            seen.append((mid, limit))
            return [{"url": "https://www.bilibili.com/video/BV1xx411c7mD",
                     "title": "视频", "source": "bilibili"}]

        with patched(vsp, _bili_space_entries=fake_entries):
            items = vsp.playlist_entries("https://space.bilibili.com/8047632/video", 77)
        self.assertEqual(len(items), 1)
        self.assertEqual(seen, [("8047632", 77)])

    def test_parse_bilibili_space_preview(self):
        space = "https://space.bilibili.com/8047632/video"
        entries = [
            {"url": "https://www.bilibili.com/video/BV1xx411c7mD", "title": "第一集", "source": "bilibili"},
            {"url": "https://www.bilibili.com/video/BV1xx411c7mE", "title": "第二集", "source": "bilibili"},
        ]

        def fake_api(path, **params):
            if path == "/x/web-interface/view":
                return {"code": 0, "data": {
                    "bvid": "BV1xx411c7mD", "title": "预览标题",
                    "pages": [{"cid": 111, "duration": 65, "part": ""}],
                    "owner": {"name": "UP主"}, "pic": "https://i0.hdslb.com/a.jpg", "desc": "简介",
                }}
            if path == "/x/player/playurl":
                return {"code": 0, "data": {
                    "quality": 80, "durl": [{"url": "https://upos.example/a.mp4"}],
                }}
            if path == "/x/player/v2":
                return {"code": 0, "data": {"subtitle": {"subtitles": []}}}
            raise AssertionError("unexpected API path: " + path)

        with patched(
            vsp,
            _bili_space_entries=lambda mid, limit: entries,
            _bili_api=fake_api,
        ):
            vsp._parse_cache.clear()
            data = json.loads(vsp.parse(space))
        self.assertEqual(data["source"], "bilibili")
        self.assertEqual(data["webpageUrl"], space)
        self.assertEqual(data["playlistCount"], 2)
        self.assertEqual(data["title"], "预览标题")
        self.assertEqual(data["uploader"], "UP主")
        self.assertEqual(data["videos"][0]["url"], "https://upos.example/a.mp4")

    def test_parse_bilibili_space_keeps_home_error(self):
        space = "https://space.bilibili.com/8047632"

        class _FakeYDL:
            def __init__(self, opts):
                pass

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def extract_info(self, url, download=False):
                raise Exception("Unsupported URL")

        orig_ydl = vsp.yt_dlp.YoutubeDL
        vsp.yt_dlp.YoutubeDL = _FakeYDL
        try:
            with patched(
                vsp,
                _bili_space_entries=lambda mid, limit: (_ for _ in ()).throw(
                    Exception("B 站空间里没有找到公开投稿（可能需要登录或对方已隐藏）")),
                _generic_parse=lambda url: {"videos": [], "images": []},
            ):
                vsp._parse_cache.clear()
                with self.assertRaises(Exception) as ctx:
                    vsp.parse(space)
        finally:
            vsp.yt_dlp.YoutubeDL = orig_ydl
        self.assertIn("没有找到公开投稿", str(ctx.exception))
        self.assertNotIn("B 站解析失败", str(ctx.exception))


if __name__ == "__main__":
    unittest.main()
