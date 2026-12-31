package android.content

import java.io.File

open class Context(val dataDir: File, val packageName: String) {
    val applicationContext: Context get() = this
    val filesDir = File(dataDir, "files")
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences = io.fastkv.FastKV(name)
    companion object { const val MODE_PRIVATE = 0 }
}
interface SharedPreferences {
    val all: Map<String, Any?>
    fun contains(key: String) = all.containsKey(key)
    fun getString(key: String, fallback: String?): String? = all[key]?.let { it as String } ?: fallback
    fun getBoolean(key: String, fallback: Boolean) = all[key]?.let { it as Boolean } ?: fallback
    fun getInt(key: String, fallback: Int) = all[key]?.let { it as Int } ?: fallback
    fun getLong(key: String, fallback: Long) = all[key]?.let { it as Long } ?: fallback
    fun getFloat(key: String, fallback: Float) = all[key]?.let { it as Float } ?: fallback
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)
    fun interface OnSharedPreferenceChangeListener { fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) }
    fun edit(): Editor
    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putFloat(key: String, value: Float): Editor
        fun putStringSet(key: String, value: Set<String>?): Editor
        fun remove(key: String): Editor
        fun apply()
        fun commit(): Boolean
    }
}
