package t.mma.hooks.items.hiddenat

import android.content.Context
import android.content.SharedPreferences
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.mentionall.MentionAllCommand
import t.mma.hooks.items.mentionall.MentionAllSettings
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import t.mma.utils.KavaReflector

object HiddenAtSettings {
    const val ID = "hidden_at"
    const val PREFS = "Hchat_hidden_at_config"
    const val ENABLE = "enable"
    const val TEXT_ENABLE = "text_enable"
    fun preferences(c: Context) = HchatStorage.preferences(c, PREFS)
    /** FastKV puts take effect immediately: clear the other mode BEFORE enabling this one. */
    fun setEnabled(c: Context, textCard: Boolean, enabled: Boolean) {
        val prefs = preferences(c)
        synchronized(prefs) {
            val editor = prefs.edit()
            if (enabled) editor.putBoolean(if (textCard) ENABLE else TEXT_ENABLE, false)
            editor.putBoolean(if (textCard) TEXT_ENABLE else ENABLE, enabled).apply()
        }
    }
    /** Read a consistent pair during our mode switches; restored conflicts prefer the original mode. */
    fun mode(prefs: SharedPreferences): Int = synchronized(prefs) {
        when {
            prefs.getBoolean(ENABLE, false) -> 57
            prefs.getBoolean(TEXT_ENABLE, false) -> 1
            else -> 0
        }
    }
    fun textEnabled(prefs: SharedPreferences): Boolean = mode(prefs) == 1
}

class HiddenAtFeature : BaseFeature() {
    private var runtime: HiddenAtRuntime? = null
    private var composer: HiddenAtComposerRuntime? = null
    override fun featureId() = HiddenAtSettings.ID
    override fun name() = "隐藏艾特"
    override fun isEnabled(context: FeatureContext) = true
    override fun onFeatureInstall(context: FeatureContext) {
        if (context.loadPackageParam().processName != context.loadPackageParam().packageName) return
        val installed = HiddenAtRuntime(context)
        runtime = installed
        installed.install()
        try {
            HiddenAtComposerRuntime(context, installed).also { composer = it }.install()
        } catch (error: Throwable) {
            composer = null
            HLog.e("[Hchat:匿名艾特] 头像入口安装失败，保留原发送能力", error)
        }
    }
    override fun onFeatureDestroy(context: FeatureContext) {
        try { composer?.destroy() } finally {
            composer = null
            try { runtime?.destroy() } finally { runtime = null }
        }
    }
}

