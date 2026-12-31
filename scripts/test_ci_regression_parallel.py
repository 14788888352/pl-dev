#!/usr/bin/env python3
"""Guard parallel regression/build topology, fail-closed release gates and run handoff."""
from __future__ import annotations

import ast
import gzip
import hashlib
from itertools import product
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import warnings
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

from ci.jvm_runtime import java_executable

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts/ci/release_candidate.py"
WORKFLOW = ROOT / ".github/workflows/android-single.yml"


def once(text: str, expression: str) -> re.Match[str]:
    found = list(re.finditer(expression, text, re.MULTILINE))
    assert len(found) == 1, f"expected exactly one {expression!r}, found {len(found)}"
    return found[0]


def load_script() -> dict[str, object]:
    module = ast.parse(SCRIPT.read_text(encoding="utf-8"), filename=str(SCRIPT))
    namespace: dict[str, object] = {"__name__": "release_candidate_test", "__file__": str(SCRIPT)}
    exec(compile(module, str(SCRIPT), "exec"), namespace)
    return namespace


def music_apk_entries(source: bytes | None = None) -> list[tuple[str, bytes]]:
    # This is inert source text, never evaluated by a music/runtime interpreter.
    source = source if source is not None else '// ZIP fixture 中文 😀\nString fixture = "ready";\n'.encode("utf-8")
    compressed = gzip.compress(source, mtime=0)
    manifest = {
        "format": 1, "program": "program.java.gzip", "programFormat": "gzip-utf8-beanshell-source",
        "output": {"compressedBytes": len(compressed), "compressedSha256": hashlib.sha256(compressed).hexdigest(),
                   "sourceUtf8Bytes": len(source), "sourceSha256": hashlib.sha256(source).hexdigest(),
                   "sourceCharacters": len(source.decode("utf-8", errors="replace"))},
    }
    prefix = "assets/tiantian_music_program/"
    return [("AndroidManifest.xml", b"minimal APK fixture"),
            (prefix + "program.java.gzip", compressed),
            (prefix + "program-manifest.json", json.dumps(manifest, ensure_ascii=False).encode("utf-8"))]


def write_music_apk(path: Path, entries: list[tuple[str, bytes]], **kwargs) -> None:
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", UserWarning)  # Deliberate duplicate-ZIP negative fixtures.
        with ZipFile(path, "w", **kwargs) as archive:
            for name, data in entries:
                entry = ZipInfo(name)
                # Preserve deliberately invalid Windows separators/NULs instead
                # of letting ZipInfo normalize them before the gate sees bytes.
                entry.filename = entry.orig_filename = name
                entry.compress_type = archive.compression
                archive.writestr(entry, data)


def candidate_tests() -> None:
    api = load_script()
    validate = api["validate_metadata"]
    assert callable(validate)
    good = {"sha": "a" * 40, "version_name": "6.3.5", "version_code": "603", "change_log": "- update"}
    assert validate(good, "a" * 40) == ("6.3.5", "603")
    mutations = (
        ({**good, "sha": "b" * 40}, "SHA"),
        ({**good, "version_name": "6.10.0"}, "version"),
        ({**good, "version_code": "2147483648"}, "version code"),
        ({**good, "change_log": "\n"}, "change log"),
    )
    for metadata, message in mutations:
        try:
            validate(metadata, "a" * 40)
        except ValueError as error:
            assert message.lower() in str(error).lower()
        else:
            raise AssertionError("Candidate metadata mutation accepted: " + message)

    with tempfile.TemporaryDirectory() as temporary:
        directory = Path(temporary)
        write_music_apk(directory / "Hchat-release-signed.apk", music_apk_entries())
        mapping = directory / ("Hchat-release-mapping-" + "a" * 40 + ".txt.gz")
        mapping.write_bytes(gzip.compress(b"mapping bytes"))
        success = api["stage"](directory, {"GITHUB_SHA": "a" * 40, "HCAT_VERSION_NAME": "6.3.5",
                                           "HCAT_VERSION_CODE": "603", "HCAT_CHANGE_LOG": "- update"})
        assert success["sha"] == "a" * 40
        assert api["verify"](directory, "a" * 40)["version_name"] == "6.3.5"
        environment = directory / "github-env"
        api["export_environment"](success, environment)
        exported = environment.read_text(encoding="utf-8")
        for value in ("HCAT_VERSION_NAME=6.3.5\n", "HCAT_VERSION_CODE=603\n", "HCAT_RELEASE_TAG=v6.3.5\n",
                      "HCAT_RELEASE_TITLE=6.3.5\n", "HCAT_APK_NAME=Hchat-release-signed.apk\n"):
            assert value in exported, value
        assert "\n- update\n" in exported and exported.count("HCAT_CHANGE_LOG<<") == 1

        try:
            api["verify"](directory, "b" * 40)
        except ValueError as error:
            assert "SHA" in str(error)
        else:
            raise AssertionError("Candidate from another source SHA accepted")

        # A stale digest fails before gzip; recomputing the manifest must still fail
        # on gzip integrity, rather than allowing corrupt bytes through staging.
        mapping.write_bytes(b"corrupt")
        try:
            api["verify"](directory, "a" * 40)
        except ValueError as error:
            assert "digest mismatch" in str(error)
        else:
            raise AssertionError("Digest-mismatched mapping accepted")
        try:
            api["stage"](directory, {"GITHUB_SHA": "a" * 40, "HCAT_VERSION_NAME": "6.3.5",
                                     "HCAT_VERSION_CODE": "603", "HCAT_CHANGE_LOG": "- update"})
        except (OSError, EOFError):
            pass
        else:
            raise AssertionError("Corrupt gzip mapping accepted")


