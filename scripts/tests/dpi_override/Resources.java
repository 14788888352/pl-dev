package android.content.res;

import android.util.DisplayMetrics;
import java.lang.reflect.Method;
import t.mma.hooks.core.HookRegistry;

public class Resources {
    private static final Resources SYSTEM = new Resources();
    private Configuration configuration = new Configuration();
    private DisplayMetrics metrics = new DisplayMetrics();
    public int updateCalls;
    public int failUpdates;
    public int nesting;
    public int maximumNesting;

    public static Resources getSystem() { return SYSTEM; }
    public Configuration getConfiguration() { return configuration; }
    public DisplayMetrics getDisplayMetrics() { return metrics; }

    public void seed(Configuration source, DisplayMetrics display) {
        configuration = new Configuration(source);
        metrics = new DisplayMetrics();
        metrics.setTo(display);
    }

    public void updateConfiguration(Configuration source, DisplayMetrics display) {
        final Object[] args = new Object[]{source, display};
        final Method method;
        try { method = Resources.class.getMethod("updateConfiguration", Configuration.class, DisplayMetrics.class); }
        catch (Exception error) { throw new RuntimeException(error); }
        nesting++;
        maximumNesting = Math.max(maximumNesting, nesting);
        if (nesting > 20) throw new IllegalStateException("Recursive density update");
        try {
            HookRegistry.dispatch(method, this, args, () -> {
                updateCalls++;
                if (failUpdates > 0) { failUpdates--; throw new IllegalStateException("Injected resource update failure"); }
                configuration = new Configuration((Configuration) args[0]);
                if (args[1] != null) {
                    metrics = new DisplayMetrics();
                    metrics.setTo((DisplayMetrics) args[1]);
                }
            });
        } finally { nesting--; }
    }
}
