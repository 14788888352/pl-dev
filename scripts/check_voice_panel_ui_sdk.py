"""Compile the voice-panel UI against real Android/Compose/Miuix, without Gradle.

Run with Python 3.10+: python scripts/check_voice_panel_ui_sdk.py
Default toolchain: discover the nearest ancestor .toolchain directory.
The two full target production Kotlin files and the complete extracted production
VoicePreviewMiuixPage function are compiled unmodified. Project-only collaborators
are explicit temporary stubs; shared settings UI stub signatures are extracted
from production. Android, Compose, Miuix, coroutines, navigationevent and the
modern XC_MethodHook source are real dependencies.
The matching Kotlin Compose compiler plugin must already exist in the cache.
This check is always offline; --offline remains accepted for existing callers.
Evidence, arguments, classpath, bytecode and diagnostics go under build/reports/
voice-panel-ui-sdk. No Gradle entry point, task, daemon or app build is run.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/t/mma"
TARGETS = [MAIN / "ui/miuix" / name for name in (
    "VoicePreviewPanelDialog.kt", "VoicePanelFiles.kt", "VoiceFloatingSettingsDialog.kt")]
TARGETS += [MAIN / "hooks/items/voicepreview" / name for name in (
    "VoiceFloatingPlaybackSession.kt", "VoiceFloatingRuntime.kt", "VoiceFloatingGeometry.kt", "VoiceFloatingPlayerView.kt",
    "VoiceFloatingArtwork.kt", "VoiceFloatingArtworkPicker.kt", "VoicePanelActivityIdentity.kt")]
SETTINGS_PAGE = MAIN / "ui/miuix/MiuixSettingsPagePart09.kt"
PRODUCTION_INPUTS = [*TARGETS, SETTINGS_PAGE,
    MAIN / "ui/miuix/MiuixSettingsPagePart02.kt",
    MAIN / "ui/miuix/MiuixSettingsPagePart20.kt",
    MAIN / "ui/miuix/MiuixSettingsPagePart21.kt",
    MAIN / "ui/miuix/MiuixSettingsPagePart22.kt",
    MAIN / "ui/miuix/MiuixSettingsPage.kt",
    MAIN / "ui/FeatureSettingsProvider.kt",
    MAIN / "hooks/items/voicepreview/VoicePreviewSettings.kt",
    ROOT / "app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java"]

# These signatures intentionally describe only project collaborators. Their
# bodies are never executed and are outside the claims of this compile check.
STUBS = {
    "ProjectDialog.kt": '''package t.mma.ui.miuix
import android.app.Activity
import androidx.compose.runtime.Composable
object VoiceForwardMiuixDialog {
    interface DialogHandle { fun close(); fun isShowing(): Boolean }
    enum class DialogPosition { TOP, CENTER, BOTTOM }
    internal fun show(activity: Activity, onDismiss: () -> Unit,
        content: @Composable (() -> Unit) -> Unit): DialogHandle = TODO()
    fun showListChoices(activity: Activity, title: String, summary: String,
        choices: List<Pair<String, String>>, onSelected: (Int) -> Unit,
        onDismiss: () -> Unit, position: DialogPosition = DialogPosition.BOTTOM,
        searchable: Boolean = false, searchPlaceholder: String = "搜索"): DialogHandle = TODO()
}
''',
    "ProjectLogReflect.kt": '''package t.mma.utils
import java.lang.reflect.Method
object HLog { fun e(message: String, error: Throwable) {} }
object KavaReflector {
    fun declaredMethods(clazz: Class<*>?): List<Method> = TODO()
    fun accessible(method: Method?): Method? = TODO()
}
''',
    "ProjectHookRegistry.kt": '''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member
class HookRegistry {
    fun hook(method: Member, callback: XC_MethodHook): XC_MethodHook.Unhook = TODO()
    companion object { fun get(): HookRegistry = TODO() }
}
''',
    "ProjectStorage.kt": '''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
import java.io.File
object HchatStorage {
    fun preferences(context: Context, name: String): SharedPreferences = TODO()
    fun resourceDirectory(context: Context, feature: String): File = TODO()
}
''',
    "ProjectFloatingApis.kt": '''package t.mma.hooks.api.core
object WeChatApis {
    fun account(): t.mma.hooks.api.contact.WeChatAccountApi? = TODO()
    fun databaseChanges(): t.mma.hooks.api.runtime.WeChatDatabaseListenerApi? = TODO()
}
''',
    "WeChatDatabaseListenerApi.java": '''package t.mma.hooks.api.runtime;
import t.mma.hooks.api.model.DatabaseChange;
public final class WeChatDatabaseListenerApi {
    public interface Listener { void onDatabaseChanged(DatabaseChange change); }
    public final class Subscription { public void unsubscribe() {} }
    public synchronized Subscription subscribe(Listener listener) { return null; }
}
''',
    "ProjectFloatingAccount.kt": '''package t.mma.hooks.api.contact
class WeChatAccountApi { fun selfWxId(): String = TODO(); fun refreshSelfWxId(): String = TODO(); companion object { const val FIELD_WXID = 2 } }
''',
    "ProjectCodec.kt": '''package t.mma.media
open class AudioTransformBridge {
    data class PcmDecodeResult(val code: Int, val sampleRate: Int)
    internal fun autoToMonoPcmWithInfo(audioPath: String?, pcmPath: String?,
        silkSampleRate: Int = 24000): PcmDecodeResult = TODO()
    fun autoToSilk(audioPath: String?, silkPath: String?, hz: Int): Int = TODO()
    fun silkToMp3(silkPath: String?, mp3Path: String?, hz: Int): Int = TODO()
}
''',
    "ProjectHeaders.kt": '''package t.mma.hooks.items.voicepreview
import java.io.File
internal object VoicePanelAudioHeaders {
    fun detect(source: File): String = TODO()
    fun silkInputForCodec(source: File, work: File, cancelled: () -> Boolean = { false }): File? = TODO()
    fun writeWav(pcm: File, target: File, sampleRate: Int) {}
}
''',
    # Compile-time API probes; runtime behavior is covered by the lifecycle suite.
    # The panel API must preserve existing calls and type-check original metadata.
    "VoicePanelForwardApiProbe.kt": '''package voice.panel.sdkcheck
import android.app.Activity
import t.mma.ui.miuix.VoiceForwardMiuixDialog
import t.mma.ui.miuix.VoicePanelAudio
import t.mma.ui.miuix.VoicePreviewPanelDialog
fun legacyPositionalPanel(activity: Activity, prepare: () -> VoicePanelAudio?,
    dismiss: () -> Unit): VoiceForwardMiuixDialog.DialogHandle =
    VoicePreviewPanelDialog.show(activity, 2700, "sender", 0L, true, {}, prepare, dismiss)
fun legacyNamedPanel(activity: Activity, prepare: () -> VoicePanelAudio?,
    dismiss: () -> Unit): VoiceForwardMiuixDialog.DialogHandle =
    VoicePreviewPanelDialog.show(activity = activity, declaredDurationMillis = 2700,
        sender = "sender", sentAtMillis = 0L, takeoverEnabled = true,
        onTakeoverChanged = {}, prepareAudio = prepare, onDismiss = dismiss)
fun forwardPanel(activity: Activity, prepare: () -> VoicePanelAudio?, dismiss: () -> Unit,
    original: (String, Int) -> Unit): VoiceForwardMiuixDialog.DialogHandle =
    VoicePreviewPanelDialog.show(activity = activity, declaredDurationMillis = 2700,
        sender = "sender", sentAtMillis = 0L, takeoverEnabled = true,
        onTakeoverChanged = {}, prepareAudio = prepare, onDismiss = dismiss,
        onForward = { audio -> original(audio.sourcePath, audio.realDurationMillis) })
fun nullableForwardPanel(activity: Activity, prepare: () -> VoicePanelAudio?,
    dismiss: () -> Unit): VoiceForwardMiuixDialog.DialogHandle =
    VoicePreviewPanelDialog.show(activity, 2700, "sender", 0L, true, {}, prepare, dismiss, null)
''',
    "AndroidDocumentApiProbe.kt": '''package voice.panel.sdkcheck
import android.app.Activity
import android.content.Intent
import android.net.Uri
import java.io.File
abstract class AndroidDocumentApiProbe : Activity() {
    fun launchDocument(staged: File) {
        val request = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/wav"
            putExtra(Intent.EXTRA_TITLE, staged.name)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        startActivityForResult(request, 0x4856)
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri: Uri = data?.data ?: return
        if (requestCode == 0x4856 && resultCode == RESULT_OK) {
            contentResolver.openOutputStream(uri, "wt")?.use { it.write(byteArrayOf()) }
        }
    }
}
''',
}


def native_path(path: Path) -> str:
    # The Gradle cache contains paths beyond Windows MAX_PATH. Python's runtime
    # is not always long-path-aware, so use the documented extended file prefix.
    absolute = str(path.resolve())
    return "\\\\?\\" + absolute if os.name == "nt" and not absolute.startswith("\\\\?\\") else absolute


def digest(path: Path) -> str:
    with open(native_path(path), "rb") as stream:
        return hashlib.sha256(stream.read()).hexdigest()


def version_key(value: str) -> tuple:
    return tuple(int(part) if part.isdigit() else part
                 for part in re.findall(r"\d+|[A-Za-z]+", value))


def latest_artifacts(modules: Path, suffix: str) -> list[Path]:
    """Select one version per cached group/artifact, deterministic across runs."""
    selected: dict[tuple[str, str], tuple[str, list[Path]]] = {}
    for file in sorted(modules.glob(f"*/*/*/*/*{suffix}")):
        group, artifact, version = file.relative_to(modules).parts[:3]
        key = (group, artifact)
        current = selected.get(key)
        if current is None or version_key(version) > version_key(current[0]):
            selected[key] = (version, [file])
        elif version == current[0]:
            current[1].append(file)
    return [files[0] for _, files in sorted(selected.values(), key=lambda x: str(x[1][0]))]


def compose_plugin(toolchain: Path, modules: Path, version: str, offline: bool) -> Path:
    name = f"kotlin-compose-compiler-plugin-embeddable-{version}.jar"
    matches = sorted((modules / "org.jetbrains.kotlin" /
        "kotlin-compose-compiler-plugin-embeddable" / version).glob(f"*/{name}"))
    cached = toolchain / "voice-panel-ui-sdk" / name
    if matches:
        return matches[0]
    if cached.is_file():
        return cached
    raise FileNotFoundError(f"Missing cached Compose compiler plugin (offline check): {name}")


def arg_quote(value: str) -> str:
    # Kotlin CLI argfile uses backslash escaping inside quoted arguments.
    return '"' + value.replace("\\", "/").replace('"', '\\"') + '"'


def production_composable(path: Path, name: str, overload: int = 0) -> tuple[str, int]:
    """Extract a complete top-level composable without rewriting its body."""
    text = path.read_text(encoding="utf-8")
    pattern = re.compile(r"^@Composable\n(?:(?:internal|public|private)\s+)?fun "
                         + re.escape(name) + r"\s*\(", re.MULTILINE)
    matches = list(pattern.finditer(text))
    if overload >= len(matches):
        raise ValueError(f"Missing production composable {name}, overload {overload}: {path}")
    start = matches[overload].start()
    end = re.search(r"^}\s*$", text[matches[overload].end():], re.MULTILINE)
    if end is None:
        raise ValueError(f"Missing top-level closing brace for {name}: {path}")
    finish = matches[overload].end() + end.end()
    return text[start:finish].rstrip(), text.count("\n", 0, start) + 1


def extracted_settings_sources(synthetic: Path, report: Path) -> tuple[list[Path], list[dict]]:
    imports = '''package t.mma.ui.miuix
import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import t.mma.ui.FeatureSettingsProvider
import t.mma.preferences.HchatStorage
import t.mma.hooks.items.voicepreview.VoicePreviewSettings
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.blur.Backdrop
'''
    block, line = production_composable(SETTINGS_PAGE, "VoicePreviewMiuixPage")
    # Padding preserves diagnostics at the exact production line numbers.
    prefix_lines = imports.count("\n")
    if prefix_lines >= line:
        raise ValueError("Settings-page function moved above its extraction imports")
    settings = synthetic / SETTINGS_PAGE.name
    content = imports + "\n" * (line - prefix_lines - 1) + block + "\n"
    settings.write_text(content, encoding="utf-8")
    (report / "extracted-VoicePreviewMiuixPage.kt").write_text(content, encoding="utf-8")
    boundaries = []
    stubs = []
    specifications = [
        ("MiuixSettingsPagePart20.kt", "PageScaffold", 0),
        ("MiuixSettingsPagePart20.kt", "SettingsCard", 0),
        ("MiuixSettingsPagePart20.kt", "SwitchRow", 0),
        ("MiuixSettingsPagePart20.kt", "SwitchRow", 1),
        ("MiuixSettingsPagePart21.kt", "ActionRow", 0),
        ("MiuixSettingsPagePart21.kt", "BottomActionBar", 0),
        ("MiuixSettingsPagePart22.kt", "InsetDivider", 0),
    ]
    for filename, name, overload in specifications:
        path = MAIN / "ui/miuix" / filename
        declaration, source_line = production_composable(path, name, overload)
        body_start = re.search(r"\)\s*\{", declaration)
        if body_start is None:
            raise ValueError(f"Missing production composable body for {name}")
        signature = declaration[:body_start.end() - 1].rstrip()
        stubs.append(signature + " { }\n")
        boundaries.append({"source": str(path.relative_to(ROOT)), "line": source_line,
                           "function": name, "overload": overload, "signature": signature})
    rows = synthetic / "ProjectSettingsUi.kt"
    rows.write_text(imports + "\n".join(stubs), encoding="utf-8")
    (report / "project-settings-ui-stubs.kt").write_text(rows.read_text(encoding="utf-8"), encoding="utf-8")
    evidence = {"settings_page_source": str(SETTINGS_PAGE.relative_to(ROOT)),
                "settings_page_first_line": line,
                "settings_page_function_sha256": hashlib.sha256(block.encode("utf-8")).hexdigest(),
                "body_unchanged": True, "project_ui_boundaries": boundaries}
    (report / "settings-extraction.json").write_text(json.dumps(evidence, indent=2), encoding="utf-8")
    colors = synthetic / "ProductionSwitchColors.kt"
    colors.write_text("package t.mma.ui.miuix\nimport androidx.compose.runtime.Composable\n"
        "import top.yukonga.miuix.kmp.basic.SwitchDefaults\nimport top.yukonga.miuix.kmp.theme.MiuixTheme\n" +
        switch_colors() + "\n", encoding="utf-8")
    return [settings, rows, colors, MAIN / "ui/FeatureSettingsProvider.kt"], boundaries


def switch_colors() -> str:
    text = (MAIN / "ui/miuix/MiuixSettingsPagePart02.kt").read_text(encoding="utf-8")
    start = text.index("@Composable\ninternal fun HchatSwitchColors()")
    end = text.index("\n)\n", start) + 2
    return text[start:end]


def discover_toolchain() -> Path:
    for ancestor in (ROOT, *ROOT.parents):
        candidate = ancestor / ".toolchain"
        if candidate.is_dir():
            return candidate
    raise FileNotFoundError("Cached .toolchain directory was not found in repository ancestors")


def document_extension() -> str:
    page = (MAIN / "ui/miuix/MiuixSettingsPage.kt").read_text(encoding="utf-8")
    marker = "internal fun Intent.preferSystemDocumentsUi(context: Context): Intent {"
    start = page.index(marker)
    end = page.index("\n}\n", start) + 2
    return page[start:end]


def compilation_dependency_hashes() -> dict[str, str]:
    """Hash only content passed to Kotlin, not unrelated functions in shared files."""
    full_sources = [*TARGETS, MAIN / "ui/FeatureSettingsProvider.kt",
                    MAIN / "hooks/items/voicepreview/VoicePreviewSettings.kt",
                    ROOT / "app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java"]
    values = {str(path.relative_to(ROOT)): digest(path) for path in full_sources}
    block, _ = production_composable(SETTINGS_PAGE, "VoicePreviewMiuixPage")
    values[str(SETTINGS_PAGE.relative_to(ROOT)) + "::VoicePreviewMiuixPage"] = hashlib.sha256(block.encode()).hexdigest()
    for filename, name, overload in (
        ("MiuixSettingsPagePart20.kt", "PageScaffold", 0),
        ("MiuixSettingsPagePart20.kt", "SettingsCard", 0),
        ("MiuixSettingsPagePart20.kt", "SwitchRow", 0),
        ("MiuixSettingsPagePart20.kt", "SwitchRow", 1),
        ("MiuixSettingsPagePart21.kt", "ActionRow", 0),
        ("MiuixSettingsPagePart21.kt", "BottomActionBar", 0),
        ("MiuixSettingsPagePart22.kt", "InsetDivider", 0),
    ):
        path = MAIN / "ui/miuix" / filename
        declaration, _ = production_composable(path, name, overload)
        signature = declaration[:re.search(r"\)\s*\{", declaration).end() - 1].rstrip()
        values[str(path.relative_to(ROOT)) + f"::{name}[{overload}] signature"] = hashlib.sha256(signature.encode()).hexdigest()
    values["MiuixSettingsPage.kt::preferSystemDocumentsUi"] = hashlib.sha256(document_extension().encode()).hexdigest()
    values["MiuixSettingsPagePart02.kt::HchatSwitchColors"] = hashlib.sha256(switch_colors().encode()).hexdigest()
    return values


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", type=Path, default=None)
    parser.add_argument("--report-dir", type=Path, default=ROOT / "build/reports/voice-panel-ui-sdk")
    parser.add_argument("--offline", action="store_true", default=True, help="Always offline; retained for compatibility")
    parser.add_argument("--timeout", type=int, default=180)
    args = parser.parse_args()
    # Tie the Java SAM boundary to actual source declarations; Kotlin-only function
    # doubles would hide mismatched listener/Subscription names or parameter types.
    listener = (MAIN / "hooks/api/runtime/WeChatDatabaseListenerApi.java").read_text(encoding="utf-8")
    for signature in ("public interface Listener {", "void onDatabaseChanged(DatabaseChange change);",
                      "public final class Subscription {", "public void unsubscribe() {",
                      "public synchronized Subscription subscribe(Listener listener) {"):
        if signature not in listener:
            raise ValueError("Floating listener boundary changed: " + signature)
    account = (MAIN / "hooks/api/contact/WeChatAccountApi.java").read_text(encoding="utf-8")
    for signature in ("public static final int FIELD_WXID = 2;", "public String selfWxId() {", "public String refreshSelfWxId() {"):
        if signature not in account:
            raise ValueError("Floating account boundary changed: " + signature)
    toolchain = (args.toolchain or discover_toolchain()).resolve()
    report = args.report_dir.resolve()
    report.mkdir(parents=True, exist_ok=True)
    java = toolchain / "jdk-21.0.13+9/bin" / ("java.exe" if os.name == "nt" else "java")
    android = toolchain / "android-sdk/platforms/android-36/android.jar"
    lib = toolchain / "gradle-home/wrapper/dists/gradle/95t2qot3w9zc7qvyucd1q8d1m/gradle-9.7.0/lib"
    modules = toolchain / "gradle-home/caches/modules-2/files-2.1"
    compiler = next(lib.glob("kotlin-compiler-embeddable-*.jar"))
    version = compiler.name.removeprefix("kotlin-compiler-embeddable-").removesuffix(".jar")
    stdlib = lib / f"kotlin-stdlib-{version}.jar"
    for file in [java, android, compiler, stdlib, *PRODUCTION_INPUTS]:
        if not file.is_file():
            raise FileNotFoundError(file)
    before = {str(file.relative_to(ROOT)): digest(file) for file in PRODUCTION_INPUTS}
    dependency_before = compilation_dependency_hashes()
    plugin = compose_plugin(toolchain, modules, version, args.offline)
    # Full AAR bytecode is preferred to transformed API jars because Compose's
    # inline functions require their method bodies in JVM IR code generation.
    aars = latest_artifacts(modules, ".aar") + sorted((ROOT / "app/libs").glob("*.aar"))
    jars = [file for file in latest_artifacts(modules, ".jar")
            if file.relative_to(modules).parts[0].startswith(("androidx.", "org.jetbrains.kotlinx"))]
    classpath = [android, stdlib, lib / "annotations-24.0.1.jar"]
    extracted = report / "dependencies"
    extracted.mkdir(exist_ok=True)
    for index, jar in enumerate(jars):
        dest = extracted / f"j{index:03d}-{jar.name}"
        with open(native_path(jar), "rb") as stream:
            dest.write_bytes(stream.read())
        classpath.append(dest)
    evidence = []
    for index, aar in enumerate(aars):
        with zipfile.ZipFile(native_path(aar)) as archive:
            for member in sorted(archive.namelist()):
                if member == "classes.jar" or (member.startswith("libs/") and member.endswith(".jar")):
                    dest = extracted / f"{index:03d}-{aar.stem}-{Path(member).name}"
                    dest.write_bytes(archive.read(member))
                    classpath.append(dest)
                    evidence.append({"aar": str(aar), "member": member, "jar": str(dest)})
    # Explicit guard: the real libraries must be present, not replaced by stubs.
    must_have = {
        "Compose runtime": "androidx/compose/runtime/Composer.class",
        "Compose foundation": "androidx/compose/foundation/CanvasKt.class",
        "Compose UI": "androidx/compose/ui/Modifier.class",
        "Compose Canvas DrawScope": "androidx/compose/ui/graphics/drawscope/DrawScope.class",
        "Compose frame clock": "androidx/compose/runtime/MonotonicFrameClock.class",
        "Compose lifecycle effects": "androidx/compose/runtime/EffectsKt.class",
        "Compose progress semantics": "androidx/compose/ui/semantics/ProgressBarRangeInfo.class",
        "Compose button semantics": "androidx/compose/ui/semantics/Role.class",
        "Miuix Text": "top/yukonga/miuix/kmp/basic/TextKt.class",
        "Miuix Switch": "top/yukonga/miuix/kmp/basic/SwitchKt.class",
        "NavigationEvent Compose": "androidx/navigationevent/compose/NavigationEventHandlerKt.class",
    }
    names = set()
    for file in classpath:
        with zipfile.ZipFile(file) as archive:
            names.update(archive.namelist())
    for label, name in must_have.items():
        if name not in names:
            raise FileNotFoundError(f"Missing real {label} bytecode: {name}")
    print(f"Kotlin {version}; Android SDK36; {len(aars)} cached AARs; {len(classpath)} classpath entries", flush=True)
    print(f"Compose compiler: {plugin}", flush=True)
    print("Targets: " + ", ".join(file.name for file in TARGETS) + "; production VoicePreviewMiuixPage", flush=True)
    (report / "classpath.txt").write_text("\n".join(map(str, classpath)) + "\n", encoding="utf-8")
    (report / "dependencies.json").write_text(json.dumps(evidence, indent=2), encoding="utf-8")
    with tempfile.TemporaryDirectory(prefix="voice-panel-ui-sdk-") as temp:
        synthetic = Path(temp)
        sources = list(TARGETS)
        for name, body in STUBS.items():
            source = synthetic / name
            source.write_text(body, encoding="utf-8")
            sources.append(source)
        # Extract this one unchanged production extension, not the huge settings
        # page. This makes document resolver calls use their real SDK signatures.
        extension = synthetic / "ProductionDocumentsExtension.kt"
        extension.write_text("package t.mma.ui.miuix\nimport android.content.Intent\nimport android.content.Context\n" + document_extension() + "\n", encoding="utf-8")
        settings_sources, settings_boundaries = extracted_settings_sources(synthetic, report)
        sources += [*settings_sources, extension, MAIN / "hooks/items/voicepreview/VoicePreviewSettings.kt",
                    MAIN / "hooks/api/model/DatabaseChange.kt",
                    ROOT / "app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java"]
        output = report / "voice-panel-ui.jar"
        options = ["-jvm-target", "17", "-no-stdlib", "-no-reflect",
                   "-Xplugin=" + str(plugin), "-classpath", os.pathsep.join(map(str, classpath)),
                   "-d", str(output), *map(str, sources)]
        argfile = report / "compiler.args"
        argfile.write_text("\n".join(arg_quote(value) for value in options) + "\n", encoding="utf-8")
        command = [str(java), "-Xmx768m", "-Dfile.encoding=UTF-8", "-cp", str(lib / "*"),
                   "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)]
        (report / "command.json").write_text(json.dumps(command, indent=2), encoding="utf-8")
        result = subprocess.run(command, cwd=ROOT, capture_output=True,
                                encoding="utf-8", errors="replace", timeout=args.timeout)
        log = result.stdout + result.stderr
        (report / "compiler.log").write_text(log, encoding="utf-8")
        print(log, end="", flush=True)
        after = {str(file.relative_to(ROOT)): digest(file) for file in PRODUCTION_INPUTS}
        dependency_after = compilation_dependency_hashes()
        observed_changes = [key for key in before if before[key] != after[key]]
        summary = {"exit_code": result.returncode, "kotlin_version": version,
                   "android_sdk": 36, "compose_plugin": str(plugin),
                   "compose_plugin_sha256": digest(plugin),
                   "sources_sha256_before": before, "sources_sha256_after": after,
                   "production_targets_unchanged": all(before[str(path.relative_to(ROOT))] == after[str(path.relative_to(ROOT))] for path in TARGETS),
                   "observed_whole_source_changes": observed_changes,
                   "compilation_dependencies_sha256_before": dependency_before,
                   "compilation_dependencies_sha256_after": dependency_after,
                   "compilation_dependencies_unchanged": dependency_before == dependency_after,
                   "offline": True, "network_downloads": False,
                   "project_stubs": [*STUBS, "ProjectSettingsUi.kt"], "output": str(output),
                   "settings_page_full_function_compiled": "VoicePreviewMiuixPage",
                   "settings_page_ui_stubs_from_production_signatures": settings_boundaries,
                   "real_android_document_api_probe": True,
                   "real_voice_panel_forward_api_probe": True,
                   "voice_panel_forward_api_probe_cases": ["legacy positional arguments", "legacy named arguments",
                       "optional nullable onForward after onDismiss", "original sourcePath + realDurationMillis callback"],
                   "real_compose_control_apis": ["Canvas/DrawScope/Path/Size", "Role.Button/contentDescription",
                        "TextStyle/FontFamily.Monospace", "full-width Canvas above current/total equal slots",
                         "LaunchedEffect/withFrameNanos/mutableFloatStateOf", "ProgressBarRangeInfo/setProgress/stateDescription",
                         "LocalView visibility and lifecycle registration cleanup"],
                   "controls_behavior_suite": "scripts/test_voice_panel_geometry.py",
                   "device_tested": False,
                   "compile_only": True, "gradle_invoked": False}
        (report / "result.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
        if before != after:
            print("Target files changed during the check; rerun after collaborator edits settle.")
            return 2
        if result.returncode:
            print(f"FAIL: Kotlin compiler exit {result.returncode}; diagnostics: {report / 'compiler.log'}")
            return result.returncode
        print("PASS: unmodified voice-panel targets + real Android SDK36 + Compose/Miuix + Compose compiler plugin")
        print("PASS: ACTION_CREATE_DOCUMENT, startActivityForResult, onActivityResult override, URI output APIs")
        print("PASS: VoicePreviewPanelDialog.show legacy positional/named calls + optional nullable onForward + original source/duration callback")
        print("PASS: complete production VoicePreviewMiuixPage (single authoritative takeover switch + live preference listener)")
        print("PASS: project settings UI stub signatures extracted from production; Miuix scroll/title/blur APIs remain real")
        print("PASS: reference-card layout, played line/remaining sine Canvas, frame clock/visibility cleanup, endpoint times, nickname Ellipsis and progress semantics compile against real Compose/Miuix APIs (offline compile-only; no device claim)")
        print(f"Evidence: {report}")
        return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, ValueError, StopIteration, subprocess.TimeoutExpired) as error:
        print(f"SDK CHECK SETUP ERROR: {type(error).__name__}: {error}", file=sys.stderr)
        raise SystemExit(2)
