package t.mma.hooks.items.miniprogramvideoad

import android.content.Context
import android.view.View
import de.robv.android.xposed.XC_MethodHook
import org.json.JSONObject
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/** 8.0.80/3220 APK-verified video source. No generic JS event, player ID or URL guessing. */
internal class MiniProgramVideoAds8080(
    private val context: Context,
    private val loader: ClassLoader,
    private val logger: (String, Throwable?) -> Unit,
) {
    private val hooks = ArrayList<XC_MethodHook.Unhook>()
    private val adViews = WeakHashMap<Any, Unit>()
    private var closed = false
    private var installed = false
    private var reportedError = false

    @Synchronized
    fun install(): Boolean {
        if (closed) return false
        if (installed) return true
        var stage = "resolve"
        return try {
            val insert = requireNotNull(KavaReflector.loadClass(INSERT, loader))
            val component = requireNotNull(KavaReflector.loadClass(COMPONENT, loader))
            val video = requireNotNull(KavaReflector.loadClass(VIDEO, loader))
            val callback = requireNotNull(KavaReflector.loadClass(CALLBACK, loader))
            val event = requireNotNull(KavaReflector.loadClass(EVENT, loader))
            val timeUpdate = requireNotNull(KavaReflector.loadClass(TIME_UPDATE, loader))
            check(event.isAssignableFrom(timeUpdate) && View::class.java.isAssignableFrom(video))
            val initialize = requireNotNull(KavaReflector.findDeclaredMethod(insert, "N",
                component, Integer.TYPE, View::class.java, JSONObject::class.java))
            val dispatch = requireNotNull(KavaReflector.findDeclaredMethod(callback, "a", event, JSONObject::class.java))
            val destroy = requireNotNull(KavaReflector.findDeclaredMethod(callback, "onDestroy"))
            val source = requireNotNull(KavaReflector.findDeclaredField(callback, "d"))
            val activeCallback = requireNotNull(KavaReflector.findDeclaredField(video, "C"))
            check(source.type == video && !Modifier.isStatic(source.modifiers))
            check(activeCallback.type == callback && !Modifier.isStatic(activeCallback.modifiers))
            check(listOf(initialize, dispatch, destroy).all {
                it.returnType == java.lang.Void.TYPE && !Modifier.isAbstract(it.modifiers) && !Modifier.isStatic(it.modifiers)
            })
            stage = "$INSERT.N"
            hooks.add(HookRegistry.get().hook(initialize, object : XC_MethodHook() {
                override fun beforeHookedMethod(p: MethodHookParam) {
                    synchronized(this@MiniProgramVideoAds8080) { adViews.remove(p.args.getOrNull(2)) }
                }
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (p.throwable != null) return
                    val view = p.args.getOrNull(2)?.takeIf(video::isInstance) ?: return
                    val json = p.args.getOrNull(3) as? JSONObject ?: return
                    synchronized(this@MiniProgramVideoAds8080) {
                        // Bind only after native initialization succeeds. View reuse with
                        // default/unknown/live data has already cleared the old binding.
                        if (!closed && json.optString("scene") == "ad" && !json.optBoolean("live", false)) adViews[view] = Unit
                    }
                }
            }))
            stage = "$CALLBACK.a"
            hooks.add(HookRegistry.get().hook(dispatch, guarded { p ->
                if (!timeUpdate.isInstance(p.args.getOrNull(0))) return@guarded
                if (!SkipMiniProgramVideoAdsFeature.isEnabled(context)) return@guarded
                val view = KavaReflector.readFieldOrThrow(source, p.thisObject) ?: return@guarded
                if (KavaReflector.readFieldOrThrow(activeCallback, view) !== p.thisObject) return@guarded
                val json = p.args.getOrNull(1) as? JSONObject ?: return@guarded
                val duration = (json.opt("duration") as? Number)?.toDouble() ?: return@guarded
                val position = (json.opt("position") as? Number)?.toDouble() ?: return@guarded
                if (!duration.isFinite() || duration <= 0.0 || !position.isFinite() || position < 0.0) return@guarded
                // Retain the existing skip protocol, but only on the confirmed ad source,
                // before either legacy or common JS binding receives the original event.
                synchronized(this) {
                    if (!closed && adViews.containsKey(view)) {
                        json.put("position", maxOf(60.0, duration))
                        json.put("duration", 1)
                    }
                }
            }))
            stage = "$CALLBACK.onDestroy"
            hooks.add(HookRegistry.get().hook(destroy, guarded { p ->
                val view = KavaReflector.readFieldOrThrow(source, p.thisObject)
                if (KavaReflector.readFieldOrThrow(activeCallback, view) === p.thisObject) {
                    synchronized(this) { adViews.remove(view) }
                }
            }))
            installed = true
            HLog.i("$TAG 8.0.80/3220 ad video source installed")
            true
        } catch (error: Throwable) {
            releaseHooks()
            adViews.clear()
            runCatching { logger("$TAG 8.0.80/3220 stage=$stage install failed", error) }
            false
        }
    }

    private fun guarded(action: (XC_MethodHook.MethodHookParam) -> Unit) = object : XC_MethodHook() {
        override fun beforeHookedMethod(param: MethodHookParam) {
            if (synchronized(this@MiniProgramVideoAds8080) { closed }) return
            try { action(param) } catch (error: Throwable) {
                val report = synchronized(this@MiniProgramVideoAds8080) {
                    if (reportedError) false else { reportedError = true; true }
                }
                if (report) runCatching { logger("$TAG 8.0.80/3220 native video callback failed", error) }
            }
        }
    }

    private fun releaseHooks() {
        hooks.asReversed().forEach { handle ->
            runCatching { HookRegistry.get().unhook(handle) }
                .onFailure { error -> runCatching { logger("$TAG 8.0.80/3220 source unhook failed", error) } }
        }
        hooks.clear()
        installed = false
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        adViews.clear()
        releaseHooks()
    }

    companion object {
        private const val TAG = "[Hchat:MiniProgramVideoAds]"
        private const val INSERT = "com.tencent.mm.plugin.appbrand.jsapi.video.jsapi.a"
        private const val COMPONENT = "com.tencent.mm.plugin.appbrand.jsapi.t"
        private const val VIDEO = "com.tencent.mm.plugin.appbrand.jsapi.video.AppBrandVideoView"
        private const val CALLBACK = "pk1.p"
        private const val EVENT = "com.tencent.mm.plugin.appbrand.jsapi.t5"
        private const val TIME_UPDATE = "pk1.n"

        fun matches(context: Context): Boolean = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName == "8.0.80" && info.versionCode == 3220
        }.getOrDefault(false)
    }
}
