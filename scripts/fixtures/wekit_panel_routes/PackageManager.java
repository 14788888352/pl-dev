package android.content.pm;
public class PackageManager {
    public final PackageInfo info=new PackageInfo();
    public boolean fail;
    public PackageInfo getPackageInfo(String name,int flags) {
        if(fail) throw new IllegalStateException("package info unavailable");
        return info;
    }
}