def music_candidate_tests() -> None:
    api = load_script()
    prefix = "assets/tiantian_music_program/"
    program = prefix + "program.java.gzip"
    manifest_name = prefix + "program-manifest.json"
    original = music_apk_entries()
    compressed = dict(original)[program]
    source = gzip.decompress(compressed)
    environ = {"GITHUB_SHA": "a" * 40, "HCAT_VERSION_NAME": "6.3.5",
               "HCAT_VERSION_CODE": "603", "HCAT_CHANGE_LOG": "- update"}

    def update_manifest(entries, change):
        manifest = json.loads(dict(entries)[manifest_name])
        change(manifest)
        encoded = json.dumps(manifest, ensure_ascii=False).encode("utf-8")
        return [(name, encoded if name == manifest_name else data) for name, data in entries]

    def replace_program(data):
        entries = [(name, data if name == program else payload) for name, payload in original]
        return update_manifest(entries, lambda manifest: manifest["output"].update(
            compressedBytes=len(data), compressedSha256=hashlib.sha256(data).hexdigest()))

    cases = [
        ("missing program", [(name, data) for name, data in original if name != program], "Missing exact"),
        ("AGP asset merger stripped and inflated asset", [(prefix + "program.java" if name == program else name,
                                               source if name == program else data) for name, data in original], "path"),
        ("legacy .gz asset", [(prefix + "program.java.gz" if name == program else name, data)
                              for name, data in original], "path"),
        ("extra bare-source fallback", original + [(prefix + "program.java", source)], "path"),
        ("extra directory asset", original + [(prefix + "unexpected.txt", b"extra")], "path"),
        ("duplicate program", original + [(program, compressed)], "Duplicate"),
        ("duplicate manifest", original + [(manifest_name, dict(original)[manifest_name])], "Duplicate"),
        ("duplicate unrelated asset", original + [("classes.dex", b"first"), ("classes.dex", b"second")], "Duplicate"),
        ("case-folded program alias", original + [(program.upper(), compressed)], "path"),
        ("case-folded directory alias", original + [("ASSETS/elsewhere.txt", b"alias")], "path"),
        ("file/directory prefix collision", original + [("collision", b"file"), ("collision/nested", b"child")], "path"),
        ("repeated trailing separator", original + [("unrelated//", b"")], "path"),
        ("non-normalized Unicode path", original + [("assets/cafe\u0301.txt", b"alias")], "path"),
        ("missing manifest", [(name, data) for name, data in original if name != manifest_name], "Missing exact"),
        ("program path is a directory", [(name + "/" if name == program else name, data)
                                         for name, data in original], "path"),
        ("non-ZIP APK", None, "ZIP integrity"),
        ("raw source at gzip path", replace_program(source), "gzip"),
        ("invalid gzip", replace_program(b"corrupt gzip"), "gzip"),
        ("truncated gzip trailer", replace_program(compressed[:-4]), "gzip"),
        ("gzip trailing junk", replace_program(compressed + b"junk"), "gzip"),
        ("gzip trailing zero padding", replace_program(compressed + b"\x00"), "gzip"),
        ("concatenated gzip members", replace_program(compressed + gzip.compress(b"more", mtime=0)), "gzip"),
        ("invalid UTF-8", music_apk_entries(b"// fixture\n\xff\xfe"), "UTF-8"),
        ("invalid JSON manifest", [(name, b"{" if name == manifest_name else data) for name, data in original], ""),
        ("non-object manifest", [(name, b"[]" if name == manifest_name else data) for name, data in original], "format"),
        ("non-UTF8 manifest", [(name, b"\xff" if name == manifest_name else data) for name, data in original], ""),
        ("duplicate JSON keys", [(name, data[:-1] + b', "format": 1}' if name == manifest_name else data)
                                 for name, data in original], "Duplicate"),
    ]
    damaged = bytearray(compressed)
    damaged[-8] ^= 1
    cases.append(("gzip CRC mismatch", replace_program(bytes(damaged)), "gzip"))
    for path in ("/" + program, "./" + program, prefix + "../program.java.gzip", prefix + "./program.java.gzip",
                 prefix + "/program.java.gzip", program.replace("/", "\\"), program + ".", program + " ",
                 "C:/" + program, program + "\x00alias", prefix + "nested/program.java.gzip"):
        cases.append(("ambiguous/renamed path " + repr(path),
                      [(path if name == program else name, data) for name, data in original], "path"))
    for field, value in (("program", "program.java"), ("program", "program.java.gz"),
                         ("program", "./program.java.gzip"), ("program", program), ("program", "../program.java.gzip"),
                         ("format", 2), ("format", True), ("programFormat", "serialized-ast"), ("output", [])):
        cases.append(("manifest " + field + "=" + repr(value),
                      update_manifest(original, lambda manifest, key=field, changed=value: manifest.update({key: changed})),
                      "manifest"))
    for field in ("compressedBytes", "compressedSha256", "sourceUtf8Bytes", "sourceSha256", "sourceCharacters"):
        value = json.loads(dict(original)[manifest_name])["output"][field]
        changed = "0" * 64 if isinstance(value, str) else value + 1
        cases.append(("mismatched " + field, update_manifest(original, lambda manifest, key=field, data=changed:
                      manifest["output"].update({key: data})), field))
        cases.append(("missing " + field, update_manifest(original, lambda manifest, key=field:
                      manifest["output"].pop(key)), field))
    for field in ("compressedBytes", "sourceUtf8Bytes", "sourceCharacters"):
        for value in (True, 0, -1, "10", 1.0):
            cases.append(("invalid " + field + "=" + repr(value),
                          update_manifest(original, lambda manifest, key=field, data=value:
                                          manifest["output"].update({key: data})), field))
    for field in ("compressedSha256", "sourceSha256"):
        for value in ("g" * 64, "A" * 64, "0" * 63, 123):
            cases.append(("invalid " + field + "=" + repr(value),
                          update_manifest(original, lambda manifest, key=field, data=value:
                                          manifest["output"].update({key: data})), field))

    with tempfile.TemporaryDirectory() as temporary:
        directory = Path(temporary)
        apk = directory / "Hchat-release-signed.apk"
        (directory / ("Hchat-release-mapping-" + "a" * 40 + ".txt.gz")).write_bytes(gzip.compress(b"mapping bytes"))
        for entries, options in ((original, {}), (original, {"compression": ZIP_DEFLATED}),
                                 ([("assets/", b""), (prefix, b"")] + original, {}),
                                 (music_apk_entries(b"// large inert fixture\n" * 100000), {})):
            write_music_apk(apk, entries, **options)
            assert api["stage"](directory, environ)["sha"] == "a" * 40
            assert api["verify"](directory, "a" * 40)["version_name"] == "6.3.5"

        def rejected(label, expected):
            # Rebind the outer release digest deliberately: APK asset verification
            # must fail independently in stage AND the release job's verify mode.
            metadata = {"sha": "a" * 40, "version_name": "6.3.5", "version_code": "603", "change_log": "- update",
                        "files": {name: api["file_digest"](directory / name) for name in api["expected_names"]("a" * 40)}}
            (directory / "release-candidate.json").write_text(json.dumps(metadata), encoding="utf-8")
            for mode, call in (("verify", lambda: api["verify"](directory, "a" * 40)),
                               ("stage", lambda: api["stage"](directory, environ))):
                try:
                    call()
                except ValueError as error:
                    assert expected.lower() in str(error).lower(), (label, mode, str(error))
                else:
                    raise AssertionError(f"Invalid music APK accepted by {mode}: {label}")

        for label, entries, expected in cases:
            if entries is None:
                apk.write_bytes(b"not an APK ZIP")
            else:
                write_music_apk(apk, entries)
            rejected(label, expected)

        for path in (program, manifest_name, "classes.dex"):
            entries = original + ([(path, b"unrelated DEX CRC fixture")] if path == "classes.dex" else [])
            write_music_apk(apk, entries)
            with ZipFile(apk) as archive:
                entry = archive.getinfo(path)
            damaged = bytearray(apk.read_bytes())
            offset = entry.header_offset
            offset += 30 + int.from_bytes(damaged[offset + 26:offset + 28], "little") + int.from_bytes(
                damaged[offset + 28:offset + 30], "little")
            damaged[offset] ^= 1  # Retain central/local CRCs; only payload is damaged.
            apk.write_bytes(damaged)
            rejected("ZIP CRC " + path, "CRC")

        write_music_apk(apk, original)
        with ZipFile(apk) as archive:
            offset = archive.getinfo(program).header_offset + 30
        damaged = bytearray(apk.read_bytes())
        damaged[offset] ^= 1
        apk.write_bytes(damaged)
        rejected("local/central ZIP name mismatch", "ZIP")

        link = ZipInfo("assets/music-link")
        link.create_system = 3
        link.external_attr = 0o120777 << 16
        write_music_apk(apk, original)
        with ZipFile(apk, "a") as archive:
            archive.writestr(link, b"tiantian_music_program/program.java.gzip")
        rejected("ZIP symlink", "Non-regular")
    print(f"PASS music candidate gate: four valid ZIPs; {len(cases) + 5} corrupt/path/manifest cases rejected by BOTH stage and verify")


