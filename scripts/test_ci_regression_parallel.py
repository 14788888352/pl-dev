#!/usr/bin/env python3
"""Guard parallel regression/build topology, fail-closed release gates and run handoff."""
from __future__ import annotations

import ast
import gzip
from itertools import product
import io
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from zipfile import ZipFile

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
        (directory / "Hchat-release-signed.apk").write_bytes(b"signed apk")
        mapping = directory / ("Hchat-release-mapping-" + "a" * 40 + ".txt.gz")
        mapping.write_bytes(gzip.compress(b"mapping bytes"))
        success = api["stage"](directory, {"GITHUB_SHA": "a" * 40, "HCAT_VERSION_NAME": "6.3.5",
                                           "HCAT_VERSION_CODE": "603", "HCAT_CHANGE_LOG": "- update"})
        assert success["sha"] == "a" * 40
        assert api["verify"](directory, "a" * 40)["version_name"] == "6.3.5"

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


def main() -> None:
    workflow = WORKFLOW.read_text(encoding="utf-8")
    deps = workflow.split("  regression-deps:\n", 1)[1].split("\n  regression:\n", 1)[0]
    regression = workflow.split("  regression:\n", 1)[1].split("\n  build:\n", 1)[0]
    build = workflow.split("  build:\n", 1)[1].split("\n  release:\n", 1)[0]
    release = workflow.split("  release:\n", 1)[1]
    once(deps, r"uses: actions/cache@v4")
    once(deps, r"scripts/ci/prepare_regression_deps\.py --monet")
    once(regression, r"uses: actions/cache/restore@v4")
    once(regression, r"scripts/ci/prepare_regression_deps\.py --monet")
    assert "needs: regression-deps" in regression
    assert "fetch-depth: 2" in regression, "HEAD^ must be available to the baseline regression verifier"
    checkout = regression.split("- name: 拉取回归源码", 1)[1].split("- name:", 1)[0]
    assert re.search(r"(?m)^          fetch-depth: 2$", checkout), "Regression baseline checkout must fetch one parent"
    dependency_cache = deps.split("uses: actions/cache@v4", 1)[1].split("- name:", 1)[0]
    matrix_cache = regression.split("uses: actions/cache/restore@v4", 1)[1].split("- name:", 1)[0]
    paths = re.findall(r"(?m)^            /tmp/[^\s]+$", dependency_cache)
    restored_paths = re.findall(r"(?m)^            /tmp/[^\s]+$", matrix_cache)
    assert paths and paths == restored_paths, "Every isolated matrix runner must restore exactly the dependency job cache paths"
    keys = re.findall(r"(?m)^          key: (.+)$", dependency_cache)
    restored_keys = re.findall(r"(?m)^          key: (.+)$", matrix_cache)
    assert len(keys) == len(restored_keys) == 1 and keys == restored_keys, "Matrix runners must address the same saved cache"
    assert "test -f /tmp/" not in regression, "Do not assume /tmp from another Actions job exists locally"
    assert "fail-fast: false" in regression
    assert "matrix:" in regression and "timeout-minutes: 30" in regression
    for token in ("REGRESSION_COMMAND", "set -euo pipefail", "bash -euo pipefail -c"):
        assert token in regression, token
    embedded_music_matrix_tests(regression)
    generated_class_command_guard_tests(workflow)
    music_program_command_guard_tests(workflow)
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
                assert "uses: actions/cache/restore@v4" in mutated
        except AssertionError:
            pass
        else:
            raise AssertionError("Negative workflow mutation was not rejected: " + label)
    print("PASS parallel CI graph, release gates, candidate metadata and corrupt-mapping rejection")


if __name__ == "__main__":
    main()
