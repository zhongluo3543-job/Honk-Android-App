package com.box.rust;

/** Executes a keyguard-originated Service Control event off the broadcast thread. */
public final class ServiceControlEventTask implements Runnable {
    private final String event;

    public ServiceControlEventTask(String event) {
        this.event = event;
    }

    @Override
    public void run() {
        RustBackendClient.dispatchServiceControlEvent(event);
    }
}
