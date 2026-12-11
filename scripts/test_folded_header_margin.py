#!/usr/bin/env python3
"""Execute unmodified production folded-header Geometry/Owner/Runtime/Feature on JVM.

Android doubles supply coordinates, frames, listeners and native hooks, not a
second implementation of the repair policy. All three production files compile
whole; assertions call their real functions. The companion SDK check uses the
real Android 36 SDK instead of these execution-only doubles.
"""
from __future__ import annotations
import os
from pathlib import Path
import subprocess
import tempfile
from check_folded_header_sdk import (SOURCES, compile_kotlin, project_stubs,
                                     source_hashes, write_stubs)


def android_stubs():
    return {
        'AndroidOs.kt': r'''package android.os
class Bundle
object Build { object VERSION { @JvmField var SDK_INT: Int = 36 } }
''',
        'AndroidGraphics.kt': r'''package android.graphics
class Rect
class Insets(val top: Int)
''',
        'AndroidResources.kt': r'''package android.content.res
class Resources {
    val ids = mutableMapOf("ei" to 0x7f0a00d4, "ez" to 0x7f0a00eb, "odk" to 0x7f0a6b73)
    fun getIdentifier(name: String, type: String, pkg: String): Int = ids[name] ?: 0
}
''',
        'AndroidPackageManager.kt': r'''package android.content.pm
class PackageInfo { var versionName: String? = "8.0.78"; var longVersionCode = 3180L; var versionCode = 3180 }
class PackageManager { val info = PackageInfo(); fun getPackageInfo(pkg: String, flags: Int) = info }
''',
        'AndroidContext.kt': r'''package android.content
import android.content.pm.PackageManager
import android.content.res.Resources
open class Context {
    var packageName = "com.tencent.mm"
    val packageManager = PackageManager()
    val resources = Resources()
}
''',
        'AndroidAnimation.kt': r'''package android.view.animation
class Animation(var ended: Boolean = false) { fun hasEnded() = ended }
''',
        'AndroidView.kt': r'''package android.view
import android.content.res.Resources
import android.graphics.Insets
import android.view.animation.Animation
class WindowInsets(var top: Int) {
    fun getInsets(type: Int) = Insets(top)
    object Type { fun statusBars(): Int = 1 }
}
class ViewTreeObserver {
    fun interface OnPreDrawListener { fun onPreDraw(): Boolean }
    var isAlive = true
    val listeners = mutableListOf<OnPreDrawListener>()
    var cancellations = 0
    fun addOnPreDrawListener(listener: OnPreDrawListener) { listeners.add(listener) }
    fun removeOnPreDrawListener(listener: OnPreDrawListener) { listeners.remove(listener) }
    fun dispatch(): Boolean {
        val allowed = listeners.toList().map { it.onPreDraw() }.all { it }
        if (!allowed) cancellations++
        return allowed
    }
}
open class View {
    var id = 0
    var parent: ViewGroup? = null
    val resources = Resources()
    val viewTreeObserver = ViewTreeObserver()
    var translationX = 0f; var translationY = 0f
    var scaleX = 1f; var scaleY = 1f; var rotation = 0f; var alpha = 1f
    var scrollX = 0; var scrollY = 0
    var animation: Animation? = null
    var top = 0; var height = 56; var paddingTop = 0
    var isLayoutRequested = false
    var isAttachedToWindow = true
    var visible = true
    val isShown: Boolean get() = visible && (parent?.isShown ?: true)
    val rootView: View get() = parent?.rootView ?: this
    var rootWindowInsets: WindowInsets? = WindowInsets(140)
    var windowY = 0; var screenY = 0
    var writes = 0
    var layoutParams: ViewGroup.LayoutParams? = ViewGroup.MarginLayoutParams()
        set(value) { field = value; writes++; isLayoutRequested = true }
    fun getLocationInWindow(destination: IntArray) { destination[0] = 0; destination[1] = windowY }
    fun getLocationOnScreen(destination: IntArray) { destination[0] = 0; destination[1] = screenY }
}
open class ViewGroup: View() {
    open class LayoutParams
    class MarginLayoutParams: LayoutParams() { var topMargin = 0; var leftMargin = 7; var rightMargin = 9; var bottomMargin = 11 }
    val children = mutableListOf<View>()
    var childReads = 0
    val childCount: Int get() { childReads++; return children.size }
    fun getChildAt(index: Int): View { childReads++; return children[index] }
    fun add(view: View) { children.add(view); view.parent = this }
    fun remove(view: View) { children.remove(view); view.parent = null }
}
class Window(var decorView: View = ViewGroup())
''',
        'AndroidActivity.kt': r'''package android.app
import android.content.Context
import android.os.Bundle
import android.view.Window
open class Activity: Context() {
    val window = Window()
    var isFinishing = false; var isDestroyed = false
    open fun onCreate(bundle: Bundle) {}
    open fun onResume() {}
    open fun onWindowFocusChanged(focus: Boolean) {}
    open fun onDestroy() {}
}
''',
        'AndroidWidgets.kt': r'''package android.widget
import android.view.ViewGroup
open class AbsListView: ViewGroup()
open class ListView: AbsListView()
open class LinearLayout: ViewGroup()
''',
        'NativeBar.kt': r'''package androidx.appcompat.widget
import android.graphics.Rect
import android.view.ViewGroup
class ActionBarContainer: ViewGroup()
class ActionBarOverlayLayout: ViewGroup() { fun fitSystemWindows(rect: Rect): Boolean = true }
''',
        'NativeActivity.kt': r'''package com.tencent.mm.ui.conversation
import android.app.Activity
import android.os.Bundle
open class ConvBoxServiceConversationUI: Activity() {
    @JvmField var chattingView: android.view.View? = null
    override fun onCreate(bundle: Bundle) {}
    override fun onResume() {}
    override fun onWindowFocusChanged(focus: Boolean) {}
    override fun onDestroy() {}
}
class OtherConversation: ConvBoxServiceConversationUI()
''',
        'NativeChat.kt': r'''package com.tencent.mm.ui.tools
class TestTimeForChatting: android.view.ViewGroup()
''',
        'NativeHome.kt': r'''package com.tencent.mm.ui
import android.app.Activity
import android.view.View
class HomeUI { companion object { @JvmStatic fun s(activity: Activity, view: View) {} } }
''',
        'NativeRecycler.kt': r'''package fixture
class RecyclerView: android.view.ViewGroup()
class DerivedList: android.widget.ListView()
''',
    }


