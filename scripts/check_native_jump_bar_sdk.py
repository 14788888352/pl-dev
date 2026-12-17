"""Compile the complete native jump-bar/header owner against real cached SDK APIs.

Python 3.10+: python scripts/check_native_jump_bar_sdk.py --offline
No Gradle, downloads, APK build, hooks or device execution. Entire production
ChatHeaderMount.kt (including HeaderRuntime), NativeNewMessageChipPosition.kt,
and the presentation/lifecycle collaborators below are copied byte-for-byte.
The production modern XC_MethodHook.java is actually compiled with javac, not
merely supplied to Kotlin's Java source resolver. Project-only collaborators
are explicit compile-only ABI stubs, not Android or Xposed replacements.

Discovery supports ancestor .toolchain, JAVA/JAVA_HOME, KOTLIN_LIB_DIR (multiple
directories separated by os.pathsep), ANDROID_JAR/ANDROID_SDK_ROOT/ANDROID_HOME,
and existing Gradle caches on Windows/Linux. No fixed user path is required.
Persistent source copies, stub boundaries, commands, logs, classes and JSON
results are written under build/reports/native-jump-bar-sdk by default.
This is full-file compile-only coverage, not an Android layout/behavior test.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

import check_voice_panel_ui_sdk as sdk

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/t/mma"
FLOATING = MAIN / "hooks/items/floatingchat"
PRODUCTION_SOURCES = [FLOATING / name for name in (
    "ChatHeaderMount.kt", "NativeNewMessageChipPosition.kt", "NativeJumpBarHeaderPosition.kt",
    "FloatingChatHeaderCapsule.kt", "FloatingChatActionBarBackgrounds.kt",
    "FloatingChatCardVisuals.kt", "FloatingChatHeaderShadow.kt",
    "FloatingChatOpacity.kt", "HeaderPresentationWatch.kt",
)] + [MAIN / "hooks/core/FeatureResourceScope.kt",
      MAIN / "hooks/api/model/WeChatContact.kt",
      ROOT / "app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java"]

# These are compile-only project service boundaries, never host/SDK replacements.
# Their bodies are never executed. Statistics business/database/dialog behavior
# and scheduler/config/reflection implementations are outside this check.
STUBS = {
    "ProjectCore.kt": '''package t.mma.hooks.core
import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member
import t.mma.preferences.ConfigStore
open class BaseFeature
class FeatureContext {
    fun hostContext(): Context = TODO()
    fun hostClassLoader(): ClassLoader = TODO()
    fun configStore(): ConfigStore = TODO()
}
object DexInstallScheduler {
    enum class Stage { EARLY, BRIDGE, WARMUP }
    class Installation : AutoCloseable {
        fun schedule(installer: () -> Boolean) {}
        override fun close() {}
    }
    fun installation(key: String, label: String = key, stage: Stage = Stage.BRIDGE,
        priority: Int = 0): Installation = TODO()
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
    fun preferences(context: Context, name: String): SharedPreferences = TODO()
}
class ConfigStore {
    fun getGlobalBoolean(key: String, def: Boolean): Boolean = TODO()
}
''',
    "ProjectReflectLog.kt": '''package t.mma.utils
import java.lang.reflect.Field
import java.lang.reflect.Method
object HLog {
    @JvmStatic fun e(message: String) {}
    @JvmStatic fun e(message: String, throwable: Throwable?) {}
}
object KavaReflector {
    @JvmStatic fun loadClass(name: String?, classLoader: ClassLoader?): Class<*>? = TODO()
    @JvmStatic fun findMethodRecursive(clazz: Class<*>?, name: String?,
        vararg parameterTypes: Class<*>): Method? = TODO()
    @JvmStatic fun findDeclaredMethod(clazz: Class<*>?, name: String?,
        vararg parameterTypes: Class<*>): Method? = TODO()
    @JvmStatic fun findFieldRecursive(clazz: Class<*>?, name: String?): Field? = TODO()
}
''',
    "ProjectStatistics.kt": '''package t.mma.hooks.items.floatingchat
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import t.mma.hooks.api.model.WeChatContact
internal class GroupMemberStatisticsRuntime(private val changed: () -> Unit) : AutoCloseable {
    fun stop() {}
    fun bind(view: ViewGroup, enabled: Boolean, friendsOnly: Boolean = false): String? = TODO()
    fun loadMembers(onLoaded: (List<WeChatContact>?, Throwable?) -> Unit) {}
    override fun close() {}
    companion object {
        const val KEY = "floating_chat_header_member_statistics_enabled"
        const val COLOR_KEY = "floating_chat_header_member_statistics_color"
        const val HEADER_COLOR_KEY = "floating_chat_header_capsule_color"
        const val DEFAULT_HEADER_COLOR = 0xE6F7F7F7.toInt()
        const val FRIENDS_ONLY_KEY = "floating_chat_header_member_statistics_friends_only"
        const val DEFAULT_COLOR = 0xB3F7F7F7.toInt()
    }
}
internal class GroupMemberStatisticsSurface {
    fun setMemberLoader(loader: (ViewGroup) -> Unit) {}
    fun apply(header: ViewGroup, title: TextView?, text: String?, colorOverride: Int? = null,
        onClick: (() -> Unit)? = null) {}
    fun restore(header: ViewGroup) {}
    fun needsRecovery(header: ViewGroup): Boolean = TODO()
    fun label(header: ViewGroup): View? = TODO()
    fun showMembers(context: Context, members: List<WeChatContact>) {}
    fun clear() {}
}
class FloatingChatHeaderFeature {
    companion object { const val ID = "floating_chat_header" }
}
''',
    "WeChatApis.java": '''package t.mma.hooks.api.core;
import t.mma.hooks.api.ui.WeChatCurrentActivityApi;
import t.mma.hooks.api.runtime.WeChatVersionApi;
public final class WeChatApis {
    public static WeChatCurrentActivityApi currentActivity() { return null; }
    public static WeChatVersionApi version() { return null; }
}
''',
    "WeChatCurrentActivityApi.java": '''package t.mma.hooks.api.ui;
import android.app.Activity;
public final class WeChatCurrentActivityApi {
    public Activity currentActivity() { return null; }
}
''',
    "WeChatVersionApi.java": '''package t.mma.hooks.api.runtime;
public final class WeChatVersionApi {
    public String versionName() { return null; }
    public long versionCode() { return 0L; }
}
''',
}
ABI_ORIGINS = [MAIN / relative for relative in (
    "hooks/core/BaseFeature.kt", "hooks/core/FeatureContext.kt",
    "hooks/core/DexInstallScheduler.kt", "hooks/core/HookRegistry.kt",
    "preferences/HchatStorage.kt", "preferences/ConfigStore.kt",
    "utils/HLog.java", "utils/KavaReflector.kt",
    "hooks/items/floatingchat/GroupMemberStatisticsRuntime.kt",
    "hooks/items/floatingchat/GroupMemberStatisticsSurface.kt",
    "hooks/items/floatingchat/FloatingChatHeaderFeature.kt",
    "hooks/api/core/WeChatApis.java", "hooks/api/ui/WeChatCurrentActivityApi.java",
    "hooks/api/runtime/WeChatVersionApi.java",
)]


def relative(path: Path) -> str:
    return path.relative_to(ROOT).as_posix()


def source_hashes(paths: list[Path]) -> dict[str, str]:
    return {relative(path): sdk.digest(path) for path in paths}


def existing_toolchains(explicit: Path | None) -> list[Path]:
    if explicit is not None:
        if not explicit.is_dir():
            raise FileNotFoundError(explicit)
        return [explicit.resolve()]
    return list(dict.fromkeys((ancestor / ".toolchain").resolve()
                for ancestor in (ROOT, *ROOT.parents)
                if (ancestor / ".toolchain").is_dir()))


def discover_jdk(toolchains: list[Path]) -> tuple[Path, Path]:
    executable = "java.exe" if os.name == "nt" else "java"
    javac_name = "javac.exe" if os.name == "nt" else "javac"
    candidates = []
    if os.environ.get("JAVA"):
        candidates.append(Path(os.environ["JAVA"]))
    if os.environ.get("JAVA_HOME"):
        candidates.append(Path(os.environ["JAVA_HOME"]) / "bin" / executable)
    candidates += [p for tc in toolchains for p in sorted(tc.glob(f"jdk*/bin/{executable}"), reverse=True)]
    found = shutil.which(executable)
    if found:
        candidates.append(Path(found).resolve())
    for candidate in candidates:
        candidate = candidate.resolve()
        javac = candidate.with_name(javac_name)
        if candidate.is_file() and javac.is_file():
            return candidate, javac
    raise FileNotFoundError("Existing JDK with java + javac required (JAVA_HOME or ancestor .toolchain)")


def discover_compiler(toolchains: list[Path]) -> tuple[list[Path], Path, str, Path, Path]:
    folders = [Path(value) for value in os.environ.get("KOTLIN_LIB_DIR", "").split(os.pathsep) if value]
    configured = list(folders)
    for tc in toolchains:
        folders += [tc / "folded-kotlin", tc / "kotlin/lib"]
        folders += sorted((tc / "gradle-home/wrapper/dists").glob("**/lib"))
    folders += [Path("/tmp/pl-kotlin-libs")]
    gradle_homes = [tc / "gradle-home" for tc in toolchains]
    gradle_homes.append(Path(os.environ.get("GRADLE_USER_HOME", str(Path.home() / ".gradle"))))
    modules = [home / "caches/modules-2/files-2.1" for home in gradle_homes]
    for home in gradle_homes:
        folders += sorted((home / "wrapper/dists").glob("**/lib"))
    candidates = [p for folder in folders if folder.is_dir()
                  for p in sorted(folder.glob("kotlin-compiler-embeddable-*.jar"), reverse=True)
                  if not any(part in p.name for part in ("sources", "javadoc"))]
    candidates += [p for cache in modules for p in sorted(
        (cache / "org.jetbrains.kotlin/kotlin-compiler-embeddable").glob("*/*/*.jar"), reverse=True)
        if not any(part in p.name for part in ("sources", "javadoc"))]
    for compiler in candidates:
        version = compiler.name.removeprefix("kotlin-compiler-embeddable-").removesuffix(".jar")
        libraries = list(dict.fromkeys([compiler.parent, *configured]))
        jars = list(dict.fromkeys(p.resolve() for folder in libraries for p in sorted(folder.glob("*.jar"))))
        # A modules-only cache separates each artifact into its own hash directory.
        if compiler.parent.parent.parent.name == "kotlin-compiler-embeddable":
            names = ("kotlin-stdlib", "kotlin-reflect", "kotlin-script-runtime", "kotlin-daemon-embeddable")
            for cache in modules:
                jars += [p.resolve() for name in names for p in
                         (cache / "org.jetbrains.kotlin" / name / version).glob(f"*/{name}-{version}.jar")]
                jars += [p.resolve() for group, artifact in (("org.jetbrains", "annotations"),
                         ("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm"), ("org.jetbrains.intellij.deps", "trove4j"))
                         for p in (cache / group / artifact).glob("*/*/*.jar")
                         if not any(part in p.name for part in ("sources", "javadoc"))]
            jars = list(dict.fromkeys(jars))
        stdlib = next((p for p in jars if p.name == f"kotlin-stdlib-{version}.jar"), None)
        annotations = next((p for p in jars if re.fullmatch(r"annotations-[\d.]+\.jar", p.name)), None)
        if stdlib is not None and annotations is not None:
            return jars, compiler.resolve(), version, stdlib, annotations
    raise FileNotFoundError("Cached Kotlin compiler + matching stdlib + annotations required; set KOTLIN_LIB_DIR")


def discover_android(toolchains: list[Path], explicit: Path | None) -> tuple[Path, int | None]:
    override = explicit or (Path(os.environ["ANDROID_JAR"]) if os.environ.get("ANDROID_JAR") else None)
    if override:
        candidates = [override]
    else:
        homes = [Path(os.environ[key]) for key in ("ANDROID_SDK_ROOT", "ANDROID_HOME") if os.environ.get(key)]
        homes += [tc / "android-sdk" for tc in toolchains]
        homes += [Path("/usr/lib/android-sdk"), Path.home() / "Android/Sdk"]
        candidates = [p for home in homes for p in home.glob("platforms/android-*/android.jar")]
        # Prefer the explicitly requested real API36, then newer installed APIs.
        candidates.sort(key=lambda p: (p.parent.name != "android-36", p.parent.name))
    for path in candidates:
        version = re.fullmatch(r"android-(\d+)", path.parent.name)
        api = int(version[1]) if version else None
        if not path.is_file() or (api is not None and api < 36):
            continue
        with zipfile.ZipFile(sdk.native_path(path)) as archive:
            required = {"android/view/View.class", "android/view/WindowInsets$Type.class",
                        "android/widget/FrameLayout$LayoutParams.class", "android/content/res/Resources.class"}
            if not required.issubset(archive.namelist()):
                raise ValueError(f"Real Android SDK bytecode missing: {path}")
        return path.resolve(), api
    raise FileNotFoundError("Existing real Android API36+ android.jar required (ANDROID_JAR or ancestor SDK)")


def run_logged(command: list[str], log_path: Path, timeout: int) -> int:
    # Use a regular file rather than PIPE: also works with Windows named-pipe confinement.
    with log_path.open("w", encoding="utf-8") as stream:
        result = subprocess.run(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT, timeout=timeout)
    print(log_path.read_text(encoding="utf-8", errors="replace"), end="", flush=True)
    return result.returncode


def check_stub_origins() -> None:
    """Fail clearly on changed public ABI rather than silently compiling invented services."""
    expected = {
        "hooks/api/core/WeChatApis.java": (
            "public static WeChatCurrentActivityApi currentActivity()",
            "public static WeChatVersionApi version()"),
        "hooks/api/ui/WeChatCurrentActivityApi.java": ("public Activity currentActivity()",),
        "hooks/api/runtime/WeChatVersionApi.java": (
            "public String versionName()",
            "public long versionCode()"),
        "hooks/items/floatingchat/GroupMemberStatisticsRuntime.kt": (
            "fun bind(view: ViewGroup, enabled: Boolean, friendsOnly: Boolean = false): String?",
            "fun loadMembers(onLoaded: (List<WeChatContact>?, Throwable?) -> Unit)"),
        "hooks/items/floatingchat/GroupMemberStatisticsSurface.kt": (
            "fun setMemberLoader(loader: (ViewGroup) -> Unit)",
            "fun apply(header: ViewGroup, title: TextView?, text: String?, colorOverride: Int? = null, onClick: (() -> Unit)? = null)",
            "fun showMembers(context: Context, members: List<WeChatContact>)"),
    }
    for path, signatures in expected.items():
        body = re.sub(r"\s+", " ", (MAIN / path).read_text(encoding="utf-8"))
        for signature in signatures:
            if signature not in body:
                raise ValueError(f"Project stub ABI needs review: {path}: {signature}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--android-jar", type=Path)
    parser.add_argument("--report-dir", type=Path, default=ROOT / "build/reports/native-jump-bar-sdk")
    parser.add_argument("--offline", action="store_true", default=True, help="Always offline; compatibility flag")
    parser.add_argument("--timeout", type=int, default=180, help="Timeout seconds per compiler process")
    args = parser.parse_args()
    if args.timeout <= 0:
        parser.error("--timeout must be positive")
    report = args.report_dir.resolve()
    report.mkdir(parents=True, exist_ok=True)
    summary = {"status": "setup", "exit_code": 2, "compile_only": True,
               "full_header_compiled": False, "full_production_sources": list(map(relative, PRODUCTION_SOURCES)),
               "project_collaborator_stubs": list(STUBS), "offline": True, "network_downloads": False,
               "gradle_invoked": False, "device_tested": False, "timeout_seconds": args.timeout,
               "classpath_separator": os.pathsep, "report_dir": str(report)}
    before: dict[str, str] = {}
    origins: dict[str, str] = {}
    copied: dict[str, str] = {}
    code = 2
    try:
        before = source_hashes(PRODUCTION_SOURCES)
        origins = source_hashes(ABI_ORIGINS)
        check_stub_origins()
        toolchains = existing_toolchains(args.toolchain)
        java, javac = discover_jdk(toolchains)
        compiler_jars, compiler, version, stdlib, annotations = discover_compiler(toolchains)
        android, android_api = discover_android(toolchains, args.android_jar)
        summary.update({"toolchains": list(map(str, toolchains)), "java": str(java), "javac": str(javac),
                        "kotlin_version": version, "compiler": str(compiler), "android_sdk": android_api,
                        "android_jar": str(android), "android_jar_sha256": sdk.digest(android),
                        "compiler_sha256": sdk.digest(compiler), "real_xposed_api": relative(PRODUCTION_SOURCES[-1]),
                        "real_xposed_api_sha256": before[relative(PRODUCTION_SOURCES[-1])]})
        # Unique persistent run directories avoid stale bytecode and overlapping runs.
        run = Path(tempfile.mkdtemp(prefix="run-", dir=report))
        summary["run_dir"] = str(run)
        production = run / "production"
        collaborators = run / "project-collaborator-stubs"
        collaborators.mkdir(parents=True)
        kotlin_sources, java_sources = [], []
        for original in PRODUCTION_SOURCES:
            target = production / original.relative_to(ROOT)
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(original.read_bytes())
            copied[relative(original)] = sdk.digest(target)
            (java_sources if target.suffix == ".java" else kotlin_sources).append(target)
        for name, content in STUBS.items():
            target = collaborators / name
            target.write_text(content, encoding="utf-8")
            (java_sources if target.suffix == ".java" else kotlin_sources).append(target)
        output = run / "classes"
        output.mkdir()
        java_args = ["--release", "17", "-encoding", "UTF-8", "-classpath", str(android),
                     "-d", str(output), *map(str, java_sources)]
        javac_argfile = run / "javac.args"
        javac_argfile.write_text("\n".join(sdk.arg_quote(value) for value in java_args) + "\n", encoding="utf-8")
        javac_command = [str(javac), "@" + str(javac_argfile)]
        (run / "javac-command.json").write_text(json.dumps(javac_command, indent=2), encoding="utf-8")
        summary["status"] = "javac"
        java_code = run_logged(javac_command, run / "javac.log", args.timeout)
        summary["javac_exit_code"] = java_code
        if java_code:
            code = java_code
            summary["status"] = "javac_failed"
        else:
            xposed = output / "de/robv/android/xposed/XC_MethodHook.class"
            if not xposed.is_file():
                raise ValueError("Production XC_MethodHook bytecode was not emitted by javac")
            classpath = [android, stdlib, annotations, output]
            (run / "classpath.txt").write_text("\n".join(map(str, classpath)) + "\n", encoding="utf-8")
            options = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn",
                       "-classpath", os.pathsep.join(map(str, classpath)),
                       "-d", str(output), *map(str, kotlin_sources)]
            argfile = run / "compiler.args"
            argfile.write_text("\n".join(sdk.arg_quote(value) for value in options) + "\n", encoding="utf-8")
            compiler_cp = os.pathsep.join(str(folder / "*") for folder in
                                        dict.fromkeys(path.parent for path in compiler_jars))
            command = [str(java), "-Xmx768m", "-Dfile.encoding=UTF-8", "-cp", compiler_cp,
                       "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)]
            (run / "command.json").write_text(json.dumps(command, indent=2), encoding="utf-8")
            print(f"Kotlin {version}; real Android API{android_api}; entire HeaderRuntime + native chip owner", flush=True)
            summary["status"] = "kotlin"
            code = run_logged(command, run / "compiler.log", args.timeout)
            summary["kotlin_exit_code"] = code
            expected_classes = ["ChatHeaderMount", "HeaderRuntime", "NativeNewMessageChipPosition", "NativeJumpBarHeaderPosition",
                                "FloatingChatHeaderCapsule", "FloatingChatActionBarBackgrounds",
                                "FloatingChatCardVisuals", "FloatingChatHeaderShadow",
                                "FloatingChatOpacity", "HeaderPresentationWatch"]
            missing = [name for name in expected_classes if not (output /
                       f"t/mma/hooks/items/floatingchat/{name}.class").is_file()]
            summary.update({"status": "passed" if code == 0 and not missing else "kotlin_failed",
                            "full_header_compiled": code == 0 and not missing,
                            "expected_production_classes": expected_classes, "missing_classes": missing,
                            "real_xposed_bytecode_sha256": sdk.digest(xposed), "output": str(output),
                            "compiler_classpath_sha256": {str(p): sdk.digest(p) for p in compiler_jars}})
            if code == 0 and missing:
                code = 2
    except subprocess.TimeoutExpired as error:
        summary.update({"status": "timeout", "error": str(error), "timed_out": True})
        print(f"SDK CHECK TIMEOUT: {error}", file=sys.stderr)
        code = 2
    except (OSError, ValueError, StopIteration, zipfile.BadZipFile) as error:
        summary.update({"status": "setup_error", "error": f"{type(error).__name__}: {error}"})
        print(f"SDK CHECK ERROR: {type(error).__name__}: {error}", file=sys.stderr)
        code = 2
    finally:
        after = {relative(p): sdk.digest(p) if p.is_file() else None for p in PRODUCTION_SOURCES}
        origin_after = {relative(p): sdk.digest(p) if p.is_file() else None for p in ABI_ORIGINS}
        unchanged = bool(before) and before == copied == after
        summary.update({"sources_sha256_before": before, "compiled_copy_sha256": copied,
                        "sources_sha256_after": after, "production_sources_unchanged": unchanged,
                        "project_stub_abi_origins_before": origins, "project_stub_abi_origins_after": origin_after,
                        "stub_abi_origins_unchanged": bool(origins) and origins == origin_after})
        if before and ((copied and not unchanged) or origins != origin_after):
            summary.update({"status": "sources_changed", "error": "Source/ABI changed during check; rerun settled snapshot"})
            code = 2
        summary["exit_code"] = code
        (report / "result.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if code == 0:
        print("PASS full unchanged ChatHeaderMount/HeaderRuntime + chip owner + real presentation/lifecycle collaborators")
        print("PASS actual Android SDK + Kotlin + javac-emitted production modern XC_MethodHook API; project-only stubs")
    print(f"Result: {report / 'result.json'}", flush=True)
    return code


if __name__ == "__main__":
    raise SystemExit(main())
