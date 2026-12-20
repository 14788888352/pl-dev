package t.mma.hooks.api.message

import android.app.Activity
import android.content.Context
import android.view.ContextMenu
import android.view.Menu
import android.view.MenuItem
import android.view.View
import de.robv.android.xposed.XC_MethodHook
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicReference
import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import t.mma.utils.KavaReflector

/** A new whole-bubble action. The native action (185), selection menu and reply flow stay intact. */
internal class WeChatAskXiaoweiApi(
    private val context: FeatureContext,
    private val active: () -> Boolean,
    private val onEdit: (Activity, String, (String) -> Boolean) -> Unit,
    private val onUnavailable: () -> Unit
) {
    private companion object {
        const val ITEM_ID = 0x48435857
        const val NATIVE_ITEM_ID = 185
        const val ITEMS = "com.tencent.mm.ui.chatting.viewitems."
    }

    // The two builds use different message IDs and service methods even though the menu looks identical.
    private class Bridge(private val loader: ClassLoader, wx80: Boolean) {
        private fun cls(name: String) = requireNotNull(KavaReflector.loadClass(name, loader)) { name }
        private fun method(owner: Class<*>, name: String, result: Class<*>, vararg args: Class<*>,
                           static: Boolean = false): Method {
            val m = requireNotNull(KavaReflector.findMethodRecursive(owner, name, *args)) { "${owner.name}.$name" }
            require(m.returnType == result && Modifier.isStatic(m.modifiers) == static && !Modifier.isAbstract(m.modifiers))
            return m
        }

        private val owner = cls(ITEMS + "o0")
        private val menu = cls(if (wx80) "ak5.h4" else "kj5.i4")
        private val chat = cls(if (wx80) "wk5.d" else "gk5.d")
        private val message = cls("com.tencent.mm.storage." + if (wx80) "f9" else "e9")
        private val safety = cls(if (wx80) "w41.oa" else "b41.ma")
        private val service = cls(if (wx80) "uy.e3" else "oy.u1")
        private val registry = if (wx80) "fi5" else "ph5"
        val contract = cls(if (wx80) "uy.l8" else "oy.w5")
        val tag = cls(ITEMS + if (wx80) "ws" else "ps")
        val icon = if (wx80) 0x7f110c84 else 0x7f110ca1
        val create = method(owner, "a", Void.TYPE, menu, View::class.java, ContextMenu.ContextMenuInfo::class.java)
        val select = method(cls(ITEMS + "r0"), "onMMMenuItemSelected", Void.TYPE, MenuItem::class.java, Integer.TYPE)
        val add = method(menu, "c", MenuItem::class.java, Integer.TYPE, Integer.TYPE, Integer.TYPE,
            CharSequence::class.java, Integer.TYPE)
        val chatField = requireNotNull(KavaReflector.findDeclaredField(owner, "a"))
        val read = method(tag, "c", message)
        val activity = method(chat, "g", Activity::class.java)
        val talker = method(chat, "x", String::class.java)
        val nickname = method(chat, "w", String::class.java)
        val group = method(chat, "E", Boolean::class.java)
        val hasSender = method(chat, "D", Boolean::class.java)
        val isText = method(message, "Z2", Boolean::class.java)
        val restricted = listOf("z", "y").map { method(safety, it, Boolean::class.java, message, static = true) }
        val type = method(message, "getType", Integer.TYPE)
        val localId = method(message, "getMsgId", java.lang.Long.TYPE)
        val nativeId = if (wx80) method(message, "G0", java.lang.Long.TYPE) else localId
        val messageTalker = method(message, if (wx80) "O0" else "N0", String::class.java)
        val outgoing = method(message, if (wx80) "A0" else "z0", Integer.TYPE)
        val content = method(message, "j", String::class.java)
        val stripSender = method(cls(if (wx80) "w41.ba" else "b41.aa"), if (wx80) "w" else "v",
            String::class.java, String::class.java, static = true)
        val lookup = method(cls("$registry.n0"), "c", cls("$registry.m"), Class::class.java, static = true)
        val allowed = method(service, if (wx80) "Lj" else "b", Boolean::class.java, String::class.java)
        val open = method(service, if (wx80) "Xj" else "h", Void.TYPE, Context::class.java, String::class.java,
            String::class.java, Integer.TYPE, java.lang.Long.TYPE, String::class.java)

        init {
            require(chatField.type == chat && !Modifier.isStatic(chatField.modifiers))
            require(ContextMenu::class.java.isAssignableFrom(menu) && contract.isAssignableFrom(service))
        }
    }

    private data class Source(val account: String, val talker: String, val group: Boolean,
                              val localId: Long, val nativeId: Long)

    // Do not retain an Activity, message body or the host's recycled list row in the menu hook.
    private class Binding(val source: Source, item: MenuItem, activity: Activity, chat: Any, view: View) {
        val item = WeakReference(item)
        val activity = WeakReference(activity)
        val chat = WeakReference(chat)
        val view = WeakReference(view)
        val tag = WeakReference(view.tag)
    }

    private val pending = AtomicReference<Binding?>()
    private lateinit var bridge: Bridge

    fun install(): AutoCloseable? {
        val version = WeChatApis.version()?.current() ?: return null
        val wx80 = when {
            version.packageName != "com.tencent.mm" -> return AutoCloseable { }
            version.versionName == "8.0.80" && version.versionCode == 3220L -> true
            version.versionName == "8.0.78" && version.versionCode == 3180L -> false
            else -> return AutoCloseable { }
        }
        val hooks = mutableListOf<XC_MethodHook.Unhook>()
        val release = AutoCloseable {
            pending.set(null)
            hooks.asReversed().forEach { handle ->
                runCatching { HookRegistry.get().unhook(handle) }.onFailure { log("释放菜单失败", it) }
            }
        }
        try {
            bridge = Bridge(context.hostClassLoader(), wx80)
            if (bridge.create !in SingleMessageMenuLocator.menuCreateMethods(context, ::log) ||
                bridge.select !in SingleMessageMenuLocator.menuClickMethods(context, ::log)) return null
            if (!active()) return release
            hooks += HookRegistry.get().hook(bridge.select, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable()) return
                    val item = param.args.getOrNull(0) as? MenuItem ?: return
                    val binding = pending.get() ?: return
                    if (binding.item.get() !== item) return
                    // Let WeChat clear text selection and dismiss the menu before showing the editor.
                    val decor = binding.activity.get()?.window?.decorView ?: return
                    if (!decor.isAttachedToWindow) return
                    decor.postOnAnimation {
                        if (!pending.compareAndSet(binding, null)) return@postOnAnimation
                        try {
                            if (active() && !edit(binding)) onUnavailable()
                        } catch (error: Throwable) {
                            log("打开问题失败", error)
                            onUnavailable()
                        }
                    }
                }
            })
            hooks += HookRegistry.get().hook(bridge.create, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable()) return
                    try {
                        val menu = param.args.getOrNull(0) as? Menu ?: return
                        val row = param.args.getOrNull(1) as? View ?: return
                        if (active()) addItem(menu, row, param.thisObject)
                    } catch (error: Throwable) { log("创建菜单失败", error) }
                }
            })
            return release
        } catch (error: Throwable) {
            release.close()
            log("安装菜单失败", error)
            return null
        }
    }

    private fun addItem(menu: Menu, row: View, owner: Any) {
        val native = menu.findItem(NATIVE_ITEM_ID) ?: return
        if (!native.isVisible || !native.isEnabled || menu.findItem(ITEM_ID) != null) return
        val chat = KavaReflector.readField(bridge.chatField, owner) ?: return
        val activity = bridge.activity.call(chat) as? Activity ?: return
        val message = readMessage(row) ?: return
        val source = source(activity, chat, message) ?: return
        val item = bridge.add.call(menu, native.groupId, ITEM_ID, 0, "问小微＋", bridge.icon) as? MenuItem ?: return
        if (item.itemId == ITEM_ID) pending.set(Binding(source, item, activity, chat, row))
    }

    private fun readMessage(row: View): Any? {
        val tag = row.tag?.takeIf { bridge.tag.isInstance(it) } ?: return null
        return bridge.read.call(tag)
    }

    private fun source(activity: Activity, chat: Any, message: Any): Source? {
        if (activity.isFinishing || activity.isDestroyed || activity !== WeChatApis.currentActivity()?.currentActivity() ||
            activity !== bridge.activity.call(chat) || bridge.isText.call(message) != true) return null
        val talker = (bridge.talker.call(chat) as? String)?.takeIf { it.isNotBlank() } ?: return null
        if (bridge.messageTalker.call(message) != talker) return null
        val current = WeChatApis.chatPage()?.currentTalker().orEmpty()
        if (current.isNotEmpty() && current != talker) return null
        val localId = bridge.localId.call(message) as Long
        val nativeId = bridge.nativeId.call(message) as Long
        if (localId <= 0L || nativeId == 0L) return null
        val account = WeChatApis.account()?.getSelfProfileField(WeChatAccountApi.FIELD_WXID).orEmpty().trim()
        if (account.isEmpty()) return null
        return Source(account, talker, bridge.group.call(chat) == true, localId, nativeId)
    }

    private fun currentMessage(binding: Binding, activity: Activity, chat: Any): Any? {
        val row = binding.view.get() ?: return null
        if (!row.isAttachedToWindow || row.tag !== binding.tag.get()) return null
        val message = readMessage(row) ?: return null
        if (source(activity, chat, message) != binding.source || bridge.restricted.any { it.call(null, message) != false }) return null
        return message
    }

    private fun edit(binding: Binding): Boolean {
        val activity = binding.activity.get() ?: return false
        val chat = binding.chat.get() ?: return false
        val message = currentMessage(binding, activity, chat) ?: return false
        var text = bridge.content.call(message) as? String ?: return false
        if (bridge.hasSender.call(chat) == true && bridge.outgoing.call(message) == 0) {
            text = bridge.stripSender.call(null, text) as? String ?: return false
        }
        // Only the visible title of a quoted bubble belongs in the draft, never its XML or quoted history.
        val type = bridge.type.call(message) as Int
        if (type == 0x42000031 || (text.trimStart().startsWith('<') && "<refermsg>" in text)) {
            text = WeChatMessage(0, 0, type, 0, 0, 0, "", text, "", "", "", 0).quoteTitle().orEmpty()
        }
        onEdit(activity, text) { input -> submit(binding, input) }
        return true
    }

    private fun submit(binding: Binding, input: String): Boolean {
        if (!active() || input.isBlank()) return false
        val activity = binding.activity.get() ?: return false
        val chat = binding.chat.get() ?: return false
        currentMessage(binding, activity, chat) ?: return false
        val target = binding.source
        val service = bridge.lookup.call(null, bridge.contract) ?: return false
        if (!bridge.open.declaringClass.isInstance(service) || bridge.allowed.call(service, target.talker) != true) return false
        // Native group parsing treats the first ':\n' within 64 characters as a sender prefix.
        // A freshly typed multiline question has no such prefix. Preserve the entire first line.
        val content = if (target.group && input.indexOf(":\n") in 0..63) input.replace(":\n", "：\n") else input
        val nickname = bridge.nickname.call(chat) as? String
        if (!active()) return false
        bridge.open.call(service, activity, target.talker, nickname, if (target.group) 1 else 0, target.nativeId, content)
        return true // The host's void entry does not acknowledge an answer or an image.
    }

    private fun Method.call(receiver: Any?, vararg args: Any?) = KavaReflector.invokeOrThrow(this, receiver, *args)

    private fun log(stage: String, error: Throwable?) {
        HLog.e("[Hchat:AskXiaowei] $stage ${error?.javaClass?.simpleName.orEmpty()}", null)
    }
}
