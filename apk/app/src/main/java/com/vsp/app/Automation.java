package com.vsp.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

 
                          
  
                                                 
                                                 
                                              
                                                            
                                      
 
final class Automation {
    static final String ACTION_CHECK_DUE = "com.vsp.app.action.AUTOMATION_CHECK_DUE";
    private static final int ALARM_REQUEST_CODE = 0x56535001;
    private static final long RETRY_PENDING_JOB_MS = 5000L;
    private static final long MIN_ALARM_DELAY_MS = 300L;
    private static final String DEFAULT_TIMEZONE = "Asia/Shanghai";

    private static final Object ALARM_LOCK = new Object();
    private static final AtomicBoolean CHECK_QUEUED = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vsp-automation");
        t.setDaemon(true);
        return t;
    });

    private Automation() {
    }

    interface Task {
        void run() throws Exception;
    }

    interface Done {
        void onDone(String error);
    }

    interface CheckCallback {
        void onDone(CheckSummary summary, String error);
    }

    static final class Sub {
        String id = "";
        String url = "";
        String title = "";
        String kind = "video";
        String saveDir = "";
        String lastStatus = "";
        String lastError = "";
        int intervalMinutes = 360;
        int lastAdded = 0;
        boolean enabled = true;
        long createdAt = 0L;
        long nextRunAt = 0L;
        long lastRunAt = 0L;
        
        final List<String> includeKeywords = new ArrayList<>();
        final List<String> excludeKeywords = new ArrayList<>();
        int minDurationSec = 0;
        int maxDurationSec = 0;
        boolean skipShorts = false;
        boolean skipLiveReplay = false;
        int maxPerRun = 50;
        String nameTemplate = "";
        boolean notifyOnly = false;
        // 每个订阅自己的执行条件（仅 Wi-Fi / 仅充电 / 夜间静默）
        boolean wifiOnly = false;
        boolean chargingOnly = false;
        boolean quietEnabled = false;
        int quietStart = 23 * 60;
        int quietEnd = 7 * 60;

        static Sub from(JSONObject o) {
            Sub s = new Sub();
            if (o == null) return s;
            s.id = o.optString("id", "");
            s.url = o.optString("url", "");
            s.title = o.optString("title", "");
            s.kind = "audio".equalsIgnoreCase(o.optString("kind", "video")) ? "audio" : "video";
            s.saveDir = o.optString("saveDir", "");
            s.lastStatus = o.optString("lastStatus", "");
            s.lastError = o.optString("lastError", "");
            s.intervalMinutes = o.optInt("intervalMinutes", 360);
            s.lastAdded = o.optInt("lastAdded", 0);
            s.enabled = o.optBoolean("enabled", true);
            s.createdAt = o.optLong("createdAt", 0L);
            s.nextRunAt = o.optLong("nextRunAt", 0L);
            s.lastRunAt = o.optLong("lastRunAt", 0L);
            s.includeKeywords.addAll(readKeywords(o.optJSONArray("includeKeywords")));
            s.excludeKeywords.addAll(readKeywords(o.optJSONArray("excludeKeywords")));
            s.minDurationSec = Math.max(0, o.optInt("minDurationSec", 0));
            s.maxDurationSec = Math.max(0, o.optInt("maxDurationSec", 0));
            s.skipShorts = o.optBoolean("skipShorts", false);
            s.skipLiveReplay = o.optBoolean("skipLiveReplay", false);
            int max = o.optInt("maxPerRun", 50);
            s.maxPerRun = max <= 0 ? 50 : Math.min(200, max);
            s.nameTemplate = o.optString("nameTemplate", "");
            s.notifyOnly = o.optBoolean("notifyOnly", false);
            s.wifiOnly = o.optBoolean("wifiOnly", false);
            s.chargingOnly = o.optBoolean("chargingOnly", false);
            s.quietEnabled = o.optBoolean("quietEnabled", false);
            s.quietStart = clampQuietMinutes(o.optInt("quietStart", 23 * 60));
            s.quietEnd = clampQuietMinutes(o.optInt("quietEnd", 7 * 60));
            return s;
        }

        static List<String> readKeywords(JSONArray arr) {
            List<String> out = new ArrayList<>();
            if (arr == null) return out;
            for (int i = 0; i < arr.length() && out.size() < 50; i++) {
                String k = arr.optString(i, "").trim();
                if (!k.isEmpty()) out.add(k);
            }
            return out;
        }

        String displayTitle() {
            String t = title == null ? "" : title.trim();
            return t.isEmpty() ? url : t;
        }
    }

    static final class Sched {
        String id = "";
        String url = "";
        String title = "";
        String kind = "video";
        String saveDir = "";
        String cron = "";
        String timezone = "";
        String status = "pending";
        String taskId = "";
        String error = "";
        boolean enabled = true;
        long runAt = 0L;
        long createdAt = 0L;

        static Sched from(JSONObject o) {
            Sched s = new Sched();
            if (o == null) return s;
            s.id = o.optString("id", "");
            s.url = o.optString("url", "");
            s.title = o.optString("title", "");
            s.kind = "audio".equalsIgnoreCase(o.optString("kind", "video")) ? "audio" : "video";
            s.saveDir = o.optString("saveDir", "");
            s.cron = o.optString("cron", "");
            s.timezone = o.optString("timezone", "");
            s.status = o.optString("status", "pending");
            s.taskId = o.optString("taskId", "");
            s.error = o.optString("error", "");
            s.enabled = o.optBoolean("enabled", true);
            s.runAt = o.optLong("runAt", 0L);
            s.createdAt = o.optLong("createdAt", 0L);
            return s;
        }

        String displayTitle() {
            String t = title == null ? "" : title.trim();
            return t.isEmpty() ? url : t;
        }
    }

    static final class CronInfo {
        boolean ok;
        long nextRunAt;
        String error = "";
    }

    static final class CheckSummary {
        int started;
        int deduped;
        int failed;
        int dueCount;
        int dueErrors;
        String dueError = "";
        boolean forcedFound;
        String forcedStatus = "";
        String forcedError = "";
        int forcedAdded;
        int forcedSkipped;
        boolean dryRun;
        int previewCount;
        int notified;
        int conditionSkipped;
        String blockedReason = "";
        JSONArray previewJobs = new JSONArray();
        JSONArray previewResults = new JSONArray();
        final List<String> previewTitles = new ArrayList<>();
    }

    /** 订阅周期任务执行条件：仅 Wi-Fi / 仅充电 / 夜间静默。返回阻断原因，空串表示可执行。 */
    static String automationCycleBlockReason(Context context) {
        Context app = appContext(context);
        if (app == null) return "";
        SharedPreferences prefs = app.getSharedPreferences("vsp_prefs", Context.MODE_PRIVATE);
        if (prefs.getBoolean("sub_wifi_only", false)
                && !DownloadPolicy.isOnUnmeteredWifi(app)) {
            return "当前为移动网络（订阅已设置仅 Wi-Fi 时执行）";
        }
        if (prefs.getBoolean("sub_charging_only", false)
                && !DownloadPolicy.isCharging(app)) {
            return "设备未在充电（订阅已设置仅充电时执行）";
        }
        if (prefs.getBoolean("sub_quiet_enabled", false)) {
            int start = prefs.getInt("sub_quiet_start", 23 * 60);
            int end = prefs.getInt("sub_quiet_end", 7 * 60);
            if (inQuietHours(start, end)) {
                return "夜间静默时段（" + quietHourLabel(start) + " - " + quietHourLabel(end) + "）";
            }
        }
        return "";
    }

    private static int clampQuietMinutes(int minutes) {
        return Math.max(0, Math.min(24 * 60 - 1, minutes));
    }

    /** 单个订阅自己的执行条件判断；sub 为 null 或未设置任何条件时返回空串（可执行）。 */
    static String subscriptionConditionBlockReason(Context context, Sub sub) {
        if (sub == null) return "";
        if (!sub.wifiOnly && !sub.chargingOnly && !sub.quietEnabled) return "";
        Context app = appContext(context);
        if (app == null) return "";
        if (sub.wifiOnly && !DownloadPolicy.isOnUnmeteredWifi(app)) {
            return "当前为移动网络（该订阅设置了仅 Wi-Fi 时执行）";
        }
        if (sub.chargingOnly && !DownloadPolicy.isCharging(app)) {
            return "设备未在充电（该订阅设置了仅充电时执行）";
        }
        if (sub.quietEnabled && inQuietHours(sub.quietStart, sub.quietEnd)) {
            return "夜间静默时段（" + quietHourLabel(sub.quietStart) + " - "
                    + quietHourLabel(sub.quietEnd) + "）";
        }
        return "";
    }

    /**
     * 旧版全局执行条件（sub_wifi_only 等）一次性迁移到每个订阅。
     * 迁移完成后写入 sub_cond_migrated 标记；任何异常都静默处理，不阻塞订阅检查。
     */
    static void migrateLegacyGlobalConditions(Context context) {
        Context app = appContext(context);
        if (app == null) return;
        SharedPreferences prefs = app.getSharedPreferences("vsp_prefs", Context.MODE_PRIVATE);
        if (prefs.getBoolean("sub_cond_migrated", false)) return;
        try {
            prefs.edit().putBoolean("sub_cond_migrated", true).apply();
            boolean wifi = prefs.getBoolean("sub_wifi_only", false);
            boolean charging = prefs.getBoolean("sub_charging_only", false);
            boolean quiet = prefs.getBoolean("sub_quiet_enabled", false);
            if (!wifi && !charging && !quiet) return;
            int start = prefs.getInt("sub_quiet_start", 23 * 60);
            int end = prefs.getInt("sub_quiet_end", 7 * 60);
            for (Sub s : listSubscriptions(app)) {
                if (s == null || s.id.isEmpty()) continue;
                try {
                    setSubscriptionConditions(app, s, wifi, charging, quiet, start, end);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 只更新订阅的执行条件，其余字段保持不变。 */
    static Sub setSubscriptionConditions(Context context, Sub sub, boolean wifiOnly,
                                         boolean chargingOnly, boolean quietEnabled,
                                         int quietStart, int quietEnd) throws Exception {
        PyObject vsp = ensureEngine(context);
        JSONObject req = new JSONObject();
        req.put("url", sub.url);
        req.put("title", sub.title);
        req.put("kind", sub.kind);
        req.put("saveDir", sub.saveDir);
        req.put("intervalMinutes", sub.intervalMinutes);
        req.put("enabled", sub.enabled);
        req.put("runNow", false);
        req.put("nowMs", System.currentTimeMillis());
        req.put("includeKeywords", new JSONArray(sub.includeKeywords));
        req.put("excludeKeywords", new JSONArray(sub.excludeKeywords));
        req.put("minDurationSec", sub.minDurationSec);
        req.put("maxDurationSec", sub.maxDurationSec);
        req.put("skipShorts", sub.skipShorts);
        req.put("skipLiveReplay", sub.skipLiveReplay);
        req.put("maxPerRun", sub.maxPerRun);
        req.put("nameTemplate", sub.nameTemplate == null ? "" : sub.nameTemplate);
        req.put("notifyOnly", sub.notifyOnly);
        req.put("wifiOnly", wifiOnly);
        req.put("chargingOnly", chargingOnly);
        req.put("quietEnabled", quietEnabled);
        req.put("quietStart", clampQuietMinutes(quietStart));
        req.put("quietEnd", clampQuietMinutes(quietEnd));
        return Sub.from(new JSONObject(
                vsp.callAttr("upsert_subscription", req.toString()).toString()));
    }

    static String quietHourLabel(int minutes) {
        int m = Math.max(0, Math.min(24 * 60 - 1, minutes));
        return String.format(java.util.Locale.ROOT, "%02d:%02d", m / 60, m % 60);
    }

    /** 解析 "HH:mm" 为当天分钟数；非法输入返回 -1。 */
    static int quietMinutesFromText(String text) {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return -1;
        if (t.matches("\\d{1,2}:\\d{2}")) {
            String[] parts = t.split(":");
            try {
                int h = Integer.parseInt(parts[0]);
                int m = Integer.parseInt(parts[1]);
                if (h >= 0 && h < 24 && m >= 0 && m < 60) return h * 60 + m;
            } catch (Throwable ignored) {
            }
            return -1;
        }
        if (t.matches("\\d{3,4}")) {
            try {
                int v = Integer.parseInt(t);
                int h = v / 100;
                int m = v % 100;
                if (h >= 0 && h < 24 && m >= 0 && m < 60) return h * 60 + m;
            } catch (Throwable ignored) {
            }
            return -1;
        }
        return -1;
    }

    static boolean inQuietHours(int startMinutes, int endMinutes) {
        int start = Math.max(0, Math.min(24 * 60 - 1, startMinutes));
        int end = Math.max(0, Math.min(24 * 60 - 1, endMinutes));
        if (start == end) return false;
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int cur = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60
                + cal.get(java.util.Calendar.MINUTE);
        if (start < end) return cur >= start && cur < end;
        return cur >= start || cur < end;
    }

    

    static void run(final Task task, final Done done) {
        WORKER.execute(() -> {
            String error = null;
            try {
                task.run();
            } catch (Throwable t) {
                error = friendlyError(t);
            }
            final String err = error;
            if (done != null) MAIN.post(() -> done.onDone(err));
        });
    }

    static void run(Task task) {
        run(task, null);
    }

                                   
    static void runCheck(Context context, final CheckCallback cb) {
        runCheckInternal(context, "", false, cb);
    }

                                                         
    static void runPreviewCheck(Context context, final CheckCallback cb) {
        runCheckInternal(context, "", true, cb);
    }

    static void runPreviewSubscriptionNow(Context context, String subId, final CheckCallback cb) {
        runCheckInternal(context, subId, true, cb);
    }

    private static void runCheckInternal(Context context, String forceSubId, boolean dryRun,
                                         final CheckCallback cb) {
        final Context app = appContext(context);
        final String forced = forceSubId == null ? "" : forceSubId.trim();
        WORKER.execute(() -> {
            CheckSummary summary = null;
            String error = null;
            try {
                summary = checkDueNow(app, forced, dryRun);
            } catch (Throwable t) {
                error = friendlyError(t);
            }
            final CheckSummary s = summary;
            final String e = error;
            if (cb != null) MAIN.post(() -> cb.onDone(s, e));
        });
    }

                                                               
    static void runSubscriptionNow(Context context, String subId, final CheckCallback cb) {
        runCheckInternal(context, subId, false, cb);
    }

                                   
    static void requestCheck(Context context) {
        if (!EngineRuntime.isReady()) return;
        if (!CHECK_QUEUED.compareAndSet(false, true)) return;
        final Context app = appContext(context);
        WORKER.execute(() -> {
            try {
                checkDueNow(app, "");
            } catch (Throwable ignored) {
            } finally {
                CHECK_QUEUED.set(false);
            }
        });
    }

                                                                        
    static void runDueCheckAsync(Context context, final Runnable onComplete) {
        final Context app = appContext(context);
        WORKER.execute(() -> {
            try {
                checkDueNow(app, "");
            } catch (Throwable ignored) {
            } finally {
                if (onComplete != null) {
                    try {
                        onComplete.run();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

                               
    static void onEngineReady(Context context) {
        final Context app = appContext(context);
        WORKER.execute(() -> {
            try {
                checkDueNow(app, "");
            } catch (Throwable ignored) {
                try {
                    scheduleNextAlarm(app);
                } catch (Throwable ignored2) {
                }
            }
        });
    }

    

    private static Context appContext(Context context) {
        if (context == null) return null;
        Context app = context.getApplicationContext();
        return app != null ? app : context;
    }

    private static volatile PyObject vspModule;

    private static PyObject ensureEngine(Context context) throws Exception {
        Context app = appContext(context);
        if (!EngineRuntime.isReady()) {
            if (app == null || !EngineRuntime.ensureStarted(app)) {
                String err = EngineRuntime.getInitError();
                throw new Exception(err.isEmpty() ? "Python 引擎尚未就绪" : err);
            }
        }
        PyObject cached = vspModule;
        if (cached != null) return cached;
        PyObject m = Python.getInstance().getModule("vsp");
        vspModule = m;
        return m;
    }

    private static String pairKey(String url, String formatId) {
        return (url == null ? "" : url.trim()) + "\u0000"
                + (formatId == null ? "" : formatId.trim());
    }

    private static void ackJob(PyObject vsp, String jobId, String taskId, String status, String error) {
        if (vsp == null || jobId == null || jobId.isEmpty()) return;
        try {
            vsp.callAttr("ack_job", jobId,
                    taskId == null ? "" : taskId,
                    status == null ? "done" : status,
                    error == null ? "" : error);
        } catch (Throwable ignored) {
        }
    }

    static String friendlyError(Throwable e) {
        if (e == null) return "未知错误";
        String msg = e.getMessage();
        if (msg == null) msg = e.toString();
        int idx = msg.lastIndexOf("Exception: ");
        if (idx >= 0) msg = msg.substring(idx + 11);
        msg = msg.trim();
        if (msg.isEmpty()) msg = "未知错误";
        if (msg.length() > 300) msg = msg.substring(0, 300) + "…";
        return msg;
    }

    

    static List<Sub> listSubscriptionsLocalSnapshot(Context context) {
        List<Sub> out = new ArrayList<>();
        Context app = appContext(context);
        if (app == null) return out;
        java.io.File file = null;
        try {
            java.io.File extDl = app.getExternalFilesDir("Download");
            if (extDl != null) {
                java.io.File cand = new java.io.File(new java.io.File(extDl, "VSP解析"), "vsp_automation.json");
                if (candFileExists(cand)) file = cand;
            }
            if (file == null) {
                java.io.File root = app.getExternalFilesDir(null);
                if (root != null && root.isDirectory()) {
                    java.io.File[] lv1 = root.listFiles();
                    if (lv1 != null) {
                        for (java.io.File d1 : lv1) {
                            if (!d1.isDirectory()) continue;
                            java.io.File direct = new java.io.File(d1, "vsp_automation.json");
                            if (candFileExists(direct)) { file = direct; break; }
                            java.io.File[] lv2 = d1.listFiles();
                            if (lv2 != null) {
                                for (java.io.File d2 : lv2) {
                                    if (!d2.isDirectory()) continue;
                                    java.io.File cand = new java.io.File(d2, "vsp_automation.json");
                                    if (candFileExists(cand)) { file = cand; break; }
                                }
                            }
                            if (file != null) break;
                        }
                    }
                }
            }
            if (file == null) {
                java.io.File internal = new java.io.File(app.getFilesDir(), "vsp_automation.json");
                if (candFileExists(internal)) file = internal;
            }
            if (file == null) return out;
            java.io.FileInputStream fis = new java.io.FileInputStream(file);
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
                JSONObject root = new JSONObject(new String(bos.toByteArray(), "UTF-8"));
                JSONArray arr = root.optJSONArray("subscriptions");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o != null) out.add(Sub.from(o));
                    }
                }
            } finally {
                try { fis.close(); } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static boolean candFileExists(java.io.File f) {
        return f != null && f.isFile() && f.length() > 0;
    }

    static List<Sub> listSubscriptions(Context context) throws Exception {
        PyObject vsp = ensureEngine(context);
        JSONArray arr = new JSONArray(vsp.callAttr("get_subscriptions").toString());
        List<Sub> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) out.add(Sub.from(o));
        }
        return out;
    }

    static List<Sched> listSchedules(Context context) throws Exception {
        PyObject vsp = ensureEngine(context);
        JSONArray arr = new JSONArray(vsp.callAttr("get_schedules").toString());
        List<Sched> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) out.add(Sched.from(o));
        }
        return out;
    }

    static int pendingJobCount(Context context) throws Exception {
        PyObject vsp = ensureEngine(context);
        JSONArray arr = new JSONArray(vsp.callAttr("list_pending_jobs").toString());
        return arr.length();
    }

     
                                      
                                         
     
    static Sub saveSubscription(Context context, Sub old, String url, String title, String kind,
                                String saveDir, int intervalMinutes, boolean enabled,
                                boolean runNow) throws Exception {
        return saveSubscription(context, old, url, title, kind, saveDir, intervalMinutes, enabled,
                runNow, null, null, 0, 0, false, false, 50, "", false);
    }

    static Sub saveSubscription(Context context, Sub old, String url, String title, String kind,
                                String saveDir, int intervalMinutes, boolean enabled,
                                boolean runNow, List<String> includeKeywords,
                                List<String> excludeKeywords, int minDurationSec, int maxDurationSec,
                                boolean skipShorts, boolean skipLiveReplay, int maxPerRun,
                                String nameTemplate) throws Exception {
        return saveSubscription(context, old, url, title, kind, saveDir, intervalMinutes, enabled,
                runNow, includeKeywords, excludeKeywords, minDurationSec, maxDurationSec,
                skipShorts, skipLiveReplay, maxPerRun, nameTemplate, false);
    }

     
                                              
                                  
     
    static Sub saveSubscription(Context context, Sub old, String url, String title, String kind,
                                String saveDir, int intervalMinutes, boolean enabled,
                                boolean runNow, List<String> includeKeywords,
                                List<String> excludeKeywords, int minDurationSec, int maxDurationSec,
                                boolean skipShorts, boolean skipLiveReplay, int maxPerRun,
                                String nameTemplate, boolean notifyOnly) throws Exception {
        PyObject vsp = ensureEngine(context);
        JSONObject req = new JSONObject();
        req.put("url", url == null ? "" : url.trim());
        req.put("title", title == null ? "" : title.trim());
        req.put("kind", "audio".equalsIgnoreCase(kind) ? "audio" : "video");
        req.put("saveDir", saveDir == null ? "" : saveDir.trim());
        req.put("intervalMinutes", Math.max(15, Math.min(10080, intervalMinutes)));
        req.put("enabled", enabled);
        req.put("runNow", runNow);
        req.put("nowMs", System.currentTimeMillis());
        req.put("includeKeywords", new JSONArray(includeKeywords == null ? new ArrayList<String>() : includeKeywords));
        req.put("excludeKeywords", new JSONArray(excludeKeywords == null ? new ArrayList<String>() : excludeKeywords));
        req.put("minDurationSec", Math.max(0, Math.min(7 * 86400, minDurationSec)));
        req.put("maxDurationSec", Math.max(0, Math.min(7 * 86400, maxDurationSec)));
        req.put("skipShorts", skipShorts);
        req.put("skipLiveReplay", skipLiveReplay);
        req.put("maxPerRun", Math.max(1, Math.min(200, maxPerRun <= 0 ? 50 : maxPerRun)));
        req.put("notifyOnly", notifyOnly);
        String tpl = nameTemplate == null ? "" : nameTemplate.trim();
        if (tpl.length() > 200) tpl = tpl.substring(0, 200);
        req.put("nameTemplate", tpl);
        Sub saved = Sub.from(new JSONObject(
                vsp.callAttr("upsert_subscription", req.toString()).toString()));
        if (old != null && !old.id.isEmpty() && !old.id.equals(saved.id)
                && !old.url.equalsIgnoreCase(saved.url)) {
            try {
                vsp.callAttr("remove_subscription", old.id);
            } catch (Throwable ignored) {
            }
        }
        return saved;
    }

                                                  
    static Sub setSubscriptionEnabled(Context context, Sub sub, boolean enabled) throws Exception {
        PyObject vsp = ensureEngine(context);
        JSONObject req = new JSONObject();
        req.put("url", sub.url);
        req.put("title", sub.title);
        req.put("kind", sub.kind);
        req.put("saveDir", sub.saveDir);
        req.put("intervalMinutes", sub.intervalMinutes);
        req.put("enabled", enabled);
        req.put("runNow", false);
        req.put("nowMs", System.currentTimeMillis());
        req.put("includeKeywords", new JSONArray(sub.includeKeywords));
        req.put("excludeKeywords", new JSONArray(sub.excludeKeywords));
        req.put("minDurationSec", sub.minDurationSec);
        req.put("maxDurationSec", sub.maxDurationSec);
        req.put("skipShorts", sub.skipShorts);
        req.put("skipLiveReplay", sub.skipLiveReplay);
        req.put("maxPerRun", sub.maxPerRun);
        req.put("nameTemplate", sub.nameTemplate == null ? "" : sub.nameTemplate);
        req.put("notifyOnly", sub.notifyOnly);
        return Sub.from(new JSONObject(
                vsp.callAttr("upsert_subscription", req.toString()).toString()));
    }

    static boolean removeSubscription(Context context, String id) throws Exception {
        PyObject vsp = ensureEngine(context);
        String res = String.valueOf(vsp.callAttr("remove_subscription", id == null ? "" : id));
        return "true".equalsIgnoreCase(res) || "1".equals(res);
    }

                                     
    static String removeSubscriptionForUndo(Context context, String id) throws Exception {
        PyObject vsp = ensureEngine(context);
        String res = String.valueOf(vsp.callAttr("remove_subscription_ex", id == null ? "" : id));
        if (res == null || "null".equals(res) || res.trim().isEmpty()) return "";
        return res;
    }

    static boolean restoreSubscription(Context context, String raw) throws Exception {
        PyObject vsp = ensureEngine(context);
        String res = String.valueOf(vsp.callAttr("restore_subscription", raw == null ? "" : raw));
        return "true".equalsIgnoreCase(res) || "1".equals(res);
    }

    static Sched addSchedule(Context context, String url, String title, String kind,
                             long runAtMs, String cron, String timezone) throws Exception {
        return saveSchedule(context, "", url, title, kind, runAtMs, cron, timezone);
    }

    static Sched updateSchedule(Context context, String id, String url, String title, String kind,
                                long runAtMs, String cron, String timezone) throws Exception {
        return saveSchedule(context, id, url, title, kind, runAtMs, cron, timezone);
    }

    private static Sched saveSchedule(Context context, String id, String url, String title,
                                      String kind, long runAtMs, String cron,
                                      String timezone) throws Exception {
        PyObject vsp = ensureEngine(context);
        JSONObject req = new JSONObject();
        req.put("url", url == null ? "" : url.trim());
        req.put("title", title == null ? "" : title.trim());
        req.put("kind", "audio".equalsIgnoreCase(kind) ? "audio" : "video");
        req.put("saveDir", "");
        req.put("nowMs", System.currentTimeMillis());
        String c = cron == null ? "" : cron.trim();
        if (!c.isEmpty()) {
            String tz = timezone == null || timezone.trim().isEmpty()
                    ? DEFAULT_TIMEZONE : timezone.trim();
            req.put("cron", c);
            req.put("timezone", tz);
        } else {
            req.put("runAt", runAtMs);
        }
        boolean editing = id != null && !id.trim().isEmpty();
        if (editing) req.put("id", id.trim());
        String method = editing ? "update_schedule" : "add_schedule";
        return Sched.from(new JSONObject(
                vsp.callAttr(method, req.toString()).toString()));
    }

    static boolean removeSchedule(Context context, String id) throws Exception {
        PyObject vsp = ensureEngine(context);
        String res = String.valueOf(vsp.callAttr("remove_schedule", id == null ? "" : id));
        return "true".equalsIgnoreCase(res) || "1".equals(res);
    }

                                       
    static String removeScheduleForUndo(Context context, String id) throws Exception {
        PyObject vsp = ensureEngine(context);
        String res = String.valueOf(vsp.callAttr("remove_schedule_ex", id == null ? "" : id));
        if (res == null || "null".equals(res) || res.trim().isEmpty()) return "";
        return res;
    }

    static boolean restoreSchedule(Context context, String raw) throws Exception {
        PyObject vsp = ensureEngine(context);
        String res = String.valueOf(vsp.callAttr("restore_schedule", raw == null ? "" : raw));
        return "true".equalsIgnoreCase(res) || "1".equals(res);
    }

    static Sched setScheduleEnabled(Context context, Sched sched, boolean enabled) throws Exception {
        PyObject vsp = ensureEngine(context);
        String res = String.valueOf(vsp.callAttr("set_schedule_enabled",
                sched == null ? "" : sched.id, enabled, System.currentTimeMillis()));
        return Sched.from(new JSONObject(res));
    }

    static CronInfo cronNext(Context context, String expression, String timezone,
                             long afterMs) throws Exception {
        PyObject vsp = ensureEngine(context);
        String tz = timezone == null || timezone.trim().isEmpty()
                ? DEFAULT_TIMEZONE : timezone.trim();
        long after = afterMs > 0 ? afterMs : System.currentTimeMillis();
        JSONObject o = new JSONObject(String.valueOf(vsp.callAttr("cron_next_json",
                expression == null ? "" : expression.trim(), tz, after)));
        CronInfo info = new CronInfo();
        info.ok = o.optBoolean("ok", false);
        info.nextRunAt = o.optLong("nextRunAt", 0L);
        info.error = o.optString("error", "");
        return info;
    }

    

    private static CheckSummary checkDueNow(Context context, String forceSubId) throws Exception {
        return checkDueNow(context, forceSubId, false);
    }

    private static CheckSummary checkDueNow(Context context, String forceSubId, boolean dryRun)
            throws Exception {
        final Context app = appContext(context);
        final CheckSummary summary = new CheckSummary();
        summary.dryRun = dryRun;
        final String forced = forceSubId == null ? "" : forceSubId.trim();
        if (!dryRun && forced.isEmpty()) {
            // 旧版全局执行条件一次性迁移到各订阅（幂等，内部有标记）
            try {
                migrateLegacyGlobalConditions(app);
            } catch (Throwable ignored) {
            }
        }
        try {
            PyObject vsp = ensureEngine(app);
            String tasksJson = vsp.callAttr("get_tasks").toString();
            JSONArray tasks = new JSONArray(tasksJson);
            JSONArray activeJson = new JSONArray();
            Map<String, String> activeMap = new LinkedHashMap<>();
            for (int i = 0; i < tasks.length(); i++) {
                JSONObject t = tasks.optJSONObject(i);
                if (t == null) continue;
                String st = t.optString("status", "");
                if (!"running".equals(st) && !"paused".equals(st)) continue;
                String url = t.optString("url", "").trim();
                String fmt = t.optString("formatId", "").trim();
                if (url.isEmpty() || fmt.isEmpty()) continue;
                JSONObject pair = new JSONObject();
                pair.put("url", url);
                pair.put("formatId", fmt);
                activeJson.put(pair);
                String key = pairKey(url, fmt);
                if (!activeMap.containsKey(key)) {
                    activeMap.put(key, t.optString("taskId", ""));
                }
            }

            String resultJson = vsp.callAttr(dryRun ? "preview_due_jobs" : "collect_due_jobs",
                    activeJson.toString(),
                    EngineRuntime.getSaveDir(),
                    forced,
                    System.currentTimeMillis()).toString();
            JSONObject collected = new JSONObject(resultJson);
            JSONArray jobs = collected.optJSONArray("jobs");
            if (jobs == null) jobs = new JSONArray();
            JSONArray results = collected.optJSONArray("results");
            if (results == null) results = new JSONArray();
            summary.dueCount = results.length();

            SharedPreferences prefs = app.getSharedPreferences("vsp_prefs", Context.MODE_PRIVATE);
            String nameTemplate = prefs.getString("name_template", "{title} [{quality}]");

            Map<String, Sub> condSubs = new LinkedHashMap<>();
            try {
                for (Sub s : listSubscriptions(app)) {
                    if (s != null && !s.id.isEmpty()) condSubs.put(s.id, s);
                }
            } catch (Throwable ignored) {
            }

            if (!dryRun) {
                for (int i = 0; i < jobs.length(); i++) {
                JSONObject job = jobs.optJSONObject(i);
                if (job == null) continue;
                String jobId = job.optString("jobId", "").trim();
                String url = job.optString("url", "").trim();
                String fmt = job.optString("formatId", "best").trim();
                if (fmt.isEmpty()) fmt = "best";
                if (jobId.isEmpty() || url.isEmpty()) continue;
                // 订阅自身执行条件不满足：不确认、不入库，job 留在待处理队列，
                // 条件恢复后的下一轮自动重试（与旧版整轮阻断的语义一致）
                if (forced.isEmpty()) {
                    Sub condSub = condSubs.get(job.optString("subscriptionId", "").trim());
                    if (!subscriptionConditionBlockReason(app, condSub).isEmpty()) {
                        summary.conditionSkipped++;
                        continue;
                    }
                }
                String title = job.optString("title", "").trim();
                if (title.isEmpty()) title = "自动化下载";
                if (job.optBoolean("notifyOnly", false)) {
                    addInboxItem(app, job, "unread");
                    ackJob(vsp, jobId, "", "done", "");
                    summary.notified++;
                    if (summary.previewTitles.size() < 5) summary.previewTitles.add(title);
                    continue;
                }
                String key = pairKey(url, fmt);
                String existingTask = activeMap.get(key);
                if (existingTask != null) {
                    ackJob(vsp, jobId, existingTask, "done", "");
                    summary.deduped++;
                    continue;
                }
                String source = job.optString("source", "").trim();
                if (source.isEmpty()) source = "automation";
                String jobTemplate = job.optString("nameTemplate", "").trim();
                if (jobTemplate.isEmpty()) jobTemplate = nameTemplate;
                String jobUploader = job.optString("uploader", "");
                try {
                    String taskId = String.valueOf(vsp.callAttr("start_download",
                            url, fmt, title, "", false, "", jobUploader, source, jobTemplate));
                    if (taskId == null || taskId.trim().isEmpty() || "None".equals(taskId)) {
                        throw new Exception("下载引擎没有返回任务编号");
                    }
                    activeMap.put(key, taskId);
                    addInboxItem(app, job, "queued", taskId);
                    ackJob(vsp, jobId, taskId, "done", "");
                    summary.started++;
                } catch (Throwable t) {
                    String msg = friendlyError(t);
                    addInboxItem(app, job, "failed");
                    summary.failed++;
                    ackJob(vsp, jobId, "", "error", msg);
                }
            }
            }

            if (dryRun) {
                JSONArray previewJobs = collected.optJSONArray("previewJobs");
                if (previewJobs != null) {
                    summary.previewJobs = previewJobs;
                    summary.previewCount = previewJobs.length();
                    for (int i = 0; i < previewJobs.length(); i++) {
                        JSONObject j = previewJobs.optJSONObject(i);
                        if (j == null) continue;
                        String t = j.optString("title", "").trim();
                        if (t.isEmpty()) t = j.optString("url", "").trim();
                        if (!t.isEmpty() && summary.previewTitles.size() < 12) {
                            summary.previewTitles.add(t);
                        }
                    }
                }
                summary.previewResults = results;
            }

            for (int i = 0; i < results.length(); i++) {
                JSONObject r = results.optJSONObject(i);
                if (r == null) continue;
                String status = r.optString("status", "");
                String err = r.optString("error", "").trim();
                if ("error".equals(status)) {
                    summary.dueErrors++;
                    if (summary.dueError.isEmpty() && !err.isEmpty()) summary.dueError = err;
                }
                if (!forced.isEmpty()
                        && "subscription".equals(r.optString("type", ""))
                        && forced.equals(r.optString("id", ""))) {
                    summary.forcedFound = true;
                    summary.forcedStatus = status;
                    summary.forcedError = err;
                    summary.forcedAdded = r.optInt("added", 0);
                    summary.forcedSkipped = r.optInt("skipped", 0);
                }
            }

            if (!dryRun) {
                if (summary.notified > 0) {
                    StringBuilder body = new StringBuilder();
                    body.append("订阅发现 ").append(summary.notified).append(" 条新内容：");
                    for (int i = 0; i < summary.previewTitles.size(); i++) {
                        if (i > 0) body.append("、");
                        body.append(summary.previewTitles.get(i));
                    }
                    if (summary.notified > summary.previewTitles.size()) {
                        body.append(" 等");
                    }
                    if (summary.conditionSkipped > 0) {
                        body.append("；另有 ").append(summary.conditionSkipped)
                                .append(" 条因订阅执行条件未满足而暂缓");
                    }
                    notifyEvent(app, "订阅更新提醒", body.toString(), true, true,
                            inboxUnreadCount(app));
                }
                if (summary.failed > 0 || summary.dueErrors > 0) {
                    StringBuilder body = new StringBuilder();
                    if (summary.failed > 0) body.append("有 ").append(summary.failed).append(" 个任务入队失败");
                    if (summary.dueErrors > 0) {
                        if (body.length() > 0) body.append("；");
                        body.append(summary.dueErrors).append(" 个订阅/定时检查失败");
                        if (!summary.dueError.isEmpty()) body.append("：").append(summary.dueError);
                    }
                    notifyEvent(app, "自动化下载异常", body.toString(), false, false, 0);
                }
            }
        } finally {
            if (!dryRun) {
                try {
                    scheduleNextAlarm(app);
                } catch (Throwable ignored) {
                }
                if (summary.started > 0) {
                    try {
                        DownloadService.ensureStarted(app);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return summary;
    }

    private static void notifyEvent(Context context, String title, String body, boolean success,
                                    boolean openInbox, int badgeCount) {
        if (context == null || body == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && context.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return;
            }
            NotificationManager nm = (NotificationManager) context.getSystemService(
                    Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String channelId = openInbox ? "vsp_inbox_updates" : "vsp_download_done";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (openInbox) {
                    NotificationChannel ch = new NotificationChannel(channelId,
                            "订阅更新提醒", NotificationManager.IMPORTANCE_DEFAULT);
                    ch.setDescription("订阅发现新内容时提醒，点击直达更新收件箱");
                    ch.setShowBadge(true);
                    nm.createNotificationChannel(ch);
                } else {
                    NotificationChannel ch = new NotificationChannel(channelId,
                            "下载完成与自动化提醒", NotificationManager.IMPORTANCE_DEFAULT);
                    ch.setDescription("下载完成、错误以及自动化订阅提醒");
                    ch.setShowBadge(false);
                    nm.createNotificationChannel(ch);
                }
            }
            Intent open = new Intent(context, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (openInbox) open.putExtra("open_inbox", true);
            else open.putExtra("open_automation", true);
            int flags = Build.VERSION.SDK_INT >= 31
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(context,
                    openInbox ? 0x56530003 : (success ? 0x56530001 : 0x56530002), open, flags);
            androidx.core.app.NotificationCompat.Builder b =
                    new androidx.core.app.NotificationCompat.Builder(context, channelId);
            b.setSmallIcon(R.drawable.ic_stat_vsp)
                    .setContentTitle("VSP解析 · " + title)
                    .setContentText(body)
                    .setStyle(new androidx.core.app.NotificationCompat.BigTextStyle().bigText(body))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setWhen(System.currentTimeMillis())
                    .setCategory(androidx.core.app.NotificationCompat.CATEGORY_STATUS);
            if (openInbox && badgeCount > 0) {
                b.setNumber(badgeCount)
                        .setBadgeIconType(androidx.core.app.NotificationCompat.BADGE_ICON_SMALL);
            }
            nm.notify(openInbox ? 0x1205 : (success ? 0x1203 : 0x1204), b.build());
        } catch (Throwable ignored) {
        }
    }

                                                    
    static JSONObject enqueueJobs(Context context, JSONArray jobs) throws Exception {
        return enqueueJobs(context, jobs, null, null);
    }

    static JSONObject enqueueJobs(Context context, JSONArray jobs, JSONArray allPreviewJobs,
                                  JSONArray previewResults) throws Exception {
        Context app = appContext(context);
        PyObject vsp = ensureEngine(app);
        JSONArray arr = jobs == null ? new JSONArray() : jobs;
        JSONObject out = new JSONObject(vsp.callAttr("enqueue_jobs", arr.toString(),
                allPreviewJobs == null ? "" : allPreviewJobs.toString(),
                previewResults == null ? "" : previewResults.toString(),
                System.currentTimeMillis()).toString());
        if (out.optInt("added", 0) > 0) {
            try {
                scheduleNextAlarm(app);
            } catch (Throwable ignored) {
            }
            try {
                DownloadService.ensureStarted(app);
            } catch (Throwable ignored) {
            }
            try {
                requestCheck(app);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

                                                              
    static JSONObject retryFailedHistory(Context context, String runId) throws Exception {
        Context app = appContext(context);
        PyObject vsp = ensureEngine(app);
        JSONObject out = new JSONObject(String.valueOf(vsp.callAttr(
                "retry_failed_automation_history", runId == null ? "" : runId)));
        if (out.optInt("requeued", 0) > 0 || out.optInt("added", 0) > 0) {
            try {
                DownloadService.ensureStarted(app);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    

    static JSONArray listHistory(Context context, int limit) throws Exception {
        PyObject vsp = ensureEngine(context);
        return new JSONArray(vsp.callAttr("get_automation_history", limit).toString());
    }

    static boolean removeHistory(Context context, String runId) throws Exception {
        PyObject vsp = ensureEngine(context);
        String res = String.valueOf(vsp.callAttr("remove_automation_history",
                runId == null ? "" : runId));
        return "true".equalsIgnoreCase(res) || "1".equals(res);
    }

    static boolean clearHistory(Context context) throws Exception {
        PyObject vsp = ensureEngine(context);
        String res = String.valueOf(vsp.callAttr("clear_automation_history"));
        return "true".equalsIgnoreCase(res) || "1".equals(res);
    }

    

    private static final String INBOX_PREFS = "vsp_automation_inbox";
    private static final String INBOX_KEY = "items";
    private static final int INBOX_LIMIT = 200;
    private static final Object INBOX_LOCK = new Object();

    // 收件箱内存缓存：所有读写都在 INBOX_LOCK 下进行，持久化由单线程后台合并写入，
    // 避免多次刷新/对账时反复解析 JSON 并在主线程序列化整表。
    @android.annotation.SuppressLint("StaticFieldLeak")
    private static Context inboxCacheApp;
    private static JSONArray inboxCache;
    private static boolean inboxWriteScheduled;
    private static boolean inboxWriteDirty;
    private static final java.util.concurrent.ExecutorService INBOX_WRITER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "vsp-inbox-writer");
                t.setDaemon(true);
                return t;
            });

    private static JSONArray loadInboxFromDisk(Context app) {
        JSONArray out = new JSONArray();
        if (app == null) return out;
        try {
            SharedPreferences sp = app.getSharedPreferences(INBOX_PREFS, Context.MODE_PRIVATE);
            String raw = sp.getString(INBOX_KEY, "");
            if (raw == null || raw.trim().isEmpty()) return out;
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) out.put(o);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 获取内部可写收件箱数组（调用方必须持有 INBOX_LOCK）。 */
    private static JSONArray readInboxLocked(Context app) {
        if (app == null) return new JSONArray();
        if (inboxCache == null || inboxCacheApp != app) {
            inboxCacheApp = app.getApplicationContext() != null ? app.getApplicationContext() : app;
            inboxCache = loadInboxFromDisk(app);
            inboxWriteDirty = false;
        }
        return inboxCache;
    }

    private static void writeInboxLocked(Context app, JSONArray arr) {
        if (app == null) return;
        inboxCacheApp = app.getApplicationContext() != null ? app.getApplicationContext() : app;
        inboxCache = arr == null ? new JSONArray() : arr;
        scheduleInboxPersistLocked(app);
    }

    private static void scheduleInboxPersistLocked(final Context app) {
        inboxWriteDirty = true;
        if (inboxWriteScheduled) return;
        inboxWriteScheduled = true;
        try {
            INBOX_WRITER.execute(() -> {
                while (true) {
                    String payload;
                    synchronized (INBOX_LOCK) {
                        if (!inboxWriteDirty || inboxCacheApp != app) {
                            inboxWriteDirty = false;
                            inboxWriteScheduled = false;
                            return;
                        }
                        inboxWriteDirty = false;
                        try {
                            payload = inboxCache == null ? "[]" : inboxCache.toString();
                        } catch (Throwable t) {
                            payload = "[]";
                        }
                    }
                    try {
                        SharedPreferences sp = app.getSharedPreferences(INBOX_PREFS, Context.MODE_PRIVATE);
                        sp.edit().putString(INBOX_KEY, payload).commit();
                    } catch (Throwable ignored) {
                    }
                    synchronized (INBOX_LOCK) {
                        if (!inboxWriteDirty) {
                            inboxWriteScheduled = false;
                            return;
                        }
                    }
                }
            });
        } catch (Throwable t) {
            inboxWriteScheduled = false;
        }
    }

    /** 切后台前兜底：在写入单线程末尾同步 commit 一次未落盘快照，防止进程被杀丢变更。 */
    public static void flushInboxAsync(Context context) {
        final Context app = appContext(context);
        if (app == null) return;
        try {
            INBOX_WRITER.execute(() -> {
                String payload = null;
                synchronized (INBOX_LOCK) {
                    if (inboxCacheApp == app && inboxCache != null && inboxWriteDirty) {
                        try {
                            payload = inboxCache.toString();
                        } catch (Throwable ignored) {
                        }
                        inboxWriteDirty = false;
                    }
                }
                if (payload != null) {
                    try {
                        app.getSharedPreferences(INBOX_PREFS, Context.MODE_PRIVATE)
                                .edit().putString(INBOX_KEY, payload).commit();
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** 返回独立副本，避免外部持有内部缓存引用；读取不会触发磁盘 I/O。 */
    private static JSONArray snapshotInboxLocked(Context app) {
        JSONArray arr = readInboxLocked(app);
        try {
            return new JSONArray(arr.toString());
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    private static String inboxItemId(String jobId, String subId, String url, String fmt) {
        String jid = jobId == null ? "" : jobId.trim();
        if (!jid.isEmpty()) return jid;
        String key = (subId == null ? "" : subId.trim()) + "|"
                + (url == null ? "" : url.trim()) + "|" + (fmt == null ? "" : fmt.trim());
        return "inbox-" + Integer.toHexString(key.hashCode());
    }

    private static boolean isQueuedStatus(String status) {
        return "queued".equals(status) || "downloading".equals(status) || "pending".equals(status);
    }

    private static String normalizeNewInboxStatus(String status) {
        if (isQueuedStatus(status)) return "queued";
        if ("downloaded".equals(status) || "failed".equals(status)
                || "ignored".equals(status) || "read".equals(status)) {
            return status;
        }
        return "unread";
    }

    /** 按新状态更新收件箱条目状态；unread 不会覆盖已下载/已忽略/下载中。 */
    private static void applyInboxStatus(JSONObject o, String status, String taskId, long now) {
        if (o == null) return;
        String oldStatus = o.optString("status", "");
        try {
            if (isQueuedStatus(status)) {
                o.put("status", "queued");
                o.put("queuedAt", now);
                o.put("lastError", "");
                if (taskId != null && !taskId.isEmpty()) o.put("taskId", taskId);
            } else if ("downloaded".equals(status)) {
                o.put("status", "downloaded");
                o.put("lastError", "");
                if (taskId != null && !taskId.isEmpty()) o.put("taskId", taskId);
            } else if ("failed".equals(status)) {
                o.put("status", "failed");
                if (!o.has("lastError") || o.optString("lastError", "").isEmpty()) {
                    o.put("lastError", "下载失败");
                }
            } else if ("unread".equals(status)) {
                if (!"downloaded".equals(oldStatus) && !"ignored".equals(oldStatus)
                        && !"queued".equals(oldStatus)) {
                    o.put("status", "unread");
                }
            } else if ("ignored".equals(status) || "read".equals(status)) {
                o.put("status", status);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void addInboxItem(Context context, JSONObject job, String status) {
        addInboxItem(context, job, status, "");
    }

    private static void addInboxItem(Context context, JSONObject job, String status, String taskId) {
        Context app = appContext(context);
        if (app == null || job == null) return;
        String url = job.optString("url", "").trim();
        if (url.isEmpty()) return;
        String fmt = job.optString("formatId", "best").trim();
        if (fmt.isEmpty()) fmt = "best";
        String subId = job.optString("subscriptionId", "").trim();
        String jobId = job.optString("jobId", "").trim();
        String title = job.optString("title", "").trim();
        if (title.isEmpty()) title = "订阅更新";
        String tid = taskId == null ? "" : taskId.trim();
        long now = System.currentTimeMillis();
        synchronized (INBOX_LOCK) {
            JSONArray arr = readInboxLocked(app);
            String id = inboxItemId(jobId, subId, url, fmt);
            String dedupeKey = url + "\n" + fmt + "\n" + subId;
            JSONArray next = new JSONArray();
            JSONObject merged = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String key = o.optString("url", "") + "\n"
                        + o.optString("formatId", "") + "\n"
                        + o.optString("subscriptionId", "");
                if (merged == null && key.equals(dedupeKey)) {
                    try {
                        o.put("title", title);
                        o.put("uploader", job.optString("uploader", o.optString("uploader", "")));
                        o.put("source", job.optString("source", o.optString("source", "")));
                        o.put("kind", job.optString("kind", o.optString("kind", "video")));
                        o.put("notifyOnly", job.optBoolean("notifyOnly", o.optBoolean("notifyOnly", false)));
                        String subTitle = job.optString("subscriptionTitle", "");
                        if (!subTitle.isEmpty()) o.put("subscriptionTitle", subTitle);
                        if (!jobId.isEmpty()) o.put("jobId", jobId);
                        applyInboxStatus(o, status, tid, now);
                        // 再次更新时刷新时间并置顶，避免新动态沉在列表原位置
                        o.put("time", now);
                    } catch (Throwable ignored) {
                    }
                    merged = o;
                    continue;
                }
                next.put(o);
            }
            if (merged == null) {
                try {
                    JSONObject item = new JSONObject();
                    item.put("id", id);
                    item.put("jobId", jobId);
                    item.put("title", title);
                    item.put("url", url);
                    item.put("formatId", fmt);
                    item.put("source", job.optString("source", ""));
                    item.put("subscriptionId", subId);
                    item.put("subscriptionTitle", job.optString("subscriptionTitle", ""));
                    item.put("uploader", job.optString("uploader", ""));
                    item.put("kind", job.optString("kind", "video"));
                    item.put("notifyOnly", job.optBoolean("notifyOnly", false));
                    item.put("time", now);
                    item.put("status", normalizeNewInboxStatus(status));
                    if (isQueuedStatus(status)) {
                        item.put("queuedAt", now);
                        if (!tid.isEmpty()) item.put("taskId", tid);
                    }
                    if ("failed".equals(item.optString("status", ""))) {
                        item.put("lastError", "下载失败");
                    }
                    merged = item;
                } catch (Throwable ignored) {
                }
            }
            if (merged != null) {
                JSONArray head = new JSONArray();
                try {
                    head.put(merged);
                    for (int i = 0; i < next.length(); i++) head.put(next.get(i));
                    next = head;
                } catch (Throwable ignored) {
                    next.put(merged);
                }
            }
            while (next.length() > INBOX_LIMIT) next.remove(next.length() - 1);
            writeInboxLocked(app, next);
        }
    }

    static JSONArray listInbox(Context context) {
        Context app = appContext(context);
        synchronized (INBOX_LOCK) {
            return snapshotInboxLocked(app);
        }
    }

    /** 一次读取同时返回 {未读数, 总数}，避免刷新角标时重复解析收件箱 JSON。 */
    static int[] inboxCounts(Context context) {
        int[] out = new int[]{0, 0};
        Context app = appContext(context);
        if (app == null) return out;
        synchronized (INBOX_LOCK) {
            JSONArray arr = readInboxLocked(app);
            out[1] = arr.length();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && "unread".equals(o.optString("status", ""))) out[0]++;
            }
        }
        return out;
    }

    static int inboxUnreadCount(Context context) {
        return inboxCounts(context)[0];
    }

    private static boolean updateInboxStatus(Context context, String id, String status, boolean remove) {
        Context app = appContext(context);
        if (app == null || id == null || id.trim().isEmpty()) return false;
        String target = id.trim();
        synchronized (INBOX_LOCK) {
            JSONArray arr = readInboxLocked(app);
            JSONArray next = new JSONArray();
            boolean changed = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (target.equals(o.optString("id", ""))) {
                    changed = true;
                    if (remove) continue;
                    try {
                        o.put("status", status);
                    } catch (Throwable ignored) {
                    }
                    next.put(o);
                    continue;
                }
                next.put(o);
            }
            if (changed) writeInboxLocked(app, next);
            return changed;
        }
    }

    static boolean markInboxRead(Context context, String id) {
        return updateInboxStatus(context, id, "read", false);
    }

    static boolean markInboxIgnored(Context context, String id) {
        return updateInboxStatus(context, id, "ignored", false);
    }

    static boolean removeInboxItem(Context context, String id) {
        return updateInboxStatus(context, id, "", true);
    }

    /**
     * 批量更新收件箱状态：整表只读取/保存一次，避免逐条操作反复解析并写回整份 JSON。
     * ids 为 null 表示全部条目；fromStatus 非空时只处理该状态的条目。
     */
    private static int updateInboxBatch(Context context, java.util.Collection<String> ids,
                                        String status, boolean remove, String fromStatus) {
        Context app = appContext(context);
        if (app == null) return 0;
        java.util.HashSet<String> targets = null;
        if (ids != null) {
            targets = new java.util.HashSet<>();
            for (String id : ids) {
                if (id != null && !id.trim().isEmpty()) targets.add(id.trim());
            }
            if (targets.isEmpty()) return 0;
        }
        synchronized (INBOX_LOCK) {
            JSONArray arr = readInboxLocked(app);
            JSONArray next = new JSONArray();
            int changed = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                boolean match = targets == null || targets.contains(id);
                if (match && fromStatus != null
                        && !fromStatus.equals(o.optString("status", ""))) {
                    match = false;
                }
                if (match) {
                    changed++;
                    if (remove) continue;
                    try {
                        o.put("status", status);
                    } catch (Throwable ignored) {
                    }
                }
                next.put(o);
            }
            if (changed > 0) writeInboxLocked(app, next);
            return changed;
        }
    }

    static int markInboxReadBatch(Context context, java.util.Collection<String> ids) {
        return updateInboxBatch(context, ids, "read", false, "unread");
    }

    static int markAllInboxRead(Context context) {
        return updateInboxBatch(context, null, "read", false, "unread");
    }

    static int markInboxIgnoredBatch(Context context, java.util.Collection<String> ids) {
        return updateInboxBatch(context, ids, "ignored", false, null);
    }

    static int removeInboxItems(Context context, java.util.Collection<String> ids) {
        return updateInboxBatch(context, ids, "", true, null);
    }

    static void clearInbox(Context context) {
        Context app = appContext(context);
        synchronized (INBOX_LOCK) {
            writeInboxLocked(app, new JSONArray());
        }
    }

    /** 撤销删除：把条目按原下标放回收件箱，已存在同 id 的条目会跳过。 */
    static boolean restoreInboxItem(Context context, JSONObject item, int index) {
        if (item == null) return false;
        try {
            JSONObject snap = new JSONObject();
            snap.put("index", index);
            snap.put("item", item);
            JSONArray one = new JSONArray();
            one.put(snap);
            return restoreInboxItems(context, one) > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 批量撤销删除：一次读取/写回收件箱，按各自快照下标插回并跳过已存在的 id。 */
    static int restoreInboxItems(Context context, JSONArray snapshots) {
        Context app = appContext(context);
        if (app == null || snapshots == null || snapshots.length() == 0) return 0;
        int restored = 0;
        synchronized (INBOX_LOCK) {
            JSONArray items = readInboxLocked(app);
            java.util.HashSet<String> existing = new java.util.HashSet<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject o = items.optJSONObject(i);
                if (o != null) existing.add(o.optString("id", ""));
            }
            for (int k = 0; k < snapshots.length(); k++) {
                JSONObject snap = snapshots.optJSONObject(k);
                if (snap == null) continue;
                JSONObject item = snap.optJSONObject("item");
                if (item == null) continue;
                String id = item.optString("id", "");
                if (id.isEmpty() || !existing.add(id)) continue;
                int index = snap.optInt("index", items.length());
                int pos = Math.max(0, Math.min(index, items.length()));
                // 收件箱已满且恢复位置在末尾时，宁可挤掉最旧一条也要保留刚恢复的条目。
                if (pos >= INBOX_LIMIT) pos = INBOX_LIMIT - 1;
                if (pos < 0) pos = 0;
                try {
                    // JSONArray.put(index, value) 是覆盖而非插入，需要重建数组保留原有条目。
                    JSONArray next = new JSONArray();
                    for (int i = 0; i < items.length(); i++) {
                        if (i == pos) next.put(item);
                        next.put(items.opt(i));
                    }
                    if (pos >= items.length()) next.put(item);
                    while (next.length() > INBOX_LIMIT) next.remove(next.length() - 1);
                    items = next;
                    restored++;
                } catch (Throwable ignored) {
                    existing.remove(id);
                }
            }
            if (restored > 0) writeInboxLocked(app, items);
        }
        return restored;
    }

    /** 整体替换收件箱（用于清空后的撤销恢复）。 */
    static void replaceInbox(Context context, JSONArray items) {
        Context app = appContext(context);
        if (app == null) return;
        JSONArray clean = new JSONArray();
        if (items != null) {
            for (int i = 0; i < items.length() && clean.length() < INBOX_LIMIT; i++) {
                JSONObject o = items.optJSONObject(i);
                if (o != null) clean.put(o);
            }
        }
        synchronized (INBOX_LOCK) {
            writeInboxLocked(app, clean);
        }
    }

    /** 从备份合并收件箱条目：按 id 去重，保留现有条目，返回新增条数。 */
    static int mergeInboxFromBackup(Context context, JSONArray incoming) {
        Context app = appContext(context);
        if (app == null || incoming == null || incoming.length() == 0) return 0;
        int added = 0;
        synchronized (INBOX_LOCK) {
            JSONArray arr = readInboxLocked(app);
            java.util.HashSet<String> ids = new java.util.HashSet<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) ids.add(o.optString("id", ""));
            }
            for (int i = 0; i < incoming.length() && arr.length() < INBOX_LIMIT; i++) {
                JSONObject o = incoming.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                if (id.isEmpty() || !ids.add(id)) continue;
                String url = o.optString("url", "").trim();
                if (url.isEmpty()) continue;
                if (o.optString("status", "").isEmpty()) {
                    try {
                        o.put("status", "unread");
                    } catch (Throwable ignored) {
                    }
                }
                arr.put(o);
                added++;
            }
            if (added > 0) writeInboxLocked(app, arr);
        }
        return added;
    }

    /** 更新收件箱条目的下载状态（taskId/错误信息/入队时间）。 */
    static boolean setInboxDownloadState(Context context, String id, String status,
                                         String taskId, String error) {
        Context app = appContext(context);
        if (app == null || id == null || id.trim().isEmpty()) return false;
        String target = id.trim();
        long now = System.currentTimeMillis();
        synchronized (INBOX_LOCK) {
            JSONArray arr = readInboxLocked(app);
            boolean changed = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !target.equals(o.optString("id", ""))) continue;
                applyInboxDownloadState(o, status, taskId, error, now);
                changed = true;
            }
            if (changed) writeInboxLocked(app, arr);
            return changed;
        }
    }

    private static void applyInboxDownloadState(JSONObject o, String status, String taskId,
                                                String error, long now) {
        try {
            o.put("status", status);
            if (taskId != null && !taskId.isEmpty()) o.put("taskId", taskId);
            if (isQueuedStatus(status)) {
                o.put("queuedAt", now);
                o.put("lastError", "");
            } else if ("failed".equals(status)) {
                o.put("lastError", error == null || error.isEmpty() ? "下载失败" : error);
            } else {
                o.put("lastError", "");
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 根据下载任务状态对账收件箱里「下载中」的条目：
     * done → downloaded，error → failed，仍在进行则保持 queued。
     * 找不到对应任务且排队超过 10 分钟视为失败，避免状态永远停在下载中。
     * 返回状态发生变化的条目数。
     */
    static int reconcileInboxWithTasks(Context context, JSONArray tasks) {
        Context app = appContext(context);
        if (app == null) return 0;
        long now = System.currentTimeMillis();
        synchronized (INBOX_LOCK) {
            JSONArray arr = readInboxLocked(app);
            // 绝大多数时候收件箱里没有排队/下载中的条目，先快速扫一遍，
            // 没有待对账项就不必再建任务索引表。
            boolean hasPending = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String st = o.optString("status", "");
                if ("queued".equals(st) || "downloading".equals(st)) {
                    hasPending = true;
                    break;
                }
            }
            if (!hasPending) return 0;
            Map<String, String[]> taskInfo = new HashMap<>();
            if (tasks != null) {
                for (int i = 0; i < tasks.length(); i++) {
                    JSONObject t = tasks.optJSONObject(i);
                    if (t == null) continue;
                    String tid = t.optString("taskId", "").trim();
                    if (tid.isEmpty()) continue;
                    taskInfo.put(tid, new String[]{
                            t.optString("status", ""), t.optString("error", "")});
                }
            }
            int changed = 0;
            boolean dirty = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String st = o.optString("status", "");
                if (!"queued".equals(st) && !"downloading".equals(st)) continue;
                String taskId = o.optString("taskId", "").trim();
                String[] info = taskId.isEmpty() ? null : taskInfo.get(taskId);
                try {
                    if (info != null) {
                        String ts = info[0] == null ? "" : info[0];
                        if ("done".equals(ts)) {
                            o.put("status", "downloaded");
                            o.put("lastError", "");
                            changed++;
                        } else if ("error".equals(ts) || "cancelled".equals(ts)) {
                            String err = info[1] == null ? "" : info[1].trim();
                            o.put("status", "failed");
                            o.put("lastError", err.isEmpty() ? "下载失败" : err);
                            changed++;
                        }
                    } else {
                        long queuedAt = o.optLong("queuedAt", 0L);
                        if (queuedAt <= 0L) {
                            o.put("queuedAt", now);
                            dirty = true;
                        } else if (now - queuedAt > 10 * 60 * 1000L) {
                            o.put("status", "failed");
                            o.put("lastError", "下载任务已结束或不存在");
                            changed++;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (changed > 0 || dirty) writeInboxLocked(app, arr);
            return changed;
        }
    }

    static String startInboxDownload(Context context, String id, String nameTemplate) throws Exception {
        Context app = appContext(context);
        if (app == null) throw new Exception("应用上下文不可用");
        String target = id == null ? "" : id.trim();
        JSONObject item = null;
        synchronized (INBOX_LOCK) {
            JSONArray arr = readInboxLocked(app);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && target.equals(o.optString("id", ""))) {
                    item = o;
                    break;
                }
            }
        }
        if (item == null) throw new Exception("收件箱条目不存在");
        String url = item.optString("url", "").trim();
        if (url.isEmpty()) throw new Exception("链接为空");
        String fmt = item.optString("formatId", "best").trim();
        if (fmt.isEmpty()) fmt = "best";
        String title = item.optString("title", "").trim();
        if (title.isEmpty()) title = "自动化下载";
        String source = item.optString("source", "").trim();
        if (source.isEmpty()) source = "automation";
        String uploader = item.optString("uploader", "");
        String tpl = nameTemplate == null ? "" : nameTemplate.trim();
        try {
            PyObject vsp = ensureEngine(app);
            String taskId = String.valueOf(vsp.callAttr("start_download",
                    url, fmt, title, "", false, "", uploader, source, tpl));
            if (taskId == null || taskId.trim().isEmpty() || "None".equals(taskId)) {
                throw new Exception("下载引擎没有返回任务编号");
            }
            setInboxDownloadState(app, target, "queued", taskId.trim(), "");
            try {
                DownloadService.ensureStarted(app);
            } catch (Throwable ignored) {
            }
            return taskId.trim();
        } catch (Throwable t) {
            String msg = friendlyError(t);
            setInboxDownloadState(app, target, "failed", "", msg);
            if (t instanceof Exception) throw (Exception) t;
            throw new Exception(msg);
        }
    }

    /**
     * 批量开始收件箱下载：一次读取条目、集中调用引擎，最后统一写回收件箱状态，
     * 避免「全部下载」时逐条反复解析/写回整份收件箱。
     * 返回 {"ok": 成功数, "failed": 失败数, "error": 首个错误}。
     */
    static JSONObject startInboxDownloads(Context context, java.util.Collection<String> ids,
                                          String nameTemplate) {
        JSONObject out = new JSONObject();
        int ok = 0;
        int failed = 0;
        int total = 0;
        String firstErr = "";
        try {
            Context app = appContext(context);
            if (app == null) throw new Exception("应用上下文不可用");
            List<String> order = new ArrayList<>();
            if (ids != null) {
                for (String id : ids) {
                    String s = id == null ? "" : id.trim();
                    if (!s.isEmpty()) order.add(s);
                }
            }
            total = order.size();
            if (total == 0) {
                out.put("ok", 0);
                out.put("failed", 0);
                out.put("error", "");
                return out;
            }
            Map<String, JSONObject> byId = new HashMap<>();
            synchronized (INBOX_LOCK) {
                JSONArray arr = readInboxLocked(app);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) byId.put(o.optString("id", ""), o);
                }
            }
            String tpl = nameTemplate == null ? "" : nameTemplate.trim();
            PyObject vsp = ensureEngine(app);
            Map<String, String[]> updates = new LinkedHashMap<>();
            for (String target : order) {
                JSONObject item = byId.get(target);
                if (item == null) {
                    failed++;
                    if (firstErr.isEmpty()) firstErr = "收件箱条目不存在";
                    continue;
                }
                String url = item.optString("url", "").trim();
                String fmt = item.optString("formatId", "best").trim();
                if (fmt.isEmpty()) fmt = "best";
                String title = item.optString("title", "").trim();
                if (title.isEmpty()) title = "自动化下载";
                String source = item.optString("source", "").trim();
                if (source.isEmpty()) source = "automation";
                String uploader = item.optString("uploader", "");
                try {
                    if (url.isEmpty()) throw new Exception("链接为空");
                    String taskId = String.valueOf(vsp.callAttr("start_download",
                            url, fmt, title, "", false, "", uploader, source, tpl));
                    if (taskId == null || taskId.trim().isEmpty() || "None".equals(taskId)) {
                        throw new Exception("下载引擎没有返回任务编号");
                    }
                    updates.put(target, new String[]{"queued", taskId.trim(), ""});
                    ok++;
                } catch (Throwable t) {
                    String msg = friendlyError(t);
                    updates.put(target, new String[]{"failed", "", msg});
                    failed++;
                    if (firstErr.isEmpty()) firstErr = msg;
                }
            }
            if (!updates.isEmpty()) {
                long now = System.currentTimeMillis();
                synchronized (INBOX_LOCK) {
                    JSONArray arr = readInboxLocked(app);
                    boolean changed = false;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        String[] u = updates.get(o.optString("id", ""));
                        if (u == null) continue;
                        applyInboxDownloadState(o, u[0], u[1], u[2], now);
                        changed = true;
                    }
                    if (changed) writeInboxLocked(app, arr);
                }
            }
            if (ok > 0) {
                try {
                    DownloadService.ensureStarted(app);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            String msg = friendlyError(t);
            failed = Math.max(failed, total - ok);
            if (firstErr.isEmpty()) firstErr = msg;
        }
        try {
            out.put("ok", ok);
            out.put("failed", failed);
            out.put("error", firstErr);
        } catch (Throwable ignored) {
        }
        return out;
    }


    private static PendingIntent alarmPendingIntent(Context app) {
        Intent intent = new Intent(app, AutomationReceiver.class);
        intent.setAction(ACTION_CHECK_DUE);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(app, ALARM_REQUEST_CODE, intent, flags);
    }

     
                                                                      
                                                
     
    static void scheduleNextAlarm(Context context) throws Exception {
        final Context app = appContext(context);
        if (app == null || !EngineRuntime.isReady()) return;
        synchronized (ALARM_LOCK) {
            long now = System.currentTimeMillis();
            long next = Long.MAX_VALUE;
            PyObject vsp = Python.getInstance().getModule("vsp");

            JSONArray subs = new JSONArray(vsp.callAttr("get_subscriptions").toString());
            for (int i = 0; i < subs.length(); i++) {
                JSONObject s = subs.optJSONObject(i);
                if (s == null || !s.optBoolean("enabled", false)) continue;
                long t = s.optLong("nextRunAt", 0L);
                if (t <= 0L) continue;
                long candidate = t <= now ? now : t;
                if (candidate < next) next = candidate;
            }

            JSONArray scheds = new JSONArray(vsp.callAttr("get_schedules").toString());
            for (int i = 0; i < scheds.length(); i++) {
                JSONObject s = scheds.optJSONObject(i);
                if (s == null || !s.optBoolean("enabled", true)) continue;
                if (!"pending".equals(s.optString("status", ""))) continue;
                long t = s.optLong("runAt", 0L);
                if (t <= 0L) continue;
                long candidate = t <= now ? now : t;
                if (candidate < next) next = candidate;
            }

            JSONArray jobs = new JSONArray(vsp.callAttr("list_pending_jobs").toString());
            if (jobs.length() > 0) {
                long retry = now + RETRY_PENDING_JOB_MS;
                if (retry < next) next = retry;
            }

            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = alarmPendingIntent(app);
            if (next == Long.MAX_VALUE) {
                try {
                    am.cancel(pi);
                } catch (Throwable ignored) {
                }
                try {
                    pi.cancel();
                } catch (Throwable ignored) {
                }
                return;
            }
            long triggerAt = Math.max(next, now + MIN_ALARM_DELAY_MS);
            boolean exact;
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    exact = am.canScheduleExactAlarms();
                } catch (Throwable t) {
                    exact = false;
                }
            } else {
                exact = true;
            }
            if (exact) {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
                    return;
                } catch (Throwable ignored) {
                }
            }
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            } catch (Throwable ignored) {
            }
        }
    }
}
