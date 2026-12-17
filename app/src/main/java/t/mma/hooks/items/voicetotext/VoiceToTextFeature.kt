package t.mma.hooks.items.voicetotext

import android.os.Handler
import android.os.Looper
import android.os.Build
import android.view.View
import android.net.ConnectivityManager
import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import t.mma.event.Events
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.core.PreferenceRuntimeOwner
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier

class VoiceToTextFeature : BaseFeature() {
    override fun featureId() = ID
    override fun name() = "语音转文字"
    // Install the cheap setting observer even when the user toggle is off.
    override fun isEnabled(context: FeatureContext) = true
    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(object : SimpleFeatureSettingsProvider(
            ID, "语音转文字", "聊天中收到的语音自动显示文字", FeatureSettingsProvider.CATEGORY_PRACTICAL, true
        ) {})
    }
    override fun onFeatureInstall(context: FeatureContext) {
        if (context.loadPackageParam().processName != context.loadPackageParam().packageName) return
        val prefs = HchatStorage.preferences(context.hostContext(), PREFS)
        val current = java.util.concurrent.atomic.AtomicReference<VoiceToTextRuntime?>()
        val owner = PreferenceRuntimeOwner(prefs, setOf(ENABLE),
            enabled = { prefs.getBoolean(ENABLE, false) },
            create = { resources ->
                val next = VoiceToTextRuntime(context)
                current.set(next)
                resources.register { try { next.destroy() } finally { current.compareAndSet(next, null) } }
                next.schedule()
            }, onError = { logError("语音转文字启停失败", it) })
        trackResource { owner.close() }
        owner.start()
        subscribe(Events.DexReady::class.java) { owner.refresh(); current.get()?.schedule() }
    }
    companion object {
        const val ID = "voice_to_text"
        const val PREFS = "Hchat_voice_to_text_config"
        const val ENABLE = "enable"
    }
}

private enum class VoiceToTextHostProfile(
    val versionName: String,
    val versionCode: Long,
    val rowClassName: String,
    val chatClassName: String,
    val wrapperClassName: String,
    val wrapperDataClassName: String,
    val nativeClassName: String,
    val baseClassName: String,
    val componentClassName: String,
    val componentApiClassName: String,
    val convertedOwnerClassName: String,
    val convertedMethodName: String,
    val convertedTakesChat: Boolean,
    val downloadedOwnerClassName: String,
    val downloadedMethodName: String,
    val sendMethodName: String?,
    val sendFieldName: String?
) {
    WX_8078(
        versionName = "8.0.78",
        versionCode = 3180L,
        rowClassName = "com.tencent.mm.ui.chatting.viewitems.bq",
        chatClassName = "gk5.d",
        wrapperClassName = "am5.d",
        wrapperDataClassName = "hn5.a",
        nativeClassName = "com.tencent.mm.storage.e9",
        baseClassName = "im.c8",
        componentClassName = "com.tencent.mm.ui.chatting.component.vo",
        componentApiClassName = "ak5.l2",
        convertedOwnerClassName = "com.tencent.mm.storage.e9",
        convertedMethodName = "Z1",
        convertedTakesChat = false,
        downloadedOwnerClassName = "com.tencent.mm.ui.chatting.viewitems.nq",
        downloadedMethodName = "o",
        sendMethodName = "z0",
        sendFieldName = null
    ),
    WX_8080(
        versionName = "8.0.80",
        versionCode = 3220L,
        rowClassName = "com.tencent.mm.ui.chatting.viewitems.gq",
        chatClassName = "wk5.d",
        wrapperClassName = "qm5.d",
        wrapperDataClassName = "xn5.a",
        nativeClassName = "com.tencent.mm.storage.f9",
        baseClassName = "lm.d8",
        componentClassName = "com.tencent.mm.ui.chatting.component.gp",
        componentApiClassName = "qk5.n2",
        convertedOwnerClassName = "com.tencent.mm.ui.chatting.viewitems.sq",
        convertedMethodName = "a",
        convertedTakesChat = true,
        downloadedOwnerClassName = "com.tencent.mm.ui.chatting.viewitems.sq",
        downloadedMethodName = "p",
        sendMethodName = null,
        sendFieldName = "field_isSend"
    );

    companion object {
        fun from(versionName: String, versionCode: Long): VoiceToTextHostProfile? =
            entries.firstOrNull { it.versionName == versionName && it.versionCode == versionCode }
    }
}

