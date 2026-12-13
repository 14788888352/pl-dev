package android.content

import android.net.Uri
import java.io.File

/** Android IO boundaries only; production settings/storage/archive are compiled unchanged. */
open class Context(val dataDir: File, val packageName: String = "com.quote.presets") {
    val applicationContext: Context get() = this
    val filesDir = File(dataDir, "files").apply { mkdirs() }
    val cacheDir = File(dataDir, "cache").apply { mkdirs() }
    val contentResolver = Resolver()
    private val legacy = mutableMapOf<String, SharedPreferences>()
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences = legacy.getOrPut(name) {
        io.fastkv.FastKV(File(dataDir, "legacy/$name.json"), name)
    }
    companion object { const val MODE_PRIVATE = 0 }
}

class Resolver {
    fun openOutputStream(uri: Uri, mode: String) = uri.file.outputStream()
    fun openInputStream(uri: Uri) = uri.file.inputStream()
}

interface SharedPreferences {
    val all: Map<String, Any?>
    fun contains(key: String) = all.containsKey(key)
    fun getString(key: String, fallback: String?): String? = all[key] as? String ?: fallback
    fun getBoolean(key: String, fallback: Boolean): Boolean = all[key] as? Boolean ?: fallback
    fun getInt(key: String, fallback: Int): Int = all[key] as? Int ?: fallback
    fun getLong(key: String, fallback: Long): Long = all[key] as? Long ?: fallback
    fun getFloat(key: String, fallback: Float): Float = all[key] as? Float ?: fallback
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) {}
    fun interface OnSharedPreferenceChangeListener {
        fun onSharedPreferenceChanged(preferences: SharedPreferences, key: String?)
    }
    fun edit(): Editor
    interface Editor {
        fun clear(): Editor
        fun putString(key: String, value: String?): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putFloat(key: String, value: Float): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun putStringSet(key: String, value: Set<String>?): Editor
        fun commit(): Boolean
        fun apply() { commit() }
    }
}
