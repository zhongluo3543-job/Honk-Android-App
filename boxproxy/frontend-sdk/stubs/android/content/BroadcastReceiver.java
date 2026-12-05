package android.content;

public abstract class BroadcastReceiver {
    public static class PendingResult {
        public void finish() {}
    }
    public abstract void onReceive(Context context, Intent intent);
    public PendingResult goAsync() { return new PendingResult(); }
}
