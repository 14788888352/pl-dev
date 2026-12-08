package t.mma.hooks.items.quoteai

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import kotlin.math.abs

/** A real, frame-by-frame bitmap wipe. This view owns only its sampled preview bitmaps. */
internal class QuoteAiCompareView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val frame = RectF()
    private val outline = Path()
    private val sourceRect = Rect()
    private val destinationRect = RectF()
    private val density = resources.displayMetrics.density
    private val motion = QuoteAiCompareMotion()
    private var original: Bitmap? = null
    private var result: Bitmap? = null
    private var animator: ValueAnimator? = null
    private var dragging = false
    private var downX = 0f
    private var moved = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var emptyMessage = "等待图片"
    private var lastReady = false

    val hasResult: Boolean get() = result?.isRecycled == false
    var maxPreviewHeight: Int = resources.displayMetrics.heightPixels
        private set

    fun setPreviewHeightLimit(pixels: Int, relayout: Boolean = true) {
        val next = pixels.coerceAtLeast(1)
        if (maxPreviewHeight != next) {
            maxPreviewHeight = next
            if (relayout) requestLayout() else forceLayout()
        }
    }

    fun previewSize(maxWidth: Int, maxHeight: Int): QuoteAiCompareGeometry.Size {
        val image = original?.takeUnless { it.isRecycled } ?: result?.takeUnless { it.isRecycled }
        return QuoteAiCompareGeometry.previewSize(image?.width ?: 0, image?.height ?: 0, maxWidth, maxHeight)
    }

    init {
        isFocusable = true
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        updateDescription()
    }

    fun setOriginal(bitmap: Bitmap?) {
        if (motion.released) { recycle(bitmap); return }
        if (original !== bitmap) { recycle(original); original = bitmap }
        updateDescription()
        if (width > 0 && height > 0) updateFrame()
        requestLayout()
        invalidate()
    }

    fun setResult(bitmap: Bitmap?) {
        if (motion.released) { recycle(bitmap); return }
        if (result !== bitmap) { recycle(result); result = bitmap }
        updateDescription()
        if (width > 0 && height > 0) updateFrame()
        requestLayout()
        invalidate()
    }

    fun setTaskState(busy: Boolean, ready: Boolean, emptyMessage: String) {
        val becameReady = ready && !lastReady
        lastReady = ready
        this.emptyMessage = emptyMessage
        motion.update(busy, becameReady)
        if (busy && motion.position !in .1f.. .9f) motion.move(.1f)
        syncAnimation()
        updateDescription()
        invalidate()
    }

    fun clearPreviews() {
        setOriginal(null)
        setResult(null)
        motion.move(.5f)
    }

    fun release() {
        motion.release()
        stopAnimation()
        dragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        recycle(original)
        recycle(result)
        original = null
        result = null
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        motion.attach()
        syncAnimation()
    }

    override fun onDetachedFromWindow() {
        motion.detach()
        dragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        stopAnimation()
        super.onDetachedFromWindow()
    }

    private fun syncAnimation() {
        if (motion.shouldAnimate && !dragging && windowVisibility == VISIBLE) {
            if (animator != null) return
            animator = ValueAnimator.ofFloat(.1f, .9f).apply {
                duration = 1600L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = LinearInterpolator()
                addUpdateListener { animation ->
                    motion.move(animation.animatedValue as Float)
                    postInvalidateOnAnimation()
                }
                start()
            }
        } else stopAnimation()
    }

    private fun stopAnimation() {
        animator?.apply { removeAllUpdateListeners(); cancel(); removeAllListeners() }
        animator = null
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        // View's constructor may dispatch visibility before Kotlin fields initialise.
        if (isAttachedToWindow) syncAnimation()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize((300 * density).toInt(), widthMeasureSpec).coerceAtLeast(1)
        val heightBound = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) maxPreviewHeight
            else minOf(maxPreviewHeight, MeasureSpec.getSize(heightMeasureSpec)).coerceAtLeast(1)
        val inset = (density * 2).toInt()
        val size = previewSize((width - paddingLeft - paddingRight - inset).coerceAtLeast(1),
            (heightBound - paddingTop - paddingBottom - inset).coerceAtLeast(1))
        val desiredHeight = (size.height + paddingTop + paddingBottom + inset).coerceAtMost(heightBound)
        setMeasuredDimension(width, resolveSize(desiredHeight, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateFrame()
    }

    private fun updateFrame() {
        val innerWidth = (width - paddingLeft - paddingRight).coerceAtLeast(1).toFloat()
        val innerHeight = (height - paddingTop - paddingBottom).coerceAtLeast(1).toFloat()
        val inset = minOf(density, (minOf(innerWidth, innerHeight) - 1f) / 2f)
        val availableWidth = innerWidth - inset * 2
        val availableHeight = innerHeight - inset * 2
        val image = original?.takeUnless { it.isRecycled } ?: result?.takeUnless { it.isRecycled }
        val fitted = QuoteAiCompareGeometry.fitCenter(image?.width ?: 4, image?.height ?: 3,
            QuoteAiCompareGeometry.Bounds(paddingLeft + inset, paddingTop + inset,
                paddingLeft + inset + availableWidth, paddingTop + inset + availableHeight))
        frame.set(fitted.left, fitted.top, fitted.right, fitted.bottom)
        outline.reset()
        outline.addRoundRect(frame, 20 * density, 20 * density, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (frame.width() <= 0f || frame.height() <= 0f) return
        val save = canvas.save()
        canvas.clipPath(outline)
        paint.color = 0x7a05070c
        paint.style = Paint.Style.FILL
        canvas.drawRect(frame, paint)
        val old = original?.takeUnless { it.isRecycled }
        val fresh = result?.takeUnless { it.isRecycled }
        if (old != null && fresh != null) {
            // Both images are fit-centred inside this exact same frame. Clip the
            // complete fitted image, rather than stretching either half of it.
            val wipe = QuoteAiCompareGeometry.wipe(bounds(), motion.position)
            drawBitmap(canvas, old)
            val clip = canvas.save()
            canvas.clipRect(wipe.result.left, wipe.result.top, wipe.result.right, wipe.result.bottom)
            paint.color = 0xff12141b.toInt()
            canvas.drawRect(frame, paint)
            drawBitmap(canvas, fresh)
            canvas.restoreToCount(clip)
            if (motion.position > .09f) badge(canvas, "新图", frame.left + 10 * density, false)
            if (motion.position < .91f) badge(canvas, "原图", frame.right - 10 * density, true)
        } else {
            (fresh ?: old)?.let { drawBitmap(canvas, it) }
            if (fresh != null || old != null) badge(canvas, if (fresh != null) "新图" else "原图", frame.left + 10 * density, false)
            else {
                paint.color = 0xffa6acbb.toInt()
                paint.textSize = 14 * resources.displayMetrics.scaledDensity
                paint.textAlign = Paint.Align.CENTER
                val baseline = frame.centerY() - (paint.ascent() + paint.descent()) / 2f
                canvas.drawText(emptyMessage, frame.centerX(), baseline, paint)
            }
        }
        if ((old != null && fresh != null) || motion.busy) drawDivider(canvas)
        if (motion.busy) drawBusy(canvas)
        canvas.restoreToCount(save)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density
        paint.color = 0x35ffffff
        canvas.drawRoundRect(frame, 20 * density, 20 * density, paint)
        paint.style = Paint.Style.FILL
    }

    private fun drawBitmap(canvas: Canvas, bitmap: Bitmap) {
        val fitted = QuoteAiCompareGeometry.fitCenter(bitmap.width, bitmap.height, bounds())
        sourceRect.set(0, 0, bitmap.width, bitmap.height)
        destinationRect.set(fitted.left, fitted.top, fitted.right, fitted.bottom)
        paint.color = Color.WHITE
        canvas.drawBitmap(bitmap, sourceRect, destinationRect, paint)
    }

    private fun drawDivider(canvas: Canvas) {
        val divider = QuoteAiCompareGeometry.wipe(bounds(), motion.position).dividerX
        paint.color = 0xe6ffffff.toInt()
        paint.strokeWidth = 2 * density
        canvas.drawLine(divider, frame.top, divider, frame.bottom, paint)
        val y = frame.centerY()
        paint.color = Color.WHITE
        canvas.drawCircle(divider, y, 17 * density, paint)
        paint.color = Color.BLACK
        paint.strokeWidth = 1.7f * density
        paint.strokeCap = Paint.Cap.ROUND
        // Reference handle: two inward arrows on offset rows, inside a white disc.
        val upper = y - 3 * density
        val lower = y + 3 * density
        canvas.drawLine(divider + 7 * density, upper, divider + density, upper, paint)
        canvas.drawLine(divider + density, upper, divider + 4 * density, upper - 3 * density, paint)
        canvas.drawLine(divider + density, upper, divider + 4 * density, upper + 3 * density, paint)
        canvas.drawLine(divider - 7 * density, lower, divider - density, lower, paint)
        canvas.drawLine(divider - density, lower, divider - 4 * density, lower - 3 * density, paint)
        canvas.drawLine(divider - density, lower, divider - 4 * density, lower + 3 * density, paint)
    }

    private fun drawBusy(canvas: Canvas) {
        val text = "处理中"
        paint.textSize = 13 * resources.displayMetrics.scaledDensity
        paint.textAlign = Paint.Align.CENTER
        val textWidth = paint.measureText(text)
        val half = textWidth / 2f + 13 * density
        val bottom = frame.bottom - 12 * density
        val top = bottom - (paint.descent() - paint.ascent()) - 14 * density
        paint.color = 0xc2171b26.toInt()
        canvas.drawRoundRect(frame.centerX() - half, top, frame.centerX() + half, bottom, 30 * density, 30 * density, paint)
        paint.color = Color.WHITE
        canvas.drawText(text, frame.centerX(), top + 7 * density - paint.ascent(), paint)
    }

    private fun badge(canvas: Canvas, text: String, x: Float, alignRight: Boolean) {
        paint.textSize = 12 * resources.displayMetrics.scaledDensity
        paint.textAlign = Paint.Align.LEFT
        val badgeWidth = paint.measureText(text) + 18 * density
        val left = if (alignRight) x - badgeWidth else x
        val top = frame.top + 10 * density
        val height = paint.descent() - paint.ascent() + 12 * density
        paint.color = 0xb3171b26.toInt()
        canvas.drawRoundRect(left, top, left + badgeWidth, top + height, 30 * density, 30 * density, paint)
        paint.color = Color.WHITE
        canvas.drawText(text, left + 9 * density, top + 6 * density - paint.ascent(), paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (motion.released || original == null || result == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!frame.contains(event.x, event.y)) return false
                dragging = true
                moved = false
                downX = event.x
                stopAnimation()
                parent?.requestDisallowInterceptTouchEvent(true)
                moveTo(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                if (abs(event.x - downX) > touchSlop) moved = true
                moveTo(event.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return false
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    moveTo(event.x)
                    if (!moved) performClick()
                }
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                updateDescription()
                syncAnimation()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (original != null && result != null && !motion.released &&
            (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            motion.move(motion.position + if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) .1f else -.1f)
            updateDescription()
            invalidate()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        if (original != null && result != null) {
            info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, 0f, 1f, motion.position)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (original != null && result != null && !motion.released &&
            (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            motion.move(motion.position + if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) .1f else -.1f)
            updateDescription()
            invalidate()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    private fun moveTo(x: Float) { motion.move(QuoteAiCompareGeometry.positionAt(bounds(), x)); invalidate() }
    private fun bounds() = QuoteAiCompareGeometry.Bounds(frame.left, frame.top, frame.right, frame.bottom)
    private fun updateDescription() {
        contentDescription = when {
            motion.busy -> "图片处理中。左右拖动可比较原图和新图"
            original != null && result != null -> "图片对比。左拖看原图，右拖看新图。当前新图显示${(motion.position * 100).toInt()}%"
            result != null -> "生成的新图预览"
            original != null -> "引用的原图预览，等待新图"
            else -> "图片预览，$emptyMessage"
        }
    }

    private fun recycle(bitmap: Bitmap?) { if (bitmap != null && !bitmap.isRecycled) bitmap.recycle() }
}
