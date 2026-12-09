package t.mma.hooks.items.voicepreview

import android.view.View
import android.view.ViewGroup
import android.os.Handler
import android.os.Looper
import de.robv.android.xposed.XC_MethodHook
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap

/** Reuses SwipeQuote's verified adapter binding; never replaces a host click listener. */
internal class VoicePanelMessageClicks(
    private val context: FeatureContext,
    private val enabled: () -> Boolean,
    private val intercept: (View, Any) -> Boolean,
    private val logger: (String, Throwable?) -> Unit
) : AutoCloseable {
    private data class Binding(val msgId: Long, val listener: WeakReference<Any>)
    private val bindings = WeakHashMap<View, Binding>()
    private val hooks = LinkedHashMap<Method, XC_MethodHook.Unhook>()
    private val prefs = DexMethodCache.prefs(context.hostContext(), "Hchat_voice_panel_method_cache")
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false

    @Synchronized fun install(): Boolean {
        if (closed) return true
        val method = locateBindMethod() ?: return false
        if (hooks.containsKey(method)) {
            scanCurrentDecor()
            return true
        }
        val installed = hook(method, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (closed || param.hasThrowable()) return
                val holder = param.args?.firstOrNull() ?: return
                val root = rootView(holder) ?: return
                // Recycling removes every previous click binding before inspecting the new row.
                clearTree(root)
                if (!enabled()) return
                bindTree(root, false)
            }
        })
        if (installed) scanCurrentDecor()
        return installed
    }

    fun scanCurrentDecor() {
        main.post {
            if (!closed && enabled()) runCatching {
                val activity = t.mma.hooks.api.core.WeChatApis.currentActivity()?.currentActivity()
                val decor = activity?.window?.decorView ?: return@runCatching
                clearTree(decor)
                bindTree(decor, false)
            }.onFailure { logger("语音面板现有消息绑定扫描失败", it) }
        }
    }

    private fun bindTree(view: View, insideBubble: Boolean) {
        val resourceName = if (view.id != View.NO_ID) runCatching {
            view.resources.getResourceEntryName(view.id)
        }.getOrDefault("") else ""
        // These bubble ids already belong to MessageBubbleFeature; avatars/row listeners stay native.
        val bubble = insideBubble || resourceName in BUBBLE_IDS
        if (bubble) {
            val message = VoicePanelNativeMessages.resolve(view.tag)
            if (message != null && VoicePanelNativeMessages.isVoice(message)) {
                val listener = clickListener(view)
                val method = listener?.javaClass?.let { type ->
                    KavaReflector.declaredMethods(type).singleOrNull {
                        it.name == "onClick" && it.returnType == Void.TYPE &&
                            it.parameterTypes.contentEquals(arrayOf(View::class.java)) &&
                            !Modifier.isAbstract(it.modifiers) && !Modifier.isStatic(it.modifiers)
                    }
                }
                // Only the concrete listener class discovered on this native voice bubble is hooked.
                if (listener != null && method != null &&
                    method.declaringClass.name.startsWith("com.tencent.mm.") && hookClick(method)
                ) {
                    synchronized(bindings) {
                        bindings[view] = Binding(VoicePanelNativeMessages.id(message), WeakReference(listener))
                    }
                }
            }
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) bindTree(view.getChildAt(i), bubble)
    }

    @Synchronized private fun hookClick(method: Method): Boolean {
        if (closed) return false
        if (hooks.containsKey(method)) return true
        return hook(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (closed || !enabled()) return
                val view = param.args?.firstOrNull() as? View ?: return
                val binding = synchronized(bindings) { bindings[view] } ?: return
                if (binding.listener.get() !== param.thisObject || clickListener(view) !== param.thisObject) return
                // Read the current tag again; a recycled row may no longer contain a voice message.
                val current = VoicePanelNativeMessages.resolve(view.tag) ?: return
                if (!VoicePanelNativeMessages.isVoice(current) || VoicePanelNativeMessages.id(current) != binding.msgId) return
                if (intercept(view, current)) param.result = null
            }
        })
    }

    private fun hook(method: Method, callback: XC_MethodHook): Boolean {
        if (closed) return false
        return runCatching {
            hooks[method] = HookRegistry.get().hook(KavaReflector.accessible(method) ?: method, callback)
            true
        }.getOrElse { logger("语音点击 Hook 安装失败", it); false }
    }

    private fun clearTree(view: View) {
        synchronized(bindings) { bindings.remove(view) }
        if (view is ViewGroup) for (i in 0 until view.childCount) clearTree(view.getChildAt(i))
    }

    private fun clickListener(view: View): Any? = KavaReflector.readField(view, "mListenerInfo")
        ?.let { KavaReflector.readField(it, "mOnClickListener") }

    private fun rootView(holder: Any): View? {
        (KavaReflector.readField(holder, "itemView") as? View)?.let { return it }
        var type: Class<*>? = holder.javaClass
        while (type != null && type != Any::class.java) {
            KavaReflector.declaredFields(type).firstOrNull {
                it.name == "itemView" || it.type == View::class.java
            }?.let { field -> (KavaReflector.readField(field, holder) as? View)?.let { return it } }
            type = type.superclass
        }
        return null
    }

    private fun locateBindMethod(): Method? = DexInstallScheduler.queryDexKit {
        val key = DexMethodCache.runtimeKey(context.hostContext(), context.hostClassLoader())
        DexMethodCache.load(prefs, key, context.hostClassLoader(), "adapter_bind")
            ?.takeIf(::isBindMethod)?.let { return@queryDexKit it }
        fun search(vararg anchors: String): List<Method> = context.dexKitManager().withCurrentBridge { bridge ->
            bridge.findMethod(org.luckypray.dexkit.query.FindMethod().apply {
                matcher(org.luckypray.dexkit.query.matchers.MethodMatcher().apply { usingStrings(anchors.toList()) })
            }).mapNotNull { data -> runCatching { data.getMethodInstance(context.hostClassLoader()) }.getOrNull() }
        }.orEmpty()
        val found = runCatching {
            search("MicroMsg.ChattingDataAdapterV3", "_onBindViewHolder[", "msgInfo")
                .ifEmpty { search("MicroMsg.ChattingDataAdapterV3", "holder", "itemView") }
                .firstOrNull(::isBindMethod)
        }.onFailure { logger("语音点击定位聊天绑定失败", it) }.getOrNull()
        if (found != null) DexMethodCache.save(prefs, key, "adapter_bind", found)
        found
    }

    private fun isBindMethod(method: Method): Boolean {
        val args = method.parameterTypes
        if (args.size != 2 || args[1] != Integer.TYPE || Modifier.isAbstract(method.modifiers)) return false
        var type: Class<*>? = args[0]
        while (type != null && type != Any::class.java) {
            if (KavaReflector.declaredFields(type).any { View::class.java.isAssignableFrom(it.type) }) return true
            type = type.superclass
        }
        return false
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        hooks.values.toList().asReversed().forEach { runCatching { HookRegistry.get().unhook(it) } }
        hooks.clear()
        synchronized(bindings) { bindings.clear() }
    }

    private companion object {
        val BUBBLE_IDS = setOf("bkg", "brp", "brl", "bro", "bs0", "bs2")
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
        if (depth > 5 || !visited.add(source)) return null
        if (source is View) return resolve(source.tag, visited, depth + 1)
        if (source.javaClass.name.startsWith("com.tencent.mm.storage.") && id(source) > 0L) return source
        val name = source.javaClass.name
        if (name.startsWith("java.") || name.startsWith("android.") || name.startsWith("kotlin.")) return null
        var type: Class<*>? = source.javaClass
        while (type != null && type != Any::class.java) {
            for (field in KavaReflector.declaredFields(type)) {
                if (KavaReflector.isStatic(field) || field.type.isPrimitive || field.type == String::class.java) continue
                resolve(KavaReflector.readField(field, source), visited, depth + 1)?.let { return it }
            }
            type = type.superclass
        }
        return null
    }
}
