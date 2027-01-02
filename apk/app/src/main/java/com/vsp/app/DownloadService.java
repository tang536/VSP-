package com.vsp.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;

import com.chaquo.python.Python;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

 
                 
  
                                              
                                            
                                                 
                            
 
public class DownloadService extends Service {
    private static final String CHANNEL = "vsp_download_keepalive";
    private static final String DONE_CHANNEL = "vsp_download_done";
    private static final int NOTI_ID = 0x1201;
    private static final int DONE_ID = 0x1202;
    public static final String EXTRA_OPEN_QUEUE = "open_queue";

    private static final String ACTION_PAUSE_ALL = "com.vsp.app.action.DOWNLOAD_PAUSE_ALL";
    private static final String ACTION_RESUME_ALL = "com.vsp.app.action.DOWNLOAD_RESUME_ALL";
    private static final String ACTION_CANCEL_ALL = "com.vsp.app.action.DOWNLOAD_CANCEL_ALL";
    private static final String ACTION_RETRY_FAILED = "com.vsp.app.action.DOWNLOAD_RETRY_FAILED";
    private static final int REQ_PAUSE_ALL = 0x1220;
    private static final int REQ_RESUME_ALL = 0x1221;
    private static final int REQ_CANCEL_ALL = 0x1222;
    private static final int REQ_RETRY_FAILED = 0x1223;
    private static final int REQ_DONE_OPEN = 0x1224;
    private static final int REQ_DONE_SHARE = 0x1225;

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
                                                  
    private final Set<String> conditionPaused = new HashSet<>();
    private final AtomicBoolean triggerPending = new AtomicBoolean(false);
    private final AtomicBoolean networkRetryPending = new AtomicBoolean(false);
    private volatile boolean networkValidated;
    private ConnectivityManager.NetworkCallback networkCallback;
    private BroadcastReceiver conditionReceiver;
    private int sessionDone;
    private int sessionFailed;
    private String lastDoneFilename = "";
    private long lastAutomationCheck;
    private static final long AUTOMATION_CHECK_INTERVAL_MS = 12_000L;
    /** 缓存的 vsp 模块引用，避免每次操作都重新走一遍 Python 导入。 */
    private volatile com.chaquo.python.PyObject vspModule;

    private com.chaquo.python.PyObject vsp() {
        com.chaquo.python.PyObject m = vspModule;
        if (m != null) return m;
        m = Python.getInstance().getModule("vsp");
        vspModule = m;
        return m;
    }

                                              
    public static void sync(Context context, int activeCount) {
        if (activeCount <= 0) return;
        ensureStarted(context);
    }

                                   
    public static void ensureStarted(Context context) {
        if (context == null || running) return;
        try {
            Intent i = new Intent(context, DownloadService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                context.startForegroundService(i);
            else context.startService(i);
        } catch (Throwable ignored) {
            
        }
    }

                                      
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
                        networkRetryPending.set(true);
                        triggerPoll();
                    }

                    @Override
                    public void onLost(@NonNull Network network) {
                        networkValidated = false;
                        triggerPoll();
                    }

