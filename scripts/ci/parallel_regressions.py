#!/usr/bin/env python3
"""Verify the workflow keeps every old regression command in exactly one suite."""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import re
import subprocess


ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / ".github/workflows/android-single.yml"


def regression_job(text: str) -> str:
    return text.split("\n  regression:\n", 1)[1].split("\n  build:\n", 1)[0]


def regression_commands(text: str) -> list[str]:
    job = regression_job(text)
    include = job.split("        include:\n", 1)[1].split("    env:\n", 1)[0]
    commands = []
    suites = re.split(r"(?m)^          - suite: ", include)[1:]
    if not suites:
        raise AssertionError("Regression matrix has no include suites")
    names = []
    for suite in suites:
        name = suite.splitlines()[0].strip()
        names.append(name)
        command_match = re.search(r"(?m)^            command: \|\n((?:              .*\n|\n)*)", suite)
        if command_match is None:
            raise AssertionError("Missing matrix command block for suite " + name)
        for line in command_match.group(1).splitlines():
            command = line[14:] if line.startswith("              ") else ""
            match = re.fullmatch(r"((?:python3(?: -B)?|node)) (scripts/[\w./-]+)(?: (.+))?", command)
            if match:
                commands.append(" ".join(part for part in match.groups() if part))
            elif command.strip():
                raise AssertionError("Unrecognized regression command: " + command)
    if len(names) != len(set(names)):
        raise AssertionError("Regression suite names are duplicated")
    return commands


def baseline_commands(reference: str) -> list[str]:
    result = subprocess.run(["git", "show", f"{reference}:.github/workflows/android-single.yml"],
                            cwd=ROOT, check=True, text=True, encoding="utf-8", capture_output=True)
    text = result.stdout
    # All old direct regression commands occur before native preparation. Strip only the
    # setup/download commands and keep the test command + meaningful arguments verbatim.
    commands = []
    for line in text.splitlines():
        match = re.match(r"^\s*(python3(?:\s+-B)?|node) (scripts/[^\s]+(?:\s+--[\w-]+)*)\s*$", line)
        if match and (match.group(2).startswith("scripts/test_") or match.group(2).startswith("scripts/check_")
                      or match.group(2).split()[0] == "scripts/build_tiantian_music_program.py"
                      or match.group(2) == "scripts/tests/config_backup/archive.py"):
            commands.append(" ".join(match.groups()))
    # The old mapping step is also a real regression test.
    expected_mapping = "python3 -B scripts/test_release_mapping_compression.py --require-bash"
    if not any(command.startswith(expected_mapping) for command in commands):
        raise AssertionError("Previous workflow mapping behavior test missing")
    return commands


def generated_class_regression(text: str) -> None:
    """The dex/ART error contract must run in full, once, in the ABI suite."""
    found = []
    for suite in re.split(r"(?m)^          - suite: ", regression_job(text))[1:]:
        name = suite.splitlines()[0].strip()
        for command in re.findall(
            r"(?m)^              (python3(?: -B)? scripts/test_bsh_generated_class_failure\.py[^\n]*)$", suite
        ):
            found.append((name, command))
    expected = [("abi", "python3 scripts/test_bsh_generated_class_failure.py")]
    if found != expected:
        raise AssertionError("Generated-class failure regression must run exactly once, in full, in ABI: " + repr(found))


def music_program_regression(text: str) -> None:
    """Rebuild and compare the complete derived music program once, in ABI."""
    found = []
    for suite in re.split(r"(?m)^          - suite: ", regression_job(text))[1:]:
        name = suite.splitlines()[0].strip()
        for command in re.findall(
            r"(?m)^              ((?:python3(?: -B)?|node) scripts/build_tiantian_music_program\.py[^\n]*)$", suite
        ):
            found.append((name, command))
    expected = [("abi", "python3 scripts/build_tiantian_music_program.py --check")]
    if found != expected:
        raise AssertionError("Music program verification must run exactly once with only --check, in ABI: " + repr(found))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline-ref", default=os.environ.get("HCHAT_REGRESSION_BASELINE", "HEAD^"))
    args = parser.parse_args()
    workflow = WORKFLOW.read_text(encoding="utf-8")
    job = regression_job(workflow)
    current = regression_commands(workflow)
    if len(current) != len(set(current)):
        duplicates = sorted({command for command in current if current.count(command) > 1})
        raise AssertionError("Regression command duplicated across matrix: " + ", ".join(duplicates))
    old = baseline_commands(args.baseline_ref)
    missing = [command for command in old if command not in current]
    if missing:
        raise AssertionError("Regression commands removed by workflow split: " + "; ".join(missing))
    for suite in ("voice", "quote-ai", "contracts", "ui1970", "monet", "panel", "abi", "media"):
        if f"suite: {suite}" not in job:
            raise AssertionError("Missing regression matrix suite: " + suite)
    if current.count("python3 scripts/test_unified_release.py") != 1:
        raise AssertionError("Unified release verifier must run exactly once")
    generated_class_regression(workflow)
    music_program_regression(workflow)
    print(f"PASS {len(old)} baseline commands retained exactly once across eight regression suites")
    print(f"PASS {len(current)} total regression commands; generated-class failure and music-program --check run once in ABI")


if __name__ == "__main__":
    main()
