"""Compile real Backend/Coordinator with deterministic host doubles; no Gradle/JNI.

Tests the reference adapter's rule, NOT the vendor producer's unverified arg3
semantics. Store binding and Session ownership each have their own real suites.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile

from test_quote_ai_runtime import compiler_tools, source_hashes

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/quoteai"
FIXTURES = ROOT / "scripts/fixtures/quote_ai_xiaowei_coordinator"
SOURCES = [BASE / "QuoteAiXiaoweiBackend.kt", BASE / "QuoteAiNativeBackend.kt",
           BASE / "xiaowei/XiaoweiContracts.kt", BASE / "xiaowei/XiaoweiRequestCoordinator.kt",
           BASE / "xiaowei/XiaoweiWire.kt"]


def main() -> None:
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    java, libraries, stdlib = compiler_tools()
    fixtures = sorted(FIXTURES.glob("*.kt"))
    assert fixtures, "Missing coordinator JVM fixtures"
    checked = SOURCES + fixtures
    before = source_hashes(checked)
    utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
    root = Path(os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent)))
    try:
        with tempfile.TemporaryDirectory(prefix=".xiaowei-coordinator-", dir=root) as td:
            temp = Path(td)
            output = temp / "out"
            output.mkdir()
            arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn",
                         "-classpath", str(stdlib), "-d", str(output), *map(str, checked)]
            argfile = temp / "compile.args"
            argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"'
                                          for arg in arguments), encoding="utf-8")
            subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(libraries / "*"),
                            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)],
                           check=True, timeout=100)
            subprocess.run([java, *utf8, "-cp", os.pathsep.join([str(output), str(stdlib)]),
                            "t.mma.hooks.items.quoteai.MainKt", str(temp / "cache")],
                           check=True, timeout=70)
    finally:
        after = source_hashes(checked)
        assert before == after, "Sources changed during coordinator suite; rerun"
        digest = hashlib.sha256("\n".join(f"{p}:{h}" for p, h in sorted(after.items())).encode()).hexdigest()
        print(f"PASS real backend/coordinator inputs unchanged SHA256 {digest} ({len(after)} sources)")


if __name__ == "__main__":
    main()
