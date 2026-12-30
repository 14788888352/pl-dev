package t.mma;

import de.robv.android.xposed.callbacks.XC_LoadPackage;
import t.mma.resources.fixture.EntryTrace;

public final class ModuleEntry {
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam param) {
        EntryTrace.events.add("legacy-entry");
        if (EntryTrace.onLegacy != null) EntryTrace.onLegacy.accept(param);
    }
}
