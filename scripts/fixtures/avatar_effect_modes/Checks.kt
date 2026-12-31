package t.mma.hooks.items.homesidepanel

import android.graphics.Canvas
import android.graphics.GraphicsAllocations
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.system.exitProcess
import t.mma.hooks.items.antirecall.DynamicRecallGradient

private fun verify(value: Boolean, label: String) {
    if (!value) { println("BEHAVIOR42 $label"); exitProcess(42) }
}
private fun near(actual: Float, expected: Float, label: String) =
    verify(actual.isFinite() && abs(actual - expected) < 0.002f, "$label actual=$actual expected=$expected")
private fun field(effect: AvatarHeaderEffect, name: String): Any? =
    effect.javaClass.getDeclaredField(name).also { it.isAccessible = true }.get(effect)
private fun render(effect: AvatarHeaderEffect, time: Long): Canvas {
    SystemClock.now = time
    return Canvas().also { effect.draw(it) }
}
private class Counter : Drawable.Callback {
    var calls = 0
    override fun invalidateDrawable(drawable: Drawable) { calls++ }
}

private fun options() {
    val legacySignature = AvatarHeaderEffect::class.java.getDeclaredMethod("update", String::class.java,
        Int::class.javaPrimitiveType, Float::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
        Boolean::class.javaPrimitiveType, java.lang.Float::class.java)
    verify(legacySignature.returnType == Void.TYPE, "old six-parameter JVM method preserved")
    val defaultCall = AvatarHeaderEffect(View())
    defaultCall.update(DynamicRecallGradient.DEFAULT, 2400, 1.4f, false)
    verify(render(defaultCall, 10).events.size == 4, "old four-argument Kotlin defaults preserved")
    defaultCall.stop()
    verify(AvatarEffectOptions.normalizeMode(null) == "flow", "legacy flow fallback")
    verify(AvatarEffectOptions.normalizeMode("imported-future-id", true) == "lightning", "legacy electric fallback")
    for (mode in listOf("flow", "lightning", "breathing", "twin_orbit")) {
        verify(AvatarEffectOptions.normalizeMode(mode, true) == mode, "known mode $mode")
    }
    near(AvatarEffectOptions.normalizeSize(-99f), 0.5f, "size lower clamp")
    near(AvatarEffectOptions.normalizeSize(99f), 1.8f, "size upper clamp")
    for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
        near(AvatarEffectOptions.normalizeSize(value), 1f, "nonfinite size")
        near(AvatarEffectOptions.normalizeStroke(value), 1.4f, "nonfinite stroke")
    }
    near(AvatarEffectOptions.normalizeSize(1.125f), 1.125f, "in-range size preserved")
    near(AvatarEffectOptions.normalizeStroke(-1f), 0.5f, "stroke lower clamp")
    near(AvatarEffectOptions.normalizeStroke(9f), 4f, "stroke upper clamp")
    verify(AvatarEffectOptions.normalizePeriod(Int.MIN_VALUE) == 300, "period lower clamp")
    verify(AvatarEffectOptions.normalizePeriod(Int.MAX_VALUE) == 5000, "period upper clamp")
    verify(AvatarEffectOptions.normalizePeriod(2400) == 2400, "period default")
    println("PASS options: stable IDs, fallback, finite/NaN/infinity and min/max bounds")
}

private fun legacyCommands() {
    var comparisons = 0
    for (density in listOf(1f, 1.5f, 3f)) for (kind in 0..4) {
        val host = ViewGroup().apply {
            width = (180 * density).toInt(); height = (70 * density).toInt()
            resources.displayMetrics.density = density
        }
        val content: View? = when (kind) {
            1 -> ImageView().apply { width = (38 * density).toInt(); height = width; left = (10 * density).toInt(); top = (8 * density).toInt() }
            2, 3, 4 -> TextView().apply {
                width = (100 * density).toInt(); height = (35 * density).toInt()
                left = (14 * density).toInt(); top = (7 * density).toInt()
                if (kind == 3) layout = TextLayout(floatArrayOf(1f, 5f), floatArrayOf(62f, 44f), intArrayOf(12, 28))
                if (kind == 4) layout = null
            }
            else -> null
        }
        val legacy = LegacyAvatarHeaderEffect(host, content)
        val actual = AvatarHeaderEffect(host, content)
        for (step in 0..7) {
            val speed = listOf(2400, 300, 5000, -100, 99999, 1500, 2400, 2400)[step]
            val stroke = listOf(1.4f, 0.1f, 5f, 2.8f, 1.4f, 1.4f, 4f, 1.4f)[step]
            val electric = step % 3 != 0
            val scaled = step % 2 == 1
            val inset = if (step == 5) 4f else null
            val colors = if (step % 2 == 0) DynamicRecallGradient.DEFAULT else "#116699,#33AAFF"
            if (step == 6) { host.width += 10; content?.left = (content?.left ?: 0) + 2 }
            legacy.update(colors, speed, stroke, electric, scaled, inset)
            actual.update(colors, speed, stroke, electric, scaled, inset)
            for (time in listOf(0L, 149L, 1100L, 4999L, 8000L)) {
                SystemClock.now = time
                val expected = Canvas().also { legacy.draw(it) }
                val output = Canvas().also { actual.draw(it) }
                verify(output.events == expected.events, "legacy command parity density=$density kind=$kind step=$step time=$time")
                comparisons++
            }
        }
        actual.stop(); legacy.stop()
    }
    println("PASS legacy frozen differential: $comparisons drawing command/paint/gradient traces across avatar/text/container, density, speed/width and transitions")
}

