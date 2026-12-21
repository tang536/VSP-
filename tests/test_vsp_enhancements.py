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
import vsp  # noqa: E402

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
            # 游标命中页内位置后继续到下一页补齐，不从头请求第一页
            self.assertEqual(calls, ["0", "111"])

            calls.clear()
            third = vsp.playlist_page(url, limit=2, offset=4, cursor=second["nextCursor"])
            self.assertEqual([it["url"].rsplit("/", 1)[-1] for it in third["items"]],
                             ["7000000000000000005"])
            self.assertEqual(third["items"][0]["url"],
                             "https://www.douyin.com/note/7000000000000000005")
            self.assertTrue(third["hasMore"])
            calls_after_third = list(calls)

            # offset 直接翻页：跳过前 2 条
            calls.clear()
            offset_page = vsp.playlist_page(url, limit=2, offset=2)
            self.assertEqual([it["url"].rsplit("/", 1)[-1] for it in offset_page["items"]],
                             ["7000000000000000003", "7000000000000000004"])
            self.assertEqual(offset_page["offset"], 2)
            self.assertTrue(calls_after_third)

        # 每次分页调用都会带上频道元信息（真实实现内部有 10 分钟缓存）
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
            self.assertEqual(first["items"][0]["duration"], 1)  # 0:01
            self.assertEqual(first["items"][1]["duration"], 2)  # 0:02 -> 2 秒
            self.assertTrue(first["hasMore"])
            self.assertEqual(first["channel"]["title"], "UP 主")
            self.assertEqual(first["channel"]["avatar"], "https://i0.hdslb.com/face.jpg")
            self.assertEqual(first["channel"]["total"], 45)
            self.assertEqual(page_calls, [1])
            # 第二页：25..45 共 21 条，从第 25 条继续
            nxt = first["nextCursor"]
            page_calls.clear()
            second = vsp.playlist_page(url, limit=25, offset=25, cursor=nxt)
            self.assertEqual(second["offset"], 25)
            self.assertEqual(len(second["items"]), 20)
            self.assertEqual(second["items"][0]["url"], "https://www.bilibili.com/video/BV0000000026")
            self.assertFalse(second["hasMore"])
            self.assertEqual(second["nextCursor"], "")
            self.assertEqual(page_calls, [1, 2])
            # 直接用 offset 从第 31 条开始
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

        # 再写一次 M3U 不重复追加同一条目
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

        # 强制再跑：已下载的前两条跳过，取接下来的 inc3（inc4 被关键词过滤）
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
        # 被过滤的条目不进入 seenUrls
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


if __name__ == "__main__":
    unittest.main()
