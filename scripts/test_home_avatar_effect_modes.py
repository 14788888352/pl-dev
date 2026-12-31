#!/usr/bin/env python3
"""Real SDK compile plus deterministic recording-Canvas behavior, without Gradle.

The complete production renderer, options, orbit and color parser are compiled unchanged.
Behavior uses explicit Android platform doubles, not a claim of device/raster rendering.
The checked-in frozen renderer independently verifies pre-existing drawing command output.
--mutants compiles stop/focus/local-side/normalization/draw-dispatch mutations and requires
the dedicated behavioral exit42 (compiler/environment errors never count as rejection).
"""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

from check_folded_header_sdk import compile_kotlin


ROOT = Path(__file__).resolve().parents[1]
ITEMS = ROOT / 'app/src/main/java/t/mma/hooks/items'
BASE = ITEMS / 'homesidepanel'
FIX = ROOT / 'scripts/fixtures/avatar_effect_modes'
EFFECT = BASE / 'AvatarHeaderEffect.kt'
OPTIONS = BASE / 'AvatarEffectOptions.kt'
SOURCES = [EFFECT, OPTIONS, BASE / 'GradientOrbitStroke.kt',
           ITEMS / 'antirecall/DynamicRecallGradient.kt',
           ITEMS / 'dynamicbadge/DynamicBadgeSettings.kt']


def sdk_jars():
    explicit = os.environ.get('AVATAR_EFFECT_ANDROID_JAR') or os.environ.get('ANDROID_JAR')
    if explicit:
        jar = Path(explicit)
        if not jar.is_file():
            raise FileNotFoundError(f'Configured Android SDK missing: {jar}')
        return [jar]
    folders = [ROOT.parent / '.toolchain/android-sdk']
    for name in ('ANDROID_HOME', 'ANDROID_SDK_ROOT'):
        if os.environ.get(name):
            folders.insert(0, Path(os.environ[name]))
    result = sorted({p.resolve() for folder in folders
                     for p in folder.glob('platforms/*/android.jar')
                     if p.parent.name.startswith(('android-36', 'android-37'))})
    if not result:
        raise FileNotFoundError('Set ANDROID_JAR/ANDROID_HOME to an installed SDK36/37; no download')
    return result


def run_behavior(folder, sources, label, expect_rejection=False):
    folder.mkdir()
    fixtures = sorted(FIX.glob('*.kt'))
    java, stdlib, output = compile_kotlin(folder, [*sources, *fixtures])
    result = subprocess.run([java, '-cp', os.pathsep.join(map(str, [output, stdlib])),
                             't.mma.hooks.items.homesidepanel.ChecksKt'], timeout=45)
    if expect_rejection:
        assert result.returncode == 42, f'{label}: expected behavioral42, got {result.returncode}'
        print(f'PASS compiled mutant rejected by behavioral42: {label}', flush=True)
    else:
        result.check_returncode()
        print(f'PASS {label}', flush=True)


def mutations(work):
    effect = EFFECT.read_text(encoding='utf-8')
    options = OPTIONS.read_text(encoding='utf-8')
    guard = 'if (!host.isAttachedToWindow || !host.isShown || !host.hasWindowFocus())'
    assert effect.count(guard) == 3, 'update/draw/frame gate mutation sites changed'
    cases = [
        ('stop-does-not-remove', EFFECT, 'host.removeCallbacks(frame)', 'Unit'),
        ('callback-stop-reposts', EFFECT, 'if (running) host.postOnAnimation(this)', 'host.postOnAnimation(this)'),
        ('focus-gates-removed', EFFECT, guard,
         'if (!host.isAttachedToWindow || !host.isShown)'),
        ('local-side-ignored', EFFECT, 'val side = avatarSidePx!!', 'val side = host.width.toFloat()'),
        ('breathing-dispatch-removed', EFFECT,
         'if (mode == AvatarEffectOptions.MODE_BREATHING)',
         'if (mode == "removed-breathing-mode")'),
        ('size-clamp-removed', OPTIONS,
         'if (value.isFinite()) value.coerceIn(MIN_SIZE, MAX_SIZE) else DEFAULT_SIZE',
         'if (value.isFinite()) value else DEFAULT_SIZE'),
    ]
    for label, target, old, new in cases:
        source = effect if target == EFFECT else options
        assert old in source, f'{label}: mutation site changed'
        folder = work / f'mutant-{label}'
        folder.mkdir()
        changed = folder / target.name
        changed.write_text(source.replace(old, new), encoding='utf-8')
        files = [changed if path == target else path for path in SOURCES]
        run_behavior(folder / 'behavior', files, label, expect_rejection=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--mutants', action='store_true')
    args = parser.parse_args()
    originals = {path: path.read_bytes() for path in SOURCES}
    temp_root = os.environ.get('HCHAT_TEST_TMP')
    if temp_root:
        Path(temp_root).mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='avatar-effects-', dir=temp_root) as temp:
        work = Path(temp)
        for index, android in enumerate(sdk_jars()):
            with zipfile.ZipFile(android) as archive:
                assert 'android/graphics/Canvas.class' in archive.namelist()
                assert 'android/view/WindowInsets$Type.class' in archive.namelist()
            folder = work / f'sdk{index}'
            folder.mkdir()
            compile_kotlin(folder, SOURCES, [android])
            print(f'PASS real {android.parent.name} complete production renderer/options/orbit/parser compile', flush=True)
            print(f'ANDROID_JAR={android} SHA256={hashlib.sha256(android.read_bytes()).hexdigest()}', flush=True)
        run_behavior(work / 'baseline', SOURCES, 'recording-Canvas renderer behavior')
        if args.mutants:
            mutations(work)
    for path, original in originals.items():
        assert path.read_bytes() == original, f'Production source changed during validation: {path}'
        print(f'SHA256 {hashlib.sha256(original).hexdigest()} {path.relative_to(ROOT).as_posix()}', flush=True)


if __name__ == '__main__':
    main()
