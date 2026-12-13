package io.fastkv

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** File-backed FastKV boundary with explicit commit/readback fault injection. */
class FastKV(private val file: File, val name: String) : SharedPreferences {
    companion object {
        val commits = mutableListOf<Pair<String, Set<String>>>()
        var fault: String? = null
        var faultName = "Hchat_quote_ai_config"
    }
    private val values = linkedMapOf<String, Any?>()
    private val listeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    init {
        if (file.isFile && file.length() > 0) {
            val root = JSONObject(file.readText())
            root.keys().forEach { key ->
                val value = root.get(key)
                values[key] = if (value is JSONArray) (0 until value.length()).map { value.getString(it) }.toSet() else value
            }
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
    private fun flush() {
        file.parentFile.mkdirs()
        val root = JSONObject()
        values.forEach { (key, value) -> root.put(key, if (value is Set<*>) JSONArray(value.toList()) else value) }
        file.writeText(root.toString())
    }
    override fun edit() = object : SharedPreferences.Editor {
        private val changes = linkedMapOf<String, Any?>()
        private var clear = false
        override fun clear() = apply { clear = true }
        override fun putString(key: String, value: String?) = apply { changes[key] = value }
        override fun putInt(key: String, value: Int) = apply { changes[key] = value }
        override fun putLong(key: String, value: Long) = apply { changes[key] = value }
        override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
        override fun putStringSet(key: String, value: Set<String>?) = apply { changes[key] = value }
        override fun commit(): Boolean {
            commits.add(name to changes.keys.toSet())
            val injected = if (name == faultName) fault.also { fault = null } else null
            if (injected == "false-clean") return false
            if (clear) values.clear()
            changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            if (injected == "readback") values["model"] = "FAULT-READBACK"
            flush()
            changes.keys.forEach { key -> listeners.toList().forEach { it.onSharedPreferenceChanged(this@FastKV, key) } }
            if (injected == "throw-mutated") error("injected commit failure after mutation")
            return injected != "false-mutated"
        }
    }
}
