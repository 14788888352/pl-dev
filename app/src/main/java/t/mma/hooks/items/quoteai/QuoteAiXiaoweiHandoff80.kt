package t.mma.hooks.items.quoteai

import android.app.Activity
import android.content.Context
import android.os.Build
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.core.FeatureContext
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.io.InterruptedIOException
import java.lang.reflect.Method
import java.security.MessageDigest

/** Verified 8.0.80/3220 UI routes, not a Java adapter for Dart answer records. */
internal class QuoteAiXiaoweiHandoff80 private constructor(private val loader: ClassLoader) : QuoteAiNativeHandoff {
    private val abi by lazy { Abi(loader) }

    override fun checkAvailable(activity: Activity, source: WeChatMessage, image: Boolean) = guarded("admission") {
        check(supported(activity)) { "host profile changed" }
        check(!activity.isFinishing && !activity.isDestroyed) { "activity ended" }
        val binding = abi
        val service = binding.service()
        val allowed = if (image) binding.call(binding.askEnabled, service)
            else binding.call(binding.messageEnabled, service, source.talker)
        if (allowed != true || binding.call(binding.hostEnabled, binding.manager()) != true) {
            throw QuoteAiNativeHandoff.Failure("当前微信小微入口尚未开放或页面正忙，请返回聊天后重试")
        }
        if (image && binding.call(binding.imageEnabled, null) != true) {
            throw QuoteAiNativeHandoff.Failure("当前微信账号的图片问小微入口尚未开放")
        }
        if (image && binding.imageEditorActive()) {
            throw QuoteAiNativeHandoff.Failure("请先退出微信原有图片编辑器，再转交小微")
        }
    }

