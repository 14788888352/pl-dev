package de.robv.android.xposed;

public class XC_MethodHook {
    public XC_MethodHook() {}
    public XC_MethodHook(int priority) {}
    public static class MethodHookParam { public Object thisObject; public Object[] args = new Object[0]; public Object result; }
    public static class Unhook {
        public final java.lang.reflect.Member member;
        public final XC_MethodHook callback;
        public Unhook(java.lang.reflect.Member member, XC_MethodHook callback) { this.member = member; this.callback = callback; }
    }
    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}
    protected void afterHookedMethod(MethodHookParam param) throws Throwable {}
    public final void dispatch(Object receiver, boolean before) throws Throwable {
        MethodHookParam param = new MethodHookParam(); param.thisObject = receiver;
        if (before) beforeHookedMethod(param); else afterHookedMethod(param);
    }
}
