#!/usr/bin/env python3
"""Execute complete production BubbleSession and geometry with deterministic UI doubles.

Count Rect construction and array identities over stable preDraw callbacks; also
inspect JVM bytecode to verify align has no int-array allocation instructions.
Compare against the previous allocating align over moving/resized windows, IME,
cutouts and legacy API levels. Negative controls run by default. Uses the existing
JAVA_HOME/KOTLIN_LIB_DIR helper and HCHAT_TEST_TMP (or checkout root) for temp files.
This is a geometry/lifecycle test, not Android rendering or a vsync benchmark.
"""
from pathlib import Path
import hashlib
import os
import re
import subprocess
import tempfile

from check_folded_header_sdk import compile_kotlin, write_stubs


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/ui/miuix/ChatInputBubbleMenu.kt"
GEOMETRY = SOURCE.with_name("ChatInputBubbleGeometry.kt")


def block(text, marker):
    first = text.index(marker)
    opening = text.index("{", first)
    level = 1
    at = opening + 1
    while level:
        level += (text[at] == "{") - (text[at] == "}")
        at += 1
    return text[first:at]


def replace_one(text, old, new):
    assert text.count(old) == 1, old
    return text.replace(old, new, 1)


def production_sessions(source):
    session = block(source, "    private class BubbleSession(")
    baseline = session
    for field in (
        "        private val visibleRect = Rect()\n",
        "        private val windowFrame = Rect()\n",
        "        private val safeRect = Rect()\n",
        "        private val rootLocation = IntArray(2)\n",
        "        private val anchorLocation = IntArray(2)\n",
    ):
        baseline = replace_one(baseline, field, "")
    for cached, original in (
        ("val visible = visibleRect", "val visible = Rect()"),
        ("val origin = rootLocation.also(root::getLocationOnScreen)",
         "val origin = IntArray(2).also(root::getLocationOnScreen)"),
        ("val frame = windowFrame.also(root::getWindowVisibleDisplayFrame)",
         "val frame = Rect().also(root::getWindowVisibleDisplayFrame)"),
        ("val safe = safeRect.apply { set(origin[0], origin[1], origin[0] + root.width, origin[1] + root.height) }",
         "val safe = Rect(origin[0], origin[1], origin[0] + root.width, origin[1] + root.height)"),
        ("val coords = anchorLocation.also(anchor::getLocationOnScreen)",
         "val coords = IntArray(2).also(anchor::getLocationOnScreen)"),
    ):
        baseline = replace_one(baseline, cached, original)
    stale_safe = replace_one(session,
        "safeRect.apply { set(origin[0], origin[1], origin[0] + root.width, origin[1] + root.height) }",
        "safeRect.apply { if (isEmpty) set(origin[0], origin[1], origin[0] + root.width, origin[1] + root.height) }")
    stale_root = replace_one(session, "rootLocation.also(root::getLocationOnScreen)", "rootLocation")
    stale_anchor = replace_one(session, "anchorLocation.also(anchor::getLocationOnScreen)", "anchorLocation")
    variants = {"CachedSession": session, "OriginalSession": baseline,
                "StaleSafeSession": stale_safe, "StaleRootSession": stale_root,
                "StaleAnchorSession": stale_anchor}
    return ("package t.mma.ui.miuix\nimport java.lang.ref.WeakReference\nimport kotlin.math.*\n" +
            "\n".join(replace_one(value, "private class BubbleSession", f"class {name}")
                       for name, value in variants.items()))


