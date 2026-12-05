package com.box.rust;

import android.util.Log;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;

/**
 * Top-level daemon thread that drains stdout/stderr of the managed libboxproxyd.so
 * child process so OS pipe buffers never block the Rust Tokio backend.
 */
public final class RustProcessDrainer implements Runnable {
    private static final String TAG = "BoxProxyRustDaemon";
    private final InputStream stream;

    public RustProcessDrainer(InputStream stream) {
        this.stream = stream;
    }

    @Override
    public void run() {
        if (this.stream == null) {
            return;
        }
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new InputStreamReader(this.stream, "UTF-8"));
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.length() > 0 && !line.startsWith("BOXPROXYD_READY ")) {
                    Log.d(TAG, line);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
