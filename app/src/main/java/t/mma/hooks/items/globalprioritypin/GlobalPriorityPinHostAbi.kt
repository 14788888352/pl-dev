package t.mma.hooks.items.globalprioritypin

import android.os.Bundle
import android.widget.ListView
import java.util.List

/** Only host layouts whose conversation-list ABI has been checked are accepted. */
internal enum class GlobalPriorityPinHostAbi(
    val versionName: String,
    val versionCode: Long
) {
    WX_8078("8.0.78", 3180L),
    WX_8080("8.0.80", 3220L);

    companion object {
        private const val TAG = "[Hchat:GlobalPriorityPin]"

        fun from(versionName: String, versionCode: Long, loader: ClassLoader): GlobalPriorityPinHostAbi? {
            val profile = entries.firstOrNull {
                it.versionName == versionName && it.versionCode == versionCode
            } ?: return null
            return runCatching {
                profile.verify(loader)
                profile
            }.onFailure {
                t.mma.utils.HLog.e("$TAG 微信 ABI 校验失败 ${profile.versionName}/${profile.versionCode}", it)
            }.getOrNull()
        }
    }

    private fun verify(loader: ClassLoader) {
        fun type(name: String) = Class.forName(name, false, loader)

        when (this) {
            WX_8078 -> {
                val list = type("com.tencent.mm.ui.conversation.ConversationListView")
                check(list.superclass == ListView::class.java) {
                    "ConversationListView superclass=${list.superclass?.name}"
                }
                val queryOwner = type("jo5.e")
                val query = queryOwner.getDeclaredMethod("g", type("jo5.m0"))
                check(query.returnType.name == "jo5.n0") {
                    "jo5.e.g descriptor=${query.toGenericString()}"
                }
                val membership = queryOwner.getDeclaredMethod("l", type("jo5.z"))
                check(membership.returnType == Boolean::class.javaPrimitiveType) {
                    "jo5.e.l descriptor=${membership.toGenericString()}"
                }
            }

            WX_8080 -> {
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
                check(main.getDeclaredMethod("u0", Bundle::class.java).returnType == Void.TYPE) {
                    "MainUI.u0 descriptor changed"
                }
                check(main.getDeclaredField("w").type.name == "com.tencent.mm.ui.conversation.r") {
                    "MainUI.w type=${main.getDeclaredField("w").type.name}"
                }
                check(main.getDeclaredField("x").type.name == "com.tencent.mm.ui.conversation.b6") {
                    "MainUI.x type=${main.getDeclaredField("x").type.name}"
                }

                val nativeQuery = type("cp5.e").getDeclaredMethod("g", type("cp5.n0"))
                check(nativeQuery.returnType.name == "cp5.o0") {
                    "cp5.e.g descriptor=${nativeQuery.toGenericString()}"
                }

                val row = type("com.tencent.mm.storage.l4")
                check(row.superclass?.name == "yp.a" && row.superclass?.superclass?.name == "lm.j2") {
                    "storage.l4 parent chain=${row.superclass?.name}->${row.superclass?.superclass?.name}"
                }
                val conversation = row.superclass?.superclass ?: error("storage.l4 conversation superclass missing")
                check(conversation.getDeclaredField("field_parentRef").type == String::class.java)
                check(conversation.getDeclaredField("field_unReadCount").type == Integer.TYPE)
                check(conversation.getDeclaredMethod("h1").returnType == String::class.java)
                check(row.getDeclaredMethod("A0").returnType == String::class.java)
            }
        }
    }
}
