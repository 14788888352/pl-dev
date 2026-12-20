package t.mma.hooks.items.dpioverride

import android.content.Context
import android.content.SharedPreferences
import android.util.DisplayMetrics
import de.robv.android.xposed.XC_MethodHook
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.OwnedHooks
import t.mma.hooks.core.PreferenceRuntimeOwner
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicInteger

object DpiOverrideSettings {
    const val PREFS_NAME = "Hchat_dpi_override_config"
    const val KEY_ENABLE = "dpi_override_enable"
    const val KEY_DPI = "dpi_override_value"
    const val DEFAULT_ENABLE = false
    const val DEFAULT_DPI = 360

    fun preferences(context: Context) = HchatStorage.preferences(context, PREFS_NAME)

    // An explicit zero is the old “follow system” option, not a missing value.
    fun activeDpi(prefs: SharedPreferences): Int =
        if (prefs.getBoolean(KEY_ENABLE, DEFAULT_ENABLE)) prefs.getInt(KEY_DPI, DEFAULT_DPI) else 0

    fun isEnabled(context: Context): Boolean = activeDpi(preferences(context)) > 0

    fun save(prefs: SharedPreferences, enabled: Boolean, input: String): Boolean {
        if (!input.all { it.isDigit() }) return false
        val dpi = input.toIntOrNull()?.takeIf { it > 0 } ?: return false
        prefs.edit().putBoolean(KEY_ENABLE, enabled).putInt(KEY_DPI, dpi).apply()
        return true
    }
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
        val prefs = DpiOverrideSettings.preferences(context.hostContext())
        val loader = context.hostClassLoader()
        val owner = PreferenceRuntimeOwner(
            prefs = prefs,
            keys = setOf(DpiOverrideSettings.KEY_ENABLE, DpiOverrideSettings.KEY_DPI),
            enabled = { DpiOverrideSettings.activeDpi(prefs) > 0 },
            create = { resources ->
                val runtime = takeEarly(loader) ?: DpiOverrideRuntime(context.hostContext(), loader)
                resources.register { runtime.close() }
                if (!runtime.installCached()) {
                    val ticket = DexInstallScheduler.installation(ID, name(), DexInstallScheduler.Stage.EARLY)
                    resources.register { ticket.close() }
                    ticket.schedule { runtime.resolveAndInstall(context) }
                }
            },
            onError = { logError("微信 DPI 修改启停失败", it) }
        )
        synchronized(Companion) { managed = true }
        trackResource { synchronized(Companion) { managed = false } }
        trackResource { owner.close() }
        try {
            owner.start()
        } finally {
            // A disabled setting or a failed listener registration must not leave early hooks behind.
            destroyEarlyRuntimes()
        }
    }

    companion object {
        const val ID = "dpi_override"
        private var early: DpiOverrideRuntime? = null
        private var managed = false

        /** Attach runs on the host startup thread. Never open a bridge or scan dex here. */
        @JvmStatic
        @Synchronized
        fun installEarly(context: Context, classLoader: ClassLoader?): Boolean {
            if (managed || classLoader == null) return false
            if (!DpiOverrideSettings.isEnabled(context)) {
                destroyEarlyRuntimes()
                return false
            }
            val runtime = takeEarly(classLoader) ?: DpiOverrideRuntime(context, classLoader)
            early = runtime
            return runtime.installCached()
        }

        @Synchronized
        private fun takeEarly(loader: ClassLoader): DpiOverrideRuntime? {
            val runtime = early ?: return null
            early = null
            if (runtime.loader === loader) return runtime
            runtime.close()
            return null
        }

        @JvmStatic
        @Synchronized
        fun destroyEarlyRuntimes() {
            early?.close()
            early = null
        }
    }
}

private class DpiOverrideRuntime(private val context: Context, val loader: ClassLoader) : AutoCloseable {
    private val prefs = DpiOverrideSettings.preferences(context)
    private val cache = DexMethodCache.prefs(context, "Hchat_dpi_override_method_cache")
    private fun runtimeKey() = DexMethodCache.runtimeKey(context, loader)
    private val failures = AtomicInteger()
    private val hooks = OwnedHooks { report("Hook 注册或释放", it) }
    private var densityInstalled = false
    private var tabInstalled = false

