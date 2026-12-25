#!/usr/bin/env python3
"""Compile both complete production music adapters against a real Android SDK.

Offline, no Gradle: Android APIs come exclusively from android.jar.  Only module,
BeanShell-session and Xposed boundaries are stubs.  Host send declarations and
their SendGuard SAM are copied from the actual production Java sources, never
handwritten Kotlin substitutes.  javap checks the bound session's script ABI.
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parents[1]
JAVA_ROOT = Path("app/src/main/java")
ADAPTER_ROOT = JAVA_ROOT / "t/mma/hooks/items/chatinputmenu"
ADAPTERS = (ADAPTER_ROOT / "TiantianMusicModuleSession.kt",
            ADAPTER_ROOT / "TiantianMusicSourceAdapter.kt")
SESSION = "t.mma.hooks.items.chatinputmenu.TiantianMusicModuleSession"


KOTLIN_BOUNDARIES = {
    "t/mma/BuildConfig.kt": '''package t.mma
object BuildConfig { const val APPLICATION_ID = "t.mma" }
''',
    "t/mma/hooks/items/script/ScriptPluginRuntime.kt": '''package t.mma.hooks.items.script
import android.content.Context
import java.io.File
object ScriptPluginRuntime {
    class ModuleScriptSession : AutoCloseable {
        fun invoke(name: String, vararg arguments: Any?): Any? = null
        fun eval(source: String): Any? = null
        fun eval(source: String, continueAllowed: () -> Boolean): Any? = null
        fun bind(name: String, value: Any?) {}
        fun read(name: String): Any? = null
        override fun close() {}
    }
    internal fun openModuleSession(context: Context, classLoader: ClassLoader,
        pluginDir: File, cacheDir: File): ModuleScriptSession = ModuleScriptSession()
}
''',
    "t/mma/preferences/HchatStorage.kt": '''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
import java.io.File
object HchatStorage {
    fun preferences(context: Context, name: String): SharedPreferences =
        context.getSharedPreferences(name, Context.MODE_PRIVATE)
    fun resourceDirectory(context: Context, name: String): File = File(context.filesDir, name)
}
''',
    "t/mma/ui/miuix/VoiceForwardMiuixDialog.kt": '''package t.mma.ui.miuix
import android.app.Activity
object VoiceForwardMiuixDialog {
    interface DialogHandle { fun isShowing(): Boolean; fun close() }
    enum class DialogPosition { CENTER;
        companion object { fun from(value: String?): DialogPosition = CENTER }
    }
    fun showChoices(activity: Activity, title: String, summary: String,
        choices: List<Pair<String, String>>, onSelected: (Int) -> Unit,
        onDismiss: () -> Unit, position: DialogPosition): DialogHandle =
        object : DialogHandle { override fun isShowing() = false; override fun close() {} }
}
''',
    "t/mma/utils/HLog.kt": '''package t.mma.utils
object HLog { fun e(message: String, error: Throwable?) {} }
''',
}


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(command: list[str | Path], label: str, capture: bool = False) -> str:
    print(f"[{label}]", flush=True)
    result = subprocess.run([str(part) for part in command], check=False,
                            stdout=subprocess.PIPE if capture else None,
                            stderr=subprocess.STDOUT if capture else None,
                            encoding="utf-8", errors="replace")
    if result.returncode:
        if capture and result.stdout:
            print(result.stdout, flush=True)
        raise subprocess.CalledProcessError(result.returncode, result.args)
    return result.stdout if capture else ""


def roots_from(*paths: Path) -> list[Path]:
    roots: list[Path] = []
    for path in paths:
        for candidate in (path, *path.parents):
            if candidate not in roots:
                roots.append(candidate)
    return roots


def dependency_jars(args: argparse.Namespace) -> list[Path]:
    roots = roots_from(args.source_root, ROOT, Path.cwd())
    chains = ([args.toolchain] if args.toolchain else []) + [p / ".toolchain" for p in roots]
    cache_roots = [p / "gradle-home/caches/modules-2/files-2.1" for p in chains]
    if os.environ.get("GRADLE_USER_HOME"):
        cache_roots.insert(0, Path(os.environ["GRADLE_USER_HOME"]) / "caches/modules-2/files-2.1")
    cache_roots.append(Path.home() / ".gradle/caches/modules-2/files-2.1")
    found: list[Path] = []
    for option, environment, artifact, pattern in (
        (args.okhttp_jar, "OKHTTP_JAR", "com.squareup.okhttp3/okhttp/4.12.0", "okhttp-4.12.0.jar"),
        (args.okio_jar, "OKIO_JAR", "com.squareup.okio/okio-jvm", "okio-jvm-*.jar"),
    ):
        candidate = option or (Path(os.environ[environment]) if os.environ.get(environment) else None)
        if candidate is None:
            matches = sorted(p for cache in cache_roots for p in (cache / artifact).rglob(pattern))
            candidate = matches[0] if matches else None
        if candidate and candidate.is_file():
            found.append(candidate.resolve())
        elif environment == "OKHTTP_JAR":
            raise ValueError("Supply the real offline OkHttp 4.12 jar via --okhttp-jar / OKHTTP_JAR")
    for path in found:
        print(f"real-dependency-jar: {path}\n dependency-sha256: {digest(path)}", flush=True)
    return found


def tools(args: argparse.Namespace) -> tuple[Path, Path, Path, list[Path], Path]:
    roots = roots_from(args.source_root, ROOT, Path.cwd())
    chains = ([args.toolchain] if args.toolchain else []) + [p / ".toolchain" for p in roots]
    suffix = ".exe" if os.name == "nt" else ""
    home = args.java_home or (Path(os.environ["JAVA_HOME"]) if os.environ.get("JAVA_HOME") else None)
    if home is None:
        candidates = [p for chain in chains for p in sorted(chain.glob("jdk*"))
                      if (p / "bin" / f"java{suffix}").is_file()]
        home = candidates[-1] if candidates else None
    executables = tuple(home / "bin" / f"{name}{suffix}" if home else
                        Path(shutil.which(name) or name) for name in ("java", "javac", "javap"))
    kotlin = args.kotlin_lib or (Path(os.environ["KOTLIN_LIB_DIR"])
                                if os.environ.get("KOTLIN_LIB_DIR") else None)
    if kotlin is None:
        kotlin = next((p / "folded-kotlin" for p in chains
                       if list((p / "folded-kotlin").glob("kotlin-compiler*.jar"))), None)
    if kotlin is None and os.environ.get("KOTLIN_HOME"):
        kotlin = Path(os.environ["KOTLIN_HOME"]) / "lib"
    jars = sorted(kotlin.glob("*.jar")) if kotlin else []
    if not any("kotlin-compiler" in p.name for p in jars):
        raise ValueError("Supply --kotlin-lib or KOTLIN_LIB_DIR with the offline Kotlin compiler jars")
    android = args.android_jar or (Path(os.environ["ANDROID_JAR"])
                                    if os.environ.get("ANDROID_JAR") else None)
    if android is None:
        sdk_roots = [Path(os.environ[key]) for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT")
                     if os.environ.get(key)] + [p / "android-sdk" for p in chains]
        candidates = [p for sdk in sdk_roots for p in sdk.glob("platforms/*/android.jar")]
        def sdk_level(path: Path) -> tuple[int, str]:
            match = re.search(r"android-(\d+)", str(path))
            return (int(match.group(1)) if match else 0, str(path))
        android = max(candidates, key=sdk_level) if candidates else None
    if android is None or not android.is_file():
        raise ValueError("Supply a real SDK --android-jar / ANDROID_JAR (API 36 or newer)")
    android = android.resolve()
    with zipfile.ZipFile(android) as archive:
        required = ("android/app/AlertDialog$Builder.class", "android/os/Handler.class",
                    "android/view/View$OnAttachStateChangeListener.class",
                    "android/content/SharedPreferences$Editor.class", "android/content/Context.class")
        missing = set(required) - set(archive.namelist())
        if missing:
            raise ValueError(f"SDK jar lacks required Android API classes: {sorted(missing)}")
    return (*executables, jars, android)


def mask_java(source: str) -> str:
    """Keep declaration offsets; hide Java strings and comments before matching."""
    tokens = re.compile(r'//[^\n]*|/\*[\s\S]*?\*/|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'')
    return tokens.sub(lambda match: re.sub(r"[^\n]", " ", match.group()), source)


def check_asset_packaging(root: Path, android: Path, temporary: Path) -> None:
    """Check the exact runtime assets through the real SDK packaging tools."""
    name = "program.java.gzip"
    relative = "tiantian_music_program/" + name
    source_assets = root / "app/src/main/assets"
    program = (source_assets / relative).read_bytes()
    manifest = (source_assets / "tiantian_music_program/program-manifest.json").read_bytes()
    metadata = json.loads(manifest.decode("utf-8"))
    if metadata.get("program") != name or not program.startswith(b"\x1f\x8b"):
        raise ValueError("Packaged program must use the non-special .gzip name and gzip bytes")
    source = gzip.decompress(program)
    if metadata["output"]["sourceSha256"] != hashlib.sha256(source).hexdigest():
        raise ValueError("Music program source differs from manifest before asset packaging")
    expected = {
        "assets/" + relative: program,
        "assets/tiantian_music_program/program-manifest.json": manifest,
        "assets/tiantian_music/sound-clip-helper.dex":
            (source_assets / "tiantian_music/sound-clip-helper.dex").read_bytes(),
    }
    probe = temporary / "asset-packaging"
    probe.mkdir()
    for path, value in expected.items():
        destination = probe / path
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(value)
    xml = probe / "AndroidManifest.xml"
    xml.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android" '
                   'package="t.mma.assetprobe" />\n', encoding="utf-8")
    sdk = android.parents[2]
    suffix = ".exe" if os.name == "nt" else ""
    tested = []
    for tool in ("aapt", "aapt2"):
        candidates = sorted((sdk / "build-tools").glob("*/" + tool + suffix))
        executable = candidates[-1] if candidates else shutil.which(tool)
        if not executable:
            continue
        output = probe / (tool + ".ap_")
        if tool == "aapt":
            command = [executable, "package", "-f", "-M", xml, "-A", probe / "assets",
                       "-I", android, "-F", output]
        else:
            command = [executable, "link", "--manifest", xml, "-A", probe / "assets",
                       "-I", android, "-o", output]
        run(command, "package exact gzip runtime assets with real " + tool)
        with zipfile.ZipFile(output) as archive:
            if archive.testzip() is not None:
                raise ValueError("SDK-packaged runtime assets failed ZIP CRC")
            for path, value in expected.items():
                if archive.namelist().count(path) != 1 or archive.read(path) != value:
                    raise ValueError("SDK packaging changed runtime asset name or bytes: " + path)
            if "assets/tiantian_music_program/program.java" in archive.namelist():
                raise ValueError("SDK packaging expanded gzip into a stripped program.java asset")
            if gzip.decompress(archive.read("assets/" + relative)) != source:
                raise ValueError("SDK-packaged gzip source differs after decompression")
        tested.append(tool)
    if not tested:
        raise ValueError("Install SDK build-tools with aapt/aapt2 for the real asset packaging check")
    print("PASS exact runtime gzip path/bytes, ZIP CRC and source hash after SDK asset packaging: "
          + ", ".join(tested), flush=True)


def extract_headers(source: str, name: str, *, static: bool = False) -> list[str]:
    prefix = "public static" if static else "public"
    pattern = re.compile(rf"(?m)^[ \t]*{prefix}\s+[\w.$<>\[\]]+\s+{re.escape(name)}\s*\([^)]*\)\s*(?=\{{)")
    headers = [source[match.start():match.end()].strip()
               for match in pattern.finditer(mask_java(source))]
    if not headers:
        raise ValueError(f"Missing actual production Java declaration: {name}")
    return headers


def production_host_boundaries(root: Path) -> tuple[dict[str, str], dict[Path, str]]:
    """Copy actual Java method headers, substituting only method implementations."""
    result: dict[str, str] = {}
    hashes: dict[Path, str] = {}
    imports = ("import java.io.File;\n"
               "import t.mma.hooks.api.media.*;\n"
               "import t.mma.hooks.api.message.*;\n"
               "import t.mma.hooks.api.net.WeChatNetworkDispatcher;\n")

    def load(relative: str) -> str:
        path = root / JAVA_ROOT / relative
        hashes[path] = digest(path)
        return path.read_text(encoding="utf-8")

    def declarations(source: str, name: str, *, static: bool = False) -> str:
        headers = extract_headers(source, name, static=static)
        for header in headers:
            print("actual-host-declaration: " + " ".join(header.split()), flush=True)
        return "\n".join(header + " { throw new AssertionError(\"declaration-only host boundary\"); }"
                         for header in headers)

    for simple, package, names in (
        ("WeChatVoiceApi", "media", ("sendPickedVoice",)),
        ("WeChatFileApi", "media", ("shareMusic",)),
        ("WeChatMessageApi", "message", ("sendCardXml",)),
        ("WeChatMediaApi", "media", ("voices", "files")),
    ):
        relative = f"t/mma/hooks/api/{package}/{simple}.java"
        source = load(relative)
        members = "\n".join(declarations(source, name) for name in names)
        result[relative] = f"package t.mma.hooks.api.{package};\n{imports}public class {simple} {{\n{members}\n}}\n"
    relative = "t/mma/hooks/api/core/WeChatApis.java"
    source = load(relative)
    members = "\n".join(declarations(source, name, static=True) for name in ("media", "message"))
    sender = declarations(source, "sender")
    result[relative] = ("package t.mma.hooks.api.core;\n" + imports +
                        "public class WeChatApis {\n" + members +
                        "\npublic static final class MessageGroup {\n" + sender + "\n}\n}\n")
    relative = "t/mma/hooks/api/net/WeChatNetworkDispatcher.java"
    source = load(relative)
    match = re.search(r"public interface SendGuard\s*\{[^{}]*\}", mask_java(source))
    if not match:
        raise ValueError("Missing actual production SendGuard interface")
    guard = source[match.start():match.end()]
    result[relative] = "package t.mma.hooks.api.net;\npublic class WeChatNetworkDispatcher {\n" + guard + "\n}\n"
    print("actual-host-SAM: " + " ".join(guard.split()), flush=True)
    return result, hashes


def check_script_abi(javap: Path, classpath: str, sources: dict[Path, str], root: Path) -> None:
    listing = run([javap, "-public", "-s", "-classpath", classpath, SESSION],
                  "inspect real compiled session JVM ABI", capture=True)
    if f"public final class {SESSION} " not in listing:
        raise ValueError("Internal Kotlin session must have a public JVM class for BeanShell")
    referenced = set(re.findall(r"__hchat_module_session\.([A-Za-z_$][\w$]*)\s*\(", "\n".join(sources.values())))
    if not referenced:
        raise ValueError("No bound-session calls found in production adapters")
    public_methods = set(re.findall(r"\bpublic\s+(?:final\s+)?[\w.$<>?, \[\]]+\s+([\w$]+)\(", listing))
    missing = referenced - public_methods
    if missing:
        raise ValueError(f"BeanShell names missing/mangled from actual Kotlin ABI: {sorted(missing)}\n{listing}")
    print(f"PASS script ABI: {len(referenced)} exact public, unmangled bound-session methods: " +
          ", ".join(sorted(referenced)), flush=True)
    rules = root / "app/proguard-rules.pro"
    active = "\n".join(line.split("#", 1)[0].strip() for line in rules.read_text(encoding="utf-8").splitlines())
    keep = rf"(?m)^-keep\s+class\s+{re.escape(SESSION)}\s*\{{\s*\*;\s*\}}\s*$"
    if not re.search(keep, active):
        raise ValueError("Missing exact -keep class TiantianMusicModuleSession { *; } script ABI rule")
    print("PASS R8 source guard: exact class/member keep for BeanShell-bound session", flush=True)
    print("R8 boundary: SourceAdapter/Companion/anonymous Builder are direct JVM references; "
           "their names are not script reflection targets. This is not an R8 APK execution test.", flush=True)
    failure = run([javap, "-public", "-s", "-classpath", classpath, SESSION + "$PrepareException"],
                  "inspect typed preparation failure JVM boundary", capture=True)
    if "extends java.lang.IllegalStateException" not in failure or "getStage()" not in failure:
        raise ValueError("Preparation failure must retain the typed stage accessor and Throwable cause")
    if "(Ljava/lang/String;Ljava/lang/Throwable;)V" not in failure:
        raise ValueError("Preparation failure constructor must accept original Throwable without conversion")
    print("PASS preparation diagnostics ABI: typed stage getter and original Throwable constructor", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-root", type=Path, default=ROOT)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--kotlin-lib", type=Path)
    parser.add_argument("--android-jar", type=Path)
    parser.add_argument("--okhttp-jar", type=Path, help="Real local OkHttp 4.12 jar; defaults to OKHTTP_JAR or Gradle cache")
    parser.add_argument("--okio-jar", type=Path, help="Optional real local Okio dependency; defaults to OKIO_JAR or Gradle cache")
    parser.add_argument("--temp-root", type=Path, help="Create a unique temporary build below this directory")
    args = parser.parse_args()
    args.source_root = args.source_root.resolve()
    java, javac, javap, jars, android = tools(args)
    dependencies = dependency_jars(args)
    sources = {args.source_root / path: (args.source_root / path).read_text(encoding="utf-8") for path in ADAPTERS}
    session_source = sources[args.source_root / ADAPTERS[0]]
    if "GM_S_basePatch" in session_source or "TiantianMusicSourceAdapter.prepare(" in session_source:
        raise ValueError("Production music prepare must not repeat compatibility/source rewriting")
    if "GZIPInputStream" not in session_source or "program.java.gzip\"" not in session_source:
        raise ValueError("Production music prepare must decode the packaged gzip source program")
    before = {path: digest(path) for path in sources}
    print(f"source-root: {args.source_root}", flush=True)
    print(f"real-android-jar: {android}\nandroid-jar-sha256: {digest(android)}", flush=True)
    print("Production Kotlin sources are compiled verbatim; zero android.* or dalvik.* fixtures.", flush=True)
    java_sources, host_hashes = production_host_boundaries(args.source_root)
    before.update(host_hashes)
    java_sources["de/robv/android/xposed/XC_MethodHook.java"] = (
        "package de.robv.android.xposed;\npublic class XC_MethodHook {\n"
        "public class Unhook { public void unhook() {} }\n}\n")
    if args.temp_root:
        args.temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="tiantian-sdk-", dir=args.temp_root) as directory:
        temporary = Path(directory)
        check_asset_packaging(args.source_root, android, temporary)
        generated = temporary / "boundaries"
        host_classes = temporary / "host-classes"
        adapter_classes = temporary / "adapter-classes"
        host_classes.mkdir()
        inputs: list[Path] = []
        for relative, text in java_sources.items():
            if relative.startswith(("android/", "dalvik/")):
                raise ValueError("Android APIs must never be stubbed in the SDK check")
            path = generated / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
            inputs.append(path)
        argfile = temporary / "host-sources.args"
        argfile.write_text("\n".join('"' + p.as_posix() + '"' for p in inputs), encoding="utf-8")
        run([javac, "-encoding", "UTF-8", "--release", "17", "-classpath", android,
             "-d", host_classes, f"@{argfile}"], "compile actual Java host API declarations")
        kotlin_inputs: list[Path] = []
        for relative, text in KOTLIN_BOUNDARIES.items():
            path = generated / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
            kotlin_inputs.append(path)
        runtime = [p for p in jars if p.name.startswith(("kotlin-stdlib", "annotations-"))]
        compiler_cp = os.pathsep.join(str(p) for p in jars)
        classpath = os.pathsep.join(str(p) for p in (android, host_classes, *runtime, *dependencies))
        run([java, "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
             "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath,
             "-d", adapter_classes, *sources, *kotlin_inputs],
            "compile BOTH COMPLETE production Kotlin adapters against REAL Android SDK")
        print("PASS real Android SDK adapter compilation: AlertDialog.Builder create/show override, "
                "Handler post/SAM, attach listener, SharedPreferences, module-loader helper+gzip program, verified package context, actual Java sends", flush=True)
        check_script_abi(javap, os.pathsep.join((str(adapter_classes), classpath)), sources, args.source_root)
    for path, original in before.items():
        if digest(path) != original:
            raise ValueError(f"Production source changed during this check; rerun against stable files: {path}")
    for path in sources:
        print(f"compiled-source-sha256: {path.relative_to(args.source_root).as_posix()} {before[path]}", flush=True)
    print("PASS complete production music adapters / real Android SDK / production host declarations / script ABI", flush=True)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (ValueError, OSError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        print(f"FAIL: {error}", file=sys.stderr, flush=True)
        raise SystemExit(1)
