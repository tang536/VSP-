package com.vsp.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

 
                  
                       
                                       
  
                                                         
                                
 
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