def release_gate_tests(release: str) -> None:
    condition = once(release, r"^    if: (.+)$").group(1)
    comparisons = [term.strip() for term in condition.split("&&")]
    required = {"github.ref": "refs/heads/main", "needs.regression.result": "success",
                "needs.build.result": "success"}
    parsed = {}
    for comparison in comparisons:
        match = re.fullmatch(r"([\w.]+) == '([^']+)'", comparison)
        assert match, "Only explicit success comparisons belong in the release gate"
        assert match[1] not in parsed, "Duplicate release gate comparison"
        parsed[match[1]] = match[2]
    assert parsed == required, "Publishing must require main + both successful job results"
    for ref, regression, build in product(("refs/heads/main", "refs/heads/other"),
                                           ("success", "failure", "cancelled", "skipped"),
                                           ("success", "failure", "cancelled", "skipped")):
        context = {"github.ref": ref, "needs.regression.result": regression, "needs.build.result": build}
        actual = all(context[key] == expected for key, expected in parsed.items())
        assert actual == (ref == "refs/heads/main" and regression == build == "success")
    print("PASS release gate: 32 main/branch × success/failure/cancelled/skipped combinations")


def dependency_cache_tests() -> None:
    helper = ROOT / "scripts/ci/prepare_regression_deps.py"
    namespace = {"__name__": "regression_deps_test", "__file__": str(helper)}
    exec(compile(helper.read_text(encoding="utf-8"), str(helper), "exec"), namespace)
    jar_stream = io.BytesIO()
    with ZipFile(jar_stream, "w") as archive:
        archive.writestr("test/Fixture.class", b"compiled fixture")
    jar = jar_stream.getvalue()
    aar_stream = io.BytesIO()
    with ZipFile(aar_stream, "w") as archive:
        archive.writestr("classes.jar", jar)
    aar = aar_stream.getvalue()
    fetched = []

    def downloader(url: str) -> bytes:
        fetched.append(url)
        return aar if url.endswith(".aar") else jar

    with tempfile.TemporaryDirectory() as temporary:
        root = Path(temporary)
        namespace["prepare_common"](root, downloader)
        expected = len(namespace["COMMON"])
        assert len(fetched) == expected, "Cold cache must fetch each common dependency"
        fetched.clear()
        namespace["prepare_common"](root, downloader)
        assert not fetched, "Warm common cache must avoid every network request"
        # A readable but tampered archive is detected by the stored SHA-256, not size alone.
        relative = namespace["COMMON"][0][1]
        cached = root / relative
        damaged = bytearray(cached.read_bytes())
        damaged[-1] ^= 1
        cached.write_bytes(damaged)
        namespace["prepare_common"](root, downloader)
        assert len(fetched) == 1 and cached.read_bytes() == jar, "Only corrupted common entry should be fetched"
        fetched.clear()
        assets = (("https://fixtures.invalid/", "fixture.aar"), ("https://fixtures.invalid/", "standalone.jar"))
        output = root / "hchat-monet-regression"
        namespace["prepare_monet"](output, downloader, assets)
        assert len(fetched) == 2
        fetched.clear()
        (output / "fixture.jar").unlink()
        namespace["prepare_monet"](output, downloader, assets)
        assert not fetched and (output / "fixture.jar").read_bytes() == jar, "Missing AAR extraction must be recreated offline"
        (output / "standalone.jar").write_bytes(b"corrupt")
        namespace["prepare_monet"](output, downloader, assets)
        assert fetched == ["https://fixtures.invalid/standalone.jar"], "Monet corruption must not redownload other entries"
        # Failed downloads never replace the previous cached file.
        cached.write_bytes(b"previous cache")
        try:
            namespace["prepare_common"](root, lambda url: b"bad zip")
        except ValueError:
            assert cached.read_bytes() == b"previous cache"
        else:
            raise AssertionError("Invalid dependency archive accepted")
    print("PASS cold/warm/corrupt dependency cache and offline AAR extraction recovery")


