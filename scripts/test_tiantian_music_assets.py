#!/usr/bin/env python3
"""Offline source/BeanShell regression for the embedded Tiantian Music assets.

This test only runs the compatibility source-rewriter against a source string.
It parses the full payload and rewritten output, but never evaluates the payload,
opens URLs, resolves songs, sends messages, or reads user config/data.
"""
from __future__ import annotations

import argparse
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
ASSETS = Path("app/src/main/assets/tiantian_music")
PAYLOAD = "sound_payload.java"
COMPAT = "sound_tools_compat.java"
HELPER = "sound-clip-helper.dex"
MANIFEST = "source-manifest.json"
REDACTED_LITERAL_SHA256 = "93b97b555306cf568bbed09f64ebb9723b5aa8b38f0f6b4612f0fa15983f316f"

JVM_TEST = r'''import bsh.Interpreter;
import bsh.Parser;
import java.io.File;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public final class TiantianMusicAssetTest {
    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static int parse(String name, String source) throws Exception {
        Parser parser = new Parser(new StringReader(source));
        int lines = 0;
        while (!parser.Line()) lines++;
        if (lines == 0) throw new AssertionError(name + " parsed as empty");
        return lines;
    }

    private static String withoutOverrideAnnotations(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int state = 0;
        for (int i = 0; i < source.length();) {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : 0;
            if (state == 0) {
                if (c == '/' && next == '/') { out.append("//"); i += 2; state = 3; continue; }
                if (c == '/' && next == '*') { out.append("/*"); i += 2; state = 4; continue; }
                if (c == '"') state = 1;
                else if (c == '\'') state = 2;
                else if (source.startsWith("@Override", i)
                        && (i + 9 == source.length() || !Character.isJavaIdentifierPart(source.charAt(i + 9)))) {
                    out.append("         "); i += 9; continue;
                }
            } else if (state == 1 || state == 2) {
                if (c == '\\' && i + 1 < source.length()) { out.append(c).append(next); i += 2; continue; }
                if ((state == 1 && c == '"') || (state == 2 && c == '\'')) state = 0;
            } else if (state == 3 && c == '\n') state = 0;
            else if (state == 4 && c == '*' && next == '/') { out.append("*/"); i += 2; state = 0; continue; }
            out.append(c); i++;
        }
        return out.toString();
    }

    public static void main(String[] args) throws Exception {
        String lexicalSample = "@Override X x; String a = \"@Override\"; String b = \"\\\"@Override\"; char c = '@'; // @Override\n/* @Override */\n";
        String lexicalExpected = "         " + lexicalSample.substring(9);
        if (!lexicalExpected.equals(withoutOverrideAnnotations(lexicalSample)))
            throw new AssertionError("annotation filter changed a comment, string, or character literal");
        if (!"@OverrideMore value".equals(withoutOverrideAnnotations("@OverrideMore value")))
            throw new AssertionError("annotation filter changed an identifier suffix");
        File root = new File(args[0]);
        String payload = read(new File(root, "sound_payload.java"));
        String compat = read(new File(root, "sound_tools_compat.java"));
        boolean annotationFailure = false;
        try { parse("raw payload", payload); }
        catch (bsh.TokenMgrException expected) { annotationFailure = expected.getMessage().contains("after : \"@\""); }
        if (!annotationFailure) throw new AssertionError("raw-source annotation compatibility failure was not observed");
        int payloadLines = parse("annotation-compatible payload", withoutOverrideAnnotations(payload));
        int compatLines = parse("compat", compat);

        // Evaluate only the pure source-rewriter definitions and the patch call.
        // The sound payload itself is supplied as a String and is never eval'd.
        Interpreter interpreter = new Interpreter();
        interpreter.eval(compat);
        interpreter.set("__payload", payload);
        Object result = interpreter.eval("GM_S_basePatch(__payload);");
        if (!(result instanceof String)) throw new AssertionError("compat patch did not return source text");
        String patched = (String) result;
        int patchedLines = parse("annotation-compatible patched payload", withoutOverrideAnnotations(patched));

        require(patched, "GM_S_openPanel(String talker)", "full panel binding");
        require(patched, "GM_S_INDEPENDENT_PAGES_V5", "independent full pages");
        require(patched, "GM_S_MAIN_UI_V7", "full main page binding");
        require(patched, "_0x84b0(String talker)", "original panel entry");
        require(patched, "GM_S_openPanel(talker);", "entry delegation");
        require(patched, "ScrollView scroll = new ScrollView(activity);", "scrollable page");
        require(patched, "GL_LOCAL_BUTTON = _0x7c73(activity, \"自定义语音包\"", "local voice mode");
        require(patched, "GL_DYNAMIC_BUTTON = _0x7c73(activity, \"动态增强\"", "dynamic mode");
        require(patched, "GL_HIFI_BUTTON = _0x7c73(activity, \"Hi-Fi 原音\"", "Hi-Fi mode");
        require(patched, "GL_VOICE_SETTING_BUTTON = _0x7c73(activity, _0x8b56()", "voice duration settings");
        require(patched, "GL_TITLE_INPUT = _0x7f57(activity, \"卡片标题\"", "card title input");
        require(patched, "GL_ARTIST_INPUT = _0x7f57(activity, \"歌手/说明\"", "artist input");
        require(patched, "GL_SEEK = new SeekBar(activity);", "player seek bar");
        require(patched, "GL_START_INPUT = _0x841c(activity, \"起(秒)\")", "chorus start field");
        require(patched, "GL_END_INPUT = _0x841c(activity, \"止(秒)\")", "chorus end field");
        require(patched, "智能找副歌", "chorus action");
        require(patched, "GM_S_bindMainControls(previewClip, stop, GL_START_INPUT, GL_END_INPUT);", "separate full and selection playback controls");
        require(patched, "Button voice = _0x7c73(activity, \"发送语音\"", "voice action");
        require(patched, "Button card = _0x7c73(activity, \"发送卡片\"", "music card action");
        require(patched, "Button fake = _0x7c73(activity, \"伪装卡片\"", "custom card action");
        require(patched, "void _0x892b()", "voice settings page");
        require(patched, "void _0xb462()", "local voice page");
        require(patched, "void _0x8906()", "custom card page");
        require(patched, "void _0x88e1(final GLMediaInfo info, GLChorusResult result)", "chorus result page");
        if (!patched.contains("getString(\"tiantian_legacy_api_key_music\", \"\")")) throw new AssertionError("module config credential lookup missing");
        System.out.println("PASS production BeanShell parsed assets: payload=" + payloadLines + ", compat=" + compatLines + ", patched=" + patchedLines);
        System.out.println("PASS compatibility patch executed offline; full panel and subpage markers retained; payload never executed");
        System.out.println("PASS credential literal absent; blank-default module configuration reads retained");
        System.out.println("PASS annotation compatibility filter preserves quoted strings, escaped quotes, characters, and comments");
    }

    private static void require(String source, String marker, String name) {
        if (!source.contains(marker)) throw new AssertionError("missing " + name + ": " + marker);
    }
}
'''

