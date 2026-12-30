package android.content;
public class Context {
    public String getPackageName() { return "com.tencent.mm"; }
    public Context getApplicationContext() { return this; }
    public ClassLoader getClassLoader() { return getClass().getClassLoader(); }
    public android.content.pm.PackageManager getPackageManager() { return null; }
    public void startActivity(Intent intent) {}
}
