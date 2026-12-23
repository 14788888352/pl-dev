package t.mma.hooks.items.emojiat

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.lang.ref.WeakReference
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.content.SharedPreferences
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.message.OutgoingAtMessageHook
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.ui.miuix.VoiceForwardMiuixDialog
import t.mma.ui.miuix.MentionSelectionDialogs
import t.mma.hooks.items.mentionextension.MentionMemberDirectory
import t.mma.utils.HLog
import t.mma.utils.KavaReflector as R
import java.util.Collections
import java.util.WeakHashMap
import java.util.IdentityHashMap
import java.lang.reflect.Method

internal class EmojiAtRuntime(private val context: FeatureContext) {
    private val prefs = EmojiAtSettings.preferences(context.hostContext())
    private val main = Handler(Looper.getMainLooper())
    private val worker = t.mma.hooks.core.IdleSerialExecutor.create("Hchat-EmojiAt-Members")
    private var installation: DexInstallScheduler.Installation? = null
    private val handles = mutableListOf<XC_MethodHook.Unhook>()
    private var storageHandle: java.io.Closeable? = null
    private val pending = EmojiAtPending { SystemClock.elapsedRealtime() }
    private data class Request(val source: String, val created: Long, val account: String)
    private val requests = Collections.synchronizedMap(WeakHashMap<Any, Request>())
    private data class Send(val talker: String, val users: List<String>, val account: String,
        val epoch: Int, val created: Long = SystemClock.elapsedRealtime(), var emojiMd5: String? = null,
        val records: IdentityHashMap<Any, String> = IdentityHashMap())
    private val scope = ThreadLocal<Send>()
    private val taskSends = Collections.synchronizedMap(WeakHashMap<Any, Send>())
    @Volatile private var sourceAccount = ""
    private val taskScopeKey = "hchat.emoji.task.scope"
    private val taskBoundKey = "hchat.emoji.task.bound"
    @Volatile private var enabled = prefs.getBoolean(EmojiAtSettings.ENABLE, false)
    @Volatile private var alive = true
    @Volatile private var generation = 0
    private var targets: EmojiAtLocator.Targets? = null
    private var hostProfile: OutgoingAtMessageHook.HostProfile? = null
    private var installed = false
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        synchronized(this) {
            if (alive && (key == null || key == EmojiAtSettings.ENABLE)) {
                enabled = prefs.getBoolean(EmojiAtSettings.ENABLE, false)
                if (enabled) { generation++; schedule() } else stop()
            }
        }
    }
    private val cleanup = object : Runnable {
        override fun run() { if (alive && enabled) { checkAccount(); pending.prune(); synchronized(requests) { requests.entries.removeAll { SystemClock.elapsedRealtime() - it.value.created >= 120_000 } }; synchronized(taskSends) { taskSends.entries.removeAll { !valid(it.value) } }; main.postDelayed(this, 30_000) } }
    }
    @Synchronized
    fun install() {
        if (!alive || installed) return
        installed = true
        prefs.registerOnSharedPreferenceChangeListener(listener)
        (context.hostContext().applicationContext as? Application)?.registerActivityLifecycleCallbacks(lifecycle)
        main.post {
            val activity = WeChatApis.currentActivity()?.currentActivity()
            if (alive && resumed.get() == null && activity != null && activity.hasWindowFocus() &&
                !activity.isFinishing && !activity.isDestroyed) resumed = WeakReference(activity)
            drainChoices()
        }
        if (enabled) schedule()
    }
    @Synchronized private fun schedule() {
        if (!alive || !enabled) return
        main.removeCallbacks(cleanup)
        main.postDelayed(cleanup, 30_000)
        val epoch = generation
        val ticket = installation ?: DexInstallScheduler.installation("emoji_at", "表情艾特").also { installation = it }
        ticket.schedule {
            synchronized(this) {
                if (!alive || !enabled || epoch != generation) true
                else if (handles.isNotEmpty()) true
                else try {
                    hostProfile = OutgoingAtMessageHook.hostProfile(context)
                    val t = EmojiAtLocator(context).locate()
                    installTargets(t); targets = t
                    HLog.i("[Hchat:表情艾特] 适配就绪 微信=${hostProfile?.versionName}/${hostProfile?.versionCode} " +
                        "send=${t.send.declaringClass.name}.${t.send.name} scene=${t.scene.declaringClass.name} " +
                        "serialize=${t.serialize.declaringClass.name}.${t.serialize.name} storage=${t.storage.declaringClass.name}.${t.storage.name}")
                    true
                } catch (e: Throwable) {
                    releaseHooks()
                    targets = null; hostProfile = null; pending.clear(); requests.clear(); taskSends.clear()
                    report("适配检查或安装失败，保留原发送流程", e); false
                }
            }
        }
    }
    private fun report(stage: String, e: Throwable) {
        val info = runCatching {
            context.hostContext().packageManager.getPackageInfo(context.hostContext().packageName, 0)
        }.getOrNull()
        @Suppress("DEPRECATION")
        val version = info?.let { "${it.versionName}/${it.versionCode}" } ?: "unknown"
        HLog.e("[Hchat:表情艾特] 微信=$version 阶段=$stage 入口=${targets?.send}", e)
    }
    private fun notice(text: String) { main.post { Toast.makeText(context.hostContext(), text, Toast.LENGTH_SHORT).show() } }
    private fun hook(member: java.lang.reflect.Member, callback: XC_MethodHook) { handles += HookRegistry.get().hook(member, callback) }
    private fun installTargets(t: EmojiAtLocator.Targets) {
        hook(t.serialize, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!enabled) return
                checkAccount()
                val request = requests[param.thisObject] ?: return
                if (request.account != sourceAccount || SystemClock.elapsedRealtime() - request.created >= 120_000) { requests.remove(param.thisObject); return }
                val source = request.source
                if (!R.writeField(param.thisObject, "p", source) || R.readField(param.thisObject, "p") != source)
                    report("序列化前写入失败", IllegalStateException(t.serialize.toString()))
            }
        })
        val sceneHook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!enabled || param.hasThrowable()) return
                try {
                    val talker = param.args.getOrNull(1) as? String ?: return
                    val id = (param.args.getOrNull(3) as? Number)?.toLong() ?: return
                    checkAccount()
                    val storedSource = pending.take(talker, id)
                    val send = scope.get()?.takeIf { valid(it) && it.talker == talker &&
                        it.emojiMd5 != null && it.emojiMd5 == emojiMd5(param.args.getOrNull(2)) }
                    if (storedSource == null && (send == null || send.users.isEmpty())) return
                    var body: Any? = param.thisObject
                    for (field in listOf("d", "a", "a", "e")) body = R.readField(body, field)
                    val item = (body as? List<*>)?.singleOrNull() ?: error("请求项为空或存在多个请求项")
                    require(t.serialize.declaringClass.isInstance(item))
                    // The six-argument constructor delegates to the seven-argument
                    // constructor on 8.0.80; one request item owns one binding.
                    if (requests.containsKey(item)) return
                    val source = storedSource ?: send?.takeIf { it.users.isNotEmpty() }?.let {
                        EmojiAtText.merge(R.readField(item, "p") as? String, it.users)
                    } ?: return
                    check(R.writeField(item, "p", source) && R.readField(item, "p") == source)
                    synchronized(requests) {
                        if (requests.size >= 128) requests.remove(requests.keys.first())
                        requests[item] = Request(source, SystemClock.elapsedRealtime(), sourceAccount)
                    }
                } catch (e: Throwable) { report("绑定上行名单失败", e); notice("表情已按原流程发送，艾特名单绑定失败") }
            }
        }
        listOfNotNull(t.scene, t.modern?.scene).distinct().forEach { hook(it, sceneHook) }
        storageHandle = OutgoingAtMessageHook.register(t.storage, "emoji_at", object : OutgoingAtMessageHook.Observer {
            override fun before(param: XC_MethodHook.MethodHookParam) {
                val send = scope.get() ?: return
                if (!valid(send) || send.users.isEmpty()) return
                val message = param.args.firstOrNull() ?: return
                try {
                    val profile = hostProfile ?: return
                    if (R.invokeMethod(message, t.talkerName) != send.talker || (R.invokeMethod(message, "getType") as? Number)?.toInt() != 47 ||
                        OutgoingAtMessageHook.readDirection(message, profile) != 1) return
                    if (t.modern != null && (send.emojiMd5.isNullOrBlank() || send.emojiMd5 != messageMd5(message))) return
                    val source = EmojiAtText.merge(R.readField(message, "G") as? String, send.users)
                    val setter = R.findMethodRecursive(message.javaClass, "r3", String::class.java) ?: error("消息 setter 不存在")
                    R.invokeOrThrow(setter, message, source)
                    check(R.readField(message, "G") == source)
                    send.records[message] = source
                } catch (e: Throwable) { report("入库名单写入失败", e) }
            }
            override fun after(param: XC_MethodHook.MethodHookParam) {
                val send = scope.get() ?: return
                val message = param.args.firstOrNull() ?: return
                val source = send.records.remove(message) ?: return
                if (!valid(send) || param.hasThrowable()) return
                val id = (param.result as? Number)?.toLong() ?: return
                pending.put(send.talker, id, source)
            }
        })
        t.modern?.let { modern ->
            hook(modern.gate, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val send = scope.get()?.takeIf(::valid) ?: return
                    if (param.args.firstOrNull() == send.talker) {
                        send.emojiMd5 = emojiMd5(param.args.getOrNull(1))
                        prepareExisting(t, send, param.args.getOrNull(2))
                    }
                }
            })
            hook(modern.task, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val send = scope.get()?.takeIf { valid(it) && it.users.isNotEmpty() } ?: return
                    if (param.hasThrowable()) return
                    val args = param.args.firstOrNull() ?: return
                    if (R.readField(args, "a") != send.talker || send.emojiMd5 == null ||
                        emojiMd5(R.readField(args, "b")) != send.emojiMd5) return
                    synchronized(taskSends) {
                        taskSends.entries.removeAll { !valid(it.value) }
                        if (taskSends.size >= 128) taskSends.remove(taskSends.keys.first())
                        taskSends[param.thisObject] = send.copy(records = IdentityHashMap())
                    }
                }
            })
            val taskHook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    checkAccount()
                    val send = taskSends[param.thisObject] ?: return
                    val args = R.readField(param.thisObject, "i")
                    if (!valid(send) || R.readField(args, "a") != send.talker ||
                        emojiMd5(R.readField(args, "b")) != send.emojiMd5) {
                        taskSends.remove(param.thisObject); return
                    }
                    param.setObjectExtra(taskScopeKey, scope.get())
                    param.setObjectExtra(taskBoundKey, true)
                    scope.set(send)
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.getObjectExtra(taskBoundKey) != true) return
                    try {
                        if (param.hasThrowable()) taskSends.remove(param.thisObject)
                    } finally {
                        val previous = param.getObjectExtra(taskScopeKey) as? Send
                        if (previous == null) scope.remove() else scope.set(previous)
                    }
                }
            }
            listOf(modern.prepare, modern.dispatch).distinct().forEach { hook(it, taskHook) }
            modern.entries.forEach { entry -> hook(entry, intercept(t, entry, if (entry.name == "W") 1 else 0)) }
        }
        // Install interception last, after every downstream hook exists.
        hook(t.send, intercept(t, t.send, 0))
    }
    private fun intercept(t: EmojiAtLocator.Targets, method: Method, talkerIndex: Int) = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!enabled || scope.get() != null) return
                val talker = (param.args.getOrNull(talkerIndex) as? String)?.takeIf { it.endsWith("@chatroom") } ?: return
                val receiver = param.thisObject
                val args = param.args.clone()
                val epoch = generation
                val account = WeChatApis.contact().account()?.selfWxId().orEmpty()
                if (account.isBlank()) return
                // Keep the request before suppressing the native call. Downloads
                // may finish while the search Activity is paused or being destroyed.
                param.result = if (method.returnType == Boolean::class.javaPrimitiveType) true else null
                main.post {
                    if (!alive || !enabled || epoch != generation) return@post
                    choices.offer(Choice(t, method, receiver, args, talker, epoch, account))
                    drainChoices()
                }
            }
    }
    private class Choice(val targets: EmojiAtLocator.Targets, val method: Method, val receiver: Any,
        val args: Array<Any?>, val talker: String, val epoch: Int, val account: String) {
        var host = WeakReference<Activity>(null)
        var handle: VoiceForwardMiuixDialog.DialogHandle? = null
        var selected = false
        var presentation = 0
        var choosingMembers = false
    }
    private val choices = EmojiAtChoiceQueue<Choice>()
    private var shown: Choice? = null
    private var resumed = WeakReference<Activity>(null)
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            if (!alive) return
            resumed = WeakReference(activity)
            val prior = shown
            if (prior != null && prior.host.get() !== activity && !prior.selected) {
                shown = null; prior.presentation++
                choices.retry(prior)
                prior.handle?.close(); prior.handle = null
            }
            main.post { drainChoices() }
        }
        override fun onActivityDestroyed(activity: Activity) {
            if (!alive) return
            val request = shown ?: return
            if (request.host.get() !== activity || request.selected) return
            shown = null
            request.presentation++
            choices.retry(request)
            request.handle?.close()
            request.handle = null
            drainChoices()
        }
        override fun onActivityPaused(activity: Activity) {
            if (!alive) return
            if (resumed.get() === activity) resumed.clear()
            val request = shown ?: return
            if (request.host.get() !== activity || request.selected) return
            shown = null
            request.presentation++
            choices.retry(request)
            request.handle?.close()
            request.handle = null
        }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    }
    private fun drainChoices() {
        if (!alive || !enabled || shown != null) return
        // Use only a resumed window. d2 can be a paused page hidden beneath search.
        val activity = resumed.get() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val request = choices.acquire() ?: return
        if (request.epoch != generation || WeChatApis.contact().account()?.selfWxId() != request.account) {
            choices.complete(request); main.post { drainChoices() }; return
        }
        shown = request
        request.host = WeakReference(activity)
        val presentation = ++request.presentation
        try {
            if (request.choosingMembers) showMemberChoice(activity, request, presentation)
            else request.handle = MentionSelectionDialogs.showEmojiChoices(activity, onSelected = { index ->
                if (!validChoice(request, presentation)) return@showEmojiChoices
                if (WeChatApis.contact().account()?.selfWxId() != request.account) {
                    cancelChoice(request); notice("当前账号已变化，请重试")
                } else if (index == 0) finishChoice(request, emptyList())
                else {
                    request.choosingMembers = true
                    request.handle = null
                    // Invalidate first-page dismissal before creating the next window.
                    val next = ++request.presentation
                    activity.window.decorView.postOnAnimation {
                        if (validChoice(request, next) && resumed.get() === activity && !activity.isFinishing && !activity.isDestroyed) {
                            try { showMemberChoice(activity, request, next) }
                            catch (error: Throwable) {
                                cancelChoice(request)
                                report("显示成员选择失败", error); notice("成员选择未能显示，请重试")
                            }
                        }
                    }
                }
            }, onDismiss = { dismissChoice(request, presentation, activity) })
        } catch (e: Throwable) {
            cancelChoice(request)
            report("显示选择失败，未发送", e); notice("发送选择未能显示，请重试")
        }
    }
    private fun validChoice(request: Choice, presentation: Int): Boolean =
        request.presentation == presentation && !request.selected && shown === request &&
            alive && enabled && request.epoch == generation

    private fun dismissChoice(request: Choice, presentation: Int, activity: Activity) {
        // Closing a page dispatches its selection synchronously; defer cancellation.
        main.post {
            if (request.presentation == presentation && shown === request && !request.selected && !activity.isDestroyed)
                cancelChoice(request)
        }
    }
    private fun cancelChoice(request: Choice) {
        if (shown !== request) return
        shown = null; request.handle = null; choices.complete(request)
        main.post { drainChoices() }
    }
    private fun showMemberChoice(activity: Activity, request: Choice, presentation: Int) {
        request.handle = MentionSelectionDialogs.showMembers(activity,
            loadMembers = {
                check(request.account.isNotBlank() && WeChatApis.contact().account()?.selfWxId() == request.account) { "当前账号已变化" }
                MentionMemberDirectory.load(request.talker)
            }, isValid = {
                val current = WeChatApis.chatPage()?.currentTalker().orEmpty()
                validChoice(request, presentation) && request.account.isNotBlank() &&
                    WeChatApis.contact().account()?.selfWxId() == request.account &&
                    (current.isBlank() || current == request.talker) && !activity.isFinishing && !activity.isDestroyed
            }, confirmText = "发送", onSelected = { members ->
                if (!validChoice(request, presentation)) return@showMembers
                val self = WeChatApis.contact().account()?.selfWxId().orEmpty()
                val current = WeChatApis.chatPage()?.currentTalker().orEmpty()
                val users = members.map { it.id }
                if (self != request.account || (current.isNotBlank() && current != request.talker) ||
                    users.isEmpty() || users.size > 499 || users.distinct().size != users.size ||
                    users.any { !MentionMemberDirectory.validId(it, self) }) {
                    cancelChoice(request); notice("群聊或成员选择已变化，请重试")
                } else finishChoice(request, users)
            }, onDismiss = { dismissChoice(request, presentation, activity) },
            memoryAccount = request.account, memoryTalker = request.talker)
    }
    private fun finishChoice(request: Choice, users: List<String>) {
        if (shown !== request || request.selected || request.host.get() !== resumed.get() ||
            WeChatApis.contact().account()?.selfWxId() != request.account) { cancelChoice(request); return }
        request.selected = true
        shown = null; request.handle = null
        choices.complete(request)
        resume(request, users)
        main.post { drainChoices() }
    }
    private fun resume(request: Choice, users: List<String>) {
        if (!alive || !enabled || request.epoch != generation || currentAccount() != request.account) return
        checkAccount()
        val previous = scope.get()
        val send = Send(request.talker, users, request.account, request.epoch)
        if (request.targets.modern != null && request.method == request.targets.send)
            send.emojiMd5 = emojiMd5(request.args.getOrNull(1))
        scope.set(send)
        try {
            if (request.targets.modern != null && request.method == request.targets.send)
                prepareExisting(request.targets, send, request.args.getOrNull(2))
            R.invokeOrThrow(request.method, request.receiver, *request.args)
        }
        catch (e: Throwable) { report("恢复原发送失败", e); notice("表情发送失败，请重试") }
        finally { if (previous == null) scope.remove() else scope.set(previous) }
    }
    private fun currentAccount() = WeChatApis.contact().account()?.selfWxId().orEmpty()
    @Synchronized private fun checkAccount() {
        val account = currentAccount()
        if (account == sourceAccount) return
        sourceAccount = account
        pending.clear(); requests.clear(); taskSends.clear()
    }
    private fun valid(send: Send) = alive && enabled && send.epoch == generation &&
        send.account.isNotBlank() && send.account == currentAccount() &&
        SystemClock.elapsedRealtime() - send.created < 120_000
    private fun emojiMd5(emoji: Any?): String? = (R.invokeMethod(emoji, "getMd5") as? String)
        ?.lowercase()?.takeIf { it.matches(Regex("[0-9a-f]{32}")) }
    private fun messageMd5(message: Any?): String? = (R.invokeMethod(message, "z0") as? String)
        ?.lowercase()?.takeIf { it.matches(Regex("[0-9a-f]{32}")) }
    private fun prepareExisting(t: EmojiAtLocator.Targets, send: Send, message: Any?) {
        if (message == null || send.users.isEmpty() || !valid(send) || send.emojiMd5 == null) return
        try {
            val profile = hostProfile ?: return
            if (R.invokeMethod(message, t.talkerName) != send.talker ||
                (R.invokeMethod(message, "getType") as? Number)?.toInt() != 47 ||
                OutgoingAtMessageHook.readDirection(message, profile) != 1 ||
                messageMd5(message) != send.emojiMd5) return
            val source = EmojiAtText.merge(R.readField(message, "G") as? String, send.users)
            val setter = R.findMethodRecursive(message.javaClass, "r3", String::class.java) ?: return
            R.invokeOrThrow(setter, message, source)
            check(R.readField(message, "G") == source)
            val id = (R.invokeMethod(message, "getMsgId") as? Number)?.toLong() ?: return
            pending.put(send.talker, id, source)
        } catch (e: Throwable) { report("已有表情名单写入失败", e) }
    }
    private fun releaseSafely(stage: String, release: () -> Unit) {
        try { release() } catch (error: Throwable) {
            try { report(stage, error) } catch (_: Throwable) { /* Continue independent releases. */ }
        }
    }
    private fun releaseHooks() {
        val owned = handles.toList()
        handles.clear()
        val storage = storageHandle
        storageHandle = null
        owned.forEach { handle -> releaseSafely("卸载独占Hook失败") { HookRegistry.get().unhook(handle) } }
        releaseSafely("注销存储观察失败") { storage?.close() }
    }
    @Synchronized private fun stop() {
        generation++
        val ticket = installation
        installation = null
        releaseSafely("取消安装失败") { ticket?.close() }
        releaseSafely("撤销清理任务失败") { main.removeCallbacks(cleanup) }
        releaseSafely("清理排队任务失败") { worker.queue.clear() }
        releaseHooks()
        targets = null; hostProfile = null; pending.clear(); requests.clear(); taskSends.clear()
        val stoppedEpoch = generation
        releaseSafely("投递选择页清理失败") {
            check(main.post {
                choices.removeIf { it.epoch < stoppedEpoch }
                val old = shown
                if (old != null && old.epoch < stoppedEpoch) {
                    shown = null
                    releaseSafely("关闭选择页失败") { old.handle?.close() }
                }
                drainChoices()
            }) { "主线程拒绝选择页清理" }
        }
    }
    @Synchronized fun destroy() {
        if (!alive) return
        alive = false; enabled = false
        releaseSafely("注销设置监听失败") { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        releaseSafely("注销页面监听失败") {
            (context.hostContext().applicationContext as? Application)?.unregisterActivityLifecycleCallbacks(lifecycle)
        }
        releaseSafely("停止运行时失败") { stop() }
        releaseSafely("撤销清理任务失败") { main.removeCallbacks(cleanup) }
        releaseSafely("关闭成员查询线程失败") { worker.shutdown() }
        scope.remove()
    }
}
