package com.vsp.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 睡眠定时到点的闹钟接收器：不依赖 Activity 是否在前台。 */
public class SleepTimerReceiver extends BroadcastReceiver {

    public static final String ACTION_SLEEP_TIMER = "com.vsp.app.action.SLEEP_TIMER";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!ACTION_SLEEP_TIMER.equals(intent.getAction())) return;
        PlaybackService.handleSleepAlarm(context.getApplicationContext());
    }
}
