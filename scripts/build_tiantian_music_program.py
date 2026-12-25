#!/usr/bin/env python3
"""Build/check the complete embedded music program without Android/Gradle/network.

Runs the real compatibility rewrite and unchanged production SourceAdapter at
build time, then retains whole top-level declarations in the music dependency
closure.  Ships UTF-8 source gzip, not serialized AST or an evaluated interpreter.
The original three reference assets and their source-manifest are never edited.
"""
from __future__ import annotations

import argparse
import base64
from collections import Counter, defaultdict
from dataclasses import dataclass
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

from test_tiantian_music_module import compile_beanshell
from test_script_media_subscription import find_tools, run

ROOT = Path(__file__).resolve().parents[1]
REFERENCE = Path("app/src/main/assets/tiantian_music")
OUTPUT = Path("app/src/main/assets/tiantian_music_program")
# Android's asset merger transparently inflates .gz assets and removes that suffix.  Keep gzip
# bytes under .gzip so Android packages the exact stream and exact asset name.
PROGRAM_ASSET_NAME = "program.java.gzip"
ADAPTER = Path("app/src/main/java/t/mma/hooks/items/chatinputmenu/TiantianMusicSourceAdapter.kt")
HARNESS = Path("scripts/tests/tiantian_music_program")
ENTRY_ROOTS = frozenset({
    "_0x84b0", "_0x848b", "_0x12a08",  # show and both existing cleanup callbacks
    "_0x892b", "_0x7c29", "_0x12be9", "_0x12ca2",  # voice/chorus/SAF callbacks
    "_0z3e49", "_0z5f08",  # ModuleSession-owned HTTP and SAF hook cleanup
})
PREFIX_ROOTS = ("GL", "GM_S_")
DECLARATION_KINDS = frozenset({
    "BSHImportDeclaration", "BSHMethodDeclaration", "BSHClassDeclaration",
    "BSHTypedVariableDeclaration", "BSHAssignment",
})
# This one known non-declaration initializes the unrelated group-invite card
# AppID table.  It is not part of the music tool or called by its entrypoints.
UNRELATED_STATEMENT = "BSHTryStatement"
UNRELATED_STATEMENT_CALL = "_0x132b4"
UNRELATED_STATEMENT_SHA256 = "4ee10ee24110776d2859b72d83811649eae4e338ae826aa72ef33a548df24c83"
IDENTIFIER = re.compile(r"[A-Za-z_$][A-Za-z0-9_$]*\Z")


@dataclass
class Declaration:
    index: int
    kind: str
    begin_line: int
    names: tuple[str, ...]
    references: frozenset[str]
    strings: tuple[str, ...]
    tokens: tuple[str, ...]
    source: str


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def text_bytes(path: Path) -> bytes:
    """Text fingerprints are LF-normalized across Windows and Linux checkouts."""
    return path.read_text(encoding="utf-8").replace("\r\n", "\n").encode("utf-8")


def source_tree_records(root: Path, paths) -> list[tuple[str, str]]:
    """Use ordinal POSIX strings, never platform-dependent Path ordering."""
    return [(path.relative_to(root).as_posix(), sha256(text_bytes(path)))
            for path in sorted(paths, key=lambda path: path.relative_to(root).as_posix())]


def verify_source_tree_order(root: Path) -> None:
    paths = list((root / "app/src/main/java/bsh").rglob("*.java"))
    records = source_tree_records(root, paths)
    # Compare actual mixed-case BSH*/Bsh* inputs across reversed discovery and
    # Windows-like case-insensitive discovery; all must produce one fingerprint.
    alternatives = (reversed(paths), sorted(paths, key=lambda path: path.relative_to(root).as_posix().casefold()))
    fingerprint = lambda values: sha256(json.dumps(values, ensure_ascii=True, separators=(",", ":")).encode())
    if any(fingerprint(source_tree_records(root, alternative)) != fingerprint(records) for alternative in alternatives):
        raise ValueError("Source tree fingerprint depends on discovery/platform path order")
    if [name for name, _ in records] != sorted(name for name, _ in records):
        raise ValueError("Source tree paths are not in ordinal POSIX string order")
    print("PASS source tree ordering: ordinal, reversed and case-folded discovery produce identical fingerprints")


