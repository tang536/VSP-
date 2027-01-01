import json
import os
import shutil
import sys
import tempfile
import time
import unittest
from contextlib import contextmanager
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "apk" / "app" / "src" / "main" / "python"))
import vsp

SEC = "MS4wLjABAAAAEc8EKgWVEpEQoDRRp8_M53psgc-BoKqre-jICyt6aBA"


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


class _FakeYDL:
    def __init__(self, opts, payload=None):
        self.opts = opts
        self.payload = payload

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False

    def extract_info(self, url, download=False):
        return self.payload or {}


class PlaylistPageTests(unittest.TestCase):
    def setUp(self):
        vsp._DOUYIN_USER_META_CACHE.clear()
        vsp._BILI_SPACE_META_CACHE.clear()

    def test_douyin_playlist_page_cursor_and_channel_meta(self):
        pages = {
            "0": {
                "status_code": 0, "has_more": 1, "max_cursor": 111,
                "aweme_list": [
                    {"aweme_id": "7000000000000000001", "desc": "第一", "aweme_type": 0,
                     "video": {"duration": 15200}},
                    {"aweme_id": "7000000000000000002", "desc": "第二", "aweme_type": 0,
                     "video": {"duration": 8000}},
                    {"aweme_id": "7000000000000000003", "desc": "直播回放", "aweme_type": 101,
                     "video": {"duration": 9000}},
                ],
            },
            "111": {
                "status_code": 0, "has_more": 1, "max_cursor": 222,
                "aweme_list": [
                    {"aweme_id": "7000000000000000004", "desc": "第四", "aweme_type": 0,
                     "video": {"duration": 12000}},
                    {"aweme_id": "7000000000000000005", "desc": "第五", "aweme_type": 68},
                ],
            },
        }
        identity = {"uifid": "sig", "ttwid": "tw", "full": "", "temp": "", "web_id": ""}
        calls = []

        def fake_page(sec_uid, cursor, ident):
            calls.append(cursor)
            return pages[str(cursor)]

        meta_calls = []

        def fake_meta(sec_uid):
            meta_calls.append(sec_uid)
            return {"title": "测试主页", "uploader": "测试主页",
                    "avatar": "https://p3.douyinpic.com/avatar.jpeg"}

        url = "https://www.douyin.com/user/" + SEC
        with patched(vsp, _douyin_identity=lambda item_id, force=False: identity,
                     _douyin_user_posts_page=fake_page, _douyin_user_meta=fake_meta):
            first = vsp.playlist_page(url, limit=2, offset=0)
            self.assertEqual(first["offset"], 0)
            self.assertEqual(first["limit"], 2)
            self.assertEqual(first["count"], 2)
            self.assertEqual([it["url"].rsplit("/", 1)[-1] for it in first["items"]],
                             ["7000000000000000001", "7000000000000000002"])
            self.assertEqual(first["items"][0]["duration"], 15)
            self.assertTrue(first["hasMore"])
            self.assertTrue(first["nextCursor"])
            self.assertEqual(first["channel"]["title"], "测试主页")
            self.assertEqual(first["channel"]["avatar"], "https://p3.douyinpic.com/avatar.jpeg")
            self.assertEqual(first["channel"]["hasMore"], True)
            self.assertEqual(calls, ["0"])

            calls.clear()
            second = vsp.playlist_page(url, limit=2, offset=2, cursor=first["nextCursor"])
            self.assertEqual(second["offset"], 2)
            self.assertEqual([it["url"].rsplit("/", 1)[-1] for it in second["items"]],
                             ["7000000000000000003", "7000000000000000004"])
            self.assertTrue(second["items"][0].get("liveReplay"))
            self.assertEqual(second["items"][0]["duration"], 9)
            self.assertTrue(second["hasMore"])

            self.assertEqual(calls, ["0", "111"])

            calls.clear()
            third = vsp.playlist_page(url, limit=2, offset=4, cursor=second["nextCursor"])
            self.assertEqual([it["url"].rsplit("/", 1)[-1] for it in third["items"]],
                             ["7000000000000000005"])
            self.assertEqual(third["items"][0]["url"],
                             "https://www.douyin.com/note/7000000000000000005")
            self.assertTrue(third["hasMore"])
            calls_after_third = list(calls)


            calls.clear()
            offset_page = vsp.playlist_page(url, limit=2, offset=2)
            self.assertEqual([it["url"].rsplit("/", 1)[-1] for it in offset_page["items"]],
                             ["7000000000000000003", "7000000000000000004"])
            self.assertEqual(offset_page["offset"], 2)
            self.assertTrue(calls_after_third)


        self.assertEqual(len(meta_calls), 4)

    def test_bilibili_space_playlist_page_paginates_and_reports_meta(self):
        def vlist(start, count):
            return [{"bvid": "BV%010d" % i, "title": "视频 %d" % i,
                     "length": "%d:%02d" % (i // 60, i % 60)} for i in range(start, start + count)]

        page_calls = []

        def fake_page(mid, pn, ps, mixin, cookie=""):
            page_calls.append(pn)
            if pn == 1:
                return {"code": 0, "data": {"page": {"count": 45}, "list": {"vlist": vlist(1, 30)}}}
            return {"code": 0, "data": {"page": {"count": 45}, "list": {"vlist": vlist(31, 15)}}}

        meta_calls = []

        def fake_meta(mid):
            meta_calls.append(mid)
            return {"title": "UP 主", "avatar": "https://i0.hdslb.com/face.jpg"}

        url = "https://space.bilibili.com/8047632/video"
        with patched(vsp, _bili_wbi_mixin=lambda: "m" * 32, _bili_space_cookie=lambda: "",
                     _bili_space_page=fake_page, _bili_space_meta=fake_meta,
                     time=type("T", (), {"sleep": staticmethod(lambda *_: None),
                                         "time": staticmethod(time.time)})):
            first = vsp.playlist_page(url, limit=25)
            self.assertEqual(len(first["items"]), 25)
            self.assertEqual(first["items"][0]["duration"], 1)
            self.assertEqual(first["items"][1]["duration"], 2)
            self.assertTrue(first["hasMore"])
            self.assertEqual(first["channel"]["title"], "UP 主")
            self.assertEqual(first["channel"]["avatar"], "https://i0.hdslb.com/face.jpg")
            self.assertEqual(first["channel"]["total"], 45)
            self.assertEqual(page_calls, [1])

            nxt = first["nextCursor"]
            page_calls.clear()
            second = vsp.playlist_page(url, limit=25, offset=25, cursor=nxt)
            self.assertEqual(second["offset"], 25)
            self.assertEqual(len(second["items"]), 20)
            self.assertEqual(second["items"][0]["url"], "https://www.bilibili.com/video/BV0000000026")
            self.assertFalse(second["hasMore"])
            self.assertEqual(second["nextCursor"], "")
            self.assertEqual(page_calls, [1, 2])

            page_calls.clear()
            third = vsp.playlist_page(url, limit=10, offset=30)
            self.assertEqual(third["items"][0]["url"], "https://www.bilibili.com/video/BV0000000031")
            self.assertEqual(len(third["items"]), 10)
            self.assertTrue(third["hasMore"])
            self.assertEqual(page_calls, [2])
        self.assertEqual(meta_calls, ["8047632", "8047632", "8047632"])

    def test_channel_meta_caches_and_degrades_safely(self):
        bili_calls = []

        def fake_bili_api(path, **params):
            bili_calls.append((path, params))
            return {"code": 0, "data": {"follower": 12,
                                        "card": {"name": "UP 名", "face": "//i0.hdslb.com/f.jpg"}}}

        with patched(vsp, _bili_api=fake_bili_api):
            first = vsp._bili_space_meta("12345")
            second = vsp._bili_space_meta("12345")
        self.assertEqual(first["title"], "UP 名")
        self.assertEqual(first["avatar"], "https://i0.hdslb.com/f.jpg")
        self.assertEqual(second["title"], "UP 名")
        self.assertEqual(len(bili_calls), 1)
        self.assertEqual(bili_calls[0][1], {"mid": "12345"})

        def broken_bili_api(path, **params):
            raise Exception("风控")

        with patched(vsp, _bili_api=broken_bili_api):
            empty = vsp._bili_space_meta("999")
        self.assertEqual(empty["title"], "")
        self.assertEqual(empty["avatar"], "")

        dy_calls = []

        class _Resp:
            def __init__(self, body):
                self._body = body

            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

            def read(self, n=-1):
                return self._body

            def geturl(self):
                return "https://www.douyin.com/user/X"

        def fake_http(url, jar=None, extra=None, read_limit=None):
            dy_calls.append(url)
            body = ('{"nickname":"抖音昵称","avatar_thumb":{"url_list":["https://p3.douyinpic.com/a.jpg"]}}')
            return 200, body.encode("utf-8"), {}

        with patched(vsp, _douyin_http=fake_http, _douyin_imported_cookies=lambda: {}):
            first = vsp._douyin_user_meta("SECMETA")
            second = vsp._douyin_user_meta("SECMETA")
        self.assertEqual(first["title"], "抖音昵称")
        self.assertEqual(first["avatar"], "https://p3.douyinpic.com/a.jpg")
        self.assertEqual(second["uploader"], "抖音昵称")
        self.assertEqual(len(dy_calls), 1)

        def broken_http(*a, **kw):
            raise Exception("网络失败")

        with patched(vsp, _douyin_http=broken_http, _douyin_imported_cookies=lambda: {}):
            empty = vsp._douyin_user_meta("SECBROKEN")
        self.assertEqual(empty["title"], "")
        self.assertEqual(empty["avatar"], "")

    def test_multi_page_video_slices_pages_and_channel(self):
        pages = [{"page": i, "cid": 100 + i, "part": "第%d段" % i, "duration": 60 + i}
                 for i in range(1, 6)]

        def fake_api(path, **params):
            if path == "/x/web-interface/view":
                return {"code": 0, "data": {
                    "bvid": "BV1xx411c7mD", "title": "多P视频", "pages": pages,
                    "owner": {"name": "作者", "face": "//i0.hdslb.com/a.jpg"},
                }}
            raise AssertionError(path)

        with patched(vsp, _bili_api=fake_api):
            page1 = vsp.playlist_page("https://www.bilibili.com/video/BV1xx411c7mD", limit=2, offset=0)
            self.assertEqual([it["url"].rsplit("p=", 1)[-1] for it in page1["items"]], ["1", "2"])
            self.assertEqual(page1["items"][0]["duration"], 61)
            self.assertEqual(page1["channel"]["title"], "多P视频")
            self.assertEqual(page1["channel"]["uploader"], "作者")
            self.assertEqual(page1["channel"]["avatar"], "https://i0.hdslb.com/a.jpg")
            self.assertEqual(page1["channel"]["total"], 5)
            self.assertTrue(page1["hasMore"])

            page2 = vsp.playlist_page("https://www.bilibili.com/video/BV1xx411c7mD",
                                      limit=2, offset=2, cursor=page1["nextCursor"])
            self.assertEqual([it["url"].rsplit("p=", 1)[-1] for it in page2["items"]], ["3", "4"])
            self.assertEqual(page2["offset"], 2)
            self.assertTrue(page2["hasMore"])
            page3 = vsp.playlist_page("https://www.bilibili.com/video/BV1xx411c7mD",
                                      limit=2, offset=4, cursor=page2["nextCursor"])
            self.assertEqual([it["url"].rsplit("p=", 1)[-1] for it in page3["items"]], ["5"])
            self.assertFalse(page3["hasMore"])

    def test_generic_playlist_page_cursor_and_duration(self):
        payload = {
            "title": "我的频道", "uploader": "频道主", "playlist_count": 5,
            "entries": [
                {"url": "https://example.com/v%d" % i, "title": "视频 %d" % i, "duration": 10 * i}
                for i in range(1, 6)
            ],
        }
        orig = vsp.yt_dlp.YoutubeDL
        vsp.yt_dlp.YoutubeDL = lambda opts: _FakeYDL(opts, payload)
        try:
            first = vsp.playlist_page("https://www.youtube.com/@foo/videos", limit=2)
            self.assertEqual([it["url"] for it in first["items"]],
                             ["https://example.com/v1", "https://example.com/v2"])
            self.assertEqual(first["items"][1]["duration"], 20)
            self.assertTrue(first["hasMore"])
            self.assertEqual(first["channel"]["title"], "我的频道")
            self.assertEqual(first["channel"]["uploader"], "频道主")
            self.assertEqual(first["channel"]["total"], 5)
            second = vsp.playlist_page("https://www.youtube.com/@foo/videos", limit=2,
                                       offset=2, cursor=first["nextCursor"])
            self.assertEqual([it["url"] for it in second["items"]],
                             ["https://example.com/v3", "https://example.com/v4"])
            third = vsp.playlist_page("https://www.youtube.com/@foo/videos", limit=2,
                                      offset=4, cursor=second["nextCursor"])
            self.assertEqual([it["url"] for it in third["items"]], ["https://example.com/v5"])
            self.assertFalse(third["hasMore"])
        finally:
            vsp.yt_dlp.YoutubeDL = orig

    def test_playlist_page_json_shape(self):
        with patched(vsp, playlist_page=lambda url, limit, offset, cursor, include_channel=True: {
            "items": [{"url": "https://example.com/a", "title": "A", "source": "playlist", "duration": 3}],
            "count": 1, "offset": int(offset), "limit": int(limit), "hasMore": False,
            "channel": {"title": "T", "source": "playlist"}, "nextCursor": "",
        }):
            data = json.loads(vsp.playlist_page_json("https://example.com/list", 10, 20, ""))
        self.assertEqual(data["count"], 1)
        self.assertEqual(data["offset"], 20)
        self.assertIn("channel", data)


class DanmakuJsonTests(unittest.TestCase):
    XML = (
        '<i><d p="1.5,1,25,16777215,1700000000,0,abc,0">第一条 &lt;弹幕&gt;</d>'
        '<d p="0.2,5,25,16711680,1700000001,0,def,0">第二条</d></i>'
    )

    def test_danmaku_events_parses_and_sorts(self):
        events = vsp.danmaku_events(self.XML)
        self.assertEqual([e["text"] for e in events], ["第二条", "第一条 <弹幕>"])
        self.assertEqual(events[0]["time"], 0.2)
        self.assertEqual(events[0]["color"], 0xFF0000)
        self.assertEqual(events[1]["mode"], 1)
        self.assertEqual(events[1]["color"], 0xFFFFFF)

    def test_bilibili_danmaku_json(self):
        with patched(vsp, _bili_cid_for=lambda url: ("BV1xx411c7mD", 123, "标题", [], 1),
                     _bili_danmaku_xml=lambda cid: self.XML):
            data = json.loads(vsp.bilibili_danmaku_json("https://www.bilibili.com/video/BV1xx411c7mD"))
        self.assertEqual(data["cid"], 123)
        self.assertEqual(data["count"], 2)
        self.assertEqual(data["title"], "标题")
        self.assertEqual(data["items"][1]["text"], "第一条 <弹幕>")

    def test_bilibili_danmaku_json_empty(self):
        with patched(vsp, _bili_cid_for=lambda url: ("BV1xx411c7mD", 123, "标题", [], 1),
                     _bili_danmaku_xml=lambda cid: "<i></i>"):
            with self.assertRaises(Exception) as ctx:
                vsp.bilibili_danmaku_json("https://www.bilibili.com/video/BV1xx411c7mD")
        self.assertIn("没有可下载的弹幕", str(ctx.exception))


class PostprocessTests(unittest.TestCase):
    def setUp(self):
        self.base = tempfile.mkdtemp(prefix="vsp_post_")

    def tearDown(self):
        shutil.rmtree(self.base, ignore_errors=True)

    def test_archive_nfo_m3u_and_cleanup_without_ffmpeg(self):
        save_dir = os.path.join(self.base, "save")
        os.makedirs(os.path.join(save_dir, "sub"))
        src = os.path.join(save_dir, "sub", "clip.mp4")
        with open(src, "wb") as f:
            f.write(b"video-data")
        stale = os.path.join(save_dir, "old.part")
        fresh = os.path.join(save_dir, "new.part")
        with open(stale, "wb") as f:
            f.write(b"x")
        with open(fresh, "wb") as f:
            f.write(b"y")
        old = time.time() - 48 * 3600
        os.utime(stale, (old, old))
        archive_dir = os.path.join(self.base, "archive")

        result = json.loads(vsp.postprocess_media(src, save_dir, {
            "archiveDir": archive_dir,
            "convertAudio": True,
            "extractCover": True,
            "writeNfo": True,
            "writeM3u": True,
            "cleanupTemp": True,
        }, {"title": "标题 & <测试>", "url": "https://example.com/v", "uploader": "UP",
            "source": "bilibili", "duration": 65}))
        self.assertTrue(result["ok"], result)
        self.assertTrue(result["archived"])
        final = os.path.join(archive_dir, "sub", "clip.mp4")
        self.assertEqual(os.path.abspath(result["finalPath"]), os.path.abspath(final))
        self.assertTrue(os.path.isfile(final))
        self.assertFalse(os.path.exists(src))
        self.assertIn("archive", result["actions"])
        self.assertTrue(os.path.isfile(result["nfoPath"]))
        with open(result["nfoPath"], "r", encoding="utf-8") as f:
            nfo = f.read()
        self.assertIn("标题 &amp; &lt;测试&gt;", nfo)
        self.assertIn("<originalurl>https://example.com/v</originalurl>", nfo)
        self.assertIn("<duration>65</duration>", nfo)
        self.assertTrue(os.path.isfile(result["m3uPath"]))
        with open(result["m3uPath"], "r", encoding="utf-8") as f:
            m3u = f.read()
        self.assertTrue(m3u.startswith("#EXTM3U"))
        self.assertIn("#EXTINF:65,标题 & <测试>", m3u)
        self.assertIn(os.path.abspath(final), m3u)
        self.assertFalse(os.path.exists(stale))
        self.assertTrue(os.path.exists(fresh))
        self.assertTrue(any("未找到 ffmpeg" in n for n in result["notes"]))


        with patched(vsp, _ffmpeg_exe=lambda: ""):
            again = json.loads(vsp.postprocess_media(final, save_dir, {"writeM3u": True},
                                                     {"title": "标题 & <测试>", "duration": 65}))
        with open(again["m3uPath"], "r", encoding="utf-8") as f:
            lines = [ln for ln in f.read().splitlines() if ln.strip()]
        self.assertEqual(sum(1 for ln in lines if ln.endswith("clip.mp4")), 1)

    def test_convert_audio_and_extract_cover_with_ffmpeg_hook(self):
        save_dir = os.path.join(self.base, "save2")
        os.makedirs(save_dir)
        src = os.path.join(save_dir, "movie.mp4")
        with open(src, "wb") as f:
            f.write(b"video-data")
        calls = []

        def fake_ffmpeg(args, timeout=1800):
            calls.append(list(args))
            out = args[-1]
            with open(out, "wb") as f:
                f.write(b"generated")
            return True, ""

        with patched(vsp, _ffmpeg_exe=lambda: "ffmpeg", _run_ffmpeg=fake_ffmpeg):
            result = json.loads(vsp.postprocess_media(src, save_dir, {
                "convertAudio": True, "extractCover": True,
            }, {"title": "Movie"}))
        self.assertTrue(result["ok"])
        self.assertIn("audio", result["actions"])
        self.assertIn("cover", result["actions"])
        self.assertTrue(result["audioPath"].endswith(".mp3"))
        self.assertTrue(os.path.isfile(result["audioPath"]))
        self.assertTrue(result["coverPath"].endswith(".cover.jpg"))
        self.assertTrue(os.path.isfile(result["coverPath"]))
        self.assertEqual(len(calls), 2)
        self.assertIn("libmp3lame", calls[0])
        self.assertIn("-frames:v", calls[1])

    def test_postprocess_missing_file(self):
        result = json.loads(vsp.postprocess_media(os.path.join(self.base, "nope.mp4")))
        self.assertFalse(result["ok"])
        self.assertIn("文件不存在", result["error"])

    def test_run_postprocess_existing_scans_download_dir(self):
        save_dir = os.path.join(self.base, "existing")
        os.makedirs(os.path.join(save_dir, "nested"))
        for rel in ("a.mp4", "nested/b.mkv"):
            with open(os.path.join(save_dir, rel), "wb") as f:
                f.write(b"x")
        with open(os.path.join(save_dir, "note.txt"), "w", encoding="utf-8") as f:
            f.write("skip")
        out = json.loads(vsp.run_postprocess_existing({
            "saveDir": save_dir,
            "options": {"writeNfo": True, "writeM3u": True, "convertAudio": False},
        }))
        self.assertTrue(out["ok"], out)
        self.assertEqual(out["total"], 2)
        self.assertEqual(out["processed"], 2)
        self.assertEqual(out["failed"], 0)
        self.assertTrue(os.path.isfile(os.path.join(save_dir, "a.nfo")))
        self.assertTrue(os.path.isfile(os.path.join(save_dir, "nested", "b.nfo")))
        m3u = os.path.join(save_dir, "播放列表.m3u")
        self.assertTrue(os.path.isfile(m3u))
        with open(m3u, "r", encoding="utf-8") as f:
            content = f.read()
        self.assertIn("a.mp4", content)
        self.assertIn("b.mkv", content)

        bad = json.loads(vsp.run_postprocess_existing({
            "saveDir": save_dir,
            "options": {"writeNfo": False},
        }))
        self.assertFalse(bad["ok"])
        missing = json.loads(vsp.run_postprocess_existing({
            "saveDir": os.path.join(self.base, "no_such_dir"),
            "options": {"writeNfo": True},
        }))
        self.assertFalse(missing["ok"])


class SubscriptionFilterTests(unittest.TestCase):
    def setUp(self):
        self.base = tempfile.mkdtemp(prefix="vsp_subfilter_")
        self.state_dir = os.path.join(self.base, "state")
        self.download_dir = os.path.join(self.base, "download")
        os.makedirs(self.state_dir)
        os.makedirs(self.download_dir)
        self.real_state = vsp._state_dir
        vsp.set_state_dir(self.state_dir)

    def tearDown(self):
        vsp.set_state_dir(self.real_state or "")
        shutil.rmtree(self.base, ignore_errors=True)

    def test_upsert_normalizes_filter_fields_and_preserves_on_update(self):
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/@foo/videos",
            "includeKeywords": "教程， 实战, 教程",
            "excludeKeywords": ["广告", "promo"],
            "minDurationSec": 120,
            "maxDurationSec": 3600,
            "skipShorts": "true",
            "skipLiveReplay": True,
            "maxPerRun": 999,
            "nameTemplate": "{uploader}/{title}",
            "nowMs": 1000,
        }))
        self.assertEqual(sub["includeKeywords"], ["教程", "实战"])
        self.assertEqual(sub["excludeKeywords"], ["广告", "promo"])
        self.assertEqual(sub["minDurationSec"], 120)
        self.assertEqual(sub["maxDurationSec"], 3600)
        self.assertTrue(sub["skipShorts"])
        self.assertTrue(sub["skipLiveReplay"])
        self.assertEqual(sub["maxPerRun"], 200)
        self.assertEqual(sub["nameTemplate"], "{uploader}/{title}")

        updated = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/@foo/videos",
            "kind": "audio",
            "nowMs": 2000,
        }))
        self.assertEqual(updated["kind"], "audio")
        self.assertEqual(updated["includeKeywords"], ["教程", "实战"])
        self.assertEqual(updated["maxPerRun"], 200)
        self.assertEqual(updated["nameTemplate"], "{uploader}/{title}")

        changed = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/@foo/videos",
            "excludeKeywords": "广告",
            "maxPerRun": 0,
            "nowMs": 3000,
        }))
        self.assertEqual(changed["excludeKeywords"], ["广告"])
        self.assertEqual(changed["maxPerRun"], 50)

    def test_subscription_filters_and_max_per_run(self):
        now = 100_000_000
        sub = json.loads(vsp.upsert_subscription({
            "url": "https://www.youtube.com/@foo/videos",
            "title": "测试频道",
            "includeKeywords": "教程",
            "excludeKeywords": "广告",
            "minDurationSec": 60,
            "maxDurationSec": 1200,
            "skipShorts": True,
            "skipLiveReplay": True,
            "maxPerRun": 2,
            "nameTemplate": "{uploader}/{title}",
            "runNow": True,
            "nowMs": now,
        }))
        items = [
            {"url": "https://www.youtube.com/watch?v=inc1", "title": "教程 入门", "duration": 300},
            {"url": "https://www.youtube.com/shorts/abc", "title": "教程 Shorts", "duration": 300},
            {"url": "https://www.youtube.com/watch?v=ad1", "title": "教程 广告", "duration": 300},
            {"url": "https://www.youtube.com/watch?v=short1", "title": "教程 太短", "duration": 30},
            {"url": "https://www.youtube.com/watch?v=long1", "title": "教程 太长", "duration": 5000},
            {"url": "https://www.youtube.com/watch?v=live1", "title": "教程 直播回放", "duration": 300},
            {"url": "https://www.youtube.com/watch?v=inc2", "title": "教程 进阶", "duration": 400},
            {"url": "https://www.youtube.com/watch?v=inc3", "title": "教程 高级", "duration": 500},
            {"url": "https://www.youtube.com/watch?v=inc4", "title": "其他 无关", "duration": 300},
        ]

        def fake_fetch(url, limit):
            return items

        out = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, now_ms=now, fetch_playlist=fake_fetch))
        self.assertEqual(len(out["jobs"]), 2)
        self.assertEqual([j["url"] for j in out["jobs"]],
                         ["https://www.youtube.com/watch?v=inc1", "https://www.youtube.com/watch?v=inc2"])
        self.assertEqual(out["jobs"][0]["nameTemplate"], "{uploader}/{title}")
        self.assertEqual(out["jobs"][0]["uploader"], "测试频道")
        result = out["results"][0]
        self.assertEqual(result["added"], 2)
        self.assertEqual(result["filtered"], 5)
        updated = json.loads(vsp.get_subscriptions())[0]
        self.assertEqual(updated["seenUrls"],
                         ["https://www.youtube.com/watch?v=inc1", "https://www.youtube.com/watch?v=inc2"])


        out2 = json.loads(vsp.collect_due_jobs(
            default_dir=self.download_dir, force_sub_id=sub["id"],
            now_ms=now + 1000, fetch_playlist=fake_fetch))
        self.assertEqual([j["url"] for j in out2["jobs"]], [
            "https://www.youtube.com/watch?v=inc1",
            "https://www.youtube.com/watch?v=inc2",
            "https://www.youtube.com/watch?v=inc3",
        ])
        self.assertEqual(out2["results"][0]["added"], 1)
        self.assertEqual(out2["results"][0]["status"], "ok")
        updated = json.loads(vsp.get_subscriptions())[0]
        self.assertEqual(len(updated["seenUrls"]), 3)

        self.assertNotIn("https://www.youtube.com/shorts/abc", updated["seenUrls"])
        self.assertNotIn("https://www.youtube.com/watch?v=ad1", updated["seenUrls"])

    def test_filters_allow_live_flag_and_blocked_subject_untouched(self):
        self.assertTrue(vsp._subscription_item_allowed({}, {"url": "https://x/1", "title": "任意"}))
        self.assertTrue(vsp._subscription_item_allowed(
            {"skipLiveReplay": True}, {"url": "https://x/1", "title": "正常视频", "duration": 60}))
        self.assertFalse(vsp._subscription_item_allowed(
            {"skipLiveReplay": True}, {"url": "https://x/1", "title": "录像", "liveReplay": True}))
        self.assertFalse(vsp._subscription_item_allowed(
            {"skipShorts": True}, {"url": "https://x/1", "title": "#Shorts 短视频"}))
        self.assertTrue(vsp._subscription_item_allowed(
            {"minDurationSec": 60}, {"url": "https://x/1", "title": "a", "duration": 60}))
        self.assertFalse(vsp._subscription_item_allowed(
            {"minDurationSec": 60}, {"url": "https://x/1", "title": "a", "duration": 0}))


