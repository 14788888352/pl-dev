package t.mma.hooks.items.voicepreview

import android.app.Activity
import android.os.Build
import android.view.View
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections

/** Verified against 8.0.78/3180 APK 41f7dc1f…c9c1ba.
 * mq.d/TextView#brp dispatches through s0 -> bq/iq.T -> g0, not holder.clickArea.
 * Hook before download/queue/player side effects; continue/back-play have separate entries.
 * No framework View hook, background-id heuristic, listener reflection or DexKit query.
 */
internal class VoicePanelMessageClicks(
    private val context: FeatureContext,
    private val enabled: () -> Boolean,
    private val intercept: (Activity, Any) -> Boolean,
    private val logger: (String, Throwable?) -> Unit
) : AutoCloseable {
    private data class Entry(val method: Method, val chatIndex: Int, val messageIndex: Int)
    private class Bridge(private val loader: ClassLoader) {
        private fun cls(name: String) = requireNotNull(KavaReflector.loadClass(name, loader)) { name }
        private val chat = cls("gk5.d")
        private val message = cls("com.tencent.mm.storage.e9")
        private val dataTag = cls("com.tencent.mm.ui.chatting.viewitems.ps")
        private val quote = cls("com.tencent.mm.plugin.msgquote.model.MsgQuoteItem")
        private val voice = cls("com.tencent.mm.ui.chatting.viewitems.nq")
        val activity = requireNotNull(KavaReflector.findMethod(chat, "g"))
        private fun entry(owner: Class<*>, name: String, result: Class<*>, chatIndex: Int,
                          messageIndex: Int, vararg types: Class<*>): Entry {
            val method = requireNotNull(KavaReflector.findMethod(owner, name, *types)) { "${owner.name}.$name" }
            require(Modifier.isStatic(method.modifiers) && !Modifier.isAbstract(method.modifiers) &&
                method.returnType == result && method.declaringClass == owner) { method.toGenericString() }
            return Entry(method, chatIndex, messageIndex)
        }
        val entries = listOf(
            entry(cls("com.tencent.mm.ui.chatting.viewitems.bq"), "g0", java.lang.Boolean.TYPE, 1, 2,
                View::class.java, chat, message, dataTag, quote),
            entry(cls("com.tencent.mm.ui.chatting.viewitems.iq"), "g0", java.lang.Boolean.TYPE, 1, 2,
                View::class.java, chat, message, dataTag, quote),
            entry(voice, "b", Void.TYPE, 2, 3, View::class.java,
                cls("com.tencent.mm.ui.chatting.viewitems.mq"), chat, message),
            entry(voice, "e", Void.TYPE, 1, 2, Integer.TYPE, chat, message),
            entry(voice, "q", Void.TYPE, 1, 2, Integer.TYPE, chat, message)
        )
        init {
            require(!Modifier.isStatic(activity.modifiers) && activity.returnType == Activity::class.java)
        }
    }
    private val hooks = LinkedHashMap<Method, XC_MethodHook.Unhook>()
    private var bridge: Bridge? = null
    @Volatile private var closed = false
    private var versionReported = false

    @Synchronized fun install(): Boolean {
        if (closed) return false
        if (hooks.size == 5) return true
        return try {
            val host = context.hostContext()
            val info = host.packageManager.getPackageInfo(host.packageName, 0)
            @Suppress("DEPRECATION")
            val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            if (info.versionName != "8.0.78" || versionCode != 3180L) {
                if (!versionReported) {
                    versionReported = true
                    logger("原生语音入口版本未核验: ${info.versionName}/$versionCode", null)
                }
                return false
            }
            val b = bridge ?: Bridge(context.hostClassLoader()).also { bridge = it }
            b.entries.map { entry ->
                if (hooks.containsKey(entry.method)) return@map true
                runCatching {
                    hooks[entry.method] = HookRegistry.get().hook(entry.method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (closed || !enabled()) return
                            val message = param.args.getOrNull(entry.messageIndex) ?: return
                            if (!VoicePanelNativeMessages.isVoice(message) || VoicePanelNativeMessages.id(message) <= 0L) return
                            try {
                                val chat = param.args.getOrNull(entry.chatIndex) ?: return
                                val activity = KavaReflector.invokeOrThrow(b.activity, chat) as? Activity ?: return
                                if (activity.isFinishing || activity.isDestroyed || activity.packageName != host.packageName) return
                                if (intercept(activity, message)) {
                                    // g0 acknowledges a handled click; void entries skip their entire body.
                                    // Do not hook nq.g alone: q continues playback even when g returns false.
                                    param.result = if (entry.method.returnType == java.lang.Boolean.TYPE) true else null
                                }
                            } catch (error: Throwable) {
                                logger("语音业务接管失败: ${entry.method.toGenericString()}", error)
                            }
                        }
                    })
                    HLog.i("[Hchat:VoicePanel] 原生语音入口已安装: ${entry.method.toGenericString()}")
                    true
                }.getOrElse {
                    logger("安装原生语音入口失败: ${entry.method.toGenericString()}", it)
                    false
                }
            }.all { it }
        } catch (error: Throwable) {
            logger("解析8.0.78原生语音入口失败", error)
            false
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        hooks.values.toList().asReversed().forEach { runCatching { HookRegistry.get().unhook(it) } }
        hooks.clear()
        bridge = null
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
