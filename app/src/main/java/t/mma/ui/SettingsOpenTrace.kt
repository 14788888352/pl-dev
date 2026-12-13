package t.mma.ui

import android.os.Looper
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import t.mma.utils.HLog

/** One bounded diagnostic per opening. Its timer runs independently of the main Looper. */
internal class SettingsOpenTrace private constructor(
    private val mainThread: Thread,
    private val startedAt: Long = System.nanoTime()
) : AutoCloseable {
    private val finished = AtomicBoolean(false)
    @Volatile private var stage = "entry"
    private val timeout = timer.schedule({
        if (finished.compareAndSet(false, true)) {
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            val snapshot = Throwable("设置入口主线程快照").apply { stackTrace = mainThread.stackTrace }
            HLog.e("[Hchat:SettingsOpen] 首帧等待 ${elapsed}ms，阶段=$stage", snapshot)
        }
    }, 1500, TimeUnit.MILLISECONDS)

    fun mark(value: String) { if (!finished.get()) stage = value }

    override fun close() {
        finished.set(true)
        timeout.cancel(false)
    }

    companion object {
        private val timer = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "Hchat-SettingsOpenTrace").apply { isDaemon = true }
        }.apply {
            removeOnCancelPolicy = true
            setKeepAliveTime(30, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
        }
        fun begin(): SettingsOpenTrace = SettingsOpenTrace(Looper.getMainLooper().thread)
    }
}
