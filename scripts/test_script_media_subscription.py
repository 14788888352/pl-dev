#!/usr/bin/env python3
"""Compile production media subscriptions and dispatch against JVM host doubles.

No Android/Gradle build or network access is needed.  The default source root is
the checkout containing this script; --source-root can select an older checkout.
BeanShell parser/interpreter/namespace sources are the vendored production Java.
Only its Android dex-loader boundary is replaced with a JVM class-loader adapter.
Kotlin and Java tools may be supplied explicitly or found in ancestor .toolchain
directories.  All generated files live in a TemporaryDirectory.
"""

from __future__ import annotations

import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile


RUNTIME = Path("app/src/main/java/t/mma/hooks/items/script/ScriptPluginRuntime.kt")
MESSAGE_HOOK = RUNTIME.with_name("ScriptMessageHook.kt")
SCRIPT_ROOT = Path(__file__).resolve().parents[1]


def masked_kotlin(text: str) -> str:
    """Keep source offsets/braces while hiding comments and string literals."""
    token = re.compile(r'//[^\n]*|/\*[\s\S]*?\*/|"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'')
    return token.sub(lambda m: re.sub(r"[^\n]", " ", m.group()), text)


def balanced_end(masked: str, start: int, opening: str, closing: str) -> int:
    depth = 0
    for index in range(start, len(masked)):
        if masked[index] == opening:
            depth += 1
        elif masked[index] == closing:
            depth -= 1
            if depth == 0:
                return index + 1
    raise ValueError(f"Unbalanced {opening} at source offset {start}")


def extract_functions(text: str, name: str, optional: bool = False) -> str:
    masked = masked_kotlin(text)
    pattern = re.compile(rf"(?m)^    (?:(?:private|public|internal|inline)\s+)*fun\s+{re.escape(name)}\s*\(")
    bodies = []
    for match in pattern.finditer(masked):
        paren = masked.index("(", match.start())
        signature_end = balanced_end(masked, paren, "(", ")")
        newline = masked.find("\n", signature_end)
        equals = masked.find("=", signature_end, newline)
        brace_on_line = masked.find("{", signature_end, newline)
        if equals >= 0 and (brace_on_line < 0 or equals < brace_on_line):
            bodies.append(text[match.start():newline])
            continue
        brace = masked.index("{", signature_end)
        bodies.append(text[match.start():balanced_end(masked, brace, "{", "}")])
    if not bodies and not optional:
        raise ValueError(f"Missing production method: {name}")
    return "\n\n".join(bodies)


def extract_data_class(text: str, name: str, has_body: bool) -> str:
    masked = masked_kotlin(text)
    match = re.search(rf"(?m)^    private data class {name}\s*\(", masked)
    if not match:
        raise ValueError(f"Missing production data class: {name}")
    paren = masked.index("(", match.start())
    end = balanced_end(masked, paren, "(", ")")
    if has_body:
        brace = masked.index("{", end)
        end = balanced_end(masked, brace, "{", "}")
    return text[match.start():end]


def production_fragments(text: str) -> tuple[str, str, str]:
    methods = [
        "detectCallbacks", "scriptHasCallback", "scriptDeclaresCallback", "scriptUsesCallback",
        "callbackWrapper", "useCallback", "evalCode", "loadJava", "resolvePluginFile",
        "refreshCallbacks", "hasImageDownloadCallback", "hasVideoDownloadCallback",
        "hasFinderMediaDownloadCallback", "dispatchOnImageDownload", "imageDownloadTaskKey",
        "acquireImageDownloadTask", "downloadCallbackImage", "dispatchOnVideoDownload",
        "videoDownloadTaskKey", "acquireVideoDownloadTask", "downloadCallbackVideo",
        "dispatchOnFinderMediaDownload", "finderMediaDownloadTaskKey",
        "acquireFinderMediaDownloadTask", "downloadCallbackFinderMedia",
        "safeCallbackFilePart", "isMissingCallbackError", "isGenerationActive",
    ]
    fragments = [extract_data_class(text, "CallbackFlags", True),
                 extract_data_class(text, "LoadedPlugin", False)]
    fragments.extend(extract_functions(text, name) for name in methods)
    capture = extract_functions(text, "captureMediaDownloadDispatch", optional=True)
    fragments.append(capture)
    constants = re.findall(r"(?m)^    private const val (?:IMAGE|VIDEO|FINDER_MEDIA)_DOWNLOAD_TASK_[^\n]+", text)
    fragments.extend(constants)
    # This is the entire production merge/copy statement, not a reimplementation.
    merge = re.search(r"(?ms)^            val callbackFlags = sourceFlags\b.*?(?=^            loadedPlugins\[plugin.id\])", text)
    if not merge:
        raise ValueError("Missing loadPlugin callbackFlags merge statement")
    # Use the actual script API aliases installed by newInterpreter as well.
    alias = re.findall(r"(?m)^\s*(void use(?:Callback|OnImageDownload|OnVideoDownload|OnFinderMediaDownload)\([^\n]+)", text)
    if len(alias) != 4:
        raise ValueError(f"Expected four production media alias functions, found {len(alias)}")
    return "\n\n".join(fragments), merge.group(), "\n".join(alias)


JVM_LOADER = r"""
package bsh.loader;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Path;
public class BshConvertHelper {
    private static class Loader extends ClassLoader {
        Loader(ClassLoader parent) { super(parent); }
        Class<?> define(String name, byte[] bytes) { return defineClass(name, bytes, 0, bytes.length); }
    }
    public ClassLoader convertClassToLoader(String name, byte[] bytes, ClassLoader parent) {
        Loader loader = new Loader(parent); loader.define(name, bytes); return loader;
    }
    public ClassLoader convertJarToLoader(String path, ClassLoader parent) throws IOException {
        return new URLClassLoader(new java.net.URL[]{Path.of(path).toUri().toURL()}, parent);
    }
    public ClassLoader convertDexToLoader(String path, ClassLoader parent) throws IOException {
        throw new IOException("Android dex loading is outside this JVM fixture");
    }
    public ClassLoader convertAarToLoader(String path, ClassLoader parent) throws IOException {
        throw new IOException("Android aar loading is outside this JVM fixture");
    }
}
"""


def ancestors(*roots: Path) -> list[Path]:
    result = []
    for root in roots:
        for path in [root, *root.parents]:
            if path not in result:
                result.append(path)
    return result


def find_tools(args: argparse.Namespace) -> tuple[Path, Path, list[Path]]:
    roots = ancestors(SCRIPT_ROOT, args.source_root, Path.cwd())
    toolchains = ([args.toolchain] if args.toolchain else []) + [p / ".toolchain" for p in roots]
    java_home = args.java_home or (Path(os.environ["JAVA_HOME"]) if os.environ.get("JAVA_HOME") else None)
    if not java_home:
        for root in toolchains:
            candidates = sorted(p for p in root.glob("jdk*") if p.is_dir() and
                                (p / "bin" / ("java.exe" if os.name == "nt" else "java")).is_file())
            if candidates:
                java_home = candidates[-1]
                break
    suffix = ".exe" if os.name == "nt" else ""
    java = java_home / "bin" / f"java{suffix}" if java_home else Path(shutil.which("java") or "java")
    javac = java_home / "bin" / f"javac{suffix}" if java_home else Path(shutil.which("javac") or "javac")
    kotlin_dir = args.kotlin_lib or (Path(os.environ["KOTLIN_LIB_DIR"]) if os.environ.get("KOTLIN_LIB_DIR") else None)
    if not kotlin_dir:
        kotlin_dir = next((p / "folded-kotlin" for p in toolchains
                           if list((p / "folded-kotlin").glob("kotlin-compiler*.jar"))), None)
    if not kotlin_dir:
        kotlin_home = os.environ.get("KOTLIN_HOME")
        if kotlin_home:
            kotlin_dir = Path(kotlin_home) / "lib"
    if not kotlin_dir:
        raise ValueError("Supply --kotlin-lib containing kotlin-compiler(-embeddable), stdlib and dependencies")
    jars = sorted(kotlin_dir.glob("*.jar"))
    if not any("kotlin-compiler" in p.name for p in jars):
        raise ValueError(f"Kotlin compiler jar missing from {kotlin_dir}")
    return java, javac, jars


def run(command: list[str | Path], label: str) -> None:
    print(f"[{label}]", flush=True)
    result = subprocess.run([str(p) for p in command], check=False)
    if result.returncode:
        raise subprocess.CalledProcessError(result.returncode, [str(p) for p in command])


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-root", type=Path, default=SCRIPT_ROOT)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--kotlin-lib", type=Path)
    parser.add_argument("--temp-root", type=Path, help="Build under this writable directory instead of system TEMP")
    parser.add_argument("--bsh-jar", type=Path, help="Optional precompiled production vendored BeanShell jar")
    args = parser.parse_args()
    args.source_root = args.source_root.resolve()
    text = (args.source_root / RUNTIME).read_text(encoding="utf-8")
    members, merge, aliases = production_fragments(text)
    hook_dispatch = extract_functions((args.source_root / MESSAGE_HOOK).read_text(encoding="utf-8"), "dispatchMedia")
    fixture = Path(__file__).with_name("script_media_subscription_fixture.kt").read_text(encoding="utf-8")
    for marker, replacement in {"/* PRODUCTION_MEMBERS */": members,
                                "/* PRODUCTION_LOAD_FLAGS */": merge,
                                "/* PRODUCTION_ALIASES */": aliases,
                                "/* PRODUCTION_HOOK_DISPATCH */": hook_dispatch}.items():
        if fixture.count(marker) != 1:
            raise ValueError(f"Fixture marker count changed: {marker}")
        fixture = fixture.replace(marker, replacement)
    java, javac, jars = find_tools(args)
    print(f"source-root: {args.source_root}", flush=True)
    print("Production methods: full flags/merge/refresh, aliases, image/video/finder dispatch + download + dedup", flush=True)
    print("Hook integration: complete production dispatchMedia compiled, including database queue capture timing", flush=True)
    if args.temp_root:
        args.temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="hchat-media-subscription-", dir=args.temp_root) as directory:
        tmp = Path(directory)
        bsh_classes = tmp / "bsh-classes"
        bsh_classes.mkdir()
        if args.bsh_jar:
            bsh_cp = args.bsh_jar.resolve()
        else:
            bsh_source = args.source_root / "app/src/main/java/bsh"
            sources = sorted(p for p in bsh_source.rglob("*.java") if p.name != "BshConvertHelper.java")
            if not sources:
                raise ValueError(f"No vendored BeanShell sources under {bsh_source}")
            for source_file in sources:
                (bsh_classes / source_file.relative_to(bsh_source.parent).parent).mkdir(parents=True, exist_ok=True)
            adapter = tmp / "BshConvertHelper.java"
            adapter.write_text(JVM_LOADER, encoding="utf-8")
            source_list = tmp / "bsh-sources.args"
            source_list.write_text("\n".join('"' + p.as_posix() + '"' for p in [*sources, adapter]), encoding="utf-8")
            run([javac, "-encoding", "UTF-8", "-nowarn", "-d", bsh_classes, f"@{source_list}"],
                "compile production BeanShell with JVM loader boundary")
            # BeanShell commands/version resources remain production resources.
            resources = args.source_root / "app/src/main/resources"
            if resources.is_dir():
                shutil.copytree(resources, bsh_classes, dirs_exist_ok=True)
            bsh_cp = bsh_classes
        source = tmp / "ScriptMediaSubscriptionFixture.kt"
        source.write_text(fixture, encoding="utf-8")
        classes = tmp / "fixture-classes"
        compiler_cp = os.pathsep.join(str(p) for p in jars)
        runtime_jars = [p for p in jars if p.name.startswith(("kotlin-stdlib", "kotlin-reflect", "annotations-"))]
        fixture_cp = os.pathsep.join(str(p) for p in [bsh_cp, *runtime_jars])
        run([java, "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
             "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", fixture_cp,
             "-d", classes, source], "compile extracted production Kotlin")
        # Vendored BeanShell has Android-style reflective member access. Open
        # the corresponding JDK modules only in this fixture VM on Java 17+.
        opens = [f"--add-opens=java.base/{package}=ALL-UNNAMED" for package in
                 ("java.lang", "java.lang.reflect", "java.lang.invoke", "java.util",
                  "java.util.concurrent", "java.util.concurrent.atomic", "java.io", "java.net", "java.nio")]
        run([java, *opens, "-cp", os.pathsep.join([str(classes), fixture_cp]),
             "ScriptMediaSubscriptionFixtureKt", tmp / "media-root"], "run media subscription regressions")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode)
    except (OSError, ValueError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        raise SystemExit(2)
