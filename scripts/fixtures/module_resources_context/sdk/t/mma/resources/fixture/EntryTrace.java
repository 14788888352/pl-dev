package t.mma.resources.fixture;

import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public final class EntryTrace {
    public static final List<String> events = new ArrayList<>();
    public static final List<Throwable> failures = new ArrayList<>();
    public static Consumer<XC_LoadPackage.LoadPackageParam> onLegacy;
    public static boolean attached;

    public static void reset() {
        events.clear();
        failures.clear();
        onLegacy = null;
        attached = false;
    }
}
