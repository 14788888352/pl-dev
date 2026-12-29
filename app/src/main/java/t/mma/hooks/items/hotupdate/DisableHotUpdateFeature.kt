package t.mma.hooks.items.hotupdate
import t.mma.utils.HLog

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import de.robv.android.xposed.XC_MethodHook
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.preferences.HchatStorage
import t.mma.utils.KavaReflector
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.HashSet

class DisableHotUpdateFeature : BaseFeature() {
    override fun featureId(): String = ID

    override fun name(): String = "屏蔽热更新"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(DisableHotUpdateSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        if (isTargetBuild(context.hostContext())) {
            observeTargetSetting(context)
            return
        }
        if (!isEnabled(context.hostContext())) return
        context.dexKitManager().withCurrentBridge { bridge ->
            install(context.hostContext(), context.hostClassLoader(), bridge)
        }
    }

    private fun observeTargetSetting(context: FeatureContext) {
        val host = context.hostContext()
        val loader = context.hostClassLoader()
        val prefs = HchatStorage.preferences(host, DisableHotUpdateSettings.PREFS_NAME)
        var active = true
        var installation: DexInstallScheduler.Installation? = null
        fun refresh() {
            synchronized(this) {
                if (!active) return
                if (!isEnabled(host)) {
                    installation?.close()
                    installation = null
                    return
                }
                if (installation != null) return
                val next = DexInstallScheduler.installation(
                    "$ID:8080:${System.identityHashCode(this)}:${loaderKey(loader)}",
                    "屏蔽热更新 8.0.80/3220",
                    DexInstallScheduler.Stage.EARLY
                )
                installation = next
                next.schedule {
                    synchronized(this) {
                        if (!active || installation !== next) false
                        else installTarget(host, loader)
                    }
                }
            }
        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == DisableHotUpdateSettings.KEY_ENABLE) refresh()
        }
        trackResource {
            synchronized(this) {
                active = false
                try {
                    prefs.unregisterOnSharedPreferenceChangeListener(listener)
                } finally {
                    installation?.close()
                    installation = null
                    releaseTargetHooks()
                }
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        refresh()
    }

    companion object {
        const val ID = "disable_hot_update"
        private const val TAG = "[Hchat:HotUpdate]"
        private const val TINKER_APP = "com.tencent.tinker.loader.app.TinkerApplication"
        private const val TINKER_LOADER = "com.tencent.tinker.loader.TinkerLoader"
        private const val TINKER_SYNC_RESPONSE = "com.tencent.mm.plugin.hp.util.TinkerSyncResponse"
        private const val PATCH_RESULT = "com.tencent.tinker.lib.service.PatchResult"
        private const val LEGACY_PATCH_SERVICE = "com.tencent.mm.hotpatch.LegacyTinkerCore\$PatchService"
        private const val CACHE_PREFS = "Hchat_hot_update_method_cache"
        private const val TARGET_VERSION = "8.0.80"
        private const val TARGET_VERSION_CODE = 3220L
        private const val TARGET_GUARDS = "[Lcom.tencent.tinker.loader.shareutil.Guard;"
        private const val TARGET_INTENT_UTIL = "com.tencent.tinker.loader.shareutil.ShareIntentUtil"
        private const val TARGET_SUBMIT_CLASS = "f56.b"
        private const val TARGET_LOADER_DESCRIPTOR =
            "Lcom/tencent/tinker/loader/TinkerLoader;->tryLoadPatchFilesInternal(Lcom/tencent/tinker/loader/app/TinkerApplication;Landroid/content/Intent;[Lcom/tencent/tinker/loader/shareutil/Guard;)V"
        private const val TARGET_SET_CODE_DESCRIPTOR =
            "Lcom/tencent/tinker/loader/shareutil/ShareIntentUtil;->setIntentReturnCode(Landroid/content/Intent;I)V"
        private const val TARGET_SUBMIT_DESCRIPTOR = "Lf56/b;->b(Ljava/lang/String;Ljava/lang/String;)I"
        private val RESPONSE_HANDLER_STRINGS = listOf(
            "null cannot be cast to non-null type com.tencent.mm.plugin.hp.util.TinkerSyncResponse",
            "onReceiveUpgradePatch. try to start apply",
            "verify patch signature failed, tinker."
        )
        private val RESPONSE_CONSUMER_STRINGS = listOf(
            "before commandNewApkMd5HardCode, response.newApkMd5 = ",
            ", response.fileMd5 = "
        )

        private val lateInstalledLoaders = HashSet<String>()
        private val targetHooks = HashMap<Method, XC_MethodHook.Unhook>()
        private val targetCallbackFailures = HashSet<String>()
        @Volatile private var targetHookEpoch = 0L

        /** Never substitute the main package's version for a clone's own build. */
        @JvmStatic
        fun isTargetBuild(context: Context?): Boolean {
            if (context == null) return false
            val packageName = context.packageName
            if (!packageName.startsWith("com.tencent.mm")) return false
            return runCatching {
                val info = context.packageManager.getPackageInfo(packageName, 0)
                val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    info.versionCode.toLong()
                }
                info.versionName == TARGET_VERSION && code == TARGET_VERSION_CODE
            }.onFailure {
                HLog.e("$TAG version=$TARGET_VERSION/$TARGET_VERSION_CODE stage=build_gate package=$packageName", it)
            }.getOrDefault(false)
        }

        @JvmStatic
        fun isEnabled(context: Context?): Boolean {
            if (context == null) return false
            val sp = HchatStorage.preferences(context, DisableHotUpdateSettings.PREFS_NAME)
            return sp.getBoolean(
                DisableHotUpdateSettings.KEY_ENABLE,
                DisableHotUpdateSettings.DEFAULT_ENABLE
            )
        }

        @JvmStatic
        fun install(context: Context?, classLoader: ClassLoader?, dexKit: DexKitBridge?): Boolean {
            return DexInstallScheduler.queryDexKit { installLocked(context, classLoader, dexKit) }
        }
        private fun installLocked(context: Context?, classLoader: ClassLoader?, dexKit: DexKitBridge?): Boolean {
            if (context == null || classLoader == null) return false
            if (isTargetBuild(context)) return installTarget(context, classLoader)
            if (dexKit == null || !isEnabled(context)) return false
            installEarly(context, classLoader)
            val key = loaderKey(classLoader)
            synchronized(this) {
                if (lateInstalledLoaders.contains(key)) return true
                val cache = DexMethodCache.prefs(context, CACHE_PREFS)
                val runtimeKey = DexMethodCache.runtimeKey(context, classLoader)
                hookSyncResponseConsumer(classLoader, dexKit, cache, runtimeKey)
                hookUpgradeResponse(classLoader, dexKit, cache, runtimeKey)
                hookManualUpdater(classLoader, dexKit, cache, runtimeKey)
                hookLegacyPatchService(classLoader)
                lateInstalledLoaders.add(key)
            }
            return true
        }

        @JvmStatic
        fun installEarly(context: Context?, classLoader: ClassLoader?): Boolean {
            if (context == null || classLoader == null || !isEnabled(context)) return false
            // Older builds retain their disabled early path. Historical (1,-7)
            // reports do not establish a causal link to Tinker return values.
            if (!isTargetBuild(context)) return false
            return hookTargetLoader(context, classLoader)
        }

        /** Exact 8.0.80/3220 profile: no DexKit, cached guesses or network hooks. */
        @JvmStatic
        fun installTarget(context: Context?, classLoader: ClassLoader?): Boolean {
            if (context == null || classLoader == null || !isTargetBuild(context) || !isEnabled(context)) return false
            val earlyReady = hookTargetLoader(context, classLoader)
            val submitReady = hookTargetSubmit(context, classLoader)
            return earlyReady && submitReady
        }

        private fun hookTargetLoader(context: Context, classLoader: ClassLoader): Boolean {
            val clazz = KavaReflector.loadClass(TINKER_LOADER, classLoader)
            val methods = KavaReflector.declaredMethods(clazz).filter { method ->
                method.name == "tryLoadPatchFilesInternal" &&
                    method.parameterTypes.size == 3 &&
                    method.parameterTypes[0].name == TINKER_APP &&
                    method.parameterTypes[1] == Intent::class.java &&
                    method.parameterTypes[2].name == TARGET_GUARDS &&
                    method.returnType == Void.TYPE &&
                    method.declaringClass == clazz &&
                    (KavaReflector.modifiers(method) and Modifier.PRIVATE) != 0 &&
                    !KavaReflector.isStatic(method) && !KavaReflector.isAbstract(method)
            }
            if (methods.size != 1) {
                targetFailure("early_resolve", TARGET_LOADER_DESCRIPTOR)
                return false
            }
            val intentUtilClass = KavaReflector.loadClass(TARGET_INTENT_UTIL, classLoader)
            val setCode = KavaReflector.findDeclaredMethod(
                intentUtilClass,
                "setIntentReturnCode", Intent::class.java, Integer.TYPE
            )
            if (setCode == null || setCode.returnType != Void.TYPE ||
                setCode.declaringClass != intentUtilClass ||
                !KavaReflector.isPublic(setCode) || !KavaReflector.isStatic(setCode) || KavaReflector.isAbstract(setCode)) {
                targetFailure("early_set_code_resolve", TARGET_SET_CODE_DESCRIPTOR)
                return false
            }
            return hookTargetMethod(context, methods.single(), "early", TARGET_LOADER_DESCRIPTOR) { param ->
                val intent = param.args.getOrNull(1) as? Intent
                if (intent == null) {
                    targetCallbackFailure("early_intent", TARGET_LOADER_DESCRIPTOR)
                    return@hookTargetMethod
                }
                // Mirror the native disabled branch on this same Intent. Leave
                // tryLoad's Guard release, timing and cleanup lifecycle intact.
                KavaReflector.invokeOrThrow(setCode, null, intent, -1)
                param.result = null
            }
        }

        private fun hookTargetSubmit(context: Context, classLoader: ClassLoader): Boolean {
            val submitClass = KavaReflector.loadClass(TARGET_SUBMIT_CLASS, classLoader)
            val method = KavaReflector.findDeclaredMethod(
                submitClass, "b", String::class.java, String::class.java
            )
            if (method == null || method.returnType != Integer.TYPE ||
                method.declaringClass != submitClass ||
                !KavaReflector.isPublic(method) || KavaReflector.isStatic(method) || KavaReflector.isAbstract(method)) {
                targetFailure("submit_resolve", TARGET_SUBMIT_DESCRIPTOR)
                return false
            }
            return hookTargetMethod(context, method, "submit", TARGET_SUBMIT_DESCRIPTOR) { param ->
                // Mirror the native disabled value. The outer a(path) retains
                // its nonzero-result reject callback instead of starting the
                // patch service; leave that receiver lifecycle untouched.
                param.result = -1
            }
        }

        private fun hookTargetMethod(
            context: Context,
            method: Method,
            stage: String,
            descriptor: String,
            action: (XC_MethodHook.MethodHookParam) -> Unit
        ): Boolean = synchronized(targetHooks) {
            if (targetHooks.containsKey(method)) return@synchronized true
            val epoch = targetHookEpoch
            runCatching {
                val unhook = HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            if (epoch != targetHookEpoch || !isEnabled(context)) return
                            action(param)
                        } catch (error: Throwable) {
                            targetCallbackFailure("${stage}_callback", descriptor, error)
                        }
                    }
                })
                targetHooks[method] = unhook
                HLog.i("$TAG version=$TARGET_VERSION/$TARGET_VERSION_CODE stage=${stage}_installed descriptor=$descriptor")
                true
            }.onFailure {
                targetFailure("${stage}_hook", descriptor, it)
            }.getOrDefault(false)
        }

        private fun targetFailure(stage: String, descriptor: String, error: Throwable? = null) {
            HLog.e("$TAG version=$TARGET_VERSION/$TARGET_VERSION_CODE stage=$stage descriptor=$descriptor", error)
        }

        private fun targetCallbackFailure(stage: String, descriptor: String, error: Throwable? = null) {
            val first = synchronized(targetCallbackFailures) { targetCallbackFailures.add("$stage:$descriptor") }
            if (first) targetFailure(stage, descriptor, error)
        }

        private fun releaseTargetHooks() {
            synchronized(targetHooks) {
                targetHookEpoch++
                val previous = targetHooks.toMap()
                targetHooks.clear()
                previous.forEach { (method, unhook) ->
                    runCatching { HookRegistry.get().unhook(unhook) }.onFailure {
                        targetFailure("destroy", method.toGenericString(), it)
                    }
                }
                synchronized(targetCallbackFailures) { targetCallbackFailures.clear() }
            }
        }

        private fun hookManualUpdater(
            classLoader: ClassLoader,
            dexKit: DexKitBridge,
            cache: android.content.SharedPreferences,
            runtimeKey: String
        ) {
            val method = findManualUpdaterMethod(classLoader, dexKit, cache, runtimeKey)
            if (method == null) {
                HLog.e("$TAG 未找到热更新补丁应用入口")
                return
            }
            runCatching {
                HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.result = blockedReturnValue(method)
                    }
                })
            }.onFailure {
                HLog.e("$TAG Hook 补丁应用入口失败: ${it.message}", it)
            }
        }

        private fun hookSyncResponseConsumer(
            classLoader: ClassLoader,
            dexKit: DexKitBridge,
            cache: android.content.SharedPreferences,
            runtimeKey: String
        ) {
            runCatching {
                val responseClass = runCatching { classLoader.loadClass(TINKER_SYNC_RESPONSE) }.getOrNull()
                if (responseClass == null) {
                    HLog.e("$TAG 未找到 TinkerSyncResponse 类")
                    return
                }
                var count = 0
                val cached = DexMethodCache.loadList(cache, runtimeKey, classLoader, "sync_response_consumer")
                    .filter { isSyncResponseConsumer(it, responseClass) }
                val methods = cached.ifEmpty {
                    dexKit.findMethod(
                        FindMethod().apply {
                            matcher(MethodMatcher().apply {
                                usingStrings(RESPONSE_CONSUMER_STRINGS)
                            })
                        }
                    ).mapNotNull { data ->
                        runCatching { data.getMethodInstance(classLoader) }.getOrNull()
                            ?.takeIf { method -> isSyncResponseConsumer(method, responseClass) }
                    }
                }
                if (methods.isNotEmpty()) DexMethodCache.saveList(cache, runtimeKey, "sync_response_consumer", methods)
                else DexMethodCache.clear(cache, runtimeKey, "sync_response_consumer")
                methods.forEach { method ->
                    HookRegistry.get().hook(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            param.result = blockedReturnValue(method)
                        }
                    })
                    count++
                }
                if (count == 0) {
                    HLog.e("$TAG 未找到热更新下发响应消费入口")
                }
            }.onFailure {
                HLog.e("$TAG Hook 热更新下发响应消费失败: ${it.message}", it)
            }
        }

        private fun hookUpgradeResponse(
            classLoader: ClassLoader,
            dexKit: DexKitBridge,
            cache: android.content.SharedPreferences,
            runtimeKey: String
        ) {
            runCatching {
                val cached = DexMethodCache.loadList(cache, runtimeKey, classLoader, "upgrade_response")
                    .filter { isUpgradeResponseHandler(it) }
                val methods = cached.ifEmpty {
                    dexKit.findMethod(
                        FindMethod().apply {
                            matcher(MethodMatcher().apply {
                                usingStrings(RESPONSE_HANDLER_STRINGS)
                            })
                        }
                    ).mapNotNull { data ->
                        runCatching { data.getMethodInstance(classLoader) }.getOrNull()
                            ?.takeIf { method -> isUpgradeResponseHandler(method) }
                    }
                }
                if (methods.isNotEmpty()) DexMethodCache.saveList(cache, runtimeKey, "upgrade_response", methods)
                else DexMethodCache.clear(cache, runtimeKey, "upgrade_response")
                methods.forEach { method ->
                    HookRegistry.get().hook(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            param.result = blockedReturnValue(method)
                        }
                    })
                }
            }.onFailure {
                HLog.e("$TAG Hook 热更新响应处理失败: ${it.message}", it)
            }
        }

        private fun findManualUpdaterMethod(
            classLoader: ClassLoader,
            dexKit: DexKitBridge,
            cache: android.content.SharedPreferences,
            runtimeKey: String
        ): Method? {
            DexMethodCache.load(cache, runtimeKey, classLoader, "manual_updater")
                ?.takeIf { isManualUpdaterMethod(it) }
                ?.let { return it }
            return runCatching {
                val method = dexKit.findMethod(
                    FindMethod().apply {
                        matcher(MethodMatcher().apply {
                            usingStrings(
                                listOf(
                                    "start to run patch",
                                    "hot patch verfiy signature error",
                                    "patch applying is blocked by TinkerEnsuranceOnFault"
                                )
                            )
                        })
                    }
                ).firstNotNullOfOrNull { data ->
                    runCatching { data.getMethodInstance(classLoader) }.getOrNull()
                        ?.takeIf { method -> isManualUpdaterMethod(method) }
                }
                if (method != null) DexMethodCache.save(cache, runtimeKey, "manual_updater", method)
                else DexMethodCache.clear(cache, runtimeKey, "manual_updater")
                method
            }.getOrNull()
        }

        private fun isSyncResponseConsumer(method: Method, responseClass: Class<*>): Boolean {
            return method.parameterTypes.any { it == responseClass || it.name == TINKER_SYNC_RESPONSE }
        }

        private fun isUpgradeResponseHandler(method: Method): Boolean {
            // onGYNetEnd is a shared WeChat network callback. Matching it here
            // can intercept unrelated startup requests and trigger error (1,-7).
            return method.parameterTypes.size == 1 &&
                method.parameterTypes[0] == java.io.File::class.java
        }

        private fun isManualUpdaterMethod(method: Method): Boolean {
            return method.parameterTypes.size == 2 &&
                method.parameterTypes[0] == String::class.java &&
                method.parameterTypes[1].name == TINKER_SYNC_RESPONSE &&
                method.returnType == Void.TYPE
        }

        private fun hookLegacyPatchService(classLoader: ClassLoader) {
            runCatching {
                val clazz = classLoader.loadClass(LEGACY_PATCH_SERVICE)
                val methods = clazz.declaredMethods.filter { method ->
                    method.parameterTypes.size == 1 &&
                        method.parameterTypes[0].name == PATCH_RESULT &&
                        method.returnType == Void.TYPE
                }
                methods.forEach { method ->
                    HookRegistry.get().hook(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            param.result = blockedReturnValue(method)
                        }
                    })
                }
            }.onFailure {
                if (it is ClassNotFoundException) return@onFailure
                HLog.e("$TAG Hook LegacyTinkerCore 失败: ${it.message}", it)
            }
        }

        private fun blockedReturnValue(method: Method): Any? {
            return when (method.returnType) {
                java.lang.Integer.TYPE, java.lang.Integer::class.java -> 0
                java.lang.Boolean.TYPE, java.lang.Boolean::class.java -> false
                java.lang.Long.TYPE, java.lang.Long::class.java -> 0L
                else -> null
            }
        }

        private fun loaderKey(classLoader: ClassLoader): String {
            return "${System.identityHashCode(classLoader)}:${classLoader}"
        }
    }
}
