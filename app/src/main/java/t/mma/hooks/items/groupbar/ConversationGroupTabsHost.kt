// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from WeKit 1970, e09e52aabbfbf8370c1b149371821c76258c6c5d.
package t.mma.hooks.items.groupbar

import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.content.Context
import kotlin.math.roundToInt
import kotlin.math.abs

/** A title-anchored sibling, never an adapter header appended after calendar/device cards. */
internal class ConversationGroupTabsHost(
    private val host: GroupBarHostProfile,
    private val conversationView: ViewGroup,
    content: View,
    private var pinned: Boolean,
    private val onContentOverlapChanged: (Boolean) -> Unit = {},
) : FrameLayout(conversationView.context), ViewTreeObserver.OnPreDrawListener {
    private val viewport = GroupBarViewport()
    private var observer: ViewTreeObserver? = null
    private val hostLocation = IntArray(2)
    private val parentLocation = IntArray(2)
    private val actionBarLocation = IntArray(2)
    private val touchLocation = IntArray(2)
    private val visibleBounds = Rect()
    private val recentBounds = Rect()
    private val barBounds = Rect()
    private var reservedHeight = 0
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val capsuleVerticalInset = ConversationGrouping.CAPSULE_VERTICAL_INSET_DP.dpToPx(context)
    private var contentOverlap = false
    private var pagingTransitionActive = false
    private var downEvent: MotionEvent? = null
    private var horizontalGesture = false
    private var childOwnsGesture = false
    private var forwardingScroll = false

    init {
        visibility = INVISIBLE
        isClickable = true
        accessibilityTraversalBefore = conversationView.id
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun install() {
        check(conversationView.layoutParams is ViewGroup.MarginLayoutParams)
        (conversationView.parent as ViewGroup).addView(
            this,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    fun dispose() {
        reserve(0)
        (parent as? ViewGroup)?.removeView(this)
    }

    fun recentPageVisible(
        header: View? = host.recentHeader(conversationView),
        bar: View? = host.actionBarView(conversationView),
    ): Boolean {
        if (header == null || !header.isShown || !header.getGlobalVisibleRect(recentBounds)) return false
        return bar == null || !bar.isShown || !bar.getGlobalVisibleRect(barBounds) ||
            recentBounds.bottom > barBounds.bottom + reservedHeight
    }

    fun setPinned(enabled: Boolean) {
        pinned = enabled
        if (!enabled) updateContentOverlap(false)
        // This overlay may be INVISIBLE while unpinned; invalidate the visible list instead.
        conversationView.invalidate()
    }

    fun setPagingTransitionActive(active: Boolean) {
        pagingTransitionActive = active
        if (!active) conversationView.invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observer = viewTreeObserver.also { it.addOnPreDrawListener(this) }
    }

    override fun onDetachedFromWindow() {
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        observer = null
        downEvent?.recycle()
        downEvent = null
        forwardingScroll = false
        updateContentOverlap(false)
        super.onDetachedFromWindow()
    }

    private fun reserve(pixels: Int): Boolean {
        val params = conversationView.layoutParams as? ViewGroup.MarginLayoutParams ?: return false
        val resized = pixels != reservedHeight
        reservedHeight = pixels
        val margin = viewport.margin(params.topMargin, pixels)
        if (margin == params.topMargin) return false
        params.topMargin = margin
        conversationView.layoutParams = params
        return resized
    }

    // Both hosts may keep the recent-mini-program container attached above the first
    // visible header. Ignore that container (including RecyclerView's wrapper), not the
    // ordinary headers after it. Never assume a fixed number of calendar/device rows.
    private fun firstContentTop(header: View?): Int? {
        var recent = header
        while (recent != null && recent.parent !== conversationView) recent = recent.parent as? View
        for (index in 0 until conversationView.childCount) {
            val child = conversationView.getChildAt(index)
            if (child !== recent && child.visibility == VISIBLE && child.height > 0) {
                return hostLocation[1] + child.top - conversationView.scrollY
            }
        }
        return null
    }

    override fun onPreDraw(): Boolean {
        // The live list is preparing the next group behind a frozen page. Retain the current
        // tab-bar anchor until that page is committed or the original scroll state is restored.
        if (pagingTransitionActive) return true
        val actionBar = host.actionBarView(conversationView)
        if (!conversationView.isShown || actionBar == null || !actionBar.isShown || actionBar.alpha == 0f || height == 0) {
            hideTabs()
            return true
        }
        // Defer this draw only when the newly measured bar changes the viewport. The
        // next layout has room for the first row even for an empty/short adapter.
        if (reserve(height)) return false
        val recent = host.recentHeader(conversationView)
        if (recentPageVisible(recent, actionBar)) {
            hideTabs()
            return true
        }

        val parentView = parent as ViewGroup
        conversationView.getLocationInWindow(hostLocation)
        parentView.getLocationInWindow(parentLocation)
        actionBar.getLocationInWindow(actionBarLocation)
        val actionBarBottom = actionBarLocation[1] + actionBar.height
        val firstTop = firstContentTop(recent)
        if (!pinned && host.firstVisiblePosition(conversationView) > host.headerCount(conversationView)) {
            hideTabs()
            return true
        }
        val top = viewport.top(actionBarBottom, firstTop, pinned)
        val contentWidth = conversationView.width - conversationView.paddingLeft - conversationView.paddingRight
        val clipTop = (actionBarBottom - top).coerceAtLeast(0)
        val clipBottom = minOf(height, hostLocation[1] + conversationView.height - conversationView.paddingBottom - top)
        if (contentWidth <= 0 || clipBottom <= clipTop) {
            hideTabs()
            return true
        }
        if (layoutParams.width != contentWidth) {
            layoutParams = layoutParams.apply { width = contentWidth }
        }
        x = (hostLocation[0] + conversationView.paddingLeft - parentLocation[0] + parentView.scrollX).toFloat()
        y = (top - parentLocation[1] + parentView.scrollY).toFloat()
        visibleBounds.set(0, clipTop, contentWidth, clipBottom)
        clipBounds = visibleBounds
        alpha = actionBar.alpha
        visibility = VISIBLE
        val capsuleBottom = minOf(height - capsuleVerticalInset, clipBottom)
        val overlapsConversations = firstTop != null && top + capsuleBottom > firstTop
        updateContentOverlap(
            pinned && capsuleBottom > maxOf(capsuleVerticalInset, clipTop) && overlapsConversations,
        )
        return true
    }

    private fun updateContentOverlap(overlaps: Boolean) {
        if (contentOverlap == overlaps) return
        contentOverlap = overlaps
        onContentOverlapChanged(overlaps)
    }

    private fun hideTabs() {
        updateContentOverlap(false)
        if (forwardingScroll) {
            // Keep the active touch target until UP/CANCEL, even when pulling the recent page
            // moves the tabs out of view. Changing visibility would cancel that native drag.
            visibleBounds.setEmpty()
            clipBounds = visibleBounds
            alpha = 0f
        } else {
            visibility = INVISIBLE
        }
    }

    // The overlay is a sibling of the list, so route vertical drags back to the native list.
    // Horizontal swipes, taps and long presses stay with the single Compose tab bar.
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        childOwnsGesture = disallowIntercept
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!visibleBounds.contains(event.x.toInt(), event.y.toInt())) return false
            if (ConversationGrouping.usesFloatingTabs) {
                val left = ConversationGrouping.CAPSULE_HORIZONTAL_INSET_DP.dpToPx(context).toFloat()
                val top = ConversationGrouping.CAPSULE_VERTICAL_INSET_DP.dpToPx(context).toFloat()
                val right = width - left
                val bottom = height - top
                if (event.x < left || event.x > right || event.y < top || event.y > bottom) return false
                val radius = minOf(right - left, bottom - top) / 2f
                val dx = event.x - event.x.coerceIn(left + radius, right - radius)
                val dy = event.y - event.y.coerceIn(top + radius, bottom - radius)
                // The corners and outer margins are transparent: let the parent hit the list below.
                if (dx * dx + dy * dy > radius * radius) return false
            }
            downEvent?.recycle()
            downEvent = MotionEvent.obtain(event)
            horizontalGesture = false
            childOwnsGesture = false
            forwardingScroll = false
        }
        val down = downEvent
        if (!forwardingScroll && !horizontalGesture && !childOwnsGesture && down != null &&
            event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount == 1
        ) {
            val dx = abs(event.rawX - down.rawX)
            val dy = abs(event.rawY - down.rawY)
            if (maxOf(dx, dy) > touchSlop) {
                if (dx >= dy) {
                    horizontalGesture = true
                } else {
                    val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    forwardingScroll = true
                    parent.requestDisallowInterceptTouchEvent(true)
                    forwardToList(down)
                }
            }
        }
        return try {
            if (forwardingScroll) {
                forwardToList(event)
                true
            } else {
                super.dispatchTouchEvent(event)
            }
        } finally {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                if (forwardingScroll) parent.requestDisallowInterceptTouchEvent(false)
                downEvent?.recycle()
                downEvent = null
                forwardingScroll = false
                conversationView.invalidate()
            }
        }
    }

    private fun forwardToList(event: MotionEvent) {
        getLocationInWindow(touchLocation)
        conversationView.getLocationInWindow(hostLocation)
        val forwarded = MotionEvent.obtain(event)
        try {
            forwarded.offsetLocation(
                (touchLocation[0] - hostLocation[0]).toFloat(),
                (touchLocation[1] - hostLocation[1]).toFloat(),
            )
            conversationView.dispatchTouchEvent(forwarded)
        } finally {
            forwarded.recycle()
        }
    }
}

private fun Int.dpToPx(context: Context) = (this * context.resources.displayMetrics.density).roundToInt()