JVM_LOADER = r'''package bsh.loader;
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
'''


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def find_tool(name: str, toolchain: Path | None) -> str:
    suffix = ".exe" if os.name == "nt" else ""
    if toolchain:
        candidate = toolchain / "bin" / (name + suffix)
        if candidate.is_file():
            return str(candidate)
    if os.environ.get("JAVA_HOME"):
        candidate = Path(os.environ["JAVA_HOME"]) / "bin" / (name + suffix)
        if candidate.is_file():
            return str(candidate)
    found = shutil.which(name)
    if found:
        return found
    for parent in [ROOT, *ROOT.parents]:
        matches = sorted((parent / ".toolchain").glob("jdk*/bin/" + name + suffix))
        if matches:
            return str(matches[-1])
    raise FileNotFoundError(f"{name} not found; pass --toolchain or set JAVA_HOME")


def validate_assets(root: Path) -> dict:
    folder = root / ASSETS
    manifest_path = folder / MANIFEST
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    expected = {entry["name"]: entry for entry in manifest["files"]}
    for name in (PAYLOAD, COMPAT, HELPER):
        path = folder / name
        if not path.is_file():
            raise ValueError(f"missing asset: {path}")
        record = expected.get(name)
        if record is None or record["distributedSha256"] != sha256(path):
            raise ValueError(f"manifest hash mismatch for {name}")
    payload = (folder / PAYLOAD).read_text(encoding="utf-8")
    compat = (folder / COMPAT).read_text(encoding="utf-8")
    for source in (payload, compat):
        candidates = re.findall(r'(?:"|=)([A-Za-z0-9_-]{16,})(?:"|&)', source)
        if any(hashlib.sha256(value.encode()).hexdigest() == REDACTED_LITERAL_SHA256
               for value in candidates):
            raise ValueError("credential literal found in distributable source")
    key_lines = [line for line in payload.splitlines()
                 if 'getString("tiantian_legacy_api_key_music", "")' in line]
    if len(key_lines) != 9:
        raise ValueError(f"expected nine blank-default config mappings, found {len(key_lines)}")
    for path in folder.rglob("*"):
        if path.name in ("main.java", "config.prop", "log.txt", "jt_config", "msgstat_config.txt"):
            raise ValueError(f"user data/entrypoint unexpectedly present: {path.name}")
    if len(manifest["credentialSanitization"]["locations"]) != 9:
        raise ValueError("manifest does not account for every credential occurrence")
    if manifest["credentialSanitization"]["defaultValue"] != "":
        raise ValueError("credential config must default blank")
    return manifest


