package de.robv.android.xposed;

public abstract class XC_MethodHook {
    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}
    protected void afterHookedMethod(MethodHookParam param) throws Throwable {}

    public static class MethodHookParam {
        public Object thisObject;
        public Object[] args;
        public Throwable throwable;
        public Object result;
    }

    public final void before(MethodHookParam param) throws Throwable { beforeHookedMethod(param); }
    public final void after(MethodHookParam param) throws Throwable { afterHookedMethod(param); }

    public static class Unhook {
        private final Runnable release;
        public boolean active = true;
        public Unhook(Runnable release) { this.release = release; }
        public void unhook() {
            if (!active) return;
            active = false;
            release.run();
        }
    }
}
