package android.content;

import android.content.pm.PackageManager;
import android.content.pm.ApplicationInfo;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import java.io.File;

public abstract class Context {
    public static final int CONTEXT_IGNORE_SECURITY = 2;
    public abstract String getPackageName();
    public abstract PackageManager getPackageManager();
    public abstract Resources getResources();
    public AssetManager getAssets() { return getResources().getAssets(); }
    public abstract Resources.Theme getTheme();
    public abstract Context getApplicationContext();
    public abstract ClassLoader getClassLoader();
    public abstract Object getSystemService(String name);
    public abstract SharedPreferences getSharedPreferences(String name, int mode);
    public abstract File getFilesDir();
    public abstract Context createPackageContext(String name, int flags) throws PackageManager.NameNotFoundException;
    // Explicit hidden Android method; only behavior builds include this declaration.
    public abstract Context createApplicationContext(ApplicationInfo info, int flags) throws PackageManager.NameNotFoundException;
    public abstract Context createConfigurationContext(Configuration configuration);
    public String getString(int id) { return getResources().getString(id); }
}
