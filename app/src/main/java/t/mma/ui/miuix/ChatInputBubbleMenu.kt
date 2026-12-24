package t.mma.ui.miuix

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.lang.ref.WeakReference
import kotlin.math.ceil
import kotlin.math.roundToInt
import t.mma.hooks.items.chatinputmenu.ChatInputAction
import t.mma.utils.HLog

/** An in-window menu: the IME and native input remain where they were, with no second dialog/window. */
internal object ChatInputBubbleMenu {
    fun show(
        activity: Activity,
        anchor: View,
        actions: List<ChatInputAction>,
        onCancel: () -> Unit,
        onSelected: (Int) -> Unit,
        onDismiss: () -> Unit
    ): VoiceForwardMiuixDialog.DialogHandle? {
        val decor = activity.window?.decorView as? ViewGroup ?: return null
        if (activity.isFinishing || activity.isDestroyed || !anchor.isAttachedToWindow ||
            !anchor.isShown || anchor.windowToken != decor.windowToken) return null
        return BubbleSession(activity, decor, anchor, actions, onCancel, onSelected, onDismiss).also { it.mount() }
    }

    private class BubbleSession(
        private val activity: Activity,
        private val decor: ViewGroup,
        private val anchor: View,
        actions: List<ChatInputAction>,
        private val onCancel: () -> Unit,
        private val onSelected: (Int) -> Unit,
        private val onDismiss: () -> Unit
    ) : VoiceForwardMiuixDialog.DialogHandle, View.OnAttachStateChangeListener {
        private val density = activity.resources.displayMetrics.density
        private fun dp(value: Int) = (value * density).roundToInt()
        private val dark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        private val inkColor = if (dark) 0xffeef5f0.toInt() else 0xff1d3025.toInt()
        private val oldFocus = WeakReference(activity.currentFocus)
        private var closed = false
        private var exiting = false
        private var started = false
        private var selected: Int? = null
        private var observer: ViewTreeObserver? = null
        private var back: OnBackInvokedCallback? = null
        private var measureWidth = 0
        private var measureHeight = 0
        private var desiredHeight = 0
        private val labels = mutableListOf<TextView>()
        private val skin = BubbleDrawable(dp(28).toFloat(), dp(11).toFloat(), dark)
        private val root = MenuOverlay(activity) { dismiss() }.apply {
            tag = "Hchat:ChatInputBubbleMenu"
            isClickable = true
            // Modern back callbacks do not require taking focus from the editor/IME.
            isFocusableInTouchMode = Build.VERSION.SDK_INT < 33
            clipChildren = false
            clipToPadding = false
        }
        private val body = FrameLayout(activity).apply {
            background = skin
            elevation = dp(14).toFloat()
            alpha = 0f
            visibility = View.INVISIBLE
            isClickable = true
            clipChildren = false
            setPadding(dp(12), dp(12), dp(12), dp(23))
            if (Build.VERSION.SDK_INT >= 28) {
                outlineAmbientShadowColor = Color.argb(42, 0, 0, 0)
                outlineSpotShadowColor = Color.argb(52, 0, 0, 0)
                accessibilityPaneTitle = "聊天功能"
            }
        }
        private val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        private val layout = ViewTreeObserver.OnGlobalLayoutListener { alignSafely() }
        private val draw = ViewTreeObserver.OnPreDrawListener { alignSafely() }
        private val windowFocus = ViewTreeObserver.OnWindowFocusChangeListener { focused -> if (!focused) close() }

        init {
            actions.forEachIndexed { index, action ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(54)
                    setPadding(dp(18), dp(12), dp(18), dp(12))
                    background = capsule()
                    isFocusable = true
                    contentDescription = action.title
                    setOnClickListener { dismiss(index) }
                }
                row.addView(ActionIcon(activity, action, inkColor), LinearLayout.LayoutParams(dp(26), dp(26)))
                val label = TextView(activity).apply {
                    text = action.title
                    textSize = 17f
                    setTextColor(inkColor)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    includeFontPadding = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                labels += label
                row.addView(label, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (index > 0) topMargin = dp(10) })
            }
            if (actions.isEmpty()) list.addView(TextView(activity).apply {
                text = "暂无已启用的功能\n请在聊天输入栏菜单设置中开启"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(inkColor)
                setPadding(dp(12), dp(16), dp(12), dp(16))
            }, LinearLayout.LayoutParams(-1, -2))
            body.addView(ScrollView(activity).apply {
                isFillViewport = false
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                addView(list, FrameLayout.LayoutParams(-1, -2))
            }, FrameLayout.LayoutParams(-1, -2))
            root.addView(body, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
            root.setOnClickListener { dismiss() }
        }

        fun mount() {
            try {
                decor.addView(root, ViewGroup.LayoutParams(-1, -1))
                anchor.addOnAttachStateChangeListener(this)
                root.addOnAttachStateChangeListener(this)
                observer = root.viewTreeObserver.also {
                    it.addOnGlobalLayoutListener(layout)
                    it.addOnPreDrawListener(draw)
                    it.addOnWindowFocusChangeListener(windowFocus)
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    back = OnBackInvokedCallback { dismiss() }.also {
                        activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                            OnBackInvokedDispatcher.PRIORITY_OVERLAY, it)
                    }
                }
                if (Build.VERSION.SDK_INT < 33) root.requestFocus()
            } catch (error: Throwable) {
                close()
                throw error
            }
        }