def java_runtime_tests() -> None:
    with tempfile.TemporaryDirectory() as temporary:
        root = Path(temporary)
        tool = root / ".toolchain"
        tool.mkdir()
        path_java = root / "path-java"
        path_java.write_bytes(b"JVM fixture")
        configured = root / "configured-java"
        configured.write_bytes(b"configured JVM fixture")
        no_lookup = lambda name: None
        path_lookup = lambda name: str(path_java) if name == "java" else None
        # Reproduce CI: a tool directory exists, but it contains no JDK.
        for platform_name in ("posix", "nt"):
            assert java_executable(tool, environ={"JAVA": str(configured)}, which=path_lookup,
                                   platform_name=platform_name) == str(configured)
            assert java_executable(tool, environ={}, which=path_lookup,
                                   platform_name=platform_name) == str(path_java)
            home = root / ("jdk-" + platform_name)
            binary = home / "bin" / ("java.exe" if platform_name == "nt" else "java")
            binary.parent.mkdir(parents=True)
            binary.write_bytes(b"JAVA_HOME JVM fixture")
            assert java_executable(tool, environ={"JAVA_HOME": str(home)}, which=path_lookup,
                                   platform_name=platform_name) == str(binary)
            bundled = tool / "jdk-21.0.13+9" / "bin" / binary.name
            bundled.parent.mkdir(parents=True, exist_ok=True)
            bundled.write_bytes(b"bundled JVM fixture")
            assert java_executable(tool, environ={}, which=no_lookup,
                                   platform_name=platform_name) == str(bundled)
            # A real bundle must not displace an explicitly configured CI JVM.
            assert java_executable(tool, environ={"JAVA": str(configured)}, which=no_lookup,
                                   platform_name=platform_name) == str(configured)
        assert java_executable(None, environ={"JAVA": "java"}, which=path_lookup) == str(path_java)
        try:
            java_executable(tool, environ={"JAVA": str(root / "missing-java")}, which=path_lookup)
        except FileNotFoundError as error:
            assert "Configured JAVA" in str(error)
        else:
            raise AssertionError("Missing explicit JVM was silently overridden")
        try:
            java_executable(None, environ={}, which=no_lookup)
        except FileNotFoundError:
            pass
        else:
            raise AssertionError("Nonexistent JVM was accepted")
    print("PASS JVM resolver: JAVA/JAVA_HOME/PATH precedence, partial tool directory, Windows/Linux bundle and missing-JVM guards")


