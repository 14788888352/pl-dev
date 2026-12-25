#!/usr/bin/env python3
"""Exercise generated-class error propagation with the real BeanShell helper.

Compiles production BshLoaderHelper, DataUtil and InterpreterError against a
deterministic JVM converter double. No Gradle, Android build or network access.
"""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]

CONVERTER = r"""
package bsh.loader;
import java.io.IOException;
public class BshConvertHelper {
    public static String mode = "success";
    public static int conversions;
    public static int loads;
    public static Throwable lastFailure;
    public static ClassLoader lastParent;
    public static int externalConversions;

    public ClassLoader convertClassToLoader(String name, byte[] code, ClassLoader parent) throws IOException {
        conversions++;
        lastParent = parent;
        if (mode.equals("conversion")) {
            IOException failure = new IOException("synthetic dex conversion failure");
            lastFailure = failure;
            throw failure;
        }
        if (mode.equals("conversion-linkage")) {
            NoClassDefFoundError failure = new NoClassDefFoundError("synthetic converter dependency");
            lastFailure = failure;
            throw failure;
        }
        return new ClassLoader(parent) {
            @Override public Class<?> loadClass(String requested) throws ClassNotFoundException {
                if (!requested.equals(name)) return super.loadClass(requested);
                loads++;
                if (mode.equals("loading")) {
                    ClassNotFoundException failure = new ClassNotFoundException("synthetic generated class failure");
                    lastFailure = failure;
                    throw failure;
                }
                if (mode.equals("verification")) {
                    VerifyError failure = new VerifyError("synthetic ART verification failure");
                    lastFailure = failure;
                    throw failure;
                }
                return defineClass(name, code, 0, code.length);
            }
        };
    }

    private ClassLoader external(ClassLoader parent) throws IOException {
        externalConversions++;
        if (mode.equals("external-failure")) throw new IOException("synthetic external conversion failure");
        return new ClassLoader(parent) {};
    }

    // Exercise the old external-cache boundary without parsing actual dex/jars.
    public ClassLoader convertDexToLoader(String path, ClassLoader parent) throws IOException {
        return external(parent);
    }
    public ClassLoader convertJarToLoader(String path, ClassLoader parent) throws IOException {
        return external(parent);
    }
    public ClassLoader convertAarToLoader(String path, ClassLoader parent) throws IOException {
        return external(parent);
    }
}
"""

