package t.mma.hooks.api.media

import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.core.FeatureContext
import t.mma.utils.KavaReflector
import java.lang.reflect.Constructor
import java.lang.reflect.Proxy

/** Shared, image-only native download path; install only inside the unified DexKit serial gate. */
internal class WeChatImageDownloadApi(private val context: FeatureContext) {
    private val cache = DexMethodCache.prefs(context.hostContext(), "Hchat_native_image_download_v1")
    @Volatile private var imageConstructor: Constructor<*>? = null

    fun isAvailable(): Boolean = imageConstructor != null

    fun install(): Boolean {
        val runtime = DexMethodCache.runtimeKey(context.hostContext(), context.hostClassLoader())
        val cached = DexMethodCache.loadConstructor(cache, runtime, context.hostClassLoader(), "image")
            ?.takeIf { validShape(it.parameterTypes) }
        imageConstructor = cached ?: context.dexKitManager().withCurrentBridge { bridge ->
            // This is the already verified AutoCache NetSceneGetMsgImg entry, not a new guessed API.
            val owners = bridge.findMethod(FindMethod().apply {
                matcher(MethodMatcher().apply { usingEqStrings("MicroMsg.NetSceneGetMsgImg") })
            }).filter { it.isConstructor }.map {
                it.getConstructorInstance(context.hostClassLoader()).declaringClass
            }.distinct()
            owners.flatMap { KavaReflector.declaredConstructors(it) }
                .singleOrNull { validShape(it.parameterTypes) }
                ?.also { DexMethodCache.saveConstructor(cache, runtime, "image", it) }
        }
        return isAvailable()
    }

    /** requireOriginal=false keeps WeChat's existing original-or-normal policy. */
    fun submit(message: WeChatMessage, requireOriginal: Boolean): Boolean =
        submit(message, requireOriginal, forceNormal = false)

    /** Explicit fallback for received normal images, regardless of a linked HD parent. */
    fun submitNormal(message: WeChatMessage): Boolean =
        submit(message, requireOriginal = false, forceNormal = true)

    private fun submit(message: WeChatMessage, requireOriginal: Boolean, forceNormal: Boolean): Boolean {
        if (!validMessage(message)) return false
        val constructor = imageConstructor ?: return false
        val record = WeChatImageApi.readImageDownloadInfo(message, context.hostClassLoader()) ?: return false
        val original = !forceNormal && (requireOriginal || record.originalId > 0)
        // Verified 8.0.78 NetSceneGetMsgImg mode=1 dereferences reserved1 immediately;
        // a zero parent becomes scene id 0 and doScene returns -1. A self-link is
        // also invalid: it points back to the received row rather than a separate HD row.
        // A positive but missing/foreign parent is equally not a usable scene. Do not report
        // that doomed queue admission as a pending original download; a later fresh read can
        // admit the same message once WeChat has inserted the parent row.
        if (original && (!record.originalRecordAvailable
                    || record.originalId <= 0L || record.originalId == record.imageId)) return false
        // The caller has already rejected any missing/partial cache file. A complete database
        // row alone must not suppress the native request that repairs that file.
        val callbackType = constructor.parameterTypes[4]
        val callback = Proxy.newProxyInstance(callbackType.classLoader, arrayOf(callbackType)) { proxy, method, args ->
            when (method.name) {
                "toString" -> "HchatNativeImageDownload"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    else -> null
                }
            }
        }
        val scene = KavaReflector.newInstance(constructor, record.imageId, message.msgId, message.talker,
            if (original) 1 else 0, callback, 0) ?: return false
        return WeChatApis.network().sendRequest(scene)
    }

    fun isDownloaded(message: WeChatMessage, requireOriginal: Boolean): Boolean =
        downloadedLength(message, requireOriginal) > 0

    fun downloadedLength(message: WeChatMessage, requireOriginal: Boolean): Long {
        if (!validMessage(message)) return 0L
        val record = WeChatImageApi.readImageDownloadInfo(message, context.hostClassLoader()) ?: return 0L
        return record.completeLength(requireOriginal || record.originalId > 0)
    }

    private fun validMessage(message: WeChatMessage): Boolean = message.isImage() &&
        message.msgId > 0 && (message.isOutgoing() || message.msgSvrId > 0) && message.talker.isNotBlank()

    private fun validShape(types: Array<Class<*>>): Boolean = types.size == 6 &&
        types[0] == java.lang.Long.TYPE && types[1] == java.lang.Long.TYPE && types[2] == String::class.java &&
        types[3] == Integer.TYPE && types[4].isInterface && types[5] == Integer.TYPE
}
