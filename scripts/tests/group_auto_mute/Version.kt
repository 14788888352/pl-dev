package t.mma.hooks.api.model

data class WeChatVersionInfo(val versionName: String, val versionCode: Long) {
    fun displayVersion(): String = "$versionName ($versionCode)"
}
