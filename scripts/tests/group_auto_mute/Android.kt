package android.content

open class Context

interface SharedPreferences {
    val all: Map<String, *>
    fun getString(key: String, defaultValue: String?): String?
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun contains(key: String): Boolean
    fun edit(): Editor
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)

    fun interface OnSharedPreferenceChangeListener {
        fun onSharedPreferenceChanged(preferences: SharedPreferences, key: String?)
    }

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun remove(key: String): Editor
        fun commit(): Boolean
        fun apply()
    }
}

class MemoryPreferences : SharedPreferences {
    private val values = linkedMapOf<String, Any>()
    private val listeners = linkedSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    var failNextCommit = false
    override val all: Map<String, *> get() = values.toMap()
    override fun getString(key: String, defaultValue: String?): String? = values[key] as? String ?: defaultValue
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = values[key] as? Boolean ?: defaultValue
    override fun contains(key: String): Boolean = values.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners.add(listener)
    }
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners.remove(listener)
    }
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val changed = linkedMapOf<String, Any?>()
        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { changed[key] = value }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { changed[key] = value }
        override fun remove(key: String): SharedPreferences.Editor = apply { changed[key] = null }
        override fun commit(): Boolean {
            if (failNextCommit) {
                failNextCommit = false
                return false
            }
            for ((key, value) in changed) {
                if (value == null) values.remove(key) else values[key] = value
            }
            for (key in changed.keys) listeners.toList().forEach { it.onSharedPreferenceChanged(this@MemoryPreferences, key) }
            return true
        }
        override fun apply() { check(commit()) { "fixture preference commit failed" } }
    }
}
