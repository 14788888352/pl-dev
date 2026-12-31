package android.content

open class Context {
    val packageName = "com.tencent.mm"
    val packageManager = android.content.pm.PackageManager()
    val prefs = SharedPreferences()
}

class SharedPreferences {
    fun interface OnSharedPreferenceChangeListener { fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) }
    val data = mutableMapOf<String, Any>()
    val listeners = mutableListOf<OnSharedPreferenceChangeListener>()
    fun getBoolean(key: String, fallback: Boolean) = data[key] as? Boolean ?: fallback
    fun getInt(key: String, fallback: Int) = data[key] as? Int ?: fallback
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) { listeners += listener }
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) { listeners -= listener }
    fun edit() = Editor()
    inner class Editor {
        private val changes = mutableMapOf<String, Any>()
        fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
        fun apply() { data.putAll(changes); changes.keys.forEach { key -> listeners.toList().forEach { it.onSharedPreferenceChanged(this@SharedPreferences, key) } } }
    }
}
