#!/usr/bin/env python3
"""Executable contracts for the settings open-failure boundary.

The runner extracts the real ``closePage`` and ``reportOpenFailure`` bodies from
the production Miuix shell, compiles those bodies with K2/JVM against explicit
Android doubles, and executes the cleanup, stage, Throwable and Toast contracts.
It also compiles the same extracted report/cleanup class against the real API 36
and API 37 android.jar files with only project ports (no fake Android SDK).

``--mutant`` removes the Toast block from the temporary extracted source.  The
compiled JVM harness must reject that mutation with the dedicated exit code 42.
No Gradle, APK, dependency download, or production-file write is performed.
"""
from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import tempfile

from check_folded_header_sdk import compile_kotlin, toolchain


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/ui/miuix/MiuixSettingsPage.kt"
FIXTURES = ROOT / "scripts/fixtures/settings_open_failure"


def _function_block(text: str, marker: str) -> str:
    """Return one real Kotlin function declaration by balanced braces."""
    start = text.index(marker)
    opening = text.index("{", start)
    depth = 0
    in_string = False
    in_char = False
    line_comment = False
    block_comment = False
    escaped = False
    index = opening
    while index < len(text):
        char = text[index]
        next_char = text[index + 1] if index + 1 < len(text) else ""
        if line_comment:
            if char == "\n":
                line_comment = False
        elif block_comment:
            if char == "*" and next_char == "/":
                block_comment = False
                index += 1
        elif in_string:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == '"':
                in_string = False
        elif in_char:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == "'":
                in_char = False
        else:
            if char == "/" and next_char == "/":
                line_comment = True
                index += 1
            elif char == "/" and next_char == "*":
                block_comment = True
                index += 1
            elif char == '"':
                in_string = True
            elif char == "'":
                in_char = True
            elif char == "{":
                depth += 1
            elif char == "}":
                depth -= 1
                if depth == 0:
                    return text[start:index + 1]
        index += 1
    raise AssertionError(f"Unclosed Kotlin function: {marker}")


def production_blocks() -> dict[str, str]:
    text = SOURCE.read_text(encoding="utf-8")
    close = _function_block(text, "        fun closePage() {")
    report = _function_block(text, "        fun reportOpenFailure(stage: String, throwable: Throwable) {")
    show_start = text.index("    private fun show(context: Context, initialPage: DetailPage?, floatingAgent: Boolean) {")
    show = text[show_start:text.index("\n    private fun findExistingPage", show_start)]
    return {"source": text, "close": close, "report": report, "show": show}


def source_contracts(blocks: dict[str, str]) -> None:
    source = blocks["source"]
    close = blocks["close"]
    report = blocks["report"]
    show = blocks["show"]

    for needle in (
        "runCatching { closePage() }.onFailure { cleanup ->",
        "if (cleanup !== throwable) throwable.addSuppressed(cleanup)",
        "HLog.e(\"[Hchat:MiuixSettings] 清理打开失败页面失败\", cleanup)",
        "HLog.e(\"[Hchat:MiuixSettings] 打开设置失败，阶段=$stage\", throwable)",
        '"Hchat 设置打开失败（$stage/${throwable.javaClass.simpleName}）"',
        "HLog.e(\"[Hchat:MiuixSettings] 显示打开失败提示失败\", it)",
    ):
        assert needle in report, f"reportOpenFailure contract missing: {needle}"
    for needle in (
        "closed = true",
        "disposeComposition()",
        "decor.removeView(page)",
        "owner.destroy()",
    ):
        assert needle in close, f"closePage cleanup contract missing: {needle}"

    positions = {
        "owner_install": show.index("owner.install(page)"),
        "owner_attach": show.index("owner.attach()"),
        "resource_stage": show.index('openingStage = "资源"'),
        "resource_factory": show.index("settingsComposeViewContext(activity)"),
        "compose_stage": show.index('openingStage = "ComposeView"'),
        "compose_ctor": show.index("ComposeView(viewContext)"),
        "first_catch": show.index("reportOpenFailure(openingStage, throwable)"),
        "composition_ops": show.index("composeView.createComposition()"),
        "second_report": show.index('reportOpenFailure("Composition", throwable)'),
    }
    assert positions["owner_install"] < positions["owner_attach"] < positions["first_catch"]
    assert positions["owner_attach"] < positions["resource_stage"] < positions["resource_factory"]
    assert positions["resource_factory"] < positions["compose_stage"] < positions["compose_ctor"]
    assert positions["compose_ctor"] < positions["first_catch"]
    assert positions["composition_ops"] < positions["second_report"]
    first_try = show.index("val composeView = try {")
    first_catch = show.index("} catch (throwable: Throwable) {", first_try)
    assert first_try < positions["owner_install"] < first_catch, "owner attach escaped first opening try"
    assert "LocalContext provides activity" in show
    assert "LocalResources provides moduleResources" in show
    assert re.search(r'var openingStage = "Owner"', show), "missing fixed Owner stage"
    print("PASS source contracts: four opening stages, owner in try, Composition catch, cleanup and Toast isolation")


