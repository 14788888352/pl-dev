package de.robv.android.xposed;

public final class XposedBridge {
    public static XC_MethodHook.Unhook hookMethod(java.lang.reflect.Member method, XC_MethodHook callback) {
        return new XC_MethodHook.Unhook(() -> {});
    }
}
