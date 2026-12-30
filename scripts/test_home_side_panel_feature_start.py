#!/usr/bin/env python3
"""Execute the complete production Feature and ResourceScope with observable service edges.

BaseFeature registration, Android preferences and optional host services are explicit
doubles. Runtime rendering is covered separately by the complete Runtime harness.
No Gradle, APK, device, downloads or production writes are involved.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile

from check_folded_header_sdk import toolchain

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'app/src/main/java/t/mma'
FIXTURE = ROOT / 'scripts/fixtures/home_side_panel_feature_start'
FEATURE = MAIN / 'hooks/items/homesidepanel/HomeSidePanelFeature.kt'
SOURCES = [FEATURE, MAIN / 'hooks/core/FeatureResourceScope.kt', MAIN / 'utils/KavaReflector.kt',
           *sorted((MAIN / 'compat/kavaref').rglob('*.kt'))]


def replace_once(source: str, old: str, new: str) -> str:
    # Match checked-out CRLF without normalizing the complete production source.
    if old not in source and '\r\n' in source:
        old, new = old.replace('\n', '\r\n'), new.replace('\n', '\r\n')
    assert source.count(old) == 1, f'Expected one mutation site: {old!r}'
    return source.replace(old, new, 1)


def mutation_sources(source: str):
    for stage, scenario in (('quick-read', 'quick'), ('native-data', 'native'),
                            ('lifecycle-subscription', 'lifecycle'),
                            ('chat-subscription', 'chat'), ('current-activity', 'current')):
        yield ('propagate-' + scenario, replace_once(source,
               'if (!isolateOptional) throw error',
               f'if (!isolateOptional || stage == "{stage}") throw error'), 'optional-' + scenario)
    gate = ('val isolateOptional = t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelSettings\n'
            '            .supports(context.hostContext())')
    yield 'open-legacy-gate', replace_once(source, gate, 'val isolateOptional = true'), 'legacy-gate-quick'
    guard = 'if (!isolateOptional || runningResources === resources) stopRuntime() else resources.close()'
    false_site = 'if (!installed.install()) {\n                ' + guard
    yield 'stop-replacement-false', replace_once(source, false_site,
          'if (!installed.install()) {\n                stopRuntime()'), 'owner-false'
    catch_site = '} catch (error: Throwable) {\n            ' + guard
    yield 'stop-replacement-throw', replace_once(source, catch_site,
          '} catch (error: Throwable) {\n            stopRuntime()'), 'owner-throw'


def run(work: Path, *, legacy_failure: bool, source_revision: str | None = None,
        mutations: bool = True) -> dict:
    work.mkdir(parents=True, exist_ok=True)
    java, jars, stdlib = toolchain()
    deps = Path(os.environ.get('MONET_TEST_DEPS', '/tmp/hchat-monet-regression'))
    cp = [stdlib, *[next(deps.glob(f'{name}-[0-9]*.jar'))
                    for name in ('kavaref-core', 'kavaref-extension')]]
    reflect = [path for path in jars if path.name.startswith('kotlin-reflect-')]
    cp += reflect[:1] or [next(deps.glob('kotlin-reflect-[0-9]*.jar'))]
    production = {path: path.read_bytes() for path in SOURCES}
    before = {str(path.relative_to(ROOT)): hashlib.sha256(data).hexdigest() for path, data in production.items()}
    fixtures = {path.name: path.read_bytes() for path in sorted(FIXTURE.glob('*.kt'))}
    feature_bytes = production[FEATURE]
    if source_revision:
        result = subprocess.run(['git', 'show', f'{source_revision}:{FEATURE.relative_to(ROOT).as_posix()}'],
                                cwd=ROOT, capture_output=True, check=True)
        feature_bytes = result.stdout
    feature_source = feature_bytes.decode('utf-8')
    compiler_cp = os.pathsep.join(str(folder / '*') for folder in sorted({jar.parent for jar in jars}))

    def execute(label: str, text: str, expected_scenario: str | None = None) -> dict:
        directory = work / label
        directory.mkdir(parents=True, exist_ok=True)
        classes = directory / 'classes'
        assert not classes.exists(), f'Use a fresh --work-dir; classes already exist: {classes}'
        inputs = []
        for path, data in production.items():
            target = directory / 'sources' / path.relative_to(MAIN)
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(text.encode('utf-8') if path == FEATURE else data)
            inputs.append(target)
        for name, data in fixtures.items():
            target = directory / 'fixtures' / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
            inputs.append(target)
        args = ['-jvm-target', '17', '-nowarn', '-no-stdlib', '-no-reflect', '-classpath',
                os.pathsep.join(map(str, cp)), '-d', str(classes), *map(str, inputs)]
        argfile = directory / 'compile.args'
        argfile.write_text('\n'.join('"' + str(arg).replace('\\', '/') + '"' for arg in args), encoding='utf-8')
        compiled = subprocess.run([java, '-Xmx384m', '-cp', compiler_cp,
                                   'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '@' + str(argfile)],
                                  capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=120)
        (directory / 'compile.log').write_text(compiled.stdout + compiled.stderr, encoding='utf-8')
        if compiled.returncode:
            print(compiled.stdout + compiled.stderr, flush=True)
            compiled.check_returncode()
        result = subprocess.run([java, '-cp', os.pathsep.join(map(str, (classes, *cp))),
                                 't.mma.hooks.items.homesidepanel.FeatureChecksKt',
                                 *(['legacy-failure'] if legacy_failure else [])],
                                capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=30)
        output = result.stdout + result.stderr
        (directory / 'runtime.log').write_text(output, encoding='utf-8')
        markers = [line for line in output.splitlines() if line.startswith('FEATURE_BEHAVIOR_ASSERT:')]
        if expected_scenario is None:
            print(output, end='', flush=True)
            result.check_returncode()
            assert not markers and 'PASS complete Feature startup checks=' in output, output
        else:
            expected_marker = f'FEATURE_BEHAVIOR_ASSERT:{expected_scenario}'
            assert result.returncode == 42 and markers == [expected_marker], (label, result.returncode, output)
            print(f'PASS compiled mutant {label}: exit=42 marker={expected_marker}', flush=True)
        return dict(label=label, source_sha256=hashlib.sha256(text.encode('utf-8')).hexdigest(),
                    returncode=result.returncode, expected_scenario=expected_scenario, output=output)

    results = [execute('production', feature_source)]
    if mutations and not legacy_failure:
        for label, text, scenario in mutation_sources(feature_source):
            results.append(execute(label, text, scenario))
    assert before == {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest() for p in SOURCES}, 'Production changed; rerun'
    report = dict(production_sha256=before, source_revision=source_revision,
                  compiled_feature_sha256=hashlib.sha256(feature_bytes).hexdigest(),
                  legacy_failure=legacy_failure, results=results,
                  scope='Complete production HomeSidePanelFeature and FeatureResourceScope, real KavaReflector/KavaRef/compat; explicit BaseFeature/Android/Runtime/optional API boundaries')
    (work / 'summary.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work-dir', type=Path)
    parser.add_argument('--expect-legacy-failure', action='store_true', help='Record current optional-service teardown before isolation is applied')
    parser.add_argument('--source-revision', help='Compile the Feature from this git revision, without changing checkout')
    parser.add_argument('--skip-mutants', action='store_true', help='Run production only; normal mode compiles eight behavior mutants by default')
    args = parser.parse_args()
    if args.work_dir:
        run(args.work_dir, legacy_failure=args.expect_legacy_failure, source_revision=args.source_revision,
            mutations=not args.skip_mutants)
    else:
        parent = Path(os.environ.get('HCHAT_TEST_TMP', tempfile.gettempdir()))
        parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix='panel-feature-start-', dir=parent) as directory:
            run(Path(directory), legacy_failure=args.expect_legacy_failure, source_revision=args.source_revision,
                mutations=not args.skip_mutants)


if __name__ == '__main__':
    main()
