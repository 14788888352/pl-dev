package t.mma.hooks.items.groupbar

import android.widget.ListView
import java.lang.reflect.Method
import java.util.List

/**
 * Static APK profiles for the conversation home surface.
 *
 * 8.0.78 keeps the verified jo5.e native query source.  8.0.80 moved the
 * default path to a RecyclerView and a storage.l4 row model; its native query
 * and incremental membership ABI is still separate from jo5.e, so that
 * profile is probe-only until the replacement source is verified.
 */
internal enum class GroupBarHostProfile(
    val versionName: String,
    val versionCode: Long,
    val nativeSourceOwner: String?,
    val rowOwner: String,
    val nativeLoadDescriptor: String?,
    val nativeMembershipDescriptor: String?,
    val probeOnly: Boolean,
) {
    WX_8078(
        versionName = "8.0.78",
        versionCode = 3180L,
        nativeSourceOwner = "jo5.e",
        rowOwner = "jo5.z",
        nativeLoadDescriptor = "Ljo5/e;->g(Ljo5/m0;):Ljo5/n0;",
        nativeMembershipDescriptor = "Ljo5/e;->l(Ljo5/z;):Z",
        probeOnly = false,
    ),
    WX_8080(
        versionName = "8.0.80",
        versionCode = 3220L,
        nativeSourceOwner = null,
        rowOwner = "com.tencent.mm.storage.l4",
        nativeLoadDescriptor = "Lcom/tencent/mm/ui/conversation/z5;->f(Lcp5/m0;):Ljava/util/List;",
        nativeMembershipDescriptor = null,
        probeOnly = true,
    );

    companion object {
        fun from(versionName: String, versionCode: Long): GroupBarHostProfile? =
            entries.firstOrNull { it.versionName == versionName && it.versionCode == versionCode }

        /**
         * Validate only immutable class/method shapes observed in wx8080.
         * This deliberately does not claim that z5.f is the old SQL source.
         */
        fun probe8080(loader: ClassLoader): String {
            fun type(name: String): Class<*> = Class.forName(name, false, loader)
            fun method(owner: Class<*>, name: String, vararg args: Class<*>): Method =
                owner.getDeclaredMethod(name, *args).apply { isAccessible = true }

            val list = type("com.tencent.mm.ui.conversation.ConversationListView")
            check(list.superclass == ListView::class.java) {
                "ConversationListView superclass=${list.superclass?.name}"
            }

            val recycler = type("com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView")
            check(recycler.superclass?.name == "com.tencent.mm.view.recyclerview.WxRecyclerView") {
                "ConversationRecyclerView superclass=${recycler.superclass?.name}"
            }
            check(recycler.getMethod("getAdapter").returnType.name == "androidx.recyclerview.widget.f2") {
                "ConversationRecyclerView.getAdapter=${recycler.getMethod("getAdapter").toGenericString()}"
            }
            check(recycler.getDeclaredField("Y2").type == List::class.java) {
                "ConversationRecyclerView.Y2 type=${recycler.getDeclaredField("Y2").type.name}"
            }

            val main = type("com.tencent.mm.ui.conversation.MainUI")
            check(method(main, "u0", android.os.Bundle::class.java).returnType == Void.TYPE) {
                "MainUI.u0 descriptor changed"
            }
            check(main.getDeclaredField("w").type.name == "com.tencent.mm.ui.conversation.r") {
                "MainUI.w type=${main.getDeclaredField("w").type.name}"
            }
            check(main.getDeclaredField("x").type.name == "com.tencent.mm.ui.conversation.b6") {
                "MainUI.x type=${main.getDeclaredField("x").type.name}"
            }

            val row = type("com.tencent.mm.ui.conversation.z5")
            val listModel = type("com.tencent.mm.ui.conversation.b6")
            check(method(listModel, "f", type("cp5.m0")).returnType == List::class.java) {
                "conversation.b6.f descriptor changed"
            }
            check(method(row, "f", type("cp5.m0")).returnType == List::class.java) {
                "conversation.z5.f descriptor changed"
            }
            check(row.interfaces.any { it.name == "com.tencent.mm.ui.conversation.b6" }) {
                "conversation.z5 no longer implements b6"
            }

            val l4 = type("com.tencent.mm.storage.l4")
            check(l4.superclass?.name == "yp.a" && l4.superclass?.superclass?.name == "lm.j2") {
                "storage.l4 parent chain=${l4.superclass?.name}->${l4.superclass?.superclass?.name}"
            }
            val conversation = l4.superclass?.superclass
                ?: error("storage.l4 conversation superclass missing")
            check(conversation.getDeclaredField("field_parentRef").type == String::class.java)
            check(conversation.getDeclaredField("field_unReadCount").type == Integer.TYPE)
            check(method(conversation, "h1").returnType == String::class.java)
            check(method(l4, "A0").returnType == String::class.java)

            return listOf(
                "Lcom/tencent/mm/ui/conversation/MainUI;->u0(Landroid/os/Bundle;):V",
                "Lcom/tencent/mm/ui/conversation/MainUI;->w:Lcom/tencent/mm/ui/conversation/r;",
                "Lcom/tencent/mm/ui/conversation/MainUI;->x:Lcom/tencent/mm/ui/conversation/b6;",
                "Lcom/tencent/mm/ui/conversation/recycler/ConversationRecyclerView;->getAdapter():Landroidx/recyclerview/widget/f2;",
                "Lcom/tencent/mm/ui/conversation/recycler/ConversationRecyclerView;->Y2:Ljava/util/List;",
                "Lcom/tencent/mm/ui/conversation/z5;->f(Lcp5/m0;):Ljava/util/List;",
                "Lcom/tencent/mm/storage/l4;->A0():Ljava/lang/String;",
                "Llm/j2;->h1():Ljava/lang/String;",
                "Llm/j2;->field_parentRef:Ljava/lang/String;",
                "Llm/j2;->field_unReadCount:I",
            ).joinToString(", ")
        }
    }
}
