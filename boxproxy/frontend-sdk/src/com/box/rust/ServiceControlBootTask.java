package com.box.rust;

import android.content.BroadcastReceiver;

/** Runs the lightweight boxctl monitor command while the boot broadcast is held open. */
public final class ServiceControlBootTask implements Runnable {
    private final BroadcastReceiver.PendingResult pending;

    public ServiceControlBootTask(BroadcastReceiver.PendingResult pending) {
        this.pending = pending;
    }

    @Override
    public void run() {
        try {
            RustBackendClient.ensureServiceControlSupervisor();
        } finally {
            if (pending != null) {
                pending.finish();
            }
        }
    }
}
