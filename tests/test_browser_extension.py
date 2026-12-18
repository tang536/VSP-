import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EXT = ROOT / "browser-extension"


class BrowserExtensionSecurityTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.manifest = json.loads((EXT / "manifest.json").read_text(encoding="utf-8"))
        cls.background = (EXT / "background.js").read_text(encoding="utf-8")
        cls.options_js = (EXT / "options.js").read_text(encoding="utf-8")
        cls.options_html = (EXT / "options.html").read_text(encoding="utf-8")
        cls.bookmarklet = (EXT / "bookmarklet.html").read_text(encoding="utf-8")

    def test_manifest_v3_least_privilege(self):
        m = self.manifest
        self.assertEqual(m.get("manifest_version"), 3)
        self.assertTrue({"contextMenus", "storage", "tabs"} <= set(m.get("permissions", [])))
        # 不应申请读取全部站点或任意远程主机
        self.assertNotIn("<all_urls>", m.get("host_permissions", []))
        self.assertNotIn("http://*/*", m.get("host_permissions", []))
        self.assertNotIn("https://*/*", m.get("host_permissions", []))
        for host in m.get("host_permissions", []):
            self.assertRegex(host, r"^http://(?:127\.0\.0\.1|localhost)/\*$")
        self.assertEqual(m.get("background", {}).get("service_worker"), "background.js")
        self.assertEqual(m.get("options_ui", {}).get("page"), "options.html")

    def test_token_never_stored_in_sync_storage(self):
        self.assertIn("chrome.storage.local", self.background)
        self.assertIn("chrome.storage.local", self.options_js)
        # token 只能单独写 local，不能混在 sync.set 对象里
        for match in re.finditer(r"chrome\.storage\.sync\.set\s*\(\s*\{([^}]*)\}", self.options_js):
            self.assertNotIn("token", match.group(1))
        self.assertIn("chrome.storage.local.set({ token })", self.options_js)
        self.assertIn("chrome.storage.local.get({ token: \"\" })", self.options_js)

    def test_token_passed_only_in_url_fragment(self):
        self.assertIn('target += "#token="', self.background)
        self.assertNotIn("?token=", self.background)
        self.assertNotIn("token=", self.background.split("#token=")[0])
        # 桌面前端走 vsp:// 协议，不应夹带 token
        desktop_branch = self.background.split('settings.mode === "desktop"')[1].split("return;")[0]
        self.assertNotIn("token", desktop_branch)

    def test_no_inline_script_or_remote_code_in_extension_pages(self):
        for name, text in (("options.html", self.options_html), ("bookmarklet.html", self.bookmarklet)):
            self.assertNotRegex(text, r"<script[^>]+src=[\"']https?://", name)
            self.assertNotRegex(text, r"\beval\s*\(", name)
        self.assertIn('src="options.js"', self.options_html)


if __name__ == "__main__":
    unittest.main()
