#!/usr/bin/env python3
"""Pure-stdlib ECDSA P-256 signing for update indexes.

The workflows run on stock Python runners without third-party packages, so this
module implements the small subset of P-256 / RFC 6979 / DER needed to sign an
update index.  The matching public key is pinned in the desktop client
(`desktop/src/VSP.Core/UpdateIndexSignature.cs`).
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import re
from typing import Any

P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
A = P - 3
B = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
GX = 0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296
GY = 0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5
N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
PREFIX = b"vsp-update-index-v1\n"
ALG = "ES256"


def canonical_json(value: Any) -> str:
    """Deterministic compact JSON shared with UpdateIndexSignature.cs."""
    if value is None:
        return "null"
    if value is True:
        return "true"
    if value is False:
        return "false"
    if isinstance(value, int):
        return str(value)
    if isinstance(value, float):
        return json.dumps(value, allow_nan=False)
    if isinstance(value, str):
        return '"' + _escape(value) + '"'
    if isinstance(value, (list, tuple)):
        return "[" + ",".join(canonical_json(v) for v in value) + "]"
    if isinstance(value, dict):
        parts = []
        for key in sorted(value.keys()):
            if not isinstance(key, str):
                raise TypeError("canonical_json keys must be strings")
            parts.append(canonical_json(key) + ":" + canonical_json(value[key]))
        return "{" + ",".join(parts) + "}"
    raise TypeError(f"unsupported JSON value: {type(value)!r}")


def _escape(text: str) -> str:
    out = []
    for ch in text:
        code = ord(ch)
        if ch == '"':
            out.append('\\"')
        elif ch == "\\":
            out.append("\\\\")
        elif ch == "\b":
            out.append("\\b")
        elif ch == "\f":
            out.append("\\f")
        elif ch == "\n":
            out.append("\\n")
        elif ch == "\r":
            out.append("\\r")
        elif ch == "\t":
            out.append("\\t")
        elif code < 0x20:
            out.append(f"\\u{code:04x}")
        else:
            out.append(ch)
    return "".join(out)


def payload_bytes(index: dict[str, Any]) -> bytes:
    unsigned = {k: v for k, v in index.items() if k != "signature"}
    return PREFIX + canonical_json(unsigned).encode("utf-8")


def has_signature(index: dict[str, Any]) -> bool:
    sig = index.get("signature")
    return isinstance(sig, dict) and sig.get("alg") == ALG and isinstance(sig.get("value"), str)


# --------------------------- elliptic curve math ---------------------------

def _inv(x: int, mod: int) -> int:
    return pow(x % mod, -1, mod)


def _point_add(p1: tuple[int, int] | None, p2: tuple[int, int] | None) -> tuple[int, int] | None:
    if p1 is None:
        return p2
    if p2 is None:
        return p1
    x1, y1 = p1
    x2, y2 = p2
    if x1 == x2:
        if (y1 + y2) % P == 0:
            return None
        lam = (3 * x1 * x1 + A) * _inv(2 * y1, P) % P
    else:
        lam = (y2 - y1) * _inv(x2 - x1, P) % P
    x3 = (lam * lam - x1 - x2) % P
    y3 = (lam * (x1 - x3) - y1) % P
    return x3, y3


def _point_mul(k: int, point: tuple[int, int] | None) -> tuple[int, int] | None:
    result = None
    addend = point
    while k > 0:
        if k & 1:
            result = _point_add(result, addend)
        addend = _point_add(addend, addend)
        k >>= 1
    return result


def _int_from_bytes(data: bytes) -> int:
    return int.from_bytes(data, "big")


def _bytes32(value: int) -> bytes:
    return value.to_bytes(32, "big")


# --------------------------- DER / PEM handling -----------------------------

def _der_len(length: int) -> bytes:
    if length < 0x80:
        return bytes([length])
    raw = length.to_bytes((length.bit_length() + 7) // 8, "big")
    return bytes([0x80 | len(raw)]) + raw


def _der_tlv(tag: int, content: bytes) -> bytes:
    return bytes([tag]) + _der_len(len(content)) + content


def _der_int(value: int) -> bytes:
    if value == 0:
        return _der_tlv(0x02, b"\x00")
    raw = value.to_bytes((value.bit_length() + 7) // 8, "big")
    if raw[0] & 0x80:
        raw = b"\x00" + raw
    return _der_tlv(0x02, raw)


def _der_read(data: bytes, offset: int) -> tuple[int, bytes, int]:
    if offset >= len(data):
        raise ValueError("truncated DER")
    tag = data[offset]
    offset += 1
    if offset >= len(data):
        raise ValueError("truncated DER length")
    first = data[offset]
    offset += 1
    if first < 0x80:
        length = first
    else:
        count = first & 0x7F
        if count == 0 or offset + count > len(data):
            raise ValueError("unsupported DER length")
        length = int.from_bytes(data[offset:offset + count], "big")
        offset += count
    if offset + length > len(data):
        raise ValueError("truncated DER value")
    return tag, data[offset:offset + length], offset + length


def _der_children(data: bytes) -> list[tuple[int, bytes]]:
    children = []
    offset = 0
    while offset < len(data):
        tag, value, offset = _der_read(data, offset)
        children.append((tag, value))
    return children


def _pem_body(text: str, label: str) -> bytes | None:
    match = re.search(rf"-----BEGIN {label}-----(.*?)-----END {label}-----", text, re.S)
    if not match:
        return None
    return base64.b64decode("".join(match.group(1).split()))


def parse_private_key(value: str) -> int:
    """Accept raw 32-byte hex/base64, SEC1 EC PRIVATE KEY or PKCS#8 PRIVATE KEY."""
    text = (value or "").strip()
    if not text:
        raise ValueError("empty private key")
    if re.fullmatch(r"[0-9a-fA-F]{64}", text):
        d = int(text, 16)
    else:
        pem = _pem_body(text, "EC PRIVATE KEY")
        if pem is not None:
            tag, content, _ = _der_read(pem, 0)
            if tag != 0x30:
                raise ValueError("invalid EC private key DER")
            children = _der_children(content)
            if len(children) < 2 or children[0][0] != 0x02 or children[1][0] != 0x04:
                raise ValueError("invalid EC private key")
            d = _int_from_bytes(children[1][1])
        else:
            pem = _pem_body(text, "PRIVATE KEY")
            if pem is not None:
                tag, content, _ = _der_read(pem, 0)
                if tag != 0x30:
                    raise ValueError("invalid PKCS#8 private key")
                children = _der_children(content)
                if len(children) < 3 or children[2][0] != 0x04:
                    raise ValueError("invalid PKCS#8 private key")
                inner_tag, inner, _ = _der_read(children[2][1], 0)
                if inner_tag != 0x30:
                    raise ValueError("invalid SEC1 payload")
                inner_children = _der_children(inner)
                if len(inner_children) < 2 or inner_children[1][0] != 0x04:
                    raise ValueError("invalid SEC1 payload")
                d = _int_from_bytes(inner_children[1][1])
            else:
                try:
                    raw = base64.b64decode(text, validate=True)
                except Exception as exc:
                    raise ValueError("unrecognized private key format") from exc
                if len(raw) != 32:
                    raise ValueError("raw private key must be 32 bytes")
                d = _int_from_bytes(raw)
    if not 1 <= d < N:
        raise ValueError("private scalar out of range")
    return d


