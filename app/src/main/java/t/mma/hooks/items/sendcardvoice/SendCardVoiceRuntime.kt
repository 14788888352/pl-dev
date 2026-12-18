package t.mma.hooks.items.sendcardvoice

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import android.widget.Toast
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.ui.WeChatChatPageApi
import t.mma.hooks.api.ui.WeChatLifecycleApi
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.chattoolbar.ChatToolbarSettings
import t.mma.ui.miuix.SendCardVoiceMiuixActions

/**
 * Mounts two actions into the Hchat toolbar created by ChatToolbarRuntime.
 *
 * ChatToolbar has no public registration API.  The tag below is an Hchat-owned
 * view identity, so this runtime never locates or hooks a guessed WeChat ABI.
 */
internal class SendCardVoiceRuntime(
    private val featureContext: FeatureContext,
    private val logger: (String, Throwable?) -> Unit
) {
    internal val preferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == SendCardVoiceSettings.KEY_ENABLE) {
                if (!enabled()) activeRequest.get()?.let(::cancelRequest)
                runOnMain {
                    if (enabled()) {
                        scheduleAttach(currentActivity())
                    } else {
                        cancelCardPicker()
                        removeButtons()
                    }
                }
            }
        }

    private val main = Handler(Looper.getMainLooper())
    private val preferences = SendCardVoiceSettings.preferences(featureContext.hostContext())
    private val toolbarPreferences = ChatToolbarSettings.preferences(featureContext.hostContext())
    private val toolbarPreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            if (!toolbarEnabled()) activeRequest.get()?.let(::cancelRequest)
            if (!closed) scheduleAttach(currentActivity())
        }
    private val rows = Collections.newSetFromMap(WeakHashMap<ViewGroup, Boolean>())
    private val activeRequest = AtomicReference<SendRequest?>()
    @Volatile private var activeCardPicker: AutoCloseable? = null
    @Volatile private var activeCardRequest: SendRequest? = null
    @Volatile private var activeVoiceRequest: SendRequest? = null
    @Volatile private var activePickerActivity: WeakReference<Activity>? = null
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Hchat-SendCardVoice").apply { isDaemon = true }
    }
    private var lifecycleSubscription: WeChatLifecycleApi.Subscription? = null
    private var chatPageSubscription: WeChatChatPageApi.Subscription? = null
    @Volatile private var closed = false

    private class SendRequest(activity: Activity, val talker: String) {
        val activity = WeakReference(activity)
        val awaitingVoiceResult = AtomicBoolean(false)
        val pendingVoicePath = AtomicReference<String?>()
    }

    fun install() {
        if (closed) return
        lifecycleSubscription = runCatching {
            WeChatApis.lifecycle()?.subscribe { event ->
                if (closed) return@subscribe
                if (event.isResume()) {
                    if (event.isChatting()) scheduleAttach(event.activity)
                    activeRequest.get()?.let { request ->
                        if (request.activity.get() === event.activity) {
                            main.post { dispatchPendingVoice(request) }
                        }
                    }
                } else if (event.isDestroy()) {
                    activeRequest.get()?.let { request ->
                        if (request.activity.get() === event.activity) cancelRequest(request)
                    }
                    removeRowsFor(event.activity)
                }
            }
        }.getOrNull()
        chatPageSubscription = WeChatApis.chatPage()?.subscribe { event ->
            if (closed) return@subscribe
            activeRequest.get()?.let { request ->
                if (event.isEnter() && event.talker.isNotBlank()) {
                    if (event.talker.trim() != request.talker) cancelRequest(request)
                    else main.post { dispatchPendingVoice(request) }
                } else if (event.isExit() && event.talker.trim() == request.talker) {
                    val pickerPause = request.awaitingVoiceResult.get() &&
                        event.activityName == request.activity.get()?.javaClass?.name
                    if (!pickerPause) cancelRequest(request)
                }
            }
        }
        toolbarPreferences.registerOnSharedPreferenceChangeListener(toolbarPreferenceListener)
        scheduleAttach(currentActivity())
    }

    fun refresh() {
        if (!closed) scheduleAttach(currentActivity())
    }

    fun destroy() {
        if (closed) return
        closed = true
        runCatching { lifecycleSubscription?.unsubscribe() }
        lifecycleSubscription = null
        runCatching { chatPageSubscription?.unsubscribe() }
        chatPageSubscription = null
        activeRequest.get()?.let(::cancelRequest)
        runCatching { toolbarPreferences.unregisterOnSharedPreferenceChangeListener(toolbarPreferenceListener) }
        main.removeCallbacksAndMessages(null)
        cancelCardPicker()
        SendCardVoiceFilePicker.cancelAll()
        executor.shutdownNow().forEach { task ->
            if (task is VoiceSendTask) deleteVoiceCache(task.path)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            removeButtons()
        } else {
            main.post { removeButtons() }
        }
    }

    private fun enabled(): Boolean =
        !closed && preferences.getBoolean(
            SendCardVoiceSettings.KEY_ENABLE,
            SendCardVoiceSettings.DEFAULT_ENABLE
        )

    private fun toolbarEnabled(): Boolean =
        toolbarPreferences.getBoolean(
            ChatToolbarSettings.KEY_ENABLE,
            ChatToolbarSettings.DEFAULT_ENABLE
        )

    private fun currentActivity(): Activity? =
        runCatching { WeChatApis.currentActivity()?.currentActivity() as? Activity }.getOrNull()

    // This predicate can run under SendGuard's network admission locks.
    private fun isRequestCurrent(request: SendRequest): Boolean =
        !closed && activeRequest.get() === request

    private fun isRequestOwned(request: SendRequest): Boolean =
        isRequestCurrent(request) && enabled() && toolbarEnabled() &&
            request.activity.get()?.let(::isAlive) == true

    private fun isRequestAllowed(request: SendRequest): Boolean =
        isRequestOwned(request) && currentTalker() == request.talker

    private fun beginRequest(activity: Activity, talker: String): SendRequest? {
        if (!enabled() || !toolbarEnabled() || !isAlive(activity) || talker.isBlank() ||
            currentTalker() != talker
        ) return null
        activeRequest.get()?.let(::cancelRequest)
        // A background cancellation may have cleared activeRequest while its
        // main-thread surface cleanup is still queued. Close the old surfaces
        // before replacing their ownership fields with the new request.
        cancelCardPicker()
        if (activeVoiceRequest != null) {
            activeVoiceRequest = null
            SendCardVoiceFilePicker.cancelAll()
        }
        return SendRequest(activity, talker).also { activeRequest.set(it) }
    }

    private fun cancelRequest(request: SendRequest) {
        if (!activeRequest.compareAndSet(request, null)) return
        request.awaitingVoiceResult.set(false)
        request.pendingVoicePath.getAndSet(null)?.let(::deleteVoiceCache)
        runOnMain {
            if (activeCardRequest === request) cancelCardPicker()
            if (activeVoiceRequest === request) {
                activeVoiceRequest = null
                SendCardVoiceFilePicker.cancelAll()
            }
        }
    }

    private fun dispatchPendingVoice(request: SendRequest) {
        if (!isRequestOwned(request)) {
            request.pendingVoicePath.getAndSet(null)?.let(::deleteVoiceCache)
            cancelRequest(request)
            return
        }
        val activity = request.activity.get() ?: return
        if (currentActivity() !== activity || !isRequestAllowed(request)) return
        val path = request.pendingVoicePath.getAndSet(null) ?: return
        request.awaitingVoiceResult.set(false)
        sendVoice(activity, request.talker, path, request)
    }

    private fun scheduleAttach(activity: Activity?) {
        if (!enabled()) return
        if (!toolbarEnabled()) {
            runOnMain(::removeButtons)
            return
        }
        if (activity == null || !isAlive(activity)) return
        val attempts = longArrayOf(0L, 160L, 450L, 900L, 1_800L)
        attempts.forEach { delay ->
            main.postDelayed({
                if (enabled() && isAlive(activity)) attach(activity)
            }, delay)
        }
    }

    private fun attach(activity: Activity) {
        if (!enabled() || !toolbarEnabled() || !isAlive(activity) || !isChatActivity(activity)) return
        val decor = runCatching { activity.window?.decorView }.getOrNull() ?: return
        val row = findToolbarRow(decor) ?: return
        synchronized(rows) { rows.add(row) }
        val toolbar = row.parent as? View
        if (toolbar is HorizontalScrollView) {
            toolbar.visibility = View.VISIBLE
            toolbar.minimumHeight = dp(activity, 48)
        }
        ensureButton(row, CARD_TAG, "名片") {
            val target = currentTalker()
            if (target.isEmpty()) {
                toast(activity, "当前不在聊天页")
                return@ensureButton
            }
            val request = beginRequest(activity, target) ?: return@ensureButton
            activeCardRequest = request
            activeCardPicker = SendCardVoiceMiuixActions.showCardPicker(
                activity = activity,
                talker = target,
                isAllowed = { isRequestAllowed(request) },
                onSelected = { cardWxId ->
                    if (!isRequestAllowed(request)) return@showCardPicker
                    activeCardPicker = null
                    activeCardRequest = null
                    activePickerActivity = null
                    sendCard(activity, target, cardWxId, request)
                }
            )
            activePickerActivity = if (activeCardPicker != null) WeakReference(activity) else null
            if (activeCardPicker == null) cancelRequest(request)
        }
        if (voiceAvailable()) {
            ensureButton(row, VOICE_TAG, "语音文件") {
                val target = currentTalker()
                if (target.isEmpty()) {
                    toast(activity, "当前不在聊天页")
                    return@ensureButton
                }
                val request = beginRequest(activity, target) ?: return@ensureButton
                request.awaitingVoiceResult.set(true)
                activeVoiceRequest = request
                SendCardVoiceFilePicker.launch(activity) { result ->
                    if (activeVoiceRequest === request) activeVoiceRequest = null
                    when (result) {
                        is SendCardVoiceFilePicker.Result.Selected -> {
                            if (!isRequestOwned(request)) {
                                deleteVoiceCache(result.path)
                            } else {
                                request.pendingVoicePath.getAndSet(result.path)?.let(::deleteVoiceCache)
                                // A preference change or destroy can invalidate
                                // ownership between the check and this handoff.
                                if (!isRequestOwned(request)) {
                                    request.pendingVoicePath.getAndSet(null)?.let(::deleteVoiceCache)
                                    cancelRequest(request)
                                } else {
                                    main.post { dispatchPendingVoice(request) }
                                }
                            }
                        }
                        is SendCardVoiceFilePicker.Result.Cancelled -> cancelRequest(request)
                        is SendCardVoiceFilePicker.Result.Failed -> {
                            if (isRequestOwned(request)) toast(activity, result.message)
                            cancelRequest(request)
                        }
                    }
                }
            }
        } else {
            removeButton(row, VOICE_TAG)
        }
    }

    private fun ensureButton(
        row: ViewGroup,
        tag: String,
        title: String,
        action: () -> Unit
    ) {
        if (row.findViewWithTag<View>(tag) != null) return
        val context = row.context
        val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val foreground = if (dark) Color.WHITE else Color.rgb(35, 35, 35)
        val surface = if (dark) 0x22FFFFFF else 0x11000000
        val ripple = if (dark) 0x33FFFFFF else 0x22000000
        val button = TextView(context).apply {
            this.tag = tag
            text = title
            textSize = 13f
            setTextColor(foreground)
            gravity = Gravity.CENTER
            minHeight = dp(context, 40)
            isClickable = true
            isFocusable = true
            contentDescription = title
            setPadding(dp(context, 12), dp(context, 7), dp(context, 12), dp(context, 7))
            background = RippleDrawable(
                android.content.res.ColorStateList.valueOf(ripple),
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(context, 12).toFloat()
                    setColor(surface)
                },
                ColorDrawable(Color.WHITE)
            )
            setOnClickListener { if (enabled()) action() }
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        row.addView(button)
    }

    private fun currentTalker(): String =
        runCatching { WeChatApis.interaction().chatPage()?.currentTalker().orEmpty().trim() }
            .getOrDefault("")

    private fun sendCard(activity: Activity, talker: String, cardWxId: String, request: SendRequest) {
        if (!isRequestAllowed(request) || talker.isEmpty() || cardWxId.isEmpty()) {
            cancelRequest(request)
            return
        }
        toast(activity, "正在发送名片…")
        runCatching { executor.execute {
            val ok = runCatching {
                if (!isRequestAllowed(request)) {
                    false
                } else {
                    val sender = WeChatApis.message().sender()
                    isRequestAllowed(request) &&
                        sender?.sendShareCard(talker, cardWxId) { isRequestCurrent(request) } == true
                }
            }.getOrElse {
                logger("发送名片异常", it)
                false
            }
            postResult(
                activity,
                request,
                if (ok) "名片已发送" else "名片发送失败"
            )
        } }.onFailure {
            cancelRequest(request)
            logger("提交名片发送任务失败", it)
        }
    }

    private fun sendVoice(activity: Activity, talker: String, path: String, request: SendRequest) {
        if (!isRequestAllowed(request) || talker.isEmpty() || path.isEmpty()) {
            deleteVoiceCache(path)
            cancelRequest(request)
            return
        }
        if (!voiceAvailable()) {
            deleteVoiceCache(path)
            toast(activity, "语音发送 API 未就绪")
            cancelRequest(request)
            return
        }
        toast(activity, "正在发送语音文件…")
        val task = VoiceSendTask(path) {
            val ok = try {
                if (!isRequestAllowed(request)) {
                    false
                } else {
                    val voices = WeChatApis.interaction().media()?.voices()
                    voices != null && voices.isAvailable() && isRequestAllowed(request) &&
                        voices.send(talker, path) { isRequestCurrent(request) }
                }
            } catch (error: Throwable) {
                logger("发送语音文件异常", error)
                false
            } finally {
                deleteVoiceCache(path)
            }
            postResult(
                activity,
                request,
                if (ok) "语音文件已发送" else "语音文件发送失败"
            )
        }
        runCatching { executor.execute(task) }.onFailure {
            deleteVoiceCache(path)
            cancelRequest(request)
            logger("提交语音文件发送任务失败", it)
        }
    }

    private fun deleteVoiceCache(path: String) {
        runCatching { java.io.File(path).delete() }
    }

    private fun postResult(activity: Activity, request: SendRequest, message: String) {
        main.post {
            if (isRequestAllowed(request)) Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
            cancelRequest(request)
        }
    }

    private fun toast(activity: Activity, message: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (isAlive(activity)) Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
        } else {
            main.post { if (isAlive(activity)) Toast.makeText(activity, message, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun voiceAvailable(): Boolean = runCatching {
        WeChatApis.media()?.voices()?.isAvailable() == true
    }.getOrDefault(false)

    private fun removeRowsFor(activity: Activity?) {
        if (activity == null) return
        if (activePickerActivity?.get() === activity) cancelCardPicker()
        synchronized(rows) {
            rows.removeAll { row ->
                val rowContext = row.context
                val owner = rowContext.findActivity()
                if (owner === activity) {
                    removeButtons(row)
                    true
                } else false
            }
        }
    }

    private fun removeButtons() {
        activeRequest.get()?.let(::cancelRequest)
        cancelCardPicker()
        activeVoiceRequest = null
        SendCardVoiceFilePicker.cancelAll()
        val snapshot = synchronized(rows) { rows.toList() }
        snapshot.forEach(::removeButtons)
        synchronized(rows) { rows.clear() }
    }

    private fun removeButtons(row: ViewGroup) {
        removeButton(row, CARD_TAG)
        removeButton(row, VOICE_TAG)
        (row.parent as? HorizontalScrollView)?.let { toolbar ->
            if (row.childCount == 0) toolbar.visibility = View.GONE
        }
    }

    private fun removeButton(row: ViewGroup, tag: String) {
        for (index in row.childCount - 1 downTo 0) {
            val child = row.getChildAt(index)
            if (child.tag == tag) row.removeViewAt(index)
        }
    }

    private fun cancelCardPicker() {
        val request = activeCardPicker
        activeCardPicker = null
        activeCardRequest = null
        activePickerActivity = null
        if (request != null) runOnMain { runCatching { request.close() } }
    }

    private fun findToolbarRow(root: View): ViewGroup? {
        if (root is ViewGroup && root.tag == TOOLBAR_TAG) {
            return root.getChildAt(0) as? ViewGroup
        }
        val group = root as? ViewGroup ?: return null
        for (index in 0 until group.childCount) {
            findToolbarRow(group.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun isChatActivity(activity: Activity): Boolean =
        activity.javaClass.name.contains(".ui.chatting.")

    private fun isAlive(activity: Activity): Boolean =
        !activity.isFinishing && (android.os.Build.VERSION.SDK_INT < 17 || !activity.isDestroyed)

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    private fun Context.findActivity(): Activity? {
        var current: Context? = this
        while (current is android.content.ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }

    private class VoiceSendTask(
        val path: String,
        private val action: () -> Unit
    ) : Runnable {
        override fun run() = action()
    }

    private companion object {
        const val TOOLBAR_TAG = "Hchat:ChatToolbar"
        const val CARD_TAG = "Hchat:SendCardVoice:Card"
        const val VOICE_TAG = "Hchat:SendCardVoice:Voice"
    }
}
