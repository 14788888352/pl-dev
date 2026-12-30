#!/usr/bin/env python3
"""Cross-layer late-install regression; unfixed baseline exits 42, compiler/setup errors do not.

Real full Global Feature/Runtime/Settings/Store, PreferenceRuntimeOwner/Scope,
CurrentActivityApi.java and KavaReflector.kt + cached KavaRef are compiled.
Android/Application event dispatch, HookRegistry/Xposed, public API publication,
executors/decoder and BaseFeature are explicit doubles reused from the 1970 suite.
No ModuleEntry/DexKit/Beauty/device execution is claimed. No downloads or Gradle.
"""
import hashlib
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

import test_globalbackground_1970 as base
from check_folded_header_sdk import compile_kotlin, write_stubs

ROOT = base.ROOT
FIX = ROOT / 'scripts/fixtures/globalbackground_late_install'
API = base.SRC / 'hooks/api/ui/WeChatCurrentActivityApi.java'
KAVA = base.SRC / 'utils/KavaReflector.kt'
KAVA_JARS = ('kavaref-core-1.1.0.jar', 'kavaref-extension-1.1.0.jar')


def resolve_deps(env=None, root=ROOT):
    env = os.environ if env is None else env
    candidates = [env.get('WEKIT_PANEL_TEST_DEPS'), env.get('MONET_TEST_DEPS'),
                  root.parent / '.toolchain/wekit-panel-regression',
                  root.parent / '.toolchain/monet-1970/lead/ci-deps']
    for candidate in candidates:
        if candidate:
            folder = Path(candidate)
            if all((folder / name).is_file() for name in KAVA_JARS):
                return folder
    raise FileNotFoundError('No existing directory contains both pinned KavaRef 1.1.0 jars; set WEKIT_PANEL_TEST_DEPS or MONET_TEST_DEPS')