TEST = r'''package t.mma.hooks.items.foldedheader
import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.Animation
import android.widget.LinearLayout
import android.widget.ListView
import androidx.appcompat.widget.ActionBarContainer
import androidx.appcompat.widget.ActionBarOverlayLayout
import com.tencent.mm.ui.conversation.ConvBoxServiceConversationUI
import com.tencent.mm.ui.conversation.OtherConversation
import com.tencent.mm.ui.tools.TestTimeForChatting
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog

private var assertions = 0
private fun eq(expected: Any?, actual: Any?, label: String) {
    assertions++
    check(expected == actual) { "$label expected=$expected actual=$actual" }
}
private fun s(status: Int? = 140, y: Int = 140, padding: Int = 0,
              margin: Int = 140, top: Int = padding + margin) =
    FoldedHeaderGeometry.Snapshot(status, y, padding, margin, top)

private fun geometry() {
    val cases = listOf(
        "normal native inset" to (s(y = 0) to null),
        "duplicate140" to (s() to 0),
        "parent padded140" to (s(y = 0, padding = 140) to 0),
        "split padding" to (s(y = 120, padding = 20) to 0),
        "one px lower" to (s(y = 139) to 0),
        "one px higher" to (s(y = 141) to 0),
        "two px lower" to (s(y = 138) to null),
        "two px higher" to (s(y = 142) to null),
        "missing inset" to (s(status = null) to null),
        "zero inset" to (s(status = 0, margin = 0, y = 0) to null),
        "negative inset" to (s(status = -1, margin = -1, y = -1) to null),
        "rotation84" to (s(status = 84, y = 84, margin = 84) to 0),
        "rotation landscape0" to (s(status = 0, y = 0, margin = 140) to null),
        "business margin180" to (s(margin = 180) to null),
        "business parent180" to (s(y = 180) to null),
        "already0" to (s(margin = 0) to null),
        "not laid out" to (s(top = 0) to null),
        "stale laid out" to (s(top = 139) to null),
        "large y overflow" to (s(y = Int.MAX_VALUE, padding = Int.MAX_VALUE, top = 140) to null),
        "large top overflow" to (s(y = -Int.MAX_VALUE, padding = Int.MAX_VALUE, top = Int.MIN_VALUE + 139) to null)
    )
    for ((label, pair) in cases) eq(pair.second, FoldedHeaderGeometry.replacement(pair.first), label)
    println("PASS production Geometry ${cases.size} cases: normal/dup140/missing/zero/rotation/business/stale/overflow")
}

private fun owners() {
    val owner = FoldedHeaderMarginOwner()
    eq(0, owner.update(s()), "owner initial dedup")
    repeat(1000) { eq(null, owner.update(s(margin = 0)), "stable owner $it") }
    eq(140, owner.release(s(margin = 0)), "disable restore same inset")
    eq(null, owner.release(s(margin = 0)), "release once")
    eq(0, owner.update(s()), "acquire again")
    owner.nativeWrite()
    eq(null, owner.release(s(margin = 0)), "native same0 writes invalidate owner")
    eq(0, owner.update(s()), "acquire after native")
    eq(140, owner.update(s(y = 0, margin = 0)), "same inset parent loses avoidance")
    eq(null, owner.release(s(margin = 0)), "parent restore consumed ownership")
    eq(0, owner.update(s()), "acquire for rotation")
    eq(0, owner.update(s(status = 84, y = 84, margin = 84)), "rotation accepts new native inset")
    eq(84, owner.release(s(status = 84, y = 84, margin = 0)), "rotation release current epoch")
    eq(0, owner.update(s()), "acquire for old epoch")
    eq(null, owner.release(s(status = 84, y = 84, margin = 0)), "release rejects stale epoch")
    eq(0, owner.update(s()), "acquire for foreign margin")
    eq(null, owner.update(s(margin = 180)), "native business margin wins")
    eq(null, owner.release(s(margin = 0)), "foreign margin invalidates ownership")
    eq(0, owner.update(s()), "acquire for missing inset")
    eq(null, owner.update(s(status = null, margin = 0)), "missing inset suspends")
    eq(140, owner.release(s(margin = 0)), "same inset returns after missing")
    eq(0, owner.update(s()), "acquire for zero inset")
    eq(null, owner.update(s(status = 0, margin = 0)), "zero epoch invalidates")
    eq(null, owner.release(s(margin = 0)), "zero epoch cannot replay old")
    println("PASS production Owner 1000 stable frames; native same0/parent loss/rotation/release/business/missing/zero")
}

private class Fixture(val activity: ConvBoxServiceConversationUI = ConvBoxServiceConversationUI()) {
    val decor = ViewGroup()
    val overlay = ActionBarOverlayLayout()
    val title = ActionBarContainer()
    val linear = LinearLayout()
    val list = ListView()
    val runtime = FoldedHeaderRuntime(activity.javaClass.classLoader)
    val params: ViewGroup.MarginLayoutParams get() = title.layoutParams as ViewGroup.MarginLayoutParams
    init {
        activity.window.decorView = decor
        decor.add(overlay); overlay.add(title); decor.add(linear); linear.add(list)
        title.id = 0x7f0a00d4; list.id = 0x7f0a6b73
        overlay.windowY = 140; params.topMargin = 140; title.top = 140
    }
    fun layout() { title.top = overlay.paddingTop + params.topMargin; title.isLayoutRequested = false; overlay.isLayoutRequested = false }
    fun start() { runtime.install(); runtime.watch(activity) }
    fun frame(): Boolean = decor.viewTreeObserver.dispatch()
    fun close() = runtime.close()
}

private fun noRepair(label: String, change: (Fixture) -> Unit) {
    val f = Fixture(); change(f); val nativeMargin = f.params.topMargin; f.start()
    repeat(10) { f.frame() }
    eq(nativeMargin, f.params.topMargin, label)
    eq(0, f.title.writes, "$label no writes")
    f.close()
}

private fun runtimeFrames() {
    val normal = Fixture(); normal.overlay.windowY = 0; normal.start()
    repeat(1000) { eq(true, normal.frame(), "normal frame") }
    eq(140, normal.params.topMargin, "normal native margin preserved")
    eq(0, normal.title.writes, "normal zero writes")
    normal.close()

    val f = Fixture(); f.start(); f.start()
    eq(1, f.decor.viewTreeObserver.listeners.size, "watch idempotent")
    eq(false, f.frame(), "repair cancels stale first draw")
    eq(0, f.params.topMargin, "runtime production dedup140")
    eq(listOf(7, 9, 11), listOf(f.params.leftMargin, f.params.rightMargin, f.params.bottomMargin), "only top margin")
    eq(1, f.title.writes, "first repair one write")
    f.layout()
    repeat(1000) { eq(true, f.frame(), "runtime stable $it") }
    eq(1, f.title.writes, "1000 runtime frames no repeated writes")
    eq(1, f.decor.viewTreeObserver.cancellations, "one settled cancellation")
    f.overlay.windowY = 0
    eq(false, f.frame(), "parent loses avoidance cancels restore")
    eq(140, f.params.topMargin, "parent loss returns native140")
    f.layout(); eq(true, f.frame(), "restored parent draws")
    f.close(); eq(0, f.decor.viewTreeObserver.listeners.size, "close removes observer")

    val pending = Fixture(); pending.title.isLayoutRequested = true; pending.title.top = 0; pending.start()
    eq(true, pending.frame(), "pending first layout draws unchanged")
    eq(140, pending.params.topMargin, "pending layout no speculative removal")
    pending.layout(); eq(false, pending.frame(), "layout completed repair")
    pending.layout(); eq(true, pending.frame(), "settle next frame")
    pending.runtime.forget(pending.activity)
    eq(140, pending.params.topMargin, "forget restores native")
    eq(0, pending.decor.viewTreeObserver.listeners.size, "forget removes listener")
    pending.close()

    println("PASS production Runtime normal + dup140 + 1000 stable frames + first-layout settle + parent restoration + only top margin")
}

private fun runtimeGates() {
    val wrong = Fixture(OtherConversation()); wrong.start()
    eq(0, wrong.decor.viewTreeObserver.listeners.size, "exact Activity host rejects subclass")
    eq(140, wrong.params.topMargin, "wrong host margin unchanged"); wrong.close()
    noRepair("wrong ei/ez id") { it.title.id = 0x7f0a00eb }
    noRepair("missing ei resource") { it.decor.resources.ids.remove("ei") }
    noRepair("missing odk resource") { it.decor.resources.ids.remove("odk") }
    noRepair("wrong native bar parent") { it.overlay.remove(it.title); it.decor.add(it.title) }
    noRepair("derived ListView rejected") {
        it.linear.remove(it.list); it.linear.add(fixture.DerivedList().also { v -> v.id = 0x7f0a6b73 })
    }
    noRepair("ListView non-linear parent") { it.linear.remove(it.list); it.decor.add(it.list) }
    noRepair("fold list hidden") { it.list.visible = false }
    noRepair("real chat visible") { it.activity.chattingView = TestTimeForChatting() }
    noRepair("real chat exit animation") { it.activity.chattingView = TestTimeForChatting().also { v -> v.visible = false; v.animation = Animation(false) } }
    noRepair("inset missing") { it.decor.rootWindowInsets = null }
    noRepair("inset zero") { it.decor.rootWindowInsets = WindowInsets(0) }
    noRepair("business margin") { it.params.topMargin = 180; it.title.top = 180 }
    noRepair("business parent offset") { it.overlay.windowY = 180 }
    noRepair("window origin mismatch") { it.decor.windowY = 90 }
    noRepair("unattached decor") { it.decor.isAttachedToWindow = false }
    noRepair("destroyed host") { it.activity.isDestroyed = true }
    noRepair("finishing host") { it.activity.isFinishing = true }
    noRepair("title layout requested") { it.title.isLayoutRequested = true }
    noRepair("overlay layout requested") { it.overlay.isLayoutRequested = true }
    noRepair("stale title bounds") { it.title.top = 0 }
    noRepair("zero title height") { it.title.height = 0 }
    val mutations: List<Pair<String, (View) -> Unit>> = listOf(
        "translationX" to { v -> v.translationX = 1f }, "translationY" to { v -> v.translationY = 1f },
        "scaleX" to { v -> v.scaleX = 0.9f }, "scaleY" to { v -> v.scaleY = 0.9f },
        "rotation" to { v -> v.rotation = 1f }, "scrollX" to { v -> v.scrollX = 1 },
        "scrollY" to { v -> v.scrollY = 1 }, "alpha" to { v -> v.alpha = 0.9f },
        "animation" to { v -> v.animation = Animation(false) }
    )
    for ((name, mutate) in mutations) {
        noRepair("title $name") { mutate(it.title) }
        noRepair("parent $name") { mutate(it.overlay) }
        noRepair("decor $name") { mutate(it.decor) }
    }
    val exit = Fixture(); val chat = TestTimeForChatting().also { it.visible = false; it.animation = Animation(false) }
    exit.activity.chattingView = chat; exit.start(); eq(true, exit.frame(), "exit suspended")
    chat.animation!!.ended = true; eq(false, exit.frame(), "exit ended permits fold repair"); exit.layout(); exit.close()
    println("PASS Runtime exact host/id/parents/ordinary ListView + real-chat visibility/exit-animation + 27 stable-chain transform gates")
}

private fun scans() {
    val f = Fixture()
    val chat = TestTimeForChatting(); f.decor.add(chat)
    repeat(200) { chat.add(View()) }; repeat(10000) { f.list.add(View()) }
    val recycler = fixture.RecyclerView(); repeat(200) { recycler.add(View()) }; f.decor.add(recycler)
    f.start(); eq(false, f.frame(), "pruned rows still repair")
    eq(0, chat.childReads, "chat children never scanned")
    eq(0, f.list.childReads, "list rows never scanned")
    eq(0, recycler.childReads, "recycler rows never scanned")
    f.layout(); f.close()

    val budget = Fixture(); repeat(100) { budget.decor.add(View()) }; budget.start()
    repeat(8) { eq(true, budget.frame(), "budget rejects repair") }
    eq(140, budget.params.topMargin, "budget margin unchanged")
    eq(0, budget.decor.viewTreeObserver.listeners.size, "bounded discovery retries detach")
    check(budget.decor.childReads < 8 * 200) { "unbounded scan ${budget.decor.childReads}" }; assertions++
    budget.close()
    noRepair("duplicate bars ambiguous") {
        it.overlay.add(ActionBarContainer().also { v -> v.id = 0x7f0a00d4 })
    }
    noRepair("duplicate fold lists ambiguous") { it.linear.add(ListView().also { v -> v.id = 0x7f0a6b73 }) }
    println("PASS Runtime <=96-node scan, <=8 retries, duplicate ambiguity rejection, pruned ListView/RecyclerView/TestTimeForChatting rows")
}

private fun nativeAndLifecycle() {
    val registry = HookRegistry.get()
    val f = Fixture(); eq(true, f.runtime.install(), "install lifecycle and verified writers")
    eq(6, registry.handles.size, "six scoped hooks")
    eq(true, f.runtime.install(), "install duplicate safe"); eq(6, registry.handles.size, "no duplicate hooks")
    val activityType = "com.tencent.mm.ui.conversation.ConvBoxServiceConversationUI"
    registry.after(activityType, "onCreate", f.activity, Bundle())
    registry.after(activityType, "onResume", f.activity)
    registry.after(activityType, "onWindowFocusChanged", f.activity, true)
    eq(1, f.decor.viewTreeObserver.listeners.size, "create/resume/focus bind once")
    eq(false, f.frame(), "native ownership acquired"); f.layout()
    registry.before("androidx.appcompat.widget.ActionBarOverlayLayout", "fitSystemWindows", f.overlay, Rect())
    // A new native zero-inset fit supersedes our old snapshot, even with same-zero margin.
    f.params.topMargin = 0
    f.runtime.forget(f.activity)
    eq(0, f.params.topMargin, "native zero-inset fit policy supersedes snapshot")

    f.params.topMargin = 140; f.layout(); f.start(); eq(false, f.frame(), "reacquire after native"); f.layout()
    f.title.screenY = 0
    registry.before("com.tencent.mm.ui.HomeUI", "s", null, f.activity, f.title)
    f.params.topMargin = 0; f.runtime.forget(f.activity)
    eq(0, f.params.topMargin, "HomeUI.s native same0 wins release")

    f.params.topMargin = 140; f.layout(); f.start(); eq(false, f.frame(), "acquire before foreign native host"); f.layout()
    f.title.screenY = 0
    registry.before("com.tencent.mm.ui.HomeUI", "s", null, ConvBoxServiceConversationUI(), f.title)
    f.runtime.forget(f.activity)
    eq(140, f.params.topMargin, "HomeUI.s same-class foreign Activity does not invalidate bound owner")

    f.params.topMargin = 140; f.layout(); f.start(); eq(false, f.frame(), "acquire before skipped native"); f.layout()
    f.title.screenY = 140
    registry.before("com.tencent.mm.ui.HomeUI", "s", null, f.activity, f.title)
    f.runtime.forget(f.activity)
    eq(140, f.params.topMargin, "HomeUI.s skipped nonzeroY retains owner restore")

    f.params.topMargin = 140; f.layout(); f.start(); eq(false, f.frame(), "acquire before destroy"); f.layout()
    registry.before(activityType, "onDestroy", f.activity)
    eq(140, f.params.topMargin, "destroy restores owned same epoch")
    eq(0, f.decor.viewTreeObserver.listeners.size, "destroy removes listeners")
    f.close(); f.close(); eq(0, registry.handles.size, "close unhooks exactly once")
    f.start(); eq(0, f.decor.viewTreeObserver.listeners.size, "closed runtime stays inert")

    val burst = Fixture(); burst.runtime.install(); burst.start()
    val drawResults = mutableListOf<Boolean>()
    repeat(3) {
        registry.before("androidx.appcompat.widget.ActionBarOverlayLayout", "fitSystemWindows", burst.overlay, Rect())
        burst.params.topMargin = 140; burst.layout(); drawResults.add(burst.frame())
    }
    eq(listOf(false, false, true), drawResults, "at most two consecutive cancelled preDraw frames")
    burst.layout(); burst.close(); eq(0, registry.handles.size, "burst hook teardown")

    val rotated = Fixture(); rotated.start(); rotated.frame(); rotated.layout()
    rotated.decor.rootWindowInsets = WindowInsets(84); rotated.overlay.windowY = 84
    rotated.params.topMargin = 84; rotated.layout()
    eq(false, rotated.frame(), "rotation native84 repairs")
    rotated.layout(); rotated.close(); eq(84, rotated.params.topMargin, "rotation close restores84 not140")
    val stale = Fixture(); stale.start(); stale.frame(); stale.layout()
    stale.decor.rootWindowInsets = WindowInsets(0); stale.close()
    eq(0, stale.params.topMargin, "close stale epoch does not restore140")
    val replaced = Fixture(); replaced.start(); replaced.frame(); replaced.layout()
    val newParams = ViewGroup.MarginLayoutParams().also { it.topMargin = 180 }
    replaced.title.layoutParams = newParams; replaced.layout(); replaced.frame(); replaced.close()
    eq(180, replaced.params.topMargin, "new LayoutParams native business owner wins")
    val rebind = Fixture(); rebind.start(); rebind.frame(); rebind.layout()
    val newDecor = ViewGroup(); rebind.activity.window.decorView = newDecor; rebind.start()
    eq(0, rebind.decor.viewTreeObserver.listeners.size, "decor replacement releases old observer")
    eq(1, newDecor.viewTreeObserver.listeners.size, "decor replacement binds new observer")
    rebind.close()
    println("PASS full production lifecycle/native hooks: create/resume/focus/destroy/close/rebind, native same0, rotation84, foreign LayoutParams")
}

private fun features() {
    val registry = HookRegistry.get()
    val loader = ConvBoxServiceConversationUI::class.java.classLoader
    fun trial(version: String?, code: Long, pkg: String, sdk: Int, expected: Int) {
        val host = Context(); host.packageName = pkg; host.packageManager.info.versionName = version
        host.packageManager.info.longVersionCode = code; Build.VERSION.SDK_INT = sdk
        val feature = FoldedHeaderFeature(); val context = FeatureContext(host, loader)
        eq(true, feature.isEnabled(context), "independent always enabled compatibility feature")
        eq("native_folded_header_fix", feature.featureId(), "independent feature id")
        feature.installForTest(context); eq(expected, registry.handles.size, "feature gate $version/$code/$pkg/API$sdk")
        feature.closeForTest(); eq(0, registry.handles.size, "feature resource teardown")
    }
    trial("8.0.78", 3180L, "com.tencent.mm", 36, 6)
    trial("8.0.78", 3180L, "com.tencent.mm", 30, 6)
    trial("8.0.78", 3180L, "com.tencent.mm", 29, 0)
    trial("8.0.77", 3180L, "com.tencent.mm", 36, 0)
    trial("8.0.78", 3179L, "com.tencent.mm", 36, 0)
    trial("8.0.78", 3181L, "com.tencent.mm", 36, 0)
    trial(null, 3180L, "com.tencent.mm", 36, 0)
    trial("8.0.78", 3180L, "wrong.host", 36, 0)
    Build.VERSION.SDK_INT = 36
    println("PASS full production Feature strict package + 8.0.78/3180L + API>=30 gate, independent enable and owned teardown")
}

private fun installationFailures() {
    val registry = HookRegistry.get()
    val loader = ConvBoxServiceConversationUI::class.java.classLoader
    for (missing in listOf("com.tencent.mm.ui.HomeUI", "androidx.appcompat.widget.ActionBarOverlayLayout")) {
        val blockedLoader = object: ClassLoader(loader) {
            override fun loadClass(name: String): Class<*> {
                if (name == missing) throw ClassNotFoundException(name)
                return super.loadClass(name)
            }
        }
        val f = Fixture(); val runtime = FoldedHeaderRuntime(blockedLoader)
        eq(false, runtime.install(), "required native writer missing $missing")
        runtime.watch(f.activity); f.frame()
        eq(140, f.params.topMargin, "missing writer no margin write")
        eq(0, f.title.writes, "missing writer zero LayoutParams assignments")
        eq(0, f.decor.viewTreeObserver.listeners.size, "missing writer no observer")
        eq(0, registry.handles.size, "missing writer no partial hook leak")
        runtime.close(); f.close()
    }
    for (missing in listOf("s", "fitSystemWindows")) {
        val f = Fixture(); t.mma.utils.KavaReflector.missingMethods.add(missing)
        eq(false, f.runtime.install(), "required native writer method missing $missing")
        f.runtime.watch(f.activity); f.frame()
        eq(140, f.params.topMargin, "missing writer method no margin write")
        eq(0, f.title.writes, "missing writer method zero assignments")
        eq(0, f.decor.viewTreeObserver.listeners.size, "missing writer method no observer")
        eq(0, registry.handles.size, "missing writer method no partial hook leak")
        t.mma.utils.KavaReflector.missingMethods.clear(); f.close()
    }
    for (failed in listOf("onCreate", "onDestroy", "s", "fitSystemWindows")) {
        val f = Fixture(); registry.failMethod = failed
        val baselineErrors = HLog.errors.size
        eq(false, f.runtime.install(), "atomic hook install fails $failed")
        f.runtime.watch(f.activity); f.frame()
        eq(140, f.params.topMargin, "failed hook no margin write")
        eq(0, f.title.writes, "failed hook zero assignments")
        eq(0, f.decor.viewTreeObserver.listeners.size, "failed hook no observer")
        eq(0, registry.handles.size, "failed hook rolls back all handles")
        check(HLog.errors.size > baselineErrors) { "expected injected install error not logged" }; assertions++
        while (HLog.errors.size > baselineErrors) HLog.errors.removeAt(HLog.errors.lastIndex)
        registry.failMethod = null; f.close()
    }
    val uninstalled = Fixture(); uninstalled.runtime.watch(uninstalled.activity)
    eq(0, uninstalled.decor.viewTreeObserver.listeners.size, "uninstalled runtime never watches")
    uninstalled.close()
    println("PASS required HomeUI/overlay writer resolution, four atomic-install fault injections, no partial hooks/no margin writes")
}

fun main() {
    geometry(); owners(); runtimeFrames(); runtimeGates(); scans(); nativeAndLifecycle(); features()
    eq(0, HLog.errors.size, "production execution no swallowed geometry/hook errors")
    installationFailures()
    println("PASS folded-header production regression: $assertions assertions; no copied policy model")
}
'''


def main():
    before = source_hashes()
    with tempfile.TemporaryDirectory(prefix='folded-header-regression-') as temp:
        folder = Path(temp)
        files = write_stubs(folder, {**project_stubs(), **android_stubs(), 'FoldedRegression.kt': TEST})
        java, stdlib, output = compile_kotlin(folder, [*SOURCES, *files])
        subprocess.run([java, '-cp', os.pathsep.join(map(str, (output, stdlib))),
                        't.mma.hooks.items.foldedheader.FoldedRegressionKt'], check=True, timeout=30)
    assert before == source_hashes(), 'Production source changed during regression; rerun'
    for name, digest in before.items():
        print(f'SHA256 {digest} {name}')


if __name__ == '__main__':
    main()
