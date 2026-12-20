package t.mma.preferences

import android.content.Context
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener

private class TestPreferences : SharedPreferences {
    private val values = linkedMapOf<String, Any>()
    private val listeners = mutableSetOf<OnSharedPreferenceChangeListener>()
    override fun getAll() = values.toMap()
    override fun contains(key: String) = key in values
    override fun getBoolean(key: String, def: Boolean) = values[key] as? Boolean ?: def
    override fun getInt(key: String, def: Int) = values[key] as? Int ?: def
    override fun getString(key: String, def: String?) = values[key] as? String ?: def
    override fun getFloat(key: String, def: Float) = error("unused")
    override fun getLong(key: String, def: Long) = error("unused")
    override fun getStringSet(key: String, def: Set<String>?) = error("unused")
    override fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) {
        listeners.add(listener)
    }
    override fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) {
        listeners.remove(listener)
    }
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val next = values.toMutableMap()
        override fun putBoolean(key: String, value: Boolean) = apply { next[key] = value }
        override fun putInt(key: String, value: Int) = apply { next[key] = value }
        override fun putString(key: String, value: String?) = apply { next[key] = checkNotNull(value) }
        override fun putStringSet(key: String, value: Set<String>?) = error("unused")
        override fun putFloat(key: String, value: Float) = error("unused")
        override fun putLong(key: String, value: Long) = error("unused")
        override fun clear() = apply { next.clear() }
        override fun remove(key: String) = apply { next.remove(key) }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() {
            val changed = (next.keys + values.keys).filter { next[it] != values[it] }
            values.clear()
            values.putAll(next)
            changed.forEach { key -> listeners.toList().forEach { it.onSharedPreferenceChanged(this@TestPreferences, key) } }
        }
    }
}

object HchatStorage {
    private val stores = mutableMapOf<String, SharedPreferences>()
    fun preferences(context: Context, name: String) = stores.getOrPut(name) { TestPreferences() }
    fun runtimePreferences(context: Context, name: String) = preferences(context, name)
}
