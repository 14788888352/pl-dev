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

    /** requireOriginal=false is only the existing AutoCache original-or-normal policy. */
    fun submit(message: WeChatMessage, requireOriginal: Boolean): Boolean {
        if (!validMessage(message)) return false
        val constructor = imageConstructor ?: return false
        val record = imageRecord(message) ?: return false
        if (record.id <= 0) return false
        val original = requireOriginal || record.originalId > 0
        if (!original && completeLength(record, false) > 0) return true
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
        val scene = KavaReflector.newInstance(constructor, record.id, message.msgId, message.talker,
            if (original) 1 else 0, callback, 0) ?: return false
        return WeChatApis.network().sendRequest(scene)
    }

    fun isDownloaded(message: WeChatMessage, requireOriginal: Boolean): Boolean =
        downloadedLength(message, requireOriginal) > 0

    fun downloadedLength(message: WeChatMessage, requireOriginal: Boolean): Long {
        if (!validMessage(message)) return 0L
        val record = imageRecord(message) ?: return 0L
        return completeLength(record, requireOriginal || record.originalId > 0)
    }

    private fun validMessage(message: WeChatMessage): Boolean = message.isImage() &&
        message.msgId > 0 && message.msgSvrId > 0 && message.talker.isNotBlank()

    private data class ImageRecord(val id: Long, val originalId: Long, val offset: Long, val total: Long)

    private fun imageRecord(message: WeChatMessage): ImageRecord? {
        val database = WeChatApis.database() ?: return null
        val cursor = database.rawQuery("SELECT id, reserved1, offset, totalLen FROM ImgInfo2 WHERE msgSvrId=?",
            arrayOf(message.msgSvrId.toString())) ?: return null
        return cursor.use {
            if (!it.moveToFirst()) null else ImageRecord(it.getLong(0), it.getLong(1), it.getLong(2), it.getLong(3))
        }
    }

    private fun completeLength(record: ImageRecord, original: Boolean): Long {
        if (record.id <= 0) return 0L
        if (!original) return record.total.takeIf { it > 0 && record.offset == it } ?: 0L
        // A completed normal image is never proof of an original. The HD parent must be complete.
        if (record.originalId <= 0) return 0L
        val database = WeChatApis.database() ?: return 0L
        val cursor = database.rawQuery("SELECT offset, totalLen FROM ImgInfo2 WHERE id=?",
            arrayOf(record.originalId.toString())) ?: return 0L
        return cursor.use {
            if (!it.moveToFirst()) 0L else it.getLong(1).takeIf { length -> length > 0 && it.getLong(0) == length } ?: 0L
        }
    }

    private fun validShape(types: Array<Class<*>>): Boolean = types.size == 6 &&
        types[0] == java.lang.Long.TYPE && types[1] == java.lang.Long.TYPE && types[2] == String::class.java &&
        types[3] == Integer.TYPE && types[4].isInterface && types[5] == Integer.TYPE
}
