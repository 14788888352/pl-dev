package t.mma.hooks.api.conversation

import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import t.mma.utils.KavaReflector

/** One getView hook per verified conversation adapter, independent of feature installation order. */
internal object ConversationListViewBridge {
    private const val SNAPSHOT = "t.mma.conversation.getView.subscriptions"
    private val parameters = arrayOf(Integer.TYPE, View::class.java, ViewGroup::class.java)
    private val active = HashMap<Method, Dispatcher>()

    private fun valid(method: Method): Boolean =
        method.declaringClass.name in setOf("jo5.y0", "cp5.a1") &&
            BaseAdapter::class.java.isAssignableFrom(method.declaringClass) && method.name == "getView" &&
            method.returnType == View::class.java && method.parameterTypes.contentEquals(parameters) &&
            !KavaReflector.isStatic(method) && !KavaReflector.isAbstract(method)

    @Synchronized fun resolve(adapter: Class<*>): Method {
        active.keys.firstOrNull { it.declaringClass == adapter }?.let { return it }
        return checkNotNull(KavaReflector.findDeclaredMethod(adapter, "getView", *parameters)?.takeIf(::valid)) {
            "${adapter.name}.getView(int,View,ViewGroup):View"
        }
    }

    /** Filters translate visible positions before decorations; filters also clean up last. */
    @Synchronized fun subscribe(
        method: Method,
        filter: Boolean,
        before: (MethodHookParam) -> Unit,
        after: (MethodHookParam) -> Unit,
    ): () -> Unit {
        require(valid(method)) { "Unexpected conversation getView: $method" }
        val slot = Slot(filter, before, after)
        val dispatcher = active.getOrPut(method) { Dispatcher(method) }
        val old = dispatcher.slots
        dispatcher.slots = if (filter) listOf(slot) + old else old + slot
        return { unsubscribe(method, slot) }
    }

    @Synchronized private fun unsubscribe(method: Method, slot: Slot) {
        val dispatcher = active[method] ?: return
        if (slot !in dispatcher.slots) return
        dispatcher.slots = dispatcher.slots - slot
        if (dispatcher.slots.isEmpty()) {
            active.remove(method)
            HookRegistry.get().unhook(dispatcher.handle)
        }
    }

    private class Slot(
        val filter: Boolean,
        val before: (MethodHookParam) -> Unit,
        val after: (MethodHookParam) -> Unit,
    ) {
        private val logged = AtomicBoolean()

        fun call(param: MethodHookParam, entering: Boolean) {
            try {
                if (entering) before(param) else after(param)
            } catch (error: Throwable) {
                if (logged.compareAndSet(false, true)) {
                    HLog.e("[Hchat:ConversationList] ${param.method} filter=$filter before=$entering", error)
                }
            }
        }
    }

    private class Dispatcher(method: Method) : XC_MethodHook(100) {
        @Volatile var slots = emptyList<Slot>()
        val handle = HookRegistry.get().hook(method, this)

        override fun beforeHookedMethod(param: MethodHookParam) {
            // Pair cleanup with exactly the callbacks that ran, even if subscriptions change mid-bind.
            val current = slots
            param.setObjectExtra(SNAPSHOT, current)
            for (i in current.indices) current[i].call(param, true)
        }

        override fun afterHookedMethod(param: MethodHookParam) {
            @Suppress("UNCHECKED_CAST")
            val current = param.getObjectExtra(SNAPSHOT) as? List<Slot> ?: return
            for (i in current.lastIndex downTo 0) current[i].call(param, false)
        }
    }
}
