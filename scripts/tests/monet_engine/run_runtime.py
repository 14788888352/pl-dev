"""Compile and execute the production MonetRuntime against deterministic JVM boundary stubs."""

from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import sys
import time


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
TOOLS = ROOT.parent / ".toolchain"
RUNTIME = HERE / "runtime"
PRODUCTION = ROOT / "app/src/main/java/t/mma/hooks/items/monetengine"
LOG_ROOT = Path(os.environ.get("MONET_RUNTIME_LOG_DIR", TOOLS / "monet-1970/runtime-behavior"))
LOG_DIR = Path(os.environ.get("MONET_RUNTIME_RUN_DIR", LOG_ROOT / f"run-{time.strftime('%Y%m%d-%H%M%S')}-{os.getpid()}"))


def safe_print(value: str) -> None:
    """Keep CP936 Windows consoles from crashing while preserving logs on disk."""
    if not value:
        return
    try:
        print(value, end="")
    except UnicodeEncodeError:
        sys.stdout.write(value.encode(sys.stdout.encoding or "ascii", errors="backslashreplace").decode(sys.stdout.encoding or "ascii"))


def find_jar(env_name: str, patterns: tuple[str, ...], roots: tuple[Path, ...]) -> Path:
    value = os.environ.get(env_name)
    if value:
        path = Path(value)
        if path.is_file():
            return path
        raise FileNotFoundError(f"{env_name} points to missing file: {path}")
    hits: list[Path] = []
    for root in roots:
        if root.exists():
            for pattern in patterns:
                hits.extend(root.rglob(pattern))
    if not hits:
        raise FileNotFoundError(f"missing {env_name}; set it explicitly")
    return sorted(set(hits))[-1]


def java_tool(name: str) -> str:
    exe = name + (".exe" if os.name == "nt" else "")
    home = os.environ.get("JAVA_HOME")
    if home and (Path(home) / "bin" / exe).is_file():
        return str(Path(home) / "bin" / exe)
    found = shutil.which(name)
    if found:
        return found
    hits = sorted(TOOLS.glob(f"jdk-*/bin/{exe}"))
    if hits:
        return str(hits[-1])
    raise FileNotFoundError(f"missing {name}; set JAVA_HOME")


def main() -> None:
    LOG_DIR.mkdir(parents=True, exist_ok=True)
    classes = LOG_DIR / "classes"
    if classes.exists():
        shutil.rmtree(classes)
    classes.mkdir(parents=True)
    kotlin_lib = Path(os.environ.get("KOTLIN_LIB_DIR", TOOLS / "folded-kotlin"))
    extra = Path(os.environ.get("MONET_TEST_DEPS", ROOT / "build/reports/mention-selection-sdk/dependencies"))
    roots = (extra, kotlin_lib, TOOLS / "gradle-home/caches/modules-2/files-2.1")
    stdlib = find_jar("KOTLIN_STDLIB", ("kotlin-stdlib-*.jar",), (kotlin_lib,))
    compiler = find_jar("KOTLIN_COMPILER", ("kotlin-compiler-embeddable-*.jar",), (kotlin_lib, extra))
    coroutines = find_jar("COROUTINES_JAR", ("kotlinx-coroutines-core-jvm-*.jar",), roots)
    android = os.environ.get("ANDROID_JAR")
    runtime_source = Path(os.environ.get("MONET_RUNTIME_SOURCE", PRODUCTION / "MonetRuntime.kt"))
    source_files = sorted(RUNTIME.glob("src/**/*.kt")) + [
        runtime_source,
        PRODUCTION / "engine/MonetModels.kt",
    ]
    java = java_tool("java")
    cp = os.pathsep.join(str(path) for path in [compiler, stdlib, *kotlin_lib.glob("*.jar")])
    compile_cp = os.pathsep.join(str(path) for path in [classes, stdlib, coroutines] + ([Path(android)] if android else []))
    command = [java, "-Dfile.encoding=UTF-8", "-Duser.language=en", "-Duser.country=US", "-Xmx1g", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
               "-no-stdlib", "-no-reflect", "-Xopt-in=kotlinx.coroutines.InternalCoroutinesApi", "-jvm-target", "17", "-classpath", compile_cp,
               "-d", str(classes), *map(str, source_files)]
    result = subprocess.run(command, capture_output=True, encoding="utf-8", errors="replace", timeout=180)
    (LOG_DIR / "compile.stdout.log").write_text(result.stdout, encoding="utf-8")
    (LOG_DIR / "compile.stderr.log").write_text(result.stderr, encoding="utf-8")
    if result.returncode:
        safe_print(f"MonetRuntime compile failed (exit={result.returncode}); logs: {LOG_DIR}\n")
        safe_print(result.stdout)
        safe_print(result.stderr)
        raise SystemExit(result.returncode)
    service = classes / "META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory"
    service.parent.mkdir(parents=True, exist_ok=True)
    service.write_text("t.mma.hooks.items.monetengine.RuntimeMainDispatcherFactory\n", encoding="utf-8")
    runtime_cp = os.pathsep.join(str(path) for path in [classes, stdlib, coroutines] + ([Path(android)] if android else []))
    run = subprocess.run([java, f"-Djava.io.tmpdir={LOG_DIR}", "-Dfile.encoding=UTF-8", "-Duser.language=en",
                          "-Duser.country=US", "-Dkotlinx.coroutines.fast.service.loader=false", "-cp", runtime_cp,
                          "t.mma.hooks.items.monetengine.RuntimeBehaviorChecksKt"],
                         capture_output=True, encoding="utf-8", errors="replace", timeout=120)
    (LOG_DIR / "runtime.stdout.log").write_text(run.stdout, encoding="utf-8")
    (LOG_DIR / "runtime.stderr.log").write_text(run.stderr, encoding="utf-8")
    safe_print(run.stdout)
    safe_print(run.stderr)
    if run.returncode:
        raise SystemExit(run.returncode)


if __name__ == "__main__":
    main()
