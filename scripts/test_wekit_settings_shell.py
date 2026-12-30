#!/usr/bin/env python3
"""Verbatim settings shell/normalization and original-panel branch boundary tests.

This is not a whole MiuixSettingsPage compile. Android/Compose SDK compilation
checks the real selected blocks; JVM doubles observe state/effect dispatch only.
"""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import test_wekit_panel_original as panel

ROOT = panel.ROOT
UI = panel.MAIN / 'ui/miuix'
FIXTURES = ROOT / 'scripts/fixtures/wekit_settings_shell'


def declaration(text: str, marker: str) -> str:
    start = text.index(marker)
    opening = text.index('{', start)
    depth, end = 1, opening + 1
    while depth:
        depth += (text[end] == '{') - (text[end] == '}')
        end += 1
    if text[end:].startswith('.getOrDefault(false)'):
        end += len('.getOrDefault(false)')
    return text[start:end]


def production_blocks() -> dict[str, str]:
    shell = (UI / 'MiuixSettingsPage.kt').read_text(encoding='utf-8')
    details = (UI / 'MiuixSettingsPagePart02.kt').read_text(encoding='utf-8')
    routing = (UI / 'MiuixSettingsPagePart03.kt').read_text(encoding='utf-8')
    start = shell.index('        val menuExtensionPopup80 =')
    branch_start = routing.index('HomeSidePanelFeature.ID -> {')
    branch = declaration(routing, 'HomeSidePanelFeature.ID -> {')
    assert branch_start > routing.index('internal fun FeatureSettingsPage(')
    adapter = (panel.ORIGINAL / 'OriginalHomeSidePanelSettings.kt').read_text(encoding='utf-8')
    return dict(shell=shell[start:shell.index('        val readmeDialogPlugin =', start)],
                normalize=declaration(details, 'internal fun normalizeOriginalPanelRoute('),
                supports=declaration(adapter, 'fun supports('),
                handles=adapter[adapter.index('    fun handles('):adapter.index('    /** Stable')],
                branch=branch)


def normalization_sources() -> dict[str, str]:
    blocks = production_blocks()
    return {
        'OriginalSupport.kt': 'package t.mma.hooks.items.homesidepanel.original\nimport android.content.Context\n'
        + 'object OriginalHomeSidePanelSettings {\n' + blocks['handles'] + blocks['supports'] + '\n}\n',
        'Normalize.kt': 'package t.mma.ui.miuix\nimport android.content.Context\nimport t.mma.ui.FeatureSettingsProvider\n'
        + blocks['normalize'],
        'Registry.kt': '''package t.mma.ui.miuix
import t.mma.ui.FeatureSettingsProvider
object UIRegistry {
 var providers: List<FeatureSettingsProvider> = emptyList()
 fun get() = this
 fun getAllProviders() = providers
}
internal fun practicalFeatureGroups(a: List<FeatureSettingsProvider>, b: List<FeatureSettingsProvider>) =
 listOf(FeatureGroupEntry("美化", a + b))
'''}


def boundary_source(blocks: dict[str, str]) -> str:
    return '''package t.mma.ui.miuix
import android.app.Activity
import android.content.Context
import androidx.compose.runtime.*
import t.mma.ui.FeatureSettingsProvider
object HomeSidePanelFeature { const val ID = "home_side_panel" }
object Probe { var legacy = 0; var backs = 0 }
@Composable fun HomeSidePanelMiuixPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) { Probe.legacy++ }
class ShellState(val detail: () -> DetailPage?, val modal: () -> DetailPage.Feature?, val open: (DetailPage.Feature) -> Unit)
fun shell(activity: Activity, initialPage: DetailPage?): ShellState {
''' + blocks['shell'] + '''
 return ShellState({detailPage.value}, {menuExtensionModal.value}, ::openFeature)
}
@Composable fun originalPanelFeatureBranch(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
 when(provider.featureId()) {
''' + blocks['branch'] + '''
 else -> Unit
 }
}
'''


