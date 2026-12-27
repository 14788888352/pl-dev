package t.mma.ui.miuix

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.graphics.drawable.GradientDrawable
import kotlin.math.*

/** Dedicated author-only surface; no chat hooks, database, shared preferences or global windows. */
internal class BranchAuthorsView(context: Context) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density
    private var authors: List<BranchAuthor> = emptyList()
    private var membersLoaded = false
    private var loading = true
    private val wall = HeartWall(context) { showProfile(it) }
    private var profile: View? = null
    private var crown: CrownPortrait? = null
    var onExit: () -> Unit = {}
    var onRetry: () -> Unit = {}
    private val status = label("正在加载合影…", 13f, 0xFFABA5A9.toInt()).apply {
        setPadding(dp(12f).toInt(), 0, dp(12f).toInt(), 0)
    }
    private val heading = label("合影留念", 18f, Color.WHITE).apply { typeface = Typeface.DEFAULT_BOLD }
    private val footer = label("点击头像查看昵称 · 双指缩放", 10f, 0xFFD49EB7.toInt()).apply {
        background = rounded(0xFF100D10.toInt(), 0xFF603447.toInt(), 40f)
        setPadding(dp(12f).toInt(), 0, dp(12f).toInt(), 0)
        contentDescription = "双指缩放、拖动查看合影；双击或点击此处复位"
        setOnClickListener { wall.reset() }
    }
    private val back = label("‹", 30f, 0xFFE8E4E5.toInt()).apply {
        background = rounded(0xFF242126.toInt(), Color.TRANSPARENT, 50f)
        contentDescription = "返回设置"
        setOnClickListener { onExit() }
    }
    private val memberPicker = label("成员", 13f, 0xFFB7AEB3.toInt()).apply {
        contentDescription = "按昵称选择分支作者"
        setOnClickListener { if (membersLoaded) showMemberList() }
    }

    init {
        // One rounded black card surrounds the heading, portraits and footer; no heart backdrop.
        background = rounded(0xFF09090B.toInt(), 0xFF37333B.toInt(), 22f)
        clipToOutline = true
        isClickable = true
        addView(wall, LayoutParams(-1, -1))
        addView(heading, LayoutParams(-1, dp(44f).toInt(), Gravity.TOP).apply { leftMargin = dp(52f).toInt(); rightMargin = dp(52f).toInt() })
        addView(back, LayoutParams(dp(34f).toInt(), dp(34f).toInt(), Gravity.TOP or Gravity.LEFT).apply { leftMargin = dp(8f).toInt(); topMargin = dp(5f).toInt() })
        addView(memberPicker, LayoutParams(dp(48f).toInt(), dp(44f).toInt(), Gravity.TOP or Gravity.RIGHT).apply { rightMargin = dp(3f).toInt() })
        addView(status, LayoutParams(-1, dp(64f).toInt(), Gravity.CENTER))
        addView(footer, LayoutParams(-2, dp(26f).toInt(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10f).toInt() })
        memberPicker.isEnabled = false
    }

    fun setMembers(members: List<BranchAuthor>) {
        if (membersLoaded && authors === members) return
        loading = false
        membersLoaded = true
        authors = members
        wall.setMembers(members)
        status.setOnClickListener(null)
        status.isClickable = false
        status.visibility = if (members.isEmpty()) View.VISIBLE else View.GONE
        status.text = if (members.isEmpty()) "暂无分支作者" else ""
        memberPicker.isEnabled = true
        memberPicker.contentDescription = "按昵称选择分支作者，共${members.size}人"
    }

    fun showLoading() {
        if (loading) return
        loading = true
        membersLoaded = false
        handleBack()
        wall.clear()
        authors = emptyList()
        memberPicker.isEnabled = false
        status.setOnClickListener(null)
        status.isClickable = false
        status.visibility = View.VISIBLE
        status.text = "正在加载合影…"
    }

    fun showError() {
        loading = false
        membersLoaded = false
        wall.clear()
        authors = emptyList()
        memberPicker.isEnabled = false
        status.visibility = View.VISIBLE
        status.text = "合影加载失败\n点击重试"
        status.setOnClickListener { showLoading(); onRetry() }
    }

    /** Native Dialog back delegates here; preserve wall transform while dismissing a profile. */
    fun handleBack(): Boolean {
        val current = profile ?: return false
        crown?.stop(); crown = null
        removeView(current); profile = null
        wall.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        return true
    }

    fun release() {
        handleBack()
        wall.clear()
        authors = emptyList()
        onExit = {}
        onRetry = {}
        status.setOnClickListener(null)
        status.isClickable = false
    }

    override fun onDetachedFromWindow() { crown?.stop(); super.onDetachedFromWindow() }

    private fun showProfile(author: BranchAuthor) {
        handleBack()
        val overlay = overlay()
        val cardWidth = min(dp(340f).toInt(), (width - dp(24f)).toInt()).coerceAtLeast(1)
        val portraitEdge = min(dp(148f), min(cardWidth * .48f, height * .38f)).coerceAtLeast(1f)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16f).toInt(), dp(12f).toInt(), dp(16f).toInt(), dp(12f).toInt())
            background = rounded(0xFF171419.toInt(), 0xFF6F5260.toInt(), 26f)
            isClickable = true
        }
        val portrait = CrownPortrait(context, author)
        crown = portrait
        card.addView(portrait, LinearLayout.LayoutParams(portraitEdge.toInt(), (portraitEdge * 208f / 190f).toInt()))
        card.addView(label(author.nickname, 20f, Color.WHITE).apply {
            typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(4f).toInt(), 0, dp(8f).toInt())
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(-1, -2))
        card.addView(label("分支作者", 12f, 0xFFE8C582.toInt()).apply {
            background = rounded(0xFF33281F.toInt(), 0xFF71583A.toInt(), 20f)
            setPadding(dp(16f).toInt(), dp(5f).toInt(), dp(16f).toInt(), dp(5f).toInt())
        }, LinearLayout.LayoutParams(-2, -2))
        card.addView(label("感谢相遇，一起留下这份合影", 12f, 0xFFAFA1AA.toInt()).apply {
            setPadding(0, dp(10f).toInt(), 0, dp(12f).toInt())
        }, LinearLayout.LayoutParams(-1, -2))
        card.addView(label("返回合影", 15f, 0xFFF2CCDA.toInt()).apply {
            background = rounded(0xFF38252F.toInt(), 0xFF704256.toInt(), 16f)
            setPadding(0, dp(10f).toInt(), 0, dp(10f).toInt())
            setOnClickListener { handleBack() }
        }, LinearLayout.LayoutParams(-1, -2))
        val scroll = boundedScroll(card, (height - dp(24f)).toInt())
        overlay.addView(scroll, LayoutParams(cardWidth, -2, Gravity.CENTER))
        addView(overlay, LayoutParams(-1, -1)); profile = overlay
        wall.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        portrait.announceForAccessibility("${author.nickname}，分支作者资料卡")
    }

    // Real text rows provide a TalkBack/large-crowd path without replacing canvas bubble hit targets.
    private fun showMemberList() {
        handleBack()
        val overlay = overlay()
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xFF171419.toInt(), 0xFF6F5260.toInt(), 22f)
            setPadding(dp(18f).toInt(), dp(12f).toInt(), dp(18f).toInt(), dp(12f).toInt())
            isClickable = true
        }
        list.addView(label("分支作者 · ${authors.size}人", 18f, Color.WHITE).apply { setPadding(0, dp(12f).toInt(), 0, dp(12f).toInt()) })
        for (author in authors) list.addView(label(author.nickname, 16f, 0xFFF2DCE5.toInt()).apply {
            minHeight = dp(52f).toInt(); setOnClickListener { showProfile(author) }
        }, LinearLayout.LayoutParams(-1, -2))
        list.addView(label("返回合影", 14f, 0xFFC9A6B6.toInt()).apply { minHeight = dp(48f).toInt(); setOnClickListener { handleBack() } })
        val cardWidth = min(dp(340f).toInt(), (width - dp(24f)).toInt()).coerceAtLeast(1)
        overlay.addView(boundedScroll(list, (height - dp(24f)).toInt()), LayoutParams(cardWidth, -2, Gravity.CENTER))
        addView(overlay, LayoutParams(-1, -1)); profile = overlay
        wall.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    /** Wrap short cards naturally; cap long content so the entire sheet remains scrollable. */
    private fun boundedScroll(content: View, maximumHeight: Int) = object : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(
                maximumHeight.coerceAtLeast(1), View.MeasureSpec.AT_MOST))
        }
    }.apply { isFillViewport = false; addView(content); isClickable = true }

    private fun overlay() = FrameLayout(context).apply {
        setBackgroundColor(0xC9000000.toInt()); isClickable = true; isFocusable = true
        setOnClickListener { handleBack() }
    }
    private fun label(value: String, size: Float, color: Int) = TextView(context).apply {
        text = value; textSize = size; gravity = Gravity.CENTER; setTextColor(color)
    }
    private fun rounded(fill: Int, stroke: Int, radius: Float) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius); setStroke(dp(1f).toInt().coerceAtLeast(1), stroke)
    }
}

