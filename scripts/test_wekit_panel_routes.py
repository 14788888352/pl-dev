#!/usr/bin/env python3
"""Execute the actual SDK-compiled PageLauncher with explicit Android/PM doubles."""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import subprocess
import tempfile

import test_wekit_panel_original as original

ROOT = original.ROOT
FIXTURES = ROOT / "scripts/fixtures/wekit_panel_routes"
PRODUCTION = original.MAIN / "hooks/items/homesidepanel/HomeSidePanelPageLauncher.kt"
PAGES = (
    "com.tencent.mm.plugin.setting.ui.setting_new.CommonSettingsUI",
    "com.tencent.mm.plugin.setting.ui.setting.SettingsPersonalInfoUI",
    "com.tencent.mm.plugin.setting.ui.setting.SelfQRCodeUI",
    "com.tencent.mm.plugin.setting.ui.setting.ColorfulSelfQRCodeUI",
    "com.tencent.mm.plugin.textstatus.ui.TextStatusDoWhatActivityV2",
    "com.tencent.mm.plugin.textstatus.ui.TextStatusDoWhatActivity",
    "com.tencent.mm.plugin.scanner.ui.BaseScanUI",
)


def execute(command: list[str], log: Path) -> str:
    result = subprocess.run(command, cwd=ROOT, timeout=150, text=True, encoding="utf-8",
                            errors="replace", stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    log.write_text(result.stdout, encoding="utf-8")
    print(result.stdout, end="", flush=True)
    original.check(result.returncode == 0, f"Route command failed; see {log}")
    return result.stdout


def run(deps: Path, android: Path, work: Path, compiled: Path, standalone: bool) -> None:
    records = original.dependencies.verify(deps)
    original.check_android_metadata(deps, android, records)
    original.check((compiled / "t/mma/hooks/items/homesidepanel/HomeSidePanelPageLauncher.class").is_file(),
                   "Missing real SDK-compiled PageLauncher")
    libraries = [original.classpath_file(deps, r) for r in records if r["role"] == "classpath"]
    compiler = [original.classpath_file(deps, r) for r in records if r["role"] != "plugin"]
    java = original.java_executable()
    runtime = [compiled, *libraries, android]
    if standalone:
        # Compile current real source against the genuine SDK, before any JVM doubles.
        sdk_classes = work / "sdk"
        args = ["-no-stdlib", "-no-reflect", "-jvm-target", "17", "-Xfriend-paths=" + str(compiled),
                "-classpath", os.pathsep.join(map(str, runtime)), "-d", sdk_classes, PRODUCTION]
        argfile = work / "sdk.args"
        argfile.write_text("\n".join(map(original.quoted_argument, args)) + "\n", encoding="utf-8")
        execute([java, "-cp", os.pathsep.join(map(str, compiler)),
                 "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], work / "sdk.log")
        runtime.insert(0, sdk_classes)
        print("PASS current real PageLauncher source compiles against actual Android SDK", flush=True)
    overlay = work / "jvm"
    overlay.mkdir()
    dummy = work / "native-dummies"
    dummy.mkdir()
    java_sources = list(FIXTURES.glob("*.java"))
    for page in PAGES:
        package, name = page.rsplit(".", 1)
        path = dummy / (name + ".java")
        path.write_text(f"package {package}; public class {name} {{}}\n", encoding="utf-8")
        java_sources.append(path)
    javac = str(Path(java).with_name("javac.exe" if os.name == "nt" else "javac"))
    java_args = work / "javac.args"
    java_args.write_text("\n".join(map(original.quoted_argument,
                         ["--release", "17", "-d", overlay, *java_sources])) + "\n", encoding="utf-8")
    execute([javac, "@" + str(java_args)], work / "javac.log")
    arguments = work / "routes.args"
    arguments.write_text("\n".join(map(original.quoted_argument,
                         ["-no-stdlib", "-no-reflect", "-jvm-target", "17",
                          "-Xfriend-paths=" + ",".join(map(str, runtime[:2] if standalone else runtime[:1])),
                          "-classpath", os.pathsep.join(map(str, [overlay, *runtime])), "-d", overlay,
                          FIXTURES / "RoutesTest.kt"])) + "\n", encoding="utf-8")
    execute([java, "-cp", os.pathsep.join(map(str, compiler)), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
             "@" + str(arguments)], work / "routes-compiler.log")
    text = execute([java, "-ea", "-cp", os.pathsep.join(map(str, [overlay, *runtime])),
                    "t.mma.hooks.items.homesidepanel.WekitPanelRoutesTest"], work / "routes-tests.log")
    original.check("PASS 17 executable production PageLauncher route cases" in text,
                   "Missing complete actual production route assertions")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--deps", type=Path, default=Path(os.environ.get("WEKIT_PANEL_TEST_DEPS", original.TOOLS / "wekit-panel-regression")))
    parser.add_argument("--android-jar", type=Path, default=Path(os.environ.get("WEKIT_PANEL_ANDROID_JAR", original.TOOLS / "android-sdk/platforms/android-37.0/android.jar")))
    parser.add_argument("--compiled-classes", type=Path, required=True)
    parser.add_argument("--compile-launcher", action="store_true", help="independently SDK-compile latest real launcher before JVM tests")
    parser.add_argument("--work-dir", type=Path)
    args = parser.parse_args()
    if args.work_dir:
        work = args.work_dir.resolve()
        original.check(not work.exists() or not any(work.iterdir()), "Route work directory must be new/empty")
        work.mkdir(parents=True, exist_ok=True)
        run(args.deps.resolve(), args.android_jar.resolve(), work, args.compiled_classes.resolve(), args.compile_launcher)
    else:
        with tempfile.TemporaryDirectory(prefix="wekit-panel-routes-", dir=os.environ.get("HCHAT_TEST_TMP")) as temp:
            run(args.deps.resolve(), args.android_jar.resolve(), Path(temp), args.compiled_classes.resolve(), args.compile_launcher)


if __name__ == "__main__":
    main()
