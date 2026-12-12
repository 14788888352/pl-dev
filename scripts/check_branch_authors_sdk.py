"""Compile complete branch-author production files with real Android/Compose APIs.

Python 3.10+: python scripts/check_branch_authors_sdk.py --offline
Always offline: no Gradle, APK, downloads, hooks or device execution. Every
BranchAuthor*.kt in the production UI package is copied byte-for-byte, including
the Canvas View, model/parser, geometry and complete Compose wrapper. Android,
Canvas, input, org.json, Compose, Miuix and navigation APIs are cached libraries,
never replacement stubs. Only generated BuildConfig and project logging are
explicitly compile-only service boundaries.

The default evidence directory is outside the repository, beside its root, so
fixtures, extracted dependency jars and reports never alter production assets.
This is full-file SDK compilation, not device UI/lifecycle/gesture acceptance.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

sys.dont_write_bytecode = True
import check_mention_selection_sdk as compose_sdk
import check_native_jump_bar_sdk as native_sdk
import check_voice_panel_ui_sdk as sdk

ROOT = Path(__file__).resolve().parents[1]
UI = ROOT / "app/src/main/java/t/mma/ui/miuix"
REQUIRED_SOURCES = ("BranchAuthorsDialog.kt", "BranchAuthorsView.kt", "BranchAuthorLayout.kt",
                    "BranchAuthorCatalog.kt", "BranchAuthorViewport.kt")
EXPECTED_CLASSES = ("BranchAuthorsDialogKt", "BranchAuthorsView", "BranchAuthorLayout",
                    "BranchAuthor", "BranchAuthorCatalog", "BranchAuthorViewport")
ABI_ORIGINS = (
    ROOT / "app/src/main/java/t/mma/utils/HLog.java",
    ROOT / "app/build.gradle.kts",
)

# All methods are compile-only and never execute. No android.*, androidx.*,
# org.json.*, Miuix or production branch-author implementation is stubbed.
STUBS = {
    "ProjectLog.kt": '''package t.mma.utils
object HLog {
    @JvmStatic fun e(message: String) {}
    @JvmStatic fun e(message: String, throwable: Throwable?) {}
}
''',
    "GeneratedBuildConfig.kt": '''package t.mma
object BuildConfig { const val APPLICATION_ID: String = "t.mma" }
''',
}
REAL_APIS = {
    "Android Canvas": "android/graphics/Canvas.class",
    "Android View": "android/view/View.class",
    "Android MotionEvent": "android/view/MotionEvent.class",
    "Android ScaleGestureDetector": "android/view/ScaleGestureDetector.class",
    "Android AssetManager": "android/content/res/AssetManager.class",
    "Android JSONObject": "org/json/JSONObject.class",
    "Android JSONArray": "org/json/JSONArray.class",
    "Compose AndroidView": "androidx/compose/ui/viewinterop/AndroidView_androidKt.class",
    "Compose Dialog": "androidx/compose/ui/window/AndroidDialog_androidKt.class",
    "Compose DialogProperties": "androidx/compose/ui/window/DialogProperties.class",
    "Compose runtime": "androidx/compose/runtime/Composer.class",
    "Miuix theme": "top/yukonga/miuix/kmp/theme/MiuixTheme.class",
    "NavigationEvent Compose": "androidx/navigationevent/compose/NavigationEventHandlerKt.class",
}


def relative(path: Path) -> str:
    return path.relative_to(ROOT).as_posix()


def hashes(paths: list[Path] | tuple[Path, ...]) -> dict[str, str]:
    return {relative(path): sdk.digest(path) for path in paths}


def verify_service_abis() -> None:
    log = ABI_ORIGINS[0].read_text(encoding="utf-8")
    for signature in ("public static void e(String message)",
                      "public static void e(String message, Throwable throwable)"):
        if signature not in log:
            raise ValueError(f"Project logging ABI changed: {signature}")
    build = ABI_ORIGINS[1].read_text(encoding="utf-8")
    if 'applicationId = "t.mma"' not in build:
        raise ValueError("Generated BuildConfig.APPLICATION_ID requires source review")


def verify_real_apis(classpath: list[Path]) -> None:
    names: set[str] = set()
    for path in classpath:
        with zipfile.ZipFile(sdk.native_path(path)) as archive:
            names.update(archive.namelist())
    for label, entry in REAL_APIS.items():
        if entry not in names:
            raise FileNotFoundError(f"Missing real {label} bytecode: {entry}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--report-dir", type=Path, default=ROOT.parent / "branch-authors-sdk")
    parser.add_argument("--offline", action="store_true", default=True, help="Always offline; compatibility flag")
    parser.add_argument("--timeout", type=int, default=180)
    args = parser.parse_args()
    if args.timeout <= 0:
        parser.error("--timeout must be positive")
    report = args.report_dir.resolve()
    if report == ROOT or ROOT in report.parents:
        parser.error("--report-dir must be outside the repository")
    report.mkdir(parents=True, exist_ok=True)
    sources = sorted(UI.glob("BranchAuthor*.kt"))
    before: dict[str, str] = {}
    copied: dict[str, str] = {}
    origins: dict[str, str] = {}
    result = {
        "status": "setup", "exit_code": 2, "compile_only": True,
        "device_tested": False, "device_lifecycle_tested": False,
        "device_gestures_tested": False, "preview_is_device_acceptance": False,
        "offline": True, "network_downloads": False, "gradle_invoked": False,
        "full_production_sources": list(map(relative, sources)),
        "project_collaborator_stubs": list(STUBS), "real_library_apis": REAL_APIS,
        "classpath_separator": os.pathsep, "timeout_seconds": args.timeout,
    }
    code = 2
    try:
        for name in REQUIRED_SOURCES:
            if not (UI / name).is_file():
                raise FileNotFoundError(UI / name)
        before = hashes(sources)
        origins = hashes(ABI_ORIGINS)
        verify_service_abis()
        toolchain = (args.toolchain or sdk.discover_toolchain()).resolve()
        run = Path(tempfile.mkdtemp(prefix="run-", dir=report))
        result["run_dir"] = str(run)
        java, lib, version, plugin, classpath = compose_sdk.dependencies(toolchain, run)
        verify_real_apis(classpath)
        android = classpath[0]
        production = run / "production"
        collaborators = run / "project-collaborator-stubs"
        collaborators.mkdir()
        inputs = []
        for source in sources:
            target = production / source.relative_to(ROOT)
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(source.read_bytes())
            copied[relative(source)] = sdk.digest(target)
            inputs.append(target)
        for name, body in STUBS.items():
            target = collaborators / name
            target.write_text(body, encoding="utf-8")
            inputs.append(target)
        output = run / "classes"
        output.mkdir()
        options = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn",
                   "-Xplugin=" + str(plugin), "-classpath", os.pathsep.join(map(str, classpath)),
                   "-d", str(output), *map(str, inputs)]
        argfile = run / "compiler.args"
        argfile.write_text("\n".join(sdk.arg_quote(value) for value in options) + "\n", encoding="utf-8")
        command = [str(java), "-Xmx768m", "-Dfile.encoding=UTF-8", "-cp", str(lib / "*"),
                   "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)]
        (run / "command.json").write_text(json.dumps(command, indent=2) + "\n", encoding="utf-8")
        result.update({
            "status": "compiling", "toolchain": str(toolchain), "java": str(java),
            "kotlin_version": version, "android_sdk": 36,
            "android_jar": str(android), "android_jar_sha256": sdk.digest(android),
            "compose_plugin": str(plugin), "compose_plugin_sha256": sdk.digest(plugin),
            "classpath_entry_count": len(classpath),
            "classpath_sha256": {str(path): sdk.digest(path) for path in classpath},
            "output": str(output),
        })
        print(f"Kotlin {version}; real Android SDK36; {len(classpath)} real cached classpath entries", flush=True)
        print("Full production targets: " + ", ".join(path.name for path in sources), flush=True)
        code = native_sdk.run_logged(command, run / "compiler.log", args.timeout)
        expected = [f"t/mma/ui/miuix/{name}.class" for name in EXPECTED_CLASSES]
        emitted = [path.relative_to(output).as_posix() for path in output.rglob("*.class")]
        missing = [name for name in expected if name not in emitted]
        if code == 0 and missing:
            code = 2
        result.update({"status": "passed" if code == 0 else "compile_failed",
                       "compiler_exit_code": code, "expected_production_classes": expected,
                       "missing_classes": missing,
                       "emitted_production_classes": sorted(name for name in emitted
                           if name.startswith("t/mma/ui/miuix/BranchAuthor") and name.endswith(".class")),
                       "full_production_compiled": code == 0})
    except subprocess.TimeoutExpired as error:
        result.update({"status": "timeout", "error": str(error), "timed_out": True})
        print(f"SDK CHECK TIMEOUT: {error}", file=sys.stderr)
        code = 2
    except (OSError, ValueError, StopIteration, zipfile.BadZipFile) as error:
        result.update({"status": "setup_error", "error": f"{type(error).__name__}: {error}"})
        print(f"SDK CHECK ERROR: {type(error).__name__}: {error}", file=sys.stderr)
        code = 2
    finally:
        after = {relative(path): sdk.digest(path) if path.is_file() else None for path in sources}
        origin_after = {relative(path): sdk.digest(path) if path.is_file() else None for path in ABI_ORIGINS}
        source_set_unchanged = sources == sorted(UI.glob("BranchAuthor*.kt"))
        unchanged = bool(before) and before == copied == after and source_set_unchanged
        stable_abis = bool(origins) and origins == origin_after
        result.update({"sources_sha256_before": before, "compiled_copy_sha256": copied,
                       "sources_sha256_after": after, "production_sources_unchanged": unchanged,
                       "project_stub_abi_origins_before": origins,
                       "project_stub_abi_origins_after": origin_after, "stub_abi_origins_unchanged": stable_abis})
        if before and (before != after or (copied and before != copied) or origins != origin_after or not source_set_unchanged):
            result.update({"status": "sources_changed", "error": "Inputs changed during check; rerun settled snapshot"})
            code = 2
        result["exit_code"] = code
        (report / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if code == 0:
        print("PASS full unchanged BranchAuthorsDialog/View + all production model/layout files")
        print("PASS real SDK Canvas/input/org.json + Compose AndroidView/Miuix/navigation APIs; project-only service stubs")
        print("BOUNDARY compile-only; no device lifecycle, gestures or visual acceptance claimed")
    print(f"Evidence: {report / 'result.json'}", flush=True)
    return code


if __name__ == "__main__":
    raise SystemExit(main())
