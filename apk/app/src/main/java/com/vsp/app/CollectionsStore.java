package com.vsp.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/** 自定义片单 / 稍后观看的本地存储（独立 SharedPreferences，不进云同步）。 */
final class CollectionsStore {
    private static final String PREFS = "vsp_collections";
    private static final String KEY = "data";
    private static final String KEY_INIT = "initialized";
    private static final String DEFAULT_NAME = "稍后观看";
    private static final int MAX_COLLECTIONS = 50;
    private static final int MAX_ITEMS = 500;
    static final int MAX_NAME = 24;
    private static final Object LOCK = new Object();

    private CollectionsStore() {
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static SharedPreferences cacheSp;
    private static String cacheRaw;
    private static JSONArray cacheArr;

    private static JSONArray readLocked(Context ctx) {
        try {
            SharedPreferences p = sp(ctx);
            String raw = p.getString(KEY, "");
            if (raw != null && cacheArr != null && cacheSp == p && raw.equals(cacheRaw)) {
                return cacheArr;
            }
            if (raw != null && raw.trim().startsWith("[")) {
                JSONArray arr = new JSONArray(raw);
                cacheSp = p;
                cacheRaw = raw;
                cacheArr = arr;
                return arr;
            }
        } catch (Throwable ignored) {
        }
        return new JSONArray();
    }

    private static void writeLocked(Context ctx, JSONArray arr) {
        try {
            String raw = arr == null ? "[]" : arr.toString();
            SharedPreferences p = sp(ctx);
            p.edit().putString(KEY, raw).apply();
            cacheSp = p;
            cacheRaw = raw;
            cacheArr = arr == null ? new JSONArray() : arr;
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

    /**
     * 返回片单列表。仅在首次初始化（从未使用过）时自动创建默认「稍后观看」，
     * 用户主动删空后不再自动补回，避免删除最后一个片单后又立即出现。
     */
    static JSONArray list(Context ctx) {
        if (ctx == null) return new JSONArray();
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx);
            boolean initialized = sp(ctx).getBoolean(KEY_INIT, false);
            if (!initialized) {
                if (arr.length() == 0) {
                    arr = new JSONArray();
                    try {
                        arr.put(defaultCollection());
                    } catch (Throwable ignored) {
                    }
                    writeLocked(ctx, arr);
                }
                try {
                    sp(ctx).edit().putBoolean(KEY_INIT, true).apply();
                } catch (Throwable ignored) {
                }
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

    /** 校验片单名称，返回空串表示可用，否则返回中文错误提示。 */
    static String validateName(Context ctx, String name, String excludeId) {
        String raw = name == null ? "" : name.trim();
        if (raw.isEmpty()) return "请输入片单名称";
        if (raw.length() > MAX_NAME) return "片单名称不能超过 " + MAX_NAME + " 个字";
        String clean = cleanName(raw);
        if (clean.isEmpty()) return "请输入片单名称";
        if (ctx != null) {
            String exclude = excludeId == null ? "" : excludeId;
            synchronized (LOCK) {
                JSONArray arr = readLocked(ctx);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    if (!exclude.isEmpty() && exclude.equals(o.optString("id", ""))) continue;
                    if (clean.equals(o.optString("name", "").trim())) return "已有同名片单";
                }
            }
        }
        return "";
    }

    static JSONObject addCollection(Context ctx, String name) {
        if (ctx == null) return null;
        String raw = name == null ? "" : name.trim();
        if (raw.isEmpty() || raw.length() > MAX_NAME) return null;
        String clean = cleanName(raw);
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
        String raw = name == null ? "" : name.trim();
        if (ctx == null || id == null || raw.isEmpty() || raw.length() > MAX_NAME) return false;
        String clean = cleanName(raw);
        if (clean.isEmpty()) return false;
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !id.equals(o.optString("id", ""))) continue;
                // 不能与其他片单重名
                for (int j = 0; j < arr.length(); j++) {
                    if (j == i) continue;
                    JSONObject other = arr.optJSONObject(j);
                    if (other != null && clean.equals(other.optString("name", "").trim())) {
                        return false;
                    }
                }
                if (clean.equals(o.optString("name", "").trim())) return true;
                try {
                    o.put("name", clean);
                    writeLocked(ctx, arr);
                    return true;
                } catch (Throwable ignored) {
                    return false;
                }
            }
            return false;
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

    /**
     * 批量移除条目并返回可撤销的快照（每项 {"index": 原下标, "item": 原条目}），
     * 配合 restoreItems 使用。未移除任何条目时返回空数组。
     */
    static JSONArray removeItems(Context ctx, String collectionId, Collection<String> urls) {
        JSONArray removed = new JSONArray();
        if (ctx == null || collectionId == null || urls == null || urls.isEmpty()) return removed;
        Set<String> targets = new HashSet<>(urls);
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx);
            boolean changed = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject c = arr.optJSONObject(i);
                if (c == null || !collectionId.equals(c.optString("id", ""))) continue;
                JSONArray items = c.optJSONArray("items");
                if (items == null) continue;
                JSONArray next = new JSONArray();
                boolean colChanged = false;
                for (int j = 0; j < items.length(); j++) {
                    JSONObject o = items.optJSONObject(j);
                    if (o == null) continue;
                    if (targets.contains(o.optString("url", ""))) {
                        colChanged = true;
                        try {
                            JSONObject snap = new JSONObject();
                            snap.put("index", j);
                            snap.put("item", o);
                            removed.put(snap);
                        } catch (Throwable ignored) {
                        }
                        continue;
                    }
                    next.put(o);
                }
                if (colChanged) {
                    changed = true;
                    try {
                        c.put("items", next);
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (changed) writeLocked(ctx, arr);
        }
        return removed;
    }

    /** 撤销批量移除：按快照里的原下标插回，已存在（同链接）的条目会跳过。 */
    static int restoreItems(Context ctx, String collectionId, JSONArray snapshots) {
        if (ctx == null || collectionId == null || snapshots == null
                || snapshots.length() == 0) {
            return 0;
        }
        int restored = 0;
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx);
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
                for (int k = 0; k < snapshots.length(); k++) {
                    JSONObject snap = snapshots.optJSONObject(k);
                    if (snap == null) continue;
                    JSONObject item = snap.optJSONObject("item");
                    if (item == null) continue;
                    String url = item.optString("url", "").trim();
                    if (url.isEmpty()) continue;
                    boolean exists = false;
                    for (int j = 0; j < items.length(); j++) {
                        JSONObject cur = items.optJSONObject(j);
                        if (cur != null && url.equals(cur.optString("url", ""))) {
                            exists = true;
                            break;
                        }
                    }
                    if (exists || items.length() >= MAX_ITEMS) continue;
                    int index = snap.optInt("index", -1);
                    if (index < 0 || index > items.length()) index = items.length();
                    try {
                        // org.json.JSONArray.put(index, value) 会覆盖该位置已有元素，
                        // 撤销恢复必须插入并保留后续条目。
                        JSONArray rebuilt = new JSONArray();
                        for (int j = 0; j < items.length(); j++) {
                            if (j == index) rebuilt.put(item);
                            rebuilt.put(items.opt(j));
                        }
                        if (index >= items.length()) rebuilt.put(item);
                        items = rebuilt;
                        restored++;
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    c.put("items", items);
                } catch (Throwable ignored) {
                }
            }
            if (restored > 0) writeLocked(ctx, arr);
        }
        return restored;
    }