def embedded_music_matrix_tests(regression: str) -> None:
    required = {
        "test_voice_display_duration.py": ("voice", ""),
        "test_tiantian_music_assets.py": ("abi", ""),
        "build_tiantian_music_program.py": ("abi", " --check"),
        "test_tiantian_music_module.py": ("abi", ""),
        "check_tiantian_music_module_sdk.py": ("abi", ""),
        "test_bsh_generated_class_failure.py": ("abi", ""),
        "test_module_script_session.py": ("media", ""),
    }

    def validate(job: str) -> None:
        commands = {}
        for suite in re.split(r"(?m)^          - suite: ", job)[1:]:
            name = suite.splitlines()[0].strip()
            block = once(suite, r"^            command: \|\n((?:              .*\n|\n)*)").group(1)
            for line in block.splitlines():
                match = re.fullmatch(r"              python3(?: -B)? scripts/((?:test|check|build)_[\w]+\.py)(.*)", line)
                if match and match[1] in required:
                    commands.setdefault(match[1], []).append((name, match[2]))
        for script, (suite, arguments) in required.items():
            assert commands.get(script) == [(suite, arguments)], f"{script} must run once with {arguments!r}, in {suite}"

    validate(regression)
    for script in required:
        command = "              python3 scripts/" + script + required[script][1] + "\n"
        assert command in regression, script
        mutations = [(regression.replace(command, "", 1), "missing " + script),
                     (regression.replace(command, command + command, 1), "duplicate " + script)]
        if script == "test_tiantian_music_module.py":
            mutations.append((regression.replace(command, command.rstrip("\n") + " --source-only\n", 1),
                              "source-only module smoke test"))
        if script == "test_bsh_generated_class_failure.py":
            media_marker = "          - suite: media\n            command: |\n"
            assert regression.count(media_marker) == 1
            mutations.extend((
                (regression.replace(command, "", 1).replace(media_marker, media_marker + command, 1),
                 "generated-class test outside ABI"),
                (regression.replace(command, command.rstrip("\n") + " --source-only\n", 1),
                 "generated-class test with partial-mode argument"),
            ))
        for mutated, label in mutations:
            try:
                validate(mutated)
            except AssertionError:
                pass
            else:
                raise AssertionError("Embedded music workflow mutation accepted: " + label)
    print("PASS embedded music CI: seven full checks exactly once in voice/abi/media; missing, duplicate, wrong-suite and partial-mode mutations rejected")


def generated_class_command_guard_tests(workflow: str) -> None:
    script = ROOT / "scripts/ci/parallel_regressions.py"
    namespace = {"__name__": "parallel_regressions_test", "__file__": str(script)}
    exec(compile(ast.parse(script.read_text(encoding="utf-8")), str(script), "exec"), namespace)
    validate = namespace["generated_class_regression"]
    validate(workflow)
    command = "              python3 scripts/test_bsh_generated_class_failure.py\n"
    media_marker = "          - suite: media\n            command: |\n"
    assert workflow.count(command) == 1 and workflow.count(media_marker) == 1
    mutations = (
        (workflow.replace(command, "", 1), "missing"),
        (workflow.replace(command, command + command, 1), "duplicate"),
        (workflow.replace(command, "", 1).replace(media_marker, media_marker + command, 1), "wrong suite"),
        (workflow.replace(command, command.rstrip("\n") + " --source-only\n", 1), "partial mode"),
    )
    for mutated, label in mutations:
        try:
            validate(mutated)
        except AssertionError:
            pass
        else:
            raise AssertionError("Generated-class command guard accepted mutation: " + label)
    print("PASS generated-class command guard rejects missing, duplicate, wrong-suite and partial-mode commands")


