package io.fastkv

import android.content.SharedPreferences
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream

/** Typed file-backed FastKV port; JVM serialization is never used by application production. */
class FastKV(private val file: File, val name: String) : SharedPreferences {
    companion object { var commits = 0 }
    private val values = linkedMapOf<String, Any?>()
    private val listeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    init {
        if (file.isFile && file.length() > 0) ObjectInputStream(file.inputStream()).use { input ->
            @Suppress("UNCHECKED_CAST")
            values.putAll(input.readObject() as Map<String, Any?>)
        }
    }
    override val all get() = values.toMap()
    fun close() {}
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners.add(listener)
    }
    class Builder(private val path: String, private val name: String) {
        fun build() = FastKV(File(path, "$name.kva"), name)
    }
    override fun edit() = object : SharedPreferences.Editor {
        private val changes = linkedMapOf<String, Any?>()
        private var clear = false
        override fun clear() = apply { clear = true }
        override fun remove(key: String) = apply { changes[key] = null }
        override fun putString(key: String, value: String?) = apply { changes[key] = value }
        override fun putInt(key: String, value: Int) = apply { changes[key] = value }
        override fun putLong(key: String, value: Long) = apply { changes[key] = value }
        override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
        override fun putStringSet(key: String, value: Set<String>?) = apply { changes[key] = value }
        override fun commit(): Boolean {
            commits++
            if (clear) values.clear()
            changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            file.parentFile.mkdirs()
            ObjectOutputStream(file.outputStream()).use { it.writeObject(values) }
            changes.keys.forEach { key -> listeners.toList().forEach { it.onSharedPreferenceChanged(this@FastKV, key) } }
            return true
        }
    }
}
