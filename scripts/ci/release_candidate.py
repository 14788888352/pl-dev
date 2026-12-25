#!/usr/bin/env python3
"""Bind the current run's signed APK and gzip mapping to its source SHA and version."""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import unicodedata
from zipfile import BadZipFile, ZipFile
import zlib


APK = "Hchat-release-signed.apk"
MANIFEST = "release-candidate.json"
MUSIC_DIRECTORY = "assets/tiantian_music_program"
MUSIC_PROGRAM_NAME = "program.java.gzip"
MUSIC_PROGRAM = MUSIC_DIRECTORY + "/" + MUSIC_PROGRAM_NAME
MUSIC_MANIFEST = MUSIC_DIRECTORY + "/program-manifest.json"


def file_digest(path: Path) -> str:
    if path.is_symlink() or not path.is_file() or path.stat().st_size == 0:
        raise ValueError("Missing or invalid candidate file: " + path.name)
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def validate_metadata(metadata: dict, expected_sha: str) -> tuple[str, str]:
    if not re.fullmatch(r"[0-9a-f]{40}", expected_sha) or metadata.get("sha") != expected_sha:
        raise ValueError("Release candidate/source SHA mismatch")
    version = metadata.get("version_name", "")
    code = metadata.get("version_code", "")
    if not isinstance(version, str) or not re.fullmatch(r"[0-9]+\.[0-9]\.[0-9]", version):
        raise ValueError("Invalid normalized release version")
    if not isinstance(code, str) or not re.fullmatch(r"[1-9][0-9]{0,9}", code) or int(code) > 2147483647:
        raise ValueError("Invalid release version code")
    if not isinstance(metadata.get("change_log"), str) or not metadata["change_log"].strip():
        raise ValueError("Missing release change log")
    return version, code


def expected_names(sha: str) -> set[str]:
    return {APK, f"Hchat-release-mapping-{sha}.txt.gz"}


def unique_json_object(pairs: list[tuple[str, object]]) -> dict:
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate music manifest key: " + key)
        result[key] = value
    return result


def verify_music_program(apk: Path) -> None:
    """Check the packaged bytes, never execute source or accept a renamed fallback."""
    try:
        with ZipFile(apk) as archive:
            entries = {}
            spellings = {}
            for entry in archive.infolist():
                name = entry.orig_filename
                parts = (name[:-1] if entry.is_dir() else name).split("/")
                if (name != entry.filename or "\\" in name or name.startswith("/")
                        or any(ord(char) < 32 or ord(char) == 127 for char in name)
                        or unicodedata.normalize("NFC", name) != name
                        or any(part in ("", ".", "..") or ":" in part or part.endswith((" ", "."))
                               for part in parts)):
                    raise ValueError("Confusable APK ZIP path: " + repr(name))
                key = name.rstrip("/").casefold()
                if key in entries:
                    raise ValueError("Duplicate or confusable APK ZIP path: " + name)
                entries[key] = entry
                for index in range(1, len(parts) + 1):
                    prefix = "/".join(parts[:index])
                    folded = prefix.casefold()
                    if folded in spellings and spellings[folded] != prefix:
                        raise ValueError("Confusable APK ZIP path: " + name)
                    spellings[folded] = prefix
                mode = stat.S_IFMT(entry.external_attr >> 16)
                if mode not in (0, stat.S_IFREG, stat.S_IFDIR) or (
                        mode != 0 and ((mode == stat.S_IFDIR) != entry.is_dir())):
                    raise ValueError("Non-regular APK ZIP entry: " + name)
                if (key == MUSIC_DIRECTORY.casefold() and name != MUSIC_DIRECTORY + "/"
                        or key.startswith(MUSIC_DIRECTORY.casefold() + "/")
                        and name not in (MUSIC_PROGRAM, MUSIC_MANIFEST)):
                    raise ValueError("Unexpected music program APK path: " + name)
            for entry in entries.values():
                parts = entry.filename.rstrip("/").split("/")
                for index in range(1, len(parts)):
                    parent = entries.get("/".join(parts[:index]).casefold())
                    if parent is not None and not parent.is_dir():
                        raise ValueError("Confusable APK ZIP file/directory path: " + entry.filename)
            # Read every entry, including unrelated assets/DEX, to validate all CRCs
            # and local-header names rather than trusting only the central directory.
            damaged = archive.testzip()
            if damaged is not None:
                raise ValueError("APK ZIP CRC mismatch: " + damaged)
            names = {entry.filename for entry in entries.values()}
            for required in (MUSIC_PROGRAM, MUSIC_MANIFEST):
                if required not in names:
                    raise ValueError("Missing exact music program APK asset: " + required)
            manifest = json.loads(archive.read(MUSIC_MANIFEST).decode("utf-8"), object_pairs_hook=unique_json_object)
            compressed = archive.read(MUSIC_PROGRAM)
    except (OSError, EOFError, BadZipFile, RuntimeError, NotImplementedError, zlib.error) as error:
        raise ValueError("Invalid APK ZIP integrity: " + str(error)) from error

    if (not isinstance(manifest, dict) or type(manifest.get("format")) is not int or manifest["format"] != 1
            or manifest.get("program") != MUSIC_PROGRAM_NAME
            or manifest.get("programFormat") != "gzip-utf8-beanshell-source"):
        raise ValueError("Invalid music program manifest format or exact program path")
    output = manifest.get("output")
    if not isinstance(output, dict):
        raise ValueError("Missing music program manifest output")
    for field in ("compressedBytes", "sourceUtf8Bytes", "sourceCharacters"):
        if type(output.get(field)) is not int or output[field] <= 0:
            raise ValueError("Invalid music program manifest output: " + field)
    for field in ("compressedSha256", "sourceSha256"):
        if not isinstance(output.get(field), str) or not re.fullmatch(r"[0-9a-f]{64}", output[field]):
            raise ValueError("Invalid music program manifest output: " + field)
    if len(compressed) != output["compressedBytes"]:
        raise ValueError("Music program compressedBytes mismatch")
    if hashlib.sha256(compressed).hexdigest() != output["compressedSha256"]:
        raise ValueError("Music program compressedSha256 mismatch")

    # A single complete gzip member is the generator/runtime contract.  Enforce
    # its CRC/trailer and reject concatenated members, junk and truncated streams.
    inflater = zlib.decompressobj(16 + zlib.MAX_WBITS)
    pending = compressed
    chunks = []
    size = 0
    try:
        while pending:
            block = inflater.decompress(pending, 1024 * 1024)
            size += len(block)
            if size > output["sourceUtf8Bytes"]:
                raise ValueError("Music program sourceUtf8Bytes mismatch")
            chunks.append(block)
            pending = inflater.unconsumed_tail
            if inflater.unused_data:
                raise ValueError("Music program gzip has trailing data or multiple members")
        if not inflater.eof:
            raise ValueError("Music program gzip stream is incomplete")
    except zlib.error as error:
        raise ValueError("Invalid music program gzip integrity: " + str(error)) from error
    source = b"".join(chunks)
    if len(source) != output["sourceUtf8Bytes"]:
        raise ValueError("Music program sourceUtf8Bytes mismatch")
    if hashlib.sha256(source).hexdigest() != output["sourceSha256"]:
        raise ValueError("Music program sourceSha256 mismatch")
    try:
        text = source.decode("utf-8")
    except UnicodeDecodeError as error:
        raise ValueError("Music program source is invalid UTF-8") from error
    if len(text) != output["sourceCharacters"]:
        raise ValueError("Music program sourceCharacters mismatch")


