"""Offline targeted tests for the Monet 1970 settings and live runtime.

Runs the real production Runtime behavior suite through run_runtime.py, in addition
to settings/palette/cache behavior checks and a production Runtime compile.

Run from any directory with:
    python scripts/tests/monet_engine/run.py

The suite compiles the production settings, palette resolver, runtime table builder,
renderer, and runtime against Android 36 and narrow JVM support stubs. It then runs
settings/palette/cache behavior checks and source-level lifecycle guards. No Gradle
or APK corpus is needed.

Dependencies can be supplied in MONET_TEST_DEPS (a directory searched recursively),
or individually via ANDROID_JAR, KOTLIN_LIB_DIR, MONET_COLOR_JAR,
MATERIAL_COLOR_UTILITIES_JAR, COMPOSE_RUNTIME_JAR, COMPOSE_UI_GRAPHICS_JAR,
COMPOSE_MATERIAL3_JAR, and COROUTINES_JAR. ARSCLIB_JAR remains an optional explicit
input for local setups that replace the test writer stub with the real package writer.
"""

from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
TOOLS = ROOT.parent / ".toolchain"
MONET = ROOT / "app/src/main/java/t/mma/hooks/items/monetengine"
ENGINE = MONET / "engine"
ANDROID_DEFAULT = TOOLS / "android-sdk/platforms/android-36/android.jar"


def find_jar(env_name: str, *patterns: str, roots: tuple[Path, ...] = ()) -> Path:
    value = os.environ.get(env_name)
    if value:
        path = Path(value)
        if path.is_file():
            return path
        raise FileNotFoundError(f"{env_name} points to a missing file: {path}")
    for root in roots:
        if not root.exists():
            continue
        for pattern in patterns:
            hits = sorted(root.rglob(pattern))
            if hits:
                return hits[-1]
    raise FileNotFoundError(f"Missing {env_name}; set it to a jar path")


def java_tool(name: str) -> str:
    exe = name + (".exe" if os.name == "nt" else "")
    home = os.environ.get("JAVA_HOME")
    if home:
        candidate = Path(home) / "bin" / exe
        if candidate.is_file():
            return str(candidate)
    located = shutil.which(name)
    if located:
        return located
    hits = sorted(TOOLS.glob(f"jdk-*/bin/{exe}"))
    if hits:
        return str(hits[-1])
    raise FileNotFoundError(f"Missing {name}; set JAVA_HOME")


def cp(items: list[Path]) -> str:
    return os.pathsep.join(map(str, items))


