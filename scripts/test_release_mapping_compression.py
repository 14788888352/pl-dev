#!/usr/bin/env python3
"""Exercise the release workflow's real mapping compression commands (stdlib only).

Candidate: python -B hc-602-jump-fix/test_release_mapping_compression.py
Committed: python -B scripts/test_release_mapping_compression.py
Explicit:  python -B scripts/test_release_mapping_compression.py --workflow PATH
Use --require-bash in CI to require execution of the extracted Bash block.
On Windows, Git's usr/bin is discovered from git.exe as well as standard installs.
If Bash is unavailable, the fallback runs the actual gzip executable with the
strictly validated workflow arguments; it reports shell control flow as static
coverage, rather than claiming to have executed Bash. No behavior test is skipped.
"""

from __future__ import annotations

import argparse
import gzip
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from dataclasses import dataclass


SOURCE = "app/build/outputs/mapping/release/mapping.txt"
SAMPLE_SHA = "0123456789abcdef0123456789abcdef01234567"
SECOND_SHA = "89abcdef0123456789abcdef0123456789abcdef"
APK_NAME = "Hchat-release-signed.apk"
SUCCESS_MARKER = "MAPPING_COMPRESSION_COMPLETED"
CORRUPT_GZIP = b"not-a-valid-gzip-stream\n"
MAPPING_BYTES = (
    b"# compiler: R8\r\n# compiler_version: 8.9.35\r\n"
    + "# Unicode mapping fixture: 中文映射\r\n".encode("utf-8")
    + b"com.example.Message -> a.b:\r\n"
    + b"    1:12:void render(java.lang.String):42:53 -> a\r\n" * 4096
)


def default_workflow() -> Path:
    directory = Path(__file__).resolve().parent
    candidate = directory / "mapping-android-single.yml"
    if directory.name != "scripts" and candidate.is_file():
        return candidate
    return directory.parent / ".github" / "workflows" / "android-single.yml"


def workflow_steps(text: str) -> list[str]:
    """Read this workflow's step blocks without a third-party YAML dependency."""
    starts = list(re.finditer(r"(?m)^      - name: .+$", text))
    if not starts:
        raise AssertionError("No workflow step blocks found")
    return [
        text[match.start() : starts[index + 1].start() if index + 1 < len(starts) else len(text)]
        for index, match in enumerate(starts)
    ]


def unique_step(steps: list[str], needle: str) -> str:
    matches = [step for step in steps if needle in step]
    if len(matches) != 1:
        raise AssertionError(f"Expected exactly one step containing {needle!r}, got {len(matches)}")
    return matches[0]


def bash_body(step: str) -> str:
    lines = step.splitlines()
    start = lines.index("        run: |") + 1
    body = []
    for line in lines[start:]:
        if line.strip() and not line.startswith("          "):
            break
        body.append(line[10:] if line.strip() else "")
    return "\n".join(body) + "\n"