private class HeartWall(context: Context, private val selected: (BranchAuthor) -> Unit) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val circle = Path()
    private val stage = RectF()
    private val dst = RectF()
    private val src = Rect()
    private val viewport = BranchAuthorViewport()
    private val seed = java.security.SecureRandom().nextLong()
    private var members = emptyList<BranchAuthor>()
    private var slots = emptyList<BranchAuthorLayout.AvatarSlot>()
    private var moved = false
    private var multiple = false
    private var downX = 0f
    private var downY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            multiple = true
            viewport.zoom(detector.scaleFactor, detector.focusX - stage.left, detector.focusY - stage.top)
            invalidate(); return true
        }
    })
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true
        override fun onScroll(first: MotionEvent?, current: MotionEvent, dx: Float, dy: Float): Boolean {
            if (!scale.isInProgress) { viewport.pan(-dx, -dy); invalidate() }
            return true
        }
        override fun onDoubleTap(event: MotionEvent): Boolean { reset(); return true }
        override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
            if (moved || multiple || !stage.contains(event.x, event.y)) return true
            val slot = slots.lastOrNull { viewport.hit(it, event.x - stage.left, event.y - stage.top) } ?: return true
            members.getOrNull(slot.memberIndex)?.let {
                performClick(); selected(it)
            }
            return true
        }
    })
    init { isClickable = true; contentDescription = "心形作者合影，双指缩放、拖动、双击复位；右上成员按钮可按昵称选择" }
    fun setMembers(values: List<BranchAuthor>) { members = values; arrange(); invalidate() }
    fun clear() { members = emptyList(); slots = emptyList(); invalidate() }
    fun reset() { viewport.reset(); invalidate(); announceForAccessibility("合影已复位") }
    private fun arrange() {
        val availableWidth = (width - 20f * density).coerceAtLeast(0f)
        val availableHeight = (height - 88f * density).coerceAtLeast(0f)
        val edge = min(availableWidth, availableHeight)
        stage.set((width - edge) / 2f, 46f * density + (availableHeight - edge) / 2f,
            (width + edge) / 2f, 46f * density + (availableHeight + edge) / 2f)
        viewport.resize(edge, edge)
        slots = BranchAuthorLayout.arrange(members.size, edge, edge, seed)
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); arrange() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Heart geometry positions portraits only; the empty wall is just the card's black surface.
        canvas.save(); canvas.clipRect(stage); canvas.translate(stage.left, stage.top)
        canvas.translate(viewport.offsetX, viewport.offsetY); canvas.scale(viewport.scale, viewport.scale)
        for (slot in slots) {
            val member = members.getOrNull(slot.memberIndex) ?: continue
            drawPortrait(canvas, paint, circle, src, dst, member, slot.x, slot.y, slot.radius)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = max(0.6f * density, slot.radius * .018f)
            paint.color = 0xFF9E9299.toInt(); canvas.drawCircle(slot.x, slot.y, slot.radius, paint)
        }
        canvas.restore()
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { moved = false; multiple = false; downX = event.x; downY = event.y; parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_POINTER_DOWN -> multiple = true
            MotionEvent.ACTION_MOVE -> if (hypot(event.x - downX, event.y - downY) > slop) moved = true
            MotionEvent.ACTION_CANCEL -> { moved = true; multiple = true; parent?.requestDisallowInterceptTouchEvent(false) }
            MotionEvent.ACTION_UP -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        scale.onTouchEvent(event); taps.onTouchEvent(event)
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun onDetachedFromWindow() {
        // Cancel GestureDetector's delayed single-tap work before discarding portraits.
        val now = android.os.SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0).let { taps.onTouchEvent(it); scale.onTouchEvent(it); it.recycle() }
        super.onDetachedFromWindow()
    }
}

