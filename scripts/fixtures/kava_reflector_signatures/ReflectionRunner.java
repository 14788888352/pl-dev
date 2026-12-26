package t.mma.reflector.fixture;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import t.mma.utils.KavaReflector;

/** Executes exact-signature assertions against production KavaReflector. */
public final class ReflectionRunner {
    private static int assertions;

    private ReflectionRunner() {
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        assertions++;
    }

    private static void checkNull(Object value, String message) {
        check(value == null, message + ": " + value);
    }

    public static void main(String[] args) throws Exception {
        checkNull(KavaReflector.findMethod(null, "isOpened"), "null class returns null");
        checkNull(KavaReflector.findMethod(HostFixture.Database.class, null), "null name returns null");
        checkNull(KavaReflector.findMethod(HostFixture.Database.class, ""), "empty name returns null");
        checkNull(KavaReflector.findConstructor(null), "null constructor class returns null");

        // The exact empty signature must reject a class that only has a one-arg member.
        checkNull(KavaReflector.findMethod(HostFixture.OnlyParameterHost.class, "isOpened"),
                "zero-arg request rejects one-arg-only method");
        Method onlyLong = KavaReflector.findMethod(
                HostFixture.OnlyParameterHost.class, "isOpened", long.class);
        check(onlyLong != null && onlyLong.getParameterCount() == 1
                        && onlyLong.getParameterTypes()[0] == long.class,
                "long method exact signature");
        check((Boolean) KavaReflector.invokeOrThrow(
                onlyLong, new HostFixture.OnlyParameterHost(), 1L),
                "long method invocation");

        // This is the real DEX-shaped overload pair: private static isOpened(J)Z
        // alongside public instance isOpened()Z. The production helper must select
        // the latter for an empty signature and reject the former's static shape.
        Method opened = KavaReflector.findMethod(HostFixture.Database.class, "isOpened");
        check(opened != null, "isOpened exact method exists");
        check(opened.getParameterCount() == 0, "isOpened has zero parameters");
        check(opened.getReturnType() == boolean.class, "isOpened returns primitive boolean");
        check(!Modifier.isStatic(opened.getModifiers()), "isOpened is instance method");
        check((Boolean) KavaReflector.invokeOrThrow(opened, new HostFixture.Database()),
                "isOpened invocation uses zero arguments");

        // The same-shape legacy helper is exercised against a class with only a
        // one-argument member, making the wrong arity a stable negative control
        // independent of JVM reflection's overload enumeration order.
        for (int i = 0; i < 5; i++) {
            Method legacy = LegacyReflector.findMethod(HostFixture.OnlyParameterHost.class, "isOpened");
            check(legacy != null && legacy.getParameterCount() == 1
                            && legacy.getParameterTypes()[0] == long.class,
                    "legacy helper selects one-arg-only method, iteration " + i);
            try {
                legacy.invoke(new HostFixture.OnlyParameterHost());
                throw new AssertionError("legacy helper unexpectedly invoked without an argument");
            } catch (IllegalArgumentException expected) {
                assertions++;
            }
        }
        Method legacyOnly = LegacyReflector.findMethod(HostFixture.OnlyParameterHost.class, "isOpened");
        check(legacyOnly != null && legacyOnly.getParameterCount() == 1,
                "legacy empty parameters remain a wildcard negative control");

        // Declared, inherited public and recursive non-public lookup semantics.
        check(KavaReflector.findDeclaredMethod(HostFixture.Child.class, "declared") != null,
                "declared method lookup");
        checkNull(KavaReflector.findDeclaredMethod(HostFixture.Child.class, "inherited"),
                "declared lookup excludes parent");
        Method inherited = KavaReflector.findMethod(HostFixture.Child.class, "inherited");
        check(inherited != null && inherited.getDeclaringClass() == HostFixture.Parent.class,
                "public inherited fallback lookup");
        Method recursive = KavaReflector.findMethodRecursive(
                HostFixture.Child.class, "recursiveProtected");
        check(recursive != null && recursive.getDeclaringClass() == HostFixture.Parent.class,
                "recursive protected lookup");
        check("protected".equals(KavaReflector.invokeOrThrow(recursive, new HostFixture.Child())),
                "recursive protected invocation");

        // Primitive and primitive-array descriptors must remain exact for both
        // constructors and methods; a zero-arg constructor is absent here.
        Class<?> signature = HostFixture.SignatureHost.class;
        checkNull(KavaReflector.findConstructor(signature), "zero-arg constructor rejects parameterized constructors");
        Constructor<?> arrayCtor = KavaReflector.findConstructor(signature, int[].class);
        Constructor<?> intCtor = KavaReflector.findConstructor(signature, int.class);
        check(arrayCtor != null && arrayCtor.getParameterTypes()[0] == int[].class,
                "int-array constructor exact signature");
        check(intCtor != null && intCtor.getParameterTypes()[0] == int.class,
                "primitive int constructor exact signature");
        HostFixture.SignatureHost arrayInstance = (HostFixture.SignatureHost)
                KavaReflector.newInstanceOrThrow(arrayCtor, (Object) new int[]{1, 2, 3});
        HostFixture.SignatureHost intInstance = (HostFixture.SignatureHost)
                KavaReflector.newInstanceOrThrow(intCtor, 7);
        check(arrayInstance.values().length == 3, "array constructor invocation");
        check(intInstance.value() == 7, "primitive constructor invocation");
        Method intMethod = KavaReflector.findDeclaredMethod(signature, "takesInt", int.class);
        Method arrayMethod = KavaReflector.findDeclaredMethod(signature, "takesIntArray", int[].class);
        check(intMethod != null && intMethod.getParameterTypes()[0] == int.class,
                "primitive int method exact signature");
        check(arrayMethod != null && arrayMethod.getParameterTypes()[0] == int[].class,
                "primitive-array method exact signature");
        check(((Number) KavaReflector.invokeOrThrow(intMethod, intInstance, 5)).intValue() == 12,
                "primitive method invocation");
        check(((Number) KavaReflector.invokeOrThrow(
                arrayMethod, arrayInstance, (Object) new int[]{4, 5})).intValue() == 2,
                "primitive-array method invocation");

        // Private declared members are made accessible by the wrapper.
        Method hidden = KavaReflector.findDeclaredMethod(signature, "hidden", int.class);
        check(hidden != null && hidden.canAccess(intInstance), "private method made accessible");
        check(((Number) KavaReflector.invokeOrThrow(hidden, intInstance, 4)).intValue() == 8,
                "private method invocation");

        // invokeOrThrow must preserve the original target cause through reflection.
        Method throwsCause = KavaReflector.findMethod(signature, "throwOriginalCause");
        check(throwsCause != null, "throwing method lookup");
        try {
            KavaReflector.invokeOrThrow(throwsCause, intInstance);
            throw new AssertionError("throwing method unexpectedly returned");
        } catch (InvocationTargetException error) {
            check(error.getCause() == HostFixture.SignatureHost.ORIGINAL_CAUSE,
                    "invokeOrThrow preserves original cause identity");
        }

        System.out.println("PASS assertions=" + assertions
                + " old-helper-arity-failures=5 cause-identity=preserved");
    }
}
