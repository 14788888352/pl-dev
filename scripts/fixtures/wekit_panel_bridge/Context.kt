package android.content

import java.io.File

open class Context(val fixtureDirectory: File = File(".")) {
    open val applicationContext: Context? get() = this
    open val filesDir: File get() = fixtureDirectory
    open val packageName: String get() = "t.mma"
    open val resources = android.content.res.Resources()
    open val contentResolver = ContentResolver()
    open fun createPackageContext(name: String, flags: Int): Context = this
    open fun createConfigurationContext(configuration: android.content.res.Configuration): Context = this
    open fun getString(id: Int, vararg args: Any): String = "resource:$id"
}

open class ContentResolver {
    open fun openInputStream(uri: android.net.Uri): java.io.InputStream? = uri.fixtureBytes.inputStream()
}

open class Intent(val action: String? = null) {
    var data: android.net.Uri? = null
    private var fixtureType: String? = null
    // Android's fluent setter returns Intent; a Kotlin var setter returns void
    // and cannot link callers compiled against the real Android SDK.
    fun setType(type: String?): Intent = apply { fixtureType = type }
    fun getType(): String? = fixtureType
    fun addCategory(category: String): Intent = this
    fun addFlags(flags: Int): Intent = this
}

interface SharedPreferences {
    fun getString(key: String, default: String?): String?
    fun getBoolean(key: String, default: Boolean): Boolean
    fun contains(key: String): Boolean
    fun edit(): Editor
    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun commit(): Boolean
        fun apply()
    }
}

class FixturePreferences : SharedPreferences {
    val values = linkedMapOf<String, Any>()
    var writes = 0
    var successful = true
    var beforeCommit: (() -> Unit)? = null
    override fun getString(key: String, default: String?) = (values[key] ?: default) as String?
    override fun getBoolean(key: String, default: Boolean) = (values[key] ?: default) as Boolean
    override fun contains(key: String) = key in values
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val pending = linkedMapOf<String, Any?>()
        override fun putString(key: String, value: String?) = apply { pending[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
        override fun commit(): Boolean {
            beforeCommit?.invoke()
            writes++
            // Real Android may update its memory map even when the disk commit fails.
            pending.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            return successful
        }
        override fun apply() { commit() }
    }
}
