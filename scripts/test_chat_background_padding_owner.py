"""Execute production background swaps with changing native insets and drawable side effects."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = (root / 'app/src/main/java/t/mma/hooks/items/backgroundbeauty/BackgroundBeautyFeature.kt').read_text()
start = source.index('    private fun replaceSurfaceBackground(')
end = source.index('    private fun applyWechatStatusMasks(', start)
helper = source[start:end]
libs = Path('/tmp/pl-kotlin-libs')
stdlib = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
code = '''
class Drawable(val padding: Int, val minimum: Int, val fails: Boolean = false)
class View {
    var paddingLeft = 7; var paddingTop = 129; var paddingRight = 9; var paddingBottom = 400
    var minimumWidth = 42; var minimumHeight = 56; var writes = 0
    var background: Drawable? = null
        set(value) {
            field = value
            paddingLeft = value?.padding ?: 0; paddingTop = value?.padding ?: 0
            paddingRight = value?.padding ?: 0; paddingBottom = value?.padding ?: 0
            minimumWidth = value?.minimum ?: 0; minimumHeight = value?.minimum ?: 0
            if (value?.fails == true) throw IllegalStateException("setter failed after geometry mutation")
        }
    fun setPadding(l: Int, t: Int, r: Int, b: Int) {
        paddingLeft = l; paddingTop = t; paddingRight = r; paddingBottom = b; writes++
    }
    fun geometry() = listOf(paddingLeft, paddingTop, paddingRight, paddingBottom, minimumWidth, minimumHeight)
}
''' + helper + '''
fun main() {
    val view = View()
    val transparent = Drawable(0, 0)
    val original = Drawable(18, 90)
    val initial = view.geometry()
    replaceSurfaceBackground(view, transparent)
    check(view.background === transparent && view.geometry() == initial)
    // Native inset dispatch / keyboard / recycled-row sizing wins over the first snapshot.
    for (top in listOf(0, 84, 129, 0, 70)) {
        view.paddingTop = top; view.paddingBottom += 5
        view.minimumWidth += 1; view.minimumHeight += 3
        val live = view.geometry()
        repeat(1000) {
            replaceSurfaceBackground(view, original)
            check(view.geometry() == live)
            replaceSurfaceBackground(view, transparent)
            check(view.geometry() == live)
        }
    }
    // Clearing, replacing, and disabling the feature all preserve the latest native values.
    val latest = view.geometry()
    replaceSurfaceBackground(view, null)
    check(view.background == null && view.geometry() == latest)
    try {
        replaceSurfaceBackground(view, Drawable(777, 999, true))
        error("Expected setter failure")
    } catch (_: IllegalStateException) {
        check(view.geometry() == latest)
    }
    println("PASS production background swaps: live inset/padding/minimum dimensions, recycled geometry, 1000 repairs, disable and throwing setter")
}
'''
with tempfile.TemporaryDirectory() as temp:
    folder = Path(temp)
    kt = folder / 'Main.kt'
    kt.write_text(code)
    jar = folder / 'test.jar'
    subprocess.run(['java', '-Xmx256m', '-cp', ':'.join(map(str, libs.glob('*.jar'))),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                    '-classpath', str(stdlib), '-d', str(jar), str(kt)], check=True, timeout=60)
    subprocess.run(['java', '-cp', f'{jar}:{stdlib}', 'MainKt'], check=True, timeout=20)

# No background ownership path may replay the old page's geometry after an inset dispatch.
assert 'restoreSurfaceGeometry' not in source
assert 'snapshot.originalPadding' not in source
assert 'snapshot.originalMinimum' not in source
print('PASS background ownership paths use synchronous swaps instead of historical geometry')
