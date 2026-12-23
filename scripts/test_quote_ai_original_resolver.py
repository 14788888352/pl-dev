"""Compile the production missing-ID resolver and real message XML model, without Gradle."""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import subprocess
import tempfile

from test_quote_ai_runtime import compiler_tools

ROOT = Path(__file__).resolve().parents[1]
SOURCES = [
    ROOT / "app/src/main/java/t/mma/hooks/items/quoteai/QuoteAiOriginalResolver.kt",
    ROOT / "app/src/main/java/t/mma/hooks/api/model/WeChatMessage.kt",
    ROOT / "app/src/main/java/t/mma/hooks/api/model/WeChatMessageTypes.kt",
    ROOT / "scripts/quote_ai_original_resolver_fixture.kt",
]


def hashes() -> dict[str, str]:
    return {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in SOURCES + [Path(__file__)]}


def main() -> None:
    before = hashes()
    java, libraries, stdlib = compiler_tools()
    dependencies = [stdlib, *libraries.glob("annotations-*.jar")]
    temp_root = os.environ.get("HCHAT_TEST_TMP") or (ROOT.parent if os.name == "nt" else None)
    with tempfile.TemporaryDirectory(prefix="quote-identity-", dir=temp_root) as temporary:
        temp = Path(temporary)
        arguments = ["-no-stdlib", "-no-reflect", "-nowarn", "-jvm-target", "17", "-classpath",
                     os.pathsep.join(map(str, dependencies)), "-d", str(temp / "classes"), *map(str, SOURCES)]
        argfile = temp / "compiler.args"
        argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in arguments), encoding="utf-8")
        encoding = ["-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"]
        subprocess.run([java, *encoding, "-cp", str(libraries / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True)
        subprocess.run([java, *encoding, "-cp", os.pathsep.join([str(temp / "classes"), *map(str, dependencies)]),
                        "t.mma.hooks.items.quoteai.Quote_ai_original_resolver_fixtureKt"], check=True)
    if hashes() != before:
        raise RuntimeError("Production source or fixture changed while testing; rerun the stable revision")
    print("PASS missing-ID resolver and real message XML model remained unchanged", flush=True)


if __name__ == "__main__":
    main()
