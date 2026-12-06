package com.box.rust;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts the independent root supervisor after Android boot, without starting the proxy core. */
public final class ServiceControlBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        PendingResult pending = goAsync();
        Thread worker = new Thread(new ServiceControlBootTask(context, pending), "boxproxy-service-control-boot");
        worker.start();
    }
}
