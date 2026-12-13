#!/usr/bin/env python3
"""Execute final header-clearance methods + real owner; use settled screen geometry.

Legacy card tests intentionally exercise only applyContentZoneCards. This test also
executes the dedicated bm4 path after the header's overlay/inset mutations. Android
boundary doubles do not replace a device rendering/touch acceptance run.
"""
from pathlib import Path
import argparse
import hashlib
import os
import subprocess
import tempfile

import test_native_chat_jump_bar as base

ROOT = Path(__file__).resolve().parents[1]
HEADER = ROOT / 'app/src/main/java/t/mma/hooks/items/floatingchat/ChatHeaderMount.kt'
OWNER = HEADER.with_name('NativeNewMessageChipPosition.kt')

RUNTIME = '''package t.mma.hooks.items.floatingchat
import android.view.*
import android.widget.*
import java.util.WeakHashMap
import kotlin.math.roundToInt
class ClearanceRuntime {
    private val resourceIds = WeakHashMap<android.content.res.Resources, MutableMap<Pair<String, String>, Int>>()
    private val nativeJumpBars = WeakHashMap<View, java.lang.ref.WeakReference<View>>()
    private val nativeJumpBarPosition = NativeNewMessageChipPosition()
    private val chatTopPaddings = WeakHashMap<ViewGroup, Int>()
    private val CARD_GAP_DP = 8
    private val CHATTING_CONTENT_CLASS = "com.tencent.mm.pluginsdk.ui.chat.ChattingContent"
    fun frame(layout: View, header: View) = applyNativeJumpBarPosition(layout, header)
    fun overlay(layout: ViewGroup) = applyChatTopInset(layout)
    fun release(layout: View) = restoreNativeJumpBarPosition(layout)
    fun close() { nativeJumpBarPosition.restoreAll(); nativeJumpBars.clear() }
METHODS
}
'''