def public_point(d: int) -> tuple[int, int]:
    point = _point_mul(d, (GX, GY))
    if point is None:
        raise ValueError("invalid private key")
    return point


def _oid_prime256v1() -> bytes:
    return _der_tlv(0x06, bytes.fromhex("2a8648ce3d030107"))


def _oid_ec_public_key() -> bytes:
    return _der_tlv(0x06, bytes.fromhex("2a8648ce3d0201"))


def public_key_spki_der(d: int) -> bytes:
    x, y = public_point(d)
    point = b"\x04" + _bytes32(x) + _bytes32(y)
    algorithm = _der_tlv(0x30, _oid_ec_public_key() + _oid_prime256v1())
    bit_string = _der_tlv(0x03, b"\x00" + point)
    return _der_tlv(0x30, algorithm + bit_string)


def public_key_spki_base64(d: int) -> str:
    return base64.b64encode(public_key_spki_der(d)).decode("ascii")


def private_key_pem(d: int) -> str:
    x, y = public_point(d)
    point = b"\x04" + _bytes32(x) + _bytes32(y)
    body = (
        _der_int(1)
        + _der_tlv(0x04, _bytes32(d))
        + _der_tlv(0xA0, _oid_prime256v1())
        + _der_tlv(0xA1, _der_tlv(0x03, b"\x00" + point))
    )
    der = _der_tlv(0x30, body)
    b64 = base64.b64encode(der).decode("ascii")
    lines = [b64[i:i + 64] for i in range(0, len(b64), 64)]
    return "-----BEGIN EC PRIVATE KEY-----\n" + "\n".join(lines) + "\n-----END EC PRIVATE KEY-----\n"


