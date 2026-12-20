package t.mma.hooks.items.monetengine

import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.internal.MainDispatcherFactory
import kotlin.coroutines.CoroutineContext
import java.util.concurrent.ConcurrentLinkedQueue

@Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
class RuntimeMainDispatcherFactory : MainDispatcherFactory {
    override val loadPriority: Int = Int.MAX_VALUE
    override fun createDispatcher(allFactories: List<MainDispatcherFactory>): MainCoroutineDispatcher = RuntimeMainDispatcher
    override fun hintOnError(): String = "runtime behavior dispatcher"
}

object RuntimeMainDispatcher : MainCoroutineDispatcher() {
    private val owner = Thread.currentThread()
    private val queue = ConcurrentLinkedQueue<Runnable>()
    override val immediate: MainCoroutineDispatcher get() = this
    override fun isDispatchNeeded(context: CoroutineContext): Boolean = Thread.currentThread() !== owner
    override fun dispatch(context: CoroutineContext, block: Runnable) { queue += block }
    fun drain() { while (true) (queue.poll() ?: return).run() }
    fun pending(): Int = queue.size
}
