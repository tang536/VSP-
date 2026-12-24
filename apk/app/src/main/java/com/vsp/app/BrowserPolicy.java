package com.vsp.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 内置浏览器策略（纯 Java，便于 JVM 单元测试）：
 * 媒体嗅探分类与过滤、广告/追踪域名拦截、网页下载请求判定。
 */
public final class BrowserPolicy {

    private BrowserPolicy() {
    }

    public static final int KIND_NONE = 0;
    public static final int KIND_VIDEO = 1;
    public static final int KIND_AUDIO = 2;

    private static final String[] VIDEO_EXTS = {
            ".mp4", ".mkv", ".webm", ".mov", ".m4v", ".avi", ".flv", ".wmv", ".ts",
            ".m3u8", ".mpd"
    };
    private static final String[] AUDIO_EXTS = {
            ".mp3", ".m4a", ".aac", ".flac", ".wav", ".ogg", ".opus"
    };

    private static final String[] AD_HOST_SUFFIXES = {
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "google-analytics.com", "googletagmanager.com", "adservice.google.com",
            "amazon-adsystem.com", "adnxs.com", "adsrvr.org", "criteo.com", "criteo.net",
            "taboola.com", "outbrain.com", "scorecardresearch.com", "quantserve.com",
            "moatads.com", "adsafeprotected.com", "pubmatic.com", "rubiconproject.com",
            "openx.net", "casalemedia.com", "contextweb.com", "yieldmo.com", "2mdn.net",
            "adcolony.com", "applovin.com", "unityads.unity3d.com", "pangle.io",
            "pangolin-sdk-toutiao.com", "umeng.com", "mmstat.com", "tanx.com",
            "alimama.com", "pos.baidu.com", "cpro.baidustatic.com"
    };

    private static final String[] AD_PATH_TOKENS = {
            "/ads/", "/adserver", "/adservice", "/advert", "/pagead/", "/adclick",
            "/popunder", "/banner_ad", "/api/ads", "/vast/"
    };

    public static boolean isHttpUrl(String url) {
        if (url == null) return false;
        String u = url.trim().toLowerCase(Locale.ROOT);
        return u.startsWith("http://") || u.startsWith("https://");
    }

    /** 常见广告/追踪域名与路径拦截。 */
    public static boolean isAdUrl(String url) {
        if (!isHttpUrl(url)) return false;
        try {
            java.net.URI uri = new java.net.URI(url.trim());
            String host = uri.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            for (String suffix : AD_HOST_SUFFIXES) {
                if (host.equals(suffix) || host.endsWith("." + suffix)) return true;
            }
            String path = uri.getPath();
            if (path != null) {
                String low = path.toLowerCase(Locale.ROOT);
                for (String token : AD_PATH_TOKENS) {
                    if (low.contains(token)) return true;
                }
            }
            String query = uri.getQuery();
            if (query != null) {
                String q = query.toLowerCase(Locale.ROOT);
                if (q.contains("ad_type=") || q.contains("ad_type_")
                        || q.contains("adserver=") || q.contains("ad_click=")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 根据 URL / MIME 判断媒体类型：0 非媒体，1 视频，2 音频。 */
    public static int mediaKind(String url, String hintMime) {
        if (url == null) return KIND_NONE;
        try {
            String low = url.toLowerCase(Locale.ROOT);
            int q = low.indexOf('?');
            String path = q > 0 ? low.substring(0, q) : low;
            for (String ext : VIDEO_EXTS) {
                if (path.endsWith(ext)) {
                    return filteredNoisePath(path) ? KIND_NONE : KIND_VIDEO;
                }
            }
            for (String ext : AUDIO_EXTS) {
                if (path.endsWith(ext)) {
                    return filteredNoisePath(path) ? KIND_NONE : KIND_AUDIO;
                }
            }
            if (hintMime != null) {
                String m = hintMime.toLowerCase(Locale.ROOT);
                if (m.startsWith("video/") || m.contains("mpegurl") || m.contains("dash+xml")) {
                    return filteredNoisePath(path) ? KIND_NONE : KIND_VIDEO;
                }
                if (m.startsWith("audio/")) {
                    return filteredNoisePath(path) ? KIND_NONE : KIND_AUDIO;
                }
            }
        } catch (Throwable ignored) {
        }
        return KIND_NONE;
    }

    private static boolean filteredNoisePath(String path) {
        return path.contains("favicon") || path.contains("logo") || path.contains("icon");
    }

    /** 按类型开关与包含/排除关键词过滤嗅探结果。 */
    public static boolean passSniffFilter(String url, String name, int kind,
                                          boolean allowVideo, boolean allowAudio,
                                          String includeCsv, String excludeCsv) {
        if (kind == KIND_VIDEO && !allowVideo) return false;
        if (kind == KIND_AUDIO && !allowAudio) return false;
        if (kind != KIND_VIDEO && kind != KIND_AUDIO) return false;
        String hay = ((url == null ? "" : url) + " " + (name == null ? "" : name))
                .toLowerCase(Locale.ROOT);
        List<String> exclude = parseTokens(excludeCsv);
        for (String token : exclude) {
            if (hay.contains(token)) return false;
        }
        List<String> include = parseTokens(includeCsv);
        if (!include.isEmpty()) {
            for (String token : include) {
                if (hay.contains(token)) return true;
            }
            return false;
        }
        return true;
    }

    static List<String> parseTokens(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        String[] parts = raw.split("[,;\\s，；]+");
        for (String p : parts) {
            String t = p == null ? "" : p.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        return out;
    }

    /**
     * 网页触发的下载请求：只允许 http(s)，且必须是可识别的媒体资源才转入安全下载队列；
     * 其它类型（APK 等）由调用方直接拦截并提示。
     */
    public static boolean isInterceptableDownload(String url, String hintMime) {
        if (!isHttpUrl(url)) return false;
        if (isAdUrl(url)) return false;
        return mediaKind(url, hintMime) != KIND_NONE;
    }
}
