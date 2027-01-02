package com.vsp.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

 
                  
                       
                                       
  
                                                         
                                
 
public class AutomationReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (action != null) {
            boolean allowed = Intent.ACTION_BOOT_COMPLETED.equals(action)
                    || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                    || Intent.ACTION_TIME_CHANGED.equals(action)
                    || "android.intent.action.TIMEZONE_CHANGED".equals(action)
                    || "android.intent.action.QUICKBOOT_POWERON".equals(action);
            if (!allowed) return;
        }
        final PendingResult pending = goAsync();
        Context app = context.getApplicationContext();
        if (app == null) app = context;
        QueueStartReceiver.rescheduleIfNeeded(app);
        Automation.runDueCheckAsync(app, () -> {
            try {
                pending.finish();
            } catch (Throwable ignored) {
            }
        });
    }
}