        private fun capsule(): Drawable {
            val shape = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                if (dark) intArrayOf(0x994b5950.toInt(), 0x7339473f)
                else intArrayOf(0xb8ffffff.toInt(), 0x70ffffff)).apply {
                cornerRadius = dp(32).toFloat()
                setStroke(dp(1).coerceAtLeast(1), if (dark) 0x2effffff else 0x9effffff.toInt())
            }
            val mask = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(32).toFloat() }
            return RippleDrawable(ColorStateList.valueOf(if (dark) 0x25ffffff else 0x180b492c), shape, mask)
        }

        private fun alignSafely(): Boolean = try {
            align()
        } catch (error: Throwable) {
            HLog.e("[Hchat:输入栏菜单] 气泡定位失败", error)
            close()
            true
        }

        /** Runs before drawing as well as after layouts, so transformed/floating footers stay anchored. */
        private fun align(): Boolean {
            if (closed) return true
            if (activity.isFinishing || activity.isDestroyed || !anchor.isAttachedToWindow || !anchor.isShown ||
                anchor.windowToken != root.windowToken) { close(); return true }
            if (root.width <= 0 || root.height <= 0) return true
            val visible = Rect()
            if (!anchor.getGlobalVisibleRect(visible)) { close(); return true }
            val origin = IntArray(2).also(root::getLocationOnScreen)
            val frame = Rect().also(root::getWindowVisibleDisplayFrame)
            val safe = Rect(origin[0], origin[1], origin[0] + root.width, origin[1] + root.height)
            if (!frame.isEmpty && !safe.intersect(frame)) { close(); return true }
            if (Build.VERSION.SDK_INT >= 30) {
                val metrics = activity.windowManager.currentWindowMetrics
                val inset = (decor.rootWindowInsets ?: metrics.windowInsets).getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                val bounds = metrics.bounds
                if (!safe.intersect(bounds.left + inset.left, bounds.top + inset.top,
                        bounds.right - inset.right, bounds.bottom - inset.bottom)) { close(); return true }
            }
            safe.offset(-origin[0], -origin[1])
            val coords = IntArray(2).also(anchor::getLocationOnScreen)
            val target = ChatInputBubbleGeometry.Bounds(coords[0] - origin[0], coords[1] - origin[1],
                coords[0] - origin[0] + anchor.width, coords[1] - origin[1] + anchor.height)
            val available = ChatInputBubbleGeometry.Bounds(safe.left, safe.top, safe.right, safe.bottom)
            val naturalWidth = maxOf(dp(228), labels.maxOfOrNull {
                ceil(it.paint.measureText(it.text.toString())).toInt() + dp(98)
            } ?: 0).coerceAtMost(dp(336))
            val width = minOf(naturalWidth, (available.width - dp(24)).coerceAtLeast(1))
            if (measureWidth != width || measureHeight != available.height) {
                body.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(available.height, View.MeasureSpec.AT_MOST))
                desiredHeight = body.measuredHeight
                measureWidth = width
                measureHeight = available.height
            }
            val placement = ChatInputBubbleGeometry.place(available, target, width, desiredHeight,
                dp(12), dp(7), dp(11), dp(28)) ?: run { close(); return true }
            if (placement.height < dp(83)) { close(); return true } // Keep at least one usable touch row.
            val top = dp(12) + if (placement.above) 0 else dp(11)
            val bottom = dp(12) + if (placement.above) dp(11) else 0
            if (body.paddingTop != top) body.setPadding(dp(12), top, dp(12), bottom)
            if (skin.place(placement.above, placement.tipX)) body.invalidateOutline()
            body.translationX = placement.left.toFloat()
            body.translationY = placement.top.toFloat()
            body.pivotX = placement.pivotX
            body.pivotY = placement.pivotY
            val params = body.layoutParams
            if (params.width != placement.width || params.height != placement.height) {
                params.width = placement.width
                params.height = placement.height
                body.layoutParams = params
                return false // Wait for actual dimensions; never flash at the origin or the old height.
            }
            if (!started && body.width == placement.width && body.height == placement.height) {
                started = true
                body.visibility = View.VISIBLE
                body.scaleX = .12f
                body.scaleY = .12f
                body.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(230L)
                    .setInterpolator(DecelerateInterpolator(1.7f)).start()
            }
            return true
        }

        private fun dismiss(index: Int? = null) {
            if (closed || exiting) return
            exiting = true
            selected = index
            body.animate().cancel()
            if (!started) { finish(index); return }
            body.animate().alpha(0f).scaleX(.12f).scaleY(.12f).setDuration(130L)
                .setInterpolator(AccelerateInterpolator()).withEndAction { finish(selected) }.start()
        }

        override fun isShowing(): Boolean = !closed
        override fun close() = finish(null) // Lifecycle/config cancellation must remove the overlay immediately.
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = close()

        private fun finish(index: Int?) {
            if (closed) return
            closed = true
            body.animate().cancel()
            anchor.removeOnAttachStateChangeListener(this)
            root.removeOnAttachStateChangeListener(this)
            observer?.takeIf { it.isAlive }?.let {
                it.removeOnGlobalLayoutListener(layout)
                it.removeOnPreDrawListener(draw)
                it.removeOnWindowFocusChangeListener(windowFocus)
            }
            observer = null
            if (Build.VERSION.SDK_INT >= 33) back?.let {
                activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
            back = null
            val restoreFocus = root.hasFocus()
            (root.parent as? ViewGroup)?.removeView(root)
            if (restoreFocus && !activity.isFinishing && !activity.isDestroyed) {
                oldFocus.get()?.takeIf { it.isAttachedToWindow && it.isShown }?.requestFocus()
            }
            onDismiss()
            if (index == null) onCancel() else {
                // Fully unmount first, then let card sending / the system picker own the next frame.
                decor.postOnAnimation {
                    if (!activity.isFinishing && !activity.isDestroyed) onSelected(index) else onCancel()
                }
            }
        }
    }

    private class MenuOverlay(context: Context, private val dismiss: () -> Unit) : FrameLayout(context) {
        private var freshGesture = false
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) freshGesture = true
            if (!freshGesture) return true // Ignore the UP/MOVE which belongs to the activating long press.
            val handled = super.dispatchTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) freshGesture = false
            return handled
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dismiss()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean =
            if (keyCode == KeyEvent.KEYCODE_BACK) dispatchKeyEvent(event) else super.onKeyPreIme(keyCode, event)
    }

    private class BubbleDrawable(private val radius: Float, private val tail: Float, dark: Boolean) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) 0xcf27302a.toInt() else 0xa8eef6ef.toInt() }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dark) 0x38ffffff else 0x99ffffff.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
        private val shape = Path()
        private val surface = RectF()
        private var above = true
        private var tip = 0f
        fun place(nextAbove: Boolean, nextTip: Float): Boolean {
            if (above == nextAbove && tip == nextTip) return false
            above = nextAbove; tip = nextTip
            rebuild(); invalidateSelf()
            return true
        }
        override fun onBoundsChange(bounds: Rect) = rebuild()
        private fun rebuild() {
            surface.set(.5f, if (above) .5f else tail, bounds.width() - .5f,
                bounds.height() - if (above) tail else .5f)
            shape.reset()
            if (surface.width() <= 0 || surface.height() <= 0) return
            val corner = minOf(radius, surface.width() / 2, surface.height() / 2)
            shape.addRoundRect(surface, corner, corner, Path.Direction.CW)
            val triangle = Path()
            val y = if (above) surface.bottom else surface.top
            val direction = if (above) 1f else -1f
            val guard = minOf(corner + tail, surface.width() / 2)
            val base = tip.coerceIn(guard, surface.width() - guard)
            triangle.moveTo(base - tail, y - direction)
            triangle.quadTo(base - tail * .5f, y + direction * tail * .35f,
                tip - tail * .16f, y + direction * tail * .88f)
            triangle.quadTo(tip, y + direction * tail, tip + tail * .16f, y + direction * tail * .88f)
            triangle.quadTo(base + tail * .5f, y + direction * tail * .35f, base + tail, y - direction)
            triangle.close()
            shape.op(triangle, Path.Op.UNION) // One translucent fill, without a darker seam at the tail.
        }
        override fun draw(canvas: Canvas) { canvas.drawPath(shape, fill); canvas.drawPath(shape, edge) }
        override fun getOutline(outline: Outline) {
            if (surface.width() > 0 && surface.height() > 0) {
                outline.setRoundRect(surface.left.toInt(), surface.top.toInt(), surface.right.toInt(), surface.bottom.toInt(), radius)
                outline.alpha = .65f
            }
        }
        override fun setAlpha(alpha: Int) { fill.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(filter: ColorFilter?) { fill.colorFilter = filter; invalidateSelf() }
        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class ActionIcon(context: Context, private val action: ChatInputAction, color: Int) : View(context) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onDraw(canvas: Canvas) {
            val unit = minOf(width, height) / 24f
            ink.strokeWidth = 1.9f * unit
            when (action) {
                ChatInputAction.CARD -> {
                    canvas.drawRoundRect(2 * unit, 4 * unit, 22 * unit, 20 * unit, 3 * unit, 3 * unit, ink)
                    canvas.drawLine(3 * unit, 9 * unit, 21 * unit, 9 * unit, ink)
                    canvas.drawLine(6 * unit, 15 * unit, 12 * unit, 15 * unit, ink)
                }
                ChatInputAction.VOICE -> listOf(3, 6, 9, 5, 2).forEachIndexed { index, h ->
                    val x = (4 + index * 4) * unit
                    canvas.drawLine(x, (12 - h) * unit, x, (12 + h) * unit, ink)
                }
            }
        }
    }
}
