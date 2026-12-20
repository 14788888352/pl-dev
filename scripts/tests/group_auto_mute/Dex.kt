package t.mma.dexkit

import android.content.Context
import android.content.SharedPreferences
import org.luckypray.dexkit.query.FindMethod
import t.mma.preferences.HchatStorage
import java.lang.reflect.Method

@Suppress("UNUSED_PARAMETER")
class Host {
    fun old(a: String, b: String, c: Any, d: Int, e: Int, f: Int, g: String, h: Any, i: Boolean, j: Boolean) = true
    fun current(a: String, b: String, c: Any, d: Int, e: Int, f: Int, g: String, h: Any, i: Boolean, j: Boolean, k: Int) = true
    fun invalid(a: String, b: String, c: String, d: Int, e: Int, f: Int, g: String, h: Any, i: Boolean, j: Boolean) = true
}

fun hostMethod(name: String): Method = Host::class.java.declaredMethods.single { it.name == name }

class MethodData(private val method: Method) {
    val paramTypeNames = method.parameterTypes.map { it.name }
    fun getMethodInstance(loader: ClassLoader): Method = method.also { check(loader === Host::class.java.classLoader) }
}

class Manager {
    var searches = 0
    var names = listOf("invalid", "current")
    fun <T> withCurrentBridge(query: (Manager) -> T): T = query(this)
    fun findMethod(query: FindMethod): List<MethodData> {
        searches++
        check(query.matcher.type == "boolean" && query.matcher.counts == 10..11)
        check(query.matcher.anchors == listOf("MicroMsg.ChatroomMembersLogic", "SyncAddChatroomMember"))
        return names.map { MethodData(hostMethod(it)) }
    }
}

object DexMethodCache {
    fun prefs(context: Context, name: String): SharedPreferences = HchatStorage.runtimePreferences(context, name)
    fun runtimeKey(context: Context, loader: ClassLoader) = "runtime"
    fun load(prefs: SharedPreferences, key: String, loader: ClassLoader, name: String): Method? =
        prefs.getString("$key:$name", null)?.let(::hostMethod)
    fun save(prefs: SharedPreferences, key: String, name: String, method: Method) {
        prefs.edit().putString("$key:$name", method.name).apply()
    }
}
