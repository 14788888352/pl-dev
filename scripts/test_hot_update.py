"""Offline JVM behavior tests for the production hot-update feature.

Compiles unmodified production sources with observable Android/Xposed/DexKit
doubles; no Gradle, downloads, APK execution, or private-state assertions.
All generated files and logs stay in ignored build/reports/hot-update-tests.
Use --source-ref 679cb08 for a local Git baseline without changing the worktree.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

from ci.jvm_runtime import java_executable


ROOT = Path(__file__).resolve().parents[1]
TOOLCHAIN = ROOT.parent / ".toolchain"
FIXTURES = ROOT / "scripts/fixtures/hot_update"
REPORTS = ROOT / "build/reports/hot-update-tests"
PRODUCTION = [
    "app/src/main/java/t/mma/hooks/items/hotupdate/DisableHotUpdateFeature.kt",
    "app/src/main/java/t/mma/hooks/items/hotupdate/DisableHotUpdateSettings.kt",
    "app/src/main/java/t/mma/dexkit/DexMethodCache.kt",
]
DEFAULT_CASES = ["enabled", "disabled", "early-contract", "dynamic-off", "late-retry", "early-retry",
                 "submission-lifecycle", "version-gate", "clone-package", "classloaders", "negative-controls",
                 "feature-live", "feature-retry", "feature-lifecycle", "feature-pending-cancel", "feature-unhook-failure",
                 "feature-exhaustion", "callback-errors", "legacy", "legacy-cache",
                 "strict-abi", "module-entry"]
BASELINE_CASES = ["baseline-enabled", "baseline-disabled", "baseline-dynamic-off", "baseline-late-retry"]
CASES = DEFAULT_CASES + BASELINE_CASES
ENTRY = "app/src/main/java/t/mma/ModuleEntry.java"


def method_body(source: str, name: str) -> str:
    """Extract Java bodies while ignoring braces inside comments and literals."""
    cleaned = re.sub(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*.*?\*/',
                     lambda match: " " * len(match[0]) if match[0].startswith(("//", "/*")) else match[0],
                     source, flags=re.S)
    match = re.search(r"(?:public|private|protected)\s+(?:static\s+)?(?:void|boolean)\s+" + re.escape(name)
                      + r"\s*\([^)]*\)(?:\s+throws\s+[^\{]+)?\s*\{", cleaned)
    assert match, f"Missing Java method {name}"
    return braced(cleaned, match.end() - 1)


def braced(source: str, opening: int) -> str:
    depth = 0
    literal = None
    escaped = False
    for index in range(opening, len(source)):
        char = source[index]
        if literal:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == literal:
                literal = None
        elif char in ('"', "'"):
            literal = char
        elif char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return source[opening + 1:index]
    raise AssertionError("Unbalanced Java method")


def entry_contract(source: str) -> None:
    main = method_body(source, "handleLoadPackage")
    assert main.index("isWeChatPackage(lpparam.packageName)") < main.index("installHotUpdateEarlyHook(lpparam)")
    assert main.index("installHotUpdateEarlyHook(lpparam)") < main.index("if (!isMainProcess(lpparam))")
    registration = method_body(source, "installHotUpdateEarlyHook")
    assert '"onBaseContextAttached"' in registration
    before = method_body(registration, "beforeHookedMethod")
    after = method_body(registration, "afterHookedMethod")
    assert 'installHotUpdateForAttach(lpparam, param, "before")' in before
    assert 'installHotUpdateForAttach(lpparam, param, "after")' in after
    attach = method_body(source, "installHotUpdateForAttach")
    assert "TermsGate.INSTANCE.isAccepted(context)" in attach
    assert "DisableHotUpdateFeature.isEnabled(context)" in attach
    early_open = attach.index('{', attach.index('if ("before".equals(stage))'))
    early = braced(attach, early_open)
    assert "DisableHotUpdateFeature.installEarly(context, lpparam.classLoader)" in early
    assert "return;" in early and "DexKit" not in early
    target_start = attach.index("if (DisableHotUpdateFeature.isTargetBuild(context))")
    target_open = attach.index("{", target_start)
    target = braced(attach, target_open)
    assert "resolveTinkerClassLoader(param.thisObject)" in target
    assert "resolveHostClassLoader(context, lpparam)" in target
    assert "DisableHotUpdateFeature.installTarget(context, hostClassLoader)" in target
    assert "return;" in target
    assert not any(value in target for value in ("new Thread", "DexKit", "loadDexKit", "installCached"))
    # The target's synchronous return precedes every legacy native/DexKit action.
    assert attach.index("new Thread") > target_open + len(target)
    assert attach.index("createDexKitBridge") > target_open + len(target)
    assert "isMainProcess" not in attach and "isAppBrandProcess" not in attach


def entry_mutations(source: str) -> str:
    entry_contract(source)
    mutations = {
        "before-phase-lost": source.replace('installHotUpdateForAttach(lpparam, param, "before")',
                                             'installHotUpdateForAttach(lpparam, param, "after")', 1),
        "after-phase-lost": source.replace('installHotUpdateForAttach(lpparam, param, "after");', "", 1),
        "subprocess-wiring-lost": source.replace("installHotUpdateEarlyHook(lpparam);", "", 1),
        "target-uses-legacy": source.replace("DisableHotUpdateFeature.installTarget(context, hostClassLoader)",
                                             "DisableHotUpdateFeature.install(context, hostClassLoader, null)", 1),
        "target-creates-dexkit": source.replace("DisableHotUpdateFeature.installTarget(context, hostClassLoader);",
                                                "createDexKitBridge(hostClassLoader, null);\nDisableHotUpdateFeature.installTarget(context, hostClassLoader);", 1),
        "target-falls-through": re.sub(r"(DisableHotUpdateFeature\.installTarget\(context, hostClassLoader\);)\s*return;",
                                        r"\1", source, count=1),
    }
    for name, changed in mutations.items():
        assert changed != source, f"Mutation {name} did not touch production wiring"
        try:
            entry_contract(changed)
        except (AssertionError, ValueError):
            continue
        raise AssertionError(f"ModuleEntry contract accepted mutation {name}")
    return "PASS ModuleEntry source wiring: before/after, all-process attach, synchronous exact target, legacy fallback; " + str(len(mutations)) + " mutants rejected\n"


def compile_variants(java: str, classes: Path, stdlib: Path, output: Path) -> Path:
    """Compile same-name malformed host ABIs, never altered production logic."""
    javac = Path(java).with_name("javac.exe" if os.name == "nt" else "javac")
    if not javac.is_file():
        found = shutil.which("javac")
        if not found:
            raise FileNotFoundError("Offline javac is required for exact-ABI negative controls")
        javac = Path(found)
    root = output / "abi-variants"
    variants = {
        "submit-return": ("f56/b.java", "package f56; public class b { public boolean b(String p, String m) { return true; } }"),
        "submit-boxed": ("f56/b.java", "package f56; public class b { public Integer b(String p, String m) { return 0; } }"),
        "submit-static": ("f56/b.java", "package f56; public class b { public static int b(String p, String m) { return 0; } }"),
        "submit-parameter": ("f56/b.java", "package f56; public class b { public int b(String p) { return 0; } }"),
        "submit-private": ("f56/b.java", "package f56; public class b { private int b(String p, String m) { return 0; } }"),
        "loader-return": ("com/tencent/tinker/loader/TinkerLoader.java", "package com.tencent.tinker.loader; public class TinkerLoader { private boolean tryLoadPatchFilesInternal(com.tencent.tinker.loader.app.TinkerApplication a, android.content.Intent i, com.tencent.tinker.loader.shareutil.Guard[] g) { return true; } }"),
        "loader-static": ("com/tencent/tinker/loader/TinkerLoader.java", "package com.tencent.tinker.loader; public class TinkerLoader { private static void tryLoadPatchFilesInternal(com.tencent.tinker.loader.app.TinkerApplication a, android.content.Intent i, com.tencent.tinker.loader.shareutil.Guard[] g) {} }"),
        "loader-parameter": ("com/tencent/tinker/loader/TinkerLoader.java", "package com.tencent.tinker.loader; public class TinkerLoader { private void tryLoadPatchFilesInternal(com.tencent.tinker.loader.app.TinkerApplication a, android.content.Intent i, com.tencent.tinker.loader.shareutil.Guard g) {} }"),
        "loader-public": ("com/tencent/tinker/loader/TinkerLoader.java", "package com.tencent.tinker.loader; public class TinkerLoader { public void tryLoadPatchFilesInternal(com.tencent.tinker.loader.app.TinkerApplication a, android.content.Intent i, com.tencent.tinker.loader.shareutil.Guard[] g) {} }"),
        "setter-instance": ("com/tencent/tinker/loader/shareutil/ShareIntentUtil.java", "package com.tencent.tinker.loader.shareutil; public class ShareIntentUtil { public void setIntentReturnCode(android.content.Intent i, int c) { i.putExtra(\"intent_return_code\", c); } }"),
        "setter-return": ("com/tencent/tinker/loader/shareutil/ShareIntentUtil.java", "package com.tencent.tinker.loader.shareutil; public class ShareIntentUtil { public static int setIntentReturnCode(android.content.Intent i, int c) { i.putExtra(\"intent_return_code\", c); return c; } }"),
    }
    logs = []
    for name, (relative, source) in variants.items():
        base = root / name
        destination = base / "src" / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_text(source, encoding="utf-8")
        target = base / "classes"
        target.mkdir(parents=True, exist_ok=True)
        result = subprocess.run([str(javac), "-encoding", "UTF-8", "-cp", os.pathsep.join([str(classes), str(stdlib)]),
                                 "-d", str(target), str(destination)], capture_output=True, text=True,
                                encoding="utf-8", timeout=30)
        logs.append(name + "\n" + result.stdout + result.stderr)
        if result.returncode:
            raise RuntimeError("ABI fixture javac failed:\n" + logs[-1])
    (output / "abi-variants.log").write_text("\n".join(logs), encoding="utf-8")
    return root


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-ref", help="compile these production files from a local Git ref")
    parser.add_argument("--cases", nargs="+", choices=CASES, default=DEFAULT_CASES)
    parser.add_argument("--report-name", default="current", help="isolated report directory name")
    args = parser.parse_args()
    if Path(args.report_name).name != args.report_name or args.report_name in (".", ".."):
        parser.error("--report-name must be one directory name")

    libraries = Path(os.environ.get("KOTLIN_LIB_DIR", TOOLCHAIN / "folded-kotlin"))
    java = java_executable(TOOLCHAIN)
    stdlib = next(libraries.glob("kotlin-stdlib-[0-9]*.jar"), None)
    if stdlib is None:
        raise RuntimeError(f"Missing offline Kotlin compiler libraries: {libraries}")
    output = REPORTS / args.report_name
    output.mkdir(parents=True, exist_ok=True)
    # A fresh unique classes directory prevents stale .class files from passing.
    classes = Path(tempfile.mkdtemp(prefix="classes-", dir=output))
    fixtures = sorted(FIXTURES.glob("*.kt"))
    if not fixtures:
        raise RuntimeError("Missing hot-update Kotlin fixtures")
    production = []
    for relative in PRODUCTION:
        destination = output / "production" / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        if args.source_ref:
            data = subprocess.run(["git", "show", f"{args.source_ref}:{relative}"], cwd=ROOT,
                                  capture_output=True, check=True, timeout=15).stdout
        else:
            data = (ROOT / relative).read_bytes()
        destination.write_bytes(data)
        production.append(destination)
    if args.source_ref:
        entry_source = subprocess.run(["git", "show", f"{args.source_ref}:{ENTRY}"], cwd=ROOT,
                                      capture_output=True, check=True, timeout=15).stdout
    else:
        entry_source = (ROOT / ENTRY).read_bytes()
    (output / "ModuleEntry.java").write_bytes(entry_source)
    inputs = {str(p.relative_to(ROOT)): sha256(p) for p in fixtures}
    inputs.update({relative: sha256(path) for relative, path in zip(PRODUCTION, production)})
    inputs[ENTRY] = hashlib.sha256(entry_source).hexdigest()
    metadata = {"source_ref": args.source_ref or "worktree", "java": str(java),
                "kotlin_libraries": str(libraries), "sources_sha256": inputs,
                "cases": args.cases}
    (output / "inputs.json").write_text(json.dumps(metadata, indent=2), encoding="utf-8")
    utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
    arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn",
                 "-classpath", str(stdlib), "-d", str(classes), *map(str, fixtures + production)]
    argfile = output / "compile.args"
    argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"'
                                  for arg in arguments), encoding="utf-8")
    compile_result = subprocess.run([str(java), *utf8, "-Xmx384m", "-cp", str(libraries / "*"),
                                     "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)],
                                    cwd=ROOT, capture_output=True, text=True, encoding="utf-8", timeout=100)
    (output / "compile.log").write_text(compile_result.stdout + compile_result.stderr, encoding="utf-8")
    if compile_result.returncode:
        print(compile_result.stdout + compile_result.stderr)
        return compile_result.returncode
    variants = compile_variants(java, classes, stdlib, output) if "strict-abi" in args.cases else output
    suite = ET.Element("testsuite", name="production-hot-update", tests=str(len(args.cases)))
    failures = 0
    for case in args.cases:
        if case == "module-entry":
            try:
                log = entry_mutations(entry_source.decode("utf-8"))
                returncode = 0
            except (AssertionError, ValueError) as error:
                log = "FAIL ModuleEntry source wiring: " + str(error) + "\n"
                returncode = 1
        else:
            result = subprocess.run([str(java), *utf8, "-cp", os.pathsep.join([str(classes), str(stdlib)]),
                                     "t.mma.hooks.items.hotupdate.MainKt", case, str(variants)], cwd=ROOT,
                                    capture_output=True, text=True, encoding="utf-8", timeout=30)
            log = result.stdout + result.stderr
            returncode = result.returncode
        (output / f"{case}.log").write_text(log, encoding="utf-8")
        item = ET.SubElement(suite, "testcase", name=case, classname="production.DisableHotUpdateFeature")
        ET.SubElement(item, "system-out").text = log
        if returncode:
            failures += 1
            ET.SubElement(item, "failure", message=f"exit {returncode}").text = log
        print(f"{'FAIL' if returncode else 'PASS'} {case}")
        print(log.rstrip())
    suite.set("failures", str(failures))
    ET.indent(suite)
    ET.ElementTree(suite).write(output / "junit.xml", encoding="utf-8", xml_declaration=True)
    # Detect fixture edits during a run; production is compiled from the recorded snapshot.
    assert all(sha256(p) == inputs[str(p.relative_to(ROOT))] for p in fixtures), "Fixture changed; rerun"
    print(f"RESULT {len(args.cases) - failures}/{len(args.cases)} passed; reports={output}")
    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