def music_program_command_guard_tests(workflow: str) -> None:
    script = ROOT / "scripts/ci/parallel_regressions.py"
    namespace = {"__name__": "parallel_regressions_test", "__file__": str(script)}
    exec(compile(ast.parse(script.read_text(encoding="utf-8")), str(script), "exec"), namespace)
    validate = namespace["music_program_regression"]
    validate(workflow)
    command = "              python3 scripts/build_tiantian_music_program.py --check\n"
    media_marker = "          - suite: media\n            command: |\n"
    assert workflow.count(command) == 1 and workflow.count(media_marker) == 1
    bare = command.replace(" --check", "")
    mutations = (
        (workflow.replace(command, "", 1), "missing"),
        (workflow.replace(command, command + command, 1), "duplicate"),
        (workflow.replace(command, "", 1).replace(media_marker, media_marker + command, 1), "wrong suite"),
        (workflow.replace(command, bare, 1), "write mode without --check"),
        (workflow.replace(command, command.replace("--check", "--verify-inputs"), 1), "hash-only mode"),
        (workflow.replace(command, command.rstrip("\n") + " --verify-inputs\n", 1), "extra hash-only argument"),
        (workflow.replace(command, command.rstrip("\n") + " --source-only\n", 1), "extra partial-mode argument"),
        (workflow.replace(command, command.rstrip("\n") + " --check\n", 1), "duplicate argument"),
        (workflow.replace(command, command.replace("python3 ", "python3 -B "), 1), "alternate interpreter arguments"),
        (workflow.replace(command, command.replace("python3 ", "node "), 1), "wrong interpreter"),
    )
    for mutated, label in mutations:
        try:
            validate(mutated)
        except AssertionError:
            pass
        else:
            raise AssertionError("Music-program command guard accepted mutation: " + label)

    # Once this command becomes the parent workflow, the ordinary baseline
    # contract must retain its meaningful --check argument on later changes.
    baseline_commands = namespace["baseline_commands"]
    calls = []

    class BaselineGit:
        def run(self, args, **kwargs):
            calls.append(args)
            return subprocess.CompletedProcess(args, 0, stdout=workflow)

    namespace["subprocess"] = BaselineGit()
    baseline = baseline_commands("fixture-parent")
    assert baseline.count(command.strip()) == 1, "Future baselines must retain the full music-program check"
    assert calls == [["git", "show", "fixture-parent:.github/workflows/android-single.yml"]]
    print("PASS music-program command guard rejects ten missing/duplicate/suite/mode/argument mutations and preserves future baselines")


def cold_start_matrix_tests(regression: str) -> None:
    """Guard each new full command, including all distinct Monet mutant arguments."""
    required = {
        "python3 -B scripts/test_ui_cold_boot.py": "contracts",
        "python3 -B scripts/test_globalbackground_cold_start.py": "ui1970",
        "python3 -B scripts/test_globalbackground_late_install.py": "ui1970",
        "python3 -B scripts/test_globalbackground_late_install.py --mutant": "ui1970",
        "python3 -B scripts/test_globalbackground_statusbar_cold_start.py --mutants": "ui1970",
        "python3 -B scripts/test_group_bar_cold_start.py": "ui1970",
        "python3 -B scripts/test_group_bar_cold_start.py --mutant missing-native": "ui1970",
        "python3 -B scripts/test_group_bar_cold_start.py --mutant wrong-gate": "ui1970",
        "python3 -B scripts/test_group_bar_cold_start.py --mutant unfocused-native": "ui1970",
        "python3 -B scripts/test_group_bar_cold_start.py --mutant stale-probe": "ui1970",
        "python3 -B scripts/test_monet_cold_start.py": "monet",
        "python3 -B scripts/test_monet_cold_start.py --negative-control no-early": "monet",
        "python3 -B scripts/test_monet_cold_start.py --negative-control no-adopt": "monet",
        "python3 -B scripts/test_monet_cold_start.py --negative-control early-build": "monet",
        "python3 -B scripts/test_wekit_panel_settings.py": "panel",
        "python3 -B scripts/test_wekit_settings_shell.py": "panel",
        "python3 -B scripts/test_settings_compose_context.py": "panel",
        "python3 -B scripts/test_settings_compose_context.py --mutant": "panel",
        "python3 -B scripts/test_module_resources_context.py": "panel",
        "python3 -B scripts/test_module_resources_context.py --mutant": "panel",
        "python3 -B scripts/test_settings_open_failure.py": "panel",
        "python3 -B scripts/test_settings_open_failure.py --mutant": "panel",
        "python3 -B scripts/test_home_side_panel_3220_attach.py": "panel",
        "python3 -B scripts/test_home_side_panel_feature_start.py": "panel",
        "python3 -B scripts/test_home_native_startup_storage.py --mutants": "panel",
        "python3 -B scripts/test_home_avatar_settings_interaction.py --mutants": "panel",
        "python3 -B scripts/test_home_avatar_effect_modes.py --mutants": "panel",
        "python3 -B scripts/test_home_avatar_preferences.py --mutants": "panel",
        "python3 -B scripts/test_home_toolbar_pending.py --mutant": "panel",
        "python3 -B scripts/test_home_status_3220.py": "panel",
        "python3 -B scripts/test_home_status_3220.py --mutant pending-error": "panel",
        "python3 -B scripts/test_home_status_3220.py --mutant drop-wallet-refresh": "panel",
        "python3 -B scripts/test_home_status_3220.py --mutant wallet-epoch": "panel",
    }

    def validate(job: str) -> None:
        found = {command: [] for command in required}
        for suite in re.split(r"(?m)^          - suite: ", job)[1:]:
            name = suite.splitlines()[0].strip()
            block = once(suite, r"^            command: \|\n((?:              .*\n|\n)*)").group(1)
            for line in block.splitlines():
                command = line.removeprefix("              ")
                if command in found:
                    found[command].append(name)
        for command, suite in required.items():
            assert found[command] == [suite], f"Exact cold-start command must run once in {suite}: {command}"

    validate(regression)
    count = 0
    for command in required:
        line = "              " + command + "\n"
        for changed, label in (("", "missing"), (line + line, "duplicate"),
                               (line.rstrip("\n") + " --source-only\n", "partial mode")):
            mutated = regression.replace(line, changed, 1)
            assert mutated != regression, command
            try:
                validate(mutated)
            except AssertionError:
                count += 1
            else:
                raise AssertionError(f"Cold-start command mutation accepted: {label}: {command}")
    print(f"PASS {len(required)} exact cold-start/settings/attach CI commands and {count} missing/duplicate/argument mutations")


