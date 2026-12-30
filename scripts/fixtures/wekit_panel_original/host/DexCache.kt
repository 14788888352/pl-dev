package t.mma.dexkit

import android.content.Context
import android.content.SharedPreferences
import java.lang.reflect.Method

class DexFinder

object DexMethodCache {
    fun prefs(context: Context, name: String): SharedPreferences = TODO("host descriptor storage")
    fun runtimeKey(context: Context, classLoader: ClassLoader): String = TODO("host runtime key")
    fun load(prefs: SharedPreferences, runtimeKey: String, classLoader: ClassLoader, name: String): Method? = null
    fun save(prefs: SharedPreferences, runtimeKey: String, name: String, method: Method?) = Unit
    fun clear(prefs: SharedPreferences, runtimeKey: String, name: String) = Unit
}
