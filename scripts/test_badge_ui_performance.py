#!/usr/bin/env python3
"""Count allocations in the production badge draw; JVM doubles, no Gradle/device.

Extract the complete draw method and retained drawing fields without rewriting the
cache. Compare canvas output against the old dot branch, and ensure allocation,
color and all four coordinate guards reject negative-control implementations.
Uses JAVA_HOME / KOTLIN_LIB_DIR through check_folded_header_sdk.py and
HCHAT_TEST_TMP (or the checkout root) for automatically cleaned temporary files.
"""
from pathlib import Path
import hashlib
import os
import subprocess
import tempfile

from check_folded_header_sdk import compile_kotlin, write_stubs


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/items/dynamicbadge/DynamicBadgeFeature.kt"
SETTINGS = SOURCE.parent / "DynamicBadgeSettings.kt"


def balanced_block(source, marker):
    start = source.index(marker)
    opening = source.index("{", start)
    level = 1
    end = opening + 1
    while level:
        level += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


def fixtures(source):
    drawable = source[source.index("    private inner class AnimatedBadgeDrawable("):]
    fields = drawable[drawable.index("        private val paint ="):drawable.index("        private val frame =")]
    draw = balanced_block(drawable, "        override fun draw(canvas: Canvas)")
    dot_start = draw.index("                val dotLeft =")
    dot_end = draw.index("                paint.style = Paint.Style.STROKE", dot_start)
    # Keep all surrounding production animation and cleanup; restore only the old allocations.
    baseline = (draw[:dot_start] +
                "                val dotRect = RectF(rect.left - density, rect.top - density, rect.right + density, rect.bottom + density)\n" +
                draw[dot_end:]).replace(
                    "paint.shader = dotShader",
                    "paint.shader = android.graphics.LinearGradient(dotRect.left, dotRect.top, dotRect.right, dotRect.bottom, start, end, android.graphics.Shader.TileMode.CLAMP)")
    variants = {"Cached": draw, "Uncached": baseline}
    for name, condition in {
        "MissingStart": "dotShaderStart != start || ",
        "MissingEnd": "dotShaderEnd != end ||",
        "MissingLeft": "dotRect.left != dotLeft || ",
        "MissingTop": "dotRect.top != dotTop ||",
        "MissingRight": "dotRect.right != dotRight || ",
        "MissingBottom": " || dotRect.bottom != dotBottom",
    }.items():
        assert condition in draw, condition
        variants[name] = draw.replace(condition, "", 1)
    template = """class NAME : Drawable() {
    val prefs = Prefs()
    val source = View()
    var disposed = false
    var destroyed = false
    var badgeKind = BadgeKind.DOT
    val colorCache = mutableMapOf(false to (11 to 22), true to (33 to 44))
    fun parseGradient(value: String?, number: Boolean): Pair<Int, Int> = error("unexpected cache miss")
    FIELDS
    DRAW
    override fun clean() = paint.shader == null && paint.alpha == 255
}
"""
    return """package t.mma.hooks.items.dynamicbadge
import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.SystemClock
enum class BadgeKind { DOT, NUMBER }
class Prefs {
    val values = mutableMapOf<String, Int>()
    fun getInt(key: String, fallback: Int) = values[key] ?: fallback
    fun getString(key: String, fallback: String) = fallback
}
class DisplayMetrics { var density = 1f }
class Resources { val displayMetrics = DisplayMetrics() }
class View { val resources = Resources(); var isShown = true; var visibility = 0
    companion object { const val VISIBLE = 0 }
}
class SelectableBorderEffect {
    fun draw(canvas: Canvas, paint: Paint, rect: RectF, radius: Float, style: Int, phase: Float,
             density: Float, millis: Long, period: Int): Unit = error("only the unchanged default branch is exercised")
}
object RotatingGradientStroke {
    fun draw(canvas: Canvas, paint: Paint, rect: RectF, radius: Float, start: Int, end: Int,
             phase: Float): Unit = error("only the default dot branch is exercised")
}
""" + "\n".join(template.replace("NAME", name).replace("FIELDS", fields).replace("DRAW", body)
                     for name, body in variants.items())