DOUBLES = """package t.mma.ui.miuix
import java.util.IdentityHashMap

class Rect(var left: Int = 0, var top: Int = 0, var right: Int = 0, var bottom: Int = 0) {
    init { created++ }
    val isEmpty get() = left >= right || top >= bottom
    fun set(l: Int, t: Int, r: Int, b: Int) { left = l; top = t; right = r; bottom = b }
    fun offset(x: Int, y: Int) { left += x; right += x; top += y; bottom += y }
    fun intersect(rect: Rect) = intersect(rect.left, rect.top, rect.right, rect.bottom)
    fun intersect(l: Int, t: Int, r: Int, b: Int): Boolean {
        if (left >= r || l >= right || top >= b || t >= bottom) return false
        set(maxOf(left, l), maxOf(top, t), minOf(right, r), minOf(bottom, b)); return true
    }
    companion object { var created = 0 }
}
class Metrics { var density = 1f }
class Configuration { var uiMode = 0
    companion object { const val UI_MODE_NIGHT_MASK = 48; const val UI_MODE_NIGHT_YES = 32 }
}
class Resources { val displayMetrics = Metrics(); val configuration = Configuration() }
open class Context { val resources = Resources() }
class Activity : Context() {
    var isFinishing = false; var isDestroyed = false; var currentFocus: View? = null
    val windowManager = WindowManager(); val onBackInvokedDispatcher = OnBackInvokedDispatcher()
}
data class Insets(val left: Int, val top: Int, val right: Int, val bottom: Int)
class WindowInsets(var value: Insets = Insets(0, 24, 0, 50)) {
    var reads = 0
    fun getInsets(mask: Int): Insets { check(mask == 7); reads++; return value }
    object Type { fun systemBars() = 1; fun displayCutout() = 2; fun ime() = 4 }
}
class WindowMetrics { val bounds = Rect(0, 0, 400, 900); val windowInsets = WindowInsets() }
class WindowManager { val metrics = WindowMetrics(); var queries = 0
    val currentWindowMetrics get() = metrics.also { queries++ }
}
object Build { object VERSION { var SDK_INT = 36 } }
fun interface OnBackInvokedCallback { fun onBackInvoked() }
class OnBackInvokedDispatcher {
    val callbacks = mutableSetOf<OnBackInvokedCallback>()
    fun registerOnBackInvokedCallback(priority: Int, callback: OnBackInvokedCallback) { callbacks += callback }
    fun unregisterOnBackInvokedCallback(callback: OnBackInvokedCallback) { callbacks -= callback }
    companion object { const val PRIORITY_OVERLAY = 1 }
}
class ViewTreeObserver {
    fun interface OnGlobalLayoutListener { fun onGlobalLayout() }
    fun interface OnPreDrawListener { fun onPreDraw(): Boolean }
    fun interface OnWindowFocusChangeListener { fun onWindowFocusChanged(focused: Boolean) }
    val layouts = mutableListOf<OnGlobalLayoutListener>(); val draws = mutableListOf<OnPreDrawListener>()
    val focuses = mutableListOf<OnWindowFocusChangeListener>(); var isAlive = true
    fun addOnGlobalLayoutListener(listener: OnGlobalLayoutListener) { layouts += listener }
    fun addOnPreDrawListener(listener: OnPreDrawListener) { draws += listener }
    fun addOnWindowFocusChangeListener(listener: OnWindowFocusChangeListener) { focuses += listener }
    fun removeOnGlobalLayoutListener(listener: OnGlobalLayoutListener) { layouts -= listener }
    fun removeOnPreDrawListener(listener: OnPreDrawListener) { draws -= listener }
    fun removeOnWindowFocusChangeListener(listener: OnWindowFocusChangeListener) { focuses -= listener }
}
class Animator {
    var end: (() -> Unit)? = null; var starts = 0
    fun alpha(value: Float) = this; fun scaleX(value: Float) = this; fun scaleY(value: Float) = this
    fun setDuration(value: Long) = this; fun setInterpolator(value: Any) = this
    fun withEndAction(action: () -> Unit) = apply { end = action }
    fun start() { starts++ }
    fun cancel() { val old = end; end = null; old?.invoke() }
}
open class View(val context: Context) {
    interface OnAttachStateChangeListener {
        fun onViewAttachedToWindow(view: View); fun onViewDetachedFromWindow(view: View)
    }
    val resources get() = context.resources
    var width = 0; var height = 0; var x = 0; var y = 0; var visibility = VISIBLE
    var parent: ViewGroup? = null; var windowToken: Any = TOKEN
    var isAttachedToWindow = true; var isShown = true; var visible = true; var throwOnVisible = false
    var isClickable = false; var isFocusable = false; var isFocusableInTouchMode = false
    var clipChildren = true; var clipToPadding = true; var elevation = 0f; var alpha = 1f
    var scaleX = 1f; var scaleY = 1f; var translationX = 0f; var translationY = 0f; var pivotX = 0f; var pivotY = 0f
    var tag: Any? = null; var background: Drawable? = null; var contentDescription: String? = null
    var outlineAmbientShadowColor = 0; var outlineSpotShadowColor = 0; var accessibilityPaneTitle: String? = null
    var minimumHeight = 0; var importantForAccessibility = 0; var overScrollMode = 0
    var paddingLeft = 0; var paddingTop = 0; var paddingRight = 0; var paddingBottom = 0
    var frameLeft = 0; var frameTop = 0; var frameRight = 400; var frameBottom = 900
    var rootWindowInsets: WindowInsets? = null; var layoutParams = ViewGroup.LayoutParams(-2, -2)
    var measuredHeight = 0; var measuredWidth = 0; var measureCalls = 0; var outlineCalls = 0
    var focused = false; var focusCalls = 0; var visibleReads = 0; var locationReads = 0; var frameReads = 0
    val locations = IdentityHashMap<IntArray, Boolean>(); val visibleRects = IdentityHashMap<Rect, Boolean>()
    val frames = IdentityHashMap<Rect, Boolean>(); val listeners = mutableListOf<OnAttachStateChangeListener>()
    val viewTreeObserver = ViewTreeObserver(); val animation = Animator(); var click: (() -> Unit)? = null
    fun setPadding(l: Int, t: Int, r: Int, b: Int) { paddingLeft = l; paddingTop = t; paddingRight = r; paddingBottom = b }
    fun setOnClickListener(action: () -> Unit) { click = action }
    fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener) { listeners += listener }
    fun removeOnAttachStateChangeListener(listener: OnAttachStateChangeListener) { listeners -= listener }
    fun requestFocus(): Boolean { focused = true; focusCalls++; return true }
    fun hasFocus() = focused
    fun animate() = animation
    fun invalidateOutline() { outlineCalls++ }
    fun getGlobalVisibleRect(rect: Rect): Boolean {
        visibleReads++; visibleRects[rect] = true
        if (throwOnVisible) error("injected native read failure")
        if (!visible) return false
        rect.set(x, y, x + width, y + height); return true
    }
    fun getLocationOnScreen(coords: IntArray) { locationReads++; locations[coords] = true; coords[0] = x; coords[1] = y }
    fun getWindowVisibleDisplayFrame(rect: Rect) { frameReads++; frames[rect] = true; rect.set(frameLeft, frameTop, frameRight, frameBottom) }
    open fun measure(widthSpec: Int, heightSpec: Int) {
        measureCalls++; measuredWidth = MeasureSpec.getSize(widthSpec)
        measuredHeight = minOf(108, MeasureSpec.getSize(heightSpec))
    }
    object MeasureSpec {
        const val EXACTLY = 1073741824; const val AT_MOST = -2147483648
        fun makeMeasureSpec(size: Int, mode: Int) = size or mode
        fun getSize(spec: Int) = spec and 1073741823
    }
    companion object {
        val TOKEN = Any(); const val VISIBLE = 0; const val INVISIBLE = 4
        const val OVER_SCROLL_IF_CONTENT_SCROLLS = 1; const val IMPORTANT_FOR_ACCESSIBILITY_NO = 2
    }
}
open class ViewGroup(context: Context) : View(context) {
    open class LayoutParams(var width: Int, var height: Int)
    val children = mutableListOf<View>(); val nextFrames = mutableListOf<() -> Unit>()
    fun addView(child: View, params: LayoutParams) { child.parent = this; child.layoutParams = params; children += child }
    fun removeView(child: View) { check(children.remove(child)); child.parent = null }
    fun postOnAnimation(action: () -> Unit) { nextFrames += action }
}
open class FrameLayout(context: Context) : ViewGroup(context) {
    class LayoutParams(width: Int, height: Int, val gravity: Int = 0) : ViewGroup.LayoutParams(width, height)
}
class LinearLayout(context: Context) : ViewGroup(context) {
    var orientation = 0; var gravity = 0
    class LayoutParams(width: Int, height: Int, val weight: Float = 0f) : ViewGroup.LayoutParams(width, height) {
        var marginStart = 0; var topMargin = 0
    }
    companion object { const val VERTICAL = 1; const val HORIZONTAL = 0 }
}
class ScrollView(context: Context) : FrameLayout(context) {
    var isFillViewport = false; var isVerticalScrollBarEnabled = false
}
class TextView(context: Context) : View(context) {
    var text: CharSequence = ""; var textSize = 0f; var typeface: Any? = null
    var includeFontPadding = false; var gravity = 0; val paint = TextPaint()
    fun setTextColor(color: Int) {}
}
class TextPaint { var calls = 0; fun measureText(text: String): Float { calls++; return text.length * 8f } }
object Gravity { const val CENTER_VERTICAL = 16; const val CENTER = 17; const val TOP = 48; const val LEFT = 3 }
object Typeface { const val NORMAL = 0; fun create(name: String, style: Int) = name }
object Color { const val WHITE = -1; fun alpha(color: Int) = color ushr 24
    fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
}
open class Drawable
class GradientDrawable : Drawable() { var cornerRadius = 0f; fun setColor(color: Int) {}; fun setStroke(width: Int, color: Int) {} }
class RippleDrawable(colors: Any, shape: Drawable, mask: Drawable) : Drawable()
object ColorStateList { fun valueOf(color: Int) = color }
class AccelerateInterpolator
class DecelerateInterpolator(factor: Float)
data class ChatInputAction(val title: String)
object ChatInputMenuSettings {
    data class Colors(val background: Int, val foreground: Int, val capsule: Int)
    class Appearance { fun colors(dark: Boolean) = Colors(-1, 1, 2) }
}
object VoiceForwardMiuixDialog { interface DialogHandle { fun close(); fun isShowing(): Boolean } }
class MenuOverlay(context: Context, dismiss: () -> Unit) : FrameLayout(context)
data class Tail(val above: Boolean, val tipX: Float, val tipY: Float, val height: Float)
class BubbleDrawable(radius: Float, tailWidth: Float, fill: Int, edge: Int) : Drawable() {
    var tail: Tail? = null
    fun place(above: Boolean, tipX: Float, tipY: Float, height: Float): Boolean {
        val next = Tail(above, tipX, tipY, height); val changed = next != tail; tail = next; return changed
    }
}
class ActionIcon(context: Context, action: ChatInputAction, color: Int) : View(context)
object HLog { fun e(message: String, error: Throwable) {} }
"""