def command(args: list[str], log: Path, expected: bool = True) -> str:
    result = subprocess.run(args, cwd=ROOT, timeout=150, text=True, encoding='utf-8', errors='replace',
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    log.write_text(result.stdout, encoding='utf-8')
    if expected:
        print(result.stdout, end='', flush=True)
        panel.check(result.returncode == 0, 'Settings shell command failed: ' + str(log))
    else:
        panel.check(result.returncode != 0, 'Settings shell mutation unexpectedly passed: ' + str(log))
    return result.stdout


def run(work: Path, deps: Path, sdk: Path) -> None:
    records = panel.dependencies.verify(deps)
    panel.check_android_metadata(deps, sdk, records)
    compiler = [panel.classpath_file(deps, r) for r in records if r['role'] != 'plugin']
    cp = [panel.classpath_file(deps, r) for r in records if r['role'] == 'classpath']
    plugins = [deps / r['filename'] for r in records if r['role'] == 'plugin']
    blocks = production_blocks()
    sources = normalization_sources()
    sources['Boundary.kt'] = boundary_source(blocks)
    for path in FIXTURES.glob('*.kt'):
        sources[path.name] = path.read_text(encoding='utf-8')
    sources['Activity.kt'] = (FIXTURES / 'Activity.kt.txt').read_text(encoding='utf-8')
    for name, text in sources.items():
        (work / name).write_text(text, encoding='utf-8')
    java = panel.java_executable()
    def compile_to(name: str, jvm: bool) -> Path:
        output = work / name
        files = [work / n for n in sources if jvm or n not in ('Android.kt', 'Activity.kt', 'Runtime.kt', 'Harness.kt')]
        args = ['-no-stdlib', '-no-reflect', '-jvm-target', '17', '-module-name', name,
                *([] if jvm else [f'-Xplugin={p}' for p in plugins]),
                '-classpath', os.pathsep.join(map(str, [p for p in cp if p.name.startswith(('kotlin-stdlib-', 'kotlinx-coroutines-core-'))] if jvm else [sdk, *cp])), '-d', output, *files]
        argfile = work / (name + '.args')
        argfile.write_text('\n'.join(map(panel.quoted_argument, args)), encoding='utf-8')
        command([java, '-cp', os.pathsep.join(map(str, compiler)), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                 '@' + str(argfile)], work / (name + '.log'))
        return output
    compile_to('sdk', False)
    output = compile_to('jvm', True)
    run_args = [java, '-ea', '-cp', os.pathsep.join(map(str, [output, *cp])), 't.mma.ui.miuix.HarnessKt']
    command(run_args, work / 'behavior.log')
    mutations = {
        'initial-normalize': blocks['shell'].replace('normalizeOriginalPanelRoute(activity,\n            if (menuExtensionModal.value != null) previousDetailPage(initialPage) else initialPage)',
                                                    '(if (menuExtensionModal.value != null) previousDetailPage(initialPage) else initialPage)'),
        'open-normalize': blocks['shell'].replace('normalizeOriginalPanelRoute(activity, target)', 'target'),
        'supported-legacy': blocks['branch'].replace('OriginalHomeSidePanelSettings.supports(context)', 'OriginalHomeSidePanelSettings.supports(context) && false'),
    }
    for name, changed in mutations.items():
        mutant = dict(blocks)
        key = 'branch' if name == 'supported-legacy' else 'shell'
        panel.check(changed != blocks[key], 'Mutation did not alter production boundary: ' + name)
        mutant[key] = changed
        (work / 'Boundary.kt').write_text(boundary_source(mutant), encoding='utf-8')
        out = compile_to('negative-' + name, True)
        command([java, '-ea', '-cp', os.pathsep.join(map(str, [out, *cp])), 't.mma.ui.miuix.HarnessKt'],
                work / (name + '-rejected.log'), False)
        print('PASS executable negative control ' + name, flush=True)
    (work / 'Boundary.kt').write_text(sources['Boundary.kt'], encoding='utf-8')
    report = dict(fullSettingsPage=False, sdk=37, negativeControls=3,
                  boundaries={k: hashlib.sha256(v.encode()).hexdigest() for k, v in blocks.items()})
    (work / 'summary.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print('PASS settings shell initialization/openFeature + original Part03 branch boundary; 3 executable negative controls', flush=True)


def sdk_path() -> Path:
    """Discover the real API37 platform on CI as well as local toolchains."""
    explicit = os.environ.get('WEKIT_PANEL_ANDROID_JAR')
    if explicit:
        return Path(explicit)
    for key in ('ANDROID_HOME', 'ANDROID_SDK_ROOT'):
        folder = os.environ.get(key)
        if folder:
            candidate = Path(folder) / 'platforms/android-37.0/android.jar'
            if candidate.is_file():
                return candidate
    legacy = os.environ.get('ANDROID_JAR')
    if legacy:
        return Path(legacy)
    return panel.TOOLS / 'android-sdk/platforms/android-37.0/android.jar'


def argument_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work-dir', type=Path)
    parser.add_argument('--deps', type=Path, default=Path(os.environ.get('WEKIT_PANEL_TEST_DEPS', panel.TOOLS / 'wekit-panel-regression')))
    parser.add_argument('--android-jar', type=Path, default=sdk_path())
    return parser


def main() -> None:
    # Exercise CI defaults without CLI overrides; a developer's parent .toolchain
    # must never displace the explicitly prepared runner dependency directory.
    from unittest.mock import patch
    with patch.dict(os.environ, {'WEKIT_PANEL_TEST_DEPS': '/tmp/ci-panel-deps',
                                'WEKIT_PANEL_ANDROID_JAR': '/opt/sdk/android-37.0/android.jar',
                                'ANDROID_JAR': '/wrong-legacy36.jar'}, clear=True):
        defaults = argument_parser().parse_args([])
        assert defaults.deps.as_posix() == '/tmp/ci-panel-deps'
        assert defaults.android_jar.as_posix() == '/opt/sdk/android-37.0/android.jar'
    with patch.dict(os.environ, {'ANDROID_JAR': '/opt/sdk/legacy.jar'}, clear=True):
        assert argument_parser().parse_args([]).android_jar.as_posix() == '/opt/sdk/legacy.jar'
    with tempfile.TemporaryDirectory(prefix='shell-sdk-discovery-') as tmp:
        runner = Path(tmp) / 'runner-sdk'
        jar = runner / 'platforms/android-37.0/android.jar'
        jar.parent.mkdir(parents=True)
        jar.write_bytes(b'path-discovery-only; never used as a compiler SDK')
        for key in ('ANDROID_HOME', 'ANDROID_SDK_ROOT'):
            with patch.dict(os.environ, {key: str(runner), 'ANDROID_JAR': '/wrong36.jar'}, clear=True):
                assert argument_parser().parse_args([]).android_jar == jar
        with patch.dict(os.environ, {'ANDROID_HOME': str(runner), 'WEKIT_PANEL_ANDROID_JAR': '/explicit37.jar'}, clear=True):
            assert argument_parser().parse_args([]).android_jar.as_posix() == '/explicit37.jar'
    print('PASS 6 CI environment-default/discovery assertions without explicit path arguments', flush=True)
    parser = argument_parser()
    args = parser.parse_args()
    if args.work_dir:
        work = args.work_dir.resolve()
        panel.check(not work.exists() or not any(work.iterdir()), 'Expected new shell work directory')
        work.mkdir(parents=True, exist_ok=True)
        run(work, args.deps.resolve(), args.android_jar.resolve())
    else:
        with tempfile.TemporaryDirectory(prefix='wekit-settings-shell-', dir=os.getenv('HCHAT_TEST_TMP')) as tmp:
            run(Path(tmp), args.deps.resolve(), args.android_jar.resolve())


if __name__ == '__main__':
    main()
