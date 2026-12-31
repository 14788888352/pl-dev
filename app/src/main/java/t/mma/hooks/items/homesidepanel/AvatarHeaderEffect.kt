package t.mma.hooks.items.homesidepanel

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.ImageView
import t.mma.hooks.items.antirecall.DynamicRecallGradient

/** Local foreground only: no layout changes, smoke, bitmap allocations or global redraws. */
internal class AvatarHeaderEffect(private val host: View, private val content: View? = null) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()
    private val contentRect = RectF()
    private val contentLocation = Rect()
    private val previousContentRect = RectF()
    private val outline = Path()
    private val trail = Path()
    private val measure = PathMeasure()
    private val matrix = Matrix()
    private var shader: SweepGradient? = null
    private var colors = ""
    private var period = 2400
    private var perimeter = 0f
    private var width = -1
    private var height = -1
    private var running = false
    private var strokeDp = 1.4f
    private var lightning = false
    private var lightningScale = 1f
    private var customInset: Float? = null
    private var mode = AvatarEffectOptions.MODE_FLOW
    private var sizeScale = AvatarEffectOptions.DEFAULT_SIZE
    private var circularOutline = false
    private val bolt = Path()
    private val branches = Path()
    private val point = FloatArray(2)
    private val tangent = FloatArray(2)
    private var boltTick = -1L
    private val frame = object : Runnable {
        override fun run() {
            if (!running) return
            if (!host.isAttachedToWindow || !host.isShown || !host.hasWindowFocus()) {
                stop()
                return
            }
            invalidateSelf()
            if (running) host.postOnAnimation(this)
        }
    }
    fun update(value: String, speed: Int, strokeWidth: Float, electric: Boolean, scaleLightningWidth: Boolean = false, avatarInsetDp: Float? = null) {
        update(value, speed, strokeWidth, electric, scaleLightningWidth, avatarInsetDp,
            mode = null, sizeScale = AvatarEffectOptions.DEFAULT_SIZE)
    }
    fun update(value: String, speed: Int, strokeWidth: Float, electric: Boolean,
               scaleLightningWidth: Boolean = false, avatarInsetDp: Float? = null,
               mode: String?, sizeScale: Float = AvatarEffectOptions.DEFAULT_SIZE, avatarSidePx: Float? = null) {
        // A preference/configuration callback must never restart the hidden frame loop.
        if (!host.isAttachedToWindow || !host.isShown || !host.hasWindowFocus()) {
            stop()
            return
        }
        val nextWidth = AvatarEffectOptions.normalizeStroke(strokeWidth)
        val nextMode = AvatarEffectOptions.normalizeMode(mode, electric)
        val nextLightning = nextMode == AvatarEffectOptions.MODE_LIGHTNING
        val nextSize = AvatarEffectOptions.normalizeSize(sizeScale)
        lightningScale = if (scaleLightningWidth) nextWidth / 1.4f else 1f
        if (strokeDp != nextWidth || lightning != nextLightning || customInset != avatarInsetDp || this.sizeScale != nextSize) {
            customInset = avatarInsetDp
            width = -1
            strokeDp = nextWidth
            lightning = nextLightning
            this.sizeScale = nextSize
            boltTick = -1L
        }
        this.mode = nextMode
        period = AvatarEffectOptions.normalizePeriod(speed)
        contentRect.set(0f, 0f, host.width.toFloat(), host.height.toFloat())
        val text = content as? TextView
        val localAvatar = avatarSidePx != null && avatarSidePx.isFinite() && avatarSidePx > 0f
        val circularAvatar = content is ImageView || localAvatar
        if (localAvatar) {
            val side = avatarSidePx!!
            contentRect.set(0f, 0f, side, side)
            val gap = 2f * host.resources.displayMetrics.density
            contentRect.inset(-gap, -gap)
        } else if (content is ImageView && host is ViewGroup) {
            contentLocation.set(0, 0, content.width, content.height)
            host.offsetDescendantRectToMyCoords(content, contentLocation)
            contentRect.set(contentLocation)
            val gap = 2f * host.resources.displayMetrics.density
            contentRect.inset(-gap, -gap)
        }
        if (!localAvatar && text != null && host is ViewGroup) {
            val layout = text.layout
            if (layout != null && layout.lineCount > 0) {
                contentLocation.set(0, 0, text.width, text.height)
                host.offsetDescendantRectToMyCoords(text, contentLocation)
                var left = Float.MAX_VALUE
                var right = 0f
                for (line in 0 until layout.lineCount) {
                    left = minOf(left, layout.getLineLeft(line))
                    right = maxOf(right, layout.getLineRight(line))
                }
                val density = host.resources.displayMetrics.density
                // 路径在真实字形外侧；闪电的抖动空间由父容器提供，不再被文字 View 裁切。
                val gap = (if (lightning) 6f else 4f) * density
                val metrics = text.paint.fontMetrics
                val baseline = contentLocation.top + text.baseline.toFloat()
                contentRect.set(
                    contentLocation.left + text.totalPaddingLeft + left - text.scrollX - gap,
                    baseline + metrics.ascent - gap,
                    contentLocation.left + text.totalPaddingLeft + right - text.scrollX + gap,
                    baseline + layout.getLineBaseline(layout.lineCount - 1) - layout.getLineBaseline(0) + metrics.descent + gap
                )
                if (!contentRect.intersect(2f * density, 2f * density, host.width - 2f * density, host.height - 2f * density)) {
                    contentRect.setEmpty()
                }
            }
        }
        if (colors != value || width != host.width || height != host.height || contentRect != previousContentRect || circularOutline != circularAvatar) {
            previousContentRect.set(contentRect)
            circularOutline = circularAvatar
            colors = value
            width = host.width
            height = host.height
            val density = host.resources.displayMetrics.density
            val inset = (customInset ?: if (lightning) 9f else strokeDp / 2f + 2f) * density
            rect.set(contentRect)
            if (text == null && !circularAvatar) rect.inset(inset, inset)
            if (this.sizeScale != AvatarEffectOptions.DEFAULT_SIZE) {
                val halfWidth = rect.width() * this.sizeScale / 2f
                val halfHeight = rect.height() * this.sizeScale / 2f
                val centerX = rect.centerX()
                val centerY = rect.centerY()
                rect.set(centerX - halfWidth, centerY - halfHeight, centerX + halfWidth, centerY + halfHeight)
            }
            outline.reset()
            if (rect.width() > 0 && rect.height() > 0) {
                if (circularAvatar) outline.addOval(rect, Path.Direction.CW)
                else outline.addRoundRect(rect, rect.height() / 2f, rect.height() / 2f, Path.Direction.CW)
            }
            measure.setPath(outline, true)
            perimeter = measure.length
            boltTick = -1L
            val c = DynamicRecallGradient.parts(value).map(Color::parseColor)
            shader = SweepGradient(rect.centerX(), rect.centerY(),
                intArrayOf(c[0], c[1], c[2], c[0]), floatArrayOf(0f, 1f / 3f, 2f / 3f, 1f))
        }
        if (!running) {
            running = true
            host.postOnAnimation(frame)
        }
        invalidateSelf()
    }
    fun stop() {
        running = false
        host.removeCallbacks(frame)
    }
    override fun draw(canvas: Canvas) {
        if (!running) return
        if (!host.isAttachedToWindow || !host.isShown || !host.hasWindowFocus()) {
            stop()
            return
        }
        if (perimeter <= 0f) return
        val density = host.resources.displayMetrics.density
        val phase = (SystemClock.uptimeMillis() % period).toFloat() / period
        matrix.setRotate(phase * 360f, rect.centerX(), rect.centerY())
        shader?.setLocalMatrix(matrix)
        paint.shader = shader
        if (mode == AvatarEffectOptions.MODE_BREATHING) {
            drawBreathing(canvas, density, phase)
            paint.shader = null
            return
        }
        if (mode == AvatarEffectOptions.MODE_TWIN_ORBIT) {
            drawTwinOrbit(canvas, density, phase)
            paint.shader = null
            return
        }
        if (lightning) {
            drawLightning(canvas, density)
            paint.shader = null
            return
        }
        GradientOrbitStroke.draw(canvas, outline, trail, measure, paint, perimeter, phase, strokeDp * density, density)
        paint.shader = null
    }
    private fun drawBreathing(canvas: Canvas, density: Float, phase: Float) {
        // One smooth luminance pulse, with no geometry/path rebuild or blur allocation.
        val pulse = ((1.0 - kotlin.math.cos(phase.toDouble() * Math.PI * 2.0)) * 0.5).toFloat()
        val stroke = strokeDp * density
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke + (3f + 3f * pulse) * density
        paint.alpha = (12f + 30f * pulse).toInt()
        canvas.drawPath(outline, paint)
        paint.strokeWidth = stroke + (1.2f + 1.6f * pulse) * density
        paint.alpha = (38f + 68f * pulse).toInt()
        canvas.drawPath(outline, paint)
        paint.strokeWidth = stroke
        paint.alpha = (115f + 140f * pulse).toInt()
        canvas.drawPath(outline, paint)
    }
    private fun drawTwinOrbit(canvas: Canvas, density: Float, phase: Float) {
        val stroke = strokeDp * density
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke
        paint.alpha = 48
        canvas.drawPath(outline, paint)
        for (star in 0..1) {
            val head = (phase + star * 0.5f) % 1f * perimeter
            trail.reset()
            val start = head - perimeter * 0.14f
            if (start < 0f) {
                measure.getSegment(perimeter + start, perimeter, trail, true)
                measure.getSegment(0f, head, trail, true)
            } else measure.getSegment(start, head, trail, true)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = stroke + 1.8f * density
            paint.alpha = 32
            canvas.drawPath(trail, paint)
            paint.strokeWidth = stroke
            paint.alpha = 205
            canvas.drawPath(trail, paint)
            measure.getPosTan(head, point, null)
            paint.style = Paint.Style.FILL
            paint.alpha = 42
            canvas.drawCircle(point[0], point[1], stroke + 2.2f * density, paint)
            paint.alpha = 255
            canvas.drawCircle(point[0], point[1], stroke * 0.55f + 0.65f * density, paint)
        }
        paint.style = Paint.Style.STROKE
    }
    private fun noise(index: Int, tick: Long): Float {
        var n = index * 374761393 + tick.toInt() * 668265263
        n = (n xor (n ushr 13)) * 1274126177
        return ((n xor (n ushr 16)) and 65535) / 32767.5f - 1f
    }
    private fun drawLightning(canvas: Canvas, density: Float) {
        // Rebuild only at the electrical flicker cadence; paths and sample arrays are reused.
        val tick = SystemClock.uptimeMillis() / (period / 32L).coerceAtLeast(18L)
        if (tick != boltTick) {
            boltTick = tick
            bolt.reset()
            branches.reset()
            val count = (perimeter / (5f * density)).toInt().coerceIn(48, 256)
            for (i in 0 until count) {
                measure.getPosTan(perimeter * i / count, point, tangent)
                // Clockwise oval normals point inward; keep avatar bolts outside the 2dp orbit.
                val jitter = noise(i, tick)
                val avatarJitter = if (content is ImageView) -kotlin.math.abs(jitter) else jitter
                val displacement = (if (circularOutline) -kotlin.math.abs(avatarJitter) else avatarJitter) * 2.4f * density
                val x = point[0] - tangent[1] * displacement
                val y = point[1] + tangent[0] * displacement
                if (i == 0) bolt.moveTo(x, y) else bolt.lineTo(x, y)
                if (i % 9 == 0) {
                    val reach = (2f + kotlin.math.abs(noise(i + 7, tick)) * 1.8f) * density * if (circularOutline) -1f else 1f
                    branches.moveTo(x, y)
                    branches.lineTo(x - tangent[1] * reach + tangent[0] * density,
                        y + tangent[0] * reach + tangent[1] * density)
                }
            }
            bolt.close()
        }
        paint.strokeWidth = 4f * density * lightningScale
        paint.alpha = 35
        canvas.drawPath(bolt, paint)
        paint.strokeWidth = 2.2f * density * lightningScale
        paint.alpha = 100
        canvas.drawPath(bolt, paint)
        paint.strokeWidth = 1f * density * lightningScale
        paint.alpha = 255
        canvas.drawPath(bolt, paint)
        paint.strokeWidth = 0.65f * density * lightningScale
        paint.alpha = 200
        canvas.drawPath(branches, paint)
        paint.shader = null
        paint.color = Color.WHITE
        paint.alpha = 210
        paint.strokeWidth = 0.4f * density * lightningScale
        canvas.drawPath(bolt, paint)
    }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable opacity is not used")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
