"""JVM-only regression fixture for WeChatVoiceApi voice-path resolution.

The three production methods are extracted verbatim from WeChatVoiceApi.java and
compiled with small boundary doubles, without Gradle, Android, an APK, network,
or importing any test runtime module with side effects.
"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import textwrap
import time

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/api/media/WeChatVoiceApi.java"
REPORT_DIR = ROOT / "build/reports/voice-message-path"
RESULT = REPORT_DIR / "result.json"
LOG = REPORT_DIR / "result.log"


def _java_candidates() -> list[Path]:
    candidates: list[Path] = []
    home = os.environ.get("JAVA_HOME", "").strip()
    if home:
        candidates.append(Path(home) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    # The validation workspace keeps cached JDKs in an ancestor .toolchain directory.
    for ancestor in (ROOT, *ROOT.parents):
        toolchain = ancestor / ".toolchain"
        if not toolchain.is_dir():
            continue
        for path in sorted(toolchain.glob("**/bin/java")) + sorted(toolchain.glob("**/bin/java.exe")):
            candidates.append(path)
    found = shutil.which("java")
    if found:
        candidates.append(Path(found))
    return candidates


def resolve_java() -> tuple[Path, Path]:
    for java in _java_candidates():
        if java.is_file():
            javac = java.with_name("javac.exe" if os.name == "nt" else "javac")
            if javac.is_file():
                return java, javac
    raise RuntimeError("portable Java toolchain not found: set JAVA_HOME or install java/javac")


JAVA, JAVAC = resolve_java()


def source_method(text: str, anchor: str) -> str:
    """Extract one Java method while respecting comments, strings, and chars."""
    start = text.index(anchor)
    brace = text.index("{", start + len(anchor))
    index = brace
    depth = 0
    while index < len(text):
        if text.startswith("//", index):
            end = text.find("\n", index + 2)
            index = len(text) if end < 0 else end + 1
            continue
        if text.startswith("/*", index):
            end = text.find("*/", index + 2)
            if end < 0:
                raise AssertionError(f"unterminated comment near {anchor}")
            index = end + 2
            continue
        if text.startswith('"""', index):
            end = text.find('"""', index + 3)
            if end < 0:
                raise AssertionError(f"unterminated text block near {anchor}")
            index = end + 3
            continue
        if text[index] in ('"', "'"):
            quote = text[index]
            index += 1
            while index < len(text):
                if text[index] == "\\":
                    index += 2
                elif text[index] == quote:
                    index += 1
                    break
                else:
                    index += 1
            continue
        if text[index] == "{":
            depth += 1
        elif text[index] == "}":
            depth -= 1
            if depth == 0:
                return text[start : index + 1]
        index += 1
    raise AssertionError(f"unterminated method: {anchor}")