class PreviewChaptersAndAudioTracksTests(unittest.TestCase):
    def test_normalize_chapters_and_language(self):
        info = {
            "title": "video", "id": "v1",
            "formats": [
                {"format_id": "137", "ext": "mp4", "vcodec": "avc1", "acodec": "none",
                 "height": 1080, "url": "https://cdn/v.mp4"},
                {"format_id": "140-ja", "ext": "m4a", "vcodec": "none", "acodec": "mp4a",
                 "language": "ja", "format_note": "Japanese", "abr": 128,
                 "url": "https://cdn/ja.m4a"},
            ],
            "chapters": [
                {"start_time": 0, "end_time": 65.2, "title": "Intro"},
                {"start_time": 65.2, "end_time": 180, "title": "Main"},
                {"start_time": 200, "end_time": 200, "title": ""},
            ],
        }
        data = vsp.normalize(info)
        self.assertEqual([c["title"] for c in data["chapters"]], ["Intro", "Main", "章节 3"])
        self.assertEqual(data["chapters"][0]["start"], 0)
        self.assertEqual(data["chapters"][0]["end"], 65)
        self.assertEqual(data["audios"][0]["language"], "ja")

    def test_preview_info_audio_track_selection_and_chapters(self):
        payload = {
            "title": "multi", "id": "m1",
            "chapters": [{"start_time": 0, "end_time": 30, "title": "A"}],
            "formats": [
                {"format_id": "137", "ext": "mp4", "vcodec": "avc1", "acodec": "none",
                 "height": 1080, "url": "https://cdn/v.mp4"},
                {"format_id": "140-en", "ext": "m4a", "vcodec": "none", "acodec": "mp4a",
                 "format_note": "English", "language": "en", "abr": 256,
                 "url": "https://cdn/en.m4a"},
                {"format_id": "140-ja", "ext": "m4a", "vcodec": "none", "acodec": "mp4a",
                 "format_note": "Japanese", "language": "ja", "abr": 128,
                 "url": "https://cdn/ja.m4a"},
            ],
        }
        with patched(vsp, yt_dlp=type("Y", (), {"YoutubeDL": lambda opts: _FakeYDL(opts, payload)})):
            data = json.loads(vsp.get_preview_info("https://example.com/v", "137", "", False, "140-ja"))
            self.assertEqual(data["url"], "https://cdn/v.mp4")
            self.assertEqual(data["audioUrl"], "https://cdn/ja.m4a")
            self.assertEqual([c["title"] for c in data["chapters"]], ["A"])
            self.assertEqual([t["formatId"] for t in data["audioTracks"]], ["140-en", "140-ja"])
            bad = json.loads(vsp.get_preview_info("https://example.com/v", "137", "", False, "missing"))
            self.assertTrue(bad["error"])
            self.assertEqual(bad["chapters"][0]["title"], "A")

            default = json.loads(vsp.get_preview_info("https://example.com/v", "137"))
            self.assertEqual(default["audioUrl"], "https://cdn/en.m4a")