def verify(directory: Path, expected_sha: str) -> dict:
    path = directory / MANIFEST
    if path.is_symlink():
        raise ValueError("Candidate manifest must be a regular file")
    metadata = json.loads(path.read_text(encoding="utf-8"))
    validate_metadata(metadata, expected_sha)
    files = metadata.get("files")
    if not isinstance(files, dict) or set(files) != expected_names(expected_sha):
        raise ValueError("Candidate must contain exactly the signed APK and same-SHA gzip mapping")
    for name, digest in files.items():
        if file_digest(directory / name) != digest:
            raise ValueError("Candidate digest mismatch: " + name)
    verify_music_program(directory / APK)
    mapping = directory / f"Hchat-release-mapping-{expected_sha}.txt.gz"
    size = 0
    with gzip.open(mapping, "rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            size += len(block)
    if size == 0:
        raise ValueError("Candidate mapping is empty")
    return metadata


def stage(directory: Path, environ: dict[str, str]) -> dict:
    sha = environ["GITHUB_SHA"]
    metadata = dict(sha=sha, version_name=environ["HCAT_VERSION_NAME"],
                    version_code=environ["HCAT_VERSION_CODE"], change_log=environ["HCAT_CHANGE_LOG"])
    validate_metadata(metadata, sha)
    metadata["files"] = {name: file_digest(directory / name) for name in sorted(expected_names(sha))}
    (directory / MANIFEST).write_text(json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return verify(directory, sha)


def export_environment(metadata: dict, destination: Path) -> None:
    version, code = validate_metadata(metadata, metadata["sha"])
    values = dict(HCAT_VERSION_NAME=version, HCAT_VERSION_CODE=code, HCAT_RELEASE_TAG="v" + version,
                  HCAT_RELEASE_TITLE=version, HCAT_APK_NAME=APK)
    # Avoid sourcing an artifact as shell code; only validated scalar values enter GITHUB_ENV.
    with destination.open("a", encoding="utf-8") as stream:
        for key, value in values.items():
            stream.write(f"{key}={value}\n")
        delimiter = "HCHAT_CHANGE_LOG_" + hashlib.sha256(metadata["change_log"].encode()).hexdigest()
        if delimiter in metadata["change_log"].splitlines():
            raise ValueError("Invalid release note delimiter")
        stream.write(f"HCAT_CHANGE_LOG<<{delimiter}\n{metadata['change_log']}\n{delimiter}\n")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("stage", "verify"))
    parser.add_argument("--directory", type=Path, default=Path("dist"))
    args = parser.parse_args()
    if args.mode == "stage":
        metadata = stage(args.directory, os.environ)
    else:
        metadata = verify(args.directory, os.environ["GITHUB_SHA"])
        export_environment(metadata, Path(os.environ["GITHUB_ENV"]))
    print(f"PASS same-SHA signed release candidate: {metadata['sha']} / {metadata['version_name']}")


if __name__ == "__main__":
    main()
