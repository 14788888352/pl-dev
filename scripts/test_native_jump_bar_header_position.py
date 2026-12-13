#!/usr/bin/env python3
"""Execute the complete production local bm4 owner and its real Header lookup boundary.

The Android/VTO doubles expose dispatch snapshots, listener ownership and traversal
budgets. The positioning algorithm is never extracted or reimplemented. Optional
SDK compilation checks the complete owner plus the actual Header factory/find
methods against android.jar. These checks are not device rendering/touch acceptance.
"""
from pathlib import Path
import argparse
import hashlib
import os
import re
import subprocess
import tempfile

import test_native_chat_jump_bar as base

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = ROOT / 'app/src/main/java/t/mma/hooks/items/floatingchat'
HEADER = PACKAGE / 'ChatHeaderMount.kt'
OWNER = PACKAGE / 'NativeJumpBarHeaderPosition.kt'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def boundary(source):
    # Keep the actual constructor lambdas, including native-list pruning, verbatim.
    start = source.index('    private val nativeJumpBarHeaderPosition = NativeJumpBarHeaderPosition(')
    end = source.index('\n    }', start) + len('\n    }')
    factory = source[start:end]
    methods = '\n'.join(base.method(source, name) for name in
                        ('resourceId', 'isNativeListSurface', 'find'))
    constant = re.search(r'^\s*private const val CHATTING_CONTENT_CLASS = .+$', source, re.M)
    if constant is None:
        raise AssertionError('Missing real Header content class constant')
    return '''package t.mma.hooks.items.floatingchat
import android.view.View
import android.view.ViewGroup
import java.util.WeakHashMap
class RealHeaderBoundary {
    private val resourceIds = WeakHashMap<android.content.res.Resources, MutableMap<Pair<String, String>, Int>>()
FACTORY
    fun bind(layout: ViewGroup, header: View) = nativeJumpBarHeaderPosition.bind(layout, header)
    fun unbind(layout: ViewGroup) = nativeJumpBarHeaderPosition.unbind(layout)
    fun close() = nativeJumpBarHeaderPosition.close()
METHODS
    companion object { CONSTANT }
}
'''.replace('FACTORY', factory).replace('METHODS', methods).replace('CONSTANT', constant.group().strip())


VTO = '''package android.view
class ViewTreeObserver {
    fun interface OnPreDrawListener { fun onPreDraw(): Boolean }
    var isAlive = true
    private val listeners = linkedSetOf<OnPreDrawListener>()
    var adds = 0; var removes = 0; var dispatches = 0
    val count get() = listeners.size
    fun addOnPreDrawListener(listener: OnPreDrawListener) {
        check(isAlive) { "add to dead observer" }
        listeners.add(listener); adds++
    }
    fun removeOnPreDrawListener(listener: OnPreDrawListener) {
        check(isAlive) { "remove from dead observer" }
        listeners.remove(listener); removes++
    }
    fun snapshot() = listeners.toList()
    fun dispatch(): Boolean {
        check(isAlive) { "dispatch dead observer" }
        dispatches++
        return snapshot().map { it.onPreDraw() }.all { it }
    }
}
'''


def stubs():
    files = dict(base.STUBS)
    view = files['View.kt']
    view = view.replace('    var parent: View? = null', '''    var parent: View? = null
    var paddingTop = 0; var paddingBottom = 0; var paddingLeft = 0; var paddingRight = 0
    var scrollY = 0; var isLayoutRequested = false
    fun setPadding(l: Int, t: Int, r: Int, b: Int) { paddingLeft = l; paddingTop = t; paddingRight = r; paddingBottom = b }
    val isAttachedToWindow: Boolean get() = attached && (parent?.isAttachedToWindow ?: true)
    private val ownObserver = ViewTreeObserver()
    var observerOverride: ViewTreeObserver? = null
    val viewTreeObserver: ViewTreeObserver get() = observerOverride ?: parent?.viewTreeObserver ?: ownObserver
    var findCalls = 0; var childReads = 0''', 1)
    # Instrument API-level searches separately: the production boundary must use
    # its pruned find(), even when bki is temporarily absent from a deep chat.
    view = view.replace('fun requestLayout() { layoutRequests++ }',
                        'fun requestLayout() { layoutRequests++; isLayoutRequested = true }')
    view = view.replace('y += node.top + node.translationY;',
                        'y += node.top + node.translationY - node.scrollY;')
    view = view.replace('fun getChildAt(index: Int) = children[index]',
                        'fun getChildAt(index: Int): View { childReads++; return children[index] }')
    view = view.replace('open fun <T: View> findViewById(value: Int): T? = if (id == value) this as T else null',
                        'open fun <T: View> findViewById(value: Int): T? { findCalls++; return if (id == value) this as T else null }')
    view = view.replace('override fun <T: View> findViewById(value: Int): T? {\n',
                        'override fun <T: View> findViewById(value: Int): T? {\n        findCalls++\n')
    files['View.kt'] = view
    files['Vto.kt'] = VTO
    return files


