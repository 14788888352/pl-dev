package t.mma.hooks.items.dpioverride

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import android.util.DisplayMetrics
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.core.PreferenceRuntimeOwner
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

object DpiOverrideSettings {
    const val PREFS_NAME = "Hchat_dpi_override_config"
    const val KEY_ENABLE = "dpi_override_enable"
    const val KEY_DPI = "dpi_override_value"
    const val DEFAULT_ENABLE = false
    const val DEFAULT_DPI = 0
    const val MIN_DPI = 120
    const val MAX_DPI = 640

    fun preferences(context: Context) = HchatStorage.preferences(context, PREFS_NAME)

    fun isEnabled(context: Context): Boolean {
        val prefs = preferences(context)
        return prefs.getBoolean(KEY_ENABLE, DEFAULT_ENABLE) &&
            normalizeDpi(prefs.getInt(KEY_DPI, DEFAULT_DPI)) > 0
    }

    fun normalizeDpi(value: Int): Int =
        if (value == DEFAULT_DPI) DEFAULT_DPI else value.coerceIn(MIN_DPI, MAX_DPI)
}

class DpiOverrideSettingsProvider : SimpleFeatureSettingsProvider(
    DpiOverrideFeature.ID,
    "微信 DPI 修改",
    "调整微信页面显示密度，不修改系统 DPI；重启微信后完整生效",
    FeatureSettingsProvider.CATEGORY_ENHANCE,
    true
)

class DpiOverrideFeature : BaseFeature() {
    override fun featureId(): String = ID
    override fun name(): String = "微信 DPI 修改"
    override fun isEnabled(context: FeatureContext): Boolean = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(DpiOverrideSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val owner = PreferenceRuntimeOwner(
            prefs = DpiOverrideSettings.preferences(context.hostContext()),
            keys = setOf(DpiOverrideSettings.KEY_ENABLE, DpiOverrideSettings.KEY_DPI),
            enabled = { DpiOverrideSettings.isEnabled(context.hostContext()) },
            create = { resources ->
                val runtime = DpiOverrideRuntime(context.hostContext(), ::logError)
                resources.register { runtime.destroy() }
                runtime.install()
            },
            onError = { logError("微信 DPI 修改启停失败", it) },
            restartOnChange = true
        )
        trackResource { owner.close() }
        owner.start()
    }

    companion object {
        const val ID = "dpi_override"
    }
}

/** Only density-related fields are changed; orientation, locale and font scale remain native. */
internal object DpiOverrideGeometry {
    fun configuration(source: Configuration, dpi: Int): Configuration = Configuration(source).apply {
        val oldDpi = source.densityDpi
        densityDpi = dpi
        screenWidthDp = rescale(source.screenWidthDp, oldDpi, dpi)
        screenHeightDp = rescale(source.screenHeightDp, oldDpi, dpi)
        smallestScreenWidthDp = rescale(source.smallestScreenWidthDp, oldDpi, dpi)
    }

    fun metrics(source: DisplayMetrics, dpi: Int, fontScale: Float): DisplayMetrics =
        DisplayMetrics().also { result ->
            result.setTo(source)
            result.densityDpi = dpi
            result.density = dpi / 160f
            val scale = if (source.density > 0f && source.scaledDensity > 0f) {
                source.scaledDensity / source.density
            } else fontScale.takeIf { it > 0f } ?: 1f
            result.scaledDensity = result.density * scale
            // xdpi/ydpi describe physical pixels, not UI density.
        }

    private fun rescale(dp: Int, oldDpi: Int, newDpi: Int): Int =
        if (dp > 0 && oldDpi > 0) ((dp.toLong() * oldDpi + newDpi / 2) / newDpi).toInt()
            .coerceAtLeast(1) else dp
}

