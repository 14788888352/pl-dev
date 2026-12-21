// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from WeKit 1970 HomeSidePanelGestureState.
package t.mma.hooks.items.homesidepanel

import kotlin.math.abs

internal data class SidePanelGestureConfig(
    val drawerWidthFraction: Float = .84f,
    val touchSlopPx: Float = 8f,
    val horizontalDominance: Float = 1.15f,
    val openThreshold: Float = .38f,
    val velocityProjectionMs: Float = 160f,
)

internal enum class SidePanelGestureDecision { PASS, TRACKING, CONSUME }

/** Tracks the native pager's stream without claiming DOWN or stealing a child's MOVE. */
internal class SidePanelEdgeGesture(private val config: SidePanelGestureConfig = SidePanelGestureConfig()) {
    var progress = 0f
        private set
    private var selectedTab = 0
    private var tracking = false
    private var locked = false
    private var startX = 0f
    private var startY = 0f
    private var startProgress = 0f
    private var width = 1f
    private var lastX = 0f
    private var lastTime = 0L
    private var velocity = 0f
    val isTracking: Boolean get() = tracking

    fun setSelectedTab(index: Int) {
        selectedTab = index
        if (index != 0) close()
    }

    fun onDown(x: Float, y: Float, widthPx: Float, timeMs: Long) {
        width = widthPx.coerceAtLeast(1f)
        startX = x
        startY = y
        startProgress = progress
        lastX = x
        lastTime = timeMs
        velocity = 0f
        locked = false
        tracking = selectedTab == 0
    }

    fun onMove(x: Float, y: Float, timeMs: Long): SidePanelGestureDecision {
        if (!tracking) return SidePanelGestureDecision.PASS
        val dx = x - startX
        val dy = y - startY
        if (!locked) {
            if (abs(dx) < config.touchSlopPx && abs(dy) < config.touchSlopPx) return SidePanelGestureDecision.TRACKING
            if (abs(dy) > abs(dx) * config.horizontalDominance || progress <= .001f && dx <= 0f) {
                tracking = false
                return SidePanelGestureDecision.PASS
            }
            locked = true
        }
        velocity = (x - lastX) / (timeMs - lastTime).coerceAtLeast(1L)
        lastX = x
        lastTime = timeMs
        progress = (startProgress + dx / drawerWidth()).coerceIn(0f, 1f)
        return SidePanelGestureDecision.CONSUME
    }

    fun onUp(): Float = settle(progress + velocity * config.velocityProjectionMs / drawerWidth() >= config.openThreshold)
    fun onCancel(): Float = settle(progress >= config.openThreshold)
    fun snapTo(value: Float) { progress = value.coerceIn(0f, 1f) }
    fun close(): Float = settle(false)
    private fun drawerWidth() = (width * config.drawerWidthFraction).coerceAtLeast(1f)
    private fun settle(open: Boolean): Float {
        progress = if (open) 1f else 0f
        tracking = false
        locked = false
        velocity = 0f
        return progress
    }
}
