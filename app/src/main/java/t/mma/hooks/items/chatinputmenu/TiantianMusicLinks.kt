package t.mma.hooks.items.chatinputmenu

import java.net.URI

internal object TiantianMusicLinks {
    fun valid(value: String): Boolean = runCatching {
        if (value.isBlank() || value.length > 4096 || value.any { it.isWhitespace() || it.isISOControl() }) return false
        val uri = URI(value)
        uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
            (uri.port == -1 || uri.port in 1..65535)
    }.getOrDefault(false)
}
