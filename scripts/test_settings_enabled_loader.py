"""Offline JVM regression for the real settings registry and coroutine loader.

The callback/latch fixtures intentionally block synchronous reads. No Android,
Gradle, downloads, host WeChat, or replacement coroutine implementation is used.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile

from test_quote_ai_runtime import compiler_tools

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma/ui"
SOURCES = [BASE / name for name in (
    "FeatureSettingsProvider.kt", "UIRegistry.kt", "SettingsEnabledLoader.kt",
)]
FIXTURE = ROOT / "scripts/fixtures/settings_enabled_loader/Main.kt"
LEGACY = FIXTURE.with_name("Legacy.kt")


def coroutine_jar(libraries: Path) -> Path:
    explicit = os.environ.get("COROUTINES_JAR")
    if explicit:
        result = Path(explicit)
        if not result.is_file():
            raise FileNotFoundError("COROUTINES_JAR must name an existing offline JAR")
        return result
    for directory in (libraries, *(ancestor / ".toolchain/folded-kotlin" for ancestor in ROOT.parents)):
        matches = sorted(directory.glob("kotlinx-coroutines-core-jvm-*.jar"))
        if matches:
            return matches[-1]
    raise FileNotFoundError("Set COROUTINES_JAR to an existing kotlinx-coroutines-core JVM JAR (offline only)")


def hashes() -> dict[str, str]:
    return {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in [*SOURCES, FIXTURE, LEGACY]}


def main() -> None:
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    java, libraries, stdlib = compiler_tools()
    coroutines = coroutine_jar(libraries)
    before = hashes()
    utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
    temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent.parent)))
    try:
        with tempfile.TemporaryDirectory(prefix=".settings-enabled-", dir=temp_root) as directory:
            temporary = Path(directory)
            output = temporary / "out"
            output.mkdir()
            classpath = os.pathsep.join(map(str, (stdlib, coroutines)))
            arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn",
                         "-classpath", classpath, "-d", str(output), *map(str, SOURCES), str(FIXTURE)]
            argfile = temporary / "compile.args"
            argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"'
                                         for arg in arguments), encoding="utf-8")
            subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(libraries / "*"),
                            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)],
                           check=True, timeout=90)
            subprocess.run([java, *utf8, "-cp", os.pathsep.join((str(output), classpath)),
                            "t.mma.ui.MainKt"], check=True, timeout=45)
            legacy_output = temporary / "legacy-out"
            legacy_output.mkdir()
            legacy_arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn",
                                "-classpath", str(stdlib), "-d", str(legacy_output),
                                *map(str, SOURCES[:2]), str(LEGACY)]
            argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"'
                                         for arg in legacy_arguments), encoding="utf-8")
            subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(libraries / "*"),
                            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)],
                           check=True, timeout=90)
            subprocess.run([java, *utf8, "-cp", os.pathsep.join((str(legacy_output), str(stdlib))),
                            "legacy.LegacyKt"], check=True, timeout=20)
        print("Boundary: actual UIRegistry/SettingsEnabledLoader/FeatureSettingsProvider and kotlinx.coroutines; "
              "controlled synchronous callback/latch fixtures; no Compose/Android/ANR reproduction")
    finally:
        after = hashes()
        changed = [name for name in before if before[name] != after[name]]
        if changed:
            raise RuntimeError("Sources changed during regression; rerun required: " + ", ".join(changed))
        digest = hashlib.sha256("\n".join(f"{name}:{value}" for name, value in sorted(after.items())).encode()).hexdigest()
        print(f"PASS production/fixture SHA256 unchanged: {digest} ({len(after)} files)")


if __name__ == "__main__":
    main()