STUBS = {
    "Graphics.kt": """package android.graphics
open class Shader { enum class TileMode { CLAMP } }
class LinearGradient(val left: Float, val top: Float, val right: Float, val bottom: Float,
                     val start: Int, val end: Int, val mode: TileMode) : Shader() {
    init { created++ }
    companion object { var created = 0 }
}
class SweepGradient(x: Float, y: Float, colors: IntArray, positions: FloatArray) : Shader() {
    fun setLocalMatrix(matrix: Matrix) {}
}
class Matrix { fun setRotate(phase: Float, x: Float, y: Float) {} }
class RectF(var left: Float = 0f, var top: Float = 0f, var right: Float = 0f, var bottom: Float = 0f) {
    init { created++ }
    fun set(left: Float, top: Float, right: Float, bottom: Float) {
        this.left = left; this.top = top; this.right = right; this.bottom = bottom
    }
    fun height() = bottom - top
    fun centerX() = (left + right) / 2f
    fun centerY() = (top + bottom) / 2f
    companion object { var created = 0 }
}
class Rect(var left: Int = 10, var top: Int = 20, var right: Int = 30, var bottom: Int = 40) {
    val isEmpty get() = left >= right || top >= bottom
}
class Paint(flags: Int) {
    enum class Style { FILL, STROKE }
    var style = Style.FILL
    var strokeWidth = 0f
    var alpha = 255
    var shader: Shader? = null
    companion object { const val ANTI_ALIAS_FLAG = 1 }
}
data class Oval(val left: Float, val top: Float, val right: Float, val bottom: Float,
                val alpha: Int, val stroke: Float, val style: Paint.Style,
                val shaderLeft: Float, val shaderTop: Float, val shaderRight: Float, val shaderBottom: Float,
                val start: Int, val end: Int, val mode: Shader.TileMode)
class Canvas {
    var oval: Oval? = null
    fun drawOval(rect: RectF, paint: Paint) {
        val shader = paint.shader as LinearGradient
        oval = Oval(rect.left, rect.top, rect.right, rect.bottom, paint.alpha, paint.strokeWidth, paint.style,
                    shader.left, shader.top, shader.right, shader.bottom, shader.start, shader.end, shader.mode)
    }
}
""",
    "Drawable.kt": """package android.graphics.drawable
import android.graphics.*
abstract class Drawable {
    val bounds = Rect()
    abstract fun draw(canvas: Canvas)
    abstract fun clean(): Boolean
}
""",
    "Clock.kt": """package android.os
object SystemClock { var now = 0L; fun uptimeMillis() = now }
""",
    "Main.kt": """package t.mma.hooks.items.dynamicbadge
import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.SystemClock

private fun checkStableFrames(drawable: Drawable) {
    val rectangles = RectF.created
    val gradients = LinearGradient.created
    val canvas = Canvas()
    repeat(600) {
        SystemClock.now = it * 16L
        drawable.draw(canvas)
        check(drawable.clean()) { "paint state leaked after drawing" }
    }
    check(RectF.created == rectangles) { "stable frames allocated RectF" }
    check(LinearGradient.created == gradients + 1) { "stable frames rebuilt the gradient" }
}

private fun checkChanges(drawable: Drawable, change: (Int) -> Unit) {
    val canvas = Canvas()
    val rectangles = RectF.created
    drawable.draw(canvas)
    repeat(3) { index ->
        val before = LinearGradient.created
        change(index)
        drawable.draw(canvas)
        check(LinearGradient.created == before + 1) { "changed key reused a stale shader" }
        val shader = canvas.oval
        repeat(20) { drawable.draw(canvas); check(canvas.oval == shader) }
        check(LinearGradient.created == before + 1)
    }
    check(RectF.created == rectangles)
}

private fun rejects(name: String, guard: () -> Unit) {
    var rejected = false
    try { guard() } catch (_: IllegalStateException) { rejected = true }
    check(rejected) { "negative control passed: $name" }
}

fun main() {
    checkStableFrames(Cached())
    println("PASS 600 production default-dot frames: zero RectF allocations and one LinearGradient construction")
    val start = Cached(); checkChanges(start) { start.colorCache[false] = (101 + it) to 22 }
    val end = Cached(); checkChanges(end) { end.colorCache[false] = 11 to (201 + it) }
    val left = Cached(); checkChanges(left) { left.bounds.left -= 1 }
    val top = Cached(); checkChanges(top) { top.bounds.top -= 1 }
    val right = Cached(); checkChanges(right) { right.bounds.right += 1 }
    val bottom = Cached(); checkChanges(bottom) { bottom.bounds.bottom += 1 }
    val density = Cached(); checkChanges(density) { density.source.resources.displayMetrics.density += .25f }
    val stroke = Cached(); checkChanges(stroke) { stroke.prefs.values[DynamicBadgeSettings.KEY_DOT_STROKE_WIDTH] = 4 + it }
    println("PASS start/end colors, left/top/right/bottom, density and stroke invalidate once; following frames reuse")

    val cached = Cached(); val baseline = Uncached(); val actual = Canvas(); val expected = Canvas()
    var low = 255; var high = 0
    for (speed in listOf(1, 300, 900, 2400, 5000, 9000)) {
        cached.prefs.values[DynamicBadgeSettings.KEY_DOT_SPEED] = speed
        baseline.prefs.values[DynamicBadgeSettings.KEY_DOT_SPEED] = speed
        repeat(181) { frame ->
            SystemClock.now = frame * 37L
            if (frame % 17 == 0) {
                val value = 11 + frame
                cached.colorCache[false] = value to (value + 10)
                baseline.colorCache[false] = value to (value + 10)
                cached.source.resources.displayMetrics.density = 1f + frame / 181f
                baseline.source.resources.displayMetrics.density = cached.source.resources.displayMetrics.density
                cached.prefs.values[DynamicBadgeSettings.KEY_DOT_STROKE_WIDTH] = frame % 15
                baseline.prefs.values[DynamicBadgeSettings.KEY_DOT_STROKE_WIDTH] = frame % 15
                cached.bounds.left = frame % 5; baseline.bounds.left = cached.bounds.left
                cached.bounds.bottom = 40 + frame % 7; baseline.bounds.bottom = cached.bounds.bottom
            }
            cached.draw(actual); baseline.draw(expected)
            check(actual.oval == expected.oval) { "visual commands changed at speed=$speed frame=$frame" }
            check(cached.clean() && baseline.clean())
            low = minOf(low, actual.oval!!.alpha); high = maxOf(high, actual.oval!!.alpha)
        }
    }
    check(low <= 90 && high == 255) { "breathing pulse stopped" }
    println("PASS 1086 frames match old oval bounds, shader endpoints/colors/CLAMP, pulse alpha and stroke; speed clamps and paint cleanup unchanged")

    rejects("uncached original dot branch") { checkStableFrames(Uncached()) }
    val noStart = MissingStart(); rejects("start color omitted") {
        checkChanges(noStart) { noStart.colorCache[false] = (101 + it) to 22 }
    }
    val noEnd = MissingEnd(); rejects("end color omitted") {
        checkChanges(noEnd) { noEnd.colorCache[false] = 11 to (201 + it) }
    }
    val noLeft = MissingLeft(); rejects("left omitted") { checkChanges(noLeft) { noLeft.bounds.left-- } }
    val noTop = MissingTop(); rejects("top omitted") { checkChanges(noTop) { noTop.bounds.top-- } }
    val noRight = MissingRight(); rejects("right omitted") { checkChanges(noRight) { noRight.bounds.right++ } }
    val noBottom = MissingBottom(); rejects("bottom omitted") { checkChanges(noBottom) { noBottom.bounds.bottom++ } }
    println("PASS 7 negative controls: old per-frame allocations and each omitted color/coordinate key are rejected")
}
""",
}


def main():
    before = hashlib.sha256(SOURCE.read_bytes()).hexdigest()
    code = SOURCE.read_text(encoding="utf-8")
    temporary_root = os.environ.get("HCHAT_TEST_TMP", str(ROOT))
    with tempfile.TemporaryDirectory(prefix="badge-ui-performance-", dir=temporary_root) as directory:
        folder = Path(directory)
        stubs = write_stubs(folder, {**STUBS, "ProductionDraw.kt": fixtures(code)})
        java, stdlib, classes = compile_kotlin(folder, [SETTINGS, *stubs])
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [classes, stdlib])),
                        "t.mma.hooks.items.dynamicbadge.MainKt"], check=True, timeout=30)
    assert before == hashlib.sha256(SOURCE.read_bytes()).hexdigest(), "Production source changed during regression"
    print(f"Production draw SHA256={before}")


if __name__ == "__main__":
    main()