TEST = r'''package t.mma.hooks.items.floatingchat
import android.content.Context
import android.content.res.Resources
import android.graphics.drawable.ColorDrawable
import android.view.*
import android.widget.*
import android.view.animation.TranslateAnimation
import com.tencent.mm.pluginsdk.ui.chat.ChattingContent
import com.tencent.mm.ui.widget.imageview.WeImageView
import fixture.ChattingRecyclerView
import kotlin.math.abs
import kotlin.math.roundToInt

private const val CONTENT = 0x7f0a0f73
private const val BAR = 0x7f0a0fc0
private fun expect(value: Boolean, message: String) { check(value) { message } }
private fun y(view: View): Int = IntArray(2).also(view::getLocationOnScreen)[1]
private fun runStale(snapshot: List<ViewTreeObserver.OnPreDrawListener>) {
    snapshot.forEach { expect(it.onPreDraw(), "retired callbacks preserve draw") }
}
private class Fixture(val owner: RealHeaderBoundary = RealHeaderBoundary(), density: Float = 1f) {
    val resources = Resources().apply { displayMetrics.density = density }
    val context = Context(resources)
    val root = FrameLayout(context).apply { top = 31 }
    val layout = FrameLayout(context).apply { top = 43; width = 500; height = 900 }
    val content = ChattingContent(context).apply { id = CONTENT; height = 780; width = 500 }
    val header = View(context).apply { top = 47; height = 62; width = 480 }
    val bar = makeBar()
    init { root.add(layout); layout.add(content); content.add(bar); root.add(header) }
    fun makeBar(): LinearLayout = LinearLayout(context).apply {
        id = BAR; top = 19; height = 40; width = 180
        layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.TOP).apply {
            topMargin = 16; rightMargin = 11
        }
        add(WeImageView(context)); add(TextView(context).apply { text = "21条新消息" })
    }
    fun bind() = owner.bind(layout, header)
    fun frame() { expect(layout.viewTreeObserver.dispatch(), "owner never vetoes draw") }
    fun minimum() = maxOf(y(content) + content.paddingTop,
        y(header) + header.height + (8 * resources.displayMetrics.density).roundToInt())
    fun clear(view: View = bar) {
        expect(abs(y(view) - minimum()) <= 1, "top tongue clears measured header")
        expect(y(view) + view.height <= y(content) + content.height - content.paddingBottom + 1,
            "tongue remains inside content bounds")
    }
}
private data class NativeState(
    val parent: Any?, val params: Any?, val gravity: Int?, val margins: List<Int>,
    val animation: Any?, val listener: Any?, val background: Any?, val tint: Any?, val mode: Any?,
    val alpha: Float, val visible: Int, val text: String?, val count: Int, val hint: Int,
    val writes: List<Int>, val children: List<NativeState>
)
private fun native(view: View): NativeState {
    val lp = view.layoutParams as? ViewGroup.MarginLayoutParams
    val group = view as? ViewGroup
    return NativeState(view.parent, view.layoutParams, (lp as? FrameLayout.LayoutParams)?.gravity,
        listOf(lp?.leftMargin ?: 0, lp?.topMargin ?: 0, lp?.rightMargin ?: 0, lp?.bottomMargin ?: 0),
        view.animation, view.clickListener, view.background, view.backgroundTintList, view.backgroundTintMode,
        view.alpha, view.visibility, (view as? TextView)?.text?.toString(), view.unreadCount, view.hintType,
        listOf(view.backgroundWrites, view.tintWrites, view.modeWrites, view.layoutWrites, view.alphaWrites,
            view.visibilityWrites, view.clickWrites, view.animationStarts, view.animationClears, view.layoutRequests),
        group?.children?.map(::native).orEmpty())
}
private fun firstFrameAndNativeState() {
    // Register the owner from inside an already-dispatching preDraw callback.
    // The VTO uses a snapshot, so its new listener cannot do this frame's repair.
    val entering = Fixture()
    val enteringObserver = entering.layout.viewTreeObserver
    lateinit var bootstrap: ViewTreeObserver.OnPreDrawListener
    bootstrap = ViewTreeObserver.OnPreDrawListener {
        enteringObserver.removeOnPreDrawListener(bootstrap)
        entering.bind()
        expect(entering.bar.translationY > 0f, "bind during preDraw repairs same frame")
        entering.clear()
        true
    }
    enteringObserver.addOnPreDrawListener(bootstrap)
    entering.frame()
    expect(enteringObserver.count == 1, "during-dispatch bind leaves exactly one owner listener")
    entering.owner.close()
    val f = Fixture()
    var clicks = 0; f.bar.setOnClickListener { clicks++ }
    f.bar.unreadCount = 21; f.bar.hintType = 15; f.bar.background = ColorDrawable(0x123456)
    val animation = TranslateAnimation(180f, 0f, 0f, 0f).apply { duration = 300 }
    f.bar.startAnimation(animation)
    val before = native(f.bar)
    expect(y(f.bar) < f.minimum(), "fixture reproduces header overlap")
    f.bind()
    expect(f.bar.translationY > 0f, "first bind must update immediately")
    f.clear(); expect(native(f.bar) == before, "native protocol fields preserved")
    expect(f.layout.viewTreeObserver.count == 1, "one local listener per binding")
    repeat(10) { f.bind() }
    expect(f.layout.viewTreeObserver.count == 1 && f.layout.viewTreeObserver.adds == 1,
        "repeat bind retains a single listener")
    val translation = f.bar.translationY; val writes = f.bar.writes
    repeat(5000) { animation.progress = it / 5000f; f.frame() }
    expect(f.bar.translationY == translation && f.bar.writes == writes, "5000 stable frames no accumulation/writes")
    expect(native(f.bar) == before && f.bar.animation === animation && animation.duration == 300L,
        "animation/click/count/text/layout/style retained after stable frames")
    f.bar.performClick(); expect(clicks == 1, "native jump listener stays active")
    val stale = f.layout.viewTreeObserver.snapshot()
    f.owner.unbind(f.layout)
    expect(f.bar.translationY == 0f && f.layout.viewTreeObserver.count == 0, "unbind restores and removes listener")
    val after = f.bar.writes; runStale(stale)
    expect(f.bar.writes == after, "retired callback cannot reacquire after unbind")
    f.owner.close()
    println("PASS first-frame bind + 5000 stable preDraw frames + native animation/click/count/text/layout invariance")
}
private fun continuousTransitions() {
    val f = Fixture(); f.bind(); f.clear()
    val lp = f.bar.layoutParams as FrameLayout.LayoutParams
    for (state in listOf(View.GONE, View.INVISIBLE)) {
        f.bar.visibility = state; f.frame()
        expect(f.bar.translationY == 0f, "continuous hidden state releases without bind/apply")
        f.bar.visibility = View.VISIBLE; f.frame(); f.clear()
    }
    for (gravity in listOf(Gravity.END or Gravity.BOTTOM, Gravity.RIGHT)) {
        lp.gravity = gravity; f.frame()
        expect(f.bar.translationY == 0f, "continuous non-top gravity releases")
        lp.gravity = Gravity.END or Gravity.TOP; f.frame(); f.clear()
    }
    f.content.visibility = View.INVISIBLE; f.frame()
    expect(f.bar.translationY == 0f, "hidden content releases")
    f.content.visibility = View.VISIBLE; f.frame(); f.clear()
    f.header.visibility = View.GONE; f.frame()
    expect(f.bar.translationY == 0f, "hidden header releases")
    f.header.visibility = View.VISIBLE; f.frame(); f.clear()
    f.layout.visibility = View.GONE; f.frame()
    expect(f.bar.translationY == 0f, "hidden layout releases")
    f.layout.visibility = View.VISIBLE; f.frame(); f.clear()
    for (view in listOf(f.header, f.layout)) {
        view.attached = false; f.frame()
        expect(f.bar.translationY == 0f, "detached host releases")
        view.attached = true; f.frame(); f.clear()
    }
    f.header.height = 103; f.frame(); f.clear()
    f.header.height = 50; f.frame(); f.clear()
    f.bar.layoutParams = ViewGroup.LayoutParams(-2, -2); f.frame()
    expect(f.bar.translationY == 0f, "foreign layout params release")
    f.owner.close(); expect(f.layout.viewTreeObserver.count == 0, "close removes transition observer")
    println("PASS continuous TOP/BOTTOM/RIGHT/hidden/ancestor visibility/detach/statistics transitions without rebind")
}
private fun ownership() {
    val f = Fixture(); f.bar.translationY = 4.25f; f.bind(); f.clear()
    f.bar.translationY = 9.25f; f.frame(); f.clear()
    f.owner.unbind(f.layout)
    expect(f.bar.translationY == 9.25f, "latest host baseline is restored")
    f.bind(); f.bar.translationY = 88.5f
    f.owner.unbind(f.layout)
    expect(f.bar.translationY == 88.5f, "later native write wins on unbind")
    f.bar.translationY = 0.25f; f.bind()
    f.bar.translationY = -7.75f; f.frame(); f.clear()
    f.owner.close(); expect(f.bar.translationY == -7.75f, "close restores adopted negative/fractional host baseline")
    val safe = Fixture(); safe.bar.top = 210; safe.bar.translationY = 3.25f
    val writes = safe.bar.writes; safe.bind(); repeat(10) { safe.frame() }
    expect(safe.bar.translationY == 3.25f && safe.bar.writes == writes, "already-safe native placement has zero writes")
    safe.bar.top = 10; safe.frame(); safe.clear()
    safe.bar.top = 240; safe.frame()
    expect(safe.bar.translationY == 3.25f, "native relayout below header releases obsolete offset")
    safe.owner.close()
    println("PASS native write ownership + fractional baseline + already-safe no-op + native relayout")
}
private fun pendingAndBounds() {
    for (pending in listOf("layout", "header", "content", "bar")) {
        val f = Fixture(); f.bar.translationY = 0.25f; f.bind(); f.clear()
        val view = when (pending) { "layout" -> f.layout; "header" -> f.header; "content" -> f.content; else -> f.bar }
        f.content.height = 75; view.isLayoutRequested = true; f.frame()
        expect(f.bar.translationY == 0.25f, "pending short viewport must release owned offset")
        expect(y(f.bar) + f.bar.height <= y(f.content) + f.content.height + 1,
            "pending short viewport keeps native in-bounds baseline")
        f.content.height = 780; f.frame()
        expect(f.bar.translationY == 0.25f, "pending frame defers reacquisition")
        view.isLayoutRequested = false; f.frame(); f.clear()
        f.content.paddingBottom = 710; f.frame()
        expect(f.bar.translationY == 0.25f, "insufficient padded content restores baseline")
        f.content.paddingBottom = 0; f.frame(); f.clear()
        f.owner.close()
    }
    var cases = 0
    for (density in listOf(0.75f, 1f, 2.75f, 4f)) for (origin in listOf(-120, 0, 97)) {
        val f = Fixture(density = density)
        f.root.top = origin; f.root.translationY = 0.25f
        f.layout.translationY = 5.25f; f.content.translationY = -3.75f; f.header.translationY = 2.5f
        f.bar.translationY = 0.25f; f.content.paddingTop = 3; f.content.paddingBottom = 13
        f.bind(); f.clear()
        val t = f.bar.translationY; val w = f.bar.writes
        repeat(50) { f.frame() }
        expect(f.bar.translationY == t && f.bar.writes == w, "fractional screen-coordinate stability")
        f.content.paddingTop = 135; f.frame(); f.clear()
        f.owner.close(); expect(f.bar.translationY == 0.25f, "coordinate case releases original baseline")
        cases++
    }
    val zero = Fixture(); zero.bind()
    for (view in listOf(zero.header, zero.content, zero.bar)) {
        val height = view.height; view.height = 0; zero.frame()
        expect(zero.bar.translationY == 0f, "unmeasured view releases")
        view.height = height; zero.frame(); zero.clear()
    }
    zero.owner.close()
    println("PASS pending+short-window cross-product + no-space/padding + $cases density/origin/fractional geometry cases")
}
private fun replacement() {
    val f = Fixture(); f.bind(); f.clear()
    f.content.remove(f.bar)
    val replacement = f.makeBar().apply { top = 11 }
    f.content.add(replacement); f.frame()
    expect(f.bar.translationY == 0f, "equal-count bar replacement releases retired view")
    f.clear(replacement)
    f.layout.remove(f.content)
    val newContent = ChattingContent(f.context).apply { id = CONTENT; height = 780; width = 500; top = 7 }
    val nextBar = f.makeBar(); newContent.add(nextBar); f.layout.add(newContent); f.frame()
    expect(replacement.translationY == 0f && nextBar.translationY > 0f, "content replacement releases old bar and acquires new")
    f.layout.remove(newContent); f.frame()
    expect(nextBar.translationY == 0f, "missing content releases old bar")
    f.layout.add(newContent); f.frame()
    expect(nextBar.translationY > 0f, "returned content reacquired without header apply")
    val oldSnapshot = f.layout.viewTreeObserver.snapshot()
    val otherHeader = View(f.context).apply { top = 65; height = 80 }
    f.root.add(otherHeader); f.owner.bind(f.layout, otherHeader)
    val afterNewHeader = nextBar.translationY; val writes = nextBar.writes
    runStale(oldSnapshot)
    expect(nextBar.translationY == afterNewHeader && nextBar.writes == writes,
        "retired header callback cannot override current binding")
    f.owner.close(); expect(nextBar.translationY == 0f, "replacement close restores new bar")
    println("PASS equal-count bar/content/header replacement + transient missing content + retired binding isolation")
}
private fun clearBindingReference(boundary: RealHeaderBoundary, layout: ViewGroup, name: String) {
    val ownerField = boundary.javaClass.getDeclaredField("nativeJumpBarHeaderPosition").apply { isAccessible = true }
    val owner = ownerField.get(boundary)
    val entriesField = owner.javaClass.getDeclaredField("bindings").apply { isAccessible = true }
    val entry = (entriesField.get(owner) as Map<*, *>)[layout]!!
    val weakField = entry.javaClass.getDeclaredField(name).apply { isAccessible = true }
    (weakField.get(entry) as java.lang.ref.Reference<*>).clear()
}
private fun observersAndSnapshots() {
    val f = Fixture(); f.bind()
    val old = f.layout.viewTreeObserver; val oldSnapshot = old.snapshot()
    old.isAlive = false
    val fresh = ViewTreeObserver(); f.root.observerOverride = fresh
    f.bind()
    expect(fresh.count == 1, "bind migrates to replacement observer")
    f.bar.translationY = 7.5f
    val writes = f.bar.writes; runStale(oldSnapshot)
    expect(f.bar.translationY == 7.5f && f.bar.writes == writes, "old observer snapshot cannot write")
    f.frame(); f.clear()
    val currentSnapshot = fresh.snapshot()
    f.owner.unbind(f.layout)
    expect(fresh.count == 0 && f.bar.translationY == 7.5f, "unbind clears current observer and current baseline")
    val unboundWrites = f.bar.writes; runStale(currentSnapshot)
    expect(f.bar.writes == unboundWrites, "retired callback cannot reacquire after unbind")
    f.bind(); val closingSnapshot = fresh.snapshot(); f.owner.close()
    val closingWrites = f.bar.writes; runStale(closingSnapshot)
    expect(fresh.count == 0 && f.bar.writes == closingWrites, "closed owner rejects dispatch snapshot")
    f.bind(); expect(fresh.count == 0, "closed owner cannot bind again")
    // Also cover a live-but-replaced observer, whose listener must be removed.
    val live = Fixture(); live.bind(); val previous = live.layout.viewTreeObserver
    live.root.observerOverride = ViewTreeObserver(); live.bind()
    expect(previous.count == 0 && live.layout.viewTreeObserver.count == 1, "live observer replacement removes old listener")
    live.owner.close()
    // An already-registered callback can migrate observers without a Header apply.
    val automatic = Fixture(); automatic.bind()
    val automaticOld = automatic.layout.viewTreeObserver
    val automaticStale = automaticOld.snapshot()
    val automaticNew = ViewTreeObserver(); automatic.root.observerOverride = automaticNew
    expect(automaticOld.dispatch(), "automatic observer migration preserves draw")
    expect(automaticOld.count == 0 && automaticNew.count == 1, "preDraw migrates changed observer without bind")
    automatic.clear()
    val automaticWrites = automatic.bar.writes; runStale(automaticStale)
    expect(automatic.bar.writes == automaticWrites, "old callback stays retired after automatic migration")
    automatic.owner.close()
    // Clear only stored WeakReferences, avoiding nondeterministic System.gc().
    for (field in listOf("layout", "header")) {
        val weak = Fixture(); weak.bind()
        val observer = weak.layout.viewTreeObserver
        clearBindingReference(weak.owner, weak.layout, field)
        expect(observer.dispatch(), "collected $field binding preserves draw")
        expect(observer.count == 0 && weak.bar.translationY == 0f, "collected $field binding self-detaches and restores")
        weak.owner.close()
    }
    println("PASS observer replacement/dead/automatic migration + stale snapshots + weak-reference self-detach + close lifecycle")
}
private fun identityAndPruning() {
    for (name in listOf("bki", "bm4")) for (value in listOf<Int?>(null, 0, 702)) {
        val f = Fixture()
        if (value == null) f.resources.ids.remove(name) else f.resources.ids[name] = value
        val before = f.bar.writes; f.bind(); f.frame()
        expect(f.bar.writes == before, "missing/zero/wrong resource ID remains untouched")
        f.owner.close()
    }
    val wrongBar = Fixture(); wrongBar.bar.id = 702
    val nested = wrongBar.makeBar(); wrongBar.bar.add(nested)
    wrongBar.bind(); wrongBar.frame()
    expect(wrongBar.bar.writes == 0 && nested.writes == 0, "wrong/nested ID never selected")
    wrongBar.owner.close()
    val wrongClass = Fixture(); wrongClass.layout.remove(wrongClass.content)
    val impostor = FrameLayout(wrongClass.context).apply { id = CONTENT; height = 780 }
    impostor.add(wrongClass.bar); wrongClass.layout.add(impostor)
    wrongClass.bind(); wrongClass.frame()
    expect(wrongClass.bar.writes == 0, "content ID with foreign class remains untouched")
    wrongClass.owner.close()
    val f = Fixture(); f.layout.remove(f.content)
    val recycler = ChattingRecyclerView(f.context)
    val abs = AbsListView(f.context)
    f.layout.add(recycler); f.layout.add(abs); f.layout.add(f.content)
    var current: ViewGroup = recycler
    repeat(1500) { val node = FrameLayout(f.context); current.add(node); current = node }
    val fakeContent = ChattingContent(f.context).apply { id = CONTENT; height = 780 }
    val fakeBar = f.makeBar(); fakeContent.add(fakeBar); current.add(fakeContent)
    val absFake = ChattingContent(f.context).apply { id = CONTENT; height = 780 }
    val absBar = f.makeBar(); absFake.add(absBar); abs.add(absFake)
    f.bind(); f.clear()
    expect(recycler.childReads == 0 && abs.childReads == 0 && fakeBar.writes == 0 && absBar.writes == 0,
        "deep message lists pruned during actual Header find")
    f.layout.remove(f.content); repeat(25) { f.frame() }
    expect(f.bar.translationY == 0f && recycler.childReads == 0 && abs.childReads == 0,
        "missing content lookup never scans message rows")
    expect(f.layout.findCalls == 0 && recycler.findCalls == 0 && abs.findCalls == 0,
        "content lookup uses production pruned traversal, never findViewById")
    f.owner.close()
    println("PASS exact IDs/class/direct child + missing content + 1500-deep RecyclerView/AbsListView pruning")
}
private fun twoChats() {
    val owner = RealHeaderBoundary(); val a = Fixture(owner); val b = Fixture(owner, 2.75f)
    b.resources.ids["bm4"] = 702; b.bar.id = 702
    a.bind(); b.bind(); a.clear(); b.clear()
    val offset = b.bar.translationY; val writes = b.bar.writes
    val staleA = a.layout.viewTreeObserver.snapshot()
    owner.unbind(a.layout)
    expect(a.bar.translationY == 0f && a.layout.viewTreeObserver.count == 0,
        "per-chat unbind releases first session")
    runStale(staleA); b.frame()
    expect(b.bar.translationY == offset && b.bar.writes == writes && b.layout.viewTreeObserver.count == 1,
        "other chat and resource mapping remain isolated")
    owner.close()
    expect(b.bar.translationY == 0f && b.layout.viewTreeObserver.count == 0, "close releases all remaining chats")
    println("PASS two-chat resources/ownership/listener isolation and full cleanup")
}
fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "first" -> firstFrameAndNativeState()
        "pending" -> pendingAndBounds()
        "snapshots" -> observersAndSnapshots()
        else -> {
            firstFrameAndNativeState(); continuousTransitions(); ownership(); pendingAndBounds()
            replacement(); observersAndSnapshots(); identityAndPruning(); twoChats()
        }
    }
}
'''


