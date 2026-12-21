"""Offline Kotlin/SDK compile and cache tests; optionally add --sample APK HOST_KEY OUTPUT_DIR per build."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
TOOLS = ROOT.parent / '.toolchain'
LIB = Path(os.environ.get('KOTLIN_LIB_DIR', TOOLS / 'folded-kotlin'))
DEPS = Path(os.environ.get('GRADLE_USER_HOME', TOOLS / 'gradle-home')) / 'caches/modules-2/files-2.1'
ANDROID = Path(os.environ.get('ANDROID_JAR', TOOLS / 'android-sdk/platforms/android-36/android.jar'))


def jar(base, pattern):
    matches = sorted(base.glob(pattern))
    if not matches:
        raise FileNotFoundError(f'Missing dependency: {base / pattern}')
    return matches[-1]


def cp(items):
    return os.pathsep.join(map(str, items))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sample', action='append', nargs=3, metavar=('APK', 'HOST_KEY', 'OUTPUT_DIR'), default=[])
    parser.add_argument('--audit', action='append', nargs=2, metavar=('APK', 'OUTPUT_DIR'), default=[])
    args = parser.parse_args()
    java = os.environ.get('JAVA') or (Path(os.environ['JAVA_HOME']) / 'bin/java' if 'JAVA_HOME' in os.environ
                                      else shutil.which('java') or jar(TOOLS, 'jdk-*/bin/java.exe'))
    if not ANDROID.is_file():
        raise FileNotFoundError('Set ANDROID_JAR to an installed Android SDK platform jar')
    json = Path(os.environ['JSON_JAR']) if 'JSON_JAR' in os.environ else jar(ROOT.parent, '*/deps/json-20240303.jar')
    stdlib = jar(LIB, 'kotlin-stdlib-[0-9]*.jar')
    arsc = Path(os.environ['ARSCLIB_JAR']) if 'ARSCLIB_JAR' in os.environ else jar(DEPS, 'io.github.reandroid/ARSCLib/1.4.0/*/*.jar')
    deps = [stdlib, arsc]
    app = ROOT / 'app/src/main/java'
    resolver, = app.rglob('MonetResourceResolver.kt')
    src = resolver.parent
    package = '.'.join(src.relative_to(app).parts)
    sources = [resolver, *sorted(src.glob('Monet*Models.kt')), HERE / 'MonetCache.kt', HERE / 'MonetCategoryLayouts.kt', HERE / 'HLog.kt']
    sources.extend(src / f'Monet{name}.kt' for name in (
        'ApkResourceGraphLoader', 'BinaryXmlReader', 'ResourceGraph', 'SemanticRules', 'StructureMatcher',
        'RuntimePackageWriter', 'ThemeRenderer'))
    if args.sample:
        deps.extend([jar(DEPS, 'com.android.tools.smali/smali-dexlib2/3.0.9/*/*.jar'),
                     jar(DEPS, 'com.google.guava/guava/33.5.0-android/*/*.jar'),
                     jar(DEPS, 'com.google.guava/failureaccess/1.0.3/*/*.jar')])
        sources.append(HERE / 'MonetSample.kt')
    if args.audit:
        sources.append(HERE / 'MonetHostAudit.kt')
    with tempfile.TemporaryDirectory(dir=os.environ.get('MONET_BINDINGS_TMP')) as temp:
        output = Path(temp) / 'classes'
        output.mkdir()
        subprocess.run([java, '-Xmx1g', '-cp', LIB / '*', 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp([*deps, ANDROID]),
                        '-d', output, *sources], check=True, timeout=120)
        runtime = [java, '-Dstdout.encoding=UTF-8', '-cp', cp([output, json, *deps, ANDROID])]
        subprocess.run([*runtime, '-Xmx512m', package + '.MonetCacheKt', temp], check=True, timeout=60)
        subprocess.run([*runtime, '-Xmx512m', package + '.MonetCategoryLayoutsKt', temp], check=True, timeout=60)
        for apk, key, directory in args.sample:
            subprocess.run([*runtime, '-Xmx3g', package + '.MonetSampleKt', apk, key, directory],
                           check=True, timeout=300)
        for apk, directory in args.audit:
            subprocess.run([*runtime, '-Xmx3g', package + '.MonetHostAuditKt', apk, directory],
                           check=True, timeout=300)


if __name__ == '__main__':
    main()
