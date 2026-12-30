package android.app;
public class Activity extends android.content.Context {
    public final android.content.pm.PackageManager pm=new android.content.pm.PackageManager();
    public final java.util.Set<String> available=new java.util.HashSet<>();
    public final java.util.Set<String> failing=new java.util.HashSet<>();
    public final java.util.List<android.content.Intent> attempts=new java.util.ArrayList<>();
    public final java.util.List<android.content.Intent> started=new java.util.ArrayList<>();
    private final ClassLoader loader=new ClassLoader(Activity.class.getClassLoader()) {
        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if(name.startsWith("com.tencent.mm.")) {
                if(!available.contains(name)) throw new ClassNotFoundException(name);
            }
            return super.loadClass(name,resolve);
        }
    };
    @Override public ClassLoader getClassLoader() { return loader; }
    @Override public android.content.pm.PackageManager getPackageManager() { return pm; }
    @Override public void startActivity(android.content.Intent intent) {
        attempts.add(intent);
        if(failing.contains(intent.target)) throw new IllegalStateException("launch failed");
        started.add(intent);
    }
}
