/*
 * Adapted from Ujhhgtg/WeKit WeConversationListViewApi.kt and BeautifyConversationList.kt,
 * e09e52aabbfbf8370c1b149371821c76258c6c5d. GPL-3.0; see
 * docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.conversationlistbeauty

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.HeaderViewListAdapter
import android.widget.ListView
import de.robv.android.xposed.XC_MethodHook
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import t.mma.hooks.api.conversation.ConversationListViewBridge
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.items.conversationlistbeauty.ConversationListBeautyHostProfile.RecyclerBinding
import t.mma.utils.KavaReflector as Reflect

/** Only the two conversation adapters can dispatch a row; all view state is main-thread confined. */
internal class ConversationListBindings(
    private val main: Handler,
    private val appearance: ConversationListAppearance,
    private val report: (String, Throwable) -> Unit,
) {
    private val handles = ArrayList<XC_MethodHook.Unhook>()
    private var releaseList: (() -> Unit)? = null
    private val containers = WeakHashMap<Any, WeakReference<ViewGroup>>()
    private val pending = WeakHashMap<Any, Boolean>()
    private val neighbourPayload = Any()
    private var recycler: RecyclerBinding? = null
    @Volatile private var closed = false

    private fun hook(method: Method, callback: XC_MethodHook) {
        handles.add(HookRegistry.get().hook(method, callback))
    }

    private inline fun guarded(stage: String, action: () -> Unit) {
        try {
            action()
        } catch (error: Throwable) {
            report(stage, error)
        }
    }

    fun install(profile: ConversationListBeautyHostProfile) {
        guarded("ConversationFolderItemView.onMeasure(II)V") { installHeight(profile.measurement()) }
        guarded("MVVM.getView(int,View,ViewGroup)") {
            val list = profile.list()
            // Grouping has already translated the visible index and keeps its snapshot until after us.
            releaseList = ConversationListViewBridge.subscribe(list.bind, filter = false,
                before = before@{ param ->
                    if (closed || !list.container.isInstance(param.args[2])) return@before
                    val row = param.args[1] as? View ?: return@before
                    guarded("ListView.recycle") { appearance.restore(row) }
                },
                after = after@{ param ->
                    if (closed || param.hasThrowable() || !list.container.isInstance(param.args[2])) return@after
                    val row = param.result as? View ?: return@after
                    val adapter = param.thisObject as? BaseAdapter ?: return@after
                    val container = param.args[2] as ListView
                    guarded("ListView.getView") {
                        remember(adapter, container)
                        if (!appearance.options.enabled) return@after
                        appearance.bind(row, container, adapter, param.args[0] as Int, { adapter.count }, adapter::getItem)
                    }
                },
            )
        }
        guarded("Recycler.conversationBind(holder,item,int,int,boolean,List)") {
            val api = profile.recycler()
            recycler = api
            hook(api.bind, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (closed) return
                    guarded("Recycler.recycle") {
                        val row = Reflect.readField(api.row, param.args[0]) as? View ?: return
                        appearance.restore(row)
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    if (closed || param.hasThrowable()) return
                    guarded("Recycler.bind") {
                        val holder = param.args[0]
                        val adapter = Reflect.readField(api.holderAdapter, holder) ?: return
                        if (!api.adapter.isInstance(adapter)) return
                        val container = Reflect.readField(api.holderRecycler, holder) as? ViewGroup ?: return
                        if (!api.container.isInstance(container)) return
                        remember(adapter, container)
                        if (!appearance.options.enabled) return
                        val row = Reflect.readField(api.row, holder) as? View ?: return
                        // The h(...) converter receives the data offset, not the header-inclusive
                        // Recycler position, on both full and payload binds.
                        appearance.bind(row, container, adapter, param.args[2] as Int,
                            { Reflect.invokeOrThrow(api.getCount, adapter) as Int },
                            { index -> Reflect.invokeOrThrow(api.getItem, adapter, index) })
                    }
                }
            })
            val observer = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (closed || !api.adapter.isInstance(param.thisObject) || param.hasThrowable() ||
                        param.args.lastOrNull() === neighbourPayload || !appearance.options.islands
                    ) return
                    val adapter = param.thisObject
                    if (Looper.myLooper() == Looper.getMainLooper()) enqueue(adapter, api)
                    else main.post { if (!closed) enqueue(adapter, api) }
                }
            }
            api.updates.forEach { method -> guarded("hook $method") { hook(method, observer) } }
        }
    }

    private fun remember(adapter: Any, container: ViewGroup) {
        if (containers[adapter]?.get() !== container) containers[adapter] = WeakReference(container)
    }

    // Only the first ordinary row grows. Both APKs overwrite the incoming height with the
    // tagged holder's p:I before calling super; adjust this private measurement input only
    // for that invocation, restoring it even when the host throws or a rebind intervenes.
    private fun installHeight(api: ConversationListBeautyHostProfile.Measurement) {
        val key = "Hchat:ConversationListBeauty:measure"
        hook(api.measure, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (closed || !appearance.options.islands) return
                val row = param.thisObject as View
                val gap = appearance.gap(row)
                if (gap == 0) return
                val tag = row.tag
                if (api.exactHeight.declaringClass.isInstance(tag)) {
                    val height = Reflect.readField(api.exactHeight, tag) as? Int ?: return
                    if (height <= 0) return
                    param.setObjectExtra(key, tag to height)
                    if (!Reflect.writeField(api.exactHeight, tag, height + gap)) {
                        report("measure ${api.exactHeight}", IllegalStateException("write height"))
                    }
                } else {
                    val spec = param.args[1] as Int
                    val height = View.MeasureSpec.getSize(spec)
                    if (height > 0 && View.MeasureSpec.getMode(spec) == View.MeasureSpec.EXACTLY) {
                        param.args[1] = View.MeasureSpec.makeMeasureSpec(height + gap, View.MeasureSpec.EXACTLY)
                    }
                }
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val saved = param.getObjectExtra(key) as? Pair<*, *> ?: return
                if (!Reflect.writeField(api.exactHeight, saved.first, saved.second)) {
                    report("restore ${api.exactHeight}", IllegalStateException("restore height"))
                }
            }
        })
    }

    private fun enqueue(adapter: Any, api: RecyclerBinding) {
        if (!containers.containsKey(adapter) || pending.put(adapter, true) != null) return
        main.post {
            if (closed || pending.remove(adapter) == null || !appearance.options.islands) return@post
            val container = containers[adapter]?.get() ?: return@post
            guarded("Recycler.notifyItemRangeChanged(II,Object)") {
                if (Reflect.invokeOrThrow(api.getAdapter, container) !== adapter) return@post
                val start = Reflect.invokeOrThrow(api.headers, container) as Int
                val count = Reflect.invokeOrThrow(api.itemCount, adapter) as Int
                val end = count - (Reflect.invokeOrThrow(api.footers, container) as Int)
                if (start >= 0 && end in (start + 1)..count) {
                    Reflect.invokeOrThrow(api.rangeChanged, adapter, start, end - start, neighbourPayload)
                }
            }
        }
    }

    fun emptyFooters(container: ViewGroup): List<ViewGroup> {
        val candidates = ArrayList<ViewGroup>()
        fun add(candidate: Any?) {
            if (candidate is ViewGroup && candidate.childCount == 1 &&
                candidate.getChildAt(0).javaClass == View::class.java && candidate !in candidates
            ) candidates.add(candidate)
        }
        if (container is ListView) {
            val wrapped = container.adapter as? HeaderViewListAdapter ?: return emptyList()
            val count = wrapped.count
            val footers = container.footerViewsCount
            if (footers in 1..count) {
                for (i in count - footers until count) add(wrapped.getView(i, null, container))
            }
        } else {
            val api = recycler ?: return emptyList()
            if (api.container.isInstance(container)) {
                api.footerCandidates.forEach { add(Reflect.readField(it, container)) }
            }
        }
        return candidates
    }

    fun refresh() {
        pending.clear()
        for ((adapter, ref) in containers.toMap()) {
            val container = ref.get() ?: continue
            guarded("refresh ${adapter.javaClass.name}") {
                if (container is ListView && adapter is BaseAdapter) {
                    val current = container.adapter
                    val unwrapped = (current as? HeaderViewListAdapter)?.wrappedAdapter ?: current
                    if (unwrapped === adapter) adapter.notifyDataSetChanged()
                } else {
                    val api = recycler ?: return@guarded
                    if (Reflect.invokeOrThrow(api.getAdapter, container) === adapter) {
                        Reflect.invokeOrThrow(api.refresh, adapter)
                    }
                }
            }
        }
    }

    fun close() {
        closed = true
        guarded("unsubscribe ListView.getView") { releaseList?.invoke() }
        releaseList = null
        for (handle in handles.asReversed()) {
            guarded("unhook") { HookRegistry.get().unhook(handle) }
        }
        handles.clear()
    }
}
