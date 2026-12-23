"""Compile full mention-selection sources against cached Android/Compose/Miuix.

Python 3.10+: python scripts/check_mention_selection_sdk.py --offline
No Gradle, APK build, network request, device hook or message send is performed.
Toolchain discovery and classpath helpers come from check_voice_panel_ui_sdk.py.
Complete production sources are copied byte-for-byte to the report before Kotlin
compilation, and before/after SHA256 hashes detect concurrent collaborator edits.
Project-only ABI collaborators below are explicit compile-only stubs; Android,
Compose, Miuix, coroutine, navigationevent, DexKit and XC_MethodHook APIs are real.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import zipfile

import check_voice_panel_ui_sdk as sdk

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/t/mma"
PRODUCTION_SOURCES = [MAIN / relative for relative in (
    "ui/miuix/MentionSelectionDialogs.kt",
    "ui/miuix/MentionDialogPlacement.kt",
    "hooks/items/hiddenat/HiddenAtComposerRuntime.kt",
    "hooks/items/hiddenat/HiddenAtFeature.kt",
    "hooks/items/hiddenat/HiddenAtState.kt",
    "hooks/items/hiddenat/HiddenAtText.kt",
    "hooks/items/mentionextension/MentionMemberDirectory.kt",
    "hooks/items/mentionextension/NativeMentionDraft.kt",
    "hooks/api/ui/NativeChatInputFocus.kt",
    "hooks/items/mentionextension/MentionSelectionMemory.kt",
    "hooks/items/emojiat/EmojiAtRuntime.kt",
    "hooks/items/emojiat/EmojiAtFeature.kt",
    "hooks/items/emojiat/EmojiAtState.kt",
    "hooks/items/emojiat/EmojiAtChoiceQueue.kt",
    "hooks/items/emojiat/EmojiAtLocator.kt",
    "hooks/items/mentionall/MentionAllCommand.kt",
    "hooks/items/mentionall/MentionAllSettings.kt",
    "hooks/items/hideavatar/ChatAvatarBinding.kt",
    "hooks/api/message/OutgoingAtMessageHook.kt",
    "hooks/api/model/WeChatContact.kt",
    "hooks/core/IdleSerialExecutor.kt",
    "dexkit/DexMethodCache.kt",
)] + [ROOT / "app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java"]

# Project collaborators only. These bodies are never executed. In particular,
# the new dialogs, directory, runtime, queue, recipient policies, source merging,
# pending state, native method locators and shared outgoing observer are NOT stubbed.
STUBS = {
    "ProjectCore.kt": '''package t.mma.hooks.core
import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member
import org.luckypray.dexkit.DexKitBridge
class LoadPackageParam { val processName: String = ""; val packageName: String = "" }
class DexKitManager { fun <T> withCurrentBridge(block: (DexKitBridge) -> T): T = TODO() }
class FeatureContext {
    fun hostContext(): Context = TODO()
    fun hostClassLoader(): ClassLoader = TODO()
    fun loadPackageParam(): LoadPackageParam = TODO()
    fun dexKitManager(): DexKitManager = TODO()
}
abstract class BaseFeature {
    abstract fun featureId(): String
    abstract fun name(): String
    open fun isEnabled(context: FeatureContext): Boolean = true
    open fun onFeatureInstall(context: FeatureContext) {}
    open fun onFeatureDestroy(context: FeatureContext) {}
}
object DexInstallScheduler {
    class Installation : java.io.Closeable {
        fun schedule(block: () -> Boolean) {}
        override fun close() {}
    }
    fun installation(id: String, name: String): Installation = TODO()
}
class HookRegistry {
    fun hook(member: Member, callback: XC_MethodHook): XC_MethodHook.Unhook = TODO()
    fun unhook(handle: XC_MethodHook.Unhook) {}
    companion object { fun get(): HookRegistry = TODO() }
}
''',
    "ProjectStorage.kt": '''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
object HchatStorage {
    fun preferences(context: Context, name: String): SharedPreferences = TODO()
    fun runtimePreferences(context: Context, name: String): SharedPreferences = TODO()
}
''',
    "ProjectSend.kt": '''package t.mma.hooks.items.script
object ScriptSendButtonHook {
    class Subscription { fun unsubscribe() {} }
    fun installDraftClick(context: t.mma.hooks.core.FeatureContext): Boolean = TODO()
    fun draftButton(footer: android.view.View): android.view.View? = TODO()
    fun bindDraft(footer: android.view.View, send: () -> Boolean): Subscription? = TODO()
}
''',
    "ProjectWeChatApis.kt": '''package t.mma.hooks.api.core
import android.app.Activity
import t.mma.hooks.api.model.WeChatContact
object WeChatApis {
    fun version(): VersionApi? = TODO()
    fun contact(): ContactDomain = TODO()
    fun messages(): MessageApi? = TODO()
    fun chatPage(): ChatPageApi? = TODO()
    fun currentActivity(): CurrentActivityApi? = TODO()
}
class VersionApi { fun versionName(): String = TODO(); fun versionCode(): Long = TODO() }
class ContactDomain {
    fun account(): AccountApi? = TODO()
    fun contacts(): ContactApi? = TODO()
    fun chatrooms(): ChatroomApi? = TODO()
}
class AccountApi { fun selfWxId(): String? = TODO() }
class ContactApi {
    fun getGroupMemberIds(talker: String): List<String> = TODO()
    fun getGroupMemberDisplayName(talker: String, id: String): String? = TODO()
    fun getDisplayName(id: String): String? = TODO()
    fun getGroupMemberRoomDisplayNames(talker: String): Map<String, String> = TODO()
    fun getContactsByIds(ids: List<String>): List<WeChatContact> = TODO()
}
class ChatroomApi { fun getMemberIds(talker: String): List<String> = TODO() }
class MessageApi {
    fun canSendXml(): Boolean = TODO()
    fun sendAppMsgXmlWithLocalId(talker: String, xml: String): Long = TODO()
}
class ChatPageApi { fun currentTalker(): String? = TODO() }
class CurrentActivityApi { fun currentActivity(): Activity? = TODO() }
''',
    "ProjectVersion.kt": '''package t.mma.hooks.api.runtime
object WeChatVersionApi {
    fun buildCacheKey(context: android.content.Context, loader: ClassLoader): String = TODO()
}
''',
    "ProjectReflectLog.kt": '''package t.mma.utils
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
object HLog {
    fun i(message: String) {}
    fun e(message: String) {}
    fun e(message: String, error: Throwable) {}
}
object KavaReflector {
    fun loadClass(name: String?, loader: ClassLoader?): Class<*>? = TODO()
    fun declaredConstructors(clazz: Class<*>?): List<Constructor<*>> = TODO()
    fun declaredMethods(clazz: Class<*>?): List<Method> = TODO()
    fun declaredFields(clazz: Class<*>?): List<Field> = TODO()
    fun findMethodRecursive(clazz: Class<*>?, name: String?, vararg parameters: Class<*>): Method? = TODO()
    fun findFieldRecursive(clazz: Class<*>?, name: String?): Field? = TODO()
    fun isStatic(method: Method?): Boolean = TODO()
    fun isStatic(field: Field?): Boolean = TODO()
    fun isAbstract(method: Method?): Boolean = TODO()
    fun readField(receiver: Any?, name: String?): Any? = TODO()
    fun readField(field: Field?, receiver: Any?): Any? = TODO()
    fun writeField(receiver: Any?, name: String?, value: Any?): Boolean = TODO()
    fun invokeMethod(receiver: Any?, name: String?, vararg args: Any?): Any? = TODO()
    fun invokeOrThrow(method: Method?, receiver: Any?, vararg args: Any?): Any? = TODO()
}
''',
    "ProjectLegacyLog.kt": '''package h.Hchat.utils
object HLog { fun e(message: String, error: Throwable) {} }
''',
    "ProjectDialogHost.kt": '''package t.mma.ui.miuix
import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
object VoiceForwardMiuixDialog {
    interface DialogHandle { fun close(); fun isShowing(): Boolean }
    internal fun show(activity: Activity, onDismiss: () -> Unit,
        content: @Composable (() -> Unit) -> Unit): DialogHandle = TODO()
}
suspend fun loadAvatarBitmap(wxId: String, primary: String, backup: String): ImageBitmap? = TODO()
''',
    "ProjectRoundAvatar.kt": '''package t.mma.hooks.items.roundavatar
object RoundAvatarSettings {
    fun enabled(context: android.content.Context): Boolean = TODO()
    fun radiusFactor(context: android.content.Context): Float = TODO()
}
''',
    "MentionSelectionApiProbe.kt": '''package mention.selection.sdkcheck
import android.app.Activity
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.hiddenat.HiddenAtComposerRuntime
import t.mma.hooks.items.hiddenat.HiddenAtRuntime
import t.mma.hooks.items.mentionextension.MentionMemberDirectory
import t.mma.hooks.items.mentionextension.MentionSelectionMemory
import t.mma.ui.miuix.MentionSelectionDialogs
import t.mma.ui.miuix.VoiceForwardMiuixDialog
fun composer(activity: Activity): VoiceForwardMiuixDialog.DialogHandle =
    MentionSelectionDialogs.showComposer(activity,
        initialMembers = listOf(MentionSelectionDialogs.Member("id", "name", "primary", "backup")),
        loadMembers = { MentionMemberDirectory.load("room@chatroom") },
        isValid = { true }, onSend = { _, members -> members.isNotEmpty() },
        memoryAccount = "self", memoryTalker = "room@chatroom")
fun composerLegacy(activity: Activity): VoiceForwardMiuixDialog.DialogHandle =
    MentionSelectionDialogs.showComposer(activity, emptyList(), { emptyList() }, { true }, { _, _ -> true }, {})
fun memberDefaults(activity: Activity): VoiceForwardMiuixDialog.DialogHandle =
    MentionSelectionDialogs.showMembers(activity, loadMembers = { emptyList() },
        isValid = { true }, onSelected = {})
fun memberExplicit(activity: Activity): VoiceForwardMiuixDialog.DialogHandle =
    MentionSelectionDialogs.showMembers(activity, initialMembers = emptyList(),
        loadMembers = { emptyList() }, isValid = { true }, confirmText = "发送", onSelected = {}, onDismiss = {},
        memoryAccount = "self", memoryTalker = "room@chatroom")
internal fun memory(context: android.content.Context): Boolean {
    val previous: List<String>? = MentionSelectionMemory.load(context, "anonymous", "self", "room@chatroom")
    return MentionSelectionMemory.save(context, "emoji", "self", "room@chatroom", previous.orEmpty())
}
fun firstLayer(activity: Activity): VoiceForwardMiuixDialog.DialogHandle =
    MentionSelectionDialogs.showEmojiChoices(activity, onSelected = {}, onDismiss = {})
internal fun directSend(context: FeatureContext, sender: HiddenAtRuntime): Boolean {
    val composer = HiddenAtComposerRuntime(context, sender)
    composer.install(); composer.destroy()
    return sender.sendSelected("room@chatroom", "content", listOf("id"))
}
''',
}

REAL_APIS = {
    "Compose runtime": "androidx/compose/runtime/Composer.class",
    "Compose foundation": "androidx/compose/foundation/CanvasKt.class",
    "Compose UI": "androidx/compose/ui/Modifier.class",
    "Compose BasicTextField": "androidx/compose/foundation/text/BasicTextFieldKt.class",
    "Miuix Text": "top/yukonga/miuix/kmp/basic/TextKt.class",
    "Miuix Checkbox": "top/yukonga/miuix/kmp/basic/CheckboxKt.class",
    "Miuix WindowDialog": "top/yukonga/miuix/kmp/extra/WindowDialogKt.class",
    "NavigationEvent Compose": "androidx/navigationevent/compose/NavigationEventHandlerKt.class",
    "Coroutines": "kotlinx/coroutines/Dispatchers.class",
    "DexKit": "org/luckypray/dexkit/DexKitBridge.class",
}


def dependencies(toolchain: Path, report: Path) -> tuple[Path, Path, str, Path, list[Path]]:
    java = toolchain / "jdk-21.0.13+9/bin" / ("java.exe" if os.name == "nt" else "java")
    android = toolchain / "android-sdk/platforms/android-36/android.jar"
    lib = toolchain / "gradle-home/wrapper/dists/gradle/95t2qot3w9zc7qvyucd1q8d1m/gradle-9.7.0/lib"
    modules = toolchain / "gradle-home/caches/modules-2/files-2.1"
    compiler = next(lib.glob("kotlin-compiler-embeddable-*.jar"))
    version = compiler.name.removeprefix("kotlin-compiler-embeddable-").removesuffix(".jar")
    stdlib = lib / f"kotlin-stdlib-{version}.jar"
    plugin = sdk.compose_plugin(toolchain, modules, version, True)
    for path in (java, android, compiler, stdlib, plugin):
        if not path.is_file():
            raise FileNotFoundError(path)
    classpath = [android, stdlib, lib / "annotations-24.0.1.jar"]
    extracted = report / "dependencies"
    extracted.mkdir(exist_ok=True)
    evidence = []
    jars = [file for file in sdk.latest_artifacts(modules, ".jar")
            if file.relative_to(modules).parts[0].startswith(("androidx.", "org.jetbrains.kotlinx"))]
    for index, jar in enumerate(jars):
        target = extracted / f"j{index:03d}-{jar.name}"
        with open(sdk.native_path(jar), "rb") as stream:
            target.write_bytes(stream.read())
        classpath.append(target)
        evidence.append({"jar": str(jar), "copied": str(target)})
    aars = sdk.latest_artifacts(modules, ".aar") + sorted((ROOT / "app/libs").glob("*.aar"))
    for index, aar in enumerate(aars):
        with zipfile.ZipFile(sdk.native_path(aar)) as archive:
            for member in sorted(archive.namelist()):
                if member == "classes.jar" or (member.startswith("libs/") and member.endswith(".jar")):
                    target = extracted / f"{index:03d}-{aar.stem}-{Path(member).name}"
                    target.write_bytes(archive.read(member))
                    classpath.append(target)
                    evidence.append({"aar": str(aar), "member": member, "jar": str(target)})
    names = set()
    for file in classpath:
        with zipfile.ZipFile(file) as archive:
            names.update(archive.namelist())
    for label, name in REAL_APIS.items():
        if name not in names:
            raise FileNotFoundError(f"Missing real {label} bytecode: {name}")
    (report / "classpath.txt").write_text("\n".join(map(str, classpath)) + "\n", encoding="utf-8")
    (report / "dependencies.json").write_text(json.dumps(evidence, indent=2), encoding="utf-8")
    return java, lib, version, plugin, classpath


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--report-dir", type=Path, default=ROOT / "build/reports/mention-selection-sdk")
    parser.add_argument("--offline", action="store_true", default=True)
    parser.add_argument("--timeout", type=int, default=180)
    args = parser.parse_args()
    toolchain = (args.toolchain or sdk.discover_toolchain()).resolve()
    report = args.report_dir.resolve()
    report.mkdir(parents=True, exist_ok=True)
    for file in PRODUCTION_SOURCES:
        if not file.is_file():
            raise FileNotFoundError(file)
    before = {str(file.relative_to(ROOT)): sdk.digest(file) for file in PRODUCTION_SOURCES}
    java, lib, version, plugin, classpath = dependencies(toolchain, report)
    production = report / "production"
    collaborators = report / "project-collaborator-stubs"
    collaborators.mkdir(exist_ok=True)
    sources = []
    for original in PRODUCTION_SOURCES:
        target = production / original.relative_to(ROOT)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(original.read_bytes())
        sources.append(target)
    copied = {str(file.relative_to(ROOT)): sdk.digest(production / file.relative_to(ROOT)) for file in PRODUCTION_SOURCES}
    for filename, content in STUBS.items():
        target = collaborators / filename
        target.write_text(content, encoding="utf-8")
        sources.append(target)
    output = report / "mention-selection.jar"
    options = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-Xplugin=" + str(plugin),
               "-classpath", os.pathsep.join(map(str, classpath)), "-d", str(output), *map(str, sources)]
    argfile = report / "compiler.args"
    argfile.write_text("\n".join(sdk.arg_quote(value) for value in options) + "\n", encoding="utf-8")
    command = [str(java), "-Xmx768m", "-Dfile.encoding=UTF-8", "-cp", str(lib / "*"),
               "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)]
    (report / "command.json").write_text(json.dumps(command, indent=2), encoding="utf-8")
    print(f"Kotlin {version}; Android SDK36; {len(classpath)} real cached classpath entries", flush=True)
    print("Full production targets: " + ", ".join(file.name for file in PRODUCTION_SOURCES), flush=True)
    result = subprocess.run(command, cwd=ROOT, capture_output=True, encoding="utf-8", errors="replace", timeout=args.timeout)
    log = result.stdout + result.stderr
    (report / "compiler.log").write_text(log, encoding="utf-8")
    print(log, end="", flush=True)
    after = {str(file.relative_to(ROOT)): sdk.digest(file) for file in PRODUCTION_SOURCES}
    unchanged = before == copied == after
    summary = {"exit_code": result.returncode, "kotlin_version": version, "android_sdk": 36,
               "compose_plugin": str(plugin), "compose_plugin_sha256": sdk.digest(plugin),
               "sources_sha256_before": before, "compiled_copy_sha256": copied, "sources_sha256_after": after,
               "production_sources_unchanged": unchanged, "full_production_sources": list(before),
               "project_collaborator_stubs": list(STUBS), "real_library_apis": REAL_APIS,
               "output": str(output), "compile_only": True, "device_tested": False,
               "offline": True, "network_downloads": False, "gradle_invoked": False}
    (report / "result.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    if not unchanged:
        print("Production sources changed during check; rerun after collaborator edits settle.")
        return 2
    if result.returncode:
        print(f"FAIL: Kotlin compiler exit {result.returncode}; diagnostics: {report / 'compiler.log'}")
        return result.returncode
    print("PASS: complete mention dialogs/runtime/directory + actual queue/source/recipient policies compiled")
    print("PASS: real Android SDK36 + Compose/Miuix + coroutine/navigationevent/DexKit APIs + Compose compiler")
    print("PASS: explicit project-only collaborator stubs; no Gradle, APK, device execution or sends")
    print(f"Evidence: {report}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, ValueError, StopIteration, subprocess.TimeoutExpired) as error:
        print(f"SDK CHECK SETUP ERROR: {type(error).__name__}: {error}", file=sys.stderr)
        raise SystemExit(2)
