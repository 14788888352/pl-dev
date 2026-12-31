package android.graphics

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Explicit recording doubles. They record commands/paint, not rasterize Android pixels. */
object GraphicsAllocations {
    var objects = 0
    fun note() { objects++ }
}

object Color {
    const val WHITE = -1
    fun parseColor(text: String): Int {
        require(text.startsWith("#"))
        val value = text.substring(1).toLong(16)
        return (if (text.length == 7) value or 0xff000000L else value).toInt()
    }
    fun alpha(value: Int): Int = value ushr 24
    fun red(value: Int): Int = value ushr 16 and 255
    fun green(value: Int): Int = value ushr 8 and 255
    fun blue(value: Int): Int = value and 255
    fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b
}

open class ColorFilter
object PixelFormat { const val TRANSLUCENT = -3 }
class Rect {
    init { GraphicsAllocations.note() }
    var left = 0
    var top = 0
    var right = 0
    var bottom = 0
    fun set(l: Int, t: Int, r: Int, b: Int) { left = l; top = t; right = r; bottom = b }
}
class RectF {
    init { GraphicsAllocations.note() }
    var left = 0f
    var top = 0f
    var right = 0f
    var bottom = 0f
    fun set(l: Float, t: Float, r: Float, b: Float) { left = l; top = t; right = r; bottom = b }
    fun set(other: RectF) { set(other.left, other.top, other.right, other.bottom) }
    fun set(other: Rect) { set(other.left.toFloat(), other.top.toFloat(), other.right.toFloat(), other.bottom.toFloat()) }
    fun inset(dx: Float, dy: Float) { left += dx; top += dy; right -= dx; bottom -= dy }
    fun width() = right - left
    fun height() = bottom - top
    fun centerX() = (left + right) / 2f
    fun centerY() = (top + bottom) / 2f
    fun setEmpty() { set(0f, 0f, 0f, 0f) }
    fun intersect(l: Float, t: Float, r: Float, b: Float): Boolean {
        if (left >= r || right <= l || top >= b || bottom <= t) return false
        set(maxOf(left, l), maxOf(top, t), minOf(right, r), minOf(bottom, b))
        return true
    }
    override fun equals(other: Any?): Boolean = other is RectF && left == other.left &&
        top == other.top && right == other.right && bottom == other.bottom
    override fun hashCode() = left.hashCode() xor top.hashCode() xor right.hashCode() xor bottom.hashCode()
    fun values() = listOf(left, top, right, bottom)
}

class Matrix {
    init { GraphicsAllocations.note() }
    var degrees = 0f
    var cx = 0f
    var cy = 0f
    fun setRotate(value: Float, x: Float, y: Float) { degrees = value; cx = x; cy = y }
}
open class Shader
class SweepGradient(val cx: Float, val cy: Float, colors: IntArray, stops: FloatArray) : Shader() {
    init { GraphicsAllocations.note() }
    val colors = colors.toList()
    val stops = stops.toList()
    var rotation = 0f
    var matrixX = 0f
    var matrixY = 0f
    fun setLocalMatrix(value: Matrix) { rotation = value.degrees; matrixX = value.cx; matrixY = value.cy }
    fun snapshot() = listOf(cx, cy, rotation, matrixX, matrixY) to (colors to stops)
}
class Paint(flags: Int = 0) {
    init { GraphicsAllocations.note() }
    enum class Style { FILL, STROKE }
    enum class Cap { BUTT, ROUND }
    class FontMetrics(val ascent: Float = -12f, val descent: Float = 3f)
    val fontMetrics = FontMetrics()
    var style = Style.FILL
    var strokeCap = Cap.BUTT
    var strokeWidth = 0f
    var alpha = 255
    var color = 0xff000000.toInt()
    var shader: Shader? = null
    var colorFilter: ColorFilter? = null
    companion object { const val ANTI_ALIAS_FLAG = 1 }
}

data class Command(val kind: String, val values: List<Float>)
class Path {
    init { GraphicsAllocations.note() }
    enum class Direction { CW, CCW }
    val commands = mutableListOf<Command>()
    var shape = ""
    var bounds = listOf(0f, 0f, 0f, 0f)
    var resets = 0
    fun reset() { commands.clear(); shape = ""; resets++ }
    fun addOval(rect: RectF, direction: Direction) {
        shape = "oval"; bounds = rect.values(); commands.add(Command(shape, bounds))
    }
    fun addRoundRect(rect: RectF, rx: Float, ry: Float, direction: Direction) {
        shape = "round"; bounds = rect.values(); commands.add(Command(shape, bounds + listOf(rx, ry)))
    }
    fun moveTo(x: Float, y: Float) { commands.add(Command("move", listOf(x, y))) }
    fun lineTo(x: Float, y: Float) { commands.add(Command("line", listOf(x, y))) }
    fun close() { commands.add(Command("close", emptyList())) }
}
class PathMeasure {
    init { GraphicsAllocations.note() }
    private var path: Path? = null
    var setPathCalls = 0
    var length = 0f
    fun setPath(value: Path, forceClosed: Boolean) {
        path = value; setPathCalls++
        val a = (value.bounds[2] - value.bounds[0]) / 2f
        val b = (value.bounds[3] - value.bounds[1]) / 2f
        length = if (value.commands.isEmpty()) 0f else
            (PI * (3 * (a + b) - sqrt((3 * a + b) * (a + 3 * b)))).toFloat()
    }
    fun getSegment(start: Float, end: Float, target: Path, move: Boolean): Boolean {
        if (end <= start || length <= 0) return false
        target.commands.add(Command("segment", listOf(start, end, if (move) 1f else 0f)))
        return true
    }
    fun getPosTan(distance: Float, position: FloatArray?, tangent: FloatArray?): Boolean {
        val p = path ?: return false
        if (length <= 0f) return false
        val theta = distance.toDouble() / length * 2.0 * PI
        val a = (p.bounds[2] - p.bounds[0]) / 2f
        val b = (p.bounds[3] - p.bounds[1]) / 2f
        if (position != null) {
            position[0] = (p.bounds[0] + p.bounds[2]) / 2f + a * cos(theta).toFloat()
            position[1] = (p.bounds[1] + p.bounds[3]) / 2f + b * sin(theta).toFloat()
        }
        if (tangent != null) {
            val tx = -a * sin(theta).toFloat()
            val ty = b * cos(theta).toFloat()
            val magnitude = hypot(tx, ty)
            tangent[0] = tx / magnitude; tangent[1] = ty / magnitude
        }
        return true
    }
}

data class DrawEvent(val kind: String, val commands: List<Command>, val values: List<Float>,
                     val style: Paint.Style, val stroke: Float, val alpha: Int,
                     val color: Int, val gradient: Any?)
class Canvas {
    val events = mutableListOf<DrawEvent>()
    fun drawPath(path: Path, paint: Paint) {
        events.add(DrawEvent("path", path.commands.toList(), emptyList(), paint.style,
            paint.strokeWidth, paint.alpha, paint.color, (paint.shader as? SweepGradient)?.snapshot()))
    }
    fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) {
        events.add(DrawEvent("circle", emptyList(), listOf(cx, cy, radius), paint.style,
            paint.strokeWidth, paint.alpha, paint.color, (paint.shader as? SweepGradient)?.snapshot()))
    }
}
