#!/usr/bin/env python3
"""Executable 1970 grouping regression. K2 + JDK + JSON_JAR; no Android process or Gradle.

Compile production Kotlin unchanged, including the pager hook method lifted verbatim from
GroupBarRuntime (the surrounding Compose UI is out of scope). Android scheduling, package
data, cursor rows, Xposed and both host ABIs are deterministic fixtures; filtering, paging,
swipe session, settings, unread aggregation and the shared ListView bridge are production code.
"""
from pathlib import Path
import os
import subprocess
import tempfile
from string import Template

from check_folded_header_sdk import compile_kotlin, write_stubs

ROOT = Path(__file__).resolve().parents[1]
HOOKS = ROOT / 'app/src/main/java/t/mma/hooks'
GROUP = HOOKS / 'items/groupbar'
FILES = [GROUP / f'{name}.kt' for name in (
    'GroupBarStore', 'GroupMembers', 'GroupBarHostProfile', 'GroupBarHooks', 'GroupBarFilter',
    'ConversationAdapterSnapshotReader', 'ConversationGroupSwipeState', 'ConversationGroupScrollPosition',
    'ConversationGroupSwipeSession',
)] + [HOOKS / 'api/conversation/ConversationListViewBridge.kt']

STUBS = {
    'Annotation.kt': 'package android.annotation\nannotation class SuppressLint(val value: String)\n',
    'Context.kt': '''package android.content
class Context(val versionName: String = "8.0.78", val longVersionCode: Long = 3180L) {
    val packageManager get() = this
    val packageName = "com.tencent.mm"
    val versionCode get() = longVersionCode.toInt()
    fun getPackageInfo(name: String, flags: Int) = this
    val values = mutableMapOf<String, String>()
    fun getString(key: String, fallback: String?) = values[key] ?: fallback
    fun edit() = this
    fun putString(key: String, value: String) = also { values[key] = value }
    fun apply() {}
}
''',
    'Storage.kt': '''package t.mma.preferences
object HchatStorage {
    fun preferences(context: android.content.Context, name: String) = context
}
''',
    'Os.kt': '''package android.os
object Build { object VERSION { var SDK_INT = 36 } }
object Looper { fun getMainLooper() = this }
object SystemClock {
    var now = 1_000L
    fun uptimeMillis() = now
}
class Handler(looper: Looper) {
    fun post(action: Runnable) = postDelayed(action, 0)
    fun postDelayed(action: Runnable, delay: Long): Boolean {
        queue[action] = SystemClock.now + delay
        return true
    }
    fun removeCallbacks(action: Runnable) { queue.remove(action) }
    companion object {
        private val queue = linkedMapOf<Runnable, Long>()
        fun advance(milliseconds: Long = 0L) {
            SystemClock.now += milliseconds
            while (true) {
                val next = queue.entries.firstOrNull { it.value <= SystemClock.now }?.key ?: break
                queue.remove(next)
                next.run()
            }
        }
        fun idle() = queue.isEmpty()
    }
}
interface Parcelable { fun duplicate(): Parcelable }
class Parcel {
    private lateinit var parcelable: Parcelable
    fun writeParcelable(state: Parcelable, flags: Int) { parcelable = state.duplicate() }
    fun setDataPosition(position: Int) { check(position == 0) }
    fun <T: Parcelable> readParcelable(loader: ClassLoader): T = parcelable as T
    fun recycle() { live-- }
    companion object { var live = 0; fun obtain() = Parcel().also { live++ } }
}
''',
    'Rect.kt': '''package android.graphics
class Rect(var left: Int = 0, var top: Int = 0, var right: Int = 0, var bottom: Int = 0) {
    fun width() = right - left
    fun offset(x: Int, y: Int) { left += x; right += x; top += y; bottom += y }
    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
}
''',
    'View.kt': '''package android.view
import android.os.Handler
import android.os.Looper
class MotionEvent(var action: Int, val rawX: Float, val rawY: Float, val eventTime: Long,
                  val pointerCount: Int = 1) {
    val actionMasked get() = action
    var recycled = false
    fun recycle() { check(!recycled); recycled = true; live-- }
    companion object {
        const val ACTION_DOWN = 0; const val ACTION_UP = 1; const val ACTION_MOVE = 2
        const val ACTION_CANCEL = 3; const val ACTION_POINTER_DOWN = 5; const val ACTION_POINTER_UP = 6
        var live = 0
        fun obtain(e: MotionEvent): MotionEvent {
            check(!e.recycled)
            live++
            return MotionEvent(e.action, e.rawX, e.rawY, e.eventTime, e.pointerCount)
        }
    }
}
object ViewConfiguration {
    fun get(context: Any) = this
    val scaledTouchSlop = 8
}
class ViewTreeObserver {
    fun interface OnPreDrawListener { fun onPreDraw(): Boolean }
    val isAlive = true
    val listeners = mutableListOf<OnPreDrawListener>()
    fun addOnPreDrawListener(value: OnPreDrawListener) { listeners += value }
    fun removeOnPreDrawListener(value: OnPreDrawListener) { check(listeners.remove(value)) }
}
open class View {
    fun interface OnLayoutChangeListener {
        fun changed(v: View, l: Int, t: Int, r: Int, b: Int, l0: Int, t0: Int, r0: Int, b0: Int)
    }
    interface OnAttachStateChangeListener {
        fun onViewAttachedToWindow(view: View)
        fun onViewDetachedFromWindow(view: View)
    }
    val layoutListeners = mutableListOf<OnLayoutChangeListener>()
    val attachListeners = mutableListOf<OnAttachStateChangeListener>()
    fun addOnLayoutChangeListener(value: OnLayoutChangeListener) { layoutListeners += value }
    fun removeOnLayoutChangeListener(value: OnLayoutChangeListener) { check(layoutListeners.remove(value)) }
    fun addOnAttachStateChangeListener(value: OnAttachStateChangeListener) { attachListeners += value }
    fun removeOnAttachStateChangeListener(value: OnAttachStateChangeListener) { check(attachListeners.remove(value)) }
    var isPressed = false
    fun cancelLongPress() {}
    fun jumpDrawablesToCurrentState() {}
    val context = android.content.Context()
    var layoutParams = ViewGroup.LayoutParams()
    val viewTreeObserver = ViewTreeObserver()
    private val handler = Handler(Looper.getMainLooper())
    fun post(value: Runnable) = handler.post(value)
    fun removeCallbacks(value: Runnable) = handler.removeCallbacks(value)
    var parent: ViewGroup? = null
    val rootView: View get() = parent?.rootView ?: this
    var width = 300
    var height = 600
    fun getLocationOnScreen(offset: IntArray) { offset[0] = 10; offset[1] = 60 }
    var isAttachedToWindow = true
    var windowVisibility = VISIBLE
    var isShown = true
    var top = 0
    var layouts = 0
    var draw: Runnable? = null
    fun getGlobalVisibleRect(rect: android.graphics.Rect): Boolean {
        rect.left = 0; rect.right = width; rect.top = top; rect.bottom = height + top
        return isShown
    }
    fun requestLayout() { layouts++ }
    fun invalidate() {}
    fun preDraw() {
        val task = draw; draw = null; task?.run()
        viewTreeObserver.listeners.toList().forEach { it.onPreDraw() }
    }
    companion object { const val VISIBLE = 0 }
}
open class ViewGroup : View() {
    open class LayoutParams(other: LayoutParams? = null)
    open class MarginLayoutParams(other: LayoutParams) : LayoutParams(other)
    val children = mutableListOf<View>()
    var disallow = false
    fun requestDisallowInterceptTouchEvent(value: Boolean) { disallow = value }
    fun indexOfChild(view: View) = children.indexOf(view)
    fun addView(view: View, index: Int = children.size, params: LayoutParams = view.layoutParams) {
        check(view.parent == null)
        view.parent = this; view.layoutParams = params; children.add(index, view)
    }
    fun removeView(view: View) { check(children.remove(view)); view.parent = null }
    open fun dispatchTouchEvent(event: MotionEvent): Boolean = false
}
''',
    'Animator.kt': '''package android.animation
open class Animator
open class AnimatorListenerAdapter { open fun onAnimationEnd(animation: Animator) {} }
class ValueAnimator(val animatedValue: Any) : Animator() {
    var duration = 0L
    var interpolator: Any? = null
    private var update: ((ValueAnimator) -> Unit)? = null
    private var completion: AnimatorListenerAdapter? = null
    fun addUpdateListener(value: (ValueAnimator) -> Unit) { update = value }
    fun addListener(value: AnimatorListenerAdapter) { completion = value }
    fun start() { update?.invoke(this); completion?.onAnimationEnd(this) }
    fun cancel() {}
    fun removeAllListeners() { completion = null }
    fun removeAllUpdateListeners() { update = null }
    companion object { fun ofFloat(from: Float, to: Float) = ValueAnimator(to) }
}
''',
    'Path.kt': '''package android.view.animation
class PathInterpolator(a: Float, b: Float, c: Float, d: Float)
''',
    'Lifecycle.kt': '''package androidx.lifecycle
class LifecycleOwner { val lifecycle = Lifecycle() }
fun interface LifecycleEventObserver { fun onStateChanged(owner: LifecycleOwner, event: Lifecycle.Event) }
class Lifecycle {
    enum class State { STOPPED, STARTED; fun isAtLeast(state: State) = this >= state }
    enum class Event { ON_START, ON_STOP, ON_DESTROY }
    var currentState = State.STARTED
    val observers = mutableListOf<LifecycleEventObserver>()
    fun addObserver(observer: LifecycleEventObserver) { observers += observer }
    fun removeObserver(observer: LifecycleEventObserver) { check(observers.remove(observer)) }
}
''',
    'Overlay.kt': '''package t.mma.hooks.items.groupbar
import android.view.View
class ConversationGroupTabsHost : View() {
    var paging = false
    fun setPagingTransitionActive(value: Boolean) { paging = value }
}
class ConversationGroupTransitionView(source: View) : View() {
    sealed interface BeginResult {
        object Started : BeginResult
        class AllocationFailed(val cause: Throwable) : BeginResult
        class CaptureFailed(val cause: Throwable) : BeginResult
    }
    var onDrawingFailed: ((Throwable) -> Unit)? = null
    private var ready = false
    val incomingReady get() = ready
    fun setIncomingReady(value: Boolean) { ready = value }
    fun begin(): BeginResult = BeginResult.Started
    fun updateProgress(direction: Int, progress: Float) { check(progress in 0f..1f) }
    fun dispose() {}
}
''',
    'Draw.kt': '''package androidx.core.view
import android.view.View
class OneShotPreDrawListener(private val view: View) {
    fun removeListener() { view.draw = null }
    companion object {
        fun add(view: View, listener: Runnable): OneShotPreDrawListener {
            check(view.draw == null)
            view.draw = listener
            return OneShotPreDrawListener(view)
        }
    }
}
''',
    'List.kt': '''package android.widget
import android.view.*
class FrameLayout { class LayoutParams(other: ViewGroup.LayoutParams) : ViewGroup.MarginLayoutParams(other) }
class RelativeLayout { class LayoutParams(other: ViewGroup.LayoutParams) : ViewGroup.MarginLayoutParams(other) }
open class AdapterView : ViewGroup() {
    companion object { const val ITEM_VIEW_TYPE_HEADER_OR_FOOTER = -2 }
}
open class BaseAdapter {
    var refreshes = 0
    fun notifyDataSetChanged() { refreshes++ }
}
class HeaderViewListAdapter(val wrappedAdapter: BaseAdapter) : BaseAdapter() {
    val headersCount = 1
    var footer = 3
    fun getItemViewType(position: Int) = if (position == 0 || position == footer) -2 else 0
}
open class ListView : AdapterView() {
    var adapter: BaseAdapter? = null
    var onItemClickListener: Any? = null
    var firstVisiblePosition = 0
    var paddingTop = 0
    var child: View? = null
    var count = 0
    var selected = -1
    var offset = 0
    var stopped = false
    var headerViewsCount = 0
    fun getPositionForView(view: View) = view.top
    fun addHeaderView(view: View, data: Any?, selectable: Boolean) { check(!selectable); headerViewsCount++ }
    fun removeHeaderView(view: View) { headerViewsCount-- }
    fun getChildAt(position: Int) = child
    fun setSelectionFromTop(position: Int, y: Int) { selected = position; offset = y }
    fun setSelection(position: Int) { selected = position }
    fun smoothScrollBy(dx: Int, dy: Int) { stopped = dx == 0 && dy == 0 }
}
''',
    'Xposed.kt': '''package de.robv.android.xposed
import java.lang.reflect.Member
open class XC_MethodHook(val priority: Int) {
    class Unhook(val member: Member, val callback: XC_MethodHook)
    class MethodHookParam(val method: Member, val thisObject: Any, val args: Array<Any?>) {
        var throwable: Throwable? = null
        var result: Any? = null
        private val extras = mutableMapOf<String, Any>()
        fun setObjectExtra(key: String, value: Any) { extras[key] = value }
        fun getObjectExtra(key: String) = extras[key]
    }
    open fun beforeHookedMethod(param: MethodHookParam) {}
    open fun afterHookedMethod(param: MethodHookParam) {}
}
''',
    'Registry.kt': '''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import java.lang.reflect.Member
object HookRegistry {
    val handles = mutableListOf<XC_MethodHook.Unhook>()
    val released = mutableListOf<XC_MethodHook.Unhook>()
    fun get() = this
    fun hook(member: Member, callback: XC_MethodHook) = XC_MethodHook.Unhook(member, callback).also { handles += it }
    fun unhook(handle: XC_MethodHook.Unhook) { check(handles.remove(handle)); released += handle }
    fun call(member: Member, receiver: Any, vararg args: Any?, result: Any? = null,
             error: Throwable? = null, during: (MethodHookParam) -> Unit = {}): MethodHookParam {
        val param = MethodHookParam(member, receiver, arrayOf(*args))
        param.result = result
        param.throwable = error
        val callbacks = handles.filter { it.member == member }.map { it.callback }.sortedByDescending { it.priority }
        callbacks.forEach { it.beforeHookedMethod(param) }
        during(param)
        callbacks.asReversed().forEach { it.afterHookedMethod(param) }
        return param
    }
}
''',
    'Utils.kt': '''package t.mma.utils
import java.lang.reflect.*
object HLog {
    val errors = mutableListOf<Throwable>()
    val warnings = mutableListOf<String>()
    fun e(message: String, error: Throwable) { errors += error }
    fun w(message: String) { warnings += message }
    fun verify() {
        errors.firstOrNull()?.let { throw AssertionError("unexpected production log", it) }
        check(warnings.isEmpty()) { warnings }
    }
}
object KavaReflector {
    fun loadClass(name: String, loader: ClassLoader) = loader.loadClass(name)
    fun isStatic(member: Member) = Modifier.isStatic(member.modifiers)
    fun isAbstract(member: Member) = Modifier.isAbstract(member.modifiers)
    fun declaredFields(type: Class<*>) = type.declaredFields.onEach { it.trySetAccessible() }
    fun declaredMethods(type: Class<*>) = type.declaredMethods.onEach { it.trySetAccessible() }
    fun declaredConstructors(type: Class<*>) = type.declaredConstructors
    fun findConstructor(type: Class<*>, vararg parameters: Class<*>) = type.getDeclaredConstructor(*parameters)
    fun findDeclaredField(type: Class<*>, name: String) = declaredFields(type).firstOrNull { it.name == name }
    fun findFieldRecursive(type: Class<*>, name: String): Field? =
        generateSequence(type) { it.superclass }.firstNotNullOfOrNull { findDeclaredField(it, name) }
    fun findDeclaredMethod(type: Class<*>, name: String, vararg parameters: Class<*>) =
        declaredMethods(type).firstOrNull { it.name == name && it.parameterTypes.contentEquals(parameters) }
    fun findMethodRecursive(type: Class<*>?, name: String, vararg parameters: Class<*>): Method? =
        generateSequence(type) { it.superclass }.firstNotNullOfOrNull { findDeclaredMethod(it, name, *parameters) }
}
''',
    'Virtual.kt': '''package t.mma.hooks.items.conversationgroup
object ConversationGroupRuntime { fun isVirtualTalker(username: String) = username == "virtual" }
''',
    'Database.kt': '''package t.mma.hooks.api.core
object WeChatApis {
    fun database() = this
    var unreadRows = listOf<List<Any?>>()
    var members = listOf<List<Any?>>()
    val queries = mutableListOf<String>()
    var open = 0
    fun rawQuery(sql: String, args: Array<String>?): Cursor {
        queries += sql
        open++
        return Cursor(if ("c.attrflag" in sql) unreadRows else members)
    }
    class Cursor(val data: List<List<Any?>>) : AutoCloseable {
        private var index = -1
        fun getColumnIndex(name: String) = if (name == "username") 0 else -1
        fun moveToNext() = ++index < data.size
        fun getString(col: Int) = data[index][col] as String?
        fun getInt(col: Int) = (data[index][col] as Number).toInt()
        fun getLong(col: Int) = (data[index][col] as Number).toLong()
        fun getBlob(col: Int) = data[index][col] as ByteArray
        fun isNull(col: Int) = data[index][col] == null
        override fun close() { open-- }
    }
}
''',
}

