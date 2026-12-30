package t.mma.hooks.items.homesidepanel

import android.animation.ValueAnimator
import android.os.Handler
import android.view.MotionEvent
import android.view.View
import com.tencent.mm.ui.LauncherUI
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.ui.WeChatChatPageApi
import t.mma.hooks.api.ui.WeChatLifecycleApi
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.preferences.HchatStorage
import t.mma.ui.miuix.SidePanelSettingsEditor as Editor
import t.mma.utils.KavaReflector

private var assertions = 0
private fun verify(condition: Boolean, message: String) { assertions++; if (!condition) throw AssertionError(message) }
private fun field(owner: Any, name: String): Any? = KavaReflector.readField(owner, name)
private fun sessions(runtime: HomeSidePanelRuntime) = field(runtime, "sessions") as Map<*, *>
private fun session(runtime: HomeSidePanelRuntime, activity: LauncherUI) = sessions(runtime)[activity] ?: error("missing actual production Session")
private fun drawer(runtime: HomeSidePanelRuntime, activity: LauncherUI) = field(session(runtime, activity), "drawer") as HomeSidePanelDrawer
private fun attached(runtime: HomeSidePanelRuntime, activity: LauncherUI) = field(session(runtime, activity), "panelAttached") == true
private fun prefs() = HchatStorage.preferences(android.content.Context(), HomeSidePanelSettings.PREFS_NAME)
private fun enable(value: Boolean) { prefs().edit().putBoolean(HomeSidePanelSettings.KEY_ENABLE, value).apply(); Handler.drain() }
private fun click(activity: LauncherUI) { verify(activity.toolbar.findViewWithTag<View>("hchat_home_avatar_header")?.performClick() == true, "real Runtime did not create callable header"); ValueAnimator.finishAll() }
private fun event(action: Int, x: Float, time: Long) = MotionEvent(action, x, 100f, time)
private fun lifecycle(runtime: HomeSidePanelRuntime, activity: LauncherUI, type: String) { runtime.onActivityEvent(WeChatLifecycleApi.ActivityEvent(activity, type)); Handler.drain() }
private fun refresh(activity: LauncherUI) { activity.window.decorView.viewTreeObserver.layout(); Handler.drain() }
private fun create(activity: LauncherUI): HomeSidePanelRuntime {
    WeChatApis.current = activity
    return HomeSidePanelRuntime(FeatureContext(activity)).also { verify(it.install(), "verified host install"); Handler.drain() }
}
private fun destroy(runtime: HomeSidePanelRuntime) {
    runtime.destroy(); Handler.drain(); ValueAnimator.finishAll(); View.frame(); Handler.drain()
    verify(sessions(runtime).isEmpty() && HookRegistry.get().entries.isEmpty() && prefs().listeners.isEmpty(), "destroy leaked real session/hook/prefs resources")
}

