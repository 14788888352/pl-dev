package io.github.libxposed.api;

import android.content.pm.ApplicationInfo;
import t.mma.resources.fixture.EntryTrace;

public abstract class XposedModule {
    public ApplicationInfo suppliedModuleInfo;

    public ApplicationInfo getModuleApplicationInfo() {
        EntryTrace.events.add("module-info");
        if (!EntryTrace.attached) throw new AssertionError("trusted module metadata read before attach");
        return suppliedModuleInfo;
    }

    public abstract void onPackageReady(XposedModuleInterface.PackageReadyParam param);
}