                    @Override
                    public void onCapabilitiesChanged(@NonNull Network network,
                                                      @NonNull NetworkCapabilities capabilities) {
                        boolean valid = capabilities != null
                                && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                        if (valid && !networkValidated) networkRetryPending.set(true);
                        networkValidated = valid;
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
        String action = intent == null ? "" : intent.getAction();
        
        
        if (!foreground) {
            try {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(DONE_ID);
                startForegroundCompat(buildProgress(1, 0, 0, -1, "正在准备下载…"));
            } catch (Throwable t) {
                
                
                stopSelf();
                return START_NOT_STICKY;
            }
        }
        if (ACTION_PAUSE_ALL.equals(action) || ACTION_RESUME_ALL.equals(action)
                || ACTION_CANCEL_ALL.equals(action) || ACTION_RETRY_FAILED.equals(action)) {
            final String act = action;
            ScheduledExecutorService p = poller;
            if (p != null && !p.isShutdown()) {
                try {
                    p.execute(() -> handleNotificationAction(act));
                } catch (Throwable ignored) {
                }
            }
        }
        return START_NOT_STICKY;
    }

                                         
    private void handleNotificationAction(String action) {
        if (!EngineRuntime.ensureStarted(getApplicationContext()) || !Python.isStarted()) return;
        try {
            JSONArray arr = new JSONArray(vsp().callAttr("get_tasks").toString());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("taskId", "");
                if (id.isEmpty()) continue;
                String st = o.optString("status", "running");
                String err = o.optString("error", "");
                if (ACTION_PAUSE_ALL.equals(action)) {
                    if ("running".equals(st)) vsp().callAttr("pause_task", id);
                } else if (ACTION_RESUME_ALL.equals(action)) {
                    if ("paused".equals(st)) vsp().callAttr("resume_task", id);
                } else if (ACTION_CANCEL_ALL.equals(action)) {
                    if ("running".equals(st) || "paused".equals(st) || "queued".equals(st)) {
                        vsp().callAttr("cancel_task", id);
                    }
                } else if (ACTION_RETRY_FAILED.equals(action)) {
                    if ("error".equals(st) && !"已取消".equals(err)) {
                        vsp().callAttr("retry_task", id);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        emptySince = 0;
        lastText = "";
        lastPercent = -2;
        try {
            pollOnce();
        } catch (Throwable ignored) {
        }
    }

     
                                                           
                                               
     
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
            JSONArray arr = new JSONArray(vsp().callAttr("get_tasks").toString());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if ("running".equals(o.optString("status", ""))) {
                    try {
                        vsp().callAttr("pause_task", o.optString("taskId", ""));
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        foreground = false;
        stopSelf();
    }

     
                                              
                               
     
    private void pollOnce() {
        if (!EngineRuntime.isReady() || !Python.isStarted()) {
            idleStop();
            return;
        }
        
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastAutomationCheck >= AUTOMATION_CHECK_INTERVAL_MS) {
            lastAutomationCheck = nowMs;
            try {
                Automation.requestCheck(getApplicationContext());
            } catch (Throwable ignored) {
            }
        }
        String json;
        if (networkRetryPending.compareAndSet(true, false)) {
            try {
                if (DownloadPolicy.isAllowed(this)) {
                    vsp().callAttr("retry_network_failed_tasks");
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            json = vsp().callAttr("get_tasks").toString();
        } catch (Throwable t) {
            return;
        }
        JSONArray arr;
        try {
            arr = new JSONArray(json);
        } catch (Throwable t) {
            return;
        }

        
        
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
                        vsp().callAttr("pause_task", id);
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
                        vsp().callAttr("resume_task", id);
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
        boolean inboxTaskFinished = false;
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
                    
                    
                    boolean wasActive = prev != null
                            ? ("running".equals(prev) || "paused".equals(prev))
                            : ("running".equals(status) || "paused".equals(status));
                    if (wasActive && ("done".equals(status) || "error".equals(status))) {
                        inboxTaskFinished = true;
                    }
                    if (wasActive && "done".equals(status)) {
                        sessionDone++;
                        lastDoneFilename = o.optString("filename", "");
                    }
                    if (wasActive && "error".equals(status) && !"已取消".equals(error)) {
                        sessionFailed++;
                    }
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
        if (inboxTaskFinished) {
            try {
                Automation.reconcileInboxWithTasks(getApplicationContext(), arr);
            } catch (Throwable ignored) {
            }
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
        Notification n = buildProgress(runningCount, pausedCount, failedCount, percent, body);
        if (foreground) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTI_ID, n);
        }
    }

    @SuppressWarnings("deprecation")
    private Notification.Builder newNotificationBuilder(String channel) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) return new Notification.Builder(this, channel);
        return new Notification.Builder(this);
    }

    private Notification buildProgress(int runningCount, int pausedCount, int failedCount,
                                       int percent, String text) {
        int activeCount = runningCount + pausedCount;
        Notification.Builder b = newNotificationBuilder(CHANNEL);
        b.setSmallIcon(R.drawable.ic_stat_vsp)
                .setContentTitle(activeCount > 0
                        ? "VSP解析 · 下载队列（" + activeCount + " 个任务）"
                        : "VSP解析 · 正在下载")
                .setContentText(text)
                .setContentIntent(openQueueIntent(0))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_PROGRESS);
        if (percent >= 0) b.setProgress(100, percent, false);
        else b.setProgress(0, 0, true);
        
        if (text != null && text.length() > 24) {
            b.setStyle(new Notification.BigTextStyle().bigText(text));
        }
        if (runningCount > 0) {
            b.addAction(actionIcon(R.drawable.ic_pause, "全部暂停",
                    ACTION_PAUSE_ALL, REQ_PAUSE_ALL));
        }
        if (pausedCount > 0 && (runningCount == 0 || pausedCount > 0 && failedCount == 0)) {
            b.addAction(actionIcon(R.drawable.ic_play, "全部继续",
                    ACTION_RESUME_ALL, REQ_RESUME_ALL));
        }
        if (failedCount > 0) {
            b.addAction(actionIcon(R.drawable.ic_refresh, "重试失败",
                    ACTION_RETRY_FAILED, REQ_RETRY_FAILED));
        }
        if (activeCount > 0) {
            b.addAction(actionIcon(R.drawable.ic_close, "全部取消",
                    ACTION_CANCEL_ALL, REQ_CANCEL_ALL));
        }
        return b.build();
    }

    private Notification.Action actionIcon(int icon, String title, String action, int req) {
        Intent i = new Intent(this, DownloadService.class);
        i.setAction(action);
        int flags = Build.VERSION.SDK_INT >= 31
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? PendingIntent.getForegroundService(this, req, i, flags)
                : PendingIntent.getService(this, req, i, flags);
        return new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, icon), title, pi).build();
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
        Notification.Builder b = newNotificationBuilder(DONE_CHANNEL);
        b.setSmallIcon(R.drawable.ic_stat_vsp)
                .setContentTitle("VSP解析 · " + title)
                .setContentText(text)
                .setContentIntent(openQueueIntent(1))
                .setAutoCancel(true)
                .setWhen(System.currentTimeMillis())
                .setCategory(Notification.CATEGORY_STATUS);
        Notification.Action openAction = new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_queue),
                "打开队列", openQueueIntent(REQ_DONE_OPEN)).build();
        b.addAction(openAction);
        PendingIntent sharePi = shareDoneIntent();
        if (sharePi != null) {
            Notification.Action shareAction = new Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_share),
                    "分享", sharePi).build();
            b.addAction(shareAction);
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(DONE_ID, b.build());
            } catch (Throwable ignored) {
            }
        }
    }

                                                    
    private PendingIntent shareDoneIntent() {
        try {
            if (lastDoneFilename == null || lastDoneFilename.isEmpty()) return null;
            File f = new File(lastDoneFilename);
            if (!f.isAbsolute()) {
                String dir = EngineRuntime.getSaveDir();
                if (dir == null || dir.isEmpty()) {
                    dir = getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) != null
                            ? new File(getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS), "VSP解析").getAbsolutePath()
                            : "";
                }
                if (!dir.isEmpty()) f = new File(dir, lastDoneFilename);
            }
            if (!f.isFile()) return null;
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(guessMimeType(f.getName()));
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.setClipData(ClipData.newRawUri("", uri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(send, "分享下载文件");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            int flags = Build.VERSION.SDK_INT >= 31
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            return PendingIntent.getActivity(this, REQ_DONE_SHARE, chooser, flags);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String guessMimeType(String name) {
        String n = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        if (n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".webm") || n.endsWith(".mov"))
            return "video/*";
        if (n.endsWith(".mp3") || n.endsWith(".m4a") || n.endsWith(".aac") || n.endsWith(".flac")
                || n.endsWith(".wav") || n.endsWith(".ogg"))
            return "audio/*";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp")
                || n.endsWith(".gif"))
            return "image/*";
        return "*/*";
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
                
                stopForeground(STOP_FOREGROUND_REMOVE);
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
