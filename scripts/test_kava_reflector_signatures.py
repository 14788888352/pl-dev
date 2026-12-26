"""Run exact-signature regression against production KavaReflector and KavaRef.

The fixture compiles the real production wrapper and a same-shape legacy helper,
then runs a JVM-only host model.  The legacy helper is compiled only as a negative
control: its empty ``parameters()`` request must select the one-arg-only member
and fail Method.invoke with zero arguments, while the production helper must
select exact zero-arg members.  No Gradle, device, or APK is used; dependencies
follow the shared test resolver.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile

_runtime = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_runtime.py")))
compiler_tools = _runtime["compiler_tools"]
from test_wechat_image_download import dependency  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma"
FIXTURE = ROOT / "scripts/fixtures/kava_reflector_signatures"
KAVA = BASE / "utils/KavaReflector.kt"
SOURCES = [KAVA, FIXTURE / "LegacyReflector.kt"]
JAVA_SOURCES = [FIXTURE / "HostFixture.java", FIXTURE / "ReflectionRunner.java"]
COMPAT_SOURCES = sorted((BASE / "compat/kavaref").rglob("*.kt"))


def main() -> None:
    inputs = [*SOURCES, *JAVA_SOURCES, *COMPAT_SOURCES]
    before = {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in inputs}
    java, lib, std = compiler_tools()
    javac = Path(java).with_name("javac.exe" if os.name == "nt" else "javac")
    if not javac.is_file():
        javac = Path(shutil.which("javac") or str(javac))
    if not javac.is_file():
        raise RuntimeError("A JDK javac executable is required")

    # The CI harness supplies HCHAT_TEST_TMP when it wants a workspace-local
    # scratch area; otherwise use the platform temp directory.  Create the
    # parent explicitly so Windows and Linux both permit compiler output.
    temp_parent = Path(os.environ.get("HCHAT_TEST_TMP", tempfile.gettempdir()))
    temp_parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="kava-signatures-", dir=str(temp_parent)) as td:
            temp = Path(td)
            deps = [std]
            for artifact, version in (("kavaref-core", "1.1.0"),
                                      ("kavaref-extension", "1.1.0"),
                                      ("kotlin-reflect", "1.6.10")):
                deps.append(dependency(artifact, version, temp, lib))

            output = temp / "classes"
            output.mkdir()
            compile_sources = [*SOURCES, *COMPAT_SOURCES]
            classpath = os.pathsep.join(map(str, deps))
            kotlin_args = [
                "-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn",
                "-classpath", classpath, "-d", str(output), *map(str, compile_sources),
            ]
            kotlin_argfile = temp / "kotlinc.args"
            kotlin_argfile.write_text(
                "\n".join('"' + arg.replace("\\", "/") + '"' for arg in kotlin_args),
                encoding="utf-8",
            )
            subprocess.run([
                java, "-Xmx512m", "-cp", str(lib / "*"),
                "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(kotlin_argfile),
            ], check=True, timeout=90)

            java_args = [
                "--release", "17", "-proc:none", "-classpath",
                os.pathsep.join(map(str, [output, *deps])), "-d", str(output),
                *map(str, JAVA_SOURCES),
            ]
            java_argfile = temp / "javac.args"
            java_argfile.write_text(
                "\n".join('"' + arg.replace("\\", "/") + '"' for arg in java_args),
                encoding="utf-8",
            )
            subprocess.run([str(javac), "@" + str(java_argfile)], check=True, timeout=90)
            for class_name in (
                "t/mma/utils/KavaReflector.class",
                "t/mma/reflector/fixture/LegacyReflector.class",
                "t/mma/reflector/fixture/HostFixture.class",
                "t/mma/reflector/fixture/ReflectionRunner.class",
            ):
                assert (output / class_name).is_file(), class_name
            result = subprocess.run([
                java, "-cp", os.pathsep.join(map(str, [output, *deps])),
                "t.mma.reflector.fixture.ReflectionRunner",
            ], check=True, capture_output=True, text=True, timeout=30)
            assert "PASS assertions=" in result.stdout, result.stdout
            assert "old-helper-arity-failures=5" in result.stdout, result.stdout
            print(result.stdout.strip())

    assert before == {path: hashlib.sha256(path.read_bytes()).hexdigest() for path in inputs}, "Regression inputs changed during execution"
    digest = before[KAVA]
    print(f"PASS production KavaReflector unchanged sha256={digest}")
    print("Boundary: real KavaReflector/KavaRef plus same-shape legacy negative control; Kotlin/JVM only; no Gradle, device, or APK")


if __name__ == "__main__":
    main()
