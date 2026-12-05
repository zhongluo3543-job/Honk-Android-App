package com.box.rust;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Bridges Android keyguard broadcasts into the root-owned boxctl supervisor. */
public final class ServiceControlReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        String event = null;
        if (Intent.ACTION_SCREEN_OFF.equals(action)) {
            event = "device-locked";
        } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
            event = "device-unlocked";
        }
        if (event != null) {
            Thread worker = new Thread(new ServiceControlEventTask(event), "boxproxy-service-control-event");
            worker.setDaemon(true);
            worker.start();
        }
    }
}
