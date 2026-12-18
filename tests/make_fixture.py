import json
import sys
from pathlib import Path

root = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(root / ".github" / "scripts"))
import index_signature as sig  # noqa: E402

# 固定测试私钥（仅用于仓库内测试向量，与发布密钥无关）
TEST_KEY_HEX = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
index = {
    "platform": "desktop",
    "version": "1.7.1",
    "msi": "dist/Toolbox-Setup-v1.7.1.msi",
    "size": 76579836,
    "sha256": "0e17b22641e8c1c7fed1ef12faf658562a83c7ba40724867d4bcf0b06599118d",
    "notes": "line1\n\"quoted\" \\ backslash\t中文",
    "mirrors": ["https://example.com/a.msi", "dist/a.msi"],
    "page": "https://example.com",
}
d = sig.parse_private_key(TEST_KEY_HEX)
pub = sig.public_key_spki_base64(d)
signed = sig.sign_index(index, TEST_KEY_HEX)
fixture = {
    "publicKeySpkiBase64": pub,
    "index": signed,
}
out = root / "tests" / "fixtures" / "signed_index.json"
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text(json.dumps(fixture, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(pub)
print(sig.verify_index(signed, pub))
