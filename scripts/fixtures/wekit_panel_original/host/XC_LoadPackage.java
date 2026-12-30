package de.robv.android.xposed.callbacks;

public final class XC_LoadPackage {
    public static final class LoadPackageParam {
        public String processName;
        public String packageName;
        public ClassLoader classLoader;
    }
}