def cache_step(job: str, name: str) -> str:
    marker = once(job, r"^      - name: " + re.escape(name) + r"$")
    return re.split(r"(?m)^      - name: ", job[marker.end():], maxsplit=1)[0]


def regression_cache_contract(workflow: str) -> None:
    deps = workflow.split("  regression-deps:\n", 1)[1].split("\n  regression:\n", 1)[0]
    regression = workflow.split("  regression:\n", 1)[1].split("\n  build:\n", 1)[0]
    dependency_cache = cache_step(deps, "缓存固定回归依赖")
    shared = cache_step(regression, "还原跨 job 回归依赖缓存")
    restore = cache_step(regression, "还原原版负一屏独立依赖缓存")
    save = cache_step(regression, "保存原版负一屏独立依赖缓存")
    once(dependency_cache, r"^        uses: actions/cache@v4$")
    once(shared, r"^        uses: actions/cache/restore@v4$")
    assert not re.search(r"(?m)^        if:", shared), "Shared dependencies must reach every suite"
    paths = re.findall(r"(?m)^            /tmp/[^\s]+$", dependency_cache)
    assert paths and paths == re.findall(r"(?m)^            /tmp/[^\s]+$", shared), "Shared cache paths differ"
    keys = re.findall(r"(?m)^          key: (.+)$", dependency_cache)
    assert len(keys) == 1 and keys == re.findall(r"(?m)^          key: (.+)$", shared), "Shared cache keys differ"
    panel_key = "${{ runner.os }}-hchat-wekit-panel-v1-${{ hashFiles('scripts/prepare_wekit_panel_regression_deps.py', 'scripts/fixtures/wekit_panel_original/dependencies.lock.json') }}"
    for block, action, guard in ((restore, "restore", "matrix.suite == 'panel'"),
                                 (save, "save", "success() && matrix.suite == 'panel'")):
        once(block, rf"^        uses: actions/cache/{action}@v4$")
        assert re.findall(r"(?m)^        if: (.+)$", block) == [guard], "Panel cache suite/success guard differs"
        assert re.findall(r"(?m)^          path: (.+)$", block) == ["/tmp/hchat-wekit-panel-regression"], "Panel cache path differs"
        assert re.findall(r"(?m)^          key: (.+)$", block) == [panel_key], "Panel cache dependency hash/key differs"
        assert not re.search(r"(?m)^            /tmp/|^          restore-keys:", block), "Panel cache must not restore extra paths/keys"
    for block in (dependency_cache, shared):
        assert "hchat-wekit-panel" not in block and "prepare_wekit_panel" not in block, "Panel dependencies polluted shared cache"
    # Extra unnamed or misnamed actions must not bypass the per-step checks.
    assert len(re.findall(r"(?m)^        uses: actions/cache/restore@v4$", regression)) == 2
    once(regression, r"^        uses: actions/cache/save@v4$")