TEST = """package t.mma.ui.miuix

private fun Any.field(name: String): Any? = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)
private data class Snapshot(val showing: Boolean, val values: List<Any?>, val events: List<String>)

private class Rig(kind: Int = 0) {
    val activity = Activity(); val decor = ViewGroup(activity); val anchor = View(activity)
    val events = mutableListOf<String>(); val focus = View(activity)
    val handle: VoiceForwardMiuixDialog.DialogHandle
    val root: MenuOverlay; val body: FrameLayout; val scroll: ScrollView; val skin: BubbleDrawable
    val labels: List<TextView>; val draw: ViewTreeObserver.OnPreDrawListener
    init {
        activity.currentFocus = focus
        val actions = listOf(ChatInputAction("Card"), ChatInputAction("Send"))
        val appearance = ChatInputMenuSettings.Appearance()
        val cancel = { events += "cancel"; Unit }; val dismiss = { events += "dismiss"; Unit }
        val selected: (Int) -> Unit = { events += "select:$it" }
        handle = when (kind) {
            0 -> CachedSession(activity, decor, anchor, actions, appearance, cancel, selected, dismiss)
            1 -> OriginalSession(activity, decor, anchor, actions, appearance, cancel, selected, dismiss)
            2 -> StaleSafeSession(activity, decor, anchor, actions, appearance, cancel, selected, dismiss)
            3 -> StaleRootSession(activity, decor, anchor, actions, appearance, cancel, selected, dismiss)
            else -> StaleAnchorSession(activity, decor, anchor, actions, appearance, cancel, selected, dismiss)
        }
        handle.javaClass.getMethod("mount").invoke(handle)
        root = handle.field("root") as MenuOverlay; body = handle.field("body") as FrameLayout
        scroll = handle.field("scroll") as ScrollView; skin = handle.field("skin") as BubbleDrawable
        @Suppress("UNCHECKED_CAST")
        labels = handle.field("labels") as List<TextView>
        draw = root.viewTreeObserver.draws.single()
        root.width = 400; root.height = 900
        anchor.x = 352; anchor.y = 786; anchor.width = 40; anchor.height = 40
    }
    fun settle() {
        draw.onPreDraw()
        if (body.layoutParams.width > 0) body.width = body.layoutParams.width
        if (body.layoutParams.height > 0) body.height = body.layoutParams.height
        draw.onPreDraw()
    }
    fun snapshot() = Snapshot(handle.isShowing(), listOf(
        body.translationX, body.translationY, body.pivotX, body.pivotY,
        body.layoutParams.width, body.layoutParams.height, body.visibility,
        body.paddingLeft, body.paddingTop, body.paddingRight, body.paddingBottom,
        body.scaleX, body.scaleY, body.alpha, body.animation.starts, body.outlineCalls,
        skin.tail, scroll.measureCalls, labels.map { it.paint.calls },
        decor.children.size, root.viewTreeObserver.draws.size, root.viewTreeObserver.layouts.size,
        root.viewTreeObserver.focuses.size, root.listeners.size, anchor.listeners.size,
        activity.onBackInvokedDispatcher.callbacks.size, focus.focusCalls), events.toList())
}

private fun checkStable(kind: Int) {
    val rig = Rig(kind); rig.settle(); check(rig.handle.isShowing())
    val before = Rect.created; val measures = rig.scroll.measureCalls
    val reads = rig.anchor.visibleReads; val labelReads = rig.labels.sumOf { it.paint.calls }
    repeat(1000) { check(rig.draw.onPreDraw()) }
    check(Rect.created == before) { "stable preDraw allocated Rect" }
    check(rig.root.locations.size == 1 && rig.anchor.locations.size == 1) { "location arrays were reallocated" }
    check(rig.root.frames.size == 1 && rig.anchor.visibleRects.size == 1)
    check(rig.scroll.measureCalls == measures && rig.body.animation.starts == 1)
    check(rig.anchor.visibleReads == reads + 1000 && rig.root.locationReads == reads + 1000)
    check(rig.labels.sumOf { it.paint.calls } == labelReads + 2000) { "text measurement was unexpectedly cached" }
    val stale = rig.draw; rig.handle.close(); val afterClose = Rect.created
    val afterReads = rig.anchor.visibleReads
    repeat(20) { check(stale.onPreDraw()) }
    check(Rect.created == afterClose && rig.anchor.visibleReads == afterReads)
    check(rig.events == listOf("dismiss", "cancel"))
    check(rig.root.viewTreeObserver.draws.isEmpty() && rig.root.listeners.isEmpty() && rig.anchor.listeners.isEmpty())
}

private fun change(rig: Rig, frame: Int) {
    val x = frame % 37; val y = frame % 17
    rig.root.x = x; rig.root.y = y
    rig.root.width = 390 + frame % 11; rig.root.height = 870 + frame % 31
    rig.root.frameLeft = x + frame % 4; rig.root.frameTop = y + 10 + frame % 17
    rig.root.frameRight = x + rig.root.width - frame % 9
    rig.root.frameBottom = y + rig.root.height - (frame % 4) * 20
    rig.anchor.x = x + 300 + frame % 12; rig.anchor.y = y + 640 - frame % 90
    rig.anchor.width = 40 + frame % 7; rig.anchor.height = 32 + frame % 9
    rig.activity.windowManager.metrics.bounds.set(x, y, x + rig.root.width, y + rig.root.height)
    rig.activity.windowManager.metrics.windowInsets.value = Insets(frame % 4, 24, 5, 10 + (frame % 5) * 20)
    rig.decor.rootWindowInsets = if (frame % 2 == 0) WindowInsets(Insets(2, 30, 6, (frame % 6) * 17)) else null
    rig.labels.first().text = if (frame % 3 == 0) "Long changing card action $frame" else "Card"
}

private fun checkMovement(kind: Int) {
    val cached = Rig(kind); val original = Rig(1)
    cached.settle(); original.settle(); check(cached.snapshot() == original.snapshot())
    repeat(240) { frame ->
        change(cached, frame); change(original, frame)
        cached.settle(); original.settle()
        check(cached.handle.isShowing()) { "valid frame dismissed at $frame" }
        check(cached.snapshot() == original.snapshot()) { "geometry changed at frame $frame API ${Build.VERSION.SDK_INT}" }
        cached.root.viewTreeObserver.layouts.single().onGlobalLayout()
        original.root.viewTreeObserver.layouts.single().onGlobalLayout()
        check(cached.snapshot() == original.snapshot())
    }
    cached.handle.close(); original.handle.close()
    check(cached.snapshot() == original.snapshot())
}

private fun checkGates() {
    for (reason in 0..10) {
        val cached = Rig(); val original = Rig(1)
        cached.settle(); original.settle()
        for (rig in listOf(cached, original)) when (reason) {
            0 -> rig.activity.isFinishing = true
            1 -> rig.activity.isDestroyed = true
            2 -> rig.anchor.isAttachedToWindow = false
            3 -> rig.anchor.isShown = false
            4 -> rig.anchor.windowToken = Any()
            5 -> rig.anchor.visible = false
            6 -> { rig.root.frameLeft = 1000; rig.root.frameRight = 1200 }
            7 -> rig.activity.windowManager.metrics.windowInsets.value = Insets(500, 500, 500, 500)
            8 -> rig.anchor.x = 900
            9 -> rig.anchor.throwOnVisible = true
            10 -> rig.root.width = 0
        }
        check(cached.draw.onPreDraw() == original.draw.onPreDraw())
        check(cached.snapshot() == original.snapshot()) { "invalidity gate diverged: $reason" }
        check(cached.handle.isShowing() == (reason == 10 || reason == 7 && Build.VERSION.SDK_INT < 30))
        cached.handle.close(); original.handle.close()
    }
}

private fun rejects(name: String, test: () -> Unit) {
    var failed = false
    try { test() } catch (_: IllegalStateException) { failed = true }
    check(failed) { "negative control escaped: $name" }
}

fun main() {
    for (sdk in listOf(29, 30, 32, 33, 36)) {
        Build.VERSION.SDK_INT = sdk
        checkStable(0); checkMovement(0); checkGates()
    }
    println("PASS complete production BubbleSession: 5000 stable preDraws allocate zero Rect and retain the same two location arrays")
    println("PASS 1200 moving/resized-window cases match previous placement, padding, pivots, tail, visibility and measurement; API 29/30/32/33/36, system bars/cutout/IME, decor and metrics insets")
    println("PASS 55 invalidity/wait gates, native-read exception, dismissal cleanup and stale callbacks; text measurement remains per-callback")
    Build.VERSION.SDK_INT = 36
    rejects("previous allocating align") { checkStable(1) }
    rejects("safe rectangle not reset") { checkMovement(2) }
    rejects("root coordinates not refreshed") { checkMovement(3) }
    rejects("anchor coordinates not refreshed") { checkMovement(4) }
    println("PASS four negative controls: old allocations, stale safe rectangle, stale root coordinates and stale anchor coordinates")
}
"""


