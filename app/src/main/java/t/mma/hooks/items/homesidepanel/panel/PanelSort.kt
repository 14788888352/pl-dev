package t.mma.hooks.items.homesidepanel.panel

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import t.mma.ui.miuix.SidePanelSettingsEditor.Session
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/** The continuous pointer belongs to the root, even if its add-page or lazy item leaves composition. */
internal class PanelSort {
    class Source(var move: PanelMove, var rect: Rect = Rect.Zero)
    class Target(val id: String, val parent: String?, var rect: Rect = Rect.Zero)
    val sources = mutableSetOf<Source>()
    val targets = mutableSetOf<Target>()
    var origin = Offset.Zero
    var height = 0
    var cursor by mutableStateOf(Offset.Zero)
    var moving by mutableStateOf<PanelMove?>(null)
    var over by mutableStateOf<Target?>(null)

    @Composable
    fun source(move: PanelMove): Modifier {
        val source = remember { Source(move) }
        SideEffect { source.move = move }
        DisposableEffect(source) { sources.add(source); onDispose { sources.remove(source) } }
        return Modifier.onGloballyPositioned { source.rect = it.boundsInRoot() }
    }

    @Composable
    fun target(id: String, parent: String? = null): Modifier {
        val target = remember(id, parent) { Target(id, parent) }
        DisposableEffect(target) { targets.add(target); onDispose { targets.remove(target) } }
        val outline = if (target === over) Modifier.border(2.dp, MiuixTheme.colorScheme.primary, RoundedCornerShape(16.dp))
            else Modifier
        return outline.onGloballyPositioned { target.rect = it.boundsInRoot() }
    }

    fun hit(move: PanelMove): Target? {
        val point = cursor + origin
        val options = targets.filter { move.isCard == (it.parent == null) && !it.rect.isEmpty }
        val nearest = options.minByOrNull {
            val box = it.rect
            (Offset(point.x.coerceIn(box.left, box.right), point.y.coerceIn(box.top, box.bottom)) - point).getDistanceSquared()
        }
        if (move is PanelMove.NewCard && nearest != null) {
            val afterLast = point.y >= nearest.rect.center.y
            if (afterLast) return options.filter { it.rect.top > nearest.rect.top }.minByOrNull { it.rect.top }
        }
        return nearest
    }
}

@Composable
internal fun PanelSortArea(drag: PanelSort, list: LazyListState, session: Session, content: @Composable () -> Unit) {
    val view = LocalView.current
    val haptics = LocalHapticFeedback.current
    val move = drag.moving
    val colors = MiuixTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    LaunchedEffect(move, list) {
        if (move == null) return@LaunchedEffect
        // Hit-test again on every scroll frame, including when the finger is stationary at the edge.
        val edge = 64f * view.resources.displayMetrics.density
        while (drag.moving === move) {
            withFrameNanos { }
            val y = drag.cursor.y
            val speed = when {
                y < edge -> y - edge
                y > drag.height - edge -> y + edge - drag.height
                else -> 0f
            }
            if (speed != 0f) list.scrollBy(speed.coerceIn(-edge, edge) / 6f)
            drag.over = drag.hit(move)
        }
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned {
        drag.origin = it.positionInRoot(); drag.height = it.size.height
    }.pointerInput(session, session.active) {
        if (!session.active) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val source = drag.sources.firstOrNull { it.rect.contains(down.position + drag.origin) }
                ?: return@awaitEachGesture
            val pressed = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            val state = session.editor ?: return@awaitEachGesture
            if (state.draft == null || state.saving || source !in drag.sources) return@awaitEachGesture
            val item = source.move
            view.parent?.requestDisallowInterceptTouchEvent(true)
            try {
                drag.cursor = pressed.position
                drag.moving = item
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                val destination = when (item) {
                    is PanelMove.NewCard -> PanelPage.EDIT
                    is PanelMove.NewAction -> PanelPage.DETAIL
                    else -> state.page
                }
                if (destination != state.page) session.update { copy(page = destination) }
                val dropped = drag(pressed.id) { change ->
                    drag.cursor = change.position
                    change.consume()
                }
                val target = drag.hit(item)
                session.update {
                    when {
                        page != destination -> this
                        !dropped -> copy(page = state.page)
                        else -> change { place(item, target?.id, target?.parent ?: state.selected) }
                    }
                }
            } finally {
                drag.moving = null
                drag.over = null
                view.parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
    }) {
        content()
        if (move != null) {
            Text(move.title, modifier = Modifier.offset {
                IntOffset(drag.cursor.x.roundToInt() - 42.dp.roundToPx(), drag.cursor.y.roundToInt() - 52.dp.roundToPx())
            }.shadow(8.dp, shape).background(colors.primary, shape).padding(14.dp), color = colors.onPrimary)
        }
    }
}
