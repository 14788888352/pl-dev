"""Execute complete production Runtime/Drawer/Host/Gesture and real KavaRef on JVM.

Android, native host dispatch, profile data and Compose content are observable doubles.
There is no local DEX/APK dependency, Gradle, emulator or source-token behavior test.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile

from test_home_side_panel_1970 import STUBS as DRAWER_STUBS
from test_home_side_panel_sdk import ROOT, MAIN, PANEL, TOOLS, toolchain

FIXTURE = ROOT / 'scripts/fixtures/home_side_panel_3220'
NAMES = ('HomeSidePanelRuntime', 'HomeSidePanelDrawer', 'HomeSidePanelHost',
         'HomeSidePanelContentSession', 'SidePanelEdgeGesture',
         'HomeSidePanelHostProfile', 'HomeSidePanelSettings')
AVATAR_NAMES = ('HomeAvatarPreferences', 'HomeAvatarHeaderGeometry', 'AvatarEffectOptions')
SOURCES = [PANEL / f'{name}.kt' for name in NAMES]
SOURCES += [PANEL / f'{name}.kt' for name in AVATAR_NAMES]
SOURCES += [MAIN / 'utils/KavaReflector.kt', *sorted((MAIN / 'compat/kavaref').rglob('*.kt'))]


def run(work: Path, *, revision: str | None, mutations: bool, mode: str = 'all', expect_failure: bool = False) -> dict:
    work = work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    libs, java = toolchain()
    std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    deps_dir = Path(os.environ.get('MONET_TEST_DEPS', TOOLS / 'monet-1970/lead/ci-deps'))
    cp = [std, *[deps_dir / f'{name}-1.1.0.jar'
                 for name in ('kavaref-core', 'kavaref-extension')]]
    for dependency in cp:
        assert dependency.is_file(), f'Missing prepared dependency: {dependency}'
    reflect = list(libs.glob('kotlin-reflect-[0-9]*.jar'))
    if reflect:
        cp += reflect[:1]
    else:
        cp += [next(deps_dir.glob('kotlin-reflect-[0-9]*.jar'))]
    before = {p.relative_to(ROOT).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest() for p in SOURCES}
    inputs = {}
    source_dir = work / 'snapshot'
    source_dir.mkdir(exist_ok=True)
    production = []
    for index, path in enumerate(SOURCES):
        if revision:
            historical = subprocess.run(['git', 'show', f'{revision}:{path.relative_to(ROOT).as_posix()}'],
                                        cwd=ROOT, capture_output=True)
            if historical.returncode:
                # Historical defect probes predate these production additions;
                # their old Runtime needs neither those sources nor the new avatar probe.
                if path.stem in AVATAR_NAMES:
                    continue
                historical.check_returncode()
            raw = historical.stdout
        else:
            raw = path.read_bytes()
            assert hashlib.sha256(raw).hexdigest() == before[path.relative_to(ROOT).as_posix()], 'Production changed while snapshotting inputs'
        inputs[path.relative_to(ROOT).as_posix()] = hashlib.sha256(raw).hexdigest()
        target = source_dir / f'{index}_{path.name}'
        target.write_bytes(raw)
        production.append(target)
    fixture_dir = work / 'fixture'
    fixture_dir.mkdir(exist_ok=True)
    for name in ('Animation.kt', 'Interpolator.kt', 'Editor.kt', 'Group.kt'):
        (fixture_dir / name).write_text(DRAWER_STUBS[name], encoding='utf-8')
    for path in sorted(FIXTURE.glob('*.kt')):
        if revision and path.name == 'AvatarRuntimeBehavior.kt':
            continue
        (fixture_dir / path.name).write_text(path.read_text(encoding='utf-8'), encoding='utf-8')

    def execute(label: str, override: dict[str, str] | None = None, *, legacy: bool = False) -> str:
        case_dir = work / label
        case_dir.mkdir(exist_ok=True)
        paths = []
        for path in production:
            content = path.read_text(encoding='utf-8')
            if override and path.name in override:
                content = override[path.name]
            target = case_dir / path.name
            if override and path.name in override:
                target.write_text(content, encoding='utf-8')
            else:
                target.write_bytes(path.read_bytes())
            paths.append(target)
        classes = case_dir / 'classes'
        fixture_paths = []
        for path in sorted(fixture_dir.glob('*.kt')):
            if revision and path.name == 'AvatarRuntimeBehavior.kt':
                continue
            if legacy and path.name == 'Conversation.kt':
                target = case_dir / path.name
                target.write_text(path.read_text(encoding='utf-8').replace('val n = b6()', 'val n = v5()'), encoding='utf-8')
                fixture_paths.append(target)
            else:
                fixture_paths.append(path)
        args = ['-jvm-target', '17', '-nowarn', '-no-stdlib', '-no-reflect',
                '-classpath', os.pathsep.join(map(str, cp)), '-d', str(classes),
                *map(str, paths), *map(str, fixture_paths)]
        argfile = case_dir / 'compile.args'
        argfile.write_text('\n'.join('"' + arg.replace('\\', '/') + '"' for arg in args), encoding='utf-8')
        compile_result = subprocess.run([java, '-Xmx512m', '-cp', str(libs / '*'),
            'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '@' + str(argfile)],
            capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=150)
        (case_dir / 'compile.log').write_text(compile_result.stdout + compile_result.stderr, encoding='utf-8')
        if compile_result.returncode:
            print(compile_result.stdout + compile_result.stderr, flush=True)
            raise RuntimeError(f'{label} compiler failed: {case_dir / "compile.log"}')
        result = subprocess.run([java, '-cp', os.pathsep.join(map(str, [classes, *cp])),
            't.mma.hooks.items.homesidepanel.RuntimeBehaviorKt', *(['legacy'] if legacy else [mode])],
            capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=30)
        output = result.stdout + result.stderr
        (case_dir / 'runtime.log').write_text(output, encoding='utf-8')
        if label == 'production' and expect_failure:
            assert result.returncode == 42 and 'BEHAVIOR_ASSERTION:' in output, (label, result.returncode, output)
            expected = {'toolbar-isolation': 'optional toolbar throw must preserve published Runtime Session',
                        'current-fallback': 'currentActivity API exception must not abort native fallback'}[mode]
            assert f'BEHAVIOR_ASSERTION: {expected}' in output, output
            print(output, end='', flush=True)
            print('PASS baseline defect reproduced by actual Runtime behavior assertion (exit 42)', flush=True)
        elif label in ('production', 'legacy'):
            print(output, end='', flush=True)
            assert result.returncode == 0, f'production behavior failed: {case_dir / "runtime.log"}'
            assert 'PASS complete Runtime behavior' in output
        else:
            assert result.returncode == 42 and 'BEHAVIOR_ASSERTION:' in output, (label, result.returncode, output)
            expected = {
                'missing-attach': 'install/bootstrap/attach/session/ensurePanelHost must attach real Drawer',
                'missing-enable': 'header toggle must really open/render/mount',
                'missing-post-active': 'saved posted callback must be active-gated after destroy',
                'missing-header-isolation': 'optional toolbar throw must preserve published Runtime Session',
                'missing-header-backoff': 'failed header must not rebuild on every layout during backoff',
                'missing-current-recovery': 'currentActivity API exception must not abort native fallback',
            }[label]
            assert f'BEHAVIOR_ASSERTION: {expected}' in output, (label, output)
            print(f'PASS rejected compiled behavioral mutant: {label}', flush=True)
        return output

    output = execute('production')
    legacy_output = execute('legacy', legacy=True) if mode in ('all', 'normal') else ''
    avatar_output = ''
    if not revision and mode in ('all', 'normal'):
        for label in ('production', 'legacy'):
            probe = subprocess.run([java, '-cp', os.pathsep.join(map(str, [work / label / 'classes', *cp])),
                't.mma.hooks.items.homesidepanel.AvatarRuntimeBehaviorKt', *(['legacy'] if label == 'legacy' else [])],
                capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=30)
            probe_output = probe.stdout + probe.stderr
            avatar_output += probe_output
            (work / label / 'avatar-runtime.log').write_text(probe_output, encoding='utf-8')
            print(probe_output, end='', flush=True)
            assert probe.returncode == 0 and 'PASS real Runtime avatar preferences/geometry' in probe_output, probe_output
    mutants = []
    if mutations:
        runtime = production[0]
        body = runtime.read_text(encoding='utf-8')
        replacements = {
            'missing-attach': ('if (drawer.attachTo(decor, resolvedPager)) {', 'if (false) {'),
            'missing-enable': ('if (stateChanged) drawer.setEnabled(homeVisible)', 'if (false) drawer.setEnabled(homeVisible)'),
            'missing-post-active': ('if (active.get()) handler.post { if (active.get()) action() }',
                                    'handler.post { action() }'),
            'missing-header-isolation': ('if (useOriginalUi) ensureOriginalHeaderSafely() else ensureHeader()', 'ensureHeader()'),
            'missing-header-backoff': ('if (now < headerFailureRetryAt) return', 'if (false) return'),
            'missing-current-recovery': ('val tracked = if (hostProfile?.let { it.versionName == "8.0.80" && it.versionCode == 3220L } == true) {',
                                         'val tracked = if (false) {'),
        }
        for label, (old, new) in replacements.items():
            assert body.count(old) == 1, (label, body.count(old))
            execute(label, {runtime.name: body.replace(old, new)})
            mutants.append(label)
    if not revision:
        assert before == {p.relative_to(ROOT).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest() for p in SOURCES}, 'Production inputs changed during execution'
    report = {'revision': revision or 'working-tree', 'mode': mode, 'expected_behavior_failure': expect_failure, 'production_sha256': inputs,
              'dependency_sha256': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in cp},
              'fixture_sha256': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(fixture_dir.glob('*.kt'))},
              'mutants': mutants, 'output': output, 'legacy_output': legacy_output, 'avatar_output': avatar_output,
              'boundaries': 'Full production Runtime/Drawer/Host/Gesture/Profile/Settings/AvatarPreferences/Geometry/Options + KavaReflector/KavaRef/compat; deterministic Android/HookRegistry/native host and observable Compose toolbar/editor/effect doubles; no device/real Compose/data/network'}
    (work / 'summary.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    return report


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work-dir', type=Path)
    parser.add_argument('--revision', help='Read production sources from git without touching working tree')
    parser.add_argument('--skip-mutants', action='store_true')
    parser.add_argument('--mode', choices=('all', 'normal', 'toolbar-isolation', 'current-fallback'), default='all')
    parser.add_argument('--expect-failure', action='store_true', help='Require the selected baseline fault to fail with its dedicated assertion and JVM exit 42')
    args = parser.parse_args()
    if args.expect_failure:
        if not (args.mode in ('toolbar-isolation', 'current-fallback') and args.revision and args.skip_mutants):
            parser.error('--expect-failure requires a fault mode, --revision and --skip-mutants')
    if args.work_dir:
        run(args.work_dir, revision=args.revision, mutations=not args.skip_mutants, mode=args.mode, expect_failure=args.expect_failure)
    else:
        parent = Path(os.environ.get('HCHAT_TEST_TMP', tempfile.gettempdir()))
        parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix='panel-runtime-3220-', dir=parent) as tmp:
            run(Path(tmp), revision=args.revision, mutations=not args.skip_mutants, mode=args.mode, expect_failure=args.expect_failure)


if __name__ == '__main__':
    main()
