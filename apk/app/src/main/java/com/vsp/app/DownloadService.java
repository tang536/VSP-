package com.vsp.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * 下载保活：只负责在前台显示一条「正在下载」通知。
 * 真正的下载线程仍在应用进程里的 Python 引擎中；前台服务的作用是让系统
 * 在用户切到后台时不要很快冻结 / 回收这个进程。
 */
public class DownloadService extends Service {
    private static final String CHANNEL = "vsp_download_keepalive";
    private static final int NOTI_ID = 0x1201;
    private static final String EXTRA_COUNT = "count";
    private static volatile boolean running;

    public static void sync(Context context, int activeCount) {
        if (context == null) return;
        try {
            Intent i = new Intent(context, DownloadService.class);
            if (activeCount > 0) {
                i.putExtra(EXTRA_COUNT, activeCount);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    context.startForegroundService(i);
                else context.startService(i);
            } else if (running) {
                context.stopService(i);
            }
        } catch (Throwable ignored) {
            // Android 12 起后台启动前台服务可能被拒；下载本身仍在继续，不要因此崩溃。
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "后台下载",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("下载进行中保持任务不被系统中断");
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        int count = intent == null ? 1 : Math.max(1, intent.getIntExtra(EXTRA_COUNT, 1));
        Notification n = build(count);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTI_ID, n);
        }
        return START_NOT_STICKY;
    }

    private Notification build(int count) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_download)
                .setContentTitle("VSP解析 · 正在下载")
                .setContentText(count + " 个任务进行中，完成后会自动停止")
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(0, 0, true);
        return b.build();
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
