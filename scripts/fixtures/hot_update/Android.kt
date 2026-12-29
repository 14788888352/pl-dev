package android.content

open class Context(open val packageName: String = "com.tencent.mm") {
    open val applicationContext: Context get() = this
    val packageManager = android.content.pm.PackageManager(packageName)
    var fixturePatchTag = "base"
    var fixtureApkStamp = "apk-1"
}

class Intent {
    private val extras = mutableMapOf<String, Any?>()
    fun putExtra(key: String, value: Int): Intent { extras[key] = value; return this }
    fun getIntExtra(key: String, fallback: Int): Int = extras[key] as? Int ?: fallback
}

interface SharedPreferences {
    fun getBoolean(key: String, defValue: Boolean): Boolean
    fun getString(key: String, defValue: String?): String?
    fun edit(): Editor
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)
    fun interface OnSharedPreferenceChangeListener {
        fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?)
    }
    interface Editor {
        fun putBoolean(key: String, value: Boolean): Editor
        fun putString(key: String, value: String?): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun commit(): Boolean
        fun apply()
    }
}
