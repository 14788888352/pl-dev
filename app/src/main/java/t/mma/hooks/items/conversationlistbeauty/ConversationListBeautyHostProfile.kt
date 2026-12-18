package t.mma.hooks.items.conversationlistbeauty

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.List
import t.mma.utils.KavaReflector

/**
 * ABI gate for the homepage conversation rows.
 *
 * The 8.0.80 RecyclerView path is intentionally kept separate from the older
 * ListView path.  A profile is returned only after every descriptor used by
 * the runtime has been checked against the host ClassLoader.
 */
internal data class ConversationListBeautyHostProfile(
    val versionName: String,
    val versionCode: Long,
    val rowClass: Class<*>,
    val unreadField: Field,
    val conversationRecyclerClass: Class<*>
) {
    companion object {
        private const val VERSION_NAME = "8.0.80"
        private const val VERSION_CODE = 3220L
        private const val RECYCLER = "com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView"
        private const val RECYCLER_BASE = "com.tencent.mm.view.recyclerview.WxRecyclerView"
        private const val ADAPTER_RETURN = "androidx.recyclerview.widget.f2"
        private const val ROW = "com.tencent.mm.storage.l4"
        private const val CONVERSATION_BASE = "lm.j2"

        fun from(hostVersionName: String, hostVersionCode: Long, loader: ClassLoader): ConversationListBeautyHostProfile? {
            if (hostVersionName != VERSION_NAME || hostVersionCode != VERSION_CODE) return null
            return runCatching {
                val recycler = Class.forName(RECYCLER, false, loader)
                check(recycler.superclass?.name == RECYCLER_BASE) {
                    "ConversationRecyclerView superclass=${recycler.superclass?.name}"
                }
                val adapter = recycler.getMethod("getAdapter")
                check(adapter.returnType.name == ADAPTER_RETURN) {
                    "ConversationRecyclerView.getAdapter=${adapter.toGenericString()}"
                }
                check(recycler.getDeclaredField("Y2").type == List::class.java) {
                    "ConversationRecyclerView.Y2 type=${recycler.getDeclaredField("Y2").type.name}"
                }
                val row = Class.forName(ROW, false, loader)
                check(row.superclass?.name == "yp.a" && row.superclass?.superclass?.name == CONVERSATION_BASE) {
                    "storage.l4 parent chain=${row.superclass?.name}->${row.superclass?.superclass?.name}"
                }
                val conversation = row.superclass?.superclass ?: error("storage.l4 conversation superclass missing")
                val parent = KavaReflector.findFieldRecursive(conversation, "field_parentRef")
                    ?: error("storage.l4 field_parentRef missing")
                check(parent.type == String::class.java) { "field_parentRef type=${parent.type.name}" }
                val unread = KavaReflector.findFieldRecursive(conversation, "field_unReadCount")
                    ?: error("storage.l4 field_unReadCount missing")
                check(unread.type == Integer.TYPE) { "field_unReadCount type=${unread.type.name}" }
                val h1 = KavaReflector.findMethodRecursive(conversation, "h1")
                    ?: error("conversation.h1 missing")
                check(h1.parameterTypes.isEmpty() && h1.returnType == String::class.java) {
                    "conversation.h1=${h1.toGenericString()}"
                }
                val a0 = KavaReflector.findMethodRecursive(row, "A0")
                    ?: error("storage.l4.A0 missing")
                check(a0.parameterTypes.isEmpty() && a0.returnType == String::class.java) {
                    "storage.l4.A0=${a0.toGenericString()}"
                }
                ConversationListBeautyHostProfile(
                    VERSION_NAME,
                    VERSION_CODE,
                    row,
                    unread.apply { isAccessible = true },
                    recycler
                )
            }.getOrNull()
        }

        fun descriptor(method: Method): String = buildString {
            append(method.declaringClass.name)
            append('#')
            append(method.name)
            append('(')
            method.parameterTypes.joinTo(this, ",") { it.name }
            append(')')
            append(method.returnType.name)
        }
    }
}
