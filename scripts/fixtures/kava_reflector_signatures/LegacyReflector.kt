package t.mma.reflector.fixture

import com.highcapable.kavaref.KavaRef.Companion.resolve
import java.lang.reflect.Constructor
import java.lang.reflect.Method

/** Same empty-parameters shape as the pre-fix helper, used as a negative control. */
object LegacyReflector {
    @JvmStatic
    fun findMethod(clazz: Class<*>?, name: String?, vararg parameterTypes: Class<*>): Method? {
        if (clazz == null || name.isNullOrEmpty()) return null
        return runCatching {
            clazz.resolve().optional(silent = true).firstMethodOrNull {
                this.name = name
                parameters(*parameterTypes)
            }?.self?.also { it.isAccessible = true }
        }.getOrNull()
    }

    @JvmStatic
    fun findConstructor(clazz: Class<*>?, vararg parameterTypes: Class<*>): Constructor<*>? {
        if (clazz == null) return null
        return runCatching {
            clazz.resolve().optional(silent = true).firstConstructorOrNull {
                parameters(*parameterTypes)
            }?.self?.also { it.isAccessible = true }
        }.getOrNull()
    }
}