@dataclass(frozen=True)
class WorkflowContract:
    text: str
    release_step: str
    artifact_step: str
    release_script: str
    compression_block: str
    mapping_template: str
    artifact_template: str
    gzip_arguments: tuple[str, ...]
    release_prefix: str

    @classmethod
    def read(cls, path: Path) -> "WorkflowContract":
        text = path.read_text(encoding="utf-8")
        steps = workflow_steps(text)
        release = unique_step(steps, 'gh release create "$tag"')
        candidate = unique_step(steps, "- name: 准备本次构建 R8 映射候选")
        artifact = unique_step(steps, "- name: 交接已签名 APK 与映射候选包")
        script = bash_body(candidate)
        lines = script.splitlines()
        starts = [i for i, line in enumerate(lines) if line.startswith("mapping_path=")]
        ends = [i for i, line in enumerate(lines) if line.startswith("python3 scripts/ci/release_candidate.py stage")]
        if len(starts) != 1 or len(ends) != 1 or starts[0] >= ends[0]:
            raise AssertionError("Cannot isolate the release mapping compression block")
        block = "\n".join(lines[starts[0] : ends[0]]).rstrip() + "\n"
        assignment = re.search(r'^mapping_path="([^"\n]+)"$', block, re.MULTILINE)
        artifact_path = re.search(r"(?m)^            (dist/Hchat-release-mapping-.+\.txt\.gz)$", artifact)
        compression = re.search(
            r'^gzip (?P<flags>-n -9 -c) (?P<source>\S+) > "\$mapping_path"$',
            block,
            re.MULTILINE,
        )
        if assignment is None or artifact_path is None or compression is None:
            raise AssertionError("Mapping path, Artifact path, or gzip -n -9 -c command changed")
        if compression.group("source") != SOURCE:
            raise AssertionError("gzip must read the original R8 mapping.txt directly")
        # Include the actual workflow's errexit and APK path assignment, not a
        # handwritten replacement. The other release commands (gh, notes) stay out.
        error_modes = [line for line in lines[: starts[0]] if line.startswith("set -")]
        apk_assignments = [line for line in lines[: starts[0]] if line.startswith("apk_path=")]
        if len(error_modes) != 1 or len(apk_assignments) != 1:
            raise AssertionError("Cannot extract release error handling and APK assignment")
        prefix = "\n".join(error_modes + apk_assignments) + "\n"
        return cls(
            text, release, artifact, bash_body(release), block,
            assignment.group(1), artifact_path.group(1).strip(),
            tuple(compression.group("flags").split()) + (compression.group("source"),),
            prefix,
        )

    def output_path(self, sha: str = SAMPLE_SHA) -> str:
        return self.mapping_template.replace("${GITHUB_SHA}", sha)

    def validate_commands(self) -> None:
        """Fail closed before the executable fallback interprets any commands."""
        expected_lines = [
            f'mapping_path="dist/Hchat-release-mapping-${{GITHUB_SHA}}.txt.gz"',
            'test -s "$apk_path"',
            f"test -s {SOURCE}",
            f'gzip -n -9 -c {SOURCE} > "$mapping_path"',
            'test -s "$mapping_path"',
            'gzip -t "$mapping_path"',
        ]
        actual = [line for line in self.compression_block.splitlines() if line.strip()]
        if actual != expected_lines:
            raise AssertionError(f"Unexpected compression block:\n{self.compression_block}")
        if self.release_prefix.splitlines() != ['set -euo pipefail', 'apk_path="dist/${HCAT_APK_NAME}"']:
            raise AssertionError("Release errexit/APK prefix changed; review the runner contract")


def tool_candidates(name: str) -> list[Path]:
    candidates = []
    override = os.environ.get(f"{name.upper()}_BIN")
    if override:
        candidates.append(Path(override))
    found = shutil.which(name)
    if found:
        candidates.append(Path(found))
    if os.name == "nt":
        roots = []
        git = shutil.which("git")
        if git:
            git_path = Path(git).resolve()
            roots.extend((git_path.parent.parent, git_path.parent.parent.parent))
        for variable in ("ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA"):
            base = os.environ.get(variable)
            if base:
                roots.extend((Path(base) / "Git", Path(base) / "Programs" / "Git"))
        for root in roots:
            for directory in (root / "usr" / "bin", root / "bin"):
                candidates.append(directory / f"{name}.exe")
    result = []
    seen = set()
    for candidate in candidates:
        key = str(candidate).casefold() if os.name == "nt" else str(candidate)
        if key not in seen and candidate.is_file():
            result.append(candidate)
            seen.add(key)
    return result


def tool_environment(executable: Path) -> dict[str, str]:
    env = os.environ.copy()
    directories = [executable.parent]
    if executable.parent.name.lower() == "bin":
        directories.append(executable.parent.parent / "usr" / "bin")
    env["PATH"] = os.pathsep.join(str(path) for path in directories) + os.pathsep + env.get("PATH", "")
    env["LC_ALL"] = "C"
    # gzip's deprecated options environment variable must not alter the flags under test.
    env.pop("GZIP", None)
    return env


@dataclass(frozen=True)
class RunResult:
    returncode: int
    stdout: str
    stderr: str