private fun test() {
    enable(true)
    val activity = LauncherUI()
    WeChatApis.current = activity
    val runtime = HomeSidePanelRuntime(FeatureContext(activity))
    val candidates = KavaReflector.declaredMethods(activity.javaClass).filter { it.parameterCount == 0 && it.returnType.name == "com.tencent.mm.ui.MainTabUI" && !KavaReflector.isStatic(it) }
    verify(candidates.size == 1 && candidates.single().name == "Q7", "real KavaRef candidate semantics on inherited Launcher shape")
    verify(KavaReflector.invoke(candidates.single(), activity) === activity.i.t, "real KavaRef invoke Q7 must return actual MainTabUI")
    verify(runtime.install(), "install should accept verified exact host")
    Handler.drain()
    verify(sessions(runtime).size == 1 && attached(runtime, activity), "install/bootstrap/attach/session/ensurePanelHost must attach real Drawer")
    val d = drawer(runtime, activity)
    verify(field(d, "attached") == true && activity.pager.parent !== activity.native, "actual Drawer must reparent native pager")
    verify(Editor.sessions.isEmpty(), "real content must stay lazy before open")
    click(activity)
    verify(d.isOpen() && field(d, "renderedProgress") == 1f && Editor.sessions.size == 1, "header toggle must really open/render/mount")
    val mounted = Editor.sessions.last()
    enable(false)
    verify(!d.isOpen() && mounted.disposed == 1, "prefs disable must close and dispose actual content")
    enable(true)
    activity.pager.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 200f, 0))
    activity.pager.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, 650f, 100))
    activity.pager.dispatchTouchEvent(event(MotionEvent.ACTION_UP, 650f, 120))
    ValueAnimator.finishAll()
    verify(d.isOpen() && activity.pager.originalEvents == listOf(0, 2, 3), "real hooked pager stream must open and send exactly one original CANCEL")
    activity.onBackPressed(); ValueAnimator.finishAll()
    verify(!d.isOpen() && activity.nativeBacks == 0, "native back must be consumed while drawer closes")
    println("PASS install -> bootstrap -> Session -> real Drawer attach, header open, prefs close, pager stream, native back")
    val post = KavaReflector.declaredMethods(runtime.javaClass).single { it.name == "postActive" }
    var postCalls = 0
    KavaReflector.invoke(post, runtime, { postCalls++; Unit }); Handler.drain()
    verify(postCalls == 1, "private postActive probe must really execute while active")
    KavaReflector.invoke(post, runtime, { postCalls++; Unit })
    val oldPost = Handler.tasks.single().task
    runtime.destroy(); Handler.drain()
    verify(sessions(runtime).isEmpty() && HookRegistry.get().entries.isEmpty(), "destroy must remove sessions/hooks")
    verify(activity.pager.parent === activity.native && activity.native.childCount == 1, "destroy must restore native tree")
    verify(activity.window.decorView.viewTreeObserver.layouts.isEmpty() && prefs().listeners.isEmpty(), "destroy must remove layout/prefs listeners")
    runtime.attach(activity); Handler.drain()
    verify(sessions(runtime).isEmpty(), "late attach after destroy must be rejected")
    oldPost.run(); Handler.drain()
    verify(postCalls == 1, "saved posted callback must be active-gated after destroy")
    KavaReflector.invoke(post, runtime, { postCalls++; Unit })
    verify(Handler.tasks.isEmpty() && postCalls == 1, "postActive must reject new work after destroy")
    View.frame(); Handler.drain()
    println("PASS destroy: native restore, hooks/listeners release, queued and late postActive rejection")

    // The exact header alone proves nothing: force three real resolver failure stages.
    for (stage in listOf("main-tab", "pager", "parent", "invoke")) {
        val late = LauncherUI()
        val original = late.i.t!!
        when (stage) {
            "main-tab" -> late.i.t = null
            "pager" -> original.setPager(null)
            "parent" -> late.native.removeView(late.pager)
            "invoke" -> late.getterFails = true
        }
        val owner = create(late)
        verify(!attached(owner, late) && field(drawer(owner, late), "attached") == false, "$stage must never pretend to attach")
        verify(late.window.decorView.childCount == 2 && late.native.listeners.isEmpty(), "$stage must not leak overlay/listener")
        verify(Editor.sessions.all { it.disposed == 1 }, "$stage must not eagerly mount content")
        when (stage) {
            "main-tab" -> late.i.t = original
            "pager" -> original.setPager(late.pager)
            "parent" -> late.native.addView(late.pager, android.widget.FrameLayout.LayoutParams(-1, -1))
            "invoke" -> late.getterFails = false
        }
        refresh(late)
        verify(attached(owner, late) && field(drawer(owner, late), "attached") == true, "$stage ready->real layout refresh must attach")
        click(late)
        verify(drawer(owner, late).isOpen(), "$stage late attach must remain enabled and open")
        destroy(owner)
        verify(late.pager.parent === late.native && late.window.decorView.childCount == 2, "$stage destroy tree restore")
    }
    println("PASS late-ready: absent mainTab, absent private pager, absent parent and throwing Q7 recover on actual global-layout refresh")

    val first = LauncherUI(); val second = LauncherUI()
    val multi = create(first); multi.attach(second)
    verify(sessions(multi).size == 2 && attached(multi, first) && attached(multi, second), "two actual Sessions must own two attached Drawers")
    click(first); val firstContent = Editor.sessions.last(); click(second); val secondContent = Editor.sessions.last()
    verify(firstContent !== secondContent && firstContent.disposed == 0 && secondContent.disposed == 0, "content owners must be isolated")
    first.i.t!!.e = 1; first.i.t!!.adapter().onPageSelected(1)
    verify(!drawer(multi, first).isOpen() && firstContent.disposed == 1 && drawer(multi, second).isOpen() && secondContent.disposed == 0, "selected tab closes only owning Session")
    first.i.t!!.e = 0; first.i.t!!.adapter().onPageSelected(0); click(first)
    lifecycle(multi, first, "pause")
    verify(!Editor.sessions.last().currentlyActive && secondContent.currentlyActive, "pause should only pause own content")
    lifecycle(multi, first, "resume")
    verify(Editor.sessions.last().currentlyActive, "resume should reactivate own real Host content")
    WeChatApis.current = android.app.Activity()
    multi.onChatPageChanged(WeChatChatPageApi.ChatPageEvent(true)); Handler.drain()
    verify(!drawer(multi, first).isOpen() && !drawer(multi, second).isOpen() && secondContent.disposed == 1, "chat ENTER must close owned Launchers even currentActivity changed")
    click(first)
    verify(!drawer(multi, first).isOpen(), "chat visible gate must block toolbar opening")
    multi.onChatPageChanged(WeChatChatPageApi.ChatPageEvent(false)); Handler.drain(); click(first)
    verify(drawer(multi, first).isOpen(), "chat EXIT must restore own Launcher availability")
    lifecycle(multi, second, "destroy")
    verify(sessions(multi).size == 1 && drawer(multi, first).isOpen() && second.pager.parent === second.native, "destroy one Activity must preserve other Session")
    first.i.t!!.adapter().onPageScrolled(0, .3f, 80)
    verify(!drawer(multi, first).isOpen(), "actual tab scroll hook closes owning drawer")
    destroy(multi)
    println("PASS multi-Session isolation: tab selection/scroll, pause/resume, chat currentActivity handoff, one-Activity destroy")

    val off = LauncherUI(); enable(false); val offRuntime = create(off)
    verify(attached(offRuntime, off) && !drawer(offRuntime, off).isOpen(), "Runtime layer can attach while disabled without mounting content")
    val beforeEnable = Editor.sessions.size
    off.pager.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 200f, 0)); off.pager.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, 700f, 100)); off.pager.dispatchTouchEvent(event(MotionEvent.ACTION_UP, 700f, 110))
    verify(!drawer(offRuntime, off).isOpen() && Editor.sessions.size == beforeEnable, "disabled touch stream must stay native")
    enable(true); click(off); verify(drawer(offRuntime, off).isOpen(), "prefs false->true must activate existing Runtime Session")
    drawer(offRuntime, off).close(false)
    off.pager.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 200f, 0)); off.pager.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, 400f, 1000)); off.pager.dispatchTouchEvent(event(MotionEvent.ACTION_CANCEL, 400f, 1001)); ValueAnimator.finishAll()
    verify(!drawer(offRuntime, off).isOpen(), "short progress CANCEL must settle closed in actual hooked stream")
    destroy(offRuntime)
    println("PASS existing Runtime prefs false->true and native/claimed CANCEL stream")

    WeChatApis.current = null
    LauncherUI.currentInstance = null
    val waitingRuntime = HomeSidePanelRuntime(FeatureContext(android.content.Context()))
    verify(waitingRuntime.install(), "install without Launcher should enter bounded bootstrap")
    Handler.drain()
    val lateBootstrap = Handler.tasks.single().task
    val viaNative = LauncherUI(); LauncherUI.currentInstance = viaNative
    Handler.delayed()
    verify(attached(waitingRuntime, viaNative), "real native static getInstance fallback must attach late Launcher")
    destroy(waitingRuntime)
    lateBootstrap.run(); Handler.drain()
    verify(sessions(waitingRuntime).isEmpty() && Handler.tasks.isEmpty(), "saved bootstrap after destroy must not reattach/requeue")
    LauncherUI.currentInstance = null
    println("PASS bootstrap native accessor, delayed Launcher and destroy-raced bootstrap callback")

    val unknown = LauncherUI()
    android.content.pm.PackageManager.info.versionCode = 3221
    val unknownRuntime = HomeSidePanelRuntime(FeatureContext(unknown))
    verify(!unknownRuntime.install() && HookRegistry.get().entries.isEmpty() && prefs().listeners.isEmpty(), "wrong code must stop before listener/hook installation")
    unknownRuntime.destroy()
    android.content.pm.PackageManager.info.versionCode = 3220
    verify(HomeSidePanelHostProfile.from("8.0.78", 3180)?.mainUiListField == "x" && HomeSidePanelHostProfile.from("8.0.80", 3220)?.mainUiListField == "w", "real exact old/new host profiles")
    verify(HomeSidePanelHostProfile.from("8.0.78", 3220) == null && HomeSidePanelHostProfile.from("8.0.80", 3180) == null, "real wrong-code profile gate")
    println("PASS complete Runtime behavior assertions=$assertions")
}

