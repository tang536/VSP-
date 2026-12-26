package com.vsp.app;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import java.io.File;
import java.util.List;

 
              
                                             
                                                         
                                                
 
final class UpdateStore {

    static final String PREF = "vsp_update_download";

    static final String STATE_IDLE = "idle";
    static final String STATE_DOWNLOADING = "downloading";
    static final String STATE_DONE = "done";
    static final String STATE_FAILED = "failed";

    private static final String K_STATE = "state";
    private static final String K_URL = "url";
                                      
    private static final String K_URLS = "urls";
    private static final String K_VERSION = "version";
    private static final String K_SIZE = "size";
    private static final String K_DOWNLOADED = "downloaded";
    private static final String K_PATH = "path";
    private static final String K_ERROR = "error";
    private static final String K_SHA256 = "sha256";
    private static final String K_TIME = "time";

    private UpdateStore() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

                                                             
    static void begin(Context ctx, String url, java.util.List<String> urls, String version, long size) {
        begin(ctx, url, urls, version, size, "");
    }

                                                   
    static void begin(Context ctx, String url, java.util.List<String> urls, String version,
                      long size, String sha256) {
        String first = url == null ? "" : url;
        StringBuilder joined = createJoined(urls, first);
        String sha = normalizeSha(sha256);
        prefs(ctx).edit()
                .putString(K_STATE, STATE_DOWNLOADING)
                .putString(K_URL, first)
                .putString(K_URLS, joined.toString())
                .putString(K_VERSION, version == null ? "" : version)
                .putLong(K_SIZE, Math.max(0L, size))
                .putLong(K_DOWNLOADED, 0L)
                .putString(K_SHA256, sha)
                .remove(K_PATH)
                .remove(K_ERROR)
                .putLong(K_TIME, System.currentTimeMillis())
                .apply();
    }

    static void setSha256(Context ctx, String sha256) {
        prefs(ctx).edit().putString(K_SHA256, normalizeSha(sha256)).apply();
    }

    static String sha256(Context ctx) {
        return normalizeSha(prefs(ctx).getString(K_SHA256, ""));
    }

    private static String normalizeSha(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.regionMatches(true, 0, "sha256:", 0, 7)) s = s.substring(7).trim();
        s = s.toLowerCase(java.util.Locale.ROOT);
        if (s.length() == 64) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return "";
            }
            return s;
        }
        return "";
    }

    @NonNull
    private static StringBuilder createJoined(List<String> urls, String first) {
        StringBuilder joined = new StringBuilder();
        if (urls != null) {
            for (String u : urls) {
                if (u == null || u.trim().isEmpty()) continue;
                if (joined.length() > 0) joined.append('\n');
                joined.append(u.trim());
            }
        }
        if (joined.length() == 0 && first != null && !first.trim().isEmpty()) {
            joined.append(first.trim());
        }
        return joined;
    }

    static void progress(Context ctx, long downloaded, long total) {
        prefs(ctx).edit()
                .putString(K_STATE, STATE_DOWNLOADING)
                .putLong(K_DOWNLOADED, Math.max(0L, downloaded))
                .putLong(K_SIZE, Math.max(0L, total))
                .putLong(K_TIME, System.currentTimeMillis())
                .apply();
    }

    static void done(Context ctx, String path, long size) {
        prefs(ctx).edit()
                .putString(K_STATE, STATE_DONE)
                .putString(K_PATH, path == null ? "" : path)
                .putLong(K_DOWNLOADED, Math.max(0L, size))
                .putLong(K_SIZE, Math.max(0L, size))
                .remove(K_ERROR)
                .putLong(K_TIME, System.currentTimeMillis())
                .apply();
    }

    static void failed(Context ctx, String error) {
        prefs(ctx).edit()
                .putString(K_STATE, STATE_FAILED)
                .putString(K_ERROR, error == null ? "" : error)
                .putLong(K_TIME, System.currentTimeMillis())
                .apply();
    }

    static void clear(Context ctx) {
        prefs(ctx).edit().clear().apply();
    }

    static String state(Context ctx) {
        return prefs(ctx).getString(K_STATE, STATE_IDLE);
    }

    static String url(Context ctx) {
        return prefs(ctx).getString(K_URL, "");
    }

                                                     
    static java.util.List<String> urls(Context ctx) {
        java.util.List<String> out = new java.util.ArrayList<>();
        String joined = prefs(ctx).getString(K_URLS, "");
        if (joined.length() > 0) {
            for (String u : joined.split("\\n")) {
                if (u != null && !u.trim().isEmpty() && !out.contains(u.trim())) out.add(u.trim());
            }
        }
        if (out.isEmpty()) {
            String one = url(ctx);
            if (!one.isEmpty()) out.add(one);
        }
        return out;
    }

    static String version(Context ctx) {
        return prefs(ctx).getString(K_VERSION, "");
    }

    static long size(Context ctx) {
        return prefs(ctx).getLong(K_SIZE, 0L);
    }

    static long downloaded(Context ctx) {
        return prefs(ctx).getLong(K_DOWNLOADED, 0L);
    }

    static String path(Context ctx) {
        return prefs(ctx).getString(K_PATH, "");
    }

    static String error(Context ctx) {
        return prefs(ctx).getString(K_ERROR, "");
    }

                                          
    static boolean hasResumable(Context ctx) {
        String st = state(ctx);
        if (!STATE_DOWNLOADING.equals(st) && !STATE_FAILED.equals(st)) return false;
        return !url(ctx).isEmpty() && !version(ctx).isEmpty();
    }

                    
    static boolean hasCompleted(Context ctx) {
        if (!STATE_DONE.equals(state(ctx))) return false;
        String p = path(ctx);
        if (p.isEmpty()) return false;
        File f = new File(p);
        return f.isFile() && f.length() > 200L * 1024L;
    }
}