TEST = r'''package t.mma.hooks.items.floatingchat
import android.content.Context
import android.content.res.Resources
import android.view.*
import android.widget.*
import android.view.animation.TranslateAnimation
import com.tencent.mm.pluginsdk.ui.chat.ChattingContent
import com.tencent.mm.ui.widget.imageview.WeImageView
private const val ID = 0x7f0a0fc0
private fun expect(v: Boolean, label: String) { check(v) { label } }
private fun y(v: View): Int = IntArray(2).also(v::getLocationOnScreen)[1]
private class Fixture(density: Float = 1f, val owner: ClearanceRuntime = ClearanceRuntime()) {
    val resources = Resources().apply { displayMetrics.density = density }
    val context = Context(resources)
    val root = FrameLayout(context).apply { top = 31; translationY = 0.25f }
    val layout = FrameLayout(context).apply { top = 43; height = 900; width = 500; paddingTop = 24 }
    val content = ChattingContent(context).apply { id = 0x7f0a0f73; top = 29; height = 780; width = 500 }
    val header = View(context).apply { top = 47; height = 62 }
    val bar = LinearLayout(context).apply {
        id = ID; top = 19; width = 180; height = 40
        layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.TOP).apply {
            topMargin = 16; rightMargin = 11
        }
        add(WeImageView(context)); add(TextView(context).apply { text = "21条新消息" })
    }
    init { root.add(layout); layout.add(content); content.add(bar); layout.add(header) }
    fun frame() = owner.frame(layout, header)
    fun overlay() {
        // Native header leaves the vertical host; content moves to the inset-cleared origin.
        layout.remove(header); root.add(header); owner.overlay(layout); content.top = 0
    }
    fun minimum() = y(header) + header.height + (8 * resources.displayMetrics.density).roundToInt()
}
private fun screenshot() {
    val f = Fixture(); f.overlay()
    expect(f.layout.paddingTop == 0, "production overlay inset removal executed")
    expect(y(f.bar) < f.minimum(), "baseline must reproduce screenshot title overlap")
    var clicks = 0; f.bar.setOnClickListener { clicks++ }
    f.bar.unreadCount = 21; f.bar.hintType = 15
    val animation = TranslateAnimation(180f, 0f, 0f, 0f).apply { duration = 300 }
    f.bar.startAnimation(animation)
    val params = f.bar.layoutParams
    val text = (f.bar.children.last() as TextView).text
    f.frame()
    expect(y(f.bar) == f.minimum(), "header clearance: top bar must be below overlay title")
    val translation = f.bar.translationY; val writes = f.bar.writes
    repeat(5000) { f.frame() }
    expect(f.bar.translationY == translation && f.bar.writes == writes, "stable frame accumulation")
    expect(f.bar.animation === animation && f.bar.layoutParams === params, "native animation/layout retained")
    expect(f.bar.unreadCount == 21 && f.bar.hintType == 15 && (f.bar.children.last() as TextView).text == text,
        "count/type/text retained")
    expect(f.bar.backgroundWrites == 0 && f.bar.visibilityWrites == 0 && f.bar.clickWrites == 1,
        "no style/visibility/listener acquisition")
    f.bar.performClick(); expect(clicks == 1, "native click retained")
    // Statistics expands the header, then shrinks; no offsets accumulate.
    f.header.height = 103; f.frame(); expect(y(f.bar) == f.minimum(), "statistics expansion")
    f.header.height = 50; f.frame(); expect(y(f.bar) == f.minimum(), "statistics shrink")
    f.owner.release(f.layout); expect(f.bar.translationY == 0f, "feature-off/detach restores baseline")
    println("PASS screenshot geometry + native click/count/text/300ms animation + 5000 stable frames")
}
private fun transitions() {
    val f = Fixture(); f.overlay(); f.frame()
    val params = f.bar.layoutParams as FrameLayout.LayoutParams
    params.gravity = Gravity.END or Gravity.BOTTOM
    f.header.isLayoutRequested = true; f.content.isLayoutRequested = true
    f.frame(); expect(f.bar.translationY == 0f, "bottom releases before pending-layout guard")
    params.gravity = Gravity.END or Gravity.TOP
    f.header.isLayoutRequested = false; f.content.isLayoutRequested = false
    f.frame(); expect(f.bar.translationY > 0f, "reacquire top")
    for (visibility in listOf(View.GONE, View.INVISIBLE)) {
        f.bar.visibility = visibility; f.layout.isLayoutRequested = true
        f.frame(); expect(f.bar.translationY == 0f, "hidden releases before pending-layout guard")
        f.layout.isLayoutRequested = false; f.bar.visibility = View.VISIBLE; f.frame()
    }
    f.bar.translationY = 9.25f; f.frame(); f.owner.release(f.layout)
    expect(f.bar.translationY == 9.25f, "latest host baseline restored")
    f.frame(); f.bar.translationY = 88.5f; f.owner.close()
    expect(f.bar.translationY == 88.5f, "destroy preserves later host write")
    val safe = Fixture(); safe.overlay(); safe.bar.top = 200; safe.bar.translationY = 3.25f
    val before = safe.bar.writes; safe.frame()
    expect(safe.bar.translationY == 3.25f && safe.bar.writes == before, "safe native margin never pulled up")
    safe.bar.top = 10; safe.frame(); safe.bar.top = 240; safe.frame()
    expect(safe.bar.translationY == 3.25f, "safe native relayout releases obsolete clearance")
    println("PASS TOP/BOTTOM/hidden/pending-layout transitions + host write ownership + larger native margin")
}
private fun boundsAndCoordinates() {
    var cases = 0
    for (density in listOf(0.75f, 1f, 2.75f, 4f)) for (origin in listOf(-120, 0, 97)) {
        val f = Fixture(density); f.overlay(); f.root.top = origin; f.layout.translationY = 5.25f
        f.content.translationY = -3.75f; f.header.translationY = 2.5f; f.bar.translationY = 0.25f
        f.content.paddingTop = 3; f.content.paddingBottom = 13
        f.frame(); expect(y(f.bar) >= f.minimum(), "screen coordinate clearance")
        expect(y(f.bar) + f.bar.height <= y(f.content) + f.content.height - f.content.paddingBottom,
            "inside native content touch bounds")
        f.content.height = 75; f.frame()
        expect(f.bar.translationY == 0.25f, "short viewport restores native rather than overflowing")
        expect(y(f.bar) + f.bar.height <= y(f.content) + f.content.height - f.content.paddingBottom,
            "short viewport retains native in-bounds placement")
        f.content.height = 780; f.frame(); f.header.isLayoutRequested = true
        val writes = f.bar.writes; f.header.height += 100; f.frame()
        expect(f.bar.writes == writes, "pending header measure deferred")
        f.header.isLayoutRequested = false; f.frame(); expect(y(f.bar) >= f.minimum(), "settled enlarged header")
        f.owner.close(); expect(f.bar.translationY == 0.25f, "coordinate case release")
        cases++
    }
    val padded = Fixture(); padded.overlay(); padded.content.paddingTop = 135; padded.frame()
    expect(y(padded.bar) >= y(padded.content) + 135, "content padding respected")
    padded.content.paddingBottom = 700; padded.frame()
    expect(padded.bar.translationY == 0f, "bottom content padding bounds")
    println("PASS bounded geometry: $cases density/window/ancestor-translation cases + IME shortage + statistics layout")
}
private fun identityAndReplacement() {
    val owner = ClearanceRuntime(); val a = Fixture(owner = owner); val b = Fixture(owner = owner)
    a.overlay(); b.overlay(); a.frame(); b.frame()
    val bOffset = b.bar.translationY
    a.content.remove(a.bar)
    val replacement = LinearLayout(a.context).apply { id = ID; top = 11; height = 40 }
    a.content.add(replacement); a.frame()
    expect(a.bar.translationY == 0f && replacement.translationY > 0f, "equal-count target replacement releases retired view")
    a.layout.remove(a.content)
    val otherContent = ChattingContent(a.context).apply { id = 0x7f0a0f73; height = 780 }
    a.layout.add(otherContent); a.frame()
    expect(replacement.translationY == 0f, "retired content released")
    expect(b.bar.translationY == bOffset, "other chat untouched")
    owner.release(a.layout); expect(b.bar.translationY == bOffset, "per-chat release isolation")
    b.resources.ids.remove("bm4")
    // Existing cache retains a valid ID by design; a fresh Resources tests absent/zero IDs.
    for (resource in listOf<Int?>(null, 0, 702)) {
        val f = Fixture(); if (resource == null) f.resources.ids.remove("bm4") else f.resources.ids["bm4"] = resource
        f.overlay(); f.frame(); expect(f.bar.writes == 0, "missing/zero/foreign ID remains untouched")
    }
    val f = Fixture(); f.overlay(); f.bar.id = 702; f.frame(); expect(f.bar.writes == 0, "same-shape wrong ID untouched")
    val nested = LinearLayout(f.context).apply { id = ID }; f.bar.add(nested); f.frame()
    expect(nested.writes == 0, "nested matching ID never selected")
    owner.close(); expect(b.bar.translationY == 0f, "destroy all chats")
    println("PASS exact identity/direct-child lookup + target/content replacement + per-chat teardown")
}
fun main(args: Array<String>) {
    screenshot()
    if (args.firstOrNull() != "screenshot") { transitions(); boundsAndCoordinates(); identityAndReplacement() }
}
'''


