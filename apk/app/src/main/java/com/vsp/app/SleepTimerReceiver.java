package com.vsp.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

                                   
public class SleepTimerReceiver extends BroadcastReceiver {

    public static final String ACTION_SLEEP_TIMER = "com.vsp.app.action.SLEEP_TIMER";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!ACTION_SLEEP_TIMER.equals(intent.getAction())) return;
        PlaybackService.handleSleepAlarm(context.getApplicationContext());
    }
}
