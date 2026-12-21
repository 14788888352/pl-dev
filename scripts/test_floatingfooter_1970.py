"""Standalone JVM checks for the actual floating footer policy; no Android build required."""
import os
import subprocess
import tempfile
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
MMA = ROOT / 'app/src/main/java/t/mma'
FEATURE = MMA / 'hooks/items/floatingfooter'
MAIN = '''package t.mma.hooks.items.floatingfooter

fun main() {
    val c = FooterConfig
    val defaults = FooterConfig(false, true, 24, 12, 8, 4)
    check(FooterConfig.read(emptyMap<String, Any>()) == defaults)
    check(FooterConfig.read(mapOf(c.ENABLED to 1, c.ABOVE to "false", c.RADIUS to true,
        c.SIDE to 8L, c.GAP to 3.0, c.ELEVATION to "12")) == defaults)
    val entries = mapOf(c.ENABLED to true, c.ABOVE to true, c.RADIUS to 28,
        c.SIDE to 12, c.GAP to 8, c.ELEVATION to 16)
    check(entries.size == 6 && entries.values.all { it is Int || it is Boolean })
    check(FooterConfig.read(entries.toMutableMap()) == FooterConfig(true, true, 28, 12, 8, 16))
    check(FooterConfig.read(entries + (c.ABOVE to false)) == FooterConfig(true, false, 28, 12, 8, 16))
    for (value in listOf(Int.MIN_VALUE, -1, 0, 7, 16, 24, 32, 33, Int.MAX_VALUE)) {
        val config = FooterConfig.read(entries.mapValues { if (it.value is Int) value else it.value })
        check(config == FooterConfig(true, true, value.coerceIn(0,32), value.coerceIn(0,32),
            value.coerceIn(0,24), value.coerceIn(0,16)))
    }
    with(FooterPolicy) {
        check(!isMenu(CLOSED) && !isMenu(KEYBOARD) && isMenu(EMOJI) && isMenu(APP) && !isMenu(4))
        for (y in listOf(-20, 0, 490)) {
            check(scroll(y, false, 490, 280) == y)
            check(scroll(y, true, 0, 280) == 0)
            check(scroll(y, true, 490, 0) == 490)
            check(scroll(y, true, 490, 480) == 480)
        }
        check(cap(0, 100, 20, 1f) == Int.MAX_VALUE && cap(900, 100, 0, 1f) == Int.MAX_VALUE)
        check(cap(1600, 600, 200, 2f) == 560)
        check(cap(800, 600, 200, 2f) == 320)
        check(panelHeight(650, 560) == 560 && panelHeight(400, 560) == 400)
        check(hiddenTail(660, false, -660) == 660)
        check(hiddenTail(660, true, 30) == 660 && hiddenTail(660, true, -120) == 540)
        check(hiddenTail(660, true, -760) == 0)
        check(bottomGap(8, 22, 0) == 30 && bottomGap(8, 22, 260) == 8)
        check(overlap(54, 30) == 84 && overlap(-1, 8) == 8)
        check(bubbleMargin(11, 0, 2f) == 11 && bubbleMargin(11, 80, 2f) == 168)
        check(bubbleMargin(180, 80, 2f) == 180)
    }
    val pad = OwnedInt()
    var actual = 11
    repeat(300) {
        val target = pad.original(actual) + if (it % 2 == 0) 66 else 82
        actual = pad.apply(actual, target)
        check(actual == 77 || actual == 93)
    }
    check(pad.restore(actual) == 11)
    check(pad.apply(17, 99) == 99 && pad.original(99) == 17)
    check(pad.apply(27, 110) == 110 && pad.restore(110) == 27)
    pad.apply(-700, 0)
    check(pad.restore(-680) == -680 && pad.restore(0) == 0)
    println("PASS floating_footer: 6 keys, menu/IME, geometry, 300 relayouts and host-owned restoration")
}
'''


def main():
    libs = Path(os.environ.get('KOTLIN_LIB_DIR', '/tmp/pl-kotlin-libs'))
    std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'), None)
    if std is None:
        raise SystemExit('Set KOTLIN_LIB_DIR to the Kotlin compiler and stdlib directory')
    java = str(Path(os.environ['JAVA_HOME']) / 'bin/java') if os.environ.get('JAVA_HOME') else 'java'
    with tempfile.TemporaryDirectory() as temp:
        source = Path(temp) / 'Main.kt'
        source.write_text(MAIN, encoding='utf-8')
        classes = Path(temp) / 'classes'
        classes.mkdir()
        compiler_cp = os.pathsep.join(map(str, libs.glob('*.jar')))
        subprocess.run([java, '-Xmx256m', '-cp', compiler_cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-classpath', str(std), '-d', str(classes),
                        str(FEATURE / 'FooterPolicy.kt'), str(source)], check=True, timeout=90)
        subprocess.run([java, '-cp', os.pathsep.join(map(str, (classes, std))),
                        't.mma.hooks.items.floatingfooter.MainKt'], check=True, timeout=20)

    def read(path):
        return path.read_text(encoding='utf-8')

    methods = read(FEATURE / 'FooterMethods.kt')
    assert 'if (missing.isNotEmpty()) context.dexKitManager().withCurrentBridge' in methods
    assert 'usingEqStrings(*entry.literals)' in methods and 'matches.singleOrNull()' in methods
    assert 'DexMethodCache.runtimeKey' in methods and 'Hchat_floating_footer_method_cache' in methods
    runtime = read(FEATURE / 'FooterRuntime.kt')
    assert 'installation.close()' in runtime and 'ready?.close()' in runtime
    assert 'prefs.unregisterOnSharedPreferenceChangeListener(listener)' in runtime
    mount = read(FEATURE / 'FooterMount.kt')
    assert 'root.addView(panel, RelativeLayout.LayoutParams' in mount  # Keep input column at [0,1].
    assert 'input.addView(panel, index, originalPanelParams)' in mount and 'removeOnPreDrawListener(this)' in mount
    feature = read(FEATURE / 'FloatingFooterFeature.kt')
    assert 'Hchat_floating_footer_config' in feature and 'HchatStorage.preferences(context, PREFS_NAME)' in feature
    page = read(MMA / 'ui/miuix/FloatingFooterMiuixPage.kt')
    assert page.count('Reference1970Slider(') == 4 and page.count('Reference1970Switch(') == 2
    for name in ('RADIUS', 'SIDE', 'GAP', 'ELEVATION'):
        assert f'number(FooterConfig.{name}, it, FooterConfig.{name}_RANGE)' in page
    print('PASS floating_footer source wiring: cache, lifecycle, toolbar order, preferences and settings')


if __name__ == '__main__':
    main()
