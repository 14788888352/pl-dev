"""Run JVM and Android SDK DPI tests; add --compose for the isolated Miuix page check.

CI supplies KOTLIN_LIB_DIR and ANDROID_JAR. Reuse the voice-panel Maven cache;
the optional UI check also needs COMPOSE_SDK_DIR and a matching Compose compiler.
"""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.request
import zipfile


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--compose", action="store_true", help="also compile the production Miuix page")
parser.add_argument("apks", nargs="*", help="optional WeChat APK paths for offline DEX signature checks")
args = parser.parse_args()
ROOT = Path(__file__).resolve().parents[1]
FIXTURE = ROOT / "scripts/tests/dpi_override"
PRODUCTION = ROOT / "app/src/main/java/t/mma/hooks/items/dpioverride/DpiOverrideFeature.kt"
PROVIDERS = [
    ROOT / "app/src/main/java/t/mma/ui/FeatureSettingsProvider.kt",
    ROOT / "app/src/main/java/t/mma/ui/SimpleFeatureSettingsProvider.kt",
]
TOOLCHAIN = Path(os.environ.get("DPI_TOOLCHAIN", ROOT.parent / ".toolchain"))
DEP_CACHE = Path(os.environ.get("VOICE_TEST_DEPS_CACHE", Path.home() / ".cache/hchat-voice-panel"))
APP = ROOT / "app/src/main/java/t/mma"
SHARED = [
    *PROVIDERS, PRODUCTION,
    APP / "hooks/core/FeatureOwnership.kt", APP / "hooks/core/FeatureResourceScope.kt",
    APP / "hooks/core/PreferenceRuntimeOwner.kt", APP / "dexkit/DexMethodCache.kt",
    APP / "utils/KavaReflector.kt", *sorted((APP / "compat/kavaref").rglob("*.kt")),
    *(FIXTURE / name for name in ("Core.kt", "Preferences.kt", "Log.kt", "Version.kt")),
]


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
search_roots.extend((TOOLCHAIN / "folded-kotlin", TOOLCHAIN))


def find_jar(pattern: str, required: bool = True) -> Path | None:
    for root in search_roots:
        if root.is_dir():
            result = sorted(root.rglob(pattern))
            if result:
                return result[-1]
    if required:
        raise RuntimeError(f"Missing test dependency {pattern}; set KOTLIN_LIB_DIR")
    return None


def dependency(group: str, artifact: str, version: str, extension: str = "jar") -> Path:
    """Use only exact matching artifacts. CI has no checkout-adjacent toolchain."""
    filename = f"{artifact}-{version}.{extension}"
    local = DEP_CACHE / filename
    for directory in [*search_roots[:-1], DEP_CACHE]:
        candidate = directory / filename
        if candidate.is_file():
            return candidate
    gradle = TOOLCHAIN / "gradle-home/caches/modules-2/files-2.1" / group / artifact / version
    cached = next(gradle.glob(f"*/{filename}"), None)
    if cached is not None:
        return cached
    DEP_CACHE.mkdir(parents=True, exist_ok=True)
    url = f"https://repo.maven.apache.org/maven2/{group.replace('.', '/')}/{artifact}/{version}/{filename}"
    with tempfile.TemporaryDirectory(dir=DEP_CACHE) as staging:
        staged = Path(staging) / filename
        with urllib.request.urlopen(url, timeout=60) as response, staged.open("wb") as output:
            shutil.copyfileobj(response, output)
        if not zipfile.is_zipfile(staged):
            raise RuntimeError(f"Expected an archive from {url}")
        staged.replace(local)
    return local


java = executable("java")
javac = executable("javac")
stdlib = find_jar("kotlin-stdlib-[0-9]*.jar")
kotlin_version = stdlib.stem.removeprefix("kotlin-stdlib-")
reflect = dependency("org.jetbrains.kotlin", "kotlin-reflect", kotlin_version)
compiler_jars = [
    find_jar(f"kotlin-compiler-embeddable-{kotlin_version}.jar"),
    stdlib,
    reflect,
    find_jar("annotations-*.jar"),
    find_jar("kotlinx-coroutines-core-jvm-*.jar"),
    find_jar("trove4j-*.jar", required=False),
    find_jar("kotlin-script-runtime-*.jar", required=False),
]
compiler_cp = os.pathsep.join(str(path) for path in compiler_jars if path is not None)
android_jar = Path(os.environ.get(
    "ANDROID_JAR", str(TOOLCHAIN / "android-sdk/platforms/android-36/android.jar")
))
if not android_jar.is_file():
    raise RuntimeError("ANDROID_JAR missing; point it to a supported Android SDK android.jar")
