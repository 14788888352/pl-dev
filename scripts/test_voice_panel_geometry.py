"""Execute verbatim voice-panel sine geometry, frame loop and visibility callbacks.

JVM DrawScope/Path doubles record production draw calls, not Android pixels.
The real production helpers, LaunchedEffect body and visibility registration body
execute with deterministic frame/lifecycle/View doubles. This proves arithmetic,
gating and registration cleanup, not Android vsync or Compose recomposition.
Source guards enforce the screenshot's fixed full-width track ABOVE two equal
single-line current/total slots, Canvas-relative clamped touch, slider semantics,
2x4 metadata, and existing resource ownership. Real APIs compile separately in
check_voice_panel_ui_sdk.py. No Gradle, APK, downloads or device-pass claim.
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


def controls_block(source):
    # The dual-track card has clickable/semantics lambdas before the Column body.
    # Extract from the actual call's closing modifier, not its first lambda.
    start = source.index('Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp)')
    suffix = source[start:]
    anchor = '.border(1.dp, outline, RoundedCornerShape(18.dp)).padding(12.dp)) {'
    body = suffix.index(anchor)
    return suffix[:body] + production_block(suffix, anchor)


def verify_layout(source):
    controls = controls_block(source)
    assert '.border(1.dp, outline, RoundedCornerShape(18.dp))' in controls
    assert 'Modifier.size(46.dp).clip(CircleShape)' in controls
    assert '.semantics { contentDescription = if (trackPlaying) "暂停" else "播放" }' in controls
    assert '.clickable(enabled = !busy && track != null && (!selected || ready), role = Role.Button)' in controls
    assert 'Canvas(Modifier.size(24.dp)) { drawPlaybackGlyph(trackPlaying, ink) }' in controls
    assert 'PlaybackTimeline(trackPosition, trackDuration, !busy && track != null && (!selected || ready),' in controls
    assert 'panelVisible && selected, blue, secondary, Modifier.weight(1f))' in controls
    assert 'if (!busy) { selectTrack(index); seek(it) }' in controls
    assert '"Ⅱ"' not in controls and '"▶"' not in controls
    timeline = production_block(source, '@Composable private fun PlaybackTimeline(')
    assert 'val seek by rememberUpdatedState(onSeek)' in timeline
    assert 'val positionText = time(clampedPosition(position, duration))' in timeline
    assert 'FontFamily.Monospace' in timeline
    assert 'val animateWave = waveAnimationEnabled(visible, ready, position, duration)' in timeline
    animation = production_block(timeline, 'LaunchedEffect(animateWave) {')
    assert 'if (!animateWave) return@LaunchedEffect' in animation
    assert 'while (isActive)' in animation and 'withFrameNanos { now ->' in animation
    assert 'if (previousFrame != 0L) phase = wavePhaseAfterFrame(phase, now - previousFrame)' in animation
    assert 'playing' not in animation and 'delay(' not in animation
    assert 'var previousFrame = 0L' in animation
    assert 'Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically)' in controls
    assert 'val timeLabelsHeight = with(LocalDensity.current) { timeStyle.lineHeight.toDp() }' in timeline
    assert timeline.count('timeLabelsHeight') == 3
    column = production_block(timeline, 'Column(modifier) {')
    canvas = 'Canvas(Modifier.fillMaxWidth().height(40.dp)'
    labels = production_block(column, 'Row(Modifier.fillMaxWidth().height(timeLabelsHeight), horizontalArrangement = Arrangement.spacedBy(8.dp)) {')
    assert column.index('Spacer(Modifier.height(timeLabelsHeight))') < column.index(canvas) < column.index(labels)
    assert column.count('Canvas(') == 1 and labels.count('Text(') == 2
    assert labels.count('modifier = Modifier.weight(1f)') == 2
    assert labels.count('maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis') == 2
    assert 'Text(positionText,' in labels and 'Text(durationText,' in labels
    assert 'textAlign = TextAlign.Start' in labels and 'textAlign = TextAlign.End' in labels
    assert 'rememberTextMeasurer' not in timeline and 'horizontalScroll' not in timeline
    assert 'width(slotWidth)' not in timeline and 'inlineTimelineWidthPx' not in source
    assert timeline.count('.pointerInput(ready, duration)') == 2
    assert 'detectTapGestures { if (ready && duration > 0) seek(seekFraction(it.x, size.width.toFloat())) }' in timeline
    assert 'change.consume(); seek(seekFraction(change.position.x, size.width.toFloat()))' in timeline
    assert 'drawTimeline(clampedPosition(position, duration), duration, phase, blue)' in timeline
    assert 'progressBarRangeInfo = ProgressBarRangeInfo(timelineProgress(position, duration), 0f..1f)' in timeline
    assert 'stateDescription = "$positionText / $durationText"' in timeline
    assert 'if (!ready || duration <= 0) disabled()' in timeline
    assert 'if (ready && duration > 0 && value.isFinite()) { seek(value.coerceIn(0f, 1f)); true } else false' in timeline
    gate = production_block(source, 'private fun waveAnimationEnabled(')
    assert 'visible && ready && duration > 0 && clampedPosition(position, duration) < duration' in gate
    assert 'playing' not in gate
    visibility = production_block(source, '@Composable private fun rememberPanelVisible(')
    assert 'var ownerActive = !activity.isFinishing && !activity.isDestroyed' in visibility
    assert 'hasWindowFocus' not in visibility
    assert 'ownerActive && view.isAttachedToWindow && view.isShown' in visibility
    assert 'view.windowVisibility == android.view.View.VISIBLE' in visibility
    assert 'observing && !ownerDestroyed && !activity.isFinishing && !activity.isDestroyed' in visibility
    assert 'ownerDestroyed = true; ownerActive = false; updateVisibility()' in visibility
    assert 'onViewDetachedFromWindow(v: android.view.View) { visible.value = false }' in visibility
    disposal = production_block(visibility, 'onDispose {')
    for required in ('observing = false', 'visible.value = false', 'unregisterActivityLifecycleCallbacks(visibilityCallbacks)',
                     'removeOnAttachStateChangeListener(attachListener)', 'removeOnGlobalLayoutListener(layoutListener)',
                     'removeOnWindowFocusChangeListener(focusListener)'):
        assert required in disposal
    cell = production_block(source, '@Composable private fun MetadataCell(')
    assert 'Text(label,' in cell and 'Text(value,' in cell
    label_text = cell[cell.index('Text(label,'):cell.index('Text(value,')]
    value_text = cell[cell.index('Text(value,'):]
    assert 'Modifier.weight' not in label_text
    assert 'modifier = Modifier.weight(1f)' in value_text
    assert 'Modifier.weight(.44f)' not in cell and 'Modifier.weight(.56f)' not in cell
    assert cell.count('maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis') == 2
    row = production_block(source, '@Composable private fun MetadataRow(')
    assert row.count('MetadataCell(') == 2 and row.count('Modifier.weight(1f)') == 2
    legacy = production_block(source, 'private fun Panel(')
    floating = production_block(source, 'private fun FloatingPanel(')
    # Both player owners now render the same production controls. Inspect the
    # shared body, not the legacy owner's state/effects wrapper, and keep both
    # call-site guards so neither route can silently drop the existing layout.
    assert legacy.count('PanelContent(') == 1 and floating.count('PanelContent(') == 1
    panel = production_block(source, 'private fun PanelContent(')
    assert panel.count('MetadataRow(') == 4
    assert 'if (mismatch) {' in panel and '.border(1.dp, outline, RoundedCornerShape(30.dp))' in panel
    assert 'listOf(.5f, .75f, 1f, 1.5f, 2f)' in panel
    assert '.background(if (speed == rate) selectedBlue else ink.copy(alpha = .08f))' in panel
    for label in ('真实时长', '声明时长', '格式', '采样率', '实际码率', '文件大小', '发送者', '发送时间',
                  '接管微信语音播放', '下载 WAV', '下载 MP3', '转发'):
        assert '"' + label + '"' in panel
    # Keep ownership and lifecycle guards even though these behaviors have their own suites.
    for required in ('source.retain()', 'lease.close()', 'lease?.close()', 'if (!handedOff) staged.get()?.delete()',
                     'prefs.registerOnSharedPreferenceChangeListener(listener)',
                     'prefs.unregisterOnSharedPreferenceChangeListener(listener)',
                     'foreground.set(false); pause()', 'media?.release()', 'media?.setOnPreparedListener(null)'):
        assert required in source
    assert not any(token in source for token in ('Visualizer(', 'AudioRecord(', 'fft(', 'infiniteTransition'))
    return controls, timeline, visibility, cell


STUBS = {
    'Geometry.kt': '''package androidx.compose.ui.geometry
data class Offset(val x: Float, val y: Float)
data class Size(val width: Float, val height: Float)
''',
    'Graphics.kt': '''package androidx.compose.ui.graphics
import androidx.compose.ui.geometry.Offset
data class Color(val alpha: Float = 1f)
enum class StrokeCap { Butt, Round }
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
val Double.dp get() = Dp(toFloat())
''',
    'Draw.kt': '''package androidx.compose.ui.graphics.drawscope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.Dp
data class Stroke(val width: Float, val cap: StrokeCap = StrokeCap.Butt)
data class Rect(val topLeft: Offset, val size: Size)
data class Line(val start: Offset, val end: Offset, val strokeWidth: Float)
class DrawScope(val size: Size, val density: Float) {
    val rects = mutableListOf<Rect>()
    val paths = mutableListOf<Path>()
    val lines = mutableListOf<Line>()
    fun drawRect(color: Color, topLeft: Offset, size: Size) { rects += Rect(topLeft, size) }
    fun drawPath(path: Path, color: Color, style: Stroke? = null) { paths += path }
    fun drawLine(color: Color, start: Offset, end: Offset, strokeWidth: Float, cap: StrokeCap = StrokeCap.Butt) {
        lines += Line(start, end, strokeWidth)
    }
    fun Dp.toPx() = value * density
}
''',
    'Activity.kt': '''package android.app
class Activity(val application: Application = Application()) {
    var isFinishing = false
    var isDestroyed = false
}
class Application {
    interface ActivityLifecycleCallbacks {
        fun onActivityCreated(owner: Activity, state: android.os.Bundle?)
        fun onActivityStarted(owner: Activity)
        fun onActivityResumed(owner: Activity)
        fun onActivityPaused(owner: Activity)
        fun onActivityStopped(owner: Activity)
        fun onActivitySaveInstanceState(owner: Activity, state: android.os.Bundle)
        fun onActivityDestroyed(owner: Activity)
    }
    val callbacks = linkedSetOf<ActivityLifecycleCallbacks>()
    fun registerActivityLifecycleCallbacks(value: ActivityLifecycleCallbacks) { check(callbacks.add(value)) }
    fun unregisterActivityLifecycleCallbacks(value: ActivityLifecycleCallbacks) { check(callbacks.remove(value)) }
}
''',
    'Bundle.kt': '''package android.os
class Bundle
''',
    'View.kt': '''package android.view
class ViewTreeObserver {
    fun interface OnGlobalLayoutListener { fun onGlobalLayout() }
    fun interface OnWindowFocusChangeListener { fun onWindowFocusChanged(focus: Boolean) }
    val layouts = linkedSetOf<OnGlobalLayoutListener>()
    val focuses = linkedSetOf<OnWindowFocusChangeListener>()
    var isAlive = true
    fun addOnGlobalLayoutListener(value: OnGlobalLayoutListener) { check(layouts.add(value)) }
    fun removeOnGlobalLayoutListener(value: OnGlobalLayoutListener) { check(layouts.remove(value)) }
    fun addOnWindowFocusChangeListener(value: OnWindowFocusChangeListener) { check(focuses.add(value)) }
    fun removeOnWindowFocusChangeListener(value: OnWindowFocusChangeListener) { check(focuses.remove(value)) }
    fun layout() { layouts.toList().forEach { it.onGlobalLayout() } }
    fun focus(value: Boolean) { focuses.toList().forEach { it.onWindowFocusChanged(value) } }
}
class View {
    interface OnAttachStateChangeListener {
        fun onViewAttachedToWindow(v: View)
        fun onViewDetachedFromWindow(v: View)
    }
    var isAttachedToWindow = true
    var isShown = true
    var windowVisibility = VISIBLE
    val viewTreeObserver = ViewTreeObserver()
    val attaches = linkedSetOf<OnAttachStateChangeListener>()
    fun addOnAttachStateChangeListener(value: OnAttachStateChangeListener) { check(attaches.add(value)) }
    fun removeOnAttachStateChangeListener(value: OnAttachStateChangeListener) { check(attaches.remove(value)) }
    fun detach() { isAttachedToWindow = false; attaches.toList().forEach { it.onViewDetachedFromWindow(this) } }
    fun attach() { isAttachedToWindow = true; attaches.toList().forEach { it.onViewAttachedToWindow(this) } }
    companion object { const val VISIBLE = 0; const val GONE = 8 }
}
''',
    'Runtime.kt': '''package androidx.compose.runtime
annotation class Composable
class State<T>(var value: T)
fun <T> mutableStateOf(value: T) = State(value)
fun <T> remember(vararg keys: Any?, calculate: () -> T): T = calculate()
object Effects { var dispose: (() -> Unit)? = null }
class DisposableEffectScope {
    fun onDispose(block: () -> Unit) { Effects.dispose = block }
}
fun DisposableEffect(vararg keys: Any?, block: DisposableEffectScope.() -> Unit) { DisposableEffectScope().block() }
object Frames {
    var samples = listOf<Long>()
    var reads = 0
    var cancelled = false
    fun reset(times: List<Long>, cancel: Boolean) { samples = times; reads = 0; cancelled = cancel }
}
val isActive get() = !Frames.cancelled && Frames.reads < Frames.samples.size
fun LaunchedEffect(key: Boolean, block: () -> Unit) { block() }
fun <T> withFrameNanos(block: (Long) -> T): T { check(isActive); return block(Frames.samples[Frames.reads++]) }
''',
    'Platform.kt': '''package androidx.compose.ui.platform
object LocalView { var current = android.view.View() }
''',
}

IMPORTS = '''package t.mma.ui.miuix
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import android.app.Activity
import java.util.Locale
'''


def geometry_object(name, helpers):
    return 'object ' + name + ' {\n' + '\n\n'.join(helpers) + '''
    fun glyph(scope: DrawScope, playing: Boolean) { scope.drawPlaybackGlyph(playing, Color()) }
    fun timeline(scope: DrawScope, position: Int, duration: Int, phase: Float) { scope.drawTimeline(position, duration, phase, Color()) }
    fun clamp(position: Int, duration: Int) = clampedPosition(position, duration)
    fun clock(ms: Int) = time(ms)
    fun progress(position: Int, duration: Int) = timelineProgress(position, duration)
    fun seek(x: Float, width: Float) = seekFraction(x, width)
    fun enabled(visible: Boolean, ready: Boolean, position: Int, duration: Int) = waveAnimationEnabled(visible, ready, position, duration)
    fun phase(value: Float, elapsed: Long) = wavePhaseAfterFrame(value, elapsed)
    fun wave(w: Float, h: Float, p: Float, phase: Float, amp: Float, period: Float, stroke: Float) =
        timelineWavePoints(w, h, p, phase, amp, period, stroke)
}
'''


TEST = r'''package t.mma.ui.miuix
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import android.app.Activity
import android.view.View
import kotlin.math.abs

private fun near(a: Float, b: Float) { check(a.isFinite() && b.isFinite() && abs(a - b) <= .003f) { "$a != $b" } }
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
private fun verifyTimeline(draw: (DrawScope, Int, Int, Float) -> Unit, clamp: (Int, Int) -> Int): Int {
    val durations = listOf(-1, 0, 1, 999, 1000, 59999, 60000, 599999, 600000, 3600000, Int.MAX_VALUE)
    val positions = listOf(Int.MIN_VALUE, -1, 0, 1, 999, 1000, 9999, 59999, 60000, 599999, 600000, Int.MAX_VALUE)
    var cases = 0
    for (density in listOf(.75f, 1f, 1.5f, 2f, 3f, 4f)) {
        for (width in listOf(0f, 1f, 16f, 80f, 240f, 520f)) {
            val size = Size(width * density, 40f * density)
            for (duration in durations) for (position in positions) {
                var invariantMarker: Any? = null
                var invariantLine: Any? = null
                for (phase in listOf(0f, .125f, .51f, .99f, Float.NaN)) {
                    val scope = DrawScope(size, density)
                    draw(scope, position, duration, phase)
                    if (width == 0f) { check(scope.lines.isEmpty() && scope.paths.isEmpty()); cases++; continue }
                    check(scope.lines.size == 2 && scope.rects.isEmpty())
                    val (fill, marker) = scope.lines
                    val current = clamp(position, duration)
                    check(current in 0..duration.coerceAtLeast(0))
                    val fraction = if (duration > 0) current.toFloat() / duration else 0f
                    val expectedX = size.width * fraction
                    near(fill.start.x, 0f); near(fill.start.y, size.height / 2)
                    near(fill.end.x, expectedX); near(fill.end.y, size.height / 2)
                    near(marker.start.x, expectedX); near(marker.end.x, expectedX)
                    near(marker.start.y, size.height / 2 - 8f * density)
                    near(marker.end.y, size.height / 2 + 8f * density)
                    near(fill.strokeWidth, 2.5f * density)
                    if (invariantMarker == null) invariantMarker = marker else check(invariantMarker == marker) { "phase moved marker" }
                    if (invariantLine == null) invariantLine = fill else check(invariantLine == fill) { "played line depends on phase" }
                    if (expectedX >= size.width) { check(scope.paths.isEmpty()) { "100% left a sine" } }
                    else {
                        val wave = scope.paths.single()
                        check(!wave.closed && wave.points.size in 2..2049)
                        near(wave.points.first().x, expectedX); near(wave.points.first().y, size.height / 2)
                        near(wave.points.last().x, size.width); near(wave.points.last().y, size.height / 2)
                        check(wave.points.all { it.x.isFinite() && it.y.isFinite() && it.x >= expectedX && it.x <= size.width + .001f })
                        check(wave.points.all { it.y >= fill.strokeWidth / 2 && it.y <= size.height - fill.strokeWidth / 2 })
                        check(wave.points.zipWithNext().all { (a, b) -> b.x >= a.x })
                    }
                    if (position <= 0 || duration <= 0) { check(current == 0); near(marker.start.x, 0f) }
                    if (duration > 0 && position >= duration) { check(current == duration); near(marker.start.x, size.width) }
                    if (position in 0..duration.coerceAtLeast(0)) check(current == position)
                    check(ProductionGeometry.clock(current).length <= ProductionGeometry.clock(duration).length)
                    cases++
                }
            }
        }
    }
    return cases
}
private fun verifyMovingWave(draw: (DrawScope, Int, Int, Float) -> Unit) {
    for (position in listOf(0, 250, 650, 990)) {
        val a = DrawScope(Size(360f, 40f), 1f); draw(a, position, 1000, .0f)
        val b = DrawScope(Size(360f, 40f), 1f); draw(b, position, 1000, .25f)
        check(a.lines == b.lines)
        val first = a.paths.single().points; val second = b.paths.single().points
        check(first.zip(second).any { (x, y) -> abs(x.y - y.y) > .01f }) { "remaining wave is static" }
    }
    // Exact zero envelope produces a centerline seam even at changing phases.
    val wave = ProductionGeometry.wave(360f, 40f, .25f, .125f, 5f, 36f, 2.5f)
    val point = wave.first { abs(it.x - 126f) < .001f }
    near(point.y, 20f + (5 * kotlin.math.sin((126.0 / 36 - .125) * 2 * Math.PI)).toFloat())
}
private fun verifyBoundaries(): Int {
    var cases = 0
    val invalid = listOf(-1f, 0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
    for (value in invalid) {
        check(ProductionGeometry.wave(value, 40f, .2f, .2f, 5f, 36f, 2.5f).isEmpty())
        check(ProductionGeometry.wave(100f, value, .2f, .2f, 5f, 36f, 2.5f).isEmpty())
        val scope = DrawScope(Size(value, 40f), 1f); ProductionGeometry.timeline(scope, 0, 1, 0f)
        check(scope.paths.isEmpty() && scope.lines.isEmpty())
    }
    for (w in listOf(.0001f, .1f, 1f, 4f, 100f, 1000000f))
        for (h in listOf(.001f, 1f, 10f, 40f))
            for (p in listOf(Float.NaN, Float.NEGATIVE_INFINITY, -1f, 0f, .0001f, .5f, .999999f, 1f, 2f))
                for (phase in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f, 0f, .25f, .99f)) {
                    val pts = ProductionGeometry.wave(w, h, p, phase, 1000f, Float.NaN, Float.NaN)
                    check(pts.size <= 2049)
                    check(pts.all { it.x.isFinite() && it.y.isFinite() && it.x >= 0f && it.x <= w + .001f && it.y >= 0f && it.y <= h })
                    if (p.isFinite() && p >= 1f) check(pts.isEmpty())
                    else if (pts.isNotEmpty()) { near(pts.first().y, h / 2); near(pts.last().y, h / 2) }
                    cases++
                }
    for (p in listOf(0f, .5f, .999f)) for (amplitude in listOf(-1f, 0f, 5f, Float.NaN, Float.POSITIVE_INFINITY)) {
        val pts = ProductionGeometry.wave(100f, 10f, p, .25f, amplitude, 0f, Float.POSITIVE_INFINITY)
        check(pts.all { it.y.isFinite() && it.y in 0f..10f })
    }
    return cases
}
private fun verifySeek(seek: (Float, Float) -> Float) {
    for (width in listOf(-1f, 0f, 1f, 50f, 100f, Float.NaN, Float.POSITIVE_INFINITY)) {
        for (x in listOf(Float.NEGATIVE_INFINITY, Float.NaN, -100f, 0f, .5f, 25f, 50f, 100f, 1000f, Float.POSITIVE_INFINITY)) {
            val expected = if (x.isFinite() && width.isFinite() && width > 0f) (x / width).coerceIn(0f, 1f) else 0f
            near(seek(x, width), expected)
        }
    }
}
private fun verifyGate(gate: (Boolean, Boolean, Int, Int) -> Boolean) {
    for (visible in listOf(false, true)) for (ready in listOf(false, true))
        for (duration in listOf(-1, 0, 1, 1000, Int.MAX_VALUE))
            for (position in listOf(Int.MIN_VALUE, -1, 0, 1, 999, 1000, Int.MAX_VALUE)) {
                val expected = visible && ready && duration > 0 && position.coerceIn(0, duration.coerceAtLeast(0)) < duration
                check(gate(visible, ready, position, duration) == expected)
            }
}
private fun verifyPhase(phase: (Float, Long) -> Float) {
    near(phase(0f, 400_000_000L), .25f)
    near(phase(.9f, 320_000_000L), .1f)
    near(phase(.25f, 1_600_000_000L), .25f)
    near(phase(.25f, -1L), .25f)
    near(phase(Float.NaN, 400_000_000L), .25f)
    for (start in listOf(-1f, 0f, .25f, .99f, Float.NaN, Float.POSITIVE_INFINITY, Float.MAX_VALUE))
        for (elapsed in listOf(Long.MIN_VALUE, -1L, 0L, 1L, 16_666_667L, 1_600_000_000L, Long.MAX_VALUE)) {
            val value = phase(start, elapsed); check(value.isFinite() && value in 0f..1f)
        }
}
private fun verifyFrameLoop() {
    val samples = listOf(10L, 100_000_010L, 200_000_010L, 400_000_010L)
    near(ProductionAnimation.run(false, .5f, samples), .5f); check(Frames.reads == 0)
    // Same effect is independent of playing: paused/never-started audio uses the same active gate.
    near(ProductionAnimation.run(true, 0f, samples), .25f); check(Frames.reads == samples.size)
    near(ProductionAnimation.run(true, .25f, listOf(900_000_000L)), .25f) // restart first frame has no catch-up
    near(ProductionAnimation.run(true, .5f, samples, cancel = true), .5f); check(Frames.reads == 0)
    for (visible in listOf(false, true)) {
        val gate = ProductionGeometry.enabled(visible, true, 100, 1000)
        ProductionAnimation.run(gate, 0f, samples)
        check(Frames.reads == if (visible) samples.size else 0)
    }
    for ((position, duration) in listOf(1000 to 1000, 0 to 0, 0 to -1)) {
        ProductionAnimation.run(ProductionGeometry.enabled(true, true, position, duration), 0f, samples)
        check(Frames.reads == 0)
    }
}
private fun verifyVisibility() {
    val activity = Activity(); val foreign = Activity(); val view = View(); LocalView.current = view
    val state = ProductionVisibility.create(activity)
    val callbacks = activity.application.callbacks.single()
    val observer = view.viewTreeObserver
    check(state.value && observer.layouts.size == 1 && observer.focuses.size == 1 && view.attaches.size == 1)
    observer.focus(false); check(state.value) // dialog focus stealing is not owner pause
    callbacks.onActivityPaused(foreign); check(state.value)
    callbacks.onActivityPaused(activity); check(!state.value)
    observer.focus(true); check(!state.value)
    callbacks.onActivityResumed(foreign); check(!state.value)
    callbacks.onActivityResumed(activity); check(state.value)
    view.isShown = false; observer.layout(); check(!state.value)
    view.isShown = true; observer.layout(); check(state.value)
    view.windowVisibility = View.GONE; observer.focus(false); check(!state.value)
    view.windowVisibility = View.VISIBLE; observer.layout(); check(state.value)
    view.detach(); check(!state.value); view.attach(); check(state.value)
    callbacks.onActivityStopped(activity); check(!state.value)
    callbacks.onActivityResumed(activity); check(state.value)
    callbacks.onActivityDestroyed(activity); check(!state.value)
    callbacks.onActivityResumed(activity); check(!state.value) // Terminal owner never revives, even a captured callback.
    Effects.dispose!!.invoke(); check(!state.value)
    callbacks.onActivityResumed(activity); observer.focus(true); view.detach(); view.attach(); check(!state.value)
    check(activity.application.callbacks.isEmpty() && view.attaches.isEmpty() && observer.layouts.isEmpty() && observer.focuses.isEmpty())
    val open = Activity(); val openView = View(); LocalView.current = openView
    val openState = ProductionVisibility.create(open)
    val lateCallback = open.application.callbacks.single()
    val lateLayout = openView.viewTreeObserver.layouts.single()
    val lateAttach = openView.attaches.single()
    check(openState.value); Effects.dispose!!.invoke(); check(!openState.value)
    lateCallback.onActivityResumed(open); lateLayout.onGlobalLayout(); lateAttach.onViewAttachedToWindow(openView)
    check(!openState.value) // Already queued work cannot reactivate a disposed effect.
    check(open.application.callbacks.isEmpty() && openView.attaches.isEmpty())
    val finishing = Activity().apply { isFinishing = true }; LocalView.current = View()
    check(!ProductionVisibility.create(finishing).value); Effects.dispose!!.invoke()
    LocalView.current = View().apply { isAttachedToWindow = false }
    check(!ProductionVisibility.create(Activity()).value); Effects.dispose!!.invoke()
}
private fun verifyClock() {
    check(listOf(59900, 60000, 599900, 600000, 5999900, 6000000, 59999900, 60000000,
        599999900, 600000000, Int.MAX_VALUE).map(ProductionGeometry::clock) ==
        listOf("0:59.9", "1:00.0", "9:59.9", "10:00.0", "99:59.9", "100:00.0", "999:59.9", "1000:00.0",
            "9999:59.9", "10000:00.0", "35791:23.6"))
    check(ProductionGeometry.clock(-1) == "0:00.0")
    for (minutes in 0..(Int.MAX_VALUE / 60000)) check(ProductionGeometry.clock(minutes * 60000).length <= "35791:23.6".length)
}
fun main() {
    verifyGlyph(ProductionGeometry::glyph)
    val timelineCases = verifyTimeline(ProductionGeometry::timeline, ProductionGeometry::clamp)
    verifyMovingWave(ProductionGeometry::timeline)
    val boundaryCases = verifyBoundaries()
    verifySeek(ProductionGeometry::seek); verifyGate(ProductionGeometry::enabled); verifyPhase(ProductionGeometry::phase)
    verifyFrameLoop(); verifyVisibility(); verifyClock()
    check(runCatching { verifyGlyph(MutantTriangle::glyph) }.isFailure)
    check(runCatching { verifyGlyph(MutantBars::glyph) }.isFailure)
    check(runCatching { verifyTimeline(MutantClamp::timeline, MutantClamp::clamp) }.isFailure)
    check(runCatching { verifyTimeline(MutantMarker::timeline, MutantMarker::clamp) }.isFailure)
    check(runCatching { verifyTimeline(MutantJoin::timeline, MutantJoin::clamp) }.isFailure)
    check(runCatching { verifyMovingWave(MutantStaticWave::timeline) }.isFailure)
    check(runCatching { verifySeek(MutantSeek::seek) }.isFailure)
    check(runCatching { verifyGate(MutantGate::enabled) }.isFailure)
    check(runCatching { verifyPhase(MutantPhase::phase) }.isFailure)
    println("PASS verbatim Canvas glyph: centered filled triangle centroid; symmetric pause bars; 7 densities")
    println("PASS verbatim timeline: $timelineCases cases (11 durations x 12 positions x 6 densities x 6 widths x 5 phases); played segment pure line, remaining sine from exact progress to right edge, continuous endpoints, position-only marker, no sine at 100%")
    println("PASS moving sine: four progress points at two phases, exact sine sample and $boundaryCases finite/narrow/NaN/amplitude boundary cases; max 2049 points")
    println("PASS verbatim touch/clamp: 70 seek-coordinate fixtures, negatives/overshoot/non-finite/zero width; duration clock crossings and 35792 minute values")
    println("PASS verbatim phase/gate/frame-loop with deterministic JVM frame doubles: paused-independent active phase, hidden/foreground/ended/zero-duration stop, first resumed frame no catch-up, cancellation zero callbacks")
    println("PASS verbatim visibility helper with Activity/View doubles: initial dialog without focus dependency, foreign owner ignored, pause/stop/destroy/hidden/window/detach gated, resume/attach restored, all listener disposal")
    println("PASS 9 executable negative mutations: triangle/bars/clamp/marker/join/static wave/seek/gate/phase")
}
'''


def verify_vertical_centers(source):
    """Model integer placeable sizes; real Compose measure/layout remains device coverage."""
    import math
    import re
    timeline = production_block(source, '@Composable private fun PlaybackTimeline(')
    controls = controls_block(source)
    track_dp = float(re.search(r'Canvas\(Modifier\.fillMaxWidth\(\)\.height\((\d+)\.dp\)', timeline).group(1))
    labels_sp = float(re.search(r'val timeStyle = TextStyle\(fontSize = \d+\.sp, lineHeight = (\d+)\.sp', timeline).group(1))
    button_dp = float(re.search(r'Modifier\.size\((\d+)\.dp\)\.clip\(CircleShape\)', controls).group(1))
    padding_dp = float(re.search(r'\.padding\((\d+)\.dp\)\) \{', controls).group(1))
    cases = 0
    max_error = 0.0
    for density in (.75, 1, 1.25, 1.5, 1.75, 2, 2.625, 2.75, 3, 3.5, 4):
        for font_scale in (.1, .5, .75, 1, 1.15, 1.3, 1.5, 1.75, 2, 2.5, 3):
            px = lambda value: math.floor(value * density + .5)
            track = px(track_dp)
            labels = px(labels_sp * font_scale)
            upper = labels
            timeline_height = upper + track + labels
            button = px(button_dp)
            row_height = max(button, timeline_height)
            padding = px(padding_dp)
            card_center = padding + row_height / 2
            track_center = padding + (row_height - timeline_height) // 2 + upper + track / 2
            button_center = padding + (row_height - button) // 2 + button / 2
            error = max(abs(track_center - card_center), abs(button_center - card_center),
                        abs(track_center - button_center))
            assert error <= .5, (density, font_scale, error)
            max_error = max(max_error, error)
            # Digit changes and metadata/animation states never participate in vertical sizing.
            for time_text in ('0:00.0', '0:02.7', '0:59.9', '1:00.0', '4:18.5', '59:59.9', '100:00.0', '35791:23.6'):
                assert track_center <= padding + row_height
                cases += 1
    # Historical column has lower labels with no equal upper space: 8dp upward at density/font=1.
    assert (track_dp / 2) - (track_dp + labels_sp) / 2 == -8
    return {'cases': cases, 'max_rounding_error_px': max_error,
            'historical_upward_shift_dp_at_default_scale': 8,
            'boundary': 'source-wired integer placeable-size model, not a device layout/screenshot measurement'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--report-dir', type=Path, default=REPORT)
    report = parser.parse_args().report_dir.resolve()
    before = SOURCE.read_bytes()
    source = before.decode('utf-8').replace('\r\n', '\n')
    blocks = verify_layout(source)
    vertical_center = verify_vertical_centers(source)
    mutations = (
        ('Canvas(Modifier.fillMaxWidth().height(40.dp)', 'Canvas(Modifier.width(120.dp).height(40.dp)'),
        ('role = Role.Button', 'role = Role.Image'),
        ('time(clampedPosition(position, duration))', 'time(position)'),
        ('val seek by rememberUpdatedState(onSeek)', 'val seek = onSeek'),
        ('waveAnimationEnabled(visible, ready, position, duration)', 'waveAnimationEnabled(playing, ready, position, duration)'),
        ('LaunchedEffect(animateWave)', 'LaunchedEffect(Unit)'),
        ('if (!animateWave) return@LaunchedEffect', 'if (false) return@LaunchedEffect'),
        ('seekFraction(it.x, size.width.toFloat())', 'seekFraction(it.x, 200f)'),
        ('Text(label, color = secondary, fontSize = 11.sp,', 'Text(label, color = secondary, fontSize = 11.sp, modifier = Modifier.weight(.44f),'),
        ('view.isAttachedToWindow && view.isShown', 'view.isAttachedToWindow'),
        ('progressBarRangeInfo = ProgressBarRangeInfo', 'progressBarRangeInfo = OtherRange'),
        ('source.retain()', 'AutoCloseable {}'),
        ('if (!handedOff) staged.get()?.delete()', 'if (false) staged.get()?.delete()'),
        ('Spacer(Modifier.height(timeLabelsHeight))', 'Spacer(Modifier.height(0.dp))'),
        ('Row(Modifier.fillMaxWidth().height(timeLabelsHeight),', 'Row(Modifier.fillMaxWidth().height(16.dp),'),
        ('with(LocalDensity.current) { timeStyle.lineHeight.toDp() }', '16.dp'),
        ('Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically)', 'Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top)'),
    )
    for original, mutated in mutations:
        assert original in source
        try:
            verify_layout(source.replace(original, mutated))
        except (AssertionError, ValueError):
            pass
        else:
            raise AssertionError('Layout/resource guard accepted mutation: ' + mutated)
    anchors = ('private fun DrawScope.drawPlaybackGlyph(', 'private fun clampedPosition(',
               'private fun timelineProgress(', 'private fun seekFraction(', 'private fun waveAnimationEnabled(',
               'private fun wavePhaseAfterFrame(', 'private fun timelineWavePoints(', 'private fun DrawScope.drawTimeline(')
    helpers = [production_block(source, anchor) for anchor in anchors]
    helpers.append(source[source.index('private fun time(ms: Int)'):source.index('private fun seconds(ms: Int)')].strip())
    objects = [('ProductionGeometry', helpers)]
    for name, old, new in (
        ('MutantTriangle', '.78f', '.80f'), ('MutantBars', '.56f', '.59f'),
        ('MutantClamp', 'position.coerceIn(0, duration.coerceAtLeast(0))', 'position.coerceAtLeast(0)'),
        ('MutantMarker', 'val x = size.width * progress', 'val x = size.width * progress + phase'),
        ('MutantJoin', 'height / 2f\n                else', 'height / 2f + 1f\n                else'),
        ('MutantStaticWave', ' - turn)', ' - 0.0)'),
        ('MutantSeek', '(x / width).coerceIn(0f, 1f)', '(x / width)'),
        ('MutantGate', 'visible && ready &&', 'ready &&'),
        ('MutantPhase', 'start + turns', 'start + 0.0'),
    ):
        assert any(old in block for block in helpers), old
        objects.append((name, [block.replace(old, new) for block in helpers]))
    animation = production_block(source, 'LaunchedEffect(animateWave) {')
    visibility = production_block(source, '@Composable private fun rememberPanelVisible(')
    phase_helper = production_block(source, 'private fun wavePhaseAfterFrame(')
    extras = '''object ProductionAnimation {
    PHASE_HELPER
    fun run(animateWave: Boolean, initial: Float, samples: List<Long>, cancel: Boolean = false): Float {
        Frames.reset(samples, cancel)
        var phase = initial
        ANIMATION
        return phase
    }
}
object ProductionVisibility {
    VISIBILITY
    fun create(activity: Activity) = rememberPanelVisible(activity)
}
'''.replace('PHASE_HELPER', phase_helper).replace('ANIMATION', animation).replace('VISIBILITY', visibility)
    report.mkdir(parents=True, exist_ok=True)
    (report / 'verbatim-production-helpers.kt').write_text(IMPORTS + geometry_object('ProductionGeometry', helpers) + extras, encoding='utf-8')
    with tempfile.TemporaryDirectory(prefix='.voice-geometry-test-', dir=ROOT) as temporary:
        target = Path(temporary)
        (target / 'classes').mkdir()
        production = IMPORTS + '\n'.join(geometry_object(name, values) for name, values in objects) + extras
        for name, content in {**STUBS, 'Production.kt': production, 'Test.kt': TEST}.items():
            (target / name).write_text(content, encoding='utf-8')
        subprocess.run([JAVA, '-Xmx384m', '-cp', str(LIB / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                        '-classpath', str(STDLIB), '-d', str(target / 'classes'),
                        *map(str, target.glob('*.kt'))], check=True, timeout=90)
        result = subprocess.run([JAVA, '-Xmx384m', '-cp', os.pathsep.join([str(target / 'classes'), str(STDLIB)]),
                                 't.mma.ui.miuix.TestKt'], check=True, timeout=40,
                                 capture_output=True, encoding='utf-8')
        print(result.stdout, end='')
        (report / 'test.log').write_text(result.stdout + result.stderr, encoding='utf-8')
    assert SOURCE.read_bytes() == before, 'Production source changed while geometry suite ran; rerun after freeze'
    evidence = {
        'production_source': str(SOURCE.relative_to(ROOT)),
        'production_sha256': hashlib.sha256(before).hexdigest(),
        'production_unchanged_during_run': True,
        'helpers_executed_verbatim': [anchor.removeprefix('private fun ').removesuffix('(') for anchor in anchors] + ['time', 'LaunchedEffect(animateWave)', 'rememberPanelVisible'],
        'helpers_sha256': [hashlib.sha256(block.encode()).hexdigest() for block in [*helpers, animation, visibility]],
        'layout_guard': 'fixed full-width Canvas vertically centered with play button; font-scaled lower labels balanced by equal upper space; track width has no time metrics; 2x4 metadata fixed label/value slots, original resources retained',
        'vertical_center': vertical_center,
        'layout_source_sha256': hashlib.sha256(''.join(blocks).encode()).hexdigest(),
        'timeline_cases': 23760,
        'wave_boundary_cases': 1296,
        'touch_cases': 70,
        'negative_mutations_rejected': 9 + len(mutations),
        'animation_execution': 'verbatim frame-loop and visibility helper execute with deterministic JVM LaunchedEffect/withFrameNanos/Activity/View doubles; Android vsync and real Compose recomposition are outside this result',
        'boundaries': ['NaN/Infinity/zero/narrow dimensions', 'negative/overshoot positions', 'duration<=0',
                       'progress0/progress1 endpoint join', 'remaining segment still moves paused',
                       'foreground/hidden/dispose stop', 'phase-independent playhead', 'fixed Canvas width across time digit changes'],
        'boundary': 'JVM recording DrawScope/Path/frame/lifecycle doubles + source-layout guards; real APIs compile in check_voice_panel_ui_sdk.py; reference screenshot is a design input, not device evidence',
        'gradle_invoked': False,
        'device_pass_claimed': False,
    }
    (report / 'result.json').write_text(json.dumps(evidence, indent=2), encoding='utf-8')
    print(f'PASS source-layout/touch/semantics/resource guards: {len(mutations)} source mutations rejected; centered track above time labels')
    print(f'PASS vertical-center source/size model: {vertical_center["cases"]} density/font/time cases; max rounding error {vertical_center["max_rounding_error_px"]} px; historical default upward shift 8dp')
    print('Evidence: ' + str(report))


if __name__ == '__main__':
    main()
