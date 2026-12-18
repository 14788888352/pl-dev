package t.mma.hooks.items.groupbar

import android.widget.ListView
import java.lang.reflect.Method
import java.util.List

/**
 * Static APK profiles for the conversation home surface.
 *
 * 8.0.78 keeps the verified jo5.e native query source.  8.0.80 moved the
 * default path to a RecyclerView and a storage.l4 row model.  Its homepage
 * source instance and RecyclerView offset/selection path have a dedicated
 * profile and runtime coordinator.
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
        nativeSourceOwner = "cp5.e",
        rowOwner = "cp5.a0",
        nativeLoadDescriptor = "Lcp5/e;->g(Lcp5/n0;):Lcp5/o0;",
        nativeMembershipDescriptor = "Lcp5/e;->l(Lcp5/a0;):Z",
        probeOnly = false,
    );

    companion object {
        fun from(versionName: String, versionCode: Long): GroupBarHostProfile? =
            entries.firstOrNull { it.versionName == versionName && it.versionCode == versionCode }

        /** Validate the exact 8.0.80 homepage source, row, and RecyclerView offset ABI. */
        fun probe8080(loader: ClassLoader): String {
            fun type(name: String): Class<*> = Class.forName(name, false, loader)
            fun method(owner: Class<*>, name: String, vararg args: Class<*>): Method =
                owner.getDeclaredMethod(name, *args).apply { isAccessible = true }
            fun constructor(owner: Class<*>, vararg args: Class<*>) =
                owner.getDeclaredConstructor(*args).apply { isAccessible = true }
            fun field(owner: Class<*>, name: String, expected: Class<*>): java.lang.reflect.Field =
                owner.getDeclaredField(name).apply {
                    isAccessible = true
                    check(this.type == expected) { "${owner.name}.$name type=${this.type.name}" }
                }
            fun inheritedField(owner: Class<*>, name: String): java.lang.reflect.Field {
                var current: Class<*>? = owner
                while (current != null && current != Any::class.java) {
                    val currentOwner = current ?: break
                    val found = try {
                        currentOwner.getDeclaredField(name)
                    } catch (_: NoSuchFieldException) {
                        null
                    }
                    found?.let {
                        it.isAccessible = true
                        return it
                    }
                    current = currentOwner.superclass
                }
                error("${owner.name}.$name field missing from superclass chain")
            }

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
            check(method(main, "onCreate", android.os.Bundle::class.java).returnType == Void.TYPE) {
                "MainUI.onCreate descriptor changed"
            }
            check(main.getDeclaredField("w").type.name == "com.tencent.mm.ui.conversation.r") {
                "MainUI.w type=${main.getDeclaredField("w").type.name}"
            }
            check(main.getDeclaredField("x").type.name == "com.tencent.mm.ui.conversation.b6") {
                "MainUI.x type=${main.getDeclaredField("x").type.name}"
            }

            val queryOwner = type("cp5.e")
            val query = method(queryOwner, "g", type("cp5.n0"))
            check(query.returnType.name == "cp5.o0") {
                "cp5.e.g descriptor changed: ${query.toGenericString()}"
            }
            val rowOwner = type("cp5.a0")
            check(method(queryOwner, "l", rowOwner).returnType == Boolean::class.javaPrimitiveType) {
                "cp5.e.l descriptor changed"
            }
            check(field(rowOwner, "d", type("com.tencent.mm.storage.l4")).type.name == "com.tencent.mm.storage.l4")

            val source = type("ip5.l")
            check(source.superclass == queryOwner) {
                "ip5.l superclass=${source.superclass?.name}"
            }
            constructor(source, android.content.Context::class.java)
            val adapter = type("ip5.v")
            val adapterSource = field(adapter, "M", source)
            check(adapterSource.type == source)
            constructor(
                adapter,
                type("androidx.fragment.app.FragmentActivity"),
                type("com.tencent.mm.ui.conversation.b6"),
                type("cp5.l0"),
                source,
                type("ip5.m"),
            )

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

            val recyclerView = type("com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView")
            val taskBarController = type("com.tencent.mm.plugin.taskbar.ui.r")
            val taskBarControllerBase = type("com.tencent.mm.plugin.taskbar.ui.b0")
            val taskBarContract = type("com.tencent.mm.plugin.taskbar.ui.s")
            val taskBarContainer = type("com.tencent.mm.plugin.taskbar.ui.TaskBarContainer")
            check(taskBarControllerBase.isAssignableFrom(taskBarController)) {
                "TaskBar controller ${taskBarController.name} does not inherit ${taskBarControllerBase.name}"
            }
            val controllerOffset = inheritedField(taskBarController, "n")
            check(controllerOffset.declaringClass == taskBarControllerBase && controllerOffset.type == Integer.TYPE) {
                "TaskBar controller n field=${controllerOffset.declaringClass.name}.${controllerOffset.name}:${controllerOffset.type.name}"
            }
            check(taskBarContract.isInterface && taskBarContainer.interfaces.contains(taskBarContract)) {
                "TaskBarContainer does not implement ${taskBarContract.name}"
            }
            check(recyclerView.superclass?.name == "com.tencent.mm.view.recyclerview.WxRecyclerView") {
                "ConversationRecyclerView superclass=${recyclerView.superclass?.name}"
            }
            check(recyclerView.getMethod("getAdapter").returnType.name == "androidx.recyclerview.widget.f2") {
                "ConversationRecyclerView.getAdapter=${recyclerView.getMethod("getAdapter").toGenericString()}"
            }
            val recyclerAdapter = type("androidx.recyclerview.widget.f2")
            check(method(recyclerAdapter, "notifyDataSetChanged").returnType == Void.TYPE)
            method(recyclerAdapter, "notifyItemRangeChanged", Integer.TYPE, Integer.TYPE)
            method(recyclerAdapter, "notifyItemRangeInserted", Integer.TYPE, Integer.TYPE)
            method(recyclerAdapter, "notifyItemRangeRemoved", Integer.TYPE, Integer.TYPE)
            method(recyclerAdapter, "notifyItemMoved", Integer.TYPE, Integer.TYPE)
            check(recyclerView.getMethod("getChildAdapterPosition", android.view.View::class.java).returnType == Integer.TYPE)
            check(field(recyclerView, "Y2", List::class.java).type == List::class.java)
            field(recyclerView, "w2", Integer.TYPE)
            field(recyclerView, "a3", taskBarController)
            field(recyclerView, "Z2", taskBarContract)
            field(recyclerView, "d3", Boolean::class.javaPrimitiveType!!)
            field(recyclerView, "e3", Boolean::class.javaPrimitiveType!!)
            field(recyclerView, "c3", Boolean::class.javaPrimitiveType!!)
            field(recyclerView, "H2", Integer.TYPE)
            field(recyclerView, "h3", Boolean::class.javaPrimitiveType!!)
            check(method(recyclerView, "x1").returnType == Void.TYPE)
            check(method(recyclerView, "m").returnType == Void.TYPE)
            check(method(recyclerView, "p", Integer.TYPE, Integer.TYPE).returnType == Void.TYPE)
            check(method(recyclerView, "setSelectionWithOffset", Integer.TYPE).returnType == Void.TYPE)
            check(method(recyclerView, "u1").returnType == Void.TYPE)
            check(method(recyclerView, "j1", Integer.TYPE, Integer.TYPE, Boolean::class.javaPrimitiveType!!).returnType == Float::class.javaPrimitiveType)
            check(method(taskBarContainer, "s", Integer.TYPE).returnType == Void.TYPE)
            field(taskBarControllerBase, "n", Integer.TYPE)
            val statusBar = type("com.tencent.mm.ui.ol")
            check(method(statusBar, "a", android.content.Context::class.java).returnType == Integer.TYPE)
            check(method(statusBar, "h", android.content.Context::class.java).returnType == Integer.TYPE)

            return listOf(
                "Lcom/tencent/mm/ui/conversation/MainUI;->onCreate(Landroid/os/Bundle;):V",
                "Lcom/tencent/mm/ui/conversation/MainUI;->w:Lcom/tencent/mm/ui/conversation/r;",
                "Lcom/tencent/mm/ui/conversation/MainUI;->x:Lcom/tencent/mm/ui/conversation/b6;",
                "Lcom/tencent/mm/ui/conversation/recycler/ConversationRecyclerView;->getAdapter():Landroidx/recyclerview/widget/f2;",
                "Lcom/tencent/mm/ui/conversation/recycler/ConversationRecyclerView;->Y2:Ljava/util/List;",
                "Lip5/l; extends Lcp5/e;",
                "Lip5/v;->M:Lip5/l;",
                "Lcp5/e;->g(Lcp5/n0;):Lcp5/o0;",
                "Lcp5/e;->l(Lcp5/a0;):Z",
                "Lcp5/a0;->d:Lcom/tencent/mm/storage/l4;",
                "Lcom/tencent/mm/storage/l4;->A0():Ljava/lang/String;",
                "Llm/j2;->h1():Ljava/lang/String;",
                "Llm/j2;->field_parentRef:Ljava/lang/String;",
                "Llm/j2;->field_unReadCount:I",
                "Lcom/tencent/mm/ui/conversation/recycler/ConversationRecyclerView;->x1():V",
                "Landroidx/recyclerview/widget/f2; RecyclerView adapter update methods and getChildAdapterPosition(View) verified",
                "ConversationRecyclerView.w2/a3/Z2(interface s)/c3/e3/H2/h3 fields verified; a3 controller inherits b0.n:int; TaskBarContainer implements s",
                "TaskBarContainer.s(I)V receives native status-bar height",
                "ConversationRecyclerView.m()/p(II) control e3 header-open state",
            ).joinToString(", ")
        }
    }
}
