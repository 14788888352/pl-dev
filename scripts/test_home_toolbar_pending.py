#!/usr/bin/env python3
"""Execute exact production toolbar refresh/lifecycle declarations with real coroutines-test.

The seven complete methods, instance fields/listener, FrameLayout declaration,
native-listener registration and companion constants are copied verbatim. Rendering/Android/profile IO/image-owner
services are explicit fixtures, never coroutine/Job/Delay doubles. An independent
compile uses real Android SDK37 and excludes every Android fixture. Full original
Compose rendering compilation remains test_wekit_panel_original.py's responsibility.

--baseline REF requires a successfully compiled old revision to exit behavior42;
--mutant requires successfully compiled behavioral mutants to exit their own 42.
No Gradle/APK/device, shared dependency-lock change or production write is used.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import urllib.request
from zipfile import ZipFile

import prepare_wekit_panel_regression_deps as dependencies
from test_wekit_panel_original import classpath_file, java_executable, quoted_argument

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT.parent / ".toolchain"
FIX = ROOT / "scripts/fixtures/home_toolbar_pending"
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/items/homesidepanel/original/OriginalHomeSidePanelToolbar.kt"
PROFILE = SOURCE.with_name("HomeSidePanelProfile.kt")
BRIDGE = SOURCE.with_name("HomeSidePanelHostBridge.kt")
MAIN = "t.mma.hooks.items.homesidepanel.original.ChecksKt"
METHODS = ("fun refresh(", "fun setActive(", "private fun syncActive(",
           "private fun onStatusChanged(", "private fun requestProfileIfActive(",
           "private fun refreshAccountIdentity(", "override fun close(")
CASE_COUNT = 27


def check(value: bool, message: str) -> None:
    if not value:
        raise AssertionError(message)


def digest(body: bytes) -> str:
    return hashlib.sha256(body).hexdigest()


def declaration(source: str, needle: str) -> str:
    """Take an entire balanced declaration without rewriting any body characters."""
    start = source.index(needle)
    start = source.rfind("\n", 0, start) + 1
    opening = source.index("{", start)
    depth = 0
    for cursor in range(opening, len(source)):
        if source[cursor] == "{":
            depth += 1
        elif source[cursor] == "}":
            depth -= 1
            if depth == 0:
                return source[start:cursor + 1]
    raise AssertionError("Unclosed production declaration: " + needle)


def closure(source: str, folder: Path) -> Path:
    members = [declaration(source, "val view = FrameLayout(activity).apply {")]
    first = source.index("    private val scope = CoroutineScope(")
    last = source.index("\n    init {", first)
    fields = source[first:last]
    check("private val attachListener" in fields and "private var profileJob: Job? = null" in fields,
          "Production state/listener boundaries changed")
    actual_methods = [needle for needle in METHODS if needle in source]
    members += [fields, *(declaration(source, needle) for needle in actual_methods),
                declaration(source, "private companion object {")]
    native_init = ""
    if "private fun onStatusChanged(" in source:
        original_init = declaration(source, "    init {")
        registration = re.search(r"(?m)^\s*statusSubscription = HomeSidePanelNative8080\.addStatusListener\(::onStatusChanged\)\s*$", original_init)
        # The registration-removal behavioral mutant deliberately uses a harmless
        # owned closer instead; still copy that exact original init line.
        if registration is None:
            registration = re.search(r"(?m)^\s*statusSubscription = AutoCloseable \{\}\s*$", original_init)
        check(registration is not None, "Missing native listener registration within actual production init")
        native_init = "    init {\n" + registration[0] + "\n    }"
    models = PROFILE.read_text(encoding="utf-8")
    models = models[models.index("sealed interface HomeSidePanelStatusUiState"):models.index("/** Account/contact")]
    bridge = BRIDGE.read_text(encoding="utf-8")
    match = re.search(r"data class TextStatus\([\s\S]*?\n\)", bridge)
    check(match is not None, "Missing actual TextStatus model")
    models += match[0] + "\n"
    template = (FIX / "Closure.kt.in").read_text(encoding="utf-8")
    output = folder / "OriginalHomeSidePanelToolbar.kt"
    output.write_text(template.replace("@@MODELS@@", models).replace("@@DECLARATIONS@@", "\n\n".join(members))
                      .replace("@@STATUS_INIT@@", native_init), encoding="utf-8")
    (folder / "production-functions.json").write_text(json.dumps(
        {needle: digest(declaration(source, needle).encode("utf-8")) for needle in actual_methods}, indent=2) + "\n", encoding="utf-8")
    return output


def prepared_test_dependency(output: Path) -> Path:
    lock = json.loads((FIX / "test-dependency.json").read_text(encoding="utf-8"))
    check(lock["schema"] == 1 and lock["filename"] == "kotlinx-coroutines-test-jvm-1.10.2.jar" and
          lock["url"] == "https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-test-jvm/1.10.2/" + lock["filename"],
          "Unexpected fixed coroutine test artifact")
    target = output / lock["filename"]
    if target.is_file():
        body = target.read_bytes()
    else:
        request = urllib.request.Request(lock["url"], headers={"User-Agent": "Hchat-toolbar-pending-regression/1"})
        with urllib.request.urlopen(request, timeout=60) as response:
            body = response.read(lock["size"] + 1)
        check(len(body) == lock["size"] and digest(body) == lock["sha256"], "Coroutines-test download SHA256/size mismatch")
        output.mkdir(parents=True, exist_ok=True)
        target.write_bytes(body)
    check(len(body) == lock["size"] and digest(body) == lock["sha256"], "Coroutines-test cache SHA256/size mismatch")
    with ZipFile(target) as archive:
        archive.getinfo("kotlinx/coroutines/test/TestCoroutineScheduler.class")
        check(archive.testzip() is None, "Coroutines-test ZIP CRC mismatch")
    return target


def sdk_jar(explicit: Path | None) -> Path:
    candidates = [explicit] if explicit else []
    for name in ("WEKIT_PANEL_ANDROID_JAR", "ANDROID_JAR"):
        if os.environ.get(name):
            candidates.append(Path(os.environ[name]))
    for name in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(name):
            candidates.extend(Path(os.environ[name]).glob("platforms/android-37*/android.jar"))
    candidates.extend((TOOLS / "android-sdk/platforms").glob("android-37*/android.jar"))
    for candidate in candidates:
        if candidate and candidate.is_file():
            with ZipFile(candidate) as archive:
                archive.getinfo("android/os/Build$VERSION_CODES_FULL.class")
            properties = dependencies.properties(candidate.with_name("source.properties").read_text(encoding="utf-8"))
            check(properties["AndroidVersion.ApiLevel"].split(".")[0] == "37", "Dedicated toolbar SDK compile requires genuine SDK37")
            return candidate
    raise FileNotFoundError("Set WEKIT_PANEL_ANDROID_JAR/ANDROID_JAR to prepared genuine Android SDK37")


def command_run(command: list[str], folder: Path, label: str, timeout: int = 90) -> subprocess.CompletedProcess:
    with (folder / (label + ".log")).open("w", encoding="utf-8") as log:
        result = subprocess.run(command, cwd=ROOT, timeout=timeout, text=True, encoding="utf-8", errors="replace",
                                stdout=log, stderr=subprocess.STDOUT)
    text = (folder / (label + ".log")).read_text(encoding="utf-8")
    (folder / (label + "-result.json")).write_text(json.dumps(
        {"returncode": result.returncode, "log_sha256": digest(text.encode("utf-8"))}, indent=2) + "\n", encoding="utf-8")
    print(text, end="", flush=True)
    result.stdout = text
    return result


def compile_closure(folder: Path, source: str, deps: Path, records: list[dict], test_jar: Path,
                    android: Path | None = None) -> tuple[Path, list[Path]]:
    folder.mkdir(parents=True)
    production = closure(source, folder)
    files = [production, *(FIX / name for name in ("Ports.kt", "Account.kt", "Logging.kt"))]
    if android is None:
        files += [FIX / name for name in ("AndroidActivity.kt", "AndroidClock.kt", "AndroidView.kt", "AndroidFrame.kt", "Checks.kt")]
    runtime = [classpath_file(deps, record) for record in records if record["role"] != "plugin"]
    needed = {"kotlin-stdlib-2.4.10.jar", "annotations-24.0.1.jar", "kotlinx-coroutines-core-jvm-1.10.2.jar"}
    classpath = [deps / name for name in sorted(needed)]
    if android:
        classpath += [android]
    else:
        classpath += [test_jar]
    classes = folder / "classes"
    arguments = ["-no-stdlib", "-no-reflect", "-jvm-target", "17", "-nowarn", "-module-name", "toolbar_pending_regression",
                 "-classpath", os.pathsep.join(map(str, classpath)), "-d", classes, *files]
    argfile = folder / "compiler.args"
    argfile.write_text("\n".join(map(quoted_argument, arguments)) + "\n", encoding="utf-8")
    result = command_run([java_executable(), "-Dfile.encoding=UTF-8", "-Xmx512m", "-cp", os.pathsep.join(map(str, runtime)),
                          "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], folder, "compile")
    check(result.returncode == 0, f"{folder.name}: compiler exit {result.returncode} is infrastructure failure, never behavior42")
    check((classes / "t/mma/hooks/items/homesidepanel/original/OriginalHomeSidePanelToolbar.class").is_file(), "Production closure bytecode missing")
    print(f"PASS compiled {folder.name}: exact production functions + native init registration; " +
          ("real SDK37, zero Android fixtures" if android else "real coroutines-core/test 1.10.2, explicit Android/UI/IO ports"), flush=True)
    return classes, classpath


def execute(folder: Path, classes: Path, classpath: list[Path], case: str | None = None, marker: str | None = None,
            label: str = "behavior") -> None:
    result = command_run([java_executable(), "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join(map(str, [classes, *classpath])),
                          MAIN, *([case] if case else [])], folder, label, 30)
    if marker:
        check(result.returncode == 42 and f"TOOLBAR_PENDING_BEHAVIOR_42 case={case} marker={marker}" in result.stdout,
              f"{folder.name}: needs compiled dedicated behavior42 marker {marker}, got {result.returncode}")
        print(f"PASS strict compiled rejection {folder.name}: exit42 marker={marker}", flush=True)
    else:
        check(result.returncode == 0 and f"TOOLBAR_PENDING_SUMMARY passed={CASE_COUNT} total={CASE_COUNT}" in result.stdout,
              "Current production closure behavior failed; see behavior.log")


def mutants(source: str) -> list[tuple[str, str, str, str]]:
    variants = [
        ("remove-pending-replay", "while (pendingAttempts++ < PENDING_PROFILE_ATTEMPTS)", "while (pendingAttempts++ < 1)",
         "loading-ready-no-layout", "PENDING_READY_WITHOUT_LAYOUT"),
        ("over-budget", "while (pendingAttempts++ < PENDING_PROFILE_ATTEMPTS)", "while (pendingAttempts++ < (PENDING_PROFILE_ATTEMPTS + 1))",
         "bounded-loading-budget", "PENDING_EXACTLY_24_THROTTLED_ATTEMPTS"),
        ("remove-throttle", "if (wait > 0L) delay(wait)", "if (wait > 0L) Unit",
         "loading-ready-no-layout", "PENDING_FIRST_READ_ONCE"),
        ("remove-pause-cancel", "            profileJob?.cancel()", "            Unit",
         "pause-cancels-throttle", "PAUSE_CANCELS_OWNED_PENDING"),
        ("remove-finally-resume", "if (!disposed && running && (statusRefreshPending || requestGeneration != generation)) requestProfileIfActive()", "Unit",
         "resume-old-finally-owner", "RESUME_OLD_FINALLY_REARMS_NEW_OWNER"),
        ("remove-account-generation", "currentWxId != requestWxId -> { generation++; return@launch }", "currentWxId != requestWxId -> { return@launch }",
         "account-switch-in-flight", "ACCOUNT_SWITCH_REARMS_NEW_IDENTITY"),
        ("remove-native-registration", "statusSubscription = HomeSidePanelNative8080.addStatusListener(::onStatusChanged)", "statusSubscription = AutoCloseable {}",
         "native-late-46s", "NATIVE_46S_EVENT_RECOVERS_NO_LAYOUT"),
        ("remove-native-finally-pending", "(statusRefreshPending || requestGeneration != generation)", "(requestGeneration != generation)",
         "native-event-during-io", "NATIVE_EVENT_FINALLY_CONSUMES_PENDING_ONCE"),
        ("remove-native-unregister", 'cleanup("status-listener") { statusSubscription?.close(); statusSubscription = null }',
         'cleanup("status-listener") { statusSubscription = null }',
         "native-close-queued-event", "NATIVE_CLOSE_UNREGISTERS_AND_DROPS_QUEUED_EVENT"),
    ]
    result = []
    for name, before, after, case, marker in variants:
        check(source.count(before) == 1, "Mutation site changed: " + name)
        result.append((name, source.replace(before, after, 1), case, marker))
    return result


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--deps", type=Path, default=Path(os.environ.get("WEKIT_PANEL_TEST_DEPS", TOOLS / "wekit-panel-regression")))
    parser.add_argument("--test-deps", type=Path, default=Path(os.environ.get("HOME_TOOLBAR_TEST_DEPS", TOOLS / "toolbar-pending670/deps")))
    parser.add_argument("--android-jar", type=Path)
    parser.add_argument("--work-dir", type=Path)
    parser.add_argument("--baseline", help="Compile actual git revision and require delayed-ready behavior42")
    parser.add_argument("--pre-event-source", type=Path, help="Compile retained before-event source; require 46s and 94s event behavior42")
    parser.add_argument("--mutant", action="store_true", help="Compile/run nine strict behavioral negative controls")
    args = parser.parse_args()
    original = SOURCE.read_bytes()
    source = original.decode("utf-8").replace("\r\n", "\n")
    records = dependencies.verify(args.deps)
    test_jar = prepared_test_dependency(args.test_deps)
    android = sdk_jar(args.android_jar)
    temporary = None
    if args.work_dir:
        work = args.work_dir.resolve()
        check(not work.exists() or not any(work.iterdir()), "Use a new/empty evidence work directory")
        work.mkdir(parents=True, exist_ok=True)
    else:
        temporary = tempfile.TemporaryDirectory(prefix="toolbar-pending-", dir=os.environ.get("HCHAT_TEST_TMP"))
        work = Path(temporary.name)
    print(f"TOOLBAR_PENDING_EVIDENCE {work}", flush=True)
    compile_closure(work / "sdk37", source, args.deps, records, test_jar, android)
    baseline_hash = None
    if args.baseline:
        baseline_file = work / "baseline-source.kt"
        with baseline_file.open("wb") as output:
            subprocess.run(["git", "show", args.baseline + ":" + str(SOURCE.relative_to(ROOT)).replace("\\", "/")],
                           cwd=ROOT, stdout=output, check=True, timeout=30)
        baseline = baseline_file.read_text(encoding="utf-8").replace("\r\n", "\n")
        baseline_hash = digest(baseline_file.read_bytes())
        folder = work / "baseline"
        compiled, cp = compile_closure(folder, baseline, args.deps, records, test_jar)
        execute(folder, compiled, cp, "loading-ready-no-layout", "PENDING_READY_WITHOUT_LAYOUT")
    pre_event_hash = None
    if args.pre_event_source:
        pre_event = args.pre_event_source.read_text(encoding="utf-8").replace("\r\n", "\n")
        pre_event_hash = digest(args.pre_event_source.read_bytes())
        folder = work / "pre-native-event"
        compiled, cp = compile_closure(folder, pre_event, args.deps, records, test_jar)
        for late in (46, 94):
            execute(folder, compiled, cp, f"native-late-{late}s", f"NATIVE_{late}S_EVENT_RECOVERS_NO_LAYOUT", f"behavior-{late}s")
    folder = work / "current"
    compiled, cp = compile_closure(folder, source, args.deps, records, test_jar)
    execute(folder, compiled, cp)
    if args.mutant:
        for name, changed, case, marker in mutants(source):
            folder = work / name
            compiled, cp = compile_closure(folder, changed, args.deps, records, test_jar)
            execute(folder, compiled, cp, case, marker)
    check(SOURCE.read_bytes() == original, "Production source changed during run; rerun on frozen source")
    report = {"source_sha256": digest(original), "production_methods": list(METHODS), "cases": CASE_COUNT,
              "sdk": str(android), "sdk_sha256": digest(android.read_bytes()), "baseline": args.baseline,
              "baseline_source_sha256": baseline_hash,
              "pre_event_source_sha256": pre_event_hash,
              "strict_compiled_mutants": 9 if args.mutant else 0,
              "ports": ["Android JVM", "Compose State/UI", "profile/native/contact IO", "native status event", "owner", "image cache/network", "account", "HLog"],
              "real": ["seven complete production functions and fields/listener/constants/native init registration", "kotlinx-coroutines-core/test 1.10.2", "SDK37 compile"]}
    (work / "results.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(f"PASS TOOLBAR_PENDING {CASE_COUNT} behavior cases; SDK37 exact function closure; mutants={report['strict_compiled_mutants']}", flush=True)
    print("SHA256 toolbar", digest(original), flush=True)
    if temporary:
        temporary.cleanup()


if __name__ == "__main__":
    main()
