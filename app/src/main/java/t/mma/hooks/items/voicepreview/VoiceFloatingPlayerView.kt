package t.mma.hooks.items.voicepreview

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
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
    RECORD("record", "唱片", 108, 126),
    BAR("bar", "横条", 316, 54);
    companion object {
        fun from(key: String?) = entries.firstOrNull { it.key == key } ?: STANDARD
    }
}

/** The preview and mounted player use this very same drawing; only mounted Views accept input. */
class VoiceFloatingPlayerView(context: Context, private val preview: Boolean = false) : View(context) {
    var style = VoiceFloatingStyle.STANDARD
        set(value) { field = value; requestLayout(); invalidate() }
    var state = VoiceFloatingPlaybackSession.Snapshot(loading = false)
        set(value) {
            field = value
            contentDescription = "语音悬浮播放器，${if (value.playing) "正在播放" else "已暂停"}，" +
                "${time(value.position)} / ${time(value.duration)}，点击返回面板，长按拖动"
            invalidate()
        }
    var onToggle: () -> Unit = {}
    var onClose: () -> Unit = {}
    var onOpen: () -> Unit = {}
    var onSeek: (Float) -> Unit = {}
    var onDrag: (Float, Float) -> Unit = { _, _ -> }
    var onDragEnd: () -> Unit = {}
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val main = Handler(Looper.getMainLooper())
    private val playBounds = RectF()
    private val closeBounds = RectF()
    private val seekBounds = RectF()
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
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        setMeasuredDimension(resolveSize((style.widthDp * density).toInt(), widthMeasureSpec),
            resolveSize((style.heightDp * density).toInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val sx = width.toFloat() / style.widthDp
        val sy = height.toFloat() / style.heightDp
        canvas.save()
        canvas.scale(sx, sy)
        val w = style.widthDp.toFloat()
        val h = style.heightDp.toFloat()
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val surface = if (dark) Color.rgb(39, 42, 46) else Color.WHITE
        val ink = if (dark) Color.rgb(242, 244, 247) else Color.rgb(39, 44, 50)
        val muted = if (dark) Color.rgb(169, 177, 183) else Color.rgb(116, 125, 134)
        val green = Color.rgb(7, 193, 96)
        val progress = if (state.duration > 0) state.position.toFloat().coerceIn(0f, state.duration.toFloat()) / state.duration else 0f
        paint.color = surface
        paint.setShadowLayer(3f, 0f, 1f, if (dark) 0x33000000 else 0x22000000)
        if (style == VoiceFloatingStyle.RECORD) canvas.drawCircle(54f, 54f, 50f, paint)
        else {
            val radius = if (style == VoiceFloatingStyle.CAPSULE) 29f else 16f
            canvas.drawRoundRect(2f, 2f, w - 2f, h - 2f, radius, radius, paint)
        }
        paint.clearShadowLayer()
        if (style == VoiceFloatingStyle.RECORD) {
            paint.color = Color.rgb(30, 33, 37)
            canvas.drawCircle(54f, 54f, 42f, paint)
            paint.color = Color.rgb(68, 71, 75)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f
            listOf(25f, 31f, 37f).forEach { canvas.drawCircle(54f, 54f, it, paint) }
            paint.color = if (dark) 0xFF50565B.toInt() else 0xFFDDE4E0.toInt()
            paint.strokeWidth = 3f
            canvas.drawCircle(54f, 54f, 46f, paint)
            paint.color = green; paint.strokeCap = Paint.Cap.ROUND
            canvas.drawArc(8f, 8f, 100f, 100f, -90f, progress * 360f, false, paint)
            paint.style = Paint.Style.FILL
            paint.color = green
            canvas.drawCircle(54f, 54f, 20f, paint)
            drawPlayback(canvas, 54f, 54f, 9f, Color.WHITE)
            playBounds.set(32f * sx, 32f * sy, 76f * sx, 76f * sy)
            seekBounds.set(7f * sx, 7f * sy, 101f * sx, 101f * sy)
            paint.color = ink; paint.textSize = 12f
            canvas.drawText(time(state.position), 39f, 120f, paint)
            drawClose(canvas, 96f, 12f, muted, sx, sy)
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
        drawClose(canvas, closeX, closeY, muted, sx, sy)
        val start = if (style == VoiceFloatingStyle.BAR) 94f else 59f
        val end = when (style) { VoiceFloatingStyle.STANDARD -> w - 18f; VoiceFloatingStyle.BAR -> w - 83f; else -> w - 39f }
        val lineY = if (style == VoiceFloatingStyle.STANDARD) 51f else h / 2f
        paint.color = ink; paint.textSize = 12f
        if (style == VoiceFloatingStyle.STANDARD) {
            val label = if (state.loading) "正在载入…" else if (state.failure.isNotEmpty()) "播放失败" else
                "${time(state.position)} / ${time(state.duration)}"
            canvas.drawText(label, start, 32f, paint)
        } else if (style == VoiceFloatingStyle.BAR) {
            paint.textSize = 10f
            canvas.drawText(time(state.position), 56f, 31f, paint)
            canvas.drawText(time(state.duration), w - 75f, 31f, paint)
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

    private fun drawClose(canvas: Canvas, x: Float, y: Float, color: Int, sx: Float, sy: Float) {
        paint.color = color; paint.strokeWidth = 1.8f; paint.strokeCap = Paint.Cap.ROUND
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
                    closeBounds.contains(event.x, event.y) -> onClose()
                    playBounds.contains(event.x, event.y) -> onToggle()
                    seekBounds.contains(event.x, event.y) && state.duration > 0 -> {
                        val fraction = if (style == VoiceFloatingStyle.RECORD) {
                            val angle = kotlin.math.atan2((event.y / height * style.heightDp - 54f).toDouble(),
                                (event.x / width * style.widthDp - 54f).toDouble())
                            (((angle / (2 * Math.PI) + 1.25) % 1.0)).toFloat()
                        } else ((event.x - seekBounds.left) / seekBounds.width()).coerceIn(0f, 1f)
                        onSeek(fraction)
                    }
                    else -> performClick()
                }
                dragging = false; parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = false; main.removeCallbacks(longPress)
                if (dragging) onDragEnd()
                dragging = false; parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); onOpen(); return true }
    override fun onDetachedFromWindow() {
        pressed = false; main.removeCallbacks(longPress)
        super.onDetachedFromWindow()
    }
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(ACTION_TOGGLE, "播放或暂停"))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(ACTION_CLOSE, "关闭播放器"))
    }
    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean = when (action) {
        ACTION_TOGGLE -> { onToggle(); true }
        ACTION_CLOSE -> { onClose(); true }
        else -> super.performAccessibilityAction(action, arguments)
    }
    private fun time(ms: Int) = String.format(Locale.US, "%d:%02d", ms.coerceAtLeast(0) / 60000, ms.coerceAtLeast(0) / 1000 % 60)
    private companion object { const val ACTION_TOGGLE = 0x48435631; const val ACTION_CLOSE = 0x48435632 }
}
