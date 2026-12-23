#!/usr/bin/env python3
"""Prepare pinned regression classpaths, reusing verified cache entries; no Gradle."""
from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import time
import urllib.request
from zipfile import BadZipFile, ZipFile


SCRIPTS = Path(__file__).resolve().parents[1]
CENTRAL = "https://repo.maven.apache.org/maven2/"
COMMON = (
    *((f"org/jetbrains/kotlin/{name}/{version}/{name}-{version}.jar",
       f"hchat-voice-regression/{name}-{version}.jar") for name, version in (
        ("kotlin-compiler-embeddable", "2.4.0"),
        ("kotlin-build-tools-api", "2.4.0"),
        ("kotlin-stdlib", "2.4.0"),
        ("kotlin-script-runtime", "2.4.0"),
        ("kotlin-reflect", "1.6.10"),
        ("kotlin-daemon-embeddable", "2.4.0"),
    )),
    ("org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.8.0/kotlinx-coroutines-core-jvm-1.8.0.jar",
     "hchat-voice-regression/kotlinx-coroutines-core-jvm-1.8.0.jar"),
    ("org/jetbrains/annotations/13.0/annotations-13.0.jar", "hchat-voice-regression/annotations-13.0.jar"),
    ("org/jetbrains/intellij/deps/trove4j/1.0.20200330/trove4j-1.0.20200330.jar",
     "hchat-voice-regression/trove4j-1.0.20200330.jar"),
    ("org/json/json/20240303/json-20240303.jar", "hchat-voice-json.jar"),
    ("com/squareup/okhttp3/okhttp/4.12.0/okhttp-4.12.0.jar", "hchat-quote-okhttp.jar"),
    ("com/squareup/okio/okio-jvm/3.6.0/okio-jvm-3.6.0.jar", "hchat-quote-okio.jar"),
    ("com/alibaba/fastjson2/fastjson2/2.0.61.android8/fastjson2-2.0.61.android8.jar", "hchat-panel-fastjson.jar"),
)


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def valid_archive(path: Path) -> bool:
    try:
        with ZipFile(path) as archive:
            return bool(archive.namelist()) and archive.testzip() is None
    except (OSError, ValueError, BadZipFile):
        return False


def load_report(path: Path) -> list[dict]:
    try:
        report = json.loads(path.read_text(encoding="utf-8"))
        return [record for record in report if isinstance(record, dict)] if isinstance(report, list) else []
    except (OSError, ValueError):
        return []


def matches(path: Path, record: dict, url: str) -> bool:
    return (record.get("url") == url and path.is_file() and not path.is_symlink()
            and path.stat().st_size == record.get("size")
            and sha256(path) == record.get("sha256") and valid_archive(path))


def fetch(url: str) -> bytes:
    for attempt in range(3):
        try:
            with urllib.request.urlopen(url, timeout=90) as response:
                body = response.read(128 * 1024 * 1024 + 1)
            if not body or len(body) > 128 * 1024 * 1024:
                raise ValueError("Invalid regression dependency size: " + url)
            return body
        except (OSError, ValueError):
            if attempt == 2:
                raise
            time.sleep(2 * (attempt + 1))
    raise AssertionError("unreachable")


def prepare_common(root: Path, downloader=fetch) -> None:
    report_path = root / "hchat-voice-regression/common-dependencies.json"
    previous = {record.get("filename"): record for record in load_report(report_path)}
    report = []
    for artifact, relative in COMMON:
        path, url = root / relative, CENTRAL + artifact
        if matches(path, previous.get(relative, {}), url):
            print("Reused " + relative, flush=True)
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            temporary = path.with_suffix(path.suffix + ".download")
            temporary.write_bytes(downloader(url))
            if not valid_archive(temporary):
                temporary.unlink()
                raise ValueError("Invalid regression dependency archive: " + url)
            temporary.replace(path)
            print("Prepared " + relative, flush=True)
        report.append(dict(url=url, filename=relative, size=path.stat().st_size, sha256=sha256(path)))
    report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")


def prepare_monet(output: Path, downloader=fetch, artifacts=None) -> None:
    if artifacts is None:
        spec = importlib.util.spec_from_file_location("hchat_monet_dependencies", SCRIPTS / "prepare_monet_regression_deps.py")
        module = importlib.util.module_from_spec(spec)
        assert spec.loader is not None
        spec.loader.exec_module(module)
        artifacts = module.ARTIFACTS
    output.mkdir(parents=True, exist_ok=True)
    records = {record.get("filename"): record for record in load_report(output / "dependencies.json")}
    report = []
    for base, artifact in artifacts:
        path = output / artifact.rsplit("/", 1)[-1]
        if not matches(path, records.get(path.name, {}), base + artifact):
            temporary = path.with_suffix(path.suffix + ".download")
            temporary.write_bytes(downloader(base + artifact))
            if not valid_archive(temporary):
                temporary.unlink()
                raise ValueError("Invalid regression dependency archive: " + base + artifact)
            if path.suffix == ".aar":
                with ZipFile(temporary) as archive:
                    archive.read("classes.jar")
            temporary.replace(path)
            print("Prepared " + path.name, flush=True)
        else:
            print("Reused " + path.name, flush=True)
        if path.suffix == ".aar":
            with ZipFile(path) as archive:
                classes = archive.read("classes.jar")
            extracted = path.with_suffix(".jar")
            if not extracted.is_file() or extracted.read_bytes() != classes:
                extracted.write_bytes(classes)
        report.append(dict(url=base + artifact, filename=path.name, size=path.stat().st_size, sha256=sha256(path)))
    (output / "dependencies.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(f"PASS {len(report)} verified Monet regression dependencies", flush=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("/tmp"))
    parser.add_argument("--monet", action="store_true")
    args = parser.parse_args()
    root = args.root.resolve()
    prepare_common(root)
    if args.monet:
        prepare_monet(root / "hchat-monet-regression")


if __name__ == "__main__":
    main()
