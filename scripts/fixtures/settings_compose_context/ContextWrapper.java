package android.content;
import android.content.res.*;
import android.content.pm.*;
public class ContextWrapper extends Context {
 protected final Context base;
 public ContextWrapper(Context value) { base=value; }
 public Context getBaseContext() { return base; }
 @Override public Resources getResources() { return base.getResources(); }
 @Override public AssetManager getAssets() { return base.getAssets(); }
 @Override public Resources.Theme getTheme() { return base.getTheme(); }
 @Override public String getPackageName() { return base.getPackageName(); }
 @Override public Context getApplicationContext() { return base.getApplicationContext(); }
 @Override public ClassLoader getClassLoader() { return base.getClassLoader(); }
 @Override public PackageManager getPackageManager() { return base.getPackageManager(); }
 @Override public Object getSystemService(String name) { return base.getSystemService(name); }
 @Override public Object getSharedPreferences(String name,int mode) { return base.getSharedPreferences(name,mode); }
 @Override public java.io.File getFilesDir() { return base.getFilesDir(); }
}