FIXTURE_SUPPORT = r'''
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

public final class VoiceApiFixture {
    static final class TextUtils {
        static boolean isEmpty(CharSequence value) { return value == null || value.length() == 0; }
    }

    static final class KavaReflector {
        static Class<?> loadClass(String name, ClassLoader loader) throws ClassNotFoundException {
            return Class.forName(name, false, loader == null ? VoiceApiFixture.class.getClassLoader() : loader);
        }
        static Method findMethod(Class<?> type, String name, Class<?>... params) {
            try {
                Method method = type.getDeclaredMethod(name, params);
                method.setAccessible(true);
                return method;
            } catch (ReflectiveOperationException missing) {
                return null;
            }
        }
        static boolean isStatic(Method method) {
            return method != null && Modifier.isStatic(method.getModifiers());
        }
        static Method accessible(Method method) { if (method != null) method.setAccessible(true); return method; }
        static Object invokeOrThrow(Method method, Object target, Object... args) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException error) {
                throw error.getCause();
            }
        }
        static Object invoke(Method method, Object target, Object... args) throws Exception {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException error) {
                Throwable cause = error.getCause();
                if (cause instanceof Exception) throw (Exception) cause;
                if (cause instanceof Error) throw (Error) cause;
                throw new Exception(cause);
            }
        }
    }

    static final class DexFinder {
        Method voiceFullPathMethod;
        Method voiceMessagePathMethod;
        Method serviceGetterMethod;
    }

    // Boundary equivalent of WeChatInternalServices: no invented static fallback.
    static final class WeChatInternalServices {
        static final java.util.Map<Class<?>, Object> services = new java.util.HashMap<>();
        static int getterCalls;
        static final List<Class<?>> requestedOwners = new ArrayList<>();
        static void reset() { services.clear(); getterCalls = 0; requestedOwners.clear(); }
        static void register(Class<?> owner, Object value) { services.put(owner, value); }
        static Object getService(DexFinder finder, Class<?> owner) {
            if (finder == null || finder.serviceGetterMethod == null || owner == null) return null;
            try {
                if (!KavaReflector.isStatic(finder.serviceGetterMethod)) return null;
                Object value = KavaReflector.invoke(finder.serviceGetterMethod, null, owner);
                return value != null && owner.isInstance(value) ? value : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    static final class ServiceBoundary {
        static Object get(Class<?> owner) {
            WeChatInternalServices.getterCalls++;
            WeChatInternalServices.requestedOwners.add(owner);
            return WeChatInternalServices.services.get(owner);
        }
    }

    static final class FakeMessage { }

    static class FakeHost {
        String legacyPath = "";
        boolean legacyThrows;
        int legacyCalls;
        boolean legacyCreate;
        String fullPath(String fileName, boolean create) {
            legacyCalls++;
            legacyCreate = create;
            if (legacyThrows) throw new IllegalStateException("legacy path failure");
            return legacyPath;
        }
    }

    static class FakeMessageHost {
        String messagePath = "";
        boolean messageThrows;
        int messageCalls;
        boolean messageCreate;
        String messagePath(FakeMessage message, String fileName, boolean create) {
            messageCalls++;
            messageCreate = create;
            if (messageThrows) throw new IllegalStateException("message path failure");
            return messagePath;
        }
    }

    static final class StaticPathHost {
        static int calls;
        static boolean create;
        static String path;
        static String fullPath(String fileName, boolean value) {
            calls++;
            create = value;
            return path;
        }
    }
'''

FIXTURE_TAIL = r'''
    private final DexFinder dexFinder;
    final List<String> logs = new ArrayList<>();
    int reflectionFailures;

    VoiceApiFixture(DexFinder dexFinder) { this.dexFinder = dexFinder; }

    private Object defaultResourceKey(Class<?> type) { return null; }
    private void log(String message) { logs.add(message); }
    private void logReflectionFailure(String stage, Method method, Throwable error) {
        reflectionFailures++;
        logs.add(stage + ":" + error.getClass().getSimpleName());
    }

    // Fixture-only equivalent of the unchanged production helper; service return is explicit.
    private String fullPath(String fileName, boolean create) throws Exception {
        Method method = dexFinder.voiceFullPathMethod;
        Object target = voicePathTarget(method);
        if (!KavaReflector.isStatic(method) && target == null) {
            log("获取语音路径服务失败");
            return "";
        }
        Class<?>[] params = method.getParameterTypes();
        if (params.length == 2) {
            return (String) KavaReflector.invoke(method, target, fileName, create);
        }
        Object resourceKey = defaultResourceKey(params[0]);
        if (resourceKey == null) return "";
        return (String) KavaReflector.invoke(method, target, resourceKey, fileName, create);
    }

    private Object voicePathTarget(Method method) {
        if (method == null || KavaReflector.isStatic(method)) return null;
        return WeChatInternalServices.getService(dexFinder, method.getDeclaringClass());
    }
}
'''

VFS_SOURCE = r'''package com.tencent.mm.vfs;

import java.util.HashMap;
import java.util.Map;

public final class z6 {
    public static int calls;
    public static boolean lastCreate;
    public static boolean throwNext;
    public static final Map<String, String> mappings = new HashMap<>();
    public static void reset() { calls = 0; lastCreate = true; throwNext = false; mappings.clear(); }
    public static String i(String path, boolean create) {
        calls++;
        lastCreate = create;
        if (throwNext) throwNext = false;
        if (throwNext) throw new IllegalStateException("VFS conversion failure");
        return mappings.containsKey(path) ? mappings.get(path) : path;
    }
}
'''

# The fake VFS needs a deterministic throwing switch; keep the body explicit to make the
# source-level boundary obvious and avoid any phone/Android runtime dependency.
VFS_SOURCE = VFS_SOURCE.replace(
    'if (throwNext) throwNext = false;\n        if (throwNext) throw new IllegalStateException("VFS conversion failure");',
    'if (throwNext) { throwNext = false; throw new IllegalStateException("VFS conversion failure"); }',
)

