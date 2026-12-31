#!/usr/bin/env python3
"""Run the actual 3220 folded-list repair and the unchanged 3180 branch on a synthetic host."""
import os
from pathlib import Path
import subprocess
import tempfile

from check_folded_header_sdk import SOURCES, compile_kotlin, project_stubs, source_hashes, write_stubs
from test_folded_header_margin import android_stubs


TEST = r'''package t.mma.hooks.items.foldedheader
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ListView
import androidx.appcompat.widget.ActionBarContainer
import androidx.appcompat.widget.ActionBarOverlayLayout
import com.tencent.mm.ui.conversation.ConvBoxServiceConversationUI
import com.tencent.mm.ui.tools.TestTimeForChatting
import t.mma.hooks.core.HookRegistry

private var assertions = 0
private fun eq(expected: Any?, actual: Any?, label: String) {
    assertions++; check(expected == actual) { "$label expected=$expected actual=$actual" }
}
private class Fixture(profile: FoldedHeaderHostProfile = FoldedHeaderHostProfile.WX_8080) {
    val activity = ConvBoxServiceConversationUI()
    val decor = ViewGroup()
    val overlay = ActionBarOverlayLayout()
    val title = ActionBarContainer()
    val linear = LinearLayout()
    val list = ListView()
    var nativeListY = 0
    val params get() = list.layoutParams as ViewGroup.MarginLayoutParams
    val barParams get() = title.layoutParams as ViewGroup.MarginLayoutParams
    val runtime = FoldedHeaderRuntime(activity.javaClass.classLoader, profile)
    init {
        activity.window.decorView = decor
        decor.rootWindowInsets = WindowInsets(129)
        decor.add(overlay); overlay.add(title); decor.add(linear); linear.add(list)
        overlay.windowY = 129
        title.id = 0x7f0a00d4; title.height = 96; list.id = 0x7f0a6b73
        layout(); check(runtime.install()); runtime.watch(activity)
    }
    fun layout() {
        title.top = overlay.paddingTop + barParams.topMargin
        title.windowY = overlay.windowY + title.top
        list.windowY = nativeListY + params.topMargin
        title.isLayoutRequested = false; overlay.isLayoutRequested = false
        linear.isLayoutRequested = false; list.isLayoutRequested = false
    }
    fun frame() = decor.viewTreeObserver.dispatch()
    fun close() { runtime.close(); eq(0, HookRegistry.get().handles.size, "hooks released") }
}
fun main() {
    val owner = FoldedListTopOwner()
    eq(225, owner.update(129, 129, 96, 0, 0), "first row below full measured header")
    repeat(2000) { eq(null, owner.update(129, 129, 96, 225, 225), "stable no accumulation") }
    eq(96, owner.update(129, 129, 96, 354, 225), "native status inset added later")
    eq(0, owner.update(129, 129, 96, 321, 96), "native layout now supplies whole space")
    eq(null, owner.release(0), "native recovery relinquishes ownership")
    for (inset in listOf<Int?>(null, 0, -1)) eq(null, owner.update(inset, 129, 96, 0, 0), "invalid inset")
    eq(null, owner.update(129, 258, 96, 0, 0), "displaced title waits for margin repair")
    eq(null, owner.update(129, 129, 0, 0, 0), "unmeasured title")
    eq(null, owner.update(129, 129, 96, -1, 0), "negative window position")
    eq(null, owner.update(129, 129, 96, 225, 0), "native safe list")
    eq(225, owner.update(129, 129, 96, 0, 0), "reacquire")
    eq(null, owner.release(31), "foreign margin never restored")
    eq(225, owner.update(129, 129, 96, 7, 7), "preserve native baseline")
    eq(7, owner.release(225), "restore original baseline")

    val f = Fixture()
    eq(false, f.frame(), "overlap suppresses stale frame")
    eq(225, f.params.topMargin, "3220 first row safe")
    eq(listOf(7,9,11), listOf(f.params.leftMargin,f.params.rightMargin,f.params.bottomMargin), "other margins intact")
    f.layout()
    repeat(1000) { eq(true, f.frame(), "stable frame"); eq(225, f.list.windowY, "list stays below title") }
    eq(1, f.list.writes, "only one list write")
    eq(0, f.title.writes, "already correct title never moved")
    f.close(); eq(0, f.params.topMargin, "close restores native list")

    val native = Fixture(); native.nativeListY = 225; native.layout()
    repeat(100) { eq(true, native.frame(), "native safe frame") }
    eq(0, native.list.writes, "safe layout zero writes"); native.close()
    val partial = Fixture(); partial.nativeListY = 129; partial.params.topMargin = 7; partial.layout()
    eq(false, partial.frame(), "partial avoidance")
    eq(96, partial.params.topMargin, "only missing 89px added to original7")
    partial.layout(); eq(225, partial.list.windowY, "partial final boundary")
    partial.close(); eq(7, partial.params.topMargin, "partial native7 restored")

    val duplicate = Fixture(); duplicate.barParams.topMargin = 129; duplicate.layout()
    eq(false, duplicate.frame(), "dedup title first")
    eq(0, duplicate.list.writes, "no list calculation from stale title bounds")
    duplicate.layout(); eq(false, duplicate.frame(), "list repair next")
    duplicate.layout(); eq(true, duplicate.frame(), "both settle")
    eq(225, duplicate.list.windowY, "duplicate path safe first row")
    duplicate.close(); eq(129, duplicate.barParams.topMargin, "old title owner restore preserved")

    val old = Fixture(FoldedHeaderHostProfile.WX_8078)
    repeat(20) { old.frame() }; eq(0, old.list.writes, "3180 list behavior unchanged"); old.close()
    for (mode in 0..5) {
        val gated = Fixture()
        when (mode) {
            0 -> gated.decor.rootWindowInsets = null
            1 -> gated.decor.rootWindowInsets = WindowInsets(0)
            2 -> gated.list.translationY = 4f
            3 -> gated.linear.scaleY = 0.9f
            4 -> gated.list.isLayoutRequested = true
            5 -> { gated.overlay.windowY = 258; gated.layout() }
        }
        gated.frame(); eq(0, gated.list.writes, "invalid geometry $mode zero writes"); gated.close()
    }
    val chat = Fixture(); chat.frame(); chat.layout()
    chat.activity.chattingView = TestTimeForChatting()
    chat.frame(); eq(0, chat.params.topMargin, "enter real chat restores folded list")
    chat.layout(); eq(true, chat.frame(), "chat no reapply")
    chat.activity.chattingView!!.visible = false
    eq(false, chat.frame(), "return reapplies missing space")
    chat.layout(); eq(true, chat.frame(), "return stable")
    chat.list.visible = false; chat.frame()
    eq(0, chat.params.topMargin, "hidden list restores"); chat.close()

    val foreign = Fixture(); foreign.frame(); foreign.layout()
    foreign.params.topMargin = 37
    foreign.close(); eq(37, foreign.params.topMargin, "foreign writer preserved at teardown")
    val replacement = Fixture(); replacement.frame(); replacement.layout()
    replacement.list.layoutParams = ViewGroup.MarginLayoutParams().also { it.topMargin = 19 }
    replacement.close(); eq(19, replacement.params.topMargin, "replacement params preserved")
    println("PASS folded-list production: $assertions assertions; measured overlap, stable frames, native recovery, chat/close restoration, exact profile")
}
'''


def main():
    before = source_hashes()
    hosts = android_stubs()
    hosts['NativeHome.kt'] = hosts['NativeHome.kt'].replace(
        'fun s(activity: Activity, view: View) {}',
        'fun s(activity: Activity, view: View) {}; @JvmStatic fun v(activity: Activity, view: View) {}')
    with tempfile.TemporaryDirectory(prefix='folded-list-regression-') as name:
        folder = Path(name)
        files = write_stubs(folder, {**project_stubs(), **hosts, 'FoldedListRegression.kt': TEST})
        java, stdlib, output = compile_kotlin(folder, [*SOURCES, *files])
        subprocess.run([java, '-cp', os.pathsep.join(map(str, (output, stdlib))),
                        't.mma.hooks.items.foldedheader.FoldedListRegressionKt'], check=True, timeout=30)
    assert before == source_hashes(), 'Production changed during regression'


if __name__ == '__main__':
    main()