compose_sdk = Path(os.environ.get("COMPOSE_SDK_DIR", str(TOOLCHAIN / "doubao-compose-sdk/dependencies")))
dependencies = [
    android_jar, stdlib, reflect,
    dependency("com.highcapable.kavaref", "kavaref-core", "1.1.0"),
    dependency("com.highcapable.kavaref", "kavaref-extension", "1.1.0"),
    dependency("com.google.flatbuffers", "flatbuffers-java", "23.5.26"),
]


def compile_kotlin(output: Path, classpath: list[Path], sources: list[Path], *, compose: bool = False) -> None:
    options = []
    if compose:
        plugin = find_jar(f"kotlin-compose-compiler-plugin-embeddable-{kotlin_version}.jar")
        options.append(f"-Xplugin={plugin}")
    subprocess.run(
        [java, "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
         "-no-stdlib", "-no-reflect", "-classpath", os.pathsep.join(map(str, classpath)),
         "-jvm-target", "17", *options, "-d", str(output), *map(str, sources)],
        check=True,
        timeout=120,
    )


with tempfile.TemporaryDirectory(prefix=".dpi-override-", dir=FIXTURE) as temp_name:
    temp = Path(temp_name)
    with zipfile.ZipFile(dependency("org.luckypray", "dexkit", "2.0.1", "aar")) as aar:
        dependencies.append(Path(aar.extract("classes.jar", temp)))
    classes = temp / "jvm-classes"
    classes.mkdir()
    java_sources = sorted(FIXTURE.glob("*.java"))
    subprocess.run([javac, "-encoding", "UTF-8", "-d", str(classes), *map(str, java_sources)], check=True, timeout=90)
    classpath = [classes, *dependencies]
    compile_kotlin(classes, classpath, [*SHARED, FIXTURE / "Bridge.kt", FIXTURE / "Main.kt"])
    # The Android SDK stub methods throw on the JVM. Only its preferences interfaces are needed at run time.
    with zipfile.ZipFile(android_jar) as sdk:
        for name in sdk.namelist():
            if name.startswith("android/content/SharedPreferences") and name.endswith(".class"):
                sdk.extract(name, classes)
    subprocess.run(
        [java, "-cp", os.pathsep.join(str(p) for p in classpath if p != android_jar),
         "t.mma.hooks.items.dpioverride.MainKt"],
        check=True,
        timeout=30,
    )

    sdk_classes = temp / "sdk-classes"
    sdk_classes.mkdir()
    sdk_java = [FIXTURE / "XC_MethodHook.java", FIXTURE / "HookRegistry.java"]
    subprocess.run([javac, "-encoding", "UTF-8", "-d", str(sdk_classes), *map(str, sdk_java)], check=True, timeout=90)
    sdk_sources = [*SHARED, FIXTURE / "sdk/Bridge.kt"]
    sdk_classpath = [sdk_classes, *dependencies]
    if args.compose:
        if not compose_sdk.is_dir():
            raise RuntimeError("--compose requires COMPOSE_SDK_DIR with the Compose and Miuix archives")
        sdk_sources.extend([FIXTURE / "sdk/Page.kt", APP / "ui/miuix/DpiOverrideMiuixPage.kt"])
        sdk_classpath.extend(sorted(compose_sdk.glob("*.jar")))
    compile_kotlin(sdk_classes, sdk_classpath, sdk_sources, compose=args.compose)
    scope = "feature + Compose/Miuix page" if args.compose else "feature"
    print(f"PASS DPI production {scope} SDK compilation: {android_jar}")

    # Optional positional APK paths: check all DEX files using the Android SDK's smali library.
    if args.apks:
        apk_cp = os.pathsep.join(map(str, [find_jar("smali-dexlib2-*.jar"), find_jar("guava-*-jre.jar")]))
        subprocess.run([java, "-cp", apk_cp, str(FIXTURE / "apk/CheckDpi.java"), *args.apks],
                       check=True, timeout=180)