def run_jvm(directory, java, libs, stdlib, header, owner, case='', failure=''):
    directory.mkdir()
    files = stubs()
    files['RealHeaderBoundary.kt'] = boundary(header)
    files['Test.kt'] = TEST
    files['NativeJumpBarHeaderPosition.kt'] = owner
    for name, text in files.items():
        (directory / name).write_text(text, encoding='utf-8')
    classes = base.compile_sources(directory, java, libs, str(stdlib), [directory / name for name in files])
    command = [java, '-cp', os.pathsep.join((str(classes), str(stdlib))),
               't.mma.hooks.items.floatingchat.TestKt'] + ([case] if case else [])
    if failure:
        result = subprocess.run(command, capture_output=True, text=True, encoding='utf-8', timeout=45)
        output = result.stdout + result.stderr
        if result.returncode == 0 or failure not in output:
            raise AssertionError('Negative control failed outside intended assertion: ' + failure + '\n' + output)
        print('PASS negative control ' + directory.name + ': rejected at ' + failure, flush=True)
    else:
        subprocess.run(command, check=True, timeout=60)


def replace_once(source, old, new):
    if source.count(old) != 1:
        raise AssertionError('Negative-control anchor changed: ' + old)
    return source.replace(old, new, 1)


def android_compile(directory, java, libs, stdlib, header, android):
    directory.mkdir()
    lookup = directory / 'RealHeaderBoundary.kt'
    lookup.write_text(boundary(header), encoding='utf-8')
    base.compile_sources(directory, java, libs, os.pathsep.join((str(stdlib), str(android))), [lookup, OWNER])
    print('PASS real Android API compile: complete local owner + real Header factory/pruned lookup; android.jar SHA256=' + digest(android), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--negative-controls', action='store_true')
    parser.add_argument('--android-jar', type=Path)
    parser.add_argument('--require-android-sdk', action='store_true')
    args = parser.parse_args()
    before = {path: digest(path) for path in (HEADER, OWNER)}
    header = HEADER.read_text(encoding='utf-8')
    owner = OWNER.read_text(encoding='utf-8')
    java, libs, stdlib, bases = base.toolchain()
    for path, sha in before.items():
        print('SOURCE ' + path.relative_to(ROOT).as_posix() + ' SHA256=' + sha, flush=True)
    # Existing Windows JDK cannot write class files into the process system TEMP.
    # Use a short workspace-local root; production and mutants never edit live sources.
    with tempfile.TemporaryDirectory(prefix='.jh-', dir=ROOT / 'scripts') as temporary:
        work = Path(temporary)
        run_jvm(work / 'production', java, libs, stdlib, header, owner)
        if args.negative_controls:
            no_update = replace_once(owner, 'if (current != next) bar.translationY = next',
                                     '// negative control: suppress actual placement')
            run_jvm(work / 'no-update', java, libs, stdlib, header, no_update,
                    'first', 'bind during preDraw repairs same frame')
            no_pending_release = replace_once(owner,
                '// A resized/pending viewport must never retain the last frame\'s now-unsafe offset.\n            release(entry)',
                '// negative control: retain stale owned offset in pending/short viewport')
            run_jvm(work / 'no-pending-release', java, libs, stdlib, header, no_pending_release,
                    'pending', 'pending short viewport must release owned offset')
            stale_binding = replace_once(owner, ' || bindings[current] !== bound', '')
            run_jvm(work / 'stale-binding-writes', java, libs, stdlib, header, stale_binding,
                    'snapshots', 'old observer snapshot cannot write')
        android = args.android_jar
        if android is None:
            android = next((path for tc in bases for path in
                            sorted(tc.glob('android-sdk/platforms/*/android.jar'), reverse=True)), None)
        if android is not None:
            android_compile(work / 'android-api', java, libs, stdlib, header, android)
        elif args.require_android_sdk:
            raise RuntimeError('No existing android.jar found; pass --android-jar')
        else:
            print('SKIP Android API compile: no android.jar; JVM checks only', flush=True)
    if before != {path: digest(path) for path in before}:
        raise AssertionError('Production changed during validation; rerun final candidate')
    print('PASS final production hashes unchanged; complete owner execution, not APK/device acceptance', flush=True)


if __name__ == '__main__':
    main()
