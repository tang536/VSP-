package com.vsp.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

/** 自定义片单 / 稍后观看的本地存储（独立 SharedPreferences，不进云同步）。 */
final class CollectionsStore {
    private static final String PREFS = "vsp_collections";
    private static final String KEY = "data";
    private static final String DEFAULT_NAME = "稍后观看";
    private static final int MAX_COLLECTIONS = 50;
    private static final int MAX_ITEMS = 500;
    private static final int MAX_NAME = 24;
    private static final Object LOCK = new Object();

    private CollectionsStore() {
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static JSONArray readLocked(Context ctx) {
        try {
            String raw = sp(ctx).getString(KEY, "");
            if (raw != null && raw.trim().startsWith("[")) return new JSONArray(raw);
        } catch (Throwable ignored) {
        }
        return new JSONArray();
    }

    private static void writeLocked(Context ctx, JSONArray arr) {
        try {
            sp(ctx).edit().putString(KEY, arr == null ? "[]" : arr.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private static String newId() {
        return "c" + Long.toString(System.currentTimeMillis(), 36)
                + Integer.toString((int) (Math.random() * 46656), 36);
    }

    private static String cleanName(String name) {
        if (name == null) return "";
        StringBuilder sb = new StringBuilder();
        String raw = name.trim();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 32 || c == 127) continue;
            sb.append(c);
            if (sb.length() >= MAX_NAME) break;
        }
        return sb.toString().trim();
    }

    private static JSONObject defaultCollection() throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", newId());
        o.put("name", DEFAULT_NAME);
        o.put("createdAt", System.currentTimeMillis());
        o.put("items", new JSONArray());
        return o;
    }

    static JSONArray list(Context ctx) {
        if (ctx == null) return new JSONArray();
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx);
            if (arr.length() == 0) {
                arr = new JSONArray();
                try {
                    arr.put(defaultCollection());
                } catch (Throwable ignored) {
                }
                writeLocked(ctx, arr);
            }
            return arr;
        }
    }

    static JSONObject findCollection(Context ctx, String id) {
        if (ctx == null || id == null) return null;
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && id.equals(o.optString("id", ""))) return o;
            }
            return null;
        }
    }

    static JSONObject addCollection(Context ctx, String name) {
        if (ctx == null) return null;
        String clean = cleanName(name);
        if (clean.isEmpty()) return null;
        synchronized (LOCK) {
            JSONArray arr = list(ctx);
            if (arr.length() >= MAX_COLLECTIONS) return null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && clean.equals(o.optString("name", "").trim())) return null;
            }
            JSONObject item = null;
            try {
                item = new JSONObject();
                item.put("id", newId());
                item.put("name", clean);
                item.put("createdAt", System.currentTimeMillis());
                item.put("items", new JSONArray());
                arr.put(item);
                writeLocked(ctx, arr);
            } catch (Throwable ignored) {
                item = null;
            }
            return item;
        }
    }

    static boolean renameCollection(Context ctx, String id, String name) {
        String clean = cleanName(name);
        if (ctx == null || id == null || clean.isEmpty()) return false;
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx);
            boolean changed = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !id.equals(o.optString("id", ""))) continue;
                if (clean.equals(o.optString("name", "").trim())) return true;
                try {
                    o.put("name", clean);
                    changed = true;
                } catch (Throwable ignored) {
                }
            }
            if (changed) writeLocked(ctx, arr);
            return changed;
        }
    }

    static boolean deleteCollection(Context ctx, String id) {
        if (ctx == null || id == null) return false;
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx);
            JSONArray next = new JSONArray();
            boolean changed = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (id.equals(o.optString("id", ""))) {
                    changed = true;
                    continue;
                }
                next.put(o);
            }
            if (changed) writeLocked(ctx, next);
            return changed;
        }
    }

    /** 返回 0 已加入，1 已存在，-1 失败（片单不存在/数量超过上限/链接为空）。 */
    static int addItem(Context ctx, String collectionId, JSONObject item) {
        if (ctx == null || collectionId == null || item == null) return -1;
        String url = item.optString("url", "").trim();
        if (url.isEmpty()) return -1;
        synchronized (LOCK) {
            JSONArray arr = list(ctx);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject c = arr.optJSONObject(i);
                if (c == null || !collectionId.equals(c.optString("id", ""))) continue;
                JSONArray items = c.optJSONArray("items");
                if (items == null) {
                    items = new JSONArray();
                    try {
                        c.put("items", items);
                    } catch (Throwable ignored) {
                    }
                }
                for (int j = 0; j < items.length(); j++) {
                    JSONObject old = items.optJSONObject(j);
                    if (old != null && url.equals(old.optString("url", ""))) return 1;
                }
                if (items.length() >= MAX_ITEMS) return -1;
                try {
                    JSONObject copy = new JSONObject();
                    copy.put("url", url);
                    copy.put("title", item.optString("title", "").trim());
                    copy.put("source", item.optString("source", ""));
                    copy.put("uploader", item.optString("uploader", ""));
                    copy.put("formatId", item.optString("formatId", "best"));
                    copy.put("addedAt", System.currentTimeMillis());
                    items.put(copy);
                    c.put("items", items);
                    writeLocked(ctx, arr);
                    return 0;
                } catch (Throwable ignored) {
                    return -1;
                }
            }
            return -1;
        }
    }

    static boolean removeItem(Context ctx, String collectionId, String url) {
        if (ctx == null || collectionId == null || url == null) return false;
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx);
            boolean changed = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject c = arr.optJSONObject(i);
                if (c == null || !collectionId.equals(c.optString("id", ""))) continue;
                JSONArray items = c.optJSONArray("items");
                if (items == null) continue;
                JSONArray next = new JSONArray();
                for (int j = 0; j < items.length(); j++) {
                    JSONObject o = items.optJSONObject(j);
                    if (o == null) continue;
                    if (url.equals(o.optString("url", ""))) {
                        changed = true;
                        continue;
                    }
                    next.put(o);
                }
                if (changed) {
                    try {
                        c.put("items", next);
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (changed) writeLocked(ctx, arr);
            return changed;
        }
    }

    static int totalItems(Context ctx) {
        if (ctx == null) return 0;
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx);
            int n = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject c = arr.optJSONObject(i);
                if (c == null) continue;
                JSONArray items = c.optJSONArray("items");
                n += items == null ? 0 : items.length();
            }
            return n;
        }
    }
}