    override fun close() = hooks.close()

    fun installCached(): Boolean {
        if (hooks.isClosed()) return false
        if (!densityInstalled) {
            val method = DexMethodCache.load(cache, runtimeKey(), loader, CACHE_METRICS)
                ?.takeIf { isMetricsMethod(it) } ?: return false
            densityInstalled = hookDensity(method)
        }
        return installTabIfNeeded()
    }

    fun resolveAndInstall(context: FeatureContext): Boolean {
        if (hooks.isClosed()) return false
        if (!densityInstalled) {
            val scanKey = runtimeKey()
            val method = runCatching {
                context.dexKitManager().withCurrentBridge { bridge ->
                    val matches = bridge.findMethod(FindMethod().apply {
                        matcher(MethodMatcher().apply {
                            declaredClass(ClassMatcher().apply {
                                usingEqStrings("MicroMsg.MMDensityManager", "screenResolution_target_field")
                            })
                            modifiers = Modifier.PUBLIC
                            returnType = DisplayMetrics::class.java.name
                            paramCount = 0
                            addInvoke(MethodMatcher().apply { returnType = "boolean" })
                        })
                    })
                    check(matches.size == 1) { "候选数量=${matches.size}" }
                    matches.single().getMethodInstance(loader).also { check(isMetricsMethod(it)) }
                }
            }.getOrElse {
                report("DexKit 定位 MMDensityManager.()DisplayMetrics", it)
                return false
            }
            // A hot patch may have replaced the host while the background scan was running.
            if (hooks.isClosed() || runtimeKey() != scanKey) return false
            DexMethodCache.save(cache, scanKey, CACHE_METRICS, method)
            densityInstalled = hookDensity(method)
        }
        return installTabIfNeeded()
    }

    private fun isMetricsMethod(method: Method): Boolean = KavaReflector.isPublic(method) &&
        method.parameterCount == 0 && method.returnType == DisplayMetrics::class.java

    private fun hookDensity(method: Method): Boolean = hooks.hook(method, object : XC_MethodHook() {
        @Suppress("DEPRECATION")
        override fun afterHookedMethod(param: MethodHookParam) {
            if (hooks.isClosed()) return
            val metrics = param.result as? DisplayMetrics ?: return
            val dpi = DpiOverrideSettings.activeDpi(prefs)
            if (dpi <= 0) return
            val fontScale = metrics.scaledDensity / metrics.density
            metrics.density = dpi / 160f
            metrics.densityDpi = dpi
            metrics.scaledDensity = metrics.density * fontScale
        }
    }) != null

    private fun installTabIfNeeded(): Boolean {
        if (!densityInstalled || hooks.isClosed()) return false
        if (tabInstalled) return true
        val tab = KavaReflector.loadClass(TAB_ICON, loader)
        val method = KavaReflector.declaredMethods(tab).firstOrNull {
            it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType))
        }
        val scale = KavaReflector.declaredFields(tab).firstOrNull {
            !KavaReflector.isStatic(it) && it.type == Float::class.javaPrimitiveType
        }
        if (method == null || scale == null) {
            report("定位 $TAB_ICON.(int,int,int,boolean) 或实例 float 字段", null)
            return false
        }
        tabInstalled = hooks.hook(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (hooks.isClosed()) return
                val dpi = DpiOverrideSettings.activeDpi(prefs)
                if (dpi <= 0) return
                if (!KavaReflector.writeField(scale, param.thisObject, dpi * 1.1666666f / 400.0f)) {
                    report("写入 $TAB_ICON.${scale.name}", null)
                }
            }
        }) != null
        return tabInstalled
    }

    private fun report(stage: String, error: Throwable?) {
        val count = failures.incrementAndGet()
        if (count <= 3 || count % 50 == 0) {
            HLog.e("[Hchat:dpi_override] $stage 失败，宿主=${runtimeKey()}，次数=$count", error)
        }
    }

    private companion object {
        const val CACHE_METRICS = "mm_density_metrics_v1"
        const val TAB_ICON = "com.tencent.mm.ui.TabIconView"
    }
}
