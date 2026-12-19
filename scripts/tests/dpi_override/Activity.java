package android.app;

import android.content.Context;
import android.content.res.Resources;
import t.mma.hooks.core.HookRegistry;
import java.lang.reflect.Method;

public class Activity extends Context {
    public Activity() { super(); }
    public Activity(String packageName, Resources resources) { super(packageName, resources); }
    protected void onResume() {}
    public void resumeForTest() {
        final Method method;
        try { method = Activity.class.getDeclaredMethod("onResume"); }
        catch (Exception error) { throw new RuntimeException(error); }
        HookRegistry.dispatch(method, this, new Object[0], () -> onResume());
    }
}
