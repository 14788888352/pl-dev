"""Compile production quote/image models and verify scoped reference metadata + Java API.

No Gradle/device/network. Fixtures, compiler argfiles and JVM/Python output use UTF-8.
"""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import sys
import tempfile

from test_quote_ai_runtime import ROOT, compiler_tools, source_hashes

MODEL = ROOT / "app/src/main/java/t/mma/hooks/api/model"
SOURCES = [MODEL / name for name in ("WeChatMessage.kt", "WeChatMessageTypes.kt")]
FIXTURE = ROOT / "scripts/quote_ai_reference_metadata_fixture.kt"
JAVA_FIXTURE = '''import t.mma.hooks.api.model.WeChatMessage;
import t.mma.hooks.api.model.WeChatQuoteMsg;
public class LegacyQuoteApi {
 public static void main(String[] args) {
  WeChatQuoteMsg q = new WeChatQuoteMsg("title", "source", "sender", "name", "talker", 3, "content", 88L, "str", 100L);
  if (!q.imagePath.isEmpty() || !q.getImageMetadata().isEmpty()) throw new AssertionError("quote defaults");
  WeChatMessage a = WeChatMessage.fromTransient("room", "sender", "text", 100L, false);
  WeChatMessage b = WeChatMessage.fromTransient("room", "sender", "text", 100L, false, 3, 88L);
  WeChatMessage c = WeChatMessage.fromTransient("room", "sender", "text", 100L, false, 3, 88L, "source", "account");
  if (a.msgId != 0 || b.msgSvrId != 88 || !c.selfWxId.equals("account")) throw new AssertionError("legacy factories");
  if (!c.imagePath.isEmpty()) throw new AssertionError("factory default imagePath");
  System.out.println("PASS Java legacy quote constructor + fromTransient 5/7/9-argument signatures");
 }
}
'''


def main() -> None:
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    java, lib, std = compiler_tools()
    utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
    checked = SOURCES + [FIXTURE]
    before = source_hashes(checked)
    with tempfile.TemporaryDirectory(prefix=".quote-metadata-", dir=os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent.parent))) as td:
        temp = Path(td)
        output = temp / "classes"
        args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", str(std),
                "-d", str(output), *map(str, SOURCES + [FIXTURE])]
        argfile = temp / "compile.args"
        argfile.write_text("\n".join('"' + a.replace('\\', '/') + '"' for a in args), encoding="utf-8")
        subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(lib / "*"),
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
        cp = os.pathsep.join(map(str, [output, std]))
        subprocess.run([java, *utf8, "-cp", cp, "t.mma.hooks.api.model.Quote_ai_reference_metadata_fixtureKt"], check=True, timeout=30)
        legacy = temp / "LegacyQuoteApi.java"
        legacy.write_text(JAVA_FIXTURE, encoding="utf-8")
        javac = str(Path(java).with_name("javac.exe" if os.name == "nt" else "javac"))
        subprocess.run([javac, "-encoding", "UTF-8", "-proc:none", "-classpath", cp, "-d", str(output), str(legacy)], check=True, timeout=30)
        subprocess.run([java, *utf8, "-cp", cp, "LegacyQuoteApi"], check=True, timeout=30)
    assert source_hashes(checked) == before, "Production/fixture source changed during regression; rerun required"
    print("PASS production model and UTF-8 fixture SHA256 unchanged", flush=True)


if __name__ == "__main__":
    main()
