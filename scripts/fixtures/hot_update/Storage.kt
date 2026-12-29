package t.mma.preferences

import android.content.Context
import android.content.SharedPreferences

object HchatStorage {
    private val stores = mutableMapOf<Pair<String, String>, MemoryPreferences>()
    fun preferences(context: Context, name: String): SharedPreferences =
        stores.getOrPut(context.packageName to name) { MemoryPreferences() }
    fun runtimePreferences(context: Context, name: String): SharedPreferences = preferences(context, name)
}

class MemoryPreferences : SharedPreferences {
    val values = mutableMapOf<String, Any?>()
    val listeners = linkedSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners += listener
    }
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners -= listener
    }
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val updates = linkedMapOf<String, Any?>()
        var clearFirst = false
        override fun putBoolean(key: String, value: Boolean) = apply { updates[key] = value }
        override fun putString(key: String, value: String?) = apply { updates[key] = value }
        override fun remove(key: String) = apply { updates[key] = null }
        override fun clear() = apply { clearFirst = true }
        override fun commit(): Boolean {
            val changed = linkedSetOf<String>()
            if (clearFirst) { changed += values.keys; values.clear() }
            updates.forEach { (key, value) ->
                if (values[key] != value) changed += key
                if (value == null) values.remove(key) else values[key] = value
            }
            changed.forEach { key -> listeners.toList().forEach { it.onSharedPreferenceChanged(this@MemoryPreferences, key) } }
            return true
        }
        override fun apply() { commit() }
    }
}