private fun legacy() {
    android.content.pm.PackageManager.info.versionName = "8.0.78"
    android.content.pm.PackageManager.info.versionCode = 3180
    enable(true)
    val old = LauncherUI(); val runtime = create(old)
    verify(attached(runtime, old), "legacy real profile ABI must attach")
    verify(field(session(runtime, old), "useOriginalUi") == false && field(session(runtime, old), "originalToolbar") == null, "old version must preserve legacy header path")
    click(old); verify(drawer(runtime, old).isOpen(), "legacy actual header must open real drawer")
    enable(false); verify(!drawer(runtime, old).isOpen(), "legacy existing prefs close behavior")
    destroy(runtime)
    enable(true)
    val error = IllegalStateException("legacy current API failure remains legacy")
    WeChatApis.currentError = error; LauncherUI.currentInstance = old
    val legacyFailure = HomeSidePanelRuntime(FeatureContext(old))
    verify(legacyFailure.install(), "legacy failure branch still installs old hooks")
    verify(runCatching { Handler.drain() }.exceptionOrNull() === error && sessions(legacyFailure).isEmpty(), "3220 optional current API recovery must leave old version behavior unchanged")
    destroy(legacyFailure)
    WeChatApis.currentError = null; LauncherUI.currentInstance = null
    println("PASS complete Runtime behavior legacy assertions=$assertions")
}

