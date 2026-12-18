import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
XML_DIR = ROOT / "apk" / "app" / "src" / "main" / "res" / "xml"
MANIFEST = ROOT / "apk" / "app" / "src" / "main" / "AndroidManifest.xml"
JAVA_DIR = ROOT / "apk" / "app" / "src" / "main" / "java" / "com" / "vsp" / "app"


class AndroidSecurityInvariantTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.manifest = ET.parse(MANIFEST).getroot()
        cls.app = cls.manifest.find("application")

    def test_application_blocks_cleartext_and_backup(self):
        self.assertIsNotNone(self.app)
        self.assertEqual(self.app.get(ANDROID_NS + "usesCleartextTraffic"), "false")
        self.assertEqual(self.app.get(ANDROID_NS + "allowBackup"), "false")
        self.assertEqual(self.app.get(ANDROID_NS + "networkSecurityConfig"), "@xml/network_security_config")
        self.assertEqual(self.app.get(ANDROID_NS + "fullBackupContent"), "@xml/backup_rules")
        self.assertEqual(self.app.get(ANDROID_NS + "dataExtractionRules"), "@xml/data_extraction_rules")

    def test_network_security_config_only_allows_loopback_cleartext(self):
        root = ET.parse(XML_DIR / "network_security_config.xml").getroot()
        self.assertEqual(root.tag, "network-security-config")
        base = root.find("base-config")
        self.assertIsNotNone(base)
        self.assertEqual(base.get("cleartextTrafficPermitted"), "false")
        domain_configs = root.findall("domain-config")
        self.assertEqual(len(domain_configs), 1)
        dc = domain_configs[0]
        self.assertEqual(dc.get("cleartextTrafficPermitted"), "true")
        domains = [d.text.strip() for d in dc.findall("domain")]
        self.assertEqual(sorted(domains), ["127.0.0.1", "localhost"])
        for d in dc.findall("domain"):
            self.assertEqual(d.get("includeSubdomains"), "false")

    def test_backup_and_extraction_rules_exclude_all_storage(self):
        expected = {"sharedpref", "database", "file", "external", "root"}
        backup = ET.parse(XML_DIR / "backup_rules.xml").getroot()
        self.assertEqual(backup.tag, "full-backup-content")
        excluded = {e.get("domain") for e in backup.findall("exclude")}
        self.assertEqual(excluded, expected)
        for e in backup.findall("exclude"):
            self.assertEqual(e.get("path"), ".")

        rules = ET.parse(XML_DIR / "data_extraction_rules.xml").getroot()
        for section in ("cloud-backup", "device-transfer"):
            node = rules.find(section)
            self.assertIsNotNone(node, section)
            excluded = {e.get("domain") for e in node.findall("exclude")}
            self.assertEqual(excluded, expected, section)
            for e in node.findall("exclude"):
                self.assertEqual(e.get("path"), ".", section)

    def test_foreground_services_are_not_exported_and_typed(self):
        services = {
            s.get(ANDROID_NS + "name").lstrip("."): s
            for s in self.app.findall("service")
        }
        for name in ("DownloadService", "UpdateService", "LanPrepareService"):
            node = services.get(name)
            self.assertIsNotNone(node, name)
            self.assertEqual(node.get(ANDROID_NS + "exported"), "false", name)
            self.assertEqual(node.get(ANDROID_NS + "foregroundServiceType"), "dataSync", name)
        screen = services.get("LanScreenService")
        self.assertIsNotNone(screen)
        self.assertEqual(screen.get(ANDROID_NS + "exported"), "false")
        self.assertEqual(screen.get(ANDROID_NS + "foregroundServiceType"), "mediaProjection")

        permissions = {
            p.get(ANDROID_NS + "name")
            for p in self.manifest.findall("uses-permission")
        }
        for needed in (
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
            "android.permission.POST_NOTIFICATIONS",
        ):
            self.assertIn(needed, permissions)

    def test_data_sync_services_handle_android_15_timeout(self):
        for name in ("DownloadService.java", "UpdateService.java", "LanPrepareService.java"):
            text = (JAVA_DIR / name).read_text(encoding="utf-8")
            self.assertRegex(
                text,
                r"public\s+void\s+onTimeout\s*\(\s*int\s+startId\s*,\s*int\s+fgsType\s*\)",
                name,
            )

    def test_update_verifies_sha256_before_install(self):
        text = (JAVA_DIR / "UpdateService.java").read_text(encoding="utf-8")
        self.assertIn('MessageDigest.getInstance("SHA-256")', text)
        self.assertIn("verifyFileSha256", text)
        self.assertIn("SHA_MISMATCH_MSG", text)
        # 下载完成后检查与安装前复查都必须存在
        self.assertGreaterEqual(text.count("isExpectedSha("), 2)
        self.assertIn("verifyFileSha256", text)
        main_activity = (JAVA_DIR / "MainActivity.java").read_text(encoding="utf-8")
        self.assertIn("verifyFileSha256(", main_activity)

    def test_lan_core_uses_restricted_peer_check(self):
        text = (JAVA_DIR / "LanCore.java").read_text(encoding="utf-8")
        self.assertNotIn("HttpURLConnection", text)
        self.assertRegex(text, r"boolean\s+isPrivate\s*\(")
        self.assertRegex(text, r"boolean\s+isLoopback\s*\(")
        self.assertIn('"localhost".equalsIgnoreCase(host)', text)

    def test_secret_values_are_not_hardcoded_in_sources(self):
        for path in list(JAVA_DIR.glob("*.java")) + [
            ROOT / "desktop" / "src" / "VSP.Core" / "UpdateIndexSignature.cs",
        ]:
            text = path.read_text(encoding="utf-8")
            self.assertNotRegex(text, r"-----BEGIN (?:EC |RSA )?PRIVATE KEY-----", str(path))


if __name__ == "__main__":
    unittest.main()
