"""Compile real Monet Runtime/Tables/Feature; execute deterministic cold-start boundaries, no Gradle."""
import importlib.util
import os
from pathlib import Path
import subprocess
import tempfile
import argparse

ROOT = Path(__file__).resolve().parents[1]
HERE = ROOT / 'scripts/tests/fixtures/monet_cold_start'
OLD = ROOT / 'scripts/tests/monet_engine'
PROD = ROOT / 'app/src/main/java/t/mma/hooks/items/monetengine'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--negative-control', choices=('no-early', 'no-adopt', 'early-build'))
    args = parser.parse_args()
    spec = importlib.util.spec_from_file_location('monet_runner', OLD / 'run_runtime.py')
    runner = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(runner)
    lib = Path(os.environ.get('KOTLIN_LIB_DIR', runner.TOOLS / 'folded-kotlin'))
    roots = (lib, runner.TOOLS / 'gradle-home/caches/modules-2/files-2.1')
    std = runner.find_jar('KOTLIN_STDLIB', ('kotlin-stdlib-*.jar',), (lib,))
    cor = runner.find_jar('COROUTINES_JAR', ('kotlinx-coroutines-core-jvm-*.jar',), roots)
    excluded = {'Application.kt', 'Context.kt', 'FeatureContext.kt', 'MonetRuntimeTables.kt',
                'MonetThemeRenderer.kt', 'RuntimeBehaviorChecks.kt'}
    sources = [p for p in (OLD / 'runtime/src').rglob('*.kt') if p.name not in excluded]
    sources += list(HERE.rglob('*.kt'))
    sources += [PROD / n for n in ('MonetRuntime.kt', 'MonetRuntimeTables.kt', 'MonetEngineFeature.kt', 'engine/MonetModels.kt')]
    temp_root = os.environ.get('HCHAT_TEST_TMP') or None
    if temp_root:
        Path(temp_root).mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='run-', dir=temp_root) as temp:
        dest = Path(temp) / 'classes'
        dest.mkdir()
        if args.negative_control:
            original = PROD / 'MonetRuntime.kt'
            source = original.read_text(encoding='utf-8')
            before, after = {
                'no-early': ('if (!MonetEngineSettings.isEnabled(app)) return', 'return'),
                'no-adopt': ('old.context == null && !old.closed', 'false && !old.closed'),
                'early-build': ('MonetRuntimeTables.cached(candidate.cacheDir, bound, theme) ?: return',
                                'MonetRuntimeTables.build(candidate.cacheDir, bound, theme)'),
            }[args.negative_control]
            assert source.count(before) == 1
            mutant = Path(temp) / 'MonetRuntime.kt'
            mutant.write_text(source.replace(before, after), encoding='utf-8')
            sources[sources.index(original)] = mutant
        cp = os.pathsep.join(map(str, [dest, std, cor]))
        subprocess.run([runner.java_tool('java'), '-cp', str(lib / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
                        '-opt-in=kotlinx.coroutines.InternalCoroutinesApi', '-jvm-target', '17',
                        '-classpath', cp, '-d', str(dest), *map(str, sources)], check=True)
        service = dest / 'META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory'
        service.parent.mkdir(parents=True)
        service.write_text('t.mma.hooks.items.monetengine.RuntimeMainDispatcherFactory\n')
        result = subprocess.run([runner.java_tool('java'), f'-Djava.io.tmpdir={temp}', '-Dkotlinx.coroutines.fast.service.loader=false',
                                 '-cp', cp, 't.mma.hooks.items.monetengine.ColdChecksKt'],
                                capture_output=True, encoding='utf-8', errors='replace')
        runner.safe_print(result.stdout)
        runner.safe_print(result.stderr)
        if args.negative_control:
            expected = {
                'no-early': 'COLD_BEHAVIOR_ASSERT:early-cache-applied',
                'no-adopt': 'COLD_BEHAVIOR_ASSERT:formal-adopts-same-owner',
                'early-build': 'COLD_BEHAVIOR_ASSERT:early-cache-only-deleted',
            }[args.negative_control]
            if result.returncode != 42 or result.stdout.splitlines().count(expected) != 1:
                raise AssertionError(f'Expected exit 42 and exact {expected}; got exit {result.returncode}')
            print(f'PASS compiled production negative control rejected: {args.negative_control}')
        else:
            result.check_returncode()


if __name__ == '__main__':
    main()