private fun toolbarIsolation() {
    enable(true)
    val retryActivity = LauncherUI()
    WeChatApis.current = retryActivity
    val start = t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelToolbar.attempts
    t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelToolbar.failures = 1
    val retryRuntime = HomeSidePanelRuntime(FeatureContext(retryActivity))
    verify(retryRuntime.install(), "toolbar failure must not reject Runtime install")
    Handler.drain()
    verify(sessions(retryRuntime).size == 1, "optional toolbar throw must preserve published Runtime Session")
    verify(attached(retryRuntime, retryActivity) && field(drawer(retryRuntime, retryActivity), "attached") == true, "optional toolbar throw must preserve real attached Drawer")
    verify(retryActivity.toolbar.findViewWithTag<View>("hchat_home_avatar_header") == null, "injected toolbar boundary must truly fail")
    retryActivity.pager.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 200f, 0))
    retryActivity.pager.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, 650f, 100))
    retryActivity.pager.dispatchTouchEvent(event(MotionEvent.ACTION_UP, 650f, 110)); ValueAnimator.finishAll()
    verify(drawer(retryRuntime, retryActivity).isOpen() && field(drawer(retryRuntime, retryActivity), "renderedProgress") == 1f, "gesture must still really open/render while optional toolbar absent")
    repeat(20) { refresh(retryActivity) }
    verify(t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelToolbar.attempts == start + 1, "failed header must not rebuild on every layout during backoff")
    android.os.SystemClock.now += 1499L; refresh(retryActivity)
    verify(t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelToolbar.attempts == start + 1, "header retry must respect 1500ms backoff")
    android.os.SystemClock.now += 1L; refresh(retryActivity)
    verify(t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelToolbar.attempts == start + 2, "real layout after backoff must recover header")
    verify(retryActivity.toolbar.findViewWithTag<View>("hchat_home_avatar_header") != null, "recovered toolbar must mount into actual native host")
    drawer(retryRuntime, retryActivity).close(false); click(retryActivity)
    verify(drawer(retryRuntime, retryActivity).isOpen(), "recovered actual toolbar toggle")
    destroy(retryRuntime)

    for (gate in listOf("disabled", "other-tab")) {
        enable(true)
        val gated = LauncherUI()
        val before = t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelToolbar.attempts
        t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelToolbar.failures = 1
        val owner = create(gated)
        verify(attached(owner, gated), "$gate header failure preserves drawer")
        if (gate == "disabled") enable(false) else { gated.i.t!!.e = 1; gated.i.t!!.adapter().onPageSelected(1) }
        android.os.SystemClock.now += 1600L
        repeat(20) { refresh(gated) }
        verify(t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelToolbar.attempts == before + 1, "$gate must not retry optional header while home unavailable")
        if (gate == "disabled") enable(true) else { gated.i.t!!.e = 0; gated.i.t!!.adapter().onPageSelected(0) }
        verify(t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelToolbar.attempts == before + 2, "$gate return must recover header on actual state refresh")
        click(gated); verify(drawer(owner, gated).isOpen(), "$gate return drawer open")
        destroy(owner)
    }
    println("PASS complete Runtime behavior toolbar isolation assertions=$assertions")
}

