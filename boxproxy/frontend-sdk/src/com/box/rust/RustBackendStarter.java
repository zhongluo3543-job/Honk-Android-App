package com.box.rust;

/**
 * Top-level Runnable used by {@link RustBackendClient#ensureStarted} to warm up
 * the decoupled Rust backend off the Android main thread.
 */
public final class RustBackendStarter implements Runnable {
    public RustBackendStarter() {
    }

    @Override
    public void run() {
        RustBackendClient.installBundledHonkCore();
        RustBackendClient.ensureConnected();
    }
}
