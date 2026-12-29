package t.mma.hooks.items.quoteai.xiaowei

import android.content.Context
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal object Plan {
    @Volatile var onConstruct: ((XiaoweiHostSession) -> Unit)? = null
    @Volatile var constructorFailure: Throwable? = null
    @Volatile var onStart: ((XiaoweiHostSession, XiaoweiInput) -> Unit)? = null
    @Volatile var onBegin: (() -> Unit)? = null
    @Volatile var onRead: (() -> XiaoweiStoreUpdate?)? = null
    @Volatile var onDownload: ((XiaoweiImage, File) -> File)? = null
    @Volatile var onStoreClose: (() -> Unit)? = null
    @Volatile var autoClean = true
    val sessions = CopyOnWriteArrayList<XiaoweiHostSession>()
    val prepared = CopyOnWriteArrayList<XiaoweiInput>()
    val events = CopyOnWriteArrayList<String>()
    val loaders = CopyOnWriteArrayList<Pair<String, ClassLoader>>()
    val reads = AtomicInteger()
    val storeConstructions = AtomicInteger()
    val downloadConstructions = AtomicInteger()
    @Volatile var began = CountDownLatch(1)
    @Volatile var started = CountDownLatch(1)
    @Volatile var constructorEntered = CountDownLatch(1)
    @Volatile var storeClosed = CountDownLatch(1)
    fun reset() {
        onConstruct = null; constructorFailure = null; onStart = null; onBegin = null; onRead = null
        onDownload = null; onStoreClose = null; autoClean = true
        sessions.clear(); prepared.clear(); events.clear(); loaders.clear(); reads.set(0)
        storeConstructions.set(0); downloadConstructions.set(0)
        began = CountDownLatch(1); started = CountDownLatch(1); constructorEntered = CountDownLatch(1)
        storeClosed = CountDownLatch(1)
    }
}

internal class XiaoweiHostSession(
    context: Context, loader: ClassLoader, private val current: () -> Boolean, private val listener: Listener
) : AutoCloseable {
    interface Listener {
        fun report(report: XiaoweiReport)
        fun error(error: Throwable)
        fun cleaned()
    }
    @Volatile var cleanupComplete = false
    @Volatile var closeCalls = 0
    val shown = CopyOnWriteArrayList<Boolean>()
    init {
        Plan.loaders += "session" to loader
        Plan.constructorEntered.countDown()
        Plan.constructorFailure?.let { throw it }
        Plan.onConstruct?.invoke(this)
        Plan.sessions += this
    }
    fun start(input: XiaoweiInput) {
        check(current()) { "inactive start" }
        check(Plan.events.contains("baseline")) { "submission preceded baseline" }
        Plan.events += "submit"
        Plan.prepared += input
        Plan.started.countDown()
        Plan.onStart?.invoke(this, input)
    }
    fun presentation(visible: Boolean) { shown += visible }
    fun cancel() = close()
    override fun close() {
        closeCalls++
        if (Plan.autoClean) clean()
    }
    fun clean() {
        cleanupComplete = true
        listener.cleaned()
    }
    fun notifyCleanWithoutProof() { listener.cleaned() }
    fun report(query: Long = 99, answer: Long = 0, trace: String = "trace") {
        listener.report(XiaoweiReport(query, answer, trace))
    }
    fun error(value: Throwable) { listener.error(value) }
    fun active() = current()
}

internal class XiaoweiMessageStore(loader: ClassLoader, private val current: () -> Boolean) : AutoCloseable {
    init { Plan.storeConstructions.incrementAndGet(); Plan.loaders += "store" to loader }
    fun begin(marker: String) {
        Plan.onBegin?.invoke()
        check(current()); check(marker.startsWith("[请求编号 "))
        Plan.events += "baseline"; Plan.began.countDown()
    }
    fun read(): XiaoweiStoreUpdate? {
        Plan.reads.incrementAndGet()
        return Plan.onRead?.invoke()
    }
    override fun close() {
        Plan.onStoreClose?.invoke()
        Plan.storeClosed.countDown()
    }
}

internal class XiaoweiMediaDownloader(context: Context, loader: ClassLoader, private val current: () -> Boolean) : AutoCloseable {
    init { Plan.downloadConstructions.incrementAndGet(); Plan.loaders += "media" to loader }
    fun download(image: XiaoweiImage, directory: File): File {
        check(current())
        return Plan.onDownload?.invoke(image, directory) ?: File(directory, "result.image").also { it.writeText("result") }
    }
    override fun close() {}
}
