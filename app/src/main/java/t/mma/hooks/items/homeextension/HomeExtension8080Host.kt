package t.mma.hooks.items.homeextension

import android.view.View
import android.view.ViewGroup
import t.mma.utils.KavaReflector
import java.lang.reflect.Method

/** Only the verified 8.0.80/3220 native RecyclerView ABI; never link module AndroidX classes. */
internal class HomeExtension8080Host(private val loader: ClassLoader) {
    companion object {
        const val LIST = "com.tencent.mm.ui.conversation.ConversationListView"
        const val RECYCLER = "com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView"
        fun supports(name: String?, code: Long) = name == "8.0.80" && code == 3220L
    }

    private fun type(name: String) = checkNotNull(KavaReflector.loadClass(name, loader)) { name }
    private fun method(owner: Class<*>, name: String, result: Class<*>, vararg args: Class<*>): Method {
        val found = checkNotNull(KavaReflector.findMethodRecursive(owner, name, *args)) {
            "${owner.name}.$name(${args.joinToString { it.name }}):${result.name}"
        }
        check(found.returnType == result && !KavaReflector.isStatic(found) && !KavaReflector.isAbstract(found)) {
            "Unexpected homepage ABI: $found"
        }
        return found
    }

    private val recycler = type(RECYCLER).asSubclass(ViewGroup::class.java)
    private val frameworkAdapter = type("androidx.recyclerview.widget.f2")
    private val nativeAdapter = type("qw5.n0").asSubclass(frameworkAdapter)
    private val nativeHeader = type("qw5.w")
    private val headerIdentity = type("qw5.c")
    val setAdapter = method(recycler, "setAdapter", Void.TYPE, frameworkAdapter)
    val attached = method(recycler, "onAttachedToWindow", Void.TYPE)
    val detached = method(recycler, "onDetachedFromWindow", Void.TYPE)
    private val getAdapter = method(recycler, "getAdapter", frameworkAdapter)
    private val add = method(nativeAdapter, "Z", nativeHeader, View::class.java, Integer.TYPE, java.lang.Boolean.TYPE)
    private val remove = method(nativeAdapter, "t0", Void.TYPE, java.lang.Long.TYPE, java.lang.Boolean.TYPE)
    private val identity = checkNotNull(KavaReflector.findMethodRecursive(headerIdentity, "getItemId")) {
        "qw5.c.getItemId():long"
    }.also { check(it.returnType == java.lang.Long.TYPE && !KavaReflector.isStatic(it)) }

    init {
        check(headerIdentity.isAssignableFrom(nativeHeader)) { "qw5.w must implement qw5.c" }
    }

    fun accepts(view: View) = recycler.isInstance(view)
    fun adapter(view: View): Any? = KavaReflector.invokeOrThrow(getAdapter, view)?.takeIf { nativeAdapter.isInstance(it) }

    /** Keep the actual native identity. ip5.n0.removeHeaderView(View) is a no-op in this APK. */
    fun addHeader(view: View, root: View): Header? {
        val adapter = adapter(view) ?: return null
        // ConversationRecyclerView.addHeaderView uses the same View.hashCode() native type ID.
        // false requests notifyDataSetChanged(); true requests notifyItemInserted().
        val token = checkNotNull(KavaReflector.invokeOrThrow(add, adapter, root, root.hashCode(), false)) { "qw5.n0.Z returned null" }
        return Header(adapter, (KavaReflector.invokeOrThrow(identity, token) as Number).toLong(), remove)
    }

    class Header(private val adapter: Any, private val id: Long, private val remove: Method) {
        private var closed = false
        fun belongsTo(current: Any?) = !closed && adapter === current
        fun close() {
            if (closed) return
            // false requests notifyDataSetChanged(); true requests notifyItemRemoved().
            KavaReflector.invokeOrThrow(remove, adapter, id, false)
            closed = true
        }
    }
}