HARNESS = r"""
import bsh.InterpreterError;
import bsh.loader.BshConvertHelper;
import bsh.loader.BshLoaderHelper;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

public class GeneratedClassFailureTest {
    static final String NAME = "fixture.Generated";
    static int assertions;
    static void check(boolean condition, String message) {
        assertions++;
        if (!condition) throw new AssertionError(message);
    }
    static ClassLoader parent() { return new ClassLoader(GeneratedClassFailureTest.class.getClassLoader()) {}; }

    static ClassLoader external(String type, String path, ClassLoader parent) {
        if (type.equals("dex")) return BshLoaderHelper.getLoaderByDex(path, parent);
        if (type.equals("jar")) return BshLoaderHelper.getLoaderByJar(path, parent);
        return BshLoaderHelper.getLoaderByAar(path, parent);
    }

    static void failureAndRetry(byte[] code, String mode, Class<?> expected) throws Exception {
        ClassLoader parent = parent();
        int before = BshConvertHelper.conversions;
        BshConvertHelper.mode = mode;
        try {
            BshLoaderHelper.getClassByCode(NAME, code, parent);
            throw new AssertionError("generated class failure was swallowed: " + mode);
        } catch (InterpreterError failure) {
            check(failure.getMessage().contains("generated class " + NAME), "stage/class omitted");
            check(failure.getCause() == BshConvertHelper.lastFailure, "original cause identity lost");
            check(expected.isInstance(failure.getCause()), "wrong cause type: " + failure.getCause());
        }
        check(BshConvertHelper.conversions == before + 1, "converter did not run once");
        BshConvertHelper.mode = "success";
        Class<?> loaded = BshLoaderHelper.getClassByCode(NAME, code, parent);
        check(loaded != null && loaded.getName().equals(NAME), "retry did not load generated class");
        check(BshConvertHelper.conversions == before + 2, "failed conversion poisoned cache");
        Class<?> cached = BshLoaderHelper.getClassByCode(NAME, code, parent);
        check(cached == loaded && BshConvertHelper.conversions == before + 2, "retry success was not cached");
        System.out.println("PASS cause preservation and uncached failure/retry: " + mode);
    }

    public static void main(String[] args) throws Exception {
        byte[] code = Files.readAllBytes(Path.of(args[0]));
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        PrintStream previous = System.err;
        try (PrintStream captured = new PrintStream(stderr)) {
            System.setErr(captured);
            failureAndRetry(code, "conversion", java.io.IOException.class);
            failureAndRetry(code, "loading", ClassNotFoundException.class);
            failureAndRetry(code, "conversion-linkage", NoClassDefFoundError.class);
            failureAndRetry(code, "verification", VerifyError.class);
        } finally {
            System.setErr(previous);
        }
        check(stderr.size() == 0, "generated-class helper wrote an unstructured stderr fallback");

        ClassLoader firstParent = parent();
        ClassLoader secondParent = parent();
        int before = BshConvertHelper.conversions;
        Class<?> first = BshLoaderHelper.getClassByCode(NAME, code, firstParent);
        Class<?> firstAgain = BshLoaderHelper.getClassByCode(NAME, code.clone(), firstParent);
        check(first == firstAgain, "byte-equivalent source missed cache");
        check(BshConvertHelper.conversions == before + 1, "cached success reconverted");
        Class<?> second = BshLoaderHelper.getClassByCode(NAME, code, secondParent);
        check(first != second && first.getClassLoader() != second.getClassLoader(), "parent identity isolation lost");
        check(first.getClassLoader().getParent() == firstParent, "first parent not passed to converter");
        check(second.getClassLoader().getParent() == secondParent, "second parent not passed to converter");
        check(BshConvertHelper.conversions == before + 2, "second parent reused wrong cached class");
        System.out.println("PASS successful cache and different-parent isolation");

        Class<?>[] released = BshLoaderHelper.releaseGeneratedClasses(firstParent);
        check(released.length == 1 && released[0] == first, "release missed exact owner's generated class");
        check(BshLoaderHelper.releaseGeneratedClasses(firstParent).length == 0, "release was not idempotent");
        check(BshLoaderHelper.getClassByCode(NAME, code, secondParent) == second, "release removed other parent's cache");
        check(BshLoaderHelper.getClassByCode(NAME, code, firstParent) != first, "released owner reused retained class");
        ClassLoader equalOne = new ClassLoader(firstParent) {
            public boolean equals(Object value) { return value instanceof ClassLoader; }
            public int hashCode() { return 7; }
        };
        ClassLoader equalTwo = new ClassLoader(firstParent) {
            public boolean equals(Object value) { return value instanceof ClassLoader; }
            public int hashCode() { return 7; }
        };
        Class<?> exactOne = BshLoaderHelper.getClassByCode(NAME, code, equalOne);
        Class<?> exactTwo = BshLoaderHelper.getClassByCode(NAME, code, equalTwo);
        check(exactOne != exactTwo, "generated cache compared parents by equality");
        check(BshLoaderHelper.releaseGeneratedClasses(equalOne).length == 1, "exact release omitted equal parent");
        check(BshLoaderHelper.getClassByCode(NAME, code, equalTwo) == exactTwo, "exact release evicted an equal but distinct parent");
        check(BshLoaderHelper.releaseGeneratedClasses(parent()).length == 0, "unrelated parent released entries");
        Class<?> bootstrap = BshLoaderHelper.getClassByCode(NAME, code, null);
        check(BshLoaderHelper.releaseGeneratedClasses(null).length == 1, "bootstrap-parent release failed");
        check(BshLoaderHelper.getClassByCode(NAME, code, null) != bootstrap, "bootstrap entry retained after release");
        System.out.println("PASS generated-class exact-parent release, equality isolation, null parent and idempotence");

        for (String type : new String[] { "dex", "jar", "aar" }) {
            ClassLoader externalParent = parent();
            ClassLoader otherParent = parent();
            int externalBefore = BshConvertHelper.externalConversions;
            BshConvertHelper.mode = "external-failure";
            try (PrintStream captured = new PrintStream(stderr)) {
                System.setErr(captured);
                check(external(type, args[0], externalParent) == null, type + " failure no longer returns null");
                check(external(type, args[0], externalParent) == null, type + " repeat failure changed");
            } finally {
                System.setErr(previous);
            }
            check(BshConvertHelper.externalConversions == externalBefore + 2, type + " failure unexpectedly cached");
            BshConvertHelper.mode = "success";
            ClassLoader loaded = external(type, args[0], externalParent);
            check(loaded != null && loaded.getParent() == externalParent, type + " parent changed");
            check(external(type, args[0], externalParent) == loaded, type + " success not cached");
            check(BshConvertHelper.externalConversions == externalBefore + 3, type + " cache reconverted");
            BshLoaderHelper.getClassByCode(NAME, code, externalParent);
            check(BshLoaderHelper.releaseGeneratedClasses(externalParent).length == 1, type + " generated owner missing");
            check(external(type, args[0], externalParent) == loaded, type + " cache evicted by generated cleanup");
            check(external(type, args[0], otherParent) != loaded, type + " different-parent isolation changed");
            check(external(type, args[0] + ".missing", externalParent) == null, type + " missing fingerprint changed");
        }
        System.out.println("PASS external Dex/Jar/Aar failure, retry, successful cache and parent isolation unchanged");

        Class<?> defaultParent = BshLoaderHelper.getClassByCode(NAME, code);
        check(defaultParent == BshLoaderHelper.getClassByCode(NAME, code), "default overload cache changed");
        check(BshConvertHelper.lastParent == BshLoaderHelper.class.getClassLoader(), "default overload parent changed");
        System.out.println("PASS default-parent overload delegates to the same cache");

        before = BshConvertHelper.conversions;
        stderr.reset();
        try (PrintStream captured = new PrintStream(stderr)) {
            System.setErr(captured);
            try {
                BshLoaderHelper.getClassByCode(NAME, null, parent());
                throw new AssertionError("null fingerprint was silently accepted");
            } catch (InterpreterError failure) {
                check(failure.getMessage().contains("generated class " + NAME)
                    && failure.getMessage().contains("fingerprint unavailable"), "fingerprint diagnostic omitted");
            }
        } finally {
            System.setErr(previous);
        }
        check(BshConvertHelper.conversions == before, "converter ran without valid source fingerprint");
        System.out.println("PASS unavailable fingerprint reports an explicit generated-class error");
        System.out.println("PASS " + assertions + " generated-class failure/cache assertions");
    }
}
"""