def run(directory, java, libs, stdlib, source, failure=''):
    directory.mkdir()
    methods = ['resourceId', 'findVisibleChatContent', 'applyChatTopInset',
               'applyNativeJumpBarPosition', 'restoreNativeJumpBarPosition']
    runtime = RUNTIME.replace('METHODS', '\n'.join(base.method(source, n) for n in methods))
    files = dict(base.STUBS)
    files['Runtime.kt'] = runtime
    files['Test.kt'] = TEST.replace('import android.content.Context', 'import kotlin.math.roundToInt\nimport android.content.Context', 1)
    for name, content in files.items():
        (directory / name).write_text(content, encoding='utf-8')
    classes = base.compile_sources(directory, java, libs, str(stdlib), [directory / p for p in files] + [OWNER])
    command = [java, '-cp', os.pathsep.join((str(classes), str(stdlib))), 't.mma.hooks.items.floatingchat.TestKt']
    if failure:
        result = subprocess.run(command + ['screenshot'], capture_output=True, text=True, encoding='utf-8', timeout=45)
        assert result.returncode != 0 and failure in result.stdout + result.stderr, result.stdout + result.stderr
        print('PASS negative control: omitted clearance reproduces screenshot assertion', flush=True)
    else:
        subprocess.run(command, check=True, timeout=45)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--negative-controls', action='store_true')
    args = parser.parse_args()
    source = HEADER.read_text(encoding='utf-8')
    before = {p: hashlib.sha256(p.read_bytes()).hexdigest() for p in (HEADER, OWNER)}
    apply = base.method(source, 'apply')
    assert 'applyNativeJumpBarPosition(layout, header)' in apply
    assert apply.index('applyNativeJumpBarPosition') > apply.index('statisticsSurface.apply(group, capsule.titleAnchor')
    statistics_only = apply[apply.index('        if (!floating) {'):apply.index('        val state = states[header]')]
    assert 'restoreNativeJumpBarPosition(layout)' in statistics_only
    assert 'restoreNativeJumpBarPosition(layout)' in base.method(source, 'restore')
    assert 'nativeJumpBarPosition.restoreAll()' in base.method(source, 'restoreOwnedViews')
    assert 'nativeJumpBars.clear()' in base.method(source, 'restoreOwnedViews')
    targeted = base.method(source, 'applyNativeJumpBarPosition')
    for forbidden in ('setOnClickListener', 'setOnTouchListener', 'clearAnimation', 'setVisibility', 'findViewById', 'postDelayed'):
        assert forbidden not in targeted, forbidden
    java, libs, stdlib, _ = base.toolchain()
    with tempfile.TemporaryDirectory(prefix='.jump-header-', dir=ROOT / 'scripts') as temp:
        work = Path(temp)
        run(work / 'production', java, libs, stdlib, source)
        if args.negative_controls:
            mutant = source.replace('nativeJumpBarPosition.placeBelow(bar, content, minimumTop)', '// omitted clearance', 1)
            run(work / 'no-clearance', java, libs, stdlib, mutant, 'header clearance')
    assert before == {p: hashlib.sha256(p.read_bytes()).hexdigest() for p in (HEADER, OWNER)}
    print('PASS final production hashes and apply/restore/destroy wiring; JVM geometry, not device acceptance', flush=True)


if __name__ == '__main__':
    main()
