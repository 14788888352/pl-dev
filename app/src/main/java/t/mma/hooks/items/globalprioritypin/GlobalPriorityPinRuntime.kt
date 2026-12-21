/* Adapted from Ujhhgtg/WeKit SuperConversationPinning.kt, e09e52aabbfbf8370c1b149371821c76258c6c5d (GPL-3.0). */
package t.mma.hooks.items.globalprioritypin

import android.app.Activity
import android.app.Application
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ContextMenu
import android.view.MenuItem
import android.widget.AdapterView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.FeatureResourceScope
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.items.quickcontactedit.ConversationMenuLocator
import t.mma.ui.miuix.VoiceForwardMiuixDialog
import t.mma.ui.miuix.showSuperPinPriority
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicLong

internal class GlobalPriorityPinRuntime(private val context: FeatureContext) {
    private companion object {
        const val MENU_ITEM_ID = 777021
        const val TAG = "[Hchat:SuperPin]"
    }

    private data class Binding(
        val item: WeakReference<MenuItem>,
        val activity: WeakReference<Activity>,
        val account: String,
        val talker: String
    )

    private val resources = FeatureResourceScope { log("资源释放异常", it) }
    private val main = Handler(Looper.getMainLooper())
    private val lastError = AtomicLong(-10_000L)
    private val hooks = HashSet<Method>()
    private var installed = false
    private var comparisonInstalled = false
    private var notifier: GlobalPriorityPinHostAbi.Refresh? = null
    private var binding: Binding? = null
    private var dialog: VoiceForwardMiuixDialog.DialogHandle? = null
    private var dialogOwner: WeakReference<Activity>? = null
    @Volatile private var state = GlobalPriorityPinSettings.State()

