/* Adapted from Ujhhgtg/WeKit, FloatingChatFooter.kt @ e09e52aabbfbf8370c1b149371821c76258c6c5d.
 * GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt. */
package t.mma.hooks.items.floatingfooter

import android.view.View
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.core.FeatureContext
import t.mma.utils.KavaReflector
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal const val CHAT = "com.tencent.mm.pluginsdk.ui.chat."
internal const val FOOTER = CHAT + "ChatFooter"
internal const val SCROLL = CHAT + "ChattingScrollLayout"
internal const val LIST_HOST = "com.tencent.mm.ui.chatting.view.MMChattingListView"

internal fun Class<*>.singleField(type: Class<*>): Field? = KavaReflector.declaredFields(this).singleOrNull {
    !Modifier.isStatic(it.modifiers) && it.type == type
}

private const val FOOTER_LOG = "MicroMsg.ChatFooter"

/** Exact log literals and JVM prototypes, not the obfuscated names of a particular APK. */
private enum class Entry(val owner: String?, val prototype: String, vararg val literals: String) {
    REFRESH(FOOTER, "I", FOOTER_LOG, "[refreshBottomHeight] keyborPx:%d"),
    SWITCH(FOOTER, "IZI", FOOTER_LOG, "switchPanel: %s, %s"),
    SCROLL_TO(SCROLL, "IZII", "MicroMsg.ChattingScrollLayout", "scrollContentTo: y:%s, targetScroll:%s, alwaysScroll:%s"),
    CONFIG(FOOTER, "IZI", FOOTER_LOG, "configPanel: %s, %s, %s, %s, %s"),
    KEYBOARD(FOOTER, "", FOOTER_LOG, "isScrolling!! pass this event!"),
    FULLSCREEN(null, "", "updateFullScreenEdtLayoutHeight:"),
    EXTENT(null, "III", "MicroMsg.EmojiPanelDragIndicator", "determineExtent: parentHeight=");

    fun valid(method: Method): Boolean {
        val type = method.declaringClass
        if (owner != null && type.name != owner) return false
        if (Modifier.isStatic(method.modifiers) || Modifier.isAbstract(method.modifiers) || method.returnType != Void.TYPE) return false
        if (method.parameterCount != prototype.length || method.parameterTypes.withIndex().any { (i, parameter) ->
                parameter != if (prototype[i] == 'I') Integer.TYPE else java.lang.Boolean.TYPE
            }) return false
        return when (this) {
            FULLSCREEN -> type.name.startsWith(CHAT) && KavaReflector.declaredFields(type).count {
                it.type.name == FOOTER && !Modifier.isStatic(it.modifiers)
            } == 1
            EXTENT -> type.singleField(View::class.java) != null
            else -> true
        }
    }
}

internal class FooterMethods private constructor(context: FeatureContext, entries: Map<Entry, Method>) {
    val refresh = entries.getValue(Entry.REFRESH)
    val switch = entries.getValue(Entry.SWITCH)
    val scroll = entries.getValue(Entry.SCROLL_TO)
    val config = entries.getValue(Entry.CONFIG)
    val keyboard = entries.getValue(Entry.KEYBOARD)
    val fullscreen = entries.getValue(Entry.FULLSCREEN)
    val extent = entries.getValue(Entry.EXTENT)
    val footer = refresh.declaringClass
    val editorOwner = requireNotNull(fullscreen.declaringClass.singleField(footer))
    val dragView = requireNotNull(extent.declaringClass.singleField(View::class.java))
    val attach = required(footer, "onAttachedToWindow", Void.TYPE)
    val getY = required(footer, "getYFromBottom", Integer.TYPE)
    val getKeyboard = required(footer, "getKeyBordHeightPX", Integer.TYPE)
    val setPort = required(
        KavaReflector.loadClass(CHAT + "AppPanel", context.hostClassLoader()), "setPortHeighPx", Void.TYPE, Integer.TYPE,
    )
    val listClass = KavaReflector.loadClass(LIST_HOST, context.hostClassLoader())
    val recyclerClass = KavaReflector.loadClass("androidx.recyclerview.widget.RecyclerView", context.hostClassLoader())

    private fun required(owner: Class<*>?, name: String, returns: Class<*>, vararg params: Class<*>): Method =
        requireNotNull(KavaReflector.findDeclaredMethod(owner, name, *params)?.takeIf {
            it.returnType == returns && !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers)
        }) { "未识别 ${owner?.name}.$name" }

    companion object {
        fun resolve(context: FeatureContext): FooterMethods {
            val loader = context.hostClassLoader()
            val cache = DexMethodCache.prefs(context.hostContext(), "Hchat_floating_footer_method_cache")
            val key = DexMethodCache.runtimeKey(context.hostContext(), loader)
            val found = mutableMapOf<Entry, Method>()
            for (entry in Entry.entries) {
                DexMethodCache.load(cache, key, loader, entry.name)?.takeIf(entry::valid)?.let { found[entry] = it }
            }
            val missing = Entry.entries.filterNot(found::containsKey)
            if (missing.isNotEmpty()) context.dexKitManager().withCurrentBridge { bridge ->
                for (entry in missing) {
                    val matches = bridge.findMethod(FindMethod().apply {
                        matcher(MethodMatcher().apply {
                            entry.owner?.let { declaredClass(it) }
                            usingEqStrings(*entry.literals)
                        })
                    }).mapNotNull { data -> runCatching { data.getMethodInstance(loader) }.getOrNull() }
                        .filter(entry::valid).distinct()
                    val method = matches.singleOrNull()
                    if (method == null) {
                        DexMethodCache.clear(cache, key, entry.name)
                        continue
                    }
                    found[entry] = method
                    DexMethodCache.save(cache, key, entry.name, method)
                }
            }
            check(found.size == Entry.entries.size && found.values.distinct().size == found.size) {
                "悬浮输入框定位不唯一：${Entry.entries.filterNot(found::containsKey)}"
            }
            return FooterMethods(context, found)
        }
    }
}
