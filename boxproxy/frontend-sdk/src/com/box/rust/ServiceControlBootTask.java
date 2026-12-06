package com.box.rust;

import android.content.BroadcastReceiver;
import android.content.Context;

/** Runs the lightweight boxctl monitor command while the boot broadcast is held open. */
public final class ServiceControlBootTask implements Runnable {
    private final Context context;
    private final BroadcastReceiver.PendingResult pending;

    public ServiceControlBootTask(Context context, BroadcastReceiver.PendingResult pending) {
        this.context = context;
        this.pending = pending;
    }

    @Override
    public void run() {
        try {
            RustBackendClient.installBundledHonkCore(context);
            RustBackendClient.ensureServiceControlSupervisor();
        } finally {
            if (pending != null) {
                pending.finish();
            }
        }
    }
}
