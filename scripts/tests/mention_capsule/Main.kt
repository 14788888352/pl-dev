import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.TextView
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.mentionhighlight.MentionHighlightSettings as S
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import java.lang.reflect.InvocationTargetException

private var checks = 0
private fun expect(value: Boolean, label: String) {
    checks++
    check(value) { label }
}
private fun near(actual: Float, expected: Float, label: String) =
    expect(kotlin.math.abs(actual - expected) < 0.001f, "$label actual=$actual expected=$expected")

private class RuntimeHarness(context: Context) {
    val type = Class.forName("t.mma.hooks.items.mentionhighlight.MentionHighlightRuntime")
    val instance: Any = type.getDeclaredConstructor(FeatureContext::class.java).apply { isAccessible = true }
        .newInstance(FeatureContext(context))
    fun call(name: String, vararg args: Any?): Any? {
        val method = type.declaredMethods.single { it.name == name && it.parameterCount == args.size }
        method.isAccessible = true
        try { return method.invoke(instance, *args) }
        catch (error: InvocationTargetException) { throw error.targetException }
    }
    fun field(name: String): Any? = type.getDeclaredField(name).apply { isAccessible = true }.get(instance)
    fun build(text: CharSequence, ids: List<String>, color: Int = 0x804488cc.toInt()): Any = call(
        "buildMentionText", text, message(text.toString()), ids, "#FFFF0000,#FF0000FF", color, 1f
    )!!
    fun text(result: Any): CharSequence = result.javaClass.getDeclaredField("text")
        .apply { isAccessible = true }.get(result) as CharSequence
    fun count(result: Any): Int = result.javaClass.getDeclaredField("appliedCount")
        .apply { isAccessible = true }.getInt(result)
    fun ranges(text: CharSequence): List<*> = call("capsuleRanges", text) as List<*>
    fun draw(view: View): Canvas = Canvas().also { call("drawMentionCapsules", view, it) }
    fun textHook(view: View, text: CharSequence, message: WeChatMessage): CharSequence {
        val stateClass = type.declaredClasses.single { it.simpleName == "BindState" }
        val state = stateClass.declaredConstructors.single().apply { isAccessible = true }.newInstance(message)
        @Suppress("UNCHECKED_CAST")
        val states = (field("bindStates") as ThreadLocal<java.util.ArrayDeque<Any>>).get()
        states.addLast(state)
        try {
            val hook = field("textHook") as de.robv.android.xposed.XC_MethodHook
            val param = de.robv.android.xposed.XC_MethodHook.MethodHookParam().apply {
                thisObject = view
                args = arrayOf(text)
            }
            hook.beforeHookedMethod(param)
            return param.args!![0] as CharSequence
        } finally { states.removeLast() }
    }
    fun remember(view: View, text: CharSequence) {
        val stateClass = type.declaredClasses.single { it.simpleName == "RenderedCapsuleState" }
        val state = stateClass.declaredConstructors.single().apply { isAccessible = true }
            .newInstance(text.toString(), ranges(text))
        @Suppress("UNCHECKED_CAST")
        (field("renderedCapsules") as MutableMap<View, Any>)[view] = state
    }
}

private fun message(text: String) = WeChatMessage(1, 0, 1, 0, 0, 0,
    "room@chatroom", text, "", "", "", 0, "", "self")

private class NativeSpan : ClickableSpan() { override fun onClick(view: View) {} }
private class VisualEntry(@JvmField val e: Int, @JvmField val f: Int, @JvmField val g: Any,
    private val initial: List<RectF>) {
    @JvmField var d: List<RectF>? = null
    var initializations = 0
    fun a(lines: List<*>) {
        check(lines.isNotEmpty())
        if (d == null) { initializations++; d = initial }
    }
}
private class NativeNeatLayout(@JvmField val j: List<Any> = listOf(Any()))
private class VisualLayout(private val entries: List<VisualEntry>) { fun m(): List<VisualEntry> = entries }
private class NeatTestView(context: Context, @JvmField var x: CharSequence,
    private val entries: List<VisualEntry>) : View(context) {
    @JvmField var e = false
    @JvmField val d = NativeNeatLayout()
    @JvmField val h = TextPaint().apply { textSize = 20f }
    private val wrapped = TextView(context)
    fun a(): CharSequence = x
    fun getLayout() = VisualLayout(entries)
    fun getHorizontalOffset() = 90f // Deliberately differs: native onDraw uses paddingLeft.
    fun getVerticalOffset() = 7f
    fun getWrappedTextView() = wrapped
}
private class X2CTextView(context: Context) : TextView(context)

