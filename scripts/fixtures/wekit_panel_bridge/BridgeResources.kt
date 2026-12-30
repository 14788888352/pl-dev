@file:JvmName("HomeSidePanelResourcesKt")
package t.mma.hooks.items.homesidepanel.original

// Resource resolution is an external boundary; preserve the exact production Json options.
val DefaultJson = kotlinx.serialization.json.Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
}
sealed interface BeautifyText {
    data class Resource(val id: Int, val args: List<Any> = emptyList()) : BeautifyText
    data class Raw(val value: String) : BeautifyText
}
fun beautifyText(id: Int, vararg args: Any): BeautifyText = BeautifyText.Resource(id, args.toList())
fun android.content.Context.resolveBeautifyText(text: BeautifyText): String = text.toString()
fun android.content.Context.localizedBeautifyString(id: Int, vararg args: Any): String = "resource:$id"
object WeLogger {
    val errors = mutableListOf<Throwable>()
    fun w(tag: String, message: String, error: Throwable? = null) { if (error != null) errors += error }
    fun e(tag: String, message: String, error: Throwable? = null) { if (error != null) errors += error }
}
