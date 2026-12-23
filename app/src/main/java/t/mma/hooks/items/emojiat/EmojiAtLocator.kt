package t.mma.hooks.items.emojiat

import t.mma.dexkit.DexMethodCache
import t.mma.hooks.core.FeatureContext
import t.mma.utils.KavaReflector as R
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.matchers.ClassMatcher
import java.lang.reflect.Constructor
import java.lang.reflect.Method

/** Script anchors are evidence for candidates, never proof of protocol compatibility. */
internal class EmojiAtLocator(private val context: FeatureContext) {
    data class Modern(val gate: Method, val entries: List<Method>, val task: Constructor<*>,
        val prepare: Method, val dispatch: Method, val scene: Constructor<*>)
    data class Targets(val send: Method, val storage: Method, val scene: Constructor<*>, val serialize: Method,
        val talkerName: String = "N0", val modern: Modern? = null)
    fun locate(): Targets {
        val loader = context.hostClassLoader()
        val profile = t.mma.hooks.api.message.OutgoingAtMessageHook.hostProfile(context)
        val storage = t.mma.hooks.api.message.OutgoingAtMessageHook.locate(context)
        val cache = DexMethodCache.prefs(context.hostContext(), "Hchat_emoji_at_dex_v2")
        val key = DexMethodCache.runtimeKey(context.hostContext(), loader)
        fun owners(anchors: List<String>): List<Class<*>> = anchors.flatMap { anchor ->
            val matcher = ClassMatcher().apply { usingStrings(listOf(anchor)) }
            context.dexKitManager().withCurrentBridge { bridge ->
                bridge.findClass(FindClass().apply { matcher(matcher) })
                    .mapNotNull { R.loadClass(it.name, loader) }
            }
        }.distinct()
        fun method(name: String, anchors: List<String>, valid: (Method) -> Boolean): Method {
            DexMethodCache.load(cache, key, loader, name)?.takeIf(valid)?.let { return it }
            val candidates = owners(anchors).flatMap { R.declaredMethods(it) }.filter(valid).distinct()
            return candidates.singleOrNull()?.also { DexMethodCache.save(cache, key, name, it) }
                ?: error("$name 定位结果不唯一或缺失: ${candidates.size}")
        }
        val send = method("send", listOf("insert emoji msg, extCommonInfo null? :%b", "NetSceneUploadEmoji: msgId = %s, md5 %s, len %s")) {
            val p = it.parameterTypes
            val common = !R.isStatic(it) && !R.isAbstract(it) && it.returnType == Void.TYPE &&
                p.size == 6 && p[0] == String::class.java && p[5] == Integer.TYPE
            common && (profile.versionName != "8.0.80" ||
                (it.declaringClass.name == "com.tencent.mm.feature.emoji.b0" && it.name == "Vj" &&
                    p[1].name == "com.tencent.mm.storage.emotion.EmojiInfo" && p[2] == storage.parameterTypes[0] &&
                    p[3].name == "com.tencent.mm.plugin.msg.MsgIdTalker" && p[4].name == "ga5.d"))
        }
        val modernGate = if (profile.versionName == "8.0.80") {
            val owner = R.loadClass("i82.h", loader)
                ?: error("8.0.80现代表情入口缺失: i82.h")
            val f9 = storage.parameterTypes[0]
            val emoji = R.loadClass("com.tencent.mm.storage.emotion.EmojiInfo", loader)
                ?: error("8.0.80表情类型缺失")
            val msgId = R.loadClass("com.tencent.mm.plugin.msg.MsgIdTalker", loader)
                ?: error("8.0.80消息ID类型缺失")
            val ext = R.loadClass("ga5.d", loader)
                ?: error("8.0.80扩展类型缺失")
            R.declaredMethods(owner).singleOrNull { candidate ->
                candidate.name == "Y" && !R.isStatic(candidate) && !R.isAbstract(candidate) &&
                    candidate.returnType == Boolean::class.javaPrimitiveType &&
                    candidate.parameterTypes.contentEquals(
                        arrayOf(String::class.java, emoji, f9, msgId, ext, Integer.TYPE)
                    )
            } ?: error("8.0.80现代表情入口签名不匹配")
        } else null
        fun validScene(c: Constructor<*>): Boolean {
            val p = c.parameterTypes
            return p.size == 6 && p[0] == String::class.java && p[1] == String::class.java &&
                p[3] == java.lang.Long.TYPE && p[4] == Integer.TYPE && p[5] == Integer.TYPE &&
                (profile.versionName != "8.0.80" ||
                    (c.declaringClass.name == "j82.y" && p[2].name == "com.tencent.mm.storage.emotion.EmojiInfo"))
        }
        val scene = DexMethodCache.loadConstructor(cache, key, loader, "scene")?.takeIf(::validScene)
            ?: owners(listOf("NetSceneUploadEmoji: md5 %s, size %s fromScene %d", "/cgi-bin/micromsg-bin/sendemoji"))
                .flatMap { R.declaredConstructors(it) }.filter(::validScene).distinct().singleOrNull()
                    ?.also { DexMethodCache.saveConstructor(cache, key, "scene", it) }
            ?: error("scene 定位结果不唯一或缺失")
        // Both DEX request items serialize p at tag 10; the item owner changes in 8.0.80.
        val itemType = R.loadClass(profile.emojiItemOwner, loader)
            ?: error("${profile.versionName}表情请求项缺失: ${profile.emojiItemOwner}")
        require(R.findFieldRecursive(itemType, "p")?.type == String::class.java) { "MsgSource 字段签名不符" }
        val serialize = R.declaredMethods(itemType).singleOrNull {
            it.name == "op" && !R.isStatic(it) && !R.isAbstract(it) && it.returnType == Integer.TYPE &&
                it.parameterTypes.size == 2 && it.parameterTypes[0] == Integer.TYPE && it.parameterTypes[1].isArray
        } ?: error("序列化入口不匹配")
        val modern = modernGate?.let { gate ->
            fun type(name: String) = R.loadClass(name, loader) ?: error("8.0.80类型缺失: $name")
            fun exact(owner: Class<*>, name: String, result: Class<*>, vararg params: Class<*>) =
                R.declaredMethods(owner).singleOrNull {
                    it.name == name && !R.isStatic(it) && !R.isAbstract(it) &&
                        it.returnType == result && it.parameterTypes.contentEquals(params)
                } ?: error("8.0.80入口签名不符: ${owner.name}.$name")
            val p = send.parameterTypes
            val manager = gate.declaringClass
            val entries = listOf(
                exact(manager, "W", Boolean::class.javaPrimitiveType!!, type("android.content.Context"),
                    String::class.java, String::class.java, p[3], Integer.TYPE),
                exact(manager, "Z", Void.TYPE, String::class.java, p[1], p[2], p[4], Integer.TYPE)
            )
            val taskType = type("k60.p0")
            val task = R.declaredConstructors(taskType).singleOrNull {
                it.parameterTypes.contentEquals(arrayOf(type("com.tencent.mm.feature.emoji.kb")))
            } ?: error("8.0.80表情任务构造签名不符")
            require(R.findFieldRecursive(taskType, "i")?.type == task.parameterTypes[0])
            val prepare = exact(taskType, "v", type("hr3.j0"), type("eb6.l"))
            val dispatch = exact(taskType, "l", Any::class.java, type("kotlin.coroutines.Continuation"))
            val fullScene = R.declaredConstructors(scene.declaringClass).singleOrNull {
                it.parameterTypes.contentEquals(scene.parameterTypes + String::class.java)
            } ?: error("8.0.80表情任务七参场景签名不符")
            Modern(gate, entries, task, prepare, dispatch, fullScene)
        }
        return Targets(send, storage, scene, serialize, profile.talkerName, modern)
    }
}
