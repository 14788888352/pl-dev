package t.mma.ui.miuix

import android.app.Activity
import android.graphics.Rect
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.lang.ref.WeakReference
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Construct BEFORE the module overlay is mounted. Only a native main-content footer is retained. */
internal class MentionDialogAnchor(activity: Activity) {
    private val decor = WeakReference(activity.window.decorView)
    private val scope = WeakReference(activity.window.decorView.findViewById<View>(android.R.id.content))
    private val footer = WeakReference(capture(scope.get(), decor.get()))

    internal fun footerTopScreen(): Int? {
        val root = scope.get() ?: return null
        val window = decor.get() ?: return null
        val view = footer.get() ?: return null
        if (!isUsable(root, window) || !isUsable(view, window) ||
            !inside(root, window) || !inside(view, root)) return null
        val visible = Rect()
        if (!view.getGlobalVisibleRect(visible) || visible.width() <= 0 || visible.height() <= 0) return null
        return IntArray(2).also(view::getLocationOnScreen)[1]
    }

    private fun capture(root: View?, window: View?): View? {
        if (root == null || window == null || !isUsable(root, window)) return null
        val pending = ArrayDeque<View>()
        pending.add(root)
        var scanned = 0
        var chosen: View? = null
        var largest = 0L
        while (pending.isNotEmpty() && scanned++ < 2048) {
            val view = pending.removeFirst()
            val name = view.javaClass.name
            val tag = view.tag as? String
            if (!isUsable(view, window) || name.startsWith("androidx.compose.") ||
                name.contains("ComposeView") || tag?.startsWith("Hchat:") == true ||
                tag?.startsWith("Hchat_") == true) continue
            if (name == "com.tencent.mm.pluginsdk.ui.chat.ChatFooter") {
                val rect = Rect()
                val area = if (view.getGlobalVisibleRect(rect)) rect.width().toLong() * rect.height() else 0L
                if (area > largest) { largest = area; chosen = view }
                // A footer is the anchor, never a source of more footer candidates.
                continue
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) pending.add(view.getChildAt(index))
        }
        return chosen
    }

    private fun isUsable(view: View, window: View): Boolean =
        view.isAttachedToWindow && view.isShown && view.width > 0 && view.height > 0 &&
            window.windowToken != null && view.windowToken == window.windowToken

    private fun inside(view: View, ancestor: View): Boolean {
        var current: View? = view
        var depth = 0
        while (current != null && depth++ < 128) {
            if (current === ancestor) return true
            current = current.parent as? View
        }
        return false
    }
}