    private val reload = Runnable { syncSettings() }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (!resources.isClosed()) {
            main.removeCallbacks(reload)
            main.post(reload)
        }
    }
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            if (!resources.isClosed() && GlobalPriorityPinSettings.currentAccountKey() != state.account) {
                syncSettings()
            }
        }
        override fun onActivityDestroyed(activity: Activity) {
            if (binding?.activity?.get() === activity) binding = null
            if (dialogOwner?.get() === activity) dismissDialog()
        }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }

    @Synchronized
    fun install(): Boolean {
        if (resources.isClosed()) return true
        return runCatching {
            val app = context.hostContext().applicationContext as? Application ?: return false
            val create = ConversationMenuLocator.menuCreateMethod(context, ::log) ?: return false
            val host = GlobalPriorityPinHostAbi.resolve(context, create) ?: run {
                log("首页会话菜单签名不匹配", null)
                return false
            }
            if (!installed) {
                // A missing refresh endpoint must not prevent future native comparisons.
                notifier = runCatching { GlobalPriorityPinHostAbi.refresh(context) }
                    .onFailure { log("定位会话刷新入口失败", it) }.getOrNull()
                hook(create, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (resources.isClosed() || param.hasThrowable()) return
                        val menu = param.args?.getOrNull(0) as? ContextMenu ?: return
                        val listener = param.thisObject ?: return
                        val info = param.args?.getOrNull(2) as? AdapterView.AdapterContextMenuInfo
                        runCatching { addMenu(host, menu, listener, info?.position ?: 0) }
                            .onFailure { log("创建优先级菜单失败", it) }
                    }
                })
                val prefs = GlobalPriorityPinSettings.preferences(app)
                prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
                resources.register { prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener) }
                app.registerActivityLifecycleCallbacks(lifecycle)
                resources.register { app.unregisterActivityLifecycleCallbacks(lifecycle) }
                installed = true
                main.post(reload)
            }
            val compare = host.compare ?: run {
                log("首页排序比较器未定位，优先级菜单入口已安装", null)
                return false
            }
            if (!comparisonInstalled) {
                hook(compare, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val priorities = state.priorities
                        if (priorities.isEmpty() || resources.isClosed()) return
                        val other = param.args?.getOrNull(0) ?: return
                        host.order(param.thisObject, other, priorities)?.let { param.result = it }
                    }
                })
                comparisonInstalled = true
            }
            true
        }.onFailure { log("安装首页对话优先级失败", it) }.getOrDefault(false)
    }

    /** Resolve the account on transitions, never inside compareTo's hot path. */
    private fun syncSettings() {
        if (resources.isClosed()) return
        val previous = state
        val next = GlobalPriorityPinSettings.read(context.hostContext())
        if (previous == next || resources.isClosed()) return
        state = next
        if (previous.account != next.account || !next.enabled) {
            binding = null
            dismissDialog()
        }
        if ((previous.enabled || next.enabled) && next.account.isNotBlank()) {
            runCatching { notifier?.reload() }.onFailure { log("刷新首页会话失败", it) }
        }
    }

    private fun addMenu(host: GlobalPriorityPinHostAbi, menu: ContextMenu, listener: Any, group: Int) {
        if (GlobalPriorityPinSettings.currentAccountKey() != state.account) syncSettings()
        val active = state
        if (!active.enabled || menu.findItem(MENU_ITEM_ID) != null) return
        val target = host.target(listener) ?: return
        hook(target.click, selection)
        val item = menu.add(group, MENU_ITEM_ID, 0, "设置优先级") ?: return
        binding = Binding(WeakReference(item), WeakReference(target.activity), active.account, target.talker)
        item.icon = target.activity.getDrawable(android.R.drawable.ic_menu_edit)
    }

    private val selection = object : XC_MethodHook() {
        override fun beforeHookedMethod(param: MethodHookParam) {
            if (resources.isClosed()) return
            val item = param.args?.getOrNull(0) as? MenuItem ?: return
            if (item.itemId != MENU_ITEM_ID) return
            val target = binding?.takeIf { it.item.get() === item } ?: return
            binding = null
            param.result = null
            main.post {
                if (!resources.isClosed()) {
                    runCatching { open(target) }.onFailure { log("打开优先级弹窗失败", it) }
                }
            }
        }
    }

    private fun open(target: Binding) {
        val activity = target.activity.get() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        syncSettings()
        val active = state
        if (!active.enabled || target.account != active.account) return
        dismissDialog()
        dialogOwner = WeakReference(activity)
        dialog = showSuperPinPriority(
            activity,
            initial = active.priorities[target.talker] ?: 0,
            onDismiss = { dialog = null; dialogOwner = null },
            onConfirm = { value ->
                if (!resources.isClosed() && !activity.isDestroyed && !activity.isFinishing) {
                    if (!GlobalPriorityPinSettings.setPriority(activity, target.account, target.talker, value)) {
                        Toast.makeText(activity, "保存失败，请检查当前账号和开关", Toast.LENGTH_SHORT).show()
                    }
                    syncSettings()
                }
            }
        )
    }

    private fun dismissDialog() {
        dialog?.close()
        dialog = null
        dialogOwner = null
    }

    @Synchronized
    private fun hook(method: Method, callback: XC_MethodHook) {
        if (method in hooks || resources.isClosed()) return
        val handle = HookRegistry.get().hook(KavaReflector.accessible(method) ?: method, callback)
        hooks.add(method)
        resources.register { HookRegistry.get().unhook(handle) }
    }

    @Synchronized
    fun destroy() {
        if (resources.isClosed()) return
        resources.close()
        main.removeCallbacksAndMessages(null)
        installed = false
        comparisonInstalled = false
        hooks.clear()
        state = GlobalPriorityPinSettings.State()
        notifier = null
        binding = null
        if (Looper.myLooper() == Looper.getMainLooper()) dismissDialog() else main.post { dismissDialog() }
    }

    private fun log(message: String, error: Throwable?) {
        val last = lastError.get()
        val now = SystemClock.elapsedRealtime()
        if (now - last < 10_000L || !lastError.compareAndSet(last, now)) return
        if (error == null) HLog.e("$TAG $message") else HLog.e("$TAG $message", error)
    }
}