def _mutate_report(report: str) -> str:
    start = report.index("            runCatching {\n                Toast.makeText(")
    end_marker = "            }.onFailure {\n                HLog.e(\"[Hchat:MiuixSettings] 显示打开失败提示失败\", it)\n            }"
    end = report.index(end_marker, start) + len(end_marker)
    return report[:start] + "            // MUTANT: Toast feedback removed\n" + report[end:]


def production_source(blocks: dict[str, str], mutant: bool = False) -> str:
    report = _mutate_report(blocks["report"]) if mutant else blocks["report"]
    return """package t.mma.ui.miuix

import android.app.Activity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.ui.platform.ComposeView
import de.robv.android.xposed.XC_MethodHook
import t.mma.utils.HLog

class SettingsOpenFailureProbe(
    val activity: Activity,
    val decor: ViewGroup,
    val page: FrameLayout,
    val owner: EmbeddedComposeOwner,
    val hostTag: SettingsPageHostTag = SettingsPageHostTag(),
    val settingsBackHandlers: SettingsBackHandlerRegistry = SettingsBackHandlerRegistry(),
    val activityBackHooks: ArrayList<XC_MethodHook.Unhook> = arrayListOf(),
) {
    var closed = false
    var agentExitHandler: (() -> Unit)? = null

    fun unhookActivityBack() {
        activityBackHooks.clear()
    }

""" + "\n" + blocks["close"] + "\n" + report + "\n" + """
    fun openFailure(stage: String, error: Throwable) = reportOpenFailure(stage, error)
}
"""


def _fixture_sources(folder: Path, blocks: dict[str, str], mutant: bool) -> list[Path]:
    sources: list[Path] = []
    for fixture in sorted(FIXTURES.glob("*.kt")):
        target = folder / fixture.name
        target.write_bytes(fixture.read_bytes())
        sources.append(target)
    production = folder / "Production.kt"
    production.write_text(production_source(blocks, mutant), encoding="utf-8")
    sources.append(production)
    return sources


