"""Check runtime resources offline, optionally against a WeKit 1970 checkout.

    python scripts/tests/monet_render/run.py [--reference /path/to/WeKit]

Uses local JAVA, KOTLIN_LIB_DIR and ARSCLIB_JAR; the reference sources also
need SERIALIZATION_CORE_JAR for their @Serializable annotations.
"""

import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
TOOLS = next((p / '.toolchain' for p in ROOT.parents if (p / '.toolchain').is_dir()), ROOT / '.toolchain')
SOURCES = ('MonetModels', 'MonetSemanticRules', 'MonetResourceGraph', 'MonetBinaryXmlReader',
           'MonetThemeRenderer', 'MonetRuntimePackageWriter')


def dependency(name, *paths):
    if os.getenv(name):
        paths = [Path(os.environ[name])]
    for path in paths:
        if path.is_file():
            return path
    raise SystemExit(f'Set {name} to the local dependency path')


def compare(port, ref):
    exact = payloads = 0
    for apk in sorted(port.glob('*.apk')):
        baseline = ref / apk.name
        with ZipFile(apk) as produced, ZipFile(baseline) as expected:
            if produced.namelist() != expected.namelist():
                raise AssertionError(f'{apk.name}: different ZIP contents')
            for name in expected.namelist():
                if produced.read(name) != expected.read(name):
                    raise AssertionError(f'{apk.name}: different bytes in {name}')
                payloads += 1
        exact += apk.read_bytes() == baseline.read_bytes()
    if len(list(port.glob('*.apk'))) != 12 or len(list(ref.glob('*.apk'))) != 12:
        raise AssertionError('Expected 12 runtime packages per implementation')
    print(f'PASS: {payloads} identical binary resources; {exact}/12 identical ZIP containers')


def run(args, tmp):
    suffix = '.exe' if os.name == 'nt' else ''
    home = Path(os.getenv('JAVA_HOME', '.'))
    java = dependency('JAVA', home / 'bin' / ('java' + suffix), *TOOLS.glob('jdk-*/bin/java' + suffix),
                      Path(shutil.which('java') or '.'))
    libs = Path(os.getenv('KOTLIN_LIB_DIR', TOOLS / 'folded-kotlin'))
    gradle_cache = Path(os.getenv('GRADLE_USER_HOME', TOOLS / 'gradle-home')) / 'caches/modules-2/files-2.1'
    arsc = dependency('ARSCLIB_JAR', *gradle_cache.glob('io.github.reandroid/ARSCLib/1.4.0/*/ARSCLib-1.4.0.jar'))
    classpath = [dependency('KOTLIN_STDLIB', *libs.glob('kotlin-stdlib-[0-9]*.jar'), libs / 'kotlin-stdlib.jar'), arsc]
    roots = {'port': ROOT}
    if args.reference:
        roots['reference'] = args.reference
        classpath.append(dependency('SERIALIZATION_CORE_JAR',
                                    *TOOLS.glob('*/dependencies/*kotlinx-serialization-core-jvm-*.jar'),
                                    *gradle_cache.glob('org.jetbrains.kotlinx/kotlinx-serialization-core-jvm/*/*/*.jar')))
    mains = {}
    sources = []
    for name, root in roots.items():
        (renderer,) = (root / 'app/src/main/java').rglob('MonetThemeRenderer.kt')
        package = re.search(r'^package (\S+)', renderer.read_text(encoding='utf-8'), re.M)[1]
        engine = renderer.parent
        sources.extend(engine / f'{source}.kt' for source in SOURCES)
        output = tmp / name
        output.mkdir()
        fixture = output / 'RuntimeRegression.kt'
        fixture.write_text(f'package {package}\n\n' + (HERE / fixture.name).read_text(encoding='utf-8'), encoding='utf-8')
        sources.append(fixture)
        mains[output] = package + '.RuntimeRegressionKt'

    jar = tmp / 'runtime.jar'
    cp = os.pathsep.join(str(p) for p in classpath)
    command = [java, '-Xmx768m', f'-Djava.io.tmpdir={tmp}', '-cp']
    subprocess.run([*command, str(libs / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                    '-no-stdlib', '-no-reflect', '-cp', cp, '-d', jar, *sources], check=True, timeout=180)
    for output, main in mains.items():
        subprocess.run([*command, str(jar) + os.pathsep + cp, main, output], check=True, timeout=120)
    if args.reference:
        compare(tmp / 'port', tmp / 'reference')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--reference', type=Path, help='Optional WeKit 1970 checkout for a byte-level comparison')
    parser.add_argument('--output', type=Path, help='New directory in which to retain the compiled fixtures and APKs')
    options = parser.parse_args()
    if options.output:
        options.output.mkdir(parents=True, exist_ok=False)
        run(options, options.output.resolve())
    else:
        with tempfile.TemporaryDirectory(prefix='monet-render-') as directory:
            run(options, Path(directory))
