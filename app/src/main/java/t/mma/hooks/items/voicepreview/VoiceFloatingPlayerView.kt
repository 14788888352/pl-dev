package t.mma.hooks.items.voicepreview

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale
import kotlin.math.abs

enum class VoiceFloatingStyle(val key: String, val label: String, val widthDp: Int, val heightDp: Int) {
    CAPSULE("capsule", "胶囊", 208, 58),
    STANDARD("standard", "标准", 282, 82),
    RECORD("record", "唱片", 124, 140),
    BAR("bar", "横条", 316, 54);
    companion object {
        fun from(key: String?) = entries.firstOrNull { it.key == key } ?: STANDARD
    }
}

/** The preview and mounted player use this very same drawing; only mounted Views accept input. */
class VoiceFloatingPlayerView(context: Context, private val preview: Boolean = false) : View(context) {
    var style = VoiceFloatingStyle.STANDARD
        set(value) {
            if (field == value) return
            updateRecordRotation(SystemClock.uptimeMillis(), false)
            updateArtworkTime(SystemClock.uptimeMillis(), false)
            field = value
            timeCount = 0
            pressedTime = -1
            updateContentDescription()
            requestLayout(); invalidate()
        }
    var recordArtwork: Bitmap? = null
        set(value) {
            if (field === value) return
            field = value
            artworkShader = value?.takeUnless { it.isRecycled }?.let { bitmap ->
                BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    val scale = 100f / minOf(bitmap.width, bitmap.height)
                    setLocalMatrix(Matrix().apply {
                        setScale(scale, scale)
                        postTranslate(58f - bitmap.width * scale / 2f, 80f - bitmap.height * scale / 2f)
                    })
                }
            }
            invalidate()
        }
    @Suppress("DEPRECATION")
    internal var recordAnimation: Movie? = null
        set(value) {
            if (field === value) return
            field = value
            artworkElapsed = 0L
            artworkFrameAt = null
            invalidate()
        }
    var state = VoiceFloatingPlaybackSession.Snapshot(loading = false)
        set(value) {
            if (field == value) return
            val now = SystemClock.uptimeMillis()
            val playingChanged = field.playing != value.playing
            if (playingChanged) {
                // Capture the exact pause angle, including time since the last drawn frame.
                updateRecordRotation(now, false)
                armFrom = armPosition(now)
                armTarget = if (value.playing) 1f else 0f
                armStarted = now
            }
            val labelsChanged = updateTimeLabels(value)
            field = value
            updateRecordRotation(now, recordAnimationVisible() && value.playing)
            if (playingChanged || labelsChanged) updateContentDescription()
            invalidate()
        }
    var onToggle: () -> Unit = {}
    var onClose: () -> Unit = {}
    var onOpen: () -> Unit = {}
    var onSeek: (Float) -> Unit = {}
    var onDrag: (Float, Float) -> Unit = { _, _ -> }
    var onDragEnd: () -> Unit = {}
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
    private val timeMetrics = Paint.FontMetrics()
    private var artworkShader: BitmapShader? = null
    private var armFrom = 0f
    private var armTarget = 0f
    private var armStarted = 0L
    private var recordAngle = 0f
    private var recordFrameAt: Long? = null
    private var artworkElapsed = 0L
    private var artworkFrameAt: Long? = null
    private var positionSecond = 0
    private var durationSecond = 0
    private var positionLabel = "0:00"
    private var durationLabel = "0:00"
    private var combinedTimeLabel = "0:00 / 0:00"
    private val recordGrooves = floatArrayOf(24f, 31f, 38f, 45f)
    private val artworkClip = Path().apply { addCircle(58f, 80f, 50f, Path.Direction.CW) }
    private val armPath = Path().apply {
        moveTo(104f, 32f); lineTo(109f, 49f); lineTo(106f, 70f); lineTo(93f, 94f)
    }
    private val main = Handler(Looper.getMainLooper())
    private val playBounds = RectF()
    private val closeBounds = RectF()
    private val seekBounds = RectF()
    // Keep time hit regions in the same logical coordinates as drawTime().
    // The bar has two time capsules; all other styles have one.
    private val timeBounds = arrayOf(RectF(), RectF())
    private var timeCount = 0
    private var pressedTime = -1
    private var downX = 0f
    private var downY = 0f
    private var previousX = 0f
    private var previousY = 0f
    private var dragging = false
    private var moved = false
    private var pressed = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPress = Runnable {
        if (pressed && !moved) {
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        isClickable = !preview
        isFocusable = !preview
        importantForAccessibility = if (preview) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_YES
        updateContentDescription()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        setMeasuredDimension(resolveSize((style.widthDp * density).toInt(), widthMeasureSpec),
            resolveSize((style.heightDp * density).toInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        timeCount = 0
        val sx = width.toFloat() / style.widthDp
        val sy = height.toFloat() / style.heightDp
        canvas.save()
        canvas.scale(sx, sy)
        val w = style.widthDp.toFloat()
        val h = style.heightDp.toFloat()
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val surface = if (dark) Color.rgb(39, 42, 46) else Color.WHITE
        val ink = if (dark) Color.rgb(242, 244, 247) else Color.rgb(39, 44, 50)
        val green = Color.rgb(7, 193, 96)
        val progress = if (state.duration > 0) state.position.toFloat().coerceIn(0f, state.duration.toFloat()) / state.duration else 0f
        paint.color = surface
        paint.setShadowLayer(3f, 0f, 1f, if (dark) 0x33000000 else 0x22000000)
        if (style == VoiceFloatingStyle.RECORD) canvas.drawCircle(58f, 80f, 54f, paint)
        else {
            val radius = if (style == VoiceFloatingStyle.CAPSULE) 29f else 16f
            canvas.drawRoundRect(2f, 2f, w - 2f, h - 2f, radius, radius, paint)
        }
        paint.clearShadowLayer()
        if (style == VoiceFloatingStyle.RECORD) {
            drawRecord(canvas, progress, sx, sy)
            canvas.restore()
            return
        }
        val playX = 29f
        val playY = h / 2f
        paint.color = green
        canvas.drawCircle(playX, playY, 19f, paint)
        drawPlayback(canvas, playX, playY, 9f, Color.WHITE)
        playBounds.set((playX - 24) * sx, (playY - 24) * sy, (playX + 24) * sx, (playY + 24) * sy)
        val closeX = w - 19f
        val closeY = if (style == VoiceFloatingStyle.STANDARD) 19f else h / 2f
        drawClose(canvas, closeX, closeY, sx, sy)
        val start = if (style == VoiceFloatingStyle.BAR) 94f else 59f
        val end = when (style) { VoiceFloatingStyle.STANDARD -> w - 18f; VoiceFloatingStyle.BAR -> w - 83f; else -> w - 39f }
        val lineY = when (style) { VoiceFloatingStyle.STANDARD -> 51f; VoiceFloatingStyle.CAPSULE -> 40f; else -> h / 2f }
        paint.color = ink; paint.textSize = 12f
        if (style == VoiceFloatingStyle.STANDARD) {
            val label = if (state.loading) "正在载入…" else if (state.failure.isNotEmpty()) "播放失败" else
                combinedTimeLabel
            drawTime(canvas, label, start, 14f, 11f, w - start - 43f)
        } else if (style == VoiceFloatingStyle.BAR) {
            drawTime(canvas, positionLabel, 53f, 18f, 10f, 36f)
            drawTime(canvas, durationLabel, w - 78f, 18f, 10f, 40f)
        } else {
            drawTime(canvas, positionLabel, start, 8f, 10f)
        }
        paint.color = if (dark) 0xFF50565B.toInt() else 0xFFE0E6E3.toInt()
        paint.strokeWidth = 3f
        canvas.drawLine(start, lineY, end, lineY, paint)
        paint.color = green
        canvas.drawLine(start, lineY, start + (end - start) * progress, lineY, paint)
        canvas.drawCircle(start + (end - start) * progress, lineY, 3f, paint)
        seekBounds.set(start * sx, (lineY - 9f) * sy, end * sx, (lineY + 10f) * sy)
        canvas.restore()
    }

    private fun drawRecord(canvas: Canvas, progress: Float, sx: Float, sy: Float) {
        val now = SystemClock.uptimeMillis()
        val visible = recordAnimationVisible()
        updateRecordRotation(now, visible && state.playing)
        paint.color = Color.rgb(21, 23, 28)
        canvas.drawCircle(58f, 80f, 54f, paint)
        paint.color = Color.rgb(194, 199, 207)
        canvas.drawCircle(58f, 80f, 51.5f, paint)
        paint.color = Color.rgb(42, 43, 51)
        // Rotate only the picture surface around the spindle, never the arm or controls.
        canvas.save()
        canvas.rotate(recordAngle, 58f, 80f)
        paint.shader = artworkShader
        canvas.drawCircle(58f, 80f, 50f, paint)
        paint.shader = null
        drawAnimatedArtwork(canvas, now)
        canvas.restore()
        if (artworkShader == null && recordAnimation == null) {
            paint.color = 0x556F7584
            paint.style = Paint.Style.STROKE; paint.strokeWidth = .6f
            recordGrooves.forEach { canvas.drawCircle(58f, 80f, it, paint) }
            paint.style = Paint.Style.FILL
        }
        // A translucent centre label and spindle leave the user's picture visible.
        paint.color = 0xCCE3DDE2.toInt()
        canvas.drawCircle(58f, 80f, 17f, paint)
        paint.color = 0x88998C9F.toInt()
        canvas.drawCircle(58f, 80f, 6f, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f
        paint.color = 0xAFFFFFFF.toInt()
        canvas.drawCircle(58f, 80f, 15f, paint)
        paint.color = 0xBB07C160.toInt(); paint.strokeWidth = 2f; paint.strokeCap = Paint.Cap.ROUND
        canvas.drawArc(6f, 28f, 110f, 132f, -90f, progress * 360f, false, paint)
        // A parked arm swings onto the record when playing and lifts away on pause.
        // The same arm is the control; no extra play/pause glyph covers the artwork.
        val arm = if (preview) armTarget else armPosition(now)
        canvas.save()
        canvas.rotate(-22f * (1f - arm), 104f, 32f)
        paint.color = 0xAA101217.toInt(); paint.strokeWidth = 5f
        paint.setShadowLayer(1.2f + (1f - arm) * 1.5f, 1f, 1f + (1f - arm) * 2f, 0x88000000.toInt())
        canvas.drawPath(armPath, paint)
        paint.clearShadowLayer()
        paint.color = Color.rgb(205, 211, 220); paint.strokeWidth = 2.6f
        canvas.drawPath(armPath, paint)
        paint.color = Color.WHITE; paint.strokeWidth = .7f
        canvas.drawPath(armPath, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(209, 213, 221)
        canvas.drawRoundRect(89f, 88f, 97f, 99f, 2f, 2f, paint)
        paint.color = Color.rgb(63, 66, 73)
        canvas.drawRoundRect(89.5f, 95f, 96.5f, 100f, 1f, 1f, paint)
        canvas.restore()
        paint.color = Color.rgb(43, 46, 54)
        canvas.drawCircle(104f, 32f, 6f, paint)
        paint.color = Color.rgb(212, 217, 224)
        canvas.drawCircle(104f, 32f, 3.8f, paint)
        paint.color = Color.rgb(97, 104, 114)
        canvas.drawCircle(104f, 32f, 1.3f, paint)
        playBounds.set(86f * sx, 25f * sy, 124f * sx, 104f * sy)
        seekBounds.set(4f * sx, 26f * sy, 112f * sx, 134f * sy)
        drawTime(canvas, positionLabel, 68f, 116f, 10f)
        drawClose(canvas, 108f, 12f, sx, sy)
        if ((visible && (state.playing || arm != armTarget)) ||
            (artworkAnimationVisible() && recordAnimation != null))
            postInvalidateOnAnimation()
    }

    @Suppress("DEPRECATION")
    private fun drawAnimatedArtwork(canvas: Canvas, now: Long) {
        val movie = recordAnimation ?: return
        updateArtworkTime(now, artworkAnimationVisible())
        val duration = movie.duration().coerceAtLeast(1)
        movie.setTime((artworkElapsed % duration).toInt())
        val scale = 100f / minOf(movie.width(), movie.height()).coerceAtLeast(1)
        canvas.save()
        canvas.clipPath(artworkClip)
        canvas.translate(58f - movie.width() * scale / 2f, 80f - movie.height() * scale / 2f)
        canvas.scale(scale, scale)
        movie.draw(canvas, 0f, 0f)
        canvas.restore()
    }

    private fun artworkAnimationVisible() = style == VoiceFloatingStyle.RECORD &&
        isAttachedToWindow && isShown && windowVisibility == VISIBLE

    private fun updateArtworkTime(now: Long, running: Boolean) {
        artworkFrameAt?.let { previous -> artworkElapsed += (now - previous).coerceAtLeast(0L) }
        artworkFrameAt = now.takeIf { running }
    }

    private fun recordAnimationVisible() = !preview && style == VoiceFloatingStyle.RECORD &&
        isAttachedToWindow && isShown && windowVisibility == VISIBLE

    private fun updateRecordRotation(now: Long, running: Boolean) {
        recordFrameAt?.let { previous ->
            val elapsed = (now - previous).coerceAtLeast(0L) % RECORD_REVOLUTION_MILLIS
            recordAngle = (recordAngle + elapsed * 360f / RECORD_REVOLUTION_MILLIS) % 360f
        }
        recordFrameAt = now.takeIf { running }
    }

    private fun armPosition(now: Long): Float {
        val fraction = ((now - armStarted).toFloat() / 320f).coerceIn(0f, 1f)
        val eased = fraction * fraction * (3f - 2f * fraction)
        return armFrom + (armTarget - armFrom) * eased
    }

    private fun drawTime(canvas: Canvas, label: String, left: Float, top: Float, size: Float,
                         maxWidth: Float = style.widthDp - left - 6f) {
        paint.style = Paint.Style.FILL; paint.textSize = size
        val textWidth = paint.measureText(label)
        if (textWidth > maxWidth - 12f) paint.textSize = size * (maxWidth - 12f) / textWidth
        val height = size + 8f
        val width = paint.measureText(label) + 12f
        timeBounds[timeCount++].set(left, top, left + width, top + height)
        paint.color = 0x88000000.toInt()
        canvas.drawRoundRect(left, top, left + width, top + height, height / 2f, height / 2f, paint)
        paint.color = Color.WHITE
        paint.getFontMetrics(timeMetrics)
        canvas.drawText(label, left + 6f, top + height / 2f - (timeMetrics.ascent + timeMetrics.descent) / 2f, paint)
    }

    private fun timeIndexAt(x: Float, y: Float): Int {
        if (width <= 0 || height <= 0) return -1
        val px = x * style.widthDp / width
        val py = y * style.heightDp / height
        for (index in 0 until timeCount) {
            val bounds = timeBounds[index]
            if (!bounds.contains(px, py)) continue
            val radius = (bounds.bottom - bounds.top) / 2f
            val dx = px - px.coerceIn(bounds.left + radius, bounds.right - radius)
            val dy = py - (bounds.top + bounds.bottom) / 2f
            if (dx * dx + dy * dy <= radius * radius) return index
        }
        return -1
    }

    private fun drawClose(canvas: Canvas, x: Float, y: Float, sx: Float, sy: Float) {
        paint.style = Paint.Style.FILL; paint.color = 0x88000000.toInt()
        canvas.drawCircle(x, y, 11f, paint)
        paint.color = Color.WHITE; paint.strokeWidth = 1.8f; paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(x - 4, y - 4, x + 4, y + 4, paint)
        canvas.drawLine(x + 4, y - 4, x - 4, y + 4, paint)
        closeBounds.set((x - 15) * sx, (y - 16) * sy, (x + 15) * sx, (y + 16) * sy)
    }

    private fun drawPlayback(canvas: Canvas, x: Float, y: Float, radius: Float, color: Int) {
        paint.color = color
        if (state.playing) {
            canvas.drawRoundRect(x - radius * .65f, y - radius, x - radius * .15f, y + radius, 1f, 1f, paint)
            canvas.drawRoundRect(x + radius * .15f, y - radius, x + radius * .65f, y + radius, 1f, 1f, paint)
        } else {
            val path = Path().apply {
                moveTo(x - radius * .5f, y - radius)
                lineTo(x - radius * .5f, y + radius)
                lineTo(x + radius, y)
                close()
            }
            canvas.drawPath(path, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (preview) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = true; dragging = false; moved = false
                downX = event.rawX; downY = event.rawY
                previousX = event.rawX; previousY = event.rawY
                pressedTime = timeIndexAt(event.x, event.y)
                main.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    onDrag(event.rawX - previousX, event.rawY - previousY)
                    previousX = event.rawX; previousY = event.rawY
                } else if (abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop) {
                    moved = true; main.removeCallbacks(longPress)
                }
            }
            MotionEvent.ACTION_UP -> {
                pressed = false; main.removeCallbacks(longPress)
                if (dragging) onDragEnd()
                else if (!moved) when {
                    // A time capsule takes priority over the record's larger seek
                    // region. Both ends of the tap must stay in the same capsule.
                    pressedTime >= 0 || timeIndexAt(event.x, event.y) >= 0 -> {
                        if (pressedTime >= 0 && pressedTime == timeIndexAt(event.x, event.y)) {
                            performClick()
                            onOpen()
                        }
                    }
                    closeBounds.contains(event.x, event.y) -> onClose()
                    playBounds.contains(event.x, event.y) -> onToggle()
                    seekBounds.contains(event.x, event.y) && state.duration > 0 -> {
                        val fraction = if (style == VoiceFloatingStyle.RECORD) {
                            val angle = kotlin.math.atan2((event.y / height * style.heightDp - 80f).toDouble(),
                                (event.x / width * style.widthDp - 58f).toDouble())
                            (((angle / (2 * Math.PI) + 1.25) % 1.0)).toFloat()
                        } else ((event.x - seekBounds.left) / seekBounds.width()).coerceIn(0f, 1f)
                        onSeek(fraction)
                    }
                }
                pressedTime = -1
                dragging = false; parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = false; main.removeCallbacks(longPress)
                pressedTime = -1
                if (dragging) onDragEnd()
                dragging = false; parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateArtworkTime(SystemClock.uptimeMillis(), artworkAnimationVisible())
        updateRecordRotation(SystemClock.uptimeMillis(), recordAnimationVisible() && state.playing)
        invalidate()
    }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateArtworkTime(SystemClock.uptimeMillis(), artworkAnimationVisible())
        updateRecordRotation(SystemClock.uptimeMillis(), recordAnimationVisible() && state.playing)
        invalidate()
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateArtworkTime(SystemClock.uptimeMillis(), artworkAnimationVisible())
        updateRecordRotation(SystemClock.uptimeMillis(), recordAnimationVisible() && state.playing)
        invalidate()
    }
    override fun onDetachedFromWindow() {
        updateArtworkTime(SystemClock.uptimeMillis(), false)
        updateRecordRotation(SystemClock.uptimeMillis(), false)
        pressed = false; main.removeCallbacks(longPress)
        pressedTime = -1
        super.onDetachedFromWindow()
    }
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(ACTION_TOGGLE, "播放或暂停"))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(ACTION_CLOSE, "关闭播放器"))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(ACTION_OPEN, "播放时间：返回完整面板"))
    }
    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean = when (action) {
        ACTION_TOGGLE -> { onToggle(); true }
        ACTION_CLOSE -> { onClose(); true }
        ACTION_OPEN -> { onOpen(); true }
        else -> super.performAccessibilityAction(action, arguments)
    }
    // Progress still paints at its original cadence; labels and accessibility change only per second.
    private fun updateTimeLabels(value: VoiceFloatingPlaybackSession.Snapshot): Boolean {
        val position = value.position.coerceAtLeast(0) / 1000
        val duration = value.duration.coerceAtLeast(0) / 1000
        if (position == positionSecond && duration == durationSecond) return false
        if (position != positionSecond) {
            positionSecond = position
            positionLabel = time(position)
        }
        if (duration != durationSecond) {
            durationSecond = duration
            durationLabel = time(duration)
        }
        combinedTimeLabel = "$positionLabel / $durationLabel"
        return true
    }
    private fun updateContentDescription() {
        contentDescription = "语音悬浮播放器，${if (state.playing) "正在播放" else "已暂停"}，" +
            "$combinedTimeLabel，" +
            (if (style == VoiceFloatingStyle.RECORD) "点击唱臂播放或暂停，" else "") + "点击时间胶囊返回面板，长按拖动"
    }
    private fun time(seconds: Int) = String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    private companion object {
        const val ACTION_TOGGLE = 0x48435631
        const val ACTION_CLOSE = 0x48435632
        const val ACTION_OPEN = 0x48435633
        const val RECORD_REVOLUTION_MILLIS = 12_000L
    }
}
