package io.fastkv

import android.content.SharedPreferences
import androidx.compose.runtime.Slots

/** Explicit synchronous FastKV listener port; settings and HchatStorage stay production. */
class FastKV(val name: String) : SharedPreferences {
    val values = linkedMapOf<String, Any?>()
    val listeners = linkedSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    var writes = 0
    override val all get() = values.toMap()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) { listeners += listener }
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) { listeners -= listener }
    fun close() {}
    class Builder(val path: String, val name: String) { fun build() = FastKV(name) }
    override fun edit() = object : SharedPreferences.Editor {
        val changes = linkedMapOf<String, Any?>()
        override fun putString(key: String, value: String?) = apply { changes[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
        override fun putInt(key: String, value: Int) = apply { changes[key] = value }
        override fun putLong(key: String, value: Long) = apply { changes[key] = value }
        override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
        override fun putStringSet(key: String, value: Set<String>?) = apply { changes[key] = value }
        override fun remove(key: String) = apply { changes[key] = null }
        override fun apply() { commit() }
        override fun commit(): Boolean {
            writes++
            changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            changes.keys.forEach { key ->
                Slots.events += "prefs:$key"
                listeners.toList().forEach { it.onSharedPreferenceChanged(this@FastKV, key) }
            }
            return true
        }
    }
}