    /** 撤销删除片单：把原片单（含条目）放回列表头部，若同名/同 id 已存在则忽略。 */
    static boolean restoreCollection(Context ctx, JSONObject collection) {
        if (ctx == null || collection == null) return false;
        String id = collection.optString("id", "");
        String name = collection.optString("name", "").trim();
        if (name.isEmpty()) return false;
        synchronized (LOCK) {
            JSONArray arr = readLocked(ctx);
            if (arr.length() >= MAX_COLLECTIONS) return false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if ((!id.isEmpty() && id.equals(o.optString("id", "")))
                        || name.equals(o.optString("name", "").trim())) {
                    return false;
                }
            }
            JSONArray next = new JSONArray();
            next.put(collection);
            for (int i = 0; i < arr.length(); i++) next.put(arr.opt(i));
            writeLocked(ctx, next);
            return true;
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

    /** 导出全部片单（供备份使用）。 */
    static JSONArray exportArray(Context ctx) {
        if (ctx == null) return new JSONArray();
        synchronized (LOCK) {
            try {
                return new JSONArray(readLocked(ctx).toString());
            } catch (Throwable ignored) {
                return new JSONArray();
            }
        }
    }

    /**
     * 从备份合并片单：同名（或同 id）片单复用，缺失条目补入，已存在的跳过。
     * 返回 {新增片单数, 新增条目数, 跳过条目数}。
     */
    static int[] mergeFromBackup(Context ctx, JSONArray incoming) {
        int[] out = new int[]{0, 0, 0};
        if (ctx == null || incoming == null || incoming.length() == 0) return out;
        synchronized (LOCK) {
            JSONArray arr = list(ctx);
            for (int i = 0; i < incoming.length(); i++) {
                JSONObject src = incoming.optJSONObject(i);
                if (src == null) continue;
                String name = cleanName(src.optString("name", ""));
                if (name.isEmpty()) name = "导入片单";
                String srcId = src.optString("id", "");
                JSONObject target = null;
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject c = arr.optJSONObject(j);
                    if (c == null) continue;
                    if ((!srcId.isEmpty() && srcId.equals(c.optString("id", "")))
                            || name.equals(c.optString("name", "").trim())) {
                        target = c;
                        break;
                    }
                }
                if (target == null) {
                    if (arr.length() >= MAX_COLLECTIONS) {
                        out[2] += src.optJSONArray("items") == null
                                ? 0 : src.optJSONArray("items").length();
                        continue;
                    }
                    try {
                        target = new JSONObject();
                        target.put("id", newId());
                        target.put("name", name);
                        target.put("createdAt", System.currentTimeMillis());
                        target.put("items", new JSONArray());
                        arr.put(target);
                        out[0]++;
                    } catch (Throwable ignored) {
                        continue;
                    }
                }
                JSONArray items = target.optJSONArray("items");
                if (items == null) {
                    items = new JSONArray();
                    try {
                        target.put("items", items);
                    } catch (Throwable ignored) {
                    }
                }
                JSONArray srcItems = src.optJSONArray("items");
                if (srcItems == null) continue;
                for (int k = 0; k < srcItems.length(); k++) {
                    JSONObject it = srcItems.optJSONObject(k);
                    if (it == null) continue;
                    String url = it.optString("url", "").trim();
                    if (url.isEmpty()) continue;
                    boolean exists = false;
                    for (int j = 0; j < items.length(); j++) {
                        JSONObject cur = items.optJSONObject(j);
                        if (cur != null && url.equals(cur.optString("url", ""))) {
                            exists = true;
                            break;
                        }
                    }
                    if (exists) {
                        out[2]++;
                        continue;
                    }
                    if (items.length() >= MAX_ITEMS) {
                        out[2]++;
                        continue;
                    }
                    try {
                        JSONObject copy = new JSONObject();
                        copy.put("url", url);
                        copy.put("title", it.optString("title", "").trim());
                        copy.put("source", it.optString("source", ""));
                        copy.put("uploader", it.optString("uploader", ""));
                        copy.put("formatId", it.optString("formatId", "best"));
                        long added = it.optLong("addedAt", 0L);
                        copy.put("addedAt", added > 0 ? added : System.currentTimeMillis());
                        items.put(copy);
                        out[1]++;
                    } catch (Throwable ignored) {
                        out[2]++;
                    }
                }
                try {
                    target.put("items", items);
                } catch (Throwable ignored) {
                }
            }
            if (out[0] > 0 || out[1] > 0) writeLocked(ctx, arr);
        }
        return out;
    }
}
