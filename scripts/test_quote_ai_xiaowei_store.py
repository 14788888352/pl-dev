"""Compile production Store/KavaReflector and execute its SQL against :memory: SQLite.

The host WCDB/VFS signatures and Android Cursor are narrow JVM fixtures. All SQL
from the unmodified production Store is executed by Python's SQLite connection.
A typed codec double enables fault injection, followed by a second actual
production Store+Wire compile/run. No Gradle, host APK/native execution, real
databases or live service requests are involved.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile

from test_wechat_image_download import compiler_tools, dependency, sdk_path

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma"
FIXTURES = ROOT / "scripts/fixtures/quote_ai_xiaowei_store"
SOURCES = [
    BASE / "hooks/items/quoteai/xiaowei/XiaoweiMessageStore.kt",
    BASE / "hooks/items/quoteai/xiaowei/XiaoweiContracts.kt",
    BASE / "utils/KavaReflector.kt",
] + sorted((BASE / "compat/kavaref").rglob("*.kt"))


def main() -> None:
    java, lib, std = compiler_tools()
    before = {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in SOURCES}
    temporary_root = Path(os.environ.get("HCHAT_TEST_TMP", str(ROOT / ".toolchain/test-tmp")))
    temporary_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="q-xiaowei-store-", dir=temporary_root) as td:
        temporary = Path(td)
        dependencies = [std, sdk_path(), dependency("kavaref-core", "1.1.0", temporary, lib),
                        dependency("kavaref-extension", "1.1.0", temporary, lib),
                        dependency("kotlin-reflect", "2.4.0", temporary, lib)]
        output = temporary / "classes"
        output.mkdir()
        fixture_sources = sorted(path for path in FIXTURES.glob("*.kt") if path.name != "StoreWireTest.kt")
        compile_args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath",
                        os.pathsep.join(map(str, dependencies)), "-d", str(output),
                        *map(str, SOURCES + fixture_sources)]
        argfile = temporary / "compile.args"
        argfile.write_text("\n".join('"' + value.replace("\\", "/") + '"' for value in compile_args), encoding="utf-8")
        print("Compiling production XiaoweiMessageStore and real KavaReflector/KavaRef", flush=True)
        subprocess.run([java, "-Xmx512m", "-cp", str(lib / "*"),
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [output, *dependencies])),
                        "t.mma.hooks.items.quoteai.xiaowei.StoreTestKt", str(temporary / "run"),
                        sys.executable, str(FIXTURES / "sqlite_bridge.py")], check=True, timeout=60)
        # A second compile runs actual production Wire as well: the fake codec above
        # is useful for fault injection, but must not be our only integration proof.
        wire = BASE / "hooks/items/quoteai/xiaowei/XiaoweiWire.kt"
        coordinator = BASE / "hooks/items/quoteai/xiaowei/XiaoweiRequestCoordinator.kt"
        integrated_sources = [wire, coordinator]
        integrated_before = {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in integrated_sources}
        integrated_output = temporary / "integrated"
        integrated_output.mkdir()
        integrated_fixtures = sorted(path for path in FIXTURES.glob("*.kt") if path.name not in ("WireStub.kt", "StoreTest.kt"))
        integrated_args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath",
                           os.pathsep.join(map(str, dependencies)), "-d", str(integrated_output),
                            *map(str, SOURCES + integrated_sources + integrated_fixtures)]
        argfile.write_text("\n".join('"' + value.replace("\\", "/") + '"' for value in integrated_args), encoding="utf-8")
        subprocess.run([java, "-Xmx512m", "-cp", str(lib / "*"),
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [integrated_output, *dependencies])),
                        "t.mma.hooks.items.quoteai.xiaowei.StoreWireTestKt", str(temporary / "integrated-run"),
                        sys.executable, str(FIXTURES / "sqlite_bridge.py")], check=True, timeout=60)
        assert integrated_before == {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in integrated_sources}, "production Wire/Coordinator changed during integration test"
    assert before == {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in SOURCES}, "production sources changed during test"
    print("PASS marker/watermark ownership, bounded candidate/blob queries, sequence/trace conflict rejection, full snapshots and cursor/pool lifecycle", flush=True)


if __name__ == "__main__":
    main()
