#!/usr/bin/env python3
"""Run real WeKit bridge bytecode against explicit JVM Android/host boundaries.

The first phase compiles production original/**/*.kt against the pinned real SDK,
Compose/Coil/icons/serialization dependencies through test_wekit_panel_original.
The second phase only overlays external Android/resource/host services; none of
the eight production bridge classes, layout/editor/runtime or network algorithms
is replaced. All filesystem and SharedPreferences transactions execute on JVM.
No Gradle, APK, device, credentials or network is used.
"""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import subprocess
import tempfile

import test_wekit_panel_original as original


ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / "scripts/fixtures/wekit_panel_bridge"


def run(deps: Path, android: Path, work: Path, compiled: Path | None) -> None:
    records = original.dependencies.verify(deps)
    compiler = [original.classpath_file(deps, r) for r in records if r["role"] != "plugin"]
    libraries = [original.classpath_file(deps, r) for r in records if r["role"] == "classpath"]
    if compiled is None:
        sdk_work = work / "sdk"
        sdk_work.mkdir()
        manifest = original.fidelity(None)
        sources = original.production_sources()
        references = original.resource_ids(sources, manifest)
        compiled, _ = original.compile_sdk(deps, android, sources, references, sdk_work)
    for name in ("State", "ProfileLoader", "ActionExecutor", "WalletBalanceSource", "Preferences",
                 "LayoutStore", "ImageAssetStore", "HostBridge"):
        original.check((compiled / "t/mma/hooks/items/homesidepanel/original" / f"HomeSidePanel{name}.class").is_file(),
                       "Missing real SDK-compiled bridge: " + name)
    overlay = work / "jvm"
    overlay.mkdir()
    classpath = [compiled, *libraries, android]
    args = ["-no-stdlib", "-no-reflect", "-jvm-target", "17", "-module-name", "wekit_panel_bridge_jvm",
            "-Xfriend-paths=" + str(compiled),
            "-classpath", os.pathsep.join(map(str, classpath)), "-d", overlay,
            *sorted(FIXTURES.glob("*.kt"))]
    argument_file = work / "bridge-compiler.args"
    argument_file.write_text("\n".join(map(original.quoted_argument, args)) + "\n", encoding="utf-8")
    command = [original.java_executable(), "-Xmx768m", "-cp", os.pathsep.join(map(str, compiler)),
               "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argument_file)]
    subprocess.run(command, cwd=ROOT, check=True, timeout=180)
    service = overlay / "META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory"
    service.parent.mkdir(parents=True)
    service.write_text("bridge.fixture.FixtureMainDispatcherFactory\n", encoding="utf-8")
    # The Android fast loader bypasses ServiceLoader whenever android.os.Build
    # exists (including the real SDK stubs). Select the explicit fixture Main
    # dispatcher without replacing any production coroutine implementation.
    subprocess.run([original.java_executable(), "-ea", "-Djava.awt.headless=true",
                    "-Dkotlinx.coroutines.fast.service.loader=false", "-Xmx512m", "-cp",
                    os.pathsep.join(map(str, [overlay, *classpath])),
                    "t.mma.hooks.items.homesidepanel.original.WekitPanelBridgeTest", str(work / "storage")],
                   cwd=ROOT, check=True, timeout=90)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--deps", type=Path, default=Path(os.environ.get("WEKIT_PANEL_TEST_DEPS", original.TOOLS / "wekit-panel-regression")))
    parser.add_argument("--android-jar", type=Path, default=Path(os.environ.get("ANDROID_JAR", original.TOOLS / "android-sdk/platforms/android-36/android.jar")))
    parser.add_argument("--compiled-classes", type=Path, help="reuse a just-completed real SDK compilation in the unified test; default independently compiles")
    parser.add_argument("--work-dir", type=Path, help="new/empty directory retaining the complete logs and bytecode")
    args = parser.parse_args()
    if args.work_dir:
        work = args.work_dir.resolve()
        original.check(not work.exists() or not any(work.iterdir()), "Bridge work directory must be new/empty")
        work.mkdir(parents=True, exist_ok=True)
        run(args.deps.resolve(), args.android_jar.resolve(), work,
            args.compiled_classes.resolve() if args.compiled_classes else None)
    else:
        with tempfile.TemporaryDirectory(prefix="wekit-panel-bridge-", dir=os.environ.get("HCHAT_TEST_TMP")) as tmp:
            run(args.deps.resolve(), args.android_jar.resolve(), Path(tmp),
                args.compiled_classes.resolve() if args.compiled_classes else None)


if __name__ == "__main__":
    main()
