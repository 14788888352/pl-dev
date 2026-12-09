"""Execute verbatim production Canvas geometry and inspect the real layout boundary.

JVM DrawScope/Path doubles record actual production helper drawing calls; they do
not render Android pixels or measure fonts. The source-layout guard requires the
progress Canvas to be a full-width sibling AFTER the complete button/time Row.
Thus font/time measurement is outside its horizontal constraint chain, and both
wrapped labels have duration-only measured fixed heights to stabilize track y.
The production height reservation helper runs with an injected measurement oracle;
that oracle is not a font renderer. Real Android/Compose/Miuix and TextMeasurer signatures are checked separately by
check_voice_panel_ui_sdk.py. This suite makes no device/phone-pass claim.
"""
from pathlib import Path
import hashlib
import json
import os
import subprocess
import tempfile

from test_voice_panel_lifecycle import JAVA, LIB, STDLIB, production_block

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/t/mma/ui/miuix/VoicePreviewPanelDialog.kt'
REPORT = ROOT / 'build/reports/voice-panel-geometry'


def verify_layout(source):
    controls = production_block(source, 'Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 10.dp)) {')
    header = production_block(controls, 'Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {')
    assert 'Modifier.size(46.dp).clip(CircleShape)' in header
    assert '.semantics { contentDescription = if (playing) "暂停" else "播放" }' in header
    assert '.clickable(enabled = ready, role = Role.Button)' in header
    assert 'Canvas(Modifier.size(24.dp)) { drawPlaybackGlyph(playing, blue) }' in header
    assert 'PlaybackTimes(position, duration, secondary, Modifier.weight(1f))' in header
    assert '"Ⅱ"' not in header and '"▶"' not in header and 'Text(' not in header
    # Modifier pointerInput lambdas precede Canvas's draw lambda: keep the whole
    # trailing sibling expression, rather than mistaking its first brace for Canvas.
    track = controls[controls.index('Canvas(Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 12.dp)'):controls.rfind('}')].strip()
    assert track not in header
    assert controls.index(track) > controls.index(header) + len(header)
    assert 'weight(' not in track and 'Text(' not in track and 'PlaybackTimes(' not in track
    assert 'drawTimeline(clampedPosition(position, duration), duration, blue)' in track
    assert 'detectTapGestures' in track and 'detectDragGestures' in track
    labels = production_block(source, '@Composable private fun PlaybackTimes(')
    assert 'rememberTextMeasurer()' in labels and 'FontFamily.Monospace' in labels
    assert 'TextStyle(fontSize = 12.sp, lineHeight = 16.sp,' in labels
    assert 'fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Normal)' in labels
    assert 'remember(durationText, timeStyle, textMeasurer)' in labels
    assert 'remember(position' not in labels
    assert 'textMeasurer.measure(durationText, style = timeStyle, softWrap = false, maxLines = 1)' in labels
    assert 'val positionText = time(clampedPosition(position, duration))' in labels
    assert 'slotWidth * 2 + 8.dp <= maxWidth' in labels
    assert labels.count('Modifier.width(slotWidth)') == 2
    fallback = labels.split('} else {', 1)[1]
    assert 'Column(Modifier.fillMaxWidth())' in fallback
    assert fallback.count('softWrap = true') == 3 and 'maxLines = 1' not in fallback
    assert 'remember(duration, timeStyle, textMeasurer, constraints.maxWidth)' in fallback
    assert 'timeSlotHeightPx(duration) { sample ->' in fallback
    assert 'textMeasurer.measure(sample, style = timeStyle, softWrap = true,' in fallback
    assert 'constraints = Constraints(maxWidth = constraints.maxWidth)).size.height' in fallback
    assert fallback.count('Modifier.fillMaxWidth().height(slotHeight)') == 2
    reservation = production_block(fallback, 'val slotHeightPx = remember(')
    assert 'position' not in reservation
    return controls, labels


