package t.mma.hooks.items.voicepreview

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.HookRegistry
import t.mma.ui.miuix.preferSystemDocumentsUi
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Request-scoped image result; no persisted URI permission or host-specific reflection. */
internal object VoiceFloatingArtworkPicker {
    private val next = AtomicInteger(0x4870)
    private val hooks = HashSet<Method>()
    private val pending = ConcurrentHashMap<Int, Request>()
    private val applications = HashSet<Application>()
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            pending.entries.toList().forEach { (code, item) ->
                if (item.owner.get() == null || item.owner.get() === activity) {
                    item.active.set(false); item.result = null
                    pending.remove(code, item)
                }
            }
            releaseApplications()
        }
    }
    private class Request(activity: Activity, callback: (Boolean?) -> Unit) {
        val owner = WeakReference(activity)
        val application = activity.application
        var result: ((Boolean?) -> Unit)? = callback
        val active = AtomicBoolean(true)
        val processing = AtomicBoolean()
    }

    @Synchronized fun launch(activity: Activity, callback: (Boolean?) -> Unit): AutoCloseable {
        val request = Request(activity, callback)
        val code = (0 until 16).asSequence().map { next.getAndUpdate { if (it >= 0x487F) 0x4870 else it + 1 } }
            .firstOrNull { pending.putIfAbsent(it, request) == null }
        if (code == null) { callback(false); return AutoCloseable {} }
        if (applications.add(activity.application)) activity.application.registerActivityLifecycleCallbacks(lifecycle)
        try {
            var clazz: Class<*>? = activity.javaClass
            var available = false
            while (clazz != null && Activity::class.java.isAssignableFrom(clazz)) {
                val method = KavaReflector.declaredMethods(clazz).firstOrNull {
                    it.name == "onActivityResult" && it.parameterTypes.contentEquals(
                        arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Intent::class.java))
                }
                if (method != null) {
                    available = true
                    if (!hooks.contains(method)) {
                        HookRegistry.get().hook(KavaReflector.accessible(method) ?: method, object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                val requestCode = param.args.getOrNull(0) as? Int ?: return
                                val item = pending[requestCode] ?: return
                                val owner = item.owner.get()
                                if (owner == null) { finish(requestCode, item, null); return }
                                if (param.thisObject !== owner || !item.processing.compareAndSet(false, true)) return
                                if (!item.active.get()) { finish(requestCode, item, null); return }
                                val uri = (param.args.getOrNull(2) as? Intent)?.data
                                if (param.args.getOrNull(1) != Activity.RESULT_OK || uri == null) {
                                    finish(requestCode, item, null)
                                } else VoiceFloatingArtwork.save(owner, uri,
                                    { item.active.get() && !owner.isFinishing && !owner.isDestroyed }) {
                                    finish(requestCode, item, it)
                                }
                            }
                        })
                        hooks.add(method)
                    }
                }
                clazz = clazz.superclass
            }
            check(available)
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.preferSystemDocumentsUi(activity)
            activity.startActivityForResult(intent, code)
        } catch (error: Throwable) {
            HLog.e("[Hchat:VoiceFloating] 打开唱片图片选择器失败", error)
            finish(code, request, false)
        }
        return AutoCloseable {
            request.active.set(false)
            request.result = null
            // Reserve the code until its late system result is consumed.
        }
    }

    private fun finish(code: Int, request: Request, success: Boolean?) {
        if (!pending.remove(code, request)) return
        val callback = request.result
        request.result = null
        releaseApplications()
        if (request.active.compareAndSet(true, false)) callback?.invoke(success)
    }

    @Synchronized private fun releaseApplications() {
        applications.toList().filter { app -> pending.values.none { it.application === app } }.forEach { app ->
            app.unregisterActivityLifecycleCallbacks(lifecycle)
            applications.remove(app)
        }
    }
}
