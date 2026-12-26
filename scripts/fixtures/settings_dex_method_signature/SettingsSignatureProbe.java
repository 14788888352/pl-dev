package t.mma.settings.fixture;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import t.mma.utils.KavaReflector;

public final class SettingsSignatureProbe {
    static final String TAG = "fixture";
    final ClassLoader classLoader = SettingsSignatureProbe.class.getClassLoader();
    Class<?> settingGroupAccountInfoClass = AccountInfo.class;
    Method methodAccountInfoReturns1;
    final SharedPreferences cachePrefs = new SharedPreferences();
    final Bridge bridge = new Bridge();
    static int assertions, cases;
    Bridge activeBridge() { return bridge; }
    void logDetail(String text) {}
    static class HLog {
        static void e(String text, Throwable error) { throw new AssertionError(text, error); }
    }
    static final class SharedPreferences {
        final Map<String, String> values = new HashMap<>();
        String getString(String key, String fallback) { return values.getOrDefault(key, fallback); }
        Editor edit() { return new Editor(); }
        final class Editor {
            Editor putString(String key, String value) { values.put(key, value); return this; }
        }
    }
    static final class FindMethod {
        MethodMatcher value;
        void matcher(MethodMatcher matcher) { value = matcher; }
    }
    static final class MethodMatcher {
        String owner, returns;
        int number;
        void declaredClass(String value) { owner = value; }
        void usingNumbers(int value) { number = value; }
        void returnType(String value) { returns = value; }
    }
    static final class MethodData {
        final Method method;
        final String name;
        final Throwable failure;
        int reads;
        MethodData(Method value) { this(value, value.getName(), null); }
        MethodData(Method value, String name, Throwable failure) {
            this.method = value; this.name = name; this.failure = failure;
        }
        String getClassName() { return method.getDeclaringClass().getName(); }
        String getName() { return name; }
        Method getMethodInstance(ClassLoader loader) throws Exception {
            reads++;
            expect(loader == SettingsSignatureProbe.class.getClassLoader(), "host loader retained");
            if (failure instanceof Error) throw (Error) failure;
            if (failure instanceof Exception) throw (Exception) failure;
            return method;
        }
    }
    static final class Bridge {
        final List<MethodData> results = new ArrayList<>();
        int searches;
        List<MethodData> findMethod(FindMethod query) {
            searches++;
            expect(query.value.owner.equals(AccountInfo.class.getName()), "owner matcher retained");
            expect(query.value.number == 1 && "int".equals(query.value.returns), "constant and primitive return query retained");
            return results;
        }
    }
    public static final class AccountInfo {
        private int overloaded(int value) { return value; }
        public int overloaded() { return 1; }
        private int argumentOnly(String[] values, int[] flags, boolean enabled) { return 1; }
        private int primitive(long value, byte[] bytes) { return 1; }
        public int zero() { return 1; }
        public String wrongReturn(int value) { return "1"; }
    }
    public static final class OtherOwner { public int zero() { return 1; } }
    static Method method(Class<?> owner, String name, Class<?>... parameters) throws Exception {
        return owner.getDeclaredMethod(name, parameters);
    }
    static void expect(boolean value, String message) {
        assertions++;
        if (!value) throw new AssertionError(message);
    }
    static SettingsSignatureProbe finder(MethodData... candidates) {
        SettingsSignatureProbe value = new SettingsSignatureProbe();
        value.bridge.results.addAll(Arrays.asList(candidates));
        return value;
    }
    static void selected(SettingsSignatureProbe finder, Method expected) {
        finder.resolveAccountInfoReturns1();
        expect(expected.equals(finder.methodAccountInfoReturns1), "metadata signature preserved: " + expected);
        expect(finder.methodAccountInfoReturns1.canAccess(new AccountInfo()), "private method made accessible");
    }
    static void roundTrip(SettingsSignatureProbe finder, Method expected) {
        finder.putMethod(finder.cachePrefs.edit(), "method", expected);
        expect(expected.equals(finder.loadMethod("method")), "cached descriptor restores exact signature");
        expect(finder.cachePrefs.values.get("method").equals(expected.getDeclaringClass().getName() + "#"
                + expected.getName() + finder.descriptor(expected)), "cache serializes full parameter list");
    }
    // PRODUCTION_METHODS

