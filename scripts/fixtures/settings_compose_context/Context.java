package android.content;
import android.content.res.*;
import android.content.pm.*;
public class Context {
 public String owner="host"; public String packageName="com.tencent.mm";
 public final Configuration config=new Configuration();
 public final PackageManager pm=new PackageManager();
 public final Object service=new Object(); public final Object prefs=new Object();
 private final Resources resources=new Resources(owner,config);
 private final AssetManager assets=new AssetManager(owner);
 private final Resources.Theme theme=new Resources.Theme(owner);
 public Resources getResources() { return resources; }
 public AssetManager getAssets() { return assets; }
 public Resources.Theme getTheme() { return theme; }
 public String getPackageName() { return packageName; }
 public Context getApplicationContext() { return this; }
 public ClassLoader getClassLoader() { return getClass().getClassLoader(); }
 public PackageManager getPackageManager() { return pm; }
 public Object getSystemService(String name) { return service; }
 public Object getSharedPreferences(String name,int mode) { return prefs; }
 public java.io.File getFilesDir() { return new java.io.File("host-files"); }
}
