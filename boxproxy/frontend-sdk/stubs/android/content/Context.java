package android.content;

import android.content.pm.ApplicationInfo;
import java.io.File;

public abstract class Context {
    public abstract Context getApplicationContext();
    public abstract File getFilesDir();
    public abstract ApplicationInfo getApplicationInfo();
}
