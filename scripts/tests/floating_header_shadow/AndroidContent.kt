package android.content

open class Context { val resources = android.content.res.Resources() }
interface SharedPreferences {
    fun getInt(key: String, fallback: Int): Int
    fun getBoolean(key: String, fallback: Boolean): Boolean
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)
    fun interface OnSharedPreferenceChangeListener {
        fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?)
    }
}
