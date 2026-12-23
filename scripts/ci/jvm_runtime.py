"""Resolve an existing JVM without treating a tool directory as a JDK install."""
from __future__ import annotations

import os
from pathlib import Path
import shutil
from collections.abc import Callable, Mapping


def java_executable(tool: Path | None = None, *,
                    environ: Mapping[str, str] | None = None,
                    which: Callable[[str], str | None] | None = None,
                    platform_name: str | None = None) -> str:
    env = os.environ if environ is None else environ
    lookup = shutil.which if which is None else which
    binary = "java.exe" if (platform_name or os.name) == "nt" else "java"

    def existing(value: str) -> str | None:
        if Path(value).is_file():
            return value
        located = lookup(value)
        return located if located and Path(located).is_file() else None

    configured = env.get("JAVA")
    if configured:
        resolved = existing(configured)
        if resolved:
            return resolved
        raise FileNotFoundError("Configured JAVA executable does not exist: " + configured)

    home = env.get("JAVA_HOME")
    if home:
        candidate = Path(home) / "bin" / binary
        if candidate.is_file():
            return str(candidate)

    resolved = lookup("java")
    if resolved and Path(resolved).is_file():
        return resolved

    if tool:
        candidate = tool / "jdk-21.0.13+9" / "bin" / binary
        if candidate.is_file():
            return str(candidate)
    raise FileNotFoundError("No Java executable found in JAVA, JAVA_HOME, PATH or the bundled JDK")
