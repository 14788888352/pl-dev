package t.mma.hooks.items.voicepreview

import android.app.Activity
import android.os.Build
import android.view.ContextMenu
import android.view.MenuItem
import android.view.View
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Exact 8.0.78/3180 menu callbacks, verified against the same APK as voice playback.
 * o0.a receives the original ps tag; ps.c is the host's own message accessor.
 * Install immediately: a settings write must not wait on unrelated menu DexKit work.
 */
internal class VoicePanelMenus(
    private val context: FeatureContext,
    private val create: (Any, View, Any, Activity) -> Unit,
    private val select: (MenuItem) -> Unit,
    private val logger: (String, Throwable?) -> Unit
) : AutoCloseable {
    private class Bridge(private val loader: ClassLoader) {
        private fun cls(name: String) = requireNotNull(KavaReflector.loadClass(name, loader)) { name }
        private val owner = cls("com.tencent.mm.ui.chatting.viewitems.o0")
        private val clickOwner = cls("com.tencent.mm.ui.chatting.viewitems.r0")
        private val menu = cls("kj5.i4")
        val tag = cls("com.tencent.mm.ui.chatting.viewitems.ps")
        private val chat = cls("gk5.d")
        val create = requireNotNull(KavaReflector.findDeclaredMethod(owner, "a", menu, View::class.java, ContextMenu.ContextMenuInfo::class.java))
        val select = requireNotNull(KavaReflector.findDeclaredMethod(clickOwner, "onMMMenuItemSelected", MenuItem::class.java, Integer.TYPE))
        val message = requireNotNull(KavaReflector.findDeclaredMethod(tag, "c"))
        val chatField = requireNotNull(KavaReflector.findDeclaredField(owner, "a"))
        val activity = requireNotNull(KavaReflector.findDeclaredMethod(chat, "g"))
        init {
            require(chatField.type == chat && message.returnType.name == "com.tencent.mm.storage.e9")
            require(activity.returnType == Activity::class.java && !Modifier.isStatic(activity.modifiers))
            for (method in listOf(create, select)) {
                require(method.returnType == Void.TYPE && !Modifier.isStatic(method.modifiers) && !Modifier.isAbstract(method.modifiers))
            }
        }
    }
    private val hooks = LinkedHashMap<Method, XC_MethodHook.Unhook>()
    private var bridge: Bridge? = null
    @Volatile private var closed = false
    private var versionReported = false
    private val reported = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun report(stage: String) {
        if (reported.add(stage)) HLog.i("[Hchat:VoicePanel] 语音菜单诊断: $stage")
    }

    @Synchronized fun install(): Boolean {
        if (closed) return false
        if (hooks.size == 2) return true
        return try {
            val host = context.hostContext()
            val info = host.packageManager.getPackageInfo(host.packageName, 0)
            @Suppress("DEPRECATION")
            val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            if (info.versionName != "8.0.78" || versionCode != 3180L) {
                if (!versionReported) {
                    versionReported = true
                    logger("语音接管菜单版本未核验: ${info.versionName}/$versionCode", null)
                }
                return false
            }
            val b = bridge ?: Bridge(context.hostClassLoader()).also { bridge = it }
            val created = hook(b.create, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (closed || param.hasThrowable()) return
                    try {
                        val menu = param.args.getOrNull(0) ?: return
                        val view = param.args.getOrNull(1) as? View ?: return
                        val tag = view.tag?.takeIf { b.tag.isInstance(it) }
                            ?: run { report("create/tag-not-ps"); return }
                        val message = KavaReflector.invokeOrThrow(b.message, tag)
                            ?: run { report("create/message-null"); return }
                        val chat = KavaReflector.readField(b.chatField, param.thisObject)
                            ?: run { report("create/chat-null"); return }
                        val activity = KavaReflector.invokeOrThrow(b.activity, chat) as? Activity
                            ?: run { report("create/activity-null"); return }
                        if (activity.isFinishing || activity.isDestroyed || activity.packageName != host.packageName) return
                        create(menu, view, message, activity)
                    } catch (error: Throwable) { logger("语音接管菜单创建失败: ${b.create.toGenericString()}", error) }
                }
            })
            val selected = hook(b.select, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (closed) return
                    try { (param.args.getOrNull(0) as? MenuItem)?.let(select) }
                    catch (error: Throwable) { logger("语音接管菜单点击失败: ${b.select.toGenericString()}", error) }
                    // Keep the native body: it owns selection and popup cleanup.
                }
            })
            created && selected
        } catch (error: Throwable) { logger("解析8.0.78语音接管菜单失败", error); false }
    }
    private fun hook(method: Method, callback: XC_MethodHook): Boolean {
        if (hooks.containsKey(method)) return true
        return runCatching {
            hooks[method] = HookRegistry.get().hook(method, callback)
            HLog.i("[Hchat:VoicePanel] 语音菜单入口已安装: ${method.toGenericString()}")
            true
        }.getOrElse { logger("安装语音接管菜单失败: ${method.toGenericString()}", it); false }
    }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        hooks.values.toList().asReversed().forEach { runCatching { HookRegistry.get().unhook(it) } }
        hooks.clear(); bridge = null
    }
}
