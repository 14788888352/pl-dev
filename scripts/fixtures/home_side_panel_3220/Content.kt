package android.content

open class Context {
    val resources = android.content.res.Resources()
    val packageManager = android.content.pm.PackageManager()
    val packageName = "com.tencent.mm"
    open val applicationContext: Context get() = this
}
class Intent(val value: String = "")

class SharedPreferences {
    val values = mutableMapOf<String, Any?>()
    val listeners = mutableSetOf<OnSharedPreferenceChangeListener>()
    fun contains(key: String) = values.containsKey(key)
    fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    fun getString(key: String, default: String?) = values[key] as? String ?: default
    fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    fun getFloat(key: String, default: Float) = values[key] as? Float ?: default
    fun edit() = Editor(this)
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) { listeners += listener }
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) { listeners -= listener }
    fun interface OnSharedPreferenceChangeListener { fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) }
    class Editor(private val prefs: SharedPreferences) {
        private val changes = linkedMapOf<String, Any?>()
        fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
        fun putString(key: String, value: String?) = apply { changes[key] = value }
        fun putLong(key: String, value: Long) = apply { changes[key] = value }
        fun putInt(key: String, value: Int) = apply { changes[key] = value }
        fun putFloat(key: String, value: Float) = apply { changes[key] = value }
        fun apply() { changes.forEach { (key, value) -> prefs.values[key] = value; prefs.listeners.toList().forEach { it.onSharedPreferenceChanged(prefs, key) } } }
        fun commit(): Boolean { apply(); return true }
    }
}