TEST_SOURCE = r'''
import com.tencent.mm.vfs.z6;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Method;

public final class VoiceMessagePathTest {
    static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    static VoiceApiFixture.DexFinder finder(Method legacy, Method message) throws Exception {
        VoiceApiFixture.DexFinder finder = new VoiceApiFixture.DexFinder();
        finder.voiceFullPathMethod = legacy;
        finder.voiceMessagePathMethod = message;
        finder.serviceGetterMethod = VoiceApiFixture.ServiceBoundary.class.getDeclaredMethod("get", Class.class);
        return finder;
    }
    static void reset() {
        VoiceApiFixture.WeChatInternalServices.reset();
        z6.reset();
    }
    static void bind(VoiceApiFixture.FakeHost host, VoiceApiFixture.FakeMessageHost messageHost) {
        reset();
        host.legacyPath = ""; host.legacyThrows = false; host.legacyCalls = 0; host.legacyCreate = true;
        messageHost.messagePath = ""; messageHost.messageThrows = false; messageHost.messageCalls = 0; messageHost.messageCreate = true;
        VoiceApiFixture.WeChatInternalServices.register(VoiceApiFixture.FakeHost.class, host);
        VoiceApiFixture.WeChatInternalServices.register(VoiceApiFixture.FakeMessageHost.class, messageHost);
    }
    static File file(Path root, String name) throws Exception {
        File value = root.resolve(name).toFile();
        Files.writeString(value.toPath(), name);
        return value;
    }
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Files.createDirectories(root);
        Method legacy = VoiceApiFixture.FakeHost.class.getDeclaredMethod("fullPath", String.class, boolean.class);
        Method message = VoiceApiFixture.FakeMessageHost.class.getDeclaredMethod(
                "messagePath", VoiceApiFixture.FakeMessage.class, String.class, boolean.class);
        VoiceApiFixture.FakeMessage nativeMessage = new VoiceApiFixture.FakeMessage();
        VoiceApiFixture.FakeHost host = new VoiceApiFixture.FakeHost();
        VoiceApiFixture.FakeMessageHost messageHost = new VoiceApiFixture.FakeMessageHost();
        VoiceApiFixture api = new VoiceApiFixture(finder(legacy, message));
        VoiceApiFixture.WeChatInternalServices.register(VoiceApiFixture.FakeHost.class, host);
        VoiceApiFixture.WeChatInternalServices.register(VoiceApiFixture.FakeMessageHost.class, messageHost);

        // Direct local files win and bypass z6.i entirely.
        bind(host, messageHost);
        File direct = file(root, "direct.raw");
        host.legacyPath = direct.getPath();
        String directResult = api.resolvePath("direct");
        check(direct.getPath().equals(directResult), "direct path result");
        check(z6.calls == 0, "direct path must bypass VFS");
        check(!host.legacyCreate, "legacy create flag must be false");

        // Message-specific VFS path is converted by the real reflective static call.
        bind(host, messageHost);
        File messageLocal = file(root, "message-local.raw");
        messageHost.messagePath = "vfs://message";
        z6.mappings.put(messageHost.messagePath, messageLocal.getPath());
        String messageResult = api.resolvePath(nativeMessage, "message");
        check(messageLocal.getPath().equals(messageResult), "message VFS to local");
        check(messageHost.messageCalls == 1 && messageHost.messageCreate == false, "message service call/create");
        check(z6.calls == 1 && !z6.lastCreate, "message VFS reflection/create");
        check(host.legacyCalls == 0, "message success must not use legacy");

        // Legacy-only VFS path uses the same reflective conversion.
        bind(host, messageHost);
        File legacyLocal = file(root, "legacy-local.raw");
        host.legacyPath = "vfs://legacy";
        z6.mappings.put(host.legacyPath, legacyLocal.getPath());
        String legacyResult = api.resolvePath("legacy");
        check(legacyLocal.getPath().equals(legacyResult), "legacy VFS to local");
        check(host.legacyCalls == 1 && !host.legacyCreate, "legacy service call/create");
        check(z6.calls == 1 && !z6.lastCreate, "legacy VFS reflection/create");

        // Empty, unresolved, and throwing message paths each fall back to legacy resolution.
        bind(host, messageHost);
        File emptyLegacy = file(root, "empty-legacy.raw");
        messageHost.messagePath = "";
        host.legacyPath = emptyLegacy.getPath();
        check(emptyLegacy.getPath().equals(api.resolvePath(nativeMessage, "empty")), "empty message fallback");
        check(messageHost.messageCalls == 1 && host.legacyCalls == 1 && z6.calls == 0, "empty fallback boundary");

        bind(host, messageHost);
        File missingLegacy = file(root, "missing-legacy.raw");
        messageHost.messagePath = "vfs://missing";
        host.legacyPath = missingLegacy.getPath();
        z6.mappings.put(messageHost.messagePath, root.resolve("still-missing.raw").toString());
        check(missingLegacy.getPath().equals(api.resolvePath(nativeMessage, "missing")), "missing message fallback");
        check(messageHost.messageCalls == 1 && host.legacyCalls == 1 && z6.calls == 1, "missing fallback boundary");

        bind(host, messageHost);
        File throwingLegacy = file(root, "throwing-legacy.raw");
        messageHost.messageThrows = true;
        host.legacyPath = throwingLegacy.getPath();
        check(throwingLegacy.getPath().equals(api.resolvePath(nativeMessage, "throwing")), "throwing message fallback");
        check(messageHost.messageCalls == 1 && host.legacyCalls == 1 && z6.calls == 0, "throwing fallback boundary");
        messageHost.messageThrows = false;

        // Wrong native type never invokes the message method and falls back to legacy.
        bind(host, messageHost);
        File wrongTypeLegacy = file(root, "wrong-type-legacy.raw");
        host.legacyPath = wrongTypeLegacy.getPath();
        check(wrongTypeLegacy.getPath().equals(api.resolvePath(new Object(), "wrong-type")), "wrong native type fallback");
        check(messageHost.messageCalls == 0 && host.legacyCalls == 1, "wrong type must skip message");

        // A null service never invokes the instance message method; legacy is still tried.
        bind(host, messageHost);
        VoiceApiFixture.WeChatInternalServices.services.remove(VoiceApiFixture.FakeMessageHost.class);
        File nullServiceLegacy = file(root, "null-service-legacy.raw");
        host.legacyPath = nullServiceLegacy.getPath();
        check(nullServiceLegacy.getPath().equals(api.resolvePath(nativeMessage, "null-service")), "null service fallback");
        check(messageHost.messageCalls == 0 && host.legacyCalls == 1 && VoiceApiFixture.WeChatInternalServices.getterCalls == 2,
                "null service must skip message");

        // Static legacy methods remain static: no service lookup or invented instance target.
        reset();
        File staticLocal = file(root, "static-local.raw");
        VoiceApiFixture.StaticPathHost.path = staticLocal.getPath();
        VoiceApiFixture.StaticPathHost.calls = 0;
        VoiceApiFixture.StaticPathHost.create = true;
        VoiceApiFixture.DexFinder staticFinder = finder(
                VoiceApiFixture.StaticPathHost.class.getDeclaredMethod("fullPath", String.class, boolean.class), null);
        VoiceApiFixture staticApi = new VoiceApiFixture(staticFinder);
        check(staticLocal.getPath().equals(staticApi.resolvePath("static")), "static direct path");
        check(VoiceApiFixture.StaticPathHost.calls == 1 && !VoiceApiFixture.StaticPathHost.create, "static false create");
        check(VoiceApiFixture.WeChatInternalServices.getterCalls == 0 && z6.calls == 0, "static must bypass service/VFS");

        // A wrong service type is a null target, with no service mutation or message invocation.
        bind(host, messageHost);
        File wrongServiceLegacy = file(root, "wrong-service-legacy.raw");
        host.legacyPath = wrongServiceLegacy.getPath();
        VoiceApiFixture.WeChatInternalServices.register(VoiceApiFixture.FakeMessageHost.class, new Object());
        check(wrongServiceLegacy.getPath().equals(api.resolvePath(nativeMessage, "wrong-service")), "wrong service fallback");
        check(messageHost.messageCalls == 0 && host.legacyCalls == 1, "wrong service must skip message");

        System.out.println("PASS direct-priority; message-VFS-to-local; legacy-VFS-to-local; empty/missing/throwing fallback; wrong-native-type; null-service; static/no-service-change; false-create; boundary=FakeHost+com.tencent.mm.vfs.z6");
    }
}
'''


