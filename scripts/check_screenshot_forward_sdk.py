"""Compile screenshot-forward production code against cached SDK36/Compose/DexKit.

Python 3.10+: python scripts/check_screenshot_forward_sdk.py --offline
No Gradle, download, APK build or device execution. Copies all four feature files
byte-for-byte, compiles real DexMethodCache/FeatureResourceScope and Provider APIs,
and extracts the complete new settings page plus real SettingsCard/SwitchRow
bodies without rewriting. Modern production XC_MethodHook.java is javac-emitted.
Project service collaborators and the surrounding settings scaffold/action bar are
explicit compile-only ABI stubs, never Android/Compose/Miuix/DexKit/Xposed stubs.
Snapshots, hashes, stub boundaries, command lines and logs persist in the report.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import locale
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

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/t/mma"
PAGE = MAIN / "ui/miuix/MiuixSettingsPagePart04.kt"
ROWS = MAIN / "ui/miuix/MiuixSettingsPagePart20.kt"
ACTIONS = MAIN / "ui/miuix/MiuixSettingsPagePart21.kt"
FEATURE_FILES = [MAIN / "hooks/items/screenshotforward" / name for name in (
    "ScreenshotForwardFeature.kt", "ScreenshotForwardRuntime.kt",
    "ScreenshotForwardSettings.kt", "ScreenshotForwardSettingsProvider.kt")]
XPOSED = ROOT / "app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java"
FULL_SOURCES = FEATURE_FILES + [MAIN / relative for relative in (
    "hooks/core/FeatureResourceScope.kt", "dexkit/DexMethodCache.kt",
    "ui/FeatureSettingsProvider.kt", "ui/SimpleFeatureSettingsProvider.kt",
    "event/Events.kt", "event/EventHandler.kt")] + [XPOSED]
ABI_ORIGINS = [MAIN / relative for relative in (
    "hooks/core/BaseFeature.kt", "hooks/core/FeatureContext.kt",
    "hooks/core/DexInstallScheduler.kt", "hooks/core/HookRegistry.kt",
    "dexkit/DexKitBridgeManager.java", "preferences/HchatStorage.kt",
    "hooks/api/runtime/WeChatVersionApi.java", "event/EventBus.java", "utils/KavaReflector.kt")]
WIRING_SOURCES = [MAIN / relative for relative in (
    "hooks/core/FeatureRegistry.kt", "ui/FeatureToggleRegistry.kt",
    "ui/miuix/MiuixSettingsPagePart02.kt", "ui/miuix/MiuixSettingsPagePart03.kt",
    "ui/miuix/HchatConfigBackup.kt")]
INPUTS = list(dict.fromkeys(FULL_SOURCES + ABI_ORIGINS + WIRING_SOURCES + [PAGE, ROWS, ACTIONS]))

STUBS = {
    "ProjectReflector.kt": '''package t.mma.utils
import java.lang.reflect.Field
import java.lang.reflect.Method
object KavaReflector {
    fun loadClass(name: String?, classLoader: ClassLoader?): Class<*>? = TODO()
    fun declaredMethods(clazz: Class<*>?): List<Method> = TODO()
    fun findMethodRecursive(clazz: Class<*>?, name: String?, vararg parameterTypes: Class<*>): Method? = TODO()
    fun findFieldRecursive(clazz: Class<*>?, name: String?): Field? = TODO()
    fun isStatic(method: Method?): Boolean = TODO()
    fun isStatic(field: Field?): Boolean = TODO()
    fun readField(field: Field?, receiver: Any?): Any? = TODO()
    fun invokeOrThrow(method: Method?, receiver: Any?, vararg args: Any?): Any? = TODO()
}
''',
    "ProjectCore.kt": '''package t.mma.hooks.core
import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member
import t.mma.dexkit.DexKitBridgeManager
import t.mma.event.EventBus
import t.mma.event.EventHandler
import t.mma.ui.FeatureSettingsProvider
class FeatureContext {
    fun hostContext(): Context = TODO()
    fun hostClassLoader(): ClassLoader = TODO()
    fun dexKitManager(): DexKitBridgeManager = TODO()
}
abstract class BaseFeature {
    abstract fun featureId(): String
    abstract fun name(): String
    protected open fun onFeatureInit(context: FeatureContext) {}
    protected abstract fun onFeatureInstall(context: FeatureContext)
    protected fun registerSettingsProvider(provider: FeatureSettingsProvider?, enabledCheck: (() -> Boolean)? = null) {}
    protected fun trackResource(release: () -> Unit) {}
    protected fun <E> subscribe(eventType: Class<E>, handler: EventHandler<E>): EventBus.Subscription = TODO()
    protected fun logError(message: String, throwable: Throwable?) {}
}
object DexInstallScheduler {
    enum class Stage { EARLY, BRIDGE, WARMUP }
    class Installation : AutoCloseable {
        fun schedule(installer: () -> Boolean) {}
        override fun close() {}
    }
    fun installation(key: String, label: String = key, stage: Stage = Stage.BRIDGE, priority: Int = 0): Installation = TODO()
}
class HookRegistry {
    fun hook(method: Member, callback: XC_MethodHook): XC_MethodHook.Unhook = TODO()
    fun unhook(unhook: XC_MethodHook.Unhook?) {}
    companion object { @JvmStatic fun get(): HookRegistry = TODO() }
}
''',
    "ProjectStorage.kt": '''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
object HchatStorage {
    @JvmStatic fun preferences(context: Context, name: String): SharedPreferences = TODO()
    @JvmStatic fun runtimePreferences(context: Context, name: String): SharedPreferences = TODO()
}
''',
    "DexKitBridgeManager.java": '''package t.mma.dexkit;
import org.luckypray.dexkit.DexKitBridge;
import java.util.function.Function;
public class DexKitBridgeManager {
    public <T> T withCurrentBridge(Function<DexKitBridge, T> action) { return null; }
}
''',
    "WeChatVersionApi.java": '''package t.mma.hooks.api.runtime;
import android.content.Context;
public class WeChatVersionApi {
    public static String buildCacheKey(Context context, ClassLoader loader) { return null; }
}
''',
    "EventBus.java": '''package t.mma.event;
public class EventBus { public static class Subscription {} }
''',
}
UI_IMPORTS = '''package t.mma.ui.miuix
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import t.mma.hooks.items.screenshotforward.ScreenshotForwardSettings
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme
'''


def relative(path: Path) -> str:
    return path.relative_to(ROOT).as_posix()


def hashes(paths: list[Path]) -> dict[str, str]:
    return {relative(path): sdk.digest(path) for path in paths}


def block_digest(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def run_logged(command: list[str], path: Path, timeout: int) -> int:
    # Regular-file output avoids named pipes; normalize JDK console code pages.
    with path.open("wb") as output:
        result = subprocess.run(command, cwd=ROOT, stdout=output,
                                stderr=subprocess.STDOUT, timeout=timeout)
    raw = path.read_bytes()
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError:
        text = raw.decode(locale.getpreferredencoding(False), errors="replace")
    path.write_text(text, encoding="utf-8")
    print(text, end="", flush=True)
    return result.returncode


def check_abi_origins() -> None:
    expected = {
        "hooks/core/BaseFeature.kt": (
            "protected fun trackResource(release: () -> Unit)",
            "protected open fun onFeatureInit(context: FeatureContext)",
            "protected abstract fun onFeatureInstall(context: FeatureContext)",
            "protected fun registerSettingsProvider( provider: FeatureSettingsProvider?, enabledCheck: (() -> Boolean)? = null )",
            "protected fun <E> subscribe( eventType: Class<E>, handler: EventHandler<E> ): EventBus.Subscription",
            "protected fun logError(message: String, throwable: Throwable?)"),
        "hooks/core/FeatureContext.kt": (
            "fun hostContext(): Context", "fun hostClassLoader(): ClassLoader",
            "fun dexKitManager(): DexKitBridgeManager"),
        "hooks/core/DexInstallScheduler.kt": (
            "fun schedule(installer: () -> Boolean)",
            "fun installation( key: String, label: String = key, stage: Stage = Stage.BRIDGE, priority: Int = 0 ): Installation"),
        "hooks/core/HookRegistry.kt": (
            "fun hook(method: Member, callback: XC_MethodHook): XC_MethodHook.Unhook",
            "fun unhook(unhook: XC_MethodHook.Unhook?)"),
        "dexkit/DexKitBridgeManager.java": (
            "public <T> T withCurrentBridge(Function<DexKitBridge, T> action)",),
        "preferences/HchatStorage.kt": (
            "fun preferences(context: Context, name: String): SharedPreferences",
            "fun runtimePreferences(context: Context, name: String): SharedPreferences"),
        "hooks/api/runtime/WeChatVersionApi.java": (
            "public static String buildCacheKey(Context context, ClassLoader loader)",),
        "event/EventBus.java": ("class Subscription",),
        "utils/KavaReflector.kt": (
            "fun loadClass(name: String?, classLoader: ClassLoader?): Class<*>?",
            "fun declaredMethods(clazz: Class<*>?): List<Method>",
            "fun findMethodRecursive(clazz: Class<*>?, name: String?, vararg parameterTypes: Class<*>): Method?",
            "fun findFieldRecursive(clazz: Class<*>?, name: String?): Field?",
            "fun isStatic(method: Method?): Boolean", "fun isStatic(field: Field?): Boolean",
            "fun readField(field: Field?, receiver: Any?): Any?",
            "fun invokeOrThrow(method: Method?, receiver: Any?, vararg args: Any?): Any?"),
    }
    for name, signatures in expected.items():
        body = re.sub(r"\s+", " ", (MAIN / name).read_text(encoding="utf-8"))
        for signature in signatures:
            if signature not in body:
                raise ValueError(f"Project stub ABI needs review: {name}: {signature}")


def extract_ui(production: Path) -> tuple[list[Path], list[dict]]:
    sources, evidence = [], []
    for path, name, overload, stub in (
        (PAGE, "ScreenshotForwardMiuixPage", 0, False),
        (ROWS, "SettingsCard", 0, False),
        (ROWS, "SwitchRow", 0, False),
        (ROWS, "PageScaffold", 0, True),
        (ACTIONS, "BottomActionBar", 0, True),
    ):
        block, line = sdk.production_composable(path, name, overload)
        extracted = block
        if stub:
            body = re.search(r"\)\s*\{", block)
            if body is None:
                raise ValueError(f"Missing body for {name}")
            extracted = block[:body.end() - 1].rstrip() + " { }"
        prefix = UI_IMPORTS.count("\n")
        if line <= prefix:
            raise ValueError(f"Extraction imports overlap production lines: {name}")
        target = production / "extracted" / f"{name}.kt"
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(UI_IMPORTS + "\n" * (line - prefix - 1) + extracted + "\n", encoding="utf-8")
        copied = target.read_text(encoding="utf-8").splitlines()
        if "\n".join(copied[line - 1:]).rstrip() != extracted:
            raise ValueError(f"Extracted source changed: {name}")
        sources.append(target)
        evidence.append({"source": relative(path), "line": line, "function": name,
                         "source_function_sha256": block_digest(block),
                         "compiled_function_sha256": block_digest(extracted),
                         "body_unchanged": not stub, "project_abi_stub": stub,
                         "extracted": str(target)})
    return sources, evidence


def check_wiring() -> dict:
    settings = FEATURE_FILES[2].read_text(encoding="utf-8")
    provider = FEATURE_FILES[3].read_text(encoding="utf-8")
    runtime = FEATURE_FILES[1].read_text(encoding="utf-8")
    required = {
        "独立配置库": 'const val PREFS_NAME = "Hchat_hide_screenshot_forward_config"' in settings,
        "启用键": 'const val KEY_ENABLE = "enable"' in settings,
        "默认关闭": 'const val DEFAULT_ENABLE = false' in settings,
        "动态读取": bool(re.search(r"fun isEnabled\(context: Context\).*?HchatStorage.preferences\(context, PREFS_NAME\)\s*\.getBoolean\(KEY_ENABLE, DEFAULT_ENABLE\)", settings, re.S)),
        "标题": '"去掉转发截图"' in provider,
        "完整说明": '"隐藏微信截图后右下角的「转发截图」快捷入口，保留正常截图和消息转发"' in provider,
        "增强与新功能": bool(re.search(r"FeatureSettingsProvider.CATEGORY_ENHANCE,\s*true", provider)),
        "功能注册一次": WIRING_SOURCES[0].read_text(encoding="utf-8").count('.register(ScreenshotForwardFeature())') == 1,
        "状态读取路由": 'ScreenshotForwardFeature.ID -> ScreenshotForwardSettings.isEnabled(context)' in WIRING_SOURCES[1].read_text(encoding="utf-8"),
        "设置页路由": 'ScreenshotForwardFeature.ID -> ScreenshotForwardMiuixPage(context, provider, onBack)' in WIRING_SOURCES[3].read_text(encoding="utf-8"),
        "78/80精确profile": all(value in runtime for value in ('WX_8078("8.0.78", 3180L)', 'WX_8080("8.0.80", 3220L)')),
        "80 provider完整ABI": all(value in runtime for value in ('com.tencent.mm.ui.feature.api.screenshot.u0', 'zs5.w', '"screenshot_share"', 'isProviderMethod')),
        "使用原生空动作单例": all(value in runtime for value in ('qa6.q0', 'WX_8080_EMPTY_ACTIONS_FIELD = "d"', 'emptyProviderActions')),
        "保留78同实例清理": 'release.invoke(service, activity)' in runtime,
        "版本缓存schema升级": 'screenshot_forward_shortcut_v2' in runtime,
    }
    if not all(required.values()):
        raise ValueError(f"Wiring check failed: {required}")
    return required


def main() -> int:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--report-dir", type=Path, default=ROOT / "build/reports/screenshot-forward-sdk")
    parser.add_argument("--offline", action="store_true", default=True)
    parser.add_argument("--timeout", type=int, default=180)
    args = parser.parse_args()
    if args.timeout <= 0:
        parser.error("--timeout must be positive")
    report = args.report_dir.resolve()
    report.mkdir(parents=True, exist_ok=True)
    summary = {"status": "setup", "compile_only": True, "device_tested": False,
               "offline": True, "network_downloads": False, "gradle_invoked": False,
               "full_production_sources": list(map(relative, FULL_SOURCES)),
               "project_collaborator_stubs": list(STUBS),
               "stub_abi_origin_sources": list(map(relative, ABI_ORIGINS)),
               "project_ui_stubs": ["PageScaffold", "BottomActionBar"],
               "real_ui_function_bodies": ["ScreenshotForwardMiuixPage", "SettingsCard", "SwitchRow"]}
    before, copies, code = {}, {}, 2
    try:
        before = hashes(INPUTS)
        summary["wiring_checks"] = check_wiring()
        check_abi_origins()
        toolchain = (args.toolchain or sdk.discover_toolchain()).resolve()
        java, _, version, plugin, classpath = libraries.dependencies(toolchain, report)
        _, javac = native.discover_jdk([toolchain])
        compiler_jars, compiler, compiler_version, _, _ = native.discover_compiler([toolchain])
        if compiler_version != version:
            raise ValueError(f"Compiler/plugin versions differ: {compiler_version}, {version}")
        android, api = native.discover_android([toolchain], None)
        if api != 36 or android != classpath[0].resolve():
            raise ValueError(f"Expected real SDK36 classpath, got {android}, {api}")
        run = Path(tempfile.mkdtemp(prefix="run-", dir=report))
        production = run / "production"
        # All inputs, even stub ABI origins and routing files, are stable snapshots.
        for original in INPUTS:
            target = production / original.relative_to(ROOT)
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(original.read_bytes())
            copies[relative(original)] = sdk.digest(target)
        kotlin_sources = [production / p.relative_to(ROOT) for p in FULL_SOURCES if p.suffix == ".kt"]
        java_sources = [production / XPOSED.relative_to(ROOT)]
        ui_sources, extraction = extract_ui(production)
        summary["settings_extraction"] = extraction
        kotlin_sources.extend(ui_sources)
        collaborators = run / "project-collaborator-stubs"
        collaborators.mkdir()
        for filename, body in STUBS.items():
            target = collaborators / filename
            target.write_text(body, encoding="utf-8")
            (java_sources if target.suffix == ".java" else kotlin_sources).append(target)
        output = run / "classes"
        output.mkdir()
        summary.update({"run_dir": str(run), "output": str(output), "android_sdk": api,
                        "android_jar": str(android), "android_jar_sha256": sdk.digest(android),
                        "kotlin_version": version, "compiler": str(compiler),
                        "compiler_sha256": sdk.digest(compiler), "compose_plugin": str(plugin),
                        "compose_plugin_sha256": sdk.digest(plugin),
                        "classpath_entries": len(classpath), "java": str(java), "javac": str(javac)})
        java_options = ["--release", "17", "-encoding", "UTF-8", "-classpath",
                        os.pathsep.join(map(str, classpath)), "-d", str(output), *map(str, java_sources)]
        javac_args = run / "javac.args"
        javac_args.write_text("\n".join(sdk.arg_quote(v) for v in java_options) + "\n", encoding="utf-8")
        java_command = [str(javac), "@" + str(javac_args)]
        (run / "javac-command.json").write_text(json.dumps(java_command, indent=2), encoding="utf-8")
        summary["status"] = "javac"
        code = run_logged(java_command, run / "javac.log", args.timeout)
        summary["javac_exit_code"] = code
        if code:
            summary["status"] = "javac_failed"
        else:
            xposed_class = output / "de/robv/android/xposed/XC_MethodHook.class"
            if not xposed_class.is_file():
                raise ValueError("javac did not emit actual production XC_MethodHook bytecode")
            summary["real_xposed_bytecode_sha256"] = sdk.digest(xposed_class)
            classpath.append(output)
            options = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn",
                       "-Xplugin=" + str(plugin), "-classpath", os.pathsep.join(map(str, classpath)),
                       "-d", str(output), *map(str, kotlin_sources)]
            argfile = run / "compiler.args"
            argfile.write_text("\n".join(sdk.arg_quote(v) for v in options) + "\n", encoding="utf-8")
            compiler_cp = os.pathsep.join(str(p / "*") for p in dict.fromkeys(p.parent for p in compiler_jars))
            command = [str(java), "-Xmx768m", "-Dfile.encoding=UTF-8", "-cp", compiler_cp,
                       "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)]
            (run / "command.json").write_text(json.dumps(command, indent=2), encoding="utf-8")
            print(f"Kotlin {version}; Android SDK36; real cached Compose/Miuix/DexKit APIs", flush=True)
            summary["status"] = "kotlin"
            code = run_logged(command, run / "compiler.log", args.timeout)
            summary["kotlin_exit_code"] = code
            expected = [f"t/mma/hooks/items/screenshotforward/{p.stem}.class" for p in FEATURE_FILES]
            expected += ["t/mma/ui/miuix/ScreenshotForwardMiuixPageKt.class",
                         "t/mma/ui/miuix/SettingsCardKt.class", "t/mma/ui/miuix/SwitchRowKt.class"]
            missing = [name for name in expected if not (output / name).is_file()]
            summary.update({"expected_classes": expected, "missing_classes": missing,
                            "status": "passed" if code == 0 and not missing else "kotlin_failed"})
            if missing and code == 0:
                code = 2
    except (OSError, ValueError, StopIteration, zipfile.BadZipFile, subprocess.TimeoutExpired) as error:
        summary.update({"status": "check_error", "error": f"{type(error).__name__}: {error}"})
        print(summary["error"], file=sys.stderr)
        code = 2
    finally:
        after = {relative(p): sdk.digest(p) if p.is_file() else None for p in INPUTS}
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