private fun localGeometry() {
    val host = View().apply { width = 1080; height = 2400; resources.displayMetrics.density = 2f }
    val effect = AvatarHeaderEffect(host)
    fun update(side: Float?, size: Float = 1f) = effect.update(DynamicRecallGradient.DEFAULT,
        2400, 1.4f, false, mode = "flow", sizeScale = size, avatarSidePx = side)
    update(40f)
    var rect = field(effect, "rect") as RectF
    near(rect.left, -4f, "local circle left +2dp")
    near(rect.top, -4f, "local circle top +2dp")
    near(rect.right, 44f, "local circle right +2dp")
    near(rect.bottom, 44f, "local circle bottom +2dp")
    verify((field(effect, "outline") as Path).shape == "oval", "local side oval independent of host")
    for ((size, expected) in listOf(0.1f to 24f, 2f to 86.4f, Float.NaN to 48f, Float.POSITIVE_INFINITY to 48f)) {
        update(40f, size); rect = field(effect, "rect") as RectF
        near(rect.width(), expected, "bounded scaled local orbit")
        near(rect.centerX(), 20f, "scaled orbit same center x")
        near(rect.centerY(), 20f, "scaled orbit same center y")
    }
    update(52f)
    rect = field(effect, "rect") as RectF
    near(rect.width(), 60f, "local resize updates geometry")
    near(rect.centerX(), 26f, "local resize updates center")
    for (side in listOf<Float?>(null, 0f, -10f, Float.NaN, Float.POSITIVE_INFINITY)) {
        update(side)
        verify((field(effect, "outline") as Path).shape == "round", "invalid local side retains container path")
        verify((field(effect, "rect") as RectF).width() > 1000f, "invalid local side uses original host geometry")
    }
    effect.stop()
    println("PASS local geometry: local-side circle vs full-screen host, +2dp, resize, centered size scaling, invalid fallback")
}

