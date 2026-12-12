"""Run real mention-retaliation Engine/Config/WeChatMessage on a deterministic JVM.

Reuses the existing quote-AI harness's offline JDK/Kotlin discovery. Complete
production sources are compiled unmodified; Ports alone are synthetic. No Gradle,
network, Android runtime, live hooks or real sends. Temporary outputs stay under
scripts/ and source hashes detect concurrent production edits during execution.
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
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/mentionretaliation"
MODEL = ROOT / "app/src/main/java/t/mma/hooks/api/model"
SOURCES = [BASE / name for name in (
    "MentionRetaliationConfig.kt", "MentionRetaliationEngine.kt",
)] + [MODEL / name for name in ("WeChatMessage.kt", "WeChatMessageTypes.kt")]
FIXTURE = ROOT / "scripts/mention_retaliation_runtime_fixture.kt"


def source_hashes() -> dict[str, str]:
    return {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in SOURCES + [FIXTURE]}


def main() -> None:
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    before = source_hashes()
    java, libraries, stdlib = compiler_tools()
    utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8",
            "-Dsun.stderr.encoding=UTF-8"]
    try:
        with tempfile.TemporaryDirectory(prefix=".mention-retaliation-", dir=ROOT / "scripts") as td:
            temp = Path(td)
            arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn",
                         "-classpath", str(stdlib), "-d", str(temp / "out"),
                         *map(str, SOURCES + [FIXTURE])]
            argfile = temp / "compile.args"
            argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"'
                                           for arg in arguments), encoding="utf-8")
            subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(libraries / "*"),
                            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)],
                           check=True, timeout=90)
            subprocess.run([java, *utf8, "-cp", os.pathsep.join([str(temp / "out"), str(stdlib)]),
                            "t.mma.hooks.items.mentionretaliation.Mention_retaliation_runtime_fixtureKt"],
                           check=True, timeout=60)
    finally:
        after = source_hashes()
        changed = [name for name in before if before[name] != after[name]]
        if changed:
            raise RuntimeError("Sources changed during regression; rerun required: " + ", ".join(changed))
        digest = hashlib.sha256("\n".join(f"{name}:{value}" for name, value in sorted(after.items())).encode()).hexdigest()
        print(f"PASS production/fixture SHA256 unchanged: {digest} ({len(after)} sources)")


if __name__ == "__main__":
    main()