def source_inputs(root: Path) -> dict:
    assets = root / REFERENCE
    required = ("sound_payload.java", "sound_tools_compat.java", "sound-clip-helper.dex", "source-manifest.json")
    records = []
    for name in required:
        data = (assets / name).read_bytes()
        records.append({"path": (REFERENCE / name).as_posix(), "sha256": sha256(data), "bytes": len(data)})
    bsh_root = root / "app/src/main/java/bsh"
    bsh = source_tree_records(root, bsh_root.rglob("*.java"))
    harness = source_tree_records(root, (p for p in (root / HARNESS).glob("*") if p.suffix in (".java", ".kt")))
    adapter = text_bytes(root / ADAPTER)
    generator = text_bytes(root / "scripts/build_tiantian_music_program.py")
    return {
        "referenceAssets": records,
        "sourceAdapter": {"path": ADAPTER.as_posix(), "sha256LfNormalized": sha256(adapter)},
        "beanShellTreeSha256LfNormalized": sha256(json.dumps(bsh, ensure_ascii=True, separators=(",", ":")).encode()),
        "beanShellSourceCount": len(bsh),
        "generatorSha256LfNormalized": sha256(generator),
        "harnessSha256LfNormalized": sha256(json.dumps(harness, ensure_ascii=True, separators=(",", ":")).encode()),
    }


def decode(value: str) -> str:
    return base64.b64decode(value, validate=True).decode("utf-8")


def inspect_declarations(source: str, tsv: Path) -> list[Declaration]:
    # JavaCC columns use UTF-16 code units; convert a line/column pair through
    # UTF-16 rather than treating supplementary source characters as one unit.
    lines = source.splitlines(keepends=True)
    byte_offsets = [0]
    for line in lines:
        byte_offsets.append(byte_offsets[-1] + len(line.encode("utf-16-le")))
    encoded = source.encode("utf-16-le")

    def position(line_number: int, column: int, inclusive_end: bool = False) -> int:
        # This vendored AbstractCharStream defaults to tab size 1.  Match that
        # parser rather than JavaCC's usual tab size 8; UTF-16 units still matter.
        raw = lines[line_number - 1].encode("utf-16-le")
        current = 0
        for offset in range(0, len(raw), 2):
            unit = int.from_bytes(raw[offset:offset + 2], "little")
            current += 1
            if current == column:
                return byte_offsets[line_number - 1] + offset + (2 if inclusive_end else 0)
            if current > column:
                raise ValueError("Token boundary lies inside a tab expansion")
        raise ValueError(f"Token position outside source line: {line_number}:{column}")

    declarations = []
    for record in tsv.read_text(encoding="utf-8").splitlines():
        fields = record.split("\t")
        if len(fields) != 10:
            raise ValueError("Malformed declaration inspector output")
        index, kind, bl, bc, el, ec, names, refs, strings, tokens = fields
        bl, bc, el, ec = map(int, (bl, bc, el, ec))
        begin = position(bl, bc)
        end = position(el, ec, inclusive_end=True)
        fragment = encoded[begin:end].decode("utf-16-le")
        if kind == "BSHAssignment":
            # BeanShell's expression node excludes the statement terminator.
            trailing = encoded[end:].decode("utf-16-le")
            if not re.match(r"\s*;", trailing):
                raise ValueError(f"Top-level initializer has no semicolon at {bl}")
            fragment += ";"
        declarations.append(Declaration(int(index), kind, bl,
            tuple(filter(None, names.split(","))), frozenset(decode(refs).splitlines()),
            tuple(decode(strings).splitlines()), tuple(decode(tokens).splitlines()), fragment))
    if not declarations or len({d.index for d in declarations}) != len(declarations):
        raise ValueError("Declaration inspector returned no/duplicate nodes")
    return declarations