/** Feature-local Resources ownership, Android public ABI hooks, no system settings write. */
internal class DpiOverrideRuntime(
    private val hostContext: Context,
    private val logger: (String, Throwable?) -> Unit
) {
    private val lock = Any()
    private val owned = Collections.newSetFromMap(WeakHashMap<Resources, Boolean>())
    private val hooks = ArrayList<XC_MethodHook.Unhook>()
    private val updateDepth = ThreadLocal.withInitial { 0 }
    private val targetDpi = DpiOverrideSettings.normalizeDpi(
        DpiOverrideSettings.preferences(hostContext).getInt(
            DpiOverrideSettings.KEY_DPI, DpiOverrideSettings.DEFAULT_DPI
        )
    )
    @Volatile private var closed = false
    private var installed = false
    private var failures = 0

    @Synchronized
    fun install() {
        if (closed || installed) return
        check(targetDpi > 0) { "目标 DPI 未设置" }
        installed = true
        try {
        // Hook exact public SDK methods. The depth guard handles overload delegation.
        ownHook(Resources::class.java.getMethod(
            "updateConfiguration", Configuration::class.java, DisplayMetrics::class.java
        ), object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (closed || (updateDepth.get() ?: 0) > 0) return
                val resource = param.thisObject as? Resources ?: return
                if (!synchronized(lock) { resource in owned }) return
                val source = param.args.getOrNull(0) as? Configuration ?: return
                val metrics = param.args.getOrNull(1) as? DisplayMetrics ?: resource.displayMetrics
                if (source.densityDpi > 0 && source.densityDpi != targetDpi) {
                    rememberOriginal(resource, source.densityDpi)
                }
                param.args[0] = DpiOverrideGeometry.configuration(source, targetDpi)
                param.args[1] = DpiOverrideGeometry.metrics(metrics, targetDpi, source.fontScale)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                if (closed || (updateDepth.get() ?: 0) > 0) return
                val resource = param.thisObject as? Resources ?: return
                if (!synchronized(lock) { resource in owned }) return
                applySafely(resource)
            }
        })
        val beforeCreate = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val activity = param.args.getOrNull(0) as? Activity ?: return
                if (activity.packageName != hostContext.packageName) return
                applySafely(activity.resources)
            }
        }
        Instrumentation::class.java.declaredMethods.filter {
            it.name == "callActivityOnCreate" && it.parameterTypes.size in 2..3 &&
                it.parameterTypes[0] == Activity::class.java && it.parameterTypes[1] == Bundle::class.java
        }.forEach { ownHook(it, beforeCreate) }
        // Existing pages are refreshed on resume as well as new pages before onCreate.
        ownHook(Activity::class.java.getDeclaredMethod("onResume"), object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val activity = param.thisObject as? Activity ?: return
                if (activity.packageName == hostContext.packageName) applySafely(activity.resources)
            }
        })
        apply(hostContext.resources)
        WeChatApis.currentActivity()?.currentActivity()?.let { activity ->
            if (activity.packageName == hostContext.packageName) apply(activity.resources)
        }
        } catch (error: Throwable) {
            destroy()
            throw error
        }
    }

    @Synchronized
    fun destroy() {
        if (closed) return
        closed = true
        installed = false
        hooks.asReversed().forEach { hook ->
            runCatching { HookRegistry.get().unhook(hook) }
                .onFailure { report("释放微信 DPI Hook 失败", it) }
        }
        hooks.clear()
        val snapshot = synchronized(lock) { owned.toList().also { owned.clear() } }
        for (resource in snapshot) {
            // Keep the original on failure; a subsequent enable/disable can retry.
            val original = synchronized(ORIGINALS) { ORIGINALS[resource] } ?: continue
            runCatching { update(resource, original) }
                .onSuccess { synchronized(ORIGINALS) { ORIGINALS.remove(resource) } }
                .onFailure { report("恢复微信原始 DPI 失败", it) }
        }
    }

    private fun ownHook(method: Method, callback: XC_MethodHook) {
        hooks.add(HookRegistry.get().hook(method, callback))
    }

    private fun applySafely(resource: Resources) {
        if (closed) return
        runCatching { apply(resource) }.onFailure { report("应用微信 DPI 修改失败", it) }
    }

    private fun apply(resource: Resources) = synchronized(lock) {
        if (closed || resource === Resources.getSystem()) return@synchronized
        owned.add(resource)
        synchronized(ORIGINALS) {
            if (!ORIGINALS.containsKey(resource)) {
                val currentDpi = resource.configuration.densityDpi
                ORIGINALS[resource] = currentDpi.takeIf { it > 0 && it != targetDpi }
                    ?: Resources.getSystem().displayMetrics.densityDpi
            }
        }
        if (resource.configuration.densityDpi != targetDpi ||
            resource.displayMetrics.densityDpi != targetDpi) update(resource, targetDpi)
    }

    private fun rememberOriginal(resource: Resources, dpi: Int) = synchronized(ORIGINALS) {
        ORIGINALS[resource] = dpi
    }

    @Suppress("DEPRECATION")
    private fun update(resource: Resources, dpi: Int) {
        val depth = updateDepth.get() ?: 0
        updateDepth.set(depth + 1)
        try {
            val configuration = DpiOverrideGeometry.configuration(resource.configuration, dpi)
            val metrics = DpiOverrideGeometry.metrics(resource.displayMetrics, dpi, configuration.fontScale)
            resource.updateConfiguration(configuration, metrics)
        } finally {
            if (depth == 0) updateDepth.remove() else updateDepth.set(depth)
        }
    }

    private fun report(message: String, error: Throwable) {
        failures += 1
        if (failures <= 3 || failures % 50 == 0) logger("$message（第 $failures 次）", error)
    }

    private companion object {
        val ORIGINALS = WeakHashMap<Resources, Int>()
    }
}