/** Verified 8.0.78/3180 and 8.0.80/3220 incoming voice rows -> native TransformComponent queues. */
private class VoiceToTextRuntime(private val context: FeatureContext) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var unhook: XC_MethodHook.Unhook? = null
    private val gate = VoiceToTextGate()
    private data class Candidate(val root: WeakReference<View>, val chat: Any, val message: Any, val id: Long)
    private val queue = java.util.ArrayDeque<Candidate>()
    private val boundIds = java.util.WeakHashMap<View, Long>()
    private var draining = false
    private var bridge: Bridge? = null
    private val installation = DexInstallScheduler.installation(VoiceToTextFeature.ID, "语音转文字")
    fun schedule() {
        if (!closed) installation.schedule { install() }
    }
    private class Bridge(private val loader: ClassLoader, val profile: VoiceToTextHostProfile) {
        private fun cls(name: String) = requireNotNull(KavaReflector.loadClass(name, loader)) { name }
        val row = cls(profile.rowClassName)
        val holder = cls("com.tencent.mm.ui.chatting.viewitems.h0")
        val chat = cls(profile.chatClassName)
        val wrapper = cls(profile.wrapperClassName)
        val native = cls(profile.nativeClassName)
        val base = cls(profile.baseClassName)
        val component = cls(profile.componentClassName)
        val binding = requireNotNull(KavaReflector.findMethod(row, "n", holder, chat, wrapper, String::class.java))
        val wrapperData = KavaReflector.findField(wrapper, "d")
        val wrappedMessage = KavaReflector.findField(cls(profile.wrapperDataClassName), "b")
        val root = KavaReflector.findField(holder, "convertView")
        val msgId = KavaReflector.findMethod(base, "getMsgId")
        val direction = KavaReflector.findMethod(row, "O")
        val send = profile.sendMethodName?.let { KavaReflector.findMethod(base, it) }
        val sendField = profile.sendFieldName?.let { KavaReflector.findField(base, it) }
        val converted = KavaReflector.findMethod(
            cls(profile.convertedOwnerClassName), profile.convertedMethodName,
            *if (profile.convertedTakesChat) arrayOf(native, chat) else emptyArray()
        )
        val downloaded = KavaReflector.findMethod(
            cls(profile.downloadedOwnerClassName), profile.downloadedMethodName, native
        )
        val manager = KavaReflector.findField(chat, "c")
        val getComponent = KavaReflector.findMethod(cls("com.tencent.mm.ui.chatting.manager.c"), "a", Class::class.java)
        val api = cls(profile.componentApiClassName)
        val queued = KavaReflector.findMethod(component, "y0", java.lang.Long.TYPE)
        val convert = KavaReflector.findMethod(component, if (profile == VoiceToTextHostProfile.WX_8078) "b" else "w0", native, java.lang.Boolean.TYPE,
            Integer.TYPE, Integer.TYPE, Integer.TYPE)
        init {
            require(wrapperData != null && wrappedMessage != null && root != null && msgId != null &&
                direction != null && converted != null && downloaded != null && manager != null &&
                getComponent != null && queued != null && convert != null &&
                ((send != null) xor (sendField != null))) { "${profile.versionName} voice bridge member missing" }
            require(binding.returnType == Void.TYPE && !Modifier.isStatic(binding.modifiers)) {
                "${profile.versionName} voice binding ABI changed: ${binding.toGenericString()}"
            }
            require(wrapperData.type == cls(profile.wrapperDataClassName) &&
                wrappedMessage.type == native && root.type == View::class.java) {
                "${profile.versionName} voice wrapper/holder field ABI changed"
            }
            require(direction.returnType == java.lang.Boolean.TYPE && !Modifier.isStatic(direction.modifiers)) {
                "${profile.versionName} voice direction ABI changed: ${direction.toGenericString()}"
            }
            require(msgId.returnType == java.lang.Long.TYPE && !Modifier.isStatic(msgId.modifiers)) {
                "${profile.versionName} voice message ID ABI changed: ${msgId.toGenericString()}"
            }
            if (send != null) {
                require(send.returnType == Integer.TYPE && !Modifier.isStatic(send.modifiers)) {
                    "${profile.versionName} voice send ABI changed: ${send.toGenericString()}"
                }
            }
            if (sendField != null) {
                require(sendField.type == Integer.TYPE && !Modifier.isStatic(sendField.modifiers)) {
                    "${profile.versionName} voice send field ABI changed"
                }
            }
            require(converted.returnType == java.lang.Boolean.TYPE &&
                Modifier.isStatic(converted.modifiers) == profile.convertedTakesChat &&
                downloaded.returnType == java.lang.Boolean.TYPE && Modifier.isStatic(downloaded.modifiers) &&
                queued.returnType == java.lang.Boolean.TYPE && !Modifier.isStatic(queued.modifiers) &&
                convert.returnType == Void.TYPE && !Modifier.isStatic(convert.modifiers)) {
                "${profile.versionName} voice transform ABI changed"
            }
        }

        fun isOutgoing(message: Any): Boolean =
            if (send != null) {
                (KavaReflector.invoke(send, message) as? Number)?.toInt() != 0
            } else {
                (KavaReflector.readField(sendField, message) as? Number)?.toInt() != 0
            }

        fun isConverted(message: Any, chat: Any): Boolean =
            if (profile.convertedTakesChat) {
                KavaReflector.invoke(converted, null, message, chat) == true
            } else {
                KavaReflector.invoke(converted, message) == true
            }

        fun isDownloaded(message: Any): Boolean = KavaReflector.invoke(downloaded, null, message) == true
    }
    @Synchronized private fun install(): Boolean {
        if (closed || unhook != null) return true
        return try {
            val info = context.hostContext().packageManager.getPackageInfo("com.tencent.mm", 0)
            @Suppress("DEPRECATION")
            val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            val profile = VoiceToTextHostProfile.from(info.versionName.orEmpty(), versionCode) ?: return false
            val b = bridge ?: Bridge(context.hostClassLoader(), profile).also { bridge = it }
            unhook = HookRegistry.get().hook(b.binding, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (closed || Looper.myLooper() != Looper.getMainLooper() || param.hasThrowable()) return
                    try {
                        if (KavaReflector.invoke(b.direction, param.thisObject) as? Boolean != false) return
                        val root = KavaReflector.readField(b.root, param.args[0]) as? View ?: return
                        val data = KavaReflector.readField(b.wrapperData, param.args[2]) ?: return
                        val msg = KavaReflector.readField(b.wrappedMessage, data) ?: return
                        val id = (KavaReflector.invoke(b.msgId, msg) as? Number)?.toLong() ?: return
                        boundIds[root] = id
                        val chat = param.args[1] ?: return
                        if (b.isOutgoing(msg) || b.isConverted(msg, chat) || !gate.offer(id)) return
                        queue.addLast(Candidate(WeakReference(root), chat, msg, id))
                        if (!draining) { draining = true; main.postDelayed(drain, 350) }
                    } catch (error: Throwable) { report(error) }
                }
            })
            unhook != null
        } catch (error: Throwable) { report(error); false }
    }
    private val drain = object : Runnable {
        override fun run() {
            val item = queue.pollFirst()
            if (closed || item == null) { clear(); return }
            try {
                val b = bridge ?: return
                val root = item.root.get()
                val online = (context.hostContext().getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
                    ?.activeNetworkInfo?.isConnected == true
                if (root == null || !root.isAttachedToWindow || !root.isShown || !root.hasWindowFocus() ||
                    boundIds[root] != item.id || !online) { gate.release(item.id); return }
                if (b.isConverted(item.message, item.chat)) return
                if (!b.isDownloaded(item.message)) { gate.release(item.id); return }
                val manager = KavaReflector.readField(b.manager, item.chat) ?: run { gate.release(item.id); return }
                val component = KavaReflector.invoke(b.getComponent, manager, b.api) ?: run { gate.release(item.id); return }
                if (KavaReflector.invoke(b.queued, component, item.id) == true) return
                // Same native request arguments as the long-press conversion path.
                KavaReflector.invokeOrThrow(b.convert, component, item.message, true, 0, 0, 0)
            } catch (error: Throwable) { report(error) }
            finally {
                gate.finish(item.id)
                if (!closed && queue.isNotEmpty()) main.postDelayed(this, 500)
                else draining = false
            }
        }
    }
    private var reported = false
    private fun report(error: Throwable) {
        if (!reported) { reported = true; t.mma.utils.HLog.e("[Hchat:语音转文字] 自动转换失败", error) }
    }
    private fun clear() { main.removeCallbacks(drain); queue.clear(); gate.clearPending(); draining = false }
    @Synchronized fun destroy() {
        if (closed) return
        closed = true
        installation.close()
        try { HookRegistry.get().unhook(unhook) }
        finally {
            unhook = null
            // Queue and row bindings belong to the main thread and this runtime only.
            main.removeCallbacksAndMessages(null)
            val cleanup = Runnable { clear(); boundIds.clear(); gate.clear() }
            if (Looper.myLooper() == Looper.getMainLooper()) cleanup.run() else main.post(cleanup)
            bridge = null
        }
    }
}