def literal_identifier(literal: str) -> str | None:
    try:
        value = json.loads(literal)
    except (ValueError, TypeError):
        return None
    return value if isinstance(value, str) and IDENTIFIER.fullmatch(value) else None


def music_closure(declarations: list[Declaration]) -> tuple[list[Declaration], dict]:
    definitions = defaultdict(list)
    for declaration in declarations:
        for name in declaration.names:
            definitions[name].append(declaration.index)
    roots = set(ENTRY_ROOTS) | {name for name in definitions if name.startswith(PREFIX_ROOTS)}
    missing = sorted(ENTRY_ROOTS - definitions.keys())
    if missing:
        raise ValueError(f"Required music entry/cleanup roots absent: {missing}")
    unknown = [d for d in declarations if d.kind not in DECLARATION_KINDS]
    if (len(unknown) != 1 or unknown[0].kind != UNRELATED_STATEMENT
            or UNRELATED_STATEMENT_CALL not in unknown[0].references
            or sha256(unknown[0].source.encode("utf-8")) != UNRELATED_STATEMENT_SHA256):
        raise ValueError("Top-level executable statements changed; review initialization side effects before rebuilding")
    selected = {d.index for d in declarations if d.kind == "BSHImportDeclaration"}
    by_index = {d.index: d for d in declarations}
    pending = list(roots)
    visited = set()
    dynamic_dependencies = set()
    while pending:
        name = pending.pop()
        if name in visited:
            continue
        visited.add(name)
        for index in definitions.get(name, ()):
            if index in selected:
                continue
            selected.add(index)
            declaration = by_index[index]
            pending.extend(declaration.references)
            # Preserve script-defined names mentioned in string literals too;
            # property/API strings do not become accidental method invocations.
            for literal in declaration.strings:
                target = literal_identifier(literal)
                if target in definitions:
                    dynamic_dependencies.add(target)
                    pending.append(target)
    kept = [d for d in declarations if d.index in selected]
    dangling = sorted({ref for d in kept for ref in d.references if ref in definitions}
        - {name for d in kept for name in d.names})
    if dangling:
        raise ValueError(f"Music closure omitted defined dependencies: {dangling}")
    executable = [d for d in kept if "eval" in d.references or "evalCode" in d.references or "loadJava" in d.references]
    if executable:
        raise ValueError("Dynamic source execution in retained declarations requires an explicit reviewed closure rule")
    reflection = []
    reflected_names = {"getMethod", "getDeclaredMethod", "getField", "getDeclaredField", "invokeMethod", "loadClass", "forName"}
    for declaration in kept:
        if declaration.references & reflected_names:
            reflection.append({"declarations": list(declaration.names), "lineInPreparedSource": declaration.begin_line,
                "operations": sorted(declaration.references & reflected_names), "stringLiterals": sorted(set(declaration.strings))})
    report = {
        "entryRoots": sorted(ENTRY_ROOTS), "prefixRoots": list(PREFIX_ROOTS), "resolvedRoots": sorted(roots),
        "stringDefinedDependencies": sorted(dynamic_dependencies),
        "retainedTopLevelNodes": len(kept), "originalTopLevelNodes": len(declarations),
        "retainedKinds": dict(sorted(Counter(d.kind for d in kept).items())),
        "retainedClasses": [name for d in kept if d.kind == "BSHClassDeclaration" for name in d.names],
        "retainedDeclarations": sorted({name for d in kept for name in d.names}),
        "dynamicSourceExecution": [], "reviewedReflection": reflection,
        "omittedNonDeclaration": {"kind": unknown[0].kind, "sha256": sha256(unknown[0].source.encode("utf-8")),
            "reason": "Unrelated group-invite music card AppID initializer; not reachable from retained music declarations"},
        "policy": "Whole declarations, original order and source slices; every lexical identifier and defined-name string literal closes transitively; all imports retained",
    }
    return kept, report


