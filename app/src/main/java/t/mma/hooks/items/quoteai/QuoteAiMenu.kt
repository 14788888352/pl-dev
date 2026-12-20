package t.mma.hooks.items.quoteai

import android.app.Activity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.message.SingleMessageMenuLocator
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.OwnedExecutor
import t.mma.hooks.core.OwnedHandler
import t.mma.hooks.core.OwnedHooks
import t.mma.utils.HLog
import t.mma.utils.KavaReflector

/** A whole-bubble action. The menu binds the row; only the verified store record leaves this class. */
internal class QuoteAiMenu(
    private val context: FeatureContext,
    private val enabled: () -> Boolean,
    private val onAsk: (Activity, WeChatMessage) -> Unit
) : AutoCloseable {
    private companion object {
        const val ITEM_ID = 0x48435141
        const val TITLE = "问豆包"
        const val STORAGE = "com.tencent.mm.storage."
        fun failed(error: Throwable) = HLog.e("[Hchat:QuoteAi] 长按菜单操作失败：${error.javaClass.simpleName}")
    }

    private class Installation {
        val hooks = OwnedHooks(::failed)
        @Volatile var ready = false
    }

    private class Binding(item: MenuItem, activity: Activity, row: View, native: Any, val source: WeChatMessage) {
        val item = WeakReference(item)
        val activity = WeakReference(activity)
        val row = WeakReference(row)
        val tag = WeakReference(row.tag)
        val native = WeakReference(native)
        val clicked = AtomicBoolean()
    }

    private val pending = AtomicReference<Binding?>()
    private val worker = OwnedExecutor("Hchat-QuoteAiMenu", ::failed, 2)
    private val main = OwnedHandler(::failed)
    private var fields: RowFields? = null // Accessed only from row callbacks on main.
    @Volatile private var warmed: WeChatAccountApi? = null
    @Volatile private var installation: Installation? = null
    @Volatile private var closed = false

    fun install(): Boolean {
        val owner = synchronized(this) {
            if (closed || !enabled()) return false
            installation?.let { return it.ready }
            Installation().also { installation = it }
        }
        try {
            // DexInstallScheduler runs this off the UI thread. Prime the account cache here, never on a row.
            warmAccount()
            val log = { text: String, error: Throwable? -> HLog.e("[Hchat:QuoteAi] $text", error) }
            val create = SingleMessageMenuLocator.menuCreateMethods(context, log)
            val click = SingleMessageMenuLocator.menuClickMethods(context, log)
            if (create.isEmpty() || click.isEmpty()) return false
            val add = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (installation !== owner || !owner.ready) return
                    val previous = pending.getAndSet(null)
                    if (param.hasThrowable()) return
                    val menu = param.args?.getOrNull(0) as? Menu ?: return
                    val row = param.args?.getOrNull(1) as? View ?: return
                    runCatching {
                        // A reused menu must not keep the old action, even for an unsupported new row.
                        val old = previous?.item?.get()
                        if (old != null && menu.findItem(ITEM_ID) === old) menu.removeItem(ITEM_ID)
                        bind(menu, row)
                    }.onFailure(::failed)
                }
            }
            val select = object : XC_MethodHook() {
                // The aggregate hook restores the original item before dispatch. Let the host finish
                // clearing the selection/highlight; do not consume the callback or rewrite the position.
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (installation !== owner || !owner.ready) return
                    val item = param.args?.getOrNull(0) as? MenuItem ?: return
                    val binding = pending.get() ?: return
                    if (binding.item.get() !== item || !binding.clicked.compareAndSet(false, true)) return
                    if (param.hasThrowable()) {
                        pending.compareAndSet(binding, null)
                        return
                    }
                    runCatching { select(binding) }.onFailure(::failed)
                }
            }
            if (click.any { owner.hooks.hook(it, select) == null } ||
                create.any { owner.hooks.hook(it, add) == null }) return false
            synchronized(this) {
                if (closed || !enabled()) return false
                owner.ready = true
                return true
            }
        } catch (error: Throwable) {
            failed(error)
            return false
        } finally {
            if (!owner.ready) {
                owner.hooks.close()
                synchronized(this) { if (installation === owner) installation = null }
            }
        }
    }

    override fun close() {
        val owner = synchronized(this) {
            if (closed) return
            closed = true
            pending.set(null)
            installation.also { installation = null }
        }
        worker.close()
        main.close()
        owner?.hooks?.close()
    }

    private fun warmAccount() {
        val api = WeChatApis.account() ?: return
        if (!api.selfWxId().isNullOrBlank()) warmed = api
    }

    private fun cachedAccount(): String? {
        val api = WeChatApis.account() ?: return null
        if (warmed !== api) {
            worker.submit(::warmAccount)
            return null
        }
        return api.selfWxId()?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun bind(menu: Menu, row: View) {
        if (closed || !enabled() || menu.findItem(ITEM_ID) != null) return
        val activity = WeChatApis.currentActivity()?.currentActivity() ?: return
        val native = nativeMessage(row.tag) ?: return
        val source = snapshot(native, cachedAccount() ?: return) ?: return
        if (!matchesPage(activity, row, source) || !supported(source)) return
        val item = addItem(menu) ?: return
        if (item.itemId != ITEM_ID || menu.findItem(ITEM_ID) !== item) return
        synchronized(this) {
            if (!closed && enabled()) {
                pending.set(Binding(item, activity, row, native, source))
                return
            }
        }
        menu.removeItem(ITEM_ID)
    }

    private fun addItem(menu: Menu): MenuItem? {
        val group = if (menu.size() > 0) menu.getItem(0).groupId else 0
        val icon = android.R.drawable.ic_menu_help
        // WeChat's grid reads the icon passed at creation; its MenuItem.setIcon can be a no-op.
        val int = Integer.TYPE
        val add = KavaReflector.findMethodRecursive(menu.javaClass, "c", int, int, int, CharSequence::class.java, int)
        if (add != null && !KavaReflector.isStatic(add) && MenuItem::class.java.isAssignableFrom(add.returnType)) {
            val item = KavaReflector.invoke(add, menu, group, ITEM_ID, 0, TITLE, icon) as? MenuItem
            if (item != null || menu.findItem(ITEM_ID) != null) return item
        }
        return menu.add(group, ITEM_ID, 0, TITLE)?.also { item -> runCatching { item.setIcon(icon) }.onFailure(::failed) }
    }

    private fun matchesPage(activity: Activity, row: View, message: WeChatMessage): Boolean {
        val decor = activity.window?.decorView ?: return false
        return !activity.isFinishing && !activity.isDestroyed && decor.isAttachedToWindow &&
            decor.windowToken != null && row.isAttachedToWindow && row.rootView === decor.rootView &&
            message.talker.isNotBlank() && WeChatApis.chatPage()?.currentTalker() == message.talker
    }

    private fun active(binding: Binding): Boolean = !closed && pending.get() === binding && enabled()

    private fun validHost(binding: Binding, stored: WeChatMessage? = null): Activity? {
        if (!active(binding)) return null
        val activity = binding.activity.get() ?: return null
        val row = binding.row.get() ?: return null
        if (WeChatApis.currentActivity()?.currentActivity() !== activity || row.tag !== binding.tag.get() ||
            !matchesPage(activity, row, binding.source)) return null
        val native = nativeMessage(row.tag) ?: return null
        if (native !== binding.native.get()) return null
        val live = snapshot(native, cachedAccount() ?: return null) ?: return null
        if (!sameMessage(binding.source, live)) return null
        // If both sides filled in different image IDs since creation, matching the old snapshot alone is insufficient.
        if (stored != null && stored.isImage() && !sameMessage(live, stored)) return null
        return activity
    }

    private fun select(binding: Binding) {
        if (validHost(binding) == null) return
        val submitted = worker.submit {
            if (!active(binding)) return@submit
            val source = binding.source
            fun account() = WeChatApis.account()?.getSelfProfileField(WeChatAccountApi.FIELD_WXID)?.trim()
            val stored = runCatching {
                if (account() != source.selfWxId) return@submit
                val record = WeChatApis.message().store()?.getMessageById(source.msgId)
                if (!active(binding) || account() != source.selfWxId) return@submit
                if (record != null && (!sameMessage(source, record) || !supported(record))) return@submit
                record
            }.onFailure(::failed).getOrNull()
            main.post { finish(binding, stored) }
        }
        if (!submitted) finish(binding, null)
    }

    private fun finish(binding: Binding, stored: WeChatMessage?) {
        val activity = validHost(binding, stored) ?: return
        if (!pending.compareAndSet(binding, null)) return
        if (stored == null) Toast.makeText(activity, "原消息读取失败，请重试", Toast.LENGTH_SHORT).show()
        else onAsk(activity, stored)
    }

    private fun supported(message: WeChatMessage): Boolean {
        if (message.msgId <= 0 || message.createTime <= 0 || message.isSend !in 0..1) return false
        return when {
            message.isText() -> message.bodyContent().isNotBlank()
            message.isApp() && message.isQuote() -> {
                // Reject titles found only in a nested reference, not in the visible bubble.
                val outer = WeChatMessage.currentMessageXml(message.bodyContent())
                WeChatMessage.xmlTag(outer, "type").trim().let { it.isEmpty() || it == "57" } &&
                    WeChatMessage.xmlTag(outer, "title").isNotBlank() && !message.quoteTitle().isNullOrBlank()
            }
            message.isImage() -> message.msgSvrId > 0 || (message.isOutgoing() && message.imagePath.isNotBlank())
            message.isEmoji() -> QuoteAiEmojiSource.identity(message).isNotBlank()
            else -> false
        }
    }

    private fun sameMessage(expected: WeChatMessage, actual: WeChatMessage): Boolean {
        if (expected.msgId != actual.msgId || expected.createTime != actual.createTime || expected.isSend != actual.isSend ||
            expected.type != actual.type || expected.talker != actual.talker || expected.selfWxId != actual.selfWxId) return false
        if (!expected.isImage()) return expected.msgSvrId == actual.msgSvrId && expected.content == actual.content &&
            (!expected.isEmoji() || expected.imagePath == actual.imagePath)
        if (expected.msgSvrId > 0 && expected.msgSvrId != actual.msgSvrId) return false
        if (expected.msgSvrId <= 0 && expected.imagePath != actual.imagePath) return false
        // Image paths and CDN metadata may fill in while the menu is open. A known original must not change.
        if (expected.content == actual.content) return true
        val md5 = expected.getImageMsg()?.md5.orEmpty()
        return expected.sendTalker() == actual.sendTalker() &&
            (md5.isBlank() || md5.equals(actual.getImageMsg()?.md5, ignoreCase = true))
    }

    private fun nativeMessage(tag: Any?): Any? {
        tag ?: return null
        if (tag.javaClass.name.startsWith(STORAGE)) return tag
        if (!tag.javaClass.name.startsWith("com.tencent.mm.ui.chatting.viewitems.")) return null
        // The verified row accessor is authoritative. Never walk descendants looking for another message.
        val method = KavaReflector.findMethodRecursive(tag.javaClass, "c") ?: return null
        if (KavaReflector.isStatic(method) || method.parameterCount != 0 || !method.returnType.name.startsWith(STORAGE)) return null
        return KavaReflector.invoke(method, tag)
    }

    private fun snapshot(native: Any, account: String): WeChatMessage? {
        val reader = fields?.takeIf { it.type == native.javaClass } ?: RowFields(native.javaClass).also { fields = it }
        return reader.read(native, account)
    }

    // Storage fields are inherited. Resolve the hierarchy once per row class, not on every recheck.
    private class RowFields(val type: Class<*>) {
        private val fields = listOf("msgId", "msgSvrId", "type", "status", "isSend", "createTime", "talker", "content", "imgPath")
            .associateWith { name -> KavaReflector.findFieldRecursive(type, "field_$name") }

        fun read(native: Any, account: String): WeChatMessage? {
            fun field(name: String) = KavaReflector.readField(fields[name], native)
            return WeChatMessage(
                field("msgId") as? Long ?: return null, field("msgSvrId") as? Long ?: return null,
                field("type") as? Int ?: return null, field("status") as? Int ?: return null,
                field("isSend") as? Int ?: return null, field("createTime") as? Long ?: return null,
                field("talker") as? String ?: return null, field("content") as? String, field("imgPath") as? String,
                null, null, 0, null, account
            )
        }
    }
}
