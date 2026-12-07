#!/usr/bin/env python3
"""Run production shadow/card state plus the exact preference listener on a JVM.

This is a host state model, not a device/GPU/Compose rendering test.
No Gradle or APK build is invoked; run this script on the verification runner.
"""
from pathlib import Path
import argparse
import os
import re
import subprocess
import tempfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--kotlin-lib', type=Path, default=Path('/tmp/pl-kotlin-libs'))
    args = parser.parse_args()
    repo = Path(__file__).resolve().parents[1]
    pkg = repo / 'app/src/main/java/t/mma/hooks/items/floatingchat'
    mount = (pkg / 'ChatHeaderMount.kt').read_text(encoding='utf-8')
    capsule = (pkg / 'FloatingChatHeaderCapsule.kt').read_text(encoding='utf-8')
    visuals = (pkg / 'FloatingChatCardVisuals.kt').read_text(encoding='utf-8')
    page = (repo / 'app/src/main/java/t/mma/ui/miuix/MiuixSettingsPagePart05.kt').read_text(encoding='utf-8')
    backup = (repo / 'app/src/main/java/t/mma/ui/miuix/HchatConfigBackup.kt').read_text(encoding='utf-8')
    # Integration contracts are separate from the executed Kotlin state tests below.
    assert 'setStroke(' not in capsule
    assert 'borderless: Boolean = false' in visuals and 'if (borderless) drawable.setStroke(0, 0)' in visuals
    assert 'borderless = true)' in mount
    assert 'FloatingChatHeaderShadow.apply(surface, strength,' in capsule
    assert 'headerColor, shadowStrength)' in mount
    assert 'if (legacyCard) shadowStrength else 0' in mount
    assert 'FloatingChatHeaderShadow.restore(view)' in mount
    assert 'FloatingChatHeaderShadow.releaseOverflow(view)' in mount
    assert 'livePrefs.unregisterOnSharedPreferenceChangeListener(liveListener)' in mount
    assert 'configHandler.removeCallbacksAndMessages(null)' in mount
    assert 'FloatingChatHeaderShadow.releaseOverflow(header)' in capsule
    assert 'applyShadows(header, state, shadowStrength)' in capsule
    fail = capsule[capsule.index('    private fun fail('):capsule.index('    private fun findVerifiedMore')]
    assert 'repairPresentation(header, state)' in fail and 'hideNativeChildren(header, state, excluded)' in fail
    assert 'applyShadows(header, state, shadowStrength)' in fail
    assert 'takeIf { it.row.parent === header }' not in fail
    assert '阴影强度' in page and 'steps = 99' in page
    assert 'putInt(FloatingChatHeaderShadow.KEY, shadowStrength)' in page
    assert 'backupPreferenceNames(context)' in backup and '.all.forEach' in backup
    print('PASS: static wiring: capsule/legacy/restore, borderless surfaces, Miuix slider and automatic backup')

    listener = re.search(r'    private val liveListener = android\.content\.SharedPreferences\.OnSharedPreferenceChangeListener[\s\S]*?(?=    init \{ livePrefs\.registerOnSharedPreferenceChangeListener)', mount)
    assert listener, 'Production preference listener not found'
    transparency = next(line for line in mount.splitlines() if 'private var backgroundTransparency =' in line)
    strength = next(line for line in mount.splitlines() if 'private var shadowStrength =' in line)
    harness = '''package t.mma.hooks.items.floatingchat
internal class RuntimeConfigHarness(val livePrefs: android.content.SharedPreferences) {
    var closed = false
    val configHandler = android.os.Handler()
    val memberStatistics = Statistics()
    var refreshes = 0
    fun statisticsEnabled() = livePrefs.getBoolean(GroupMemberStatisticsRuntime.KEY, false)
    fun refreshVisible() { refreshes++ }
    class Statistics { var stops = 0; fun stop() { stops++ } }
''' + transparency + '\n' + strength + '\n' + listener.group() + '''
    init { livePrefs.registerOnSharedPreferenceChangeListener(liveListener) }
    fun strength() = shadowStrength
    fun transparency() = backgroundTransparency
    fun drain() = configHandler.drain()
    fun close() { closed = true; livePrefs.unregisterOnSharedPreferenceChangeListener(liveListener); configHandler.removeCallbacksAndMessages(null) }
}
'''
    libs = args.kotlin_lib
    stdlibs = sorted(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    jars = sorted(p for p in libs.glob('*.jar') if re.match(
        r'(kotlin-compiler-embeddable-|kotlin-build-tools-api-|kotlin-stdlib-|kotlin-reflect-|kotlin-script-runtime-|kotlinx-coroutines-core-jvm-|annotations-|trove4j-)', p.name))
    assert stdlibs and any(p.name.startswith('kotlin-compiler-embeddable-') for p in jars), 'Prepare /tmp/pl-kotlin-libs on the verification runner'
    sources = sorted((repo / 'scripts/tests/floating_header_shadow').glob('*.kt'))
    assert sources, 'Missing Android state model'
    with tempfile.TemporaryDirectory(prefix='floating-header-shadow-') as temp:
        out = Path(temp)
        runtime = out / 'RuntimeConfigHarness.kt'
        runtime.write_text(harness, encoding='utf-8')
        target = out / 'shadow.jar'
        production = [pkg / name for name in ('FloatingChatHeaderShadow.kt', 'FloatingChatCardVisuals.kt', 'FloatingChatOpacity.kt')]
        subprocess.run([os.environ.get('JAVA', 'java'), '-Xmx256m', '-cp', os.pathsep.join(map(str, jars)),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
                        '-classpath', str(stdlibs[-1]), '-d', str(target), *map(str, production), str(runtime), *map(str, sources)],
                       check=True, timeout=90)
        subprocess.run([os.environ.get('JAVA', 'java'), '-cp', str(target) + os.pathsep + str(stdlibs[-1]),
                        't.mma.hooks.items.floatingchat.ShadowRegressionKt'], check=True, timeout=30)


if __name__ == '__main__':
    main()
