package t.mma.hooks.api.message

import android.os.Build
import de.robv.android.xposed.XC_MethodHook
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import t.mma.utils.KavaReflector as R
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.io.Closeable
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArrayList

/** Versioned insert ABI shared by hidden/text/mention-all and emoji mentions. */
object OutgoingAtMessageHook {
    data class HostProfile(
        val versionName: String,
        val versionCode: Long,
        val wrapperName: String,
        val messageClassName: String,
        val insertName: String,
        val insertBooleanCount: Int,
        val talkerName: String,
        val directionName: String,
        val directionIsField: Boolean,
        val routeName: String,
        val sourceOwner: String,
        val sourceName: String,
        val emojiItemOwner: String,
        val storageOwnerName: String? = null,
        val routeStatic: Boolean? = null,
        val sourceUsesMessageFieldFallback: Boolean = false,
        /** 8.0.80 exposes field_isSend through A0(); retain it as a reflection fallback. */
        val directionFallbackName: String? = null,
    )
    fun profileFor(versionName: String, versionCode: Long): HostProfile? = when {
        versionName == "8.0.78" && versionCode == 3180L -> HostProfile(
            "8.0.78", 3180L, "yb", "com.tencent.mm.storage.e9", "Bb", 1,
            "N0", "z0", false, "U", "vu1.d1", "a", "pc5.kk0"
        )
        versionName == "8.0.80" && versionCode == 3220L -> HostProfile(
            "8.0.80", 3220L, "Zb", "com.tencent.mm.storage.f9", "a", 2,
            "O0", "field_isSend", true, "W", "aw1.d1", "a", "gd5.el0",
            storageOwnerName = "com.tencent.mm.storage.g9", routeStatic = true,
            sourceUsesMessageFieldFallback = true, directionFallbackName = "A0"
        )
        else -> null
    }
    fun hostProfile(context: FeatureContext): HostProfile {
        val host = context.hostContext()
        val info = host.packageManager.getPackageInfo(host.packageName, 0)
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        return profileFor(info.versionName.orEmpty(), code)
            ?: error("发送艾特 ABI 未核验: ${info.versionName}/$code")
    }
    fun locateSource(context: FeatureContext, profile: HostProfile, messageClass: Class<*>): Method {
        require(messageClass.name == profile.messageClassName) { "${profile.versionName}上行source消息类型不符" }
        val owner = R.loadClass(profile.sourceOwner, context.hostClassLoader())
            ?: error("${profile.versionName}上行source owner缺失: ${profile.sourceOwner}")
        val method = R.findMethodRecursive(owner, profile.sourceName, messageClass)
            ?: error("${profile.versionName}上行source入口缺失: ${profile.sourceOwner}.${profile.sourceName}(${messageClass.name})")
        require(method.declaringClass == owner && method.returnType == String::class.java &&
            method.parameterTypes.contentEquals(arrayOf(messageClass)) && !R.isStatic(method) && !R.isAbstract(method)) {
            "${profile.versionName}上行source ABI不符: $method"
        }
        return method
    }
    interface Observer {
        fun before(param: XC_MethodHook.MethodHookParam) {}
        fun after(param: XC_MethodHook.MethodHookParam) {}
    }
    private data class Client(val id: String, val callback: Observer)
    private val clients = CopyOnWriteArrayList<Client>()
    private var hook: XC_MethodHook.Unhook? = null
    fun locate(context: FeatureContext): Method {
        val profile = hostProfile(context)
        val loader = context.hostClassLoader()
        val prefs = DexMethodCache.prefs(context.hostContext(), "Hchat_outgoing_at_dex_v2")
        val key = DexMethodCache.runtimeKey(context.hostContext(), loader)
        DexMethodCache.load(prefs, key, loader, "insert")?.takeIf {
            validInsert(it, profile) && validMessageAbi(it.parameterTypes[0], profile)
        }?.let { return it }
        DexMethodCache.clear(prefs, key, "insert")
        val query = FindMethod().apply { matcher(MethodMatcher().apply { usingStrings(listOf("MsgInfo processAddMsg insert db error")) }) }
        val entry = context.dexKitManager().withCurrentBridge { bridge ->
            bridge.findMethod(query).map { it.getMethodInstance(loader) }.singleOrNull {
                it.name == profile.wrapperName && it.returnType == java.lang.Long.TYPE &&
                    it.parameterTypes.size == 1 && it.parameterTypes[0].name == profile.messageClassName &&
                    (profile.storageOwnerName == null || it.declaringClass.name == profile.storageOwnerName) &&
                    !R.isStatic(it) && !R.isAbstract(it)
            }
        } ?: error("消息入库直接字符串入口不唯一")
        val message = entry.parameterTypes[0]
        val booleans = Array(profile.insertBooleanCount) { Boolean::class.javaPrimitiveType!! }
        val method = R.findMethodRecursive(entry.declaringClass, profile.insertName, message, *booleans)
            ?: error("${profile.versionName}入库核心签名不符")
        require(validInsert(method, profile)) { "${profile.versionName}入库核心签名不符: $method" }
        require(validMessageAbi(message, profile)) { "${profile.versionName}消息类成员 ABI 不符: ${message.name}" }
        DexMethodCache.save(prefs, key, "insert", method)
        return method
    }
    private fun validMessageAbi(message: Class<*>, profile: HostProfile): Boolean {
        if (message.name != profile.messageClassName) return false
        fun instanceMethod(name: String, result: Class<*>, vararg parameters: Class<*>): Boolean {
            val method = R.findMethodRecursive(message, name, *parameters) ?: return false
            return method.returnType == result && !R.isStatic(method) && !R.isAbstract(method)
        }
        if (!instanceMethod(profile.talkerName, String::class.java) || !instanceMethod("getType", Integer.TYPE)) return false
        if (profile.directionIsField) {
            val direction = R.findFieldRecursive(message, profile.directionName)
            val fieldValid = direction?.type == Integer.TYPE && !R.isStatic(direction)
            val fallbackValid = profile.directionFallbackName?.let {
                instanceMethod(it, Integer.TYPE)
            } == true
            if (!fieldValid && !fallbackValid) return false
        } else {
            if (!instanceMethod(profile.directionName, Integer.TYPE)) return false
        }
        val source = R.findFieldRecursive(message, "G")
        return instanceMethod("j", String::class.java) && instanceMethod("getMsgId", java.lang.Long.TYPE) &&
            instanceMethod("r3", Void.TYPE, String::class.java) && source?.type == String::class.java &&
            !R.isStatic(source)
    }
    fun readDirection(message: Any, profile: HostProfile): Int? {
        if (profile.directionIsField) {
            val field = R.findFieldRecursive(message.javaClass, profile.directionName)
                ?.takeIf { it.type == Integer.TYPE && !R.isStatic(it) }
            val value = field?.let { runCatching { R.readField(it, message) }.getOrNull() }
            if (value is Number) return value.toInt()
            val fallback = profile.directionFallbackName?.let { name ->
                R.findMethodRecursive(message.javaClass, name)
                    ?.takeIf { it.returnType == Integer.TYPE && !R.isStatic(it) }
            }
            return fallback?.let { runCatching { R.invokeOrThrow(it, message) }.getOrNull() as? Number }?.toInt()
        }
        val method = R.findMethodRecursive(message.javaClass, profile.directionName)
            ?.takeIf { it.returnType == Integer.TYPE && !R.isStatic(it) } ?: return null
        return (runCatching { R.invokeOrThrow(method, message) }.getOrNull() as? Number)?.toInt()
    }
    private fun validInsert(method: Method, profile: HostProfile): Boolean {
        val parameters = method.parameterTypes
        return method.name == profile.insertName && method.returnType == java.lang.Long.TYPE &&
            parameters.size == profile.insertBooleanCount + 1 && parameters[0].name == profile.messageClassName &&
            parameters.drop(1).all { it == Boolean::class.javaPrimitiveType } &&
            (profile.storageOwnerName == null || method.declaringClass.name == profile.storageOwnerName) &&
            !R.isStatic(method) && !R.isAbstract(method)
    }
    @Synchronized fun register(method: Method, id: String, callback: Observer): Closeable {
        require(clients.none { it.id == id })
        if (hook == null) hook = HookRegistry.get().hook(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                clients.forEach { try { it.callback.before(param) } catch (e: Throwable) { HLog.e("[Hchat:发送艾特] ${it.id} before", e) } }
            }
            override fun afterHookedMethod(param: MethodHookParam) {
                clients.forEach { try { it.callback.after(param) } catch (e: Throwable) { HLog.e("[Hchat:发送艾特] ${it.id} after", e) } }
            }
        })
        clients += Client(id, callback)
        return Closeable { synchronized(this) {
            clients.removeAll { it.id == id }
            if (clients.isEmpty()) { hook?.let { HookRegistry.get().unhook(it) }; hook = null }
        } }
    }
}
