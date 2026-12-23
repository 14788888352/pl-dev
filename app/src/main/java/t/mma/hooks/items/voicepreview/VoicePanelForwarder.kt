package t.mma.hooks.items.voicepreview

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.selectedmessages.ForwardSendPolicy
import t.mma.hooks.items.selectedmessages.SelectedMessageContactRepository
import t.mma.ui.miuix.VoiceForwardMiuixDialog
import t.mma.ui.miuix.VoicePanelAudio
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Explicit panel actions own their original source and lifetime, independently of panel preferences. */
internal class VoicePanelForwarder(private val logger: (String, Throwable?) -> Unit) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Hchat-VoicePanelForward").apply { isDaemon = true }
    }
    private val lock = Any()
    private var closed = false
    private var active: Operation? = null

    private enum class Phase { LOADING, PICKING, SENDING, FINISHED }

    private inner class Operation(val activity: Activity, val sourcePath: String, val durationMillis: Int,
        val sourceLease: AutoCloseable, val accountIsCurrent: () -> Boolean) {
        val session = SelectedMessageContactRepository.openSession()
        val stop = CountDownLatch(1)
        var phase = Phase.LOADING // guarded by lock, together with active and closed
        var confirmRequested = false
        var allowedIds: Set<String> = emptySet()
        var sourceUsers = 0 // A running native send may still consume the source after cancellation.
        var sourceReleased = false
        var registered = false // main-thread resources
        var dialog: VoiceForwardMiuixDialog.DialogHandle? = null
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityDestroyed(activity: Activity) {
                if (activity === this@Operation.activity) finish(this@Operation)
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        }
    }

    fun forward(activity: Activity, sourcePath: String, durationMillis: Int) {
        start(activity, sourcePath, durationMillis, AutoCloseable { }, { true })
    }

    fun forward(activity: Activity, audio: VoicePanelAudio, accountIsCurrent: () -> Boolean = { true }) {
        start(activity, audio.sourcePath, audio.realDurationMillis, audio.retain(), accountIsCurrent)
    }

    private fun start(activity: Activity, sourcePath: String, durationMillis: Int, lease: AutoCloseable,
                      accountIsCurrent: () -> Boolean) {
        val operation = try {
            synchronized(lock) {
                if (closed || active != null || !usable(activity)) null
                else Operation(activity, sourcePath, durationMillis, lease, accountIsCurrent).also { active = it }
            }
        } catch (error: Throwable) {
            lease.close()
            throw error
        }
        if (operation == null) { lease.close(); return }
        onMain {
            if (!current(operation)) { finish(operation); return@onMain }
            try {
                activity.application.registerActivityLifecycleCallbacks(operation.lifecycle)
                operation.registered = true
                executor.execute { loadContacts(operation) }
            } catch (error: Exception) {
                logger("接管面板语音转发启动失败", error)
                finish(operation, "语音转发启动失败")
            }
        }
    }

    private fun loadContacts(operation: Operation) {
        try {
            if (!current(operation)) { finish(operation); return }
            sourceError(operation)?.let { finish(operation, it); return }
            val api = WeChatApis.media()?.voices()
            if (api == null || !api.canSendSilently()) {
                finish(operation, "语音发送 API 未就绪")
                return
            }
            val contacts = operation.session.load(false)
                .filter { !it.official && it.id.isNotBlank() }
                .distinctBy { it.id }
            if (contacts.isEmpty()) { finish(operation, "没有可用的好友或群聊"); return }
            synchronized(lock) {
                if (!current(operation)) { finish(operation); return }
                operation.allowedIds = contacts.mapTo(hashSetOf()) { it.id }
                operation.phase = Phase.PICKING
            }
            onMain { showContacts(operation, contacts) }
        } catch (error: Exception) {
            logger("接管面板转发联系人加载失败", error)
            finish(operation, "转发联系人加载失败")
        }
    }

    private fun showContacts(operation: Operation, contacts: List<VoiceForwardMiuixDialog.ContactItem>) {
        if (!current(operation)) { finish(operation); return }
        try {
            val handle = VoiceForwardMiuixDialog.showContacts(
                activity = operation.activity,
                contacts = contacts,
                onConfirmRequest = {
                    synchronized(lock) {
                        if (current(operation) && operation.phase == Phase.PICKING) {
                            operation.confirmRequested = true
                        }
                    }
                },
                onConfirm = { selected -> confirm(operation, selected) },
                onDismiss = {
                    operation.dialog = null
                    val cancelled = synchronized(lock) { !operation.confirmRequested }
                    if (cancelled) finish(operation)
                }
            )
            if (!current(operation)) handle.close()
            else if (handle.isShowing()) operation.dialog = handle
            else if (!synchronized(lock) { operation.confirmRequested }) finish(operation)
        } catch (error: Exception) {
            logger("接管面板转发选择器打开失败", error)
            finish(operation, "转发联系人选择器打开失败")
        }
    }

    private fun confirm(operation: Operation, selected: List<VoiceForwardMiuixDialog.ContactItem>) {
        val targets = synchronized(lock) {
            if (!current(operation)) { finish(operation); return }
            if (operation.phase != Phase.PICKING || !operation.confirmRequested) return
            operation.phase = Phase.SENDING // consumes this picker, including delayed/repeated callbacks
            selected.map { it.id }.filter { it.isNotBlank() && it in operation.allowedIds }.distinct()
        }
        if (targets.isEmpty()) { finish(operation, "没有有效的转发对象"); return }
        try {
            executor.execute { sendTargets(operation, targets) }
        } catch (error: Exception) {
            logger("接管面板语音转发任务失败", error)
            finish(operation, "语音转发任务启动失败")
        }
    }

    private fun sendTargets(operation: Operation, targets: List<String>) {
        synchronized(lock) {
            if (!current(operation)) { finish(operation); return }
            operation.sourceUsers++
        }
        try {
            var success = 0
            targets.forEachIndexed { index, target ->
                if (!current(operation)) return
                sourceError(operation)?.let { finish(operation, it); return }
                val api = WeChatApis.media()?.voices()
                if (api == null || !api.canSendSilently()) {
                    finish(operation, "语音发送 API 未就绪")
                    return
                }
                // send synchronously consumes/copies the original before returning; never hold lock
                // across it, since its final native send waits for the main thread.
                if (!current(operation)) return
                if (api.send(target, operation.sourcePath, operation.durationMillis)) success++
                if (index < targets.lastIndex &&
                    operation.stop.await(ForwardSendPolicy.MIN_SEND_INTERVAL_MS, TimeUnit.MILLISECONDS)) return
            }
            finish(operation, if (targets.size == 1) {
                if (success == 1) "语音转发成功" else "语音转发失败"
            } else "语音转发完成: $success/${targets.size}")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            logger("接管面板语音转发发送失败", error)
            finish(operation, "语音转发发送失败")
        } finally {
            finish(operation)
            synchronized(lock) { operation.sourceUsers-- }
            releaseSourceWhenIdle(operation)
        }
    }

    private fun sourceError(operation: Operation): String? {
        if (operation.sourcePath.isBlank()) return "原始语音路径为空"
        if (operation.durationMillis <= 0) return "语音时长无效"
        val source = File(operation.sourcePath)
        return when {
            !source.isFile -> "原始语音文件已丢失"
            !source.canRead() -> "原始语音文件读取失败"
            source.length() == 0L -> "原始语音文件为空"
            else -> null
        }
    }

    private fun usable(activity: Activity) = !activity.isFinishing && !activity.isDestroyed
    private fun current(operation: Operation): Boolean = synchronized(lock) {
        !closed && active === operation && operation.phase != Phase.FINISHED && usable(operation.activity) &&
            runCatching(operation.accountIsCurrent).getOrDefault(false)
    }

    fun cancelPending() { synchronized(lock) { active }?.let(::finish) }

    private fun finish(operation: Operation, message: String? = null) {
        synchronized(lock) {
            if (active !== operation) return
            active = null
            operation.phase = Phase.FINISHED
            operation.stop.countDown()
        }
        operation.session.close()
        releaseSourceWhenIdle(operation)
        onMain {
            releaseUi(operation)
            if (message != null && !synchronized(lock) { closed } && usable(operation.activity)) {
                Toast.makeText(operation.activity, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun releaseSourceWhenIdle(operation: Operation) {
        val release = synchronized(lock) {
            if (operation.phase != Phase.FINISHED || operation.sourceUsers != 0 || operation.sourceReleased) false
            else { operation.sourceReleased = true; true }
        }
        if (release) runCatching { operation.sourceLease.close() }
            .onFailure { logger("转发音轨缓存释放失败", it) }
    }

    private fun releaseUi(operation: Operation) {
        val handle = operation.dialog
        operation.dialog = null
        try {
            handle?.close()
        } finally {
            if (operation.registered) {
                operation.registered = false
                operation.activity.application.unregisterActivityLifecycleCallbacks(operation.lifecycle)
            }
        }
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post { action() }
    }

    override fun close() {
        val operation = synchronized(lock) {
            if (closed) return
            closed = true
            active.also {
                active = null
                it?.phase = Phase.FINISHED
                it?.stop?.countDown()
            }
        }
        operation?.session?.close()
        if (operation != null) releaseSourceWhenIdle(operation)
        if (operation != null) onMain { releaseUi(operation) }
        // Interrupting api.send can return its worker while an admitted main-thread copy is still
        // consuming the source. The stop latch cancels remaining targets without that early return.
        executor.shutdown()
    }
}