    public static void main(String[] args) throws Exception {
        Method argument = method(AccountInfo.class, "argumentOnly", String[].class, int[].class, boolean.class);
        MethodData data = new MethodData(argument);
        SettingsSignatureProbe arguments = finder(data);
        selected(arguments, argument);
        expect(data.reads == 1, "metadata resolved exactly once");
        expect((Integer) arguments.methodAccountInfoReturns1.invoke(new AccountInfo(), new String[]{"a"}, new int[]{1}, true) == 1,
                "nonzero parameter result really invokes");
        roundTrip(arguments, argument);
        cases++;

        Method zero = method(AccountInfo.class, "zero");
        SettingsSignatureProbe noArgs = finder(new MethodData(zero));
        selected(noArgs, zero);
        expect((Integer) noArgs.methodAccountInfoReturns1.invoke(new AccountInfo()) == 1, "zero result invokes");
        roundTrip(noArgs, zero);
        noArgs.resolveAccountInfoReturns1();
        expect(noArgs.bridge.searches == 1, "already resolved target avoids query");
        cases++;

        Method overload = method(AccountInfo.class, "overloaded", int.class);
        SettingsSignatureProbe overloaded = finder(new MethodData(overload));
        selected(overloaded, overload);
        roundTrip(overloaded, overload);
        Method overloadZero = method(AccountInfo.class, "overloaded");
        roundTrip(overloaded, overloadZero);
        cases++;

        Method primitive = method(AccountInfo.class, "primitive", long.class, byte[].class);
        SettingsSignatureProbe primitives = finder(new MethodData(primitive));
        selected(primitives, primitive);
        roundTrip(primitives, primitive);
        cases++;

        SettingsSignatureProbe stale = finder(
                new MethodData(overload, overload.getName(), new ClassNotFoundException("stale")),
                new MethodData(overload, overload.getName(), new NoClassDefFoundError("stale linked type")),
                new MethodData(overload, overload.getName(), new SecurityException("inaccessible")),
                new MethodData(zero));
        selected(stale, zero);
        expect(stale.bridge.searches == 1, "failed candidate does not restart native query");
        cases++;

        SettingsSignatureProbe invalid = finder(
                new MethodData(method(OtherOwner.class, "zero")),
                new MethodData(method(AccountInfo.class, "wrongReturn", int.class)),
                new MethodData(zero, "differentName", null),
                new MethodData(zero));
        selected(invalid, zero);
        cases++;

        SettingsSignatureProbe allBad = finder(new MethodData(zero, zero.getName(), new ClassNotFoundException("missing")));
        allBad.resolveAccountInfoReturns1();
        expect(allBad.methodAccountInfoReturns1 == null, "unresolvable candidates remain unresolved");
        SettingsSignatureProbe missingOwner = finder(new MethodData(zero));
        missingOwner.settingGroupAccountInfoClass = null;
        missingOwner.resolveAccountInfoReturns1();
        expect(missingOwner.bridge.searches == 0, "missing owner avoids native query");
        cases++;

        SettingsSignatureProbe cache = new SettingsSignatureProbe();
        expect(cache.loadMethodSpec("malformed") == null, "malformed descriptor rejected");
        expect(cache.loadMethodSpec(AccountInfo.class.getName() + "#zero(int)") == null, "parameter mismatch rejected");
        expect(cache.loadMethodSpec(AccountInfo.class.getName() + "#argumentOnly()") == null, "empty descriptor never matches argument-only method");
        cases++;
        System.out.println("PASS settings metadata signatures cases=" + cases + " assertions=" + assertions);
    }
}
