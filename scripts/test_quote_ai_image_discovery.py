"""Compile actual DexFinder image discovery methods with a focused fake DexKit bridge.

The six Java methods are extracted verbatim, not reimplemented or asserted as text.
Fake query/results only model activeBridge and detached MethodData. JDK reflection
checks owner-specific getters, shape validation and cached best/token precedence.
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
    "private FindMethod mkMethodUsingStrings(String... strings)",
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
    Method imageBestPathMethod, imageTokenPathMethod, imageStorageGetterMethod;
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
        List<MethodData> best = new ArrayList<>(), tokens = new ArrayList<>();
        Map<String, List<MethodData>> getters = new HashMap<>();
        int bestSearches, tokenSearches;
        List<String> getterSearches = new ArrayList<>();
        List<MethodData> findMethod(FindMethod query) {
            MethodMatcher matcher = query.matcher;
            if (matcher.strings != null) {
                if (matcher.strings.equals(List.of("[getBigPicPath] msg is null."))) {
                    bestSearches++; return best;
                }
                expect(matcher.strings.equals(List.of("THUMBNAIL://", "THUMBNAIL_DIRPATH://", "read img buf failed: ")),
                    "token discovery retains exact verified string query");
                tokenSearches++; return tokens;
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
        public String token(String token, boolean original) { return "best-token"; }
        public static BestStorage instance() { return SHARED; }
    }
    public static class TokenStorage {
        static final TokenStorage SHARED = new TokenStorage();
        public String token(String token, boolean original) { return "token"; }
        public static TokenStorage instance() { return SHARED; }
    }
    public static class InvalidEntries {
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
