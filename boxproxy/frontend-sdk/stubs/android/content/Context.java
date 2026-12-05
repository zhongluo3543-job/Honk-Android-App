package android.content;

import android.content.pm.ApplicationInfo;
import java.io.File;

public abstract class Context {
    public static final int RECEIVER_NOT_EXPORTED = 4;
    public abstract Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter);
    public abstract Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter, int flags);
    public abstract Context getApplicationContext();
    public abstract File getFilesDir();
    public abstract ApplicationInfo getApplicationInfo();
}
