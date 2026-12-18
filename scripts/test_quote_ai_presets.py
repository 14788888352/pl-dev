"""Run production quote-AI presets/settings, storage and ZIP backup on the JVM.

No Gradle, Android SDK or network is used. Android IO and FastKV are file-backed
host boundaries with deterministic commit/readback fault injection; the actual
QuoteAiModels.kt, HchatStorage.kt, ConversationGroupingExclusion.kt and
HchatConfigBackup.kt execute unchanged against the real org.json library.
A second fresh Java process verifies persistence and deletion tombstones.

Optional overrides: JAVA (or JAVA_HOME), KOTLIN_LIB_DIR and JSON_JAR. Otherwise
an ancestor .toolchain is discovered and an existing workspace JSON jar is used.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

REPO = Path(__file__).resolve().parents[1]
SOURCE = REPO / "app/src/main/java/t/mma"
FIXTURES = REPO / "scripts/tests/quote_ai_presets"


def dependencies() -> tuple[str, Path, Path, Path]:
    java = os.environ.get("JAVA")
    if not java and os.environ.get("JAVA_HOME"):
        java = str(Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    libraries = [Path(os.environ["KOTLIN_LIB_DIR"])] if os.environ.get("KOTLIN_LIB_DIR") else []
    json_candidates = [Path(os.environ["JSON_JAR"])] if os.environ.get("JSON_JAR") else []
    for ancestor in REPO.parents:
        toolchain = ancestor / ".toolchain"
        if toolchain.is_dir():
            if not java:
                java = next((str(path) for path in toolchain.glob("jdk*/bin/java.exe")), None)
            libraries.append(toolchain / "folded-kotlin")
            libraries.extend(path.parent for path in toolchain.glob("gradle-home/wrapper/dists/gradle/*/gradle-*/lib/kotlin-compiler-embeddable-*.jar"))
            json_candidates.extend(toolchain.glob("**/json-[0-9]*.jar"))
            # Existing sibling-workspace dependencies only: this suite never downloads jars.
            json_candidates.extend(ancestor.glob("*/deps/json-[0-9]*.jar"))
    java = java or shutil.which("java")
    libraries.extend([Path("/tmp/pl-kotlin-libs")])
    for library in libraries:
        standard = next(library.glob("kotlin-stdlib-[0-9]*.jar"), None)
        compiler = next(library.glob("kotlin-compiler-embeddable-*.jar"), None)
        if java and standard and compiler:
            json_jar = next((path for path in json_candidates if path.is_file()), None)
            if not json_jar:
                raise RuntimeError("Set JSON_JAR to an existing org.json jar; this test has no network access")
            return java, library, standard, json_jar
    raise RuntimeError("Set JAVA_HOME and KOTLIN_LIB_DIR to existing JDK/Kotlin compiler libraries")


def main() -> None:
    java, library, standard, json_jar = dependencies()
    production = [
        SOURCE / "hooks/items/quoteai/QuoteAiModels.kt",
        SOURCE / "hooks/items/groupautomute/GroupAutoMuteSettings.kt",
        SOURCE / "preferences/HchatStorage.kt",
        SOURCE / "preferences/ConversationGroupingExclusion.kt",
        SOURCE / "ui/miuix/HchatConfigBackup.kt",
    ]
    fixtures = sorted(FIXTURES.glob("*.kt"))
    before = {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in production}
    temporary_root = os.environ.get("HCHAT_TEST_TMP") or (REPO.parent if os.name == "nt" else None)
    with tempfile.TemporaryDirectory(prefix="quote-ai-presets-", dir=temporary_root) as temporary:
        work = Path(temporary)
        classes = work / "classes"
        classes.mkdir()
        # Add the Editor.remove boundary needed by the real GroupAutoMuteSettings.
        # Keep the shared fixture modules and all their regression assertions intact.
        host_adaptations = {
            "AndroidHost.kt": (
                "        fun clear(): Editor\n",
                "        fun clear(): Editor\n        fun remove(key: String): Editor\n",
            ),
            "FastKvHost.kt": (
                "        override fun clear() = apply { clear = true }\n",
                "        override fun clear() = apply { clear = true }\n        override fun remove(key: String) = apply { changes[key] = null }\n",
            ),
        }
        for index, fixture in enumerate(fixtures):
            if fixture.name in host_adaptations:
                original, replacement = host_adaptations[fixture.name]
                text = fixture.read_text(encoding="utf-8")
                assert text.count(original) == 1, fixture.name
                host = work / fixture.name
                host.write_text(text.replace(original, replacement, 1), encoding="utf-8")
                fixtures[index] = host
        classpath = os.pathsep.join(map(str, (standard, json_jar)))
        print("Compiling unchanged production settings/storage/backup with real org.json", flush=True)
        subprocess.run([
            java, "-Xmx768m", "-cp", str(library / "*"),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
            "-jvm-target", "17", "-classpath", classpath, "-d", str(classes),
            *map(str, production), *map(str, fixtures),
        ], check=True)
        runtime = os.pathsep.join(map(str, (classes, standard, json_jar)))
        command = [java, "-cp", runtime, "t.mma.hooks.items.quoteai.PresetsRegressionKt", str(work / "data")]
        subprocess.run(command, check=True)
        subprocess.run([*command, "restart"], check=True)
    after = {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in production}
    if before != after:
        raise RuntimeError("Production sources changed during the regression; rerun against a stable revision")
    print("PASS production source fingerprints stayed unchanged", flush=True)


if __name__ == "__main__":
    main()