STUBS = {
    'Geometry.kt': '''package androidx.compose.ui.geometry
data class Offset(val x: Float, val y: Float)
data class Size(val width: Float, val height: Float)
''',
    'Graphics.kt': '''package androidx.compose.ui.graphics
import androidx.compose.ui.geometry.Offset
data class Color(val alpha: Float = 1f)
class Path {
    val points = mutableListOf<Offset>()
    var closed = false
    fun moveTo(x: Float, y: Float) { check(points.isEmpty()); points += Offset(x, y) }
    fun lineTo(x: Float, y: Float) { points += Offset(x, y) }
    fun close() { closed = true }
}
''',
    'Units.kt': '''package androidx.compose.ui.unit
data class Dp(val value: Float)
val Int.dp get() = Dp(toFloat())
''',
    'Draw.kt': '''package androidx.compose.ui.graphics.drawscope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
data class Rect(val topLeft: Offset, val size: Size)
data class Line(val start: Offset, val end: Offset, val strokeWidth: Float)
class DrawScope(val size: Size, val density: Float) {
    val rects = mutableListOf<Rect>()
    val paths = mutableListOf<Path>()
    val lines = mutableListOf<Line>()
    fun drawRect(color: Color, topLeft: Offset, size: Size) { rects += Rect(topLeft, size) }
    fun drawPath(path: Path, color: Color) { paths += path }
    fun drawLine(color: Color, start: Offset, end: Offset, strokeWidth: Float) { lines += Line(start, end, strokeWidth) }
    fun Dp.toPx() = value * density
}
''',
}

IMPORTS = '''package t.mma.ui.miuix
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import java.util.Locale
'''


def geometry_object(name, helpers):
    return 'object ' + name + ' {\n' + '\n\n'.join(helpers) + '''
    fun glyph(scope: DrawScope, playing: Boolean) { scope.drawPlaybackGlyph(playing, Color()) }
    fun timeline(scope: DrawScope, position: Int, duration: Int) { scope.drawTimeline(position, duration, Color()) }
    fun clamp(position: Int, duration: Int) = clampedPosition(position, duration)
    fun clock(ms: Int) = time(ms)
    fun slotHeight(duration: Int, measureHeight: (String) -> Int) = timeSlotHeightPx(duration, measureHeight)
}
'''


