package t.mma.preferences

import android.content.Context

class TestPreferences {
    private val values = linkedMapOf<String, Any>()
    fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    fun putBoolean(key: String, value: Boolean) { values[key] = value }
    fun putInt(key: String, value: Int) { values[key] = value }
}

object HchatStorage {
    private val stores = linkedMapOf<String, TestPreferences>()
    fun preferences(context: Context, name: String): TestPreferences = stores.getOrPut(name) { TestPreferences() }
    fun reset() { stores.clear() }
}
