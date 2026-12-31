#!/usr/bin/env python3
"""Execute full production GroupBarRuntime/Hooks/Options and real CurrentActivityApi.

Android scheduling, host ABI, Compose drawing, filtering/database and Feature services
are explicit observable ports; the startup/install/restore/attach/close code is not
extracted or rewritten. KavaReflector + cached KavaRef are production. No Gradle,
downloads, device rendering, DEX or real database execution is claimed.
"""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile

from check_folded_header_sdk import compile_kotlin

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'app/src/main/java/t/mma'
GROUP = MAIN / 'hooks/items/groupbar'
FIX = ROOT / 'scripts/fixtures/groupbar_cold_start'
RUNTIME = GROUP / 'GroupBarRuntime.kt'
API = MAIN / 'hooks/api/ui/WeChatCurrentActivityApi.java'
SOURCES = [GROUP / f'{name}.kt' for name in ('GroupBarFeature', 'GroupBarRuntime', 'GroupBarHooks', 'GroupBarOptions')]
SOURCES += [MAIN / 'utils/KavaReflector.kt', *sorted((MAIN / 'compat/kavaref').rglob('*.kt')), API]
KAVA = ('kavaref-core-1.1.0.jar', 'kavaref-extension-1.1.0.jar')
MUTANTS = {
    'missing-native': ('val activity = bootstrapActivity() ?: return@guarded',
                       'val activity = WeChatApis.currentActivity()?.currentActivity() as? Activity ?: return@guarded',
                       'late-install'),
    'wrong-gate': ('info.versionName == "8.0.80" && code == 3220L',
                   'info.versionName == "8.0.80"', 'version-isolation'),
    'unfocused-native': ('root.isAttachedToWindow && root.hasWindowFocus()',
                         'root.isAttachedToWindow', 'reject-unfocused'),
    'stale-probe': ('if (bootstrapHomepage !== this || sessions.isNotEmpty()) return',
                    'if (sessions.isNotEmpty()) return', 'stale-probe'),
}


def dependencies():
    candidates = [os.environ.get('WEKIT_PANEL_TEST_DEPS'), os.environ.get('MONET_TEST_DEPS'),
                  ROOT.parent / '.toolchain/wekit-panel-regression',
                  ROOT.parent / '.toolchain/monet-1970/lead/ci-deps']
    for value in filter(None, candidates):
        folder = Path(value)
        if all((folder / name).is_file() for name in KAVA):
            libs = [Path(value) for value in os.environ['KOTLIN_LIB_DIR'].split(os.pathsep)]
            reflect = [p for lib in libs for p in lib.glob('kotlin-reflect-[0-9]*.jar')]
            coroutines = [p for lib in libs for p in lib.glob('kotlinx-coroutines-core-jvm-[0-9]*.jar')]
            if len(reflect) != 1 or len(coroutines) != 1:
                raise RuntimeError('KOTLIN_LIB_DIR must contain exactly one reflect and coroutines JVM jar')
            return [*(folder / name for name in KAVA), *reflect, *coroutines]
    raise FileNotFoundError('Set WEKIT_PANEL_TEST_DEPS or MONET_TEST_DEPS to existing cached KavaRef 1.1.0 jars')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--mutant', choices=MUTANTS)
    parser.add_argument('--expect-baseline-red', action='store_true', help='require the dedicated late-install assertion42')
    args = parser.parse_args()
    if args.mutant and args.expect_baseline_red:
        parser.error('baseline and mutant are separate runs')
    observed = {path: path.read_bytes() for path in SOURCES}
    jars = dependencies()
    with tempfile.TemporaryDirectory(prefix='group-cold-', dir=os.environ.get('HCHAT_TEST_TMP')) as temp:
        work = Path(temp)
        sources = list(SOURCES)
        if args.mutant:
            old, new, _ = MUTANTS[args.mutant]
            text = observed[RUNTIME].decode('utf-8')
            assert text.count(old) == 1, f'changed/ambiguous mutation anchor: {old}'
            mutant = work / 'GroupBarRuntime.kt'
            mutant.write_text(text.replace(old, new), encoding='utf-8')
            sources = [mutant if path == RUNTIME else path for path in sources]
        fixtures = sorted([*FIX.glob('*.kt'), *FIX.glob('*.java')])
        java, stdlib, output = compile_kotlin(work, [*sources, *fixtures], jars)
        cp = os.pathsep.join(map(str, [output, stdlib, *jars]))
        javac = Path(java).with_name('javac.exe' if os.name == 'nt' else 'javac')
        subprocess.run([str(javac), '-encoding', 'UTF-8', '-cp', cp, '-d', str(output),
                        str(API), *map(str, FIX.glob('*.java'))], check=True, timeout=60)
        expected = MUTANTS[args.mutant][2] if args.mutant else 'late-install' if args.expect_baseline_red else ''
        marker = work / 'assertion-marker.txt'
        # A file marker avoids stdout pipes and makes unrelated compiler/crash exits ineligible.
        result = subprocess.run([java, '-cp', cp, 't.mma.hooks.items.groupbar.ColdProbeKt',
                                 str(marker), expected], cwd=work, timeout=30)
        if expected:
            assert result.returncode == 42, f'expected behavior assertion42, got {result.returncode}'
            assert marker.is_file() and marker.read_text(encoding='utf-8') == expected, f'wrong assertion: {marker}'
            print(f'PASS {"compiled mutant " + args.mutant if args.mutant else "unfixed baseline"}: dedicated assertion42 [{expected}]', flush=True)
        else:
            assert result.returncode == 0, f'behavior run exited {result.returncode}'
            assert not marker.exists(), 'positive run reached a failure assertion'
    for path, content in observed.items():
        assert path.read_bytes() == content, f'production changed during run: {path}'
        print('SHA256', hashlib.sha256(content).hexdigest(), path.relative_to(ROOT), flush=True)


if __name__ == '__main__':
    main()
