// Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
// Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
package t.mma.hooks.items.globalbackground

import t.mma.hooks.core.FeatureContext
import t.mma.utils.HLog
import java.util.IdentityHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** One native callback per host loader, shared by immersive backgrounds and the independent dimming switch. */
internal object ChatBackgroundInit {
    private val sources = IdentityHashMap<ClassLoader, Source>()

    private class Subscriber(val accept: (Any) -> Unit) {
        @Volatile var closed = false
    }

    private class Source(context: FeatureContext) {
        val listeners = CopyOnWriteArrayList<Subscriber>()
        val entry = BackgroundEntry(context, BackgroundEntry.Target.CHAT) { component ->
            for (listener in listeners) {
                if (listener.closed) continue
                runCatching { listener.accept(component) }
                    .onFailure { HLog.e("[Hchat:聊天背景] 分发原生背景初始化失败", it) }
            }
        }
    }

    @Synchronized fun observe(context: FeatureContext, listener: (Any) -> Unit): AutoCloseable {
        val loader = context.hostClassLoader()
        val source = sources.getOrPut(loader) { Source(context) }
        val observer = Subscriber(listener)
        source.listeners.add(observer)
        val subscription = AutoCloseable {
            synchronized(this) {
                observer.closed = true
                if (source.listeners.remove(observer) && source.listeners.isEmpty()) {
                    sources.remove(loader)
                    source.entry.close()
                }
            }
        }
        if (source.listeners.size == 1) {
            try { source.entry.start() } catch (error: Throwable) {
                subscription.close()
                throw error
            }
        }
        return subscription
    }
}
