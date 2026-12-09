"""Execute verbatim production Canvas geometry and inline width allocation.

JVM DrawScope/Path doubles record production drawing calls, not Android pixels.
The real pure allocation helper runs with injected slot-width fixtures, including
large font-scale dimensions; these fixtures do not measure or render fonts.
Source guards check current Text -> weighted Canvas -> duration Text in one Row,
duration-only actual TextMeasurer slot sizing, and a finite scroll-content width
that reserves at least 48dp of track plus fixed 24dp padding on narrow screens.
Real Android/Compose/Miuix and TextMeasurer APIs compile separately in
check_voice_panel_ui_sdk.py. This suite makes no device/phone-pass claim.
"""
import argparse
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
    call = 'PlaybackTimeline(position, duration, ready, blue, secondary, Modifier.weight(1f)) { seek(it) }'
    assert call in header
    assert header.index('Spacer(Modifier.width(8.dp))') < header.index(call)
    assert '"Ⅱ"' not in header and '"▶"' not in header and 'Text(' not in header
    assert controls.count('Canvas(') == 1  # Only the glyph; the track stays inside PlaybackTimeline.
    assert 'PlaybackTimes' not in source and 'timeSlotHeightPx' not in source
    labels = production_block(source, '@Composable private fun PlaybackTimeline(')
    assert 'rememberTextMeasurer()' in labels and 'FontFamily.Monospace' in labels
    assert 'TextStyle(fontSize = 12.sp, lineHeight = 16.sp,' in labels
    assert 'fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Normal)' in labels
    reservation = production_block(labels, 'val slotWidthPx = remember(')
    assert 'remember(durationText, timeStyle, textMeasurer)' in reservation
    assert 'position' not in reservation and 'remember(position' not in labels
    assert 'textMeasurer.measure(durationText, style = timeStyle, softWrap = false, maxLines = 1).size.width' in reservation
    assert 'textMeasurer.measure("0:00.0", style = timeStyle, softWrap = false, maxLines = 1).size.width' in reservation
    assert 'val slotWidth = with(density) { slotWidthPx.toDp() }' in labels
    assert 'val positionText = time(clampedPosition(position, duration))' in labels
    allocation = production_block(labels, 'val rowWidth = with(density) {')
    assert 'inlineTimelineWidthPx(constraints.maxWidth, slotWidthPx, 48.dp.roundToPx(), 12.dp.roundToPx()).toDp()' in allocation
    assert 'position' not in allocation
    inline = production_block(labels, 'Row(Modifier.horizontalScroll(rememberScrollState()).width(rowWidth),')
    assert 'verticalAlignment = Alignment.CenterVertically' in inline
    assert inline.count('Text(') == 2 and inline.count('Canvas(') == 1
    assert inline.count('modifier = Modifier.width(slotWidth)') == 2
    assert inline.count('maxLines = 1, softWrap = false') == 2
    canvas = 'Canvas(Modifier.weight(1f).height(40.dp).padding(horizontal = 12.dp)'
    assert inline.index('Text(positionText,') < inline.index(canvas) < inline.index('Text(durationText,')
    track = inline[inline.index(canvas):inline.index('Text(durationText,')]
    assert 'drawTimeline(clampedPosition(position, duration), duration, blue)' in track
    assert track.count('.pointerInput(ready, duration)') == 2
    assert 'detectTapGestures { if (ready) seek(it.x / size.width.coerceAtLeast(1)) }' in track
    assert 'if (ready) { change.consume(); seek(change.position.x / size.width.coerceAtLeast(1)) }' in track
    assert 'val seek by rememberUpdatedState(onSeek)' in labels
    assert 'Column(' not in labels and 'softWrap = true' not in labels
    helper = production_block(source, 'private fun inlineTimelineWidthPx(')
    assert 'return maxOf(availableWidthPx, slotWidthPx * 2 + minTrackWidthPx + trackPaddingPx * 2)' in helper
    assert 'position' not in helper and 'duration' not in helper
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
    fun inlineWidth(available: Int, slot: Int, minimumTrack: Int, padding: Int) =
        inlineTimelineWidthPx(available, slot, minimumTrack, padding)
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
private fun verifyInlineTimeline(allocate: (Int, Int, Int, Int) -> Int): Int {
    val positions = listOf(Int.MIN_VALUE, -1, 0, 1, 59900, 60000, 599900, 600000,
        5999900, 6000000, 59999900, 60000000, 599999900, 600000000, Int.MAX_VALUE - 100, Int.MAX_VALUE)
    val crossings = listOf(59900, 60000, 599900, 600000, 5999900, 6000000,
        59999900, 60000000, 599999900, 600000000, Int.MAX_VALUE)
    check(crossings.map(ProductionGeometry::clock) == listOf("0:59.9", "1:00.0", "9:59.9", "10:00.0",
        "99:59.9", "100:00.0", "999:59.9", "1000:00.0", "9999:59.9", "10000:00.0", "35791:23.6"))
    var cases = 0
    for (density in listOf(.75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)) {
        for (fontScale in listOf(.85f, 1f, 1.3f, 2f, 3.2f)) {
            for (duration in listOf(-1, 0, 1, 59900, 60000, 599900, 600000, 5999900, 6000000, Int.MAX_VALUE)) {
                // Injected width dimensions only, NOT real TextMeasurer/font rendering.
                val cell = kotlin.math.ceil(8f * density * fontScale).toInt()
                val slot = maxOf(ProductionGeometry.clock(duration).length, "0:00.0".length) * cell
                val padding = kotlin.math.round(12f * density).toInt()
                val minimumTrack = kotlin.math.round(48f * density).toInt()
                val minimumRow = 2 * slot + 2 * padding + minimumTrack
                val widths = listOf(0, 1, (48 * density).toInt(), (120 * density).toInt(),
                    (240 * density).toInt(), (440 * density).toInt(), minimumRow - 1, minimumRow, minimumRow + 1)
                for (available in widths) {
                    val row = allocate(available, slot, minimumTrack, padding)
                    check(row == maxOf(available, minimumRow))
                    val trackStart = slot + padding
                    val trackWidth = row - 2 * slot - 2 * padding
                    check(trackStart >= 0 && trackWidth >= minimumTrack && trackWidth > 0)
                    check(trackStart + trackWidth + padding + slot == row)
                    check((row > available) == (available < minimumRow))
                    for (position in positions) {
                        val displayed = ProductionGeometry.clock(ProductionGeometry.clamp(position, duration))
                        check(displayed.length * cell <= slot)
                        val updatedRow = allocate(available, slot, minimumTrack, padding)
                        check(updatedRow == row) { "position changed row width" }
                        check(slot + padding == trackStart && updatedRow - 2 * slot - 2 * padding == trackWidth) {
                            "position changed track start/width"
                        }
                        val scope = DrawScope(Size(trackWidth.toFloat(), 40f * density), density)
                        ProductionGeometry.timeline(scope, position, duration)
                        near(scope.lines[0].start.x + trackStart, trackStart.toFloat())
                        near(scope.lines[0].end.x + trackStart, (trackStart + trackWidth).toFloat())
                        cases++
                    }
                }
            }
        }
    }
    // Every possible minute value formats within the Int.MAX_VALUE duration slot.
    val maximumLength = ProductionGeometry.clock(Int.MAX_VALUE).length
    for (minutes in 0..(Int.MAX_VALUE / 60000)) {
        check(ProductionGeometry.clock(minutes * 60000).length <= maximumLength)
    }
    return cases
}
fun main() {
    verifyGlyph(ProductionGeometry::glyph)
    val inlineCases = verifyInlineTimeline(ProductionGeometry::inlineWidth)
    verifyTimeline(ProductionGeometry::timeline, ProductionGeometry::clamp)
    check(ProductionGeometry.clock(Int.MAX_VALUE) == "35791:23.6")
    check(ProductionGeometry.clock(-1) == "0:00.0")
    check(runCatching { verifyGlyph(MutantTriangle::glyph) }.isFailure)
    check(runCatching { verifyGlyph(MutantBars::glyph) }.isFailure)
    check(runCatching { verifyTimeline(MutantTrack::timeline, MutantTrack::clamp) }.isFailure)
    check(runCatching { verifyTimeline(MutantClamp::timeline, MutantClamp::clamp) }.isFailure)
    check(runCatching { verifyInlineTimeline(MutantMinimumTrack::inlineWidth) }.isFailure)
    println("PASS verbatim production Canvas: centered filled triangle centroid; symmetric pause bars; 7 densities; no glyph/font dependency")
    println("PASS verbatim production timeline: fixed track start/width across 11 durations x 12 positions x 6 densities x 6 widths (4752 cases), including zero/narrow width, negative/overshoot position and Int.MAX_VALUE")
    println("PASS verbatim inline width allocation: $inlineCases cases; 7 densities x 5 injected font-scale dimensions (max 3.2) x 10 durations x 9 widths x 16 positions; fixed start/width at 0:59.9 -> 1:00.0 -> 9:59.9 -> 10:00.0 and all Int.MAX_VALUE minute-digit crossings; minimum 48dp track remains positive; all 35792 minute values fit reserved slot length")
    println("PASS negative mutations: off-center triangle, asymmetric pause bars, shortened track, unclamped position and missing minimum track rejected")
}
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--report-dir', type=Path, default=REPORT)
    report = parser.parse_args().report_dir.resolve()
    before = SOURCE.read_bytes()
    source = before.decode('utf-8')
    controls, labels = verify_layout(source)
    for original, mutated in (
        ('Canvas(Modifier.weight(1f).height(40.dp)', 'Canvas(Modifier.fillMaxWidth().height(40.dp)'),
        ('role = Role.Button', 'role = Role.Image'),
        ('time(clampedPosition(position, duration))', 'time(position)'),
        ('modifier = Modifier.width(slotWidth)', 'modifier = Modifier.width(slotWidth + 1.dp)'),
        ('remember(durationText, timeStyle, textMeasurer)', 'remember(position, timeStyle, textMeasurer)'),
        ('horizontalScroll(rememberScrollState()).width(rowWidth)', 'horizontalScroll(rememberScrollState()).fillMaxWidth()'),
        ('48.dp.roundToPx()', '0.dp.roundToPx()'),
        ('seek(it.x / size.width.coerceAtLeast(1))', 'seek(it.x / constraints.maxWidth.coerceAtLeast(1))'),
        ('Text(positionText,', 'Text(durationText,'),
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
        'private fun inlineTimelineWidthPx(',
    )]
    helpers.append(source[source.index('private fun time(ms: Int)'):source.index('private fun seconds(ms: Int)')].strip())
    objects = [('ProductionGeometry', helpers)]
    for name, old, new in (
        ('MutantTriangle', '.78f', '.80f'),
        ('MutantBars', '.56f', '.59f'),
        ('MutantTrack', 'Offset(size.width, y)', 'Offset(size.width * .9f, y)'),
        ('MutantClamp', 'position.coerceIn(0, duration.coerceAtLeast(0))', 'position.coerceAtLeast(0)'),
        ('MutantMinimumTrack', '+ minTrackWidthPx', '+ 0'),
    ):
        assert any(old in block for block in helpers)
        objects.append((name, [block.replace(old, new) for block in helpers]))
    report.mkdir(parents=True, exist_ok=True)
    (report / 'verbatim-production-helpers.kt').write_text(IMPORTS + geometry_object('ProductionGeometry', helpers), encoding='utf-8')
    with tempfile.TemporaryDirectory(prefix='.voice-geometry-test-', dir=ROOT) as temporary:
        target = Path(temporary)
        (target / 'classes').mkdir()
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
        (report / 'test.log').write_text(result.stdout + result.stderr, encoding='utf-8')
    assert SOURCE.read_bytes() == before, 'Production source changed while geometry suite ran; rerun after freeze'
    evidence = {
        'production_source': str(SOURCE.relative_to(ROOT)),
        'production_sha256': hashlib.sha256(before).hexdigest(),
        'production_unchanged_during_run': True,
        'helpers_executed_verbatim': ['DrawScope.drawPlaybackGlyph', 'clampedPosition', 'DrawScope.drawTimeline', 'inlineTimelineWidthPx', 'time'],
        'helpers_sha256': [hashlib.sha256(block.encode()).hexdigest() for block in helpers],
        'layout_guard': 'one Row contains current Text -> weighted Canvas -> duration Text; two fixed actual TextMeasurer/monospace slot widths remember durationText/style/measurer only; finite scroll-content width reserves 48dp minimum track + fixed 24dp padding',
        'inline_allocation_cases': 50400,
        'inline_allocation_fixtures': '7 densities x 5 injected font-scale dimensions (0.85/1/1.3/2/3.2) x 10 durations x 9 viewport/boundary widths x 16 changing/clamped positions; width fixtures are not actual font measurements',
        'position_boundaries': '0:59.9 -> 1:00.0 -> 9:59.9 -> 10:00.0; 99/100, 999/1000, 9999/10000 minutes; Int.MAX_VALUE; all 35792 minute values fit maximum formatted slot length',
        'layout_source_sha256': hashlib.sha256((controls + labels).encode()).hexdigest(),
        'timeline_cases': 4752,
        'negative_mutations_rejected': 14,
        'boundary': 'JVM recording DrawScope/Path doubles and source-layout guards, not Android rendering/font measurement/device testing; real Compose APIs compile in check_voice_panel_ui_sdk.py',
        'gradle_invoked': False,
        'device_pass_claimed': False,
    }
    (report / 'result.json').write_text(json.dumps(evidence, indent=2), encoding='utf-8')
    print('PASS source-layout guard: inline current/track/duration order; actual TextMeasurer + monospace fixed single-line slots have no position measurement key; Canvas-relative click/drag coordinates; finite horizontalScroll width preserves positive minimum track on narrow/large-font cases; 9 layout mutations rejected')
    print('Evidence: ' + str(report))


if __name__ == '__main__':
    main()
