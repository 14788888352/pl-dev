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
import t.mma.utils.KavaReflector as R

/**
 * Stops only ScreenShotShareService's shortcut presentation method.
 * Never intercepts screenshot detection, MediaStore, image sending or View/Window APIs.
 * The string anchors are read from the host dex, not from visible/localized text.
 */
internal class ScreenshotForwardRuntime(
    private val context: FeatureContext,
    private val logger: (String, Throwable?) -> Unit
) {
    private enum class HostProfile(val versionName: String, val versionCode: Long) {
        WX_8078("8.0.78", 3180L),
        WX_8080("8.0.80", 3220L);

        companion object {
            fun from(versionName: String, versionCode: Long): HostProfile? =
                entries.firstOrNull { it.versionName == versionName && it.versionCode == versionCode }
        }
    }
    private data class Located(
        val show: Method,
        val release: Method?,
        val provider: Boolean,
        val emptyProviderActions: List<*>? = null,
    )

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
        val located = locateShortcutMethods(allowDexSearch) ?: return false
        val method = located.show
        return runCatching {
            val handle = HookRegistry.get().hook(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (resources.isClosed() || param.method != method) return
                    // Failed/missing settings always preserve the complete original host path.
                    if (!runCatching { ScreenshotForwardSettings.isEnabled(context.hostContext()) }.getOrDefault(false)) return
                    val service = param.thisObject?.takeIf { method.declaringClass.isInstance(it) } ?: return
                    if (located.provider) {
                        // 8.0.80 collects actions from independent providers. Its native
                        // aggregator keeps other providers and releases the common screenshot
                        // session itself when the combined action list is empty.
                        val request = param.args?.singleOrNull() ?: return
                        if (!method.parameterTypes[0].isInstance(request)) return
                        val idMethod = R.findMethodRecursive(service.javaClass, "getId")
                            ?.takeIf { it.returnType == String::class.java && it.parameterCount == 0 && !R.isStatic(it) }
                            ?: return
                        if (runCatching { R.invokeOrThrow(idMethod, service) as? String }.getOrNull() != SCREENSHOT_SHARE_PROVIDER_ID) return
                        param.result = located.emptyProviderActions ?: return
                        return
                    }
                    val activity = param.args?.firstOrNull() as? Activity ?: return
                    // The caller already bound a screenshot OverlayScope/Window.Callback.
                    // Use its precise native cleanup, which preserves any active BottomSheet.
                    // If cleanup fails, keep the native path instead of stranding that state.
                    val release = located.release ?: return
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

    private fun locateShortcutMethods(allowDexSearch: Boolean): Located? {
        val profile = hostProfile() ?: return null
        val emptyProviderActions = if (profile == HostProfile.WX_8080) {
            nativeEmptyProviderActions(context.hostClassLoader()) ?: return null
        } else null
        val key = DexMethodCache.runtimeKey(context.hostContext(), context.hostClassLoader())
            .takeIf { it.isNotBlank() }?.let { "$it|$CACHE_SCHEMA" }.orEmpty()
        val cached = DexMethodCache.load(methodPrefs, key, context.hostClassLoader(), CACHE_METHOD)
        val cachedRelease = DexMethodCache.load(methodPrefs, key, context.hostClassLoader(), CACHE_RELEASE)
        if (profile == HostProfile.WX_8078 && cached != null && cachedRelease != null &&
            isShortcutMethod(cached) && isReleaseMethod(cachedRelease, cached.declaringClass)) {
            return Located(cached, cachedRelease, provider = false)
        }
        if (profile == HostProfile.WX_8080 && cached != null && isProviderMethod(cached, context.hostClassLoader())) {
            return Located(cached, null, provider = true, emptyProviderActions = emptyProviderActions)
        }
        DexMethodCache.clear(methodPrefs, key, CACHE_METHOD)
        DexMethodCache.clear(methodPrefs, key, CACHE_RELEASE)
        if (!allowDexSearch) return null
        if (profile == HostProfile.WX_8080) {
            val provider = runCatching { locate8080Provider() }.getOrElse {
                logger("定位 8.0.80 截图动作 provider 失败", it)
                null
            } ?: return null
            DexMethodCache.save(methodPrefs, key, CACHE_METHOD, provider)
            return Located(provider, null, provider = true, emptyProviderActions = emptyProviderActions)
        }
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
                Located(method, release, provider = false)
            }
        }.getOrElse {
            logger("定位转发截图快捷入口失败", it)
            null
        } ?: return null
        DexMethodCache.save(methodPrefs, key, CACHE_METHOD, pair.show)
        DexMethodCache.save(methodPrefs, key, CACHE_RELEASE, pair.release)
        return pair
    }

    private fun hostProfile(): HostProfile? = runCatching {
        val host = context.hostContext()
        val info = host.packageManager.getPackageInfo(host.packageName, 0)
        @Suppress("DEPRECATION")
        val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        HostProfile.from(info.versionName.orEmpty(), code)
    }.getOrElse {
        logger("读取截图宿主版本失败", it)
        null
    }

    private fun locate8080Provider(): Method {
        val loader = context.hostClassLoader()
        val owner = R.loadClass(WX_8080_PROVIDER_OWNER, loader)
            ?: error("8.0.80 截图 provider 类缺失")
        return R.declaredMethods(owner).singleOrNull { isProviderMethod(it, loader) }
            ?: error("8.0.80 截图 provider 方法不唯一或签名变化")
    }

    private fun nativeEmptyProviderActions(loader: ClassLoader): List<*>? = runCatching {
        val owner = R.loadClass(WX_8080_EMPTY_ACTIONS_OWNER, loader) ?: return null
        val field = R.findFieldRecursive(owner, WX_8080_EMPTY_ACTIONS_FIELD)
            ?.takeIf { it.type == owner && R.isStatic(it) } ?: return null
        (R.readField(field, null as Any?) as? List<*>)?.takeIf { it.isEmpty() }
    }.getOrNull()

    internal companion object {
        private const val CACHE_SCHEMA = "screenshot_forward_shortcut_v2"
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
        private const val WX_8080_PROVIDER_OWNER = "com.tencent.mm.ui.feature.api.screenshot.u0"
        private const val WX_8080_REQUEST_OWNER = "zs5.w"
        private const val WX_8080_EMPTY_ACTIONS_OWNER = "qa6.q0"
        private const val WX_8080_EMPTY_ACTIONS_FIELD = "d"
        private const val SCREENSHOT_SHARE_PROVIDER_ID = "screenshot_share"

        internal fun isProviderMethod(method: Method, loader: ClassLoader): Boolean {
            val parameters = method.parameterTypes
            val request = R.loadClass(WX_8080_REQUEST_OWNER, loader) ?: return false
            val idMethod = R.findMethodRecursive(method.declaringClass, "getId") ?: return false
            return method.declaringClass.name == WX_8080_PROVIDER_OWNER && method.name == "a" &&
                Modifier.isPublic(method.modifiers) && method.returnType == java.util.List::class.java &&
                parameters.size == 1 && parameters[0] == request &&
                !Modifier.isStatic(method.modifiers) && !Modifier.isAbstract(method.modifiers) &&
                !Modifier.isNative(method.modifiers) && idMethod.returnType == String::class.java &&
                idMethod.parameterCount == 0 && !Modifier.isStatic(idMethod.modifiers) && !Modifier.isAbstract(idMethod.modifiers)
        }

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
