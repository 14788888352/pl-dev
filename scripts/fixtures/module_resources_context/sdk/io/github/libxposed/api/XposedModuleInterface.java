package io.github.libxposed.api;

import android.content.pm.ApplicationInfo;

public interface XposedModuleInterface {
    interface PackageReadyParam {
        String getPackageName();
        ClassLoader getClassLoader();
        ApplicationInfo getApplicationInfo();
    }
}
