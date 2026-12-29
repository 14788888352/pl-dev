package t.mma.utils

import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

object KavaReflector {
    var wrongDescriptor = false
    fun loadClass(name: String, loader: ClassLoader): Class<*>? = runCatching { Class.forName(name, false, loader) }.getOrNull()
    fun declaredMethods(clazz: Class<*>) = clazz.declaredMethods.toList()
    fun findDeclaredMethod(clazz: Class<*>, name: String, vararg args: Class<*>): Method? = runCatching {
        val candidate = if (wrongDescriptor && clazz.name.endsWith(".j3") && name == "h") "bad" else name
        clazz.getDeclaredMethod(candidate, *args).also { it.isAccessible = true }
    }.getOrNull()
    fun findDeclaredField(clazz: Class<*>, name: String): Field? = runCatching {
        clazz.getDeclaredField(name).also { it.isAccessible = true }
    }.getOrNull()
    fun findMethodRecursive(clazz: Class<*>, name: String, vararg args: Class<*>): Method? {
        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            findDeclaredMethod(current, name, *args)?.let { return it }
            current = current.superclass
        }
        return null
    }
    fun findConstructor(clazz: Class<*>, vararg args: Class<*>): Constructor<*>? = runCatching {
        clazz.getDeclaredConstructor(*args).also { it.isAccessible = true }
    }.getOrNull()
    fun isStatic(method: Method) = Modifier.isStatic(method.modifiers)
    fun isStatic(field: Field) = Modifier.isStatic(field.modifiers)
    fun isAbstract(method: Method) = Modifier.isAbstract(method.modifiers)
    fun invokeOrThrow(method: Method, receiver: Any?, vararg args: Any?) = method.invoke(receiver, *args)
    fun readFieldOrThrow(field: Field, receiver: Any?): Any? {
        val host = t.mma.hooks.items.quoteai.xiaowei.Host
        if (field.name == "b" && field.declaringClass.simpleName == host.missingSingleton) return null
        if (field.name == "nativeHandler" && host.zeroHandle) return 0L
        return field.get(receiver)
    }
    fun writeField(field: Field, receiver: Any?, value: Any?): Boolean = runCatching { field.set(receiver, value); true }.getOrDefault(false)
    fun newInstance(constructor: Constructor<*>, vararg args: Any?) = runCatching { constructor.newInstance(*args) }.getOrNull()
    fun newInstanceOrThrow(constructor: Constructor<*>, vararg args: Any?): Any? = constructor.newInstance(*args)
}
object HLog {
    val errors = ArrayList<Throwable>()
    fun e(message: String, error: Throwable) { errors.add(error) }
}
