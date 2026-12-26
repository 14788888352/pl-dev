"""Exercise the verbatim settings locator/cache slices with exact signatures.

The real KavaReflector/KavaRef runs on the JVM. DexKit query/result objects are
deterministic doubles for execution; a separate javac pass compiles the same
production slices against real DexKit 2.0.1 and Android 36 SDK signatures.
Dependencies use the shared local-first resolver and pinned public Maven fallback.
No Gradle, native DexKit query, Android execution, device or APK is used.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.request
from zipfile import ZipFile

from test_wechat_image_download import compiler_tools, dependency, sdk_path

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma"
SOURCE = BASE / "dexkit/SettingsDexFinder.java"
KAVA = BASE / "utils/KavaReflector.kt"
FIXTURE = ROOT / "scripts/fixtures/settings_dex_method_signature"
METHODS = (
    "private void resolveAccountInfoReturns1()",
    "private void putMethod(SharedPreferences.Editor editor, String key, Method value)",
    "private String descriptor(Method method)",
    "private Method loadMethod(String key)",
    "private Method loadMethodSpec(String spec)",
    "private Class<?>[] parseParamTypes(String paramsText) throws ClassNotFoundException",
    "private Class<?> typeOf(String name) throws ClassNotFoundException",
)


def extract(source: str, signature: str) -> str:
    start = source.index("    " + signature)
    opening = source.index("{", start)
    depth, state, index = 0, "code", opening
    while index < len(source):
        char, following = source[index], source[index + 1:index + 2]
        if state == "code":
            if char in ('"', "'"):
                state = char
            elif char == "/" and following in ("/", "*"):
                state = "line" if following == "/" else "block"
                index += 1
            elif char == "{":
                depth += 1
            elif char == "}":
                depth -= 1
                if depth == 0:
                    return source[start:index + 1]
        elif state in ('"', "'"):
            if char == "\\":
                index += 1
            elif char == state:
                state = "code"
        elif state == "line" and char == "\n":
            state = "code"
        elif state == "block" and char == "*" and following == "/":
            state = "code"
            index += 1
        index += 1
    raise AssertionError("Unclosed method: " + signature)


def dexkit_dependency(temporary: Path, lib: Path) -> Path:
    """Prefer exact local jars/AARs; fresh CI can fetch the pinned Maven AAR."""
    env = os.environ.get("DEXKIT_JAR")
    candidates = [Path(env)] if env else []
    direct_roots = [lib, Path(os.environ.get("VOICE_TEST_DEPS_CACHE", Path.home() / ".cache/hchat-voice-panel"))]
    for directory in direct_roots:
        candidates += [directory / "dexkit-2.0.1.jar", directory / "dexkit-2.0.1.aar"]
    gradle_homes = [Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))]
    for ancestor in ROOT.parents:
        gradle_homes += [ancestor / ".toolchain/gradle-home", ancestor / ".gradle"]
    for home in gradle_homes:
        cache = home / "caches/modules-2/files-2.1/org.luckypray/dexkit/2.0.1"
        candidates += sorted(cache.glob("*/dexkit-2.0.1.aar"))
        candidates += sorted(cache.glob("*/dexkit-2.0.1.jar"))
        candidates += sorted(home.glob("caches/*/transforms/*/transformed/dexkit-2.0.1-api.jar"))
    archive_path = next((path for path in candidates if path.is_file()), None)
    if archive_path is None:
        url = "https://repo.maven.apache.org/maven2/org/luckypray/dexkit/2.0.1/dexkit-2.0.1.aar"
        archive_path = temporary / "dexkit-2.0.1.aar"
        print("Dependency source: " + url, flush=True)
        with urllib.request.urlopen(url, timeout=60) as response:
            archive_path.write_bytes(response.read())
    with ZipFile(archive_path) as archive:
        if "classes.jar" in archive.namelist():
            path = temporary / "dexkit-2.0.1-classes.jar"
            path.write_bytes(archive.read("classes.jar"))
        else:
            archive.getinfo("org/luckypray/dexkit/result/MethodData.class")
            path = archive_path
    with ZipFile(path) as archive:
        archive.getinfo("org/luckypray/dexkit/result/MethodData.class")
    return path


def compile_java(javac: Path, sources: list[Path], cp: list[Path], out: Path, temp: Path, name: str) -> None:
    out.mkdir(exist_ok=True)
    args = ["--release", "17", "-proc:none", "-classpath", os.pathsep.join(map(str, cp)),
            "-d", str(out), *map(str, sources)]
    argfile = temp / (name + ".args")
    argfile.write_text("\n".join('"' + value.replace("\\", "/") + '"' for value in args), encoding="utf-8")
    subprocess.run([str(javac), "@" + str(argfile)], check=True, timeout=90)


def main() -> None:
    java, lib, std = compiler_tools()
    javac = Path(java).with_name("javac.exe" if os.name == "nt" else "javac")
    if not javac.is_file():
        javac = Path(shutil.which("javac") or str(javac))
    sdk = sdk_path()
    with ZipFile(sdk) as archive:
        archive.getinfo("android/os/Build$VERSION_CODES_FULL.class")
    inputs = [SOURCE, KAVA, *sorted((BASE / "compat/kavaref").rglob("*.kt"))]
    before = {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in inputs}
    source = SOURCE.read_text(encoding="utf-8")
    resolver, *cache_methods = [extract(source, signature) for signature in METHODS]
    fixture = (FIXTURE / "SettingsSignatureProbe.java").read_text(encoding="utf-8")
    legacy = (FIXTURE / "LegacyResolver.java.inc").read_text(encoding="utf-8")
    temp_parent = Path(os.environ.get("HCHAT_TEST_TMP", tempfile.gettempdir()))
    temp_parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="settings-signature-", dir=str(temp_parent)) as td:
        temp = Path(td)
        deps = [std] + [dependency(artifact, version, temp, lib) for artifact, version in (
            ("kavaref-core", "1.1.0"), ("kavaref-extension", "1.1.0"), ("kotlin-reflect", "2.4.0"))]
        dexkit = dexkit_dependency(temp, lib)
        helper_out = temp / "helper"
        helper_out.mkdir()
        kotlin_args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath",
                       os.pathsep.join(map(str, deps)), "-d", str(helper_out), *map(str, inputs[1:])]
        argfile = temp / "kotlinc.args"
        argfile.write_text("\n".join('"' + value.replace("\\", "/") + '"' for value in kotlin_args), encoding="utf-8")
        subprocess.run([java, "-Xmx512m", "-cp", str(lib / "*"),
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
        generated = temp / "SettingsSignatureProbe.java"
        generated.write_text(fixture.replace("// PRODUCTION_METHODS", "\n".join([resolver, *cache_methods])), encoding="utf-8")
        runtime_cp = [helper_out, *deps]
        runtime_out = temp / "runtime"
        compile_java(javac, [generated], runtime_cp, runtime_out, temp, "runtime-javac")
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [runtime_out, *runtime_cp])),
                        "t.mma.settings.fixture.SettingsSignatureProbe"], check=True, timeout=30)

        # Compile the former name-only resolver with today's exact helper. It
        # must fail the identical executable assertions for an argument-only entry.
        old_dir = temp / "old-source"
        old_dir.mkdir()
        old_source = old_dir / generated.name
        old_source.write_text(fixture.replace("// PRODUCTION_METHODS", "\n".join([legacy, *cache_methods])), encoding="utf-8")
        old_out = temp / "legacy"
        compile_java(javac, [old_source], runtime_cp, old_out, temp, "legacy-javac")
        result = subprocess.run([java, "-cp", os.pathsep.join(map(str, [old_out, *runtime_cp])),
                                 "t.mma.settings.fixture.SettingsSignatureProbe"], capture_output=True, text=True, timeout=30)
        assert result.returncode != 0 and "metadata signature preserved" in result.stderr, result.stdout + result.stderr
        print("PASS negative control: former name-only locator fails argument-only metadata case")

        abi_dir = temp / "abi-source"
        abi_dir.mkdir()
        abi_source = abi_dir / "SettingsSignatureAbi.java"
        abi_header = "\n".join([
            "package t.mma.settings.fixture;", "import java.lang.reflect.Method;", "import java.util.List;",
            "import android.content.SharedPreferences;", "import org.luckypray.dexkit.DexKitBridge;",
            "import org.luckypray.dexkit.query.FindMethod;", "import org.luckypray.dexkit.query.matchers.MethodMatcher;",
            "import org.luckypray.dexkit.result.MethodData;", "import t.mma.utils.KavaReflector;",
            "public final class SettingsSignatureAbi {", "static final String TAG=\"fixture\";",
            "ClassLoader classLoader; Class<?> settingGroupAccountInfoClass; Method methodAccountInfoReturns1;",
            "SharedPreferences cachePrefs; DexKitBridge activeBridge(){throw new UnsupportedOperationException();}",
            "void logDetail(String text){} static class HLog {static void e(String text,Throwable error){}}",
        ])
        abi_source.write_text(abi_header + "\n" + "\n".join([resolver, *cache_methods]) + "\n}\n", encoding="utf-8")
        abi_out = temp / "abi"
        compile_java(javac, [abi_source], [helper_out, *deps, dexkit, sdk], abi_out, temp, "real-abi-javac")
        assert (abi_out / "t/mma/settings/fixture/SettingsSignatureAbi.class").is_file()
        print("PASS verbatim locator/cache Java ABI: real DexKit 2.0.1 + Android 36 + production KavaReflector")
    for path, digest in before.items():
        assert hashlib.sha256(path.read_bytes()).hexdigest() == digest, f"Concurrent source mutation: {path}"
    print(f"PASS SettingsDexFinder unchanged during tests sha256={before[SOURCE]}")
    print("Boundary: real reflection wrapper and API bytecode; synthetic DexKit results and host classes; no native query/device/Gradle")


if __name__ == "__main__":
    main()
