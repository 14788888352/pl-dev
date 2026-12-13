"""Offline regression for the real SettingsOpenTrace watchdog and source wiring.

Only Android Looper/main-thread identity and HLog are doubled. The production
ScheduledThreadPoolExecutor, 1500ms timeout, atomic gate and Throwable snapshot
execute unchanged on a JVM. Fixtures use blocking latches/timed barriers, never
sleep or polling. No Gradle, downloads, production edits or Android ANR claim.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

sys.dont_write_bytecode = True
from test_quote_ai_runtime import compiler_tools

ROOT = Path(__file__).resolve().parents[1]
WORKSPACE = ROOT.parent.parent.resolve()
UI = ROOT / "app/src/main/java/t/mma/ui"
TRACE = UI / "SettingsOpenTrace.kt"
SETTINGS = UI / "SettingsUI.kt"
MIUIX = UI / "miuix/MiuixSettingsPage.kt"
FIXTURES = [ROOT / "scripts/fixtures/settings_open_trace" / name
            for name in ("Looper.kt", "HLog.kt", "Main.kt")]
WATCHED = [TRACE, SETTINGS, MIUIX, *FIXTURES, Path(__file__).resolve()]


def hashes() -> dict[str, str]:
    return {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in WATCHED}


def section(source: str, start: str, end: str) -> str:
    begin = source.index(start)
    return source[begin:source.index(end, begin + len(start))]


def ordered(source: str, *parts: str) -> None:
    previous = -1
    for part in parts:
        current = source.index(part, previous + 1)
        assert current > previous, f"Source order failed: {part}"
        previous = current


def source_contracts() -> None:
    settings = SETTINGS.read_text(encoding="utf-8")
    show = section(settings, "fun show(context: Context)", "fun showScriptPluginAgent(")
    ordered(show, "val trace = SettingsOpenTrace.begin()", "MiuixSettingsPage.showTraced(context, trace)")
    assert show.index("SettingsOpenTrace.begin()") < show.index("MiuixSettingsPage."), \
        "begin trace before the first Miuix object access/initialization"
    assert re.search(r"catch\s*\(error:\s*Throwable\)\s*\{\s*trace\.close\(\)", show)

    miuix = MIUIX.read_text(encoding="utf-8")
    traced = section(miuix, "internal fun showTraced(context:", "fun showScriptPluginAgent(")
    assert "show(context, null, floatingAgent = false, trace = trace)" in traced
    host = section(miuix, "private fun show(context: Context, initialPage:", "private fun findExistingPage(")
    for stage, action in (
        ("remove_previous_page", "removeExistingPage(decor)"),
        ("install_owner", "owner.install(page)"),
        ("read_terms", "TermsGate.isAccepted(activity)"),
        ("install_recomposer", "owner.installComposition(this)"),
        ("attach_decor", "decor.addView(page)"),
        ("create_composition", "composeView.createComposition()"),
    ):
        ordered(host, f'trace.mark("{stage}")', action)
    assert re.search(r'setContent\s*\{\s*trace\.mark\("compose_content"\)', host)
    ordered(host, "composeView.createComposition()", 'trace.mark("wait_first_draw")')
    cleanup = section(host, "fun closePage(removeFromDecor: Boolean = true)", "fun hideImeIfVisible()")
    ordered(cleanup, "if (closed) return", "closed = true", "trace.close()",
            "disposeComposition()", "decor.removeView(page)")
    assert len(re.findall(r"\bdecor\s*\.\s*removeView\s*\(", cleanup)) == 1, \
        "cleanup must have exactly one decor-removal site"
    assert re.search(r"if\s*\(\s*removeFromDecor\s*&&\s*page\.parent\s*===\s*decor\s*\)"
                     r"\s*decor\.removeView\(page\)", cleanup), \
        "the sole decor removal must honor removeFromDecor and current ownership"
    assert "context as? Activity ?: run { trace.close(); return }" in host
    assert "decorView as? ViewGroup ?: run { trace.close(); return }" in host
    first_draw = section(host, "val firstDraw = object", "composeView.viewTreeObserver.addOnDrawListener(firstDraw)")
    assert "android.view.ViewTreeObserver.OnDrawListener" in first_draw
    ordered(first_draw, "override fun onDraw()", "if (delivered) return", "delivered = true",
            'trace.mark("first_draw_dispatch")', "composeView.post", "trace.close()", "removeOnDrawListener(this)")
    assert re.search(r"composeView\.post\s*\{\s*trace\.close\(\)", first_draw), \
        "first draw must yield to the main queue before the diagnostic is closed"
    assert "removeOnDrawListener(listener)" in cleanup
    assert "firstDrawListener = null" in cleanup
    ordered(host, "addOnDrawListener(firstDraw)", "decor.addView(page)", "composeView.createComposition()")
    detach = re.search(r"override fun onViewDetachedFromWindow\(view:\s*View\)\s*\{([^{}]*)\}", host)
    assert detach, "page detach cleanup must remain installed"
    detach_body = re.sub(r"//[^\n]*", "", detach.group(1)).strip()
    assert re.fullmatch(r"closePage\(\s*removeFromDecor\s*=\s*false\s*\)\s*;?", detach_body), \
        "detach must only release resources via closePage(false), without a second decor removal"
    print("PASS detach source contract: closePage(false); one guarded decor-removal site; closed gate precedes cleanup", flush=True)
    trace = TRACE.read_text(encoding="utf-8")
    assert re.search(r"\},\s*1500,\s*TimeUnit\.MILLISECONDS\)", trace)
    assert "removeOnCancelPolicy = true" in trace
    print("PASS source wiring: trace before Miuix access; all stages; first OnDraw closes; detach/early-return/failure close", flush=True)


def main() -> None:
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    before = hashes()
    try:
        source_contracts()
        java, libraries, stdlib = compiler_tools()
        temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(WORKSPACE))).resolve()
        if not temp_root.is_relative_to(WORKSPACE):
            raise RuntimeError("HCHAT_TEST_TMP must stay inside this workspace")
        utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
        with tempfile.TemporaryDirectory(prefix=".settings-open-trace-", dir=temp_root) as directory:
            temporary = Path(directory)
            output = temporary / "out"
            output.mkdir()
            environment = {**os.environ, "TMP": str(temporary), "TEMP": str(temporary),
                           "TMPDIR": str(temporary), "PYTHONDONTWRITEBYTECODE": "1"}
            arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn",
                         "-classpath", str(stdlib), "-d", str(output), str(TRACE), *map(str, FIXTURES)]
            argfile = temporary / "compile.args"
            argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"'
                                         for arg in arguments), encoding="utf-8")
            subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(libraries / "*"),
                            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)],
                           check=True, timeout=90, cwd=ROOT, env=environment)
            subprocess.run([java, *utf8, "-cp", os.pathsep.join((str(output), str(stdlib))),
                            "t.mma.ui.MainKt"], check=True, timeout=40, cwd=ROOT, env=environment)
        print("Boundary: real SettingsOpenTrace + JDK scheduler/atomic/stack capture; Looper/HLog fixtures; "
              "Miuix wiring checked statically; no real Android ViewGroup execution, rendering or freeze reproduction")
    finally:
        after = hashes()
        changed = [name for name in before if before[name] != after[name]]
        if changed:
            raise RuntimeError("Sources changed during regression; rerun required: " + ", ".join(changed))
        digest = hashlib.sha256("\n".join(f"{name}:{value}" for name, value in sorted(after.items())).encode()).hexdigest()
        print(f"PASS production/fixture SHA256 unchanged: {digest} ({len(after)} files)")


if __name__ == "__main__":
    main()
