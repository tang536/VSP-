import json
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "apk" / "app" / "src" / "main" / "python"))
import vsp  # noqa: E402


class _FakeYDL:
    def __init__(self, opts):
        self.opts = opts

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False

    def extract_info(self, url, download=False):
        return {
            "title": "channel",
            "entries": [
                {"_type": "url", "url": "https://www.youtube.com/watch?v=one", "title": "One"},
                {"entries": [
                    {"webpage_url": "https://www.youtube.com/watch?v=two", "title": "Two"},
                    {"ie_key": "Youtube", "id": "three", "title": "Three"},
                ]},
                {"url": "https://example.com/dup", "title": "Dup"},
                {"webpage_url": "https://example.com/dup", "title": "Dup"},
            ],
        }


class PlaylistTests(unittest.TestCase):
    def test_channel_url_detection(self):
        self.assertTrue(vsp._looks_channel_url("https://www.youtube.com/@foo/videos"))
        self.assertTrue(vsp._looks_channel_url("https://www.youtube.com/channel/UC123"))
        self.assertTrue(vsp._looks_channel_url("https://space.bilibili.com/123/video"))
        self.assertTrue(vsp._looks_channel_url("https://www.douyin.com/user/abc"))
        self.assertFalse(vsp._looks_channel_url("https://www.youtube.com/watch?v=abc"))
        self.assertTrue(vsp._looks_playlist_url("https://www.youtube.com/@foo"))

    def test_playlist_entries_flattens_nested_and_dedupes(self):
        orig = vsp.yt_dlp.YoutubeDL
        vsp.yt_dlp.YoutubeDL = _FakeYDL
        try:
            items = vsp.playlist_entries("https://www.youtube.com/@foo/videos", 10)
        finally:
            vsp.yt_dlp.YoutubeDL = orig
        self.assertEqual([i["url"] for i in items], [
            "https://www.youtube.com/watch?v=one",
            "https://www.youtube.com/watch?v=two",
            "https://www.youtube.com/watch?v=three",
            "https://example.com/dup",
        ], items)
        self.assertTrue(all(i["source"] == "channel" for i in items))

    def test_start_playlist_items_download_dedupes_and_skips_active(self):
        queued = []
        orig_active = vsp.has_active_download
        orig_start = vsp.start_download
        vsp.has_active_download = lambda page, fmt: "1" if page.endswith("/skip") else "0"
        vsp.start_download = lambda page, fmt, title, source="playlist", audio_only=False, index=1: queued.append(
            (page, fmt, title, source, audio_only, index))
        try:
            raw = vsp.start_playlist_items_download(json.dumps([
                {"url": "https://example.com/a", "title": "A", "source": "channel"},
                {"url": "https://example.com/a", "title": "A dup", "source": "channel"},
                {"url": "https://example.com/skip", "title": "S"},
                {"url": "not-a-url", "title": "bad"},
                {"url": "https://example.com/b", "title": "", "source": ""},
            ]), "P", True)
            data = json.loads(raw)
        finally:
            vsp.has_active_download = orig_active
            vsp.start_download = orig_start
        self.assertEqual(data["count"], 2, data)
        self.assertEqual(data["skipped"], 1, data)
        self.assertEqual(data["total"], 3, data)
        self.assertEqual(queued[0][:5], ("https://example.com/a", "audio:best", "P A", "channel", True))
        self.assertEqual(queued[0][5], 1)
        self.assertEqual(queued[1][:5], ("https://example.com/b", "audio:best", "P", "playlist", True))
        self.assertEqual(queued[1][5], 3)


if __name__ == "__main__":
    unittest.main()
