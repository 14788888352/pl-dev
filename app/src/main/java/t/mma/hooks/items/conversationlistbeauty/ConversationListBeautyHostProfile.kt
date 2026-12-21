/*
 * Adapter contracts adapted from Ujhhgtg/WeKit WeConversationListViewApi.kt,
 * e09e52aabbfbf8370c1b149371821c76258c6c5d. GPL-3.0; see
 * docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.conversationlistbeauty

import android.view.View
import android.widget.BaseAdapter
import android.widget.ListView
import java.lang.reflect.Field
import java.lang.reflect.Method
import t.mma.hooks.api.conversation.ConversationListViewBridge
import t.mma.utils.KavaReflector as Reflect

/** Verified against the two APKs in docs/features/beautify/list-1970.md. No DexKit scan on startup. */
internal class ConversationListBeautyHostProfile private constructor(
    private val loader: ClassLoader,
    private val modelName: String,
    private val listAdapterName: String,
    private val recyclerAdapterName: String,
    private val binderName: String,
    private val recyclerPackage: String,
    private val rowTagName: String,
) {
    companion object {
        private const val CONVERSATION = "com.tencent.mm.ui.conversation."
        private const val ANDROIDX = "androidx.recyclerview.widget."
        private val INT = Integer.TYPE
        private val VOID = Void.TYPE

        fun from(name: String, code: Long, loader: ClassLoader) = when {
            name == "8.0.78" && code == 3180L -> ConversationListBeautyHostProfile(
                loader, "com.tencent.mm.storage.k4", "jo5.y0", "po5.u", "po5.o", "vv5", "jo5.s",
            )
            name == "8.0.80" && code == 3220L -> ConversationListBeautyHostProfile(
                loader, "com.tencent.mm.storage.l4", "cp5.a1", "ip5.v", "ip5.o", "qw5", "cp5.s",
            )
            else -> null
        }
    }

    class ListBinding(val container: Class<*>, val bind: Method)
    class Measurement(val measure: Method, val exactHeight: Field)
    class RecyclerBinding(
        val container: Class<*>, val adapter: Class<*>, val bind: Method,
        val row: Field, val holderAdapter: Field, val holderRecycler: Field,
        val getCount: Method, val getItem: Method, val getAdapter: Method,
        val headers: Method, val footers: Method, val itemCount: Method,
        val refresh: Method, val rangeChanged: Method, val updates: List<Method>,
        val footerCandidates: List<Field>,
    )

    private fun type(name: String) = checkNotNull(Reflect.loadClass(name, loader)) { "class $name" }

    private fun Class<*>.field(name: String, expected: Class<*>): Field = checkNotNull(
        Reflect.findFieldRecursive(this, name)?.takeIf { !Reflect.isStatic(it) && it.type == expected },
    ) { "${this.name}.$name:${expected.name}" }

    private val declaredByOwner = HashMap<Class<*>, List<Method>>()

    // getItem(int) on the MVVM ListView also has an Object bridge. Match the return descriptor.
    private fun Class<*>.method(name: String, result: Class<*>, vararg params: Class<*>): Method {
        val found = generateSequence<Class<*>>(this) { it.superclass }.firstNotNullOfOrNull { owner ->
            declaredByOwner.getOrPut(owner) { Reflect.declaredMethods(owner) }.singleOrNull { method ->
                method.name == name && method.returnType == result && method.parameterTypes.contentEquals(params)
            }
        }
        return checkNotNull(found?.takeIf { !Reflect.isStatic(it) && !Reflect.isAbstract(it) }) {
            "${this.name}.$name(${params.joinToString { it.name }}):${result.name}"
        }
    }

    fun flag(): Field = type(modelName).field("field_flag", java.lang.Long.TYPE)
    fun unread(): Field = type(modelName).field("field_unReadCount", INT)

    fun measurement(): Measurement {
        val folder = type(CONVERSATION + "ConversationFolderItemView")
        val measure = folder.method("onMeasure", VOID, INT, INT)
        check(measure.declaringClass == folder) { "Unexpected inherited onMeasure: $measure" }
        return Measurement(measure, type(rowTagName).field("p", INT))
    }

    fun list(): ListBinding {
        val container = type(CONVERSATION + "ConversationListView").asSubclass(ListView::class.java)
        val adapter = type(listAdapterName).asSubclass(BaseAdapter::class.java)
        adapter.method("getItem", type(modelName), INT)
        adapter.method("getCount", INT)
        return ListBinding(container, ConversationListViewBridge.resolve(adapter))
    }

    fun recycler(): RecyclerBinding {
        val recycler = type(ANDROIDX + "RecyclerView")
        val framework = type(ANDROIDX + "f2")
        val container = type(CONVERSATION + "recycler.ConversationRecyclerView").asSubclass(recycler)
        val adapter = type(recyclerAdapterName).asSubclass(framework)
        val holder = type("$recyclerPackage.s0")
        val binder = type(binderName)
        val bind = binder.method(
            "h", VOID, holder, type("$recyclerPackage.c"), INT, INT, java.lang.Boolean.TYPE, List::class.java,
        )
        check(bind.declaringClass == binder) { "Unexpected inherited conversation bind: $bind" }
        val changed = framework.method("notifyItemRangeChanged", VOID, INT, INT, Any::class.java)
        // Include both single-item and range notifications, deduplicated on the UI thread.
        val updates = listOf(
            changed,
            framework.method("notifyItemRangeChanged", VOID, INT, INT),
            framework.method("notifyItemRangeInserted", VOID, INT, INT),
            framework.method("notifyItemRangeRemoved", VOID, INT, INT),
            framework.method("notifyItemMoved", VOID, INT, INT),
            framework.method("notifyItemChanged", VOID, INT),
            framework.method("notifyItemChanged", VOID, INT, Any::class.java),
            framework.method("notifyItemInserted", VOID, INT),
            framework.method("notifyItemRemoved", VOID, INT),
        )
        return RecyclerBinding(
            container, adapter, bind,
            holder.field("itemView", View::class.java), holder.field("f", framework), holder.field("m", recycler),
            adapter.method("getCount", INT), adapter.method("getItem", type(modelName), INT),
            container.method("getAdapter", framework), container.method("getHeaderViewsCount", INT),
            container.method("getFooterViewsCount", INT), adapter.method("getItemCount", INT),
            framework.method("notifyDataSetChanged", VOID), changed, updates,
            Reflect.declaredFields(container).filter { !Reflect.isStatic(it) && it.type == View::class.java },
        )
    }
}
