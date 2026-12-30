package android.content

import android.content.res.Resources
import java.io.File

abstract class Context {
    companion object { const val MODE_PRIVATE: Int = 0 }
    open val applicationContext: Context get() = this
    open val packageName = "com.tencent.mm"
    open val packageManager = android.content.pm.PackageManager()
    abstract val cacheDir: File
    abstract val resources: Resources
    abstract fun getSharedPreferences(name: String, mode: Int): SharedPreferences
}

open class ContextWrapper(val baseContext: Context) : Context() {
    override val cacheDir: File get() = baseContext.cacheDir
    override val resources: Resources get() = baseContext.resources
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = baseContext.getSharedPreferences(name, mode)
}

interface ComponentCallbacks {
    fun onConfigurationChanged(newConfig: android.content.res.Configuration)
    fun onLowMemory()
}

interface SharedPreferences {
    val all: Map<String, *>
    fun getBoolean(key: String, defValue: Boolean): Boolean
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)
    fun edit(): Editor
    interface Editor {
        fun putBoolean(key: String, value: Boolean): Editor
        fun putInt(key: String, value: Int): Editor
        fun clear(): Editor
        fun apply()
    }
    fun interface OnSharedPreferenceChangeListener { fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) }
}

class TestSharedPreferences : SharedPreferences {
    private val values = LinkedHashMap<String, Any?>()
    private val listeners = LinkedHashSet<SharedPreferences.OnSharedPreferenceChangeListener>()
    override val all: Map<String, *> get() = synchronized(values) { values.toMap() }
    override fun getBoolean(key: String, defValue: Boolean): Boolean = all[key] as? Boolean ?: defValue
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) { listeners += listener }
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) { listeners -= listener }
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private var clear = false
        private val puts = LinkedHashMap<String, Any?>()
        override fun putBoolean(key: String, value: Boolean) = apply { puts[key] = value }
        override fun putInt(key: String, value: Int) = apply { puts[key] = value }
        override fun clear() = apply { clear = true }
        override fun apply() {
            val changed = LinkedHashSet<String>()
            synchronized(values) {
                if (clear) { changed += values.keys; values.clear() }
                puts.forEach { (key, value) -> if (values[key] != value) changed += key; values[key] = value }
            }
            listeners.toList().forEach { listener ->
                if (clear) listener.onSharedPreferenceChanged(this@TestSharedPreferences, null)
                else changed.forEach { listener.onSharedPreferenceChanged(this@TestSharedPreferences, it) }
            }
        }
    }
}
