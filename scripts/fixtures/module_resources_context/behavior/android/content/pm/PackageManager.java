package android.content.pm;

import android.content.res.Resources;

public abstract class PackageManager {
    public abstract Resources getResourcesForApplication(ApplicationInfo info) throws NameNotFoundException;
    public abstract Resources getResourcesForApplication(String name) throws NameNotFoundException;
    public abstract PackageInfo getPackageInfo(String name, int flags) throws NameNotFoundException;
    public abstract ApplicationInfo getApplicationInfo(String name, int flags) throws NameNotFoundException;

    public static class NameNotFoundException extends Exception {
        public NameNotFoundException() {}
        public NameNotFoundException(String message) { super(message); }
    }
}