# Match the two typed profiles, including the different spacer return types and page models.
HOST = {
    'Launcher.kt': 'package com.tencent.mm.ui\nclass LauncherUI { fun onResume() {} }\n',
    'Pager.kt': '''package com.tencent.mm.ui.base
class CustomViewPager : android.view.ViewGroup() {
    lateinit var dispatch: (android.view.MotionEvent) -> Boolean
    fun onInterceptTouchEvent(event: android.view.MotionEvent) = false
    override fun dispatchTouchEvent(event: android.view.MotionEvent) = dispatch(event)
}
''',
    'WxPager.kt': '''package com.tencent.mm.ui.mogic
class WxViewPager { fun onPageScrolled(index: Int, offset: Float, px: Int) {} }
''',
    'MainUI.kt': '''package com.tencent.mm.ui.conversation
import android.view.View
interface Host {
    fun sourceView(): View
    fun addHeaderView(view: View)
    fun removeHeaderView(view: View)
}
class MainUI(val o: Host) { fun onResume() {}; fun onDestroy() {} }
class ConversationListView : android.widget.ListView() {
    val C = View()
    var emptyCalls = 0
    fun h() { emptyCalls++ }
}
''',
    'Recycler.kt': 'package androidx.recyclerview.widget\nopen class RecyclerView : android.view.ViewGroup()\n',
    'ConversationRecycler.kt': '''package com.tencent.mm.ui.conversation.recycler
import android.os.Parcelable
import android.view.View
data class Saved(var y: Int) : Parcelable { override fun duplicate() = copy() }
class Manager {
    val state = Saved(42)
    val restored = mutableListOf<Int>()
    fun onSaveInstanceState() = state
    fun onRestoreInstanceState(saved: Parcelable) { restored += (saved as Saved).y; saved.y = -1 }
}
class ConversationRecyclerView(val adapter: Any) : androidx.recyclerview.widget.RecyclerView() {
    val layoutManager = Manager()
    val I2 = View()
    val H2 = View()
    val oldScroll = po5.y()
    val newScroll = ip5.z()
    var headerViewsCount = 0
    var firstVisiblePosition = 0
    var footerCalls = 0
    var scroll = -1
    var selected = -1
    fun k1() = 12f
    fun a(value: Float, update: Boolean): Boolean { i1(value, update); return true }
    fun i1(value: Float, update: Boolean) { check(value == 12f && update); footerCalls++ }
    fun setScrollState(value: Int) { scroll = value }
    fun setSelectionWithOffset(value: Int) { selected = value }
}
''',
    'Models.kt': '''package com.tencent.mm.storage
open class Conversation(val field_username: String, val field_unReadCount: Int, val field_unReadMuteCount: Int)
class k4(name: String, normal: Int, mute: Int) : Conversation(name, normal, mute)
class l4(name: String, normal: Int, mute: Int) : Conversation(name, normal, mute)
class Wrapped(val value: Conversation)
class Backing { val rows = mutableListOf<Wrapped>() }
open class Adapter : android.widget.BaseAdapter() {
    val holder = Backing()
    var probes = 0
    fun getCount() = holder.rows.size
}
''',
    'Actor.kt': '''package com.tencent.mm.plugin.mvvmlist
import java.util.concurrent.atomic.AtomicInteger
open class RecyclerAdapter { val actor = ConcurrentMvvmList() }
class ConcurrentMvvmList {
    val i = arrayListOf<Any>()
    var o = false
    val x = AtomicInteger()
    fun c(change: zs3.l0?, immediate: Boolean) {}
    fun c(change: yt3.k0?, immediate: Boolean) {}
    companion object {
        @JvmStatic fun f(list: ConcurrentMvvmList, event: zs3.r1?, mask: Int, unused: Any?) { list.x.incrementAndGet() }
        @JvmStatic fun f(list: ConcurrentMvvmList, event: yt3.q1?, mask: Int, unused: Any?) { list.x.incrementAndGet() }
    }
}
''',
}


