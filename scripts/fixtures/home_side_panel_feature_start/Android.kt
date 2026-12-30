package android.content

open class Context {
    open val packageName = "com.tencent.mm"
    val packageManager = android.content.pm.PackageManager()
    val applicationContext: Context get() = this
    fun getString(id: Int) = "resource-$id"
}

class SharedPreferences {
    fun interface OnSharedPreferenceChangeListener { fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) }
    val values = mutableMapOf<String, Boolean>()
    val listeners = linkedSetOf<OnSharedPreferenceChangeListener>()
    var writes = 0
    fun getBoolean(key: String, fallback: Boolean) = values[key] ?: fallback
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) { listeners.add(listener) }
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) { listeners.remove(listener) }
    fun edit() = Editor()
    inner class Editor {
        private val changes = mutableMapOf<String, Boolean>()
        fun putBoolean(key: String, value: Boolean): Editor { changes[key] = value; return this }
        fun apply() {
            changes.forEach { (key, value) ->
                val changed = values[key] != value
                values[key] = value; writes++
                if (changed) listeners.toList().forEach { it.onSharedPreferenceChanged(this@SharedPreferences, key) }
            }
        }
    }
}
