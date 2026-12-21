"""Assert real-APK native switch states and export offline dexlib/baksmali evidence."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT.parent / '.toolchain'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sample', action='append', nargs=2, metavar=('APK', 'OUTPUT_DIR'), required=True)
    parser.add_argument('--id', action='append', default=[])
    args = parser.parse_args()
    home = Path(os.environ.get('JAVA_HOME', next(TOOLS.glob('jdk-*'))))
    deps = TOOLS / 'gradle-home/caches/modules-2/files-2.1'
    jars = [next(deps.glob(f'com.android.tools.smali/{name}/3.0.9/*/*.jar'))
            for name in ('smali-baksmali', 'smali-dexlib2', 'smali-util')]
    jars += [next(deps.glob('com.google.guava/guava/33.5.0-android/*/*.jar')),
             next(deps.glob('com.google.guava/failureaccess/1.0.3/*/*.jar'))]
    cp = os.pathsep.join(map(str, jars))
    temp_root = Path(os.environ.get('MONET_BINDINGS_TMP', ROOT / '.toolchain/ct-tmp'))
    temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=temp_root) as temp:
        subprocess.run([home / 'bin/javac', '-cp', cp, '-d', temp,
                        ROOT / 'scripts/tests/monet_bindings/MonetNativeAudit.java'], check=True)
        for apk, directory in args.sample:
            subprocess.run([home / 'bin/java', '-Xmx2g', '-cp', temp + os.pathsep + cp,
                            'MonetNativeAudit', apk, directory, *args.id], check=True, timeout=300)


if __name__ == '__main__':
    main()