private fun modesAndReuse() {
    val host = View().apply { width = 1080; height = 2400 }
    val effect = AvatarHeaderEffect(host)
    fun update(mode: String, speed: Int = 2400, electric: Boolean = false) = effect.update(
        DynamicRecallGradient.DEFAULT, speed, 1.4f, electric, mode = mode, avatarSidePx = 40f)
    update("breathing", electric = true)
    val dim = render(effect, 0)
    val bright = render(effect, 1200)
    verify(dim.events.size == 3 && bright.events.size == 3, "breathing three continuous halo strokes")
    verify(dim.events.all { it.kind == "path" && it.commands.first().kind == "oval" }, "breathing full outline not moving tail")
    verify(bright.events.last().alpha > dim.events.last().alpha + 100, "breathing periodic luminance")
    verify(bright.events.first().stroke > dim.events.first().stroke, "breathing outer halo expansion")
    update("breathing", speed = 1200)
    verify(render(effect, 600).events.last().alpha == bright.events.last().alpha, "period controls breathing rate")
    update("twin_orbit")
    val start = render(effect, 0)
    val quarter = render(effect, 600)
    verify(start.events.size == 9 && start.events.count { it.kind == "circle" } == 4, "twin orbit two halo/core stars plus trails")
    val stars = start.events.filter { it.kind == "circle" && it.alpha == 255 }
    near(stars[0].values[0] + stars[1].values[0], 40f, "twin stars opposite x")
    near(stars[0].values[1] + stars[1].values[1], 40f, "twin stars opposite y")
    verify(stars[0].values != quarter.events.first { it.kind == "circle" && it.alpha == 255 }.values, "twin stars orbit with time")
    verify(start.events.filter { it.kind == "circle" }.all { it.style == Paint.Style.FILL }, "star cores are filled")
    update("lightning")
    render(effect, 123)
    val localBolt = field(effect, "bolt") as Path
    for (command in localBolt.commands.filter { it.kind == "move" || it.kind == "line" }) {
        val dx = command.values[0] - 20f
        val dy = command.values[1] - 20f
        verify(kotlin.math.hypot(dx, dy) >= 21.999f, "local lightning stays outside avatar+2dp")
    }
    update("flow")
    verify(render(effect, 100).events.all { it.style == Paint.Style.STROKE }, "switching from twin restores stroke paint")
    for (mode in listOf("flow", "lightning", "breathing", "twin_orbit")) {
        update(mode)
        val identities = listOf("paint", "rect", "outline", "trail", "measure", "matrix", "bolt", "branches", "point", "tangent")
            .associateWith { field(effect, it) }
        val allocations = GraphicsAllocations.objects
        for (frame in 0 until 360) render(effect, frame * 17L)
        verify(GraphicsAllocations.objects == allocations, "$mode per-frame no new graphics/path/shader objects")
        for ((name, identity) in identities) verify(field(effect, name) === identity, "$mode reuses $name")
        effect.update(DynamicRecallGradient.DEFAULT, 2400, 1.4f, false,
            mode = mode, avatarSidePx = 40f)
        verify(GraphicsAllocations.objects == allocations, "$mode unchanged update reuses shader/geometry")
    }
    effect.stop()
    println("PASS modes: breathing pulse/period, twin opposite stars/time/trails, mode transitions, 1440 frames zero graphics-object allocations")
}

private fun scheduling() {
    for (state in listOf("hidden", "focus", "detached")) {
        val host = View()
        val effect = AvatarHeaderEffect(host)
        val counter = Counter(); effect.callback = counter
        fun hide() { when (state) { "hidden" -> host.isShown = false; "focus" -> host.focused = false; else -> host.isAttachedToWindow = false } }
        fun show() { host.isShown = true; host.focused = true; host.isAttachedToWindow = true }
        fun update() = effect.update(DynamicRecallGradient.DEFAULT, 2400, 1.4f, false, mode = "breathing", avatarSidePx = 40f)
        hide(); update()
        verify(host.pending.isEmpty() && counter.calls == 0, "$state hidden update no frame/invalidate")
        show(); update(); update()
        verify(host.pending.size == 1, "$state repeat update one pending frame")
        val count = counter.calls
        host.runNext()
        verify(host.pending.size == 1 && counter.calls == count + 1, "$state one local callback and one frame")
        verify(host.directInvalidates == 0, "$state never invalidates host/global tree")
        hide()
        val beforeHide = counter.calls
        host.runNext()
        verify(host.pending.isEmpty() && counter.calls == beforeHide, "$state frame stops silently")
        show(); update()
        hide(); val hiddenDraw = render(effect, 200)
        verify(hiddenDraw.events.isEmpty() && host.pending.isEmpty(), "$state draw gate stops pending frame")
        show(); update(); val late = host.pending.single()
        effect.stop(); effect.stop()
        verify(host.pending.isEmpty(), "$state stop removes pending frame idempotently")
        val stoppedCount = counter.calls
        late.run()
        verify(host.pending.isEmpty() && counter.calls == stoppedCount, "$state stale runnable after stop does nothing")
        verify(render(effect, 250).events.isEmpty(), "$state no draw after stop")
        update(); effect.stop(); effect.callback = null
        verify(host.pending.isEmpty(), "$state resume after stop then close releases frame")
    }
    val callbackHost = View()
    val callbackEffect = AvatarHeaderEffect(callbackHost)
    callbackEffect.update(DynamicRecallGradient.DEFAULT, 2400, 1.4f, false, mode = "breathing", avatarSidePx = 40f)
    callbackEffect.callback = object : Drawable.Callback {
        override fun invalidateDrawable(drawable: Drawable) { callbackEffect.stop() }
    }
    callbackHost.runNext()
    verify(callbackHost.pending.isEmpty(), "stop inside local invalidation callback does not repost")
    println("PASS scheduling: hidden/focus/detach update/frame/draw gates, single pending frame, local callback only, stop/stale/resume")
}

fun main() {
    options()
    legacyCommands()
    localGeometry()
    modesAndReuse()
    scheduling()
    println("PASS avatar effect production behavior checks (recording platform doubles; real SDK compile is separate)")
}