def gzip_bytes(data: bytes) -> bytes:
    output = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=output, mtime=0, compresslevel=9) as stream:
        stream.write(data)
    return output.getvalue()


def validate_program_asset_name(name: str) -> None:
    if Path(name).name != name or not name.endswith(".gzip") or name.endswith(".gz"):
        raise ValueError("Music program asset must use .gzip; Android's asset merger rewrites .gz assets")


def generate(args: argparse.Namespace, temporary: Path) -> tuple[bytes, bytes]:
    validate_program_asset_name(PROGRAM_ASSET_NAME)
    inputs = source_inputs(args.source_root)
    java, javac, jars = find_tools(args)
    bsh = compile_beanshell(args, temporary, javac)
    inspector = args.source_root / HARNESS / "MusicProgramAst.java"
    classes = temporary / "program-classes"
    run([javac, "-encoding", "UTF-8", "-classpath", bsh, "-d", classes, inspector], "compile build-only declaration inspector")
    runtime_jars = [p for p in jars if p.name.startswith(("kotlin-stdlib", "kotlin-reflect", "annotations-"))]
    compiler_cp = os.pathsep.join(map(str, jars))
    program_cp = os.pathsep.join(map(str, [classes, bsh, *runtime_jars]))
    run([java, "-Xmx1g", "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
         "-jvm-target", "17", "-classpath", program_cp, "-d", classes,
         args.source_root / ADAPTER, args.source_root / HARNESS / "MusicProgramBuild.kt"],
        "compile unchanged production SourceAdapter for offline program generation")
    prepared = temporary / "prepared.java"
    opens = ["--add-opens=java.base/" + name + "=ALL-UNNAMED" for name in (
        "java.lang", "java.lang.reflect", "java.lang.invoke", "java.util", "java.util.function",
        "java.util.concurrent", "java.util.concurrent.atomic", "java.util.regex", "java.io", "java.nio",
        "java.nio.charset", "java.net", "java.math", "java.lang.ref")]
    run([java, "-Xmx1g", *opens, "-cp", program_cp, "t.mma.hooks.items.chatinputmenu.MusicProgramBuildKt",
         args.source_root / REFERENCE, prepared], "execute pure compatibility rewrite and production source adapter")
    table = temporary / "declarations.tsv"
    run([java, "-Xmx1g", "-cp", program_cp, "bsh.MusicProgramAst", prepared, table], "inspect real BeanShell declarations and lexical references")
    source = prepared.read_text(encoding="utf-8")
    declarations = inspect_declarations(source, table)
    kept, closure = music_closure(declarations)
    program = ("// Generated by scripts/build_tiantian_music_program.py; do not edit.\n"
               "// Whole music dependency declarations from the unchanged compatibility/source adapter.\n"
               + "\n\n".join(d.source for d in kept) + "\n").encode("utf-8")
    # Parse the exact final output too, catching source-span/token-boundary errors.
    final_source = temporary / "program.java"
    final_source.write_bytes(program)
    final_table = temporary / "program.tsv"
    run([java, "-Xmx1g", "-cp", program_cp, "bsh.MusicProgramAst", final_source, final_table],
        "parse exact generated music program")
    reparsed = inspect_declarations(program.decode("utf-8"), final_table)
    signature = lambda d: (d.kind, d.names, d.references, d.strings, d.tokens)
    if [signature(d) for d in reparsed] != [signature(d) for d in kept]:
        raise ValueError("Original source slices did not preserve exact declaration/token semantics")
    compressed = gzip_bytes(program)
    manifest = {
        "format": 1, "programFormat": "gzip-utf8-beanshell-source", "program": PROGRAM_ASSET_NAME,
        "inputs": inputs,
        "output": {"compressedBytes": len(compressed), "compressedSha256": sha256(compressed),
            "sourceUtf8Bytes": len(program), "sourceSha256": sha256(program), "sourceCharacters": len(program.decode("utf-8")),
            "preparedSourceCharacters": len(source), "preparedSourceSha256": sha256(source.encode("utf-8"))},
        "closure": closure,
        "safety": {"payloadExecutedDuringBuild": False, "networkUsed": False, "serializedAst": False,
            "referenceAssetsModified": False, "runtimeStateShared": False},
    }
    if source_inputs(args.source_root) != inputs:
        raise ValueError("Music program sources changed during generation; retry only after source freeze")
    return compressed, (json.dumps(manifest, ensure_ascii=False, indent=2, sort_keys=True) + "\n").encode("utf-8")


