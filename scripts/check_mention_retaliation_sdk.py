"""Compile all mention-retaliation production sources and run real local HTTP tests.

Python 3.10+: python scripts/check_mention_retaliation_sdk.py --offline
No Gradle, downloads, APK build or external AI calls. Reuses cached SDK36,
Kotlin 2.4.0, matching Compose plugin and Compose/Miuix/OkHttp/okio artifacts.
Every feature file plus the ENTIRE MentionRetaliationMiuixPage.kt is snapshotted
byte-for-byte. Real models, FeatureResourceScope, PreferenceRuntimeOwner, Events,
EventHandler and Provider interfaces compile too. Project service stubs are
explicit, checked against original declarations; shared UI headers are extracted
from their originals. The production modern XC_LoadPackage is javac-emitted.
The JVM fixture executes the real AiClient+Config+Settings with only storage
stubbed (its body is never called); HttpServer binds only 127.0.0.1.
Persistent hashes, source copies, commands, logs and classpath identify evidence.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

import check_voice_panel_ui_sdk as sdk
import check_mention_selection_sdk as libraries
import check_native_jump_bar_sdk as native
import check_screenshot_forward_sdk as screenshot

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/t/mma"
FEATURE = MAIN / "hooks/items/mentionretaliation"
PAGE = MAIN / "ui/miuix/MentionRetaliationMiuixPage.kt"
FIXTURE = ROOT / "scripts/mention_retaliation_ai_client_fixture.kt"
XPOSED = ROOT / "app/src/modern/java/de/robv/android/xposed/callbacks/XC_LoadPackage.java"
PREREQUISITES = [MAIN / p for p in (
    "hooks/api/model/WeChatMessage.kt", "hooks/api/model/WeChatMessageTypes.kt",
    "event/Events.kt", "event/EventHandler.kt")]
SUPPORT = [MAIN / p for p in (
    "hooks/core/FeatureResourceScope.kt", "hooks/core/PreferenceRuntimeOwner.kt",
    "ui/FeatureSettingsProvider.kt", "ui/SimpleFeatureSettingsProvider.kt")]

# Never substitute Android, Compose, Miuix, OkHttp, okio, org.json or Xposed.
# Java service stubs retain the production package/name/nesting and Java platform
# nullability. They throw if accidentally executed. Their declarations are checked
# against the source below, including sender/observe, FIELD_WXID and LoadPackageParam.
JAVA_STUBS = {
    "WeChatApis.java": '''package t.mma.hooks.api.core;
import t.mma.hooks.api.contact.WeChatAccountApi;
import t.mma.hooks.api.message.WeChatMessageApi;
import t.mma.hooks.api.message.WeChatMessageObserveApi;
public final class WeChatApis {
 public static MessageGroup message(){throw new AssertionError("compile-only");}
 public static WeChatAccountApi account(){throw new AssertionError("compile-only");}
 public static final class MessageGroup {
  public WeChatMessageApi sender(){throw new AssertionError("compile-only");}
  public WeChatMessageObserveApi observe(){throw new AssertionError("compile-only");}
 }
}
''',
    "WeChatAccountApi.java": '''package t.mma.hooks.api.contact;
public final class WeChatAccountApi {
 public static final int FIELD_WXID = 2;
 public String getSelfProfileField(int fieldCode){throw new AssertionError("compile-only");}
}
''',
    "WeChatMessageApi.java": '''package t.mma.hooks.api.message;
import java.util.List;
public final class WeChatMessageApi {
 public boolean canSendAt(){throw new AssertionError("compile-only");}
 public boolean sendAt(String talker,String wxId,String text){throw new AssertionError("compile-only");}
 public boolean sendTextWithAtList(String talker,String text,List<String> atWxIds){throw new AssertionError("compile-only");}
}
''',
    "WeChatMessageObserveApi.java": '''package t.mma.hooks.api.message;
import t.mma.hooks.api.model.WeChatMessage;
public final class WeChatMessageObserveApi {
 public interface Listener {void onObservedMessage(ObservedMessage message);}
 public static final class ObservedMessage {
  public final String source = null;
  public final boolean outgoing = false;
  public final WeChatMessage message = null;
 }
 public final class Subscription {public void unsubscribe(){throw new AssertionError("compile-only");}}
 public boolean isAvailable(){throw new AssertionError("compile-only");}
 public synchronized Subscription subscribe(Listener listener){throw new AssertionError("compile-only");}
}
''',
    "EventBus.java": '''package t.mma.event;
public final class EventBus {public static final class Subscription {}}
''',
    "HLog.java": '''package t.mma.utils;
public final class HLog {
 public static void e(String message,Throwable throwable){throw new AssertionError("compile-only");}
}
''',
}
KOTLIN_STUBS = {
    "ProjectCore.kt": '''package t.mma.hooks.core
import android.content.Context
import de.robv.android.xposed.callbacks.XC_LoadPackage
import t.mma.event.EventBus
import t.mma.event.EventHandler
import t.mma.ui.FeatureSettingsProvider
class FeatureContext {
 fun hostContext(): Context = TODO("compile-only")
 fun loadPackageParam(): XC_LoadPackage.LoadPackageParam = TODO("compile-only")
}
abstract class BaseFeature {
 abstract fun featureId(): String
 abstract fun name(): String
 protected open fun onFeatureInit(context: FeatureContext) {}
 protected abstract fun onFeatureInstall(context: FeatureContext)
 protected fun registerSettingsProvider(provider: FeatureSettingsProvider?, enabledCheck: (() -> Boolean)? = null) {}
 protected fun trackResource(release: () -> Unit) {}
 protected fun <E> subscribe(eventType: Class<E>, handler: EventHandler<E>): EventBus.Subscription = TODO("compile-only")
 protected fun logError(message: String, throwable: Throwable?) {}
}
object DexInstallScheduler {
 enum class Stage(internal val level: Int) { EARLY(0), BRIDGE(1), WARMUP(2) }
 class Installation : AutoCloseable {
  fun schedule(installer: () -> Boolean) {}
  override fun close() {}
 }
 fun installation(key: String, label: String = key, stage: Stage = Stage.BRIDGE, priority: Int = 0): Installation = TODO("compile-only")
}
''',
    "ProjectStorage.kt": '''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
object HchatStorage {
 fun preferences(context: Context, name: String): SharedPreferences = TODO("compile-only")
 fun runtimePreferences(context: Context, name: String): SharedPreferences = TODO("compile-only")
}
''',
}
ABI_EXPECTATIONS = {
    "hooks/api/core/WeChatApis.java": [
        "public static MessageGroup message()", "public static WeChatAccountApi account()",
        "public static final class MessageGroup", "public WeChatMessageApi sender()",
        "public WeChatMessageObserveApi observe()"],
    "hooks/api/contact/WeChatAccountApi.java": [
        "public static final int FIELD_WXID = 2", "public String getSelfProfileField(int fieldCode)"],
    "hooks/api/message/WeChatMessageApi.java": [
        "public boolean canSendAt()", "public boolean sendAt(String talker, String wxId, String text)",
        "public boolean sendTextWithAtList(String talker, String text, List<String> atWxIds)"],
    "hooks/api/message/WeChatMessageObserveApi.java": [
        "public interface Listener", "void onObservedMessage(ObservedMessage message)",
        "public static final class ObservedMessage", "public final String source;",
        "public final boolean outgoing;", "public final WeChatMessage message;",
        "public final class Subscription", "public void unsubscribe()",
        "public boolean isAvailable()", "public synchronized Subscription subscribe(Listener listener)"],
    "hooks/core/FeatureContext.kt": [
        "fun hostContext(): Context", "fun loadPackageParam(): XC_LoadPackage.LoadPackageParam"],
    "hooks/core/BaseFeature.kt": [
        "protected open fun onFeatureInit(context: FeatureContext)",
        "protected abstract fun onFeatureInstall(context: FeatureContext)",
        "protected fun trackResource(release: () -> Unit)",
        "protected fun registerSettingsProvider( provider: FeatureSettingsProvider?, enabledCheck: (() -> Boolean)? = null )",
        "protected fun <E> subscribe( eventType: Class<E>, handler: EventHandler<E> ): EventBus.Subscription",
        "protected fun logError(message: String, throwable: Throwable?)"],
    "hooks/core/Feature.kt": ["fun featureId(): String", "fun name(): String"],
    "hooks/core/DexInstallScheduler.kt": [
        "enum class Stage(internal val level: Int) { EARLY(0), BRIDGE(1), WARMUP(2) }", "fun schedule(installer: () -> Boolean)",
        "fun installation( key: String, label: String = key, stage: Stage = Stage.BRIDGE, priority: Int = 0 ): Installation"],
    "preferences/HchatStorage.kt": [
        "fun preferences(context: Context, name: String): SharedPreferences",
        "fun runtimePreferences(context: Context, name: String): SharedPreferences"],
    "event/EventBus.java": ["public static final class Subscription"],
    "utils/HLog.java": ["public static void e(String message, Throwable throwable)"],
}
UI_IMPORTS = '''package t.mma.ui.miuix
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.Backdrop
'''
# Every signature and default is extracted verbatim, never invented to hide errors.
UI_FUNCTIONS = (
    ("MiuixSettingsPagePart20.kt", "PageScaffold", 0),
    ("MiuixSettingsPagePart20.kt", "SettingsCard", 0),
    ("MiuixSettingsPagePart20.kt", "SwitchRow", 1),
    ("MiuixSettingsPagePart20.kt", "InputRow", 0),
    ("MiuixSettingsPagePart20.kt", "ContactPickerPage", 0),
    ("MiuixSettingsPagePart21.kt", "ActionRow", 0),
    ("MiuixSettingsPagePart21.kt", "BottomActionBar", 0),
    ("MiuixSettingsPagePart22.kt", "InsetDivider", 0),
    ("MiuixSettingsPagePart03.kt", "SettingsRouteTransition", 0),
)


def relative(path: Path) -> str:
    return path.relative_to(ROOT).as_posix()


def normalized(text: str) -> str:
    return re.sub(r"\s+", " ", text).strip()


def check_abi(production: Path) -> list[dict]:
    evidence = []
    stub_files = {
        "WeChatApis.java": "WeChatApis.java", "WeChatAccountApi.java": "WeChatAccountApi.java",
        "WeChatMessageApi.java": "WeChatMessageApi.java", "WeChatMessageObserveApi.java": "WeChatMessageObserveApi.java",
        "FeatureContext.kt": "ProjectCore.kt", "BaseFeature.kt": "ProjectCore.kt",
        "Feature.kt": "ProjectCore.kt", "DexInstallScheduler.kt": "ProjectCore.kt",
        "HchatStorage.kt": "ProjectStorage.kt", "EventBus.java": "EventBus.java", "HLog.java": "HLog.java",
    }
    all_stubs = {**JAVA_STUBS, **KOTLIN_STUBS}
    for name, signatures in ABI_EXPECTATIONS.items():
        source = production / (MAIN / name).relative_to(ROOT)
        text = normalized(source.read_text(encoding="utf-8"))
        stub_name = stub_files[source.name]
        stub_tokens = re.sub(r"\s+", "", all_stubs[stub_name])
        for signature in signatures:
            if normalized(signature) not in text:
                raise ValueError(f"Project ABI needs review: {name}: {signature}")
            # Check BOTH sides, rather than merely documenting an expected origin.
            # Java final fields in the stub have explicit inert initializers; check
            # their exact type/name and the following declaration delimiter.
            token = re.sub(r"\s+", "", signature)
            if token.endswith(";"):
                matched = re.search(re.escape(token[:-1]) + r"[;=]", stub_tokens) is not None
            else:
                matched = token in stub_tokens
            if not matched:
                raise ValueError(f"Stub differs from verified origin: {stub_name}: {signature}")
        evidence.append({"source": relative(MAIN / name), "sha256": sdk.digest(source),
                         "stub": stub_name, "stub_and_origin_both_verified": True,
                         "verified_signatures": signatures})
    return evidence


def composable(text: str, name: str, overload: int = 0) -> tuple[str, int]:
    pattern = re.compile(r"^@Composable\n(?:(?:internal|public|private)\s+)?fun (?:<[^\n]+> )?"
                         + re.escape(name) + r"\s*\(", re.M)
    matches = list(pattern.finditer(text))
    if len(matches) <= overload:
        raise ValueError(f"Missing shared UI declaration: {name}#{overload}")
    match = matches[overload]
    end = re.search(r"^}\s*$", text[match.end():], re.M)
    if end is None:
        raise ValueError(f"Missing shared UI closing brace: {name}")
    return text[match.start():match.end() + end.end()].rstrip(), text.count("\n", 0, match.start()) + 1


def project_ui(production: Path, target: Path) -> list[dict]:
    headers, evidence = [], []
    for filename, name, overload in UI_FUNCTIONS:
        source = production / (MAIN / "ui/miuix" / filename).relative_to(ROOT)
        block, line = composable(source.read_text(encoding="utf-8"), name, overload)
        body = re.search(r"\)\s*\{", block)
        if body is None:
            raise ValueError(f"No UI function body: {name}")
        header = block[:body.end() - 1].rstrip()
        headers.append(header + " { }\n")
        evidence.append({"source": relative(MAIN / "ui/miuix" / filename), "line": line,
                         "function": name, "overload": overload, "project_abi_stub": True,
                         "verbatim_signature": header})
    source = production / (MAIN / "ui/miuix/MiuixSettingsPagePart22.kt").relative_to(ROOT)
    text = source.read_text(encoding="utf-8")
    for name in ("ContactPickerMode", "ContactPickerRequest", "ContactOption"):
        pattern = (r"^internal enum class " + name + r" \{.*?^}"
                   if name == "ContactPickerMode" else r"^internal data class " + name + r"\(.*?^\)")
        match = re.search(pattern, text, re.M | re.S)
        if match is None:
            raise ValueError(f"Missing shared UI model: {name}")
        headers.append(match.group(0) + "\n")
        evidence.append({"source": relative(MAIN / "ui/miuix/MiuixSettingsPagePart22.kt"),
                         "model": name, "verbatim_declaration": match.group(0),
                         "project_abi_stub": False, "body_unchanged": True})
    match = re.search(r"^internal fun formatIds\(ids: Iterable<String>\): String \{.*?^}", text, re.M | re.S)
    if match is None:
        raise ValueError("Missing shared formatIds")
    headers.append(match.group(0) + "\n")
    evidence.append({"source": relative(MAIN / "ui/miuix/MiuixSettingsPagePart22.kt"),
                     "function": "formatIds", "body_unchanged": True})
    target.write_text(UI_IMPORTS + "\n".join(headers), encoding="utf-8")
    return evidence


def cached_network_dependencies(toolchain: Path, json_override: Path | None) -> list[Path]:
    modules = toolchain / "gradle-home/caches/modules-2/files-2.1"
    result = []
    for env, group, artifact in (("OKHTTP_JAR", "com.squareup.okhttp3", "okhttp"),
                                 ("OKIO_JAR", "com.squareup.okio", "okio-jvm")):
        matches = [Path(os.environ[env])] if os.environ.get(env) else sorted(
            (modules / group / artifact).glob("*/*/*.jar"))
        matches = [p for p in matches if "sources" not in p.name and "javadoc" not in p.name]
        if not matches:
            raise FileNotFoundError(f"Existing cached {artifact} JAR required ({env})")
        result.append(matches[-1].resolve())
    candidates = [json_override] if json_override else []
    if os.environ.get("JSON_JAR"):
        candidates.append(Path(os.environ["JSON_JAR"]))
    candidates += sorted((modules / "org.json/json").glob("*/*/*.jar"))
    # Existing offline fixture dependencies may live beside this worktree. Never download.
    for ancestor in (ROOT, *ROOT.parents):
        candidates += sorted((ancestor / "deps").glob("json-*.jar"))
        if ancestor == toolchain.parent:
            candidates += sorted(ancestor.glob("*/deps/json-*.jar"))
            break
    json_jar = next((p.resolve() for p in candidates if p is not None and p.is_file()), None)
    if json_jar is None:
        raise FileNotFoundError("Cached real org.json JAR required: pass --json-jar or JSON_JAR (offline only)")
    result.append(json_jar)
    for path, required in zip(result, ("okhttp3/OkHttpClient.class", "okio/Buffer.class", "org/json/JSONObject.class")):
        with zipfile.ZipFile(path) as archive:
            if required not in archive.namelist():
                raise ValueError(f"Wrong dependency: {path}: {required}")
    return result


def main() -> int:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--json-jar", type=Path)
    parser.add_argument("--report-dir", type=Path, default=ROOT / "build/reports/mention-retaliation-sdk")
    parser.add_argument("--offline", action="store_true", default=True)
    parser.add_argument("--timeout", type=int, default=180)
    parser.add_argument("--compile-only", action="store_true", help="Skip loopback HTTP behavior fixture")
    args = parser.parse_args()
    if args.timeout <= 0:
        parser.error("--timeout must be positive")
    report = args.report_dir.resolve()
    report.mkdir(parents=True, exist_ok=True)
    feature_files = sorted(FEATURE.glob("*.kt")) + sorted(FEATURE.glob("*.java"))
    if len(feature_files) < 7:
        raise ValueError("Expected all seven or more real production feature files")
    full_sources = feature_files + [PAGE] + PREREQUISITES + SUPPORT + [XPOSED]
    abi_origins = [MAIN / name for name in ABI_EXPECTATIONS]
    ui_origins = [MAIN / "ui/miuix" / name for name, _, _ in UI_FUNCTIONS]
    inputs = list(dict.fromkeys(full_sources + abi_origins + ui_origins + [FIXTURE]))
    summary = {"status": "setup", "offline": True, "network_downloads": False,
               "gradle_invoked": False, "apk_built": False, "device_tested": False,
               "full_production_sources": list(map(relative, full_sources)),
               "all_feature_files_compiled": list(map(relative, feature_files)),
               "entire_settings_page_compiled": True,
               "project_service_stubs": list(JAVA_STUBS) + list(KOTLIN_STUBS),
               "http_fixture": relative(FIXTURE), "http_listen_address": "127.0.0.1",
               "external_ai_calls": False}
    before, copies, code = {}, {}, 2
    try:
        before = screenshot.hashes(inputs)
        run = Path(tempfile.mkdtemp(prefix="run-", dir=report))
        production = run / "production"
        for original in inputs:
            copy = production / original.relative_to(ROOT)
            copy.parent.mkdir(parents=True, exist_ok=True)
            copy.write_bytes(original.read_bytes())
            copies[relative(original)] = sdk.digest(copy)
        summary["abi_verification"] = check_abi(production)
        toolchain = (args.toolchain or sdk.discover_toolchain()).resolve()
        java, _, version, plugin, classpath = libraries.dependencies(toolchain, report)
        compiler_jars, compiler, compiler_version, stdlib, _ = native.discover_compiler([toolchain])
        java_found, javac = native.discover_jdk([toolchain])
        android, api = native.discover_android([toolchain], None)
        if version != "2.4.0" or compiler_version != version or api != 36:
            raise ValueError(f"Expected SDK36/Kotlin2.4.0, got SDK{api}/{version}/{compiler_version}")
        if java.resolve() != java_found.resolve() or android.resolve() != classpath[0].resolve():
            raise ValueError("Toolchain discovery disagrees")
        network = cached_network_dependencies(toolchain, args.json_jar)
        # Resolve org.json to the real cached JVM library, not SDK placeholder bodies.
        # Android/Compose/Miuix still resolve to the untouched real SDK/dependency JARs.
        classpath = network + classpath
        collaborators = run / "project-service-abi-stubs"
        collaborators.mkdir()
        java_sources = [production / XPOSED.relative_to(ROOT)]
        kotlin_sources = []
        for filename, text in {**JAVA_STUBS, **KOTLIN_STUBS}.items():
            path = collaborators / filename
            path.write_text(text, encoding="utf-8")
            (java_sources if path.suffix == ".java" else kotlin_sources).append(path)
        ui = collaborators / "ProjectSettingsUi.kt"
        summary["project_ui_boundaries"] = project_ui(production, ui)
        kotlin_sources.append(ui)
        output, prerequisite_output = run / "classes", run / "prerequisite-classes"
        output.mkdir()
        prerequisite_output.mkdir()
        summary.update({"run_dir": str(run), "output": str(output), "android_sdk": api,
                        "android_jar": str(android), "android_jar_sha256": sdk.digest(android),
                        "kotlin_version": version, "compiler": str(compiler),
                        "compiler_sha256": sdk.digest(compiler), "compose_plugin": str(plugin),
                        "compose_plugin_sha256": sdk.digest(plugin), "java": str(java), "javac": str(javac),
                        "real_network_dependencies": [{"path": str(p), "sha256": sdk.digest(p)} for p in network]})
        compiler_cp = os.pathsep.join(str(p / "*") for p in dict.fromkeys(p.parent for p in compiler_jars))

        def compile_kotlin(label: str, sources: list[Path], cp: list[Path], destination: Path, compose: bool) -> None:
            options = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn",
                       "-classpath", os.pathsep.join(map(str, cp)), "-d", str(destination)]
            if compose:
                options.append("-Xplugin=" + str(plugin))
            options += list(map(str, sources))
            argfile = run / f"{label}.args"
            argfile.write_text("\n".join(sdk.arg_quote(v) for v in options) + "\n", encoding="utf-8")
            command = [str(java), "-Xmx768m", "-Dfile.encoding=UTF-8", "-cp", compiler_cp,
                       "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)]
            (run / f"{label}-command.json").write_text(json.dumps(command, indent=2), encoding="utf-8")
            summary["status"] = label
            exit_code = screenshot.run_logged(command, run / f"{label}.log", args.timeout)
            summary[f"{label}_exit_code"] = exit_code
            if exit_code:
                raise ValueError(f"{label} failed with exit {exit_code}; see {run / (label + '.log')}")

        print(f"Kotlin {version}; real Android SDK{api}, Compose/Miuix, OkHttp/okio/JSON; whole page", flush=True)
        compile_kotlin("prerequisites", [production / p.relative_to(ROOT) for p in PREREQUISITES],
                       classpath, prerequisite_output, False)
        classpath.append(prerequisite_output)
        java_options = ["--release", "17", "-encoding", "UTF-8", "-classpath",
                        os.pathsep.join(map(str, classpath)), "-d", str(output), *map(str, java_sources)]
        javac_args = run / "javac.args"
        javac_args.write_text("\n".join(sdk.arg_quote(v) for v in java_options) + "\n", encoding="utf-8")
        command = [str(javac), "@" + str(javac_args)]
        (run / "javac-command.json").write_text(json.dumps(command, indent=2), encoding="utf-8")
        code = screenshot.run_logged(command, run / "javac.log", args.timeout)
        summary["javac_exit_code"] = code
        if code:
            raise ValueError(f"javac failed with exit {code}")
        real_xposed = output / "de/robv/android/xposed/callbacks/XC_LoadPackage$LoadPackageParam.class"
        if not real_xposed.is_file():
            raise ValueError("javac did not emit real XC_LoadPackage.LoadPackageParam")
        summary["real_load_package_param_class_sha256"] = sdk.digest(real_xposed)
        classpath.append(output)
        kotlin_sources += [production / p.relative_to(ROOT) for p in feature_files + [PAGE] + SUPPORT]
        compile_kotlin("production", kotlin_sources, classpath, output, True)
        expected = [f"t/mma/hooks/items/mentionretaliation/{p.stem}.class" for p in feature_files]
        expected += ["t/mma/ui/miuix/MentionRetaliationMiuixPageKt.class",
                     "t/mma/hooks/core/FeatureResourceScope.class", "t/mma/hooks/core/PreferenceRuntimeOwner.class",
                     "t/mma/ui/FeatureSettingsProvider.class", "t/mma/ui/SimpleFeatureSettingsProvider.class"]
        missing = [p for p in expected if not (output / p).is_file()]
        summary.update({"expected_classes": expected, "missing_classes": missing,
                        "classpath_entries": len(classpath)})
        if missing:
            raise ValueError(f"Missing production bytecode: {missing}")
        if not args.compile_only:
            fixture_output = run / "http-fixture-classes"
            fixture_output.mkdir()
            fixture_cp = [stdlib, *network, android]
            # AiClient/Config/Settings are compiled together with the fixture so internal
            # visibility is the genuine Kotlin module boundary. Production logic is intact.
            http_sources = [production / (FEATURE / name).relative_to(ROOT) for name in (
                "MentionRetaliationAiClient.kt", "MentionRetaliationConfig.kt", "MentionRetaliationSettings.kt")]
            http_sources += [collaborators / "ProjectStorage.kt", production / FIXTURE.relative_to(ROOT)]
            compile_kotlin("http_fixture_compile", http_sources, fixture_cp, fixture_output, False)
            # JSONObject MUST resolve to real JVM org.json before android.jar. Android
            # Context/SharedPreferences remain real SDK types and are never instantiated.
            command = [str(java), "--add-modules", "jdk.httpserver", "-Xmx256m", "-Dfile.encoding=UTF-8",
                       "-cp", os.pathsep.join(map(str, [fixture_output, *fixture_cp])),
                       "t.mma.hooks.items.mentionretaliation.Mention_retaliation_ai_client_fixtureKt"]
            (run / "http-command.json").write_text(json.dumps(command, indent=2), encoding="utf-8")
            summary["status"] = "http_fixture"
            code = screenshot.run_logged(command, run / "http-fixture.log", args.timeout)
            summary["http_fixture_exit_code"] = code
            fixture_log = (run / "http-fixture.log").read_text(encoding="utf-8")
            totals = re.search(r"RESULT mention retaliation real AI client: (\d+) cases, (\d+) assertions, (\d+) failures", fixture_log)
            if totals is not None:
                summary["http_fixture_results"] = dict(zip(("cases", "assertions", "failures"), map(int, totals.groups())))
            if code or totals is None or int(totals.group(3)) != 0:
                raise ValueError(f"HTTP fixture failed or omitted results: exit {code}")
        code = 0
        summary["status"] = "passed"
        (report / "classpath.txt").write_text("\n".join(map(str, classpath)) + "\n", encoding="utf-8")
    except (OSError, ValueError, StopIteration, zipfile.BadZipFile, subprocess.TimeoutExpired) as error:
        summary.update({"status": "check_error", "error": f"{type(error).__name__}: {error}"})
        print(summary["error"], file=sys.stderr)
        code = 2
    finally:
        after = {relative(p): sdk.digest(p) if p.is_file() else None for p in inputs}
        unchanged = bool(before) and before == copies == after
        summary.update({"sources_sha256_before": before, "compiled_copy_sha256": copies,
                        "sources_sha256_after": after, "production_sources_unchanged": unchanged})
        if copies and not unchanged:
            summary.update({"status": "sources_changed", "error": "Inputs changed during check; rerun stable sources"})
            code = 2
        summary["exit_code"] = code
        (report / "result.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"{summary['status'].upper()}: {report / 'result.json'}", flush=True)
    return code


if __name__ == "__main__":
    raise SystemExit(main())