class CompressionRunner:
    def __init__(self, contract: WorkflowContract, require_bash: bool = False):
        contract.validate_commands()
        self.contract = contract
        self.bash: Path | None = None
        self.gzip: Path | None = None
        self.probe_errors = []
        for candidate in tool_candidates("bash"):
            try:
                probe = subprocess.run(
                    [str(candidate), "--noprofile", "--norc", "-c", "command -v gzip && gzip --version"],
                    env=tool_environment(candidate), capture_output=True, text=True, timeout=15,
                )
                if probe.returncode == 0:
                    self.bash = candidate
                    break
                self.probe_errors.append(f"{candidate}: exit {probe.returncode}: {probe.stderr.strip()}")
            except (OSError, subprocess.TimeoutExpired) as error:
                self.probe_errors.append(f"{candidate}: {error}")
        if self.bash is not None:
            self.description = f"Bash actual workflow block: {self.bash}"
            return
        if require_bash or os.name != "nt":
            raise RuntimeError("Bash + gzip required; " + "; ".join(self.probe_errors))
        for candidate in tool_candidates("gzip"):
            try:
                probe = subprocess.run(
                    [str(candidate), "--version"], env=tool_environment(candidate),
                    capture_output=True, text=True, timeout=15,
                )
                if probe.returncode == 0:
                    self.gzip = candidate
                    break
                self.probe_errors.append(f"{candidate}: exit {probe.returncode}")
            except (OSError, subprocess.TimeoutExpired) as error:
                self.probe_errors.append(f"{candidate}: {error}")
        if self.gzip is None:
            raise RuntimeError("Actual gzip executable required; set GZIP_BIN. " + "; ".join(self.probe_errors))
        self.description = (
            f"gzip executable fallback: {self.gzip}; actual gzip behavior tested, "
            "Bash control flow has STATIC coverage only"
        )

    def run(self, root: Path, sha: str = SAMPLE_SHA, fault: str | None = None) -> RunResult:
        if fault not in (None, "empty", "corrupt"):
            raise ValueError(f"Unknown fault: {fault}")
        if self.bash is None:
            return self._run_gzip_fallback(root, sha, fault)
        env = tool_environment(self.bash)
        env.update(GITHUB_SHA=sha, HCAT_APK_NAME=APK_NAME)
        fault_function = ""
        if fault is not None:
            # Fault-inject ONLY the compressor. The workflow's own gzip -t still
            # runs the real executable, proving that invalid output stops release.
            payload = ":" if fault == "empty" else "printf '%s\\n' 'not-a-valid-gzip-stream'"
            fault_function = (
                "gzip() {\n"
                '  if [ "${1-}" = "-n" ]; then\n'
                f"    {payload}\n"
                "  else\n"
                '    command gzip "$@"\n'
                "  fi\n"
                "}\n"
            )
        script = (
            self.contract.release_prefix + fault_function + self.contract.compression_block
            + f"printf '%s\\n' '{SUCCESS_MARKER}'\n"
        )
        result = subprocess.run(
            [str(self.bash), "--noprofile", "--norc", "-c", script],
            cwd=root, env=env, capture_output=True, text=True, timeout=30,
        )
        return RunResult(result.returncode, result.stdout, result.stderr)

    def _run_gzip_fallback(self, root: Path, sha: str, fault: str | None) -> RunResult:
        """Mirror only the exact, validated six-command block; run real gzip."""
        assert self.gzip is not None
        source = root / SOURCE
        destination = root / self.contract.output_path(sha)
        for path in (root / "dist" / APK_NAME, source):
            if not path.exists() or path.stat().st_size == 0:
                return RunResult(1, "", f"test -s failed: {path}")
        with destination.open("wb") as output:
            compressed = subprocess.run(
                [str(self.gzip), *self.contract.gzip_arguments],
                cwd=root, env=tool_environment(self.gzip), stdout=output,
                stderr=subprocess.PIPE, timeout=30,
            )
        if compressed.returncode:
            return RunResult(compressed.returncode, "", compressed.stderr.decode("utf-8", errors="replace"))
        if fault is not None:
            destination.write_bytes(b"" if fault == "empty" else CORRUPT_GZIP)
        if destination.stat().st_size == 0:
            return RunResult(1, "", f"test -s failed: {destination}")
        checked = subprocess.run(
            [str(self.gzip), "-t", self.contract.output_path(sha)],
            cwd=root, env=tool_environment(self.gzip), capture_output=True, text=True, timeout=30,
        )
        return RunResult(
            checked.returncode,
            SUCCESS_MARKER + "\n" if checked.returncode == 0 else "",
            checked.stderr,
        )


