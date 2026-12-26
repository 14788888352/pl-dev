"""Compile and execute the real XiaoweiMediaDownloader with isolated JVM host doubles.

No Gradle, Android/device/JNI execution, service calls, user database or credentials.
The fixed host descriptors/casts are documented in fixtures/quote_ai_xiaowei_media.
"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import runpy
import subprocess
import tempfile
from test_quote_ai_sdk import sdk_path
from test_wechat_image_download import dependency

ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / "scripts/fixtures/quote_ai_xiaowei_media"
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/quoteai/xiaowei"
SOURCES = [BASE / "XiaoweiMediaDownloader.kt", BASE / "XiaoweiContracts.kt"]
REFLECTION = [ROOT / "app/src/main/java/t/mma/utils/KavaReflector.kt"] + sorted(
    (ROOT / "app/src/main/java/t/mma/compat/kavaref").rglob("*.kt")
)
compiler_tools = runpy.run_path(str(ROOT / "scripts/test_quote_ai_runtime.py"))["compiler_tools"]


def main() -> None:
    java, libraries, standard = compiler_tools()
    fixtures = sorted(FIXTURES.rglob("*.kt"))
    assert fixtures, "media behavior fixtures missing"
    parent = os.environ.get("HCHAT_TEST_TMP")
    if parent:
        Path(parent).mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="xiaowei-media-", dir=parent) as temporary:
        work = Path(temporary)
        classes = work / "classes"
        classes.mkdir()
        reflection_deps = [dependency("kavaref-core", "1.1.0", work, libraries),
                           dependency("kavaref-extension", "1.1.0", work, libraries),
                           dependency("kotlin-reflect", "2.4.0", work, libraries)]
        behavior_classpath = os.pathsep.join(map(str, [standard, *reflection_deps]))
        # Java expands a classpath wildcard itself; listing every Gradle JAR can
        # exceed Windows CreateProcess's command-line limit before tests start.
        compiler_classpath = str(libraries / "*")
        subprocess.run([
            java, "-Xmx512m", "-cp", compiler_classpath,
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
            "-jvm-target", "17", "-classpath", behavior_classpath, "-d", str(classes),
            *map(str, SOURCES + REFLECTION + fixtures),
        ], check=True, cwd=ROOT, timeout=120)
        subprocess.run([
            java, "-cp", os.pathsep.join([str(classes), behavior_classpath]),
            "t.mma.hooks.items.quoteai.xiaowei.MediaBehaviorKt", str(work / "cache"),
        ], check=True, cwd=ROOT, timeout=40)
        sdk_classes = work / "sdk-classes"
        sdk_classes.mkdir()
        subprocess.run([
            java, "-Xmx512m", "-cp", compiler_classpath,
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
            "-jvm-target", "17", "-classpath", os.pathsep.join([behavior_classpath, str(sdk_path())]),
            "-d", str(sdk_classes), *map(str, SOURCES + REFLECTION),
        ], check=True, cwd=ROOT, timeout=120)
        print("PASS: real android-36 and production KavaReflector/KavaRef typecheck")
    print(json.dumps({
        "sources": {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest() for path in SOURCES + REFLECTION},
        "fixtures": len(fixtures),
        "scope": "compiled production Kotlin; deterministic fake host/VFS/converter; no real service",
    }, indent=2))


if __name__ == "__main__":
    main()