class FastHlsAesTests(unittest.TestCase):
    def test_fast_aes_backend_matches_reference(self):
        try:
            from yt_dlp.aes import aes_cbc_encrypt_bytes
        except Exception:
            self.skipTest("yt-dlp aes unavailable")
        fast = vsp._build_fast_aes()
        if fast is None:
            self.skipTest("no native AES backend")
        key = os.urandom(16)
        iv = os.urandom(16)
        plain = os.urandom(4096)
        ct = aes_cbc_encrypt_bytes(plain, key, iv)
        self.assertEqual(fast(ct, key, iv), plain)

    def test_hls_decrypt_uses_fast_backend_and_unpads(self):
        from yt_dlp.aes import aes_cbc_decrypt_bytes, aes_cbc_encrypt_bytes
        key = b"0123456789abcdef"
        iv = b"fedcba9876543210"
        plain = b"hls-segment" * 7
        pad = 16 - (len(plain) % 16)
        ct = aes_cbc_encrypt_bytes(plain + bytes([pad]) * pad, key, iv)
        seg = {"key": {"method": "AES-128", "key": key, "iv": iv}, "seq": 3}
        seen = []

        def fake_fast(data, k, i):
            seen.append((len(data), len(k), len(i)))
            return aes_cbc_decrypt_bytes(data, k, i)

        with patched(vsp, _fast_aes_decrypt=fake_fast):
            out = vsp._hls_decrypt(ct, seg, 123456, "")
        self.assertEqual(out, plain)
        self.assertEqual(seen, [(len(ct), 16, 16)])


