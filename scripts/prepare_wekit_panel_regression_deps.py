#!/usr/bin/env python3
"""Prepare SHA-256-pinned WeKit panel SDK/K2 classpaths, without Gradle or APKs.

The reviewed lock includes real Android Compose 1.13.0-alpha01 / Material 3
1.5.0-alpha29, MaterialSymbols 2.2.1, Coil 3.6.3 and serialization 1.11.0.
Unlike Gradle resolution this deliberately downloads only a fixed test closure.
Every cached archive and extracted classes.jar is checked against the lock.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import time
import urllib.error
import urllib.request
from zipfile import BadZipFile, ZipFile


FIXTURES = Path(__file__).resolve().parent / "fixtures/wekit_panel_original"
LOCK = FIXTURES / "dependencies.lock.json"
MAX_BYTES = 160 * 1024 * 1024


def digest(body: bytes) -> str:
    return hashlib.sha256(body).hexdigest()


def load_lock() -> list[dict]:
    lock = json.loads(LOCK.read_text(encoding="utf-8"))
    if lock.get("schema") != 1 or lock.get("compiler") != "2.4.0":
        raise ValueError("Unexpected WeKit panel dependency lock schema/compiler")
    records = lock["artifacts"]
    names = set()
    for record in records:
        name = record["filename"]
        if (name != Path(name).name or name in names or
                not record["url"].startswith(("https://dl.google.com/dl/android/maven2/",
                                              "https://repo.maven.apache.org/maven2/")) or
                record["role"] not in ("classpath", "compiler", "plugin") or
                len(record["sha256"]) != 64 or not 0 < record["size"] <= MAX_BYTES):
            raise ValueError("Invalid fixed dependency record: " + name)
        names.add(name)
    return records


def archive_classes(body: bytes, record: dict) -> bytes | None:
    if len(body) != record["size"] or digest(body) != record["sha256"]:
        raise ValueError("Dependency SHA-256/size mismatch: " + record["filename"])
    with ZipFile(io.BytesIO(body)) as archive:
        if not archive.namelist() or archive.testzip() is not None:
            raise ValueError("Dependency ZIP/CRC mismatch: " + record["filename"])
        if record["filename"].endswith(".aar"):
            classes = archive.read("classes.jar")
            if digest(classes) != record["classes_sha256"]:
                raise ValueError("AAR classes SHA-256 mismatch: " + record["filename"])
            with ZipFile(io.BytesIO(classes)) as compiled:
                if compiled.testzip() is not None:
                    raise ValueError("AAR classes CRC mismatch: " + record["filename"])
            return classes
    return None


def fetch(url: str) -> bytes:
    """At most two transient attempts; an exact-version HTTP 404 fails immediately."""
    for attempt in range(2):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": "Hchat-panel-SDK-regression/1"})
            with urllib.request.urlopen(request, timeout=90) as response:
                body = response.read(MAX_BYTES + 1)
            if not body or len(body) > MAX_BYTES:
                raise ValueError("Invalid dependency download size: " + url)
            return body
        except urllib.error.HTTPError as error:
            if error.code not in (408, 429, 500, 502, 503, 504) or attempt:
                raise
        except (TimeoutError, urllib.error.URLError):
            if attempt:
                raise
        time.sleep(2)
    raise AssertionError("unreachable")


def checked_classes(output: Path, record: dict) -> bytes | None:
    path = output / record["filename"]
    if path.is_symlink():
        raise ValueError("Dependency cache symlink: " + str(path))
    return archive_classes(path.read_bytes(), record)


def verify(output: Path) -> list[dict]:
    """Verify without networking or writing; used before every compiler invocation."""
    records = load_lock()
    for record in records:
        classes = checked_classes(output, record)
        if classes is not None:
            extracted = (output / record["filename"]).with_suffix(".jar")
            if extracted.is_symlink() or digest(extracted.read_bytes()) != record["classes_sha256"]:
                raise ValueError("Extracted AAR classpath mismatch: " + str(extracted))
    return records


def properties(text: str) -> dict[str, str]:
    return dict(line.strip().split("=", 1) for line in text.splitlines()
                if line.strip() and not line.lstrip().startswith(("#", "!")) and "=" in line)


def aar_requirements(output: Path, records: list[dict]) -> dict:
    """Read requirements from the verified real archives, never from lock annotations."""
    requirements = dict(min_compile_sdk=1, min_compile_minor_sdk=0, min_sdk_extension=0,
                        min_agp="1.0.0", metadata_archives=0)
    for record in records:
        if not record["filename"].endswith(".aar"):
            continue
        with ZipFile(output / record["filename"]) as archive:
            name = "META-INF/com/android/build/gradle/aar-metadata.properties"
            if name not in archive.namelist():
                continue
            values = properties(archive.read(name).decode("utf-8"))
        requirements["metadata_archives"] += 1
        for target, key in (("min_compile_sdk", "minCompileSdk"),
                            ("min_compile_minor_sdk", "minCompileMinorSdk"),
                            ("min_sdk_extension", "minCompileSdkExtension")):
            requirements[target] = max(requirements[target], int(values.get(key, "0")))
        agp = values.get("minAndroidGradlePluginVersion", "1.0.0")
        if version_tuple(agp) > version_tuple(requirements["min_agp"]):
            requirements["min_agp"] = agp
    return requirements


def version_tuple(version: str) -> tuple[int, int, int]:
    if not re.fullmatch(r"\d+\.\d+\.\d+", version):
        raise ValueError("Expected stable AGP semantic version: " + version)
    return tuple(map(int, version.split(".")))


def validate_requirements(requirements: dict, api: int, agp: str, minor: int = 0, extension: int = 0) -> None:
    if (api, minor) < (requirements["min_compile_sdk"], requirements["min_compile_minor_sdk"]):
        raise ValueError(f"Real AAR metadata requires compileSdk {requirements['min_compile_sdk']}."
                         f"{requirements['min_compile_minor_sdk']}; actual SDK is {api}.{minor}")
    if extension < requirements["min_sdk_extension"]:
        raise ValueError("Real AAR metadata requires a newer SDK extension")
    if version_tuple(agp) < version_tuple(requirements["min_agp"]):
        raise ValueError(f"Real AAR metadata requires AGP {requirements['min_agp']}; project uses {agp}")


def atomic_write(path: Path, body: bytes) -> None:
    if path.is_symlink():
        raise ValueError("Refusing cache symlink: " + str(path))
    temporary = path.with_name(path.name + ".download")
    if temporary.is_symlink():
        raise ValueError("Refusing temporary cache symlink: " + str(temporary))
    temporary.write_bytes(body)
    temporary.replace(path)


def prepare(output: Path, offline: bool = False) -> None:
    output.mkdir(parents=True, exist_ok=True)
    records = load_lock()
    for record in records:
        path = output / record["filename"]
        try:
            classes = checked_classes(output, record)
            state = "Reused"
        except (OSError, ValueError, KeyError, BadZipFile):
            if offline:
                raise ValueError("Missing or corrupt offline dependency: " + str(path))
            if path.is_symlink():
                raise ValueError("Dependency cache symlink: " + str(path))
            body = fetch(record["url"])
            classes = archive_classes(body, record)
            atomic_write(path, body)
            state = "Prepared"
        if classes is not None:
            extracted = path.with_suffix(".jar")
            if not extracted.is_file() or extracted.is_symlink() or extracted.read_bytes() != classes:
                atomic_write(extracted, classes)
        print(f'{state} {path.name}: {record["sha256"]}', flush=True)
    # This report is informational; it never supplies trusted hashes for the next run.
    report = dict(lock_sha256=digest(LOCK.read_bytes()), artifacts=records)
    atomic_write(output / "dependencies.json", (json.dumps(report, indent=2) + "\n").encode("utf-8"))
    verify(output)
    print(f"PASS {len(records)} fixed WeKit panel dependency archives and AAR classpaths", flush=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--offline", action="store_true", help="validate/repair extracted jars without downloads")
    parser.add_argument("--verify-only", action="store_true", help="read-only validation of archives and classes")
    args = parser.parse_args()
    output = args.output.resolve()
    if args.verify_only:
        print(f"PASS {len(verify(output))} fixed WeKit panel dependencies (read-only)", flush=True)
    else:
        prepare(output, args.offline)


if __name__ == "__main__":
    main()
