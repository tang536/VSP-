import json
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EXT = ROOT / "browser-extension"


class BrowserExtensionTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.manifest = json.loads((EXT / "manifest.json").read_text(encoding="utf-8"))
        cls.background = (EXT / "background.js").read_text(encoding="utf-8")
        cls.bookmarklet = (EXT / "bookmarklet.html").read_text(encoding="utf-8")

    def test_manifest_v3_least_privilege(self):
        m = self.manifest
        self.assertEqual(m.get("manifest_version"), 3)
        self.assertTrue({"contextMenus", "tabs"} <= set(m.get("permissions", [])))
        self.assertFalse(m.get("host_permissions"))
        self.assertNotIn("http://127.0.0.1/*", json.dumps(m))
        self.assertEqual(m.get("background", {}).get("service_worker"), "background.js")

    def test_extension_targets_desktop_only(self):
        self.assertIn("vsp://parse?", self.background)
        self.assertNotIn("127.0.0.1", self.background)
        self.assertNotIn("http://", self.background)
        self.assertNotIn("chrome.storage", self.background)
        self.assertIn("url: DESKTOP_SCHEME + params.toString()", self.background)

    def test_no_remote_code_or_web_mode_leftovers(self):
        self.assertNotRegex(self.bookmarklet, r"<script[^>]+src=[\"']https?://")
        self.assertNotRegex(self.bookmarklet, r"\beval\s*\(")
        self.assertNotRegex(self.background, r"\beval\s*\(")
        self.assertNotIn("127.0.0.1", self.bookmarklet)
        self.assertNotIn("VSP Web", self.bookmarklet)
        self.assertFalse((EXT / "options.js").exists())
        self.assertFalse((EXT / "options.html").exists())

    def test_bookmarklet_uses_desktop_scheme(self):
        self.assertIn("vsp://parse?url=", self.bookmarklet)
        self.assertIn("vsp://parse?text=", self.bookmarklet)


if __name__ == "__main__":
    unittest.main()
