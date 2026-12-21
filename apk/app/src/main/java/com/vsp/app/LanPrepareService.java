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
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.core.app.NotificationCompat;

/**
 * 屏幕共享授权期间的占位前台服务。
 *
 * Android 的系统屏幕共享选择界面是独立的系统 Activity，打开后本应用会退到后台。
 * 如果此时还没有前台服务，部分厂商的省电策略会直接把进程清理掉，用户选完共享内容
 * 回来时应用已经消失（看起来像闪退）。这里在拉起系统界面之前先起一个 dataSync
 * 前台服务把进程维持在可见优先级，真正的 LanScreenService 启动后会把它停掉。
 */
public final class LanPrepareService extends Service {

    private static final String CHANNEL_ID = "vsp_lan_screen";
    private static final int NOTI_ID = 0x5A16;
    /** 用户一直不选时自动收尾，避免通知栏留下永久占位。 */
    private static final long TIMEOUT_MS = 5 * 60 * 1000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = this::stopSelf;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "局域网屏幕共享",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("全能工具箱局域网远控正在等待屏幕共享授权");
                if (nm != null) nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int piFlags = Build.VERSION.SDK_INT >= 31
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlags);
            Notification n = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_menu_view)
                    .setContentTitle("全能工具箱")
                    .setContentText("正在等待屏幕共享授权…")
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .build();
            boolean started = false;
            try {
                if (Build.VERSION.SDK_INT >= 29)
                    startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                else
                    startForeground(NOTI_ID, n);
                started = true;
            } catch (Throwable ignored) {
                try {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                } catch (Throwable ignored2) {
                }
            }
            if (!started) {
                // 系统拒绝 dataSync 前台服务时，回退为普通前台服务；仍失败则停止服务。
                startForeground(NOTI_ID, n);
            }
            main.removeCallbacks(timeout);
            main.postDelayed(timeout, TIMEOUT_MS);
        } catch (Throwable t) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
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
        main.removeCallbacks(timeout);
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(timeout);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
