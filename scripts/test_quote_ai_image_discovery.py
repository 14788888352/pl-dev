"""Compile actual DexFinder image discovery methods with a focused fake DexKit bridge.

Production Java resolver, validators, descriptor cache methods and image load/save
slices are extracted verbatim, not reimplemented or only asserted as text.
Fake query/results model activeBridge, detached MethodData and SharedPreferences.
JDK reflection checks full-path builder discovery, owner-specific getters, exact
shape/ambiguity rejection, cache reopen and cached best/token precedence.
No Gradle, Android execution, APK, device or network is used.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/dexkit/DexFinder.java"
SIGNATURES = (
    "private void resolveImageBestPathApi()",
    "private Method findImageStorageGetter(Class<?> storageClass)",
    "private boolean isImageBestPathMethod(Method method)",
    "private boolean isImageStorageGetter(Method method, Class<?> storageClass)",
    "private boolean isImageTokenPathMethod(Method method)",
    "private boolean isImageStoragePathMethod(Method method)",
    "private FindMethod mkMethodUsingStrings(String... strings)",
    "private Method loadMethod(String key)",
    "private Class<?>[] parseParamTypes(String paramsText)",
    "private Class<?> typeOf(String name)",
    "private void putMethod(SharedPreferences.Editor editor, String key, Method method)",
    "private String methodSpec(Method method)",
)


def extract_method(source: str, signature: str) -> str:
    """Keep full production bodies; balance Java braces outside strings/comments."""
    start = source.index("    " + signature)
    opening = source.index("{", start)
    depth, index, state = 0, opening, "code"
    while index < len(source):
        char = source[index]
        following = source[index + 1:index + 2]
        if state == "code":
            if char == '"':
                state = "string"
            elif char == "'":
                state = "char"
            elif char == "/" and following == "/":
                state = "line"
                index += 1
            elif char == "/" and following == "*":
                state = "block"
                index += 1
            elif char == "{":
                depth += 1
            elif char == "}":
                depth -= 1
                if depth == 0:
                    return source[start:index + 1]
        elif state in ("string", "char"):
            if char == "\\":
                index += 1
            elif (state == "string" and char == '"') or (state == "char" and char == "'"):
                state = "code"
        elif state == "line" and char == "\n":
            state = "code"
        elif state == "block" and char == "*" and following == "/":
            state = "code"
            index += 1
        index += 1
    raise AssertionError(f"Unclosed Java method: {signature}")


PREAMBLE = r'''import java.lang.reflect.*;
import java.util.*;
public class ImageDiscovery {
    final ClassLoader classLoader = ImageDiscovery.class.getClassLoader();
    static final String TAG = "fixture";
    Method imageBestPathMethod, imageTokenPathMethod, imageStorageGetterMethod, imageStoragePathMethod;
    SharedPreferences cachePrefs = new SharedPreferences();
    static class SharedPreferences {
        final Map<String, String> values = new HashMap<>();
        String getString(String key, String fallback) { return values.getOrDefault(key, fallback); }
        Editor edit() { return new Editor(); }
        class Editor {
            Editor putString(String key, String value) { values.put(key, value); return this; }
        }
    }
    final Bridge bridge = new Bridge();
    Bridge activeBridge() { return bridge; }
    void logDetail(String value) {}
    String methodName(Method method) { return method == null ? "" : method.getName(); }
    static class HLog {
        static void e(String message, Throwable error) { throw new AssertionError(message, error); }
    }
    static class KavaReflector {
        static boolean isStatic(Method method) { return method != null && Modifier.isStatic(method.getModifiers()); }
        static Method accessible(Method method) { method.setAccessible(true); return method; }
        static Class<?> loadClass(String name, ClassLoader loader) throws ClassNotFoundException {
            return Class.forName(name, false, loader);
        }
        static Method findDeclaredMethod(Class<?> owner, String name, Class<?>[] params) throws NoSuchMethodException {
            return accessible(owner.getDeclaredMethod(name, params));
        }
    }
    static class FindMethod {
        MethodMatcher matcher;
        void matcher(MethodMatcher value) { matcher = value; }
    }
    static class MethodMatcher {
        List<String> strings;
        Integer count;
        String returnType;
        void usingStrings(List<String> values) { strings = values; }
        void paramCount(int value) { count = value; }
        void returnType(String value) { returnType = value; }
        void returnType(Class<?> value) { returnType = value.getName(); }
        void paramTypes(Class<?>... values) {
            expect(Arrays.equals(values, new Class<?>[]{String.class, String.class, String.class, boolean.class}),
                "full-path query uses exact four parameter types");
            count = values.length;
        }
    }
    static class MethodData {
        final Method method;
        final boolean broken;
        MethodData(Method method) { this(method, false); }
        MethodData(Method method, boolean broken) { this.method = method; this.broken = broken; }
        Method getMethodInstance(ClassLoader loader) {
            expect(loader == ImageDiscovery.class.getClassLoader(), "MethodData uses host loader");
            if (broken) throw new IllegalStateException("unresolvable detached result");
            return method;
        }
    }
    static class Bridge {
        List<MethodData> best = new ArrayList<>(), tokens = new ArrayList<>(), full = new ArrayList<>();
        Map<String, List<MethodData>> getters = new HashMap<>();
        int bestSearches, tokenSearches, fullSearches;
        List<String> getterSearches = new ArrayList<>();
        List<MethodData> findMethod(FindMethod query) {
            MethodMatcher matcher = query.matcher;
            if (matcher.strings != null) {
                if (matcher.strings.equals(List.of("[getBigPicPath] msg is null."))) {
                    bestSearches++; return best;
                }
                if (matcher.strings.equals(List.of("THUMBNAIL://", "THUMBNAIL_DIRPATH://", "read img buf failed: "))) {
                    tokenSearches++; return tokens;
                }
                expect(matcher.strings.equals(List.of("SERVERID://", "THUMBNAIL_DIRPATH://", "read img buf failed: ")),
                    "full-path discovery retains exact verified string query");
                fullSearches++; return full;
            }
            expect(Objects.equals(matcher.count, 0) && matcher.returnType != null,
                "getter query requires zero parameters and exact owner return class");
            getterSearches.add(matcher.returnType);
            return getters.getOrDefault(matcher.returnType, List.of());
        }
    }
    public static class BestStorage {
        static final BestStorage SHARED = new BestStorage();
        public String best(com.tencent.mm.storage.NativeMessage message) { return "best"; }
        public String full(String token, String prefix, String suffix, boolean mkdir) { return "best-full"; }
        public String token(String token, boolean original) { return "best-token"; }
        public static BestStorage instance() { return SHARED; }
    }
    public static class TokenStorage {
        static final TokenStorage SHARED = new TokenStorage();
        public String token(String token, boolean original) { return "token"; }
        public String full(String token, String prefix, String suffix, boolean mkdir) { return "token-full"; }
        public static TokenStorage instance() { return SHARED; }
    }
    public static class FullStorage {
        static final FullStorage SHARED = new FullStorage();
        public String full(String token, String prefix, String suffix, boolean mkdir) {
            expect(prefix.isEmpty() && suffix.isEmpty() && !mkdir, "native builder invoked without thumbnail prefix or mkdir");
            return "/data/image2/ab/cd/" + token;
        }
        public String other(String token, String prefix, String suffix, boolean mkdir) { return "other"; }
        public static FullStorage instance() { return SHARED; }
    }
    public static class StaticBest {
        public static String best(com.tencent.mm.storage.NativeMessage message) { return "raw-big-path.jpg"; }
    }
    public static class InvalidEntries {
        public String boxedFull(String a, String b, String c, Boolean d) { return ""; }
        public String intFull(String a, String b, String c, int d) { return ""; }
        public Object returnFull(String a, String b, String c, boolean d) { return ""; }
        public String paramFull(String a, Object b, String c, boolean d) { return ""; }
        public String shortFull(String a, String b, boolean d) { return ""; }
        public static String staticFull(String a, String b, String c, boolean d) { return ""; }
        public static String staticToken(String token, boolean original) { return ""; }
        public String badToken(String token, int original) { return ""; }
        public String wrongBest(String message) { return ""; }
        public BestStorage nonstaticGetter() { return null; }
        public static BestStorage getterWithArgument(int ignored) { return null; }
        public static Object wrongReturnGetter() { return null; }
    }
    static int cases, assertions;
    static void expect(boolean value, String reason) {
        assertions++;
        if (!value) throw new AssertionError(reason);
    }
    static Method method(Class<?> owner, String name, Class<?>... params) throws Exception {
        return owner.getDeclaredMethod(name, params);
    }
    interface Case { void run() throws Exception; }
    static void test(String name, Case action) throws Exception {
        cases++; action.run(); System.out.println("PASS " + name);
    }
'''

FIXTURE = r'''
    public static void main(String[] args) throws Exception {
        Method best = method(BestStorage.class, "best", com.tencent.mm.storage.NativeMessage.class);
        Method token = method(TokenStorage.class, "token", String.class, boolean.class);
        Method bestToken = method(BestStorage.class, "token", String.class, boolean.class);
        Method bestGetter = method(BestStorage.class, "instance");
        Method tokenGetter = method(TokenStorage.class, "instance");
        test("token-only discovery resolves its own storage getter without best path", () -> {
            ImageDiscovery finder = new ImageDiscovery();
            finder.bridge.tokens = List.of(new MethodData(token));
            finder.bridge.getters.put(TokenStorage.class.getName(), List.of(new MethodData(tokenGetter)));
            finder.resolveImageBestPathApi();
            expect(finder.imageBestPathMethod == null && finder.imageTokenPathMethod == token, "token remains usable when best absent");
            expect(finder.imageStorageGetterMethod == tokenGetter, "token owner getter is discovered");
            expect(finder.imageStorageGetterMethod.invoke(null) == TokenStorage.SHARED, "getter is actually invocable");
            expect(finder.bridge.getterSearches.equals(List.of(TokenStorage.class.getName())), "only token owner is queried");
        });
        test("cached token and getter survive missing best without repeated getter lookup", () -> {
            ImageDiscovery finder = new ImageDiscovery();
            finder.imageTokenPathMethod = token; finder.imageStorageGetterMethod = tokenGetter;
            finder.resolveImageBestPathApi();
            expect(finder.imageStorageGetterMethod == tokenGetter && finder.imageTokenPathMethod == token, "cached token service retained");
            expect(finder.bridge.bestSearches == 1 && finder.bridge.tokenSearches == 0 && finder.bridge.getterSearches.isEmpty(), "cached getter is not cleared or rediscovered");
        });
        test("valid best getter wins over a different token owner", () -> {
            ImageDiscovery finder = new ImageDiscovery();
            finder.imageBestPathMethod = best; finder.imageStorageGetterMethod = bestGetter;
            finder.bridge.tokens = List.of(new MethodData(token));
            finder.bridge.getters.put(TokenStorage.class.getName(), List.of(new MethodData(tokenGetter)));
            finder.resolveImageBestPathApi();
            expect(finder.imageStorageGetterMethod == bestGetter, "token getter cannot overwrite verified best getter");
            expect(finder.bridge.getterSearches.isEmpty(), "valid best getter needs no lookup");
        });
        test("newly discovered best getter takes priority over cached token getter", () -> {
            ImageDiscovery finder = new ImageDiscovery();
            finder.bridge.best = List.of(new MethodData(best));
            finder.imageTokenPathMethod = token; finder.imageStorageGetterMethod = tokenGetter;
            finder.bridge.getters.put(BestStorage.class.getName(), List.of(new MethodData(bestGetter)));
            finder.resolveImageBestPathApi();
            expect(finder.imageStorageGetterMethod == bestGetter, "best owner replaces token getter when now available");
            expect(finder.bridge.getterSearches.equals(List.of(BestStorage.class.getName())), "best owner queried first and only");
        });
        test("missing best getter falls back to independently verified token getter", () -> {
            ImageDiscovery finder = new ImageDiscovery();
            finder.imageBestPathMethod = best; finder.imageTokenPathMethod = token;
            finder.bridge.getters.put(TokenStorage.class.getName(), List.of(new MethodData(tokenGetter)));
            finder.resolveImageBestPathApi();
            expect(finder.imageStorageGetterMethod == tokenGetter, "token getter covers missing best getter");
            expect(finder.bridge.getterSearches.equals(List.of(BestStorage.class.getName(), TokenStorage.class.getName())), "getter precedence is best then token");
        });
        test("cached invalid entries cannot suppress verified token discovery", () -> {
            ImageDiscovery finder = new ImageDiscovery();
            finder.imageBestPathMethod = method(InvalidEntries.class, "wrongBest", String.class);
            finder.imageTokenPathMethod = method(InvalidEntries.class, "badToken", String.class, int.class);
            finder.bridge.tokens = List.of(new MethodData(token, true),
                new MethodData(method(InvalidEntries.class, "staticToken", String.class, boolean.class)), new MethodData(token));
            finder.bridge.getters.put(TokenStorage.class.getName(), List.of(
                new MethodData(bestGetter), new MethodData(tokenGetter, true), new MethodData(tokenGetter)));
            finder.resolveImageBestPathApi();
            expect(finder.imageBestPathMethod == null && finder.imageTokenPathMethod == token, "invalid entries discarded and later valid token selected");
            expect(finder.imageStorageGetterMethod == tokenGetter, "wrong-owner and broken getters skipped");
        });
        test("best and token sharing owner preserve the best storage getter", () -> {
            ImageDiscovery finder = new ImageDiscovery();
            finder.bridge.best = List.of(new MethodData(best)); finder.bridge.tokens = List.of(new MethodData(bestToken));
            finder.bridge.getters.put(BestStorage.class.getName(), List.of(new MethodData(bestGetter)));
            finder.resolveImageBestPathApi();
            expect(finder.imageStorageGetterMethod == bestGetter, "same owner getter is retained");
            expect(finder.bridge.getterSearches.equals(List.of(BestStorage.class.getName())), "one owner getter lookup");
        });
        test("token getter shape rejects wrong-return nonstatic and parameterized methods", () -> {
            ImageDiscovery finder = new ImageDiscovery(); finder.imageTokenPathMethod = token;
            finder.bridge.getters.put(TokenStorage.class.getName(), List.of(
                new MethodData(method(InvalidEntries.class, "nonstaticGetter")),
                new MethodData(method(InvalidEntries.class, "getterWithArgument", int.class)),
                new MethodData(method(InvalidEntries.class, "wrongReturnGetter"))));
            finder.resolveImageBestPathApi();
            expect(finder.imageStorageGetterMethod == null, "no speculative getter published");
        });
        test("four-parameter full-path discovery rejects every invalid shape", () -> {
            ImageDiscovery finder = new ImageDiscovery();
            Method full = method(FullStorage.class, "full", String.class, String.class, String.class, boolean.class);
            finder.bridge.full = List.of(
                new MethodData(method(InvalidEntries.class, "boxedFull", String.class, String.class, String.class, Boolean.class)),
                new MethodData(method(InvalidEntries.class, "intFull", String.class, String.class, String.class, int.class)),
                new MethodData(method(InvalidEntries.class, "returnFull", String.class, String.class, String.class, boolean.class)),
                new MethodData(method(InvalidEntries.class, "paramFull", String.class, Object.class, String.class, boolean.class)),
                new MethodData(method(InvalidEntries.class, "shortFull", String.class, String.class, boolean.class)),
                new MethodData(method(InvalidEntries.class, "staticFull", String.class, String.class, String.class, boolean.class)),
                new MethodData(full));
            Method fullGetter = method(FullStorage.class, "instance");
            finder.bridge.getters.put(FullStorage.class.getName(), List.of(new MethodData(fullGetter)));
            finder.resolveImageBestPathApi();
            expect(finder.imageStoragePathMethod == full, "only exact nonstatic String(String,String,String,boolean) is accepted");
            expect(finder.imageStorageGetterMethod == fullGetter, "full-path owner supplies its exact static getter");
            expect(finder.bridge.fullSearches == 1, "full-path query executes once");
            expect("/data/image2/ab/cd/token".equals(full.invoke(FullStorage.SHARED, "token", "", "", false)),
                "four arguments reach the real extracted API shape");
        });
        test("ambiguous full-path candidates publish no arbitrary winner", () -> {
            ImageDiscovery finder = new ImageDiscovery();
            finder.bridge.full = List.of(
                new MethodData(method(FullStorage.class, "full", String.class, String.class, String.class, boolean.class)),
                new MethodData(method(FullStorage.class, "other", String.class, String.class, String.class, boolean.class)));
            finder.resolveImageBestPathApi();
            expect(finder.imageStoragePathMethod == null, "two valid owner-local builders are ambiguous");
            expect(finder.imageStorageGetterMethod == null && finder.bridge.getterSearches.isEmpty(),
                "ambiguous builder does not guess or publish a getter");
        });
        test("full-path candidate is constrained to the best-path owner", () -> {
            ImageDiscovery finder = new ImageDiscovery();
            Method bestFull = method(BestStorage.class, "full", String.class, String.class, String.class, boolean.class);
            finder.imageBestPathMethod = best;
            finder.imageStorageGetterMethod = bestGetter;
            finder.bridge.full = List.of(
                new MethodData(method(TokenStorage.class, "full", String.class, String.class, String.class, boolean.class)),
                new MethodData(bestFull));
            finder.resolveImageBestPathApi();
            expect(finder.imageStoragePathMethod == bestFull, "other owner's valid overload cannot displace best owner");
            expect(finder.imageStorageGetterMethod == bestGetter && finder.bridge.getterSearches.isEmpty(),
                "best owner's cached getter remains authoritative");
        });
        test("static best-path utility does not impose its owner on storage builder", () -> {
            ImageDiscovery finder = new ImageDiscovery();
            Method staticBest = method(StaticBest.class, "best", com.tencent.mm.storage.NativeMessage.class);
            Method full = method(FullStorage.class, "full", String.class, String.class, String.class, boolean.class);
            Method fullGetter = method(FullStorage.class, "instance");
            finder.bridge.best = List.of(new MethodData(staticBest));
            finder.bridge.full = List.of(new MethodData(full));
            finder.bridge.getters.put(FullStorage.class.getName(), List.of(new MethodData(fullGetter)));
            finder.resolveImageBestPathApi();
            expect(finder.imageBestPathMethod == staticBest && Modifier.isStatic(staticBest.getModifiers()),
                "static best-path utility is retained without requiring its instance");
            expect(finder.imageStoragePathMethod == full && finder.imageStorageGetterMethod == fullGetter,
                "native storage builder and getter resolve from their own declaring class");
            expect(finder.bridge.getterSearches.equals(List.of(FullStorage.class.getName())),
                "static utility owner is never guessed as the storage getter owner");
            expect("raw-big-path.jpg".equals(staticBest.invoke(null, new com.tencent.mm.storage.NativeMessage())),
                "static best-path utility remains invocable");
        });
        test("image discovery methods survive cache save and fresh-instance reopen", () -> {
            ImageDiscovery finder = new ImageDiscovery();
            finder.imageBestPathMethod = best;
            finder.imageTokenPathMethod = token;
            finder.imageStorageGetterMethod = bestGetter;
            finder.imageStoragePathMethod = method(BestStorage.class, "full", String.class, String.class, String.class, boolean.class);
            SharedPreferences persisted = finder.cachePrefs;
            finder.saveImageCache();
            expect(persisted.getString("imageBestPathMethod", "").equals(finder.methodSpec(best)),
                "save slice writes production method descriptor");
            expect(persisted.getString("imageStoragePathMethod", "").equals(finder.methodSpec(finder.imageStoragePathMethod)),
                "save slice persists four-parameter builder descriptor");
            ImageDiscovery reopened = new ImageDiscovery();
            reopened.cachePrefs = persisted;
            reopened.loadImageCache();
            expect(reopened.imageBestPathMethod.equals(best) && reopened.imageTokenPathMethod.equals(token),
                "best and token methods reopen through production descriptor parser");
            expect(reopened.imageStorageGetterMethod.equals(bestGetter)
                    && reopened.imageStoragePathMethod.equals(finder.imageStoragePathMethod),
                "owner getter and full-path method reopen with exact declaring owner and parameters");
        });
        test("no discovered image entries publish no storage getter", () -> {
            ImageDiscovery finder = new ImageDiscovery(); finder.imageStorageGetterMethod = tokenGetter; finder.resolveImageBestPathApi();
            expect(finder.imageBestPathMethod == null && finder.imageTokenPathMethod == null && finder.imageStorageGetterMethod == null, "empty discovery clears unrelated cached storage getter");
            expect(finder.bridge.getterSearches.isEmpty(), "null owner never triggers global getter guessing");
        });
        System.out.println("RESULT image storage discovery: " + cases + " cases, " + assertions + " assertions, 0 failures");
    }
}
'''


def main() -> None:
    java = os.environ.get("JAVA")
    if not java and os.environ.get("JAVA_HOME"):
        java = str(Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    if not java:
        java = shutil.which("java")
    if not java:
        for ancestor in ROOT.parents:
            java = next((str(p) for p in (ancestor / ".toolchain").glob("jdk*/bin/java.exe")), None)
            if java:
                break
    if not java:
        raise RuntimeError("Set JAVA or JAVA_HOME to the local JDK")
    javac = str(Path(java).with_name("javac.exe" if os.name == "nt" else "javac"))
    before = hashlib.sha256(SOURCE.read_bytes()).hexdigest()
    source = SOURCE.read_text(encoding="utf-8")
    extracted = "\n\n".join(extract_method(source, signature) for signature in SIGNATURES)
    # Execute the real image assignments within the real load/save boundaries,
    # together with production descriptor read/write helpers (no Android globals).
    load = extract_method(source, "private boolean loadCache()")
    save = extract_method(source, "private void saveCache()")
    load_slice = load[load.index('            imageBestPathMethod = loadMethod("imageBestPathMethod");'):
                      load.index('            sendFileMethod = loadMethod("sendFileMethod");')]
    save_slice = save[save.index('            putMethod(editor, "imageBestPathMethod", imageBestPathMethod);'):
                      save.index('            putMethod(editor, "sendFileMethod", sendFileMethod);')]
    extracted += "\n    void loadImageCache() {\n" + load_slice + "    }\n"
    extracted += "    void saveImageCache() { SharedPreferences.Editor editor = cachePrefs.edit();\n" + save_slice + "    }\n"
    with tempfile.TemporaryDirectory(prefix="q-image-discovery-", dir=os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent))) as td:
        temporary = Path(td)
        test = temporary / "ImageDiscovery.java"
        test.write_text(PREAMBLE + extracted + FIXTURE, encoding="utf-8")
        message = temporary / "NativeMessage.java"
        message.write_text("package com.tencent.mm.storage; public class NativeMessage {}\n", encoding="utf-8")
        output = temporary / "classes"
        subprocess.run([javac, "-encoding", "UTF-8", "-proc:none", "--release", "17", "-d", str(output), str(test), str(message)], check=True, timeout=60)
        subprocess.run([java, "-cp", str(output), "ImageDiscovery"], check=True, timeout=30)
    assert hashlib.sha256(SOURCE.read_bytes()).hexdigest() == before, "DexFinder changed during focused image discovery regression"
    print("PASS actual DexFinder image resolver/getter/query/shape methods extracted unchanged, compiled and executed; no Gradle/device/network")


if __name__ == "__main__":
    main()
