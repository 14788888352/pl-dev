"""Compile production cache/facade and exercise real directories, leases, limits and faults.

No Gradle/network/device. The Runtime facade is extracted verbatim; cache implementation
is compiled unchanged. A tiny Context supplies the real per-test cache directory.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import subprocess
import tempfile

from test_quote_ai_runtime import compiler_tools

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/quoteai"


def main() -> None:
    java, libraries, stdlib = compiler_tools()
    sources = [BASE / "QuoteAiRuntime.kt", BASE / "QuoteAiCache.kt"]
    before = {p: hashlib.sha256(p.read_bytes()).hexdigest() for p in sources}
    runtime = sources[0].read_text(encoding="utf-8")
    facade = runtime[runtime.index("internal object QuoteAiFiles {"):]
    temporary_root = Path(os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent.parent)))
    with tempfile.TemporaryDirectory(prefix=".q-cache-", dir=temporary_root) as td:
        temp = Path(td)
        context = temp / "Context.kt"
        context.write_text("package android.content\nopen class Context(val cacheDir: java.io.File)\n", encoding="utf-8")
        wrapper = temp / "QuoteAiFiles.kt"
        wrapper.write_text("package t.mma.hooks.items.quoteai\nimport java.io.File\nimport android.content.Context\n" + facade, encoding="utf-8")
        (temp / "classes").mkdir()
        args = ["-no-stdlib", "-no-reflect", "-nowarn", "-jvm-target", "17", "-classpath", str(stdlib),
                "-d", str(temp / "classes"), str(sources[1]), str(wrapper), str(context), str(ROOT / "scripts/quote_ai_cache_fixture.kt")]
        argfile = temp / "compiler.args"
        argfile.write_text("\n".join('"' + a.replace("\\", "/").replace('"', '\\"') + '"' for a in args), encoding="utf-8")
        subprocess.run([java, "-Xmx384m", "-cp", str(libraries / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
        subprocess.run([java, "-cp", os.pathsep.join([str(temp / "classes"), str(stdlib)]),
                        "t.mma.hooks.items.quoteai.Quote_ai_cache_fixtureKt", str(temp / "run")], check=True, timeout=90)
    assert before == {p: hashlib.sha256(p.read_bytes()).hexdigest() for p in sources}, "Production cache changed during test"
    print("PASS cache production sources unchanged (SHA256 checked)", flush=True)


if __name__ == "__main__":
    main()
