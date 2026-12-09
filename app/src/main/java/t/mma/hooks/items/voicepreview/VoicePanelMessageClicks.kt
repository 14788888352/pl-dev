package t.mma.hooks.items.voicepreview

import android.view.View
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.utils.KavaReflector
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections

/** Route only a live voice click area, before Android invokes its native listener.
 * Background drawable ids and private View.ListenerInfo are deliberately irrelevant.
 */
internal class VoicePanelMessageClicks(
    private val context: FeatureContext,
    private val enabled: () -> Boolean,
    private val intercept: (View, Any) -> Boolean,
    private val logger: (String, Throwable?) -> Unit
) : AutoCloseable {
    private val hooks = LinkedHashMap<Method, XC_MethodHook.Unhook>()
    @Volatile private var closed = false

    @Synchronized fun install(): Boolean {
        if (closed) return false
        val methods = listOf("performClick", "callOnClick").mapNotNull { name ->
            KavaReflector.findMethodRecursive(View::class.java, name)
                ?.takeIf { it.returnType == java.lang.Boolean.TYPE &&
                    it.parameterTypes.isEmpty() && !Modifier.isAbstract(it.modifiers) }
        }
        if (methods.size != 2) { logger("语音点击分发入口缺失", null); return false }
        return methods.map { method ->
            if (hooks.containsKey(method)) true else runCatching {
                hooks[method] = HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (closed || !enabled()) return
                        val clicked = param.thisObject as? View ?: return
                        if (!clicked.isAttachedToWindow ||
                            clicked.context.packageName != context.hostContext().packageName) return
                        try {
                            val message = VoicePanelClickTarget.resolve(clicked) ?: return
                            // Boolean true acknowledges the click and skips the original dispatch.
                            if (intercept(clicked, message)) param.result = true
                        } catch (error: Throwable) {
                            logger("语音面板分发失败: ${context.hostContext().packageName}", error)
                        }
                    }
                })
                true
            }.getOrElse { logger("语音点击分发 Hook 安装失败: ${method.toGenericString()}", it); false }
        }.all { it }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        hooks.values.toList().asReversed().forEach { runCatching { HookRegistry.get().unhook(it) } }
        hooks.clear()
    }
}

/** MessageBubbleFeature verifies itemView.tag as a native holder and holder.clickArea
 * as the business click target; other views in the same row (avatars/transcripts)
 * must not be accepted just because their row contains a voice message.
 */
internal object VoicePanelClickTarget {
    fun resolve(clicked: View): Any? {
        var node: View? = clicked
        var depth = 0
        while (node != null && depth++ < 16) {
            val tag = node.tag
            if (tag != null && tag.javaClass.name.startsWith("com.tencent.mm.ui.chatting.viewitems.")) {
                val area = KavaReflector.readField(tag, "clickArea") as? View
                    ?: KavaReflector.invokeMethod(tag, "getMainContainerView") as? View
                if (area != null) {
                    if (clicked !== area) return null
                    return messageOnPath(clicked, node)
                }
            }
            node = node.parent as? View
        }
        return null
    }

    private fun messageOnPath(clicked: View, root: View): Any? {
        var current: View? = clicked
        repeat(16) {
            val view = current ?: return null
            VoicePanelNativeMessages.resolve(view.tag)?.let { message ->
                return message.takeIf(VoicePanelNativeMessages::isVoice)
            }
            if (view === root) return null
            current = view.parent as? View
        }
        return null
    }
}

internal object VoicePanelNativeMessages {
    fun id(source: Any): Long = (value(source, "getMsgId", "field_msgId", "msgId") as? Number)?.toLong()
        ?: (value(source, "getMsgID", "msgID", "id") as? Number)?.toLong() ?: 0L
    fun isVoice(source: Any): Boolean = t.mma.hooks.api.model.WeChatMessageTypes.isVoice(
        (value(source, "getType", "field_type", "type") as? Number)?.toInt() ?: 0
    )
    fun value(source: Any, getter: String, field: String, fallback: String): Any? =
        KavaReflector.invokeMethod(source, getter) ?: KavaReflector.readField(source, field)
            ?: KavaReflector.readField(source, fallback)
    fun resolve(source: Any?): Any? = resolve(source, Collections.newSetFromMap(java.util.IdentityHashMap()), 0)
    private fun resolve(source: Any?, visited: MutableSet<Any>, depth: Int): Any? {
        source ?: return null
        if (depth > 5 || visited.size >= 48 || !visited.add(source)) return null
        if (source is View) return resolve(source.tag, visited, depth + 1)
        if (source.javaClass.name.startsWith("com.tencent.mm.storage.") && id(source) > 0L) return source
        val name = source.javaClass.name
        if (name.startsWith("java.") || name.startsWith("android.") || name.startsWith("kotlin.")) return null
        var type: Class<*>? = source.javaClass
        while (type != null && type != Any::class.java) {
            for (field in KavaReflector.declaredFields(type)) {
                if (KavaReflector.isStatic(field) || field.type.isPrimitive || field.type == String::class.java ||
                    View::class.java.isAssignableFrom(field.type)) continue
                resolve(KavaReflector.readField(field, source), visited, depth + 1)?.let { return it }
            }
            type = type.superclass
        }
        return null
    }
}
