package com.vsp.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import com.chaquo.python.Python;
import com.chaquo.python.PyObject;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 队列定时开始下载：AlarmManager 到点后把之前主动暂停的任务全部恢复。
 * 触发时间保存在 SharedPreferences 的 queue_start_at（毫秒时间戳，0 表示未设置）。
 */
public class QueueStartReceiver extends BroadcastReceiver {

    public static final String ACTION_QUEUE_START = "com.vsp.app.action.QUEUE_START";
    public static final String PREF_START_AT = "queue_start_at";
    private static final int REQ_QUEUE_START = 2301;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!ACTION_QUEUE_START.equals(intent.getAction())) return;
        final PendingResult pending = goAsync();
        final Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        new Thread(() -> {
            try {
                handle(app);
            } catch (Throwable ignored) {
            } finally {
                try {
                    pending.finish();
                } catch (Throwable ignored) {
                }
            }
        }, "vsp-queue-start").start();
    }

    private static void handle(Context app) throws Exception {
        SharedPreferences prefs = app.getSharedPreferences("vsp_prefs", Context.MODE_PRIVATE);
        long at = prefs.getLong(PREF_START_AT, 0L);
        if (at <= 0L) return;
        long now = System.currentTimeMillis();
        if (now < at - 60_000L) {
            // 被系统提前触发（或时间被修改），重新排程
            schedule(app, at);
            return;
        }
        if (!EngineRuntime.ensureStarted(app) || !Python.isStarted()) {
            // 引擎尚未就绪：保留定时时间并在 30 秒后重试，避免闹钟白触发导致任务不再恢复
            schedule(app, System.currentTimeMillis() + 30_000L);
            return;
        }
        prefs.edit().putLong(PREF_START_AT, 0L).apply();
        PyObject vsp = Python.getInstance().getModule("vsp");
        JSONArray arr = new JSONArray(vsp.callAttr("get_tasks").toString());
        int resumed = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            if (!"paused".equals(o.optString("status", ""))) continue;
            String id = o.optString("taskId", "");
            if (id.isEmpty()) continue;
            try {
                vsp.callAttr("resume_task", id);
                resumed++;
            } catch (Throwable ignored) {
            }
        }
        if (resumed > 0) {
            try {
                DownloadService.ensureStarted(app);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 排定一个精确触发时间；无精确闹钟权限时降级为非精确。 */
    public static void schedule(Context context, long triggerAtMs) {
        if (context == null || triggerAtMs <= 0L) return;
        try {
            Context app = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;
            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = pendingIntent(app);
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void cancel(Context context) {
        if (context == null) return;
        try {
            Context app = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;
            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            PendingIntent pi = pendingIntent(app);
            am.cancel(pi);
            pi.cancel();
        } catch (Throwable ignored) {
        }
    }

    /** 开机、改时间或应用更新后，系统会清掉/移动闹钟：按保存的时间重新排程（过期的清掉）。 */
    public static void rescheduleIfNeeded(Context context) {
        if (context == null) return;
        try {
            Context app = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;
            SharedPreferences prefs = app.getSharedPreferences("vsp_prefs", Context.MODE_PRIVATE);
            long at = prefs.getLong(PREF_START_AT, 0L);
            if (at <= 0L) return;
            if (at <= System.currentTimeMillis() + 5_000L) {
                prefs.edit().putLong(PREF_START_AT, 0L).apply();
                cancel(app);
                return;
            }
            schedule(app, at);
        } catch (Throwable ignored) {
        }
    }

    private static PendingIntent pendingIntent(Context app) {
        Intent i = new Intent(app, QueueStartReceiver.class);
        i.setAction(ACTION_QUEUE_START);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(app, REQ_QUEUE_START, i, flags);
    }
}
