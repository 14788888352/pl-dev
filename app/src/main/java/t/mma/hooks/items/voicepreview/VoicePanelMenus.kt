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

/** Exact 8.0.78/3180 and 8.0.80/3220 menu profiles verified against their APKs.
 * Install immediately: a settings write must not wait on unrelated menu DexKit work.
 */
internal class VoicePanelMenus(
    private val context: FeatureContext,
    private val create: (Any, View, Any, Activity) -> Unit,
    private val select: (MenuItem) -> Unit,
    private val logger: (String, Throwable?) -> Unit
) : AutoCloseable {
    private class Bridge(private val loader: ClassLoader, private val profile: VoicePanelHostProfile) {
        private fun cls(name: String) = requireNotNull(KavaReflector.loadClass(name, loader)) { name }
        private val owner = cls("com.tencent.mm.ui.chatting.viewitems.o0")
        private val clickOwner = cls("com.tencent.mm.ui.chatting.viewitems.r0")
        private val menu = cls(if (profile == VoicePanelHostProfile.WX_8078) "kj5.i4" else "ak5.h4")
        val tag = cls("com.tencent.mm.ui.chatting.viewitems.${if (profile == VoicePanelHostProfile.WX_8078) "ps" else "ws"}")
        private val chat = cls(if (profile == VoicePanelHostProfile.WX_8078) "gk5.d" else "wk5.d")
        private val messageClass = cls(if (profile == VoicePanelHostProfile.WX_8078) "com.tencent.mm.storage.e9" else "com.tencent.mm.storage.f9")
        val create = requireNotNull(KavaReflector.findDeclaredMethod(owner, "a", menu, View::class.java, ContextMenu.ContextMenuInfo::class.java))
        val select = requireNotNull(KavaReflector.findDeclaredMethod(clickOwner, "onMMMenuItemSelected", MenuItem::class.java, Integer.TYPE))
        val message = requireNotNull(KavaReflector.findDeclaredMethod(tag, "c"))
        val chatField = requireNotNull(KavaReflector.findDeclaredField(owner, "a"))
        val activity = requireNotNull(KavaReflector.findDeclaredMethod(chat, "g"))
        private val addMenuItem = if (profile == VoicePanelHostProfile.WX_8080) {
            requireNotNull(KavaReflector.findDeclaredMethod(menu, "c", Integer.TYPE, Integer.TYPE,
                Integer.TYPE, CharSequence::class.java, Integer.TYPE))
        } else null
        private val findItem = if (profile == VoicePanelHostProfile.WX_8080) {
            requireNotNull(KavaReflector.findDeclaredMethod(menu, "findItem", Integer.TYPE))
        } else null
        private val removeItem = if (profile == VoicePanelHostProfile.WX_8080) {
            requireNotNull(KavaReflector.findDeclaredMethod(menu, "removeItem", Integer.TYPE))
        } else null
        private val size = if (profile == VoicePanelHostProfile.WX_8080) {
            requireNotNull(KavaReflector.findDeclaredMethod(menu, "size"))
        } else null
        private val getItem = if (profile == VoicePanelHostProfile.WX_8080) {
            requireNotNull(KavaReflector.findDeclaredMethod(menu, "getItem", Integer.TYPE))
        } else null
        init {
            require(chatField.type == chat && !Modifier.isStatic(chatField.modifiers))
            require(message.declaringClass == tag && message.parameterCount == 0 &&
                message.returnType == messageClass && !Modifier.isStatic(message.modifiers) &&
                !Modifier.isAbstract(message.modifiers))
            require(activity.declaringClass == chat && activity.returnType == Activity::class.java &&
                activity.parameterCount == 0 && !Modifier.isStatic(activity.modifiers) &&
                !Modifier.isAbstract(activity.modifiers))
            for (method in listOf(create, select)) {
                require(method.returnType == Void.TYPE && !Modifier.isStatic(method.modifiers) &&
                    !Modifier.isAbstract(method.modifiers))
            }
            if (profile == VoicePanelHostProfile.WX_8080) {
                require(ContextMenu::class.java.isAssignableFrom(menu)) { "ak5.h4 不实现 ContextMenu" }
                val createCallback = cls("ak5.o4")
                val selectCallback = cls("ak5.u4")
                require(createCallback.isAssignableFrom(owner) && selectCallback.isAssignableFrom(clickOwner)) {
                    "语音菜单回调接口角色变化: ${owner.name}, ${clickOwner.name}"
                }
                val menuMethods = listOfNotNull(addMenuItem, findItem, removeItem, size, getItem)
                require(menuMethods.size == 5 && menuMethods.all {
                    it.declaringClass == menu && !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers)
                }) { "ak5.h4 菜单方法 owner/实例签名变化" }
                require(requireNotNull(addMenuItem).returnType == MenuItem::class.java &&
                    requireNotNull(findItem).returnType == MenuItem::class.java &&
                    requireNotNull(removeItem).returnType == Void.TYPE &&
                    requireNotNull(size).returnType == Integer.TYPE &&
                    requireNotNull(getItem).returnType == MenuItem::class.java) {
                    "ak5.h4 菜单方法返回类型变化"
                }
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
            val profile = VoicePanelHostProfile.from(info.versionName.orEmpty(), versionCode)
            if (profile == null) {
                if (!versionReported) {
                    versionReported = true
                    logger("语音接管菜单版本未核验: ${info.versionName}/$versionCode", null)
                }
                return false
            }
            val b = bridge ?: Bridge(context.hostClassLoader(), profile).also { bridge = it }
            val identity = VoicePanelActivityIdentity(host, profile == VoicePanelHostProfile.WX_8080)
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
                        if (!identity.allows(activity)) return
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
        } catch (error: Throwable) { logger("解析已核验版本的语音接管菜单失败", error); false }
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