fun main() {
    val host = Context()
    val runtime = RuntimeHarness(host)
    HchatStorage.prefs.enabled = true
    expect(S.cleanCapsuleColor("#abcdef") == "#FFABCDEF", "capsule normalize")
    expect(S.withCapsuleOpacity("#123456", 0) == "#00123456", "0 alpha")
    expect(S.withCapsuleOpacity("#123456", 50) == "#80123456", "50 alpha")
    expect(S.withCapsuleOpacity("#123456", 100) == "#FF123456", "100 alpha")
    expect(S.capsuleOpacityPercent("#22FF0000") == 13, "alpha roundtrip")
    expect(S.parseCapsuleColor("invalid") == S.parseCapsuleColor(S.DEFAULT_CAPSULE_COLOR), "invalid fallback")

    // Native ranges include a surrogate pair/variation selector and repeated member IDs.
    val raw = "前 @A😀️ 后 @Bob 尾"
    val firstStart = raw.indexOf('@')
    val firstEnd = raw.indexOf(" 后")
    val secondStart = raw.indexOf("@Bob")
    val secondEnd = secondStart + 4
    val source = SpannableStringBuilder(raw)
    val firstNative = NativeSpan()
    val secondNative = NativeSpan()
    source.setSpan(firstNative, firstStart, firstEnd, 33)
    source.setSpan(secondNative, secondStart, secondEnd, 33)
    WeChatApis.contactReads = 0
    val result = runtime.build(source, listOf("alice", "alice"))
    val output = runtime.text(result) as Spanned
    expect(runtime.count(result) == 2, "two native mentions")
    expect(output.toString() == raw && output.length == source.length, "text length/content unchanged")
    expect(WeChatApis.contactReads == 0, "native ranges avoid contact lookup")
    val profiles = output.getSpans(0, output.length, ClickableSpan::class.java)
        .filter { it.javaClass.simpleName == "ProfileSpan" }
    expect(profiles.size == 2, "two independent profile spans")
    expect(output.getSpanStart(profiles[0]) == firstStart && output.getSpanEnd(profiles[0]) == firstEnd,
        "first original click UTF16 bounds")
    expect(output.getSpanStart(profiles[1]) == secondStart && output.getSpanEnd(profiles[1]) == secondEnd,
        "second original click bounds")
    val colors = output.getSpans(0, output.length, ForegroundColorSpan::class.java)
    expect(colors.isNotEmpty(), "foreground spans retained")
    val emojiOffset = raw.indexOf("😀")
    expect(colors.none { output.getSpanStart(it) == emojiOffset + 1 }, "surrogate pair never split")
    expect(runtime.ranges(output).size == 2, "two background markers")
    val nested = runtime.build(output, listOf("alice", "alice"))
    expect(runtime.count(nested) == 0 && runtime.text(nested) === output, "nested setter no duplicate spans")
    expect(runtime.ranges(runtime.text(nested)).size == 2, "nested background count unchanged")
    profiles[0].onClick(TextView(host))
    expect(host.started.last().extras["Contact_User"] == "alice", "click retains real user")
    expect(host.started.last().extras["Contact_ChatRoomId"] == "room@chatroom", "click retains room")
    val transparent = runtime.build(source, listOf("alice", "alice"), 0x004488cc)
    expect(runtime.count(transparent) == 2 && runtime.ranges(runtime.text(transparent)).isEmpty(),
        "transparent backgrounds preserve color/click but draw nothing")

    // Actual Neat visual entry semantics: e/f UTF16 bounds, g click span, d lazy line rects.
    val firstRects = listOf(RectF(20f, 0f, 30f, 20f), RectF(20f, 0f, 30f, 20f),
        RectF(30f, 0f, 40f, 20f), RectF(0f, 20f, 10f, 40f))
    val entryOne = VisualEntry(firstStart, firstEnd, profiles[0], firstRects)
    val entryTwo = VisualEntry(secondStart, secondEnd, profiles[1], listOf(RectF(40f, 20f, 70f, 40f)))
    val irrelevant = VisualEntry(0, 1, NativeSpan(), listOf(RectF(900f, 0f, 990f, 20f)))
    val neat = NeatTestView(host, output, listOf(entryOne, entryTwo, irrelevant))
    neat.setPadding(5, 3, 0, 0)
    val neatCanvas = runtime.draw(neat)
    expect(neatCanvas.rounds.size == 3, "Neat duplicate/adjacent rects group once per mention per line")
    expect(entryOne.initializations == 1 && entryTwo.initializations == 1, "first draw initializes native rectangles")
    expect(irrelevant.initializations == 0, "ignore foreign click spans")
    val padding = 20f * 0.34f + 1.5f + 0.5f
    near(neatCanvas.rounds[0].rect.left, 20f + 5f - padding, "native paddingLeft not horizontal hit offset")
    near(neatCanvas.rounds[0].rect.right, 40f + 5f + padding, "same-line grouping extent")
    near(neatCanvas.rounds[0].rect.top, 7.5f, "vertical offset + inset")
    expect(neatCanvas.rounds.all { it.color == 0x804488cc.toInt() }, "background ARGB retained")
    runtime.draw(neat)
    expect(entryOne.initializations == 1, "warm draw reuses native geometry")
    // Cached plain-string setter still associates with same native ProfileSpan records by e/f.
    runtime.remember(neat, output)
    neat.x = raw
    expect(runtime.draw(neat).rounds.size == 3, "plain cached text retains background ranges")
    neat.x = "recycled different message"
    expect(runtime.draw(neat).rounds.isEmpty(), "stale cache never paints recycled different text")
    neat.x = output

    val x2c = X2CTextView(host)
    x2c.text = output
    x2c.layout = Layout(output, intArrayOf(0, firstStart + 3, secondStart), 10f)
    x2c.setPadding(9, 4, 0, 0)
    x2c.scrollTo(2, 1)
    val normal = runtime.draw(x2c)
    expect(normal.rounds.size == 3, "X2C TextView uses Android Layout not Neat reflection")
    near(normal.rounds[0].rect.top, 3.5f, "TextView padding/scroll offset")
    expect(normal.saveCount == 1 && normal.translateX == 0f && normal.translateY == 0f,
        "Canvas state restored")
    x2c.layout.rtl = true
    val rtl = runtime.draw(x2c)
    expect(rtl.rounds.size == normal.rounds.size, "RTL selection path still paints per line")
    val failed = Canvas().apply { failDraw = true }
    val errors = HLog.errors
    runtime.call("drawMentionCapsulesSafely", x2c, failed)
    runtime.call("drawMentionCapsulesSafely", x2c, failed)
    expect(failed.saveCount == 1 && failed.translateX == 0f && failed.translateY == 0f,
        "failed draw restores Canvas in finally")
    expect(HLog.errors == errors + 1, "draw errors are contained and logged once")

    // Execute the actual text hook with a real native range and atuserlist.
    val hookText = "@Alice hello"
    val hookInput = SpannableStringBuilder(hookText)
    hookInput.setSpan(NativeSpan(), 0, 6, 33)
    val hookMessage = WeChatMessage(19, 0, 1, 0, 0, 0, "room@chatroom", hookText,
        "", "", "", 0, "<msgsource><atuserlist>alice</atuserlist></msgsource>", "self")
    val hookView = X2CTextView(host)
    HchatStorage.prefs.strings[S.KEY_CAPSULE_COLOR] = "#80332211"
    val firstHooked = runtime.textHook(hookView, hookInput, hookMessage)
    expect(runtime.ranges(firstHooked).size == 1, "real text hook produces marker")
    val plainHooked = runtime.textHook(hookView, hookText, hookMessage)
    expect(plainHooked === firstHooked, "plain nested X2C setter reuses message cache")
    hookView.text = plainHooked
    hookView.layout = Layout(plainHooked, intArrayOf(0), 10f)
    expect(runtime.draw(hookView).rounds.single().color == 0x80332211.toInt(), "cached hook retains background")
    HchatStorage.prefs.strings[S.KEY_CAPSULE_COLOR] = "#80556677"
    val changed = runtime.textHook(hookView, hookInput, hookMessage)
    expect(changed !== firstHooked, "background setting invalidates message cache key")
    hookView.text = changed
    hookView.layout = Layout(changed, intArrayOf(0), 10f)
    expect(runtime.draw(hookView).rounds.single().color == 0x80556677.toInt(), "new setting reaches actual draw")
    for (other in listOf(WeChatApis.Version("8.0.80", 3220L), WeChatApis.Version("8.0.78", 3181L), null)) {
        WeChatApis.host = other
        val base = RuntimeHarness(host)
        val view = X2CTextView(host)
        val text = base.textHook(view, hookInput, hookMessage) as Spanned
        expect(text.toString() == hookText, "other builds preserve message text")
        expect(text.getSpans(0, text.length, ForegroundColorSpan::class.java).isNotEmpty(), "other builds keep colours")
        val click = text.getSpans(0, text.length, ClickableSpan::class.java).single { it.javaClass.simpleName == "ProfileSpan" }
        val before = host.started.size
        click.onClick(view)
        expect(host.started.size == before + 1 && host.started.last().extras["Contact_User"] == "alice", "profile tap preserved")
        expect(base.ranges(text).isEmpty() && (base.field("renderedCapsules") as Map<*, *>).isEmpty(), "no unverified markers")
        expect(base.draw(hookView).rounds.isEmpty(), "no fallback drawing even on previously marked text")
    }
    WeChatApis.host = WeChatApis.Version("8.0.78", 3180L)
    HchatStorage.prefs.strings.clear()

    neat.e = true
    val wrapped = neat.getWrappedTextView()
    wrapped.text = output
    wrapped.layout = Layout(output, intArrayOf(0), 10f)
    expect(runtime.draw(neat).rounds.size == 2, "Neat Android fallback uses wrapped Layout")
    HchatStorage.prefs.enabled = false
    expect(runtime.draw(neat).rounds.isEmpty(), "disabled draws no capsule immediately")
    @Suppress("UNCHECKED_CAST")
    expect((runtime.field("renderedCapsules") as MutableMap<View, Any>)[neat] == null,
        "disabled clears remembered state")
    HchatStorage.prefs.enabled = true

    // The production guard is shared by overriding/super draw hooks.
    expect(runtime.call("enterCapsuleDraw", x2c) == true, "outer draw admitted")
    expect(runtime.call("enterCapsuleDraw", x2c) == false, "super draw deduplicated")
    expect(runtime.call("enterCapsuleDraw", neat) == true, "other view independent")
    runtime.call("leaveCapsuleDraw", x2c)
    runtime.call("leaveCapsuleDraw", neat)
    runtime.call("leaveCapsuleDraw", x2c)
    expect(runtime.call("enterCapsuleDraw", x2c) == true, "next frame admitted after unwinding")
    runtime.call("leaveCapsuleDraw", x2c)

    println("PASS $checks assertions: native UTF16 click/color spans, Neat first-frame/dedup/group/offset, " +
        "Android/X2C/RTL/multiline, cache recycling, transparent/disabled state, nested draw guard, error isolation")
}