class AiEnhancementTests(unittest.TestCase):
    def setUp(self):
        self.base = tempfile.mkdtemp(prefix="vsp_ai_")
        self.state_dir = os.path.join(self.base, "state")
        os.makedirs(self.state_dir)
        self.real_state = vsp._state_dir
        vsp.set_state_dir(self.state_dir)
        self.cfg = {
            "baseUrl": "https://ai.example.com/v1",
            "apiKey": "test-key",
            "chatModel": "chat-1",
            "transcribeModel": "asr-1",
        }
        with vsp._ai_cancel_lock:
            vsp._ai_cancelled.clear()
            vsp._ai_active_ids.clear()

    def tearDown(self):
        vsp.clear_ai_cache()
        with vsp._ai_cancel_lock:
            vsp._ai_cancelled.clear()
            vsp._ai_active_ids.clear()
        vsp.set_state_dir(self.real_state or "")
        shutil.rmtree(self.base, ignore_errors=True)

    def _srt(self, count):
        blocks = []
        for i in range(count):
            start = i * 2
            blocks.append("%d\n00:00:%02d,000 --> 00:00:%02d,000\nLine %d\n" % (
                i + 1, start, start + 1, i + 1))
        return "\n".join(blocks)

    def test_ai_translate_cache_key_and_artifact_resave(self):
        srt = self._srt(2)
        calls = []

        def fake_chat(cfg, messages, temperature=0.2, timeout=180):
            calls.append((cfg.get("chatModel"), messages[1]["content"]))
            items = json.loads(messages[1]["content"])
            return json.dumps([
                {"i": item["i"], "text": "T:" + item["text"]}
                for item in items
            ], ensure_ascii=False)

        out1 = os.path.join(self.base, "out1.srt")
        out2 = os.path.join(self.base, "out2.srt")
        out3 = os.path.join(self.base, "out3.srt")
        out4 = os.path.join(self.base, "out4.srt")
        cfg = self.cfg
        with patched(vsp, _ai_read_config_raw=lambda: dict(cfg), _ai_chat=fake_chat):
            first = json.loads(vsp.ai_operation({
                "action": "translate", "srt": srt, "targetLang": "en",
                "title": "翻译", "outputPath": out1, "requestId": "req-1",
            }))
            self.assertTrue(first["ok"])
            self.assertFalse(first.get("cached", False))
            self.assertEqual(first["cues"], 2)
            self.assertEqual(first["requestId"], "req-1")
            self.assertIn("T:Line 1", first["srt"])
            self.assertEqual(first["savedPath"], os.path.abspath(out1))
            self.assertTrue(os.path.isfile(out1))
            self.assertEqual(len(calls), 1)
            cache_file = os.path.join(self.state_dir, "vsp_ai_cache.json")
            self.assertTrue(os.path.isfile(cache_file))
            with open(cache_file, "r", encoding="utf-8") as f:
                cache_data = json.load(f)
            self.assertEqual(cache_data["version"], 1)
            self.assertEqual(len(cache_data["entries"]), 1)

            second = json.loads(vsp.ai_operation({
                "action": "translate", "srt": srt, "targetLang": "en",
                "title": "翻译", "outputPath": out2, "requestId": "req-2",
            }))
            self.assertTrue(second["ok"])
            self.assertTrue(second["cached"])
            self.assertEqual(second["srt"], first["srt"])
            self.assertEqual(second["cues"], 2)
            self.assertEqual(second["requestId"], "req-2")
            self.assertEqual(len(calls), 1)
            self.assertEqual(second["savedPath"], os.path.abspath(out2))
            with open(out2, "r", encoding="utf-8") as f:
                self.assertEqual(f.read(), first["srt"])


            third = json.loads(vsp.ai_operation({
                "action": "translate", "srt": srt, "targetLang": "ja",
                "title": "翻译", "outputPath": out3,
            }))
            self.assertTrue(third["ok"])
            self.assertFalse(third.get("cached", False))
            self.assertEqual(len(calls), 2)


            cfg["chatModel"] = "chat-2"
            fourth = json.loads(vsp.ai_operation({
                "action": "translate", "srt": srt, "targetLang": "en",
                "title": "翻译", "outputPath": out4,
            }))
            self.assertTrue(fourth["ok"])
            self.assertFalse(fourth.get("cached", False))
            self.assertEqual(len(calls), 3)
            self.assertEqual(calls[-1][0], "chat-2")

    def test_ai_summarize_cache_and_segmented_synthesis(self):
        transcript = "\n".join(
            ("第%d段 " % (i + 1)) + ("内容" * 25000) for i in range(3))
        self.assertGreater(len(transcript), 120000)
        calls = []

        def fake_chat(cfg, messages, temperature=0.2, timeout=180):
            sys_prompt = messages[0]["content"]
            user_prompt = messages[1]["content"]
            calls.append((sys_prompt, len(user_prompt)))
            if "这是第" in sys_prompt:
                marker = sys_prompt.split("这是第 ", 1)[1]
                num = int(marker.split("/", 1)[0])
                return json.dumps({
                    "summary": "片段摘要%d" % num,
                    "keyPoints": ["要点%dA" % num, "要点%dB" % num],
                    "chapters": [{"start": num * 60, "title": "章节%d" % num}],
                    "tags": ["标签%d" % num, "共享"],
                }, ensure_ascii=False)
            return json.dumps({
                "summary": "最终摘要",
                "keyPoints": [], "chapters": [], "tags": [],
            }, ensure_ascii=False)

        out1 = os.path.join(self.base, "summary1.md")
        out2 = os.path.join(self.base, "summary2.md")
        out3 = os.path.join(self.base, "summary3.md")
        cfg = self.cfg
        with patched(vsp, _ai_read_config_raw=lambda: dict(cfg), _ai_chat=fake_chat):
            first = json.loads(vsp.ai_operation({
                "action": "summarize", "transcript": transcript,
                "language": "zh-CN", "title": "长视频",
                "outputPath": out1, "requestId": "sum-1",
            }))
            self.assertTrue(first["ok"])
            self.assertFalse(first.get("cached", False))
            self.assertEqual(first["summary"], "最终摘要")
            self.assertEqual(first["segments"], 3)
            self.assertEqual(first["keyPoints"], [
                "要点1A", "要点1B", "要点2A", "要点2B",
                "要点3A", "要点3B",
            ])
            self.assertEqual([c["title"] for c in first["chapters"]],
                             ["章节1", "章节2", "章节3"])
            self.assertEqual([c["start"] for c in first["chapters"]],
                             [60, 120, 180])
            self.assertEqual(first["chapters"][0]["end"], 120)
            self.assertEqual(first["chapters"][1]["end"], 180)
            self.assertEqual(first["chapters"][2]["end"], 0)
            self.assertEqual(first["tags"], ["标签1", "共享", "标签2", "标签3"])
            self.assertEqual(len(calls), 4)
            self.assertIn("这是第 1/3 段", calls[0][0])
            self.assertIn("这是第 3/3 段", calls[2][0])
            self.assertIn("视频内容分析助手", calls[3][0])
            self.assertEqual(first["requestId"], "sum-1")
            self.assertEqual(first["savedPath"], os.path.abspath(out1))
            with open(out1, "r", encoding="utf-8") as f:
                md = f.read()
            self.assertIn("# 长视频", md)
            self.assertIn("最终摘要", md)
            self.assertTrue(first["markdown"].startswith("# 长视频"))

            second = json.loads(vsp.ai_operation({
                "action": "summarize", "transcript": transcript,
                "language": "zh-CN", "title": "长视频二次",
                "outputPath": out2, "requestId": "sum-2",
            }))
            self.assertTrue(second["ok"])
            self.assertTrue(second["cached"])
            self.assertEqual(second["segments"], 3)
            self.assertEqual(second["summary"], "最终摘要")
            self.assertEqual(second["keyPoints"], first["keyPoints"])
            self.assertEqual(second["chapters"], first["chapters"])
            self.assertEqual(second["tags"], first["tags"])
            self.assertEqual(second["requestId"], "sum-2")
            self.assertEqual(second["savedPath"], os.path.abspath(out2))
            self.assertTrue(os.path.isfile(out2))
            self.assertEqual(len(calls), 4)


            third = json.loads(vsp.ai_operation({
                "action": "summarize", "transcript": transcript,
                "language": "en", "title": "English",
                "outputPath": out3,
            }))
            self.assertTrue(third["ok"])
            self.assertFalse(third.get("cached", False))
            self.assertEqual(third["segments"], 3)
            self.assertEqual(len(calls), 8)

    def test_ai_cancel_translation_between_batches_and_cleanup(self):
        srt = self._srt(30)
        calls = []
        request_id = "cancel-translate"

        def fake_chat(cfg, messages, temperature=0.2, timeout=180):
            calls.append(1)
            if len(calls) == 1:
                self.assertEqual(vsp.cancel_ai_operation(request_id), "ok")
            items = json.loads(messages[1]["content"])
            return json.dumps([
                {"i": item["i"], "text": "译:" + item["text"]}
                for item in items
            ], ensure_ascii=False)

        out = os.path.join(self.base, "cancelled.srt")
        with patched(vsp, _ai_read_config_raw=lambda: dict(self.cfg),
                     _ai_chat=fake_chat):
            result = json.loads(vsp.ai_operation({
                "action": "translate", "srt": srt, "targetLang": "en",
                "outputPath": out, "requestId": request_id,
            }))
        self.assertFalse(result["ok"])
        self.assertTrue(result["cancelled"])
        self.assertEqual(result["error"], "已取消")
        self.assertEqual(result["action"], "translate")
        self.assertEqual(result["requestId"], request_id)
        self.assertEqual(len(calls), 1)
        self.assertFalse(os.path.exists(out))
        self.assertEqual(vsp._ai_cache_load(), {})
        with vsp._ai_cancel_lock:
            self.assertNotIn(request_id, vsp._ai_active_ids)
            self.assertNotIn(request_id, vsp._ai_cancelled)

    def test_ai_cancel_summary_between_segments_and_cleanup(self):
        transcript = "\n".join(
            ("段%d " % (i + 1)) + ("内容" * 25000) for i in range(3))
        calls = []
        request_id = "cancel-summary"

        def fake_chat(cfg, messages, temperature=0.2, timeout=180):
            calls.append(messages[0]["content"])
            if len(calls) == 1:
                self.assertEqual(vsp.cancel_ai_operation(request_id), "ok")
            return json.dumps({
                "summary": "不应写入缓存", "keyPoints": ["x"],
                "chapters": [], "tags": [],
            }, ensure_ascii=False)

        out = os.path.join(self.base, "cancelled-summary.md")
        with patched(vsp, _ai_read_config_raw=lambda: dict(self.cfg),
                     _ai_chat=fake_chat):
            result = json.loads(vsp.ai_operation({
                "action": "summarize", "transcript": transcript,
                "language": "zh-CN", "outputPath": out,
                "requestId": request_id,
            }))
        self.assertFalse(result["ok"])
        self.assertTrue(result["cancelled"])
        self.assertEqual(result["error"], "已取消")
        self.assertEqual(result["action"], "summarize")
        self.assertEqual(result["requestId"], request_id)
        self.assertEqual(len(calls), 1)
        self.assertFalse(os.path.exists(out))
        self.assertEqual(vsp._ai_cache_load(), {})
        with vsp._ai_cancel_lock:
            self.assertNotIn(request_id, vsp._ai_active_ids)
            self.assertNotIn(request_id, vsp._ai_cancelled)

    def test_ai_cache_stats_export_and_force_regenerate(self):
        calls = []

        def fake_chat(cfg, messages, temperature=0.2, timeout=180):
            calls.append(messages[1]["content"])
            return json.dumps({
                "summary": "摘要内容 %d" % len(calls),
                "keyPoints": ["要点一"],
                "chapters": [{"start": 90, "title": "第一章"}],
                "tags": ["标签"],
            }, ensure_ascii=False)

        out1 = os.path.join(self.base, "out1.md")
        cfg = self.cfg
        with patched(vsp, _ai_read_config_raw=lambda: dict(cfg), _ai_chat=fake_chat):
            first = json.loads(vsp.ai_operation({
                "action": "summarize", "transcript": "字幕文本内容",
                "language": "zh-CN", "title": "测试标题",
                "sourceUrl": "https://example.com/v/1",
                "exportFormats": "both", "outputPath": out1,
                "clickableChapters": True, "requestId": "exp-1",
            }))
            self.assertTrue(first["ok"])
            self.assertFalse(first.get("cached", False))
            self.assertEqual(len(calls), 1)
            files = {f["format"]: f for f in first.get("savedFiles", [])}
            self.assertEqual(set(files), {"md", "txt"})
            self.assertTrue(os.path.isfile(files["md"]["path"]))
            self.assertTrue(os.path.isfile(files["txt"]["path"]))
            with open(files["md"]["path"], "r", encoding="utf-8") as f:
                md = f.read()
            with open(files["txt"]["path"], "r", encoding="utf-8") as f:
                txt = f.read()
            self.assertIn("[01:30](https://example.com/v/1?t=90s)", md)
            self.assertIn("[01:30] 第一章", txt)
            self.assertIn("https://example.com/v/1", txt)

            stats = json.loads(vsp.get_ai_cache_stats())
            self.assertEqual(stats["count"], 1)
            self.assertGreater(stats["bytes"], 0)
            self.assertEqual(stats["entries"][0]["action"], "summarize")
            key = stats["entries"][0]["key"]


            second = json.loads(vsp.ai_operation({
                "action": "summarize", "transcript": "字幕文本内容",
                "language": "zh-CN", "title": "另一个标题",
                "outputDir": self.base,
            }))
            self.assertTrue(second["ok"])
            self.assertTrue(second["cached"])
            self.assertEqual(len(calls), 1)


            forced = json.loads(vsp.ai_operation({
                "action": "summarize", "transcript": "字幕文本内容",
                "language": "zh-CN", "title": "强制重新生成",
                "outputDir": self.base, "forceRegenerate": True,
            }))
            self.assertTrue(forced["ok"])
            self.assertFalse(forced.get("cached", False))
            self.assertEqual(forced["summary"], "摘要内容 2")
            self.assertEqual(len(calls), 2)
            self.assertEqual(json.loads(vsp.get_ai_cache_stats())["count"], 1)

            self.assertTrue(vsp.clear_ai_cache(key))
            self.assertEqual(json.loads(vsp.get_ai_cache_stats())["count"], 0)

    def test_ai_translate_bilingual_order_and_retry_failed_segments(self):
        srt = self._srt(30)
        calls = []
        state = {"fail_once": True}

        def fake_chat(cfg, messages, temperature=0.2, timeout=180):
            calls.append(len(calls) + 1)
            items = json.loads(messages[1]["content"])
            if state["fail_once"] and any(it["i"] >= 28 for it in items):
                state["fail_once"] = False
                raise Exception("第二段暂时失败")
            return json.dumps([
                {"i": item["i"], "text": "T:" + item["text"]}
                for item in items
            ], ensure_ascii=False)

        out = os.path.join(self.base, "bi.srt")
        cfg = self.cfg
        with patched(vsp, _ai_read_config_raw=lambda: dict(cfg), _ai_chat=fake_chat):
            partial = json.loads(vsp.ai_operation({
                "action": "translate", "srt": srt, "targetLang": "en",
                "bilingual": True, "bilingualOrder": "translation",
                "outputPath": out, "requestId": "tr-1",
            }))
            self.assertFalse(partial["ok"])
            self.assertTrue(partial.get("partial"))
            self.assertTrue(partial.get("resumable"))
            self.assertEqual(len(partial["failedSegments"]), 1)
            self.assertEqual(partial["completedSegments"], 28)
            self.assertEqual(partial["totalSegments"], 30)
            self.assertIn("T:Line 1\nLine 1", partial["partialSrt"])
            self.assertEqual(len(calls), 2)
            progress = json.loads(vsp.get_ai_progress("tr-1"))
            self.assertFalse(progress["active"])
            self.assertEqual(progress["failedBatches"], 1)

            retry = json.loads(vsp.ai_operation({
                "action": "translate", "srt": srt, "targetLang": "en",
                "bilingual": True, "bilingualOrder": "translation",
                "retryFailedOnly": True, "outputPath": out,
                "requestId": "tr-1",
            }))
            self.assertTrue(retry["ok"])
            self.assertEqual(retry["completedSegments"], 30)
            self.assertIn("T:Line 30\nLine 30", retry["srt"])
            self.assertIn("T:Line 1\nLine 1", retry["srt"])
            self.assertEqual(len(calls), 3)
            progress = json.loads(vsp.get_ai_progress("tr-1"))
            self.assertEqual(progress["percent"], 100)
            self.assertFalse(progress["active"])


            original_first = json.loads(vsp.ai_operation({
                "action": "translate", "srt": srt, "targetLang": "en",
                "bilingual": True, "bilingualOrder": "original",
                "outputDir": self.base,
            }))
            self.assertTrue(original_first["ok"])
            self.assertFalse(original_first.get("cached", False))
            self.assertIn("Line 30\nT:Line 30", original_first["srt"])
            self.assertEqual(len(calls), 5)

    def test_ai_summarize_retry_failed_segment_only(self):
        transcript = "\n".join(
            ("第%d段 " % (i + 1)) + ("内容" * 25000) for i in range(3))
        calls = []
        failed_once = {"done": False}

        def fake_chat(cfg, messages, temperature=0.2, timeout=180):
            sys_prompt = messages[0]["content"]
            calls.append(sys_prompt)
            if "这是第" in sys_prompt:
                num = int(sys_prompt.split("这是第 ", 1)[1].split("/", 1)[0])
                if num == 2 and not failed_once["done"]:
                    failed_once["done"] = True
                    raise Exception("第二段失败")
                return json.dumps({
                    "summary": "段%d" % num, "keyPoints": ["要点%d" % num],
                    "chapters": [{"start": num * 30, "title": "章%d" % num}],
                    "tags": ["标签"],
                }, ensure_ascii=False)
            return json.dumps({
                "summary": "完整摘要", "keyPoints": [], "chapters": [], "tags": [],
            }, ensure_ascii=False)

        cfg = self.cfg
        with patched(vsp, _ai_read_config_raw=lambda: dict(cfg), _ai_chat=fake_chat):
            first = json.loads(vsp.ai_operation({
                "action": "summarize", "transcript": transcript,
                "language": "zh-CN", "outputDir": self.base,
                "requestId": "seg-retry",
            }))
            self.assertFalse(first["ok"])
            self.assertTrue(first["resumable"])
            self.assertEqual([s["index"] for s in first["failedSegments"]], [2])
            self.assertEqual(first["completedSegments"], 2)
            self.assertEqual(len(calls), 3)

            retry = json.loads(vsp.ai_operation({
                "action": "summarize", "transcript": transcript,
                "language": "zh-CN", "retryFailedOnly": True,
                "outputDir": self.base, "requestId": "seg-retry",
            }))
            self.assertTrue(retry["ok"])
            self.assertEqual(retry["summary"], "完整摘要")
            self.assertEqual(len(calls), 5)
            self.assertIn("这是第 2/3 段", calls[-2])
            self.assertIn("视频内容分析助手", calls[-1])

    def test_ai_cache_bounds_entries(self):
        for i in range(vsp._AI_CACHE_MAX + 6):
            vsp._ai_cache_put("k%03d" % i, {"summary": "s%d" % i})
        entries = vsp._ai_cache_load()
        self.assertEqual(len(entries), vsp._AI_CACHE_MAX)
        self.assertNotIn("k000", entries)
        self.assertNotIn("k005", entries)
        self.assertIn("k006", entries)
        self.assertIn("k069", entries)
        self.assertIsNotNone(vsp._ai_cache_get("k069"))
        self.assertIsNone(vsp._ai_cache_get("k000"))
        self.assertTrue(vsp.clear_ai_cache())
        self.assertEqual(vsp._ai_cache_load(), {})

    def test_ai_ask_qa_and_web_translate_actions(self):
        cfg = self.cfg
        seen = []

        def fake_chat(c, messages, temperature=0.2, timeout=180):
            seen.append(messages)
            return "AI回答"

        payload = json.dumps({"question": "总结一下", "context": "字幕正文"})
        with patched(vsp, _ai_read_config_raw=lambda: dict(cfg), _ai_chat=fake_chat):
            ask = json.loads(vsp.ai_ask(payload))
            self.assertTrue(ask["ok"])
            self.assertEqual(ask["answer"], "AI回答")
            qa = json.loads(vsp.ai_operation({
                "action": "video_qa", "question": "核心观点？", "context": "字幕正文",
            }))
            self.assertTrue(qa["ok"])
            self.assertEqual(qa["action"], "qa")
            self.assertEqual(qa["answer"], "AI回答")
            translated = json.loads(vsp.ai_operation({
                "action": "translate_page", "text": "Hello world",
            }))
            self.assertTrue(translated["ok"])
            self.assertEqual(translated["action"], "web_translate")
            self.assertEqual(translated["translation"], "AI回答")
        self.assertEqual(len(seen), 3)
        bad = json.loads(vsp.ai_ask({"question": "  "}))
        self.assertFalse(bad["ok"])

    def test_ai_chapters_action_parses_caches_and_sorts(self):
        cfg = self.cfg
        calls = []

        def fake_chat(c, messages, temperature=0.2, timeout=180):
            calls.append(messages)
            return json.dumps({"chapters": [
                {"start": "00:30", "title": "重点"},
                {"start": 0, "title": "开场"},
                {"start": 10, "title": ""},
            ]}, ensure_ascii=False)

        srt = ("1\n00:00:00,000 --> 00:00:20,000\n开场字幕\n\n"
               "2\n00:00:30,000 --> 00:00:50,000\n重点字幕\n")
        with patched(vsp, _ai_read_config_raw=lambda: dict(cfg), _ai_chat=fake_chat):
            first = json.loads(vsp.ai_operation({
                "action": "smart_chapters", "srt": srt, "language": "zh-CN",
            }))
            self.assertTrue(first["ok"])
            self.assertEqual(first["action"], "chapters")
            self.assertEqual([c["title"] for c in first["chapters"]], ["开场", "重点"])
            self.assertEqual(first["chapters"][0]["start"], 0.0)
            self.assertEqual(first["chapters"][1]["start"], 30.0)
            self.assertAlmostEqual(first["chapters"][0]["end"], 30.0)
            self.assertFalse(first["cached"])
            second = json.loads(vsp.ai_operation({
                "action": "generate_chapters", "srt": srt, "language": "zh-CN",
            }))
            self.assertTrue(second["ok"])
            self.assertTrue(second["cached"])
            self.assertEqual(len(second["chapters"]), 2)
        self.assertEqual(len(calls), 1)
        empty = json.loads(vsp.ai_operation({"action": "chapters", "srt": ""}))
        self.assertFalse(empty["ok"])

    def test_ai_chapters_clamped_to_media_duration(self):
        cfg = self.cfg
        srt = ("1\n00:00:00,000 --> 00:00:10,000\n开场\n\n"
               "2\n00:01:00,000 --> 00:01:10,000\n结尾\n")

        def fake_chat(c, messages, temperature=0.2, timeout=180):
            return json.dumps({"chapters": [
                {"start": 0, "title": "开场"},
                {"start": 45, "title": "中段"},
                {"start": 900, "title": "超出时长"},
            ]}, ensure_ascii=False)

        with patched(vsp, _ai_read_config_raw=lambda: dict(cfg), _ai_chat=fake_chat):
            res = json.loads(vsp.ai_operation({
                "action": "chapters", "srt": srt, "language": "zh-CN",
            }))
        self.assertTrue(res["ok"])
        self.assertEqual([c["title"] for c in res["chapters"]], ["开场", "中段"])
        self.assertEqual(res["chapters"][1]["start"], 45.0)
        self.assertEqual(res["chapters"][1]["end"], 70.0)

    def test_ai_ask_long_context_segments_instead_of_truncating(self):
        cfg = self.cfg
        context = "\n".join("第%d行 %s" % (i, "内容" * 100) for i in range(80))
        self.assertGreater(len(context), 12000)
        calls = []

        def fake_chat(c, messages, temperature=0.2, timeout=180):
            calls.append(messages)
            if "内容片段" in messages[1]["content"]:
                return "要点：" + messages[1]["content"][:10]
            return "最终回答"

        with patched(vsp, _ai_read_config_raw=lambda: dict(cfg), _ai_chat=fake_chat):
            res = json.loads(vsp.ai_ask({"question": "讲了什么", "context": context}))
        self.assertTrue(res["ok"])
        self.assertTrue(res.get("segmented"))
        self.assertGreaterEqual(res["segments"], 2)
        self.assertEqual(res["answer"], "最终回答")
        self.assertEqual(len(calls), res["segments"] + 1)
        self.assertIn("分段提取的相关信息", calls[-1][1]["content"])


