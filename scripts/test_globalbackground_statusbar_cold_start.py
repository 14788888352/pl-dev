#!/usr/bin/env python3
"""Execute complete production Feature/Runtime/Settings/Store/TransparentStatusBar.

Real CurrentActivityApi.java, KavaReflector.kt + pinned KavaRef and actual owner
classes are compiled. Explicit Android/window lifecycle/drawing, Xposed dispatch,
storage publication and task delivery doubles are reused or declared in fixtures.
No Gradle, sleeps, downloads, ART or device execution. --mutants rejects runtime
behaviour faults, never compiler/setup failures; --baseline-root accepts saved
unmodified Runtime/TransparentStatusBar files for the dedicated pre-fix red run.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile

import test_globalbackground_1970 as base
import test_globalbackground_cold_start as cold
import test_globalbackground_late_install as late
from check_folded_header_sdk import compile_kotlin, write_stubs

ROOT = base.ROOT
FIX = ROOT / 'scripts/fixtures/globalbackground_statusbar_cold_start'
RUNTIME = base.BG / 'GlobalBackgroundRuntime.kt'
BAR = base.BG / 'TransparentStatusBar.kt'


def replace_once(text, old, new):
    assert text.count(old) == 1, f'Review changed explicit boundary or mutation site: {old}'
    return text.replace(old, new)


def boundaries():
    stubs = cold.platform()
    stubs['Platform.kt'] = 'package t.mma.utils\nobject HLog { fun i(msg:String) {} ; fun e(msg:String,t:Throwable) { throw AssertionError(msg,t) }; fun e(msg:String) { error(msg) } }\n'
    stubs['Host.kt'] = '''package t.mma.hooks.api.core
object WeChatApis {
    var name = "8.0.80"; var code = 3220L
    var tracker: t.mma.hooks.api.ui.WeChatCurrentActivityApi? = null
    @JvmStatic fun currentActivity() = tracker
    @JvmStatic fun version() = Version()
}
class Version { fun versionName() = WeChatApis.name; fun versionCode() = WeChatApis.code }
'''
    stubs['Application.kt'] = replace_once(stubs['Application.kt'], 'open class Activity : Context() {', '''open class Activity : Context() {
    open fun onResume() { t.mma.hooks.core.HookRegistry.dispatch(this, "onResume") }
    open fun onPause() { t.mma.hooks.core.HookRegistry.dispatch(this, "onPause") }
    open fun onDestroy() { t.mma.hooks.core.HookRegistry.dispatch(this, "onDestroy") }
''')
    stubs['Application.kt'] = replace_once(stubs['Application.kt'], 'val window =', 'var window =')
    for name in ('HookRegistry.kt', 'XC_MethodHook.java', 'LauncherUI.kt'):
        stubs[name] = (late.FIX / name).read_text(encoding='utf-8')
    for path in FIX.glob('*.kt'):
        stubs[path.name] = path.read_text(encoding='utf-8')
    return stubs


def run_case(folder, replacements, jars, scenario=(), expect=None):
    folder.mkdir()
    files = write_stubs(folder, boundaries())
    selected = list(base.SOURCES)
    for production, body in replacements.items():
        substitute = folder / production.name
        substitute.write_text(body, encoding='utf-8')
        selected = [substitute if path == production else path for path in selected]
    compat = sorted((base.SRC / 'compat/kavaref').rglob('*.kt'))
    java, stdlib, output = compile_kotlin(folder, [*selected, late.KAVA, *compat, *files, late.API], jars)
    cp = os.pathsep.join(map(str, [output, stdlib, *jars]))
    javac = Path(java).with_name('javac.exe' if os.name == 'nt' else 'javac')
    java_files = [path for path in files if path.suffix == '.java'] + [late.API]
    subprocess.run([str(javac), '-encoding', 'UTF-8', '-cp', cp, '-d', str(output), *map(str, java_files)], check=True, timeout=90)
    result = subprocess.run([java, '-Xmx160m', '-cp', cp, 't.mma.hooks.items.globalbackground.StatusBarProbeKt', *scenario], cwd=folder, timeout=40)
    if expect:
        assert result.returncode == 42, f'{folder.name}: expected dedicated assertion42, got {result.returncode}'
        observed = json.loads((folder / 'failure.json').read_text(encoding='utf-8'))
        assert observed['assertion'] == expect, (folder.name, observed, expect)
        print(f'PASS compiled behaviour fault rejected: {folder.name} / {expect}', flush=True)
        return dict(label=folder.name, exit_code=42, assertion=expect)
    result.check_returncode()
    return json.loads((folder / 'probe-result.json').read_text(encoding='utf-8'))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mutants', action='store_true')
    parser.add_argument('--baseline-root', type=Path)
    parser.add_argument('--work-dir', type=Path)
    args = parser.parse_args()
    dependencies = late.resolve_deps()
    _, _, stdlib = __import__('check_folded_header_sdk').toolchain()
    compiler_folders = [Path(path) for path in os.environ.get('KOTLIN_LIB_DIR', '').split(os.pathsep) if path]
    reflect = sorted({path for directory in compiler_folders for path in directory.glob('kotlin-reflect-*.jar')})
    jars = [dependencies / name for name in late.KAVA_JARS] + reflect
    assert reflect and all(path.is_file() for path in jars), 'Existing pinned KavaRef and kotlin-reflect required; no downloads'
    watched = [*base.SOURCES, late.KAVA, late.API, *sorted((base.SRC / 'compat/kavaref').rglob('*.kt'))]
    snapshot = {path: path.read_bytes() for path in watched}
    original = RUNTIME.read_text(encoding='utf-8')
    temporary = None
    if args.work_dir:
        folder = args.work_dir.resolve()
        assert not folder.exists(), 'Read and preserve existing results; use a fresh work directory'
        folder.mkdir(parents=True)
    else:
        temporary = tempfile.TemporaryDirectory(prefix='global-statusbar-')
        folder = Path(temporary.name)
    record = dict(production_sources={str(path.relative_to(ROOT)): hashlib.sha256(raw).hexdigest() for path, raw in snapshot.items()},
                  dependencies={str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in jars}, boundary='JVM explicit Android/Xposed/window/draw boundary; not ART/device',
                  production_unchanged=False, mutants=[])
    record['current'] = run_case(folder / 'current', {}, jars)
    if args.baseline_root:
        old = {path: (args.baseline_root.resolve() / path.relative_to(ROOT)).read_text(encoding='utf-8') for path in (RUNTIME, BAR)}
        record['baseline'] = run_case(folder / 'baseline-red', old, jars, expect='REPAIR_AFTER_HOST_WRITE')
        record['baseline_source_sha256'] = {path.name: hashlib.sha256(body.encode('utf-8')).hexdigest() for path, body in old.items()}
    if args.mutants:
        mutations = [
            ('draw-repair-deleted', 'bar?.applyBeforeDraw()', 'Unit', (), 'REPAIR_AFTER_HOST_WRITE'),
            ('version-gate-open', 'private val repairStatusBarBeforeDraw by lazy { isWechat8080Code3220() }', 'private val repairStatusBarBeforeDraw by lazy { true }', ('legacy',), 'VERSION_ISOLATION'),
            ('pause-cancellation-deleted', 'if (repairStatusBarBeforeDraw) suspendBar()', 'Unit', ('lifecycle',), 'PAUSE_CLEARS_DRAW_AND_80MS'),
            ('watcher-release-deleted', 'private fun releaseBar() {\n            stopDraw()', 'private fun releaseBar() {\n            Unit', ('ownership',), 'IMMERSION_HANDOFF_RESTORES'),
            ('draw-schedules-timers', 'bar?.applyBeforeDraw()', 'bar?.applyBeforeDraw(); main.postDelayed({}, 80L)', (), 'NO_DRAW_TIMERS'),
        ]
        for label, old, changed, scenario, assertion in mutations:
            source = replace_once(original, old, changed)
            record['mutants'].append(run_case(folder / label, {RUNTIME: source}, jars, scenario, expect=assertion))
    record['production_unchanged'] = all(path.read_bytes() == raw for path, raw in snapshot.items())
    assert record['production_unchanged'], 'Production input changed while testing; run against stable sources'
    record['passed'] = True
    (folder / 'summary.json').write_text(json.dumps(record, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('PASS GLOBAL_STATUSBAR_COLD', record['current']['cases'], 'cases;', record['current']['assertions'], 'assertions;', len(record['mutants']), 'compiled mutants;', 'report', folder / 'summary.json', flush=True)
    if temporary:
        temporary.cleanup()


if __name__ == '__main__':
    main()
