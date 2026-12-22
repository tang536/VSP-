import json
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / ".github" / "scripts"))
import index_signature as sig  # noqa: E402

# 固定测试私钥（仅用于仓库内测试向量，与发布密钥无关）
TEST_KEY_HEX = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
OTHER_KEY_HEX = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"

SAMPLE_INDEX = {
    "platform": "desktop",
    "version": "1.7.1",
    "msi": "dist/Toolbox-Setup-v1.7.1.msi",
    "size": 76579836,
    "sha256": "0e17b22641e8c1c7fed1ef12faf658562a83c7ba40724867d4bcf0b06599118d",
    "notes": "line1\n\"quoted\" \\ backslash\t中文",
    "mirrors": ["https://example.com/a.msi", "dist/a.msi"],
    "page": "https://example.com",
}


class IndexSignatureTests(unittest.TestCase):
    def test_canonical_json_sorts_and_escapes(self):
        value = {"b": 1, "a": "中文\n\"q\"\\", "flag": True, "none": None, "list": [1, False]}
        self.assertEqual(
            sig.canonical_json(value),
            '{"a":"中文\\n\\"q\\"\\\\","b":1,"flag":true,"list":[1,false],"none":null}',
        )

    def test_sign_and_verify_roundtrip(self):
        d = sig.parse_private_key(TEST_KEY_HEX)
        pub = sig.public_key_spki_base64(d)
        signed = sig.sign_index(SAMPLE_INDEX, TEST_KEY_HEX)
        self.assertTrue(sig.has_signature(signed))
        self.assertEqual(signed["signature"]["alg"], "ES256")
        self.assertTrue(sig.verify_index(signed, pub))
        self.assertFalse(sig.verify_index(signed, sig.public_key_spki_base64(sig.parse_private_key(OTHER_KEY_HEX))))
        self.assertNotIn("signature", SAMPLE_INDEX)

    def test_tampering_is_rejected(self):
        d = sig.parse_private_key(TEST_KEY_HEX)
        pub = sig.public_key_spki_base64(d)
        signed = sig.sign_index(SAMPLE_INDEX, TEST_KEY_HEX)
        for field, value in (
            ("version", "9.9.9"),
            ("sha256", "0" * 64),
            ("notes", "tampered"),
            ("mirrors", ["https://evil.example/a.msi"]),
            ("size", 1),
        ):
            tampered = dict(signed)
            tampered[field] = value
            self.assertFalse(sig.verify_index(tampered, pub), field)
        unsigned = {k: v for k, v in signed.items() if k != "signature"}
        self.assertFalse(sig.verify_index(unsigned, pub))
        bad_sig = dict(signed)
        bad_sig["signature"] = {"alg": "RS256", "value": signed["signature"]["value"]}
        self.assertFalse(sig.verify_index(bad_sig, pub))

    def test_signature_stable_across_field_order(self):
        d = sig.parse_private_key(TEST_KEY_HEX)
        pub = sig.public_key_spki_base64(d)
        signed = sig.sign_index(SAMPLE_INDEX, TEST_KEY_HEX)
        reordered = dict(reversed(list(signed.items())))
        self.assertTrue(sig.verify_index(reordered, pub))

    def test_pem_roundtrip_and_formats(self):
        d = sig.parse_private_key(TEST_KEY_HEX)
        pem = sig.private_key_pem(d)
        self.assertEqual(sig.parse_private_key(pem), d)
        import base64
        raw_b64 = base64.b64encode(bytes.fromhex(TEST_KEY_HEX)).decode("ascii")
        self.assertEqual(sig.parse_private_key(raw_b64), d)
        with self.assertRaises(ValueError):
            sig.parse_private_key("")
        with self.assertRaises(ValueError):
            sig.parse_private_key("00" * 32)
        with self.assertRaises(ValueError):
            sig.parse_private_key("not a key")

    def test_fixture_signed_index_verifies(self):
        fixture = json.loads((ROOT / "tests" / "fixtures" / "signed_index.json").read_text(encoding="utf-8"))
        self.assertTrue(sig.verify_index(fixture["index"], fixture["publicKeySpkiBase64"]))

    def test_release_cli_sign_index(self):
        tmp = Path(tempfile.mkdtemp(prefix="vsp_sign_"))
        try:
            index_path = tmp / "latest.json"
            index_path.write_text(json.dumps(SAMPLE_INDEX, ensure_ascii=False), encoding="utf-8")
            script = ROOT / ".github" / "scripts" / "release.py"
            env = {k: v for k, v in __import__("os").environ.items() if k != "VSP_INDEX_PRIVATE_KEY"}
            env["VSP_INDEX_PRIVATE_KEY"] = TEST_KEY_HEX
            result = subprocess.run(
                [sys.executable, str(script), "sign-index", "--index", str(index_path)],
                capture_output=True, text=True, encoding="utf-8", env=env,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            signed = json.loads(index_path.read_text(encoding="utf-8"))
            pub = sig.public_key_spki_base64(sig.parse_private_key(TEST_KEY_HEX))
            self.assertTrue(sig.verify_index(signed, pub))

            key_file = tmp / "key.pem"
            key_file.write_text(sig.private_key_pem(sig.parse_private_key(TEST_KEY_HEX)), encoding="utf-8")
            index_path.write_text(json.dumps(SAMPLE_INDEX), encoding="utf-8")
            result = subprocess.run(
                [sys.executable, str(script), "sign-index", "--index", str(index_path), "--key-file", str(key_file)],
                capture_output=True, text=True, encoding="utf-8", env=env,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            signed = json.loads(index_path.read_text(encoding="utf-8"))
            self.assertTrue(sig.verify_index(signed, pub))

            empty_env = {k: v for k, v in env.items() if k != "VSP_INDEX_PRIVATE_KEY"}
            result = subprocess.run(
                [sys.executable, str(script), "sign-index", "--index", str(index_path)],
                capture_output=True, text=True, encoding="utf-8", env=empty_env,
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("signing key is empty", result.stderr)
        finally:
            shutil.rmtree(tmp, ignore_errors=True)

    def test_checked_in_desktop_index_matches_pinned_key(self):
        source = (ROOT / "desktop" / "src" / "VSP.Core" / "UpdateIndexSignature.cs").read_text(encoding="utf-8")
        match = re.search(r'"(MFkw[^"]+)"', source)
        self.assertIsNotNone(match, "pinned public key not found")
        pinned = match.group(1)
        index = json.loads((ROOT / "desktop" / "dist" / "latest.json").read_text(encoding="utf-8"))
        self.assertTrue(sig.verify_index(index, pinned), "desktop/dist/latest.json signature invalid")
        expected = json.loads((ROOT / "version.json").read_text(encoding="utf-8"))["desktop"]["version"]
        if index["version"] != expected:
            # version.json 在发布提交中先于安装包构建更新；标签触发的发布流程
            # 提交新的已签名索引之前，仓库内索引仍指向上一版安装包。
            # 允许索引短暂落后，但绝不允许索引领先于代码版本或指向其他版本。
            self.assertLess(
                tuple(int(part) for part in index["version"].split(".")),
                tuple(int(part) for part in expected.split(".")),
                f"desktop index {index['version']} is ahead of version.json {expected}",
            )
            self.assertIn(f"v{index['version']}.msi", index.get("msi", ""))


if __name__ == "__main__":
    unittest.main()