def regression_cache_negative_tests(workflow: str) -> None:
    regression_cache_contract(workflow)
    regression = workflow.split("  regression:\n", 1)[1].split("\n  build:\n", 1)[0]
    mutations = []
    for name, action in (("还原原版负一屏独立依赖缓存", "restore"), ("保存原版负一屏独立依赖缓存", "save")):
        block = cache_step(regression, name)
        guard = once(block, r"^        if: .+$").group()
        key = once(block, r"^          key: .+$").group()
        path = "          path: /tmp/hchat-wekit-panel-regression"
        for changed, label in (
            (block.replace(guard + "\n", ""), "missing guard"),
            (block.replace("matrix.suite == 'panel'", "matrix.suite == 'contracts'"), "wrong suite"),
            (block.replace(guard, guard + "\n" + guard), "duplicate guard"),
            (block.replace(path, "          path: /tmp/hchat-voice-regression"), "shared path"),
            (block.replace(path, path + "\n" + path), "duplicate path"),
            (block.replace("dependencies.lock.json", "wrong.lock.json"), "wrong dependency hash"),
            (block.replace("-hchat-wekit-panel-v1-", "-hchat-regression-v1-"), "shared namespace"),
            (block.replace(key, key + "\n          restore-keys: shared-prefix"), "fallback key"),
            (block.replace(f"uses: actions/cache/{action}@v4", "uses: actions/cache@v4"), "wrong action"),
        ):
            mutations.append((workflow.replace(block, changed, 1), name + ": " + label))
        mutations.append((workflow.replace("      - name: " + name + block, "", 1), name + ": missing step"))
        mutations.append((workflow.replace("      - name: " + name + block, ("      - name: " + name + block) * 2, 1), name + ": duplicate step"))
    shared = cache_step(regression, "还原跨 job 回归依赖缓存")
    mutations.extend((workflow.replace(shared, changed, 1), label) for changed, label in (
        (shared.replace("uses: actions/cache/restore@v4", "uses: actions/cache@v4"), "shared restore removed"),
        (shared.replace("/tmp/hchat-voice-regression", "/tmp/hchat-wekit-panel-regression"), "shared path pollution"),
        (shared.replace("prepare_regression_deps.py", "prepare_wekit_panel_regression_deps.py"), "shared key pollution"),
    ))
    save = cache_step(regression, "保存原版负一屏独立依赖缓存")
    mutations.append((workflow.replace(save, save.replace("success() && ", ""), 1), "save success gate removed"))
    for mutated, label in mutations:
        assert mutated != workflow, label
        try:
            regression_cache_contract(mutated)
        except AssertionError:
            pass
        else:
            raise AssertionError("Cache contract accepted mutation: " + label)
    print(f"PASS exact shared/panel cache isolation and {len(mutations)} negative mutations")


def main() -> None:
    workflow = WORKFLOW.read_text(encoding="utf-8")
    deps = workflow.split("  regression-deps:\n", 1)[1].split("\n  regression:\n", 1)[0]
    regression = workflow.split("  regression:\n", 1)[1].split("\n  build:\n", 1)[0]
    build = workflow.split("  build:\n", 1)[1].split("\n  release:\n", 1)[0]
    release = workflow.split("  release:\n", 1)[1]
    once(deps, r"uses: actions/cache@v4")
    once(deps, r"scripts/ci/prepare_regression_deps\.py --monet")
    regression_cache_negative_tests(workflow)
    once(regression, r"scripts/ci/prepare_regression_deps\.py --monet")
    assert "needs: regression-deps" in regression
    assert "fetch-depth: 2" in regression, "HEAD^ must be available to the baseline regression verifier"
    checkout = regression.split("- name: 拉取回归源码", 1)[1].split("- name:", 1)[0]
    assert re.search(r"(?m)^          fetch-depth: 2$", checkout), "Regression baseline checkout must fetch one parent"
    assert "test -f /tmp/" not in regression, "Do not assume /tmp from another Actions job exists locally"
    assert "fail-fast: false" in regression
    assert "matrix:" in regression and "timeout-minutes: 30" in regression
    for token in ("REGRESSION_COMMAND", "set -euo pipefail", "bash -euo pipefail -c"):
        assert token in regression, token
    embedded_music_matrix_tests(regression)
    generated_class_command_guard_tests(workflow)
    music_program_command_guard_tests(workflow)
    cold_start_matrix_tests(regression)
    assert not re.search(r"(?m)^    needs:", build), "APK build must not wait for regression jobs"
    once(release, r"needs:\n      - regression\n      - build")
    once(workflow, r"^permissions:\n  contents: read$")
    once(release, r"permissions:\n      contents: write")
    once(release, r"actions/download-artifact@v4")
    once(release, r"scripts/ci/release_candidate\.py verify")
    once(release, r"gh release create \"\$tag\"")
    once(build, r"gzip -n -9 -c app/build/outputs/mapping/release/mapping\.txt > \"\$mapping_path\"")
    once(release, r'--target "\$GITHUB_SHA"')
    assert "id-token: write" not in workflow

    release_gate_tests(release)
    candidate_tests()
    music_candidate_tests()
    dependency_cache_tests()
    java_runtime_tests()
    # Execute the structural command-coverage test against the current staged workflow.
    baseline = os.environ.get("HCHAT_REGRESSION_BASELINE", "HEAD^")
    result = subprocess.run([sys.executable, "scripts/ci/parallel_regressions.py", "--baseline-ref", baseline], cwd=ROOT)
    if result.returncode:
        raise SystemExit(result.returncode)

    # Negative contracts prove removing fetch depth or matrix cache restore is detected.
    for old, new, label in (
        ("          fetch-depth: 2\n", "          fetch-depth: 1\n", "shallow checkout"),
        ("uses: actions/cache/restore@v4", "uses: actions/cache@v4", "matrix cache restore"),
    ):
        mutated = workflow.replace(old, new, 1)
        assert mutated != workflow
        try:
            if label == "shallow checkout":
                assert "fetch-depth: 2" in mutated.split("  regression:\n", 1)[1].split("\n  build:\n", 1)[0]
            else:
                regression_cache_contract(mutated)
        except AssertionError:
            pass
        else:
            raise AssertionError("Negative workflow mutation was not rejected: " + label)
    print("PASS parallel CI graph, release gates, candidate metadata and corrupt-mapping rejection")


if __name__ == "__main__":
    main()
