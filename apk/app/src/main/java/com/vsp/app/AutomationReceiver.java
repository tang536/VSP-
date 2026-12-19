package com.vsp.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 订阅 / 定时下载的唤醒入口：
 * - AlarmManager 到点唤醒；
 * - 开机、应用更新后、系统时间或时区变化时重排下一次闹钟并补跑到期任务。
 *
 * goAsync() 让广播接收方在后台线程里完成 Python 初始化 / 到期收集 / 入队 / ack，
 * 全部结束后再 finish，避免阻塞主线程和超过广播时限。
 */
public class AutomationReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        final PendingResult pending = goAsync();
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        Automation.runDueCheckAsync(app, () -> {
            try {
                pending.finish();
            } catch (Throwable ignored) {
            }
        });
    }
}