private fun drawPortrait(canvas: Canvas, paint: Paint, clip: Path, src: Rect, dst: RectF, author: BranchAuthor,
                         x: Float, y: Float, radius: Float) {
    if (radius <= 0f) return
    paint.style = Paint.Style.FILL; paint.shader = null; paint.color = 0xFF343039.toInt()
    canvas.drawCircle(x, y, radius, paint)
    val image = author.bitmap
    if (image != null && !image.isRecycled) {
        canvas.save(); clip.rewind(); clip.addCircle(x, y, radius, Path.Direction.CW); canvas.clipPath(clip)
        val edge = min(image.width, image.height)
        src.set((image.width - edge) / 2, (image.height - edge) / 2, (image.width + edge) / 2, (image.height + edge) / 2)
        dst.set(x - radius, y - radius, x + radius, y + radius)
        canvas.drawBitmap(image, src, dst, paint); canvas.restore()
    } else {
        paint.color = 0xFFE5D9E0.toInt(); paint.textAlign = Paint.Align.CENTER; paint.textSize = radius * .8f
        val text = author.nickname.take(1)
        canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2, paint)
    }
}

private class CrownPortrait(context: Context, private val author: BranchAuthor) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = Path()
    private val crownPath = Path()
    private val dst = RectF()
    private val src = Rect()
    private val rimGradient = SweepGradient(0f, 0f,
        intArrayOf(0xFF9E6B31.toInt(), 0xFFFFE3A5.toInt(), 0xFFBF8B48.toInt(), 0xFFFFEBC2.toInt(), 0xFF9E6B31.toInt()), null)
    private val rimMatrix = Matrix()
    private var phase = 0f
    private var ticker: ValueAnimator? = null
    init { contentDescription = "${author.nickname}，动态皇冠头像框" }
    private fun updateAnimation() {
        val active = isAttachedToWindow && isShown && windowVisibility == VISIBLE && hasWindowFocus() && ValueAnimator.areAnimatorsEnabled()
        if (active && ticker == null) ticker = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2800; repeatCount = ValueAnimator.INFINITE
            addUpdateListener { phase = it.animatedValue as Float; invalidate() }; start()
        } else if (!active) stop()
    }
    fun stop() { ticker?.cancel(); ticker?.removeAllUpdateListeners(); ticker = null }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); updateAnimation() }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); updateAnimation() }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) { super.onWindowFocusChanged(hasWindowFocus); updateAnimation() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) { super.onVisibilityChanged(changedView, visibility); updateAnimation() }
    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = min(width * .36f, height * .33f); val x = width / 2f; val y = height * .58f
        paint.alpha = 255
        drawPortrait(canvas, paint, clip, src, dst, author, x, y, r)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = r * .065f
        // The origin-centered shader follows the portrait center without per-frame native objects.
        rimMatrix.setRotate(phase * 360f); rimMatrix.postTranslate(x, y)
        rimGradient.setLocalMatrix(rimMatrix); paint.shader = rimGradient
        canvas.drawCircle(x, y, r * 1.08f, paint); paint.shader = null
        val top = y - r * 1.43f
        crownPath.rewind(); crownPath.moveTo(x - r * .46f, top + r * .32f)
        crownPath.lineTo(x - r * .58f, top - r * .05f); crownPath.lineTo(x - r * .22f, top + r * .08f)
        crownPath.lineTo(x, top - r * .24f); crownPath.lineTo(x + r * .22f, top + r * .08f)
        crownPath.lineTo(x + r * .58f, top - r * .05f); crownPath.lineTo(x + r * .46f, top + r * .32f); crownPath.close()
        paint.style = Paint.Style.FILL; paint.color = 0xFFF2C875.toInt(); canvas.drawPath(crownPath, paint)
        paint.color = 0xFFFFEFBD.toInt(); canvas.drawRoundRect(x-r*.46f,top+r*.35f,x+r*.46f,top+r*.43f,r*.04f,r*.04f,paint)
        paint.color = 0xFFC56884.toInt(); canvas.drawCircle(x, top + r*.18f, r*.065f, paint)
        for (index in 0..4) {
            val angle = (phase * 2 * PI + index * 2 * PI / 5)
            val sx = x + cos(angle).toFloat() * r * 1.12f; val sy = y + sin(angle).toFloat() * r * 1.12f
            val arm = r * (.045f + .018f * sin(angle * 2).toFloat())
            paint.color = 0xFFFFEDC1.toInt(); paint.strokeWidth = r * .014f
            canvas.drawLine(sx - arm, sy, sx + arm, sy, paint); canvas.drawLine(sx, sy - arm, sx, sy + arm, paint)
        }
    }
}