def host_variant(models, adapter, storage, row, request, page, recycler, owner, delegate,
                 scroll, events, change, event, pending):
    names = locals()
    return {
        f'{models}.kt': Template('''package $models
import android.view.*
import com.tencent.mm.storage.*
class $adapter : Adapter() {
    fun getItem(position: Int): $storage { probes++; return holder.rows[position].value as $storage }
    fun getView(position: Int, convert: View?, parent: ViewGroup): View = convert ?: View()
}
class $row(val d: $storage)
class $request
class $page { val b = arrayListOf<Any>() }
''').substitute(names),
        f'{recycler}.kt': Template('''package $recycler
import android.view.View
import com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView
class $delegate(val source: ConversationRecyclerView) : com.tencent.mm.ui.conversation.Host {
    override fun sourceView(): View = source
    override fun addHeaderView(view: View) { source.headerViewsCount++ }
    override fun removeHeaderView(view: View) { source.headerViewsCount-- }
}
class $scroll {
    var calls = 0
    fun onScrolled(view: androidx.recyclerview.widget.RecyclerView, x: Int, y: Int) { calls++ }
}
class $owner : com.tencent.mm.plugin.mvvmlist.RecyclerAdapter() {
    val M = l()
    fun applied(pending: $events.$pending) {}
}
class l { fun g(request: $models.$request) = $models.$page() }
''').substitute(names),
        f'{events}.kt': Template('''package $events
class $change
class $event
class $pending(val a: List<Any>)
''').substitute(names),
    }


