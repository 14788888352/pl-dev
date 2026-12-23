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


APK = "Hchat-release-signed.apk"
MANIFEST = "release-candidate.json"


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
