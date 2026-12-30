package de.robv.android.xposed;
public class XC_MethodHook {
    public static class MethodHookParam { public Object thisObject; }
    public static class Unhook { public final java.lang.reflect.Member member; public final XC_MethodHook callback; public Unhook(java.lang.reflect.Member m, XC_MethodHook c) { member=m; callback=c; } }
    protected void afterHookedMethod(MethodHookParam param) throws Throwable {}
    public final void dispatchAfter(Object receiver) throws Throwable { MethodHookParam p=new MethodHookParam(); p.thisObject=receiver; afterHookedMethod(p); }
}