/** Scoped hidden-mention carriers sharing the existing synchronous AppMsg insertion path. */
internal class HiddenAtRuntime(private val context: FeatureContext) {
    private val prefs = HiddenAtSettings.preferences(context.hostContext())
    private val allPrefs = MentionAllSettings.preferences(context.hostContext())
    @Volatile private var hiddenMode = HiddenAtSettings.mode(prefs)
    @Volatile private var allEnabled = allPrefs.getBoolean(MentionAllSettings.ENABLE, false)
    @Volatile private var allCommand = MentionAllCommand.normalize(
        allPrefs.getString(MentionAllSettings.COMMAND, MentionAllSettings.DEFAULT_COMMAND).orEmpty()
    )
    private val enabled: Boolean get() = hiddenMode != 0 || allEnabled
    @Volatile private var alive = true
    private var handle: java.io.Closeable? = null
    @Volatile private var generation = 0
    private var listening = false
    private var hiddenListenerRegistered = false
    private var allListenerRegistered = false
    private var installation: t.mma.hooks.core.DexInstallScheduler.Installation? = null
    private val replacing = ThreadLocal<Boolean>()
    private data class Replacement(val talker: String, val users: List<String>, val appType: Int = 57, val source: String = "") {
        val messageType: Int get() = if (appType == 1) 0x01000031 else 0x31000031
        // Only the text carrier adds an exact object association; legacy Type57 is unchanged.
        var textMessage: Any? = null
        var textSourceVerified = false
    }
    private val replacement = ThreadLocal<Replacement>()
    private val pending = HiddenAtPending { android.os.SystemClock.elapsedRealtime() }
    private var sourceHook: de.robv.android.xposed.XC_MethodHook.Unhook? = null
    private var appRouteHook: de.robv.android.xposed.XC_MethodHook.Unhook? = null
    private var talkerName = "N0"
    private var hostProfile: t.mma.hooks.api.message.OutgoingAtMessageHook.HostProfile? = null
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        synchronized(this) {
            if (alive && (key == null || key == HiddenAtSettings.ENABLE || key == HiddenAtSettings.TEXT_ENABLE)) {
                hiddenMode = HiddenAtSettings.mode(prefs)
                if (enabled) schedule() else stop()
            }
        }
    }
    private val allListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        synchronized(this) {
            if (alive && (key == null || key == MentionAllSettings.ENABLE || key == MentionAllSettings.COMMAND)) {
                allEnabled = allPrefs.getBoolean(MentionAllSettings.ENABLE, false)
                allCommand = MentionAllCommand.normalize(
                    allPrefs.getString(MentionAllSettings.COMMAND, MentionAllSettings.DEFAULT_COMMAND).orEmpty()
                )
                if (enabled) schedule() else stop()
            }
        }
    }
    @Synchronized
    fun install() {
        if (!alive || listening) return
        listening = true
        try {
            // Mark before registering: a host may retain the listener and then throw.
            hiddenListenerRegistered = true
            prefs.registerOnSharedPreferenceChangeListener(listener)
            allListenerRegistered = true
            allPrefs.registerOnSharedPreferenceChangeListener(allListener)
            if (enabled) schedule()
        } catch (error: Throwable) {
            destroy()
            throw error
        }
    }
    private fun call(message: Any, name: String, vararg args: Any?): Any? {
        val method = KavaReflector.findMethodRecursive(message.javaClass, name, *args.map { it?.javaClass ?: Any::class.java }.toTypedArray())
            ?: error("消息方法缺失: $name")
        return KavaReflector.invokeOrThrow(method, message, *args)
    }
    @Synchronized private fun schedule() {
        if (!alive || !enabled) return
        val epoch = generation
        val ticket = installation ?: t.mma.hooks.core.DexInstallScheduler.installation(
            "hidden_at_$epoch", "隐藏艾特"
        ).also { installation = it }
        ticket.schedule {
            synchronized(this) {
                if (!alive || !enabled || epoch != generation || handle != null) true
                else try {
                    val profile = t.mma.hooks.api.message.OutgoingAtMessageHook.hostProfile(context)
                    val method = t.mma.hooks.api.message.OutgoingAtMessageHook.locate(context)
                    talkerName = profile.talkerName
                    hostProfile = profile
                    val appOwner = KavaReflector.loadClass("com.tencent.mm.pluginsdk.model.app.k0", context.hostClassLoader()) ?: error("AppMsg owner缺失")
                    val routeArg = KavaReflector.loadClass("com.tencent.mm.pluginsdk.model.app.s0", context.hostClassLoader()) ?: error("AppMsg route参数缺失")
                    val route = KavaReflector.findMethodRecursive(appOwner, profile.routeName, routeArg) ?: error("AppMsg ${profile.routeName}路由缺失")
                    check(route.returnType == Boolean::class.javaPrimitiveType &&
                        route.parameterTypes.contentEquals(arrayOf(routeArg)) &&
                        (profile.routeStatic == null || KavaReflector.isStatic(route) == profile.routeStatic))
                    appRouteHook = t.mma.hooks.core.HookRegistry.get().hook(route, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            // This exact call scope belongs only to our replacement; all ordinary sends keep their route.
                            if (alive && enabled && epoch == generation && replacing.get() == true) param.result = false
                        }
                    })
                    val sourceMethod = t.mma.hooks.api.message.OutgoingAtMessageHook.locateSource(
                        context, profile, method.parameterTypes[0]
                    )
                    sourceHook = t.mma.hooks.core.HookRegistry.get().hook(sourceMethod, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!alive || !enabled || epoch != generation || param.hasThrowable()) return
                            try {
                                val message = param.args[0] ?: return
                                val talker = call(message, talkerName) as? String ?: return
                                val id = (call(message, "getMsgId") as? Number)?.toLong() ?: return
                                val users = pending.get(talker, id) ?: return
                                check(talker.endsWith("@chatroom") && hostProfile?.let {
                                    t.mma.hooks.api.message.OutgoingAtMessageHook.readDirection(message, it)
                                } == 1)
                                if (hostProfile?.sourceUsesMessageFieldFallback == true) {
                                    // aw1.d1.a(f9) may return a nonempty default built from null, which makes
                                    // d4 skip oa.a(G); update G and force that verified fallback to normalize it.
                                    val type = (call(message, "getType") as? Number)?.toInt() ?: return
                                    if (type != 0x01000031 && type != 0x31000031) return
                                    val field = KavaReflector.findFieldRecursive(message.javaClass, "G")
                                        ?: error("MsgSource字段缺失")
                                    val source = HiddenAtSource.merge(KavaReflector.readField(field, message) as? String, users)
                                    val setter = KavaReflector.findMethodRecursive(message.javaClass, "r3", String::class.java)
                                        ?: error("MsgSource原生setter缺失")
                                    KavaReflector.invokeOrThrow(setter, message, source)
                                    check(KavaReflector.readField(field, message) == source) { "MsgSource回写校验失败" }
                                    // Keep the provider result unchanged unless the exact G write verified.
                                    param.result = ""
                                } else {
                                    val nativeSource = param.result as? String ?: return
                                    // 8.0.78 uses its source provider result directly in the request.
                                    param.result = HiddenAtSource.merge(nativeSource, users)
                                }
                            } catch (e: Throwable) { HLog.e("[Hchat:隐藏艾特] 上行source补入失败，未确认提醒", e) }
                        }
                    })
                    handle = t.mma.hooks.api.message.OutgoingAtMessageHook.register(method, "hidden_at", object : t.mma.hooks.api.message.OutgoingAtMessageHook.Observer {
                        override fun before(param: XC_MethodHook.MethodHookParam) {
                            if (!alive || !enabled || epoch != generation) return
                            val message = param.args.firstOrNull() ?: return
                            if (replacing.get() == true) {
                                val scope = replacement.get() ?: return
                                try {
                                    val talker = call(message, talkerName) as? String ?: return
                                    val type = (call(message, "getType") as? Number)?.toInt() ?: return
                                    val direction = hostProfile?.let {
                                        t.mma.hooks.api.message.OutgoingAtMessageHook.readDirection(message, it)
                                    } ?: return
                                    if (talker != scope.talker || direction != 1) return
                                    // Other hooks may insert a different message within this same call scope.
                                    // Never cancel or mutate those messages, including when the text carrier is on.
                                    if (type != scope.messageType) return
                                    val field = KavaReflector.findFieldRecursive(message.javaClass, "G") ?: error("MsgSource字段缺失")
                                    val before = KavaReflector.readField(field, message) as? String
                                    if (scope.appType == 1) {
                                        // Verified M.p12 writes this exact source before Bb; a different native card
                                        // has no ownership just because its raw type/talker happen to match.
                                        if (scope.textMessage != null || before != scope.source) return
                                        scope.textMessage = message // Reserve before r3 can re-enter another observer.
                                    }
                                    val merged = HiddenAtSource.merge(before, scope.users)
                                    val setter = KavaReflector.findMethodRecursive(message.javaClass, "r3", String::class.java)
                                        ?: error("MsgSource原生setter缺失")
                                    // Run before Bb's source handlers and native convertTo/lvbuffer serialization.
                                    KavaReflector.invokeOrThrow(setter, message, merged)
                                    val verified = HiddenAtText.users((KavaReflector.readField(field, message) as? String).orEmpty()
                                        .toByteArray(Charsets.UTF_8), "").toSet() == scope.users.toSet()
                                    check(verified) { "替代消息本地名单写入校验失败" }
                                    if (scope.appType == 1) scope.textSourceVerified = true
                                } catch (e: Throwable) {
                                    // Stop this replacement before insertion; outer text send retains its original message.
                                    param.result = -1L
                                    HLog.e("[Hchat:隐藏艾特] 本地名单补齐失败，阻止替代入库", e)
                                }
                                return
                            }
                            try {
                                // Use throwing reflection: invokeMethod used to turn lookup/invocation failures into silent null.
                                val talker = call(message, talkerName) as? String ?: error("talker非字符串")
                                val type = (call(message, "getType") as? Number)?.toInt() ?: error("type非数字")
                                val direction = hostProfile?.let {
                                    t.mma.hooks.api.message.OutgoingAtMessageHook.readDirection(message, it)
                                } ?: error("isSend非数字")
                                if (!talker.endsWith("@chatroom") || type != 1 || direction != 1) return
                                val content = call(message, "j") as? String ?: error("正文非字符串")
                                val allBody = if (allEnabled) MentionAllCommand.body(content, allCommand) else null
                                val mode = hiddenMode
                                if (allBody == null && (mode == 0 || '@' !in content)) return
                                val sourceField = KavaReflector.findFieldRecursive(message.javaClass, "G") ?: error("MsgSource字段缺失")
                                val originalSource = KavaReflector.readField(sourceField, message) as? String
                                val self = WeChatApis.contact().account()?.selfWxId().orEmpty()
                                if (self.isBlank()) return
                                val users: List<String>
                                val source: String
                                val cleaned: String
                                if (allBody != null) {
                                    // One member-ID query; no per-member profile or display-name lookup.
                                    val contacts = WeChatApis.contact().contacts() ?: return
                                    users = MentionAllCommand.recipients(contacts.getGroupMemberIds(talker), self)
                                    if (users.isEmpty()) return
                                    source = HiddenAtSource.merge(originalSource, users)
                                    cleaned = allBody
                                } else {
                                    if (originalSource.isNullOrBlank()) return
                                    source = originalSource
                                    users = HiddenAtText.users(source.toByteArray(Charsets.UTF_8), self)
                                    if (users.isEmpty()) return
                                    val names = linkedSetOf<String>()
                                    // Keep the original hidden-mention path's bounded lookup budget.
                                    if (users.size <= 16) {
                                        val contacts = WeChatApis.contact().contacts()
                                        for (id in users) {
                                            if (id == "notify@all") continue
                                            // Names are optional hints; one failed lookup must not disable delimiter parsing.
                                            runCatching { contacts?.getGroupMemberDisplayName(talker, id) }.getOrNull()
                                                ?.takeIf { it.isNotEmpty() && it != id }?.let { names += it }
                                            runCatching { contacts?.getDisplayName(id) }.getOrNull()
                                                ?.takeIf { it.isNotEmpty() && it != id }?.let { names += it }
                                        }
                                    }
                                    cleaned = HiddenAtText.match(content, users.size, names)?.text ?: return
                                }
                                val api = WeChatApis.messages() ?: return
                                if (!api.canSendXml()) return
                                // Mention-all remains Type57; only the new mode uses text-card AppMsg type 1.
                                val appType = if (allBody == null && mode == 1) 1 else 57
                                replacement.set(Replacement(talker, users, appType, source))
                                replacing.set(true)
                                val id = try { api.sendAppMsgXmlWithLocalId(talker, HiddenAtText.xml(cleaned, source, appType)) }
                                    finally { replacing.remove(); replacement.remove() }
                                if (id > 0) {
                                    // A positive local ID has already queued AppMsg: never send the original again.
                                    param.result = id
                                    if (appType == 1 && pending.get(talker, id) == null) reportTextAssociationMissing()
                                } else HLog.e("[Hchat:隐藏艾特] Type57未返回有效ID，保留原消息", IllegalStateException("AppMsg localId=$id"))
                            } catch (e: Throwable) { HLog.e("[Hchat:隐藏艾特] 原生消息处理失败", e) }
                        }
                        override fun after(param: XC_MethodHook.MethodHookParam) {
                            val scope = replacement.get() ?: return
                            if (!enabled || !alive || epoch != generation || param.hasThrowable()) return
                            try {
                                val message = param.args.firstOrNull() ?: return
                                val talker = call(message, talkerName) as? String ?: return
                                if (talker != scope.talker) return
                                val type = (call(message, "getType") as? Number)?.toInt() ?: return
                                if (scope.appType == 1) {
                                    if (!scope.textSourceVerified || message !== scope.textMessage || type != scope.messageType ||
                                        hostProfile?.let {
                                            t.mma.hooks.api.message.OutgoingAtMessageHook.readDirection(message, it)
                                        } != 1) return
                                } else if ((type and 0xffff) != 49) return // Preserve legacy Type57 association.
                                val id = (param.result as? Number)?.toLong() ?: return
                                if (id <= 0) return
                                // Bb completes before k0.M queues d4, so bind before any network task starts.
                                pending.put(talker, id, scope.users)
                            } catch (e: Throwable) { HLog.e("[Hchat:隐藏艾特] 替代入库关联失败", e) }
                        }
                    })
                    true
                } catch (e: Throwable) {
                    releaseHooks()
                    releaseSafely { pending.clear() }
                    reportCleanupFailure(e)
                    false
                } finally {
                    if (!alive || !enabled || epoch != generation) releaseHooks()
                }
            }
        }
    }
    /** Both pickers reuse one synchronous AppMsg/local-id/source route; a stale mode never sends. */
    @Synchronized internal fun sendSelected(talker: String, content: String, users: List<String>, textCard: Boolean = false): Boolean {
        val appType = if (textCard) 1 else 57
        if (!alive || hiddenMode != appType || HiddenAtSettings.mode(prefs) != appType || handle == null || !talker.endsWith("@chatroom") ||
            users.isEmpty() || users.size > MentionAllCommand.MAX_MEMBERS || replacing.get() == true) return false
        val self = WeChatApis.contact().account()?.selfWxId().orEmpty()
        if (self.isBlank() || users.any { !t.mma.hooks.items.mentionextension.MentionMemberDirectory.validId(it, self) } ||
            users.distinct().size != users.size) return false
        val api = WeChatApis.messages() ?: return false
        if (!api.canSendXml()) return false
        val oldReplacement = replacement.get()
        val oldReplacing = replacing.get()
        return try {
            val source = HiddenAtSource.merge(null, users)
            replacement.set(Replacement(talker, users, appType, source))
            replacing.set(true)
            // Both carriers need a nonempty title for a pure reminder.
            // Leave every byte of meaningful text unchanged, including surrounding whitespace.
            val transport = if (content.isBlank()) "\u200B" else content
            val id = api.sendAppMsgXmlWithLocalId(talker, HiddenAtText.xml(transport, source, appType))
            if (appType == 1 && id > 0 && pending.get(talker, id) == null) reportTextAssociationMissing()
            id > 0
        } catch (error: Throwable) {
            HLog.e("[Hchat:隐藏艾特] 自选成员发送失败", error)
            false
        } finally {
            if (oldReplacement == null) replacement.remove() else replacement.set(oldReplacement)
            if (oldReplacing == null) replacing.remove() else replacing.set(oldReplacing)
        }
    }
    private fun reportTextAssociationMissing() {
        try { HLog.e("[Hchat:文本隐藏艾特] 卡片已提交，提醒关联未确认", IllegalStateException("Text card local association missing")) }
        catch (_: Throwable) { }
    }
    private fun reportCleanupFailure(error: Throwable) {
        try { HLog.e("[Hchat:隐藏艾特] 安装或资源释放失败", error) } catch (_: Throwable) { }
    }
    private inline fun releaseSafely(release: () -> Unit) {
        try { release() } catch (error: Throwable) { reportCleanupFailure(error) }
    }
    private fun releaseHooks() {
        val observer = handle; handle = null
        val source = sourceHook; sourceHook = null
        val route = appRouteHook; appRouteHook = null
        releaseSafely { observer?.close() }
        releaseSafely { source?.let { t.mma.hooks.core.HookRegistry.get().unhook(it) } }
        releaseSafely { route?.let { t.mma.hooks.core.HookRegistry.get().unhook(it) } }
    }
    @Synchronized private fun stop() {
        generation++
        val ticket = installation; installation = null
        releaseSafely { ticket?.close() }
        releaseHooks()
        releaseSafely { pending.clear() }
        releaseSafely { replacement.remove() }
        releaseSafely { replacing.remove() }
    }
    @Synchronized fun destroy() {
        if (!alive) return
        alive = false
        hiddenMode = 0
        allEnabled = false
        val unregister = listening; listening = false
        if (unregister || hiddenListenerRegistered || allListenerRegistered) {
            val removeHidden = hiddenListenerRegistered
            val removeAll = allListenerRegistered
            hiddenListenerRegistered = false
            allListenerRegistered = false
            if (removeHidden) releaseSafely { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
            if (removeAll) releaseSafely { allPrefs.unregisterOnSharedPreferenceChangeListener(allListener) }
        }
        stop()
    }
}
