package t.mma.hooks.items.hiddenat

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.hideavatar.ChatAvatarBinding
import t.mma.hooks.items.mentionextension.MentionMemberDirectory
import t.mma.hooks.items.mentionextension.NativeMentionDraft
import t.mma.ui.miuix.MentionSelectionDialogs
import t.mma.ui.miuix.VoiceForwardMiuixDialog
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Only owns group-avatar long presses while the existing hidden-mention switch is on. */
internal class HiddenAtComposerRuntime(private val context: FeatureContext, private val sender: HiddenAtRuntime) {
    private val prefs = HiddenAtSettings.preferences(context.hostContext())
    private val hostProfile by lazy {
        t.mma.hooks.api.message.OutgoingAtMessageHook.hostProfile(context)
    }
    private val retainVisibleBindings by lazy {
        runCatching { hostProfile.versionName == "8.0.80" && hostProfile.versionCode == 3220L }.getOrDefault(false)
    }
    private val main = Handler(Looper.getMainLooper())
    private data class Binding(var talker: String, var member: String, var epoch: Int,
        val original: View.OnLongClickListener?, val originallyLongClickable: Boolean,
        val installed: View.OnLongClickListener)
    private val bindings = WeakHashMap<View, Binding>()
    @Volatile private var alive = true
    @Volatile private var mode = HiddenAtSettings.mode(prefs)
    private val enabled: Boolean get() = mode != 0
    @Volatile private var generation = 0
    private var listening = false
    private var lifecycleRegistered = false
    private var installation: DexInstallScheduler.Installation? = null
    private var dialog: VoiceForwardMiuixDialog.DialogHandle? = null
    private var dialogEpoch = -1
    private var session: Any? = null
    private var host = WeakReference<Activity>(null)
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        synchronized(this) {
            if (alive && (key == null || key == HiddenAtSettings.ENABLE || key == HiddenAtSettings.TEXT_ENABLE)) {
                val next = HiddenAtSettings.mode(prefs)
                if (mode != next) {
                    mode = next
                    if (!retainVisibleBindings) {
                        stop()
                        if (enabled) schedule()
                        return@OnSharedPreferenceChangeListener
                    }
                    // Keep the shared native subscription: reinstalling it only observes
                    // future row binds and leaves already-visible avatars without an entry.
                    val epoch = ++generation
                    val refresh = Runnable {
                        if (!alive || generation != epoch) return@Runnable
                        if (dialogEpoch < epoch) closeDialog()
                        bindings.entries.toList().forEach { (view, state) ->
                            val current = longClick(view)
                            if (current !== state.installed && current !== state.original) {
                                bindings.remove(view) // Another owner replaced the listener.
                            } else {
                                state.epoch = epoch
                                view.setOnLongClickListener(if (enabled) state.installed else state.original)
                                view.isLongClickable = enabled || state.originallyLongClickable
                            }
                        }
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) refresh.run() else main.post(refresh)
                    schedule()
                }
            }
        }
    }
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityPaused(activity: Activity) { if (host.get() === activity) closeDialog() }
        override fun onActivityDestroyed(activity: Activity) { if (host.get() === activity) closeDialog() }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    }
    @Synchronized fun install() {
        if (!alive || listening) return
        listening = true
        try {
            prefs.registerOnSharedPreferenceChangeListener(listener)
            (context.hostContext().applicationContext as? Application)?.let {
                lifecycleRegistered = true
                it.registerActivityLifecycleCallbacks(lifecycle)
            }
            if (enabled || retainVisibleBindings) schedule()
        } catch (error: Throwable) { destroy(); throw error }
    }
    @Synchronized private fun schedule() {
        if (!alive || (!enabled && !retainVisibleBindings)) return
        val epoch = generation
        val ticket = installation ?: DexInstallScheduler.installation("hidden_at_avatar", "匿名艾特头像入口")
            .also { installation = it }
        ticket.schedule {
            synchronized(this) {
                if (!alive || (!retainVisibleBindings && (!enabled || epoch != generation))) true
                else ChatAvatarBinding.subscribe(context, this, ::bind) && NativeMentionDraft.install(context)
            }
        }
    }
    private fun longClick(view: View): View.OnLongClickListener? =
        KavaReflector.readField(view, "mListenerInfo")?.let {
            KavaReflector.readField(it, "mOnLongClickListener") as? View.OnLongClickListener
        }
    private fun restore(view: View) {
        val state = bindings.remove(view) ?: return
        if (longClick(view) === state.installed) {
            view.setOnLongClickListener(state.original)
            view.isLongClickable = state.originallyLongClickable
        }
    }
    private fun bind(binding: ChatAvatarBinding.Binding) {
        if (!alive || (!enabled && !retainVisibleBindings) || Looper.myLooper() != Looper.getMainLooper()) return
        // Reuse the exact native row object; never query a roster or profile during row binding.
        val talkerName = runCatching { hostProfile.talkerName }.getOrNull() ?: return
        val talker = (KavaReflector.invokeMethod(binding.message, "getTalker") as? String)
            ?.takeIf { it.isNotEmpty() } ?: (KavaReflector.invokeMethod(binding.message, talkerName) as? String).orEmpty()
        val member = binding.username.orEmpty()
        listOfNotNull(binding.avatar, binding.mask).distinct().forEach { view ->
            if (!talker.endsWith("@chatroom") || member.isBlank()) { restore(view); return@forEach }
            val old = bindings[view]
            if (old != null && (longClick(view) === old.installed ||
                    (!enabled && longClick(view) === old.original))) {
                old.talker = talker; old.member = member; old.epoch = generation
                return@forEach
            }
            bindings.remove(view)
            val original = longClick(view)
            val installed = View.OnLongClickListener { pressed ->
                val state = bindings[pressed] ?: return@OnLongClickListener false
                if (!alive || !enabled || state.epoch != generation || WeChatApis.chatPage()?.currentTalker() != state.talker)
                    return@OnLongClickListener state.original?.onLongClick(pressed) == true
                val activity = activity(pressed.context)
                    ?: return@OnLongClickListener state.original?.onLongClick(pressed) == true
                if (activity.isFinishing || activity.isDestroyed) return@OnLongClickListener false
                if (open(activity, pressed, state.talker, state.member)) true
                else state.original?.onLongClick(pressed) == true
            }
            bindings[view] = Binding(talker, member, generation, original, view.isLongClickable, installed)
            if (enabled) view.setOnLongClickListener(installed)
        }
    }
    private fun open(activity: Activity, pressed: View, talker: String, member: String): Boolean {
        if (dialog?.isShowing() == true) {
            if (dialogEpoch == generation && dialog !is NativeMentionDraft && host.get() === activity) return true
            closeDialog()
        }
        val self = WeChatApis.contact().account()?.selfWxId().orEmpty()
        if (self.isBlank()) return false
        val epoch = generation
        val selectedMode = mode
        val token = Any()
        var submitted = false
        fun currentOwner() = session === token && alive && enabled && mode == selectedMode &&
            HiddenAtSettings.mode(prefs) == selectedMode && epoch == generation && !activity.isFinishing && !activity.isDestroyed &&
            WeChatApis.chatPage()?.currentTalker() == talker && WeChatApis.contact().account()?.selfWxId() == self
        fun valid() = !submitted && currentOwner()
        val initial = if (MentionMemberDirectory.validId(member, self))
            listOf(MentionSelectionDialogs.Member(member, member)) else emptyList()
        val title = if (selectedMode == 1) "文本隐藏艾特" else "匿名艾特"
        fun finish() {
            if (session === token) { session = null; dialog = null; dialogEpoch = -1; host.clear() }
        }
        fun send(text: String, members: List<MentionSelectionDialogs.Member>): Boolean {
            val sent = valid() && sender.sendSelected(talker, text, members.map { it.id }, textCard = selectedMode == 1)
            if (sent) submitted = true
            Toast.makeText(activity, if (sent) "已提交发送" else "发送失败，已保留正文，请检查当前群聊和功能开关", Toast.LENGTH_SHORT).show()
            return sent
        }
        return try {
            host = WeakReference(activity)
            dialogEpoch = epoch
            session = token
            val native = NativeMentionDraft.capture(pressed, ::currentOwner, ::finish)
            var recipients = emptyList<MentionSelectionDialogs.Member>()
            dialog = MentionSelectionDialogs.showComposer(activity, initial,
                loadMembers = { MentionMemberDirectory.load(talker) }, isValid = { valid() },
                onSend = ::send, onDismiss = {
                    // Only after the picker has disposed its Compose owner and removed the old window.
                    if (native != null && recipients.isNotEmpty() && valid()) {
                        dialog = native
                        native.resume(title, recipients.size) { text -> send(text, recipients) }
                    } else finish()
                }, memoryAccount = self, memoryTalker = talker,
                memoryKind = if (selectedMode == 1) "text_hidden" else "anonymous",
                composerTitle = title,
                onNativeSelection = if (native == null) null else { selected ->
                    if (valid()) recipients = selected.toList()
                })
            dialog?.isShowing() == true
        } catch (error: Throwable) {
            finish()
            report("显示输入界面失败", error)
            false
        }
    }
    private fun report(stage: String, error: Throwable) {
        try { HLog.e("[Hchat:匿名艾特] $stage", error) } catch (_: Throwable) { }
    }
    private fun closeDialog() {
        val old = dialog; session = null; dialog = null; dialogEpoch = -1; host.clear()
        runCatching { old?.close() }.onFailure { report("关闭输入界面失败", it) }
    }
    @Synchronized private fun stop() {
        generation++
        val ticket = installation; installation = null
        runCatching { ticket?.close() }.onFailure { report("取消头像安装失败", it) }
        runCatching { ChatAvatarBinding.unsubscribe(this) }.onFailure { report("取消头像订阅失败", it) }
        val stoppedEpoch = generation
        val cleanup = Runnable {
            // Only release the old generation; a rapid re-enable may already own new views.
            if (!alive || dialogEpoch < stoppedEpoch) closeDialog()
            bindings.entries.toList().filter { !alive || it.value.epoch < stoppedEpoch }.forEach { (view, _) ->
                runCatching { restore(view) }.onFailure { report("恢复头像长按失败", it) }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) cleanup.run() else main.post(cleanup)
    }
    @Synchronized fun destroy() {
        if (!alive) return
        alive = false; mode = 0
        if (listening) {
            listening = false
            runCatching { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
                .onFailure { report("注销设置监听失败", it) }
        }
        if (lifecycleRegistered) {
            lifecycleRegistered = false
            runCatching { (context.hostContext().applicationContext as? Application)?.unregisterActivityLifecycleCallbacks(lifecycle) }
                .onFailure { report("注销页面监听失败", it) }
        }
        stop()
    }
    private fun activity(context: Context): Activity? {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            val base = current.baseContext
            if (base === current) break
            current = base
        }
        return current as? Activity
    }
}
