import json
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class PwaManifestTests(unittest.TestCase):
    def test_manifest_fields_and_share_target(self):
        manifest = json.loads(
            (ROOT / "web" / "front" / "public" / "manifest.webmanifest").read_text(encoding="utf-8")
        )
        self.assertEqual(manifest.get("start_url"), "/")
        self.assertEqual(manifest.get("display"), "standalone")
        target = manifest.get("share_target")
        self.assertIsInstance(target, dict)
        self.assertEqual(target.get("action"), "/")
        self.assertEqual(str(target.get("method", "")).upper(), "GET")
        params = target.get("params", {})
        self.assertTrue({"title", "text", "url"} <= set(params))
        sizes = {icon.get("sizes") for icon in manifest.get("icons", [])}
        self.assertIn("192x192", sizes)
        self.assertIn("512x512", sizes)

    def test_frontend_token_never_persisted_to_web_storage(self):
        main_tsx = (ROOT / "web" / "front" / "src" / "main.tsx").read_text(encoding="utf-8")
        self.assertNotRegex(main_tsx, r"\blocalStorage\s*(?:\.|\[)")
        self.assertNotRegex(main_tsx, r"\bsessionStorage\s*(?:\.|\[)")
        # 访问令牌只能来自不会进入服务器日志的 URL 片段，不再兼容 ?token=。
        self.assertIn("hash.startsWith('#token=')", main_tsx)
        self.assertNotRegex(main_tsx, r"(?:searchParams|params)\.get\(['\"]token['\"]\)")
        self.assertNotIn("params.delete('token')", main_tsx)
        app_tsx = (ROOT / "web" / "front" / "src" / "App.tsx").read_text(encoding="utf-8")
        # 分享目标会传入 title/text/url，处理时一并清除地址栏参数
        for key in ("'url'", "'text'", "'title'"):
            self.assertIn(f"params.delete({key})", app_tsx)
        self.assertIn("params.get('title')", app_tsx)


if __name__ == "__main__":
    unittest.main()
