"""JVM regression with the real injector, reflection/ownership helpers, and Android 36 compile check."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
TOOLS = ROOT.parent / '.toolchain'
LIB = Path(os.environ.get('KOTLIN_LIB_DIR', TOOLS / 'folded-kotlin'))
DEPS = Path(os.environ.get('MONET_ASSETS_DEPS', TOOLS / 'gradle-home/caches/modules-2/files-2.1'))
ANDROID = Path(os.environ.get('ANDROID_JAR', TOOLS / 'android-sdk/platforms/android-36/android.jar'))
APP = ROOT / 'app/src/main/java/t/mma'
SOURCES = [APP / 'hooks/items/monetengine/MonetAssetInjector.kt', APP / 'hooks/core/FeatureOwnership.kt',
           APP / 'hooks/core/HookRegistry.kt', APP / 'utils/KavaReflector.kt',
           *sorted((APP / 'compat/kavaref').rglob('*.kt')), HERE / 'Log.kt', HERE / 'XposedBridge.kt']


def tool(name):
    exe = name + ('.exe' if os.name == 'nt' else '')
    if os.environ.get('JAVA_HOME'):
        return str(Path(os.environ['JAVA_HOME']) / 'bin' / exe)
    return shutil.which(name) or str(next(TOOLS.glob(f'jdk-*/bin/{exe}')))


def jar(pattern):
    for root in (LIB, DEPS):
        paths = sorted(root.rglob(pattern))
        if paths:
            return paths[-1]
    raise RuntimeError(f'Missing {pattern}; set KOTLIN_LIB_DIR or MONET_ASSETS_DEPS')


def cp(items):
    return os.pathsep.join(map(str, items))


def main():
    assert ANDROID.is_file(), 'Set ANDROID_JAR to the Android 36 SDK jar'
    deps = [jar('kotlin-stdlib-[0-9]*.jar'), jar('kotlin-reflect-[0-9]*.jar'),
            jar('kavaref-core-1.1.0.jar'), jar('kavaref-extension-1.1.0.jar'), jar('annotation-jvm-1.10.0.jar')]
    with tempfile.TemporaryDirectory(dir=os.environ.get('MONET_ASSETS_TMP')) as output:
        root = Path(output)
        hook = ROOT / 'app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java'
        subprocess.run([tool('javac'), '-encoding', 'UTF-8', '-d', root, hook], check=True, timeout=60)
        for test in (False, True):
            dest = root / ('jvm' if test else 'sdk')
            sources = [*SOURCES, *sorted((HERE / 'jvm').glob('*.kt'))] if test else SOURCES
            classpath = [root, *deps] + ([] if test else [ANDROID])
            subprocess.run([tool('java'), '-cp', LIB / '*', 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                            '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', cp(classpath),
                            '-d', dest, *sources], check=True, timeout=120)
            if test:
                subprocess.run([tool('java'), '-cp', cp([dest, *classpath]),
                                't.mma.hooks.items.monetengine.MainKt', root], check=True, timeout=30)
            else:
                print(f'PASS MonetAssetInjector production compile: {ANDROID}', flush=True)


if __name__ == '__main__':
    main()
