"""Compile complete production DPI source against JVM fixtures and Android SDK; no Gradle."""
from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
FIXTURE = ROOT / "scripts/tests/dpi_override"
PRODUCTION = ROOT / "app/src/main/java/t/mma/hooks/items/dpioverride/DpiOverrideFeature.kt"
PROVIDERS = [
    ROOT / "app/src/main/java/t/mma/ui/FeatureSettingsProvider.kt",
    ROOT / "app/src/main/java/t/mma/ui/SimpleFeatureSettingsProvider.kt",
]
TOOLCHAIN = ROOT.parent / ".toolchain"


def executable(name: str) -> str:
    suffix = ".exe" if os.name == "nt" else ""
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidate = Path(java_home) / "bin" / (name + suffix)
        if candidate.is_file():
            return str(candidate)
    discovered = shutil.which(name)
    if discovered:
        return discovered
    for candidate in sorted(TOOLCHAIN.glob("jdk-*/bin/" + name + suffix), reverse=True):
        if candidate.is_file():
            return str(candidate)
    raise RuntimeError(f"{name} unavailable; set JAVA_HOME or add a JDK to PATH")


search_roots = []
if os.environ.get("KOTLIN_LIB_DIR"):
    search_roots.append(Path(os.environ["KOTLIN_LIB_DIR"]))
search_roots.append(TOOLCHAIN)


def find_jar(pattern: str, required: bool = True) -> Path | None:
    for root in search_roots:
        if root.is_dir():
            result = sorted(root.rglob(pattern))
            if result:
                return result[-1]
    if required:
        raise RuntimeError(f"Missing Kotlin dependency {pattern}; set KOTLIN_LIB_DIR")
    return None


java = executable("java")
javac = executable("javac")
compiler = find_jar("kotlin-compiler-embeddable-*.jar")
stdlib = find_jar("kotlin-stdlib-[0-9]*.jar")
compiler_jars = [
    compiler,
    stdlib,
    find_jar("kotlin-reflect-*.jar"),
    find_jar("annotations-*.jar"),
    find_jar("kotlinx-coroutines-core-jvm-*.jar"),
    find_jar("trove4j-*.jar", required=False),
    find_jar("kotlin-script-runtime-*.jar", required=False),
]
compiler_cp = os.pathsep.join(str(path) for path in compiler_jars if path is not None)


def compile_kotlin(output: Path, classpath: list[Path], sources: list[Path]) -> None:
    subprocess.run(
        [java, "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
         "-no-stdlib", "-no-reflect", "-classpath", os.pathsep.join(map(str, classpath)),
         "-d", str(output), *map(str, sources)],
        check=True,
        timeout=120,
    )


with tempfile.TemporaryDirectory(prefix=".dpi-override-", dir=FIXTURE) as temp_name:
    temp = Path(temp_name)
    classes = temp / "jvm-classes"
    classes.mkdir()
    java_sources = sorted(FIXTURE.glob("*.java"))
    subprocess.run([javac, "-encoding", "UTF-8", "-d", str(classes), *map(str, java_sources)], check=True, timeout=90)
    compile_kotlin(classes, [classes, stdlib], [*sorted(FIXTURE.glob("*.kt")), *PROVIDERS, PRODUCTION])
    subprocess.run(
        [java, "-cp", os.pathsep.join((str(classes), str(stdlib))),
         "t.mma.hooks.items.dpioverride.MainKt"],
        check=True,
        timeout=30,
    )

    android_jar = Path(os.environ.get(
        "ANDROID_JAR", str(TOOLCHAIN / "android-sdk/platforms/android-36/android.jar")
    ))
    if not android_jar.is_file():
        raise RuntimeError("ANDROID_JAR missing; point it to a supported Android SDK android.jar")
    sdk_classes = temp / "sdk-classes"
    sdk_classes.mkdir()
    sdk_java = [FIXTURE / "XC_MethodHook.java", FIXTURE / "HookRegistry.java"]
    subprocess.run([javac, "-encoding", "UTF-8", "-d", str(sdk_classes), *map(str, sdk_java)], check=True, timeout=90)
    compile_kotlin(
        sdk_classes,
        [sdk_classes, android_jar, stdlib],
        [FIXTURE / "Preferences.kt", FIXTURE / "Core.kt", FIXTURE / "WeChatApis.kt", *PROVIDERS, PRODUCTION],
    )
    print(f"PASS complete DPI production source Android SDK compilation: {android_jar}")
