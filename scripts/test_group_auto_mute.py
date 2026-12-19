"""Compile and execute production group-auto-mute state/lifecycle code, without Gradle.

JAVA_HOME/KOTLIN_LIB_DIR/JSON_JAR can select an existing local toolchain.
Android is stubbed for JVM state tests; ANDROID_JAR is not required here.
Optionally pass --apk PATH to verify the native RoomSDK chain in the inspected APK.
"""
from pathlib import Path
import argparse
import hashlib
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / "scripts/tests/group_auto_mute"
TOOLCHAIN = ROOT.parent / ".toolchain"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--apk", type=Path)
args = parser.parse_args()

def find_jar(pattern):
    configured = os.environ.get("KOTLIN_LIB_DIR")
    roots = ([Path(configured)] if configured else []) + [TOOLCHAIN]
    return next(path for root in roots if root.exists() for path in root.rglob(pattern))

def executable(name):
    suffix = ".exe" if os.name == "nt" else ""
    configured = os.environ.get("JAVA_HOME")
    if configured and (candidate := Path(configured) / "bin" / (name + suffix)).exists():
        return str(candidate)
    if found := shutil.which(name):
        return found
    return str(next(TOOLCHAIN.glob("jdk*/bin/" + name + suffix)))

compiler = find_jar("kotlin-compiler-embeddable-*.jar")
stdlib = find_jar("kotlin-stdlib-[0-9]*.jar")
compiler_jars = [compiler, stdlib, find_jar("kotlin-reflect-*.jar"),
                 find_jar("annotations-*.jar"), find_jar("trove4j-*.jar"),
                 find_jar("kotlinx-coroutines-core-jvm-*.jar")]
json_configured = os.environ.get("JSON_JAR")
json_candidates = ([Path(json_configured)] if json_configured else []) + [
    ROOT.parent / "quote-ai-keywords-work/deps/json-20240303.jar",
    ROOT.parent / "hc-text-hidden-at/deps/json-20240303.jar",
]
json_jar = next(path for path in json_candidates if path.is_file())
java = executable("java")
classpath = os.pathsep.join(map(str, [stdlib, json_jar]))
production = ROOT / "app/src/main/java/t/mma"
sources = sorted(FIXTURES.glob("*.kt")) + [
    production / "hooks/items/groupautomute/GroupAutoMuteRuntime.kt",
    production / "hooks/items/groupautomute/GroupAutoMuteSettings.kt",
    production / "hooks/items/groupautomute/GroupAutoMuteFeature.kt",
    production / "hooks/items/groupautomute/GroupAutoMuteSettingsProvider.kt",
    production / "hooks/core/PreferenceRuntimeOwner.kt",
    production / "hooks/core/FeatureResourceScope.kt",
]
with tempfile.TemporaryDirectory(prefix=".jvm-", dir=FIXTURES) as temp:
    classes = Path(temp) / "classes"
    classes.mkdir()
    subprocess.run([
        java, "-cp", os.pathsep.join(map(str, compiler_jars)),
        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
        "-classpath", classpath, "-d", str(classes), *map(str, sources),
    ], check=True, timeout=120)
    subprocess.run([java, "-cp", os.pathsep.join([str(classes), classpath]),
                    "t.mma.hooks.items.groupautomute.MainKt"], check=True, timeout=30)
    if args.apk:
        dexlib = find_jar("smali-dexlib2-3.0.3.jar")
        guava = find_jar("guava-31.1-jre.jar")
        dex_cp = os.pathsep.join(map(str, [classes, dexlib, guava]))
        subprocess.run([executable("javac"), "-cp", dex_cp, "-d", str(classes),
                        str(FIXTURES / "GroupMuteDexEvidence.java")], check=True, timeout=30)
        with args.apk.open("rb") as stream:
            print("APK_SHA256", hashlib.file_digest(stream, "sha256").hexdigest(), flush=True)
        subprocess.run([java, "-cp", dex_cp, "GroupMuteDexEvidence", str(args.apk.resolve())],
                       check=True, timeout=120)
