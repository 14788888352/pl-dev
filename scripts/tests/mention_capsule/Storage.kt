package t.mma.preferences

import android.content.Context

class Preferences {
    var enabled = true
    val strings = mutableMapOf<String, String>()
    fun getBoolean(key: String, default: Boolean) = enabled
    fun getString(key: String, default: String?): String? = strings[key] ?: default
}
object HchatStorage {
    val prefs = Preferences()
    fun preferences(context: Context, name: String) = prefs
}
