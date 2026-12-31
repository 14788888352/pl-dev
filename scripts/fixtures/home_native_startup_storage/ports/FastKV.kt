package io.fastkv

import android.content.SharedPreferences
import java.io.File

/** Explicit fake FastKV backend: sentinel files + memory, not FastKV encoding/durable IO. */
class FastKV private constructor(val file: File) : SharedPreferences {
    private val values = linkedMapOf<String, Any>()
    private val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    var closed = false
        private set
    companion object {
        val opened = mutableListOf<File>()
    }
    class Builder(private val path: String, private val name: String) {
        fun build(): FastKV {
            val file = File(path, "$name.kva")
            check(file.parentFile.isDirectory || file.parentFile.mkdirs())
            if (!file.exists()) file.writeText("FAKE_FASTKV_BACKEND_SENTINEL\n")
            opened += file
            return FastKV(file)
        }
    }
    fun close() { closed = true }
    override fun getAll(): Map<String, *> = values.toMap()
    override fun getString(key: String, defValue: String?) = values[key] as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
        (values[key] as? Set<String>)?.toSet() ?: defValues
    override fun getInt(key: String, defValue: Int) = values[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long) = values[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float) = values[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean) = values[key] as? Boolean ?: defValue
    override fun contains(key: String) = values.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners += listener
    }
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners -= listener
    }
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val next = values.toMutableMap()
        private fun put(key: String, value: Any?): SharedPreferences.Editor = apply {
            if (value == null) next.remove(key) else next[key] = value
        }
        override fun clear(): SharedPreferences.Editor = apply { next.clear() }
        override fun remove(key: String): SharedPreferences.Editor = apply { next.remove(key) }
        override fun putString(key: String, value: String?) = put(key, value)
        override fun putStringSet(key: String, value: Set<String>?) = put(key, value?.toSet())
        override fun putInt(key: String, value: Int) = put(key, value)
        override fun putLong(key: String, value: Long) = put(key, value)
        override fun putFloat(key: String, value: Float) = put(key, value)
        override fun putBoolean(key: String, value: Boolean) = put(key, value)
        override fun commit(): Boolean {
            val changed = (values.keys + next.keys).filter { values[it] != next[it] }
            values.clear(); values.putAll(next)
            for (key in changed) for (listener in listeners.toList()) {
                listener.onSharedPreferenceChanged(this@FastKV, key)
            }
            return true
        }
        override fun apply() { commit() }
    }
}
