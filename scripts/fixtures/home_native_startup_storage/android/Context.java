package android.content;

import android.content.pm.PackageManager;
import java.io.File;
import java.lang.reflect.Proxy;
import java.util.Collections;

/** Real temporary filesystem paths; package identity is the explicit Android execution boundary. */
public class Context {
    public static final int MODE_PRIVATE = 0;
    private final File dataDir;
    private final PackageManager packageManager = new PackageManager();
    public Context() { this(new File(System.getProperty("java.io.tmpdir"), "unused-startup-activity")); }
    public Context(File directory) {
        dataDir = directory.getAbsoluteFile();
        if (!dataDir.isDirectory() && !dataDir.mkdirs()) throw new AssertionError("Cannot create fixture data directory");
    }
    public Context getApplicationContext() { return this; }
    public File getDataDir() { return dataDir; }
    public File getFilesDir() {
        File files = new File(dataDir, "files");
        if (!files.isDirectory() && !files.mkdirs()) throw new AssertionError("Cannot create fixture files directory");
        return files;
    }
    public String getPackageName() { return "com.tencent.mm"; }
    public PackageManager getPackageManager() { return packageManager; }
    public SharedPreferences getSharedPreferences(String name, int mode) {
        // Legacy XML settings are empty. No namespace/classification behavior is implemented here.
        return (SharedPreferences) Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
            new Class<?>[] { SharedPreferences.class }, (proxy, method, args) -> {
                if (method.getName().equals("getAll")) return Collections.emptyMap();
                throw new AssertionError("Unexpected legacy SharedPreferences call: " + method.getName());
            });
    }
}