    override fun prepare(input: QuoteAiInput, requestId: String, chatName: String): QuoteAiNativeHandoff.Launch = guarded("prepare") {
        require(input.question.isNotBlank())
        // A new module-owned key never reuses an unrelated editor's image instance.
        require(requestId.matches(Regex("[0-9a-fA-F-]{36}")))
        val image = input.imageFile
        if (image == null) {
            val content = if (input.quotedText.isBlank()) input.question
                else "引用内容：\n${input.quotedText}\n\n问题：\n${input.question}"
            QuoteAiNativeHandoff.Launch { activity, source -> guarded("textLaunch") {
                val binding = abi
                // Xj treats an early ASCII ':\n' as a group sender prefix. Keep the
                // user-visible line intact without allowing it to strip our prompt.
                val prompt = "小微提问：\n$content".let {
                    if (isGroup(source.talker)) it.replace(":\n", ":\u200B\n") else it
                }
                val group = isGroup(source.talker)
                binding.call(binding.textLaunch, binding.service(), activity, source.talker, chatName.ifBlank { source.talker },
                    if (group) 1 else 0, source.msgSvrId, prompt)
            } }
        } else {
            check(image.isFile && image.canRead() && image.length() in 1..MAX_IMAGE_BYTES)
            val digest = MessageDigest.getInstance("MD5")
            image.inputStream().use { stream ->
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("小微转交已中断")
                    val count = stream.read(buffer)
                    if (count < 0) break
                    total += count
                    check(total <= MAX_IMAGE_BYTES)
                    digest.update(buffer, 0, count)
                }
                check(total > 0 && total == image.length())
            }
            val md5 = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            val key = "hchat_quote_$requestId"
            QuoteAiNativeHandoff.Launch { activity, _ -> guarded("imageLaunch") {
                check(image.isFile && image.canRead() && image.length() in 1..MAX_IMAGE_BYTES)
                val binding = abi
                val service = binding.service()
                check(!binding.imageEditorActive()) { "微信原有图片编辑器已启动" }
                check(binding.call(binding.imageEnabled, null) == true) { "图片问小微入口已关闭" }
                // Collision/reentry is rejected rather than converting this into a text-only reuse.
                check(binding.call(binding.instanceAlive, service, "image_edit", key) == false)
                val config = checkNotNull(binding.call(binding.imageConfig, null, image.absolutePath, md5, key,
                    input.question, emptyList<String>(), emptyMap<String, String>(), false))
                binding.call(binding.imageLaunch, service, activity, config, null, null)
            } }
        }
    }

    private class Abi(private val loader: ClassLoader) {
        private fun type(name: String) = checkNotNull(KavaReflector.loadClass(name, loader)) { name }
        private fun method(type: Class<*>, name: String, vararg parameters: Class<*>) =
            checkNotNull(KavaReflector.findDeclaredMethod(type, name, *parameters)) { "${type.name}#$name" }
        private val serviceType = type("uy.l8")
        private val implementation = type("uy.e3")
        private val services = type("fi5.n0")
        private val serviceGetter = method(services, "c", Class::class.java)
        private val managerType = type("h00.p")
        private val managerCompanion = checkNotNull(KavaReflector.findDeclaredField(managerType, "D"))
        private val managerGetter = method(managerCompanion.type, "a")
        val hostEnabled = method(managerType, "o")
        val askEnabled = method(implementation, "Mj")
        val messageEnabled = method(implementation, "Lj", String::class.java)
        val textLaunch = method(implementation, "Xj", Context::class.java, String::class.java,
            String::class.java, Int::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!, String::class.java)
        val instanceAlive = method(implementation, "Pj", String::class.java, String::class.java)
        // These are only resolved for image admission; text-only use has no image-scene dependency.
        val imageEnabled by lazy { method(type("r24.t0"), "a") }
        private val editorRegistry by lazy { type("r24.o0") }
        private val editorMonitor by lazy { checkNotNull(KavaReflector.findDeclaredField(editorRegistry, "a")) }
        private val editorOwner by lazy { checkNotNull(KavaReflector.findDeclaredField(editorRegistry, "b")) }
        val imageConfig by lazy { method(type("r24.f"), "a", String::class.java, String::class.java,
            String::class.java, String::class.java, List::class.java, Map::class.java, Boolean::class.javaPrimitiveType!!) }
        val imageLaunch by lazy { method(implementation, "bk", Context::class.java,
            type("com.tencent.wechat.aff.chatbot.b2"), type("eb6.a"), type("eb6.a")) }

        fun service(): Any = checkNotNull(call(serviceGetter, null, serviceType)).also { check(implementation.isInstance(it)) }
        fun manager(): Any = checkNotNull(call(managerGetter, checkNotNull(KavaReflector.readFieldOrThrow(managerCompanion, null))))
            .also { check(managerType.isInstance(it)) }
        fun imageEditorActive(): Boolean {
            val monitor = checkNotNull(KavaReflector.readFieldOrThrow(editorMonitor, null))
            return synchronized(monitor) { KavaReflector.readFieldOrThrow(editorOwner, null) != null }
        }
        fun call(method: Method, receiver: Any?, vararg args: Any?): Any? = KavaReflector.invokeOrThrow(method, receiver, *args)
    }

    private inline fun <T> guarded(stage: String, action: () -> T): T = try { action() }
        catch (error: QuoteAiNativeHandoff.Failure) { throw error }
        catch (error: InterruptedIOException) { throw error }
        catch (error: Exception) {
            HLog.e("[Hchat:QuoteAi] version=8.0.80/3220 stage=$stage 原生转交失败", error)
            throw QuoteAiNativeHandoff.Failure("小微原生接口转交失败，请回到聊天后重试")
        }
        catch (error: LinkageError) {
            HLog.e("[Hchat:QuoteAi] version=8.0.80/3220 stage=$stage 原生接口加载失败", error)
            throw QuoteAiNativeHandoff.Failure("小微原生接口加载失败，请重启微信后重试")
        }

    companion object {
        private const val MAX_IMAGE_BYTES = 64L * 1024 * 1024
        private fun isGroup(talker: String) = talker.endsWith("@chatroom") || talker.endsWith("@im.chatroom")
        private fun supported(context: Context): Boolean = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            @Suppress("DEPRECATION")
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            info.versionName == "8.0.80" && code == 3220L
        }.getOrDefault(false)

        fun create(context: FeatureContext): QuoteAiNativeHandoff? = if (supported(context.hostContext()))
            QuoteAiXiaoweiHandoff80(context.hostClassLoader()) else null
    }
}
