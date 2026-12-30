package android.content;

import android.content.pm.PackageManager;
import android.content.pm.ApplicationInfo;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import java.io.File;

public class ContextWrapper extends Context {
    private final Context base;
    public ContextWrapper(Context base) { this.base = base; }
    public Context getBaseContext() { return base; }
    @Override public String getPackageName() { return base.getPackageName(); }
    @Override public PackageManager getPackageManager() { return base.getPackageManager(); }
    @Override public Resources getResources() { return base.getResources(); }
    @Override public AssetManager getAssets() { return base.getAssets(); }
    @Override public Resources.Theme getTheme() { return base.getTheme(); }
    @Override public Context getApplicationContext() { return base.getApplicationContext(); }
    @Override public ClassLoader getClassLoader() { return base.getClassLoader(); }
    @Override public Object getSystemService(String name) { return base.getSystemService(name); }
    @Override public SharedPreferences getSharedPreferences(String name, int mode) {
        return base.getSharedPreferences(name, mode);
    }
    @Override public File getFilesDir() { return base.getFilesDir(); }
    @Override public Context createPackageContext(String name, int flags) throws PackageManager.NameNotFoundException {
        return base.createPackageContext(name, flags);
    }
    @Override public Context createConfigurationContext(Configuration configuration) {
        return base.createConfigurationContext(configuration);
    }
    @Override public Context createApplicationContext(ApplicationInfo info, int flags) throws PackageManager.NameNotFoundException {
        return base.createApplicationContext(info, flags);
    }
}