def validate_existing(root: Path) -> None:
    output = root / OUTPUT
    manifest = json.loads((output / "program-manifest.json").read_text(encoding="utf-8"))
    validate_program_asset_name(manifest["program"])
    if manifest["program"] != PROGRAM_ASSET_NAME:
        raise ValueError("Music program asset name differs from the generator")
    if manifest["inputs"] != source_inputs(root):
        raise ValueError("Music program inputs changed; rebuild the program assets")
    compressed = (output / PROGRAM_ASSET_NAME).read_bytes()
    program = gzip.decompress(compressed)
    record = manifest["output"]
    if len(compressed) != record["compressedBytes"] or sha256(compressed) != record["compressedSha256"]:
        raise ValueError("Compressed program bytes/hash differ from manifest")
    if len(program) != record["sourceUtf8Bytes"] or sha256(program) != record["sourceSha256"]:
        raise ValueError("Program source bytes/hash differ from manifest")
    source = program.decode("utf-8")
    if len(source) != record["sourceCharacters"]:
        raise ValueError("Program character count differs from manifest")
    if manifest["programFormat"] != "gzip-utf8-beanshell-source" or manifest["safety"]["serializedAst"]:
        raise ValueError("Program must contain source, never evaluated/shared AST")
    print(f"PASS music program manifest: {record['sourceCharacters']} chars, "
          f"{manifest['closure']['retainedTopLevelNodes']} complete declarations, "
          f"{len(manifest['closure']['retainedClasses'])} generated classes")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-root", type=Path, default=ROOT)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--kotlin-lib", type=Path)
    parser.add_argument("--bsh-jar", type=Path)
    parser.add_argument("--temp-root", type=Path)
    parser.add_argument("--check", action="store_true", help="fully regenerate and require exact committed assets")
    parser.add_argument("--verify-inputs", action="store_true", help="fast input/content hash and gzip integrity check, no compiler")
    args = parser.parse_args()
    args.source_root = args.source_root.resolve()
    validate_program_asset_name(PROGRAM_ASSET_NAME)
    if (args.source_root / OUTPUT / "program.java.gz").exists():
        raise ValueError("Legacy .gz music asset remains; rename it to .gzip before building")
    verify_source_tree_order(args.source_root)
    if args.verify_inputs:
        validate_existing(args.source_root)
        return 0
    if args.temp_root:
        args.temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="hchat-music-program-", dir=args.temp_root) as directory:
        program, manifest = generate(args, Path(directory))
    output = args.source_root / OUTPUT
    if args.check:
        for name, expected in ((PROGRAM_ASSET_NAME, program), ("program-manifest.json", manifest)):
            if (output / name).read_bytes() != expected:
                raise ValueError(f"Generated {name} differs; regenerate and review the music program")
        print("PASS real compatibility/source-adapter/lexical-closure exact reproducibility")
    else:
        output.mkdir(parents=True, exist_ok=True)
        (output / PROGRAM_ASSET_NAME).write_bytes(program)
        (output / "program-manifest.json").write_bytes(manifest)
        print("WROTE music program source gzip and provenance/closure manifest")
    validate_existing(args.source_root)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        raise SystemExit(error.returncode if isinstance(error, subprocess.CalledProcessError) else 1)