def test_resolve_deps():
    with tempfile.TemporaryDirectory(prefix='bglate-paths') as temp:
        root = Path(temp) / 'repo'
        first = Path(temp) / 'panel'; second = Path(temp) / 'monet'
        first.mkdir(); second.mkdir()
        for name in KAVA_JARS:
            (second / name).touch()
        assert resolve_deps({'WEKIT_PANEL_TEST_DEPS': str(first / 'missing'), 'MONET_TEST_DEPS': str(second)}, root) == second
        (first / KAVA_JARS[0]).touch()
        assert resolve_deps({'WEKIT_PANEL_TEST_DEPS': str(first), 'MONET_TEST_DEPS': str(second)}, root) == second
        (first / KAVA_JARS[1]).touch()
        assert resolve_deps({'WEKIT_PANEL_TEST_DEPS': str(first), 'MONET_TEST_DEPS': str(second)}, root) == first
        try:
            resolve_deps({}, root)
        except FileNotFoundError:
            pass
        else:
            raise AssertionError('missing jars must fail explicitly')
    print('PASS dependency resolution: missing/partial panel fallback, complete preference, missing-all error', flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--mutant', action='store_true', help='compile a deleted-bootstrap mutant and require executable assertion exit42')
    parser.add_argument('--paths-only', action='store_true', help='run dependency resolution unit checks only')
    args = parser.parse_args()
    test_resolve_deps()
    if args.paths_only:
        return
    compat = sorted((base.SRC / 'compat/kavaref').rglob('*.kt'))
    observed = [*base.SOURCES, API, KAVA, *compat]
    snapshots = {p: p.read_bytes() for p in observed}
    deps = resolve_deps()
    print('KavaRef dependency directory:', deps, flush=True)
    jars = [deps / name for name in KAVA_JARS]
    jars += list(Path(os.environ['KOTLIN_LIB_DIR']).glob('kotlin-reflect-*.jar'))
    assert all(p.is_file() for p in jars), 'Set up existing cached KavaRef jars; no download is performed'
    stubs = {f'{k}.kt': v for k, v in base.STUBS.items()}
    if 'fun hasWindowFocus() = isAttachedToWindow' in stubs['View.kt']:
        stubs['View.kt'] = stubs['View.kt'].replace('fun hasWindowFocus() = isAttachedToWindow', 'var focused = true; fun hasWindowFocus() = focused')
    elif 'fun hasWindowFocus()' not in stubs['View.kt']:
        stubs['View.kt'] = stubs['View.kt'].replace('var parent: ViewGroup?', 'var focused = true; fun hasWindowFocus() = focused\n    var parent: ViewGroup?')
    else:
        raise AssertionError('Review changed base View focus boundary before adapting it')
    stubs['Core.kt'] = stubs['Core.kt'].replace('check(ms == 80L)', 'check(ms == 80L || ms == 250L)')
    stubs['Core.kt'] = stubs['Core.kt'].replace('var closed = false\n    fun post(r: Runnable)',
        'val pending = mutableSetOf<Runnable>(); var closed = false\n    fun post(r: Runnable)')
    stubs['Core.kt'] = stubs['Core.kt'].replace('fun post(r: Runnable) = !closed && Queue.ui.add(r)',
        'fun post(r: Runnable) = !closed && Queue.ui.add(r).also { pending.add(r) }')
    stubs['Core.kt'] = stubs['Core.kt'].replace('!closed && Queue.delayed.add(r)',
        '!closed && Queue.delayed.add(r).also { pending.add(r) }')
    stubs['Core.kt'] = stubs['Core.kt'].replace('fun close() { closed = true }\n}\nclass OwnedExecutor',
        'fun close() { closed = true; Queue.ui.removeAll(pending); Queue.delayed.removeAll(pending); pending.clear() }\n}\nclass OwnedExecutor')
    stubs['Platform.kt'] = 'package t.mma.utils\nobject HLog { fun i(msg:String) { println(msg) }; fun e(msg:String,t:Throwable) { throw AssertionError(msg,t) } }\n'
    stubs['Host.kt'] = '''package t.mma.hooks.api.core
object WeChatApis {
    var name = "8.0.80"; var code = 3220L
    var tracker: t.mma.hooks.api.ui.WeChatCurrentActivityApi? = null
    @JvmStatic fun currentActivity() = tracker
    @JvmStatic fun version() = Version()
}
class Version { fun versionName() = WeChatApis.name; fun versionCode() = WeChatApis.code }
'''
    stubs['Application.kt'] = stubs['Application.kt'].replace(
        'open class Activity : Context() {', '''open class Activity : Context() {
    open fun onResume() { t.mma.hooks.core.HookRegistry.dispatch(this, "onResume") }
    open fun onPause() { t.mma.hooks.core.HookRegistry.dispatch(this, "onPause") }
    open fun onDestroy() { t.mma.hooks.core.HookRegistry.dispatch(this, "onDestroy") }
''').replace('val isFinishing = false; val isDestroyed = false', 'var isFinishing = false; var isDestroyed = false')
    for p in FIX.iterdir():
        if p.suffix in ('.kt', '.java'):
            stubs[p.name] = p.read_text(encoding='utf-8')
    with tempfile.TemporaryDirectory(prefix='bglate') as temp:
        folder = Path(temp)
        files = write_stubs(folder, stubs)
        java_files = [p for p in files if p.suffix == '.java'] + [API]
        sources = list(base.SOURCES)
        if args.mutant:
            runtime = base.BG / 'GlobalBackgroundRuntime.kt'
            text = snapshots[runtime].decode('utf-8')
            site = 'if (isWechat8080Code3220()) bootstrapHomepage()'
            assert text.count(site) == 1, 'mutation site changed'
            mutant = folder / 'GlobalBackgroundRuntime.kt'
            mutant.write_text(text.replace(site, 'if (isWechat8080Code3220()) WeChatApis.currentActivity()?.currentActivity()?.let { attach(it, resumed = true) }'), encoding='utf-8')
            sources = [mutant if p == runtime else p for p in sources]
        java, stdlib, output = compile_kotlin(folder, [*sources, KAVA, *compat, *files, API], jars)
        cp = os.pathsep.join(map(str, [output, stdlib, *jars]))
        javac = Path(java).with_name('javac.exe' if os.name == 'nt' else 'javac')
        subprocess.run([str(javac), '-encoding', 'UTF-8', '-cp', cp, '-d', str(output), *map(str, java_files)], check=True, timeout=90)
        result = subprocess.run([java, '-cp', cp, 't.mma.hooks.items.globalbackground.LateProbeKt', *(['mutant'] if args.mutant else [])], cwd=folder, timeout=30)
    for p, original in snapshots.items():
        assert p.read_bytes() == original, f'Production changed during test: {p}; rerun with stable sources'
        print('SHA256', hashlib.sha256(original).hexdigest(), p.name, flush=True)
    if args.mutant:
        assert result.returncode == 42, f'Mutant must fail at dedicated executable assertion42, got {result.returncode}'
        print('PASS compiled deleted-bootstrap mutant rejected with dedicated assertion42', flush=True)
    else:
        raise SystemExit(result.returncode)


if __name__ == '__main__':
    main()