def _run(command: list[str], *, timeout: int, cwd: Path, expected: int = 0) -> str:
    result = subprocess.run(command, cwd=cwd, timeout=timeout, text=True,
                            encoding="utf-8", errors="replace",
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if result.stdout:
        print(result.stdout, end="", flush=True)
    assert result.returncode == expected, f"command exit {result.returncode}, expected {expected}: {' '.join(command)}"
    return result.stdout


def _jvm_run(folder: Path, blocks: dict[str, str], mutant: bool) -> None:
    folder.mkdir(parents=True, exist_ok=True)
    java, stdlib, output = compile_kotlin(folder, _fixture_sources(folder, blocks, mutant))
    command = [java, "-ea", "-cp", os.pathsep.join((str(output), str(stdlib))),
               "t.mma.ui.miuix.HarnessKt"]
    expected = 42 if mutant else 0
    output_text = _run(command, timeout=45, cwd=folder, expected=expected)
    if mutant:
        assert "MUTANT_REJECTED_TOAST" in output_text, "exit42 lacked dedicated Toast-removal marker"
        print("PASS compiled Toast-removal mutant rejected with dedicated exit42")
    else:
        print("PASS K2/JVM report/cleanup execution: stages, Throwable identity, suppression, Toast isolation and no overlay")


def _sdk_jars() -> dict[str, Path]:
    explicit = os.environ.get("WEKIT_PANEL_ANDROID_JAR") or os.environ.get("ANDROID_JAR")
    if explicit:
        path = Path(explicit)
        if not path.is_file():
            raise FileNotFoundError(f"Explicit Android jar missing: {path}")
        # An explicit single jar is valid for one SDK compile; discovery still
        # attempts both installed platforms when no explicit override is given.
        return {path.parent.name: path}
    candidates: list[Path] = []
    for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        value = os.environ.get(key)
        if value:
            root = Path(value)
            candidates.extend(root.glob("platforms/*/android.jar"))
    candidates.extend((ROOT.parent / ".toolchain/android-sdk/platforms").glob("*/android.jar"))
    found: dict[str, Path] = {}
    for path in candidates:
        if not path.is_file():
            continue
        if path.parent.name in {"android-36", "android-37.0"}:
            found[path.parent.name] = path
    if not found:
        raise FileNotFoundError("No installed Android API 36/37 android.jar; no download performed")
    return found


def _sdk_compile(folder: Path, blocks: dict[str, str], mutant: bool = False) -> None:
    # Real platform compile uses the same extracted production class and only
    # project ports.  Android API classes are supplied by android.jar itself.
    for label, sdk in _sdk_jars().items():
        target = folder / f"sdk-{label}"
        target.mkdir()
        ports = []
        for name in ("XposedPort.kt", "HLogPort.kt", "OwnerPort.kt", "ComposeViewPort.kt"):
            path = target / name
            path.write_bytes((FIXTURES / name).read_bytes())
            ports.append(path)
        production = target / "Production.kt"
        production.write_text(production_source(blocks, mutant), encoding="utf-8")
        java, stdlib, output = compile_kotlin(target, [*ports, production], [sdk])
        assert output.is_dir()
        print(f"PASS real Android SDK compile {label}: report/close source class with project ports")
        print(f"ANDROID_JAR={sdk} SHA256={hashlib.sha256(sdk.read_bytes()).hexdigest()}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mutant", action="store_true", help="compile the Toast-removal negative control")
    parser.add_argument("--work-dir", type=Path, help="empty directory for retained evidence")
    args = parser.parse_args()

    assert SOURCE.is_file(), SOURCE
    before = hashlib.sha256(SOURCE.read_bytes()).hexdigest()
    blocks = production_blocks()
    source_contracts(blocks)
    if args.work_dir:
        work = args.work_dir.resolve()
        work.mkdir(parents=True, exist_ok=True)
        assert not any(work.iterdir()), "--work-dir must be empty"
        _jvm_run(work / "jvm", blocks, args.mutant)
        (work / "sdk").mkdir()
        _sdk_compile(work / "sdk", blocks, args.mutant)
    else:
        with tempfile.TemporaryDirectory(prefix="settings-open-failure-", dir=os.getenv("HCHAT_TEST_TMP")) as tmp:
            root = Path(tmp)
            _jvm_run(root / "jvm", blocks, args.mutant)
            (root / "sdk").mkdir()
            _sdk_compile(root / "sdk", blocks, args.mutant)
    assert hashlib.sha256(SOURCE.read_bytes()).hexdigest() == before, "production source changed during test"
    print(f"SHA256 source {before} app/src/main/java/t/mma/ui/miuix/MiuixSettingsPage.kt")


if __name__ == "__main__":
    main()
