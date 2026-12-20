package android.app;

import android.os.Bundle;
import android.os.PersistableBundle;
import t.mma.hooks.core.HookRegistry;
import java.lang.reflect.Method;

public class Instrumentation {
    public void callActivityOnCreate(Activity activity, Bundle bundle) {
        dispatch(new Class<?>[]{Activity.class, Bundle.class}, new Object[]{activity, bundle});
    }
    public void callActivityOnCreate(Activity activity, Bundle bundle, PersistableBundle persistent) {
        dispatch(new Class<?>[]{Activity.class, Bundle.class, PersistableBundle.class}, new Object[]{activity, bundle, persistent});
    }
    private void dispatch(Class<?>[] types, Object[] args) {
        final Method method;
        try { method = Instrumentation.class.getDeclaredMethod("callActivityOnCreate", types); }
        catch (Exception error) { throw new RuntimeException(error); }
        HookRegistry.dispatch(method, this, args, () -> {});
    }
}
