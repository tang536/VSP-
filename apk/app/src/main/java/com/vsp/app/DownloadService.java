package com.vsp.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.NonNull;

import com.chaquo.python.Python;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 后台下载保活 + 进度通知。
 *
 * 真正的下载线程在应用进程的 Python 引擎里；本服务每 2 秒直接读取引擎任务表，
 * 因此 Activity 被系统回收、用户切到后台后，通知仍会持续刷新，并在全部任务
 * 结束后自动停止前台服务、补一条完成通知。服务不再依赖 Activity 调 sync 停止，
 * 避免「界面没了，通知永远停在 1 个任务」的问题。
 */
public class DownloadService extends Service {
    private static final String CHANNEL = "vsp_download_keepalive";
    private static final String DONE_CHANNEL = "vsp_download_done";
    private static final int NOTI_ID = 0x1201;
    private static final int DONE_ID = 0x1202;
    public static final String EXTRA_OPEN_QUEUE = "open_queue";

    private static volatile boolean running;
    private static volatile DownloadService instance;

    private ScheduledExecutorService poller;
    private PowerManager.WakeLock wakeLock;
    private boolean foreground;
    private volatile boolean timedOut;
    private boolean sawWork;
    private long emptySince;
    private int lastPercent = -2;
    private String lastText = "";

    private final Map<String, String> lastStatus = new HashMap<>();
    /** 因 Wi-Fi / 充电 / 电量条件被服务自动暂停的任务：条件满足后只自动恢复这一批 */
    private final Set<String> conditionPaused = new HashSet<>();
    private final AtomicBoolean triggerPending = new AtomicBoolean(false);
    private ConnectivityManager.NetworkCallback networkCallback;
    private BroadcastReceiver conditionReceiver;
    private int sessionDone;
    private int sessionFailed;
    private long lastAutomationCheck;
    private static final long AUTOMATION_CHECK_INTERVAL_MS = 12_000L;

    /** Activity 只负责在有任务时把服务拉起来；停止由服务自己轮询任务表决定。 */
    public static void sync(Context context, int activeCount) {
        if (activeCount <= 0) return;
        ensureStarted(context);
    }

