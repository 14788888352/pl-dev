package t.mma.modern;

import io.github.libxposed.api.XposedModule;
import t.mma.resources.fixture.EntryTrace;

public final class ModernXposedRuntime {
    public static void attach(XposedModule module) {
        EntryTrace.events.add("attach");
        EntryTrace.attached = true;
    }
    public static void log(String message, Throwable error) {
        EntryTrace.events.add("log");
        EntryTrace.failures.add(error);
    }
}
