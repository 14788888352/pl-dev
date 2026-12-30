#!/usr/bin/env python3
"""Run complete trusted-module helper/factory/API102 bytecode and real SDK36/37 compiles.

Behavior builds use explicit Android/PM/Xposed doubles and real project KavaRef.
SDK builds have no android.* doubles. No Gradle, network, APK build, or install.
--mutant compiles a trusted-AppInfo -> by-name loading regression and accepts
only the exact hidden-package scenario's marked behavioral exit 42.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

from check_folded_header_sdk import compile_kotlin, toolchain


ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT.parent / '.toolchain'
SRC = ROOT / 'app/src/main/java/t/mma'
HELPER = SRC / 'resources/ModuleResourceContext.kt'
FACTORY = SRC / 'hooks/items/homesidepanel/original/HomeSidePanelResources.kt'
SUPPORTS = SRC / 'hooks/items/homesidepanel/original/OriginalHomeSidePanelSettings.kt'
ENTRY = ROOT / 'app/src/modern/java/t/mma/Api102ModuleEntry.java'
REFLECTOR = SRC / 'utils/KavaReflector.kt'
COMPAT = sorted((SRC / 'compat/kavaref').rglob('*.kt'))
FIXTURE = ROOT / 'scripts/fixtures/module_resources_context'
SOURCES = [HELPER, FACTORY, SUPPORTS, ENTRY, REFLECTOR, *COMPAT]
MUTANT_MARKER = 'EXPECTED_SPECIFIC_HIDDEN_APPINFO_ASSERTION_42:'


def extracted_factory() -> str:
    text = FACTORY.read_text(encoding='utf-8')
    start = text.index('fun homeSidePanelModuleContext(host: Context): Context {')
    end = text.index('\nfun Context.localizedBeautifyString', start)
    # Retain the complete production function body, including catch/return paths.
    body = text[start:end].strip()
    assert body.endswith('}'), 'Complete factory extraction boundary changed'
    return '\n'.join([
        'package t.mma.hooks.items.homesidepanel.original',
        'import android.content.Context',
        'import android.content.pm.PackageManager',
        'import android.content.res.Configuration',
        'import t.mma.BuildConfig',
        'import t.mma.resources.ModuleResourceContext',
        body, '',
    ])


def extracted_supports() -> str:
    text = SUPPORTS.read_text(encoding='utf-8')
    start = text.index('    fun supports(context: Context): Boolean = runCatching {')
    end = text.index('}.getOrDefault(false)', start) + len('}.getOrDefault(false)')
    return '\n'.join([
        'package t.mma.hooks.items.homesidepanel.original',
        'import android.content.Context',
        'internal object OriginalHomeSidePanelSettings {',
        text[start:end], '}', '',
    ])


def dependencies() -> list[Path]:
    _, jars, _ = toolchain()
    configured = os.environ.get('MONET_TEST_DEPS')
    folders = [Path(configured)] if configured else [
        TOOLS / 'monet-1970/lead/ci-deps',
        TOOLS / 'wekit-panel-regression',
    ]
    result = []
    for name in ('kavaref-core-1.1.0.jar', 'kavaref-extension-1.1.0.jar'):
        found = next((folder / name for folder in folders if (folder / name).is_file()), None)
        if found is None:
            raise FileNotFoundError(f'Prepared {name} missing; set MONET_TEST_DEPS (no download performed)')
        result.append(found)
    reflect = next((jar for jar in jars if re.fullmatch(r'kotlin-reflect-[0-9].*\.jar', jar.name)), None)
    if reflect is None:
        reflect = next((jar for folder in folders for jar in folder.glob('kotlin-reflect-[0-9]*.jar')), None)
    if reflect is None:
        raise FileNotFoundError('Prepared kotlin-reflect missing; set KOTLIN_LIB_DIR/MONET_TEST_DEPS')
    return [*result, reflect]


def sdk_jars() -> dict[str, Path]:
    explicit = os.environ.get('WEKIT_PANEL_ANDROID_JAR') or os.environ.get('ANDROID_JAR')
    if explicit:
        selected = Path(explicit)
        if not selected.is_file():
            raise FileNotFoundError(f'Explicit Android SDK jar missing: {selected}')
        found = {selected.parent.name: selected}
    else:
        candidates = []
        for value in (os.environ.get('ANDROID_HOME'), os.environ.get('ANDROID_SDK_ROOT')):
            if value:
                path = Path(value)
                candidates.extend([path] if path.is_file() else path.glob('platforms/*/android.jar'))
        candidates.extend((TOOLS / 'android-sdk/platforms').glob('*/android.jar'))
        found = {path.parent.name: path for path in candidates
                 if path.is_file() and re.fullmatch(r'android-(36|37)(?:\.\d+)?', path.parent.name)}
        missing = {36, 37} - {int(re.match(r'android-(\d+)', label).group(1)) for label in found}
        if missing:
            raise FileNotFoundError(f'Real SDK versions missing: {sorted(missing)}; set ANDROID_HOME or explicit ANDROID_JAR')
    for label, path in found.items():
        with zipfile.ZipFile(path) as archive:
            names = archive.namelist()
            assert all(name in names for name in (
                'android/content/Context.class', 'android/content/pm/ApplicationInfo.class',
                'android/content/res/Resources.class', 'android/view/WindowInsets$Type.class',
            )), f'Real Android platform API required: {label}'
    return dict(sorted(found.items()))


def javac_compile(java: str, folder: Path, files: list[Path], classpath: list[Path]) -> None:
    javac = Path(java).with_name('javac.exe' if os.name == 'nt' else 'javac')
    folder.mkdir(parents=True, exist_ok=True)
    subprocess.run([
        str(javac), '-encoding', 'UTF-8', '-source', '17', '-target', '17', '-nowarn',
        '-cp', os.pathsep.join(map(str, classpath)), '-d', str(folder), *map(str, files),
    ], check=True, timeout=60)


def generated_boundaries(folder: Path) -> list[Path]:
    factory = folder / 'ProductionFactory.kt'
    supports = folder / 'ProductionSupports.kt'
    factory.write_text(extracted_factory(), encoding='utf-8')
    supports.write_text(extracted_supports(), encoding='utf-8')
    return [factory, supports]


def mutated_helper(folder: Path) -> Path:
    text = HELPER.read_text(encoding='utf-8')
    old = 'KavaReflector.invokeOrThrow(factory, host, info, Context.CONTEXT_IGNORE_SECURITY) as? Context'
    assert text.count(old) == 1, 'Trusted metadata load mutation site changed'
    # The replacement actually performs package-name resource loading; if visible,
    # it then restores the former package-name Context factory path.
    new = ('host.packageManager.getResourcesForApplication(info.packageName).let { '
           'host.createPackageContext(info.packageName, Context.CONTEXT_IGNORE_SECURITY) }')
    path = folder / 'ModuleResourceContext.kt'
    path.write_text(text.replace(old, new), encoding='utf-8')
    return path


def behavior(folder: Path, *, mutant: bool, deps: list[Path]) -> dict:
    folder.mkdir(parents=True, exist_ok=True)
    java, _, stdlib = toolchain()
    java_ports = sorted((FIXTURE / 'ports').rglob('*.java'))
    java_ports += sorted((FIXTURE / 'behavior').rglob('*.java'))
    java_ports += sorted((FIXTURE / 'sdk').rglob('*.java'))
    platform = folder / 'platform-classes'
    javac_compile(java, platform, java_ports, [stdlib, *deps])
    production = mutated_helper(folder) if mutant else HELPER
    boundaries = generated_boundaries(folder)
    checks = sorted((FIXTURE / 'behavior').rglob('*.kt'))
    java, stdlib, output = compile_kotlin(
        folder, [production, REFLECTOR, *COMPAT, *boundaries, ENTRY, *checks], [platform, *deps],
    )
    # javac compiles the complete real Java entry against the generated Kotlin
    # class. Removing @JvmStatic from initialize must therefore break this step.
    javac_compile(java, output, [ENTRY], [output, platform, stdlib, *deps])
    runtime_log = folder / 'runtime.log'
    args = ['specific-hidden'] if mutant else []
    with runtime_log.open('w', encoding='utf-8') as log:
        result = subprocess.run([
            java, '-cp', os.pathsep.join(map(str, [output, platform, stdlib, *deps])),
            't.mma.resources.fixture.ChecksKt', *args,
        ], stdout=log, stderr=subprocess.STDOUT, timeout=45)
    text = runtime_log.read_text(encoding='utf-8')
    print(text, end='' if text.endswith('\n') else '\n', flush=True)
    if mutant:
        assert result.returncode == 42 and MUTANT_MARKER in text, (
            f'Compiled byName mutant must hit specific-hidden marked assertion42; '
            f'got {result.returncode}: {runtime_log}'
        )
        print('PASS strictly compiled trusted-AppInfo->byName mutant rejected by specific-hidden assertion42', flush=True)
    else:
        assert result.returncode == 0, f'Complete production behavior failed: {runtime_log}'
        assert 'PASS all trusted module resource behavior scenarios' in text, 'Behavior completion marker missing'
    return {'mode': 'compiled-byName-mutant' if mutant else 'baseline',
            'exit': result.returncode, 'log': str(runtime_log)}


def sdk_compile(folder: Path, label: str, android: Path, deps: list[Path]) -> dict:
    folder.mkdir(parents=True, exist_ok=True)
    java, _, stdlib = toolchain()
    ports = sorted((FIXTURE / 'ports').rglob('*.java'))
    ports += sorted((FIXTURE / 'sdk').rglob('*.java'))
    assert all(path.relative_to(FIXTURE / 'sdk').parts[0] != 'android'
               for path in (FIXTURE / 'sdk').rglob('*') if path.is_file())
    platform = folder / 'project-classes'
    javac_compile(java, platform, ports, [android, stdlib, *deps])
    boundaries = generated_boundaries(folder)
    java, stdlib, output = compile_kotlin(
        folder, [HELPER, REFLECTOR, *COMPAT, *boundaries], [android, platform, *deps],
    )
    javac_compile(java, output, [ENTRY], [android, output, platform, stdlib, *deps])
    print(f'PASS real {label} full production helper+Kava/factory/supports/API102 Java compile (zero Android platform doubles)', flush=True)
    return {'sdk': label, 'path': str(android), 'sha256': hashlib.sha256(android.read_bytes()).hexdigest()}


def run(work: Path, *, mutant: bool) -> None:
    work.mkdir(parents=True, exist_ok=True)
    before = {path.relative_to(ROOT).as_posix(): hashlib.sha256(path.read_bytes()).hexdigest() for path in SOURCES}
    deps = dependencies()
    result = {'behavior': behavior(work / 'behavior', mutant=mutant, deps=deps), 'sdks': []}
    if not mutant:
        result['sdks'] = [sdk_compile(work / label, label, path, deps) for label, path in sdk_jars().items()]
    after = {path.relative_to(ROOT).as_posix(): hashlib.sha256(path.read_bytes()).hexdigest() for path in SOURCES}
    assert before == after, 'Production changed during regression; rerun frozen source'
    result['sources'] = before
    result['dependencies'] = {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in deps}
    (work / 'evidence.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    for source, digest in before.items():
        print(f'SHA256 {digest} {source}', flush=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mutant', action='store_true', help='Run strict compiled byName loading mutant only')
    parser.add_argument('--work-dir', type=Path, help='Persist compiler outputs, runtime log and evidence outside repository')
    args = parser.parse_args()
    if args.work_dir:
        work = args.work_dir.resolve()
        if work == ROOT or ROOT in work.parents:
            raise ValueError('Persistent test outputs must be outside the repository')
        run(work, mutant=args.mutant)
    else:
        with tempfile.TemporaryDirectory(prefix='module-resources-', dir=os.environ.get('HCHAT_TEST_TMP')) as temp:
            run(Path(temp), mutant=args.mutant)


if __name__ == '__main__':
    main()
