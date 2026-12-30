// SPDX-License-Identifier: GPL-3.0-or-later
// WeKit 1970 HomeSidePanel host, adapted to Hchat's existing Activity and content owners.
package t.mma.hooks.items.homesidepanel

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import t.mma.hooks.items.groupbar.ConversationGrouping
import t.mma.ui.miuix.SidePanelSettingsEditor
import t.mma.utils.HLog
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** One progress-driven negative-one screen; no eager card tree, edge overlay or legacy drawer. */
internal class HomeSidePanelDrawer(private val activity: Activity) {
    private val density = activity.resources.displayMetrics.density
    private val gesture = SidePanelEdgeGesture(SidePanelGestureConfig(touchSlopPx = 8f * density))
    private val wrapper = FrameLayout(activity)
    private val overlay = Overlay(activity)
    private val dim = View(activity)
    private val panel = FrameLayout(activity)
    private val outline = object : ViewOutlineProvider() {
        var radius = 0f
        override fun getOutline(view: View, result: Outline) { result.setRoundRect(0, 0, view.width, view.height, radius) }
    }
    private val content = HomeSidePanelHost {
        SidePanelSettingsEditor.mount(
            activity, panel, closePanel = { close(true) },
            closePanelAndThen = { afterClosed -> close(true, afterClosed) },
        )
    }
    private var decor: ViewGroup? = null
    private var nativeParent: FrameLayout? = null
    private var nativePager: ViewGroup? = null
    private var parentClipChildren = true
    private var parentClipToPadding = true
    private var enabled = false
    private var active = true
    private var attached = false
    private var dragging = false
    private var gestureStartX = 0f
    private var renderedProgress = 0f
    private var drawerWidth = 1
    private var animator: ValueAnimator? = null
    private var suppressBack = false
    private var wasVisible = false
    private var closing = false
    private val chrome = linkedMapOf<View, Transform>()
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncGeometry() }

    private data class Transform(
        val pivotX: Float, val pivotY: Float, val scaleX: Float, val scaleY: Float,
        val translationX: Float, val translationY: Float, val transformPivotX: Float, val transformPivotY: Float,
    )

    fun attachTo(root: ViewGroup, pager: ViewGroup): Boolean {
        if (attached) return nativePager === pager
        val parent = pager.parent as? FrameLayout ?: return false
        if (parent === root) return false
        attached = true
        decor = root
        nativeParent = parent
        nativePager = pager
        parentClipChildren = parent.clipChildren
        parentClipToPadding = parent.clipToPadding
        parent.clipChildren = false
        parent.clipToPadding = false
        wrapper.clipChildren = false
        wrapper.clipToPadding = false
        wrapper.outlineProvider = outline
        wrapper.clipToOutline = true
        while (parent.childCount > 0) {
            val child = parent.getChildAt(0)
            val params = child.layoutParams
            parent.removeViewAt(0)
            wrapper.addView(child, params)
        }
        parent.addView(wrapper, FrameLayout.LayoutParams(-1, -1))
        overlay.clipChildren = false
        overlay.clipToPadding = false
        overlay.visibility = View.GONE
        dim.setBackgroundColor(Color.BLACK)
        dim.alpha = 0f
        dim.setOnClickListener { handleBack() }
        panel.isClickable = true
        overlay.addView(dim, FrameLayout.LayoutParams(-1, -1))
        overlay.addView(panel, FrameLayout.LayoutParams(1, -1))
        root.addView(overlay, ViewGroup.LayoutParams(-1, -1))
        parent.addOnLayoutChangeListener(layoutListener)
        root.addOnLayoutChangeListener(layoutListener)
        syncGeometry()
        applyProgress(0f)
        return true
    }

    private fun syncGeometry() {
        if (!attached) return
        absorbStrayChildren()
        val width = nativeParent?.width?.takeIf { it > 0 } ?: return
        val next = (width * .84f).roundToInt().coerceAtLeast(1)
        if (next != drawerWidth) {
            drawerWidth = next
            panel.layoutParams = FrameLayout.LayoutParams(next, -1)
        }
        applyProgress(renderedProgress)
    }

    private fun absorbStrayChildren() {
        val parent = nativeParent ?: return
        var index = 0
        while (index < parent.childCount) {
            val child = parent.getChildAt(index)
            if (child === wrapper) { index++; continue }
            val params = child.layoutParams
            parent.removeViewAt(index)
            wrapper.addView(child, params)
        }
    }

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        gesture.setSelectedTab(if (value) 0 else -1)
        if (!value) close(false)
    }

    fun refresh() { if (isOpen()) content.refresh() }
    fun setActive(active: Boolean) { this.active = active; content.setActive(active && !closing) }
    fun isOpen(): Boolean = renderedProgress > .001f || dragging || animator != null && !closing
    fun blocksConversationGroupSwipe(): Boolean = renderedProgress > 0f || dragging
    fun toggle() { if (isOpen()) handleBack() else show(true) }

    fun show(animated: Boolean) {
        if (!attached || !enabled || activity.isFinishing || activity.isDestroyed) return
        closing = false
        animateTo(1f, animated)
    }

    fun close(animated: Boolean, afterClosed: (() -> Unit)? = null) {
        closing = true
        dragging = false
        nativeParent?.requestDisallowInterceptTouchEvent(false)
        gesture.close()
        animateTo(0f, animated, afterClosed)
    }

    fun handleBack(): Boolean {
        if (suppressBack) return true
        if (!isOpen() && !gesture.isTracking) return false
        if (content.handleBack()) {
            suppressBack = true
            overlay.postOnAnimation { suppressBack = false }
            return true
        }
        close(true)
        return true
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean =
        content.onActivityResult(requestCode, resultCode, data)

    fun onPagerChildClaimedGesture() {
        if (!dragging && gesture.isTracking) gesture.onCancel()
    }

    fun shouldDeferPagerInterception(event: MotionEvent): Boolean = enabled &&
        event.actionMasked == MotionEvent.ACTION_MOVE && !dragging && gesture.isTracking && event.x > gestureStartX

    fun onPagerTouch(event: MotionEvent): Boolean {
        if (!enabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { beginGesture(event); return false }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                gesture.onMove(event.x, event.y, event.eventTime)
                applyProgress(gesture.progress)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) { gesture.onCancel(); return false }
                val target = if (event.actionMasked == MotionEvent.ACTION_UP) gesture.onUp() else gesture.onCancel()
                dragging = false
                nativeParent?.requestDisallowInterceptTouchEvent(false)
                animateTo(target, true)
                return true
            }
        }
        return dragging
    }

    /** Called AFTER native dispatch, so Compose/list children get the claiming MOVE first. */
    fun onPagerTouchDispatched(event: MotionEvent, cancelHost: () -> Unit): Boolean {
        if (!enabled || event.actionMasked != MotionEvent.ACTION_MOVE || dragging) return false
        val pager = nativePager ?: return false
        if (ConversationGrouping.shouldDeferHomeSidePanel(pager, event)) { gesture.onCancel(); return false }
        if (gesture.onMove(event.x, event.y, event.eventTime) != SidePanelGestureDecision.CONSUME) return false
        dragging = true
        cancelHost()
        nativeParent?.requestDisallowInterceptTouchEvent(true)
        applyProgress(gesture.progress)
        return true
    }

    private fun beginGesture(event: MotionEvent) {
        animator?.cancel()
        animator = null
        syncGeometry()
        closing = false
        content.setActive(active)
        gestureStartX = event.x
        gesture.snapTo(renderedProgress)
        gesture.onDown(event.x, event.y, nativeParent?.width?.toFloat() ?: 1f, event.eventTime)
        dragging = false
    }

    private fun animateTo(target: Float, animated: Boolean, afterClosed: (() -> Unit)? = null) {
        animator?.cancel()
        animator = null
        if (!attached) return
        val from = renderedProgress
        closing = target == 0f
        if (closing) {
            // Original 3220 pixels stay mounted until p=0, while work stops at close start.
            // Older sessions deliberately keep their existing immediate-release contract.
            if (content.retainContentForClosingAnimation()) content.setActive(false) else releaseContent()
        }
        if (target > 0f && !ensureContent()) return
        if (!animated || abs(from - target) < .001f) {
            gesture.snapTo(target)
            applyProgress(target)
            afterClosed?.invoke()
            return
        }
        overlay.visibility = View.VISIBLE
        var canceled = false
        animator = ValueAnimator.ofFloat(from, target).apply {
            duration = (120f + 120f * abs(from - target)).roundToInt().toLong()
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { gesture.snapTo(it.animatedValue as Float); applyProgress(gesture.progress) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) { canceled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (canceled) return
                    gesture.snapTo(target)
                    applyProgress(target)
                    if (animator === animation) animator = null
                    afterClosed?.invoke()
                }
            })
            start()
        }
    }

    private fun ensureContent(): Boolean = try {
        content.setActive(active && !closing)
        content.open()
    } catch (error: Throwable) {
        HLog.e("[Hchat:HomeSidePanel] 负一屏内容创建失败", error)
        releaseContent()
        gesture.close()
        applyProgress(0f)
        false
    }

    private fun releaseContent() {
        try { content.close() } catch (error: Throwable) { HLog.e("[Hchat:HomeSidePanel] 负一屏内容释放失败", error) }
        if (panel.childCount > 0) panel.removeAllViews()
    }

    private fun applyProgress(progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        if (p > .001f && !closing && !ensureContent()) return
        renderedProgress = p
        if (p <= .001f && (wasVisible || closing)) releaseContent()
        wasVisible = p > .001f
        val eased = (1f - (1f - p).toDouble().pow(1.35).toFloat()).coerceIn(0f, 1f)
        wrapper.pivotX = wrapper.width / 2f
        wrapper.pivotY = wrapper.height / 2f
        wrapper.scaleX = 1f - .05f * eased
        wrapper.scaleY = wrapper.scaleX
        wrapper.translationX = (7f * density).roundToInt() * eased
        wrapper.translationY = (8f * density).roundToInt() * eased
        outline.radius = 28f * density * eased
        wrapper.invalidateOutline()
        applyExternalChrome(eased)
        dim.alpha = .52f * eased
        dim.isClickable = p > .001f
        panel.translationX = -drawerWidth * (1f - p)
        overlay.isClickable = p > .001f || dragging
        overlay.visibility = if (p > .001f || dragging) View.VISIBLE else View.GONE
        if (overlay.visibility == View.VISIBLE) overlay.bringToFront()
    }

    private fun applyExternalChrome(eased: Float) {
        if (eased == 0f) { restoreChrome(); return }
        val center = IntArray(2)
        nativeParent?.getLocationOnScreen(center)
        fun collect(view: View) {
            if (view === overlay || view === wrapper) return
            if (view.javaClass.name == "androidx.appcompat.widget.ActionBarContainer") {
                chrome.getOrPut(view) {
                    val location = IntArray(2)
                    view.getLocationOnScreen(location)
                    Transform(view.pivotX, view.pivotY, view.scaleX, view.scaleY, view.translationX, view.translationY,
                        center[0] + wrapper.width / 2f - location[0], center[1] + wrapper.height / 2f - location[1])
                }
            } else if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
        }
        decor?.let(::collect)
        chrome.forEach { (view, original) ->
            view.pivotX = original.transformPivotX
            view.pivotY = original.transformPivotY
            view.scaleX = original.scaleX * (1f - .05f * eased)
            view.scaleY = original.scaleY * (1f - .05f * eased)
            view.translationX = original.translationX + wrapper.translationX
            view.translationY = original.translationY + wrapper.translationY
        }
    }

    private fun restoreChrome() {
        chrome.forEach { (view, original) ->
            view.pivotX = original.pivotX; view.pivotY = original.pivotY
            view.scaleX = original.scaleX; view.scaleY = original.scaleY
            view.translationX = original.translationX; view.translationY = original.translationY
        }
        chrome.clear()
    }

    fun detach() {
        if (!attached) return
        close(false)
        attached = false
        animator?.cancel(); animator = null
        content.dispose()
        restoreChrome()
        val parent = nativeParent
        parent?.removeOnLayoutChangeListener(layoutListener)
        decor?.removeOnLayoutChangeListener(layoutListener)
        if (parent != null) {
            val wrapperIndex = parent.indexOfChild(wrapper).coerceAtLeast(0)
            parent.removeView(wrapper)
            var index = wrapperIndex
            while (wrapper.childCount > 0) {
                val child = wrapper.getChildAt(0)
                val params = child.layoutParams
                wrapper.removeViewAt(0)
                parent.addView(child, index.coerceAtMost(parent.childCount), params)
                index++
            }
            parent.clipChildren = parentClipChildren
            parent.clipToPadding = parentClipToPadding
        }
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        nativePager = null; nativeParent = null; decor = null
    }

    private inner class Overlay(context: Context) : FrameLayout(context) {
        // Tapping an in-flight animation must not strand the drawer halfway. Editors own
        // horizontal gestures, including sliders, selection handles and card reordering.
        private var childOwnsStream = false

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (!enabled) return false
            if (event.actionMasked == MotionEvent.ACTION_DOWN) childOwnsStream = animator != null || !content.canSwipeClose()
            if (childOwnsStream || !content.canSwipeClose()) return false
            return when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { beginGesture(event); false }
                MotionEvent.ACTION_MOVE -> {
                    if (gesture.onMove(event.x, event.y, event.eventTime) == SidePanelGestureDecision.CONSUME) {
                        dragging = true
                        nativeParent?.requestDisallowInterceptTouchEvent(true)
                        applyProgress(gesture.progress)
                        true
                    } else false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (!dragging) gesture.onCancel(); false }
                else -> false
            }
        }

        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
            if (disallowIntercept) onPagerChildClaimedGesture()
            super.requestDisallowInterceptTouchEvent(disallowIntercept)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!enabled) return false
            if (childOwnsStream || !content.canSwipeClose()) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> beginGesture(event)
                MotionEvent.ACTION_MOVE -> {
                    if (gesture.onMove(event.x, event.y, event.eventTime) == SidePanelGestureDecision.CONSUME) {
                        dragging = true
                        applyProgress(gesture.progress)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val target = if (event.actionMasked == MotionEvent.ACTION_UP) gesture.onUp() else gesture.onCancel()
                    dragging = false
                    nativeParent?.requestDisallowInterceptTouchEvent(false)
                    animateTo(target, true)
                }
            }
            return true
        }
    }
}
