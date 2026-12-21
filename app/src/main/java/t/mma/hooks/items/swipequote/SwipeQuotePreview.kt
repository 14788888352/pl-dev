package t.mma.hooks.items.swipequote

import android.view.View
import t.mma.hooks.api.core.WeChatApis
import t.mma.utils.KavaReflector
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** The draft lookup only sets a tag. ChatFooter.R also fills the preview before opening the IME. */
internal enum class SwipeQuotePreview(
    private val version: String,
    private val code: Long,
    private val lookupName: String,
    private val partialType: String,
    private val containerField: String,
    private val fillName: String
) {
    WX78("8.0.78", 3180L, "V1", "p95.i", "L", "i2"),
    WX80("8.0.80", 3220L, "I1", "ga5.i", "N", "V1");

    fun bind(footer: View, talker: String, msgId: Long, logger: (String, Throwable?) -> Unit): Boolean {
        if (msgId <= 0 || talker.isBlank()) return false
        val type = footer.javaClass
        fun method(name: String, result: Class<*>, vararg args: Class<*>): Method =
            KavaReflector.findMethodRecursive(type, name, *args)?.takeIf {
                !Modifier.isStatic(it.modifiers) && it.returnType == result
            } ?: throw NoSuchMethodException("${type.name}.$name(${args.joinToString()})")

        var clear: Method? = null
        return try {
            val partial = KavaReflector.loadClass(partialType, type.classLoader) ?: throw ClassNotFoundException(partialType)
            val lookup = method(lookupName, Void.TYPE, String::class.java, java.lang.Long.TYPE, partial)
            val fill = method(fillName, Void.TYPE, java.lang.Boolean.TYPE, java.lang.Boolean.TYPE)
            val readId = method("getLastQuoteMsgId", java.lang.Long.TYPE)
            val readTalker = method("getLastQuoteMsgTalker", String::class.java)
            val container = KavaReflector.readField(footer, containerField) as? View ?: error("missing $containerField")
            val previous = container.tag
            // Keep native lookup/revocation checks. A revoked message can leave the old tag intact.
            KavaReflector.invokeOrThrow(lookup, footer, talker, msgId, null)
            if (container.tag === previous) return false
            clear = fill
            if (KavaReflector.invokeOrThrow(readId, footer) != msgId ||
                KavaReflector.invokeOrThrow(readTalker, footer) != talker) {
                KavaReflector.invokeOrThrow(fill, footer, false, true)
                return false
            }
            // handleQuoteMsgFillingFrom: native text/spans, thumbnail, visibility and close state.
            KavaReflector.invokeOrThrow(fill, footer, true, false)
            true
        } catch (error: Throwable) {
            clear?.let { KavaReflector.invoke(it, footer, false, true) }
            logger("引用预览失败 $version/$code ChatFooter.$lookupName(String,long,$partialType) → $fillName(ZZ)", error)
            false
        }
    }

    companion object {
        fun current(): SwipeQuotePreview? {
            val host = WeChatApis.version() ?: return null
            return entries.firstOrNull { it.version == host.versionName() && it.code == host.versionCode() }
        }
    }
}
