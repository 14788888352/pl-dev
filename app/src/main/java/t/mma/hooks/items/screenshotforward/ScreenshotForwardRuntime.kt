package t.mma.hooks.items.screenshotforward

import android.app.Activity
import android.view.View
import de.robv.android.xposed.XC_MethodHook
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.FeatureResourceScope
import t.mma.hooks.core.HookRegistry
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Stops only ScreenShotShareService's shortcut presentation method.
 * Never intercepts screenshot detection, MediaStore, image sending or View/Window APIs.
 * The string anchors are read from the host dex, not from visible/localized text.
 */
internal class ScreenshotForwardRuntime(
    private val context: FeatureContext,
    private val logger: (String, Throwable?) -> Unit
) {
    private val methodPrefs = DexMethodCache.prefs(
        context.hostContext(), "Hchat_hide_screenshot_forward_method_cache"
    )
    private val resources = FeatureResourceScope { logger("转发截图资源释放失败", it) }
    private var installed = false

    @Synchronized
    fun destroy() {
        resources.close()
        installed = false
    }

    @Synchronized
    fun install(allowDexSearch: Boolean): Boolean {
        if (resources.isClosed()) return false
        if (installed) return true
        val (method, release) = locateShortcutMethods(allowDexSearch) ?: return false
        return runCatching {
            val handle = HookRegistry.get().hook(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (resources.isClosed() || param.method != method) return
                    // Failed/missing settings always preserve the complete original host path.
                    if (!runCatching { ScreenshotForwardSettings.isEnabled(context.hostContext()) }.getOrDefault(false)) return
                    val service = param.thisObject?.takeIf { method.declaringClass.isInstance(it) } ?: return
                    val activity = param.args?.firstOrNull() as? Activity ?: return
                    // The caller already bound a screenshot OverlayScope/Window.Callback.
                    // Use its precise native cleanup, which preserves any active BottomSheet.
                    // If cleanup fails, keep the native path instead of stranding that state.
                    runCatching { release.invoke(service, activity) }.onSuccess {
                        param.result = null
                    }.onFailure { logger("回收转发截图快捷入口资源失败", it) }
                }
            })
            resources.register { HookRegistry.get().unhook(handle) }
            installed = true
            true
        }.getOrElse {
            logger("转发截图快捷入口 Hook 安装失败", it)
            false
        }
    }

    private fun locateShortcutMethods(allowDexSearch: Boolean): Pair<Method, Method>? {
        val key = DexMethodCache.runtimeKey(context.hostContext(), context.hostClassLoader())
            .takeIf { it.isNotBlank() }?.let { "$it|$CACHE_SCHEMA" }.orEmpty()
        val cached = DexMethodCache.load(methodPrefs, key, context.hostClassLoader(), CACHE_METHOD)
        val cachedRelease = DexMethodCache.load(methodPrefs, key, context.hostClassLoader(), CACHE_RELEASE)
        if (cached != null && cachedRelease != null && isShortcutMethod(cached) &&
            isReleaseMethod(cachedRelease, cached.declaringClass)) return cached to cachedRelease
        DexMethodCache.clear(methodPrefs, key, CACHE_METHOD)
        DexMethodCache.clear(methodPrefs, key, CACHE_RELEASE)
        if (!allowDexSearch) return null
        val pair = runCatching {
            context.dexKitManager().withCurrentBridge { bridge ->
                val methods = bridge.findMethod(FindMethod().apply {
                    matcher(MethodMatcher().apply {
                        usingEqStrings(SERVICE_TAG, TONGUE_WINDOW, MASK_WINDOW, FORWARD_BUTTON)
                    })
                }).mapNotNull { data ->
                    runCatching { data.getMethodInstance(context.hostClassLoader()) }.getOrNull()
                }.filter(::isShortcutMethod).distinct()
                // No broad fallback: ambiguous/new host implementations keep native behavior.
                val method = methods.singleOrNull() ?: return@withCurrentBridge null
                val releases = bridge.findMethod(FindMethod().apply {
                    matcher(MethodMatcher().apply { usingEqStrings(SERVICE_TAG, RELEASE_KEEP_SHEET) })
                }).mapNotNull { data ->
                    runCatching { data.getMethodInstance(context.hostClassLoader()) }.getOrNull()
                }.filter { isReleaseMethod(it, method.declaringClass) }.distinct()
                val release = releases.singleOrNull() ?: return@withCurrentBridge null
                method to release
            }
        }.getOrElse {
            logger("定位转发截图快捷入口失败", it)
            null
        } ?: return null
        DexMethodCache.save(methodPrefs, key, CACHE_METHOD, pair.first)
        DexMethodCache.save(methodPrefs, key, CACHE_RELEASE, pair.second)
        return pair
    }

    internal companion object {
        private const val CACHE_SCHEMA = "screenshot_forward_shortcut_v1"
        private const val CACHE_METHOD = "show_screenshot_shortcut"
        private const val CACHE_RELEASE = "release_shortcut_without_bottom_sheet"
        private const val RELEASE_KEEP_SHEET = "releaseActiveSessionIfNoBottomSheet, keep active BottomSheet"

        internal fun isReleaseMethod(method: Method, owner: Class<*>): Boolean =
            method.declaringClass == owner && method.returnType == Void.TYPE &&
                method.parameterTypes.contentEquals(arrayOf(Activity::class.java)) &&
                !Modifier.isStatic(method.modifiers) && !Modifier.isAbstract(method.modifiers) &&
                !Modifier.isNative(method.modifiers)
        private const val SERVICE_TAG = "MicroMsg.ScreenShotShareService"
        private const val TONGUE_WINDOW = "com.tencent.mm/.ScreenShotShareTongue"
        private const val MASK_WINDOW = "com.tencent.mm/.ScreenShotShareMask"
        private const val FORWARD_BUTTON = "forward_screenshot_btn"

        internal fun isShortcutMethod(method: Method): Boolean {
            val parameters = method.parameterTypes
            return method.declaringClass.name.startsWith("com.tencent.mm.ui.feature.api.screenshot.") &&
                method.returnType == Void.TYPE && parameters.size == 3 &&
                parameters[0] == Activity::class.java &&
                parameters[1].isInterface && parameters[1].name.startsWith("com.tencent.mm.ui.screenshot.") &&
                parameters[2] == View.OnClickListener::class.java &&
                !Modifier.isStatic(method.modifiers) && !Modifier.isAbstract(method.modifiers) &&
                !Modifier.isNative(method.modifiers)
        }
    }
}