def main() -> None:
    extra = Path(os.environ.get("MONET_TEST_DEPS", ROOT / "build/reports/mention-selection-sdk/dependencies"))
    dep_roots = (extra, TOOLS / "monet-check", TOOLS / "folded-kotlin",
                 Path(os.environ.get("GRADLE_USER_HOME", TOOLS / "gradle-home")) / "caches/modules-2/files-2.1")
    android = find_jar("ANDROID_JAR", "android.jar", roots=(Path(ANDROID_DEFAULT).parent, extra))
    kotlin_lib = Path(os.environ.get("KOTLIN_LIB_DIR", TOOLS / "folded-kotlin"))
    stdlib = find_jar("KOTLIN_STDLIB", "kotlin-stdlib-[0-9]*.jar", roots=(kotlin_lib,))
    compiler = find_jar("KOTLIN_COMPILER", "kotlin-compiler-embeddable-[0-9]*.jar",
                        roots=(kotlin_lib, extra))
    coroutines = find_jar("COROUTINES_JAR", "kotlinx-coroutines-core-jvm-*.jar", roots=dep_roots)
    kolor = find_jar("MONET_COLOR_JAR", "material-kolor-android-*.jar", roots=dep_roots)
    utilities = find_jar("MATERIAL_COLOR_UTILITIES_JAR", "material-color-utilities-android-*.jar", roots=dep_roots)
    # The SDK report strips inline bodies from Compose runtime classes. The suite supplies
    # small state/effect stubs, so runtime is deliberately omitted from the compile classpath.
    compose_graphics = find_jar("COMPOSE_UI_GRAPHICS_JAR", "*ui-graphics-classes.jar", "ui-graphics-android-*.jar",
                                "ui-graphics-desktop-*.jar", roots=dep_roots)
    # LocalConfiguration is represented by a small test stub below to avoid importing
    # stripped CompositionLocal metadata from the SDK's extracted ui classes jar.
    compose_material3 = find_jar("COMPOSE_MATERIAL3_JAR", "*material3-classes.jar", "material3-android-*.jar",
                                 "material3-desktop-*.jar", roots=dep_roots)
    annotation = find_jar("ANNOTATION_JAR", "annotation-jvm-*.jar", "annotation-*.jar", roots=dep_roots)

    support = sorted((HERE / "support").glob("*.kt"))
    fixture = HERE / "MonetEngineChecks.kt"
    sources = [
        MONET / "MonetEngineSettings.kt",
        MONET / "MonetPaletteResolver.kt",
        MONET / "MonetRuntimeTables.kt",
        MONET / "MonetSurfaces.kt",
        MONET / "MonetRuntime.kt",
        ENGINE / "MonetModels.kt",
        ENGINE / "MonetResourceGraph.kt",
        ENGINE / "MonetSemanticRules.kt",
        ENGINE / "MonetThemeRenderer.kt",
        *support,
        fixture,
    ]
    needed_fragments = ("ui-unit-android-", "ui-util-android-", "collection-jvm-")
    extracted = [path for path in extra.glob("*.jar") if path.name.startswith(needed_fragments)]
    dependencies = [android, stdlib, coroutines, kolor, utilities, compose_graphics,
                    compose_material3, annotation, *extracted]
    temp_root = Path(os.environ.get("HCHAT_TEST_TMP", TOOLS / "monet-1970/runtime-tests/tmp"))
    temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="monet-engine-", dir=temp_root) as temp:
        out = Path(temp) / "classes"
        out.mkdir()
        java = java_tool("java")
        compiler_cp = cp([compiler, stdlib, *list(kotlin_lib.glob("*.jar"))])
        runtime_cp = cp([out, android, stdlib, coroutines, kolor, utilities,
                         compose_graphics, compose_material3, annotation, *extracted])
        subprocess.run([java, "-Xmx1g", "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath",
                        cp([out, *dependencies]), "-d", str(out), *map(str, sources)], check=True, timeout=180)
        service = out / "META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory"
        service.parent.mkdir(parents=True, exist_ok=True)
        service.write_text("t.mma.hooks.items.monetengine.TestMainDispatcherFactory\n", encoding="utf-8")
        subprocess.run([java, f"-Djava.io.tmpdir={temp}", "-cp", runtime_cp,
                        "t.mma.hooks.items.monetengine.MonetEngineChecksKt"],
                       check=True, timeout=60)
    check_lifecycle_contracts()
    runtime_runner = HERE / "run_runtime.py"
    if not runtime_runner.is_file():
        raise FileNotFoundError("Missing run_runtime.py; production runtime behavior suite is required")
    subprocess.run([sys.executable, str(runtime_runner)], check=True, timeout=240)


def check_lifecycle_contracts() -> None:
    text = (MONET / "MonetRuntime.kt").read_text(encoding="utf-8")
    checks = {
        "per-instance status backing": "private var state by mutableStateOf(MonetRuntimeStatus())" in text,
        "status follows live instance": "val status: MonetRuntimeStatus get() = live?.state" in text,
        "late completion checks owner": "!closed && live === this && generation == ticket" in text,
        "close is idempotently disposed on main": "private fun disposeOnMain()" in text and "if (disposed) return" in text,
        "only resumed LauncherUI starts deferred resolve": "override fun onActivityResumed" in text and
            'activity.javaClass.name != LAUNCHER' in text and "activity.window?.decorView?.post" in text,
        "preference write follows successful resolve and apply":
            text.index("apply(resolved, theme, file)") < text.index(
                'if (enableWhenDone) prefs.edit().putBoolean(MonetEngineSettings.KEY_ENABLED, true).apply()'),
        "palette refresh is debounced": "main.postDelayed(refresh, 250)" in text,
        "render path does not invoke Dex resolver": "private fun requestRender()" in text and
            "MonetRuntimeTables.build(cacheDir, bound, theme)" in text and
            "MonetResourceResolver.resolve" not in text[text.index("private fun requestRender()"):text.index("private fun apply(")],
        "table apply is main-thread/live-owner only":
            "check(Looper.myLooper() === Looper.getMainLooper() && !closed && live === this)" in text,
        "old runtime cannot clear new surfaces": "if (live === this) MonetSurfaces.publish(null)" in text,
        "preference clear/disable cancels startup resolve":
            "else if (enabledRuntime || state.resolving) disable()" in text,
        "palette key check occurs after work cancellation":
            text.index("cancelWork()", text.index("private fun requestRender()")) <
            text.index('if ("${bound.fingerprint}-${theme.key}" == appliedKey)',
                       text.index("private fun requestRender()")),
        "invalid runtime APK cache is discarded": "MonetRuntimeTables.discard(cacheDir, file)" in text,
    }
    failed = [name for name, passed in checks.items() if not passed]
    if failed:
        raise AssertionError("Runtime contract checks failed: " + ", ".join(failed))
    print(f"PASS MonetRuntime lifecycle contracts: {len(checks)} checks", flush=True)


if __name__ == "__main__":
    main()