private fun currentFallback() {
    enable(true)
    val viaNative = LauncherUI()
    LauncherUI.currentInstance = viaNative
    WeChatApis.current = null
    val failure = IllegalStateException("injected currentActivity API boundary")
    WeChatApis.currentError = failure
    val runtime = HomeSidePanelRuntime(FeatureContext(viaNative))
    verify(runtime.install(), "current API failure must not reject Runtime install")
    val aborted = runCatching { Handler.drain() }.exceptionOrNull()
    verify(aborted == null, "currentActivity API exception must not abort native fallback: $aborted")
    verify(sessions(runtime).size == 1 && attached(runtime, viaNative), "current API failure must use real native getInstance and attach Drawer")
    verify(t.mma.utils.HLog.errors.any { it === failure }, "current API failure must preserve actual Throwable diagnostic")
    click(viaNative); verify(drawer(runtime, viaNative).isOpen(), "native fallback must produce genuinely usable drawer")
    destroy(runtime)
    LauncherUI.currentInstance = null
    val lateRuntime = HomeSidePanelRuntime(FeatureContext(android.content.Context()))
    verify(lateRuntime.install(), "failing optional current API without native host still installs")
    val delayedAbort = runCatching { Handler.drain() }.exceptionOrNull()
    verify(delayedAbort == null && Handler.tasks.size == 1, "optional current API failure must retain one bounded bootstrap retry when native host absent")
    val savedRetry = Handler.tasks.single().task
    LauncherUI.currentInstance = viaNative
    Handler.delayed()
    verify(attached(lateRuntime, viaNative), "later native host readiness must recover despite current API continuing to throw")
    destroy(lateRuntime)
    savedRetry.run(); verify(Handler.tasks.isEmpty() && sessions(lateRuntime).isEmpty(), "destroy-raced fallback retry must stay inert")
    WeChatApis.currentError = null; LauncherUI.currentInstance = null
    println("PASS complete Runtime behavior current API fallback assertions=$assertions")
}

fun main(args: Array<String>) {
    try {
        when(args.singleOrNull()) {
            "legacy" -> legacy()
            "toolbar-isolation" -> toolbarIsolation()
            "current-fallback" -> currentFallback()
            "normal" -> test()
            else -> { test(); toolbarIsolation(); currentFallback() }
        }
    }
    catch (error: AssertionError) { System.err.println("BEHAVIOR_ASSERTION: ${error.message}"); error.printStackTrace(); kotlin.system.exitProcess(42) }
}
