package t.mma.hooks.core;

import de.robv.android.xposed.XC_MethodHook;
import java.lang.reflect.Member;
import java.util.ArrayList;
import java.util.List;

public final class HookRegistry {
    private static final HookRegistry INSTANCE = new HookRegistry();
    private final List<Record> records = new ArrayList<>();
    public Member failNext;
    public int installed;
    public static HookRegistry get() { return INSTANCE; }

    private static class Record {
        Member method;
        XC_MethodHook callback;
        XC_MethodHook.Unhook handle;
    }

    public XC_MethodHook.Unhook hook(Member method, XC_MethodHook callback) {
        if (method.equals(failNext)) {
            failNext = null;
            throw new IllegalStateException("injected hook failure");
        }
        installed++;
        Record record = new Record();
        record.method = method;
        record.callback = callback;
        record.handle = new XC_MethodHook.Unhook(() -> records.remove(record));
        records.add(record);
        return record.handle;
    }

    public void unhook(XC_MethodHook.Unhook handle) { handle.unhook(); }
    public int size() { return records.size(); }
    public void reset() {
        for (Record record : new ArrayList<>(records)) record.handle.unhook();
    }

    public interface Body { Object run() throws Throwable; }
    public static Object dispatch(Member method, Object receiver, Object[] args, Body body) {
        XC_MethodHook.MethodHookParam param = new XC_MethodHook.MethodHookParam();
        param.thisObject = receiver;
        param.args = args;
        List<Record> invoked = new ArrayList<>();
        try {
            for (Record record : new ArrayList<>(INSTANCE.records)) {
                if (record.method.equals(method) && record.handle.active) {
                    record.callback.before(param);
                    invoked.add(record);
                }
            }
            param.result = body.run();
        } catch (Throwable error) {
            param.throwable = error;
        } finally {
            for (int index = invoked.size() - 1; index >= 0; index--) {
                try { invoked.get(index).callback.after(param); }
                catch (Throwable error) { if (param.throwable == null) param.throwable = error; }
            }
        }
        if (param.throwable != null) {
            if (param.throwable instanceof RuntimeException) throw (RuntimeException) param.throwable;
            if (param.throwable instanceof Error) throw (Error) param.throwable;
            throw new RuntimeException(param.throwable);
        }
        return param.result;
    }
}