def align_bytecode(java, classes, class_name, directory):
    javap = Path(java).with_name("javap.exe" if os.name == "nt" else "javap")
    output = directory / f"{class_name}.bytecode.txt"
    with output.open("w", encoding="utf-8") as stream:
        subprocess.run([str(javap), "-classpath", str(classes), "-c", "-p",
                        f"t.mma.ui.miuix.{class_name}"], stdout=stream, check=True, timeout=30)
    # Some Windows javap launchers emit localized string constants in the console
    # code page; only ASCII method/opcode tokens are inspected here.
    text = output.read_text(encoding="utf-8", errors="replace")
    return re.search(r"(?ms)^  private final boolean align\(\);\s+Code:\s*(.*?)(?=^  (?:public|private|protected)|^})", text).group(1)


def main():
    before = hashlib.sha256(SOURCE.read_bytes()).hexdigest()
    source = SOURCE.read_text(encoding="utf-8")
    with tempfile.TemporaryDirectory(prefix="chat-bubble-performance-",
                                     dir=os.environ.get("HCHAT_TEST_TMP", str(ROOT))) as directory:
        work = Path(directory)
        stubs = write_stubs(work, {"Doubles.kt": DOUBLES, "Main.kt": TEST,
                                  "ProductionSession.kt": production_sessions(source)})
        java, stdlib, classes = compile_kotlin(work, [GEOMETRY, *stubs])
        cached = align_bytecode(java, classes, "CachedSession", work)
        original = align_bytecode(java, classes, "OriginalSession", work)
        assert not re.search(r"\bnewarray\s+int\b", cached), "align still allocates an int array"
        assert len(re.findall(r"\bnewarray\s+int\b", original)) == 2, "baseline array negative control drifted"
        print("PASS JVM bytecode: production align contains zero int-array allocation instructions; previous align contains two")
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [classes, stdlib])),
                        "t.mma.ui.miuix.MainKt"], check=True, timeout=30)
    assert before == hashlib.sha256(SOURCE.read_bytes()).hexdigest(), "Production changed during test"
    print(f"Production Session SHA256={before}")


if __name__ == "__main__":
    main()