HOST.update(host_variant('jo5', 'y0', 'k4', 'z', 'm0', 'n0', 'po5', 'u', 'm0', 'y', 'zs3', 'l0', 'r1', 's1'))
HOST.update(host_variant('cp5', 'a1', 'l4', 'a0', 'n0', 'o0', 'ip5', 'v', 'n0', 'z', 'yt3', 'k0', 'q1', 'r1'))

STATE = r'''package t.mma.hooks.items.groupbar
import android.content.Context
import android.os.Parcel
import android.view.View
import android.widget.ListView
import com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView
import t.mma.hooks.api.core.WeChatApis as Db
import t.mma.hooks.items.groupbar.ConversationGroupSwipeState.Direction.*
import t.mma.hooks.items.groupbar.ConversationGroupSwipeState.Owner.*
import t.mma.utils.HLog

internal val manual = ChatGroup("manual", "测试", listOf("bob", "virtual", "eve"))
internal val sql = ChatGroup("query", type = GroupType.SQL, whereClause = "r.type = 1")
internal const val UNREAD = "wekit_group_unread"
internal const val ROOMS = "wekit_group_rooms"
internal const val FRIENDS = "wekit_group_friends"
internal const val OFFICIAL = "wekit_group_official"
internal fun storeAndUnread() {
    val app = Context()
    val store = GroupBarStore
    val defaults = store.load(app)
    check(defaults.map { it.id } == listOf(ALL_TAB_ID, UNREAD, ROOMS, FRIENDS, OFFICIAL))
    val bad = "not JSON"
    app.values[store.GROUPS] = bad
    check(store.load(app) == defaults && app.values[store.GROUPS] == bad)
    check(HLog.errors.single() is org.json.JSONException)
    HLog.errors.clear()
    app.values[store.GROUPS] = """[
        {"id":"all","name":"全部","enabled":false},
        {"id":"unread","name":"未读"}, {"id":"rooms","enabled":false},
        {"id":"manual","name":" 测试 ","members":["bob","virtual","","bob","eve"]},
        {"id":"manual","name":"ignored"}
    ]"""
    check(store.load(app) == defaults.take(2) + manual)
    store.save(app, listOf(manual, sql))
    check(store.load(app) == listOf(ChatGroup(ALL_TAB_ID), manual, sql))
    val edited = sql.copy(selectFields = "r.username AS username", whereClause = "i.flag = 1")
    store.upsert(app, edited)
    check(store.load(app).last() == edited)
    val order = listOf(sql.id, ALL_TAB_ID, manual.id)
    store.reorder(app, order)
    check(runCatching { store.reorder(app, order.take(2)) }.isFailure)
    check(runCatching { store.reorder(app, order.take(2) + sql.id) }.isFailure)
    check(runCatching { store.delete(app, ALL_TAB_ID) }.isFailure)
    check(store.load(app).map { it.id } == order)
    val created = store.create(app, " A ")!!
    check(created.name == "A")
    repeat(6) { check(store.add(app)) }
    check(!store.add(app) && store.create(app, "extra") == null)
    store.delete(app, created.id)
    check(store.create(app, " B ")!!.id == created.id && store.load(app).size == 10)

    Db.members = listOf(listOf("alice"), listOf("virtual"), listOf(null))
    check(GroupMembers.resolve(manual) == listOf("bob", "eve") && Db.queries.isEmpty())
    check(GroupMembers.resolve(sql) == listOf("alice"))
    check(Db.queries.single().contains("FROM rcontact r LEFT JOIN img_flag i"))
    check(Db.queries.single().endsWith("WHERE r.type = 1"))
    check(GroupMembers.resolve(sql.copy(whereClause = "1; 2")).isEmpty())
    check(Db.queries.size == 1 && HLog.errors.single() is IllegalArgumentException)
    HLog.errors.clear()
    val mute = ByteArray(43).also { it[0] = 0x7B }
    check(GroupMembers.parseChatRoomNotify(mute) == 0)
    check(GroupMembers.parseChatRoomNotify(mute.copyOf(12)) == null)
    Db.unreadRows = listOf(
        listOf("alice", 4, 0, 0, null, 0), listOf("bob", 6, 0, 512, null, 0),
        listOf("club@chatroom", 5, 0, 0, mute, 0), listOf("eve", 0, 2, 0, null, 0),
        listOf("virtual", 500, 0, 0, null, 0), listOf("gh_news", 3, 0, 0, null, 0),
        listOf("officialaccounts", 10, 0, 0, null, 64 or 2048),
        listOf("service_officialaccounts", 1, 0, 0, null, 512),
    )
    val labels = defaults + manual + sql
    val dots = GroupMembers.unread(labels, false)
    check(dots[ALL_TAB_ID] == ConversationUnreadState(4, true))
    check(dots[UNREAD] == dots[FRIENDS] && dots[FRIENDS] == dots[ALL_TAB_ID])
    check(dots[OFFICIAL] == ConversationUnreadState())
    check(dots[ROOMS] == ConversationUnreadState(0, true) && dots[manual.id] == dots[ROOMS])
    check(dots[sql.id] == ConversationUnreadState(4, false))
    val all = GroupMembers.unread(labels, true)
    check(all[ALL_TAB_ID] == ConversationUnreadState(7, true))
    check(all[OFFICIAL] == ConversationUnreadState(3, true))
    Db.unreadRows = Db.unreadRows.filter { it.first() == "officialaccounts" }
    check(GroupMembers.unread(labels, true)[OFFICIAL] == ConversationUnreadState())
    check(Db.open == 0)
    HLog.verify()
}

internal fun gestures() {
    val swipe = ConversationGroupSwipeState(8f)
    fun down(previous: Boolean = true, next: Boolean = true, eligible: Boolean = true) =
        swipe.onDown(150f, 0f, 300f, 0, previous, next, eligible)
    down(eligible = false)
    check(swipe.owner == OUTER && swipe.onMove(50f, 0f, 16) == null)
    down(previous = false)
    check(swipe.onMove(180f, 0f, 16) == null && swipe.owner == OUTER)
    down(next = false)
    check(swipe.onMove(120f, 0f, 16) == null && swipe.owner == OUTER)
    down()
    check(swipe.onMove(155f, 5f, 1) == null && swipe.owner == PENDING)
    check(swipe.onMove(165f, 20f, 16) == null && swipe.owner == NATIVE_VERTICAL)
    check(swipe.onMove(50f, 0f, 32) == null && !swipe.claimGroup())
    down()
    check(swipe.onMove(130f, 0f, 16) == NEXT && swipe.owner == PENDING)
    swipe.onChildClaimed()
    check(swipe.owner == CHILD && !swipe.claimGroup() && swipe.onUp(32) == null)
    down()
    repeat(2) { check(swipe.onMove(130f, 0f, 16) == NEXT) }
    check(swipe.claimGroup() && swipe.onUp(20)!!.commit)
    down()
    swipe.onMove(130f, 0f, 16)
    check(swipe.claimGroup() && !swipe.onUp(117)!!.commit)
    down()
    check(swipe.onMove(250f, 0f, 50) == PREVIOUS && swipe.claimGroup())
    check(swipe.onUp(300)!!.commit)
    down()
    swipe.onMove(500f, 0f, 32)
    check(swipe.progress == 1f && swipe.claimGroup())
    check(swipe.onMove(10f, 0f, 64) == PREVIOUS && swipe.progress == 0f)
    check(!swipe.onUp(65)!!.commit)
    down()
    swipe.onMove(10f, 0f, 20)
    check(swipe.claimGroup() && !swipe.onCancel()!!.commit)
    check(swipe.owner == IDLE && swipe.candidateDirection == null && swipe.progress == 0f)
}

internal fun positions() {
    val scroll = ConversationGroupScrollPosition
    val list = ListView()
    check(scroll.capture(list) == null)
    list.firstVisiblePosition = 8
    list.paddingTop = 7
    list.child = View().also { it.top = -11 }
    val saved = scroll.capture(list)!!
    list.count = 4
    saved.restore(list)
    check(list.selected == 3 && list.offset == -18)
    list.count = 0
    saved.restore(list)
    check(list.selected == 0)
    list.selected = 7
    scroll.stopScrolling(list)
    scroll.reset(list)
    check(list.selected == 0 && list.stopped)
    val recycler = ConversationRecyclerView(Any())
    val snapshot = scroll.capture(recycler)!!
    repeat(2) { snapshot.restore(recycler) }
    check(recycler.layoutManager.restored == listOf(42, 42) && Parcel.live == 0)
    scroll.stopScrolling(recycler)
    scroll.reset(recycler)
    check(recycler.scroll == 0 && recycler.selected == 0)
}
'''