def generate_private_scalar() -> int:
    import secrets
    while True:
        d = int.from_bytes(secrets.token_bytes(32), "big")
        if 1 <= d < N:
            return d


# --------------------------- ECDSA sign / verify ----------------------------

def _rfc6979_nonce(d: int, digest: bytes) -> int:
    x = _bytes32(d)
    h1 = _bytes32(int.from_bytes(digest, "big") % N)
    v = b"\x01" * 32
    k = b"\x00" * 32
    k = hmac.new(k, v + b"\x00" + x + h1, hashlib.sha256).digest()
    v = hmac.new(k, v, hashlib.sha256).digest()
    k = hmac.new(k, v + b"\x01" + x + h1, hashlib.sha256).digest()
    v = hmac.new(k, v, hashlib.sha256).digest()
    while True:
        v = hmac.new(k, v, hashlib.sha256).digest()
        candidate = int.from_bytes(v, "big")
        if 1 <= candidate < N:
            return candidate
        k = hmac.new(k, v + b"\x00", hashlib.sha256).digest()
        v = hmac.new(k, v, hashlib.sha256).digest()


def sign_bytes(d: int, message: bytes) -> bytes:
    digest = hashlib.sha256(message).digest()
    e = int.from_bytes(digest, "big")
    k = _rfc6979_nonce(d, digest)
    point = _point_mul(k, (GX, GY))
    if point is None:
        raise ValueError("invalid nonce")
    r = point[0] % N
    if r == 0:
        raise ValueError("invalid signature r")
    s = (_inv(k, N) * (e + r * d)) % N
    if s == 0:
        raise ValueError("invalid signature s")
    if s > N // 2:
        s = N - s
    der = _der_tlv(0x30, _der_int(r) + _der_int(s))
    return der


def _parse_der_signature(der: bytes) -> tuple[int, int]:
    tag, content, end = _der_read(der, 0)
    if tag != 0x30 or end != len(der):
        raise ValueError("invalid DER signature")
    children = _der_children(content)
    if len(children) != 2 or children[0][0] != 0x02 or children[1][0] != 0x02:
        raise ValueError("invalid DER signature")
    return _int_from_bytes(children[0][1]), _int_from_bytes(children[1][1])


def verify_bytes(public_key: tuple[int, int], message: bytes, der: bytes) -> bool:
    try:
        r, s = _parse_der_signature(der)
        if not (1 <= r < N and 1 <= s < N):
            return False
        digest = hashlib.sha256(message).digest()
        e = int.from_bytes(digest, "big")
        w = _inv(s, N)
        p1 = _point_mul((e * w) % N, (GX, GY))
        p2 = _point_mul((r * w) % N, public_key)
        point = _point_add(p1, p2)
        return point is not None and point[0] % N == r
    except Exception:
        return False


def sign_index(index: dict[str, Any], private_key: str) -> dict[str, Any]:
    d = parse_private_key(private_key)
    signature = sign_bytes(d, payload_bytes(index))
    result = {k: v for k, v in index.items() if k != "signature"}
    result["signature"] = {"alg": ALG, "value": base64.b64encode(signature).decode("ascii")}
    return result


def verify_index(index: dict[str, Any], public_key_spki_base64: str) -> bool:
    if not has_signature(index):
        return False
    value = index["signature"]["value"].strip()
    try:
        der = base64.b64decode(value, validate=True)
        # Import SPKI only to validate the encoding shape; extract the point directly.
        spki = base64.b64decode(public_key_spki_base64, validate=True)
        tag, content, end = _der_read(spki, 0)
        if tag != 0x30 or end != len(spki):
            return False
        children = _der_children(content)
        if len(children) != 2 or children[1][0] != 0x03:
            return False
        bits = children[1][1]
        if len(bits) != 66 or bits[0] != 0 or bits[1] != 4:
            return False
        point = (_int_from_bytes(bits[2:34]), _int_from_bytes(bits[34:66]))
        return verify_bytes(point, payload_bytes(index), der)
    except Exception:
        return False