    /** 入队后立刻拉起服务，避免等下一次 2 秒轮询才出现通知。 */
    public static void ensureStarted(Context context) {
        if (context == null || running) return;
        try {
            Intent i = new Intent(context, DownloadService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                context.startForegroundService(i);
            else context.startService(i);
        } catch (Throwable ignored) {
            // Android 12 起后台启动前台服务可能被拒；下载本身仍在继续，不要因此崩溃。
        }
    }

    public static boolean isRunning() {
        return running;
    }

    /** 设置页改动了下载条件开关后调用，让正在运行的服务立即重新判断。 */
    public static void recheckConditions() {
        DownloadService s = instance;
        if (s != null) s.triggerPoll();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        instance = this;
        createChannels();
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VSP:download");
                wakeLock.setReferenceCounted(false);
            }
        } catch (Throwable ignored) {
        }
        poller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "vsp-download-notify");
            t.setDaemon(true);
            return t;
        });
        registerConditionMonitors();
        poller.scheduleWithFixedDelay(() -> {
            try {
                pollOnce();
            } catch (Throwable ignored) {
            }
        }, 0, 2, TimeUnit.SECONDS);
    }

    private void triggerPoll() {
        if (!triggerPending.compareAndSet(false, true)) return;
        ScheduledExecutorService p = poller;
        if (p == null || p.isShutdown()) {
            triggerPending.set(false);
            return;
        }
        try {
            p.execute(() -> {
                triggerPending.set(false);
                try {
                    pollOnce();
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable t) {
            triggerPending.set(false);
        }
    }

    private void registerConditionMonitors() {
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                networkCallback = new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(@NonNull Network network) {
                        triggerPoll();
                    }

                    @Override
                    public void onLost(@NonNull Network network) {
                        triggerPoll();
                    }

                    @Override
                    public void onCapabilitiesChanged(@NonNull Network network,
                                                      @NonNull NetworkCapabilities capabilities) {
                        triggerPoll();
                    }
                };
                cm.registerDefaultNetworkCallback(networkCallback);
            }
        } catch (Throwable t) {
            networkCallback = null;
        }
        try {
            conditionReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    triggerPoll();
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_POWER_CONNECTED);
            filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
            filter.addAction(Intent.ACTION_BATTERY_CHANGED);
            filter.addAction(Intent.ACTION_BATTERY_LOW);
            filter.addAction(Intent.ACTION_BATTERY_OKAY);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(conditionReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(conditionReceiver, filter);
            }
        } catch (Throwable t) {
            conditionReceiver = null;
        }
    }

    private void unregisterConditionMonitors() {
        try {
            if (networkCallback != null) {
                ConnectivityManager cm =
                        (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) cm.unregisterNetworkCallback(networkCallback);
            }
        } catch (Throwable ignored) {
        }
        networkCallback = null;
        try {
            if (conditionReceiver != null) unregisterReceiver(conditionReceiver);
        } catch (Throwable ignored) {
        }
        conditionReceiver = null;
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel progress = new NotificationChannel(CHANNEL, "后台下载",
                NotificationManager.IMPORTANCE_LOW);
        progress.setDescription("下载进行中保持任务不被系统中断");
        progress.setShowBadge(false);
        nm.createNotificationChannel(progress);

        NotificationChannel done = new NotificationChannel(DONE_CHANNEL, "下载完成",
                NotificationManager.IMPORTANCE_DEFAULT);
        done.setDescription("下载结束后的完成提示");
        done.setShowBadge(false);
        nm.createNotificationChannel(done);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        timedOut = false;
        // startForeground 必须在 startForegroundService 后 5 秒内调用；
        // 后续重复 start 只刷新通知，不重复登记前台服务。
        if (!foreground) {
            try {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(DONE_ID);
                startForegroundCompat(buildProgress(1, -1, "正在准备下载…"));
            } catch (Throwable t) {
                // 个别系统会因省电策略拒绝 dataSync 前台服务；停止服务，
                // Python 下载线程仍在应用进程里继续，不能让进程被异常拖垮。
                stopSelf();
                return START_NOT_STICKY;
            }
        }
        return START_NOT_STICKY;
    }

    /**
     * Android 15+ 对 dataSync 前台服务累计运行时长设限，超时会回调 onTimeout。
     * 这里暂停所有运行中的任务并主动退出前台，保留队列进度，用户回到前台后可手动继续。
     */
    @Override
    public void onTimeout(int startId, int fgsType) {
        handleForegroundTimeout();
    }

    @Override
    public void onTimeout(int startId) {
        handleForegroundTimeout();
    }

    private void handleForegroundTimeout() {
        if (timedOut) return;
        timedOut = true;
        releaseWakeLock();
        try {
            Python py = Python.getInstance();
            JSONArray arr = new JSONArray(py.getModule("vsp").callAttr("get_tasks").toString());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if ("running".equals(o.optString("status", ""))) {
                    try {
                        py.getModule("vsp").callAttr("pause_task", o.optString("taskId", ""));
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Throwable ignored) {
        }
        foreground = false;
        stopSelf();
    }

    /**
     * 直接读 Python 的 get_tasks()。任务状态按轮询前后变化统计，
     * 避免把服务启动前就已完成的记录算进本次下载结果。
     */
    private void pollOnce() {
        if (!EngineRuntime.isReady() || !Python.isStarted()) {
            idleStop();
            return;
        }
        // 下载服务在跑时顺带触发到期检查（单线程队列 + 节流，避免和闹钟 / 界面检查并发堆积）。
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastAutomationCheck >= AUTOMATION_CHECK_INTERVAL_MS) {
            lastAutomationCheck = nowMs;
            try {
                Automation.requestCheck(getApplicationContext());
            } catch (Throwable ignored) {
            }
        }
        String json;
        Python py = Python.getInstance();
        try {
            json = py.getModule("vsp").callAttr("get_tasks").toString();
        } catch (Throwable t) {
            return;
        }
        JSONArray arr;
        try {
            arr = new JSONArray(json);
        } catch (Throwable t) {
            return;
        }

        // 先按 Wi-Fi / 充电 / 电量开关约束任务：被条件挡住时暂停运行中的任务并记住，
        // 条件满足后只自动恢复这一批，不碰用户手动暂停的任务。
        boolean allowed = DownloadPolicy.isAllowed(this);
        String waitMsg = allowed ? "" : DownloadPolicy.waitMessage(this);
        Map<String, String> effectiveStatus = new HashMap<>();
        Set<String> present = new HashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("taskId", "");
            String st = o.optString("status", "running");
            if (!id.isEmpty()) {
                present.add(id);
                effectiveStatus.put(id, st);
            }
        }
        if (!allowed) {
            Iterator<String> it = conditionPaused.iterator();
            while (it.hasNext()) {
                String id = it.next();
                String st = effectiveStatus.get(id);
                if (st == null || (!"running".equals(st) && !"paused".equals(st))) it.remove();
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("taskId", "");
                if (id.isEmpty()) continue;
                if ("running".equals(effectiveStatus.get(id))) {
                    try {
                        py.getModule("vsp").callAttr("pause_task", id);
                    } catch (Throwable ignored) {
                    }
                    conditionPaused.add(id);
                    effectiveStatus.put(id, "paused");
                }
            }
        } else if (!conditionPaused.isEmpty()) {
            Iterator<String> it = conditionPaused.iterator();
            while (it.hasNext()) {
                String id = it.next();
                String st = effectiveStatus.get(id);
                if (st == null || (!"paused".equals(st) && !"running".equals(st))) {
                    it.remove();
                    continue;
                }
                if ("paused".equals(st)) {
                    try {
                        py.getModule("vsp").callAttr("resume_task", id);
                        effectiveStatus.put(id, "running");
                    } catch (Throwable ignored) {
                    }
                }
                it.remove();
            }
        }

        int runningCount = 0, pausedCount = 0, failedCount = 0;
        long total = 0, downloaded = 0;
        String speed = "";
        try {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("taskId", "");
                String status = !id.isEmpty() && effectiveStatus.containsKey(id)
                        ? effectiveStatus.get(id) : o.optString("status", "running");
                if (status == null) status = "running";
                String error = o.optString("error", "");
                if (!id.isEmpty()) {
                    String prev = lastStatus.put(id, status);
                    // 服务刚启动时已经在跑的任务也要算进本次结果；首次看到就是
                    // done/error 的旧记录则不计，避免拉起服务就弹一条旧完成通知。
                    boolean wasActive = prev != null
                            ? ("running".equals(prev) || "paused".equals(prev))
                            : ("running".equals(status) || "paused".equals(status));
                    if (wasActive && "done".equals(status)) sessionDone++;
                    if (wasActive && "error".equals(status) && !"已取消".equals(error)) sessionFailed++;
                }
                if ("running".equals(status)) {
                    runningCount++;
                    long t = o.optLong("total", 0);
                    long d = o.optLong("downloaded", 0);
                    if (t > 0) {
                        total += t;
                        downloaded += Math.max(0, Math.min(d, t));
                    }
                    if (speed.isEmpty()) speed = o.optString("speed", "");
                } else if ("paused".equals(status)) {
                    pausedCount++;
                } else if ("error".equals(status) && !"已取消".equals(error)) {
                    failedCount++;
                }
            }
        } catch (Throwable ignored) {
            return;
        }
        if (!lastStatus.isEmpty()) lastStatus.keySet().retainAll(present);

        int percent = total > 0 ? (int) Math.max(0, Math.min(100, downloaded * 100 / total)) : -1;
        if (runningCount > 0 || pausedCount > 0) {
            sawWork = true;
            emptySince = 0;
            if (runningCount > 0) acquireWakeLock();
            else releaseWakeLock();
            updateProgress(runningCount, pausedCount, failedCount, percent, speed, waitMsg);
        } else if (sawWork) {
            sawWork = false;
            releaseWakeLock();
            finishSession();
        } else {
            releaseWakeLock();
            idleStop();
        }
    }

    /** 服务被误拉起 / 任务在首次轮询前就被删掉：30 秒内没有工作就收尾，避免常驻。 */
    private void idleStop() {
        long now = System.currentTimeMillis();
        if (emptySince == 0) emptySince = now;
        if (now - emptySince > 30_000) stopSelf();
    }

    private void updateProgress(int runningCount, int pausedCount, int failedCount,
                                int percent, String speed, String waitMsg) {
        StringBuilder text = new StringBuilder();
        if (runningCount > 0) {
            text.append(runningCount).append(" 个任务下载中");
        } else {
            text.append(pausedCount).append(" 个任务已暂停");
        }
        if (runningCount > 0 && pausedCount > 0) {
            text.append(" · ").append(pausedCount).append(" 个已暂停");
        }
        if (failedCount > 0) {
            text.append(" · ").append(failedCount).append(" 个失败");
        }
        boolean waiting = waitMsg != null && !waitMsg.isEmpty();
        if (waiting) {
            text.append(" · ").append(waitMsg);
        }
        if (!waiting && runningCount > 0 && speed != null && !speed.isEmpty()) {
            text.append(" · ").append(speed);
        }
        String body = text.toString();
        if (body.equals(lastText) && percent == lastPercent) return;
        lastText = body;
        lastPercent = percent;
        Notification n = buildProgress(runningCount + pausedCount, percent, body);
        if (foreground) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTI_ID, n);
        }
    }

    private Notification buildProgress(int count, int percent, String text) {
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_download)
                .setContentTitle("VSP解析 · 正在下载")
                .setContentText(text)
                .setContentIntent(openQueueIntent(0))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_PROGRESS);
        if (percent >= 0) b.setProgress(100, percent, false);
        else b.setProgress(0, 0, true);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) b.setPriority(Notification.PRIORITY_LOW);
        return b.build();
    }

    private void finishSession() {
        int done = sessionDone;
        int failed = sessionFailed;
        sessionDone = 0;
        sessionFailed = 0;
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        foreground = false;
        if (done > 0 || failed > 0) postDoneNotification(done, failed);
        stopSelf();
    }

    private void postDoneNotification(int done, int failed) {
        String title;
        String text;
        if (failed > 0 && done > 0) {
            title = "下载结束";
            text = done + " 个完成，" + failed + " 个失败，点按查看队列";
        } else if (failed > 0) {
            title = "下载失败";
            text = failed + " 个任务未完成，点按查看原因";
        } else {
            title = "下载完成";
            text = done + " 个文件已保存，点按查看队列";
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, DONE_CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_download)
                .setContentTitle("VSP解析 · " + title)
                .setContentText(text)
                .setContentIntent(openQueueIntent(1))
                .setAutoCancel(true)
                .setWhen(System.currentTimeMillis())
                .setCategory(Notification.CATEGORY_STATUS);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) b.setPriority(Notification.PRIORITY_DEFAULT);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(DONE_ID, b.build());
            } catch (Throwable ignored) {
            }
        }
    }

    private PendingIntent openQueueIntent(int requestCode) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra(EXTRA_OPEN_QUEUE, true);
        int flags = Build.VERSION.SDK_INT >= 31
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getActivity(this, requestCode, open, flags);
    }

    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } catch (Throwable t) {
                // 个别 ROM 不认 dataSync 类型，退化成普通前台服务；仍失败则交给外层停止服务。
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                } else {
                    stopForeground(true);
                }
                startForeground(NOTI_ID, n);
            }
        } else {
            startForeground(NOTI_ID, n);
        }
        foreground = true;
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock != null && !wakeLock.isHeld())
                wakeLock.acquire(6 * 60 * 60 * 1000L);
        } catch (Throwable ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        if (instance == this) instance = null;
        unregisterConditionMonitors();
        if (poller != null) poller.shutdownNow();
        releaseWakeLock();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