class ReleaseMappingCompressionTests(unittest.TestCase):
    contract: WorkflowContract
    runner: CompressionRunner

    def setUp(self) -> None:
        temporary = tempfile.TemporaryDirectory(prefix="hchat-mapping-compression-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        (self.root / "dist").mkdir()
        (self.root / "dist" / APK_NAME).write_bytes(b"APK fixture; Gradle is never run.\n")
        self.source = self.root / SOURCE
        self.source.parent.mkdir(parents=True)
        self.source.write_bytes(MAPPING_BYTES)
        os.utime(self.source, ns=(1_700_000_123_000_000_000, 1_700_000_123_000_000_000))

    def assert_success(self, result: RunResult) -> None:
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(SUCCESS_MARKER, result.stdout)

    def assert_failure(self, result: RunResult) -> None:
        self.assertNotEqual(result.returncode, 0, "Broken mapping unexpectedly reached release continuation")
        self.assertNotIn(SUCCESS_MARKER, result.stdout)

    def test_workflow_static_compression_contract(self) -> None:
        self.contract.validate_commands()
        self.assertEqual(self.contract.gzip_arguments, ("-n", "-9", "-c", SOURCE))
        self.assertNotIn("cp ", self.contract.compression_block)
        self.assertNotIn("gzip -f", self.contract.compression_block)

    def test_workflow_static_release_and_artifact_use_same_sha_gzip(self) -> None:
        self.assertEqual(self.contract.mapping_template.count("${GITHUB_SHA}"), 1)
        self.assertTrue(self.contract.mapping_template.endswith(".txt.gz"))
        self.assertEqual(
            self.contract.artifact_template.replace("${{ github.sha }}", SAMPLE_SHA),
            self.contract.output_path(),
        )
        self.assertIn('            "$mapping_path" \\', self.contract.release_step)
        self.assertIn("uses: actions/upload-artifact@v4", self.contract.artifact_step)
        # Check ALL Actions Artifacts, including an accidental second raw mapping upload.
        for step in workflow_steps(self.contract.text):
            if "uses: actions/upload-artifact@" in step:
                self.assertNotIn(SOURCE, step, "An Actions Artifact still uploads raw mapping.txt")
                if "mapping" in step.lower():
                    paths = re.findall(r"(?m)^            (dist/Hchat-release-mapping-.+\.txt\.gz)$", step)
                    self.assertEqual(paths, [self.contract.artifact_template])
        self.assertNotIn(SOURCE, self.contract.release_script.split('gh release create "$tag"', 1)[1])

    def test_actual_round_trip_original_preserved_and_sha_filename(self) -> None:
        before_bytes = self.source.read_bytes()
        before_stat = self.source.stat()
        before_digest = hashlib.sha256(before_bytes).hexdigest()
        self.assert_success(self.runner.run(self.root))
        output = self.root / self.contract.output_path()
        self.assertEqual(output.name, f"Hchat-release-mapping-{SAMPLE_SHA}.txt.gz")
        compressed = output.read_bytes()
        self.assertEqual(gzip.decompress(compressed), before_bytes)
        with gzip.open(output, "rb") as stream:
            self.assertEqual(stream.read(), before_bytes)
        self.assertEqual(self.source.read_bytes(), before_bytes)
        self.assertEqual(hashlib.sha256(self.source.read_bytes()).hexdigest(), before_digest)
        self.assertEqual(self.source.stat().st_mtime_ns, before_stat.st_mtime_ns)
        self.assertEqual(self.source.stat().st_mode, before_stat.st_mode)
        self.assertLess(len(compressed), len(before_bytes))
        self.assertEqual(compressed[:4], b"\x1f\x8b\x08\x00", "gzip must omit original filename metadata")
        self.assertEqual(compressed[4:8], b"\x00" * 4, "gzip -n must omit source mtime")
        self.assertEqual(compressed[8], 2, "gzip -9 must select maximum compression")
        self.assertEqual(
            sorted(path.name for path in (self.root / "dist").iterdir()),
            sorted((APK_NAME, output.name)),
            "Do not stage an uncompressed mapping.txt in dist",
        )

    def test_actual_reproducible_across_mtime_and_sha_changes(self) -> None:
        self.assert_success(self.runner.run(self.root))
        first = (self.root / self.contract.output_path()).read_bytes()
        os.utime(self.source, ns=(1_800_000_456_000_000_000, 1_800_000_456_000_000_000))
        self.assert_success(self.runner.run(self.root, sha=SECOND_SHA))
        second = (self.root / self.contract.output_path(SECOND_SHA)).read_bytes()
        self.assertEqual(first, second, "Source timestamp and destination SHA must not change gzip bytes")
        self.assertEqual(gzip.decompress(second), MAPPING_BYTES)
        self.assertEqual(self.source.read_bytes(), MAPPING_BYTES)

    def test_actual_missing_mapping_fails_before_output(self) -> None:
        self.source.unlink()
        self.assert_failure(self.runner.run(self.root))
        self.assertFalse((self.root / self.contract.output_path()).exists())
        self.assertFalse(self.source.exists())

    def test_actual_empty_mapping_fails_before_output(self) -> None:
        self.source.write_bytes(b"")
        self.assert_failure(self.runner.run(self.root))
        self.assertFalse((self.root / self.contract.output_path()).exists())
        self.assertEqual(self.source.read_bytes(), b"")

    def test_actual_empty_compressor_output_fails_nonempty_check(self) -> None:
        self.assert_failure(self.runner.run(self.root, fault="empty"))
        self.assertEqual((self.root / self.contract.output_path()).read_bytes(), b"")
        self.assertEqual(self.source.read_bytes(), MAPPING_BYTES)

    def test_actual_corrupt_compressor_output_fails_gzip_validation(self) -> None:
        result = self.runner.run(self.root, fault="corrupt")
        self.assert_failure(result)
        compressed = (self.root / self.contract.output_path()).read_bytes()
        self.assertEqual(compressed, CORRUPT_GZIP)
        self.assertTrue(compressed, "The corrupt fixture must pass test -s and reach gzip -t")
        with self.assertRaises((gzip.BadGzipFile, EOFError)):
            gzip.decompress(compressed)
        self.assertIn("gzip", result.stderr.lower(), "Real gzip -t must reject the corrupt stream")
        self.assertEqual(self.source.read_bytes(), MAPPING_BYTES)

    def test_actual_existing_apk_guard_is_preserved(self) -> None:
        (self.root / "dist" / APK_NAME).unlink()
        self.assert_failure(self.runner.run(self.root))
        self.assertFalse((self.root / self.contract.output_path()).exists())
        self.assertEqual(self.source.read_bytes(), MAPPING_BYTES)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--workflow", type=Path, default=default_workflow())
    parser.add_argument("--require-bash", action="store_true", help="Fail rather than use Windows gzip fallback")
    args = parser.parse_args()
    try:
        contract = WorkflowContract.read(args.workflow)
        runner = CompressionRunner(contract, require_bash=args.require_bash)
    except (OSError, ValueError, AssertionError, RuntimeError) as error:
        parser.exit(1, f"mapping compression setup FAILED: {error}\n")
    print(f"Workflow: {args.workflow.resolve()}", flush=True)
    print(f"Behavior runner: {runner.description}", flush=True)
    if runner.probe_errors:
        print("Bash probe diagnostics: " + "; ".join(runner.probe_errors), flush=True)
    print("Coverage: 2 static contract tests + 7 executable behavior tests; no skips", flush=True)
    ReleaseMappingCompressionTests.contract = contract
    ReleaseMappingCompressionTests.runner = runner
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(ReleaseMappingCompressionTests)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    return 0 if result.wasSuccessful() and not result.skipped else 1


if __name__ == "__main__":
    sys.exit(main())
