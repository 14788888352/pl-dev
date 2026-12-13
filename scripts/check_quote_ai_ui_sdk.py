"""Offline compile of the entire production quote-AI Compose page, without Gradle.

Run: python scripts/check_quote_ai_ui_sdk.py [--toolchain PATH] [--report-dir PATH]
Uses cached Android36, real Compose/Miuix/coroutines AAR bytecode and matching
Compose compiler. Shared project UI signatures are extracted from production;
Models and Cache compile unchanged, as does the extracted QuoteAiFiles object.
Only Storage, Client request methods, Log and shared UI bodies are fixtures.
Reports, dependency provenance, exact signatures, hashes and output jar persist.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/t/mma"
UI = MAIN / "ui/miuix"
BASE = MAIN / "hooks/items/quoteai"
HELPERS = runpy.run_path(str(ROOT / "scripts/check_voice_panel_ui_sdk.py"))


def sha(path: Path) -> str:
    return HELPERS["digest"](path)


def signature(path: Path, name: str, overload: int = 0) -> tuple[str, int]:
    text = path.read_text(encoding="utf-8")
    pattern = re.compile(r"^@Composable\n(?:(?:internal|public|private)\s+)?fun\s+(?:<[^>]+>\s+)?" + re.escape(name) + r"\s*\(", re.M)
    matches = list(pattern.finditer(text))
    if overload >= len(matches):
        raise ValueError(f"Missing production signature {name}[{overload}] in {path}")
    start = matches[overload].start()
    end = re.search(r"^\)\s*\{|\)\s*\{", text[matches[overload].end():], re.M)
    if end is None:
        raise ValueError(f"Missing signature end: {name}")
    finish = matches[overload].end() + end.end() - 1
    return text[start:finish].rstrip(), text.count("\n", 0, start) + 1


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--report-dir", type=Path, default=ROOT / "task/validation/quote-ai-compose-sdk")
    parser.add_argument("--timeout", type=int, default=180)
    args = parser.parse_args()
    toolchain = (args.toolchain or HELPERS["discover_toolchain"]()).resolve()
    report = args.report_dir.resolve()
    report.mkdir(parents=True, exist_ok=True)
    temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(report / "tmp"))).resolve()
    temp_root.mkdir(parents=True, exist_ok=True)
    synthetic = report / "fixtures"
    synthetic.mkdir(exist_ok=True)
    lib = toolchain / "folded-kotlin"
    compiler = next(lib.glob("kotlin-compiler-embeddable-*.jar"), None)
    if compiler is None:
        compiler = next(toolchain.glob("gradle-home/wrapper/dists/gradle/*/gradle-*/lib/kotlin-compiler-embeddable-*.jar"))
        lib = compiler.parent
    version = compiler.name.removeprefix("kotlin-compiler-embeddable-").removesuffix(".jar")
    stdlib = lib / f"kotlin-stdlib-{version}.jar"
    java = Path(os.environ["JAVA"]) if os.environ.get("JAVA") else next(toolchain.glob("jdk*/bin/java.exe"), toolchain / "jdk/bin/java")
    android = toolchain / "android-sdk/platforms/android-36/android.jar"
    modules = toolchain / "gradle-home/caches/modules-2/files-2.1"
    plugin = HELPERS["compose_plugin"](toolchain, modules, version, True)
    specs = [("MiuixSettingsPagePart20.kt", name, overload) for name, overload in (
        ("PageScaffold", 0), ("SettingsCard", 0), ("SwitchRow", 0), ("SwitchRow", 1),
        ("InputRow", 0), ("PopupChoiceRow", 0))] + [
        ("MiuixSettingsPagePart21.kt", "ActionRow", 0),
        ("MiuixSettingsPagePart21.kt", "BottomActionBar", 0),
        ("MiuixSettingsPagePart22.kt", "InsetDivider", 0),
        ("MiuixSettingsPagePart03.kt", "SettingsRouteTransition", 0)]
    targets = [UI / "QuoteAiMiuixPage.kt", BASE / "QuoteAiModels.kt", BASE / "QuoteAiCache.kt", MAIN / "ui/FeatureSettingsProvider.kt"]
    inputs = list(dict.fromkeys(targets + [UI / filename for filename, _, _ in specs] + [
        UI / "MiuixSettingsPage.kt", UI / "MiuixSettingsPagePart22.kt", BASE / "QuoteAiRuntime.kt",
        BASE / "QuoteAiClient.kt", MAIN / "preferences/HchatStorage.kt"]))
    before = {str(path.relative_to(ROOT)): sha(path) for path in inputs}
    (report / "source-hashes-before.json").write_text(json.dumps(before, indent=2), encoding="utf-8")
    declarations = []
    boundaries = []
    for filename, name, overload in specs:
        path = UI / filename
        declaration, line = signature(path, name, overload)
        declarations.append(declaration + " { }\n")
        boundaries.append(dict(source=str(path.relative_to(ROOT)), line=line, name=name, overload=overload, signature=declaration))
    popup_text = (UI / "MiuixSettingsPagePart22.kt").read_text(encoding="utf-8")
    popup = re.search(r"^internal data class PopupChoice<T>\([\s\S]*?^\)", popup_text, re.M)
    if popup is None:
        raise ValueError("Missing PopupChoice production declaration")
    declarations.append(popup.group())
    nav_text = (UI / "MiuixSettingsPage.kt").read_text(encoding="utf-8")
    if not re.search(r"internal object NavIcons\s*\{", nav_text):
        raise ValueError("Missing NavIcons object")
    nav = re.search(r"^    val Delete: ImageVector\s*=", nav_text, re.M)
    if nav is None:
        raise ValueError("NavIcons.Delete is not an ImageVector")
    declarations.append("internal object NavIcons { " + nav.group().strip().removesuffix("=").strip() + " get() = TODO() }")
    boundaries.append(dict(source="app/src/main/java/t/mma/ui/miuix/MiuixSettingsPage.kt", signature=nav.group().strip()))
    ui_imports = '''package t.mma.ui.miuix
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.*
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.Backdrop
'''
    (synthetic / "ProjectSettingsUi.kt").write_text(ui_imports + "\n".join(declarations), encoding="utf-8")
    runtime = (BASE / "QuoteAiRuntime.kt").read_text(encoding="utf-8")
    files = re.search(r"^internal object QuoteAiFiles \{[\s\S]*?^\}", runtime, re.M)
    if files is None:
        raise ValueError("Missing complete production QuoteAiFiles")
    (synthetic / "ProductionQuoteAiFiles.kt").write_text("package t.mma.hooks.items.quoteai\nimport android.content.Context\nimport java.io.File\n" + files.group() + "\n", encoding="utf-8")
    storage = (MAIN / "preferences/HchatStorage.kt").read_text(encoding="utf-8")
    client = (BASE / "QuoteAiClient.kt").read_text(encoding="utf-8")
    for text, expected in [(storage, "fun preferences(context: Context, name: String): SharedPreferences"),
                           (client, "fun fetchModels(config: QuoteAiConfig, image: Boolean = false): List<String>"),
                           (client, "fun testConnection(config: QuoteAiConfig, image: Boolean = false): String")]:
        if re.sub(r"\s+", "", expected) not in re.sub(r"\s+", "", text):
            raise ValueError("Project fixture signature changed: " + expected)
    stubs = {
        "ProjectStorage.kt": "package t.mma.preferences\nimport android.content.*\nobject HchatStorage { fun preferences(context: Context, name: String): SharedPreferences = TODO() }\n",
        "ProjectClient.kt": '''package t.mma.hooks.items.quoteai
class QuoteAiClient {
 fun fetchModels(config: QuoteAiConfig, image: Boolean = false): List<String> = TODO()
 fun testConnection(config: QuoteAiConfig, image: Boolean = false): String = TODO()
 fun cancel() {}
 companion object { fun failureReason(error: Throwable, config: QuoteAiConfig): String = TODO() }
}
''',
        "ProjectLog.kt": "package t.mma.utils\nobject HLog { fun e(message: String, error: Throwable? = null) {} }\n",
    }
    for name, body in stubs.items():
        (synthetic / name).write_text(body, encoding="utf-8")
    (report / "project-signature-boundaries.json").write_text(json.dumps(boundaries, indent=2), encoding="utf-8")
    extracted = report / "dependencies"
    extracted.mkdir(exist_ok=True)
    classpath = [android, stdlib]
    annotations = next(lib.glob("annotations-*.jar"), None)
    if annotations:
        classpath.append(annotations)
    jars = [path for path in HELPERS["latest_artifacts"](modules, ".jar") if path.relative_to(modules).parts[0].startswith(("androidx.", "org.jetbrains.kotlinx"))]
    evidence = []
    for index, path in enumerate(jars):
        dest = extracted / f"j{index:03d}-{path.name}"
        with open(HELPERS["native_path"](path), "rb") as stream:
            dest.write_bytes(stream.read())
        classpath.append(dest)
    aars = HELPERS["latest_artifacts"](modules, ".aar") + sorted((ROOT / "app/libs").glob("*.aar"))
    for index, aar in enumerate(aars):
        with zipfile.ZipFile(HELPERS["native_path"](aar)) as archive:
            for member in sorted(archive.namelist()):
                if member == "classes.jar" or (member.startswith("libs/") and member.endswith(".jar")):
                    dest = extracted / f"a{index:03d}-{aar.stem}-{Path(member).name}"
                    dest.write_bytes(archive.read(member))
                    classpath.append(dest)
                    evidence.append(dict(aar=str(aar), member=member, extracted=str(dest)))
    required = ["androidx/compose/runtime/Composer.class", "androidx/compose/foundation/layout/RowScope.class",
                "androidx/compose/foundation/ImageKt.class", "androidx/compose/ui/graphics/vector/ImageVector.class",
                "top/yukonga/miuix/kmp/basic/TextKt.class", "kotlinx/coroutines/CoroutineScope.class"]
    names = set()
    for path in classpath:
        with zipfile.ZipFile(path) as archive:
            names.update(archive.namelist())
    for name in required:
        if name not in names:
            raise ValueError("Missing real API bytecode: " + name)
    (report / "classpath.txt").write_text("\n".join(map(str, classpath)), encoding="utf-8")
    (report / "dependencies.json").write_text(json.dumps(evidence, indent=2), encoding="utf-8")
    output = report / "quote-ai-compose-ui.jar"
    sources = targets + sorted(synthetic.glob("*.kt"))
    options = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-Xplugin=" + str(plugin),
               "-classpath", os.pathsep.join(map(str, classpath)), "-d", str(output), *map(str, sources)]
    argfile = report / "compiler.args"
    argfile.write_text("\n".join(HELPERS["arg_quote"](value) for value in options), encoding="utf-8")
    command = [str(java), "-Xmx768m", "-Dfile.encoding=UTF-8", "-Djava.io.tmpdir=" + str(temp_root),
               "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)]
    (report / "command.json").write_text(json.dumps(command, indent=2), encoding="utf-8")
    print(f"Kotlin {version}; real Android36; {len(aars)} real cached AARs; Compose compiler {plugin}", flush=True)
    result = subprocess.run(command, cwd=ROOT, capture_output=True, encoding="utf-8", errors="replace", timeout=args.timeout)
    log = result.stdout + result.stderr
    (report / "compiler.log").write_text(log, encoding="utf-8")
    print(log, end="", flush=True)
    after = {str(path.relative_to(ROOT)): sha(path) for path in inputs}
    summary = dict(exit_code=result.returncode, sources_sha256_before=before, sources_sha256_after=after,
                   production_unchanged=before == after, kotlin_version=version, android_sdk=36,
                   compose_plugin=str(plugin), compose_plugin_sha256=sha(plugin), offline=True,
                   gradle_invoked=False, device_tested=False, full_page_compiled=str(targets[0]),
                   production_models_and_cache=True, extracted_production_files_object=True,
                   project_ui_signatures=boundaries, fixture_bodies=[*stubs, "ProjectSettingsUi.kt"],
                   required_real_bytecode=required, output=str(output))
    (report / "result.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    if before != after:
        print("Production inputs changed during compilation; rerun against frozen sources")
        return 2
    if result.returncode:
        return result.returncode
    with zipfile.ZipFile(output) as archive:
        if "t/mma/ui/miuix/QuoteAiMiuixPageKt.class" not in archive.namelist():
            raise ValueError("Compiler output missing complete page class")
    print("PASS complete unchanged QuoteAiMiuixPage + real Compose compiler/RowScope.weight/Image/Android36/Miuix; production-verified shared UI signatures incl SwitchRow.enabled")
    print("PASS production Models/Cache and extracted QuoteAiFiles; compile-only, offline, frozen source hashes")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, ValueError, StopIteration, subprocess.TimeoutExpired) as error:
        print(f"SDK CHECK SETUP ERROR: {type(error).__name__}: {error}", file=sys.stderr)
        raise SystemExit(2)