def java_tool(name: str, java_home: Path | None) -> Path:
    suffix = ".exe" if os.name == "nt" else ""
    if java_home:
        candidate = java_home / "bin" / (name + suffix)
        if candidate.is_file():
            return candidate
        raise ValueError(f"Missing JDK tool: {candidate}")
    found = shutil.which(name)
    if found:
        return Path(found)
    raise ValueError(f"Supply --java-home containing {name}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-root", type=Path, default=ROOT)
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--temp-root", type=Path)
    args = parser.parse_args()
    java_home = args.java_home or (Path(os.environ["JAVA_HOME"]) if os.environ.get("JAVA_HOME") else None)
    java = java_tool("java", java_home)
    javac = java_tool("javac", java_home)
    if args.temp_root:
        args.temp_root.mkdir(parents=True, exist_ok=True)
    source_root = args.source_root.resolve() / "app/src/main/java"
    with tempfile.TemporaryDirectory(prefix="bsh-generated-failure-", dir=args.temp_root) as directory:
        temp = Path(directory)
        classes = temp / "classes"
        classes.mkdir()
        converter = temp / "bsh/loader/BshConvertHelper.java"
        converter.parent.mkdir(parents=True)
        converter.write_text(CONVERTER, encoding="utf-8")
        harness = temp / "GeneratedClassFailureTest.java"
        harness.write_text(HARNESS, encoding="utf-8")
        fixture = temp / "fixture/Generated.java"
        fixture.parent.mkdir()
        fixture.write_text("package fixture; public class Generated { public int value() { return 7; } }\n", encoding="utf-8")
        sources = [source_root / name for name in (
            "bsh/loader/BshLoaderHelper.java", "bsh/loader/DataUtil.java", "bsh/InterpreterError.java")]
        subprocess.run([str(javac), "-encoding", "UTF-8", "-d", str(classes),
                        *map(str, sources), str(converter), str(harness), str(fixture)], check=True, timeout=60)
        subprocess.run([str(java), "-cp", str(classes), "GeneratedClassFailureTest",
                        str(classes / "fixture/Generated.class")], check=True, timeout=60)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode)
