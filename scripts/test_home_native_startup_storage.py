#!/usr/bin/env python3
"""Compile real Native/DexMethodCache/HchatStorage/Wallet/Kava; check startup before installers.

Uses the existing SHA-256-locked K2 dependency cache, genuine SDK37 compilation,
and fresh JVMs with explicit Android/FastKV/scheduler/Xposed/host compile ports.
No Gradle, Git, network, device, fabricated WeChat ABI, or replacement prefs layer.
--mutants also compiles three precise negative controls; only behavioral exit 42
with HOME_NATIVE_STARTUP_ASSERT42 counts as a rejected mutant.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

import test_wekit_panel_original as suite

ROOT = Path(__file__).resolve().parents[1]
FIX = ROOT / "scripts/fixtures/home_native_startup_storage"
JAVA = Path("app/src/main/java")
PANEL = JAVA / "t/mma/hooks/items/homesidepanel/original"
NATIVE = PANEL / "HomeSidePanelNative8080.kt"
CACHE = JAVA / "t/mma/dexkit/DexMethodCache.kt"
STORAGE = JAVA / "t/mma/preferences/HchatStorage.kt"
ASSERTION = "HOME_NATIVE_STARTUP_ASSERT42"
NATIVE_STORE = "Hchat_home_side_panel_native_8080_v1"
PLAIN_RUNTIME = "Hchat_startup_contract_plain"
MUTATIONS = {
    "bad-native-name": (NATIVE, 'DexMethodCache.prefs(host, "' + NATIVE_STORE + '")',
                        'DexMethodCache.prefs(host, "home_side_panel_native_8080_v1")', "startup"),
    "drop-runtime-registration": (CACHE, "return HchatStorage.runtimePreferences(context, name)",
                                  "return HchatStorage.preferences(context, name)", "startup"),
    "weaken-runtime-name-gate": (STORAGE, 'require(validBackupName(name)) { "Invalid runtime store name" }',
                                 'require(name.isNotBlank()) { "Invalid runtime store name" }', "storage"),
}


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def declaration(path: Path, start: str, end: str) -> str:
    """Retain exact current production model declarations, without unrelated UI dependencies."""
    text = path.read_text(encoding="utf-8-sig")
    assert text.count(start) == 1, "Production declaration changed: " + str(path)
    first = text.index(start)
    last = text.index(end, first) + len(end)
    return text[first:last].rstrip() + "\n"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-root", type=Path, default=ROOT,
                        help="Source overlay: present files override current tree; missing files use current tree. "
                             "Allows an isolated baseline Native single-source snapshot, with no Git dependency.")
    parser.add_argument("--deps", type=Path)
    parser.add_argument("--android-jar", type=Path)
    parser.add_argument("--work", type=Path, help="Keep generated inputs, classes, data, logs and evidence here")
    parser.add_argument("--mutants", action="store_true", help="Run normal cases plus three compiled negative controls")
    args = parser.parse_args()
    chain = ROOT.parent / ".toolchain"
    deps = args.deps or Path(os.environ.get("WEKIT_PANEL_TEST_DEPS", str(chain / "wekit-panel-regression")))
    records = suite.dependencies.verify(deps)  # Read-only; never downloads or repairs cached dependencies.
    java = Path(suite.java_executable())
    javac = java.with_name("javac.exe" if os.name == "nt" else "javac")
    assert java.is_file() and javac.is_file(), "Supply a JDK with java and javac"
    android = args.android_jar or Path(os.environ.get("WEKIT_PANEL_ANDROID_JAR") or os.environ.get("ANDROID_JAR")
                                     or str(chain / "android-sdk/platforms/android-37.0/android.jar"))
    assert android.is_file(), "Supply genuine Android SDK37 android.jar"
    properties = suite.dependencies.properties(android.with_name("source.properties").read_text(encoding="utf-8"))
    assert properties.get("Pkg.Desc", "").startswith("Android SDK Platform")
    assert properties.get("AndroidVersion.ApiLevel", "").split(".")[0] == "37", "This focused compile requires genuine SDK37"
    with zipfile.ZipFile(android) as archive:
        assert "android/os/Build$VERSION_CODES_FULL.class" in archive.namelist()
    compiler = [suite.classpath_file(deps, record) for record in records if record["role"] != "plugin"]
    libraries = [path for path in compiler if any(token in path.name for token in
                 ("kavaref", "dexkit", "flatbuffers", "stdlib", "reflect", "coroutines-core", "annotations"))]
    assert sum("kavaref" in path.name for path in libraries) >= 2
    assert any("dexkit" in path.name for path in libraries)
    source_root = args.source_root.resolve()
    assert source_root.is_dir(), "Source overlay is missing: " + str(source_root)

    def source(relative: Path) -> Path:
        candidate = source_root / relative
        return candidate if candidate.is_file() else ROOT / relative

    relative_sources = [NATIVE, CACHE, STORAGE, PANEL / "HomeSidePanelWallet.kt",
                        JAVA / "t/mma/preferences/ConversationGroupingExclusion.kt",
                        JAVA / "t/mma/utils/KavaReflector.kt"]
    compat = JAVA / "t/mma/compat/kavaref"
    relative_sources += sorted({path.relative_to(ROOT) for path in (ROOT / compat).rglob("*.kt")} |
                               {path.relative_to(source_root) for path in (source_root / compat).rglob("*.kt")})
    model_sources = [PANEL / "HomeSidePanelHostBridge.kt", PANEL / "HomeSidePanelProfile.kt",
                     PANEL / "HomeSidePanelResources.kt"]
    selected = {relative: source(relative) for relative in [*relative_sources, *model_sources]}
    hashes = {str(relative): {"path": str(path.resolve()), "sha256": digest(path)}
              for relative, path in selected.items()}
    fixture_paths = sorted(path for path in FIX.rglob("*") if path.suffix in (".kt", ".java"))
    assert fixture_paths and all(path.name.lower() != "prefs.kt" for path in fixture_paths)
    fixture_hashes = {str(path.relative_to(FIX)): digest(path) for path in fixture_paths}

    def execute(folder: Path) -> None:
        folder.mkdir(parents=True, exist_ok=True)
        evidence = {
            "source_overlay": str(source_root), "production": hashes, "fixtures_sha256": fixture_hashes,
            "sdk37": {"path": str(android.resolve()), "sha256": digest(android), "properties": properties},
            "boundaries": ["Android execution (SDK37 is real for compilation)",
                           "FastKV backend: in-memory values and sentinel .kva, NOT FastKV binary IO",
                           "scheduler: records/owns queued installers; no installer is executed",
                           "Xposed: compile/recording boundary; no ART hooks",
                           "FeatureContext/WeChatApis/WeChatVersionApi/HLog: explicit host compile ports"],
            "native_wechat_abi_fixtures": [], "gradle_invoked": False, "network_used": False,
            "git_invoked": False, "runs": [], "result": "running",
        }

        def run(command: list[object], label: str, log: Path) -> subprocess.CompletedProcess:
            print("RUN " + label, flush=True)
            result = subprocess.run(list(map(str, command)), stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                    encoding="utf-8", errors="replace", timeout=120)
            log.write_text(result.stdout, encoding="utf-8")
            if result.stdout:
                print(result.stdout, end="" if result.stdout.endswith("\n") else "\n", flush=True)
            evidence["runs"].append({"label": label, "exit": result.returncode, "log": str(log.resolve())})
            return result

        def require_compile(result: subprocess.CompletedProcess, label: str) -> None:
            # Compile failures are infrastructure failures, never HOME_NATIVE_STARTUP_ASSERT42.
            if result.returncode:
                raise RuntimeError(label + " compilation failed (not a behavioral red test): " + str(result.returncode))

        try:
            inputs = folder / "inputs"
            inputs.mkdir()
            generated = {}
            for path in fixture_paths:
                copied = inputs / path.relative_to(FIX)
                copied.parent.mkdir(parents=True, exist_ok=True)
                copied.write_bytes(path.read_bytes())
                generated[path.relative_to(FIX).as_posix()] = copied
            model_parts = [declaration(selected[model_sources[0]], "data class TextStatus(", "\n)"),
                           declaration(selected[model_sources[1]], "sealed interface HomeSidePanelStatusUiState {", "\n}"),
                           declaration(selected[model_sources[2]], "object WeLogger {", "\n}")]
            models = inputs / "ProductionModelDeclarations.kt"
            models.write_text("package t.mma.hooks.items.homesidepanel.original\nimport t.mma.utils.HLog\n\n" +
                              "\n".join(model_parts), encoding="utf-8")
            evidence["exact_model_declarations_sha256"] = [hashlib.sha256(part.encode()).hexdigest() for part in model_parts]
            stubs = folder / "android-execution-classes"
            stubs.mkdir()
            java_inputs = [path for name, path in generated.items() if name.endswith(".java")]
            result = run([javac, "--release", "17", "-encoding", "UTF-8", "-d", stubs, *java_inputs],
                         "Android JVM execution boundary", folder / "android-execution-javac.log")
            require_compile(result, "Android execution boundary")
            common = [path for name, path in generated.items() if name.startswith("ports/")]
            android_execution = [path for name, path in generated.items()
                                 if name.startswith("android/") and name.endswith(".kt")]
            checks = generated["Checks.kt"]

            def variant(label: str, mutation: str | None = None) -> None:
                variant_dir = folder / label
                variant_dir.mkdir()
                production = {relative: selected[relative] for relative in relative_sources}
                if mutation:
                    relative, old, new, _ = MUTATIONS[mutation]
                    text = production[relative].read_text(encoding="utf-8-sig")
                    assert text.count(old) == 1, "Precise compiled mutation site changed: " + mutation
                    mutated = variant_dir / relative.name
                    mutated.write_text(text.replace(old, new), encoding="utf-8")
                    production[relative] = mutated
                    evidence.setdefault("mutations", {})[mutation] = {
                        "source": str(relative), "old": old, "new": new, "sha256": digest(mutated)}
                for phase in (("sdk37", "jvm") if mutation is None else ("jvm",)):
                    output = variant_dir / phase
                    output.mkdir()
                    platform = [android] if phase == "sdk37" else [stubs]
                    extra = [] if phase == "sdk37" else [*android_execution, checks]
                    arguments = ["-no-stdlib", "-no-reflect", "-jvm-target", "17", "-nowarn", "-classpath",
                                 os.pathsep.join(map(str, [*libraries, *platform])), "-d", output,
                                 *production.values(), models, *common, *extra]
                    argfile = variant_dir / (phase + ".args")
                    argfile.write_text("\n".join(map(suite.quoted_argument, arguments)) + "\n", encoding="utf-8")
                    result = run([java, "-Dfile.encoding=UTF-8", "-Xmx640m", "-cp", os.pathsep.join(map(str, compiler)),
                                  "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)],
                                 label + " real Native/Cache/Storage/Wallet/Kava " + phase, variant_dir / (phase + "-compile.log"))
                    require_compile(result, label + " " + phase)
                    required = ["t/mma/hooks/items/homesidepanel/original/HomeSidePanelNative8080.class",
                                "t/mma/hooks/items/homesidepanel/original/HomeSidePanelWalletBalanceSource.class",
                                "t/mma/dexkit/DexMethodCache.class", "t/mma/preferences/HchatStorage.class",
                                "t/mma/preferences/ConversationGroupingExclusion.class", "t/mma/utils/KavaReflector.class"]
                    assert all((output / name).is_file() for name in required), "Missing real emitted production classes"
                    if phase == "sdk37":
                        print("PASS genuine Android SDK37 compile of real Native/Cache/Storage/Wallet/Kava", flush=True)
                        continue
                    data = variant_dir / "data"
                    data.mkdir()
                    scenarios = [(MUTATIONS[mutation][3], data / MUTATIONS[mutation][3], None)] if mutation else [
                        ("startup", data / "startup", None), ("storage", data / "storage", None),
                        ("marker-restart", data / "startup", NATIVE_STORE),
                        ("marker-restart", data / "storage", PLAIN_RUNTIME)]
                    for index, (case, directory, store) in enumerate(scenarios):
                        command = [java, "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, [output, stubs, *libraries])),
                                   "test.ChecksKt", case, directory]
                        if store:
                            command.append(store)
                        result = run(command, label + " " + case,
                                     variant_dir / (str(index) + "-" + case + ".log"))
                        if mutation:
                            assert result.returncode == 42 and ASSERTION in result.stdout, (
                                "Compiled mutant must fail a behavior assertion with exit 42, not compilation or linkage: " + mutation)
                            print("PASS compiled mutant rejected by " + ASSERTION + ": " + mutation, flush=True)
                        elif result.returncode:
                            if result.returncode == 42 and ASSERTION in result.stdout:
                                raise SystemExit(42)
                            raise RuntimeError("Unexpected JVM failure (not a behavioral red test): " + str(result.returncode))

            variant("normal")
            if args.mutants:
                for name in MUTATIONS:
                    variant("mutant-" + name, name)
            evidence["result"] = "pass"
            print("PASS real storage startup contract; fresh JVM marker persistence; " +
                  ("3 compiled negative controls" if args.mutants else "normal behavior"), flush=True)
        except BaseException as error:
            evidence["result"] = "behavior42" if isinstance(error, SystemExit) and error.code == 42 else "failure"
            evidence["error"] = str(error)
            raise
        finally:
            assert hashes == {str(relative): {"path": str(path.resolve()), "sha256": digest(path)}
                              for relative, path in selected.items()}, "Production input changed during regression"
            assert fixture_hashes == {str(path.relative_to(FIX)): digest(path) for path in fixture_paths}
            manifest = folder / "evidence.json"
            manifest.write_text(json.dumps(evidence, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
            print("EVIDENCE " + str(manifest.resolve()), flush=True)

    if args.work:
        destination = args.work.resolve()
        destination.mkdir(parents=True, exist_ok=True)
        assert not any(destination.iterdir()), "--work must be empty to avoid stale compiled classes: " + str(destination)
        execute(destination)
    else:
        temporary_root = chain / "native-startup-tests671"
        temporary_root.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix="home-native-startup-", dir=temporary_root) as temporary:
            execute(Path(temporary))


if __name__ == "__main__":
    main()
