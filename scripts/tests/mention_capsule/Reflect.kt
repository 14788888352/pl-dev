package t.mma.utils

import java.lang.reflect.Field
import java.lang.reflect.Method

object HLog {
    var errors = 0
    fun d(value: String) {}
    fun i(value: String) {}
    fun e(value: String) { errors++ }
    fun e(value: String, error: Throwable) { errors++ }
}
object KavaReflector {
    fun declaredMethods(type: Class<*>) = type.declaredMethods.toList()
    fun declaredFields(type: Class<*>) = type.declaredFields.toList()
    fun loadClass(name: String, loader: ClassLoader) = runCatching { loader.loadClass(name) }.getOrNull()
    fun findDeclaredField(type: Class<*>, name: String) = runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
    fun findMethod(type: Class<*>?, name: String, vararg params: Class<*>): Method? =
        type?.declaredMethods?.firstOrNull { it.name == name && it.parameterTypes.contentEquals(params) }?.apply { isAccessible = true }
    fun findMethodRecursive(type: Class<*>?, name: String, vararg params: Class<*>): Method? =
        findMethod(type, name, *params) ?: type?.superclass?.let { findMethodRecursive(it, name, *params) }
    fun readField(field: Field, receiver: Any?) = runCatching { field.isAccessible = true; field.get(receiver) }.getOrNull()
    fun readField(receiver: Any?, name: String): Any? {
        var type = receiver?.javaClass
        while (type != null) {
            findDeclaredField(type, name)?.let { return readField(it, receiver) }
            type = type.superclass
        }
        return null
    }
    fun invoke(method: Method?, receiver: Any?, vararg args: Any?): Any? = runCatching {
        method?.isAccessible = true; method?.invoke(receiver, *args)
    }.getOrNull()
    fun invokeMethod(receiver: Any?, name: String, vararg args: Any?): Any? {
        var type = receiver?.javaClass
        while (type != null) {
            val method = type.declaredMethods.firstOrNull { method ->
                method.name == name && method.parameterCount == args.size &&
                    method.parameterTypes.zip(args).all { (expected, value) ->
                        value == null || expected.isInstance(value) || expected.isPrimitive
                    }
            }
            if (method != null) return invoke(method, receiver, *args)
            type = type.superclass
        }
        return null
    }
}