def validate_source_zip(archive: Path, manifest: dict, distribution: Path) -> None:
    record = manifest["source"]["originalZip"]
    if not isinstance(record, dict) or record["sha256"] != sha256(archive):
        raise ValueError("source ZIP hash differs from manifest")
    with zipfile.ZipFile(archive) as source_zip:
        for record in manifest["files"]:
            name = record["name"]
            matches = [item for item in source_zip.namelist()
                       if item.replace("\\", "/").split("/")[-1] == name]
            if len(matches) != 1:
                raise ValueError(f"source ZIP must contain exactly one {name}")
            original = source_zip.read(matches[0])
            if hashlib.sha256(original).hexdigest() != record["originalSha256"]:
                raise ValueError(f"source ZIP hash mismatch for {name}")
            expected = original
            if name == PAYLOAD:
                source = original.decode("utf-8")
                keys = re.findall(r'\bString apiKey = "([^"\r\n]+)";', source)
                if len(keys) != 4 or len(set(keys)) != 1:
                    raise ValueError("source ZIP credential declaration shape changed")
                secret = keys[0]
                if source.count(secret) != 9:
                    raise ValueError("source ZIP credential occurrence count changed")
                source = source.replace('"' + secret + '"',
                                        'getString("tiantian_legacy_api_key_music", "")')
                source = source.replace(
                    'String endpoint = "https://api.yaohud.cn/api/music/kg?key=' + secret + '&msg="',
                    'String endpoint = "https://api.yaohud.cn/api/music/kg?key=" + java.net.URLEncoder.encode(getString("tiantian_legacy_api_key_music", ""), "UTF-8") + "&msg="')
                if secret in source:
                    raise ValueError("source-derived credential remains in sanitized text")
                expected = source.encode("utf-8")
            if expected != (distribution / name).read_bytes():
                raise ValueError(f"distribution differs beyond documented sanitization: {name}")
    print("PASS original ZIP SHA-256 and source bytes verified; only nine documented credential replacements differ")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-root", type=Path, default=ROOT)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--source-zip", type=Path, help="Optional private original ZIP for byte-exact provenance verification")
    parser.add_argument("--temp-root", type=Path, help="Optional writable directory for JVM fixture outputs")
    args = parser.parse_args()
    source_root = args.source_root.resolve()
    manifest = validate_assets(source_root)
    if args.source_zip:
        validate_source_zip(args.source_zip, manifest, source_root / ASSETS)
    bsh_root = source_root / "app/src/main/java/bsh"
    java = find_tool("java", args.toolchain)
    javac = find_tool("javac", args.toolchain)
    sources = sorted(path for path in bsh_root.rglob("*.java")
                     if path.name != "BshConvertHelper.java")
    if not sources:
        raise ValueError(f"vendored production BeanShell sources are missing: {bsh_root}")
    if args.temp_root:
        args.temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="tiantian-music-bsh-", dir=args.temp_root) as temporary:
        temp = Path(temporary)
        classes = temp / "classes"
        classes.mkdir()
        for source in sources:
            (classes / source.relative_to(bsh_root.parent).parent).mkdir(parents=True, exist_ok=True)
        harness = temp / "TiantianMusicAssetTest.java"
        harness.write_text(JVM_TEST, encoding="utf-8")
        loader = temp / "BshConvertHelper.java"
        loader.write_text(JVM_LOADER, encoding="utf-8")
        asset_copy = temp / "assets"
        asset_copy.mkdir()
        for name in (PAYLOAD, COMPAT, HELPER):
            shutil.copyfile(source_root / ASSETS / name, asset_copy / name)
        source_list = temp / "sources.args"
        source_list.write_text("\n".join('"' + path.as_posix() + '"' for path in [*sources, loader, harness]),
                               encoding="utf-8")
        subprocess.run([javac, "-encoding", "UTF-8", "-nowarn", "-d", str(classes),
                        "@" + str(source_list)], check=True, timeout=180)
        resources = source_root / "app/src/main/resources"
        if resources.is_dir():
            shutil.copytree(resources, classes, dirs_exist_ok=True)
        opens = [f"--add-opens=java.base/{module}=ALL-UNNAMED" for module in
                 ("java.lang", "java.lang.reflect", "java.lang.invoke", "java.util",
                  "java.util.concurrent", "java.util.concurrent.atomic", "java.io", "java.net", "java.nio")]
        subprocess.run([java, *opens, "-cp", str(classes), "TiantianMusicAssetTest", str(asset_copy)],
                       check=True, timeout=180)
    print(f"PASS asset manifest SHA-256 validation: {len(manifest['files'])} source assets")
    print("PASS source package excludes main entrypoint and user config/log/data")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode)
    except (OSError, ValueError, json.JSONDecodeError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        raise SystemExit(2)
