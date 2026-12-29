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

internal enum class VoicePanelHostProfile(val versionName: String, val versionCode: Long) {
    WX_8078("8.0.78", 3180L),
    WX_8080("8.0.80", 3220L);

    companion object {
        fun from(versionName: String, versionCode: Long): VoicePanelHostProfile? =
            entries.firstOrNull { it.versionName == versionName && it.versionCode == versionCode }
    }
}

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
    private class Bridge(private val loader: ClassLoader, private val profile: VoicePanelHostProfile) {
        private fun cls(name: String) = requireNotNull(KavaReflector.loadClass(name, loader)) { name }
        private val chat = cls(if (profile == VoicePanelHostProfile.WX_8078) "gk5.d" else "wk5.d")
        private val message = cls(if (profile == VoicePanelHostProfile.WX_8078) "com.tencent.mm.storage.e9" else "com.tencent.mm.storage.f9")
        private val dataTag = cls("com.tencent.mm.ui.chatting.viewitems.${if (profile == VoicePanelHostProfile.WX_8078) "ps" else "ws"}")
        private val quote = cls("com.tencent.mm.plugin.msgquote.model.MsgQuoteItem")
        private val viewItems = "com.tencent.mm.ui.chatting.viewitems."
        val activity = requireNotNull(KavaReflector.findDeclaredMethod(chat, "g"))
        private fun entry(owner: Class<*>, name: String, result: Class<*>, chatIndex: Int,
                          messageIndex: Int, vararg types: Class<*>): Entry {
            val method = requireNotNull(KavaReflector.findMethod(owner, name, *types)) { "${owner.name}.$name" }
            require(Modifier.isStatic(method.modifiers) && !Modifier.isAbstract(method.modifiers) &&
                method.returnType == result && method.declaringClass == owner) { method.toGenericString() }
            return Entry(method, chatIndex, messageIndex)
        }
        val entries = if (profile == VoicePanelHostProfile.WX_8078) {
            val voice = cls(viewItems + "nq")
            val bubbleTypes = arrayOf(View::class.java, chat, message, dataTag, quote)
            listOf(
                entry(cls(viewItems + "bq"), "g0", java.lang.Boolean.TYPE, 1, 2, *bubbleTypes),
                entry(cls(viewItems + "iq"), "g0", java.lang.Boolean.TYPE, 1, 2, *bubbleTypes),
                entry(voice, "b", Void.TYPE, 2, 3, View::class.java, cls(viewItems + "mq"), chat, message),
                entry(voice, "e", Void.TYPE, 1, 2, Integer.TYPE, chat, message),
                entry(voice, "q", Void.TYPE, 1, 2, Integer.TYPE, chat, message)
            )
        } else {
            val bubbleTypes = arrayOf(View::class.java, chat, message, dataTag, quote)
            val gq = cls(viewItems + "gq")
            val nq = cls(viewItems + "nq")
            val sq = cls(viewItems + "sq")
            listOf(
                entry(nq, "g0", java.lang.Boolean.TYPE, 1, 2, *bubbleTypes),
                entry(gq, "g0", java.lang.Boolean.TYPE, 1, 2, *bubbleTypes),
                entry(sq, "e", Void.TYPE, 1, 2, Integer.TYPE, chat, message),
                entry(sq, "s", Void.TYPE, 1, 2, Integer.TYPE, chat, message)
            )
        }
        init {
            require(activity.declaringClass == chat && activity.parameterCount == 0 &&
                !Modifier.isStatic(activity.modifiers) && !Modifier.isAbstract(activity.modifiers) &&
                activity.returnType == Activity::class.java) { "语音 Activity getter ABI 变化: ${activity.toGenericString()}" }
        }
    }
    private val hooks = LinkedHashMap<Method, XC_MethodHook.Unhook>()
    private var bridge: Bridge? = null
    @Volatile private var closed = false
    private var versionReported = false

    @Synchronized fun install(): Boolean {
        if (closed) return false
        if (hooks.isNotEmpty() && bridge?.entries?.size == hooks.size) return true
        return try {
            val host = context.hostContext()
            val info = host.packageManager.getPackageInfo(host.packageName, 0)
            @Suppress("DEPRECATION")
            val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            val profile = VoicePanelHostProfile.from(info.versionName.orEmpty(), versionCode)
            if (profile == null) {
                if (!versionReported) {
                    versionReported = true
                    logger("原生语音入口版本未核验: ${info.versionName}/$versionCode", null)
                }
                return false
            }
            val b = bridge ?: Bridge(context.hostClassLoader(), profile).also { bridge = it }
            val identity = VoicePanelActivityIdentity(host, profile == VoicePanelHostProfile.WX_8080)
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
                                if (!identity.allows(activity)) return
                                if (intercept(activity, message)) {
                                     // g0 acknowledges a handled click; void entries skip the whole branch.
                                     // 8.0.80 consumes both g0 dispatches and the permission-granted sq.s path.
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
            logger("解析已核验版本的原生语音入口失败", error)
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
}