TEST = r'''package t.mma.ui.miuix
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.abs

private fun near(a: Float, b: Float) { check(abs(a - b) <= .002f) { "$a != $b" } }
private fun verifyGlyph(glyph: (DrawScope, Boolean) -> Unit) {
    for (density in listOf(.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)) {
        val side = 24f * density
        val play = DrawScope(Size(side, side), density)
        glyph(play, false)
        check(play.rects.isEmpty() && play.lines.isEmpty() && play.paths.size == 1)
        val triangle = play.paths.single()
        check(triangle.closed && triangle.points.size == 3)
        val vertices = triangle.points
        near(vertices[0].x, side * .36f); near(vertices[0].y, side * .25f)
        near(vertices[1].x, side * .36f); near(vertices[1].y, side * .75f)
        near(vertices[2].x, side * .78f); near(vertices[2].y, side * .5f)
        near(vertices.sumOf { it.x.toDouble() }.toFloat() / 3, side / 2)
        near(vertices.sumOf { it.y.toDouble() }.toFloat() / 3, side / 2)
        check(vertices.all { it.x in 0f..side && it.y in 0f..side })
        val pause = DrawScope(Size(side, side), density)
        glyph(pause, true)
        check(pause.paths.isEmpty() && pause.lines.isEmpty() && pause.rects.size == 2)
        val (left, right) = pause.rects
        near(left.size.width, side * .16f); near(left.size.height, side * .5f)
        check(left.size == right.size && left.topLeft.y == right.topLeft.y)
        near(left.topLeft.x, side * .28f); near(right.topLeft.x, side * .56f)
        near(left.topLeft.y + left.size.height / 2, side / 2)
        near((left.topLeft.x + left.size.width / 2 + right.topLeft.x + right.size.width / 2) / 2, side / 2)
        near(left.topLeft.x, side - (right.topLeft.x + right.size.width))
    }
}
private fun verifyTimeline(draw: (DrawScope, Int, Int) -> Unit, clamp: (Int, Int) -> Int) {
    val durations = listOf(-1, 0, 1, 999, 1000, 59999, 60000, 599999, 600000, 3600000, Int.MAX_VALUE)
    val positions = listOf(Int.MIN_VALUE, -1, 0, 1, 999, 1000, 9999, 59999, 60000, 599999, 600000, Int.MAX_VALUE)
    for (density in listOf(.75f, 1f, 1.5f, 2f, 3f, 4f)) {
        for (width in listOf(0f, 1f, 16f, 80f, 240f, 520f)) {
            val size = Size(width * density, 40f * density)
            for (duration in durations) {
                var invariantTrack: Any? = null
                for (position in positions) {
                    val scope = DrawScope(size, density)
                    draw(scope, position, duration)
                    check(scope.lines.size == 3 && scope.rects.isEmpty() && scope.paths.isEmpty())
                    val (track, fill, tick) = scope.lines
                    if (invariantTrack == null) invariantTrack = track else check(invariantTrack == track)
                    near(track.start.x, 0f); near(track.start.y, size.height / 2)
                    near(track.end.x, size.width); near(track.end.y, size.height / 2)
                    near(track.strokeWidth, 12f * density)
                    check(fill.start == track.start && fill.end.x.isFinite() && fill.end.x in 0f..size.width)
                    near(fill.end.x, tick.start.x); near(tick.start.x, tick.end.x)
                    near(tick.start.y, size.height / 2 - 16f * density)
                    near(tick.end.y, size.height / 2 + 16f * density)
                    near(tick.strokeWidth, 3f * density)
                    val current = clamp(position, duration)
                    check(current in 0..duration.coerceAtLeast(0))
                    if (position <= 0 || duration <= 0) { check(current == 0); near(tick.start.x, 0f) }
                    if (duration > 0 && position >= duration) { check(current == duration); near(tick.start.x, size.width) }
                    if (position in 0..duration.coerceAtLeast(0)) check(current == position)
                    check(ProductionGeometry.clock(current).length <= ProductionGeometry.clock(duration).length)
                }
            }
        }
    }
}
private fun verifyTimeSlotHeight() {
    fun shape(text: String) = text.map { if (it in '0'..'9') 'D' else it }.joinToString("")
    val positions = listOf(Int.MIN_VALUE, -1, 0, 1, 59999, 60000, 599999, 600000, 5999999, 6000000,
        59999999, 60000000, 599999999, 600000000, Int.MAX_VALUE)
    for (duration in listOf(0, 1, 59999, 60000, 599999, 600000, 5999999, 6000000, Int.MAX_VALUE)) {
        val samples = mutableListOf<String>()
        val minuteDigits = (duration / 60000).toString().length
        // Arbitrary non-monotonic heights: ensure production takes the maximum of
        // EVERY formatted shape, rather than assuming the longest string is tallest.
        fun height(text: String) = 13 + 7 * (text.length % 4)
        val reserved = ProductionGeometry.slotHeight(duration) { sample -> samples += sample; height(sample) }
        val expectedShapes = (1..minuteDigits).map { "D".repeat(it) + ":DD.D" }.toSet()
        check(samples.map(::shape).toSet() == expectedShapes)
        check(samples.last() == ProductionGeometry.clock(duration))
        check(reserved == samples.maxOf(::height))
        val trackTop = maxOf(46, 2 * reserved)
        for (position in positions) {
            val displayed = ProductionGeometry.clock(ProductionGeometry.clamp(position, duration))
            check(shape(displayed) in expectedShapes)
            check(height(displayed) <= reserved)
            check(maxOf(46, 2 * reserved) == trackTop) { "position changed reserved track y" }
        }
    }
    val exhaustiveShapes = (1..5).map { "D".repeat(it) + ":DD.D" }.toSet()
    for (minutes in 0..(Int.MAX_VALUE / 60000)) {
        check(shape(ProductionGeometry.clock(minutes * 60000)) in exhaustiveShapes)
    }
    println("PASS verbatim duration-only wrapped slot reservation: all 5 minute-digit shapes, non-monotonic injected measurement heights, clamped changing positions and all 35792 minute values; fixed-height source guard keeps timeline y independent of position")
}
fun main() {
    verifyGlyph(ProductionGeometry::glyph)
    verifyTimeSlotHeight()
    verifyTimeline(ProductionGeometry::timeline, ProductionGeometry::clamp)
    check(ProductionGeometry.clock(Int.MAX_VALUE) == "35791:23.6")
    check(ProductionGeometry.clock(-1) == "0:00.0")
    check(runCatching { verifyGlyph(MutantTriangle::glyph) }.isFailure)
    check(runCatching { verifyGlyph(MutantBars::glyph) }.isFailure)
    check(runCatching { verifyTimeline(MutantTrack::timeline, MutantTrack::clamp) }.isFailure)
    check(runCatching { verifyTimeline(MutantClamp::timeline, MutantClamp::clamp) }.isFailure)
    println("PASS verbatim production Canvas: centered filled triangle centroid; symmetric pause bars; 7 densities; no glyph/font dependency")
    println("PASS verbatim production timeline: fixed track start/width across 11 durations x 12 positions x 6 densities x 6 widths (4752 cases), including zero/narrow width, negative/overshoot position and Int.MAX_VALUE")
    println("PASS negative mutations: off-center triangle, asymmetric pause bars, shortened track and unclamped position rejected")
}
'''


