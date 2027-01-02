import json, os, random, threading, tempfile, shutil, re, time, struct, hashlib, gzip, zlib, base64, subprocess
import calendar, datetime
import html as _html
import urllib.request, urllib.parse, urllib.error, http.client
from http.server import BaseHTTPRequestHandler, HTTPServer
from socketserver import ThreadingMixIn
import yt_dlp








try:
    from yt_dlp.aes import aes_cbc_decrypt_bytes as _slow_aes_cbc_decrypt_bytes, unpad_pkcs7
except Exception:
    _slow_aes_cbc_decrypt_bytes = None
    unpad_pkcs7 = None

_FAST_AES = {"loaded": False, "fn": None, "backend": "", "error": "", "last_error": ""}
_FAST_AES_LOCK = threading.Lock()


def _make_libcrypto_decrypt():
    """桌面端：ctypes 调 libcrypto（OpenSSL）的 EVP AES-128-CBC，无填充，
    与纯 Python 版本一样由调用方负责去 PKCS7 padding。"""
    import ctypes
    import ctypes.util
    import glob
    import sys as _sys

    candidates = []
    try:
        found = ctypes.util.find_library("crypto")
        if found:
            candidates.append(found)
    except Exception:
        pass
    if os.name == "nt":
        for base in (os.path.dirname(_sys.executable), getattr(_sys, "base_prefix", "")):
            dlls = os.path.join(base, "DLLs")
            if dlls and os.path.isdir(dlls):
                candidates.extend(glob.glob(os.path.join(dlls, "libcrypto*.dll")))
    else:
        candidates.extend(["libcrypto.so.3", "libcrypto.so.1.1", "libcrypto.so",
                           "libcrypto.3.dylib", "libcrypto.dylib"])
    lib = None
    for name in candidates:
        if not name:
            continue
        try:
            lib = ctypes.CDLL(name)
            break
        except Exception:
            continue
    if lib is None:
        return None

    lib.EVP_CIPHER_CTX_new.restype = ctypes.c_void_p
    lib.EVP_aes_128_cbc.restype = ctypes.c_void_p
    lib.EVP_DecryptInit_ex.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p,
                                       ctypes.c_char_p, ctypes.c_char_p]
    lib.EVP_DecryptInit_ex.restype = ctypes.c_int
    lib.EVP_CIPHER_CTX_set_padding.argtypes = [ctypes.c_void_p, ctypes.c_int]
    lib.EVP_CIPHER_CTX_set_padding.restype = ctypes.c_int
    lib.EVP_DecryptUpdate.argtypes = [ctypes.c_void_p, ctypes.c_void_p,
                                      ctypes.POINTER(ctypes.c_int),
                                      ctypes.c_char_p, ctypes.c_int]
    lib.EVP_DecryptUpdate.restype = ctypes.c_int
    lib.EVP_DecryptFinal_ex.argtypes = [ctypes.c_void_p, ctypes.c_void_p,
                                        ctypes.POINTER(ctypes.c_int)]
    lib.EVP_DecryptFinal_ex.restype = ctypes.c_int
    lib.EVP_CIPHER_CTX_free.argtypes = [ctypes.c_void_p]
    lib.EVP_CIPHER_CTX_free.restype = None
    cipher = lib.EVP_aes_128_cbc()

    def _libcrypto_dec(data, key, iv):
        if len(key) != 16 or len(iv) != 16 or not data or len(data) % 16 != 0:
            raise ValueError("AES 参数异常")
        ctx = lib.EVP_CIPHER_CTX_new()
        if not ctx:
            raise RuntimeError("EVP_CIPHER_CTX_new failed")
        try:
            if lib.EVP_DecryptInit_ex(ctx, cipher, None, key, iv) != 1:
                raise RuntimeError("AES 初始化失败")
            lib.EVP_CIPHER_CTX_set_padding(ctx, 0)
            out = ctypes.create_string_buffer(len(data) + 16)
            outl = ctypes.c_int(0)
            if lib.EVP_DecryptUpdate(ctx, ctypes.cast(out, ctypes.c_void_p),
                                     ctypes.byref(outl), data, len(data)) != 1:
                raise RuntimeError("AES 解密失败")
            fin = ctypes.c_int(0)
            finp = ctypes.cast(ctypes.addressof(out) + outl.value, ctypes.c_void_p)
            if lib.EVP_DecryptFinal_ex(ctx, finp, ctypes.byref(fin)) != 1:
                raise RuntimeError("AES 收尾失败")
            return out.raw[:outl.value + fin.value]
        finally:
            lib.EVP_CIPHER_CTX_free(ctx)


    try:
        sample = bytes.fromhex("69c4e0d86a7b0430d8cdb78070b4c55a")
        got = _libcrypto_dec(sample, bytes.fromhex("000102030405060708090a0b0c0d0e0f"),
                             b"\x00" * 16)
        if got.hex() != "00112233445566778899aabbccddeeff":
            return None
    except Exception:
        return None
    return _libcrypto_dec


def _jbytes_to_bytes(out):
    """Chaquopy 的 Java byte[] 返回的是 jarray('b')；兼容新版 .tobytes() 与旧版 bytes()/list 转换。"""
    if isinstance(out, (bytes, bytearray)):
        return bytes(out)
    fn = getattr(out, "tobytes", None)
    if callable(fn):
        return bytes(fn())
    try:
        return bytes(memoryview(out))
    except Exception:
        return bytes(list(out))


def _build_fast_aes():
    errors = []

    try:
        from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

        def _cryptography_dec(data, key, iv):
            d = Cipher(algorithms.AES(key), modes.CBC(iv)).decryptor()
            return d.update(data) + d.finalize()
        _FAST_AES["backend"] = "cryptography"
        return _cryptography_dec
    except Exception as e:
        errors.append("cryptography: %s" % e)

    try:
        from java import jclass
        media_util = jclass("com.vsp.app.MediaUtil")

        def _java_dec(data, key, iv):

            return _jbytes_to_bytes(media_util.aesCbcDecrypt(data, key, iv))
        _FAST_AES["backend"] = "java"
        return _java_dec
    except Exception as e:
        errors.append("java: %s" % e)

    try:
        fn = _make_libcrypto_decrypt()
        if fn is not None:
            _FAST_AES["backend"] = "libcrypto"
            return fn
        errors.append("libcrypto: 不可用")
    except Exception as e:
        errors.append("libcrypto: %s" % e)
    _FAST_AES["backend"] = "slow"
    _FAST_AES["error"] = "; ".join(errors)
    return None


def fast_aes_status():
    """返回当前高速 AES 后端的自检状态（JSON），用于排查手机上解密退回纯 Python 的问题。"""
    _fast_aes_decrypt(b"\x00" * 16, b"\x00" * 16, b"\x00" * 16)
    return json.dumps({
        "backend": _FAST_AES.get("backend", ""),
        "error": _FAST_AES.get("error", ""),
        "lastError": _FAST_AES.get("last_error", ""),
        "fast": _FAST_AES.get("fn") is not None,
    }, ensure_ascii=False)


def _fast_aes_decrypt(data, key, iv):
    """返回 None 表示没有可用的高速实现，调用方退回纯 Python。"""
    if not _FAST_AES["loaded"]:
        with _FAST_AES_LOCK:
            if not _FAST_AES["loaded"]:
                try:
                    fn = _build_fast_aes()
                    if fn is not None:


                        sample = bytes.fromhex("69c4e0d86a7b0430d8cdb78070b4c55a")
                        got = fn(sample, bytes.fromhex("000102030405060708090a0b0c0d0e0f"),
                                 b"\x00" * 16)
                        if not isinstance(got, (bytes, bytearray)) or bytes(got).hex() != "00112233445566778899aabbccddeeff":
                            _FAST_AES["error"] = "%s 自检失败: %r" % (_FAST_AES.get("backend"), got)
                            fn = None
                    _FAST_AES["fn"] = fn
                except Exception as e:
                    _FAST_AES["fn"] = None
                    _FAST_AES["error"] = "构建异常: %s" % e
                _FAST_AES["loaded"] = True
                try:
                    print("[vsp] fast aes backend=%s error=%s" % (
                        _FAST_AES.get("backend"), _FAST_AES.get("error")))
                except Exception:
                    pass
    fn = _FAST_AES["fn"]
    if fn is None:
        return None
    try:
        return bytes(fn(data, key, iv))
    except Exception as e:
        _FAST_AES["last_error"] = str(e)
        try:
            print("[vsp] fast aes failed: %s" % e)
        except Exception:
            pass
        return None





_private_dir = None
_state_dir = None
_download_dir = None
_cached_dir = None

VIDEO_AUDIO_EXTS = ('.mp4', '.webm', '.mkv', '.mov', '.m4v', '.avi', '.3gp', '.flv', '.ts',
                    '.mp3', '.m4a', '.aac', '.opus', '.flac', '.wav', '.ogg', '.m4b', '.aiff')
IMAGE_EXTS = ('.jpg', '.jpeg', '.png', '.webp', '.gif', '.bmp')
SKIP_EXTS = ('.json', '.part', '.ytdl', '.srt', '.vtt', '.ass', '.ssa', '.lrc',
             '.txt', '.description', '.nfo', '.tmp')



UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
MOBILE_UA = ("Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
             "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
HTML_HEADERS = {
    "User-Agent": UA,
    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.6",
}




_SITE_REFERERS = (
    ("bilibili.com", "https://www.bilibili.com/"),
    ("b23.tv", "https://www.bilibili.com/"),
    ("bilivideo.com", "https://www.bilibili.com/"),
    ("hdslb.com", "https://www.bilibili.com/"),
    ("douyin.com", "https://www.douyin.com/"),
    ("iesdouyin.com", "https://www.douyin.com/"),
    ("douyinvod.com", "https://www.douyin.com/"),
    ("douyinstatic.com", "https://www.douyin.com/"),
    ("snssdk.com", "https://www.douyin.com/"),
    ("amemv.com", "https://www.douyin.com/"),
    ("bytecdn.com", "https://www.douyin.com/"),
    ("kuaishou.com", "https://www.kuaishou.com/"),
    ("kwaicdn.com", "https://www.kuaishou.com/"),
    ("gifshow.com", "https://www.kuaishou.com/"),
    ("xiaohongshu.com", "https://www.xiaohongshu.com/"),
    ("xhscdn.com", "https://www.xiaohongshu.com/"),
    ("weibo.com", "https://weibo.com/"),
    ("weibo.cn", "https://m.weibo.cn/"),
    ("sinaimg.cn", "https://weibo.com/"),
    ("ixigua.com", "https://www.ixigua.com/"),
    ("ixiguavideo.com", "https://www.ixigua.com/"),
    ("zhihu.com", "https://www.zhihu.com/"),
    ("zhimg.com", "https://www.zhihu.com/"),
    ("v.qq.com", "https://v.qq.com/"),
    ("gtimg.com", "https://v.qq.com/"),
    ("iqiyi.com", "https://www.iqiyi.com/"),
    ("youku.com", "https://www.youku.com/"),
    ("ykimg.com", "https://v.youku.com/"),
    ("haokan.baidu.com", "https://haokan.baidu.com/"),
    ("acfun.cn", "https://www.acfun.cn/"),
    ("aixifan.com", "https://www.acfun.cn/"),
    ("huya.com", "https://www.huya.com/"),
    ("douyu.com", "https://www.douyu.com/"),
)
_USER_REFERERS = {}


def _referer_for(url):
    try:
        host = (urllib.parse.urlparse(url).hostname or "").lower()
    except Exception:
        return ""
    for key, ref in _USER_REFERERS.items():
        if host == key or host.endswith("." + key):
            return ref
    for key, ref in _SITE_REFERERS:
        if host.endswith(key):
            return ref
    return ""


def _headers_for(url, extra=None):
    headers = dict(HTML_HEADERS)
    ref = _referer_for(url)
    if ref:

        headers["Referer"] = ref
    if extra:
        headers.update(extra)
    return headers


def _play_headers(url):
    """给播放器 / 直链用的精简请求头：只要 UA 与站点 Referer。

    不能把 HTML_HEADERS 的 Accept 一起塞进来：Accept: text/html 会让某些
    CDN 或接口按「要网页」处理，返回 HTML 而不是媒体流。
    """
    headers = {"User-Agent": UA}
    ref = _referer_for(url)
    if ref:
        headers["Referer"] = ref
    return headers



_speed_limit_kbps = [0]



_net_proxy = [""]
_net_cookie_file = [""]


def set_network_options(proxy="", cookie_file=""):
    """设置代理与 Cookie 文件。传空字符串表示关闭对应选项。"""
    _net_proxy[0] = (proxy or "").strip()
    _net_cookie_file[0] = (cookie_file or "").strip()


    try:
        handlers = []
        if _net_proxy[0]:
            handlers.append(urllib.request.ProxyHandler({
                "http": _net_proxy[0], "https": _net_proxy[0]}))
        urllib.request.install_opener(urllib.request.build_opener(*handlers))
    except Exception:
        pass


def _cookie_header_for(target):
    """从导入的 cookies.txt 里取匹配域名的 Cookie，自实现请求也要带上登录态。"""
    path = _net_cookie_file[0]
    if not path or not os.path.isfile(path):
        return ""
    host = (target or "").strip()
    if "://" in host:
        host = urllib.parse.urlparse(host).hostname or ""
    host = host.lower().lstrip(".")
    if not host:
        return ""
    pairs = []
    now = time.time()
    try:
        with open(path, "r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                line = line.rstrip("\r\n")
                if line.startswith("#HttpOnly_"):
                    line = line[len("#HttpOnly_"):]
                elif not line or line.startswith("#"):
                    continue
                parts = line.split("\t")
                if len(parts) < 7:
                    continue
                domain = (parts[0] or "").strip().lower().lstrip(".")
                if not domain:
                    continue
                if host != domain and not host.endswith("." + domain):
                    continue
                try:
                    expires = int(parts[4] or 0)
                except Exception:
                    expires = 0
                if expires and expires < now:
                    continue
                if parts[5]:
                    pairs.append(parts[5] + "=" + (parts[6] or ""))
    except Exception:
        return ""
    return "; ".join(pairs)


def _valid_cookie_domain(domain):
    if not domain or len(domain) > 255 or ".." in domain:
        return False
    if any(ch.isspace() or ord(ch) < 32 or ord(ch) == 127 for ch in domain):
        return False
    if any(ch in "/\\:;=,@?#\'\"[]" for ch in domain):
        return False
    return bool(domain.lstrip("."))


def _valid_cookie_name(name):
    if not name or len(name) > 256:
        return False
    return not any(ch in "=;,\t\r\n" or ord(ch) < 32 or ord(ch) == 127 for ch in name)


def _valid_cookie_value(value):
    return len(value) <= 8192 and "\r" not in value and "\n" not in value and "\x00" not in value


def _valid_cookie_path(path):
    if not path:
        return True
    return path.startswith("/") and len(path) <= 1024 and "\r" not in path and "\n" not in path


def _normalize_cookie_expiry(value):
    try:
        expires = int(float(value or 0))
    except Exception:
        return 0
    if expires > 100000000000:
        expires //= 1000
    return expires


def parse_cookie_entries(text):
    """Parse Netscape cookies.txt (including #HttpOnly_ lines) or JSON cookie exports.

    Returns (entries, skipped). Each entry has domain/include_subdomains/path/secure/
    expires/name/value/httponly fields; cookie values are never logged.
    """
    entries = []
    skipped = 0
    raw = (text or "").strip()
    if not raw:
        return entries, skipped
    data = None
    if raw[0] in "[{":
        try:
            data = json.loads(raw)
        except Exception:
            data = None
    if isinstance(data, dict):
        data = data.get("cookies") or data.get("Cookies") or []
    if isinstance(data, list):
        for item in data:
            if not isinstance(item, dict):
                skipped += 1
                continue
            domain = str(item.get("domain") or "").strip()
            name = str(item.get("name") or "").strip()
            value = str(item.get("value") or "")
            path = str(item.get("path") or "/").strip() or "/"
            if (not _valid_cookie_domain(domain) or not _valid_cookie_name(name)
                    or not _valid_cookie_value(value) or not _valid_cookie_path(path)):
                skipped += 1
                continue
            expires = _normalize_cookie_expiry(item.get("expirationDate") or item.get("expires"))
            entries.append({
                "domain": domain,
                "include_subdomains": bool((item.get("hostOnly") is False) or domain.startswith(".")),
                "path": path,
                "secure": bool(item.get("secure")),
                "expires": expires,
                "name": name,
                "value": value,
                "httponly": bool(item.get("httpOnly")),
            })
        return entries, skipped
    for line in raw.splitlines():
        line = line.rstrip("\r")
        httponly = False
        if line.startswith("#HttpOnly_"):
            httponly = True
            line = line[len("#HttpOnly_"):]
        elif not line.strip() or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) < 7:
            skipped += 1
            continue
        domain = (parts[0] or "").strip()
        path = (parts[2] or "/").strip() or "/"
        name = (parts[5] or "").strip()
        value = (parts[6] or "").strip()
        if (not _valid_cookie_domain(domain) or not _valid_cookie_name(name)
                or not _valid_cookie_value(value) or not _valid_cookie_path(path)):
            skipped += 1
            continue
        entries.append({
            "domain": domain,
            "include_subdomains": parts[1].strip().upper() == "TRUE" or domain.startswith("."),
            "path": path,
            "secure": parts[3].strip().upper() == "TRUE",
            "expires": _normalize_cookie_expiry(parts[4]),
            "name": name,
            "value": value,
            "httponly": httponly,
        })
    return entries, skipped


def normalize_cookie_text(text):
    """Normalise imported cookies to Netscape cookies.txt; returns (text, entries, skipped)."""
    entries, skipped = parse_cookie_entries(text)
    lines = []
    for e in entries:
        prefix = "#HttpOnly_" if e.get("httponly") else ""
        domain = e["domain"]
        flag = "TRUE" if (e.get("include_subdomains") or domain.startswith(".")) else "FALSE"
        secure = "TRUE" if e.get("secure") else "FALSE"
        lines.append("\t".join([
            prefix + domain, flag, e.get("path") or "/", secure,
            str(e.get("expires") or 0), e["name"], e["value"],
        ]))
    body = "\n".join(lines) + ("\n" if lines else "")
    return body, entries, skipped


def _cookie_stats_dict(entries, skipped=0):
    now = time.time()
    domains = {}
    expired = 0
    for e in entries:
        domain = e["domain"].lstrip(".").lower()
        domains[domain] = domains.get(domain, 0) + 1
        if e.get("expires") and e["expires"] < now:
            expired += 1
    return {
        "count": len(entries),
        "expired": expired,
        "skipped": skipped,
        "domains": [{"domain": d, "count": c}
                    for d, c in sorted(domains.items(), key=lambda kv: (-kv[1], kv[0]))],
    }


def cookie_stats(source):
    """Return JSON stats for a cookies.txt file path or raw cookie text (no values leaked)."""
    if isinstance(source, os.PathLike):
        source = os.fspath(source)
    text = source
    if isinstance(source, str) and len(source) < 1024 and os.path.isfile(source):
        try:
            with open(source, "r", encoding="utf-8", errors="ignore") as f:
                text = f.read()
        except Exception:
            text = ""
    entries, skipped = parse_cookie_entries(text or "")
    return json.dumps(_cookie_stats_dict(entries, skipped), ensure_ascii=False)


def import_cookies(text, dest_path):
    """Atomically write normalised cookies to dest_path and return JSON stats."""
    if not dest_path:
        raise Exception("Cookie 文件路径为空")
    normalized, entries, skipped = normalize_cookie_text(text)
    if not entries:
        raise Exception("没有可用的 Cookie 条目（需要 Netscape cookies.txt 或浏览器导出的 JSON）")
    parent = os.path.dirname(os.path.abspath(dest_path))
    os.makedirs(parent, exist_ok=True)
    tmp = dest_path + ".tmp"
    with open(tmp, "w", encoding="utf-8", newline="\n") as f:
        f.write(normalized)
    os.replace(tmp, dest_path)
    try:
        os.chmod(dest_path, 0o600)
    except Exception:
        pass
    data = _cookie_stats_dict(entries, skipped)
    data["saved"] = len(entries)
    return json.dumps(data, ensure_ascii=False)


def set_speed_limit(kbps):
    try:
        _speed_limit_kbps[0] = max(0, int(kbps or 0))
    except Exception:
        _speed_limit_kbps[0] = 0


def _pace(tid, nbytes):
    """按全局限速Sleep一小会儿，避免自实现下载器绕过 yt-dlp 的 ratelimit。"""
    limit = _speed_limit_kbps[0]
    if not limit:
        return
    need = nbytes / max(1, limit * 1024.0)
    if need > 0:
        time.sleep(need)


def _ydl_opts(url, **over):
    """统一的 yt-dlp 选项：桌面 UA + 站点 Referer + 不写缓存目录。"""
    opts = {
        'quiet': True, 'no_warnings': True, 'noplaylist': True, 'skip_download': True,
        'nocheckcertificate': True, 'noprogress': True, 'concurrent_fragment_downloads': 1,
        'socket_timeout': 25, 'retries': 2, 'extractor_retries': 1,

        'cachedir': False,
        'http_headers': _play_headers(url),
    }
    if _speed_limit_kbps[0] > 0:
        opts['ratelimit'] = _speed_limit_kbps[0] * 1024
    if _net_proxy[0]:
        opts['proxy'] = _net_proxy[0]
    if _net_cookie_file[0] and os.path.isfile(_net_cookie_file[0]):
        opts['cookiefile'] = _net_cookie_file[0]
    opts.update(over)
    return opts



_SHORT_HOSTS = ("b23.tv", "v.douyin.com", "jx.douyin.com", "v.kuaishou.com", "xhslink.com", "t.cn")



_URL_IN_TEXT_RE = re.compile(r'https?://[^\s<>"\'\u4e00-\u9fff]+', re.I)


def _first_url(text):
    text = (text or "").strip()
    if not text:
        return ""
    m = _URL_IN_TEXT_RE.search(text)
    if not m:
        return text

    return m.group(0).replace("&amp;", "&").rstrip("，。！？、；：）》】”’.,;:!?)]}")


def _resolve_short(url):
    host = ""
    try:
        host = (urllib.parse.urlparse(url).hostname or "").lower()
    except Exception:
        return url
    if not any(host.endswith(h) for h in _SHORT_HOSTS):
        return url
    for method in ("HEAD", "GET"):
        try:
            req = urllib.request.Request(url, method=method, headers=_headers_for(url, {
                "Accept": "*/*", "User-Agent": MOBILE_UA}))
            with urllib.request.urlopen(req, timeout=20) as r:
                real = r.geturl()
            if real and real.startswith("http") and real != url:
                return real
        except Exception:
            continue
    return url



DIRECT_PREFIX = "url:"


IMG_PREFIX = "img:"

AUDIO_PREFIX = "audio:"


def _image_format(url, quality="图片", index=0):
    """统一的图片条目：formatId 携带真实地址，下载 / 预览都不再回查页面。"""
    ext = os.path.splitext(urllib.parse.urlparse(url or "").path)[1].lower().lstrip(".")
    if ext not in ("jpg", "jpeg", "png", "webp", "gif", "bmp"):
        ext = "jpg"
    return {
        "formatId": IMG_PREFIX + (url or ""),
        "ext": ext,
        "container": ext,
        "quality": quality,
        "width": None,
        "height": None,
        "bitrate": 0,
        "size": "-",
        "url": url or "",
        "vcodec": None,
        "acodec": None,
        "needsMerge": False,
    }


def _writable(path):
    try:
        os.makedirs(path, exist_ok=True)
        probe = os.path.join(path, ".vsp_write_test")
        with open(probe, "w", encoding="utf-8") as f:
            f.write("ok")
        os.remove(probe)
        return path
    except Exception:
        return None


def set_private_dir(path):
    """由 Java 层传入应用私有目录（不需要任何存储权限，必定可写）。"""
    global _private_dir, _cached_dir
    _private_dir = path
    _cached_dir = None
    _migrate_legacy_state_files()
    try:
        _sync_queue_settings(True)
    except Exception:
        pass
    return get_download_dir()


def set_download_dir(path):
    """由宿主指定用户可见的下载目录（Android 端指向公共 Download/VSP解析，相册可直接看到）。

    只影响下载产物，不改变引擎状态文件位置；目录不可写时 get_download_dir 会自动回落到私有目录。
    """
    global _download_dir, _cached_dir
    _download_dir = (path or "").strip() or None
    _cached_dir = None
    return get_download_dir()


def set_state_dir(path):
    """桌面命令行等宿主可单独指定引擎状态文件目录，避免与下载目录混在一起。"""
    global _state_dir
    _state_dir = (path or "").strip() or None
    try:
        _sync_queue_settings(True)
    except Exception:
        pass
    return _internal_dir()


def default_state_dir():
    """桌面命令行默认的引擎状态目录（%APPDATA%\\VSP解析\\engine 等）。"""
    if os.name == "nt":
        base = os.environ.get("APPDATA") or os.path.expanduser("~")
        return os.path.join(base, "VSP解析", "engine")
    base = os.environ.get("XDG_DATA_HOME") or os.path.join(os.path.expanduser("~"), ".local", "share")
    return os.path.join(base, "VSP解析", "engine")


_LEGACY_STATE_FILES = ("vsp_tasks.json", "vsp_rules.json", "vsp_control.json", "vsp_douyin.json")


def _migrate_state_from(dl, target=None):
    """把旧版本落在下载目录的引擎状态文件搬到当前状态目录（不覆盖已有文件）。"""
    target = target or _internal_dir()
    moved = 0
    try:
        if not dl or not os.path.isdir(dl):
            return 0
        if os.path.abspath(dl) == os.path.abspath(target):
            return 0
        for name in _LEGACY_STATE_FILES:
            src = os.path.join(dl, name)
            if not os.path.exists(src):
                continue
            dst = os.path.join(target, name)
            try:
                if not os.path.exists(dst):
                    shutil.move(src, dst)
                else:
                    os.remove(src)
                moved += 1
            except Exception:
                continue
    except Exception:
        pass
    return moved


def migrate_state_from(directory):
    """宿主可显式指定旧下载目录，把遗留的 vsp_tasks.json 等迁移到状态目录。"""
    return _migrate_state_from(directory, _internal_dir())


def _migrate_legacy_state_files():
    """老版本把 vsp_tasks.json 等写进了「下载」目录，启动时搬回私有目录并清掉残留。"""
    target = _internal_dir()
    candidates = [
        "/sdcard/Download",
        "/sdcard/Download/VSP解析",
        os.path.join(os.path.expanduser("~"), "Downloads", "VSP解析"),
    ]
    for dl in candidates:
        _migrate_state_from(dl, target)


def get_download_dir():
    """优先宿主指定的下载目录，其次私有目录，最后共享 Download / 临时目录；任何一步失败都不影响导入。"""
    global _cached_dir
    if _cached_dir:
        return _cached_dir
    for candidate in (_download_dir, _private_dir, "/sdcard/Download/VSP解析",
                      os.path.join(tempfile.gettempdir(), "VSP解析")):
        if not candidate:
            continue
        ok = _writable(candidate)
        if ok:
            _cached_dir = ok
            return ok
    _cached_dir = tempfile.gettempdir()
    return _cached_dir


def pick_media(paths):
    """从 yt-dlp 产物中挑出真正的媒体文件。

    下载目录里常混有 .info.json / 字幕 / .part / 缩略图，直接取 files[0]
    会把元数据文件当成视频保存，导致任务 filename 错误、app 内「打开」不可用。
    """
    av, images = [], []
    for p in paths:
        if not os.path.isfile(p):
            continue
        low = os.path.basename(p).lower()
        ext = os.path.splitext(low)[1]
        if low.endswith(('.part', '.ytdl')) or ext in SKIP_EXTS:
            continue
        if ext in VIDEO_AUDIO_EXTS:
            av.append(p)
        elif ext in IMAGE_EXTS:
            images.append(p)
    pool = av or images
    return max(pool, key=os.path.getsize) if pool else None


_ILLEGAL_NAME_RE = re.compile(r'[<>:"/\\|?*\x00-\x1f\x7f]')
_RESERVED_NAMES = {
    "CON", "PRN", "AUX", "NUL",
    *(f"COM{i}" for i in range(1, 10)),
    *(f"LPT{i}" for i in range(1, 10)),
}


def _strip_invalid_segment(text):
    return _ILLEGAL_NAME_RE.sub("_", str(text or ""))


def _clean_segment(segment, max_len=80, keep_ext=""):
    """把单个路径片段清洗成 Windows / Android 都安全的名称。"""
    seg = _strip_invalid_segment(segment).strip().rstrip(". ").strip()
    if not seg or not seg.strip("."):
        return ""
    first = seg.split(".", 1)[0].strip().upper()
    if first in _RESERVED_NAMES:
        seg = "_" + seg
    keep_ext = keep_ext if (keep_ext and seg.lower().endswith(keep_ext.lower())) else ""
    if max_len and len(seg) > max_len:
        if keep_ext and len(keep_ext) < max_len:
            stem = seg[:-len(keep_ext)].rstrip(". ")
            seg = stem[:max_len - len(keep_ext)].rstrip(". ") + keep_ext
        else:
            seg = seg[:max_len].rstrip(". ")
    return seg if seg and seg.strip(".") else ""


def _safe_name(title, ext):
    name = _clean_segment(title or "", 80) or "cover"
    return name + (ext or "")


def _template_fields(task):
    """模板变量：路径分隔符在变量值里要被替换掉，只有模板本身能创建子目录。"""
    def field(key):
        return _strip_invalid_segment(task.get(key) or "").strip()[:80]

    source = field("source")
    index_value = task.get("index")
    if index_value is None:
        index_value = task.get("playlistIndex")
    try:
        index_value = max(1, int(index_value or 1))
    except Exception:
        index_value = 1
    date_value = str(task.get("date") or task.get("uploadDate") or "").strip()
    if not re.match(r"^\d{8}$", date_value):
        date_value = time.strftime("%Y%m%d")
    ext = str(task.get("_ext") or "").strip().lstrip(".")
    return {
        "title": field("title"),
        "id": field("id") or field("media_id"),
        "uploader": field("uploader"),

        "quality": field("quality") or ("" if "url:" in str(task.get("formatId") or "") else field("formatId")),
        "source": source,
        "site": source,
        "date": date_value,
        "index": index_value,
        "ext": ext,
    }


def _target_name(task, fpath):
    """按命名模板生成相对保存路径，支持 {title}/{id}/{uploader}/{quality}/
    {source}/{site}/{date}/{ext}/{index}，可用 / 或 \\ 创建安全子目录。"""
    ext = os.path.splitext(fpath)[1].lower()
    if not re.match(r"^\.[0-9a-z]{1,10}$", ext or ""):
        ext = ""
    fallback = os.path.basename(fpath or "") or ("download" + (ext or ".mp4"))
    template = str(task.get("nameTemplate") or "").strip()
    if not template:
        return _clean_segment(fallback, 120, ext) or ("download" + (ext or ".mp4"))
    raw = template.replace("\\", "/")
    if raw.endswith("/"):
        raw += fallback
    fields = _template_fields(task)
    fields["ext"] = ext.lstrip(".")
    try:
        rendered = raw.format(**fields)
    except Exception:
        rendered = raw
    parts = [p for p in str(rendered).replace("\\", "/").split("/")
             if p not in ("", ".", "..")]
    if not parts:
        parts = [fallback]
    dirs = []
    for part in parts[:-1]:
        seg = _clean_segment(part, 60)
        if seg:
            dirs.append(seg)
    filename = _clean_segment(parts[-1], 120)
    if not filename:
        filename = _clean_segment(fallback, 120) or ("download" + (ext or ".mp4"))
    if ext and not filename.lower().endswith(ext):
        filename = _clean_segment(filename + ext, 120, ext)
    if len(dirs) > 4:
        dirs = dirs[:3] + [_clean_segment("_".join(dirs[3:]), 60) or "folder"]
    rel = "/".join(dirs + [filename])
    if len(rel.encode("utf-8")) > 240:

        filename = _clean_segment(filename, 100, ext) or ("download" + (ext or ".mp4"))
        while dirs and len(("/".join(dirs + [filename])).encode("utf-8")) > 220:
            dirs.pop(0)
        rel = "/".join(dirs + [filename])
    return rel


def _safe_dest_path(target_dir, rel):
    """把模板生成的相对路径安全地落到 target_dir 下，拒绝目录穿越并建好父目录。"""
    base = os.path.realpath(target_dir)
    raw_rel = str(rel or "")
    if (raw_rel.startswith(("/", "\\")) or re.match(r"^[A-Za-z]:", raw_rel)
            or "\x00" in raw_rel):
        raise ValueError("非法的保存路径")
    rel_text = raw_rel.replace("\\", "/")
    parts = [p for p in rel_text.split("/") if p not in ("", ".")]
    if not parts or any(p == ".." for p in parts):
        raise ValueError("非法的保存路径")
    if any((":" in p) for p in parts):
        raise ValueError("非法的保存路径")
    candidate = os.path.realpath(os.path.join(base, *parts))
    if os.path.commonpath([base, candidate]) != base or candidate == base:
        raise ValueError("非法的保存路径")
    os.makedirs(os.path.dirname(candidate), exist_ok=True)
    return candidate


def human_size(n):
    if not n or n <= 0:
        return "-"
    units = ["B", "KB", "MB", "GB"]
    i = 0
    while n >= 1024 and i < len(units) - 1:
        n /= 1024
        i += 1
    return f"{n:.1f} {units[i]}"









_MEDIA_RE = re.compile(
    r'https?://[^\s"\'\\<>\u4e00-\u9fff]+?\.(?:m3u8|mp4|m4v|webm|flv|mov|mkv)'
    r'(?:\?[^\s"\'\\<>\u4e00-\u9fff]*)?', re.I)
_REL_RE = re.compile(
    r'["\'](/(?!/)[^"\'\s<>]+?\.(?:m3u8|mp4|m4v|webm|flv))(\?[^"\']*)?["\']', re.I)
_IFRAME_RE = re.compile(r'<iframe[^>]+src=["\']([^"\']+)["\']', re.I)
_TITLE_RE = re.compile(r'<title[^>]*>(.*?)</title>', re.I | re.S)
_OG_RE = lambda prop: re.compile(
    r'<meta[^>]+(?:property|name)=["\']%s["\'][^>]+content=["\']([^"\']+)["\']' % prop, re.I)
_JSONLD_RE = re.compile(r'"contentUrl"\s*:\s*"([^"]+)"', re.I)


def _fetch(url, referer=""):
    headers = _headers_for(url, {"Referer": referer} if referer else None)
    cookie = _cookie_header_for(url)
    if cookie and "Cookie" not in headers:
        headers["Cookie"] = cookie
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=25) as r:
        raw = r.read(4 * 1024 * 1024)
        charset = r.headers.get_content_charset()
    if not charset:
        m = re.search(br'charset=["\']?([\w-]+)', raw[:4096])
        charset = m.group(1).decode("ascii", "ignore") if m else "utf-8"
    return raw.decode(charset or "utf-8", "ignore")


def _unescape(text):
    """DPlayer 一类播放器把配置塞在 data-config 里，斜杠和 amp 都是转义的。"""
    return (text.replace('\\/', '/')
                .replace('\\u002F', '/').replace('\\u002f', '/')
                .replace('\\u0026', '&').replace('&amp;', '&'))


def _scan_media(text, base=""):
    found = []
    t = _unescape(text)
    for m in _MEDIA_RE.finditer(t):
        u = m.group(0)
        if u not in found:
            found.append(u)
    if base:
        for m in _REL_RE.finditer(t):

            u = urllib.parse.urljoin(base, m.group(1) + (m.group(2) or ""))
            if u not in found:
                found.append(u)
    return found


def _ext_of(url):
    path = urllib.parse.urlparse(url).path
    return (os.path.splitext(path)[1] or ".mp4").lower()


def _direct_format(url, index):
    ext = _ext_of(url).lstrip(".")
    is_hls = ext == "m3u8"
    return {
        "formatId": DIRECT_PREFIX + url,


        "ext": ext,
        "container": ext,
        "quality": "HLS 在线流" if is_hls else "页面直链 " + ext.upper(),
        "width": None,
        "height": None,
        "bitrate": 0,
        "size": "-",
        "url": url,
        "vcodec": "h264",
        "acodec": "aac",
        "needsMerge": False,
    }


def _html_unescape_attr(text):
    return (text.replace('&quot;', '"').replace('&#39;', "'")
                .replace('&lt;', '<').replace('&gt;', '>').replace('&amp;', '&'))


_AUTH_QUERY_KEYS = {
    "auth_key", "authkey", "token", "sign", "signature", "sig", "expires", "expire",
    "e", "n", "s", "ts", "timestamp", "nonce", "key", "k", "hdntl",
    "start", "end", "range", "br", "quality",
}


def _url_key(url):
    """同一段视频的多个签名地址只差鉴权参数，按 host+path+业务参数归一化去重。

    不能直接把 query 全丢掉：有些站点用 ?id=1 / ?id=2 区分不同视频，
    全丢会把两段不同的视频合成一段。
    """
    try:
        p = urllib.parse.urlsplit(url)
        keep = []
        for k, v in urllib.parse.parse_qsl(p.query, keep_blank_values=True):
            if k.lower() in _AUTH_QUERY_KEYS:
                continue
            keep.append((k, v))
        return (p.netloc.lower(), p.path, tuple(sorted(keep)))
    except Exception:
        return (url or "", "", ())


def _player_config_urls(text, base_url=""):
    """DPlayer 一类播放器把整段配置塞在 data-config 里。

    一篇文章挂多个播放器时，每个 data-config 就是一段视频；同一段视频还会带
    video / video_h265 两套编码地址。以前直接对整页正则扫 m3u8，会把同一视频的
    两套地址当成两条结果，还会把“广告位”里的地址一起算进来——表现就是重复 + 少几段。
    """
    out = []
    blocks = re.findall(r"data-config=(['\"])(.*?)\1", text, re.S)
    for _, raw in blocks:
        cfg_text = _html_unescape_attr(_unescape(raw))
        try:
            cfg = json.loads(cfg_text)
        except Exception:
            continue
        picked = ""
        for key in ("video", "video_h265"):
            node = cfg.get(key)
            if isinstance(node, dict):
                u = node.get("url") or node.get("src") or ""
                if isinstance(u, str) and u:
                    picked = u
                    break
        if not picked:
            continue
        if picked.startswith("//"):
            picked = "https:" + picked
        elif picked.startswith("/") and base_url:
            picked = urllib.parse.urljoin(base_url, picked)
        if picked.startswith("http") and picked not in out:
            out.append(picked)
    return out


def _x_status_parse(url):
    """X/Twitter 单条推文兜底：不登录时 yt-dlp 常被 guest token 挡住，
    官方 syndication 接口通常仍能拿到视频/图片直链。失败就返回 None，继续走原流程。"""
    if not _host_is(url, "x.com", "twitter.com", "mobile.twitter.com"):
        return None
    m = re.search(r"/status(?:es)?/(\d+)", urllib.parse.urlparse(url).path or "", re.I)
    if not m:
        return None
    status_id = m.group(1)
    try:
        raw = _fetch("https://cdn.syndication.twimg.com/tweet-result?id=%s&token=x" % status_id)
        tweet = json.loads(raw)
    except Exception:
        return None
    if not isinstance(tweet, dict):
        return None

    videos, images = [], []
    thumb = ""
    media = tweet.get("mediaDetails") or []
    for item in media:
        if not isinstance(item, dict):
            continue
        media_url = str(item.get("media_url_https") or item.get("media_url") or "")
        if media_url and not thumb:
            thumb = media_url
        kind = str(item.get("type") or "")
        if kind == "photo":
            if media_url:
                images.append(_image_format(media_url, "图片", len(images)))
            continue
        if kind not in ("video", "animated_gif"):
            continue
        info = item.get("video_info") or {}
        variants = []
        for v in (info.get("variants") or []):
            if not isinstance(v, dict):
                continue
            u = str(v.get("url") or "")
            if not u.startswith("http"):
                continue
            if "m3u8" in u.lower():
                continue
            variants.append((int(v.get("bitrate") or 0), u))
        if not variants:
            continue
        variants.sort(reverse=True)
        fmt = _direct_format(variants[0][1], len(videos))
        fmt["quality"] = "X 视频"
        videos.append(fmt)

    if not videos and not images:
        return None
    text = re.sub(r"\s+", " ", str(tweet.get("text") or "")).strip()
    return {
        "title": text[:120] or ("X / @" + str(tweet.get("user_screen_name") or "")),
        "id": status_id,
        "uploader": str(tweet.get("user_name") or tweet.get("user_screen_name") or ""),
        "duration": 0,
        "thumbnail": thumb,
        "description": text,
        "webpageUrl": url,
        "videos": videos,
        "audios": [],
        "images": images,
        "subtitles": [],
        "source": "x",
        "isLive": False,
        "playlistCount": 0,
        "pageCount": 0,
    }


def _generic_parse(url):
    """yt-dlp 不认的页面：直接从 HTML 里挖媒体直链。"""
    try:
        html = _fetch(url)
    except Exception as e:
        raise Exception(f"页面无法访问（{str(e)[:80]}）")

    title = ""
    m = _OG_RE("og:title").search(html)
    if m:
        title = m.group(1).strip()
    if not title:
        m = _TITLE_RE.search(html)
        if m:
            title = re.sub(r'\s+', ' ', m.group(1)).strip()

    thumb = ""
    for prop in ("og:image", "twitter:image"):
        m = _OG_RE(prop).search(html)
        if m:
            thumb = _unescape(m.group(1)).strip()
            break


    if thumb:
        low_thumb = thumb.lower()
        if any(k in low_thumb for k in ("social-default", "placeholder", "no-image",
                                        "noimage", "default-cover", "default_cover",
                                        "default-og", "share-default")):
            thumb = ""


    media = _player_config_urls(html, url)


    for prop in ("og:video:secure_url", "og:video:url", "og:video", "twitter:player:stream"):
        m = _OG_RE(prop).search(html)
        if not m:
            continue
        u = _unescape(m.group(1)).strip()
        if u.startswith("//"):
            u = "https:" + u
        elif u.startswith("/"):
            u = urllib.parse.urljoin(url, u)
        if u.startswith("http") and u not in media:
            media.insert(0, u)
    if media:
        for m in _JSONLD_RE.finditer(_unescape(html)):
            u = m.group(1)
            if u.startswith("http") and u not in media:
                media.append(u)
    else:
        media = _scan_media(html, url)
        for m in _JSONLD_RE.finditer(_unescape(html)):
            u = m.group(1)
            if u.startswith("http") and u not in media:
                media.append(u)


        iframes = []
        for m in _IFRAME_RE.finditer(html):
            src = _unescape(m.group(1)).strip()
            if src.startswith("//"):
                src = "https:" + src
            elif src.startswith("/"):
                src = urllib.parse.urljoin(url, src)
            if src.startswith("http") and src not in iframes:
                iframes.append(src)
        for frame in iframes[:2]:
            try:
                inner = _fetch(frame, referer=url)
            except Exception:
                continue
            for u in _scan_media(inner, frame):
                if u not in media:
                    media.append(u)
            for u in _scan_media(inner, url):
                if u not in media:
                    media.append(u)


    cleaned = []
    seen_keys = set()
    for u in media:
        low = u.lower()
        if any(k in low for k in (".gif", "/1x1", "pixel.", "spacer.", "blank.")):
            continue
        key = _url_key(u)
        if key in seen_keys:
            continue
        seen_keys.add(key)
        cleaned.append(u)


    videos = [_direct_format(u, i) for i, u in enumerate(cleaned[:60])]

    if len(videos) > 1:
        for i, v in enumerate(videos):
            v["quality"] = (v.get("quality") or "视频") + f" · 第{i + 1}段"
    host = urllib.parse.urlparse(url).hostname or ""
    return {
        "title": title or host,
        "id": "",
        "uploader": host,
        "duration": 0,
        "thumbnail": thumb,
        "description": "",
        "webpageUrl": url,
        "videos": videos,
        "audios": [],
        "images": ([_image_format(thumb, "封面")] if thumb else []),
        "source": "generic",
    }















_DY_ID_RE = re.compile(r'/(?:share/)?(?:video|note|slides|forward)/(\d{15,25})')


_DY_QUERY_ID_RE = re.compile(r'[?&](?:modal_id|vid|aweme_id)=(\d{15,25})(?:[&#]|$)')
_DY_WEB_UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
              "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")

_DY_AC_NONCE = "06b18e1da006fabe087e0"
_DY_AC_SIGNATURE = "_02B4Z6wo00f01MQRZ2QAAIDASlwRUA3VZJzEMWPAAFoi13"
_DY_STATE_NAME = "vsp_douyin.json"
_DY_IDENTITY_TTL = 2 * 3600
_DY_MS_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+-"


def _cookie_header(jar):
    return "; ".join("%s=%s" % (k, v) for k, v in jar.items() if v)


def _absorb_cookies(headers, jar):
    for raw in headers.get_all("Set-Cookie") or []:
        first = raw.split(";", 1)[0]
        if "=" not in first:
            continue
        name, value = first.split("=", 1)
        name, value = name.strip(), value.strip()
        if name and value:
            jar[name] = value


def _douyin_http(url, jar=None, extra=None, read_limit=None, timeout=25):
    headers = {
        "User-Agent": _DY_WEB_UA,
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language": "zh-CN,zh;q=0.9",
    }
    if jar:
        headers["Cookie"] = _cookie_header(jar)
    if extra:
        headers.update(extra)
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        raw = r.read(read_limit) if read_limit else r.read()
        return r.status, raw, r.headers


def _douyin_state_file():
    try:
        return os.path.join(_internal_dir(), _DY_STATE_NAME)
    except Exception:
        return ""


def _douyin_load_identity():
    path = _douyin_state_file()
    if not path or not os.path.isfile(path):
        return None
    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
        if not isinstance(data, dict) or not data.get("uifid") or not data.get("ttwid"):
            return None
        data["at"] = float(data.get("at") or 0)
        return data
    except Exception:
        return None


def _douyin_save_identity(identity):
    path = _douyin_state_file()
    if not path:
        return
    try:
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(identity, f, ensure_ascii=False)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    except Exception:
        pass


def _douyin_imported_cookies():
    """读取设置页导入的 cookies.txt 里属于 douyin.com 的 Cookie。"""
    path = _net_cookie_file[0]
    if not path or not os.path.isfile(path):
        return {}
    jar = {}
    try:
        with open(path, "r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                line = line.rstrip("\n")
                if line.startswith("#HttpOnly_"):
                    line = line[len("#HttpOnly_"):]
                elif not line or line.startswith("#"):
                    continue
                parts = line.split("\t")
                if len(parts) >= 7 and "douyin" in parts[0]:
                    jar[parts[5]] = parts[6]
    except Exception:
        return {}
    return jar


def _douyin_mint_identity(item_id):
    jar = {"__ac_nonce": _DY_AC_NONCE, "__ac_signature": _DY_AC_SIGNATURE}
    last = ""


    pages = (
        "https://www.douyin.com/",
        "https://www.douyin.com/video/%s" % item_id,
        "https://www.iesdouyin.com/share/video/%s/" % item_id,
    )
    for page in pages:
        try:
            _st, _raw, headers = _douyin_http(
                page, jar, extra={"Referer": "https://www.douyin.com/"},
                read_limit=262144)
        except Exception as e:
            last = str(e)
            continue
        _absorb_cookies(headers, jar)
        if (jar.get("UIFID") or jar.get("UIFID_TEMP")) and jar.get("ttwid"):
            break
    full = jar.get("UIFID") or ""
    temp = jar.get("UIFID_TEMP") or ""
    uifid = full or temp
    ttwid = jar.get("ttwid") or ""
    if not uifid or not ttwid:
        raise Exception("抖音游客身份获取失败" + ("：" + last if last else ""))
    ident = {
        "uifid": uifid,
        "full": full,
        "temp": temp,
        "ttwid": ttwid,
        "web_id": jar.get("s_v_web_id") or "",
        "at": time.time(),
    }
    _douyin_save_identity(ident)
    return ident


def _douyin_identity(item_id, force=False):
    if not force:
        imported = _douyin_imported_cookies()
        uifid = (imported.get("UIFID") or imported.get("UIFID_TEMP")
                 or imported.get("uifid") or imported.get("uifid_temp") or "")
        ttwid = imported.get("ttwid") or ""
        if uifid and ttwid:
            return {
                "uifid": uifid,
                "full": imported.get("UIFID") or "",
                "temp": imported.get("UIFID_TEMP") or "",
                "ttwid": ttwid,
                "web_id": imported.get("s_v_web_id") or "",
                "at": time.time(),
                "imported": True,
            }
        cached = _douyin_load_identity()
        if cached and time.time() - cached["at"] < _DY_IDENTITY_TTL:
            return cached
    return _douyin_mint_identity(item_id)


def _douyin_api_params(item_id):
    token = "".join(random.choice(_DY_MS_ALPHABET) for _ in range(126)) + "=="
    return [
        ("device_platform", "webapp"), ("aid", "6383"), ("channel", "channel_pc_web"),
        ("aweme_id", item_id), ("request_source", "600"), ("origin_type", "video_page"),
        ("update_version_code", "170400"), ("pc_client_type", "1"),
        ("pc_libra_divert", "Windows"), ("support_h265", "1"), ("support_dash", "1"),
        ("cpu_core_num", "8"), ("version_code", "190500"), ("version_name", "19.5.0"),
        ("cookie_enabled", "true"), ("screen_width", "1920"), ("screen_height", "1080"),
        ("browser_language", "zh-CN"), ("browser_platform", "Win32"),
        ("browser_name", "Chrome"), ("browser_version", "120.0.0.0"),
        ("browser_online", "true"), ("engine_name", "Blink"), ("engine_version", "120.0.0.0"),
        ("os_name", "Windows"), ("os_version", "10"), ("device_memory", "8"),
        ("platform", "PC"), ("msToken", token),
    ]


def _douyin_signed_json(path, params, identity, referer, label, read_limit=6 * 1024 * 1024):
    from abogus import ABogus, DEFAULT_BROWSER_INFO
    from websign import encode_pairs, sign

    query = encode_pairs(params)
    bogus = ABogus(_DY_WEB_UA, browser_info=DEFAULT_BROWSER_INFO).get_value(query)
    signed, _sig, _headers = sign(params + [("a_bogus", bogus)], identity["uifid"])

    jar = dict(_douyin_imported_cookies())
    for name, value in (
            ("ttwid", identity.get("ttwid") or ""),
            ("UIFID", identity.get("full") or ""),
            ("UIFID_TEMP", identity.get("temp") or ""),
            ("s_v_web_id", identity.get("web_id") or "")):
        if value:
            jar[name] = value

    url = "https://www.douyin.com" + path + "?" + signed
    headers = {
        "Accept": "application/json, text/plain, */*",
        "Referer": referer,
    }
    try:
        _st, raw, _h = _douyin_http(
            url, jar, extra=headers, read_limit=read_limit)
    except urllib.error.HTTPError as e:
        try:
            detail = e.read().decode("utf-8", "replace")[:160]
        except Exception:
            detail = ""
        raise Exception("%s HTTP %s%s" % (label, e.code, (" " + detail) if detail else ""))
    if not raw:
        raise Exception(label + "返回为空")
    try:
        obj = json.loads(raw.decode("utf-8", "replace"))
    except Exception:
        raise Exception(label + "返回的不是 JSON")
    if not isinstance(obj, dict):
        raise Exception(label + "返回格式不正确")
    return obj


def _douyin_signed_detail(item_id, identity):
    obj = _douyin_signed_json(
        "/aweme/v1/web/aweme/detail/", _douyin_api_params(item_id), identity,
        "https://www.douyin.com/video/%s" % item_id, "抖音详情接口")
    detail = obj.get("aweme_detail")
    if isinstance(detail, dict) and detail:
        return detail
    msg = obj.get("status_msg")
    raise Exception("抖音详情接口没有返回作品信息" + ("：" + str(msg) if msg else ""))


def _douyin_user_sec_uid(url):
    """从抖音用户主页链接里取 sec_uid；/user/self 或非用户主页返回空串。"""
    try:
        parsed = urllib.parse.urlparse(str(url or ""))
    except Exception:
        return ""
    host = (parsed.hostname or "").lower()
    if not (host.endswith("douyin.com") or host.endswith("iesdouyin.com")):
        return ""
    m = re.search(r"/(?:share/)?user/([^/?#]+)", parsed.path or "", re.I)
    if m:
        uid = urllib.parse.unquote(m.group(1)).strip()
        if uid and uid.lower() != "self":
            return uid
    q = urllib.parse.parse_qs(parsed.query or "")
    uid = (q.get("sec_uid") or q.get("sec_user_id") or [""])[0].strip()
    if uid and uid.lower() != "self":
        return urllib.parse.unquote(uid)
    return ""


def _douyin_user_post_params(sec_uid, cursor, count):
    token = "".join(random.choice(_DY_MS_ALPHABET) for _ in range(126)) + "=="
    return [
        ("device_platform", "webapp"), ("aid", "6383"), ("channel", "channel_pc_web"),
        ("sec_user_id", str(sec_uid)), ("max_cursor", str(cursor)),
        ("count", str(count)), ("publish_video_strategy_type", "2"),
        ("from_user_page", "1"), ("locate_query", "false"),
        ("need_time_list", "1"), ("show_live_replay_strategy", "1"),
        ("time_list_query", "0"), ("whale_cut_token", ""),
        ("request_source", "0"), ("origin_type", "user_page"),
        ("update_version_code", "170400"), ("pc_client_type", "1"),
        ("pc_libra_divert", "Windows"), ("support_h265", "1"), ("support_dash", "1"),
        ("cpu_core_num", "8"), ("version_code", "190500"), ("version_name", "19.5.0"),
        ("cookie_enabled", "true"), ("screen_width", "1920"), ("screen_height", "1080"),
        ("browser_language", "zh-CN"), ("browser_platform", "Win32"),
        ("browser_name", "Chrome"), ("browser_version", "120.0.0.0"),
        ("browser_online", "true"), ("engine_name", "Blink"), ("engine_version", "120.0.0.0"),
        ("os_name", "Windows"), ("os_version", "10"), ("device_memory", "8"),
        ("platform", "PC"), ("downlink", "10"), ("effective_type", "4g"),
        ("round_trip_time", "0"), ("msToken", token),
    ]


def _douyin_user_posts_page(sec_uid, cursor, identity):
    return _douyin_signed_json(
        "/aweme/v1/web/aweme/post/",
        _douyin_user_post_params(sec_uid, cursor, 20), identity,
        "https://www.douyin.com/user/%s" % urllib.parse.quote(str(sec_uid), safe=""),
        "抖音用户主页接口", read_limit=8 * 1024 * 1024)


def _douyin_entry_from_item(item):
    """把抖音作品 JSON 转成合集条目；保留时长/直播回放标记供筛选与展示。"""
    item_id = str(item.get("aweme_id") or "").strip()
    title = re.sub(r"\s+", " ", str(item.get("desc") or "")).strip()
    if not title:
        title = "抖音作品 " + item_id
    try:
        kind = int(item.get("aweme_type") or 0)
    except Exception:
        kind = 0
    has_images = bool(item.get("images")) or kind in (2, 68)
    url = "https://www.douyin.com/%s/%s" % ("note" if has_images else "video", item_id)
    duration = 0
    if not has_images:
        try:
            duration = int(round(float((item.get("video") or {}).get("duration") or 0) / 1000.0))
        except Exception:
            duration = 0
    entry = {"url": url, "title": title, "source": "douyin",
             "duration": max(0, duration)}
    if kind in (101, 102):
        entry["liveReplay"] = True
    return entry


def _douyin_user_entries(sec_uid, limit):
    """列出抖音用户主页的公开作品；接口按时间倒序分页，限制由调用方给出。"""
    limit = max(1, int(limit or 1))
    last = ""
    for force in (False, True):
        try:
            identity = _douyin_identity("", force=force)
            out = []
            seen = set()
            cursor = "0"
            while len(out) < limit:
                try:
                    page = _douyin_user_posts_page(sec_uid, cursor, identity)
                except Exception:

                    if out:
                        break
                    raise
                code = page.get("status_code")
                if code not in (0, None):
                    if out:
                        break
                    msg = page.get("status_msg") or page.get("status_code") or code
                    raise Exception(str(msg))
                items = page.get("aweme_list") or []
                added = 0
                for item in items:
                    if not isinstance(item, dict):
                        continue
                    item_id = str(item.get("aweme_id") or "").strip()
                    if not item_id or not item_id.isdigit() or item_id in seen:
                        continue
                    seen.add(item_id)
                    out.append(_douyin_entry_from_item(item))
                    added += 1
                    if len(out) >= limit:
                        break
                has_more = bool(page.get("has_more"))
                next_cursor = str(page.get("max_cursor") or "")
                if not items or not added or not has_more or not next_cursor or next_cursor == cursor:
                    break
                cursor = next_cursor
            if not out:
                raise Exception("抖音用户主页没有可列出的公开作品（可能需要登录或对方已设为私密）")
            return out
        except Exception as e:
            last = str(e)
    raise Exception("抖音用户主页解析失败：" + last[:160])


def _douyin_user_entries_page(sec_uid, limit, offset=0, start_cursor="0", skip=0):
    """从指定游标/偏移继续列抖音用户作品。

    返回 {"items", "hasMore", "cursor", "skip"}，其中 cursor/skip 指向下一条未读作品。
    游标翻页被拒时保留已获取的部分与已确认的续页游标；起始页无任何作品时抛错由上层决定是否降级。
    """
    limit = max(1, int(limit or 1))
    offset = max(0, int(offset or 0))
    skip = max(0, int(skip or 0))
    cursor = str(start_cursor or "0")
    last = ""
    for force in (False, True):
        try:
            identity = _douyin_identity("", force=force)
            out = []
            seen = set()
            has_more = False
            next_cursor, next_skip = "", 0
            for _page_no in range(80):
                if len(out) >= limit:
                    break
                try:
                    page = _douyin_user_posts_page(sec_uid, cursor, identity)
                except Exception:
                    if out:
                        break
                    raise
                code = page.get("status_code")
                if code not in (0, None):
                    if out:
                        break
                    msg = page.get("status_msg") or page.get("status_code") or code
                    raise Exception(str(msg))
                unique = []
                for item in page.get("aweme_list") or []:
                    if not isinstance(item, dict):
                        continue
                    item_id = str(item.get("aweme_id") or "").strip()
                    if not item_id or not item_id.isdigit() or item_id in seen:
                        continue
                    seen.add(item_id)
                    unique.append(item)
                page_has_more = bool(page.get("has_more"))
                page_next = str(page.get("max_cursor") or "")
                pos = min(skip, len(unique))
                take = unique[pos:pos + max(0, limit - len(out))]
                for item in take:
                    out.append(_douyin_entry_from_item(item))
                consumed = pos + len(take)
                if consumed < len(unique):
                    has_more = True
                    next_cursor, next_skip = cursor, consumed
                    break
                if page_has_more and page_next and page_next != cursor:
                    has_more = True
                    next_cursor, next_skip = page_next, 0
                    cursor, skip = page_next, 0
                    continue
                has_more = False
                next_cursor, next_skip = "", 0
                break
            if not out and not has_more and offset == 0:
                raise Exception("抖音用户主页没有可列出的公开作品（可能需要登录或对方已设为私密）")
            return {"items": out, "hasMore": bool(has_more and next_cursor),
                    "cursor": str(next_cursor), "skip": int(next_skip)}
        except Exception as e:
            last = str(e)
    raise Exception("抖音用户主页解析失败：" + last[:160])


_DOUYIN_USER_META_CACHE = {}


def _douyin_user_meta(sec_uid):
    """从抖音主页 HTML 里尽力取昵称/头像；失败不影响列表本身。"""
    sec = str(sec_uid or "").strip()
    meta = {"title": "", "uploader": "", "avatar": "", "source": "douyin",
            "url": "https://www.douyin.com/user/%s" % urllib.parse.quote(sec, safe="")}
    if not sec:
        return meta
    cached = _DOUYIN_USER_META_CACHE.get(sec)
    if cached and time.time() - cached[0] < 600:
        return dict(cached[1])
    try:
        url = "https://www.douyin.com/user/%s" % urllib.parse.quote(sec, safe="")
        jar = _douyin_imported_cookies()
        _st, raw, _headers = _douyin_http(
            url, jar=jar, extra={"Referer": "https://www.douyin.com/"},
            read_limit=512 * 1024)
        text = raw.decode("utf-8", "replace") if isinstance(raw, (bytes, bytearray)) else str(raw or "")
    except Exception:
        text = ""
    if text:
        def _dec(raw_value):
            try:
                return json.loads('"' + raw_value + '"')
            except Exception:
                return raw_value

        try:
            m = re.search(r'"nickname"\s*:\s*"((?:[^"\\]|\\.)*)"', text)
            if m:
                nick = re.sub(r"\s+", " ", str(_dec(m.group(1)) or "")).strip()
                if nick:
                    meta["title"] = meta["uploader"] = nick[:80]
            m = re.search(
                r'"avatar_(?:thumb|medium|larger)"\s*:\s*\{\s*"url_list"\s*:\s*\[\s*"((?:[^"\\]|\\.)*)"',
                text)
            if m:
                avatar = str(_dec(m.group(1)) or "").strip()
                if avatar.startswith("//"):
                    avatar = "https:" + avatar
                if avatar.lower().startswith(("http://", "https://")):
                    meta["avatar"] = avatar[:500]
            if not meta["title"]:
                m = re.search(r'<meta[^>]+(?:property|name)="og:title"[^>]+content="([^"]+)"', text)
                if m:
                    nick = _html.unescape(m.group(1)).strip()
                    nick = re.sub(r"的抖音主页.*$", "", nick).strip()
                    if nick:
                        meta["title"] = meta["uploader"] = nick[:80]
        except Exception:
            pass
    if meta["title"] or meta["avatar"]:
        _DOUYIN_USER_META_CACHE[sec] = (time.time(), dict(meta))
    return meta


def _douyin_is_audio_url(url, node=None):
    """抖音 slides 的顶层 video 常被塞成背景音乐，按 mime/后缀识别并过滤。"""
    if isinstance(node, dict):
        mime = str(node.get("mime_type") or node.get("mimeType") or "").lower()
        if mime.startswith("audio/"):
            return True
    try:
        path = urllib.parse.urlparse(url or "").path.lower()
    except Exception:
        path = str(url or "").lower().split("?", 1)[0]
    return path.endswith((".mp3", ".m4a", ".aac", ".ogg", ".wav", ".flac"))


def _douyin_live_video(img):
    """从抖音实况图条目里取出内嵌短视频的直链与尺寸信息。"""
    if not isinstance(img, dict):
        return None
    vid = img.get("video")
    if not isinstance(vid, dict):
        return None
    addr = (vid.get("play_addr") or vid.get("playAddr")
            or vid.get("play_addr_h264") or vid.get("play_addr_265") or {})
    if not isinstance(addr, dict):
        return None
    urls = [u.replace("/playwm/", "/play/") for u in _url_list(addr)
            if not _douyin_is_audio_url(u, addr)]
    if not urls:
        return None
    try:
        duration_ms = int(vid.get("duration") or img.get("duration") or 0)
    except Exception:
        duration_ms = 0
    return {
        "url": urls[0],
        "width": int(addr.get("width") or vid.get("width") or img.get("width") or 0),
        "height": int(addr.get("height") or vid.get("height") or img.get("height") or 0),
        "size": addr.get("data_size") or 0,
        "duration_ms": duration_ms,
    }


def _douyin_parse_images(images_raw):
    """把 images 里的静态图 / 实况图统一拆成图片地址与内嵌短视频。"""
    image_urls = []
    seen_urls = set()
    live_entries = []
    for index, img in enumerate(images_raw or []):
        if isinstance(img, str):
            url = img.strip()
            if url and url not in seen_urls:
                seen_urls.add(url)
                image_urls.append((url, "图集 %d" % (index + 1), 0, 0))
            continue
        if not isinstance(img, dict):
            continue
        live = _douyin_live_video(img)
        if live:
            live["quality"] = "实况 %d" % (len(live_entries) + 1)
            live_entries.append(live)
        urls = _url_list(img)
        if not urls:
            for key in ("display_image", "owner_watermark_image", "download_url_list"):
                urls = _url_list(img.get(key))
                if urls:
                    break
        if urls:
            url = urls[0]
            if url not in seen_urls:
                seen_urls.add(url)
                image_urls.append((url, "图集 %d" % (len(image_urls) + 1),
                                   img.get("width") or 0, img.get("height") or 0))
        if len(image_urls) >= 40:
            break
    return image_urls, live_entries


def _douyin_share_poster(item_id):
    """分享页内嵌的 poster 是 720px 清晰封面，接口里的 cover 只有 330px。"""
    try:
        _, raw, _ = _douyin_http(
            "https://www.iesdouyin.com/share/video/%s/" % item_id,
            extra={"User-Agent": "Mozilla/5.0 (Linux; Android 14; Pixel 8) "
                                 "AppleWebKit/537.36 (KHTML, like Gecko) "
                                 "Chrome/137.0.0.0 Mobile Safari/537.36"},
            read_limit=2 * 1024 * 1024, timeout=6)
        page = raw.decode("utf-8", "ignore")
        m = re.search(r'<img src="([^"]+)" class="poster"', page)
        if not m:
            return ""
        return _html.unescape(m.group(1))
    except Exception:
        return ""


def _douyin_from_detail(detail, item_id, real):
    video = detail.get("video") or {}
    desc = (detail.get("desc") or detail.get("title") or "").strip()
    author = ((detail.get("author") or {}).get("nickname") or "抖音").strip()

    images_raw = detail.get("images") or []
    if not images_raw:
        image_post = detail.get("image_post_info") or {}
        if isinstance(image_post, dict):
            images_raw = image_post.get("images") or []
    is_slides = bool(images_raw) or int(detail.get("aweme_type") or 0) == 68 or bool(detail.get("is_slides"))

    cover_node = video.get("cover") or video.get("origin_cover") or video.get("dynamic_cover") or {}
    cover_urls = _url_list(cover_node)
    cover = cover_urls[0] if cover_urls else ""
    if cover and (":330" in cover or "360p" in cover or "480p" in cover):
        poster = _douyin_share_poster(item_id)
        if poster:
            cover = poster

    music = _url_list((detail.get("music") or {}).get("play_url"))

    image_urls, live_entries = _douyin_parse_images(images_raw)
    images = []
    for url, label, width, height in image_urls:
        item = _image_format(url, label, len(images))
        if width:
            item["width"] = int(width)
        if height:
            item["height"] = int(height)
        images.append(item)


    if cover and not images_raw:
        item = _image_format(cover, "封面", len(images))
        if cover_node.get("width"):
            item["width"] = int(cover_node.get("width"))
        if cover_node.get("height"):
            item["height"] = int(cover_node.get("height"))
        images.insert(0, item)
    if not cover and images:
        cover = images[0].get("url") or ""

    live_duration_ms = sum(int(e.get("duration_ms") or 0) for e in live_entries)
    try:
        duration_ms = float(video.get("duration") or detail.get("duration") or 0)
    except Exception:
        duration_ms = 0.0
    if is_slides and live_duration_ms:
        duration_ms = float(live_duration_ms)
    try:
        duration = int(round(duration_ms / 1000.0))
    except Exception:
        duration = 0

    main = video.get("play_addr") or video.get("playAddr") or {}
    main_urls = [u for u in _url_list(main) if not _douyin_is_audio_url(u, main)]
    main_height = int(main.get("height") or 0)
    main_width = int(main.get("width") or 0)
    main_rate = 0
    for br in video.get("bit_rate") or []:
        addr = br.get("play_addr") or {}
        if main.get("url_key") and addr.get("url_key") == main.get("url_key"):
            main_rate = int(br.get("bit_rate") or 0)
            break

    entries = []
    seen_heights = set()

    def add_video(url, quality, width=0, height=0, rate=0, size=0, dedupe_height=True):
        url = (url or "").strip().replace("/playwm/", "/play/")
        if not url or _douyin_is_audio_url(url):
            return
        if dedupe_height and height and height in seen_heights:
            return
        if dedupe_height and height:
            seen_heights.add(height)
        entries.append({
            "url": url, "quality": quality, "width": int(width or 0),
            "height": int(height or 0), "rate": int(rate or 0), "size": int(size or 0),
        })

    if main_urls:
        quality = ("%dP 原画" % main_height) if main_height else "抖音原画"
        add_video(main_urls[0], quality, main_width, main_height,
                  main_rate, main.get("data_size") or 0)

    for br in video.get("bit_rate") or []:

        if int(br.get("is_h265") or 0) == 1:
            continue
        addr = br.get("play_addr") or {}
        urls = [u for u in _url_list(addr) if not _douyin_is_audio_url(u, addr)]
        height = int(addr.get("height") or br.get("height") or 0)
        if not urls or not height:
            continue
        if main_height and height >= main_height:
            continue
        add_video(urls[0], "%dP" % height,
                  addr.get("width") or br.get("width") or 0, height,
                  br.get("bit_rate") or 0, addr.get("data_size") or 0)
        if len(entries) >= 6:
            break

    videos = []
    for index, entry in enumerate(entries[:6]):
        fmt = _direct_format(entry["url"], index)
        fmt["quality"] = entry["quality"]
        fmt["width"] = entry["width"] or None
        fmt["height"] = entry["height"] or None
        fmt["bitrate"] = int(entry["rate"] / 1000) if entry["rate"] else 0
        fmt["size"] = human_size(entry["size"])
        fmt["vcodec"] = "h264"
        videos.append(fmt)


    for entry in live_entries[:40]:
        fmt = _direct_format(entry["url"], len(videos))
        fmt["quality"] = entry["quality"]
        fmt["width"] = entry["width"] or None
        fmt["height"] = entry["height"] or None
        fmt["bitrate"] = 0
        fmt["size"] = human_size(entry["size"])
        fmt["vcodec"] = "h264"
        videos.append(fmt)

    audios = []
    if music:
        fmt = _direct_format(music[0], 0)
        if fmt["ext"] not in ("mp3", "m4a", "aac", "ogg", "wav", "flac"):
            fmt["ext"] = "mp3"
            fmt["container"] = "mp3"
        fmt["quality"] = "原声"
        fmt["vcodec"] = None
        fmt["acodec"] = "mp3"
        audios.append(fmt)

    if not videos and not images:
        raise Exception("抖音作品没有可下载的媒体")

    return {
        "title": desc or "抖音作品", "id": item_id, "uploader": author,
        "duration": duration, "thumbnail": cover, "description": "",
        "webpageUrl": real, "videos": videos, "audios": audios, "images": images,
        "source": "douyin",
    }


def _js_json(html, var_name):
    """从 HTML 里截出 window.<var_name> = {...}; 这段 JSON（括号计数，容忍字符串里的括号）。"""
    m = re.search(r'window\.' + re.escape(var_name) + r'\s*=\s*', html)
    if not m:
        return None
    i = html.find('{', m.end())
    if i < 0:
        return None
    depth, in_str, esc = 0, False, False
    for j in range(i, len(html)):
        ch = html[j]
        if in_str:
            if esc:
                esc = False
            elif ch == '\\':
                esc = True
            elif ch == '"':
                in_str = False
            continue
        if ch == '"':
            in_str = True
        elif ch == '{':
            depth += 1
        elif ch == '}':
            depth -= 1
            if depth == 0:
                try:
                    return json.loads(html[i:j + 1])
                except Exception:
                    return None
    return None


def _walk_find(obj, want):
    """在任意深度的 JSON 里找第一个满足 want(dict) 的节点。"""
    stack = [obj]
    while stack:
        cur = stack.pop()
        if isinstance(cur, dict):
            if want(cur):
                return cur
            stack.extend(cur.values())
        elif isinstance(cur, list):
            stack.extend(cur)
    return None


def _url_list(node):
    if not isinstance(node, dict):
        return []
    lst = node.get("url_list") or node.get("urlList") or []
    return [u for u in lst if isinstance(u, str) and u.startswith("http")]


def _douyin_from_page(item_id, real):
    pages = (
        "https://www.iesdouyin.com/share/video/%s/",
        "https://www.iesdouyin.com/share/slides/%s/",
        "https://www.iesdouyin.com/share/note/%s/",
        "https://www.douyin.com/video/%s",
        "https://www.douyin.com/slides/%s",
        "https://www.douyin.com/note/%s",
    )
    errors = []
    for pattern in pages:
        page = pattern % item_id
        try:
            html = _fetch(page, referer="https://www.douyin.com/")
        except Exception as e:
            errors.append(str(e))
            continue
        if not html:
            continue
        try:
            data = _js_json(html, "_ROUTER_DATA") or _js_json(html, "RENDER_DATA")
            item = None
            if data:
                item = _walk_find(data, lambda d: isinstance(d, dict) and (
                    (isinstance(d.get("images"), list) and bool(d.get("images")))
                    or (("desc" in d or "aweme_id" in d or "aweme_type" in d)
                        and (isinstance(d.get("video"), dict) or "images" in d))))
                if item is None:
                    item = _walk_find(
                        data, lambda d: ("video" in d and isinstance(d.get("video"), dict))
                        or "play_addr" in d or "playAddr" in d)
            play, cover, music, desc, duration_ms, images_raw = [], [], [], "", 0.0, []
            if item:
                desc = item.get("desc") or item.get("title") or ""
                try:
                    duration_ms = float((item.get("video") or {}).get("duration")
                                        or item.get("duration") or 0)
                except Exception:
                    duration_ms = 0.0
                vid = item.get("video") or {}
                main = vid.get("play_addr") or vid.get("playAddr") or {}
                play = [u for u in _url_list(main) if not _douyin_is_audio_url(u, main)]
                cover = _url_list(vid.get("cover") or vid.get("origin_cover") or vid.get("dynamic_cover"))
                music = _url_list((item.get("music") or {}).get("play_url"))
                images_raw = item.get("images") or []
                if not images_raw:
                    image_post = item.get("image_post_info") or {}
                    if isinstance(image_post, dict):
                        images_raw = image_post.get("images") or []
            image_urls, live_entries = _douyin_parse_images(images_raw)
            if not play and not image_urls and not live_entries:

                for u in _scan_media(html):
                    if not isinstance(u, str) or _douyin_is_audio_url(u):
                        continue
                    if "douyin" in u or "snssdk" in u or "byteimg" in u or ".mp4" in u:
                        play.append(u)
            if not play and not image_urls and not live_entries:
                continue

            clean = []
            for u in play:
                u2 = u.replace("/playwm/", "/play/").replace("playwm", "play")
                if u2 not in clean:
                    clean.append(u2)
            if live_entries and not duration_ms:
                duration_ms = float(sum(int(e.get("duration_ms") or 0) for e in live_entries))
            duration = int(round(duration_ms / 1000.0)) if duration_ms else 0
            if not desc:
                m2 = _OG_RE("og:title").search(html)
                desc = (m2.group(1).strip() if m2 else "抖音视频")
            thumb = cover[0] if cover else ""
            videos = [_direct_format(u, i) for i, u in enumerate(clean[:6])]
            for v in videos:
                v["quality"] = "抖音原画" if v is videos[0] else "抖音备用线路"
            for entry in live_entries[:40]:
                fmt = _direct_format(entry["url"].replace("/playwm/", "/play/"), len(videos))
                fmt["quality"] = entry["quality"]
                fmt["width"] = entry["width"] or None
                fmt["height"] = entry["height"] or None
                fmt["size"] = human_size(entry["size"])
                fmt["vcodec"] = "h264"
                videos.append(fmt)
            audios = []
            if music:
                f = _direct_format(music[0], 0)
                f["quality"] = "原声"
                audios.append(f)
            imgs = []
            for i, (u, label, width, height) in enumerate(image_urls[:40]):
                f = _image_format(u, label, i)
                if width:
                    f["width"] = int(width)
                if height:
                    f["height"] = int(height)
                imgs.append(f)

            if thumb and not imgs:
                imgs.insert(0, _image_format(thumb, "封面"))
            if not thumb and imgs:
                thumb = imgs[0].get("url") or ""
            return {
                "title": desc, "id": item_id, "uploader": "抖音",
                "duration": duration, "thumbnail": thumb, "description": "",
                "webpageUrl": real, "videos": videos, "audios": audios, "images": imgs,
                "source": "douyin",
            }
        except Exception as e:
            errors.append(str(e))
            continue
    if errors:
        raise Exception("没有从抖音页面里找到可用的视频或图片：" + errors[-1][:120])
    raise Exception("没有从抖音页面里找到播放地址或图片（可能需要登录或用手机分享的短链）")


def _douyin_item_id(url):
    text = str(url or "")
    m = _DY_ID_RE.search(text) or _DY_QUERY_ID_RE.search(text)
    return m.group(1) if m else ""


def _douyin_parse(url):
    real = _resolve_short(url)
    item_id = _douyin_item_id(real)
    if not item_id:
        raise Exception("无法从链接里识别抖音作品 ID，请用视频分享链接")

    errors = []
    for force in (False, True):
        try:
            identity = _douyin_identity(item_id, force=force)
            detail = _douyin_signed_detail(item_id, identity)
            return _douyin_from_detail(detail, item_id, real)
        except Exception as e:
            msg = str(e)
            if msg and msg not in errors:
                errors.append(msg)


    try:
        return _douyin_from_page(item_id, real)
    except Exception as e:
        msg = str(e)
        if msg and msg not in errors:
            errors.append(msg)
    raise Exception("抖音解析失败：" + "；".join(errors[-2:]))


def _host_is(url, *keys):
    try:
        host = (urllib.parse.urlparse(url).hostname or "").lower()
    except Exception:
        return False
    return any(k in host for k in keys)







_BILI_Q = {6: "240P", 16: "360P", 32: "480P", 64: "720P", 74: "720P60",
           80: "1080P", 112: "1080P+", 116: "1080P60", 120: "4K", 125: "HDR", 126: "杜比"}


def _bili_ids(url):
    """从各种 B 站链接里认出 BV 号或 av 号"""
    m = re.search(r"(BV[0-9A-Za-z]{10})", url or "")
    if m:
        return m.group(1), None
    m = re.search(r"/av(\d+)", url or "", re.I)
    if m:
        return None, int(m.group(1))
    m = re.search(r"[?&]aid=(\d+)", url or "")
    if m:
        return None, int(m.group(1))
    return None, None


def _bili_decompress(r):
    """B 站接口偶尔会带 Content-Encoding，未解压直接 decode 会把 JSON 变成乱码。"""
    raw = r.read()
    enc = (r.headers.get("Content-Encoding") or "").lower()
    try:
        if "gzip" in enc:
            raw = gzip.decompress(raw)
        elif "deflate" in enc:
            try:
                raw = zlib.decompress(raw)
            except Exception:

                raw = zlib.decompress(raw, -zlib.MAX_WBITS)
    except Exception:
        pass
    return raw.decode("utf-8", "replace")


def _bili_api(path, **params):
    q = urllib.parse.urlencode(params)
    api = "https://api.bilibili.com" + path + ("?" + q if q else "")



    uas = (
        UA,
        "Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
    )
    last = ""
    for attempt in range(3):
        for ua in uas:
            try:
                hdrs = {
                    "User-Agent": ua,
                    "Referer": "https://www.bilibili.com/",
                    "Accept": "application/json, text/plain, */*",
                    "Accept-Language": "zh-CN,zh;q=0.9",
                }
                cookie = _cookie_header_for("https://api.bilibili.com/")
                if cookie:
                    hdrs["Cookie"] = cookie
                req = urllib.request.Request(api, headers=hdrs)
                with urllib.request.urlopen(req, timeout=20) as r:
                    text = _bili_decompress(r)
                try:
                    return json.loads(text)
                except Exception:
                    last = text.strip()[:80].replace("\n", " ")
                    continue
            except Exception as e:
                last = str(e)[:80]
        time.sleep(0.6 + attempt)
    raise Exception("B 站接口没有返回 JSON（可能被风控或网络拦截），请重试："
                    + (last or "空响应"))


_BILI_MIXIN_TAB = (
    46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
    27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
    37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
    22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
)


def _bili_wbi_mixin():
    """取 B 站 WBI 签名所需的 mixin_key（游客态 nav 也会返回 wbi_img）。"""
    nav = _bili_api("/x/web-interface/nav")
    wbi = ((nav.get("data") or {}).get("wbi_img") or {})
    def key(value):
        name = str(value or "").split("?", 1)[0].rsplit("/", 1)[-1]
        return name.split(".", 1)[0]
    img, sub = key(wbi.get("img_url")), key(wbi.get("sub_url"))
    if not img or not sub:
        raise Exception("B 站空间接口没有返回 WBI 签名密钥")
    raw = img + sub
    return "".join(raw[i] for i in _BILI_MIXIN_TAB if i < len(raw))[:32]


def _bili_wbi_sign(params, mixin_key, timestamp=None):
    stamp = str(int(time.time() if timestamp is None else timestamp))
    cleaned = {}
    for k, v in params.items():
        cleaned[str(k)] = "".join(ch for ch in str(v) if ch not in "!'()*")
    cleaned["wts"] = stamp
    query = urllib.parse.urlencode(sorted(cleaned.items()))
    cleaned["w_rid"] = hashlib.md5((query + str(mixin_key)).encode("utf-8")).hexdigest()
    return cleaned


def _bili_space_mid(url):
    try:
        parsed = urllib.parse.urlparse(str(url or ""))
    except Exception:
        return ""
    host = (parsed.hostname or "").lower()
    if host.endswith("space.bilibili.com"):
        m = re.match(r"/+(\d+)", parsed.path or "")
        if m:
            return m.group(1)
    if host.endswith("bilibili.com"):
        m = re.search(r"/space/(\d+)", parsed.path or "")
        if m:
            return m.group(1)
    return ""


def _bili_space_cookie():
    try:
        spi = _bili_api("/x/frontend/finger/spi")
        data = spi.get("data") or {}
        b3, b4 = str(data.get("b_3") or ""), str(data.get("b_4") or "")
        if b3:
            parts = ["buvid3=" + b3]
            if b4:
                parts.append("buvid4=" + b4)
            parts.append("b_nut=" + str(int(time.time())))
            return "; ".join(parts)
    except Exception:
        pass
    return ""


def _bili_space_cookie_header(extra):
    """合并导入的 Cookie 与临时 buvid，避免重复的同名 Cookie 互相覆盖。"""
    parts = []
    seen = set()
    for source in (_cookie_header_for("https://api.bilibili.com/"), extra or ""):
        for piece in str(source or "").split(";"):
            piece = piece.strip()
            if not piece or "=" not in piece:
                continue
            name = piece.split("=", 1)[0].strip()
            if not name or name in seen:
                continue
            seen.add(name)
            parts.append(piece)
    return "; ".join(parts)


def _bili_space_page(mid, pn, ps, mixin, cookie=""):
    """请求 B 站空间投稿一页；风控码自动换 buvid / 换签名重试。"""
    params = {
        "mid": str(mid), "ps": str(ps), "pn": str(pn),
        "keyword": "", "order": "pubdate", "order_avoided": "true",
        "platform": "web", "web_location": "1550101",
        "dm_img_list": "[]",
        "dm_img_str": "V2ViR0wgMS4wIChPcGVuR0wgRVMgMi4wIENocm9taXVtKQ",
        "dm_cover_img_str": ("QU5HTEUgKEludGVsLCBJbnRlbChSKSBVSEQgR3JhcGhpY3MgNjMwICgweDAwMDAzRTlCKSBEaXJlY3QzRDExIHZzXzVfMCBwc181XzAsIEQzRDExKUdvb2dsZSBJbmMuIChJbnRlbC"),
        "dm_img_inter": '{"ds":[],"wh":[0,0,0],"of":[0,0,0]}',
    }
    last = ""
    extras = [cookie or "", "", "", ""]
    for attempt in range(4):
        if attempt == 2:
            extras[2] = _bili_space_cookie()
        extra = extras[attempt]
        signed = _bili_wbi_sign(params, mixin)
        url = "https://api.bilibili.com/x/space/wbi/arc/search?" + urllib.parse.urlencode(signed)
        headers = {
            "User-Agent": UA,
            "Referer": "https://space.bilibili.com/%s/video" % mid,
            "Accept": "application/json, text/plain, */*",
            "Accept-Language": "zh-CN,zh;q=0.9",
        }
        cookie_header = _bili_space_cookie_header(extra)
        if cookie_header:
            headers["Cookie"] = cookie_header
        obj = None
        try:
            req = urllib.request.Request(url, headers=headers)
            with urllib.request.urlopen(req, timeout=20) as r:
                text = _bili_decompress(r)
            obj = json.loads(text)
        except urllib.error.HTTPError as e:
            try:
                body = e.read().decode("utf-8", "replace")
                parsed = json.loads(body)
                if isinstance(parsed, dict):
                    obj = parsed
                else:
                    last = "HTTP %s" % e.code
            except Exception:
                last = "HTTP %s" % e.code
        except Exception as e:
            last = str(e)[:100]
        if isinstance(obj, dict):
            code = obj.get("code")
            if code in (0, None):
                return obj
            msg = str(obj.get("message") or code)
            last = msg
            if code not in (-352, -412, -509, -799):
                raise Exception("B 站空间接口返回：" + msg)
        if attempt >= 3:
            break
        if obj is not None and obj.get("code") == -799:
            time.sleep(2.0 + attempt * 1.5)
        else:
            time.sleep(0.7 + attempt * 0.5)
    raise Exception("B 站空间投稿读取失败（可能被风控，请稍后重试或导入 Cookie）：" + last)


def _parse_bili_length_sec(value):
    """B 站空间 vlist.length 可能是 'mm:ss' / 'hh:mm:ss' 或秒数。"""
    if isinstance(value, (int, float)):
        return max(0, int(value))
    parts = [p for p in str(value or "").strip().split(":") if p != ""]
    try:
        nums = [int(float(p)) for p in parts]
    except Exception:
        return 0
    if not nums:
        return 0
    sec = 0
    for n in nums:
        sec = sec * 60 + max(0, n)
    return sec


def _bili_space_entry_from_v(v):
    bvid = str(v.get("bvid") or "").strip()
    title = re.sub(r"\s+", " ", _html.unescape(str(v.get("title") or ""))).strip()
    return {
        "url": "https://www.bilibili.com/video/" + bvid,
        "title": title or "B 站视频",
        "source": "bilibili",
        "duration": _parse_bili_length_sec(v.get("length")),
    }


def _bili_space_entries_page(mid, limit, offset=0, start_pn=1, skip=0):
    """从指定页码/页内偏移继续列 UP 主空间投稿。

    返回 {"items", "hasMore", "pn", "skip", "total"}，pn/skip 指向下一条未读投稿。
    """
    limit = max(1, int(limit or 1))
    offset = max(0, int(offset or 0))
    ps = 30
    pn = max(1, int(start_pn or 1))
    skip = max(0, int(skip or 0))
    mixin = _bili_wbi_mixin()
    cookie = _bili_space_cookie()
    out = []
    seen = set()
    total = 0
    has_more = False
    next_pn, next_skip = pn, skip
    for _page_no in range(100):
        if len(out) >= limit or pn > 100:
            break
        page = _bili_space_page(mid, pn, ps, mixin, cookie)
        data = page.get("data") or {}
        info = data.get("page") or {}
        try:
            total = int(info.get("count") or 0)
        except Exception:
            total = 0
        vlist = (data.get("list") or {}).get("vlist") or []
        unique = []
        for v in vlist:
            if not isinstance(v, dict):
                continue
            bvid = str(v.get("bvid") or "").strip()
            if not bvid or bvid in seen:
                continue
            seen.add(bvid)
            unique.append(v)
        pos = min(skip, len(unique))
        take = unique[pos:pos + max(0, limit - len(out))]
        for v in take:
            out.append(_bili_space_entry_from_v(v))
        consumed = pos + len(take)
        if consumed < len(unique):
            has_more = True
            next_pn, next_skip = pn, consumed
            break
        more = bool(vlist) and len(vlist) >= ps and (
            (total > 0 and pn * ps < total) or total <= 0)
        if more and pn < 100:
            has_more = True
            next_pn, next_skip = pn + 1, 0
            if len(out) >= limit:
                break
            pn += 1
            skip = 0
            time.sleep(0.25)
            continue
        has_more = False
        next_pn, next_skip = 0, 0
        break
    if not out and offset == 0 and skip == 0 and not has_more:
        raise Exception("B 站空间里没有找到公开投稿（可能需要登录或对方已隐藏）")
    return {"items": out, "hasMore": bool(has_more and next_pn),
            "pn": int(next_pn), "skip": int(next_skip), "total": int(total)}


def _bili_space_entries(mid, limit):
    """列出 UP 主空间投稿视频（按发布时间倒序，最多 limit 条）。"""
    data = _bili_space_entries_page(mid, limit, offset=0, start_pn=1, skip=0)
    if not data["items"]:
        raise Exception("B 站空间里没有找到公开投稿（可能需要登录或对方已隐藏）")
    return data["items"]


_BILI_SPACE_META_CACHE = {}


def _bili_space_meta(mid):
    """UP 主昵称/头像（card 接口）；失败返回空字段，不阻塞投稿列表。"""
    mid = str(mid or "").strip()
    meta = {"title": "", "uploader": "", "avatar": "", "total": 0, "source": "bilibili",
            "url": "https://space.bilibili.com/%s" % mid}
    if not mid:
        return meta
    cached = _BILI_SPACE_META_CACHE.get(mid)
    if cached and time.time() - cached[0] < 600:
        return dict(cached[1])
    try:
        card = _bili_api("/x/web-interface/card", mid=mid)
        data = card.get("data") or {}
        info = data.get("card") or {}
        name = re.sub(r"\s+", " ", _html.unescape(str(info.get("name") or ""))).strip()
        face = str(info.get("face") or "").strip()
        if face.startswith("//"):
            face = "https:" + face
        if name or face:
            meta["title"] = meta["uploader"] = name[:80]
            meta["avatar"] = face[:500]
            try:
                meta["total"] = max(0, int(data.get("follower") or 0))
            except Exception:
                meta["total"] = 0
            _BILI_SPACE_META_CACHE[mid] = (time.time(), dict(meta))
    except Exception:
        pass
    return meta


def _bili_subtitle_options(bvid, cid):
    """只读 B 站字幕元数据，不下载正文：给解析页 / 桌面端列可选语言。"""
    try:
        data = _bili_api("/x/player/v2", bvid=bvid, cid=cid)
        subs = (((data.get("data") or {}).get("subtitle") or {}).get("subtitles") or [])
    except Exception:
        return []
    out = []
    seen = set()
    for s in subs:
        if not isinstance(s, dict) or not s.get("subtitle_url"):
            continue
        lan = str(s.get("lan") or "").strip()
        if not lan or lan in seen:
            continue
        seen.add(lan)
        doc = str(s.get("lan_doc") or lan).strip() or lan
        out.append({"code": lan, "name": doc, "auto": lan.lower().startswith("ai-")})
    return out


def _bilibili_parse(url):
    bvid, aid = _bili_ids(url)
    real = url
    if not bvid and not aid:

        real = _resolve_short(url) or url
        bvid, aid = _bili_ids(real)
    if not bvid and not aid:
        raise Exception("没从链接里认出 BV 号")

    view = _bili_api("/x/web-interface/view",
                     **({"bvid": bvid} if bvid else {"aid": aid}))
    if view.get("code") not in (0, None):
        raise Exception("B 站接口返回：" + str(view.get("message") or view.get("code")))
    vd = view.get("data") or {}
    bvid = vd.get("bvid") or bvid
    title = vd.get("title") or "B 站视频"
    pages = vd.get("pages") or [{}]
    page_no = 1
    try:
        q = urllib.parse.parse_qs(urllib.parse.urlparse(real).query)
        page_no = max(1, int((q.get("p") or q.get("page") or ["1"])[0]))
    except Exception:
        page_no = 1
    page_no = min(page_no, len(pages))
    page = pages[page_no - 1] or {}
    cid = page.get("cid") or pages[0].get("cid")
    duration = page.get("duration") or vd.get("duration") or 0

    part = (page.get("part") or "").strip()
    if len(pages) > 1 and page_no > 1:
        title = title + " P%d" % page_no + (" " + part if part else "")
    owner = (vd.get("owner") or {}).get("name") or "B 站"
    pic = vd.get("pic") or ""
    if not cid:
        raise Exception("没取到视频 cid")


    play = _bili_api("/x/player/playurl", bvid=bvid, cid=cid,
                     qn=80, fnval=1, fnver=0, fourk=1)
    pd = play.get("data") or {}
    durl = pd.get("durl") or []
    qname = _BILI_Q.get(pd.get("quality") or 0, "视频")


    if (pd.get("quality") or 0) < 80:
        qname += "（当前可取最高）"
    videos = []
    for i, seg in enumerate(durl):
        u = seg.get("url") or ""
        if not u:
            continue
        f = _direct_format(u, i)


        f["quality"] = qname
        if len(durl) > 1:
            f["quality"] += " · 分段 %d/%d" % (i + 1, len(durl))
        videos.append(f)
        for j, bu in enumerate(seg.get("backup_url") or []):
            if not bu:
                continue
            b = _direct_format(bu, 100 + i * 10 + j)
            b["quality"] = qname
            if len(durl) > 1:
                b["quality"] += " · 分段 %d/%d" % (i + 1, len(durl))
            b["quality"] += " · 备用线路 " + str(j + 1)
            videos.append(b)

    if not videos:
        raise Exception("B 站没返回合流地址（该视频可能需要登录或大会员）")

    images = []
    if pic:
        images.append(_image_format(pic, "封面"))
    return {
        "title": title, "id": bvid, "uploader": owner,
        "duration": duration, "thumbnail": pic, "description": vd.get("desc") or "",
        "webpageUrl": real, "videos": videos, "audios": [], "images": images,
        "subtitles": _bili_subtitle_options(bvid, cid),
        "source": "bilibili", "cid": cid, "bvid": bvid,
        "pageCount": len(pages), "isLive": False,
    }




_SITE_RULES = []
_parse_cache = {}
_parse_ttl = [600]
_PARSE_CACHE_MAX = 200


def _parse_cache_put(url, text):
    """写入解析缓存并限制容量：超过上限时先淘汰过期项，再淘汰最旧项。"""
    if _parse_ttl[0] <= 0:
        return
    now = time.time()
    if len(_parse_cache) >= _PARSE_CACHE_MAX:
        expired = [k for k, (ts, _) in _parse_cache.items()
                   if now - ts >= _parse_ttl[0]]
        for k in expired:
            _parse_cache.pop(k, None)
        while len(_parse_cache) >= _PARSE_CACHE_MAX:
            oldest = min(_parse_cache, key=lambda k: _parse_cache[k][0])
            _parse_cache.pop(oldest, None)
    _parse_cache[url] = (now, text)


def register_site(name, hosts, parser):
    _SITE_RULES.append({"name": name, "hosts": tuple(hosts), "parser": parser})


def _bili_cid_for(url):
    """从 B 站链接取 bvid + 当前分 P 的 cid，供弹幕 / 字幕接口使用。"""
    bvid, aid = _bili_ids(url)
    if not bvid and not aid:
        real = _resolve_short(url) or url
        bvid, aid = _bili_ids(real)
    if not bvid and not aid:
        raise Exception("没从链接里认出 BV 号")
    view = _bili_api("/x/web-interface/view", **({"bvid": bvid} if bvid else {"aid": aid}))
    if view.get("code") not in (0, None):
        raise Exception("B 站接口返回：" + str(view.get("message") or view.get("code")))
    vd = view.get("data") or {}
    bvid = vd.get("bvid") or bvid
    pages = vd.get("pages") or []
    if not pages:
        raise Exception("没取到视频分 P 信息")
    page_no = 1
    try:
        q = urllib.parse.parse_qs(urllib.parse.urlparse(url).query)
        page_no = max(1, int((q.get("p") or q.get("page") or ["1"])[0]))
    except Exception:
        page_no = 1
    page_no = min(page_no, len(pages))
    cid = pages[page_no - 1].get("cid")
    if not cid:
        raise Exception("没取到视频 cid")
    return bvid, int(cid), vd.get("title") or "B 站视频", pages, page_no


_DM_LINE_RE = re.compile(r'<d\s+p="([^"]*)"[^>]*>(.*?)</d>', re.S)


def _bili_danmaku_xml(cid):
    api = "https://api.bilibili.com/x/v1/dm/list.so?oid=%d" % int(cid)
    hdrs = {
        "User-Agent": UA,
        "Referer": "https://www.bilibili.com/",
        "Accept": "application/xml,text/xml,*/*",
    }
    cookie = _cookie_header_for("https://api.bilibili.com/")
    if cookie:
        hdrs["Cookie"] = cookie
    req = urllib.request.Request(api, headers=hdrs)
    with urllib.request.urlopen(req, timeout=25) as r:
        return _bili_decompress(r)


def _ass_timestamp(seconds):
    seconds = max(0.0, float(seconds))
    h = int(seconds // 3600)
    m = int((seconds % 3600) // 60)
    s = seconds % 60
    return "%d:%02d:%05.2f" % (h, m, s)


def _danmaku_ass(xml_text, max_items=20000):
    events = []
    for m in _DM_LINE_RE.finditer(xml_text or ""):
        p = (m.group(1) or "").split(",")
        if len(p) < 4:
            continue
        try:
            start = float(p[0])
        except Exception:
            continue
        text = _html.unescape(re.sub(r"<[^>]+>", "", m.group(2) or "")).strip()
        text = text.replace("\r", " ").replace("\n", " ")

        text = text.replace("\\", "\\\\").replace("{", "\\{").replace("}", "\\}")
        if not text:
            continue
        events.append((start, text))
    events.sort(key=lambda e: e[0])
    lines = [
        "[Script Info]",
        "ScriptType: v4.00+",
        "PlayResX: 1280",
        "PlayResY: 720",
        "WrapStyle: 2",
        "ScaledBorderAndShadow: yes",
        "",
        "[V4+ Styles]",
        "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, "
        "BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, "
        "BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding",
        "Style: Default,Microsoft YaHei,34,&H00FFFFFF,&H00FFFFFF,&H00000000,&H80000000,"
        "0,0,0,0,100,100,0,0,1,2,1,2,20,20,24,1",
        "",
        "[Events]",
        "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text",
    ]
    for start, text in events[:max_items]:
        lines.append("Dialogue: 0,%s,%s,Default,,0,0,0,,%s" % (
            _ass_timestamp(start), _ass_timestamp(start + 4.0), text))
    return "\n".join(lines) + "\n", len(events)


def _sidecar_base(title, name_template="", quality="", source="", uploader="", media_id=""):
    """让弹幕 / 字幕与视频文件同名：下载器套命名模板，sidecar 也必须套同一份。"""
    title = (title or "视频").strip() or "视频"
    if not (name_template or "").strip():
        return _safe_name(title, "")
    task = {"title": title, "nameTemplate": name_template, "quality": quality or "",
            "source": source or "", "uploader": uploader or "", "id": media_id or "",
            "formatId": quality or ""}
    return _target_name(task, "media.ass")[:-4]


def download_danmaku(url, title="", out_dir="", name_template="", quality="",
                     uploader="", media_id="", source="bilibili"):
    """下载 B 站弹幕并转成播放器可加载的 ASS 字幕。"""
    bvid, cid, real_title, _pages, page_no = _bili_cid_for(url)
    xml = _bili_danmaku_xml(cid)
    if "<d " not in xml:
        raise Exception("该视频没有可下载的弹幕")
    content, count = _danmaku_ass(xml)
    target_dir = out_dir or get_download_dir()
    os.makedirs(target_dir, exist_ok=True)
    base = _sidecar_base(title or real_title, name_template, quality, source,
                         uploader, media_id)
    rel = (base or "B站视频") + ".danmaku.ass"
    path = _safe_dest_path(target_dir, rel)
    name = os.path.relpath(path, target_dir).replace(os.sep, "/")
    with open(path, "w", encoding="utf-8") as f:
        f.write(content)
    return json.dumps({"path": path, "name": name, "count": count,
                       "title": real_title, "cid": cid, "page": page_no},
                      ensure_ascii=False)


def danmaku_events(xml_text, max_items=20000):
    """把 B 站弹幕 XML 转成播放器可实时叠加的事件列表。"""
    events = []
    for m in _DM_LINE_RE.finditer(xml_text or ""):
        parts = (m.group(1) or "").split(",")
        if len(parts) < 4:
            continue
        try:
            start = float(parts[0])
        except Exception:
            continue
        try:
            mode = int(float(parts[1] or 1))
        except Exception:
            mode = 1
        try:
            color = int(parts[3]) & 0xFFFFFF
        except Exception:
            color = 0xFFFFFF
        text = _html.unescape(re.sub(r"<[^>]+>", "", m.group(2) or "")).strip()
        text = text.replace("\r", " ").replace("\n", " ").strip()
        if not text:
            continue
        events.append({"time": round(max(0.0, start), 3), "text": text[:200],
                       "mode": mode, "color": color})
    events.sort(key=lambda e: e["time"])
    return events[:max(1, int(max_items or 20000))]


def bilibili_danmaku_json(url, max_items=5000):
    """读取 B 站视频弹幕并返回 JSON（不落盘），供播放器实时弹幕叠加。"""
    bvid, cid, real_title, _pages, page_no = _bili_cid_for(url)
    xml = _bili_danmaku_xml(cid)
    if "<d " not in xml:
        raise Exception("该视频没有可下载的弹幕")
    events = danmaku_events(xml, max_items=max_items)
    return json.dumps({
        "title": real_title, "cid": int(cid), "page": int(page_no),
        "count": len(events), "items": events,
    }, ensure_ascii=False)




def _ffmpeg_exe():
    cand = str(os.environ.get("VSP_FFMPEG") or "").strip()
    if cand and os.path.isfile(cand):
        return cand
    for name in (cand or "ffmpeg", "ffmpeg"):
        try:
            found = shutil.which(name)
            if found:
                return found
        except Exception:
            pass
    return ""


def _run_ffmpeg(args, timeout=1800):
    exe = _ffmpeg_exe()
    if not exe:
        return False, "未找到 ffmpeg，已跳过"
    try:
        creation = getattr(subprocess, "CREATE_NO_WINDOW", 0) if os.name == "nt" else 0
        proc = subprocess.run([exe] + list(args), stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, timeout=timeout,
                              creationflags=creation)
        if proc.returncode == 0:
            return True, ""
        lines = (proc.stderr or b"").decode("utf-8", "replace").strip().splitlines()
        return False, (lines[-1][:160] if lines else "ffmpeg 退出码 %d" % proc.returncode)
    except Exception as e:
        return False, str(e)[:160]


def _unique_fs_path(path):
    if not os.path.exists(path):
        return path
    stem, ext = os.path.splitext(path)
    index = 2
    while os.path.exists("%s (%d)%s" % (stem, index, ext)):
        index += 1
    return "%s (%d)%s" % (stem, index, ext)


def _unique_dir_path(path):
    if not os.path.exists(path):
        return path
    index = 2
    while os.path.exists("%s (%d)" % (path, index)):
        index += 1
    return "%s (%d)" % (path, index)




_android_context = [None]


def set_android_context(ctx):
    """由 Android 宿主注入 Application Context，供无 ffmpeg 时回退 MediaUtil。"""
    _android_context[0] = ctx
    return "ok"


def _android_context_or_platform():
    ctx = _android_context[0]
    if ctx is not None:
        return ctx
    try:
        from com.chaquo.python import Python
        platform = Python.getPlatform()
        if hasattr(platform, "getApplication"):
            ctx = platform.getApplication()
            _android_context[0] = ctx
            return ctx
    except Exception:
        pass
    return None


def _coerce_optional_seconds(value):
    if value is None:
        return None
    if isinstance(value, str):
        text = value.strip()
        if not text:
            return None
        text = text.replace("，", ".").replace(",", ".")
        if ":" in text:
            parts = text.split(":")
            try:
                total = 0.0
                for part in parts:
                    total = total * 60.0 + float(part or 0)
                value = total
            except Exception:
                raise Exception("时间格式不正确：" + text[:40])
        else:
            try:
                value = float(text)
            except Exception:
                raise Exception("时间格式不正确：" + text[:40])
    try:
        seconds = float(value)
    except Exception:
        raise Exception("时间格式不正确")
    if seconds != seconds or seconds in (float("inf"), float("-inf")):
        raise Exception("时间格式不正确")
    return seconds


def _normalize_clip_bounds(start_sec=None, end_sec=None):
    """返回 (start, end, clip_requested)。未传起止时返回 (None, None, False)。

    传了起点（开始时间）但没有终点时表示截到结尾；只传终点时表示从 0 开始。
    """
    start = _coerce_optional_seconds(start_sec)
    end = _coerce_optional_seconds(end_sec)
    if start is None and end is None:
        return None, None, False
    if start is None:
        start = 0.0
    if start < 0:
        raise Exception("开始时间不能小于 0")
    if end is not None:
        if end <= 0:
            raise Exception("结束时间必须大于 0")
        if end <= start:
            raise Exception("结束时间必须大于开始时间")
    return round(start, 3), (round(end, 3) if end is not None else None), True


def _normalize_task_chapters(chapters):
    """整理界面/解析传入的章节列表，输出 [{start,end,title}]。"""
    if isinstance(chapters, str):
        text = chapters.strip()
        if not text:
            return []
        try:
            chapters = json.loads(text)
        except Exception:
            return []
    if isinstance(chapters, dict):
        chapters = chapters.get("chapters") or []
    if not isinstance(chapters, (list, tuple)):
        return []
    out = []
    for item in chapters:
        if isinstance(item, dict):
            start = item.get("start", item.get("start_time", item.get("startTime", 0)))
            end = item.get("end", item.get("end_time", item.get("endTime", 0)))
            title = item.get("title", item.get("name", ""))
        elif isinstance(item, (list, tuple)) and len(item) >= 2:
            start, title = item[0], item[1]
            end = item[2] if len(item) > 2 else 0
        else:
            continue
        try:
            start = float(start or 0)
            end = float(end or 0)
        except Exception:
            continue
        if start < 0 or (end and end <= start):
            end = start
        title = str(title or "").strip()[:120] or ("章节 %d" % (len(out) + 1))
        out.append({"start": round(start, 3), "end": round(end, 3), "title": title})
        if len(out) >= 100:
            break
    return out


def _clip_options_from_task(task):
    task = task or {}
    try:
        start = _coerce_optional_seconds(task.get("startSec"))
    except Exception:
        start = None
    try:
        end = _coerce_optional_seconds(task.get("endSec"))
    except Exception:
        end = None
    clip_requested = bool(task.get("clipRequested"))
    if task.get("startSec") is not None and task.get("startSec") != "":
        clip_requested = True
    if task.get("endSec") is not None and task.get("endSec") != "":
        clip_requested = True
    split = _truthy(task.get("splitChapters"))
    chapters = _normalize_task_chapters(task.get("chapters"))
    return {
        "clip": clip_requested,
        "start": max(0.0, start or 0.0) if clip_requested else None,
        "end": end if end is not None and end > 0 else None,
        "split": split,
        "chapters": chapters,
    }


def _android_clip(source, out_path, start_sec, end_sec):
    ctx = _android_context_or_platform()
    if ctx is None:
        return False, "Android 媒体工具不可用"
    try:
        from java import jclass
        media_util = jclass("com.vsp.app.MediaUtil")
        start_us = int(max(0.0, float(start_sec or 0)) * 1_000_000)
        end_us = int(float(end_sec) * 1_000_000) if end_sec is not None else 9223372036854775807
        ok = bool(media_util.clip(ctx, source, out_path, start_us, end_us))
        if ok and os.path.isfile(out_path) and os.path.getsize(out_path) > 0:
            return True, ""
        return False, "系统裁剪失败（可能是编码不兼容）"
    except Exception as e:
        return False, str(e)[:160]


def _clip_media_file(source, out_path, start_sec=0, end_sec=None):
    """把本地媒体按秒裁剪成新文件。优先 ffmpeg 无损复制，Android 回退 MediaUtil。"""
    src = os.path.abspath(str(source or ""))
    out = os.path.abspath(str(out_path or ""))
    if not src or not os.path.isfile(src):
        raise Exception("源文件不存在，无法裁剪")
    start = float(start_sec or 0)
    if start < 0:
        raise Exception("开始时间不能小于 0")
    end = _coerce_optional_seconds(end_sec)
    if end is not None and end <= start:
        raise Exception("结束时间必须大于开始时间")
    os.makedirs(os.path.dirname(out) or ".", exist_ok=True)
    for old in (out, out + ".part"):
        try:
            if os.path.exists(old):
                os.remove(old)
        except Exception:
            pass
    if start <= 0 and end is None:
        shutil.copy2(src, out)
        return "copy"
    errors = []
    if _ffmpeg_exe():
        args = ["-y", "-ss", "%.3f" % start, "-i", src]
        if end is not None:
            args += ["-t", "%.3f" % max(0.001, end - start)]
        args += ["-map", "0:v?", "-map", "0:a?", "-c", "copy",
                 "-avoid_negative_ts", "make_zero", out]
        ok, err = _run_ffmpeg(args, timeout=3600)
        if ok and os.path.isfile(out) and os.path.getsize(out) > 0:
            return "ffmpeg"
        errors.append("ffmpeg: " + (err or "执行失败"))
        try:
            if os.path.exists(out):
                os.remove(out)
        except Exception:
            pass
    if _android_context_or_platform() is not None:
        ok, err = _android_clip(src, out, start, end)
        if ok:
            return "android"
        errors.append("MediaUtil: " + (err or "执行失败"))
    if not _ffmpeg_exe() and not errors:
        errors.append("未找到 ffmpeg")
    raise Exception("裁剪失败：" + "；".join(errors)[:200])


def _android_media_duration_seconds(src):
    """Android 无 ffmpeg 时用 MediaMetadataRetriever 读取时长（秒）。"""
    if _android_context_or_platform() is None:
        return 0.0
    retriever = None
    try:
        from java import jclass
        retriever = jclass("android.media.MediaMetadataRetriever")()
        retriever.setDataSource(src)
        raw = retriever.extractMetadata(9)
        if raw is None:
            return 0.0
        ms = float(str(raw).strip())
        return max(0.0, ms / 1000.0)
    except Exception:
        return 0.0
    finally:
        try:
            if retriever is not None:
                retriever.release()
        except Exception:
            pass


def _media_duration_seconds(path):
    """读取本地媒体时长（秒）；拿不到返回 0。"""
    src = os.path.abspath(str(path or ""))
    if not src or not os.path.isfile(src):
        return 0.0
    if _ffmpeg_exe():
        try:
            creation = getattr(subprocess, "CREATE_NO_WINDOW", 0) if os.name == "nt" else 0
            proc = subprocess.run([_ffmpeg_exe(), "-i", src], stdout=subprocess.PIPE,
                                  stderr=subprocess.PIPE, timeout=60, creationflags=creation)
            text = (proc.stderr or b"").decode("utf-8", "replace")
            m = re.search(r"Duration:\s*(\d+):(\d+):(\d+(?:\.\d+)?)", text)
            if m:
                return int(m.group(1)) * 3600 + int(m.group(2)) * 60 + float(m.group(3))
        except Exception:
            pass
    return _android_media_duration_seconds(src)


def _validate_merged_output(path, expected_duration=0, merged=True,
                            min_ratio=0.8, max_ratio=1.25, tolerance_sec=2.0):
    """合并 / 转封装后的 MP4 体积与时长校验；返回 {status, note, duration, size}。

    status = ok / suspect / skipped。只做低成本的容器时长和体积检查，
    无法读取时长时降级为 skipped，不会把正常的文件误判成损坏。
    """
    info = {"status": "skipped", "note": "", "duration": 0.0, "size": 0}
    path = str(path or "")
    if not os.path.isfile(path):
        info.update(status="suspect", note="输出文件不存在")
        return info
    try:
        size = os.path.getsize(path)
    except Exception:
        size = 0
    info["size"] = size
    if size <= 0:
        info.update(status="suspect", note="输出文件为空")
        return info
    if merged and size < 1024:
        info.update(status="suspect", note="合并后文件体积异常（%s）" % human_size(size))
        return info
    expected = 0.0
    try:
        expected = max(0.0, float(expected_duration or 0))
    except Exception:
        expected = 0.0
    duration = 0.0
    if str(path).lower().endswith((".mp4", ".m4v", ".mov", ".mkv", ".webm", ".m4a", ".mp3")):
        try:
            duration = float(_media_duration_seconds(path) or 0)
        except Exception:
            duration = 0.0
    info["duration"] = round(duration, 3)
    if duration <= 0:
        if expected > 0:
            info.update(status="suspect", note="合并后无法读取媒体时长，请检查文件是否完整")
        else:
            info.update(status="ok", note="已完成文件体积校验（无法读取时长）")
        return info
    if expected > 0:
        low = expected * min_ratio - tolerance_sec
        high = expected * max_ratio + tolerance_sec
        if duration < max(0.0, low) or duration > high:
            info.update(status="suspect",
                        note="合并后时长异常：期望约 %.1fs，实际 %.1fs" % (expected, duration))
            return info
    info.update(status="ok",
                note="时长 %.1fs · 体积 %s" % (duration, human_size(size)))
    return info


def _clip_output_extension(source_path):
    ext = os.path.splitext(source_path)[1].lower()
    if not re.match(r"^\.[0-9a-z]{1,10}$", ext or ""):
        ext = ".mp4"
    if _ffmpeg_exe():
        return ext
    if _android_context_or_platform() is not None:
        audio_exts = (".mp3", ".m4a", ".aac", ".opus", ".flac", ".wav", ".ogg", ".m4b", ".aiff")
        return ".m4a" if ext in audio_exts else ".mp4"
    return ext


def _make_clip_output_path(source_path, target_dir, rel_source, start, end):
    ext = _clip_output_extension(source_path)
    rel_source = str(rel_source or os.path.basename(source_path)).replace("\\", "/")
    parent = os.path.dirname(rel_source)
    stem = os.path.splitext(os.path.basename(rel_source))[0] or "video"
    label = "片段"
    if end is not None:
        label += " %s-%s" % (_clock_label_file(start), _clock_label_file(end))
    elif start and start > 0:
        label += " %s-结尾" % _clock_label_file(start)
    name = _clean_segment("%s - %s" % (stem, label), 110, ext) or ("clip" + ext)
    if not name.lower().endswith(ext):
        name = _clean_segment(name + ext, 110, ext)
    rel = (parent + "/" + name) if parent else name
    out = _unique_fs_path(_safe_dest_path(target_dir, rel))
    rel_out = os.path.relpath(out, target_dir).replace(os.sep, "/")
    return out, rel_out


def _clock_label(seconds):
    try:
        total = max(0, int(round(float(seconds or 0))))
    except Exception:
        total = 0
    h, rem = divmod(total, 3600)
    m, s = divmod(rem, 60)
    return ("%d:%02d:%02d" % (h, m, s)) if h else ("%02d:%02d" % (m, s))


def _clock_label_file(seconds):
    """文件名安全的时钟标签：MM-SS 或 H-MM-SS（避免 Windows 不允许的冒号）。"""
    try:
        total = max(0, int(round(float(seconds or 0))))
    except Exception:
        total = 0
    h, rem = divmod(total, 3600)
    m, s = divmod(rem, 60)
    return ("%d-%02d-%02d" % (h, m, s)) if h else ("%02d-%02d" % (m, s))


def _split_chapters_file(source_path, target_dir, rel_source, chapters):
    """按章节把本地媒体拆到一个子目录，返回 (目录绝对路径, 相对路径, 文件相对路径列表)。"""
    chapters = _normalize_task_chapters(chapters)
    if not chapters:
        raise Exception("没有可用章节，无法拆分")
    ext = _clip_output_extension(source_path)
    rel_source = str(rel_source or os.path.basename(source_path)).replace("\\", "/")
    parent = os.path.dirname(rel_source)
    stem = os.path.splitext(os.path.basename(rel_source))[0] or "video"
    folder_name = _clean_segment(stem + " - 章节", 100) or "chapters"
    rel_dir = (parent + "/" + folder_name) if parent else folder_name
    out_dir = _unique_dir_path(_safe_dest_path(target_dir, rel_dir))
    rel_dir = os.path.relpath(out_dir, target_dir).replace(os.sep, "/")
    os.makedirs(out_dir, exist_ok=True)
    total_duration = _media_duration_seconds(source_path)
    files = []
    errors = []
    try:
        count = len(chapters)
        for index, ch in enumerate(chapters, 1):
            start = max(0.0, float(ch.get("start") or 0))
            end = float(ch.get("end") or 0)
            if end <= start:
                if index < count:
                    nxt = float(chapters[index].get("start") or 0)
                    if nxt > start:
                        end = nxt
                elif total_duration > start:
                    end = total_duration
            if end <= start:
                errors.append("第 %d 章时间范围无效" % index)
                continue
            title = str(ch.get("title") or ("章节 %d" % index)).strip() or ("章节 %d" % index)
            base = _clean_segment("%02d - %s" % (index, title), 100, ext) or ("%02d%s" % (index, ext))
            if not base.lower().endswith(ext):
                base = _clean_segment(base + ext, 100, ext)
            out = _unique_fs_path(os.path.join(out_dir, base))
            try:
                _clip_media_file(source_path, out, start, end)
                files.append(os.path.relpath(out, target_dir).replace(os.sep, "/"))
            except Exception as exc:
                errors.append("第 %d 章：%s" % (index, str(exc)[:100]))
        if not files:
            raise Exception("章节拆分失败：" + ("；".join(errors)[:180] or "没有可输出片段"))
        return out_dir, rel_dir, files, errors
    except Exception:
        if not files:
            shutil.rmtree(out_dir, ignore_errors=True)
        raise


def _output_disk_size(path):
    try:
        if os.path.isfile(path):
            return os.path.getsize(path)
        if os.path.isdir(path):
            total = 0
            for root, _dirs, files in os.walk(path):
                for name in files:
                    try:
                        total += os.path.getsize(os.path.join(root, name))
                    except Exception:
                        pass
            return total
    except Exception:
        pass
    return 0


def _resolve_chapters_for_task(url, task_chapters):
    chapters = _normalize_task_chapters(task_chapters)
    if chapters:
        return chapters
    if not url:
        return []
    try:
        data = json.loads(parse(url))
        return _normalize_task_chapters(data.get("chapters"))
    except Exception:
        return []


def _finish_download_output(tid, full_path, rel_final, target_dir):
    """处理下载完成后的片段裁剪 / 章节拆分，返回 (路径, 相对路径, kind, files)。"""
    with task_lock:
        t = dict(tasks.get(tid) or {})
    opts = _clip_options_from_task(t)
    if not opts["clip"] and not opts["split"]:
        return full_path, rel_final, "file", [rel_final]
    ext = os.path.splitext(full_path)[1].lower()
    if ext in IMAGE_EXTS:
        raise Exception("图片不支持片段裁剪或章节拆分")
    if opts["split"]:
        chapters = opts["chapters"] or _resolve_chapters_for_task(t.get("url") or "", [])
        if not chapters:
            raise Exception("该视频没有章节信息，无法拆分")
        out_dir, rel_dir, files, _errors = _split_chapters_file(
            full_path, target_dir, rel_final, chapters)
        try:
            if os.path.abspath(full_path) != os.path.abspath(out_dir) and os.path.isfile(full_path):
                os.remove(full_path)
        except Exception:
            pass
        return out_dir, rel_dir, "directory", files
    start = opts["start"] or 0.0
    end = opts["end"]
    out_path, rel_out = _make_clip_output_path(full_path, target_dir, rel_final, start, end)
    try:
        _clip_media_file(full_path, out_path, start, end)
    except Exception:
        try:
            if os.path.exists(out_path):
                os.remove(out_path)
        except Exception:
            pass
        raise
    try:
        if os.path.abspath(full_path) != os.path.abspath(out_path) and os.path.isfile(full_path):
            os.remove(full_path)
    except Exception:
        pass
    return out_path, rel_out, "file", [rel_out]


def _remove_path_safe(base_dir, rel_or_abs):
    text = str(rel_or_abs or "").strip()
    if not text:
        return
    try:
        base = os.path.realpath(str(base_dir or "."))
        fp = os.path.realpath(text if os.path.isabs(text) else os.path.join(base, text))
        if fp == base or not fp.startswith(base + os.sep):
            return
        if os.path.isdir(fp):
            shutil.rmtree(fp, ignore_errors=True)
        elif os.path.exists(fp):
            os.remove(fp)
    except Exception:
        pass


def _remove_task_outputs(task, base_dir):
    t = task or {}
    paths = []
    for p in (t.get("outputFiles") or []):
        if p:
            paths.append(p)
    fn = t.get("filename") or ""
    if fn:
        paths.append(fn)
    seen = set()
    for p in paths:
        norm = os.path.normcase(str(p))
        if norm in seen:
            continue
        seen.add(norm)
        _remove_path_safe(base_dir, p)


def cleanup_download_temp(save_dir, age_hours=24):
    """清理保存目录里遗留的 .part / .ytdl / .tmp 临时文件，只删超过指定时间的。"""
    removed = 0
    root_dir = str(save_dir or "").strip()
    cutoff = time.time() - max(0.0, float(age_hours or 0)) * 3600
    if root_dir and os.path.isdir(root_dir):
        for root, _dirs, files in os.walk(root_dir):
            for name in files:
                if not name.lower().endswith((".part", ".ytdl", ".tmp")):
                    continue
                fp = os.path.join(root, name)
                try:
                    if os.path.getmtime(fp) <= cutoff:
                        os.remove(fp)
                        removed += 1
                except Exception:
                    pass
    try:
        cleanup_temp_artifacts(age_hours)
    except Exception:
        pass
    return removed


def _write_nfo_file(path, meta, media_path):
    def esc(value):
        return _html.escape(str(value or ""), quote=True)

    title = str(meta.get("title") or os.path.splitext(os.path.basename(media_path))[0])
    lines = [
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>',
        "<movie>",
        "  <title>%s</title>" % esc(title),
        "  <source>%s</source>" % esc(meta.get("source") or ""),
        "  <uploader>%s</uploader>" % esc(meta.get("uploader") or ""),
        "  <originalurl>%s</originalurl>" % esc(meta.get("url") or ""),
        "  <plot>%s</plot>" % esc(meta.get("description") or ""),
        "  <dateadded>%s</dateadded>" % esc(meta.get("date") or time.strftime("%Y-%m-%d")),
        "  <duration>%s</duration>" % esc(int(float(meta.get("duration") or 0))),
        "  <filename>%s</filename>" % esc(os.path.basename(media_path)),
        "</movie>",
    ]
    try:
        with open(path, "w", encoding="utf-8") as f:
            f.write("\n".join(lines) + "\n")
        return True
    except Exception:
        return False


def _append_m3u_entry(m3u_path, media_path, title="", duration=0):
    m3u = os.path.abspath(m3u_path)
    try:
        os.makedirs(os.path.dirname(m3u), exist_ok=True)
        entries = []
        if os.path.isfile(m3u):
            with open(m3u, "r", encoding="utf-8-sig", errors="replace") as f:
                entries = [line.rstrip("\r\n") for line in f if line.strip()]
        if not entries or not entries[0].startswith("#EXTM3U"):
            entries.insert(0, "#EXTM3U")
        media_abs = os.path.abspath(media_path)
        if media_abs not in entries:
            label = (title or os.path.basename(media_abs)).replace("\n", " ").strip()
            try:
                dur = max(0, int(float(duration or 0)))
            except Exception:
                dur = 0
            entries.append("#EXTINF:%d,%s" % (dur, label))
            entries.append(media_abs)
            tmp = m3u + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                f.write("\n".join(entries) + "\n")
            os.replace(tmp, m3u)
        return m3u
    except Exception:
        return ""


def postprocess_media(path, save_dir="", options=None, meta=None):
    """下载完成后的纯本地后处理，返回 JSON 字符串。

    支持：归档移动（archiveDir）、转音频（convertAudio）、提取封面（extractCover）、
    生成 Kodi NFO（writeNfo）、追加 M3U 播放列表（writeM3u）、清理临时文件（cleanupTemp）。
    缺少 ffmpeg 时自动跳过需要转码的步骤并写入 notes，不阻塞已完成的任务。
    """
    opts = options if isinstance(options, dict) else {}
    info = meta if isinstance(meta, dict) else {}
    src = os.path.abspath(str(path or ""))
    root_dir = os.path.abspath(str(save_dir or os.path.dirname(src) or "."))
    result = {
        "ok": False, "sourcePath": src, "path": src, "finalPath": src,
        "audioPath": "", "coverPath": "", "nfoPath": "", "m3uPath": "",
        "archived": False, "actions": [], "notes": [], "error": "",
    }
    if not src or not os.path.isfile(src):
        result["error"] = "文件不存在，无法后处理"
        return json.dumps(result, ensure_ascii=False)
    result["ok"] = True
    current = src
    stem = os.path.splitext(os.path.basename(current))[0]

    def log_note(msg):
        if msg and msg not in result["notes"]:
            result["notes"].append(msg)


    archive_dir = str(opts.get("archiveDir") or "").strip()
    if archive_dir:
        try:
            archive_abs = os.path.abspath(archive_dir)
            rel = os.path.relpath(current, root_dir)
            if rel.startswith(".."):
                rel = os.path.basename(current)
            dest = os.path.abspath(os.path.join(archive_abs, rel))
            if os.path.commonpath([archive_abs, os.path.dirname(dest)]) != archive_abs:
                raise Exception("非法的归档路径")
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            dest = _unique_fs_path(dest)
            if os.path.abspath(dest) != os.path.abspath(current):
                shutil.move(current, dest)
                current = dest
                result["archived"] = True
                result["actions"].append("archive")
        except Exception as e:
            log_note("归档失败：" + str(e)[:120])

    result["finalPath"] = current
    result["path"] = current
    ext = os.path.splitext(current)[1].lower()
    title = str(info.get("title") or stem).strip() or stem
    audio_exts = (".mp3", ".m4a", ".aac", ".opus", ".flac", ".wav", ".ogg", ".m4b", ".aiff")
    is_video = ext in VIDEO_AUDIO_EXTS and ext not in audio_exts


    if opts.get("convertAudio"):
        if ext in audio_exts:
            result["audioPath"] = current
            log_note("源文件已是音频，跳过转音频")
        elif not _ffmpeg_exe():
            log_note("未找到 ffmpeg，跳过转音频")
        else:
            base_no_ext = os.path.splitext(current)[0]
            out_mp3 = _unique_fs_path(base_no_ext + ".mp3")
            ok, err = _run_ffmpeg(["-y", "-i", current, "-vn", "-c:a", "libmp3lame", "-q:a", "2", out_mp3])
            if ok and os.path.isfile(out_mp3) and os.path.getsize(out_mp3) > 0:
                result["audioPath"] = out_mp3
                result["actions"].append("audio")
            else:
                try:
                    if os.path.exists(out_mp3):
                        os.remove(out_mp3)
                except Exception:
                    pass
                out_m4a = _unique_fs_path(base_no_ext + ".m4a")
                ok2, err2 = _run_ffmpeg(["-y", "-i", current, "-vn", "-c:a", "aac", "-b:a", "192k", out_m4a])
                if ok2 and os.path.isfile(out_m4a) and os.path.getsize(out_m4a) > 0:
                    result["audioPath"] = out_m4a
                    result["actions"].append("audio")
                else:
                    log_note("转音频失败：" + (err2 or err or "ffmpeg 执行失败")[:120])


    if opts.get("extractCover"):
        if not _ffmpeg_exe():
            log_note("未找到 ffmpeg，跳过提取封面")
        else:
            cover_out = _unique_fs_path(os.path.splitext(current)[0] + ".cover.jpg")
            ok, err = _run_ffmpeg(["-y", "-i", current, "-an", "-vcodec", "copy", "-frames:v", "1", cover_out])
            if not ok or not os.path.isfile(cover_out) or os.path.getsize(cover_out) == 0:
                try:
                    if os.path.exists(cover_out):
                        os.remove(cover_out)
                except Exception:
                    pass
                if is_video:
                    ok, err = _run_ffmpeg(["-y", "-ss", "1", "-i", current, "-an", "-frames:v", "1", cover_out])
                else:
                    ok = False
            if ok and os.path.isfile(cover_out) and os.path.getsize(cover_out) > 0:
                result["coverPath"] = cover_out
                result["actions"].append("cover")
            else:
                log_note("提取封面失败：" + (err or "没有可用封面")[:120])


    if opts.get("writeNfo"):
        nfo = os.path.splitext(current)[0] + ".nfo"
        meta = dict(info)
        meta.setdefault("title", title)
        meta.setdefault("uploader", "")
        meta.setdefault("source", "")
        meta.setdefault("url", "")
        if _write_nfo_file(nfo, meta, current):
            result["nfoPath"] = nfo
            result["actions"].append("nfo")
        else:
            log_note("写入 NFO 失败")


    if opts.get("writeM3u"):
        m3u_path = str(opts.get("m3uPath") or "").strip() or os.path.join(root_dir, "播放列表.m3u")
        written = _append_m3u_entry(m3u_path, current, title, info.get("duration") or 0)
        if written:
            result["m3uPath"] = written
            result["actions"].append("m3u")
        else:
            log_note("写入 M3U 失败")


    if opts.get("cleanupTemp"):
        try:
            age = float(opts.get("cleanupAgeHours") or 24)
        except Exception:
            age = 24.0
        removed = cleanup_download_temp(root_dir, age)
        if removed > 0:
            result["actions"].append("cleanup")
            log_note("已清理 %d 个临时文件" % removed)

    return json.dumps(result, ensure_ascii=False)



_postprocess_options = {
    "archiveDir": "",
    "convertAudio": False,
    "extractCover": False,
    "writeNfo": False,
    "writeM3u": False,
    "cleanupTemp": False,
    "cleanupAgeHours": 24,
}
_postprocess_lock = threading.Lock()


def _normalize_postprocess_options(options):
    if isinstance(options, str):
        try:
            options = json.loads(options)
        except Exception:
            options = {}
    if not isinstance(options, dict):
        options = {}
    try:
        age = float(options.get("cleanupAgeHours") or 24)
    except Exception:
        age = 24.0
    age = max(0.0, min(720.0, age))
    return {
        "archiveDir": str(options.get("archiveDir") or "").strip()[:512],
        "convertAudio": _truthy(options.get("convertAudio")),
        "extractCover": _truthy(options.get("extractCover")),
        "writeNfo": _truthy(options.get("writeNfo")),
        "writeM3u": _truthy(options.get("writeM3u")),
        "cleanupTemp": _truthy(options.get("cleanupTemp")),
        "cleanupAgeHours": age,
    }


def _postprocess_enabled(opts):
    if not isinstance(opts, dict):
        return False
    return bool(str(opts.get("archiveDir") or "").strip()
                or opts.get("convertAudio") or opts.get("extractCover")
                or opts.get("writeNfo") or opts.get("writeM3u")
                or opts.get("cleanupTemp"))


def set_postprocess_options(options):
    """设置下载完成后自动执行的后处理选项，返回规范化后的 JSON。"""
    opts = _normalize_postprocess_options(options)
    with _postprocess_lock:
        _postprocess_options.clear()
        _postprocess_options.update(opts)
    return json.dumps({"ok": True, "enabled": _postprocess_enabled(opts),
                       "options": opts}, ensure_ascii=False)


def get_postprocess_options():
    with _postprocess_lock:
        opts = dict(_postprocess_options)
    return json.dumps({"enabled": _postprocess_enabled(opts), "options": opts},
                      ensure_ascii=False)


def _apply_postprocess_to_task(tid, file_abs, rel_final, save_dir, meta=None):
    """下载/录制完成后的后处理挂钩：移动归档、转音频、封面、NFO、M3U、清临时文件。"""
    with _postprocess_lock:
        opts = dict(_postprocess_options)
    if not _postprocess_enabled(opts):
        return
    try:
        result = json.loads(postprocess_media(file_abs, save_dir, opts, meta or {}))
    except Exception as exc:
        result = {"ok": False, "error": "后处理异常：" + str(exc)[:200],
                  "finalPath": file_abs, "notes": [], "actions": []}
    notes = result.get("notes") or []
    note_text = " · ".join(str(n) for n in notes if n)[:400]
    final_path = str(result.get("finalPath") or file_abs)
    filename = rel_final
    try:
        rel = os.path.relpath(final_path, save_dir).replace(os.sep, "/")
        if rel and rel != ".." and not rel.startswith("../"):
            filename = rel
        else:
            filename = final_path
    except Exception:
        filename = final_path
    with task_lock:
        t = tasks.get(tid)
        if t is None:
            return
        if result.get("ok"):
            t["filename"] = filename
            if t.get("outputFiles"):
                t["outputFiles"] = [filename]
            t["postNotes"] = note_text
            t["postError"] = ""
        else:
            t["postNotes"] = note_text
            t["postError"] = str(result.get("error") or "后处理失败")[:300]
        try:
            if final_path and os.path.exists(final_path):
                size = os.path.getsize(final_path)
                t["total"] = size
                t["downloaded"] = size
        except Exception:
            pass


def run_postprocess_existing(payload):
    """对下载目录里已有的媒体文件补跑一次后处理，返回 JSON 字符串。

    参数：saveDir（默认取当前下载目录）、options（缺省用已设置的后处理选项）、
    limit（最多处理多少个文件，默认 300）。转音频生成的新文件不会被重复处理。
    """
    if isinstance(payload, str):
        try:
            payload = json.loads(payload) if payload.strip() else {}
        except Exception:
            return json.dumps({"ok": False, "error": "后处理参数不是有效 JSON"},
                              ensure_ascii=False)
    if not isinstance(payload, dict):
        payload = {}
    opts_in = payload.get("options")
    if isinstance(opts_in, str):
        try:
            opts_in = json.loads(opts_in)
        except Exception:
            opts_in = None
    if isinstance(opts_in, dict):
        opts = _normalize_postprocess_options(opts_in)
    else:
        with _postprocess_lock:
            opts = _normalize_postprocess_options(dict(_postprocess_options))
    if not _postprocess_enabled(opts):
        return json.dumps({"ok": False, "error": "还没有开启任何后处理选项"},
                          ensure_ascii=False)
    root = str(payload.get("saveDir") or payload.get("save_dir") or "").strip()
    if not root:
        try:
            root = get_download_dir()
        except Exception:
            root = ""
    root = os.path.abspath(root) if root else ""
    if not root or not os.path.isdir(root):
        return json.dumps({"ok": False, "error": "下载目录不存在"}, ensure_ascii=False)
    try:
        limit = int(payload.get("limit") or 300)
    except Exception:
        limit = 300
    limit = max(1, min(2000, limit))
    archive_abs = str(opts.get("archiveDir") or "").strip()
    archive_abs = os.path.abspath(archive_abs) if archive_abs else ""
    files = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(d for d in dirnames
                             if not d.startswith(".") and d != ".thumbnails")
        if archive_abs and os.path.abspath(dirpath) == archive_abs:
            # 归档目录里的文件已在目标位置，避免反复搬移
            dirnames[:] = []
            continue
        for name in sorted(filenames):
            if name.startswith("."):
                continue
            ext = os.path.splitext(name)[1].lower()
            if ext not in VIDEO_AUDIO_EXTS:
                continue
            files.append(os.path.join(dirpath, name))
            if len(files) >= limit:
                break
        if len(files) >= limit:
            break
    processed = 0
    failed = 0
    action_count = 0
    notes = []
    for fp in files:
        try:
            res = json.loads(postprocess_media(
                fp, root, opts, {"title": os.path.splitext(os.path.basename(fp))[0]}))
        except Exception as exc:
            failed += 1
            if len(notes) < 20:
                notes.append("处理失败：" + os.path.basename(fp) + " · " + str(exc)[:120])
            continue
        if res.get("ok"):
            processed += 1
            action_count += len(res.get("actions") or [])
        else:
            failed += 1
        for note in res.get("notes") or []:
            if note and note not in notes and len(notes) < 20:
                notes.append(str(note)[:160])
    return json.dumps({
        "ok": True, "root": root, "total": len(files), "processed": processed,
        "failed": failed, "actions": action_count, "notes": notes,
        "archived": opts["archiveDir"],
    }, ensure_ascii=False)


def _srt_timestamp(seconds):
    ms = int(round(max(0.0, float(seconds)) * 1000))
    h, ms = divmod(ms, 3600000)
    m, ms = divmod(ms, 60000)
    s, ms = divmod(ms, 1000)
    return "%02d:%02d:%02d,%03d" % (h, m, s, ms)


def _pick_lang(codes, want=""):
    codes = [c for c in (codes or []) if c]
    if not codes:
        return ""
    want = (want or "").strip().lower()
    if want:
        for c in codes:
            if c.lower() == want:
                return c
        for c in codes:
            if c.lower().startswith(want.split("-")[0]):
                return c
    for pref in ("zh-hans", "zh-cn", "zh", "ai-zh", "zh-hant", "en", "en-us", "en-gb"):
        for c in codes:
            if c.lower() == pref:
                return c
    return codes[0]


def _bili_subtitle_file(url, title, lang, out_dir, name_template="", quality="",
                        uploader="", media_id="", source="bilibili"):
    bvid, cid, real_title, _pages, _page_no = _bili_cid_for(url)
    data = _bili_api("/x/player/v2", bvid=bvid, cid=cid)
    if data.get("code") not in (0, None):
        raise Exception("B 站字幕接口返回：" + str(data.get("message") or data.get("code")))
    subs = (((data.get("data") or {}).get("subtitle") or {}).get("subtitles") or [])
    subs = [s for s in subs if s.get("subtitle_url")]
    if not subs:
        raise Exception("该视频没有在线字幕")
    picked = None
    want = (lang or "").strip().lower()
    if want:
        for s in subs:
            if (s.get("lan") or "").lower() == want:
                picked = s
                break
            if want.startswith((s.get("lan") or "").lower()):
                picked = s
                break
    if picked is None:
        key = _pick_lang([s.get("lan") or "" for s in subs], lang)
        picked = next((s for s in subs if (s.get("lan") or "") == key), subs[0])
    u = picked.get("subtitle_url") or ""
    if u.startswith("//"):
        u = "https:" + u
    req = urllib.request.Request(u, headers={
        "User-Agent": UA,
        "Referer": "https://www.bilibili.com/",
        "Accept": "application/json,text/plain,*/*",
    })
    cookie = _cookie_header_for(u)
    if cookie:
        req.add_header("Cookie", cookie)
    with urllib.request.urlopen(req, timeout=25) as r:
        payload = json.loads(r.read().decode("utf-8", "replace"))
    body = payload.get("body") or []
    if not body:
        raise Exception("字幕内容为空")
    lines = []
    for i, item in enumerate(body, 1):
        start = item.get("from") or 0
        end = item.get("to") or (float(start) + 2.0)
        content = (item.get("content") or "").strip()
        if not content:
            continue
        lines.extend([str(i), "%s --> %s" % (_srt_timestamp(start), _srt_timestamp(end)),
                      content, ""])
    target_dir = out_dir or get_download_dir()
    os.makedirs(target_dir, exist_ok=True)
    base = _sidecar_base(title or real_title, name_template, quality, source,
                         uploader, media_id)
    lan = re.sub(r"[^0-9A-Za-z_-]", "", picked.get("lan") or "zh") or "zh"
    rel = (base or "B站视频") + "." + lan + ".srt"
    path = _safe_dest_path(target_dir, rel)
    name = os.path.relpath(path, target_dir).replace(os.sep, "/")
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    return json.dumps({"path": path, "name": name, "lang": picked.get("lan") or "",
                       "label": picked.get("lan_doc") or "", "count": len(body),
                       "title": real_title}, ensure_ascii=False)


def _ytdlp_subtitle_file(url, title, lang, out_dir, name_template="", quality="",
                         uploader="", media_id="", source=""):
    with yt_dlp.YoutubeDL(_ydl_opts(url, noplaylist=True)) as ydl:
        info = ydl.extract_info(url, download=False)
    if not info:
        raise Exception("解析页面失败，拿不到字幕列表")
    groups = info.get("subtitles") or {}
    if not groups:
        groups = info.get("automatic_captions") or {}
    if not groups:
        raise Exception("该视频没有在线字幕")
    code = _pick_lang(list(groups.keys()), lang)
    formats = groups.get(code) or []
    picked = None
    for want_ext in ("srt", "vtt", "ass", "ssa"):
        for f in formats:
            if (f.get("ext") or "").lower() == want_ext and f.get("url"):
                picked = f
                break
        if picked:
            break
    if not picked:
        raise Exception("字幕格式不可用（需要 srt / vtt / ass）")
    u = picked.get("url") or ""
    req = urllib.request.Request(u, headers=_play_headers(url))
    with urllib.request.urlopen(req, timeout=30) as r:
        data = r.read()
    if not data:
        raise Exception("字幕内容为空")
    ext = (picked.get("ext") or "srt").lower()
    target_dir = out_dir or get_download_dir()
    os.makedirs(target_dir, exist_ok=True)
    base = _sidecar_base(title or info.get("title") or "视频", name_template, quality,
                         source, uploader, media_id)
    safe_code = re.sub(r"[^0-9A-Za-z_-]", "", code) or "und"
    rel = (base or "video") + "." + safe_code + "." + ext
    path = _safe_dest_path(target_dir, rel)
    name = os.path.relpath(path, target_dir).replace(os.sep, "/")
    with open(path, "wb") as f:
        f.write(data)
    return json.dumps({"path": path, "name": name, "lang": code, "label": code,
                       "count": 0, "title": info.get("title") or title},
                      ensure_ascii=False)


def _ytdlp_subtitle_options(real):
    try:
        with yt_dlp.YoutubeDL(_ydl_opts(real, noplaylist=True)) as ydl:
            info = ydl.extract_info(real, download=False)
    except Exception as e:
        raise Exception("读取在线字幕列表失败：" + str(e)[:120])
    out = []
    seen = set()
    for auto, group in ((False, (info or {}).get("subtitles") or {}),
                        (True, (info or {}).get("automatic_captions") or {})):
        for code, items in (group or {}).items():
            if not items or code in seen:
                continue
            seen.add(code)
            name = ""
            for it in items:
                if isinstance(it, dict) and it.get("name"):
                    name = it.get("name")
                    break
            out.append({"code": code, "name": name or code, "auto": auto})
        if len(out) >= 40:
            break
    return out


def site_subtitles(url):
    """返回站点可用字幕语言列表（不下载正文），结构与解析结果的 subtitles 一致。"""
    url = _first_url(url)
    if not url.lower().startswith(("http://", "https://")):
        raise Exception("请输入完整的 http(s) 链接")
    real = _resolve_short(url) or url
    errors = []
    if _host_is(real, "bilibili.com", "b23.tv"):
        try:
            bvid, cid, _title, _pages, _page_no = _bili_cid_for(real)
            items = _bili_subtitle_options(bvid, cid)
            if items:
                return json.dumps({"items": items, "source": "bilibili"}, ensure_ascii=False)

            errors.append("B 站接口未返回可用字幕")
        except Exception as e:
            errors.append("B 站：" + str(e)[:100])
    try:
        items = _ytdlp_subtitle_options(real)
        return json.dumps({"items": items, "source": "site"}, ensure_ascii=False)
    except Exception as e:
        errors.append(str(e)[:120])
    if any("B 站" in x for x in errors):
        return json.dumps({"items": [], "source": "bilibili"}, ensure_ascii=False)
    raise Exception("读取在线字幕列表失败（" + "；".join(errors)[:160] + "）")


def download_subtitles(url, title="", lang="", out_dir="", name_template="",
                       quality="", uploader="", media_id="", source=""):
    """在线字幕：B 站走官方字幕接口，其它站点用 yt-dlp 的字幕列表。"""
    url = _first_url(url)
    if not url.lower().startswith(("http://", "https://")):
        raise Exception("请输入完整的 http(s) 链接")
    real = _resolve_short(url) or url
    errors = []
    if _host_is(real, "bilibili.com", "b23.tv"):
        try:
            return _bili_subtitle_file(real, title, lang, out_dir, name_template,
                                       quality, uploader, media_id, source or "bilibili")
        except Exception as e:
            errors.append("B 站：" + str(e))
    try:
        return _ytdlp_subtitle_file(real, title, lang, out_dir, name_template,
                                    quality, uploader, media_id, source)
    except Exception as e:
        errors.append(str(e))
    raise Exception("没有找到在线字幕（" + "；".join(errors)[:180] + "）")


register_site("bilibili", ("bilibili.com", "b23.tv"),
              lambda u: json.dumps(_bilibili_parse(u), ensure_ascii=False))
register_site("douyin", ("douyin.com", "iesdouyin.com"),
              lambda u: json.dumps(_douyin_parse(u), ensure_ascii=False))


def set_parse_ttl(seconds):
    try:
        _parse_ttl[0] = max(0, int(seconds or 0))
    except Exception:
        _parse_ttl[0] = 600


def clear_parse_cache():
    _parse_cache.clear()


def _rules_file():
    try:
        return os.path.join(_internal_dir(), "vsp_rules.json")
    except Exception:
        return None


def _normalize_user_rule(rule):
    if not isinstance(rule, dict):
        return None
    hosts = rule.get("hosts") or []
    if isinstance(hosts, str):
        hosts = [hosts]
    clean_hosts = []
    for item in hosts:
        host = str(item or "").strip().lower()
        if host.startswith("*."):
            host = host[2:]
        host = host.lstrip(".")
        if host and re.match(r"^[a-z0-9.-]+$", host) and host not in clean_hosts:
            clean_hosts.append(host)
    if not clean_hosts:
        return None
    kind = str(rule.get("kind") or "referer").strip().lower()
    if kind not in ("referer", "direct", "regex", "json"):
        kind = "referer"
    out = {
        "name": str(rule.get("name") or "custom").strip()[:60] or "custom",
        "hosts": clean_hosts[:50],
        "kind": kind,
    }
    for key, limit in (("pattern", 4000), ("referer", 1000), ("urlTemplate", 1000)):
        value = rule.get(key)
        if value is not None and str(value).strip():
            out[key] = str(value).strip()[:limit]
    if "group" in rule:
        try:
            out["group"] = int(rule.get("group"))
        except Exception:
            out["group"] = str(rule.get("group"))[:20]
    return out


def _load_user_rules():
    """用户规则：固定放在引擎私有目录，不写进下载目录。"""
    path = _rules_file()
    if not path or not os.path.exists(path):
        return []
    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
        if not isinstance(data, list):
            return []
        out = []
        for item in data[:100]:
            normalized = _normalize_user_rule(item)
            if normalized:
                out.append(normalized)
        return out
    except Exception:
        return []


def save_user_rules(rules):
    """原子写入用户规则文件；供设置页 / 后端调用。返回写入条数。"""
    normalized = []
    items = rules
    if isinstance(rules, str):
        try:
            items = json.loads(rules)
        except Exception:
            items = []
    if isinstance(items, dict):
        items = items.get("rules") or []
    if isinstance(items, list):
        for item in items[:100]:
            rule = _normalize_user_rule(item)
            if rule:
                normalized.append(rule)
    path = _rules_file()
    if not path:
        raise Exception("规则目录不可用")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(normalized, f, ensure_ascii=False, indent=2)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)
    clear_parse_cache()
    return str(len(normalized))


def describe_rules():
    rules = [{"name": r["name"], "hosts": list(r["hosts"]), "builtin": True} for r in _SITE_RULES]
    for r in _load_user_rules():
        item = {"name": r.get("name") or "custom", "hosts": list(r.get("hosts") or []),
                "builtin": False, "kind": r.get("kind") or "referer"}
        for key in ("pattern", "referer", "urlTemplate", "group"):
            if r.get(key) not in (None, ""):
                item[key] = r[key]
        rules.append(item)
    return rules


def _json_path_values(data, path):
    """轻量 JSON 路径：a.b[0].c，支持 * 通配数组 / 对象。"""
    p = str(path or "").strip()
    if p.startswith("$"):
        p = p[1:]
    p = p.replace("[", ".").replace("]", "")
    parts = [part.strip().strip("'\"") for part in p.split(".") if part.strip().strip("'\"")]
    values = [data]
    for part in parts:
        nxt = []
        for value in values:
            if part == "*":
                if isinstance(value, dict):
                    nxt.extend(value.values())
                elif isinstance(value, list):
                    nxt.extend(value)
            elif isinstance(value, dict):
                if part in value:
                    nxt.append(value[part])
            elif isinstance(value, list):
                if part.isdigit() and int(part) < len(value):
                    nxt.append(value[int(part)])
                else:
                    for item in value:
                        if isinstance(item, dict) and part in item:
                            nxt.append(item[part])
        values = nxt
        if not values:
            break
    return values


def _iter_json_strings(value, limit=500):
    stack = [value]
    seen = 0
    while stack and seen < limit:
        cur = stack.pop()
        if isinstance(cur, str):
            seen += 1
            yield cur
        elif isinstance(cur, dict):
            stack.extend(reversed(list(cur.values())))
        elif isinstance(cur, list):
            stack.extend(reversed(cur))


def _rule_value_url(rule, value, base_url):
    text = _html.unescape(_unescape(str(value or "").strip()))
    if not text:
        return ""
    template = str(rule.get("urlTemplate") or "").strip()
    if template:
        try:
            text = template.format(
                value=urllib.parse.quote(text, safe=":/?&=%#@+~._-"),
                raw=text, url=base_url)
        except Exception:
            text = template.replace("{value}", text).replace("{url}", base_url)
        text = _html.unescape(_unescape(text.strip()))
    if text.startswith("//"):
        text = "https:" + text
    elif text.startswith("/"):
        text = urllib.parse.urljoin(base_url, text)
    if text.lower().startswith(("http://", "https://")):
        return text
    if not re.search(r"\s", text) and ("/" in text or re.search(
            r"\.(?:m3u8|mp4|m4v|webm|flv|mov|mkv)(?:$|[?#])", text, re.I)):
        resolved = urllib.parse.urljoin(base_url, text)
        if resolved.lower().startswith(("http://", "https://")):
            return resolved
    found = _scan_media(text, base_url)
    return found[0] if found else ""


def _rule_extract_url(rule, url, html):
    kind = rule.get("kind")
    title = ""
    m = _OG_RE("og:title").search(html) or _TITLE_RE.search(html)
    if m:
        title = _html.unescape(re.sub(r"<[^>]+>", "", m.group(1))).strip()
    if kind == "regex":
        pattern = str(rule.get("pattern") or "")
        if not pattern:
            raise Exception("规则缺少 pattern 正则")
        try:
            rx = re.compile(pattern, re.I | re.S)
        except re.error as e:
            raise Exception("规则正则无效：" + str(e)[:100])
        texts = [_html.unescape(_unescape(html)), html]
        for text in texts:
            match = rx.search(text)
            if not match:
                continue
            group = rule.get("group", 1)
            value = ""
            try:
                if isinstance(group, str) and not group.lstrip("-").isdigit():
                    value = match.group(group) or ""
                else:
                    value = match.group(int(group)) or ""
            except Exception:
                value = ""
            if not value:
                value = next((g for g in match.groups() if g), "") or match.group(0)
            found = _rule_value_url(rule, value, url)
            if found:
                return found, title
        raise Exception("规则正则未匹配到可用地址")
    if kind == "json":
        try:
            data = json.loads(html)
        except Exception:
            found = _scan_media(html, url)
            if found:
                return found[0], title
            raise Exception("页面不是有效 JSON")
        path = str(rule.get("pattern") or rule.get("path") or "").strip()
        candidates = []
        if path:
            candidates = list(_json_path_values(data, path))
        else:
            candidates = list(_iter_json_strings(data))

            for value in candidates:
                found = _rule_value_url(rule, value, url)
                if found and _MEDIA_RE.search(found):
                    return found, title
        for value in candidates:
            for text in (_iter_json_strings(value) if not isinstance(value, str) else [value]):
                found = _rule_value_url(rule, text, url)
                if found:
                    return found, title
        raise Exception("规则 JSON 路径未找到可用地址")
    return "", title


def _rule_parse_data(rule, url, html):
    referer = str(rule.get("referer") or "").strip() or _referer_for(url)
    found, title = _rule_extract_url(rule, url, html)
    host = urllib.parse.urlparse(url).hostname or ""
    return {
        "title": title or host or "自定义规则",
        "id": "",
        "uploader": host,
        "duration": 0,
        "thumbnail": "",
        "description": "",
        "webpageUrl": url,
        "videos": [_direct_format(found, 0)],
        "audios": [],
        "images": [],
        "source": rule.get("name") or "custom",
        "referer": referer,
    }


def _looks_playlist_url(url):
    low = (url or "").lower()
    return ("list=" in low or "/playlist" in low or "/collection" in low
            or "medialist" in low or "/series" in low
            or _looks_channel_url(low))


def _looks_channel_url(url):
    """频道 / UP 主主页：YouTube @handle、/channel/、/user/、/c/ 与 B 站空间等。"""
    low = (url or "").strip().lower()
    if not low:
        return False
    try:
        p = urllib.parse.urlparse(low)
        host = (p.hostname or "").lower()
        path = (p.path or "").rstrip("/")
    except Exception:
        return False
    if host.endswith("space.bilibili.com"):
        return True
    if (host.endswith("bilibili.com") or host.endswith("b23.tv")) and re.search(r"/space/\d+", path):
        return True
    if host.endswith("youtube.com") or host.endswith("youtu.be"):
        if path.startswith(("/@", "/channel/", "/c/", "/user/")):
            return True
        return path.endswith(("/videos", "/shorts", "/streams", "/playlists", "/podcasts"))
    if host.endswith("douyin.com") or host.endswith("iesdouyin.com"):

        return "/user/" in path and not _DY_QUERY_ID_RE.search(low)
    if "/channel/" in path or "/@" in path:
        return True
    return False




_DEDICATED_EXTRACTOR_CACHE = {}


def _has_dedicated_extractor(url):
    """这个地址除了 yt-dlp 的 GenericIE 之外，有没有站点专用提取器。

    DPlayer 一类 WordPress 影视站 yt-dlp 根本不认，走 yt-dlp 只会白等一次
    超时并打印 ERROR: Unsupported URL，然后才轮到 HTML 直挖。这类站点应先扫 HTML。
    """
    try:
        host = (urllib.parse.urlparse(url).hostname or "").lower()
    except Exception:
        host = ""
    if host and host in _DEDICATED_EXTRACTOR_CACHE:
        return _DEDICATED_EXTRACTOR_CACHE[host]
    try:
        from yt_dlp.extractor import gen_extractor_classes
        hit = False
        for ie in gen_extractor_classes():
            if ie.__name__ == "GenericIE":
                continue
            try:
                if ie.suitable(url):
                    hit = True
                    break
            except Exception:
                continue
    except Exception:
        return True
    if host:
        _DEDICATED_EXTRACTOR_CACHE[host] = hit
    return hit


def parse(url):
    """解析入口：注册表顺序 -> (普通网页先扫 HTML) -> yt-dlp -> HTML 通用兜底，并带 TTL 缓存。"""
    url = _first_url(url)
    if not url.lower().startswith(("http://", "https://")):
        raise Exception("请输入完整的 http(s) 链接")

    cached = _parse_cache.get(url)
    if cached and time.time() - cached[0] < _parse_ttl[0]:
        return cached[1]


    parsed_path = (urllib.parse.urlparse(url).path or "").lower()
    if parsed_path.endswith(".m3u8"):
        name = os.path.splitext(os.path.basename(parsed_path))[0] or "HLS 直播流"
        text = json.dumps({
            "title": name, "id": "", "uploader": "", "duration": 0,
            "thumbnail": "", "description": "", "webpageUrl": url,
            "videos": [{
                "formatId": DIRECT_PREFIX + url, "ext": "m3u8", "container": "hls",
                "quality": "HLS 直播流", "width": None, "height": None, "bitrate": 0,
                "size": "-", "url": url, "protocol": "m3u8_native",
                "vcodec": None, "acodec": None, "needsMerge": False,
            }],
            "audios": [], "images": [], "subtitles": [], "source": "hls",
            "isLive": True, "playlistCount": 0, "pageCount": 0,
        }, ensure_ascii=False)
        if _parse_ttl[0] > 0:
            _parse_cache_put(url, text)
        return text

    def finish(text):


        try:
            data = json.loads(text)
            if (max(int(data.get("playlistCount") or 0),
                    int(data.get("pageCount") or 0)) <= 1
                    and _looks_playlist_url(url)):
                items = playlist_entries(url, 200)
                if len(items) > 1:
                    data["playlistCount"] = len(items)
                    data["webpageUrl"] = url
                    text = json.dumps(data, ensure_ascii=False)
        except Exception:
            pass
        _parse_cache_put(url, text)
        return text

    errors = {}
    channel_url = url
    if not _looks_channel_url(channel_url):
        try:
            hint = _resolve_short(url)
        except Exception:
            hint = ""
        if hint and hint != url and _looks_channel_url(hint):
            channel_url = hint


    if _looks_channel_url(channel_url):
        try:
            items = playlist_entries(url, 200)
            first = next((it.get("url") for it in items if it.get("url")), "")
            if first and not _looks_channel_url(first):
                text = parse(first)
                data = json.loads(text)
                data["webpageUrl"] = url
                if len(items) > 1:
                    data["playlistCount"] = len(items)
                out = json.dumps(data, ensure_ascii=False)
                if _parse_ttl[0] > 0:
                    _parse_cache_put(url, out)
                return out
        except Exception as e:
            errors["channel"] = str(e)

    user_rules = _load_user_rules()
    try:
        _USER_REFERERS.clear()
        for rule in user_rules:
            ref = str(rule.get("referer") or "").strip()
            if ref:
                for host in rule.get("hosts") or []:
                    _USER_REFERERS[host] = ref
    except Exception:
        pass

    for rule in _SITE_RULES:
        if _host_is(url, *rule["hosts"]):
            try:
                return finish(rule["parser"](url))
            except Exception as e:
                errors[rule["name"]] = str(e)

    for rule in user_rules:
        hosts = [h for h in (rule.get("hosts") or []) if h]
        if not hosts or not _host_is(url, *hosts):
            continue
        kind = rule.get("kind") or "referer"
        if kind == "direct":
            title = url.rstrip("/").split("/")[-1].split("?")[0] or "页面直链"
            data = {
                "title": title, "videos": [_direct_format(url, 0)],
                "audios": [], "images": [], "source": rule.get("name") or "custom",
                "webpageUrl": url,
            }
            return finish(json.dumps(data, ensure_ascii=False))
        if kind in ("regex", "json"):
            try:
                referer = str(rule.get("referer") or "").strip() or _referer_for(url)
                html = _fetch(url, referer)
                data = _rule_parse_data(rule, url, html)
                if data.get("videos"):
                    return finish(json.dumps(data, ensure_ascii=False))
                raise Exception("规则未找到可用直链")
            except Exception as e:
                errors[rule.get("name") or "custom"] = str(e)

    real = _resolve_short(url)
    if _host_is(real, "x.com", "twitter.com", "mobile.twitter.com"):
        try:
            xdata = _x_status_parse(real)
            if xdata:
                return finish(json.dumps(xdata, ensure_ascii=False))
        except Exception as e:
            errors["x"] = str(e)
    generic_data = None
    if not _has_dedicated_extractor(real):


        try:
            generic_data = _generic_parse(real)
            if generic_data["videos"] or generic_data["images"]:
                return finish(json.dumps(generic_data, ensure_ascii=False))
        except Exception as e:
            errors["generic"] = str(e)

    try:
        with yt_dlp.YoutubeDL(_ydl_opts(real)) as ydl:
            info = ydl.extract_info(real, download=False)
        if info:
            entries = info.get("entries")
            playlist_count = sum(1 for e in entries if e) if entries else 0
            if entries:
                info = next((e for e in entries if e), info)
            if info.get("formats") or info.get("url"):
                _remember_formats(real, info)
                data = normalize(info)
                if playlist_count > 1:


                    data["playlistCount"] = playlist_count
                    data["webpageUrl"] = real
                if data["videos"] or data["audios"] or data["images"]:
                    return finish(json.dumps(data, ensure_ascii=False))
    except Exception as e:
        errors["ytdlp"] = str(e)

    data = generic_data if generic_data is not None else _generic_parse(real)
    if not data["videos"] and not data["images"]:
        if _looks_channel_url(channel_url) and errors.get("channel"):
            raise Exception(errors["channel"])
        if "bilibili" in errors:
            raise Exception("B 站解析失败：" + errors["bilibili"])
        if "douyin" in errors:
            raise Exception(errors["douyin"])
        host = (urllib.parse.urlparse(real).hostname or "").lower()
        if host.endswith(("x.com", "twitter.com", "mobile.twitter.com")):
            raise Exception("X（Twitter）视频通常需要登录 Cookie 才能解析；请在设置里导入 Cookie 后重试，或换一条公开视频链接")
        raise Exception("该页面找不到可下载的音视频直链（可能需要登录或由脚本动态加载）")
    return finish(json.dumps(data, ensure_ascii=False))


def _page_cursor_encode(obj):
    try:
        raw = json.dumps(obj or {}, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")
    except Exception:
        return ""


def _page_cursor_decode(text):
    s = str(text or "").strip()
    if not s:
        return {}
    try:
        s += "=" * (-len(s) % 4)
        raw = base64.urlsafe_b64decode(s.encode("ascii"))
        data = json.loads(raw.decode("utf-8"))
        return data if isinstance(data, dict) else {}
    except Exception:
        return {}


def playlist_page(url, limit=200, offset=0, cursor="", include_channel=True):
    """播放列表 / 合集 / 频道 / UP 主主页的分页读取。

    返回 {"items", "count", "offset", "limit", "hasMore", "channel", "nextCursor"}。
    offset 是绝对偏移；cursor 是上次返回的不透明 nextCursor，可避免重复请求前几页。
    """
    url = _first_url(url)
    if not url.lower().startswith(("http://", "https://")):
        raise Exception("请输入完整的 http(s) 链接")
    real = _resolve_short(url) or url
    limit = max(1, min(int(limit or 200), 500))
    try:
        offset = max(0, int(offset or 0))
    except Exception:
        offset = 0
    cursor = str(cursor or "").strip()
    token = _page_cursor_decode(cursor)
    used_cursor = bool(cursor) and bool(token)

    def finish(items, has_more, next_token_obj, channel, abs_off):
        next_cursor = _page_cursor_encode(next_token_obj) if (has_more and next_token_obj) else ""
        more = bool(has_more and next_cursor)
        if include_channel:
            ch = dict(channel or {})
            ch["source"] = ch.get("source") or ("channel" if _looks_channel_url(real) else "playlist")
            ch["url"] = ch.get("url") or real
            ch["hasMore"] = more
            ch["count"] = len(items)
        else:
            ch = {}
        return {
            "items": items,
            "count": len(items),
            "offset": int(abs_off),
            "limit": int(limit),
            "hasMore": more,
            "channel": ch,
            "nextCursor": next_cursor,
        }


    if _host_is(real, "bilibili.com", "b23.tv"):
        mid = _bili_space_mid(real)
        if mid:
            tok = token if (used_cursor and token.get("k") == "bilibili"
                            and str(token.get("mid") or "") == mid) else {}
            if not cursor and offset == 0 and not include_channel:
                items = _bili_space_entries(mid, limit)
                has_more = len(items) >= limit
                next_obj = {"k": "bilibili", "mid": mid, "abs": len(items)} if has_more else {}
                return finish(items, has_more, next_obj, {}, 0)
            if tok.get("pn") is not None and int(tok.get("pn") or 0) > 0:
                start_pn = int(tok.get("pn") or 1)
                skip = max(0, int(tok.get("skip") or 0))
                abs_off = max(0, int(tok.get("abs") if tok.get("abs") is not None else offset))
            else:
                abs_off = max(0, int(tok.get("abs"))) if tok.get("abs") is not None else offset
                start_pn = abs_off // 30 + 1
                skip = abs_off % 30
            page_data = _bili_space_entries_page(mid, limit, abs_off, start_pn, skip)
            items = page_data["items"]
            has_more = page_data["hasMore"]
            nxt = {}
            if has_more:
                nxt = {"k": "bilibili", "mid": mid, "pn": page_data["pn"],
                       "skip": page_data["skip"], "abs": abs_off + len(items)}
            total = int(page_data.get("total") or 0)
            channel = {"title": "", "uploader": "", "avatar": "", "total": total,
                       "source": "bilibili",
                       "url": "https://space.bilibili.com/%s" % mid}
            if include_channel:
                meta = _bili_space_meta(mid)
                channel["title"] = channel["uploader"] = str(meta.get("title") or "")
                channel["avatar"] = str(meta.get("avatar") or "")
                if not total:
                    channel["total"] = int(meta.get("total") or 0)
            return finish(items, has_more, nxt, channel, abs_off)


    if _host_is(real, "douyin.com", "iesdouyin.com"):
        parsed = urllib.parse.urlparse(real)
        if re.search(r"/(?:share/)?user/[^/?#]+", parsed.path or "", re.I):
            sec_uid = _douyin_user_sec_uid(real)
            if not sec_uid:
                raise Exception("抖音个人主页链接缺少用户 ID（/user/self 需要登录 Cookie，请改用对方主页链接）")
            tok = token if (used_cursor and token.get("k") == "douyin"
                            and str(token.get("sec") or "") == sec_uid) else {}
            if not cursor and offset == 0 and not include_channel:
                items = _douyin_user_entries(sec_uid, limit)
                has_more = len(items) >= limit
                next_obj = {"k": "douyin", "sec": sec_uid, "abs": len(items)} if has_more else {}
                return finish(items, has_more, next_obj, {}, 0)
            if tok.get("c"):
                start_cursor = str(tok.get("c") or "0")
                skip = max(0, int(tok.get("skip") or 0))
                abs_off = max(0, int(tok.get("abs") if tok.get("abs") is not None else offset))
            else:
                abs_off = max(0, int(tok.get("abs"))) if tok.get("abs") is not None else offset
                start_cursor = "0"
                skip = abs_off
            page_data = _douyin_user_entries_page(sec_uid, limit, abs_off, start_cursor, skip)
            items = page_data["items"]
            has_more = page_data["hasMore"]
            nxt = {}
            if has_more:
                nxt = {"k": "douyin", "sec": sec_uid, "c": page_data["cursor"],
                       "skip": page_data["skip"], "abs": abs_off + len(items)}
            channel = {"title": "", "uploader": "", "avatar": "", "total": 0,
                       "source": "douyin",
                       "url": "https://www.douyin.com/user/%s" % urllib.parse.quote(sec_uid, safe="")}
            if include_channel:
                meta = _douyin_user_meta(sec_uid)
                channel["title"] = channel["uploader"] = str(meta.get("title") or "")
                channel["avatar"] = str(meta.get("avatar") or "")
            return finish(items, has_more, nxt, channel, abs_off)


    if _host_is(real, "bilibili.com", "b23.tv"):
        bvid, aid = _bili_ids(real)
        try:
            if bvid or aid:
                view = _bili_api("/x/web-interface/view",
                                 **({"bvid": bvid} if bvid else {"aid": aid}))
                vd = view.get("data") or {}
                bvid = vd.get("bvid") or bvid
                pages = vd.get("pages") or []
                if len(pages) > 1:
                    base_title = vd.get("title") or "B 站视频"
                    if used_cursor and token.get("k") == "bili-pages":
                        abs_off = max(0, int(token.get("abs") if token.get("abs") is not None else offset))
                    else:
                        abs_off = offset
                    window = pages[abs_off:abs_off + limit]
                    items = []
                    for idx, p in enumerate(window, start=abs_off + 1):
                        page_no = p.get("page") or idx
                        part = (p.get("part") or "").strip()
                        items.append({
                            "url": "https://www.bilibili.com/video/%s?p=%d" % (bvid, page_no),
                            "title": (base_title + " P%d" % page_no + (" " + part if part else "")),
                            "source": "bilibili",
                            "duration": max(0, int(p.get("duration") or 0)),
                        })
                    has_more = abs_off + len(window) < len(pages)
                    nxt = {"k": "bili-pages", "bvid": bvid,
                           "abs": abs_off + len(window)} if has_more else {}
                    owner = vd.get("owner") or {}
                    face = str(owner.get("face") or "")
                    if face.startswith("//"):
                        face = "https:" + face
                    channel = {"title": base_title, "uploader": str(owner.get("name") or ""),
                               "avatar": face, "total": len(pages), "source": "bilibili",
                               "url": real}
                    return finish(items, has_more, nxt, channel, abs_off)
        except Exception:
            pass

    source = "channel" if _looks_channel_url(real) else "playlist"
    if used_cursor and token.get("k") == "generic" and token.get("abs") is not None:
        abs_off = max(0, int(token.get("abs")))
    else:
        abs_off = offset
    need = abs_off + limit + 1
    out = []
    seen = set()

    def entry_url(e):
        u = (e.get("webpage_url") or e.get("url") or "").strip()
        if u.lower().startswith(("http://", "https://")):
            return u
        ie = str(e.get("ie_key") or e.get("extractor_key") or e.get("extractor") or "").lower()
        vid = str(e.get("id") or "").strip()
        if not vid:
            return ""
        if "youtube" in ie:
            return "https://www.youtube.com/watch?v=" + vid
        if "bilibili" in ie:
            return "https://www.bilibili.com/video/" + vid
        return ""

    def collect(entries, depth=0):
        for e in entries or []:
            if len(out) >= need:
                return
            if not isinstance(e, dict):
                continue
            sub = e.get("entries")
            if sub and depth < 2:

                collect(sub, depth + 1)
                continue
            u = entry_url(e)
            if not u or u in seen:
                continue
            seen.add(u)
            try:
                dur = max(0, int(float(e.get("duration") or 0)))
            except Exception:
                dur = 0
            out.append({
                "url": u,
                "title": str(e.get("title") or e.get("fulltitle") or "").strip(),
                "source": source,
                "duration": dur,
            })

    info = None
    try:
        with yt_dlp.YoutubeDL(_ydl_opts(real, noplaylist=False, extract_flat=True)) as ydl:
            info = ydl.extract_info(real, download=False)
    except Exception:
        info = None
    collect((info or {}).get("entries"))
    if not out:
        single_url = (info or {}).get("webpage_url") or real
        try:
            single_dur = max(0, int(float((info or {}).get("duration") or 0)))
        except Exception:
            single_dur = 0
        out.append({
            "url": single_url,
            "title": str((info or {}).get("title") or "").strip(),
            "source": "single",
            "duration": single_dur,
        })
    total_entries = len(out)
    window = out[abs_off:abs_off + limit]
    has_more = abs_off + len(window) < total_entries
    nxt = {"k": "generic", "abs": abs_off + len(window)} if has_more else {}
    title = str((info or {}).get("title") or "").strip()
    uploader = str((info or {}).get("uploader") or (info or {}).get("channel")
                   or (info or {}).get("creator") or "").strip()
    try:
        total = int((info or {}).get("playlist_count") or 0)
    except Exception:
        total = 0
    if not total:
        total = total_entries
    channel = {"title": title, "uploader": uploader, "avatar": "", "total": total,
               "source": source, "url": real}
    return finish(window, has_more, nxt, channel, abs_off)


def playlist_entries(url, limit=200):
    """列出播放列表 / 合集 / B 站多 P 的条目；单条视频返回自身。

    只做扁平提取（extract_flat），不解析每个条目的清晰度，几十条也能很快返回。
    需要分页/主页昵称头像时用 playlist_page。
    """
    return playlist_page(url, limit=limit, offset=0, cursor="", include_channel=False)["items"]


def playlist_entries_json(url, limit=200):
    """给 Java / CLI 用的 JSON 包装：Python list 直接 toString 出来的不是 JSON。"""
    return json.dumps(playlist_entries(url, limit), ensure_ascii=False)


def playlist_page_json(url, limit=200, offset=0, cursor=""):
    """分页合集 JSON（含 count/offset/limit/hasMore/channel/nextCursor），给 Web/CLI 用。"""
    return json.dumps(playlist_page(url, limit, offset, cursor, include_channel=True),
                      ensure_ascii=False)


def _queue_playlist_items(items, title_prefix="", audio_only=False):
    added = skipped = failed = 0
    first_error = ""
    fmt = AUDIO_PREFIX + "best" if audio_only else "best"
    seen = set()
    count = 0
    for item in items or []:
        if not isinstance(item, dict):
            continue
        page = str(item.get("url") or "").strip()
        if not page.lower().startswith(("http://", "https://")) or page in seen:
            continue
        seen.add(page)
        count += 1
        title = ((title_prefix or "").strip() + " " + str(item.get("title") or "")).strip()
        if not title:
            title = "播放列表条目"
        if str(has_active_download(page, fmt)) == "1":
            skipped += 1
            continue
        try:
            start_download(page, fmt, title, source=item.get("source") or "playlist",
                           audio_only=audio_only, index=count)
            added += 1
        except Exception as e:
            failed += 1
            if not first_error:
                first_error = str(e)[:80]
    return {"count": added, "total": len(seen), "skipped": skipped,
            "failed": failed, "error": first_error}


def start_playlist_download(url, title_prefix="", limit=100, audio_only=False):
    """把播放列表里的条目逐条加入现有队列，返回实际加入数量。"""
    items = playlist_entries(url, limit)
    return json.dumps(_queue_playlist_items(items, title_prefix, audio_only),
                      ensure_ascii=False)


def start_playlist_items_download(items_json, title_prefix="", audio_only=False):
    """按界面勾选的条目加入队列；items_json 为 [{url,title,source}] 的 JSON。"""
    try:
        items = json.loads(items_json) if isinstance(items_json, str) else items_json
    except Exception:
        items = []
    if isinstance(items, dict):
        items = items.get("items") or []
    if not isinstance(items, list):
        items = []
    if len(items) > 500:
        items = items[:500]
    return json.dumps(_queue_playlist_items(items, title_prefix, audio_only),
                      ensure_ascii=False)


def normalize(info):
    videos, audios, images = [], [], []
    for f in info.get("formats", []):
        vcodec = f.get("vcodec", "none")
        acodec = f.get("acodec", "none")
        has_v = bool(vcodec and vcodec != "none")
        has_a = bool(acodec and acodec != "none")
        height = f.get("height") or 0


        quality = (f.get("format_note") or "").strip()
        if not quality and height:
            quality = "%dP" % height
        if not quality:
            quality = f.get("format_id", "")
        item = {
            "formatId": f.get("format_id", ""),
            "ext": f.get("ext", "mp4"),
            "container": f.get("ext", "mp4"),
            "quality": quality,
            "width": f.get("width"),
            "height": f.get("height"),
            "bitrate": f.get("tbr") or 0,
            "fps": f.get("fps") or 0,
            "size": human_size(f.get("filesize") or f.get("filesize_approx")),
            "url": f.get("url", ""),

            "protocol": f.get("protocol", ""),
            "vcodec": vcodec if has_v else None,
            "acodec": acodec if has_a else None,
            "language": f.get("language") or "",

            "needsMerge": bool(has_v and not has_a),
        }
        if has_v:
            videos.append(item)
        elif has_a:
            audios.append(item)
    if info.get("thumbnail"):
        images.append(_image_format(info["thumbnail"], "封面"))
    videos.sort(key=lambda x: x.get("height") or 0, reverse=True)
    audios.sort(key=lambda x: x.get("bitrate") or 0, reverse=True)
    subtitles = []
    seen_sub = set()
    for auto, group in ((False, info.get("subtitles") or {}),
                        (True, info.get("automatic_captions") or {})):
        for code, items in (group or {}).items():
            if not items or code in seen_sub:
                continue
            seen_sub.add(code)
            name = ""
            for it in items:
                if isinstance(it, dict) and it.get("name"):
                    name = it.get("name")
                    break
            subtitles.append({"code": code, "name": name or code, "auto": auto})
        if len(subtitles) >= 40:
            break
    return {
        "title": info.get("title", ""),
        "id": info.get("id", ""),
        "uploader": info.get("uploader", ""),
        "duration": info.get("duration") or 0,
        "thumbnail": info.get("thumbnail", ""),
        "description": info.get("description", ""),
        "webpageUrl": info.get("webpage_url", ""),
        "videos": videos,
        "audios": audios,
        "images": images,
        "subtitles": subtitles,
        "chapters": _normalize_chapters(info),
        "source": "ytdlp",
        "isLive": bool(info.get("is_live")),
    }


def _normalize_chapters(info):
    """把 yt-dlp 的 chapters 整理成 {start,end,title}，最多 100 段。"""
    out = []
    for ch in (info or {}).get("chapters") or []:
        if not isinstance(ch, dict):
            continue
        try:
            start = float(ch.get("start_time") or 0)
            end = float(ch.get("end_time") or start)
        except Exception:
            continue
        title = str(ch.get("title") or "").strip()[:200]
        if start < 0 or (end and end <= start):
            end = start
        if not title:
            title = "章节 %d" % (len(out) + 1)
        out.append({"start": max(0, int(round(start))), "end": max(0, int(round(end))), "title": title})
        if len(out) >= 100:
            break
    return out


def _download_thumb(url, title, tmpdir):
    """图片 tab 的封面不在 yt-dlp formats 里，直接取缩略图直链。"""
    opts = {'quiet': True, 'no_warnings': True, 'noplaylist': True, 'skip_download': True,
            'http_headers': {'User-Agent': UA}}
    info = yt_dlp.YoutubeDL(opts).extract_info(url, download=False)
    thumb = info.get("thumbnail") or ""
    if not thumb:
        raise Exception("该页面没有封面图")
    req = urllib.request.Request(thumb, headers=_headers_for(url))
    with urllib.request.urlopen(req, timeout=30) as r:
        data = r.read()
    ext = os.path.splitext(urllib.parse.urlparse(thumb).path)[1].lower()
    if ext not in IMAGE_EXTS:
        ext = ".jpg"
    fpath = os.path.join(tmpdir, _safe_name(title, ext))
    with open(fpath, "wb") as f:
        f.write(data)
    return fpath






TASKS_FILE_NAME = "vsp_tasks.json"
_PERSIST_KEYS = ("taskId", "title", "status", "progress", "speed", "filename",
                 "error", "thumb", "total", "downloaded", "url", "formatId", "needsMerge",
                 "id", "uploader", "source", "nameTemplate", "quality", "audioOnly",
                 "index", "date", "postNotes", "postError", "startSec", "endSec",
                 "clipRequested", "splitChapters", "chapters", "outputKind", "outputFiles",
                 "priority", "recordSeconds", "etag", "lastModified", "resumeTotal",
                 "failureKind", "failureTitle", "failureAction", "nextRetryAt",
                 "retryCount", "retryMax", "retryWaiting", "validationStatus",
                 "validationNote", "expectedDuration", "mergeOccurred")
_last_save = [0.0]
_TASKS_SAVE_INTERVAL = 2.0
# get_tasks 序列化缓存：按任务字段签名校验，任何路径改动字段都会使缓存失效
_task_frag_cache = {}  # tid -> (字段签名元组, json 片段)

tasks = {}
task_lock = threading.Lock()
task_counter = [0]
cancel_flags = {}
pause_flags = {}
pause_conds = {}
ydl_instances = {}


abort_flags = {}
last_activity = {}
_watchdog_started = [False]



_DOWNLOAD_CONCURRENCY = 2
_QUEUE_SETTINGS_NAME = "vsp_queue.json"
_QUEUE_CONCURRENCY_MIN = 1
_QUEUE_CONCURRENCY_MAX = 6
_QUEUE_SPEED_LIMIT_MAX_KBPS = 10 * 1024 * 1024
_QUEUE_DEFAULT_SETTINGS = {
    "concurrency": _DOWNLOAD_CONCURRENCY,
    "speedLimitKbps": 0,
    "autoResume": True,
    "networkRetry": True,
    "validateMerge": False,
}
_queue_settings = dict(_QUEUE_DEFAULT_SETTINGS)
_queue_settings_dir = [None]
_queue_cond = threading.Condition()
_queue_waiting = {}
_queue_active = {}
_queue_seq = [0]

_NETWORK_RETRY_MAX = 2

_AUTO_RETRY_MAX = 2
_AUTO_RETRY_DELAYS = (2.0, 6.0)


def _queue_bool(value, default=False):
    if value is None:
        return default
    if isinstance(value, bool):
        return value
    if isinstance(value, str):
        return value.strip().lower() in ("1", "true", "yes", "on", "y")
    return bool(value)


def _normalize_priority(value):
    try:
        if isinstance(value, bool):
            return 0
        p = int(value)
    except Exception:
        return 0
    return max(-1, min(1, p))


def _normalize_queue_settings(raw, base=None):
    out = dict(_QUEUE_DEFAULT_SETTINGS)
    if isinstance(base, dict):
        out.update(base)
    if isinstance(raw, dict):
        if "concurrency" in raw:
            try:
                n = int(raw.get("concurrency"))
            except Exception:
                n = out.get("concurrency", _DOWNLOAD_CONCURRENCY)
            out["concurrency"] = max(_QUEUE_CONCURRENCY_MIN,
                                     min(_QUEUE_CONCURRENCY_MAX, n))
        if "speedLimitKbps" in raw or "speedLimit" in raw or "speed_limit_kbps" in raw:
            v = raw.get("speedLimitKbps")
            if v is None:
                v = raw.get("speedLimit")
            if v is None:
                v = raw.get("speed_limit_kbps")
            try:
                v = int(v or 0)
            except Exception:
                v = 0
            out["speedLimitKbps"] = max(0, min(_QUEUE_SPEED_LIMIT_MAX_KBPS, v))
        if "autoResume" in raw or "auto_resume" in raw:
            out["autoResume"] = _queue_bool(
                raw.get("autoResume", raw.get("auto_resume")), True)
        if "networkRetry" in raw or "network_retry" in raw:
            out["networkRetry"] = _queue_bool(
                raw.get("networkRetry", raw.get("network_retry")), True)
        if "validateMerge" in raw or "validate_merge" in raw:
            out["validateMerge"] = _queue_bool(
                raw.get("validateMerge", raw.get("validate_merge")), False)
        out["concurrency"] = max(_QUEUE_CONCURRENCY_MIN,
                                 min(_QUEUE_CONCURRENCY_MAX, int(out.get("concurrency") or 2)))
        try:
            out["speedLimitKbps"] = max(0, min(_QUEUE_SPEED_LIMIT_MAX_KBPS,
                                               int(out.get("speedLimitKbps") or 0)))
        except Exception:
            out["speedLimitKbps"] = 0
        out["autoResume"] = _queue_bool(out.get("autoResume"), True)
        out["networkRetry"] = _queue_bool(out.get("networkRetry"), True)
        out["validateMerge"] = _queue_bool(out.get("validateMerge"), False)
    return out


def _queue_settings_file():
    try:
        return os.path.join(_internal_dir(), _QUEUE_SETTINGS_NAME)
    except Exception:
        return None


def _sync_queue_settings(force=False):
    """按当前状态目录加载一次队列设置；切换目录（测试 / 多配置）时强制重载。"""
    global _DOWNLOAD_CONCURRENCY
    try:
        base = _internal_dir()
    except Exception:
        base = ""
    if not force and _queue_settings_dir[0] == base:
        return dict(_queue_settings)
    raw = {}
    path = _queue_settings_file()
    if path:
        try:
            if os.path.isfile(path):
                with open(path, "r", encoding="utf-8") as f:
                    data = json.load(f)
                if isinstance(data, dict):
                    raw = data
        except Exception:
            raw = {}
    settings = _normalize_queue_settings(raw)
    _queue_settings.clear()
    _queue_settings.update(settings)
    _queue_settings_dir[0] = base
    _DOWNLOAD_CONCURRENCY = settings["concurrency"]
    try:
        _speed_limit_kbps[0] = int(settings.get("speedLimitKbps") or 0)
    except Exception:
        _speed_limit_kbps[0] = 0
    return dict(_queue_settings)


def _notify_queue():
    try:
        with _queue_cond:
            _queue_cond.notify_all()
    except Exception:
        pass


def get_queue_settings():
    settings = _sync_queue_settings()
    try:
        active = len(_queue_active)
        waiting = len(_queue_waiting)
    except Exception:
        active = 0
        waiting = 0
    out = dict(settings)
    out["active"] = active
    out["waiting"] = waiting
    return json.dumps(out, ensure_ascii=False)


def set_queue_settings(req):
    if isinstance(req, str):
        req = json.loads(req) if req.strip() else {}
    if not isinstance(req, dict):
        raise Exception("队列设置格式不正确")
    current = _sync_queue_settings()
    settings = _normalize_queue_settings(req, base=current)
    path = _queue_settings_file()
    if path:
        try:
            os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
            tmp = path + ".%d.tmp" % os.getpid()
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(settings, f, ensure_ascii=False, indent=2)
                f.flush()
                os.fsync(f.fileno())
            os.replace(tmp, path)
        except Exception:
            pass
    _queue_settings.clear()
    _queue_settings.update(settings)
    _queue_settings_dir[0] = _internal_dir()
    global _DOWNLOAD_CONCURRENCY
    _DOWNLOAD_CONCURRENCY = settings["concurrency"]
    _speed_limit_kbps[0] = int(settings.get("speedLimitKbps") or 0)
    _notify_queue()
    return get_queue_settings()


def _queue_task_alive(tid):
    try:
        return tid in tasks
    except Exception:
        return False


def _queue_task_priority(tid):
    try:
        t = tasks.get(tid)
        if isinstance(t, dict):
            return _normalize_priority(t.get("priority", 0))
    except Exception:
        pass
    return 0


def _take_download_slot(tid, lease=None):
    """等待下载空位：并发数动态生效，按优先级（高->低）再按入队先后调度。"""
    if lease is None:
        lease = object()
    _sync_queue_settings()
    queued = False
    acquired = False
    with _queue_cond:
        _queue_seq[0] += 1
        _queue_waiting[lease] = [_queue_seq[0], tid, False]
        try:
            while True:
                if cancel_flags.get(tid) or abort_flags.get(tid) or not _queue_task_alive(tid):
                    break
                if pause_flags.get(tid):
                    _queue_waiting[lease][2] = False
                    _queue_cond.wait(0.5)
                    last_activity[tid] = time.time()
                    continue
                try:
                    limit = int(_queue_settings.get("concurrency") or _DOWNLOAD_CONCURRENCY)
                except Exception:
                    limit = _DOWNLOAD_CONCURRENCY
                limit = max(_QUEUE_CONCURRENCY_MIN, min(_QUEUE_CONCURRENCY_MAX, limit))
                if len(_queue_active) < limit:
                    best = None
                    best_key = None
                    for other_lease, info in _queue_waiting.items():
                        wtid = info[1]
                        if (cancel_flags.get(wtid) or abort_flags.get(wtid)
                                or pause_flags.get(wtid) or not _queue_task_alive(wtid)):
                            continue
                        key = (-_queue_task_priority(wtid), info[0])
                        if best is None or key < best_key:
                            best = other_lease
                            best_key = key
                    if best == lease:
                        _queue_waiting.pop(lease, None)
                        _queue_active[lease] = tid
                        last_activity[tid] = time.time()
                        acquired = True
                        break
                if not _queue_waiting[lease][2]:
                    _queue_waiting[lease][2] = True
                    queued = True
                    try:
                        _set_task(tid, speed="排队等待下载…")
                    except Exception:
                        pass
                _queue_cond.wait(0.5)
                last_activity[tid] = time.time()
        finally:
            if not acquired:
                _queue_waiting.pop(lease, None)
    return acquired


def _release_download_slot(lease):
    if lease is None:
        return
    released = False
    with _queue_cond:
        if _queue_active.pop(lease, None) is not None:
            released = True
            _queue_cond.notify_all()
    return released


def set_task_priority(task_id, priority=0):
    try:
        tid = int(task_id)
        if not _task_alive(tid):
            return "ok"
        _set_task(tid, priority=_normalize_priority(priority))
        _notify_queue()
    except Exception:
        pass
    return "ok"


def _set_task(tid, **fields):
    """任务可能已被用户删除，任何状态写入都要先确认它还在，避免后台线程 KeyError。"""
    with task_lock:
        t = tasks.get(tid)
        if t is None:
            return False
        t.update(fields)
        # 进度回调非常密，节流窗口内不重建快照；完成/失败/暂停等关键状态立即落盘
        status = fields.get("status")
        force = status in ("done", "error", "paused")
        if force or time.time() - _last_save[0] >= _TASKS_SAVE_INTERVAL:
            _write_tasks(_task_snapshot_locked(), force)
        return True


def _internal_dir():
    """引擎自己的状态文件（任务快照 / 控制文件 / 规则）存放目录。

    绝不能回落到下载目录：那会让用户在本机媒体、文件页甚至系统下载里
    看到一个凭空出现的 vsp_tasks.json，还会被当成可删除的用户文件。
    """
    if _state_dir:
        base = _state_dir
    elif _private_dir:
        base = _private_dir
    elif os.name == "nt":
        base = os.path.join(os.environ.get("APPDATA") or os.path.expanduser("~"), "VSP解析")
    else:
        base = os.path.join(tempfile.gettempdir(), "VSP解析")
    try:
        os.makedirs(base, exist_ok=True)
    except Exception:
        pass
    return base


def _tasks_file():
    try:
        return os.path.join(_internal_dir(), TASKS_FILE_NAME)
    except Exception:
        return None


def _task_snapshot_locked():
    """调用方必须持有 task_lock。不落 _worker 这类不可序列化的线程对象。"""
    out = []
    for tid, t in tasks.items():
        item = {k: t.get(k) for k in _PERSIST_KEYS}
        item["taskId"] = str(tid)
        out.append(item)
    return out


def _write_tasks(snapshot, force=False):
    now = time.time()
    if not force and now - _last_save[0] < _TASKS_SAVE_INTERVAL:
        return
    _last_save[0] = now
    path = _tasks_file()
    if not path:
        return
    try:
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(snapshot, f, ensure_ascii=False)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    except Exception:
        pass


def _save_tasks(force=False):
    with task_lock:
        snapshot = _task_snapshot_locked()
    _write_tasks(snapshot, force)


def flush_tasks():
    """Java 层在切后台 / 退出前调用，保证最后一份队列状态落盘。"""
    _save_tasks(True)


def restore_tasks():
    """启动时恢复队列；上次运行被中断的任务改成可原地重试的失败态。"""
    global task_counter

    try:
        cleanup_temp_artifacts(24)
    except Exception:
        pass
    path = _tasks_file()
    if not path or not os.path.exists(path):
        return "0"
    try:
        with open(path, "r", encoding="utf-8") as f:
            items = json.load(f)
    except Exception:
        return "0"
    restored = 0
    with task_lock:
        for item in items:
            if not isinstance(item, dict):
                continue
            tid_str = str(item.get("taskId", ""))
            if not tid_str.isdigit():
                continue
            tid = int(tid_str)
            t = dict(item)
            for k in _PERSIST_KEYS:
                if k in t:
                    continue
                if k in ("needsMerge", "audioOnly", "splitChapters", "clipRequested",
                         "mergeOccurred", "retryWaiting"):
                    t[k] = False
                elif k in ("chapters", "outputFiles"):
                    t[k] = []
                elif k in ("startSec", "endSec"):
                    t[k] = None
                elif k in ("progress", "total", "downloaded", "priority", "recordSeconds",
                           "nextRetryAt", "retryCount", "retryMax", "resumeTotal",
                           "expectedDuration"):
                    t[k] = 0
                elif k == "retryWaiting":
                    t[k] = False
                else:
                    t[k] = ""
            t["taskId"] = tid_str
            t.pop("_worker", None)


            try:
                old_name = t.get("filename") or ""
                if t.get("status") == "done" and old_name:
                    base_dir = get_download_dir()
                    old_path = old_name if os.path.isabs(old_name) \
                        else os.path.join(base_dir, old_name)
                    if not os.path.exists(old_path):
                        fixed = _target_name(t, os.path.basename(old_name))
                        if fixed and fixed != os.path.basename(old_name) \
                                and os.path.exists(os.path.join(base_dir, fixed)):
                            t["filename"] = fixed
            except Exception:
                pass
            if t.get("status") in ("running", "paused"):
                t["status"] = "error"
                t["error"] = ("应用已退出，录制已中断" if t.get("source") == "record"
                              else "应用已退出，下载未完成，请重试")
                t["speed"] = ""
            tasks[tid] = t
            task_counter[0] = max(task_counter[0], tid)
            cancel_flags[tid] = False
            pause_flags[tid] = False
            pause_conds[tid] = threading.Condition()
            restored += 1
        if restored:
            _write_tasks(_task_snapshot_locked(), True)
    return str(restored)


def resume_interrupted_tasks(force=False):
    """启动后按设置自动恢复上次被中断的下载 / 录制任务；restore_tasks 本身保持旧行为。"""
    try:
        settings = _sync_queue_settings()
    except Exception:
        settings = dict(_QUEUE_DEFAULT_SETTINGS)
    if not force and not settings.get("autoResume", True):
        return json.dumps({"resumed": 0}, ensure_ascii=False)
    downloads = []
    recordings = []
    with task_lock:
        for tid, t in tasks.items():
            if t.get("status") != "error":
                continue
            err = str(t.get("error") or "")
            if err == "应用已退出，下载未完成，请重试":
                downloads.append(tid)
            elif err == "应用已退出，录制已中断":
                recordings.append(tid)
    resumed = 0
    for tid in downloads:
        before = _task_error_state(tid)
        retry_task(tid)
        if before != _task_error_state(tid) or _task_is_active(tid):
            resumed += 1
    for tid in recordings:
        token = object()
        restarted = False
        with task_lock:
            t = tasks.get(tid)
            if t is None or t.get("status") != "error" \
                    or str(t.get("error") or "") != "应用已退出，录制已中断":
                continue
            url = str(t.get("url") or "")
            format_id = str(t.get("formatId") or "")
            title = str(t.get("title") or "直播录制")
            try:
                seconds = max(0, int(t.get("recordSeconds") or 0))
            except Exception:
                seconds = 0
            if not url:
                continue
            t.update(status="running", progress=0, speed="连接直播…", error="",
                     total=0, downloaded=0, outputKind="", outputFiles=[],
                     _worker=token)
            cancel_flags[tid] = False
            pause_flags[tid] = False
            pause_conds[tid] = threading.Condition()
            abort_flags[tid] = False
            last_activity[tid] = time.time()
            _write_tasks(_task_snapshot_locked(), True)
            restarted = True
        if restarted:
            threading.Thread(target=_record_worker,
                             args=(tid, url, format_id, title, seconds, token),
                             daemon=True).start()
            resumed += 1
    return json.dumps({"resumed": resumed}, ensure_ascii=False)


def _task_error_state(tid):
    with task_lock:
        t = tasks.get(tid)
        if t is None:
            return ""
        return str(t.get("error") or "")


def _task_is_active(tid):
    with task_lock:
        t = tasks.get(tid)
        return bool(t and t.get("status") in ("running", "paused"))


def _is_network_recoverable_error(message):
    """网络恢复时可自动重试的失败原因（与自动重试分类器分开，不改其语义）。"""
    text = str(message or "").strip()
    if not text:
        return False
    if text.startswith("网络长时间无响应"):
        return True
    return _is_transient_download_error(Exception(text))


def retry_network_failed_tasks(force=False):
    """网络恢复时重试因网络问题失败的任务（受队列设置 networkRetry 控制）。"""
    try:
        settings = _sync_queue_settings()
    except Exception:
        settings = dict(_QUEUE_DEFAULT_SETTINGS)
    if not force and not settings.get("networkRetry", True):
        return json.dumps({"retried": 0}, ensure_ascii=False)
    candidates = []
    with task_lock:
        for tid, t in list(tasks.items()):
            if t.get("status") != "error":
                continue
            if t.get("source") == "record":
                continue
            err = str(t.get("error") or "")
            if err == "已取消" or not _is_network_recoverable_error(err):
                continue
            try:
                tries = int(t.get("_networkRetries") or 0)
            except Exception:
                tries = 0
            if tries >= _NETWORK_RETRY_MAX:
                continue
            t["_networkRetries"] = tries + 1
            candidates.append(tid)
    retried = 0
    for tid in candidates:
        before = _task_error_state(tid)
        retry_task(tid)
        if _task_is_active(tid) or _task_error_state(tid) != before:
            retried += 1
    return json.dumps({"retried": retried}, ensure_ascii=False)


def _task_alive(tid):
    with task_lock:
        return tid in tasks


def _wake(tid):
    cond = pause_conds.get(tid)
    if cond is not None:
        with cond:
            cond.notify_all()


def _control_file():
    try:
        return os.path.join(_internal_dir(), "vsp_control.json")
    except Exception:
        return None


def _apply_control_file(tid):
    """跨进程控制：桌面端/手机端的暂停、继续、取消命令写在下载目录的控制文件里。"""
    path = _control_file()
    if not path or not os.path.exists(path):
        return
    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
        if data.get("__speed__") is not None:
            set_speed_limit(data["__speed__"])
        key = str(tid)
        cmd = data.get(key)
        if cmd:
            if cmd == "pause":
                pause_flags[tid] = True
            elif cmd == "resume":
                pause_flags[tid] = False
                _wake(tid)
            elif cmd == "cancel":
                cancel_flags[tid] = True
            data.pop(key, None)
            with open(path + ".tmp", "w", encoding="utf-8") as f:
                json.dump(data, f, ensure_ascii=False)
                f.flush()
                os.fsync(f.fileno())
            os.replace(path + ".tmp", path)
            _notify_queue()
    except Exception:
        pass


def _wait_if_paused(tid):
    _apply_control_file(tid)
    cond = pause_conds.get(tid)
    if cond is not None:
        while pause_flags.get(tid) and not cancel_flags.get(tid):
            _apply_control_file(tid)
            with cond:
                cond.wait(0.5)
    if cancel_flags.get(tid):
        raise Exception("已取消")
    if abort_flags.get(tid):
        raise Exception("网络长时间无响应，请重试")


def _check_abort(tid):
    _apply_control_file(tid)
    if cancel_flags.get(tid):
        raise Exception("已取消")
    if abort_flags.get(tid):
        raise Exception("网络长时间无响应，请重试")


def _touch(tid):
    last_activity[tid] = time.time()


def _watchdog_loop():
    """下载假死保护。

    分片服务器可能接受连接后既不回数据也不断开，界面会一直停在
    「2~3 MB + 旧速度」。这里在 10 秒无新数据时先清掉速度，60 秒仍无
    数据就把任务置为失败（队列里可原地重试），不再无限等。
    """
    while True:
        time.sleep(5)
        now = time.time()
        with task_lock:
            snapshot = [(tid, dict(t)) for tid, t in tasks.items()]
        for tid, t in snapshot:
            if t.get("status") != "running" or pause_flags.get(tid):
                continue
            last = last_activity.get(tid)
            if not last:
                continue
            idle = now - last
            speed = t.get("speed") or ""
            if idle >= 10 and speed.endswith("/s"):
                _set_task(tid, speed="")
            if idle >= 60:
                abort_flags[tid] = True
                _set_task(tid, status="error", speed="",
                          error="网络长时间无响应，请重试")
                _notify_queue()


def _ensure_watchdog():
    if _watchdog_started[0]:
        return
    _watchdog_started[0] = True
    threading.Thread(target=_watchdog_loop, daemon=True).start()


def _merge_av(video_path, audio_path, out_path):
    """用 Android 自带的 MediaExtractor + MediaMuxer 做无损封装。

    等价于 ffmpeg -c copy：不解码、不重编码，只把两条轨道写进同一个 mp4，
    所以体积不变、速度是秒级，也不用把几十 MB 的 ffmpeg 打进包里。
    """
    try:
        from java import jclass
        MediaUtil = jclass("com.vsp.app.MediaUtil")
        return bool(MediaUtil.merge(video_path, audio_path, out_path))
    except Exception:
        return False


def start_download(url, format_id, title, thumb="", needs_merge=False,
                   media_id="", uploader="", source="", name_template="",
                   audio_only=False, index=1, date="",
                   start_sec=None, end_sec=None, split_chapters=False, chapters=None,
                   priority=0):
    clip_start, clip_end, clip_requested = _normalize_clip_bounds(start_sec, end_sec)
    split_on = _truthy(split_chapters)
    task_chapters = _normalize_task_chapters(chapters)
    if split_on and clip_requested:
        raise Exception("片段裁剪和章节拆分不能同时使用，请分两次下载")
    with task_lock:
        task_counter[0] += 1
        tid = task_counter[0]
        worker_token = object()
        if format_id.startswith(IMG_PREFIX):
            quality = "图片"
        elif format_id == "thumb":
            quality = "封面"
        elif format_id.startswith(DIRECT_PREFIX):
            quality = "直链"
        elif format_id.startswith(AUDIO_PREFIX):
            quality = "音频"
        elif format_id in ("best", "auto"):
            quality = "最佳画质"
        else:
            quality = format_id
        try:
            task_index = max(1, int(index or 1))
        except Exception:
            task_index = 1
        tasks[tid] = {"taskId": str(tid), "title": title, "status": "running",
                      "progress": 0, "speed": "", "filename": "", "error": "",
                      "total": 0, "downloaded": 0, "thumb": thumb or "",

                      "url": url, "formatId": format_id, "quality": quality,
                      "id": media_id or "", "uploader": uploader or "",
                      "source": source or "", "nameTemplate": name_template or "",
                      "index": task_index, "date": str(date or ""),
                      "needsMerge": bool(needs_merge),
                      "audioOnly": bool(audio_only or format_id.startswith(AUDIO_PREFIX)),
                      "startSec": clip_start, "endSec": clip_end,
                      "clipRequested": bool(clip_requested),
                      "splitChapters": bool(split_on),
                      "chapters": task_chapters,
                      "outputKind": "", "outputFiles": [],
                      "priority": _normalize_priority(priority),
                      "failureKind": "", "failureTitle": "", "failureAction": "",
                      "nextRetryAt": 0, "retryCount": 0, "retryMax": 0,
                      "retryWaiting": False, "validateMerge": False,
                      "validationStatus": "", "validationNote": "",

                      "_worker": worker_token}
        cancel_flags[tid] = False
        pause_flags[tid] = False
        pause_conds[tid] = threading.Condition()
        _task_frag_cache.pop(tid, None)
        _write_tasks(_task_snapshot_locked(), True)
    _start_worker(tid, url, format_id, title, needs_merge, worker_token)
    return str(tid)












_HLS_ATTR_RE = re.compile(r'([A-Z0-9-]+)=("[^"]*"|[^,]*)')
_HLS_PACE = 0.0
_HLS_MAX_ATTEMPTS = 5


_HLS_MAX_SERIAL_FAILS = 12
_HLS_MAX_SERIAL_FAILS_NO_DATA = 6
_HLS_BACKOFF_MAX = 18



_HLS_WORKERS = 2


def _hls_attrs(line):
    out = {}
    for m in _HLS_ATTR_RE.finditer(line):
        v = m.group(2)
        if v.startswith('"') and v.endswith('"'):
            v = v[1:-1]
        out[m.group(1)] = v
    return out


def _hls_byterange(text):
    text = (text or "").strip()
    if not text:
        return None
    if "@" in text:
        length, offset = text.split("@", 1)
        return int(length), int(offset)
    return int(text), None


def _hls_read(url, tid, referer="", timeout=20, on_bytes=None, headers=None,
              max_stall=8, deadline=900):
    """读一个 URL，支持「传到一半被源站掐断」后按字节断点续传。

    这类站点的 CDN 会先回 Content-Length，然后只发几 KB 就 RST。原来的写法
    直接 read() 到底，遇到 IncompleteRead 就整段重来，已经下到的字节全丢，
    于是队列里的"已下载"一直涨、进度却卡在同一个分片上不再前进。
    这里保留已收到的部分，下一次请求用 Range 从断点继续；服务器若无视 Range
    （返回 200 而不是 206），则丢掉残片从头读。
    只要每次还能拿到新字节就一直续，判定失败的依据是「连续 max_stall 次
    一个字节都没拿到」，而不是总重试次数——否则大分片永远下不完。

    byte-range 分片（#EXT-X-BYTERANGE）也要能续传：请求区间整体后移已收到
    的字节数，而不是简单忽略 Range。否则一次断线后重新从头读，再拼到旧
    数据后面，分片内容就乱了（之前下出来的视频花屏/无法播放）。
    """
    req_headers = {"User-Agent": UA, "Accept": "*/*"}
    if referer:
        req_headers["Referer"] = referer
    if headers:
        req_headers.update(headers)


    range_value = ""
    for k in list(req_headers.keys()):
        if k.lower() == "range":
            range_value = req_headers.pop(k) or ""
            break
    base_start, base_end = 0, None
    m = re.match(r"bytes\s*=\s*(\d+)-(\d*)", range_value.strip(), re.I)
    if m:
        base_start = int(m.group(1))
        if m.group(2):
            base_end = int(m.group(2))
    elif range_value:
        base_start = 0

    def report(offset):
        if on_bytes:
            on_bytes(offset)

    buf = bytearray()
    attempts = 0
    empty_streak = 0
    start_time = time.time()
    while True:
        _wait_if_paused(tid)
        _check_abort(tid)
        hdrs = dict(req_headers)
        want = base_start + len(buf)
        send_range = bool(range_value) or bool(buf)
        if send_range:
            if base_end is not None:
                hdrs["Range"] = "bytes=%d-%d" % (want, base_end)
            else:
                hdrs["Range"] = "bytes=%d-" % want
        req = urllib.request.Request(url, headers=hdrs)
        got = 0
        expect_total = 0
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:
                status = getattr(r, "status", 200)


                if send_range and status != 206:
                    full = bytearray()
                    try:
                        while True:
                            _wait_if_paused(tid)
                            _check_abort(tid)
                            piece = r.read(128 * 1024)
                            if not piece:
                                break
                            full.extend(piece)
                            got += len(piece)
                            _touch(tid)
                    except http.client.IncompleteRead as e:
                        if e.partial:
                            full.extend(e.partial)
                            got += len(e.partial)
                            _touch(tid)
                    end = None if base_end is None else base_end + 1
                    sliced = bytes(full[base_start:end])
                    if base_end is not None and len(sliced) < base_end - base_start + 1:
                        raise http.client.IncompleteRead(
                            b"", base_end - base_start + 1 - len(sliced))
                    if not sliced:
                        raise Exception("源站没有返回请求的分片区间")
                    report(len(sliced))
                    return sliced


                if send_range:
                    cr = r.headers.get("Content-Range") or ""
                    cm = re.match(r"bytes\s+(\d+)-", cr)
                    if cm and int(cm.group(1)) != want:
                        buf = bytearray()
                        report(0)
                        raise Exception("源站返回了错误的 Range 起点")

                clen = int(r.headers.get("Content-Length") or 0)
                if clen:
                    expect_total = len(buf) + clen
                while True:
                    _wait_if_paused(tid)
                    _check_abort(tid)
                    piece = r.read(128 * 1024)
                    if not piece:
                        break
                    buf.extend(piece)
                    got += len(piece)
                    _touch(tid)
                    report(len(buf))

                if expect_total and len(buf) < expect_total:
                    raise http.client.IncompleteRead(
                        b"", expect_total - len(buf))

                if base_end is not None and len(buf) < base_end - base_start + 1:
                    raise http.client.IncompleteRead(
                        b"", base_end - base_start + 1 - len(buf))
                return bytes(buf)
        except http.client.IncompleteRead as e:
            partial = getattr(e, "partial", None)
            if partial:
                buf.extend(partial)
                got += len(partial)
                _touch(tid)
                report(len(buf))
        except Exception:
            if cancel_flags.get(tid) or abort_flags.get(tid):
                raise

        attempts += 1
        if got == 0:
            empty_streak += 1
        else:
            empty_streak = 0
        if empty_streak >= max_stall:
            raise Exception("源站拒绝传输（连续 %d 次未返回数据，已收到 %d 字节）" %
                            (empty_streak, len(buf)))
        if time.time() - start_time > deadline:
            raise Exception("读取超时（%.0fs，已收到 %d 字节）" %
                            (time.time() - start_time, len(buf)))
        if got == 0:
            time.sleep(min(0.4 * attempts, 3))


def _hls_parse(text, base):
    """解析 m3u8。返回 (分片列表, 初始化分片, 主播放列表变体地址)。"""
    lines = [l.strip() for l in (text or "").splitlines() if l.strip()]
    if not lines:
        raise Exception("HLS 播放列表为空")


    if any(l.startswith("#EXT-X-STREAM-INF") for l in lines):
        best = None
        for i, line in enumerate(lines):
            if not line.startswith("#EXT-X-STREAM-INF"):
                continue
            attrs = _hls_attrs(line)
            bw = int(attrs.get("BANDWIDTH") or 0)
            j = i + 1
            while j < len(lines) and (not lines[j] or lines[j].startswith("#")):
                j += 1
            if j < len(lines):
                uri = urllib.parse.urljoin(base, lines[j])
                if best is None or bw > best[0]:
                    best = (bw, uri)
        if best:
            return [], None, best[1]

    segments = []
    init_seg = None
    key = None
    pending_range = None
    last_range_end = 0
    seq = 0
    for line in lines:
        if line.startswith("#EXT-X-MEDIA-SEQUENCE:"):
            try:
                seq = int(line.split(":", 1)[1].strip())
            except Exception:
                seq = 0
        elif line.startswith("#EXT-X-KEY:"):
            attrs = _hls_attrs(line)
            method = (attrs.get("METHOD") or "NONE").upper()
            if method == "NONE":
                key = None
            else:
                uri = attrs.get("URI") or ""
                if uri:
                    uri = urllib.parse.urljoin(base, uri)
                iv = attrs.get("IV") or ""
                if iv:
                    raw = iv[2:] if iv.lower().startswith("0x") else iv
                    iv = bytes.fromhex(raw)
                else:
                    iv = None
                key = {"method": method, "uri": uri, "iv": iv, "key": None}
        elif line.startswith("#EXT-X-MAP:"):
            attrs = _hls_attrs(line)
            uri = attrs.get("URI") or ""
            if uri:
                init_seg = {
                    "url": urllib.parse.urljoin(base, uri),
                    "range": _hls_byterange(attrs.get("BYTERANGE")),
                    "key": key, "seq": 0,
                }
        elif line.startswith("#EXT-X-BYTERANGE:"):
            pending_range = _hls_byterange(line.split(":", 1)[1])
        elif not line.startswith("#"):
            rng = pending_range
            if rng:
                length, offset = rng
                if offset is None:
                    offset = last_range_end
                last_range_end = offset + length
                rng = (length, offset)
            segments.append({
                "url": urllib.parse.urljoin(base, line),
                "range": rng, "key": key, "seq": seq + len(segments),
            })
            pending_range = None
    return segments, init_seg, None


def _hls_playlist(url, tid, referer="", refresh=False):
    fetch_url = url
    if refresh:
        sep = "&" if "?" in fetch_url else "?"
        fetch_url = fetch_url + sep + "_vsp=" + str(int(time.time()))
    data = _hls_read(fetch_url, tid, referer=referer, timeout=25)
    return data.decode("utf-8", "ignore"), fetch_url


def _hls_key(key, tid, referer=""):
    if not key or key.get("method") != "AES-128":
        return None
    if key.get("key"):
        return key["key"]
    data = _hls_read(key.get("uri") or "", tid, referer=referer, timeout=20)
    if len(data) != 16:
        raise Exception("HLS 密钥长度异常")
    key["key"] = data
    return data


def _hls_decrypt(data, seg, tid, referer=""):
    key = seg.get("key")
    if not key or key.get("method") != "AES-128":
        return data
    k = _hls_key(key, tid, referer)
    iv = key.get("iv") or struct.pack(">8xq", seg.get("seq") or 0)

    _touch(tid)
    out = _fast_aes_decrypt(data, k, iv)
    if out is None:
        if _slow_aes_cbc_decrypt_bytes is None:
            raise Exception("HLS AES 解密不可用")
        out = _slow_aes_cbc_decrypt_bytes(data, k, iv)
    _touch(tid)
    try:
        return unpad_pkcs7(out)
    except Exception:
        return out


def _part_meta_path(dest):
    return str(dest or "") + ".vspmeta"


def _load_part_meta(dest):
    path = _part_meta_path(dest)
    try:
        if path and os.path.isfile(path):
            with open(path, "r", encoding="utf-8") as f:
                data = json.load(f)
            if isinstance(data, dict):
                return data
    except Exception:
        pass
    return {}


def _save_part_meta(dest, meta):
    path = _part_meta_path(dest)
    if not path:
        return
    try:
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(meta or {}, f, ensure_ascii=False)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    except Exception:
        pass


def _clear_part_meta(dest):
    try:
        path = _part_meta_path(dest)
        if path and os.path.exists(path):
            os.remove(path)
    except Exception:
        pass


def _classify_download_failure(exc):
    """把下载异常归类成稳定的失败类型、标题与用户可执行的下一步。"""
    text = str(exc or "").strip()
    low = text.lower()
    if text == "已取消":
        return {"kind": "cancelled", "title": "已取消",
                "action": "可在队列中重新开始或删除记录", "retryable": False}
    if "磁盘空间不足" in text or "no space" in low or "enospc" in low:
        return {"kind": "space", "title": "存储空间不足",
                "action": "清理存储空间后点重试", "retryable": True}
    if "校验" in text or "时长" in text or "合并" in text and "失败" in text:
        return {"kind": "validation", "title": "文件校验未通过",
                "action": "可重试下载或标记保留当前文件", "retryable": True}
    if "提取的音频轨" in text or "未找到媒体" in text or "没有可提取" in text:
        return {"kind": "no_media", "title": "未找到可下载媒体",
                "action": "检查链接是否有效，或换清晰度重试", "retryable": False}
    if "解析失败" in text or "解析" in text and "失败" in text:
        return {"kind": "parse", "title": "解析失败",
                "action": "稍后重试，或更新 Cookie / 自定义规则", "retryable": False}
    if "来源" in text and ("403" in text or "401" in text) or "forbidden" in low \
            or "unauthorized" in low or "403" in text or "401" in text:
        return {"kind": "auth", "title": "需要登录或权限不足",
                "action": "在设置中更新 Cookie 后重试", "retryable": False}
    if "空间" in text:
        return {"kind": "space", "title": "存储空间不足",
                "action": "清理存储空间后点重试", "retryable": True}
    if "源站限制" in text or "429" in text or "too many requests" in low:
        return {"kind": "rate_limit", "title": "源站限制下载",
                "action": "稍后重试，或更换网络 / 降低并发数", "retryable": True}
    if "超时" in text or "timed out" in low or "timeout" in low:
        return {"kind": "timeout", "title": "网络连接超时",
                "action": "检查网络后点重试", "retryable": True}
    if _is_transient_download_error(exc):
        return {"kind": "network", "title": "网络连接中断",
                "action": "检查网络后点重试", "retryable": True}
    return {"kind": "unknown", "title": "下载失败",
            "action": "查看错误信息后重试", "retryable": False}


def _http_stream(url, dest, tid, headers=None, on_progress=None,
                 max_stall=8, deadline=3600):
    """把 URL 流式写到 dest，连接被源站掐断时按「已写字节」续传。

    源站（这次这个 HLS/CDN 站点）会回完 Content-Length 后只发几 KB 就 RST，
    普通写法一断就得从 0 开始，永远卡在几 MB；这里每次断线都从断点继续。
    同时保存 ETag / Last-Modified，续传时带 If-Range；源站文件已变化时强制从头下载。
    """
    hdrs = {"User-Agent": UA, "Accept": "*/*"}
    if headers:
        hdrs.update(headers)

    done = os.path.getsize(dest) if os.path.exists(dest) else 0
    meta = _load_part_meta(dest) if done else {}
    stored_etag = str(meta.get("etag") or "")
    stored_lastmod = str(meta.get("lastModified") or "")
    attempts = 0
    empty_streak = 0
    total = int(meta.get("total") or 0)
    start_time = time.time()
    space_checked = False
    while True:
        _wait_if_paused(tid)
        _check_abort(tid)
        req_headers = dict(hdrs)
        if done:
            req_headers["Range"] = "bytes=%d-" % done
            if_range = stored_etag or stored_lastmod
            if if_range:
                req_headers["If-Range"] = if_range
        req = urllib.request.Request(url, headers=req_headers)
        got = 0
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                clen = int(r.headers.get("Content-Length") or 0)
                status = getattr(r, "status", 200) or 200
                resp_etag = str(r.headers.get("ETag") or "")
                resp_lastmod = str(r.headers.get("Last-Modified") or "")
                validator_changed = bool(
                    (stored_etag and resp_etag and resp_etag != stored_etag)
                    or (not stored_etag and stored_lastmod and resp_lastmod
                        and resp_lastmod != stored_lastmod))
                total_from_range = 0
                if done:
                    if status != 206 or validator_changed:

                        done = 0
                        mode = "wb"
                        total = clen
                        _clear_part_meta(dest)
                    else:
                        cr = r.headers.get("Content-Range") or ""
                        m = re.match(r"bytes\s+(\d+)-", cr)
                        if m and int(m.group(1)) != done:
                            done = 0
                            mode = "wb"
                            total = clen
                        else:
                            mode = "ab"
                            tm = re.search(r"/(\d+)\s*$", cr)
                            if tm:
                                total_from_range = int(tm.group(1))
                            total = total_from_range or (done + clen if clen else total)
                else:
                    mode = "wb"
                    total = clen or total
                meta_etag = resp_etag or ("" if validator_changed else stored_etag)
                meta_lastmod = resp_lastmod or ("" if validator_changed else stored_lastmod)
                if mode == "wb" and validator_changed:
                    meta_etag, meta_lastmod = resp_etag, resp_lastmod
                _save_part_meta(dest, {
                    "url": url, "etag": meta_etag, "lastModified": meta_lastmod,
                    "total": int(total or 0), "updatedAt": int(time.time() * 1000),
                })
                if resp_etag or resp_lastmod:
                    stored_etag, stored_lastmod = meta_etag, meta_lastmod
                    try:
                        _set_task(tid, etag=meta_etag, lastModified=meta_lastmod,
                                  resumeTotal=int(total or 0))
                    except Exception:
                        pass
                if total and not space_checked:
                    _ensure_free_space(dest, total)
                    space_checked = True
                with open(dest, mode) as f:
                    while True:
                        _wait_if_paused(tid)
                        _check_abort(tid)
                        piece = r.read(128 * 1024)
                        if not piece:
                            break
                        f.write(piece)
                        done += len(piece)
                        got += len(piece)
                        _pace(tid, len(piece))
                        _touch(tid)
                        if on_progress:
                            on_progress(done, total)
                if total and done != total:
                    if done < total:
                        raise http.client.IncompleteRead(b"", total - done)
                    raise Exception("下载大小异常（期望 %d，实际 %d）" % (total, done))
            if done <= 0 or not os.path.exists(dest) or os.path.getsize(dest) <= 0:
                raise Exception("下载文件为空，请重试")
            _clear_part_meta(dest)
            return dest
        except Exception as e:
            attempts += 1
            if got == 0:
                empty_streak += 1
            else:
                empty_streak = 0
            if empty_streak >= max_stall:
                raise Exception("源站拒绝传输（连续 %d 次未返回数据，已下 %s）" %
                                (empty_streak, human_size(done)))
            if time.time() - start_time > deadline:
                raise Exception("下载超时（%.0fs，已下 %s）：%s" %
                                (time.time() - start_time, human_size(done), str(e)[:40]))
            if got == 0:
                time.sleep(min(0.5 * attempts, 3))




_MULTI_MIN_BYTES = 8 * 1024 * 1024
_MULTI_CONNECTIONS = 4


def _probe_ranges_meta(url, headers, timeout=15):
    """探测远程大小 / Range 支持及校验器，返回 dict。"""
    hdrs = {"User-Agent": UA, "Accept": "*/*"}
    if headers:
        hdrs.update(headers)
    hdrs["Range"] = "bytes=0-0"
    req = urllib.request.Request(url, headers=hdrs)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        status = getattr(r, "status", 200) or 200
        etag = str(r.headers.get("ETag") or "")
        lastmod = str(r.headers.get("Last-Modified") or "")
        if status == 206:
            cr = r.headers.get("Content-Range") or ""
            m = re.search(r"bytes\s+\d+-\d+/(\d+)", cr)
            total = int(m.group(1)) if m else 0
            return {"total": total, "supportsRange": True,
                    "etag": etag, "lastModified": lastmod}
        return {"total": int(r.headers.get("Content-Length") or 0),
                "supportsRange": False, "etag": etag, "lastModified": lastmod}


def _probe_ranges(url, headers, timeout=15):
    """探测文件大小与服务器是否支持 Range。返回 (total, supports_range)。"""
    meta = _probe_ranges_meta(url, headers, timeout=timeout)
    return int(meta.get("total") or 0), bool(meta.get("supportsRange"))


def _fatal_transfer_error(exc):
    text = str(exc)
    return text == "已取消" or text.startswith("网络长时间无响应")


def _ensure_free_space(path, needed_bytes=0, label=""):
    """下载前检查目标/临时目录剩余空间；空间不足时给出明确错误而不是写到一半失败。"""
    try:
        base = path if os.path.isdir(path) else (os.path.dirname(path) or ".")
        os.makedirs(base, exist_ok=True)
        free = shutil.disk_usage(base).free
    except Exception:
        return
    if needed_bytes and needed_bytes > 0:
        required = int(needed_bytes * 1.05) + 24 * 1024 * 1024
    else:
        required = 32 * 1024 * 1024
    if free < required:
        where = label or "目标目录"
        raise Exception("磁盘空间不足：%s需要 %s，当前可用 %s" %
                        (where, human_size(required), human_size(free)))


def _is_transient_download_error(exc):
    """网络抖动类错误允许自动重试一次；取消 / 空间不足 / 解析失败不重试。"""
    text = str(exc or "")
    if not text:
        return False
    if text in ("已取消",) or text.startswith(("网络长时间无响应", "磁盘空间不足",
                                                 "保存失败", "该链接没有", "未找到媒体文件",
                                                 "解析失败")):
        return False
    needles = ("超时", "timed out", "timeout", "无响应", "IncompleteRead", "连接",
               "网络", "源站", "Remote end", "reset", "Connection", "Temporary",
               "429", "502", "503", "504", "EOF", "Broken pipe", "下载文件为空")
    return any(n in text for n in needles)


def cleanup_temp_artifacts(max_age_hours=24):
    """清理崩溃 / 断电留下的临时分片与过期 HLS 缓存，避免越积越大。"""
    removed = 0
    cutoff = time.time() - max(1.0, float(max_age_hours)) * 3600.0
    targets = []
    try:
        targets.append(get_download_dir())
    except Exception:
        pass
    try:
        targets.append(os.path.join(_internal_dir(), "hls_cache"))
    except Exception:
        pass
    for base in targets:
        if not base or not os.path.isdir(base):
            continue
        is_hls_root = os.path.basename(base) == "hls_cache"
        try:
            entries = os.listdir(base)
        except Exception:
            continue
        for name in entries:
            path = os.path.join(base, name)
            low = name.lower()
            try:
                if is_hls_root:
                    if os.path.isdir(path) and os.path.getmtime(path) < cutoff:
                        shutil.rmtree(path, ignore_errors=True)
                        removed += 1
                    continue
                if os.path.isfile(path) and (low.endswith((".part", ".ytdl", ".tmp",
                                                           ".vspmeta", ".vspmm"))
                                             or re.search(r"\.part\d+$", low)):
                    if os.path.getmtime(path) < cutoff:
                        os.remove(path)
                        removed += 1
            except Exception:
                continue
    return removed


def _multi_connection_count(total):
    if total >= 200 * 1024 * 1024:
        return 8
    if total >= 50 * 1024 * 1024:
        return 6
    if total >= 8 * 1024 * 1024:
        return 4
    return 2


def _multi_meta_path(dest):
    return str(dest or "") + ".vspmm"


def _load_multi_meta(dest):
    try:
        path = _multi_meta_path(dest)
        if os.path.isfile(path):
            with open(path, "r", encoding="utf-8") as f:
                data = json.load(f)
            if isinstance(data, dict):
                return data
    except Exception:
        pass
    return {}


def _save_multi_meta(dest, meta):
    try:
        path = _multi_meta_path(dest)
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(meta or {}, f, ensure_ascii=False)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    except Exception:
        pass


def _clear_multi_meta(dest):
    try:
        path = _multi_meta_path(dest)
        if os.path.exists(path):
            os.remove(path)
    except Exception:
        pass


def _http_stream_multi(url, dest, tid, headers=None, on_progress=None,
                       connections=0):
    """多连接分段下载；返回 True 表示完成，False 表示应退回单连接。

    只在服务端明确支持 Range（206）时启动。每个分段保存已写字节并支持断点续传，
    同时用 ETag / Last-Modified 校验源文件是否变化；变化或失败时停掉其余连接，
    返回 False 由调用方用 `_http_stream` 重新校验并续传。
    """
    try:
        probe = _probe_ranges_meta(url, headers)
    except Exception:
        return False
    total = int(probe.get("total") or 0)
    ranges = bool(probe.get("supportsRange"))
    if not ranges or total < _MULTI_MIN_BYTES:
        return False
    try:
        _ensure_free_space(dest, total)
    except Exception:

        raise
    count = max(2, min(int(connections or _multi_connection_count(total)), 8))
    etag = str(probe.get("etag") or "")
    lastmod = str(probe.get("lastModified") or "")
    stored = _load_multi_meta(dest)
    same_source = bool(stored) and int(stored.get("total") or 0) == total \
        and str(stored.get("url") or "") == str(url or "") \
        and (not etag or not stored.get("etag") or str(stored.get("etag")) == etag) \
        and (etag or not lastmod or not stored.get("lastModified")
             or str(stored.get("lastModified")) == lastmod)
    if same_source:

        try:
            saved_count = int(stored.get("connections") or 0)
            if 2 <= saved_count <= 8:
                count = saved_count
        except Exception:
            pass
        etag = str(stored.get("etag") or etag)
        lastmod = str(stored.get("lastModified") or lastmod)
    else:
        for i in range(8):
            try:
                os.remove(dest + ".part%d" % i)
            except OSError:
                pass
    part_paths = [dest + ".part%d" % i for i in range(count)]
    _save_multi_meta(dest, {
        "url": str(url or ""), "total": total, "connections": count,
        "etag": etag, "lastModified": lastmod,
        "updatedAt": int(time.time() * 1000),
    })

    chunk = total // count
    spans = []
    for i in range(count):
        start = i * chunk
        end = total - 1 if i == count - 1 else (start + chunk - 1)
        if start <= end:
            spans.append((i, start, end))

    stop = threading.Event()
    errors = []
    done_lock = threading.Lock()
    initial_done = 0
    for i, start, end in spans:
        try:
            p = dest + ".part%d" % i
            if os.path.isfile(p):
                sz = os.path.getsize(p)
                if sz > (end - start + 1):
                    sz = 0
                    try:
                        os.remove(p)
                    except OSError:
                        pass
                initial_done += max(0, sz)
        except Exception:
            pass
    done_total = [initial_done]
    fatal = [False]
    pace_lock = threading.Lock()
    pace_start = time.time()
    pace_bytes = [0]

    def report(n):
        with done_lock:
            done_total[0] += n
            done = done_total[0]


        limit = _speed_limit_kbps[0]
        if limit:
            with pace_lock:
                pace_bytes[0] += n
                ahead = pace_bytes[0] / (limit * 1024.0) - (time.time() - pace_start)
            if ahead > 0:
                time.sleep(min(ahead, 5.0))
        _touch(tid)
        if on_progress:
            on_progress(done, total)

    def worker(index, start, end):
        path = dest + ".part%d" % index
        hdrs_base = {"User-Agent": UA, "Accept": "*/*"}
        if headers:
            hdrs_base.update(headers)
        try:
            have = os.path.getsize(path) if os.path.isfile(path) else 0
            span_len = end - start + 1
            if have <= 0 or have > span_len:
                have = 0
                try:
                    os.remove(path)
                except OSError:
                    pass
            cur = start + have
            mode = "ab" if have > 0 else "wb"
            with open(path, mode) as f:
                attempts = 0
                empty_streak = 0
                while cur <= end:
                    _wait_if_paused(tid)
                    _check_abort(tid)
                    if stop.is_set():
                        return
                    hdrs = dict(hdrs_base)
                    hdrs["Range"] = "bytes=%d-%d" % (cur, end)
                    if cur > start and (etag or lastmod):
                        hdrs["If-Range"] = etag or lastmod
                    got = 0
                    try:
                        req = urllib.request.Request(url, headers=hdrs)
                        with urllib.request.urlopen(req, timeout=30) as r:
                            if getattr(r, "status", 200) != 206:
                                raise Exception("服务器未返回分段数据（源文件可能已变化）")
                            resp_etag = str(r.headers.get("ETag") or "")
                            resp_lastmod = str(r.headers.get("Last-Modified") or "")
                            validator_changed = bool(
                                (etag and resp_etag and resp_etag != etag)
                                or (not etag and lastmod and resp_lastmod
                                    and resp_lastmod != lastmod))
                            if validator_changed:
                                raise Exception("源文件已变化，需要重新下载")
                            cr = r.headers.get("Content-Range") or ""
                            m = re.match(r"bytes\s+(\d+)-", cr)
                            if m and int(m.group(1)) != cur:
                                raise Exception("分段范围不匹配")
                            while cur <= end:
                                _wait_if_paused(tid)
                                _check_abort(tid)
                                if stop.is_set():
                                    return
                                piece = r.read(min(256 * 1024, end - cur + 1))
                                if not piece:
                                    break
                                f.write(piece)
                                cur += len(piece)
                                got += len(piece)
                                report(len(piece))
                            f.flush()
                        if cur <= end:
                            raise Exception("分段未接收完整")
                        return
                    except Exception as e:
                        if stop.is_set():
                            return
                        if _fatal_transfer_error(e):
                            raise
                        attempts += 1
                        if got == 0:
                            empty_streak += 1
                        else:
                            empty_streak = 0
                        if "源文件已变化" in str(e) or "范围不匹配" in str(e):
                            fatal[0] = True
                            raise
                        if empty_streak >= 4 or attempts >= 8:
                            raise
                        time.sleep(min(0.5 * attempts, 3))
        except Exception as e:
            if stop.is_set():
                return
            if _fatal_transfer_error(e) or "源文件已变化" in str(e) \
                    or "范围不匹配" in str(e):
                fatal[0] = True
            stop.set()
            errors.append(e)

    if initial_done > 0 and on_progress:
        try:
            on_progress(initial_done, total)
        except Exception:
            pass
    threads = [threading.Thread(target=worker, args=span, daemon=True) for span in spans]
    for t in threads:
        t.start()
    for t in threads:
        t.join()

    if stop.is_set() or errors:
        if fatal[0]:

            if not abort_flags.get(tid) and not cancel_flags.get(tid):
                for p in part_paths:
                    try:
                        os.remove(p)
                    except OSError:
                        pass
                _clear_multi_meta(dest)
                if not _fatal_transfer_error(errors[0]):
                    return False
            raise errors[0]
        return False
    try:
        try:
            with open(dest, "wb") as out:
                for p in part_paths:
                    with open(p, "rb") as src:
                        shutil.copyfileobj(src, out, 1024 * 1024)
        except Exception:
            try:
                os.remove(dest)
            except OSError:
                pass
            return False
        if os.path.getsize(dest) != total:
            try:
                os.remove(dest)
            except OSError:
                pass
            return False
        return True
    finally:
        for p in part_paths:
            try:
                os.remove(p)
            except OSError:
                pass
        _clear_multi_meta(dest)


def _unique_file(path):
    if not os.path.exists(path):
        return path
    stem, suffix = os.path.splitext(path)
    index = 2
    while os.path.exists("%s (%d)%s" % (stem, index, suffix)):
        index += 1
    return "%s (%d)%s" % (stem, index, suffix)


def start_record(url, title="直播录制", format_id="", seconds=0):
    """录制 HLS 直播：轮询播放列表，把新分片按顺序写成 .ts / .mp4。

    seconds=0 表示一直录到用户在下载队列里取消；取消时会保留已录内容。
    """
    url = _first_url(url)
    if not url.lower().startswith(("http://", "https://")):
        raise Exception("请输入完整的 http(s) 链接")
    with task_lock:
        task_counter[0] += 1
        tid = task_counter[0]
        token = object()
        tasks[tid] = {"taskId": str(tid), "title": title or "直播录制",
                      "status": "running", "progress": 0, "speed": "连接直播…",
                      "filename": "", "error": "", "total": 0, "downloaded": 0,
                      "thumb": "", "url": url, "formatId": format_id or "",
                      "quality": "直播录制", "id": "", "uploader": "",
                      "source": "record", "nameTemplate": "",
                      "needsMerge": False, "audioOnly": False,
                      "recordSeconds": max(0, int(seconds or 0)),
                      "priority": 0,
                      "_worker": token}
        cancel_flags[tid] = False
        pause_flags[tid] = False
        pause_conds[tid] = threading.Condition()
        _task_frag_cache.pop(tid, None)
        _write_tasks(_task_snapshot_locked(), True)
    threading.Thread(target=_record_worker,
                     args=(tid, url, format_id or "", title, max(0, int(seconds or 0)), token),
                     daemon=True).start()
    return str(tid)


def _record_resolve(url, format_id):
    if format_id.startswith(DIRECT_PREFIX):
        return format_id[len(DIRECT_PREFIX):], url
    if ".m3u8" in url.lower():
        return url, url
    data = json.loads(parse(url))
    for f in (data.get("videos") or []) + (data.get("audios") or []):
        u = (f.get("url") or "").strip()
        if ".m3u8" in u.lower():
            return u, url
    raise Exception("这个链接不是 HLS 直播（只支持 m3u8 流）")


def _record_worker(tid, url, format_id, title, seconds, worker_token):
    tmpdir = tempfile.mkdtemp()
    out = None
    out_path = ""
    written = 0
    started = time.time()
    try:
        target, referer = _record_resolve(url, format_id)
        _set_task(tid, speed="已连接，等待分片…")
        seen = set()
        while True:
            _wait_if_paused(tid)
            _check_abort(tid)
            _touch(tid)
            text, _ = _hls_playlist(target, tid, referer=referer, refresh=bool(seen))
            segs, init, variant = _hls_parse(text, target)
            if variant:
                target = variant
                continue
            if out is None:
                ext = ".mp4" if init else ".ts"
                out_path = os.path.join(tmpdir, _safe_name(title or "直播录制", ext))
                out = open(out_path, "wb")
                if init:
                    blk = _hls_decrypt(_hls_fetch_segment(init, tid, referer=referer),
                                       init, tid, referer)
                    out.write(blk)
                    written += len(blk)
            new = [s for s in segs if s.get("url") not in seen]
            for seg in new:
                _wait_if_paused(tid)
                _check_abort(tid)
                blk = _hls_decrypt(_hls_fetch_segment(seg, tid, referer=referer),
                                   seg, tid, referer)
                out.write(blk)
                out.flush()
                written += len(blk)
                seen.add(seg.get("url"))
                _touch(tid)
                elapsed = max(1.0, time.time() - started)
                _set_task(tid, downloaded=written, total=written,
                          speed="录制中 " + human_size(written / elapsed) + "/s")
            if not new:
                if "#EXT-X-ENDLIST" in text:
                    break
                if seconds and time.time() - started >= seconds:
                    break
                time.sleep(1.5)
            elif seconds and time.time() - started >= seconds:
                break
        if out is not None:
            out.flush()
    except Exception as e:
        if written <= 0:
            _set_task(tid, status="error", error=str(e)[:200], speed="")
            return
    finally:
        if out is not None:
            try:
                out.close()
            except Exception:
                pass
        dest = ""
        try:
            if written > 0 and out_path and os.path.exists(out_path):
                target_dir = get_download_dir()
                os.makedirs(target_dir, exist_ok=True)
                base = _target_name(tasks.get(tid, {}), out_path)
                dest = _unique_file(os.path.join(target_dir, base))
                if os.path.abspath(dest) != os.path.abspath(out_path):
                    shutil.copy2(out_path, dest)
                _set_task(tid, status="done", progress=100,
                          total=os.path.getsize(dest), downloaded=os.path.getsize(dest),
                          speed="录制已停止", filename=os.path.basename(dest), error="")
                _apply_postprocess_to_task(tid, dest, os.path.basename(dest), target_dir, {
                    "title": (tasks.get(tid) or {}).get("title", ""),
                    "uploader": (tasks.get(tid) or {}).get("uploader", ""),
                    "source": (tasks.get(tid) or {}).get("source", "record"),
                    "url": (tasks.get(tid) or {}).get("url", ""),
                })
                _save_tasks(True)
        except Exception as e:
            _set_task(tid, status="error", error="保存录制失败: " + str(e)[:120], speed="")
        finally:
            shutil.rmtree(tmpdir, ignore_errors=True)
            with task_lock:
                t = tasks.get(tid)
                cleanup = t is None or t.get("_worker") is worker_token
                if cleanup:
                    pause_flags.pop(tid, None)
                    pause_conds.pop(tid, None)
                    cancel_flags.pop(tid, None)
                    abort_flags.pop(tid, None)
                    last_activity.pop(tid, None)


def _hls_fetch_segment(seg, tid, referer="", on_bytes=None):
    headers = {}
    rng = seg.get("range")
    if rng:
        length, offset = rng
        headers["Range"] = "bytes=%d-%d" % (offset, offset + length - 1)
    data = _hls_read(seg.get("url") or "", tid, referer=referer,
                     timeout=20, on_bytes=on_bytes, headers=headers,
                     deadline=180)
    if not data:
        raise Exception("分片内容为空")
    if rng and len(data) != rng[0]:
        raise Exception("分片长度异常（期望 %d，收到 %d）" % (rng[0], len(data)))
    return _hls_decrypt(data, seg, tid, referer)


def _looks_hls(fmt):
    """这条流是不是 HLS（m3u8）。是的话不要交给 yt-dlp 的分片下载器：
    它只在开始取一次播放列表，签名过期/回源被拒后不会刷新，正是卡在 2~3MB 的原因。"""
    proto = (fmt.get("protocol") or "").lower()
    if proto.startswith("m3u8"):
        return True
    if proto.startswith("http_dash_segments"):
        return False
    return ".m3u8" in (fmt.get("url") or "").lower()




_format_cache = {}
_format_cache_lock = threading.Lock()


def _remember_formats(page_url, info):
    try:
        entries = {}
        for f in (info or {}).get("formats") or []:
            fid = str(f.get("format_id") or "")
            if not fid:
                continue
            entries[fid] = {"url": f.get("url") or "",
                            "protocol": f.get("protocol") or ""}
        if not entries:
            return
        with _format_cache_lock:
            _format_cache[(page_url or "").strip()] = (time.time(), entries)
            if len(_format_cache) > 12:
                oldest = sorted(_format_cache.items(), key=lambda kv: kv[1][0])[:4]
                for k, _ in oldest:
                    _format_cache.pop(k, None)
    except Exception:
        pass


def _resolve_format(page_url, format_id):
    """按 format_id 拿这条流的真实地址和协议（优先用刚解析时的缓存）。"""
    if not format_id:
        return None
    key = (page_url or "").strip()
    with _format_cache_lock:
        cached = _format_cache.get(key)
    if cached and time.time() - cached[0] < 600:
        hit = cached[1].get(str(format_id))
        if hit and hit.get("url"):
            return hit
    try:
        with yt_dlp.YoutubeDL(_ydl_opts(page_url)) as ydl:
            info = ydl.extract_info(page_url, download=False)
        if not info:
            return None
        entries = info.get("entries")
        if entries:
            info = next((e for e in entries if e), info)
        _remember_formats(page_url, info)
        for f in info.get("formats") or []:
            if str(f.get("format_id")) == str(format_id):
                return {"url": f.get("url") or "",
                        "protocol": f.get("protocol") or ""}
    except Exception:
        return None
    return None


def _hls_cache_dir(url):
    """分片缓存放应用私有目录：重试 / 换网络后接着下，不用从第 1 片重来。

    缓存的 key 只取 URL 的 host+path，不含查询串：这类站的 auth_key 每次解析都会变，
    如果按整条 URL 做 key，用户点一次「重试」就会换一个新目录，之前下好的分片全白费，
    表现就是「一直从 0 开始、永远下不完」。
    """
    base = _private_dir
    if not base:
        try:
            base = tempfile.gettempdir()
        except Exception:
            return None
    try:
        try:
            parts = urllib.parse.urlsplit(url or "")
            key_src = (parts.scheme + "://" + parts.netloc + parts.path)
        except Exception:
            key_src = (url or "").split("?")[0]
        tag = hashlib.md5(key_src.encode("utf-8")).hexdigest()[:12]
        d = os.path.join(base, "hls_cache", tag)
        os.makedirs(d, exist_ok=True)
        return d
    except Exception:
        return None


def _hls_download(target_url, tmpdir, title, tid, referer="", end_pct=92,
                  dest_dir=None, worker_token=None):
    """下 HLS：多线程并发拉分片 + 单分片断点续传 + 失败换签名重试。

    这类站点的 CDN 对「一条连接连续拉」限制很狠，单线程必然卡在几 MB；
    并发多条连接分头拉，单条被掐断就按字节续传，才可能真正下完。
    已下完的分片留在私有缓存里，任务失败点「重试」时直接跳过，不用重下。
    dest_dir 给定时直接拼到目标目录，避免「先落临时目录再复制一份」占双份空间
    —— 几百 MB 的片子，手机上很容易因此写满存储报失败。
    """
    text, final_url = _hls_playlist(target_url, tid, referer)
    segments, init_seg, variant = _hls_parse(text, final_url)
    if variant:
        text, final_url = _hls_playlist(variant, tid, referer)
        segments, init_seg, variant = _hls_parse(text, final_url)
    if not segments:
        raise Exception("HLS 播放列表里没有分片")

    total = len(segments)
    ext = ".mp4" if init_seg else ".ts"
    name = _safe_name(title, ext)
    if dest_dir:
        try:
            os.makedirs(dest_dir, exist_ok=True)
        except Exception:
            pass
        fpath = os.path.join(dest_dir, name)
    else:
        fpath = os.path.join(tmpdir, name)
    part = fpath + ".part"
    cache_dir = _hls_cache_dir(target_url)
    segdir = os.path.join(cache_dir, "seg%d" % total) if cache_dir else os.path.join(tmpdir, "_segs")
    os.makedirs(segdir, exist_ok=True)

    lock = threading.Lock()
    state = {
        "next": 0,
        "serial": False,
        "serial_owner": 0,
        "serial_fails": 0,
        "committed": 0,
        "inflight": {},
        "done": 0,
        "shown": 0,
        "last_bytes": 0,
        "last_time": time.time(),
        "last_data": time.time(),
        "last_commit": time.time(),
        "speed": "",
        "last_pct": 0.0,
    }



    try:
        for entry in os.listdir(segdir):
            if entry.endswith(".tmp"):
                try:
                    os.remove(os.path.join(segdir, entry))
                except Exception:
                    pass
    except Exception:
        pass
    for index in range(total):
        path = os.path.join(segdir, "%06d.bin" % index)
        if os.path.exists(path):
            try:
                size = os.path.getsize(path)
            except Exception:
                continue
            rng = segments[index].get("range") if index < len(segments) else None
            if size <= 0 or (rng and size != rng[0]):
                try:
                    os.remove(path)
                except Exception:
                    pass
                continue
            state["committed"] += size
            state["done"] += 1
    state["shown"] = state["committed"]
    state["last_bytes"] = state["committed"]
    if total:
        state["last_pct"] = (state["done"] / float(total)) * end_pct
    if state["done"] >= total:
        state["next"] = total
    else:

        state["next"] = 0
    errors = []
    stop = threading.Event()

    def owner_me():


        if worker_token is None:
            return True
        t = tasks.get(tid)
        return t is not None and t.get("_worker") is worker_token

    def report_value(force=False):
        if not owner_me():
            return
        with lock:
            now = time.time()
            cur = state["committed"] + sum(state["inflight"].values())
            if cur > state["shown"]:
                state["shown"] = cur
                state["last_data"] = now

            if not force and now - state["last_time"] < 0.5:
                return
            shown = state["shown"]
            done = state["done"]
            delta = shown - state["last_bytes"]
            elapsed = max(now - state["last_time"], 0.001)
            if delta > 0:
                spd = delta / elapsed
                state["speed"] = (human_size(spd) + "/s") if spd > 1 else ""
            elif now - state["last_data"] >= 3.0:

                state["speed"] = ""

            speed = state["speed"] if now - state["last_data"] < 3.0 else ""
            state["last_bytes"] = shown
            state["last_time"] = now

            pct = (done / float(total)) * end_pct if total else 0.0
            if pct > state["last_pct"]:
                state["last_pct"] = pct
            pct = state["last_pct"]
        _set_task(tid, progress=pct, downloaded=shown, speed=speed)

    def on_seg_bytes(index, sofar):
        with lock:
            prev = state["inflight"].get(index, 0)
            state["inflight"][index] = sofar
            if sofar > prev:
                state["last_data"] = time.time()
        report_value()

    def refresh_segments():
        """重新拉播放列表换分片签名（带锁，避免 8 个线程同时刷新）。"""
        try:
            new_text, new_final = _hls_playlist(target_url, tid, referer, refresh=True)
            new_segs, new_init, new_variant = _hls_parse(new_text, new_final)
            if new_variant:
                new_text, new_final = _hls_playlist(new_variant, tid, referer, refresh=True)
                new_segs, new_init, new_variant = _hls_parse(new_text, new_final)
            if len(new_segs) == total:
                return new_segs
        except Exception:
            pass
        return None

    refresh_lock = threading.Lock()

    def is_throttle(msg):
        """判断这次失败是不是「源站在拒绝/掐连接」，而不一定是签名过期。"""
        text = str(msg or "")
        low = text.lower()
        return ("拒绝" in text or "超时" in text or "中断" in text
                or "timed out" in low or "timeout" in low
                or "reset" in low or "remote disconnected" in low
                or "connection aborted" in low or "connection reset" in low
                or "broken pipe" in low or "incompleteread" in low
                or "http error 403" in low or "http error 429" in low
                or "http error 503" in low or "分片长度异常" in text)

    def fetch_one(index):
        seg = segments[index]
        last_err = None
        for attempt in range(_HLS_MAX_ATTEMPTS + 2):
            _wait_if_paused(tid)
            _check_abort(tid)
            try:
                return _hls_fetch_segment(
                    seg, tid, referer, lambda n: on_seg_bytes(index, n))
            except Exception as e:
                if abort_flags.get(tid) or cancel_flags.get(tid):
                    raise
                last_err = e
                with lock:
                    state["inflight"][index] = 0
                if is_throttle(e):


                    with lock:
                        state["serial"] = True
                    raise
                if attempt >= 1:
                    with refresh_lock:
                        new_segs = refresh_segments()
                    if new_segs:
                        seg = new_segs[index]
                time.sleep(min(0.6 * (attempt + 1), 5))
        raise Exception("分片 %d/%d：%s" % (index + 1, total, str(last_err)[:80]))

    def worker(slot):
        while not stop.is_set():


            with lock:
                if slot > 0 and state.get("serial") and state.get("serial_owner") != slot:
                    return
                index = state["next"]
                if index >= total:
                    return
                state["next"] = index + 1

            cached_path = os.path.join(segdir, "%06d.bin" % index)
            if os.path.exists(cached_path) and os.path.getsize(cached_path) > 0:
                continue
            try:
                data = fetch_one(index)
            except Exception as e:
                if abort_flags.get(tid) or cancel_flags.get(tid):
                    stop.set()
                    return
                if not owner_me():
                    return
                msg = str(e)
                if is_throttle(msg):
                    with lock:
                        state["serial"] = True
                        state["serial_owner"] = slot
                        state["serial_fails"] += 1
                        fails = state["serial_fails"]
                        committed_now = state["committed"]
                        done_now = state["done"]


                    if ((committed_now == 0 and fails >= _HLS_MAX_SERIAL_FAILS_NO_DATA)
                            or fails >= _HLS_MAX_SERIAL_FAILS):
                        errors.append(
                            "源站限制下载：连续 %d 个分片失败（已完成 %d/%d，"
                            "已下 %s）。可以换网络后重试，或先用预览播放。" %
                            (fails, done_now, total, human_size(committed_now)))
                        stop.set()
                        return


                    try:
                        with refresh_lock:
                            new_segs = refresh_segments()
                        if new_segs:
                            with lock:
                                segments[:] = new_segs
                    except Exception:
                        pass


                    wait_s = min(6 * max(1, fails), _HLS_BACKOFF_MAX)
                    for _ in range(wait_s):
                        if stop.is_set():
                            return
                        _wait_if_paused(tid)
                        _check_abort(tid)
                        time.sleep(1)
                    with lock:
                        state["next"] = index
                    continue
                if not stop.is_set():
                    errors.append(msg)
                stop.set()
                return
            if not owner_me():
                return
            with lock:
                state["serial_fails"] = 0
                state["serial"] = False
                state["serial_owner"] = -1
            path = os.path.join(segdir, "%06d.bin" % index)
            tmp_path = path + ".tmp"
            try:
                with open(tmp_path, "wb") as sf:
                    sf.write(data)
                    sf.flush()
                    os.fsync(sf.fileno())
                os.replace(tmp_path, path)
            except Exception as e:
                try:
                    os.remove(tmp_path)
                except Exception:
                    pass
                errors.append("写分片失败：%s" % str(e)[:60])
                stop.set()
                return
            with lock:
                state["committed"] += len(data)
                state["done"] += 1
                state["inflight"][index] = 0
                state["last_commit"] = time.time()
                state["last_data"] = time.time()
            report_value()

    with lock:
        state["next"] = 0

    if init_seg and owner_me():
        init_path = os.path.join(segdir, "init.bin")
        rng = init_seg.get("range")
        if os.path.exists(init_path):
            try:
                if os.path.getsize(init_path) <= 0 or (
                        rng and os.path.getsize(init_path) != rng[0]):
                    os.remove(init_path)
            except Exception:
                pass
        if not os.path.exists(init_path):
            _touch(tid)
            data = _hls_fetch_segment(init_seg, tid, referer, lambda n: None)
            tmp_path = init_path + ".tmp"
            try:
                with open(tmp_path, "wb") as f:
                    f.write(data)
                    f.flush()
                    os.fsync(f.fileno())
                os.replace(tmp_path, init_path)
            except Exception:
                try:
                    os.remove(tmp_path)
                except Exception:
                    pass
                raise

    threads = []
    for slot in range(min(_HLS_WORKERS, total)):
        t = threading.Thread(target=worker, args=(slot,), daemon=True)
        t.start()
        threads.append(t)
    try:
        for t in threads:
            while t.is_alive():
                t.join(0.5)
                _wait_if_paused(tid)
                _check_abort(tid)
                report_value()
    except Exception:

        stop.set()
        for t in threads:
            t.join(2.0)
        raise

    if errors:
        raise Exception(errors[0])
    if not owner_me():
        raise Exception("下载已经取消")

    report_value(force=True)
    try:
        with open(part, "wb") as f:
            init_path = os.path.join(segdir, "init.bin")
            if os.path.exists(init_path):
                with open(init_path, "rb") as sf:
                    f.write(sf.read())
            for index in range(total):
                if not owner_me():
                    raise Exception("下载已经取消")
                path = os.path.join(segdir, "%06d.bin" % index)
                if not os.path.exists(path):
                    raise Exception("分片 %d 缺失，下载不完整" % (index + 1))
                with open(path, "rb") as sf:
                    f.write(sf.read())
            f.flush()
            os.fsync(f.fileno())
        os.replace(part, fpath)
    except Exception:
        try:
            os.remove(part)
        except Exception:
            pass
        raise
    if not owner_me():
        try:
            os.remove(fpath)
        except Exception:
            pass
        raise Exception("下载已经取消")

    shutil.rmtree(segdir, ignore_errors=True)
    if cache_dir:
        try:
            shutil.rmtree(os.path.dirname(segdir), ignore_errors=True)
        except Exception:
            pass
    return fpath


def _start_worker(tid, url, format_id, title, needs_merge, worker_token):
    audio_only = format_id.startswith(AUDIO_PREFIX)
    with task_lock:
        _task_pre = dict(tasks.get(tid) or {})
    _clip_pre = _clip_options_from_task(_task_pre)


    if format_id in ("best", "auto"):
        try:
            data = json.loads(parse(url))
            picked = (data.get("videos") or data.get("audios") or [None])[0]
            if picked:
                picked_fmt = str(picked.get("formatId") or "")
                if picked_fmt:
                    format_id = picked_fmt
                    if picked_fmt.startswith(AUDIO_PREFIX):
                        audio_only = True
                needs_merge = bool(picked.get("needsMerge"))
            real_title = str(data.get("title") or "").strip()
            if real_title:
                title = real_title
                _set_task(tid, title=real_title)
            if _clip_pre["split"] and not _clip_pre["chapters"]:
                parsed_chapters = _normalize_chapters(data)
                if parsed_chapters:
                    _set_task(tid, chapters=parsed_chapters)
        except Exception:
            pass
    elif _clip_pre["split"] and not _clip_pre["chapters"]:
        parsed_chapters = _resolve_chapters_for_task(url, [])
        if parsed_chapters:
            _set_task(tid, chapters=parsed_chapters)
    direct = format_id[len(DIRECT_PREFIX):] if format_id.startswith(DIRECT_PREFIX) else ""
    target_url = direct or url
    merge = bool(needs_merge) and not direct
    abort_flags[tid] = False
    last_activity[tid] = time.time()
    _ensure_watchdog()

    def wait_if_paused():
        _wait_if_paused(tid)

    def make_hook(base_from, base_to):
        def progress_hook(d):
            wait_if_paused()
            _check_abort(tid)
            _touch(tid)
            if d['status'] == 'downloading':
                total = d.get('total_bytes') or d.get('total_bytes_estimate') or 0
                done = d.get('downloaded_bytes', 0)
                pct = (done / total) if total else 0
                value = base_from + pct * (base_to - base_from)
                spd = d.get('speed') or 0

                speed_text = (human_size(spd) + "/s") if spd > 0 else ""
                _set_task(tid, progress=value,
                          total=total, downloaded=done, speed=speed_text)
            elif d['status'] == 'finished':
                _set_task(tid, progress=base_to)
        return progress_hook

    def ydl_download(target, fmt, outtmpl, base_from, base_to):



        opts = _ydl_opts(url, noplaylist=True)
        opts.update({
            'skip_download': False,
            'format': fmt,
            'outtmpl': outtmpl,
            'progress_hooks': [make_hook(base_from, base_to)],
            'retries': 3,
            # HLS/DASH 分片并行下载：解析路径保持 1（避免多余请求），
            # 下载路径开 6 路，m3u8 等分片流速度可提升数倍
            'concurrent_fragment_downloads': 6,
        })
        with yt_dlp.YoutubeDL(opts) as ydl:
            ydl_instances[tid] = ydl
            ydl.download([target])

    def raw_download(target, dest, base_from, base_to, multi=True):
        """直链（mp4/m4a）流式落盘：支持 Range 时先试多连接，失败再单连接续传。"""
        headers = _play_headers(url)
        total = [0]
        last = [0.0, 0.0, ""]
        progress_lock = threading.Lock()

        def on_progress(done, tot):
            with progress_lock:
                if tot and not total[0]:
                    total[0] = tot
                now = time.time()
                speed = ""
                if now - last[0] >= 0.5:
                    spd = (done - last[1]) / max(now - last[0], 0.001)
                    speed = human_size(spd) + "/s" if spd > 0 else ""
                    last[0], last[1], last[2] = now, done, speed
                else:
                    speed = last[2]
                tot2 = total[0] or tot or 0
                pct = (done / tot2) if tot2 else 0
                _set_task(tid, progress=base_from + pct * (base_to - base_from),
                          total=tot2, downloaded=done, speed=speed)

        if multi and (not os.path.exists(dest) or os.path.getsize(dest) == 0):
            if _http_stream_multi(target, dest, tid, headers, on_progress):
                return dest

            total[0] = 0
            last[0], last[1], last[2] = 0.0, 0.0, ""
            on_progress(0, 0)
        _http_stream(target, dest, tid, headers, on_progress)
        return dest

    def do_download():
        lease = object()
        if not _take_download_slot(tid, lease):


            with task_lock:
                cur = tasks.get(tid)
                if cur is None or cur.get("_worker") is worker_token:
                    ydl_instances.pop(tid, None)
                    pause_flags.pop(tid, None)
                    pause_conds.pop(tid, None)
                    cancel_flags.pop(tid, None)
                    abort_flags.pop(tid, None)
                    last_activity.pop(tid, None)
            return
        auto_retry_delay = 0.0
        _pre_merge_duration = [0.0, False]
        tmpdir = tempfile.mkdtemp()
        try:
            if format_id.startswith(IMG_PREFIX):

                img_url = format_id[len(IMG_PREFIX):].strip()
                if not img_url.lower().startswith(("http://", "https://")):
                    raise Exception("图片地址无效")
                ext = os.path.splitext(urllib.parse.urlparse(img_url).path)[1].lower()
                if ext not in IMAGE_EXTS:
                    ext = ".jpg"
                fpath = os.path.join(tmpdir, _safe_name(title, ext))
                raw_download(img_url, fpath, 0, 92, multi=False)
                _set_task(tid, progress=92)
            elif format_id == "thumb":
                fpath = _download_thumb(url, title, tmpdir)
                _set_task(tid, progress=90)
            elif audio_only:

                outtmpl = os.path.join(tmpdir, "%(title)s.%(ext)s")
                ydl_download(target_url, "bestaudio[ext=m4a]/bestaudio/best",
                             outtmpl, 0, 92)
                files = [os.path.join(tmpdir, f) for f in os.listdir(tmpdir)]
                fpath = pick_media(files)
                if fpath and os.path.splitext(fpath)[1].lower() not in (
                        ".m4a", ".mp3", ".aac", ".opus", ".flac", ".wav", ".ogg", ".webm"):

                    fpath = None
                if not fpath:
                    _set_task(tid, status="error", error="该链接没有可提取的音频轨")
                    return
            elif direct:

                low = target_url.lower()
                if ".m3u8" in low:


                    fpath = _hls_download(target_url, tmpdir, title, tid,
                                          referer=url, end_pct=92,
                                          dest_dir=get_download_dir(),
                                           worker_token=worker_token)
                else:
                    ext = _ext_of(target_url) or ".mp4"
                    fpath = os.path.join(tmpdir, _safe_name(title, ext))
                    raw_download(target_url, fpath, 0, 92)
                if not fpath or not os.path.exists(fpath) or os.path.getsize(fpath) == 0:
                    _set_task(tid, status="error", error="未找到媒体文件")
                    return
            else:



                fmt_meta = _resolve_format(target_url, format_id)
                is_hls = bool(fmt_meta and _looks_hls(fmt_meta) and fmt_meta.get("url"))
                if is_hls:
                    _set_task(tid, speed="HLS 分片下载中…")
                    fpath = _hls_download(fmt_meta["url"], tmpdir, title, tid,
                                          referer=url, end_pct=92,
                                          dest_dir=get_download_dir(),
                                           worker_token=worker_token)
                else:
                    outtmpl = os.path.join(tmpdir, "%(title)s.%(ext)s")
                    fmt_arg = f"{format_id}/best" if format_id else "best"
                    ydl_download(target_url, fmt_arg, outtmpl,
                                 0, 60 if merge else 92)
                    files = [os.path.join(tmpdir, f) for f in os.listdir(tmpdir)]
                    fpath = pick_media(files)

                if merge and not is_hls:
                    wait_if_paused()

                    if fpath:
                        try:
                            pre_dur = float(_media_duration_seconds(fpath) or 0)
                            if pre_dur > 0:
                                _pre_merge_duration[0] = pre_dur
                                _set_task(tid, expectedDuration=pre_dur)
                        except Exception:
                            pass

                    audio_dir = os.path.join(tmpdir, "audio")
                    os.makedirs(audio_dir, exist_ok=True)
                    try:
                        ydl_download(target_url, "bestaudio[ext=m4a]/bestaudio",
                                     os.path.join(audio_dir, "%(title)s.%(ext)s"), 60, 92)
                        afiles = [os.path.join(audio_dir, f) for f in os.listdir(audio_dir)]
                        apath = pick_media(afiles)
                    except Exception:
                        apath = None
                    if apath and fpath:
                        merged = os.path.join(tmpdir, "merged.mp4")
                        _set_task(tid, progress=95, speed="合并音视频…")
                        if _merge_av(fpath, apath, merged) and os.path.getsize(merged) > 0:
                            fpath = merged
                            _pre_merge_duration[1] = True
                            _set_task(tid, mergeOccurred=True)
                        else:
                            _set_task(tid, progress=97, speed="合并失败，保留画面轨")
                if not fpath:
                    _set_task(tid, status="error", error="未找到媒体文件")
                    return


            if abort_flags.get(tid):
                return

            if cancel_flags.get(tid) or not _task_alive(tid):
                if cancel_flags.get(tid) and _task_alive(tid):
                    _set_task(tid, status="error", error="已取消", speed="")
                return
            target_dir = get_download_dir()
            rel_dest = _target_name(tasks.get(tid, {}), fpath)
            dest = _safe_dest_path(target_dir, rel_dest)
            if os.path.exists(dest) and os.path.abspath(dest) != os.path.abspath(fpath):
                stem, suffix = os.path.splitext(dest)
                index = 2
                while os.path.exists("%s (%d)%s" % (stem, index, suffix)):
                    index += 1
                dest = "%s (%d)%s" % (stem, index, suffix)
            rel_final = os.path.relpath(dest, target_dir).replace(os.sep, "/")
            try:

                if os.path.abspath(fpath) != os.path.abspath(dest):
                    shutil.copy2(fpath, dest)

                    try:
                        src_abs = os.path.abspath(fpath)
                        base_abs = os.path.abspath(target_dir)
                        if (os.path.commonpath([base_abs, src_abs]) == base_abs
                                and src_abs != os.path.abspath(dest)):
                            os.remove(src_abs)
                    except Exception:
                        pass
            except Exception as e:
                _set_task(tid, status="error", error=f"保存失败: {e}")
                return


            if abort_flags.get(tid) or cancel_flags.get(tid) or not _task_alive(tid):
                try:
                    os.remove(dest)
                except Exception:
                    pass
                if not abort_flags.get(tid):
                    _set_task(tid, status="error", error="已取消", speed="")
                return
            with task_lock:
                clip_opts = _clip_options_from_task(tasks.get(tid) or {})
            if clip_opts["split"]:
                _set_task(tid, progress=97, speed="正在按章节拆分…")
            elif clip_opts["clip"]:
                _set_task(tid, progress=97, speed="正在裁剪片段…")
            try:
                out_abs, out_rel, out_kind, out_files = _finish_download_output(
                    tid, dest, rel_final, target_dir)
            except Exception:
                if clip_opts["clip"] or clip_opts["split"]:
                    try:
                        if os.path.isfile(dest):
                            os.remove(dest)
                    except Exception:
                        pass
                raise
            if abort_flags.get(tid) or cancel_flags.get(tid) or not _task_alive(tid):
                try:
                    if out_kind == "directory":
                        shutil.rmtree(out_abs, ignore_errors=True)
                    elif os.path.exists(out_abs):
                        os.remove(out_abs)
                except Exception:
                    pass
                if not abort_flags.get(tid):
                    _set_task(tid, status="error", error="已取消", speed="")
                return
            out_size = _output_disk_size(out_abs)
            validation = {"status": "skipped", "note": ""}
            try:
                settings = _sync_queue_settings()
            except Exception:
                settings = {}
            if _queue_bool(settings.get("validateMerge"), False) \
                    and out_kind == "file" and str(out_rel).lower().endswith(".mp4"):
                task_pre = tasks.get(tid) or {}
                expected = 0.0
                try:
                    expected = float(task_pre.get("expectedDuration") or 0)
                    if expected <= 0 and _pre_merge_duration[0] > 0:
                        expected = float(_pre_merge_duration[0])
                except Exception:
                    expected = 0.0
                validation = _validate_merged_output(
                    out_abs, expected,
                    merged=bool(task_pre.get("needsMerge") or task_pre.get("mergeOccurred")
                                or _pre_merge_duration[1]))
                if validation["status"] == "suspect":
                    err_msg = validation["note"] or "合并后文件校验未通过"
                    failure = _classify_download_failure(Exception(err_msg))
                    _set_task(tid, status="error", error=err_msg, speed="",
                              downloaded=out_size, total=out_size,
                              filename=out_rel, outputKind=out_kind, outputFiles=out_files,
                              validationStatus="suspect", validationNote=err_msg,
                              failureKind=failure["kind"],
                              failureTitle=failure["title"],
                              failureAction=failure["action"])
                    _save_tasks(True)
                    return
            _set_task(tid, status="done", progress=100,
                      total=out_size, downloaded=out_size, speed="",
                      filename=out_rel, outputKind=out_kind, outputFiles=out_files,
                      validationStatus=validation.get("status", "skipped"),
                      validationNote=validation.get("note", ""),
                      error="", failureKind="", failureTitle="", failureAction="",
                      nextRetryAt=0, retryWaiting=False)
            if out_kind == "directory":
                count = len(out_files)
                _set_task(tid, postNotes="已按章节拆分为 %d 个文件（目录：%s）" % (count, out_rel))
            else:
                _apply_postprocess_to_task(tid, out_abs, out_rel, target_dir, {
                    "title": (tasks.get(tid) or {}).get("title", ""),
                    "uploader": (tasks.get(tid) or {}).get("uploader", ""),
                    "source": (tasks.get(tid) or {}).get("source", ""),
                    "url": (tasks.get(tid) or {}).get("url", ""),
                })
            _save_tasks(True)
        except Exception as e:


            with task_lock:
                t = tasks.get(tid)
                if t is not None and t.get("status") == "error" \
                        and t.get("error") == "网络长时间无响应，请重试":
                    failure = _classify_download_failure(Exception(t.get("error") or ""))
                    t["speed"] = ""
                    t["failureKind"] = failure["kind"]
                    t["failureTitle"] = failure["title"]
                    t["failureAction"] = failure["action"]
                    t["nextRetryAt"] = 0
                    t["retryWaiting"] = False
                elif t is not None and t.get("status") != "error" \
                        and not cancel_flags.get(tid) and not abort_flags.get(tid):
                    tries = int(t.get("_autoRetries") or 0)
                    failure = _classify_download_failure(e)
                    if tries < _AUTO_RETRY_MAX and _is_transient_download_error(e) \
                            and t.get("source") != "record":
                        delay = _AUTO_RETRY_DELAYS[min(tries, len(_AUTO_RETRY_DELAYS) - 1)]
                        t["_autoRetries"] = tries + 1
                        t["error"] = ""
                        t["retryCount"] = tries + 1
                        t["retryMax"] = _AUTO_RETRY_MAX
                        t["retryWaiting"] = True
                        t["nextRetryAt"] = int((time.time() + delay) * 1000)
                        t["failureKind"] = failure["kind"]
                        t["failureTitle"] = failure["title"]
                        t["failureAction"] = failure["action"]
                        t["speed"] = "网络波动，%d 秒后自动重试（%d/%d）…" % (
                            int(delay), tries + 1, _AUTO_RETRY_MAX)
                        if not pause_flags.get(tid) and t.get("status") != "paused":
                            t["status"] = "running"
                        auto_retry_delay = delay
                        _write_tasks(_task_snapshot_locked(), True)
                    else:
                        t["status"] = "error"
                        t["error"] = str(e)[:200]
                        t["speed"] = ""
                        t["failureKind"] = failure["kind"]
                        t["failureTitle"] = failure["title"]
                        t["failureAction"] = failure["action"]
                        t["nextRetryAt"] = 0
                        t["retryWaiting"] = False
                        t["retryCount"] = tries
                        t["retryMax"] = _AUTO_RETRY_MAX
                elif t is not None:

                    t["speed"] = ""
                    t["nextRetryAt"] = 0
                    t["retryWaiting"] = False
        finally:
            shutil.rmtree(tmpdir, ignore_errors=True)
            _release_download_slot(lease)
            should_retry = False
            with task_lock:
                t = tasks.get(tid)



                cleanup = t is None or t.get("_worker") is worker_token

                if cleanup and auto_retry_delay > 0 and t is not None \
                        and not cancel_flags.get(tid) and not abort_flags.get(tid):
                    cleanup = False
                    should_retry = True


                if cleanup:
                    ydl_instances.pop(tid, None)
                    pause_flags.pop(tid, None)
                    pause_conds.pop(tid, None)
                    cancel_flags.pop(tid, None)
                    abort_flags.pop(tid, None)
                    last_activity.pop(tid, None)
            if should_retry:
                threading.Thread(target=_auto_retry_later,
                                 args=(tid, worker_token, auto_retry_delay,
                                       url, format_id, title, needs_merge),
                                 daemon=True).start()

    threading.Thread(target=do_download, daemon=True).start()


def _auto_retry_cleanup_state(tid, expected_token):
    with task_lock:
        t = tasks.get(tid)
        if t is not None and t.get("_worker") is not expected_token:
            return
        ydl_instances.pop(tid, None)
        pause_flags.pop(tid, None)
        pause_conds.pop(tid, None)
        cancel_flags.pop(tid, None)
        abort_flags.pop(tid, None)
        last_activity.pop(tid, None)


def _auto_retry_later(tid, expected_token, delay, url, format_id, title, needs_merge):
    """网络抖动后的自动重试：等退避时间结束再重新启动同一任务；取消 / 删除立即生效。"""
    new_token = None
    deadline = time.time() + max(0.1, float(delay))
    while True:
        with task_lock:
            t = tasks.get(tid)
            if t is not None and t.get("_worker") is expected_token \
                    and t.get("status") != "error" and not cancel_flags.get(tid) \
                    and not abort_flags.get(tid):
                if time.time() >= deadline and not pause_flags.get(tid) \
                        and t.get("status") != "paused":
                    new_token = object()
                    t.update(_worker=new_token, status="running", progress=0,
                             speed="", error="", total=0, downloaded=0,
                             nextRetryAt=0, retryWaiting=False)
                    pause_conds.setdefault(tid, threading.Condition())
                    last_activity[tid] = time.time()
                    _write_tasks(_task_snapshot_locked(), True)
                    break
                last_activity[tid] = time.time()
            else:
                break
        time.sleep(0.25)
    if new_token is None:
        _auto_retry_cleanup_state(tid, expected_token)
        return
    try:
        _start_worker(tid, url, format_id, title, needs_merge, new_token)
    except Exception:
        with task_lock:
            t = tasks.get(tid)
            if t is not None and t.get("_worker") is new_token:
                t["status"] = "error"
                t["error"] = "自动重试失败"
                t["speed"] = ""
                _write_tasks(_task_snapshot_locked(), True)
        _auto_retry_cleanup_state(tid, new_token)


def retry_task(task_id):
    """原地重试失败任务；自动重试倒计时中也可立即跳过等待立刻重试。"""
    try:
        tid = int(task_id)
        with task_lock:
            t = tasks.get(tid)
            if t is None:
                return "ok"
            waiting = bool(t.get("retryWaiting"))
            if not waiting and (t.get("status") != "error" or t.get("error") == "已取消"):
                return "ok"
            url = t.get("url") or ""
            format_id = t.get("formatId") or ""
            title = t.get("title") or ""
            needs_merge = bool(t.get("needsMerge"))
            if not url:
                t["error"] = "缺少下载地址，无法重试"
                return "ok"
            worker_token = object()
            t.update(status="running", progress=0, speed="", filename="", error="",
                     total=0, downloaded=0, _autoRetries=0, _worker=worker_token,
                     outputKind="", outputFiles=[], nextRetryAt=0, retryWaiting=False,
                     retryCount=0, failureKind="", failureTitle="", failureAction="",
                     validationStatus="", validationNote="")
            cancel_flags[tid] = False
            pause_flags[tid] = False
            pause_conds[tid] = threading.Condition()
            _write_tasks(_task_snapshot_locked(), True)
        _start_worker(tid, url, format_id, title, needs_merge, worker_token)
    except Exception:
        pass
    return "ok"


def retry_failed_tasks(include_cancelled=False):
    """批量重试失败任务（不含已取消，除非显式要求）；返回实际触发数量。"""
    targets = []
    with task_lock:
        for tid, t in tasks.items():
            if t.get("status") != "error":
                continue
            if not include_cancelled and t.get("error") == "已取消":
                continue
            targets.append(tid)
    count = 0
    for tid in targets:
        before = _task_error_state(tid)
        retry_task(tid)
        if before != _task_error_state(tid) or _task_is_active(tid):
            count += 1
    return json.dumps({"retried": count}, ensure_ascii=False)


def accept_task_validation(task_id):
    """合并校验结果被用户人工确认：把 suspect 失败任务标记为已完成并保留文件。"""
    try:
        tid = int(task_id)
    except Exception:
        return "ok"
    with task_lock:
        t = tasks.get(tid)
        if t is None:
            return "ok"
        err_text = str(t.get("error") or "")
        if t.get("status") == "error" and (
                t.get("validationStatus") == "suspect"
                or "校验" in err_text or "合并" in err_text):
            note = str(t.get("validationNote") or "")
            accepted_note = (note + "（已人工确认保留）") if note else "已人工确认保留"
            t.update(status="done", progress=100, speed="", error="",
                     validationStatus="accepted", validationNote=accepted_note,
                     failureKind="", failureTitle="", failureAction="",
                     nextRetryAt=0, retryWaiting=False)
            _write_tasks(_task_snapshot_locked(), True)
    return "ok"


def pause_task(task_id):
    try:
        tid = int(task_id)
        if not _task_alive(tid):
            return "ok"
        pause_flags[tid] = True
        _notify_queue()
        with task_lock:
            if tasks[tid].get("status") == "running":
                tasks[tid]["status"] = "paused"
                tasks[tid]["speed"] = "已暂停"
            _write_tasks(_task_snapshot_locked(), True)
    except Exception:
        pass
    return "ok"


def resume_task(task_id):
    try:
        tid = int(task_id)
        pause_flags[tid] = False
        _wake(tid)
        _notify_queue()
        with task_lock:
            if tasks.get(tid, {}).get("status") == "paused":
                tasks[tid]["status"] = "running"
                tasks[tid]["speed"] = ""
            _write_tasks(_task_snapshot_locked(), True)
    except Exception:
        pass
    return "ok"


def cancel_task(task_id):
    try:
        tid = int(task_id)
        cancel_flags[tid] = True
        _wake(tid)
        _notify_queue()
        with task_lock:
            t = tasks.get(tid) or {}
            recording = t.get("source") == "record"
            active = t.get("status") in ("running", "paused", "queued")
        if recording and active:


            _set_task(tid, speed="正在保存录制…")
        else:
            _set_task(tid, status="error", error="已取消", speed="")
    except Exception:
        pass
    return "ok"


def delete_task(task_id):
    """删除队列项：活跃任务先置取消标记并唤醒下载线程，再移除记录与已下载文件。"""
    try:
        tid = int(task_id)
        cancel_flags[tid] = True
        _wake(tid)
        _notify_queue()
        with task_lock:
            t = tasks.pop(tid, None)
            _task_frag_cache.pop(tid, None)
            fn = (t or {}).get("filename", "")
            task_copy = dict(t or {})
            status = (t or {}).get("status", "")
            err = (t or {}).get("error", "")


            settled = status == "done" or (status == "error" and err != "已取消")
            if settled:
                cancel_flags.pop(tid, None)
                pause_flags.pop(tid, None)
                pause_conds.pop(tid, None)
            _write_tasks(_task_snapshot_locked(), True)
        _notify_queue()
        if fn or task_copy.get("outputFiles"):
            _remove_task_outputs(task_copy, get_download_dir())


    except Exception:
        pass
    return "ok"


def has_active_download(url, format_id):
    """队列里是否已有相同的活跃任务；返回 "1"/"0"，避免每次轮询都带整份任务列表。"""
    try:
        with task_lock:
            for t in tasks.values():
                if t.get("status") not in ("running", "paused"):
                    continue
                if t.get("url") == url and t.get("formatId") == format_id:
                    return "1"
    except Exception:
        pass
    return "0"


def clear_finished():
    """清空已完成/已取消记录：只移除队列条目，下载目录里的文件保持不动。"""
    try:
        with task_lock:
            keep = {}
            for tid, t in tasks.items():
                status = t.get("status", "")
                canceled = status == "error" and t.get("error") == "已取消"
                if status == "done" or canceled:
                    cancel_flags.pop(tid, None)
                    pause_flags.pop(tid, None)
                    pause_conds.pop(tid, None)
                    abort_flags.pop(tid, None)
                    last_activity.pop(tid, None)
                    ydl_instances.pop(tid, None)
                    _task_frag_cache.pop(tid, None)
                    continue
                keep[tid] = t
            tasks.clear()
            tasks.update(keep)
            _write_tasks(_task_snapshot_locked(), True)
    except Exception:
        pass
    return "ok"


def clear_failed():
    """清空失败记录：只移除失败任务，已完成任务和已下载文件保持不动。"""
    try:
        with task_lock:
            keep = {}
            for tid, t in tasks.items():
                if t.get("status") == "error":
                    cancel_flags.pop(tid, None)
                    pause_flags.pop(tid, None)
                    pause_conds.pop(tid, None)
                    abort_flags.pop(tid, None)
                    last_activity.pop(tid, None)
                    ydl_instances.pop(tid, None)
                    _task_frag_cache.pop(tid, None)
                    continue
                keep[tid] = t
            tasks.clear()
            tasks.update(keep)
            _write_tasks(_task_snapshot_locked(), True)
    except Exception:
        pass
    return "ok"


def get_tasks():
    with task_lock:
        frags = []
        for tid, t in tasks.items():
            # 签名覆盖 get_tasks 输出中所有会变化的字段；任何代码路径直接改字段都能被捕获
            sig = (
                t.get("title", ""), t.get("status", "running"),
                t.get("progress", 0), t.get("speed", ""),
                t.get("error", ""), t.get("filename", ""), t.get("thumb", ""),
                t.get("url", ""), t.get("formatId", ""),
                t.get("total") or 0, t.get("downloaded") or 0,
                t.get("postNotes", ""), t.get("postError", ""),
                t.get("startSec"), t.get("endSec"),
                bool(t.get("splitChapters")), repr(t.get("chapters")),
                _normalize_priority(t.get("priority", 0)),
                t.get("outputKind", "file"), repr(t.get("outputFiles")),
                t.get("failureKind", ""), t.get("failureTitle", ""),
                t.get("failureAction", ""), bool(t.get("retryWaiting")),
                t.get("retryCount") or 0, t.get("retryMax") or 0,
                t.get("nextRetryAt") or 0,
                t.get("validationStatus", ""), t.get("validationNote", ""),
                bool(t.get("mergeOccurred")),
            )
            cached = _task_frag_cache.get(tid)
            if cached is not None and cached[0] == sig:
                frags.append(cached[1])
                continue
            item = {
                "taskId": str(tid), "title": t.get("title", ""),
                "status": t.get("status", "running"), "progress": t.get("progress", 0),
                "speed": t.get("speed", ""), "filename": t.get("filename", ""),
                "error": t.get("error", ""), "thumb": t.get("thumb", ""),


                "url": t.get("url", ""), "formatId": t.get("formatId", ""),


                "total": int(t.get("total") or 0),
                "downloaded": int(t.get("downloaded") or 0),
                "postNotes": t.get("postNotes", ""),
                "postError": t.get("postError", ""),
                "startSec": t.get("startSec"),
                "endSec": t.get("endSec"),
                "splitChapters": bool(t.get("splitChapters")),
                "chapters": t.get("chapters") or [],
                "priority": _normalize_priority(t.get("priority", 0)),
                "outputKind": t.get("outputKind", "file"),
                "outputFiles": t.get("outputFiles") or [],

                "failureKind": t.get("failureKind", ""),
                "failureTitle": t.get("failureTitle", ""),
                "failureAction": t.get("failureAction", ""),
                "retryWaiting": bool(t.get("retryWaiting")),
                "retryCount": int(t.get("retryCount") or 0),
                "retryMax": int(t.get("retryMax") or 0),
                "nextRetryAt": int(t.get("nextRetryAt") or 0),
                "validationStatus": t.get("validationStatus", ""),
                "validationNote": t.get("validationNote", ""),
                "mergeOccurred": bool(t.get("mergeOccurred")),
            }
            frag = json.dumps(item, ensure_ascii=False)
            if len(_task_frag_cache) > 256:
                _task_frag_cache.clear()
            _task_frag_cache[tid] = (sig, frag)
            frags.append(frag)
    return "[" + ",".join(frags) + "]"


def get_save_dir():
    return get_download_dir()


def get_preview_url(url, format_id):
    """获取可直接播放/查看的预览 URL；通用兜底的直链直接返回。"""
    if format_id.startswith(DIRECT_PREFIX):
        return format_id[len(DIRECT_PREFIX):]
    if format_id.startswith(IMG_PREFIX):
        return format_id[len(IMG_PREFIX):]
    with yt_dlp.YoutubeDL(_ydl_opts(url)) as ydl:
        info = ydl.extract_info(url, download=False)
    if format_id == "thumb":
        return info.get("thumbnail", "")
    for f in info.get("formats", []):
        if format_id and f.get("format_id") == format_id:
            return f.get("url", "")
    for f in info.get("formats", []):
        if f.get("vcodec", "none") != "none" and f.get("acodec", "none") != "none":
            return f.get("url", "")
    return ""


def _preview_kind_of_url(url):
    try:
        path = (urllib.parse.urlparse(url).path or "").lower()
    except Exception:
        return "progressive"
    if path.endswith(".m3u8"):
        return "hls"
    if path.endswith(".mpd"):
        return "dash"
    return "progressive"


def _preview_kind_of_format(f):
    proto = (f.get("protocol") or "").lower()
    ext = (f.get("ext") or "").lower()
    if "m3u8" in proto or ext == "m3u8":
        return "hls"
    if "dash" in proto or ext == "mpd":
        return "dash"
    return _preview_kind_of_url(f.get("url") or "")


def _preview_score(f):
    """预览格式的偏好：普通文件 > HLS > DASH；mp4 / H.264 / AAC 优先。"""
    proto = (f.get("protocol") or "").lower()
    ext = (f.get("ext") or "").lower()
    vc = (f.get("vcodec") or "").lower()
    ac = (f.get("acodec") or "").lower()
    return (
        0 if "dash" in proto else 1,
        1 if ext == "mp4" else 0,
        1 if vc.startswith(("avc", "h264")) else 0,
        1 if ac.startswith(("mp4a", "aac")) else 0,
        f.get("height") or 0,
        f.get("tbr") or 0,
    )


def _is_video_format(f):
    v = (f.get("vcodec") or "none").lower()
    return v not in ("none", "") and bool(f.get("url"))


def _has_audio(f):
    a = (f.get("acodec") or "none").lower()
    return a not in ("none", "")


def _best_muxed_format(formats):
    cands = [f for f in formats if _is_video_format(f) and _has_audio(f)]
    return max(cands, key=_preview_score) if cands else None


def _best_video_format(formats):
    cands = [f for f in formats if _is_video_format(f)]
    return max(cands, key=_preview_score) if cands else None


def _best_audio_format(formats):
    cands = [f for f in formats
             if _has_audio(f) and not _is_video_format(f)]
    def score(f):
        ext = (f.get("ext") or "").lower()
        ac = (f.get("acodec") or "").lower()
        return (1 if ext in ("m4a", "mp4", "aac") else 0,
                1 if ac.startswith(("mp4a", "aac")) else 0,
                f.get("abr") or f.get("tbr") or 0)
    return max(cands, key=score) if cands else None


def _preview_audio_tracks(formats, limit=12):
    """可选独立音轨列表：只列纯音频格式，供多音轨视频切换。"""
    out = []
    for f in formats or []:
        if _is_video_format(f) or not _has_audio(f):
            continue
        fid = str(f.get("format_id") or "")
        if not fid or not f.get("url"):
            continue
        label = str(f.get("format_note") or f.get("language") or fid).strip() or fid
        out.append({
            "formatId": fid,
            "label": label[:80],
            "ext": str(f.get("ext") or ""),
            "language": str(f.get("language") or ""),
            "bitrate": int(f.get("abr") or f.get("tbr") or 0),
        })
        if len(out) >= limit:
            break
    return out


def _preview_payload(url, kind=None, audio="", fmt=None, error="", chapters=None, formats=None):
    fmt = fmt or {}
    return json.dumps({
        "url": url or "",
        "audioUrl": audio or "",
        "kind": kind or _preview_kind_of_url(url or ""),
        "ext": fmt.get("ext", ""),
        "quality": fmt.get("format", ""),
        "error": error,
        "chapters": chapters or [],
        "audioTracks": _preview_audio_tracks(formats or []),
    }, ensure_ascii=False)


def get_preview_info(url, format_id, hint_url="", fallback=False, audio_format_id=""):
    """给预览层一份「能直接播」的地址：容器类型 + 可选音轨 + 章节 + 错误原因。

    hint_url 是解析结果里现成的直链，有它就不再重新解析（快且不会串格式）；
    播放失败时 App 会传空 hint + fallback=True 再来一次：
    - 直链过期 → 重新跑一遍页面解析拿新地址；
    - yt-dlp 的 DASH 单独视频段播不了 → 优先换成带音轨的普通文件/HLS，
      实在没有就保留视频轨并把最佳音轨一起返回，由 ExoPlayer 合并播放。
    audio_format_id 用于多音轨：显式挑选一条纯音频流作为独立音轨返回。
    """
    page = (url or "").strip()
    hint = (hint_url or "").strip()
    if hint.lower().startswith(("http://", "https://")):
        return _preview_payload(hint)

    try:
        if format_id.startswith(IMG_PREFIX):
            return _preview_payload(format_id[len(IMG_PREFIX):])

        if format_id == "thumb":
            with yt_dlp.YoutubeDL(_ydl_opts(page)) as ydl:
                info = ydl.extract_info(page, download=False)
            return _preview_payload(info.get("thumbnail", ""))

        if format_id.startswith(DIRECT_PREFIX):
            direct = format_id[len(DIRECT_PREFIX):].strip()
            if direct.lower().startswith(("http://", "https://")):
                return _preview_payload(direct)

            data = json.loads(parse(page))
            vids = data.get("videos") or []
            if not vids:
                return _preview_payload("", error="重新解析后没有视频直链")
            v = vids[0]
            return _preview_payload(v.get("url", ""),
                                    _preview_kind_of_url(v.get("url", "")), "", v,
                                    chapters=data.get("chapters") or [])

        with yt_dlp.YoutubeDL(_ydl_opts(page)) as ydl:
            info = ydl.extract_info(page, download=False)
        entries = info.get("entries")
        if entries:
            info = next((e for e in entries if e), info)
        formats = info.get("formats") or []
        chapters = _normalize_chapters(info)
        exact = None
        for f in formats:
            if format_id and f.get("format_id") == format_id:
                exact = f
                break

        if fallback:
            selected = _best_muxed_format(formats) or exact or _best_video_format(formats)
        else:
            selected = exact or _best_muxed_format(formats) or _best_video_format(formats)

        if selected is None and info.get("url"):
            selected = {"url": info.get("url", ""),
                        "protocol": info.get("protocol", ""),
                        "ext": info.get("ext", ""),
                        "vcodec": info.get("vcodec", ""),
                        "acodec": info.get("acodec", "")}
        if selected is None:
            return _preview_payload("", error="该页面没有可直接播放的视频地址",
                                    chapters=chapters, formats=formats)

        audio = ""
        explicit_audio = (audio_format_id or "").strip()
        if explicit_audio:
            picked = next((f for f in formats
                           if str(f.get("format_id") or "") == explicit_audio
                           and _has_audio(f) and not _is_video_format(f)), None)
            if picked is None or not picked.get("url"):
                return _preview_payload("", error="指定的音轨不存在或已过期",
                                        chapters=chapters, formats=formats)
            audio = picked.get("url", "")
        elif not _has_audio(selected):
            a = _best_audio_format(formats)
            if a:
                audio = a.get("url", "")
        return _preview_payload(selected.get("url", ""),
                                _preview_kind_of_format(selected), audio, selected,
                                chapters=chapters, formats=formats)
    except Exception as e:
        return _preview_payload("", error=str(e)[:200])








_proxy_port = [0]
_proxy_lock = threading.Lock()


_preview_store = {}
_preview_store_lock = threading.Lock()
_preview_seq = [0]
_PREVIEW_KEEP = 64


class _PreviewProxy(BaseHTTPRequestHandler):

    def log_message(self, fmt, *args):
        pass

    def _target(self):
        parsed = urllib.parse.urlparse(self.path)
        m = re.match(r"^/v/([0-9]+)$", parsed.path)
        if m:
            with _preview_store_lock:
                hit = _preview_store.get(m.group(1))
            return hit if hit else None
        if parsed.path in ("/p", "/preview"):
            qs = urllib.parse.parse_qs(parsed.query)
            url = (qs.get("u") or [""])[0]
            ref = (qs.get("r") or [""])[0]
            if url.lower().startswith(("http://", "https://")):
                return (url, ref)
        return None

    def _serve(self, with_body):
        hit = self._target()
        if not hit:
            self.send_error(404)
            return
        target, referer = hit
        headers = {"User-Agent": UA, "Accept": "*/*"}
        if referer:
            headers["Referer"] = referer
        rng = self.headers.get("Range")
        if rng:
            headers["Range"] = rng
        try:
            resp = urllib.request.urlopen(urllib.request.Request(target, headers=headers), timeout=30)
        except urllib.error.HTTPError as e:
            self.send_error(e.code, "target %d" % e.code)
            return
        except Exception as e:
            self.send_error(502, str(e)[:120])
            return
        try:
            self.send_response(getattr(resp, "status", 200) or 200)
            ctype = resp.headers.get("Content-Type") or "application/octet-stream"
            self.send_header("Content-Type", ctype)
            cr = resp.headers.get("Content-Range")
            if cr:
                self.send_header("Content-Range", cr)
            cl = resp.headers.get("Content-Length")
            if cl:
                self.send_header("Content-Length", cl)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Connection", "close")
            self.end_headers()
            if not with_body:
                return
            while True:
                chunk = resp.read(65536)
                if not chunk:
                    break
                self.wfile.write(chunk)
        except Exception:
            pass
        finally:
            try:
                resp.close()
            except Exception:
                pass

    def do_GET(self):
        self._serve(True)

    def do_HEAD(self):
        self._serve(False)


def _ensure_proxy():
    with _proxy_lock:
        if _proxy_port[0]:
            return _proxy_port[0]

        class _Server(ThreadingMixIn, HTTPServer):
            daemon_threads = True
            allow_reuse_address = True

        srv = _Server(("127.0.0.1", 0), _PreviewProxy)
        port = int(srv.server_address[1])
        threading.Thread(target=srv.serve_forever, daemon=True,
                         name="vsp-preview-proxy").start()
        _proxy_port[0] = port
        return port


def preview_proxy_url(url, referer=""):
    """把直链包成 127.0.0.1 的短地址交给播放器；参数不合法时返回空串。"""
    url = (url or "").strip()
    if not url.lower().startswith(("http://", "https://")):
        return ""
    try:
        port = _ensure_proxy()
    except Exception:
        return ""
    with _preview_store_lock:
        _preview_seq[0] += 1
        pid = str(_preview_seq[0])
        _preview_store[pid] = ((url, referer or ""))

        if len(_preview_store) > _PREVIEW_KEEP:
            for k in sorted(_preview_store, key=lambda x: int(x))[:-_PREVIEW_KEEP]:
                _preview_store.pop(k, None)
    return "http://127.0.0.1:%d/v/%s" % (port, pid)


def warm_proxy():
    """提前把转发服务拉起来，免得第一次点预览时还要在 UI 线程里 bind 一次端口。"""
    try:
        return bool(_ensure_proxy())
    except Exception:
        return False


def preview_probe(url, referer=""):
    """预览诊断：真去拉一次，把状态码 / 类型 / 文件头 / 代理地址一起返回。

    播放器报错时 App 会调它，把结果直接摊给用户，免得「预览失败」四个字谁都看不懂。
    """
    url = (url or "").strip()
    info = {"host": "", "status": 0, "type": "", "len": 0, "magic": "", "error": ""}
    try:
        info["host"] = (urllib.parse.urlparse(url).hostname or "")[:80]
    except Exception:
        pass
    if url.lower().startswith(("http://", "https://")):
        headers = {"User-Agent": UA, "Accept": "*/*"}
        if referer:
            headers["Referer"] = referer
        try:
            resp = urllib.request.urlopen(
                urllib.request.Request(url, headers=headers), timeout=20)
            info["status"] = getattr(resp, "status", 200) or 200
            info["type"] = (resp.headers.get("Content-Type") or "")[:60]
            try:
                info["len"] = int(resp.headers.get("Content-Length") or 0)
            except Exception:
                info["len"] = 0
            head = resp.read(16)
            info["magic"] = head.hex()
            resp.close()
        except urllib.error.HTTPError as e:
            info["status"] = e.code
            info["error"] = ("HTTP %d" % e.code)[:120]
        except Exception as e:
            info["error"] = str(e)[:120]
    try:
        info["proxy"] = preview_proxy_url(url, referer)
    except Exception:
        info["proxy"] = ""
    return json.dumps(info, ensure_ascii=False)


def format_has_audio(url, format_id):
    """判断某条格式是否自带音轨，供 Java 决定下载后是否要合并。"""
    opts = {'quiet': True, 'no_warnings': True, 'noplaylist': True, 'skip_download': True,
            'http_headers': {'User-Agent': UA}, 'nocheckcertificate': True}
    try:
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(url, download=False)
        for f in info.get("formats", []):
            if f.get("format_id") == format_id:
                return f.get("acodec", "none") != "none"
    except Exception:
        pass
    return True








_BROWSER_MEDIA_RE = re.compile(
    r'https?://[^\s"\'\\<>\u4e00-\u9fff]+?\.(?:m3u8|mpd|mp4|m4v|webm|flv|mov|mkv|ts'
    r'|mp3|m4a|aac|flac|wav|ogg|opus)'
    r'(?:\?[^\s"\'\\<>\u4e00-\u9fff]*)?', re.I)
_BROWSER_REL_RE = re.compile(
    r'["\'](/(?!/)[^"\'\s<>]+?\.(?:m3u8|mpd|mp4|m4v|webm|flv|mov|mkv|ts'
    r'|mp3|m4a|aac|flac|wav|ogg|opus))(\?[^"\']*)?["\']', re.I)


def fetch_html(url, referer=""):
    """抓取网页 HTML 给浏览器嗅探用；失败返回空串，绝不让异常冒到 Java。"""
    try:
        return _fetch(url, referer or url)
    except Exception:
        return ""


def scan_media_json(html, base=""):
    """从 HTML 文本里扫出媒体直链，返回 JSON 数组字符串（含相对地址拼接）。"""
    found = []
    try:
        text = _unescape(html or "")
        for m in _BROWSER_MEDIA_RE.finditer(text):
            u = m.group(0)
            if u not in found:
                found.append(u)
        if base:
            for m in _BROWSER_REL_RE.finditer(text):
                u = urllib.parse.urljoin(base, m.group(1) + (m.group(2) or ""))
                if u not in found:
                    found.append(u)
    except Exception:
        pass
    return json.dumps(found, ensure_ascii=False)








_SUBSCRIPTION_MIN_INTERVAL = 15
_SUBSCRIPTION_MAX_INTERVAL = 10080
_SUBSCRIPTION_DEFAULT_INTERVAL = 360
_SUBSCRIPTION_MAX_COUNT = 200
_SUBSCRIPTION_MAX_SEEN = 500
_SCHEDULE_MAX_PENDING = 200
_AUTOMATION_HISTORY_MAX = 100
_AUTOMATION_STATE_NAME = "vsp_automation.json"
_AUTOMATION_LOCK_NAME = "vsp_automation.lock"

_automation_thread_lock = threading.RLock()


def _now_ms():
    return int(time.time() * 1000)


def _as_int(value, default=0):
    try:
        if isinstance(value, bool):
            return default
        return int(value)
    except Exception:
        try:
            return int(float(value))
        except Exception:
            return default


def _truthy(value):
    if isinstance(value, bool):
        return value
    if isinstance(value, (int, float)):
        return value != 0
    if isinstance(value, str):
        return value.strip().lower() in ("1", "true", "yes", "on", "y")
    return bool(value)


def _new_short_id():
    return os.urandom(6).hex()


def _is_http_url(url):
    raw = str(url or "").strip()
    if not raw or len(raw) > 2048:
        return False
    try:
        parsed = urllib.parse.urlparse(raw)
        return parsed.scheme.lower() in ("http", "https") and bool(parsed.hostname)
    except Exception:
        return False


def _normalize_kind(kind):
    return "audio" if str(kind or "").strip().lower() == "audio" else "video"


def _normalize_interval(minutes):
    value = _as_int(minutes, 0)
    if value <= 0:
        value = _SUBSCRIPTION_DEFAULT_INTERVAL
    return max(_SUBSCRIPTION_MIN_INTERVAL, min(_SUBSCRIPTION_MAX_INTERVAL, value))


def _coerce_dict(value):
    if isinstance(value, dict):
        return value
    if isinstance(value, str):
        try:
            parsed = json.loads(value)
        except Exception:
            raise Exception("参数格式不正确")
        if isinstance(parsed, dict):
            return parsed
    raise Exception("参数格式不正确")


def _automation_state_file():
    return os.path.join(_internal_dir(), _AUTOMATION_STATE_NAME)


class _AutomationFileLock:
    """进程内 + 跨进程的状态文件锁，只在读写 JSON 时短暂持有。"""

    def __init__(self, timeout=8.0, stale=20.0):
        self.path = os.path.join(_internal_dir(), _AUTOMATION_LOCK_NAME)
        self.timeout = timeout
        self.stale = stale
        self.held = False

    def __enter__(self):
        _automation_thread_lock.acquire()
        deadline = time.time() + self.timeout
        try:
            while True:
                try:
                    fd = os.open(self.path, os.O_CREAT | os.O_EXCL | os.O_WRONLY)
                    try:
                        os.write(fd, str(os.getpid()).encode("ascii", "ignore"))
                    finally:
                        os.close(fd)
                    self.held = True
                    return self
                except FileExistsError:
                    try:
                        if time.time() - os.path.getmtime(self.path) > self.stale:
                            os.remove(self.path)
                            continue
                    except Exception:
                        pass
                    if time.time() >= deadline:
                        raise Exception("订阅/定时状态正被占用，请稍后重试")
                    time.sleep(0.05)
        except Exception:
            _automation_thread_lock.release()
            raise

    def __exit__(self, exc_type, exc, tb):
        try:
            if self.held:
                try:
                    os.remove(self.path)
                except Exception:
                    pass
                self.held = False
        finally:
            _automation_thread_lock.release()
        return False


def _keyword_list(value):
    """订阅关键词：支持字符串（逗号/分号/换行分隔）或数组，去空去重限长。"""
    if isinstance(value, str):
        raw = re.split(r"[,，;；\r\n]+", value)
    elif isinstance(value, (list, tuple)):
        raw = []
        for v in value:
            raw.extend(re.split(r"[,，;；\r\n]+", str(v or "")))
    else:
        raw = []
    out = []
    seen = set()
    for item in raw:
        k = re.sub(r"\s+", " ", str(item or "")).strip()
        if not k:
            continue
        low = k.lower()
        if low in seen:
            continue
        seen.add(low)
        out.append(k[:60])
        if len(out) >= 50:
            break
    return out


def _normalize_subscription_filters(entry, source=None, only_present=False):
    """规范化订阅过滤/后处理相关字段；only_present 用于更新时只改传入的字段。"""
    src = source if isinstance(source, dict) else entry

    def present(key):
        return (not only_present) or (key in src)

    if present("includeKeywords"):
        entry["includeKeywords"] = _keyword_list(src.get("includeKeywords"))
    if present("excludeKeywords"):
        entry["excludeKeywords"] = _keyword_list(src.get("excludeKeywords"))
    if present("minDurationSec"):
        entry["minDurationSec"] = max(0, min(7 * 86400, _as_int(src.get("minDurationSec"), 0)))
    if present("maxDurationSec"):
        entry["maxDurationSec"] = max(0, min(7 * 86400, _as_int(src.get("maxDurationSec"), 0)))
    if present("skipShorts"):
        v = src.get("skipShorts")
        entry["skipShorts"] = v if isinstance(v, bool) else _truthy(v)
    if present("skipLiveReplay"):
        v = src.get("skipLiveReplay")
        entry["skipLiveReplay"] = v if isinstance(v, bool) else _truthy(v)
    if present("maxPerRun"):
        n = _as_int(src.get("maxPerRun"), 0)
        entry["maxPerRun"] = max(1, min(200, n if n > 0 else 50))
    if present("nameTemplate"):
        entry["nameTemplate"] = str(src.get("nameTemplate") or "").strip()[:200]
    if present("notifyOnly"):
        v = src.get("notifyOnly")
        entry["notifyOnly"] = v if isinstance(v, bool) else _truthy(v)
    # 执行条件（仅 Wi-Fi / 仅充电 / 夜间静默）；设备状态由宿主判断，这里只存配置
    if present("wifiOnly"):
        v = src.get("wifiOnly")
        entry["wifiOnly"] = v if isinstance(v, bool) else _truthy(v)
    if present("chargingOnly"):
        v = src.get("chargingOnly")
        entry["chargingOnly"] = v if isinstance(v, bool) else _truthy(v)
    if present("quietEnabled"):
        v = src.get("quietEnabled")
        entry["quietEnabled"] = v if isinstance(v, bool) else _truthy(v)
    if present("quietStart"):
        entry["quietStart"] = max(0, min(24 * 60 - 1, _as_int(src.get("quietStart"), 23 * 60)))
    if present("quietEnd"):
        entry["quietEnd"] = max(0, min(24 * 60 - 1, _as_int(src.get("quietEnd"), 7 * 60)))
    return entry


def _subscription_item_filter_reason(sub, item):
    """返回条目被过滤的原因；空字符串表示通过。"""
    if not isinstance(item, dict):
        return "invalid"
    if not isinstance(sub, dict):
        return ""
    title = str(item.get("title") or "")
    url = str(item.get("url") or "")
    hay = (title + " " + url).lower()
    include = _keyword_list(sub.get("includeKeywords"))
    if include and not any(k.lower() in hay for k in include):
        return "include"
    exclude = _keyword_list(sub.get("excludeKeywords"))
    if exclude and any(k.lower() in hay for k in exclude):
        return "exclude"
    try:
        duration = int(float(item.get("duration") or 0))
    except Exception:
        duration = 0
    try:
        min_sec = max(0, int(sub.get("minDurationSec") or 0))
    except Exception:
        min_sec = 0
    try:
        max_sec = max(0, int(sub.get("maxDurationSec") or 0))
    except Exception:
        max_sec = 0
    if min_sec > 0 and duration < min_sec:
        return "min_duration"
    if max_sec > 0 and duration > max_sec:
        return "max_duration"
    if _truthy(sub.get("skipShorts")):
        low_title = title.lower()
        if ("/shorts/" in url.lower() or "#shorts" in low_title
                or re.search(r"(^|[\s#])shorts($|[\s#])", low_title)):
            return "shorts"
    if _truthy(sub.get("skipLiveReplay")):
        if item.get("liveReplay"):
            return "live_replay"
        if any(k in hay for k in ("直播回放", "直播录像", "live replay", "live_replay", "/replay/")):
            return "live_replay"
    return ""


def _subscription_item_allowed(sub, item):
    """按订阅过滤条件判断一条合集条目是否应下载。"""
    if not isinstance(sub, dict):
        return isinstance(item, dict)
    return not _subscription_item_filter_reason(sub, item)


def _normalize_subscription(entry):
    if not isinstance(entry, dict):
        return None
    e = dict(entry)
    e["id"] = str(e.get("id") or "").strip() or _new_short_id()
    e["url"] = str(e.get("url") or "").strip()
    e["title"] = str(e.get("title") or "").strip()[:200]
    e["kind"] = _normalize_kind(e.get("kind"))
    e["saveDir"] = str(e.get("saveDir") or "").strip()[:512]
    e["intervalMinutes"] = _normalize_interval(e.get("intervalMinutes"))
    enabled = e.get("enabled")
    if isinstance(enabled, str):
        enabled = _truthy(enabled)
    e["enabled"] = True if enabled is None else bool(enabled)
    _normalize_subscription_filters(e)
    for key in ("createdAt", "nextRunAt", "lastRunAt"):
        e[key] = _as_int(e.get(key), 0)
    updated_at = _as_int(e.get("updatedAt"), 0)
    e["updatedAt"] = updated_at if updated_at > 0 else e["createdAt"]
    e["lastStatus"] = str(e.get("lastStatus") or "")[:40]
    e["lastError"] = str(e.get("lastError") or "")[:300]
    e["lastAdded"] = max(0, _as_int(e.get("lastAdded"), 0))
    seen = e.get("seenUrls")
    if not isinstance(seen, list):
        seen = []
    clean = []
    seen_lower = set()
    for u in seen:
        us = str(u or "").strip()
        if not us or us.lower() in seen_lower:
            continue
        seen_lower.add(us.lower())
        clean.append(us)
    e["seenUrls"] = clean[-_SUBSCRIPTION_MAX_SEEN:]
    return e


def _normalize_schedule(entry):
    if not isinstance(entry, dict):
        return None
    e = dict(entry)
    e["id"] = str(e.get("id") or "").strip() or _new_short_id()
    e["url"] = str(e.get("url") or "").strip()
    e["title"] = str(e.get("title") or "").strip()[:200]
    e["kind"] = _normalize_kind(e.get("kind"))
    e["saveDir"] = str(e.get("saveDir") or "").strip()[:512]
    e["runAt"] = _as_int(e.get("runAt"), 0)
    e["createdAt"] = _as_int(e.get("createdAt"), 0)
    updated_at = _as_int(e.get("updatedAt"), 0)
    e["updatedAt"] = updated_at if updated_at > 0 else e["createdAt"]
    e["cron"] = str(e.get("cron") or "").strip()
    e["timezone"] = str(e.get("timezone") or "").strip()[:100]
    status = str(e.get("status") or "").strip()
    e["status"] = status or "pending"
    enabled = e.get("enabled")
    if isinstance(enabled, str):
        enabled = _truthy(enabled)
    e["enabled"] = True if enabled is None else bool(enabled)
    e["taskId"] = str(e.get("taskId") or "")
    e["error"] = str(e.get("error") or "")[:300]
    return e


def _normalize_job(entry):
    if not isinstance(entry, dict):
        return None
    e = dict(entry)
    e["jobId"] = str(e.get("jobId") or e.get("id") or "").strip() or _new_short_id()
    e.pop("id", None)
    e["url"] = str(e.get("url") or "").strip()
    e["formatId"] = str(e.get("formatId") or "").strip() or "best"
    e["kind"] = _normalize_kind(e.get("kind"))
    e["title"] = str(e.get("title") or "").strip()[:200]
    e["saveDir"] = str(e.get("saveDir") or "").strip()[:512]
    e["source"] = str(e.get("source") or "").strip()[:100]
    e["subscriptionId"] = str(e.get("subscriptionId") or "").strip()
    e["scheduleId"] = str(e.get("scheduleId") or "").strip()
    e["notifyOnly"] = _truthy(e.get("notifyOnly"))
    e["retryOf"] = str(e.get("retryOf") or "").strip()[:80]
    e["createdAt"] = _as_int(e.get("createdAt"), 0)
    return e


def _normalize_history_entry(entry):
    if not isinstance(entry, dict):
        return None
    e = dict(entry)
    typ = str(e.get("type") or "subscription").strip().lower()
    e["runId"] = str(e.get("runId") or "").strip() or _new_short_id()
    e["at"] = max(0, _as_int(e.get("at"), 0))
    e["type"] = "schedule" if typ == "schedule" else "subscription"
    e["sourceId"] = str(e.get("sourceId") or "").strip()[:80]
    e["url"] = str(e.get("url") or "").strip()[:2048]
    e["title"] = str(e.get("title") or "").strip()[:200]
    e["status"] = str(e.get("status") or "").strip()[:40]
    e["error"] = str(e.get("error") or "").strip()[:300]
    for key in ("added", "skipped", "filtered", "failed"):
        e[key] = max(0, _as_int(e.get(key), 0))
    e["jobId"] = str(e.get("jobId") or "").strip()[:80]
    raw_ids = e.get("jobIds")
    job_ids = []
    if isinstance(raw_ids, list):
        for jid in raw_ids[:200]:
            s = str(jid or "").strip()
            if s:
                job_ids.append(s)
    e["jobIds"] = job_ids
    e["trigger"] = "manual" if str(e.get("trigger") or "").strip().lower() == "manual" else "auto"
    filtered_items = []
    raw_filtered = e.get("filteredItems")
    if isinstance(raw_filtered, list):
        for it in raw_filtered[:30]:
            if not isinstance(it, dict):
                continue
            filtered_items.append({
                "title": str(it.get("title") or "")[:200],
                "url": str(it.get("url") or "")[:2048],
                "reason": str(it.get("reason") or "")[:40],
            })
    e["filteredItems"] = filtered_items
    failed_jobs = []
    raw_failed = e.get("failedJobs")
    if isinstance(raw_failed, list):
        for it in raw_failed[:50]:
            if not isinstance(it, dict):
                continue
            url = str(it.get("url") or "").strip()[:2048]
            if not url:
                continue
            failed_jobs.append({
                "jobId": str(it.get("jobId") or "")[:80],
                "url": url,
                "formatId": str(it.get("formatId") or "best")[:100] or "best",
                "title": str(it.get("title") or "")[:200],
                "saveDir": str(it.get("saveDir") or "")[:512],
                "source": str(it.get("source") or "")[:100],
                "subscriptionId": str(it.get("subscriptionId") or "")[:80],
                "scheduleId": str(it.get("scheduleId") or "")[:80],
                "notifyOnly": _truthy(it.get("notifyOnly")),
                "error": str(it.get("error") or "")[:300],
                "nameTemplate": str(it.get("nameTemplate") or "")[:200],
                "uploader": str(it.get("uploader") or "")[:200],
            })
    e["failedJobs"] = failed_jobs
    return e


def _history_entry_from_result(result, now, manual=False):
    if not isinstance(result, dict):
        return None
    return _normalize_history_entry({
        "runId": _new_short_id(),
        "at": now,
        "type": result.get("type"),
        "sourceId": result.get("id"),
        "url": result.get("url"),
        "title": result.get("title"),
        "status": result.get("status"),
        "error": result.get("error"),
        "added": result.get("added"),
        "skipped": result.get("skipped"),
        "filtered": result.get("filtered"),
        "failed": result.get("failed"),
        "jobId": result.get("jobId"),
        "jobIds": result.get("jobIds"),
        "filteredItems": result.get("filteredItems"),
        "trigger": "manual" if manual else "auto",
    })


# 自动化状态文件原始 JSON 缓存：按 (路径, mtime_ns, size) 校验，读写都在 _AutomationFileLock 内
_automation_raw_cache = None


def _load_automation_state():
    global _automation_raw_cache
    path = _automation_state_file()
    raw = None
    cache_key = None
    try:
        st = os.stat(path)
        cache_key = (str(path), st.st_mtime_ns, st.st_size)
        c = _automation_raw_cache
        if c is not None and c[0] == cache_key:
            raw = c[1]
    except OSError:
        cache_key = None
        _automation_raw_cache = None
    if raw is None:
        raw = {}
        try:
            if os.path.exists(path):
                with open(path, "r", encoding="utf-8") as f:
                    data = json.load(f)
                if isinstance(data, dict):
                    raw = data
        except Exception:
            raw = {}
        if cache_key is not None:
            _automation_raw_cache = (cache_key, raw)
    state = {"version": 1, "subscriptions": [], "schedules": [], "jobs": [],
             "history": []}
    for key, normalizer in (("subscriptions", _normalize_subscription),
                            ("schedules", _normalize_schedule),
                            ("jobs", _normalize_job),
                            ("history", _normalize_history_entry)):
        items = raw.get(key)
        if not isinstance(items, list):
            continue
        for item in items:
            norm = normalizer(item)
            if norm is not None:
                state[key].append(norm)
        if key == "history":
            state[key] = state[key][-_AUTOMATION_HISTORY_MAX:]
    return state


def _save_automation_state(state):
    global _automation_raw_cache
    if isinstance(state, dict) and isinstance(state.get("history"), list):
        state["history"] = state["history"][-_AUTOMATION_HISTORY_MAX:]
    path = _automation_state_file()
    parent = os.path.dirname(path)
    if parent:
        os.makedirs(parent, exist_ok=True)
    tmp = path + ".%d.%s.tmp" % (os.getpid(), os.urandom(3).hex())
    try:
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(state, f, ensure_ascii=False)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
        _automation_raw_cache = None
    finally:
        try:
            if os.path.exists(tmp):
                os.remove(tmp)
        except Exception:
            pass




class _CronField:
    __slots__ = ("values", "wildcard")

    def __init__(self):
        self.values = set()
        self.wildcard = False

    def matches(self, value):
        return self.wildcard or value in self.values


def _parse_strict_int(text):
    s = str(text).strip()
    if not re.match(r"^[+-]?\d+$", s):
        return None
    try:
        return int(s)
    except Exception:
        return None


def _cron_parse(expression):
    raw = str(expression or "").strip()
    if not raw:
        return None, "cron 表达式不能为空"
    parts = raw.split()
    if len(parts) != 5:
        return None, "cron 表达式需要 5 段：分 时 日 月 周"
    ranges = ((0, 59), (0, 23), (1, 31), (1, 12), (0, 7))
    fields = []
    for i in range(5):
        field = _CronField()
        items = [p for p in parts[i].split(",") if p]
        for item in items:
            segment = item.strip()
            if not segment:
                return None, "cron 第 %d 段为空" % (i + 1)
            step = 1
            step_index = segment.find("/")
            if step_index >= 0:
                parsed_step = _parse_strict_int(segment[step_index + 1:])
                if parsed_step is None or parsed_step <= 0:
                    return None, "cron 步长无效：%s" % segment
                step = parsed_step
                segment = segment[:step_index]
            if segment == "*":
                start, end = ranges[i]
            elif "-" in segment:
                bounds = segment.split("-", 1)
                start = _parse_strict_int(bounds[0])
                end = _parse_strict_int(bounds[1])
                if start is None or end is None:
                    return None, "cron 范围无效：%s" % item.strip()
            else:
                start = _parse_strict_int(segment)
                if start is None:
                    return None, "cron 数值无效：%s" % item.strip()
                end = ranges[i][1] if step_index >= 0 else start
            if start < ranges[i][0] or end > ranges[i][1] or start > end:
                return None, "cron 第 %d 段超出范围：%s" % (i + 1, item.strip())
            for v in range(start, end + 1, step):
                field.values.add(v)
            if segment == "*" and step == 1:
                field.wildcard = True
        if i == 4 and 7 in field.values:
            field.values.discard(7)
            field.values.add(0)
        if not field.values:
            return None, "cron 第 %d 段没有有效值" % (i + 1)
        fields.append(field)
    return fields, ""


def _nth_weekday_day(year, month, weekday_sun0, n):
    first = datetime.date(year, month, 1)
    first_sun0 = (first.weekday() + 1) % 7
    return 1 + ((weekday_sun0 - first_sun0) % 7) + (n - 1) * 7


def _last_weekday_day(year, month, weekday_sun0):
    if month == 12:
        nxt = datetime.date(year + 1, 1, 1)
    else:
        nxt = datetime.date(year, month + 1, 1)
    last = nxt - datetime.timedelta(days=1)
    last_sun0 = (last.weekday() + 1) % 7
    return last.day - ((last_sun0 - weekday_sun0) % 7)


def _local_epoch(year, month, day, hour, minute, offset_minutes):

    return calendar.timegm((year, month, day, hour, minute, 0, 0, 0, 0)) - int(offset_minutes) * 60


def _in_dst_rule(rule, std_offset, dst_offset, sec):
    utc_year = datetime.datetime.fromtimestamp(sec, datetime.timezone.utc).year
    if rule == "US":

        for y in (utc_year - 1, utc_year, utc_year + 1):
            start = _local_epoch(y, 3, _nth_weekday_day(y, 3, 0, 2), 2, 0, std_offset)
            end = _local_epoch(y, 11, _nth_weekday_day(y, 11, 0, 1), 2, 0, dst_offset)
            if start <= sec < end:
                return True
        return False
    if rule == "EU":

        for y in (utc_year - 1, utc_year, utc_year + 1):
            start = calendar.timegm((y, 3, _last_weekday_day(y, 3, 0), 1, 0, 0, 0, 0, 0))
            end = calendar.timegm((y, 10, _last_weekday_day(y, 10, 0), 1, 0, 0, 0, 0, 0))
            if start <= sec < end:
                return True
        return False
    if rule in ("AU", "NZ"):

        for y in (utc_year - 1, utc_year, utc_year + 1):
            if rule == "AU":
                start = _local_epoch(y, 10, _nth_weekday_day(y, 10, 0, 1), 2, 0, std_offset)
            else:
                start = _local_epoch(y, 9, _last_weekday_day(y, 9, 0), 2, 0, std_offset)
            end = _local_epoch(y + 1, 4, _nth_weekday_day(y + 1, 4, 0, 1), 3, 0, dst_offset)
            if start <= sec < end:
                return True
        return False
    return False



_TZ_RULES = {
    "utc": (0, 0, None),
    "etc/utc": (0, 0, None),
    "gmt": (0, 0, None),
    "etc/gmt": (0, 0, None),
    "coordinated universal time": (0, 0, None),
    "asia/shanghai": (480, 480, None),
    "asia/chongqing": (480, 480, None),
    "asia/harbin": (480, 480, None),
    "asia/urumqi": (480, 480, None),
    "asia/hong_kong": (480, 480, None),
    "asia/macau": (480, 480, None),
    "prc": (480, 480, None),
    "china standard time": (480, 480, None),
    "asia/taipei": (480, 480, None),
    "taipei standard time": (480, 480, None),
    "asia/tokyo": (540, 540, None),
    "tokyo standard time": (540, 540, None),
    "asia/seoul": (540, 540, None),
    "korea standard time": (540, 540, None),
    "asia/singapore": (480, 480, None),
    "singapore standard time": (480, 480, None),
    "asia/kolkata": (330, 330, None),
    "asia/calcutta": (330, 330, None),
    "india standard time": (330, 330, None),
    "asia/dubai": (240, 240, None),
    "arabian standard time": (240, 240, None),
    "asia/jakarta": (420, 420, None),
    "asia/bangkok": (420, 420, None),
    "asia/ho_chi_minh": (420, 420, None),
    "asia/manila": (480, 480, None),
    "asia/karachi": (300, 300, None),
    "asia/dhaka": (360, 360, None),
    "asia/kathmandu": (345, 345, None),
    "asia/riyadh": (180, 180, None),
    "asia/baghdad": (180, 180, None),
    "asia/tehran": (210, 210, None),
    "asia/jerusalem": (120, 120, None),
    "europe/istanbul": (180, 180, None),
    "europe/moscow": (180, 180, None),
    "russian standard time": (180, 180, None),
    "africa/cairo": (120, 120, None),
    "africa/johannesburg": (120, 120, None),
    "europe/london": (0, 60, "EU"),
    "europe/dublin": (0, 60, "EU"),
    "europe/lisbon": (0, 60, "EU"),
    "gmt standard time": (0, 60, "EU"),
    "europe/paris": (60, 120, "EU"),
    "europe/berlin": (60, 120, "EU"),
    "europe/madrid": (60, 120, "EU"),
    "europe/rome": (60, 120, "EU"),
    "europe/amsterdam": (60, 120, "EU"),
    "europe/brussels": (60, 120, "EU"),
    "europe/vienna": (60, 120, "EU"),
    "europe/warsaw": (60, 120, "EU"),
    "europe/stockholm": (60, 120, "EU"),
    "europe/oslo": (60, 120, "EU"),
    "europe/copenhagen": (60, 120, "EU"),
    "romance standard time": (60, 120, "EU"),
    "w. europe standard time": (60, 120, "EU"),
    "central europe standard time": (60, 120, "EU"),
    "central european standard time": (60, 120, "EU"),
    "america/new_york": (-300, -240, "US"),
    "america/toronto": (-300, -240, "US"),
    "eastern standard time": (-300, -240, "US"),
    "america/chicago": (-360, -300, "US"),
    "central standard time": (-360, -300, "US"),
    "america/denver": (-420, -360, "US"),
    "mountain standard time": (-420, -360, "US"),
    "america/phoenix": (-420, -420, None),
    "us mountain standard time": (-420, -420, None),
    "america/los_angeles": (-480, -420, "US"),
    "america/vancouver": (-480, -420, "US"),
    "pacific standard time": (-480, -420, "US"),
    "america/mexico_city": (-360, -360, None),
    "america/sao_paulo": (-180, -180, None),
    "australia/sydney": (600, 660, "AU"),
    "aus eastern standard time": (600, 660, "AU"),
    "pacific/auckland": (720, 780, "NZ"),
    "new zealand standard time": (720, 780, "NZ"),
}


class _TimeZoneSpec:
    def __init__(self, name, std_offset, dst_offset=None, rule=None, tzinfo=None):
        self.name = name
        self.std_offset = int(std_offset)
        self.dst_offset = int(std_offset if dst_offset is None else dst_offset)
        self.rule = rule
        self.tzinfo = tzinfo

    def offset_at(self, sec):
        if self.tzinfo is not None:
            dt = datetime.datetime.fromtimestamp(sec, datetime.timezone.utc).astimezone(self.tzinfo)
            off = dt.utcoffset()
            return int(off.total_seconds() // 60) if off is not None else 0
        if self.rule and _in_dst_rule(self.rule, self.std_offset, self.dst_offset, sec):
            return self.dst_offset
        return self.std_offset

    def local_parts(self, sec):
        offset = self.offset_at(sec)
        dt = datetime.datetime(1970, 1, 1) + datetime.timedelta(seconds=sec + offset * 60)
        dow = (dt.weekday() + 1) % 7
        return dt.year, dt.month, dt.day, dt.hour, dt.minute, dow


def _resolve_timezone(tz_id):
    name = str(tz_id or "").strip()
    if not name:
        return _TimeZoneSpec("UTC", 0)

    try:
        from zoneinfo import ZoneInfo
        zi = ZoneInfo(name)
        return _TimeZoneSpec(name, 0, tzinfo=zi)
    except Exception:
        pass
    spec = _TZ_RULES.get(name.casefold())
    if spec is not None:
        return _TimeZoneSpec(name, spec[0], spec[1], spec[2])
    m = re.match(r"^(?:UTC|GMT)?\s*([+-])\s*(\d{1,2})(?::?(\d{2}))?$", name, re.I)
    if m:
        hours = int(m.group(2))
        minutes = int(m.group(3) or 0)
        if hours <= 14 and minutes < 60:
            offset = (hours * 60 + minutes) * (1 if m.group(1) == "+" else -1)
            return _TimeZoneSpec(name, offset)
    return None


def _cron_next(expression, timezone, after_unix_ms):
    fields, error = _cron_parse(expression)
    if fields is None:
        return 0, error
    spec = _resolve_timezone(timezone)
    if spec is None:
        return 0, "无法识别时区：%s" % str(timezone or "").strip()
    after = max(0, _as_int(after_unix_ms, 0))
    candidate = (after // 60000 + 1) * 60000
    limit = candidate + 367 * 86400000
    minute_f, hour_f, dom_f, month_f, dow_f = fields
    while candidate <= limit:
        _y, month, day, hour, minute, dow = spec.local_parts(candidate // 1000)
        if minute_f.matches(minute) and hour_f.matches(hour) and month_f.matches(month):
            dom_ok = dom_f.matches(day)
            dow_ok = dow_f.matches(dow)
            if dom_f.wildcard and dow_f.wildcard:
                day_ok = True
            elif dom_f.wildcard:
                day_ok = dow_ok
            elif dow_f.wildcard:
                day_ok = dom_ok
            else:
                day_ok = dom_ok or dow_ok
            if day_ok:
                return candidate, ""
        candidate += 60000
    return 0, "cron 表达式在一年内没有可执行时间"


def cron_validate_json(expression):
    _fields, error = _cron_parse(expression)
    return json.dumps({"ok": not error, "error": error}, ensure_ascii=False)


def cron_next_json(expression, timezone="", after_ms=0):
    ts = _as_int(after_ms, 0) or _now_ms()
    next_ms, error = _cron_next(expression, timezone, ts)
    return json.dumps({"ok": not error, "nextRunAt": next_ms, "error": error},
                      ensure_ascii=False)




def get_subscriptions():
    with _AutomationFileLock():
        state = _load_automation_state()
    return json.dumps(state["subscriptions"], ensure_ascii=False)


def upsert_subscription(req):
    data = _coerce_dict(req)
    url = str(data.get("url") or "").strip()
    if not _is_http_url(url):
        raise Exception("请输入有效的 http(s) 链接")
    kind = _normalize_kind(data.get("kind"))
    title = str(data.get("title") or "").strip()
    if len(title) > 200:
        title = title[:200]
    save_dir = str(data.get("saveDir") or "").strip()
    if len(save_dir) > 512:
        raise Exception("保存目录过长")
    interval = _normalize_interval(data.get("intervalMinutes"))
    enabled = None if data.get("enabled") is None else _truthy(data.get("enabled"))
    run_now = _truthy(data.get("runNow"))
    now = _as_int(data.get("nowMs"), 0) or _now_ms()
    with _AutomationFileLock():
        state = _load_automation_state()
        subs = state["subscriptions"]
        entry = next((s for s in subs if str(s.get("url") or "").lower() == url.lower()), None)
        if entry is None:
            if len(subs) >= _SUBSCRIPTION_MAX_COUNT:
                raise Exception("订阅数量已达上限（200 条）")
            entry = _normalize_subscription({
                "id": _new_short_id(),
                "url": url,
                "title": title,
                "kind": kind,
                "saveDir": save_dir,
                "intervalMinutes": interval,
                "enabled": True if enabled is None else enabled,
                "createdAt": now,
                "updatedAt": now,
                "nextRunAt": now if run_now else now + interval * 60000,
                "seenUrls": [],
            })
            _normalize_subscription_filters(entry, data, only_present=True)
            subs.append(entry)
        else:
            entry["updatedAt"] = max(now, _as_int(entry.get("updatedAt"), 0) + 1)
            entry["kind"] = kind
            if "title" in data:
                entry["title"] = title
            entry["saveDir"] = save_dir
            entry["intervalMinutes"] = interval
            if enabled is not None:
                entry["enabled"] = enabled
            _normalize_subscription_filters(entry, data, only_present=True)
            if run_now:
                entry["nextRunAt"] = now
            elif _as_int(entry.get("nextRunAt"), 0) <= 0:
                entry["nextRunAt"] = now + interval * 60000
            elif entry.get("enabled"):
                entry["nextRunAt"] = min(_as_int(entry.get("nextRunAt"), 0),
                                         now + interval * 60000)
            if not isinstance(entry.get("seenUrls"), list):
                entry["seenUrls"] = []
        state["subscriptions"] = [_normalize_subscription(s) for s in subs]
        _save_automation_state(state)
        saved = next((s for s in state["subscriptions"] if s.get("id") == entry.get("id")), entry)
        result = dict(saved)
    return json.dumps(result, ensure_ascii=False)


def remove_subscription(sub_id):
    sid = str(sub_id or "").strip()
    if not sid:
        return False
    with _AutomationFileLock():
        state = _load_automation_state()
        before = len(state["subscriptions"])
        state["subscriptions"] = [s for s in state["subscriptions"] if s.get("id") != sid]
        removed = len(state["subscriptions"]) < before
        if removed:
            _save_automation_state(state)
    return removed


def remove_subscription_ex(sub_id):
    """删除订阅并返回被删条目的 JSON（以便界面撤销）；不存在时返回空串。"""
    sid = str(sub_id or "").strip()
    if not sid:
        return ""
    with _AutomationFileLock():
        state = _load_automation_state()
        removed = next((s for s in state["subscriptions"] if s.get("id") == sid), None)
        if removed is None:
            return ""
        state["subscriptions"] = [s for s in state["subscriptions"] if s.get("id") != sid]
        _save_automation_state(state)
    return json.dumps(removed, ensure_ascii=False)


def restore_subscription(entry_json):
    """撤销删除：把 remove_subscription_ex 返回的原始条目恢复进状态。"""
    try:
        raw = json.loads(entry_json) if isinstance(entry_json, str) else entry_json
    except Exception:
        return False
    entry = _normalize_subscription(raw)
    if not entry or not entry.get("id"):
        return False
    with _AutomationFileLock():
        state = _load_automation_state()
        if any(s.get("id") == entry["id"] for s in state["subscriptions"]):
            return False
        state["subscriptions"].append(entry)
        _save_automation_state(state)
    return True




def get_schedules():
    with _AutomationFileLock():
        state = _load_automation_state()
    items = sorted(state["schedules"], key=lambda s: _as_int(s.get("runAt"), 0))
    return json.dumps(items, ensure_ascii=False)


def add_schedule(req):
    data = _coerce_dict(req)
    url = str(data.get("url") or "").strip()
    if not _is_http_url(url):
        raise Exception("请输入有效的 http(s) 链接")
    kind = _normalize_kind(data.get("kind"))
    title = str(data.get("title") or "").strip()
    if len(title) > 200:
        title = title[:200]
    save_dir = str(data.get("saveDir") or "").strip()
    if len(save_dir) > 512:
        raise Exception("保存目录过长")
    cron = str(data.get("cron") or "").strip()
    timezone = str(data.get("timezone") or "").strip()[:100]
    now = _as_int(data.get("nowMs"), 0) or _now_ms()
    if len(cron) > 200:
        raise Exception("cron 表达式过长")
    if cron:
        if not timezone:
            timezone = "Asia/Shanghai"
        run_at, error = _cron_next(cron, timezone, now)
        if error:
            raise Exception(error)
    else:
        run_at = _as_int(data.get("runAt"), 0)
        if run_at <= 0:
            raise Exception("需要提供执行时间 runAt（毫秒时间戳）或 cron 表达式")
        if run_at > now + 365 * 86400000:
            raise Exception("定时时间不能超过一年")
        run_at = max(run_at, now)
    with _AutomationFileLock():
        state = _load_automation_state()
        active = [s for s in state["schedules"]
                  if s.get("status") in ("pending", "queued")]
        if len(active) >= _SCHEDULE_MAX_PENDING:
            raise Exception("待执行的定时任务过多（上限 200 条）")
        entry = _normalize_schedule({
            "id": _new_short_id(),
            "url": url,
            "title": title,
            "kind": kind,
            "saveDir": save_dir,
            "runAt": run_at,
            "createdAt": now,
            "updatedAt": now,
            "cron": cron,
            "timezone": timezone,
            "status": "pending",
            "enabled": True,
            "taskId": "",
            "error": "",
        })
        state["schedules"].append(entry)
        _save_automation_state(state)
        result = dict(entry)
    return json.dumps(result, ensure_ascii=False)


def update_schedule(req):
    data = _coerce_dict(req)
    sid = str(data.get("id") or "").strip()
    if not sid:
        raise Exception("缺少定时任务 ID")
    url = str(data.get("url") or "").strip()
    if not _is_http_url(url):
        raise Exception("请输入有效的 http(s) 链接")
    kind = _normalize_kind(data.get("kind"))
    title = str(data.get("title") or "").strip()
    if len(title) > 200:
        title = title[:200]
    save_dir = str(data.get("saveDir") or "").strip()
    if len(save_dir) > 512:
        raise Exception("保存目录过长")
    cron = str(data.get("cron") or "").strip()
    timezone = str(data.get("timezone") or "").strip()[:100]
    now = _as_int(data.get("nowMs"), 0) or _now_ms()
    if len(cron) > 200:
        raise Exception("cron 表达式过长")
    if cron:
        if not timezone:
            timezone = "Asia/Shanghai"
        run_at, error = _cron_next(cron, timezone, now)
        if error:
            raise Exception(error)
    else:
        run_at = _as_int(data.get("runAt"), 0)
        if run_at <= 0:
            raise Exception("需要提供执行时间 runAt（毫秒时间戳）或 cron 表达式")
        if run_at > now + 365 * 86400000:
            raise Exception("定时时间不能超过一年")
        run_at = max(run_at, now)
    with _AutomationFileLock():
        state = _load_automation_state()
        index = next((i for i, s in enumerate(state["schedules"])
                      if s.get("id") == sid), -1)
        if index < 0:
            raise Exception("定时任务不存在")
        old = state["schedules"][index]
        if old.get("status") in ("running", "queued"):
            raise Exception("任务执行中，暂时不能编辑")
        active = [s for s in state["schedules"]
                  if s.get("status") in ("pending", "queued") and s.get("id") != sid]
        if len(active) >= _SCHEDULE_MAX_PENDING:
            raise Exception("待执行的定时任务过多（上限 200 条）")
        entry = _normalize_schedule({
            "id": sid,
            "url": url,
            "title": title,
            "kind": kind,
            "saveDir": save_dir,
            "runAt": run_at,
            "createdAt": _as_int(old.get("createdAt"), 0) or now,
            "updatedAt": now,
            "cron": cron,
            "timezone": timezone,
            "status": "pending",
            "enabled": old.get("enabled", True),
            "taskId": "",
            "error": "",
        })
        state["schedules"][index] = entry
        _save_automation_state(state)
        result = dict(entry)
    return json.dumps(result, ensure_ascii=False)


def remove_schedule(schedule_id):
    sid = str(schedule_id or "").strip()
    if not sid:
        return False
    with _AutomationFileLock():
        state = _load_automation_state()
        before = len(state["schedules"])
        state["schedules"] = [s for s in state["schedules"] if s.get("id") != sid]
        removed = len(state["schedules"]) < before
        if removed:
            _save_automation_state(state)
    return removed


def remove_schedule_ex(schedule_id):
    """删除定时任务并返回原始条目 JSON（供界面撤销）；不存在时返回空串。"""
    sid = str(schedule_id or "").strip()
    if not sid:
        return ""
    with _AutomationFileLock():
        state = _load_automation_state()
        removed = next((s for s in state["schedules"] if s.get("id") == sid), None)
        if removed is None:
            return ""
        state["schedules"] = [s for s in state["schedules"] if s.get("id") != sid]
        _save_automation_state(state)
    return json.dumps(removed, ensure_ascii=False)


def restore_schedule(entry_json):
    """撤销删除：把 remove_schedule_ex 返回的定时任务恢复进状态。"""
    try:
        raw = json.loads(entry_json) if isinstance(entry_json, str) else entry_json
    except Exception:
        return False
    entry = _normalize_schedule(raw)
    if not entry or not entry.get("id"):
        return False
    with _AutomationFileLock():
        state = _load_automation_state()
        if any(s.get("id") == entry["id"] for s in state["schedules"]):
            return False
        state["schedules"].append(entry)
        _save_automation_state(state)
    return True


def set_schedule_enabled(schedule_id, enabled, now_ms=0):
    """暂停 / 恢复定时任务；恢复 cron 任务时从当前时间重新计算下一次执行。"""
    sid = str(schedule_id or "").strip()
    if not sid:
        raise Exception("定时任务不存在")
    now = _as_int(now_ms, 0) or _now_ms()
    with _AutomationFileLock():
        state = _load_automation_state()
        entry = next((s for s in state["schedules"] if s.get("id") == sid), None)
        if entry is None:
            raise Exception("定时任务不存在或已被删除")
        entry["enabled"] = bool(enabled)
        entry["updatedAt"] = max(now, _as_int(entry.get("updatedAt"), 0) + 1)
        if entry["enabled"] and entry.get("status") == "pending":
            cron = str(entry.get("cron") or "").strip()
            if cron:
                next_at, error = _cron_next(cron, entry.get("timezone"), now)
                if error:
                    raise Exception(error)
                entry["runAt"] = next_at
            elif _as_int(entry.get("runAt"), 0) <= 0:
                entry["runAt"] = now
        _save_automation_state(state)
        result = dict(entry)
    return json.dumps(result, ensure_ascii=False)




def _parse_active_pairs(active):
    if active is None or active == "":
        return set()
    if isinstance(active, str):
        text = active.strip()
        if not text:
            return set()
        try:
            active = json.loads(text)
        except Exception:
            return set()
    pairs = set()
    if isinstance(active, dict):
        if isinstance(active.get("items"), list):
            active = active["items"]
        elif isinstance(active.get("tasks"), list):
            active = active["tasks"]
        elif active.get("url"):
            active = [active]
        else:
            active = []
    if not isinstance(active, list):
        return pairs
    for item in active:
        u, f = "", ""
        if isinstance(item, dict):
            u = str(item.get("url") or "").strip()
            f = str(item.get("formatId") or item.get("format_id")
                    or item.get("format") or "").strip()
        elif isinstance(item, (list, tuple)) and len(item) >= 2:
            u = str(item[0] or "").strip()
            f = str(item[1] or "").strip()
        elif isinstance(item, str) and "|" in item:
            u, f = item.split("|", 1)
            u, f = u.strip(), f.strip()
        if u and f:
            pairs.add((u, f))
    return pairs


def _looks_like_playlist_url(url):
    raw = str(url or "").strip()
    try:
        parsed = urllib.parse.urlparse(raw)
        host = (parsed.hostname or "").lower()
        path = (parsed.path or "").rstrip("/").lower()
    except Exception:
        return False
    if host.endswith("space.bilibili.com"):
        return True
    if (host.endswith("bilibili.com") or host.endswith("b23.tv")) and re.search(r"/space/\d+", path):
        return True
    if host.endswith("youtube.com") or host.endswith("youtu.be"):
        if path.startswith(("/@", "/channel/", "/c/", "/user/")) or path.endswith(
                ("/videos", "/shorts", "/streams", "/playlists")):
            return True
    if host.endswith("douyin.com") or host.endswith("iesdouyin.com"):
        if "/user/" in path and not _DY_QUERY_ID_RE.search(raw):
            return True
    if "/channel/" in path or "/@" in path:
        return True
    if re.search(r"[?&](?:list|playlist)=|/playlist(?:/|\?|$)|/collection(?:/|\?|$)|/series(?:/|\?|$)",
                 raw, re.I):
        return True
    if re.search(r"bilibili\.com/video/[^/?#]+.*[?&]p=\d+", raw, re.I):
        return True
    return False


def _resolve_save_dir(save_dir, default_dir):
    target = str(save_dir or "").strip() or str(default_dir or "").strip()
    if not target:
        try:
            target = get_download_dir()
        except Exception:
            target = ""
    if not target:
        raise Exception("下载目录不可用")
    if not _writable(target):
        raise Exception("下载目录不可用：%s" % target)
    return target


def _is_active_download(url, format_id, active_set):
    if (url, format_id) in active_set:
        return True
    try:
        if has_active_download(url, format_id) == "1":
            return True
    except Exception:
        pass
    return False


def _finish_schedule_update(sched, now, status, task_id, error, still_queued=False):
    cron = str(sched.get("cron") or "").strip()
    timezone = str(sched.get("timezone") or "").strip()
    original_run_at = _as_int(sched.get("runAt"), 0)
    note = str(error or "")[:300]
    if cron:
        next_at, cron_error = _cron_next(cron, timezone, now)
        if not cron_error:
            return {"status": "pending", "runAt": next_at, "taskId": "", "error": note}
        combined = (note + "；" + cron_error) if note else cron_error
        if still_queued:
            return {"status": "queued", "runAt": original_run_at,
                    "taskId": "", "error": combined[:300]}
        return {"status": status, "runAt": original_run_at,
                "taskId": task_id or "", "error": combined[:300]}
    if still_queued:
        return {"status": "queued", "runAt": original_run_at,
                "taskId": "", "error": note}
    return {"status": status, "runAt": original_run_at,
            "taskId": task_id or "", "error": note}


def _process_subscription_snapshot(sub, now, default_dir, active, fetch_playlist):
    kind = _normalize_kind(sub.get("kind"))
    fmt = "audio:best" if kind == "audio" else "best"
    url = str(sub.get("url") or "").strip()
    error = ""
    items = []
    if not _is_http_url(url):
        error = "请输入有效的 http(s) 链接"
    else:
        try:
            fetch = fetch_playlist or playlist_entries
            if _looks_like_playlist_url(url):
                try:
                    fetched = fetch(url, 50)
                except TypeError:
                    fetched = fetch(url)
                if isinstance(fetched, str):
                    try:
                        fetched = json.loads(fetched)
                    except Exception:
                        fetched = []
                items = fetched if isinstance(fetched, list) else []
            else:
                items = [{"url": url,
                          "title": str(sub.get("title") or "").strip() or "订阅更新",
                          "source": "subscription"}]
        except Exception as exc:
            error = str(exc)[:300]
    save_dir = ""
    if not error:
        try:
            save_dir = _resolve_save_dir(sub.get("saveDir"), default_dir)
        except Exception as exc:
            error = str(exc)[:300]

    added = skipped = failed = filtered = 0
    newly_seen = []
    new_jobs = []
    filtered_items = []
    seen = {str(u).strip().lower() for u in (sub.get("seenUrls") or []) if str(u).strip()}
    try:
        max_per_run = int(sub.get("maxPerRun") or 50)
    except Exception:
        max_per_run = 50
    max_per_run = max(1, min(200, max_per_run))
    if not error:
        for item in items[:50]:
            if not isinstance(item, dict):
                continue
            if added >= max_per_run:
                break
            u = str(item.get("url") or "").strip()
            if not _is_http_url(u):
                continue
            reason = _subscription_item_filter_reason(sub, item)
            if reason:
                filtered += 1
                if len(filtered_items) < 20:
                    filtered_items.append({
                        "title": str(item.get("title") or "")[:200],
                        "url": u[:2048],
                        "reason": reason,
                    })
                continue
            ul = u.lower()
            if ul in seen:
                skipped += 1
                continue
            if _is_active_download(u, fmt, active):
                skipped += 1
                seen.add(ul)
                newly_seen.append(u)
                continue
            title = (str(item.get("title") or "").strip()
                     or str(sub.get("title") or "").strip() or "订阅更新")
            source = str(item.get("source") or "").strip() or "subscription"
            job = {
                "jobId": _new_short_id(),
                "url": u,
                "formatId": fmt,
                "kind": kind,
                "title": title[:200],
                "saveDir": save_dir,
                "source": source,
                "subscriptionId": str(sub.get("id") or ""),
                "subscriptionTitle": str(sub.get("title") or "").strip()[:200],
                "scheduleId": "",
                "nameTemplate": str(sub.get("nameTemplate") or ""),
                "uploader": str(item.get("uploader") or item.get("channel") or sub.get("title") or ""),
                "notifyOnly": bool(sub.get("notifyOnly")),
                "createdAt": now,
            }
            new_jobs.append(job)
            active.add((u, fmt))
            seen.add(ul)
            newly_seen.append(u)
            added += 1
    status = "error" if error else ("ok" if added > 0 else "idle")
    job_ids = [j["jobId"] for j in new_jobs]
    result = {
        "type": "subscription",
        "id": str(sub.get("id") or ""),
        "url": url,
        "title": str(sub.get("title") or ""),
        "status": status,
        "added": added,
        "skipped": skipped,
        "filtered": filtered,
        "failed": failed,
        "error": error,
        "jobIds": job_ids,
        "filteredItems": filtered_items,
    }
    return {
        "id": str(sub.get("id") or ""),
        "status": status,
        "error": error,
        "lastAdded": added,
        "newlySeen": newly_seen,
        "newJobs": new_jobs,
        "result": result,
    }


def _process_schedule_snapshot(sched, now, default_dir, active):
    kind = _normalize_kind(sched.get("kind"))
    fmt = "audio:best" if kind == "audio" else "best"
    url = str(sched.get("url") or "").strip()
    sid = str(sched.get("id") or "")
    if not _is_http_url(url):
        update = _finish_schedule_update(sched, now, "error", "", "请输入有效的 http(s) 链接")
        result = {"type": "schedule", "id": sid, "url": url,
                  "title": str(sched.get("title") or ""), "status": update["status"],
                  "error": update["error"], "jobId": ""}
        return {"id": sid, "update": update, "job": None, "result": result}
    if _is_active_download(url, fmt, active):
        update = _finish_schedule_update(sched, now, "done", "", "相同链接已在队列中")
        result = {"type": "schedule", "id": sid, "url": url,
                  "title": str(sched.get("title") or ""), "status": update["status"],
                  "error": update["error"], "jobId": ""}
        return {"id": sid, "update": update, "job": None, "result": result}
    try:
        save_dir = _resolve_save_dir(sched.get("saveDir"), default_dir)
    except Exception as exc:
        update = _finish_schedule_update(sched, now, "error", "", str(exc))
        result = {"type": "schedule", "id": sid, "url": url,
                  "title": str(sched.get("title") or ""), "status": update["status"],
                  "error": update["error"], "jobId": ""}
        return {"id": sid, "update": update, "job": None, "result": result}
    title = str(sched.get("title") or "").strip() or "定时下载"
    job = {
        "jobId": _new_short_id(),
        "url": url,
        "formatId": fmt,
        "kind": kind,
        "title": title[:200],
        "saveDir": save_dir,
        "source": "schedule",
        "subscriptionId": "",
        "scheduleId": sid,
        "createdAt": now,
    }
    active.add((url, fmt))
    update = _finish_schedule_update(sched, now, "done", "", "", still_queued=True)
    result = {"type": "schedule", "id": sid, "url": url, "title": title,
              "status": update["status"], "error": update["error"], "jobId": job["jobId"]}
    return {"id": sid, "update": update, "job": job, "result": result}


def collect_due_jobs(active_json="", default_dir="", force_sub_id="", now_ms=0,
                     fetch_playlist=None, dry_run=False):
    """处理到期的订阅与定时下载，返回 {"jobs": 待宿主入队的 job, "results": 本轮结果}。
    dry_run=True 时只预演，不写入 seenUrls / nextRunAt / jobs / history。"""
    now = _as_int(now_ms, 0) or _now_ms()
    default_dir = str(default_dir or "").strip()
    force_sub_id = str(force_sub_id or "").strip()
    active = _parse_active_pairs(active_json)

    with _AutomationFileLock():
        snapshot = _load_automation_state()

    for job in snapshot["jobs"]:
        if job.get("url") and job.get("formatId"):
            active.add((job["url"], job["formatId"]))

    due_subs = []
    if force_sub_id:
        forced = next((s for s in snapshot["subscriptions"]
                       if str(s.get("id")) == force_sub_id), None)
        if forced is not None:
            due_subs.append(forced)
    else:
        for sub in snapshot["subscriptions"]:
            if not sub.get("enabled"):
                continue
            next_run = _as_int(sub.get("nextRunAt"), 0)
            if next_run > 0 and next_run <= now:
                due_subs.append(sub)

    due_schedules = []
    for sched in snapshot["schedules"]:
        if not sched.get("enabled", True):
            continue
        if sched.get("status") != "pending":
            continue
        run_at = _as_int(sched.get("runAt"), 0)
        if run_at > 0 and run_at <= now:
            due_schedules.append(sched)
    due_schedules.sort(key=lambda s: _as_int(s.get("runAt"), 0))
    due_schedules = due_schedules[:50]

    if not due_subs and not due_schedules:
        with _AutomationFileLock():
            fresh = _load_automation_state()
            jobs = fresh["jobs"]
        out = {"jobs": jobs, "results": []}
        if dry_run:
            out["dryRun"] = True
            out["previewJobs"] = []
        return json.dumps(out, ensure_ascii=False)

    sub_updates = []
    for sub in due_subs:
        upd = _process_subscription_snapshot(sub, now, default_dir, active, fetch_playlist)
        own = _as_int(sub.get("nextRunAt"), 0)
        sub_updates.append({"update": upd, "snapshotNextRunAt": own})

    schedule_updates = []
    for sched in due_schedules:
        upd = _process_schedule_snapshot(sched, now, default_dir, active)
        schedule_updates.append(upd)

    if dry_run:
        preview_results = []
        preview_jobs = []
        for item in sub_updates:
            upd = item["update"]
            preview_results.append(upd["result"])
            preview_jobs.extend(upd["newJobs"])
        for item in schedule_updates:
            preview_results.append(item["result"])
            if item.get("job"):
                preview_jobs.append(item["job"])
        with _AutomationFileLock():
            fresh = _load_automation_state()
            jobs = fresh["jobs"]
        return json.dumps({
            "jobs": jobs, "results": preview_results, "dryRun": True,
            "previewJobs": preview_jobs,
        }, ensure_ascii=False)

    applied_results = []
    with _AutomationFileLock():
        state = _load_automation_state()
        changed = False
        jobs_by_id = {j.get("jobId"): j for j in state["jobs"]}
        for item in sub_updates:
            upd = item["update"]
            fresh = next((s for s in state["subscriptions"]
                          if str(s.get("id")) == upd["id"]), None)
            if fresh is None:
                continue
            if not force_sub_id:
                fresh_next = _as_int(fresh.get("nextRunAt"), 0)

                if fresh_next <= 0 or fresh_next > now or fresh_next != item["snapshotNextRunAt"]:
                    continue
            fresh["lastRunAt"] = now
            fresh["lastStatus"] = upd["status"]
            fresh["lastError"] = (upd["error"] or "")[:300]
            fresh["lastAdded"] = upd["lastAdded"]
            enabled = bool(fresh.get("enabled"))
            interval = _normalize_interval(fresh.get("intervalMinutes"))
            fresh["nextRunAt"] = now + interval * 60000 if enabled else 0
            seen = list(fresh.get("seenUrls") or [])
            seen_lower = {str(u).strip().lower() for u in seen if str(u).strip()}
            for u in upd["newlySeen"]:
                us = str(u or "").strip()
                if not us or us.lower() in seen_lower:
                    continue
                seen_lower.add(us.lower())
                seen.append(us)
            fresh["seenUrls"] = seen[-_SUBSCRIPTION_MAX_SEEN:]
            for job in upd["newJobs"]:
                if job["jobId"] not in jobs_by_id:
                    state["jobs"].append(job)
                    jobs_by_id[job["jobId"]] = job
            applied_results.append(upd["result"])
            changed = True
        for item in schedule_updates:
            fresh = next((s for s in state["schedules"]
                          if str(s.get("id")) == item["id"]), None)
            if fresh is None or fresh.get("status") != "pending":
                continue
            if _as_int(fresh.get("runAt"), 0) > now:
                continue
            fresh.update(item["update"])
            job = item.get("job")
            if job and job["jobId"] not in jobs_by_id:
                state["jobs"].append(job)
                jobs_by_id[job["jobId"]] = job
            applied_results.append(item["result"])
            changed = True
        if applied_results:
            history = list(state.get("history") or [])
            for result in applied_results:
                entry = _history_entry_from_result(result, now, bool(force_sub_id))
                if entry is not None:
                    history.append(entry)
            state["history"] = history[-_AUTOMATION_HISTORY_MAX:]
        if changed:
            _save_automation_state(state)
        jobs = state["jobs"]
    return json.dumps({"jobs": jobs, "results": applied_results}, ensure_ascii=False)


def preview_due_jobs(active_json="", default_dir="", force_sub_id="", now_ms=0,
                     fetch_playlist=None):
    """预演到期订阅 / 定时下载：返回将产生的 job 与结果，不改动任何持久状态。"""
    return collect_due_jobs(active_json=active_json, default_dir=default_dir,
                            force_sub_id=force_sub_id, now_ms=now_ms,
                            fetch_playlist=fetch_playlist, dry_run=True)


def get_automation_history(limit=50):
    with _AutomationFileLock():
        state = _load_automation_state()
    try:
        n = int(limit or 50)
    except Exception:
        n = 50
    items = list(reversed(state.get("history") or []))
    if n > 0:
        items = items[:n]
    return json.dumps(items, ensure_ascii=False)


def remove_automation_history(run_id):
    rid = str(run_id or "").strip()
    if not rid:
        return False
    with _AutomationFileLock():
        state = _load_automation_state()
        before = len(state.get("history") or [])
        state["history"] = [h for h in (state.get("history") or [])
                            if str(h.get("runId")) != rid]
        removed = len(state["history"]) < before
        if removed:
            _save_automation_state(state)
    return removed


def clear_automation_history():
    with _AutomationFileLock():
        state = _load_automation_state()
        had = bool(state.get("history"))
        state["history"] = []
        if had:
            _save_automation_state(state)
    return True


def list_pending_jobs():
    with _AutomationFileLock():
        state = _load_automation_state()
    return json.dumps(state["jobs"], ensure_ascii=False)


def _record_job_failure_locked(state, job, error):
    """把 ack 失败的 job 详情挂到对应历史记录，供历史详情查看和「仅重试失败」恢复。"""
    jid = str(job.get("jobId") or "").strip()
    if not jid:
        return
    failed_entry = {
        "jobId": jid,
        "url": str(job.get("url") or "").strip()[:2048],
        "formatId": str(job.get("formatId") or "best").strip()[:100] or "best",
        "title": str(job.get("title") or "").strip()[:200],
        "saveDir": str(job.get("saveDir") or "").strip()[:512],
        "source": str(job.get("source") or "").strip()[:100],
        "subscriptionId": str(job.get("subscriptionId") or "").strip()[:80],
        "scheduleId": str(job.get("scheduleId") or "").strip()[:80],
        "notifyOnly": _truthy(job.get("notifyOnly")),
        "error": str(error or "").strip()[:300],
        "nameTemplate": str(job.get("nameTemplate") or "")[:200],
        "uploader": str(job.get("uploader") or "")[:200],
    }
    if not failed_entry["url"]:
        return
    for entry in reversed(state.get("history") or []):
        if not isinstance(entry, dict):
            continue
        ids = entry.get("jobIds") or []
        retry_ids = entry.get("retryJobIds") or []
        if (entry.get("jobId") == jid
                or (isinstance(ids, list) and jid in ids)
                or (isinstance(retry_ids, list) and jid in retry_ids)):
            failed = list(entry.get("failedJobs") or [])
            if not any(isinstance(x, dict) and x.get("jobId") == jid
                       and x.get("url") == failed_entry["url"] for x in failed):
                failed.append(failed_entry)
            entry["failedJobs"] = failed[-50:]
            entry["failed"] = max(_as_int(entry.get("failed"), 0), len(entry["failedJobs"]))
            if entry.get("type") == "schedule":
                entry["status"] = "error"
            return


def _as_list_arg(val):
    try:
        parsed = json.loads(val) if isinstance(val, str) else val
    except Exception:
        return []
    return parsed if isinstance(parsed, list) else []


def enqueue_jobs(jobs_json, preview_all_jobs_json="", preview_results_json="", now_ms=0):
    """把预演 / 外部生成的 job 直接写入待处理队列（用于预演取消勾选后再入队）。

    传入预演全量任务与预演结果时执行原子确认：消费对应订阅/定时的本轮来源状态，
    避免确认后下一轮自动检查把用户未勾选的项再次自动下载，并补写关联历史记录。
    """
    raw = _as_list_arg(jobs_json)
    if not raw:
        try:
            single = json.loads(jobs_json) if isinstance(jobs_json, str) else jobs_json
        except Exception:
            single = None
        if isinstance(single, dict):
            raw = single.get("jobs") if isinstance(single.get("jobs"), list) else [single]
    if not isinstance(raw, list):
        return json.dumps({"added": 0, "jobs": [], "error": "任务列表格式不正确"},
                          ensure_ascii=False)
    preview_all = _as_list_arg(preview_all_jobs_json)
    preview_results = _as_list_arg(preview_results_json)
    has_preview_ctx = bool(preview_results)
    added_jobs = []
    changed = False
    with _AutomationFileLock():
        state = _load_automation_state()
        existing_ids = {str(j.get("jobId") or "") for j in state["jobs"]}
        existing_pairs = {(str(j.get("url") or ""), str(j.get("formatId") or "best"))
                          for j in state["jobs"]}
        now = _as_int(now_ms, 0) or _now_ms()
        for item in raw[:200]:
            if not isinstance(item, dict):
                continue
            job = _normalize_job(dict(item))
            if job is None or not _is_http_url(job.get("url") or ""):
                continue
            pair = (job.get("url") or "", job.get("formatId") or "best")
            if pair in existing_pairs:
                continue
            if job["jobId"] in existing_ids:
                job["jobId"] = _new_short_id()
            if not job.get("saveDir"):
                try:
                    job["saveDir"] = get_download_dir()
                except Exception:
                    job["saveDir"] = ""
            if not job.get("createdAt"):
                job["createdAt"] = now
            state["jobs"].append(job)
            existing_ids.add(job["jobId"])
            existing_pairs.add(pair)
            added_jobs.append(job)
        if has_preview_ctx:
            history = list(state.get("history") or [])
            for pr in preview_results[:50]:
                if not isinstance(pr, dict):
                    continue
                ptype = pr.get("type")
                pid = str(pr.get("id") or "").strip()
                if not pid:
                    continue
                if ptype == "subscription":
                    fresh = next((s for s in state["subscriptions"]
                                  if str(s.get("id")) == pid), None)
                    if fresh is None:
                        continue
                    added_sub = [j for j in added_jobs if j.get("subscriptionId") == pid]
                    interval = _normalize_interval(fresh.get("intervalMinutes"))
                    enabled = bool(fresh.get("enabled"))
                    fresh["lastRunAt"] = now
                    fresh["lastStatus"] = "error" if pr.get("status") == "error" else ("ok" if added_sub else "idle")
                    fresh["lastError"] = str(pr.get("error") or "")[:300]
                    fresh["lastAdded"] = len(added_sub)
                    fresh["nextRunAt"] = now + interval * 60000 if enabled else 0
                    seen = list(fresh.get("seenUrls") or [])
                    seen_lower = {str(u).strip().lower() for u in seen if str(u).strip()}
                    for pj in preview_all:
                        if isinstance(pj, dict) and str(pj.get("subscriptionId") or "") == pid:
                            pu = str(pj.get("url") or "").strip()
                            if pu and pu.lower() not in seen_lower:
                                seen_lower.add(pu.lower())
                                seen.append(pu)
                    fresh["seenUrls"] = seen[-_SUBSCRIPTION_MAX_SEEN:]
                    if added_sub or pr.get("status") == "error":
                        merged = dict(pr)
                        merged["added"] = len(added_sub)
                        merged["jobIds"] = [j["jobId"] for j in added_sub]
                        merged["jobId"] = merged["jobIds"][0] if merged["jobIds"] else ""
                        merged["status"] = "error" if pr.get("status") == "error" else "ok"
                        entry = _history_entry_from_result(merged, now, True)
                        if entry is not None:
                            history.append(entry)
                    changed = True
                elif ptype == "schedule":
                    fresh = next((s for s in state["schedules"]
                                  if str(s.get("id")) == pid), None)
                    if fresh is None:
                        continue
                    if fresh.get("status") == "pending":
                        added_sched = [j for j in added_jobs if j.get("scheduleId") == pid]
                        fresh.update(_finish_schedule_update(
                            fresh, now, "done", added_sched[0]["jobId"] if added_sched else "", "",
                            still_queued=bool(added_sched)))
                        changed = True
                        if added_sched or pr.get("status") == "error":
                            merged = dict(pr)
                            merged["added"] = len(added_sched)
                            merged["jobIds"] = [j["jobId"] for j in added_sched]
                            merged["jobId"] = merged["jobIds"][0] if merged["jobIds"] else ""
                            merged["status"] = "queued" if added_sched else "idle"
                            entry = _history_entry_from_result(merged, now, True)
                            if entry is not None:
                                history.append(entry)
            if changed:
                state["history"] = history[-_AUTOMATION_HISTORY_MAX:]
        if added_jobs or changed:
            _save_automation_state(state)
    return json.dumps({"added": len(added_jobs), "jobs": added_jobs}, ensure_ascii=False)


def retry_failed_automation_history(run_id):
    """仅重试某次自动化记录中失败的 job，保留原历史并重新排入待处理队列。"""
    rid = str(run_id or "").strip()
    if not rid:
        return json.dumps({"added": 0, "jobs": [], "error": "缺少运行记录编号"},
                          ensure_ascii=False)
    added_jobs = []
    with _AutomationFileLock():
        state = _load_automation_state()
        entry = next((h for h in state["history"] if str(h.get("runId")) == rid), None)
        if entry is None:
            return json.dumps({"added": 0, "jobs": [], "error": "记录不存在"},
                              ensure_ascii=False)
        failed = list(entry.get("failedJobs") or [])
        if not failed:
            return json.dumps({"added": 0, "jobs": [], "error": "该记录没有失败任务"},
                              ensure_ascii=False)
        existing_ids = {str(j.get("jobId") or "") for j in state["jobs"]}
        existing_pairs = {(str(j.get("url") or ""), str(j.get("formatId") or "best"))
                          for j in state["jobs"]}
        now = _now_ms()
        remaining_failed = []
        requeued = 0
        for item in failed:
            if not isinstance(item, dict):
                continue
            url = str(item.get("url") or "").strip()
            if not _is_http_url(url):
                remaining_failed.append(item)
                continue
            fmt = str(item.get("formatId") or "best").strip() or "best"
            if not _truthy(item.get("notifyOnly")) and (url, fmt) in existing_pairs:
                existing = next((j for j in state["jobs"]
                                 if j.get("url") == url and j.get("formatId") == fmt), None)
                if existing is not None:
                    existing["retryOf"] = str(item.get("jobId") or "")
                    requeued += 1
                    continue
            job = _normalize_job({
                "url": url,
                "formatId": fmt,
                "kind": "video",
                "title": item.get("title") or "重试自动化任务",
                "saveDir": item.get("saveDir") or "",
                "source": item.get("source") or "retry",
                "subscriptionId": item.get("subscriptionId") or "",
                "scheduleId": item.get("scheduleId") or "",
                "notifyOnly": item.get("notifyOnly"),
                "retryOf": str(item.get("jobId") or ""),
                "createdAt": now,
                "nameTemplate": item.get("nameTemplate") or "",
                "uploader": item.get("uploader") or "",
            })
            if job is None:
                remaining_failed.append(item)
                continue
            if job["jobId"] in existing_ids:
                job["jobId"] = _new_short_id()
            if not job.get("saveDir"):
                try:
                    job["saveDir"] = get_download_dir()
                except Exception:
                    job["saveDir"] = ""
            state["jobs"].append(job)
            existing_ids.add(job["jobId"])
            existing_pairs.add((url, fmt))
            added_jobs.append(job)
            requeued += 1
        if requeued:
            entry["failedJobs"] = remaining_failed
            entry["retriedAt"] = now
            entry["retryJobIds"] = [j["jobId"] for j in added_jobs]
            if not remaining_failed:
                entry["status"] = "retried"
            _save_automation_state(state)
    return json.dumps({"added": len(added_jobs), "requeued": requeued,
                       "remainingFailed": len(remaining_failed),
                       "jobs": added_jobs}, ensure_ascii=False)


def ack_job(job_id, task_id="", status="done", error=""):
    jid = str(job_id or "").strip()
    if not jid:
        return json.dumps({"acked": False}, ensure_ascii=False)
    tid = str(task_id or "").strip()
    st = str(status or "done").strip().lower()
    err = str(error or "").strip()[:300]
    with _AutomationFileLock():
        state = _load_automation_state()
        job = next((j for j in state["jobs"] if j.get("jobId") == jid), None)
        if job is None:
            return json.dumps({"acked": False}, ensure_ascii=False)
        state["jobs"] = [j for j in state["jobs"] if j.get("jobId") != jid]
        failed_ack = st in ("error", "failed", "fail", "cancelled", "canceled", "cancel")
        if failed_ack:
            _record_job_failure_locked(state, job, err or "下载失败")
        sched_id = str(job.get("scheduleId") or "").strip()
        if sched_id:
            sched = next((s for s in state["schedules"]
                          if str(s.get("id")) == sched_id), None)
            if sched is not None and sched.get("status") == "queued":
                if failed_ack:
                    sched["status"] = "error"
                    sched["taskId"] = ""
                    sched["error"] = err or "下载失败"
                else:
                    sched["status"] = "done"
                    sched["taskId"] = tid
                    if err:
                        sched["error"] = err
        _save_automation_state(state)
    return json.dumps({"acked": True, "jobId": jid}, ensure_ascii=False)




_SYNC_RULE_MAX = 100
_SYNC_SUB_MAX = _SUBSCRIPTION_MAX_COUNT
_SYNC_SCHED_MAX = _SCHEDULE_MAX_PENDING


def _sync_ascii_lower(text):
    out = []
    for ch in str(text or ""):
        code = ord(ch)
        out.append(chr(code + 32) if 65 <= code <= 90 else ch)
    return "".join(out)


def _sync_u16(text):
    return str(text or "").encode("utf-16-be")


def _sync_cmp_text(a, b):
    ua, ub = _sync_u16(a), _sync_u16(b)
    return (ua > ub) - (ua < ub)


def _normalize_sync_subscription(item):
    if not isinstance(item, dict):
        return None
    url = str(item.get("url") or "").strip()
    if not url or len(url) > 2048:
        return None
    created = max(0, _as_int(item.get("createdAt"), 0))
    updated = max(0, _as_int(item.get("updatedAt"), 0))
    if updated <= 0:
        updated = created
    enabled = item.get("enabled")
    if enabled is None:
        enabled = True
    else:
        enabled = _truthy(enabled)
    return {
        "url": url,
        "title": str(item.get("title") or "").strip()[:200],
        "kind": _normalize_kind(item.get("kind")),
        "intervalMinutes": _normalize_interval(item.get("intervalMinutes")),
        "enabled": enabled,
        "createdAt": created,
        "updatedAt": updated,
    }


def _sync_cmp_subscription(a, b):
    for key in ("url", "title", "kind"):
        c = _sync_cmp_text(a.get(key), b.get(key))
        if c:
            return c
    for key in ("intervalMinutes", "createdAt", "updatedAt"):
        av, bv = _as_int(a.get(key), 0), _as_int(b.get(key), 0)
        if av != bv:
            return 1 if av > bv else -1
    ae, be = bool(a.get("enabled")), bool(b.get("enabled"))
    if ae != be:
        return 1 if ae else -1
    return 0


def _pick_sync_entry(existing, candidate, cmp_fn):
    if existing is None:
        return candidate
    et = _as_int(existing.get("updatedAt"), 0)
    ct = _as_int(candidate.get("updatedAt"), 0)
    if ct > et:
        return candidate
    if et > ct:
        return existing
    return candidate if cmp_fn(candidate, existing) > 0 else existing


def _merge_sync_subscriptions(left, right):
    merged = {}
    for arr in (left, right):
        if not isinstance(arr, list):
            continue
        for raw in arr:
            item = _normalize_sync_subscription(raw)
            if item is None:
                continue
            key = _sync_ascii_lower(item["url"])
            merged[key] = _pick_sync_entry(merged.get(key), item, _sync_cmp_subscription)
    keys = sorted(merged.keys(), key=_sync_u16)[:_SYNC_SUB_MAX]
    return [merged[k] for k in keys]


def _normalize_sync_schedule(item):
    if not isinstance(item, dict):
        return None
    url = str(item.get("url") or "").strip()
    if not url or len(url) > 2048:
        return None
    created = max(0, _as_int(item.get("createdAt"), 0))
    updated = max(0, _as_int(item.get("updatedAt"), 0))
    if updated <= 0:
        updated = created
    return {
        "url": url,
        "title": str(item.get("title") or "").strip()[:200],
        "kind": _normalize_kind(item.get("kind")),
        "runAt": max(0, _as_int(item.get("runAt"), 0)),
        "createdAt": created,
        "cron": str(item.get("cron") or "").strip()[:200],
        "timezone": str(item.get("timezone") or "").strip()[:100],
        "updatedAt": updated,
    }


def _sync_schedule_key(item):
    base = _sync_ascii_lower(item.get("url")) + "|" + str(item.get("kind") or "video")
    cron = str(item.get("cron") or "")
    if cron:
        return base + "|cron|" + cron + "|" + str(item.get("timezone") or "")
    return base + "|at|" + str(_as_int(item.get("runAt"), 0))


def _sync_cmp_schedule(a, b):
    for key in ("url", "title", "kind"):
        c = _sync_cmp_text(a.get(key), b.get(key))
        if c:
            return c
    for key in ("runAt", "createdAt", "updatedAt"):
        av, bv = _as_int(a.get(key), 0), _as_int(b.get(key), 0)
        if av != bv:
            return 1 if av > bv else -1
    for key in ("cron", "timezone"):
        c = _sync_cmp_text(a.get(key), b.get(key))
        if c:
            return c
    return 0


def _merge_sync_schedules(left, right):
    merged = {}
    for arr in (left, right):
        if not isinstance(arr, list):
            continue
        for raw in arr:
            item = _normalize_sync_schedule(raw)
            if item is None:
                continue
            key = _sync_schedule_key(item)
            merged[key] = _pick_sync_entry(merged.get(key), item, _sync_cmp_schedule)
    keys = sorted(merged.keys(), key=_sync_u16)[:_SYNC_SCHED_MAX]
    return [merged[k] for k in keys]


def _normalize_sync_rule(rule):
    out = _normalize_user_rule(rule)
    if out is None:
        return None
    hosts = sorted(out.get("hosts") or [], key=_sync_u16)
    out = dict(out)
    out["hosts"] = hosts
    return out


def _sync_rule_canonical(rule):
    parts = []

    def add_text(label, value):
        text = str(value or "")
        parts.append("%s=%d:%s" % (label, len(_sync_u16(text)) // 2, text))

    add_text("name", rule.get("name"))
    add_text("hosts", ",".join(rule.get("hosts") or []))
    add_text("kind", rule.get("kind"))
    for key in ("pattern", "referer", "urlTemplate"):
        if rule.get(key) not in (None, ""):
            add_text(key, rule.get(key))
    if rule.get("group") is not None:
        group = rule.get("group")
        if isinstance(group, bool):
            group = 1 if group else 0
        if isinstance(group, int):
            parts.append("group=i:%d" % group)
        else:
            add_text("group", group)
    return ";".join(parts)


def _merge_sync_rules(left, right):
    seen = {}
    for arr in (left, right):
        if not isinstance(arr, list):
            continue
        for raw in arr:
            rule = _normalize_sync_rule(raw)
            if rule is None:
                continue
            canon = _sync_rule_canonical(rule)
            if canon not in seen:
                seen[canon] = rule
    keys = sorted(seen.keys(), key=_sync_u16)[:_SYNC_RULE_MAX]
    return [seen[k] for k in keys]


def sync_defs_export():
    with _AutomationFileLock():
        state = _load_automation_state()
    subs_raw = [
        {k: s.get(k) for k in ("url", "title", "kind", "intervalMinutes", "enabled",
                               "createdAt", "updatedAt")}
        for s in state["subscriptions"]
    ]
    sched_raw = [
        {k: s.get(k) for k in ("url", "title", "kind", "runAt", "createdAt", "cron",
                               "timezone", "updatedAt")}
        for s in state["schedules"]
        if str(s.get("status") or "pending") in ("pending", "queued")
    ]
    return {
        "subscriptions": _merge_sync_subscriptions(subs_raw, []),
        "schedules": _merge_sync_schedules(sched_raw, []),
        "rules": _merge_sync_rules(_load_user_rules(), []),
    }


def _decode_sync_defs(value):
    if isinstance(value, str):
        try:
            value = json.loads(value)
        except Exception:
            return {}
    return value if isinstance(value, dict) else {}


def sync_defs_merge(left, right):
    local = _decode_sync_defs(left)
    remote = _decode_sync_defs(right)
    return {
        "subscriptions": _merge_sync_subscriptions(
            local.get("subscriptions") or [], remote.get("subscriptions") or []),
        "schedules": _merge_sync_schedules(
            local.get("schedules") or [], remote.get("schedules") or []),
        "rules": _merge_sync_rules(local.get("rules") or [], remote.get("rules") or []),
    }


def sync_defs_apply(merged):
    data = _decode_sync_defs(merged)
    if not data and not isinstance(merged, dict) and merged not in ("{}", "", None):
        raise Exception("参数格式不正确")
    incoming_subs = _merge_sync_subscriptions(data.get("subscriptions") or [], [])
    incoming_scheds = _merge_sync_schedules(data.get("schedules") or [], [])
    incoming_rules = _merge_sync_rules(data.get("rules") or [], [])
    now = _now_ms()
    with _AutomationFileLock():
        state = _load_automation_state()
        sub_by_key = {_sync_ascii_lower(s.get("url")): s for s in state["subscriptions"]}
        for item in incoming_subs:
            key = _sync_ascii_lower(item["url"])
            cur = sub_by_key.get(key)
            if cur is None:
                if len(state["subscriptions"]) >= _SUBSCRIPTION_MAX_COUNT:
                    continue
                cur = _normalize_subscription({
                    "id": _new_short_id(),
                    "url": item["url"],
                    "title": item["title"],
                    "kind": item["kind"],
                    "saveDir": "",
                    "intervalMinutes": item["intervalMinutes"],
                    "enabled": item["enabled"],
                    "createdAt": item["createdAt"] or now,
                    "updatedAt": item["updatedAt"] or now,
                    "nextRunAt": 0,
                    "lastRunAt": 0,
                    "lastStatus": "",
                    "lastError": "",
                    "lastAdded": 0,
                    "seenUrls": [],
                })
                if cur["enabled"]:
                    cur["nextRunAt"] = max(now, cur["createdAt"]) + cur["intervalMinutes"] * 60000
                state["subscriptions"].append(cur)
                sub_by_key[key] = cur
            else:
                local_norm = _normalize_sync_subscription(cur)
                winner = _pick_sync_entry(local_norm, item, _sync_cmp_subscription)
                if winner is not item:
                    continue
                cur["url"] = item["url"]
                cur["title"] = item["title"]
                cur["kind"] = item["kind"]
                cur["intervalMinutes"] = item["intervalMinutes"]
                cur["enabled"] = item["enabled"]
                if item["createdAt"] > 0:
                    cur["createdAt"] = item["createdAt"]
                cur["updatedAt"] = max(_as_int(cur.get("updatedAt"), 0), item["updatedAt"])
                if not cur["enabled"]:
                    cur["nextRunAt"] = 0
                elif _as_int(cur.get("nextRunAt"), 0) <= 0:
                    cur["nextRunAt"] = now + cur["intervalMinutes"] * 60000
                else:
                    cur["nextRunAt"] = min(_as_int(cur.get("nextRunAt"), 0),
                                           now + cur["intervalMinutes"] * 60000)

        active_scheds = {}
        active_count = 0
        for s in state["schedules"]:
            if str(s.get("status") or "pending") in ("pending", "queued"):
                active_count += 1
                norm = _normalize_sync_schedule(s)
                if norm is not None:
                    active_scheds[_sync_schedule_key(norm)] = s
        for item in incoming_scheds:
            key = _sync_schedule_key(item)
            cur = active_scheds.get(key)
            if cur is None:
                if active_count >= _SCHEDULE_MAX_PENDING:
                    continue
                cur = _normalize_schedule({
                    "id": _new_short_id(),
                    "url": item["url"],
                    "title": item["title"],
                    "kind": item["kind"],
                    "saveDir": "",
                    "runAt": item["runAt"],
                    "createdAt": item["createdAt"] or now,
                    "updatedAt": item["updatedAt"] or now,
                    "cron": item["cron"],
                    "timezone": item["timezone"],
                    "status": "pending",
                    "taskId": "",
                    "error": "",
                })
                state["schedules"].append(cur)
                active_scheds[key] = cur
                active_count += 1
            else:
                local_norm = _normalize_sync_schedule(cur)
                winner = _pick_sync_entry(local_norm, item, _sync_cmp_schedule)
                if winner is not item:
                    continue
                cur["url"] = item["url"]
                cur["title"] = item["title"]
                cur["kind"] = item["kind"]
                cur["runAt"] = item["runAt"]
                if item["createdAt"] > 0:
                    cur["createdAt"] = item["createdAt"]
                cur["updatedAt"] = max(_as_int(cur.get("updatedAt"), 0), item["updatedAt"])
                cur["cron"] = item["cron"]
                cur["timezone"] = item["timezone"]
        _save_automation_state(state)
    merged_rules = _merge_sync_rules(_load_user_rules(), incoming_rules)
    save_user_rules(merged_rules)
    return {
        "subscriptions": _merge_sync_subscriptions(state["subscriptions"], []),
        "schedules": _merge_sync_schedules(
            [s for s in state["schedules"]
             if str(s.get("status") or "pending") in ("pending", "queued")], []),
        "rules": merged_rules,
    }


def clip_local(source, output_path="", start_sec=0, end_sec=None, split_chapters=False,
               chapters=None, save_dir="", title=""):
    """本地媒体裁剪/章节拆分（Android、Web、桌面共用）。返回 JSON 字符串。"""
    try:
        src = os.path.abspath(str(source or ""))
        if not os.path.isfile(src):
            raise Exception("源文件不存在")
        out_root = str(save_dir or "").strip() or os.path.dirname(src)
        os.makedirs(out_root, exist_ok=True)
        src_name = os.path.basename(src)
        if _truthy(split_chapters):
            out_dir, rel_dir, files, errors = _split_chapters_file(
                src, out_root, src_name, _normalize_task_chapters(chapters))
            return json.dumps({
                "ok": True, "kind": "directory", "path": out_dir, "filename": rel_dir,
                "outputFiles": files, "errors": errors, "count": len(files),
            }, ensure_ascii=False)
        start, end, requested = _normalize_clip_bounds(start_sec, end_sec)
        if not requested:
            start, end = 0.0, None
        if output_path:
            out = os.path.abspath(str(output_path))
            if os.path.isdir(out):
                out = os.path.join(out, _safe_name(title or os.path.splitext(src_name)[0], ".mp4"))
            rel_out = os.path.relpath(out, out_root).replace(os.sep, "/") if _is_under(out, out_root) else out
        else:
            out, rel_out = _make_clip_output_path(src, out_root, src_name, start, end)
        _clip_media_file(src, out, start, end)
        return json.dumps({
            "ok": True, "kind": "file", "path": out, "filename": rel_out,
            "outputFiles": [rel_out], "startSec": start, "endSec": end,
        }, ensure_ascii=False)
    except Exception as e:
        return json.dumps({"ok": False, "error": str(e)[:300]}, ensure_ascii=False)


def _is_under(path, root):
    try:
        base = os.path.realpath(root)
        target = os.path.realpath(path)
        return os.path.commonpath([base, target]) == base
    except Exception:
        return False




_AI_CONFIG_FILE = "vsp_ai.json"
_AI_DEFAULT_CONFIG = {
    "baseUrl": "https://api.openai.com/v1",
    "apiKey": "",
    "chatModel": "gpt-4o-mini",
    "transcribeModel": "whisper-1",
}
_ai_config_lock = threading.Lock()


class _AiError(Exception):
    def __init__(self, message, status=0):
        super().__init__(message)
        self.status = int(status or 0)


def _ai_config_file():
    return os.path.join(_internal_dir(), _AI_CONFIG_FILE)


def _ai_normalize_base_url(value):
    url = str(value or "").strip().rstrip("/")
    if not url:
        return _AI_DEFAULT_CONFIG["baseUrl"]
    parsed = urllib.parse.urlparse(url)
    if parsed.scheme not in ("http", "https") or not parsed.netloc:
        raise Exception("AI 服务地址必须以 http:// 或 https:// 开头")
    if url.endswith("/chat/completions"):
        url = url[:-len("/chat/completions")]
    return url[:512]


def _ai_read_config_raw():
    cfg = dict(_AI_DEFAULT_CONFIG)
    path = _ai_config_file()
    try:
        if os.path.isfile(path):
            with open(path, "r", encoding="utf-8") as f:
                data = json.load(f)
            if isinstance(data, dict):
                for k in cfg:
                    if data.get(k) is not None:
                        cfg[k] = str(data.get(k) or "")
    except Exception:
        pass
    return cfg


def _ai_mask_key(key):
    key = str(key or "")
    if not key:
        return ""
    if len(key) <= 8:
        return "•" * len(key)
    return key[:3] + "…" + key[-4:]


def _ai_public_config(cfg):
    base = (cfg.get("baseUrl") or _AI_DEFAULT_CONFIG["baseUrl"]).strip()
    key = cfg.get("apiKey") or ""
    host = ""
    try:
        host = (urllib.parse.urlparse(base).hostname or "").lower()
    except Exception:
        pass
    needs_key = host.endswith("openai.com") or host.endswith("openai.azure.com")
    return {
        "configured": bool(base) and (bool(key) or not needs_key),
        "hasKey": bool(key),
        "apiKeyMasked": _ai_mask_key(key),
        "baseUrl": base,
        "chatModel": cfg.get("chatModel") or _AI_DEFAULT_CONFIG["chatModel"],
        "transcribeModel": cfg.get("transcribeModel") or _AI_DEFAULT_CONFIG["transcribeModel"],
    }


def get_ai_config():
    """读取 AI 配置（API Key 只返回脱敏值）。返回 JSON 字符串。"""
    with _ai_config_lock:
        cfg = _ai_read_config_raw()
    return json.dumps(_ai_public_config(cfg), ensure_ascii=False)


def _ai_apply_config_dict(cfg, config):
    if not isinstance(cfg, dict):
        cfg = dict(_AI_DEFAULT_CONFIG)
    if not isinstance(config, dict):
        raise Exception("AI 配置格式不正确")
    if "baseUrl" in config:
        cfg["baseUrl"] = _ai_normalize_base_url(config.get("baseUrl"))
    if config.get("clearApiKey") or config.get("clear_key"):
        cfg["apiKey"] = ""
    else:
        incoming_key = config.get("apiKey")
        if incoming_key is None:
            incoming_key = config.get("api_key")
        if incoming_key is not None and str(incoming_key).strip():
            cfg["apiKey"] = str(incoming_key).strip()
    if "chatModel" in config:
        m = str(config.get("chatModel") or "").strip()[:120]
        cfg["chatModel"] = m or _AI_DEFAULT_CONFIG["chatModel"]
    if "transcribeModel" in config:
        m = str(config.get("transcribeModel") or "").strip()[:120]
        cfg["transcribeModel"] = m or _AI_DEFAULT_CONFIG["transcribeModel"]
    return cfg


def set_ai_config(config):
    """保存 AI 配置。apiKey 留空表示保留原 Key，clearApiKey=true 才清空。"""
    if isinstance(config, str):
        try:
            config = json.loads(config) if config.strip() else {}
        except Exception:
            raise Exception("AI 配置格式不正确")
    if not isinstance(config, dict):
        raise Exception("AI 配置格式不正确")
    with _ai_config_lock:
        cfg = _ai_apply_config_dict(_ai_read_config_raw(), config)
        path = _ai_config_file()
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(cfg, f, ensure_ascii=False, indent=2)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
        try:
            os.chmod(path, 0o600)
        except Exception:
            pass
    return json.dumps(_ai_public_config(cfg), ensure_ascii=False)


def _ai_ready_or_raise(cfg):
    base = (cfg.get("baseUrl") or "").strip()
    if not base:
        raise _AiError("请先在设置中配置 AI 服务地址和 API Key")
    host = ""
    try:
        host = (urllib.parse.urlparse(base).hostname or "").lower()
    except Exception:
        pass
    needs_key = host.endswith("openai.com") or host.endswith("openai.azure.com")
    if needs_key and not (cfg.get("apiKey") or "").strip():
        raise _AiError("请先在设置中配置 AI API Key 和服务地址")


def _ai_endpoint(cfg, path):
    base = str(cfg.get("baseUrl") or _AI_DEFAULT_CONFIG["baseUrl"]).strip().rstrip("/")
    return base + "/" + path.lstrip("/")


def _ai_http(method, url, body=None, headers=None, timeout=180):
    hdrs = {"User-Agent": UA, "Accept": "application/json, text/plain, */*"}
    if headers:
        hdrs.update(headers)
    req = urllib.request.Request(url, data=body, headers=hdrs, method=method)
    opener = None
    if _net_proxy[0]:
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({
            "http": _net_proxy[0], "https": _net_proxy[0]}))
    open_fn = opener.open if opener else urllib.request.urlopen
    try:
        with open_fn(req, timeout=timeout) as r:
            data = r.read()
            return data, dict(r.headers or {})
    except urllib.error.HTTPError as e:
        raw = b""
        try:
            raw = e.read()
        except Exception:
            pass
        detail = ""
        try:
            obj = json.loads(raw.decode("utf-8", "replace"))
            if isinstance(obj, dict):
                err = obj.get("error")
                if isinstance(err, dict):
                    detail = str(err.get("message") or err.get("code") or "")
                elif err:
                    detail = str(err)
                detail = detail or str(obj.get("message") or obj.get("detail") or "")
        except Exception:
            detail = raw.decode("utf-8", "replace").strip()[:300]
        status = int(getattr(e, "code", 0) or 0)
        if status in (401, 403):
            msg = "AI 服务认证失败，请检查 API Key"
        elif status == 404:
            msg = "AI 服务接口不存在，请检查服务地址是否包含 /v1"
        elif status == 429:
            msg = "AI 服务请求过于频繁或额度不足"
        elif status >= 500:
            msg = "AI 服务暂时不可用（%d）" % status
        else:
            msg = "AI 服务返回错误（%d）" % status
        if detail:
            msg += "：" + detail[:260]
        raise _AiError(msg, status)
    except urllib.error.URLError as e:
        reason = getattr(e, "reason", e)
        raise _AiError("无法连接 AI 服务：" + str(reason)[:200])
    except Exception as e:
        if isinstance(e, _AiError):
            raise
        raise _AiError("AI 服务请求失败：" + str(e)[:200])


def _ai_chat(cfg, messages, temperature=0.2, timeout=180):
    _ai_ready_or_raise(cfg)
    model = str(cfg.get("chatModel") or _AI_DEFAULT_CONFIG["chatModel"]).strip()
    if not model:
        raise _AiError("请先配置 AI 对话模型")
    headers = {"Content-Type": "application/json; charset=utf-8"}
    if (cfg.get("apiKey") or "").strip():
        headers["Authorization"] = "Bearer " + cfg["apiKey"].strip()
    body = json.dumps({
        "model": model,
        "messages": messages,
        "temperature": float(temperature),
        "stream": False,
    }, ensure_ascii=False).encode("utf-8")
    data, _ = _ai_http("POST", _ai_endpoint(cfg, "chat/completions"),
                       body=body, headers=headers, timeout=timeout)
    try:
        parsed = json.loads(data.decode("utf-8", "replace"))
    except Exception:
        raise _AiError("AI 服务返回了无法解析的内容")
    choices = parsed.get("choices") if isinstance(parsed, dict) else None
    if not choices:
        err = ""
        if isinstance(parsed, dict):
            eobj = parsed.get("error")
            err = str(eobj.get("message") if isinstance(eobj, dict) else (eobj or ""))
        raise _AiError("AI 服务没有返回结果" + ("：" + err[:200] if err else ""))
    first = choices[0] if isinstance(choices[0], dict) else {}
    message = first.get("message") if isinstance(first.get("message"), dict) else {}
    content = message.get("content")
    if content is None:
        content = first.get("text") or ""
    if isinstance(content, list):
        pieces = []
        for part in content:
            if isinstance(part, dict):
                pieces.append(str(part.get("text") or ""))
            elif isinstance(part, str):
                pieces.append(part)
        content = "".join(pieces)
    return str(content or "").strip()


def _ai_parse_timestamp(token):
    text = str(token or "").strip().replace(",", ".")
    m = re.match(r"^(?:(\d{1,3}):)?(\d{1,2}):(\d{1,2})(?:\.(\d{1,3}))?$", text)
    if not m:
        return None
    if m.group(1) is not None:
        h, mi, se, frac = int(m.group(1)), int(m.group(2)), int(m.group(3)), m.group(4) or "0"
    else:
        h, mi, se, frac = 0, int(m.group(2)), int(m.group(3)), m.group(4) or "0"
    ms = int((frac + "000")[:3])
    return h * 3600 + mi * 60 + se + ms / 1000.0


def parse_subtitle_cues(text):
    """解析 SRT / WebVTT 为 [{start,end,text}]，尽力兼容不规范字幕。"""
    raw = str(text or "").replace("\ufeff", "").replace("\r\n", "\n").replace("\r", "\n")
    cues = []

    def parse_block(block):
        lines = [ln.rstrip() for ln in block.strip("\n").split("\n") if ln.strip() != ""]
        if not lines:
            return None

        if lines[0].strip().upper().startswith(("NOTE", "STYLE", "REGION", "WEBVTT")):
            return None
        timing_index = -1
        for i, ln in enumerate(lines[:3]):
            if "-->" in ln:
                timing_index = i
                break
        if timing_index < 0:
            return None
        timing = lines[timing_index]
        left, right = timing.split("-->", 1)
        start = _ai_parse_timestamp(left.strip().split()[0] if left.strip() else "")
        end_token = right.strip().split()[0] if right.strip() else ""
        end = _ai_parse_timestamp(end_token)
        if start is None:
            return None
        if end is None or end <= start:
            end = start + 2.0
        body = "\n".join(lines[timing_index + 1:]).strip()
        body = re.sub(r"<[^>]+>", "", body)
        body = re.sub(r"\{\\[^}]+\}", "", body)
        body = _html.unescape(body).strip()
        if not body:
            return None
        return {"start": round(start, 3), "end": round(end, 3), "text": body}

    blocks = re.split(r"\n\s*\n", raw)
    for block in blocks:
        cue = parse_block(block)
        if cue:
            cues.append(cue)
    if not cues:

        lines = raw.split("\n")
        current = None
        for ln in lines:
            if "-->" in ln:
                if current:
                    cues.append(current)
                left, right = ln.split("-->", 1)
                start = _ai_parse_timestamp(left.strip().split()[0] if left.strip() else "")
                end = _ai_parse_timestamp(right.strip().split()[0] if right.strip() else "")
                current = {"start": start if start is not None else 0.0,
                           "end": end if end is not None else (start or 0.0) + 2.0,
                           "text": ""}
            elif current is not None:
                stripped = ln.strip()
                if not stripped:
                    continue
                if re.match(r"^\d+$", stripped) and not current["text"]:
                    continue
                txt = re.sub(r"<[^>]+>", "", _html.unescape(stripped)).strip()
                if txt:
                    current["text"] = (current["text"] + "\n" + txt).strip() if current["text"] else txt
        if current:
            cues.append(current)
    cleaned = []
    for cue in cues:
        start = max(0.0, float(cue.get("start") or 0))
        end = max(start + 0.2, float(cue.get("end") or start + 2))
        text_value = str(cue.get("text") or "").strip()
        if text_value:
            cleaned.append({"start": round(start, 3), "end": round(end, 3), "text": text_value})
    return cleaned


def format_subtitle_cues(cues):
    lines = []
    for i, cue in enumerate(cues or [], 1):
        start = max(0.0, float(cue.get("start") or 0))
        end = max(start + 0.05, float(cue.get("end") or start + 1))
        text_value = str(cue.get("text") or "").strip() or "…"
        lines.extend([str(i), "%s --> %s" % (_srt_timestamp(start), _srt_timestamp(end)),
                      text_value, ""])
    return "\n".join(lines).rstrip() + ("\n" if lines else "")


def _text_to_cues(text, language=""):
    """把没有时间戳的纯文本切成近似时间轴的字幕。"""
    raw = str(text or "").strip()
    if not raw:
        return []
    parts = []
    for para in re.split(r"\n+", raw):
        para = para.strip()
        if not para:
            continue

        pieces = re.split(r"(?<=[。！？!?；;])\s*|(?<=[.!?])\s+", para)
        for piece in pieces:
            piece = piece.strip()
            if not piece:
                continue
            if len(piece) <= 48:
                parts.append(piece)
            else:
                for i in range(0, len(piece), 42):
                    parts.append(piece[i:i + 42].strip())
    if not parts:
        parts = [raw]
    cues = []
    cursor = 0.0
    for part in parts:
        cjk = len(re.findall(r"[\u3400-\u9fff]", part))
        weight = cjk * 0.22 + max(0, len(part) - cjk) * 0.075
        duration = max(1.6, min(9.0, round(weight, 2)))
        cues.append({"start": round(cursor, 3), "end": round(cursor + duration, 3), "text": part})
        cursor += duration + 0.08
    return cues


def _ai_decode_text(raw):
    if raw.startswith((b"\xff\xfe", b"\xfe\xff")):
        try:
            return raw.decode("utf-16")
        except Exception:
            pass
    for enc in ("utf-8-sig", "gb18030"):
        try:
            return raw.decode(enc)
        except Exception:
            continue
    return raw.decode("utf-8", "replace")


def _ai_read_text_source(path):
    with open(path, "rb") as f:
        return _ai_decode_text(f.read())


def _ai_media_exts():
    return set(VIDEO_AUDIO_EXTS) | {
        ".mp3", ".m4a", ".aac", ".opus", ".flac", ".wav", ".ogg", ".m4b", ".aiff",
        ".mp4", ".webm", ".mkv", ".mov", ".m4v", ".ts", ".flv", ".wmv"}


def _ai_fetch_url_text(url):
    req = urllib.request.Request(url, headers=_headers_for(url))
    with urllib.request.urlopen(req, timeout=45) as r:
        return _ai_decode_text(r.read())


def _ai_download_remote_media(url, tmpdir):
    """把远端页面/直链的媒体下载到临时目录，返回本地路径。"""
    url = str(url or "").strip()
    if not url:
        raise _AiError("缺少媒体地址")
    direct = url
    if not url.lower().split("?", 1)[0].endswith(tuple(VIDEO_AUDIO_EXTS)):

        try:
            outtmpl = os.path.join(tmpdir, "source.%(ext)s")
            opts = _ydl_opts(url, noplaylist=True, skip_download=False,
                             format="bestaudio[ext=m4a]/bestaudio/best",
                             outtmpl=outtmpl, quiet=True, no_warnings=True, noprogress=True,
                             concurrent_fragment_downloads=6)
            with yt_dlp.YoutubeDL(opts) as ydl:
                ydl.download([url])
            files = [os.path.join(tmpdir, f) for f in os.listdir(tmpdir)]
            picked = pick_media(files)
            if picked:
                return picked
        except Exception:
            pass
        try:
            parsed = json.loads(parse(url))
        except Exception as exc:
            raise _AiError("无法读取媒体：" + str(exc)[:180])
        candidates = []
        for key in ("audios", "videos"):
            for f in parsed.get(key) or []:
                if f.get("url") and not str(f.get("formatId") or "").startswith(("img:", "thumb")):
                    candidates.append(f["url"])
        if not candidates:
            raise _AiError("该链接没有可提取的音频/视频")
        direct = candidates[0]
    try:
        parsed_path = (urllib.parse.urlparse(direct).path or "").lower()
        ext = os.path.splitext(parsed_path)[1].lower()
        if ext not in _ai_media_exts():
            ext = ".mp4"
        dest = os.path.join(tmpdir, "source" + ext)
        _http_stream(direct, dest, -1, headers=_play_headers(url))
        return dest
    except Exception as exc:
        raise _AiError("下载媒体失败：" + str(exc)[:180])


def _ai_resolve_media_source(payload, tmpdir):
    payload = payload if isinstance(payload, dict) else {}
    for key in ("path", "mediaPath", "source", "file", "mediaUrl"):
        cand = str(payload.get(key) or "").strip()
        if not cand:
            continue
        if cand.lower().startswith(("http://", "https://")):
            return _ai_download_remote_media(cand, tmpdir)
        if os.path.isfile(cand):
            return os.path.abspath(cand)
    url = str(payload.get("url") or payload.get("pageUrl") or "").strip()
    if url:
        if url.lower().startswith(("http://", "https://")):
            return _ai_download_remote_media(url, tmpdir)
        if os.path.isfile(url):
            return os.path.abspath(url)
    raise _AiError("找不到可用的媒体文件或链接")


def _ai_extract_audio_for_upload(source, tmpdir):
    """准备不超过 25MB 的上传音频；视频/大文件用 ffmpeg 压成 16k 单声道 mp3。"""
    src = os.path.abspath(source)
    ext = os.path.splitext(src)[1].lower()
    size = os.path.getsize(src)
    limit = 24 * 1024 * 1024
    audio_exts = (".mp3", ".m4a", ".aac", ".opus", ".flac", ".wav", ".ogg", ".m4b", ".aiff")
    if ext in audio_exts and size <= limit:
        return src
    out = os.path.join(tmpdir, "ai-audio.mp3")
    if _ffmpeg_exe():
        ok, err = _run_ffmpeg(["-y", "-i", src, "-vn", "-ac", "1", "-ar", "16000",
                               "-b:a", "32k", out], timeout=1800)
        if not ok or not os.path.isfile(out) or os.path.getsize(out) == 0:
            raise _AiError("提取音频失败：" + (err or "ffmpeg 执行失败"))
    else:
        alt = os.path.join(tmpdir, "ai-audio.m4a")
        ok = False
        ctx = _android_context_or_platform()
        if ctx is not None:
            try:
                from java import jclass
                media_util = jclass("com.vsp.app.MediaUtil")
                ok = bool(media_util.extractAudio(ctx, src, alt))
            except Exception:
                ok = False
        if not ok and size <= limit:
            return src
        if not ok or not os.path.isfile(alt) or os.path.getsize(alt) == 0:
            raise _AiError("未找到 ffmpeg，无法从视频中提取音频用于转写")
        out = alt
    if os.path.getsize(out) > limit:
        raise _AiError("音频超过 25MB，请尝试裁剪较短片段后再转写")
    return out


def _ai_multipart(fields, file_field, filename, content_type, file_bytes):
    boundary = "----VSPAI" + os.urandom(12).hex()
    chunks = []
    for key, value in (fields or {}).items():
        if value is None or value == "":
            continue
        chunks.append(("--%s\r\n" % boundary).encode("utf-8"))
        chunks.append(('Content-Disposition: form-data; name="%s"\r\n\r\n' % key).encode("utf-8"))
        chunks.append(str(value).encode("utf-8"))
        chunks.append(b"\r\n")
    chunks.append(("--%s\r\n" % boundary).encode("utf-8"))
    safe_name = re.sub(r'["\r\n]', "_", str(filename or "audio.mp3"))
    chunks.append(('Content-Disposition: form-data; name="%s"; filename="%s"\r\n' %
                   (file_field, safe_name)).encode("utf-8"))
    chunks.append(("Content-Type: %s\r\n\r\n" % content_type).encode("utf-8"))
    chunks.append(file_bytes)
    chunks.append(b"\r\n")
    chunks.append(("--%s--\r\n" % boundary).encode("utf-8"))
    return b"".join(chunks), "multipart/form-data; boundary=" + boundary


def _ai_transcribe_core(payload, tmpdir):
    cfg = _ai_read_config_raw()
    _ai_ready_or_raise(cfg)
    request_id = _ai_normalize_request_id((payload or {}).get("requestId") or (payload or {}).get("request_id"))
    _ai_check_cancel(request_id)
    source = _ai_resolve_media_source(payload, tmpdir)
    _ai_check_cancel(request_id)
    audio_path = _ai_extract_audio_for_upload(source, tmpdir)
    _ai_check_cancel(request_id)
    with open(audio_path, "rb") as f:
        audio_bytes = f.read()
    ext = os.path.splitext(audio_path)[1].lower()
    mime = {".mp3": "audio/mpeg", ".m4a": "audio/mp4", ".mp4": "video/mp4",
            ".wav": "audio/wav", ".ogg": "audio/ogg", ".opus": "audio/ogg",
            ".webm": "audio/webm", ".flac": "audio/flac"}.get(ext, "application/octet-stream")
    model = str(cfg.get("transcribeModel") or _AI_DEFAULT_CONFIG["transcribeModel"]).strip()
    headers = {"Accept": "application/json, text/plain, */*"}
    if (cfg.get("apiKey") or "").strip():
        headers["Authorization"] = "Bearer " + cfg["apiKey"].strip()
    url = _ai_endpoint(cfg, "audio/transcriptions")
    language = str(payload.get("language") or "").strip()
    prompt = str(payload.get("prompt") or "").strip()
    fields = {"model": model, "response_format": "srt"}
    if language:
        fields["language"] = language
    if prompt:
        fields["prompt"] = prompt[:600]
    body, ctype = _ai_multipart(fields, "file",
                                os.path.basename(audio_path), mime, audio_bytes)
    headers["Content-Type"] = ctype
    response_text = ""
    try:
        _ai_check_cancel(request_id)
        raw, _ = _ai_http("POST", url, body=body, headers=headers, timeout=3600)
        _ai_check_cancel(request_id)
        response_text = raw.decode("utf-8-sig", "replace")
    except _AiError as first_err:
        if first_err.status not in (400, 415, 422):
            raise
        _ai_check_cancel(request_id)
        fields["response_format"] = "json"
        body, ctype = _ai_multipart(fields, "file",
                                    os.path.basename(audio_path), mime, audio_bytes)
        headers["Content-Type"] = ctype
        raw, _ = _ai_http("POST", url, body=body, headers=headers, timeout=3600)
        _ai_check_cancel(request_id)
        response_text = raw.decode("utf-8-sig", "replace")
    cues = []
    stripped = response_text.strip()
    if stripped.startswith("{"):
        try:
            parsed = json.loads(stripped)
        except Exception:
            parsed = None
        if isinstance(parsed, dict):
            if isinstance(parsed.get("segments"), list):
                for seg in parsed["segments"]:
                    try:
                        text_value = str(seg.get("text") or "").strip()
                        if not text_value:
                            continue
                        cues.append({"start": round(float(seg.get("start") or 0), 3),
                                     "end": round(float(seg.get("end") or (float(seg.get("start") or 0) + 2)), 3),
                                     "text": text_value})
                    except Exception:
                        continue
            plain = str(parsed.get("srt") or parsed.get("text") or "").strip()
            if not cues and plain:
                parsed_cues = parse_subtitle_cues(plain) if "-->" in plain else []
                cues = parsed_cues or _text_to_cues(plain, language)
    if not cues:
        cues = parse_subtitle_cues(response_text)
    if not cues:
        plain = stripped.strip()
        if not plain:
            raise _AiError("AI 转写没有返回字幕内容")
        cues = _text_to_cues(plain, language)
    srt = format_subtitle_cues(cues)
    return {"srt": srt, "cues": cues, "language": language, "model": model}


def _ai_save_artifact(payload, content, suffix, default_stem=""):
    """按 outputPath / outputDir 保存 AI 结果，返回 (绝对路径, 相对文件名)。"""
    payload = payload if isinstance(payload, dict) else {}
    output_path = str(payload.get("outputPath") or "").strip()
    output_dir = str(payload.get("outputDir") or payload.get("saveDir") or "").strip()
    if not output_path and not output_dir:
        if not _truthy(payload.get("save")):
            return "", ""
        source = str(payload.get("path") or payload.get("mediaPath") or "").strip()
        if source and os.path.isfile(source):
            output_dir = os.path.dirname(os.path.abspath(source))
            default_stem = default_stem or os.path.splitext(os.path.basename(source))[0]
        else:
            output_dir = get_download_dir()
    title = str(payload.get("title") or default_stem or "video").strip()
    stem = _clean_segment(title, 80) or "video"
    if output_path:
        path = os.path.abspath(output_path)
        os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
        out_dir = os.path.dirname(path)
    else:
        os.makedirs(output_dir, exist_ok=True)
        name = _clean_segment(stem + suffix, 120, suffix) or ("video" + suffix)
        if not name.lower().endswith(suffix.lower()):
            name += suffix
        path = _unique_fs_path(os.path.join(output_dir, name))
        out_dir = output_dir
    tmp = path + ".%d.tmp" % os.getpid()
    with open(tmp, "w", encoding="utf-8") as f:
        f.write(content)
    os.replace(tmp, path)
    try:
        rel = os.path.relpath(path, out_dir).replace(os.sep, "/")
    except Exception:
        rel = os.path.basename(path)
    return path, rel


def _ai_transcribe_operation(payload, tmpdir):
    result = _ai_transcribe_core(payload, tmpdir)
    request_id = _ai_normalize_request_id(payload.get("requestId") or payload.get("request_id"))
    _ai_check_cancel(request_id)
    suffix = ".ai.srt"
    saved_path, saved_name = _ai_save_artifact(
        payload, result["srt"], suffix,
        default_stem=os.path.splitext(os.path.basename(str(payload.get("path") or "")))[0])
    out = {
        "ok": True, "action": "transcribe", "srt": result["srt"],
        "cues": len(result["cues"]), "language": result.get("language", ""),
        "model": result.get("model", ""), "savedPath": saved_path,
        "filename": saved_name,
    }
    if request_id:
        out["requestId"] = request_id
    return out


def _ai_read_subtitle_payload(payload, tmpdir=None):
    payload = payload if isinstance(payload, dict) else {}
    for key in ("srt", "subtitle", "subtitleText", "text"):
        value = payload.get(key)
        if isinstance(value, str) and value.strip():
            return value
    for key in ("subtitlePath", "subtitleFile"):
        cand = str(payload.get(key) or "").strip()
        if cand and os.path.isfile(cand):
            return _ai_read_text_source(cand)
    for key in ("subtitleUrl", "subtitle_url"):
        cand = str(payload.get(key) or "").strip()
        if cand.lower().startswith(("http://", "https://")):
            return _ai_fetch_url_text(cand)
    cand = str(payload.get("path") or "").strip()
    if cand and os.path.isfile(cand):
        ext = os.path.splitext(cand)[1].lower()
        if ext in (".srt", ".vtt", ".ass", ".ssa", ".txt", ".lrc"):
            return _ai_read_text_source(cand)
    url = str(payload.get("url") or "").strip()
    if url.lower().split("?", 1)[0].endswith((".srt", ".vtt")):
        return _ai_fetch_url_text(url)
    return ""


def _strip_code_fence(text):
    raw = str(text or "").strip()
    if raw.startswith("```"):
        raw = re.sub(r"^```[a-zA-Z0-9_-]*\s*", "", raw)
        raw = re.sub(r"\s*```\s*$", "", raw).strip()
    return raw


def _extract_json_value(text, expected_type):
    raw = _strip_code_fence(text)
    try:
        value = json.loads(raw)
        if isinstance(value, expected_type):
            return value
    except Exception:
        pass
    if expected_type is list:
        start, end = raw.find("["), raw.rfind("]")
    else:
        start, end = raw.find("{"), raw.rfind("}")
    if start >= 0 and end > start:
        try:
            value = json.loads(raw[start:end + 1])
            if isinstance(value, expected_type):
                return value
        except Exception:
            pass
    return None


_AI_CACHE_FILE = "vsp_ai_cache.json"
_AI_CACHE_MAX = 64
_ai_cache_lock = threading.Lock()
_ai_cancel_lock = threading.Lock()
_ai_cancelled = []
_ai_active_ids = set()


class _AiCancelled(_AiError):
    pass


def _ai_hash_text(text):
    try:
        return hashlib.sha256(str(text or "").encode("utf-8")).hexdigest()
    except Exception:
        return ""


def _ai_cache_key(cfg, action, content, options=None):
    payload = {
        "action": str(action or ""),
        "baseUrl": str((cfg or {}).get("baseUrl") or "").strip().rstrip("/").lower(),
        "model": str((cfg or {}).get("chatModel") or "").strip(),
        "content": _ai_hash_text(content),
        "options": options or {},
    }
    raw = json.dumps(payload, ensure_ascii=False, sort_keys=True)
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


def _ai_cache_path():
    try:
        return os.path.join(_internal_dir(), _AI_CACHE_FILE)
    except Exception:
        return ""


def _ai_cache_load():
    path = _ai_cache_path()
    if not path:
        return {}
    try:
        if not os.path.isfile(path):
            return {}
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
        entries = data.get("entries") if isinstance(data, dict) else None
        if isinstance(entries, dict):
            return entries
    except Exception:
        pass
    return {}


def _ai_cache_save(entries):
    path = _ai_cache_path()
    if not path:
        return
    try:
        os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
        if isinstance(entries, dict) and len(entries) > _AI_CACHE_MAX:
            ordered = sorted(entries.items(), key=lambda kv: int(
                (kv[1] or {}).get("createdAt") or 0))
            entries = dict(ordered[-_AI_CACHE_MAX:])
        tmp = path + ".%d.tmp" % os.getpid()
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump({"version": 1, "entries": entries}, f, ensure_ascii=False)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
        try:
            os.chmod(path, 0o600)
        except Exception:
            pass
    except Exception:
        pass


def _ai_cache_get(key):
    if not key:
        return None
    with _ai_cache_lock:
        item = _ai_cache_load().get(key)
        if isinstance(item, dict) and isinstance(item.get("result"), dict):
            try:
                return json.loads(json.dumps(item["result"], ensure_ascii=False))
            except Exception:
                return dict(item["result"])
    return None


def _ai_cache_put(key, result):
    if not key or not isinstance(result, dict):
        return
    with _ai_cache_lock:
        entries = _ai_cache_load()
        entries[key] = {"createdAt": int(time.time() * 1000), "result": result}
        _ai_cache_save(entries)


def clear_ai_cache(entry_key=""):
    """清空全部 AI 缓存（或只清指定缓存键）；同时清理分段断点。"""
    target_key = str(entry_key or "").strip()
    with _ai_cache_lock:
        try:
            path = _ai_cache_path()
            if target_key:
                entries = _ai_cache_load()
                if target_key in entries:
                    entries.pop(target_key, None)
                    _ai_cache_save(entries)
            elif path and os.path.isfile(path):
                os.remove(path)
        except Exception:
            pass
        if not target_key:

            try:
                base = _internal_dir()
                for name in os.listdir(base):
                    if name.startswith("vsp_ai_cp_") and name.endswith(".json"):
                        try:
                            os.remove(os.path.join(base, name))
                        except Exception:
                            pass
            except Exception:
                pass
    return True


def clear_ai_cache_key(entry_key):
    return clear_ai_cache(entry_key)


def get_ai_cache_stats():
    """AI 缓存统计：条目数、占用空间、每条摘要与创建时间。返回 JSON 字符串。"""
    path = _ai_cache_path()
    entries = _ai_cache_load()
    items = []
    total_bytes = 0
    for key, item in entries.items():
        if not isinstance(item, dict):
            continue
        result = item.get("result") if isinstance(item.get("result"), dict) else {}
        raw = json.dumps(item, ensure_ascii=False)
        size = len(raw.encode("utf-8"))
        total_bytes += size
        action = str(result.get("action") or "")
        if not action:
            if "summary" in result:
                action = "summarize"
            elif "srt" in result:
                action = "translate"
        summary = str(result.get("summary") or "")
        if not summary and result.get("srt"):
            summary = "%d 条字幕" % len(parse_subtitle_cues(str(result.get("srt") or "")))
        items.append({
            "key": str(key),
            "action": action,
            "summary": summary[:120],
            "createdAt": _as_int(item.get("createdAt"), 0),
            "bytes": size,
        })
    try:
        file_bytes = os.path.getsize(path) if path and os.path.isfile(path) else 0
    except Exception:
        file_bytes = 0
    items.sort(key=lambda x: x.get("createdAt") or 0, reverse=True)
    return json.dumps({
        "count": len(entries),
        "bytes": file_bytes or total_bytes,
        "entryBytes": total_bytes,
        "maxEntries": _AI_CACHE_MAX,
        "file": path or "",
        "entries": items[:100],
    }, ensure_ascii=False)


_AI_PROGRESS = {}
_AI_PROGRESS_LOCK = threading.Lock()


def _ai_progress_update(request_id, phase="", current=0, total=0, message="",
                        eta_seconds=None, active=True, **extra):
    """记录 AI 任务进度，供界面轮询显示进度 / 预计剩余时间。"""
    rid = _ai_normalize_request_id(request_id)
    if not rid:
        return
    try:
        cur = max(0, int(current or 0))
        tot = max(0, int(total or 0))
        pct = int(max(0, min(100, round(cur * 100.0 / tot)))) if tot else 0
    except Exception:
        cur, tot, pct = 0, 0, 0
    data = {
        "requestId": rid,
        "active": bool(active),
        "phase": str(phase or ""),
        "current": cur,
        "total": tot,
        "percent": pct,
        "message": str(message or ""),
        "updatedAt": int(time.time() * 1000),
    }
    if eta_seconds is not None:
        try:
            data["etaSeconds"] = max(0, int(round(float(eta_seconds))))
        except Exception:
            pass
    data.update(extra)
    with _AI_PROGRESS_LOCK:
        _AI_PROGRESS[rid] = data
        if len(_AI_PROGRESS) > 64:
            for old in sorted(_AI_PROGRESS, key=lambda k: _AI_PROGRESS[k].get("updatedAt") or 0)[:-64]:
                _AI_PROGRESS.pop(old, None)


def get_ai_progress(request_id=""):
    """读取 AI 任务进度；不传 request_id 时返回最近更新的那条。"""
    rid = _ai_normalize_request_id(request_id)
    with _AI_PROGRESS_LOCK:
        if rid:
            item = _AI_PROGRESS.get(rid)
        elif _AI_PROGRESS:
            last_key = max(_AI_PROGRESS, key=lambda k: _AI_PROGRESS[k].get("updatedAt") or 0)
            item = _AI_PROGRESS.get(last_key)
        else:
            item = None
        if not item:
            return json.dumps({}, ensure_ascii=False)
        return json.dumps(dict(item), ensure_ascii=False)


def _ai_checkpoint_path(key):
    name = re.sub(r"[^0-9a-zA-Z_-]+", "", str(key or ""))[:40]
    if not name:
        return ""
    try:
        return os.path.join(_internal_dir(), "vsp_ai_cp_" + name + ".json")
    except Exception:
        return ""


def _ai_checkpoint_load(key):
    path = _ai_checkpoint_path(key)
    if not path or not os.path.isfile(path):
        return None
    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
        if isinstance(data, dict) and str(data.get("key") or "") == str(key):
            return data
    except Exception:
        pass
    return None


def _ai_checkpoint_save(key, data):
    path = _ai_checkpoint_path(key)
    if not path or not isinstance(data, dict):
        return
    try:
        os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
        body = dict(data)
        body["key"] = str(key)
        body["updatedAt"] = int(time.time() * 1000)
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(body, f, ensure_ascii=False)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    except Exception:
        pass


def _ai_checkpoint_clear(key):
    path = _ai_checkpoint_path(key)
    try:
        if path and os.path.exists(path):
            os.remove(path)
    except Exception:
        pass


def _ai_normalize_request_id(value):
    return str(value or "").strip()[:120]


def _ai_begin_request(request_id):
    rid = _ai_normalize_request_id(request_id)
    if rid:
        with _ai_cancel_lock:
            _ai_active_ids.add(rid)
    return rid


def _ai_end_request(request_id):
    rid = _ai_normalize_request_id(request_id)
    if not rid:
        return
    with _ai_cancel_lock:
        _ai_active_ids.discard(rid)
        try:
            _ai_cancelled.remove(rid)
        except ValueError:
            pass


def cancel_ai_operation(request_id=""):
    rid = _ai_normalize_request_id(request_id)
    with _ai_cancel_lock:
        targets = [rid] if rid else list(_ai_active_ids)
        for target in targets:
            if target and target not in _ai_cancelled:
                _ai_cancelled.append(target)
        if len(_ai_cancelled) > 128:
            del _ai_cancelled[:len(_ai_cancelled) - 128]
    return "ok"


def _ai_check_cancel(request_id):
    rid = _ai_normalize_request_id(request_id)
    if not rid:
        return
    with _ai_cancel_lock:
        cancelled = rid in _ai_cancelled
    if cancelled:
        raise _AiCancelled("已取消")


def _language_label(code):
    c = str(code or "").strip().lower().replace("_", "-")
    mapping = {
        "zh": "简体中文", "zh-cn": "简体中文", "zh-hans": "简体中文",
        "zh-tw": "繁體中文", "zh-hant": "繁體中文", "zh-hk": "繁體中文",
        "en": "English", "en-us": "English", "en-gb": "English",
        "ja": "日本語", "ja-jp": "日本語", "ko": "한국어", "ko-kr": "한국어",
        "fr": "Français", "de": "Deutsch", "es": "Español", "ru": "Русский",
    }
    return mapping.get(c, str(code or "简体中文").strip() or "简体中文")


def _ai_bilingual_join(original, translated, order="original"):
    orig = str(original or "").strip()
    trans = str(translated or "").strip()
    if not trans:
        return orig
    if str(order or "original").strip().lower() in (
            "translation", "translation_first", "target", "target_first", "translated"):
        return (trans + "\n" + orig).strip()
    return (orig + "\n" + trans).strip()


def _ai_translate_operation(payload, tmpdir=None):
    payload = payload if isinstance(payload, dict) else {}
    cfg = _ai_read_config_raw()
    _ai_ready_or_raise(cfg)
    request_id = _ai_normalize_request_id(payload.get("requestId") or payload.get("request_id"))
    _ai_check_cancel(request_id)
    subtitle_text = _ai_read_subtitle_payload(payload, tmpdir)
    if not subtitle_text.strip():
        raise _AiError("请先提供需要翻译的字幕内容（SRT）")
    cues = parse_subtitle_cues(subtitle_text)
    if not cues:
        raise _AiError("字幕内容不是有效的 SRT/VTT 格式")
    target = str(payload.get("targetLang") or payload.get("target_lang") or
                 payload.get("lang") or "zh-CN").strip() or "zh-CN"
    target_label = _language_label(target)
    source_hint = str(payload.get("sourceLang") or "").strip()
    bilingual = _truthy(payload.get("bilingual"))
    raw_order = str(payload.get("bilingualOrder") or payload.get("bilingual_order")
                    or "original").strip().lower()
    bilingual_order = ("translation" if raw_order in (
        "translation", "translation_first", "translation-first", "target",
        "target_first", "target-first", "translated") else "original")
    retry_failed_only = _truthy(payload.get("retryFailedOnly")
                                or payload.get("retry_failed_only"))
    force_regenerate = _truthy(payload.get("forceRegenerate")
                               or payload.get("force_regenerate")
                               or payload.get("noCache"))
    safe_lang = re.sub(r"[^0-9A-Za-z_-]+", "", target) or "translated"
    suffix = ".ai.bilingual.srt" if bilingual else (".ai.%s.srt" % safe_lang)
    default_stem = os.path.splitext(os.path.basename(str(payload.get("path") or "")))[0]
    cache_key = _ai_cache_key(cfg, "translate", subtitle_text, {
        "target": target,
        "sourceHint": source_hint,
        "bilingual": bilingual,
        "bilingualOrder": bilingual_order,
    })
    if force_regenerate:
        clear_ai_cache(cache_key)
        _ai_checkpoint_clear(cache_key)
        retry_failed_only = False
    cached = None if force_regenerate else _ai_cache_get(cache_key)
    if cached and cached.get("srt"):
        srt = cached["srt"]
        saved_path, saved_name = _ai_save_artifact(payload, srt, suffix,
                                                   default_stem=default_stem)
        result = {
            "ok": True, "action": "translate", "srt": srt,
            "cues": int(cached.get("cues") or len(cues)),
            "targetLang": target, "targetLabel": target_label,
            "bilingual": bilingual, "bilingualOrder": bilingual_order,
            "savedPath": saved_path, "filename": saved_name, "cached": True,
        }
        if request_id:
            result["requestId"] = request_id
        _ai_progress_update(request_id, "translate", len(cues), len(cues),
                            "翻译完成（命中缓存）", eta_seconds=0, active=False)
        return result

    checkpoint = _ai_checkpoint_load(cache_key)
    translations = {}
    if checkpoint and checkpoint.get("action") == "translate":
        raw_map = checkpoint.get("translations")
        if isinstance(raw_map, dict):
            for k, v in raw_map.items():
                try:
                    idx = int(k)
                except Exception:
                    continue
                if 0 <= idx < len(cues):
                    translations[idx] = str(v if v is not None else "")
    elif retry_failed_only:
        result = {
            "ok": False, "action": "translate",
            "error": "没有可重试的失败分段，请重新开始翻译",
            "retryFailedOnly": True, "resumable": False,
        }
        if request_id:
            result["requestId"] = request_id
        return result

    total_cues = len(cues)
    batch_size = 28
    total_batches = (total_cues + batch_size - 1) // batch_size
    system_prompt = (
        "你是专业字幕翻译。请把用户提供的字幕条目翻译成%s（%s）。"
        "保持口语自然、忠实原意；只输出 JSON 数组，格式为 "
        "[{\"i\": 条目编号, \"text\": \"译文\"}]，不能遗漏或增加条目，不要输出解释。" %
        (target_label, target))
    started_at = time.time()
    attempted_batches = 0
    batch_errors = {}
    for batch_idx, offset in enumerate(range(0, total_cues, batch_size)):
        idxs = list(range(offset, min(offset + batch_size, total_cues)))
        missing = [i for i in idxs if i not in translations]
        if not missing:
            continue
        _ai_check_cancel(request_id)
        done_cues = sum(1 for i in range(total_cues) if i in translations)
        if attempted_batches > 0:
            elapsed = max(0.001, time.time() - started_at)
            eta = elapsed / attempted_batches * max(0, total_batches - batch_idx)
        else:
            eta = 0
        _ai_progress_update(
            request_id, "translate", done_cues, total_cues,
            "正在翻译第 %d/%d 批（%d/%d 条）" % (
                batch_idx + 1, total_batches, done_cues, total_cues),
            eta_seconds=eta, batch=batch_idx + 1, totalBatches=total_batches)
        items = [{"i": i, "text": cues[i]["text"]} for i in missing]
        user_prompt = json.dumps(items, ensure_ascii=False)
        if source_hint:
            user_prompt = "源语言：%s\n%s" % (source_hint, user_prompt)
        try:
            reply = _ai_chat(cfg, [
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": user_prompt},
            ], temperature=0.1, timeout=240)
            _ai_check_cancel(request_id)
            parsed = _extract_json_value(reply, list)
            batch_map = {}
            if isinstance(parsed, list):
                for pos, item in enumerate(parsed):
                    if isinstance(item, dict):
                        idx = item.get("i", item.get("id", item.get("index", pos)))
                        txt = item.get("text", item.get("translation", item.get("t")))
                        try:
                            idx = int(idx)
                        except Exception:
                            idx = offset + pos
                        if txt is not None:
                            batch_map[idx] = str(txt).strip()
                    elif isinstance(item, str):
                        batch_map[offset + pos] = item.strip()
            if not batch_map:

                raw_lines = [ln.strip() for ln in _strip_code_fence(reply).splitlines()
                             if ln.strip()]
                for pos, ln in enumerate(raw_lines[:len(missing)]):
                    ln = re.sub(r"^\s*\d+\s*[\.\):：\-]\s*", "", ln)
                    batch_map[idxs[pos]] = ln
            if not batch_map:
                raise _AiError("AI 翻译结果格式不正确，请重试")
            batch_values = {}
            for pos, i in enumerate(missing):
                trans = batch_map.get(i)
                if trans is None:
                    trans = batch_map.get(pos, batch_map.get(offset + pos))
                batch_values[i] = str(trans or "").strip()
            available = next((v for v in batch_values.values() if v), "")
            for i in missing:
                translations[i] = batch_values.get(i) or available or ""
            attempted_batches += 1
            batch_errors.pop(batch_idx, None)
            _ai_checkpoint_save(cache_key, {
                "action": "translate",
                "translations": {str(k): v for k, v in sorted(translations.items())},
                "failed": [], "totalCues": total_cues,
            })
        except _AiCancelled:
            _ai_checkpoint_clear(cache_key)
            raise
        except Exception as exc:
            attempted_batches += 1
            batch_errors[batch_idx] = {
                "batch": batch_idx + 1,
                "startCue": idxs[0],
                "endCue": idxs[-1],
                "start": cues[idxs[0]]["start"],
                "end": cues[idxs[-1]]["end"],
                "error": str(exc)[:200],
            }

    failed_list = []
    for batch_idx, offset in enumerate(range(0, total_cues, batch_size)):
        idxs = list(range(offset, min(offset + batch_size, total_cues)))
        if any(i not in translations for i in idxs):
            info = batch_errors.get(batch_idx) or {
                "batch": batch_idx + 1,
                "startCue": idxs[0], "endCue": idxs[-1],
                "start": cues[idxs[0]]["start"], "end": cues[idxs[-1]]["end"],
                "error": "未返回翻译结果",
            }
            failed_list.append(info)

    if failed_list:
        _ai_checkpoint_save(cache_key, {
            "action": "translate",
            "translations": {str(k): v for k, v in sorted(translations.items())},
            "failed": failed_list, "totalCues": total_cues,
        })
        partial_cues = []
        for i, cue in enumerate(cues):
            if i in translations:
                if bilingual:
                    text_value = _ai_bilingual_join(cue["text"], translations[i], bilingual_order)
                else:
                    text_value = translations[i] or cue["text"]
            else:
                text_value = cue["text"]
            partial_cues.append({"start": cue["start"], "end": cue["end"],
                                 "text": text_value})
        partial_srt = format_subtitle_cues(partial_cues)
        completed_cues = sum(1 for i in range(total_cues) if i in translations)
        completed_batches = max(0, total_batches - len(failed_list))
        _ai_progress_update(
            request_id, "translate", completed_cues, total_cues,
            "部分分段翻译失败，可仅重试失败分段", eta_seconds=0, active=False,
            failedBatches=len(failed_list))
        result = {
            "ok": False, "action": "translate",
            "error": "翻译未完成：%d/%d 批失败（已完成 %d/%d 条）" % (
                len(failed_list), total_batches, completed_cues, total_cues),
            "partial": True, "resumable": True, "retryable": True,
            "failedSegments": failed_list,
            "totalSegments": total_cues, "completedSegments": completed_cues,
            "totalBatches": total_batches, "completedBatches": completed_batches,
            "partialSrt": partial_srt, "bilingual": bilingual,
            "bilingualOrder": bilingual_order,
            "targetLang": target, "targetLabel": target_label,
            "retryFailedOnly": retry_failed_only,
        }
        if request_id:
            result["requestId"] = request_id
        return result

    translated = []
    for i, cue in enumerate(cues):
        trans = translations.get(i, "")
        if bilingual:
            text_value = _ai_bilingual_join(cue["text"], trans, bilingual_order)
        else:
            text_value = trans or cue["text"]
        translated.append({"start": cue["start"], "end": cue["end"], "text": text_value})
    srt = format_subtitle_cues(translated)
    _ai_cache_put(cache_key, {
        "action": "translate", "srt": srt, "cues": len(translated),
        "targetLang": target, "targetLabel": target_label,
        "bilingual": bilingual, "bilingualOrder": bilingual_order,
    })
    _ai_checkpoint_clear(cache_key)
    saved_path, saved_name = _ai_save_artifact(payload, srt, suffix,
                                               default_stem=default_stem)
    _ai_progress_update(request_id, "translate", total_cues, total_cues,
                        "翻译完成", eta_seconds=0, active=False)
    result = {
        "ok": True, "action": "translate", "srt": srt, "cues": len(translated),
        "targetLang": target, "targetLabel": target_label, "bilingual": bilingual,
        "bilingualOrder": bilingual_order, "totalCues": total_cues,
        "totalBatches": total_batches,
        "totalSegments": total_cues, "completedSegments": total_cues,
        "savedPath": saved_path, "filename": saved_name,
    }
    if request_id:
        result["requestId"] = request_id
    return result


def _ai_subtitle_to_transcript(text):
    cues = parse_subtitle_cues(text)
    if cues:
        lines = []
        for cue in cues:
            stamp = _clock_label(cue["start"])
            lines.append("[%s] %s" % (stamp, cue["text"].replace("\n", " ")))
        return "\n".join(lines), cues
    return str(text or "").strip(), []


def _ai_timestamp_href(seconds, source_url=""):
    try:
        sec = max(0, int(round(float(seconds or 0))))
    except Exception:
        sec = 0
    src = str(source_url or "").strip()
    if src:
        try:
            parsed = urllib.parse.urlsplit(src)
            if parsed.scheme in ("http", "https"):
                path = parsed.path or "/"
                query = parsed.query
                sep = "&" if query else "?"

                return "%s://%s%s%s%st=%ds" % (
                    parsed.scheme, parsed.netloc, path,
                    ("?" + query) if query else "", sep, sec)
        except Exception:
            pass
    return "#t=%d" % sec


def _ai_summary_markdown(result, title="", clickable=False, source_url=""):
    lines = []
    if title:
        lines.extend(["# " + title, ""])
    lines.extend(["## 摘要", "", str(result.get("summary") or "").strip(), ""])
    points = result.get("keyPoints") or []
    if points:
        lines.extend(["## 要点", ""])
        lines.extend(["- " + str(p) for p in points])
        lines.append("")
    chapters = result.get("chapters") or []
    if chapters:
        lines.extend(["## 章节", ""])
        for ch in chapters:
            if not isinstance(ch, dict):
                continue
            start = ch.get("start") or 0
            label = _clock_label(start)
            name = str(ch.get("title") or "")
            if clickable:
                label = "[%s](%s)" % (label, _ai_timestamp_href(start, source_url))
            lines.append("- [%s] %s" % (label, name) if not clickable
                         else "- %s %s" % (label, name))
        lines.append("")
    tags = result.get("tags") or []
    if tags:
        lines.extend(["## 标签", "", "、".join(str(t) for t in tags), ""])
    return "\n".join(lines).strip() + "\n"


def _ai_summary_text(result, title="", source_url=""):
    """纯文本版摘要导出；时间戳保留为 [mm:ss]，源地址单独列在末尾。"""
    lines = []
    if title:
        lines.extend([title, "=" * min(40, max(4, len(title) * 2)), ""])
    summary = str(result.get("summary") or "").strip()
    if summary:
        lines.extend(["【摘要】", summary, ""])
    points = result.get("keyPoints") or []
    if points:
        lines.append("【要点】")
        for p in points:
            lines.append("· " + str(p))
        lines.append("")
    chapters = result.get("chapters") or []
    if chapters:
        lines.append("【章节】")
        for ch in chapters:
            if not isinstance(ch, dict):
                continue
            lines.append("[%s] %s" % (
                _clock_label(ch.get("start") or 0), str(ch.get("title") or "")))
        lines.append("")
    tags = result.get("tags") or []
    if tags:
        lines.extend(["【标签】", "、".join(str(t) for t in tags), ""])
    src = str(source_url or "").strip()
    if src:
        lines.extend(["【来源】", src, ""])
    return "\n".join(lines).strip() + "\n"


def _ai_summary_formats(payload):
    raw = str(payload.get("exportFormats") or payload.get("exportFormat")
              or payload.get("format") or "").strip().lower()
    if raw in ("md", "markdown"):
        return ["md"]
    if raw in ("txt", "text"):
        return ["txt"]
    if raw in ("both", "all", "md+txt", "md,txt"):
        return ["md", "txt"]
    return []


def _ai_write_summary_files(payload, result, title, source_url="", clickable=None):
    """按请求导出 Markdown / TXT 摘要，返回 [(format, abs_path, name)]。"""
    if clickable is None:
        clickable = _truthy(payload.get("clickableChapters")
                            or payload.get("clickable_chapters"))
    formats = _ai_summary_formats(payload)
    out = []
    default_stem = os.path.splitext(
        os.path.basename(str(payload.get("path") or "")))[0]
    if "md" in formats:
        content = _ai_summary_markdown(result, title, clickable=bool(clickable),
                                       source_url=source_url)
        path, name = _ai_save_artifact(payload, content, ".ai.summary.md",
                                       default_stem=default_stem)
        if path:
            out.append(("md", path, name, content))
    if "txt" in formats:
        content = _ai_summary_text(result, title, source_url=source_url)
        txt_payload = dict(payload)

        txt_payload.pop("outputPath", None)
        path, name = _ai_save_artifact(txt_payload, content, ".ai.summary.txt",
                                       default_stem=default_stem)
        if path:
            out.append(("txt", path, name, content))
    return out


def export_ai_summary(payload):
    """导出摘要为 Markdown / TXT（可选可点击章节时间戳），返回 JSON 字符串。

    参数可直接带 summary/keyPoints/chapters/tags/title/url，也可带 sourceUrl、
    exportFormats（md/txt/both）、clickableChapters、outputDir/outputPath。
    """
    if isinstance(payload, str):
        try:
            payload = json.loads(payload) if payload.strip() else {}
        except Exception:
            return json.dumps({"ok": False, "error": "导出参数不是有效 JSON"},
                              ensure_ascii=False)
    if not isinstance(payload, dict):
        return json.dumps({"ok": False, "error": "导出参数格式不正确"}, ensure_ascii=False)
    src = payload.get("result") if isinstance(payload.get("result"), dict) else payload
    result = {
        "summary": src.get("summary") or payload.get("summary") or "",
        "keyPoints": src.get("keyPoints") or payload.get("keyPoints") or [],
        "chapters": src.get("chapters") or payload.get("chapters") or [],
        "tags": src.get("tags") or payload.get("tags") or [],
    }
    if not str(result["summary"]).strip() and not result.get("keyPoints") \
            and not result.get("chapters"):
        return json.dumps({"ok": False, "error": "没有可导出的摘要内容"}, ensure_ascii=False)
    payload = dict(payload)
    if "exportFormats" not in payload and "exportFormat" not in payload \
            and "format" not in payload:
        payload["exportFormats"] = "both"
    if "save" not in payload:
        payload["save"] = True
    clickable = payload.get("clickableChapters")
    if clickable is None:
        clickable = payload.get("clickable_chapters")
    if clickable is None:
        clickable = True
    payload["clickableChapters"] = _truthy(clickable)

    if not payload.get("outputDir") and not payload.get("outputPath") \
            and not payload.get("saveDir"):
        try:
            payload["outputDir"] = get_download_dir()
        except Exception:
            pass
    title = str(payload.get("title") or "").strip()
    source_url = str(payload.get("sourceUrl") or payload.get("source_url")
                     or payload.get("url") or "").strip()
    files = _ai_write_summary_files(payload, result, title, source_url,
                                    clickable=payload["clickableChapters"])
    if not files:
        return json.dumps({"ok": False, "error": "导出失败：无法写入文件"},
                          ensure_ascii=False)
    out_files = [{"format": fmt, "path": path, "name": name} for fmt, path, name, _ in files]
    first_md = next((c for f, p, n, c in files if f == "md"), "")
    first_txt = next((c for f, p, n, c in files if f == "txt"), "")
    return json.dumps({
        "ok": True,
        "files": out_files,
        "savedPath": files[0][1],
        "filename": files[0][2],
        "markdown": first_md,
        "text": first_txt,
        "clickableChapters": bool(payload.get("clickableChapters")),
    }, ensure_ascii=False)


def _ai_split_transcript(text, limit=90000):
    raw = str(text or "")
    if len(raw) <= limit:
        return [raw] if raw.strip() else []
    chunks = []
    cur = []
    cur_len = 0
    for line in raw.splitlines(keepends=True):
        while len(line) > limit:
            if cur:
                chunks.append("".join(cur))
                cur = []
                cur_len = 0
            chunks.append(line[:limit])
            line = line[limit:]
        if cur and cur_len + len(line) > limit:
            chunks.append("".join(cur))
            cur = []
            cur_len = 0
        if line:
            cur.append(line)
            cur_len += len(line)
    if cur:
        chunks.append("".join(cur))
    out = [c for c in chunks if c.strip()]
    return out or [raw[:limit]]


def _ai_parse_summary_reply(reply, cues, total_end):
    parsed = _extract_json_value(reply, dict)
    if isinstance(parsed, dict):
        summary = str(parsed.get("summary") or parsed.get("abstract") or "").strip()
        raw_points = parsed.get("keyPoints", parsed.get("key_points", parsed.get("points")))
        if isinstance(raw_points, str):
            points = [ln.strip(" -•\t") for ln in raw_points.splitlines()
                      if ln.strip(" -•\t")]
        elif isinstance(raw_points, list):
            points = [str(p).strip() for p in raw_points if str(p).strip()]
        else:
            points = []
        raw_chapters = parsed.get("chapters") if isinstance(parsed.get("chapters"), list) else []
        chapters = []
        for ch in raw_chapters:
            if not isinstance(ch, dict):
                continue
            start_val = ch.get("start", ch.get("startTime", ch.get("time", 0)))
            try:
                if isinstance(start_val, str) and ":" in start_val:
                    start_val = _coerce_optional_seconds(start_val) or 0
                start_val = max(0.0, float(start_val or 0))
            except Exception:
                start_val = 0.0
            title = str(ch.get("title") or ch.get("name") or "").strip()[:120]
            if title:
                chapters.append({"start": round(start_val, 3), "title": title})
        chapters.sort(key=lambda c: c["start"])
        for i, ch in enumerate(chapters):
            ch["end"] = round(chapters[i + 1]["start"]
                              if i + 1 < len(chapters) else total_end, 3)
        raw_tags = parsed.get("tags")
        tags = ([str(t).strip() for t in raw_tags if str(t).strip()]
                if isinstance(raw_tags, list) else [])
        if not summary and str(reply or "").strip():
            summary = _strip_code_fence(reply).strip()
        return {"summary": summary, "keyPoints": points,
                "chapters": chapters, "tags": tags}
    return {"summary": _strip_code_fence(reply).strip(),
            "keyPoints": [], "chapters": [], "tags": []}


def _ai_dedupe_strings(items, limit=8):
    out = []
    seen = set()
    for item in items or []:
        s = str(item or "").strip()
        if not s:
            continue
        key = s.lower()
        if key in seen:
            continue
        seen.add(key)
        out.append(s[:300])
        if limit > 0 and len(out) >= limit:
            break
    return out


def _ai_merge_chapters(chapters, total_end):
    try:
        limit = max(0.0, float(total_end or 0))
    except Exception:
        limit = 0.0
    clean = []
    seen = set()
    for ch in chapters or []:
        if not isinstance(ch, dict):
            continue
        title = str(ch.get("title") or "").strip()[:120]
        if not title:
            continue
        try:
            start = max(0.0, float(ch.get("start") or 0))
        except Exception:
            start = 0.0
        if limit > 0.0:
            # 章节起点不能超出媒体时长，否则点击后会跳到播放器之外
            if start > limit:
                continue
            start = min(start, limit)
        key = (round(start, 1), title.lower())
        if key in seen:
            continue
        seen.add(key)
        clean.append({"start": round(start, 3), "title": title})
    clean.sort(key=lambda c: c["start"])
    clean = clean[:12]
    for i, ch in enumerate(clean):
        end = clean[i + 1]["start"] if i + 1 < len(clean) else limit
        if limit > 0.0 and end < ch["start"]:
            end = ch["start"]
        ch["end"] = round(end, 3)
    return clean


def _ai_summarize_operation(payload, tmpdir):
    payload = payload if isinstance(payload, dict) else {}
    cfg = _ai_read_config_raw()
    _ai_ready_or_raise(cfg)
    request_id = _ai_normalize_request_id(payload.get("requestId") or payload.get("request_id"))
    _ai_check_cancel(request_id)
    text_source = ""
    for key in ("transcript", "subtitle", "srt", "text"):
        value = payload.get(key)
        if isinstance(value, str) and value.strip():
            text_source = value
            break
    if not text_source:
        text_source = _ai_read_subtitle_payload(payload, tmpdir)
    if not text_source:

        _ai_check_cancel(request_id)
        trans_result = _ai_transcribe_core(payload, tmpdir)
        text_source = trans_result["srt"]
    transcript, cues = _ai_subtitle_to_transcript(text_source)
    if not transcript.strip():
        raise _AiError("没有可用于摘要的字幕或文本内容")
    language = str(payload.get("language") or "zh-CN").strip() or "zh-CN"
    lang_label = _language_label(language)
    total_end = cues[-1]["end"] if cues else 0.0
    title = str(payload.get("title") or "")
    source_url = str(payload.get("sourceUrl") or payload.get("source_url")
                     or payload.get("url") or "").strip()
    clickable_chapters = _truthy(payload.get("clickableChapters")
                                 or payload.get("clickable_chapters"))
    retry_failed_only = _truthy(payload.get("retryFailedOnly")
                                or payload.get("retry_failed_only"))
    force_regenerate = _truthy(payload.get("forceRegenerate")
                               or payload.get("force_regenerate")
                               or payload.get("noCache"))
    default_stem = os.path.splitext(os.path.basename(str(payload.get("path") or "")))[0]
    export_formats = _ai_summary_formats(payload)
    system_prompt = (
        "你是视频内容分析助手。请根据带时间标记的字幕，用%s输出结构化内容。"
        "只输出 JSON 对象，字段：summary（150-300 字摘要）、"
        "keyPoints（3-8 条要点字符串数组）、"
        "chapters（建议章节数组，每项 {\"start\": 起始秒数数字, \"title\": 标题}，最多 12 个）、"
        "tags（3-8 个标签字符串数组）。不要输出 Markdown 代码块或额外解释。" % lang_label)
    cache_key = _ai_cache_key(cfg, "summarize", transcript, {"language": language})

    def _finish_summary_artifacts(res):
        md = _ai_summary_markdown(res, title, clickable=clickable_chapters,
                                  source_url=source_url)
        res["markdown"] = md
        saved_path, saved_name = _ai_save_artifact(
            payload, md, ".ai.summary.md", default_stem=default_stem)
        res["savedPath"] = saved_path
        res["filename"] = saved_name
        res["clickableChapters"] = bool(clickable_chapters)
        txt_path = ""
        txt_name = ""
        if "txt" in export_formats:
            txt_content = _ai_summary_text(res, title, source_url=source_url)
            txt_payload = dict(payload)
            txt_payload.pop("outputPath", None)
            if not txt_payload.get("outputDir") and str(payload.get("outputPath") or "").strip():
                txt_payload["outputDir"] = os.path.dirname(
                    os.path.abspath(str(payload.get("outputPath"))))
            txt_path, txt_name = _ai_save_artifact(
                txt_payload, txt_content, ".ai.summary.txt",
                default_stem=default_stem)
            res["savedTxtPath"] = txt_path
            res["txtFilename"] = txt_name
            res["text"] = txt_content
        files = []
        if saved_path:
            files.append({"format": "md", "path": saved_path, "name": saved_name})
        if txt_path:
            files.append({"format": "txt", "path": txt_path, "name": txt_name})
        if files:
            res["savedFiles"] = files
        return res

    if force_regenerate:
        clear_ai_cache(cache_key)
        _ai_checkpoint_clear(cache_key)
        retry_failed_only = False
    cached = None if force_regenerate else _ai_cache_get(cache_key)
    if cached and isinstance(cached.get("summary"), str):
        result = {
            "ok": True, "action": "summarize",
            "summary": cached.get("summary") or "",
            "keyPoints": list(cached.get("keyPoints") or []),
            "chapters": list(cached.get("chapters") or []),
            "tags": list(cached.get("tags") or []),
            "language": cached.get("language") or language,
            "model": cached.get("model", cfg.get("chatModel", "")),
            "segments": int(cached.get("segments") or 1),
        }
        if result["segments"] <= 1:
            result.pop("segments", None)
        _finish_summary_artifacts(result)
        result["cached"] = True
        if request_id:
            result["requestId"] = request_id
        _ai_progress_update(request_id, "summarize", 1, 1, "总结完成（命中缓存）",
                            eta_seconds=0, active=False)
        return result

    chunks = []
    segments = 1
    if len(transcript) > 120000:
        chunks = _ai_split_transcript(transcript, 90000)
        segments = len(chunks)
    checkpoint = _ai_checkpoint_load(cache_key)
    partials = {}
    if checkpoint and checkpoint.get("action") == "summarize":
        raw_partials = checkpoint.get("partials")
        if isinstance(raw_partials, dict) and segments > 1:
            for k, v in raw_partials.items():
                try:
                    idx = int(k)
                except Exception:
                    continue
                if 1 <= idx <= segments and isinstance(v, dict) \
                        and isinstance(v.get("summary"), str):
                    partials[idx] = {
                        "summary": v.get("summary") or "",
                        "keyPoints": list(v.get("keyPoints") or []),
                        "chapters": list(v.get("chapters") or []),
                        "tags": list(v.get("tags") or []),
                    }
    elif retry_failed_only:
        result = {
            "ok": False, "action": "summarize",
            "error": "没有可重试的失败分段，请重新开始总结",
            "retryFailedOnly": True, "resumable": False,
        }
        if request_id:
            result["requestId"] = request_id
        return result

    started_at = time.time()
    attempted = 0
    total_steps = segments + (1 if segments > 1 else 0)
    failed_segments = {}

    def _eta_for(step_index):
        if attempted <= 0:
            return 0
        elapsed = max(0.001, time.time() - started_at)
        return elapsed / attempted * max(0, total_steps - step_index)

    if segments > 1:
        for idx, chunk in enumerate(chunks, 1):
            if idx in partials:
                continue
            _ai_check_cancel(request_id)
            _ai_progress_update(
                request_id, "summarize", len(partials), total_steps,
                "正在总结第 %d/%d 段" % (idx, segments),
                eta_seconds=_eta_for(idx - 1), stage="segment",
                segment=idx, segments=segments)
            part_prompt = (
                "你是视频内容分析助手。这是第 %d/%d 段带时间标记的字幕，"
                "请用%s输出这一段的 JSON 对象：summary（本段摘要）、"
                "keyPoints（要点字符串数组）、chapters（本章节数组，每项 {\"start\": 绝对起始秒数数字, \"title\": 标题}）、"
                "tags（标签字符串数组）。不要输出 Markdown 代码块或额外解释。" %
                (idx, segments, lang_label))
            try:
                reply = _ai_chat(cfg, [
                    {"role": "system", "content": part_prompt},
                    {"role": "user", "content": chunk},
                ], temperature=0.2, timeout=300)
                _ai_check_cancel(request_id)
                partials[idx] = _ai_parse_summary_reply(reply, cues, total_end)
                attempted += 1
                failed_segments.pop(idx, None)
                _ai_checkpoint_save(cache_key, {
                    "action": "summarize",
                    "segments": segments,
                    "partials": {str(k): v for k, v in sorted(partials.items())},
                    "failed": [],
                })
            except _AiCancelled:
                _ai_checkpoint_clear(cache_key)
                raise
            except Exception as exc:
                attempted += 1
                failed_segments[idx] = {
                    "index": idx, "phase": "segment",
                    "error": str(exc)[:200],
                }
        missing = [idx for idx in range(1, segments + 1) if idx not in partials]
        if missing:
            failed_list = []
            for idx in missing:
                info = failed_segments.get(idx) or {
                    "index": idx, "phase": "segment", "error": "未返回分段摘要"}
                failed_list.append(info)
            _ai_checkpoint_save(cache_key, {
                "action": "summarize", "segments": segments,
                "partials": {str(k): v for k, v in sorted(partials.items())},
                "failed": failed_list,
            })
            _ai_progress_update(
                request_id, "summarize", len(partials), total_steps,
                "部分分段总结失败，可仅重试失败分段", eta_seconds=0,
                active=False, failedSegments=len(failed_list),
                stage="segment", segments=segments)
            result = {
                "ok": False, "action": "summarize",
                "error": "总结未完成：%d/%d 段失败（已完成 %d 段）" % (
                    len(failed_list), segments, len(partials)),
                "partial": True, "resumable": True, "retryable": True,
                "failedSegments": failed_list,
                "totalSegments": segments, "completedSegments": len(partials),
                "segments": segments,
            }
            if request_id:
                result["requestId"] = request_id
            return result
        combined_parts = []
        for idx in range(1, segments + 1):
            part = partials[idx]
            lines = ["## 第 %d/%d 段" % (idx, segments)]
            if part["summary"]:
                lines.append("摘要：" + part["summary"])
            if part["keyPoints"]:
                lines.append("要点：" + "；".join(part["keyPoints"]))
            if part["chapters"]:
                lines.append("章节：" + "；".join(
                    "[%s] %s" % (int(round(float(ch.get("start") or 0))),
                                 ch.get("title") or "")
                    for ch in part["chapters"]))
            if part["tags"]:
                lines.append("标签：" + "、".join(part["tags"]))
            combined_parts.append("\n".join(lines))
        combined = "\n\n".join(combined_parts)
        if len(combined) > 60000:
            combined = combined[:60000] + "\n…"
        _ai_check_cancel(request_id)
        _ai_progress_update(
            request_id, "summarize", len(partials), total_steps,
            "正在汇总结论", eta_seconds=_eta_for(segments), stage="synthesis",
            segments=segments)
        try:
            reply = _ai_chat(cfg, [
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": combined},
            ], temperature=0.25, timeout=300)
            _ai_check_cancel(request_id)
            parsed = _ai_parse_summary_reply(reply, cues, total_end)
        except _AiCancelled:
            _ai_checkpoint_clear(cache_key)
            raise
        except Exception as exc:
            failed_synthesis = [{
                "index": 0, "phase": "synthesis", "error": str(exc)[:200]}]
            _ai_checkpoint_save(cache_key, {
                "action": "summarize", "segments": segments,
                "partials": {str(k): v for k, v in sorted(partials.items())},
                "failed": failed_synthesis,
            })
            _ai_progress_update(
                request_id, "summarize", segments, total_steps,
                "汇总失败，可仅重试汇总步骤", eta_seconds=0, active=False,
                stage="synthesis", segments=segments)
            result = {
                "ok": False, "action": "summarize",
                "error": "总结汇总失败：%s" % str(exc)[:160],
                "partial": True, "resumable": True, "retryable": True,
                "failedSegments": failed_synthesis,
                "totalSegments": segments, "completedSegments": segments,
                "segments": segments,
            }
            if request_id:
                result["requestId"] = request_id
            return result
        if not parsed["summary"]:
            parsed["summary"] = (" ".join(p["summary"] for p in partials.values()
                                          if p["summary"]).strip()[:2000]
                                 or _strip_code_fence(reply).strip())
        if not parsed["keyPoints"]:
            parsed["keyPoints"] = _ai_dedupe_strings(
                [pt for p in partials.values() for pt in p["keyPoints"]], 8)
        if not parsed["tags"]:
            parsed["tags"] = _ai_dedupe_strings(
                [t for p in partials.values() for t in p["tags"]], 8)
        if not parsed["chapters"]:
            parsed["chapters"] = _ai_merge_chapters(
                [ch for p in partials.values() for ch in p["chapters"]], total_end)
        else:
            parsed["chapters"] = _ai_merge_chapters(parsed["chapters"], total_end)
    else:
        _ai_check_cancel(request_id)
        _ai_progress_update(request_id, "summarize", 0, 1, "正在总结内容",
                            eta_seconds=0, stage="single")
        reply = _ai_chat(cfg, [
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": transcript},
        ], temperature=0.25, timeout=300)
        _ai_check_cancel(request_id)
        parsed = _ai_parse_summary_reply(reply, cues, total_end)
    cache_payload = {
        "action": "summarize",
        "summary": parsed["summary"],
        "keyPoints": parsed["keyPoints"],
        "chapters": parsed["chapters"],
        "tags": parsed["tags"],
        "language": language,
        "model": cfg.get("chatModel", ""),
        "segments": segments,
    }
    _ai_cache_put(cache_key, cache_payload)
    _ai_checkpoint_clear(cache_key)
    result = {
        "ok": True, "action": "summarize",
        "summary": parsed["summary"], "keyPoints": parsed["keyPoints"],
        "chapters": parsed["chapters"], "tags": parsed["tags"],
        "language": language, "model": cfg.get("chatModel", ""),
    }
    if segments > 1:
        result["segments"] = segments
    result["totalSegments"] = segments
    result["completedSegments"] = segments
    _finish_summary_artifacts(result)
    _ai_progress_update(request_id, "summarize", total_steps, total_steps,
                        "总结完成", eta_seconds=0, active=False)
    if request_id:
        result["requestId"] = request_id
    return result


def _ai_test_operation(payload):
    with _ai_config_lock:
        cfg = _ai_read_config_raw()
        override = payload.get("config")
        if override is not None:
            if isinstance(override, str):
                try:
                    override = json.loads(override) if override.strip() else {}
                except Exception:
                    raise _AiError("AI 配置格式不正确")
            if not isinstance(override, dict):
                raise _AiError("AI 配置格式不正确")
            cfg = _ai_apply_config_dict(dict(cfg), override)
    _ai_ready_or_raise(cfg)

    reply = _ai_chat(cfg, [
        {"role": "system", "content": "只回复 OK"},
        {"role": "user", "content": "ping"},
    ], temperature=0, timeout=60)
    return {"ok": True, "action": "test", "reply": reply[:80],
            "chatModel": cfg.get("chatModel", ""),
            "transcribeModel": cfg.get("transcribeModel", "")}


def ai_transcribe(payload):
    return ai_operation(dict(payload or {}, action="transcribe") if isinstance(payload, dict) else payload)


def ai_translate_subtitle(payload):
    return ai_operation(dict(payload or {}, action="translate") if isinstance(payload, dict) else payload)


def ai_summarize(payload):
    return ai_operation(dict(payload or {}, action="summarize") if isinstance(payload, dict) else payload)


def _ai_text_task(payload, default_system=""):
    """通用文本问答底层实现，返回 {ok, answer} 或 {ok: False, error}。"""
    if isinstance(payload, str):
        try:
            payload = json.loads(payload) if payload.strip() else {}
        except Exception:
            return {"ok": False, "error": "AI 请求参数不是有效 JSON"}
    if not isinstance(payload, dict):
        return {"ok": False, "error": "AI 请求参数格式不正确"}
    question = str(payload.get("question") or payload.get("prompt")
                   or payload.get("instruction") or "").strip()
    if not question:
        return {"ok": False, "error": "问题不能为空"}
    context = str(payload.get("context") or payload.get("text")
                  or payload.get("content") or "").strip()
    system = str(payload.get("system") or "").strip()
    if not system:
        system = default_system or "你是视频内容助手。请使用简体中文，简洁准确地回答。"
    try:
        cfg = _ai_read_config_raw()
        _ai_ready_or_raise(cfg)
        # 长字幕不再直接截断：先按段提取与问题相关的要点，再合并回答
        if context and len(context) > 12000:
            chunks = _ai_split_transcript(context, 10000)[:16]
            if len(chunks) > 1:
                notes = []
                total = len(chunks)
                for idx, chunk in enumerate(chunks):
                    note = _ai_chat(cfg, [
                        {"role": "system",
                         "content": "你是长内容问答助手。请从第 %d/%d 段内容中提取与问题相关的"
                                    "要点，保留关键事实与时间点；若本段与问题无关，只回复：无。"
                                    % (idx + 1, total)},
                        {"role": "user",
                         "content": "问题：" + question + "\n\n内容片段：\n" + chunk},
                    ], temperature=0.2, timeout=180)
                    note = (note or "").strip()
                    if note and note not in ("无", "无。", "None"):
                        notes.append("【第%d段】%s" % (idx + 1, note))
                notes_text = "\n".join(notes)
                if len(notes_text) > 16000:
                    notes_text = notes_text[:16000] + "\n…"
                messages = [{"role": "system", "content": system}]
                if notes_text:
                    messages.append({"role": "user",
                                     "content": "以下是从完整内容中分段提取的相关信息：\n"
                                                + notes_text})
                messages.append({"role": "user", "content": question})
                answer = _ai_chat(cfg, messages, temperature=0.3, timeout=180)
                return {"ok": True, "answer": answer, "segmented": True,
                        "segments": total}
        messages = [{"role": "system", "content": system}]
        if context:
            if len(context) > 12000:
                context = context[:12000] + "\n…"
            messages.append({"role": "user", "content": "背景资料：\n" + context})
        messages.append({"role": "user", "content": question})
        answer = _ai_chat(cfg, messages, temperature=0.3, timeout=180)
        return {"ok": True, "answer": answer}
    except _AiError as exc:
        return {"ok": False, "error": str(exc)}
    except Exception as exc:
        return {"ok": False, "error": str(exc) or "AI 请求失败"}


def ai_ask(payload):
    """通用 AI 问答/文本任务：payload = {question, context, system}。"""
    return json.dumps(_ai_text_task(payload), ensure_ascii=False)


def _ai_chapters_operation(payload, tmpdir):
    """根据字幕（缺失时自动转写）生成可点击的智能章节。"""
    payload = payload if isinstance(payload, dict) else {}
    cfg = _ai_read_config_raw()
    _ai_ready_or_raise(cfg)
    request_id = _ai_normalize_request_id(payload.get("requestId") or payload.get("request_id"))
    _ai_check_cancel(request_id)
    text_source = ""
    for key in ("transcript", "subtitle", "srt", "text"):
        value = payload.get(key)
        if isinstance(value, str) and value.strip():
            text_source = value
            break
    if not text_source:
        text_source = _ai_read_subtitle_payload(payload, tmpdir)
    if not text_source:
        _ai_progress_update(request_id, "transcribe", 0, 0,
                            "未加载字幕，正在提取音频并转写，可能需要几分钟…")
        _ai_check_cancel(request_id)
        trans_result = _ai_transcribe_core(payload, tmpdir)
        text_source = trans_result["srt"]
    transcript, cues = _ai_subtitle_to_transcript(text_source)
    if not transcript.strip():
        raise _AiError("没有可用于生成章节的字幕或文本内容")
    language = str(payload.get("language") or "zh-CN").strip() or "zh-CN"
    lang_label = _language_label(language)
    total_end = cues[-1]["end"] if cues else 0.0
    title = str(payload.get("title") or "").strip()
    force_regenerate = _truthy(payload.get("forceRegenerate")
                               or payload.get("force_regenerate")
                               or payload.get("noCache"))
    cache_key = _ai_cache_key(cfg, "chapters", transcript, {"language": language})
    if force_regenerate:
        clear_ai_cache(cache_key)
    cached = None if force_regenerate else _ai_cache_get(cache_key)
    if cached and isinstance(cached.get("chapters"), list) and cached.get("chapters"):
        result = {
            "ok": True, "action": "chapters",
            "chapters": list(cached.get("chapters") or []),
            "language": cached.get("language") or language,
            "model": cached.get("model", cfg.get("chatModel", "")),
            "cached": True,
        }
        _ai_progress_update(request_id, "chapters", 1, 1, "章节生成完成（命中缓存）")
        return result
    model = str(cfg.get("chatModel") or "").strip()
    system_prompt = (
        "你是视频章节分析助手。请根据带时间标记的字幕，用%s生成 3-12 个清晰章节。"
        "只输出 JSON 对象，字段 chapters 为数组，每项 "
        "{\"start\": 起始秒数数字, \"title\": 章节标题字符串}。"
        "第一个章节从 0 开始，按时间升序排列。不要输出 Markdown 代码块或额外解释。"
        % lang_label)
    user_text = ("标题：" + title + "\n" if title else "") + "字幕：\n" + transcript[:60000]
    messages = [
        {"role": "system", "content": system_prompt},
        {"role": "user", "content": user_text},
    ]
    _ai_progress_update(request_id, "chapters", 0, 1, "正在生成章节…")
    _ai_check_cancel(request_id)
    reply = _ai_chat(cfg, messages, temperature=0.2, timeout=180)
    _ai_check_cancel(request_id)
    parsed = _extract_json_value(reply, dict)
    raw_chapters = []
    if isinstance(parsed, dict) and isinstance(parsed.get("chapters"), list):
        raw_chapters = parsed.get("chapters")
    else:
        parsed_list = _extract_json_value(reply, list)
        if isinstance(parsed_list, list):
            raw_chapters = parsed_list
    normalized = []
    for ch in raw_chapters:
        if not isinstance(ch, dict):
            continue
        start_val = ch.get("start", ch.get("startTime", ch.get("time", 0)))
        try:
            if isinstance(start_val, str) and ":" in start_val:
                start_val = _coerce_optional_seconds(start_val) or 0
            start_val = max(0.0, float(start_val or 0))
        except Exception:
            start_val = 0.0
        chapter_title = str(ch.get("title") or ch.get("name") or "").strip()[:120]
        if chapter_title:
            normalized.append({"start": round(start_val, 3), "title": chapter_title})
    chapters = _ai_merge_chapters(normalized, total_end)
    if not chapters:
        raise _AiError("AI 没有返回有效章节")
    result = {
        "ok": True, "action": "chapters", "chapters": chapters,
        "language": language, "model": model, "cached": False,
    }
    _ai_cache_put(cache_key, {"chapters": chapters, "language": language, "model": model})
    _ai_progress_update(request_id, "chapters", 1, 1, "章节生成完成")
    return result


def ai_operation(payload):
    """统一 AI 操作入口：action = transcribe | translate | summarize | test。"""
    if isinstance(payload, str):
        try:
            payload = json.loads(payload) if payload.strip() else {}
        except Exception:
            return json.dumps({"ok": False, "error": "AI 请求参数不是有效 JSON"},
                              ensure_ascii=False)
    if not isinstance(payload, dict):
        return json.dumps({"ok": False, "error": "AI 请求参数格式不正确"},
                          ensure_ascii=False)
    action = str(payload.get("action") or "").strip().lower()
    action_alias = {
        "transcribe": "transcribe", "asr": "transcribe", "subtitle": "transcribe",
        "generate_subtitle": "transcribe", "translate": "translate",
        "translate_subtitle": "translate", "translation": "translate",
        "summarize": "summarize", "summary": "summarize", "test": "test",
        "chapters": "chapters", "smart_chapters": "chapters",
        "generate_chapters": "chapters",
        "qa": "qa", "video_qa": "qa", "ask": "qa",
        "web_translate": "web_translate", "translate_web": "web_translate",
        "translate_page": "web_translate",
    }
    action = action_alias.get(action, action)
    request_id = _ai_normalize_request_id(payload.get("requestId") or payload.get("request_id"))
    _ai_begin_request(request_id)
    tmpdir = tempfile.mkdtemp(prefix="vsp-ai-")
    try:
        _ai_check_cancel(request_id)
        if action == "transcribe":
            result = _ai_transcribe_operation(payload, tmpdir)
        elif action == "translate":
            result = _ai_translate_operation(payload, tmpdir)
        elif action == "summarize":
            result = _ai_summarize_operation(payload, tmpdir)
        elif action == "chapters":
            result = _ai_chapters_operation(payload, tmpdir)
        elif action == "qa":
            qresult = _ai_text_task(payload)
            if not qresult.get("ok"):
                raise _AiError(qresult.get("error") or "AI 请求失败")
            result = {"ok": True, "action": "qa", "answer": qresult.get("answer", "")}
        elif action == "web_translate":
            content = ""
            for key in ("text", "html", "content", "context", "body"):
                value = payload.get(key)
                if isinstance(value, str) and value.strip():
                    content = value
                    break
            if not content:
                url = str(payload.get("url") or "").strip()
                if url.lower().startswith(("http://", "https://")):
                    content = _ai_fetch_url_text(url)
            if not content.strip():
                raise _AiError("没有可翻译的网页内容")
            tpayload = {
                "question": "请把下面的网页正文翻译为简体中文，保留段落与要点，直接输出译文。",
                "context": content,
                "system": str(payload.get("system") or "").strip()
                or "你是网页翻译助手。请把用户提供的网页正文翻译为简体中文，保留段落与要点，直接输出译文，不要解释。",
            }
            tresult = _ai_text_task(tpayload)
            if not tresult.get("ok"):
                raise _AiError(tresult.get("error") or "翻译失败")
            answer = tresult.get("answer", "")
            result = {"ok": True, "action": "web_translate", "answer": answer,
                      "translation": answer, "text": answer}
        elif action == "test":
            result = _ai_test_operation(payload)
        else:
            raise _AiError("不支持的 AI 操作：" + (action or "未指定"))
    except _AiCancelled:
        result = {"ok": False, "action": action, "error": "已取消", "cancelled": True}
        if request_id:
            result["requestId"] = request_id
    except _AiError as exc:
        result = {"ok": False, "action": action, "error": str(exc)}
        if request_id:
            result["requestId"] = request_id
    except Exception as exc:
        result = {"ok": False, "action": action, "error": str(exc)[:400]}
        if request_id:
            result["requestId"] = request_id
    finally:
        _ai_end_request(request_id)
        shutil.rmtree(tmpdir, ignore_errors=True)
    return json.dumps(result, ensure_ascii=False)