class GenericParseTests(unittest.TestCase):
    HTML = ('<meta property="og:title" content="标题">'
            '<meta property="og:image" content="https://x.com/social-default.jpg?v=1">'
            "<div data-config='{\"video\":{\"url\":\"https://cdn.example/a.m3u8\"}}'></div>")

    def test_generic_parse_drops_placeholder_cover_and_reads_player_config(self):
        with patched(vsp, _fetch=lambda url, referer="": self.HTML):
            data = vsp._generic_parse("https://www.example.com/archives/1/")
        self.assertEqual(data["title"], "标题")
        self.assertEqual(data["thumbnail"], "")
        self.assertEqual(data["videos"][0]["url"], "https://cdn.example/a.m3u8")
        self.assertEqual([v["formatId"] for v in data["videos"]],
                         ["url:https://cdn.example/a.m3u8"])

    def test_has_dedicated_extractor_distinguishes_unknown_site(self):
        self.assertFalse(vsp._has_dedicated_extractor("https://ball.wdzdjpbf.cc/archives/289135/"))
        self.assertTrue(vsp._has_dedicated_extractor("https://www.bilibili.com/video/BV1xx411c7mD"))

    def test_parse_prefers_generic_html_for_unknown_site(self):
        class FailYDL:
            def __init__(self, opts):
                raise AssertionError("generic page should not call yt-dlp first")

        with patched(vsp, _fetch=lambda url, referer="": self.HTML,
                     _has_dedicated_extractor=lambda url: False,
                     yt_dlp=type("Y", (), {"YoutubeDL": FailYDL})):
            vsp._parse_cache.clear()
            data = json.loads(vsp.parse("https://unknown-site.example/archives/1/"))
            vsp._parse_cache.clear()
        self.assertEqual(data["videos"][0]["url"], "https://cdn.example/a.m3u8")

    def test_parse_cache_put_evicts_oldest_when_full(self):
        vsp._parse_cache.clear()
        old_ttl = vsp._parse_ttl[0]
        try:
            vsp._parse_ttl[0] = 600
            for i in range(vsp._PARSE_CACHE_MAX):
                vsp._parse_cache_put(f"https://u.example/{i}", f'{{"i":{i}}}')
            self.assertEqual(len(vsp._parse_cache), vsp._PARSE_CACHE_MAX)
            # 再写一条：总数仍受限，且最旧的一条被淘汰、最新一条命中
            vsp._parse_cache_put("https://u.example/new", '{"i":"new"}')
            self.assertEqual(len(vsp._parse_cache), vsp._PARSE_CACHE_MAX)
            self.assertNotIn("https://u.example/0", vsp._parse_cache)
            self.assertIn("https://u.example/new", vsp._parse_cache)
            # 过期项优先淘汰
            url = "https://u.example/expired"
            vsp._parse_cache[url] = (time.time() - vsp._parse_ttl[0] - 1, "{}")
            vsp._parse_cache_put("https://u.example/another", "{}")
            self.assertNotIn(url, vsp._parse_cache)
        finally:
            vsp._parse_ttl[0] = old_ttl
            vsp._parse_cache.clear()


if __name__ == "__main__":
    unittest.main()