BEHAVIOR = r'''package t.mma.hooks.items.groupbar
import android.content.Context
import android.os.Build
import android.os.Handler
import android.view.MotionEvent
import android.view.MotionEvent.Companion.ACTION_CANCEL
import android.view.MotionEvent.Companion.ACTION_DOWN
import android.view.MotionEvent.Companion.ACTION_MOVE
import android.view.MotionEvent.Companion.ACTION_UP
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.lifecycle.LifecycleOwner
import com.tencent.mm.ui.base.CustomViewPager
import com.tencent.mm.storage.*
import com.tencent.mm.plugin.mvvmlist.ConcurrentMvvmList
import com.tencent.mm.plugin.mvvmlist.RecyclerAdapter
import com.tencent.mm.ui.conversation.*
import com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView
import t.mma.hooks.api.conversation.ConversationListViewBridge as Bridge
import t.mma.hooks.api.core.WeChatApis as Db
import t.mma.hooks.core.HookRegistry as Registry
import t.mma.utils.HLog

private class UnknownAdapter : BaseAdapter() {
    fun getView(position: Int, convert: View?, parent: ViewGroup) = View()
}
private class OnClick {
    fun onItemClick(parent: AdapterView, view: View, position: Int, id: Long) {}
}

private class Fixture(val modern: Boolean) {
    private val context = if (modern) Context("8.0.80", 3220) else Context("8.0.78", 3180)
    private val host = GroupBarHostProfile(context, javaClass.classLoader)
    private val hooks = GroupBarHooks()
    private var running = true
    private var refreshes = 0
    private val groups = GroupBarStore.load(context) + manual + sql + ChatGroup("empty")
    private val filter = GroupBarFilter(host, hooks, { running }, { groups }, { refreshes++ })
    private val items = listOf(
        item("alice", 4), item("club@chatroom"), item("bob"), item("virtual", 5),
        item("gh_news", 2), item("officialaccounts"), item("eve", 0, 1), item("service_officialaccounts"),
    )
    private fun item(name: String, normal: Int = 0, muted: Int = 0): Conversation =
        if (modern) l4(name, normal, muted) else k4(name, normal, muted)
    private fun adapter(): Adapter = (if (modern) cp5.a1() else jo5.y0()).also { adapter ->
        adapter.holder.rows.addAll(items.map(::Wrapped))
    }
    private fun recyclerAdapter(): RecyclerAdapter = if (modern) ip5.v() else po5.u()
    private val adapter = adapter()
    private val other = adapter()
    private val list = ConversationListView().also {
        it.adapter = HeaderViewListAdapter(adapter)
        it.onItemClickListener = OnClick()
    }
    private val owner = recyclerAdapter()
    private val recycler = ConversationRecyclerView(owner)
    private val actor = owner.actor
    private val outcomes = mutableListOf<Boolean>()
    private val decoration = mutableListOf<Int>()
    private fun count(target: Adapter = adapter, size: Int = target.getCount()) =
        Registry.call(host.getCount, target, result = size).result as Int
    private fun bind(position: Int) =
        Registry.call(host.getView, adapter, position, null, list).args[0] as Int

    private fun profile() {
        val delegate = if (modern) ip5.n0(recycler) else po5.m0(recycler)
        check(host.view(MainUI(delegate)) === recycler)
        check(host.adapter(list) === adapter && host.adapter(recycler) === owner)
        check(host.adapter(ConversationListView().also { it.adapter = UnknownAdapter() }) == null)
        check(host.adapter(ConversationRecyclerView(Any())) == null)
        check(host.actionBarView(list) === list.C)
        check(host.actionBarView(recycler) === if (modern) recycler.I2 else recycler.H2)
        for (source in listOf(list, recycler)) {
            val header = View()
            host.addHeaderView(source, header)
            check(host.headerCount(source) == 1)
            host.removeHeaderView(source, header)
            check(host.headerCount(source) == 0)
        }
        host.dispatchRecyclerScrolled(recycler)
        check(recycler.newScroll.calls == if (modern) 1 else 0)
        check(recycler.oldScroll.calls == if (modern) 0 else 1)
    }

    private fun bridge() {
        val method = Bridge.resolve(adapter.javaClass)
        check(method == host.getView)
        val calls = mutableListOf<String>()
        val removeDecoration = Bridge.subscribe(method, false, { calls += "decor+" }, { calls += "decor-" })
        val removeFilter = Bridge.subscribe(method, true, { calls += "filter+" }, { calls += "filter-" })
        check(Registry.handles.single().member == method)
        Registry.call(method, adapter, 1, null, list) {
            removeDecoration()
            removeDecoration()
            check(Registry.handles.size == 1)
        }
        check(calls == listOf("filter+", "decor+", "decor-", "filter-"))
        calls.clear()
        bind(0)
        check(calls == listOf("filter+", "filter-"))
        removeFilter()
        check(Registry.handles.isEmpty())
    }

    private fun verifyPositions(id: String, vararg visible: Int) {
        filter.selectTab(id)
        check(filter.selectedId == id && filter.adapterPositionSnapshot(adapter, 0) == null)
        check(count() == visible.size) { "count $id" }
        for (index in -1..items.size) {
            val snapshot = filter.adapterPositionSnapshot(adapter, index)
            val slot = visible.indexOf(index)
            if (slot < 0) check(snapshot == null) else {
                check(snapshot == AdapterPositionSnapshot(slot, visible.size, index,
                    visible.getOrNull(slot - 1), visible.getOrNull(slot + 1))) { "$id $snapshot" }
                check(bind(slot) == index && decoration.last() == index)
            }
        }
    }

    private fun listFiltering() {
        check(count() == items.size && adapter.probes == 0)
        Db.members = listOf(listOf("alice"), listOf("virtual"))
        verifyPositions(UNREAD, 0, 4, 6)
        verifyPositions(ROOMS, 1)
        verifyPositions(FRIENDS, 0, 2, 6)
        verifyPositions(OFFICIAL, 4, 5, 7)
        verifyPositions(sql.id, 0)
        verifyPositions("empty")
        verifyPositions(manual.id, 2, 6)
        check(adapter.probes == 1 && refreshes == 7)
        check(Registry.call(host.getCount, Adapter(), result = 17).result == 17)
        val failure = IllegalStateException("count failed")
        check(Registry.call(host.getCount, adapter, error = failure).throwable === failure)
        // Nested getCount during binding must use the map that translated getView, even
        // if the backing model changes synchronously. The next independent count rebuilds it.
        val removed = adapter.holder.rows.removeAt(6)
        Registry.call(host.getView, adapter, 1, null, list) { check(count() == 2) }
        check(count() == 1)
        adapter.holder.rows.add(6, removed)
        check(count() == 2 && bind(1) == 6)
        check(count(size = 15) == 15 && filter.adapterPositionSnapshot(adapter, 2) == null)
        check(HLog.warnings.single().contains("backing list unresolved"))
        HLog.warnings.clear()
        check(count() == 2)
        val click = list.onItemClickListener!!
        val method = click.javaClass.declaredMethods.single { it.name == "onItemClick" }
        check(Registry.handles.count { it.member == method } == 1)
        fun clickAt(position: Int) = Registry.call(method, click, list, View().also { it.top = position },
            6, 0L, result = "host").result
        check(clickAt(0) == "host" && clickAt(1) == "host" && clickAt(3) == null)
        filter.selectTab("deleted")
        check(filter.selectedId == ALL_TAB_ID && count() == items.size && clickAt(3) == "host")
    }

    private fun listPaging() {
        filter.selectTab(manual.id)
        filter.preparePagingGroup(list, "deleted") { outcomes += it }
        check(outcomes.removeFirst() == false)
        filter.preparePagingGroup(list, ROOMS) { outcomes += it }
        check(list.emptyCalls == 1 && list.selected == 0 && list.draw != null)
        check(count() == 1 && bind(0) == 1 && count(other) == 2 && filter.selectedId == manual.id)
        check(runCatching { filter.preparePagingGroup(list, UNREAD) {} }.isFailure)
        filter.cancelPreparation(list)
        filter.releasePagingFilter(list)
        list.preDraw()
        check(outcomes == listOf(false) && count() == 2 && bind(0) == 2)
        filter.preparePagingGroup(list, OFFICIAL) { outcomes += it }
        Handler.advance()
        check(count() == 3 && count(other) == 2 && filter.selectedId == manual.id)
        list.preDraw()
        check(outcomes == listOf(false, true) && filter.selectedId == manual.id)
        check(filter.commitPagingGroup(list, OFFICIAL) == OFFICIAL)
        filter.releasePagingFilter(list)
        check(count() == 3 && count(other) == 3 && bind(2) == 7)
        filter.preparePagingGroup(list, OFFICIAL) { outcomes += it }
        filter.releasePagingFilter(list)
        list.preDraw()
        check(outcomes == listOf(false, true, true))
        outcomes.clear()
        filter.detach(list)
        check(filter.adapterPositionSnapshot(adapter, 7) == null && Handler.idle())
    }

    private fun recyclerPaging() {
        val source = host.dataSource.get(owner)
        val otherOwner = recyclerAdapter()
        val constructor = host.recyclerAdapter.declaredConstructors.single()
        Registry.call(constructor, owner)
        repeat(2) { filter.attach(recycler) }
        check(Registry.handles.count { it.member == host.applied } == 1)
        val footer = Any()
        fun row(item: Conversation) = if (modern) cp5.a0(item as l4) else jo5.z(item as k4)
        val rows = items.map(::row) + footer
        val wanted = listOf(rows[2], rows[6], footer)
        fun query(from: Any = source, error: Throwable? = null): List<Any> {
            val page = if (modern) cp5.o0() else jo5.n0()
            @Suppress("UNCHECKED_CAST")
            val result = host.pageItems.get(page) as MutableList<Any>
            result.addAll(rows)
            Registry.call(host.queryPage, from, result = page, error = error)
            return result
        }
        fun apply(data: List<Any>, receiver: RecyclerAdapter = owner) {
            val pending = if (modern) yt3.r1(data) else zs3.s1(data)
            Registry.call(host.applied, receiver, pending)
        }
        fun emit(list: ConcurrentMvvmList): List<Any> {
            list.i.clear()
            list.i.addAll(rows)
            Registry.call(host.emitToUi, list, null, true)
            return list.i
        }
        filter.selectTab(ALL_TAB_ID)
        check(actor.x.get() == 1 && query() == rows)
        actor.o = true
        filter.preparePagingGroup(recycler, manual.id) { outcomes += it }
        Handler.advance()
        check(actor.x.get() == 1 && query() == rows)
        actor.o = false
        Handler.advance(32)
        check(actor.x.get() == 2 && filter.selectedId == ALL_TAB_ID)
        apply(wanted) // No completed query yet.
        check(recycler.draw == null)
        check(query() == wanted && emit(actor) == wanted)
        check(query(host.dataSource.get(otherOwner)) == rows && emit(otherOwner.actor) == rows)
        apply(wanted, otherOwner)
        apply(wanted.drop(1)) // Missing an expected conversation.
        apply(wanted + rows[1]) // Wrong group in the same diff.
        check(recycler.draw == null && outcomes.isEmpty())
        actor.x.incrementAndGet()
        apply(wanted) // A different load overtook the query.
        check(recycler.draw == null)
        Handler.advance(32)
        check(actor.x.get() == 4)
        apply(wanted)
        check(recycler.draw == null && query() == wanted)
        apply(wanted)
        check(recycler.draw != null && outcomes.isEmpty())
        recycler.preDraw()
        check(outcomes == listOf(true) && recycler.footerCalls == 1 && Handler.idle())
        check(filter.commitPagingGroup(recycler, manual.id) == manual.id)
        filter.releasePagingFilter(recycler)
        check(query(host.dataSource.get(otherOwner)) == wanted)

        filter.preparePagingGroup(recycler, "empty") { outcomes += it }
        Handler.advance()
        check(query() == listOf(footer))
        apply(listOf(footer))
        filter.cancelPreparation(recycler)
        filter.releasePagingFilter(recycler)
        recycler.preDraw()
        check(outcomes == listOf(true, false) && query() == wanted && Handler.idle())
        filter.preparePagingGroup(recycler, UNREAD) { outcomes += it }
        Handler.advance()
        query(error = IllegalStateException("query failed"))
        Handler.advance()
        filter.releasePagingFilter(recycler)
        check(outcomes == listOf(true, false, false) && Handler.idle())
        filter.preparePagingGroup(recycler, UNREAD) { outcomes += it }
        Handler.advance()
        Handler.advance(8000)
        check(HLog.warnings.single().contains("timed out"))
        HLog.warnings.clear()
        filter.releasePagingFilter(recycler)
        check(outcomes == listOf(true, false, false, false) && Handler.idle())
        filter.preparePagingGroup(recycler, ROOMS) { outcomes += it }
        Handler.advance()
        val previous = actor.x.get()
        check(query() == listOf(rows[1], footer))
        filter.reset()
        check(outcomes.size == 5 && !outcomes.last() && Handler.idle())
        check(filter.selectedId == ALL_TAB_ID && actor.x.get() == previous + 1 && query() == rows)
        filter.detach(recycler)
        filter.selectTab(UNREAD)
        check(emit(actor) == rows && actor.x.get() == previous + 1)
        filter.reset()
        outcomes.clear()
    }

    private class Home(val session: ConversationGroupSwipeSession?)
    private val sessions = mutableMapOf<ViewGroup?, Home>()

    // PRODUCTION_PAGER_HOOKS

    private fun touchDispatch(source: ViewGroup) {
        val pager = CustomViewPager()
        val tabs = ConversationGroupTabsHost().also { it.height = 50 }
        pager.addView(source)
        pager.addView(tabs)
        val owner = LifecycleOwner()
        val native = mutableListOf<Int>()
        val commits = mutableListOf<String>()
        val preparations = mutableListOf<String>()
        val cancels = mutableListOf<MotionEvent>()
        var childClaims = false
        var selected = ALL_TAB_ID
        var nativeFailure: RuntimeException? = null
        var failures = 0
        var clock = 1000L
        var swipeEnabled = true
        val session = ConversationGroupSwipeSession(
            source, pager, tabs, owner, { listOf(ALL_TAB_ID, ROOMS) }, { selected }, { true },
            { swipeEnabled }, { true }, { true }, host::dispatchRecyclerScrolled,
            { id, done -> preparations += id; done(true) }, {},
            { commits += it; selected = it }, { _, _ -> }, { failures++ },
        )
        sessions[pager] = Home(session)
        pager.dispatch = { event ->
            check(!event.recycled)
            val result = Registry.call(host.dispatch, pager, event) { param ->
                // Returning a result from Xposed's before hook skips the native method.
                if (param.result != null) return@call
                val deferred = Registry.call(host.intercept, pager, event).result == false
                native += event.action
                if (event.action == ACTION_CANCEL) {
                    check(!deferred && !session.defersHomeSidePanel)
                    cancels += event
                    session.onChildClaimed()
                    nativeFailure?.let { throw it }
                } else if (event.action == ACTION_MOVE && childClaims) {
                    check(deferred)
                    session.onChildClaimed()
                }
                param.result = false
            }
            result.result == true
        }
        fun send(action: Int, x: Float, y: Float = 250f): Boolean {
            val event = MotionEvent(action, x, y, clock)
            clock += 16L
            val consumed = pager.dispatchTouchEvent(event)
            check(!event.recycled && event.action == action)
            return consumed
        }
        fun draw() {
            Handler.advance()
            source.preDraw()
            HLog.verify()
        }
        // The split-window offset places the tabs at screen y=60..109, not y=0..49.
        check(!send(ACTION_DOWN, 260f, 95f) && !send(ACTION_MOVE, 40f, 95f))
        check(!send(ACTION_UP, 40f, 95f))
        swipeEnabled = false
        check(!send(ACTION_DOWN, 260f) && !send(ACTION_MOVE, 40f) && !send(ACTION_UP, 40f))
        swipeEnabled = true
        childClaims = true
        check(!send(ACTION_DOWN, 260f) && !send(ACTION_MOVE, 40f) && !send(ACTION_UP, 40f))
        childClaims = false
        check(preparations.isEmpty() && cancels.isEmpty())
        native.clear()
        check(!send(ACTION_DOWN, 260f) && send(ACTION_MOVE, 40f))
        check(native == listOf(ACTION_DOWN, ACTION_MOVE, ACTION_CANCEL))
        check(cancels.single().recycled && cancels.single().rawX == 40f && MotionEvent.live == 0)
        check(tabs.paging && pager.disallow && session.defersHomeSidePanel && pager.children.size == 3)
        check(send(ACTION_UP, 40f) && commits.isEmpty() && preparations == listOf(ROOMS))
        draw()
        check(commits == listOf(ROOMS) && !tabs.paging && !pager.disallow)
        check(session.ownsPreviousEdge(pager, MotionEvent(ACTION_DOWN, 12f, 250f, clock)))
        check(!session.defersHomeSidePanel && pager.children == listOf(source, tabs))

        // An external cancel must roll the transition back, not escape as a second native cancel.
        native.clear()
        check(!send(ACTION_DOWN, 40f) && send(ACTION_MOVE, 260f))
        draw()
        check(send(ACTION_CANCEL, 260f))
        draw()
        check(native == listOf(ACTION_DOWN, ACTION_MOVE, ACTION_CANCEL))
        check(commits == listOf(ROOMS) && preparations == listOf(ROOMS, ALL_TAB_ID, ROOMS))
        check(!session.defersHomeSidePanel && !tabs.paging && MotionEvent.live == 0)

        // Exercise both finally blocks even when the host throws during nested dispatch.
        nativeFailure = IllegalStateException("native cancel failed")
        check(!send(ACTION_DOWN, 40f) && send(ACTION_MOVE, 260f))
        check(HLog.errors.removeFirst() === nativeFailure && failures == 1)
        check(cancels.size == 3 && cancels.all { it.recycled } && MotionEvent.live == 0)
        nativeFailure = null
        check(!send(ACTION_DOWN, 40f) && send(ACTION_MOVE, 260f))
        check(send(ACTION_UP, 260f))
        draw()
        check(commits == listOf(ROOMS, ALL_TAB_ID) && cancels.size == 4 && MotionEvent.live == 0)
        session.dispose()
        session.dispose()
        sessions.remove(pager)
        check(source.layoutListeners.isEmpty() && source.attachListeners.isEmpty())
        check(pager.layoutListeners.isEmpty() && owner.lifecycle.observers.isEmpty())
        check(source.viewTreeObserver.listeners.isEmpty() && Handler.idle())
        pager.removeView(source)
        pager.removeView(tabs)
    }

    fun run() {
        profile()
        bridge()
        filter.install()
        check(Registry.handles.none { it.member == host.getView })
        val stop = Bridge.subscribe(host.getView, false, { decoration += it.args[0] as Int }, {})
        repeat(2) { filter.setBindingEnabled(true); filter.attach(list) }
        check(Registry.handles.count { it.member == host.getView } == 1)
        listFiltering()
        listPaging()
        recyclerPaging()
        installPagerHooks()
        touchDispatch(list)
        touchDispatch(recycler)
        stop()
        filter.close()
        check(Registry.handles.none { it.member == host.getView })
        val handles = Registry.handles.toList()
        hooks.close()
        hooks.close()
        val old = handles.single { it.member == host.recyclerAdapter.declaredConstructors.single() }
        old.callback.afterHookedMethod(de.robv.android.xposed.XC_MethodHook.MethodHookParam(
            old.member, recyclerAdapter(), emptyArray()))
        hooks.before(host.getView) { error("registration after close") }
        check(Registry.handles.isEmpty() && Registry.released.takeLast(handles.size) == handles.reversed())
        HLog.verify()
        println("PASS ${context.versionName}: typed profile, bridge, filtering, snapshots, paging, " +
            "ListView/RecyclerView reentrant cancel + rollback + recovery, cleanup")
    }
}

fun main() {
    storeAndUnread()
    gestures()
    positions()
    println("PASS migration, configuration, unread, gestures and reusable scroll states")
    check(runCatching { Bridge.resolve(UnknownAdapter::class.java) }.isFailure)
    for (bad in listOf(Context("8.0.80", 3180), Context("8.0.78", 3220), Context("8.0.81", 3220))) {
        val failure = runCatching { GroupBarHostProfile(bad, bad.javaClass.classLoader) }.exceptionOrNull()
        check(failure is IllegalStateException && failure.message!!.contains(bad.versionName))
    }
    for (modern in listOf(false, true)) {
        Build.VERSION.SDK_INT = if (modern) 36 else 27
        Fixture(modern).run()
    }
}
'''


def main():
    json = Path(os.environ['JSON_JAR'])
    if not json.is_file():
        raise FileNotFoundError(f'JSON_JAR not found: {json}')
    runtime = (GROUP / 'GroupBarRuntime.kt').read_text(encoding='utf-8')
    start = runtime.index('    private fun installPagerHooks()')
    end = runtime.index('    private fun applyPreferences()', start)
    behavior = BEHAVIOR.replace('    // PRODUCTION_PAGER_HOOKS', runtime[start:end])
    with tempfile.TemporaryDirectory(prefix='hchat-grouping-', dir=os.getenv('HCHAT_TEST_TMP')) as folder:
        temp = Path(folder)
        stubs = write_stubs(temp, {**STUBS, **HOST, 'State.kt': STATE, 'Behavior.kt': behavior})
        java, stdlib, classes = compile_kotlin(temp, [*FILES, *stubs], [json])
        subprocess.run([java, '-cp', os.pathsep.join(map(str, [classes, stdlib, json])),
                        't.mma.hooks.items.groupbar.BehaviorKt'], check=True, timeout=30)


if __name__ == '__main__':
    main()