/** Screen-coordinate integer policy, independent of Compose measurement and previous placements. */
internal object MentionDialogGeometry {
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right.toLong() - left).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val height: Int get() = (bottom.toLong() - top).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val valid: Boolean get() = right > left && bottom > top
    }
    data class Insets(val left: Int, val top: Int, val right: Int, val bottom: Int)
    data class Placement(val bounds: Bounds, val anchored: Boolean, val centered: Boolean)

    private fun bounded(value: Long): Int = value.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
    private fun intersection(first: Bounds, other: Bounds): Bounds? {
        val result = Bounds(maxOf(first.left, other.left), maxOf(first.top, other.top),
            minOf(first.right, other.right), minOf(first.bottom, other.bottom))
        return result.takeIf { it.valid }
    }

    fun available(viewport: Bounds, visibleFrame: Bounds?, window: Bounds?, insets: Insets?): Bounds? {
        if (!viewport.valid) return null
        var result = viewport
        if (window?.valid == true && insets != null) {
            // Insets belong to the UNRESIZED WindowMetrics frame, not the already-resized Compose root.
            val safe = Bounds(bounded(window.left.toLong() + insets.left.coerceAtLeast(0)),
                bounded(window.top.toLong() + insets.top.coerceAtLeast(0)),
                bounded(window.right.toLong() - insets.right.coerceAtLeast(0)),
                bounded(window.bottom.toLong() - insets.bottom.coerceAtLeast(0)))
            result = intersection(result, safe) ?: return null
        }
        if (visibleFrame?.valid == true) result = intersection(result, visibleFrame) ?: return null
        return result
    }

    fun place(available: Bounds, footerTop: Int?, gap: Int, fallbackReserve: Int, minimumHeight: Int): Placement? {
        if (!available.valid) return null
        val horizontalGap = gap.coerceAtLeast(0).coerceAtMost((available.width - 1) / 2)
        val verticalGap = gap.coerceAtLeast(0).coerceAtMost((available.height - 1) / 2)
        val inner = Bounds(available.left + horizontalGap, available.top + verticalGap,
            available.right - horizontalGap, available.bottom - verticalGap)
        val minimum = minimumHeight.coerceAtLeast(1).coerceAtMost(inner.height)
        if (footerTop != null) {
            val bottom = minOf(inner.bottom, bounded(footerTop.toLong() - gap.coerceAtLeast(0)))
            if (bottom.toLong() - inner.top >= minimum) {
                return Placement(inner.copy(bottom = bottom), anchored = true, centered = false)
            }
            // An abnormally high footer leaves less than the measured shell and a small viewport.
            // Use the safe window center rather than clipping controls above the window's top edge.
            return Placement(inner, anchored = false, centered = true)
        }
        val reserve = fallbackReserve.coerceAtLeast(0).coerceAtMost((inner.height - minimum).coerceAtLeast(0))
        return Placement(inner.copy(bottom = inner.bottom - reserve), anchored = false, centered = false)
    }

    fun bodyHeight(surfaceHeight: Int, measuredChrome: Int, scrollableMinimum: Int): Int =
        maxOf((surfaceHeight.toLong() - measuredChrome.coerceAtLeast(0)).coerceAtLeast(1L),
            scrollableMinimum.coerceAtLeast(1).toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/** A finite child budget; the shell provides a second bounded scroll viewport on very short windows. */
internal val LocalMentionDialogMaxHeight = staticCompositionLocalOf<Dp> { 280.dp }

private data class MentionDialogViewport(
    val frame: MentionDialogGeometry.Bounds?,
    val window: MentionDialogGeometry.Bounds?,
    val insets: MentionDialogGeometry.Insets?,
    val footerTop: Int?,
    val windowOrigin: IntOffset
)

private fun Rect.mentionBounds() = MentionDialogGeometry.Bounds(left, top, right, bottom)

private fun mentionViewport(activity: Activity, view: View, anchor: MentionDialogAnchor): MentionDialogViewport? {
    if (activity.isFinishing || activity.isDestroyed || !view.isAttachedToWindow) return null
    val frame = Rect().also(view::getWindowVisibleDisplayFrame).mentionBounds().takeIf { it.valid }
    var window: MentionDialogGeometry.Bounds? = null
    var insets: MentionDialogGeometry.Insets? = null
    if (Build.VERSION.SDK_INT >= 30) {
        val metrics = activity.windowManager.currentWindowMetrics
        window = metrics.bounds.mentionBounds()
        val types = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
        val currentInsets = (activity.window.decorView.rootWindowInsets ?: metrics.windowInsets).getInsets(types)
        insets = MentionDialogGeometry.Insets(currentInsets.left, currentInsets.top, currentInsets.right, currentInsets.bottom)
    }
    // API 27–29: the main-window visible frame already contains keyboard/system-bar occlusion.
    val screen = IntArray(2).also(view::getLocationOnScreen)
    val local = IntArray(2).also(view::getLocationInWindow)
    return MentionDialogViewport(frame, window, insets, anchor.footerTopScreen(),
        IntOffset(screen[0] - local[0], screen[1] - local[1]))
}

@Composable
internal fun AnchoredMentionDialog(
    activity: Activity,
    anchor: MentionDialogAnchor,
    title: String,
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    val density = LocalDensity.current
    var viewport by remember(activity, view, anchor) { mutableStateOf<MentionDialogViewport?>(null) }
    var positionInRootWindow by remember(view) { mutableStateOf<IntOffset?>(null) }
    var size by remember(view) { mutableStateOf(IntSize.Zero) }
    var titleHeight by remember(title, density) { mutableStateOf(with(density) { 40.dp.roundToPx() }) }

    DisposableEffect(activity, view, anchor) {
        var disposed = false
        var observer: ViewTreeObserver? = null
        fun update() {
            if (!disposed) viewport = mentionViewport(activity, view, anchor)
        }
        val globalLayout = ViewTreeObserver.OnGlobalLayoutListener { update() }
        val preDraw = ViewTreeObserver.OnPreDrawListener { update(); true }
        fun detachObserver() {
            observer?.takeIf { it.isAlive }?.let {
                it.removeOnGlobalLayoutListener(globalLayout)
                it.removeOnPreDrawListener(preDraw)
            }
            observer = null
        }
        fun attachObserver() {
            if (disposed) return
            val current = view.viewTreeObserver
            if (observer !== current) {
                detachObserver()
                if (current.isAlive) {
                    current.addOnGlobalLayoutListener(globalLayout)
                    current.addOnPreDrawListener(preDraw)
                    observer = current
                }
            }
            update()
        }
        val attached = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { attachObserver() }
            override fun onViewDetachedFromWindow(v: View) {
                detachObserver()
                if (!disposed) viewport = null
            }
        }
        val initial = Runnable { if (!disposed) attachObserver() }
        view.addOnAttachStateChangeListener(attached)
        if (view.isAttachedToWindow) attachObserver() else view.post(initial)
        onDispose {
            disposed = true
            view.removeCallbacks(initial)
            view.removeOnAttachStateChangeListener(attached)
            detachObserver()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.windowDimming)
        .pointerInput(onDismissRequest) { detectTapGestures { onDismissRequest() } }
        .onSizeChanged { size = it }
        .onGloballyPositioned { coordinates ->
            val position: Offset = coordinates.positionInWindow()
            positionInRootWindow = IntOffset(position.x.roundToInt(), position.y.roundToInt())
        }) {
        val current = viewport
        val local = positionInRootWindow
        val start = if (local != null && current != null) current.windowOrigin + local else null
        // Mount invisibly until this overlay has a real origin/size; no bottom-edge first-frame flash.
        if (start != null && current != null && size.width > 0 && size.height > 0) {
            val bounds = MentionDialogGeometry.Bounds(start.x, start.y, start.x + size.width, start.y + size.height)
            val available = MentionDialogGeometry.available(bounds, current.frame, current.window, current.insets)
            val gap = with(density) { 12.dp.roundToPx() }
            val padding = with(density) { 48.dp.roundToPx() }
            val chrome = padding + if (title.isNotBlank()) titleHeight else 0
            val placement = available?.let { MentionDialogGeometry.place(it, current.footerTop, gap,
                with(density) { 72.dp.roundToPx() }, chrome + with(density) { 48.dp.roundToPx() }) }
            if (placement != null) {
                val region = placement.bounds
                val body = MentionDialogGeometry.bodyHeight(region.height, chrome,
                    with(density) { (280.dp * density.fontScale.coerceAtLeast(1f)).roundToPx() })
                Box(Modifier.offset { IntOffset(region.left - start.x, region.top - start.y) }
                    .size(with(density) { region.width.toDp() }, with(density) { region.height.toDp() }),
                    contentAlignment = if (placement.centered) Alignment.Center else Alignment.BottomCenter) {
                    Column(Modifier.widthIn(max = 420.dp).fillMaxWidth()
                        .heightIn(max = with(density) { region.height.toDp() })
                        .pointerInput(Unit) { detectTapGestures { } }
                        .clip(RoundedCornerShape(32.dp)).background(MiuixTheme.colorScheme.background)
                        .verticalScroll(rememberScrollState()).padding(24.dp)) {
                        if (title.isNotBlank()) Text(title, color = MiuixTheme.colorScheme.onBackground,
                            fontSize = 20.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().onSizeChanged { titleHeight = it.height }.padding(bottom = 12.dp))
                        CompositionLocalProvider(LocalMentionDialogMaxHeight provides with(density) { body.toDp() }) {
                            content()
                        }
                    }
                }
            }
        }
    }
}