def main():
    before = SOURCE.read_bytes()
    source = before.decode('utf-8')
    controls, labels = verify_layout(source)
    for original, mutated in (
        ('Canvas(Modifier.fillMaxWidth().height(40.dp)', 'Canvas(Modifier.weight(1f).height(40.dp)'),
        ('role = Role.Button', 'role = Role.Image'),
        ('time(clampedPosition(position, duration))', 'time(position)'),
        ('Modifier.fillMaxWidth().height(slotHeight)', 'Modifier.fillMaxWidth()'),
        ('remember(duration, timeStyle, textMeasurer, constraints.maxWidth)',
         'remember(position, timeStyle, textMeasurer, constraints.maxWidth)'),
    ):
        assert original in source
        try:
            verify_layout(source.replace(original, mutated))
        except (AssertionError, ValueError):
            pass
        else:
            raise AssertionError('Layout guard accepted mutation: ' + mutated)
    helpers = [production_block(source, anchor) for anchor in (
        'private fun DrawScope.drawPlaybackGlyph(',
        'private fun clampedPosition(',
        'private fun DrawScope.drawTimeline(',
        'private fun timeSlotHeightPx(',
    )]
    helpers.append(source[source.index('private fun time(ms: Int)'):source.index('private fun seconds(ms: Int)')].strip())
    objects = [('ProductionGeometry', helpers)]
    for name, old, new in (
        ('MutantTriangle', '.78f', '.80f'),
        ('MutantBars', '.56f', '.59f'),
        ('MutantTrack', 'Offset(size.width, y)', 'Offset(size.width * .9f, y)'),
        ('MutantClamp', 'position.coerceIn(0, duration.coerceAtLeast(0))', 'position.coerceAtLeast(0)'),
    ):
        assert any(old in block for block in helpers)
        objects.append((name, [block.replace(old, new) for block in helpers]))
    REPORT.mkdir(parents=True, exist_ok=True)
    (REPORT / 'verbatim-production-helpers.kt').write_text(IMPORTS + geometry_object('ProductionGeometry', helpers), encoding='utf-8')
    with tempfile.TemporaryDirectory(prefix='.voice-geometry-test-', dir=ROOT) as temporary:
        target = Path(temporary)
        production = IMPORTS + '\n'.join(geometry_object(name, blocks) for name, blocks in objects)
        for name, content in {**STUBS, 'Production.kt': production, 'Test.kt': TEST}.items():
            (target / name).write_text(content, encoding='utf-8')
        subprocess.run([JAVA, '-Xmx384m', '-cp', str(LIB / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                        '-classpath', str(STDLIB), '-d', str(target / 'classes'),
                        *map(str, target.glob('*.kt'))], check=True, timeout=90)
        result = subprocess.run([JAVA, '-cp', os.pathsep.join([str(target / 'classes'), str(STDLIB)]),
                                 't.mma.ui.miuix.TestKt'], check=True, timeout=20,
                                capture_output=True, encoding='utf-8')
        print(result.stdout, end='')
        (REPORT / 'test.log').write_text(result.stdout + result.stderr, encoding='utf-8')
    assert SOURCE.read_bytes() == before, 'Production source changed while geometry suite ran; rerun after freeze'
    evidence = {
        'production_source': str(SOURCE.relative_to(ROOT)),
        'production_sha256': hashlib.sha256(before).hexdigest(),
        'production_unchanged_during_run': True,
        'helpers_executed_verbatim': ['DrawScope.drawPlaybackGlyph', 'clampedPosition', 'DrawScope.drawTimeline', 'timeSlotHeightPx', 'time'],
        'helpers_sha256': [hashlib.sha256(block.encode()).hexdigest() for block in helpers],
        'layout_guard': 'full-width track is a sibling after the entire button/time Row; narrow wrapped labels each reserve fixed duration-only TextMeasurer height at actual maxWidth, independent of position',
        'height_reservation_cases': 'all 5 minute-digit shapes and all 35792 minute values; arbitrary non-monotonic injected height oracle; changing/clamped positions preserve fixed slot heights',
        'layout_source_sha256': hashlib.sha256((controls + labels).encode()).hexdigest(),
        'timeline_cases': 4752,
        'negative_mutations_rejected': 9,
        'boundary': 'JVM recording DrawScope/Path doubles and source-layout guards, not Android rendering/font measurement/device testing; real Compose APIs compile in check_voice_panel_ui_sdk.py',
        'gradle_invoked': False,
        'device_pass_claimed': False,
    }
    (REPORT / 'result.json').write_text(json.dumps(evidence, indent=2), encoding='utf-8')
    print('PASS source-layout guard: full-width timeline independent of time labels; actual TextMeasurer API + monospace fixed-width/fixed-height slots depend only on duration and constraints; narrow/large-font fallback wraps within reserved height; 5 layout mutations rejected')
    print('Evidence: ' + str(REPORT))


if __name__ == '__main__':
    main()
