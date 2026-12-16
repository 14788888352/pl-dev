package t.mma.hooks.items.backgroundbeauty

import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap

class MeEntryVisibilityFeature : BaseFeature() {
    private var runtime: MeEntryVisibilityRuntime? = null
    private var extraRuntime: ExtraEntryVisibilityRuntime? = null
    override fun featureId() = ID
    override fun name() = "隐藏条目"
    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(MeEntryVisibilitySettingsProvider())
    }
    override fun onFeatureInstall(context: FeatureContext) {
        val installed = MeEntryVisibilityRuntime(context)
        runtime = installed
        installed.install()
        extraRuntime = ExtraEntryVisibilityRuntime(context).also { it.install() }
    }
    override fun onFeatureDestroy(context: FeatureContext) {
        extraRuntime?.destroy()
        extraRuntime = null
        runtime?.destroy()
        runtime = null
    }
    companion object { const val ID = "me_entry_visibility" }
}

internal class MeEntryVisibilityRuntime(private val context: FeatureContext) {
    private val prefs = HchatStorage.preferences(context.hostContext(), BackgroundBeautySettings.PREFS_NAME)
    private val main = Handler(Looper.getMainLooper())
    private val ownedHooks = mutableListOf<XC_MethodHook.Unhook>()
    private val resources = t.mma.hooks.core.FeatureResourceScope { HLog.e("$TAG 资源释放失败", it) }
    private val meEntryAdapters = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val meEntryOverlays = IdentityHashMap<Any, Set<String>>()
    @Volatile private var requestedMeHiddenKeys = MeEntryVisibility.hiddenKeys { prefs.getBoolean(it, false) }
    private var installed = false
    @Volatile private var destroyed = false
    private var meEntryFailureLogged = false
    @Volatile private var meEntryHostVersion = "unknown"
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!destroyed && (key == null || MeEntryVisibility.Entry.values().any { it.key == key })) {
            requestedMeHiddenKeys = MeEntryVisibility.hiddenKeys { prefs.getBoolean(it, false) }
            main.post {
                if (!destroyed) {
                    installMeEntryVisibility()
                    meEntryAdapters.toList().forEach { refreshMeEntries(it) }
                }
            }
        }
    }
    @Synchronized
    fun install() {
        if (destroyed) return
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        resources.register { prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener) }
        installMeEntryVisibility()
    }
    @Synchronized
    fun destroy() {
        if (destroyed) return
        destroyed = true
        resources.close()
        main.removeCallbacksAndMessages(null)
        ownedHooks.clear()
        meEntryAdapters.toList().forEach { refreshMeEntries(it, restoring = true) }
        meEntryAdapters.clear()
        meEntryOverlays.clear()
    }
    // Verified 8.0.78/3180 and 8.0.80/3220: MoreTabUI.s owns g0; q() builds visible
    // rows from e/f minus g, then merges empty categories. Only its adapters are filtered.
    @Synchronized
    private fun installMeEntryVisibility() {
        if (installed || destroyed || requestedMeHiddenKeys.isEmpty()) return
        val versionInfo = WeChatApis.version() ?: return
        val versionName = versionInfo.versionName()
        val versionCode = versionInfo.versionCode()
        if (!((versionName == "8.0.78" && versionCode == 3180L) ||
                (versionName == "8.0.80" && versionCode == 3220L))) return
        meEntryHostVersion = "$versionName/$versionCode"
        val adapterClass = KavaReflector.loadClass("com.tencent.mm.ui.base.preference.g0", context.hostClassLoader()) ?: return
        val fragmentClass = KavaReflector.loadClass(ME_FRAGMENT, context.hostClassLoader()) ?: return
        val rebuild = KavaReflector.findMethod(adapterClass, "q") ?: return
        val hiddenField = KavaReflector.findFieldRecursive(adapterClass, "g") ?: return
        val adapterField = KavaReflector.findFieldRecursive(fragmentClass, "s") ?: return
        val activityCreated = KavaReflector.findMethod(fragmentClass, "onActivityCreated", Bundle::class.java) ?: return
        val setHidden = KavaReflector.findMethod(adapterClass, "l", String::class.java, Boolean::class.javaPrimitiveType!!) ?: return
        try {
            check(rebuild.returnType == Void.TYPE && rebuild.parameterCount == 0 && rebuild.declaringClass == adapterClass &&
                !java.lang.reflect.Modifier.isStatic(rebuild.modifiers) && !java.lang.reflect.Modifier.isAbstract(rebuild.modifiers)) {
                "g0.q() 描述符变化: ${rebuild.toGenericString()}"
            }
            check(hiddenField.type == java.util.HashSet::class.java) {
                "g0.g 类型变化: ${hiddenField.type.name}"
            }
            check(adapterField.type.isAssignableFrom(adapterClass)) {
                "MoreTabUI.s 与 g0 类型不兼容: ${adapterField.type.name}"
            }
            check(activityCreated.returnType == Void.TYPE && activityCreated.declaringClass == fragmentClass &&
                !java.lang.reflect.Modifier.isStatic(activityCreated.modifiers) &&
                !java.lang.reflect.Modifier.isAbstract(activityCreated.modifiers)) {
                "MoreTabUI.onActivityCreated 描述符变化: ${activityCreated.toGenericString()}"
            }
            check(setHidden.returnType.name == "com.tencent.mm.ui.base.preference.CheckBoxPreference" &&
                setHidden.declaringClass == adapterClass && !java.lang.reflect.Modifier.isStatic(setHidden.modifiers) &&
                !java.lang.reflect.Modifier.isAbstract(setHidden.modifiers)) {
                "g0.l(String,boolean) 描述符变化: ${setHidden.toGenericString()}"
            }
        } catch (error: Throwable) {
            logMeEntryFailure(error)
            return
        }
        val onResume = KavaReflector.findMethod(fragmentClass, "onResume")?.takeIf {
            it.declaringClass == fragmentClass && it.returnType == Void.TYPE && it.parameterCount == 0 &&
                !java.lang.reflect.Modifier.isStatic(it.modifiers) && !java.lang.reflect.Modifier.isAbstract(it.modifiers)
        }
        val lifecycleMethods = listOfNotNull(activityCreated, onResume).distinct()
        if (lifecycleMethods.isEmpty()) return
        val attempt = mutableListOf<XC_MethodHook.Unhook>()
        try {
        attempt.add(HookRegistry.get().hook(rebuild, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (destroyed || requestedMeHiddenKeys.isEmpty() || param.thisObject !in meEntryAdapters) return
                try {
                    @Suppress("UNCHECKED_CAST")
                    val hidden = KavaReflector.readField(hiddenField, param.thisObject) as? MutableSet<String> ?: return
                    meEntryOverlays[param.thisObject] = MeEntryVisibility.overlay(hidden, requestedMeHiddenKeys)
                } catch (error: Throwable) { logMeEntryFailure(error) }
            }
            override fun afterHookedMethod(param: MethodHookParam) {
                val added = meEntryOverlays.remove(param.thisObject) ?: return
                try {
                    @Suppress("UNCHECKED_CAST")
                    val hidden = KavaReflector.readField(hiddenField, param.thisObject) as? MutableSet<String> ?: return
                    hidden.removeAll(added)
                } catch (error: Throwable) { logMeEntryFailure(error) }
            }
        }))
        lifecycleMethods.forEach { method ->
            attempt.add(HookRegistry.get().hook(method, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (destroyed || !fragmentClass.isInstance(param.thisObject)) return
                    val adapter = KavaReflector.readField(adapterField, param.thisObject)
                    if (adapter != null && adapterClass.isInstance(adapter)) {
                        meEntryAdapters.add(adapter)
                        refreshMeEntries(adapter)
                    }
                }
            }))
        }
        attempt.forEach { handle -> resources.register { HookRegistry.get().unhook(handle) } }
        ownedHooks.addAll(attempt)
        installed = true
        } catch (error: Throwable) {
            attempt.forEach { handle -> runCatching { HookRegistry.get().unhook(handle) } }
            logMeEntryFailure(error)
        }
    }
    private fun refreshMeEntries(adapter: Any, restoring: Boolean = false) {
        try {
            if (restoring) meEntryAdapters.remove(adapter)
            val method = KavaReflector.findMethod(adapter.javaClass, "q") ?: return
            KavaReflector.invokeOrThrow(method, adapter)
        } catch (error: Throwable) { logMeEntryFailure(error) }
    }

    private fun logMeEntryFailure(error: Throwable) {
        if (meEntryFailureLogged) return
        meEntryFailureLogged = true
        HLog.e("$TAG 微信$meEntryHostVersion 我页 g0.q()/g 条目过滤失败", error)
    }

    companion object {
        private const val TAG = "隐藏条目"
        private const val ME_FRAGMENT = "com.tencent.mm.ui.MoreTabUI"
    }
}