def build_fixture(extracted: dict[str, str]) -> str:
    # Preserve method text exactly; only class scaffolding surrounds production blocks.
    methods = "\n\n".join(extracted.values())
    source = FIXTURE_SUPPORT + "\n" + methods + "\n" + FIXTURE_TAIL
    return textwrap.dedent(source).lstrip()


def run() -> dict:
    REPORT_DIR.mkdir(parents=True, exist_ok=True)
    started = time.time()
    before = SOURCE.read_bytes()
    source_text = before.decode("utf-8")
    extracted = {
        "resolvePath(String)": source_method(source_text, "public String resolvePath(String fileName)"),
        "resolvePath(Object,String)": source_method(source_text, "public String resolvePath(Object nativeMessage, String fileName)"),
        "readableVoicePath": source_method(source_text, "private String readableVoicePath(String path, ClassLoader loader)"),
    }
    expected = ["public String resolvePath(String fileName)",
                "public String resolvePath(Object nativeMessage, String fileName)",
                "private String readableVoicePath(String path, ClassLoader loader)"]
    for anchor in expected:
        if anchor not in source_text:
            raise AssertionError(f"production anchor missing: {anchor}")
    if "private Object voicePathTarget(Method method)" not in source_text:
        raise AssertionError("production voicePathTarget was removed")
    if "if (method == null || KavaReflector.isStatic(method)) return null;" not in source_text:
        raise AssertionError("production static target boundary changed")
    source_hash = hashlib.sha256(before).hexdigest()
    fixture = build_fixture(extracted)
    with tempfile.TemporaryDirectory(prefix="voice-message-path-", dir=ROOT) as temporary:
        target = Path(temporary)
        classes = target / "classes"
        classes.mkdir()
        (target / "VoiceApiFixture.java").write_text(fixture, encoding="utf-8")
        (target / "VoiceMessagePathTest.java").write_text(TEST_SOURCE, encoding="utf-8")
        vfs = target / "z6.java"
        vfs.parent.mkdir(exist_ok=True)
        vfs.write_text(VFS_SOURCE, encoding="utf-8")
        compile_cmd = [str(JAVAC), "-encoding", "UTF-8", "-d", str(classes),
                       str(target / "VoiceApiFixture.java"), str(target / "VoiceMessagePathTest.java"), str(vfs)]
        compile_result = subprocess.run(compile_cmd, cwd=target, text=True, capture_output=True, timeout=45)
        if compile_result.returncode:
            raise RuntimeError("javac failed:\n" + compile_result.stdout + compile_result.stderr)
        run_cmd = [str(JAVA), "-cp", str(classes), "VoiceMessagePathTest", str(target / "files")]
        run_result = subprocess.run(run_cmd, cwd=target, text=True, capture_output=True, timeout=20)
        if run_result.returncode:
            raise RuntimeError("fixture failed:\n" + run_result.stdout + run_result.stderr)
        output = (run_result.stdout + run_result.stderr).strip()
    after = SOURCE.read_bytes()
    after_hash = hashlib.sha256(after).hexdigest()
    if before != after:
        raise AssertionError("production source changed during fixture run")
    if source_hash != after_hash:
        raise AssertionError("production source hash changed during fixture run")
    if "android.telephony" in fixture or "Phone" in fixture:
        raise AssertionError("fixture crossed phone boundary")
    record = {
        "suite": "test_voice_message_path.py",
        "status": "PASS",
        "source": str(SOURCE.relative_to(ROOT)),
        "source_sha256": source_hash,
        "source_sha256_after": after_hash,
        "source_hash_stable": source_hash == after_hash,
        "extracted_method_sha256": {name: hashlib.sha256(value.encode("utf-8")).hexdigest()
                                    for name, value in extracted.items()},
        "boundary": ["FakeHost(instance)", "com.tencent.mm.vfs.z6(static i)", "ServiceBoundary"],
        "checks": [
            "direct priority bypasses VFS", "message VFS to local", "legacy VFS to local",
            "empty/missing/throwing message paths fall back to legacy", "wrong native type skips message",
            "null service skips message", "static method skips service lookup", "false create flag",
            "production source retained and hash stable", "no Gradle/network/APK/phone runtime",
        ],
        "java": str(JAVA),
        "javac": str(JAVAC),
        "stdout": output,
        "seconds": round(time.time() - started, 3),
    }
    RESULT.write_text(json.dumps(record, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    LOG.write_text(
        "command: " + " ".join(compile_cmd) + "\n" + compile_result.stdout + compile_result.stderr
        + "\ncommand: " + " ".join(run_cmd) + "\n" + output + "\n",
        encoding="utf-8",
    )
    return record


def main() -> None:
    record = run()
    print(record["stdout"])
    print("PASS report=" + str(RESULT.relative_to(ROOT)) + " log=" + str(LOG.relative_to(ROOT)))


if __name__ == "__main__":
    main()
