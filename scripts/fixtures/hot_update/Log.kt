package t.mma.utils

object HLog {
    val messages = mutableListOf<String>()
    val errors = mutableListOf<Throwable?>()
    fun e(value: String, throwable: Throwable? = null) { messages += value; errors += throwable; println("HLOG $value") }
    fun w(value: String) { messages += value }
    fun i(value: String) { messages += value }
    fun d(value: String) { messages += value }
}

// Exact public signatures from production KavaReflector.kt, not an alternate
// feature implementation. Host fixture members use ordinary JVM reflection.
object KavaReflector {
    fun loadClass(name: String?, classLoader: ClassLoader?): Class<*>? =
        if (name.isNullOrEmpty()) null else runCatching { Class.forName(name, false, classLoader) }.getOrNull()
    fun declaredMethods(clazz: Class<*>?): List<java.lang.reflect.Method> =
        clazz?.declaredMethods?.toList().orEmpty().onEach { it.isAccessible = true }
    fun findDeclaredMethod(clazz: Class<*>?, name: String?, vararg parameterTypes: Class<*>): java.lang.reflect.Method? =
        if (clazz == null || name.isNullOrEmpty()) null else
            runCatching { clazz.getDeclaredMethod(name, *parameterTypes).apply { isAccessible = true } }.getOrNull()
    fun findMethod(clazz: Class<*>?, name: String?, vararg parameterTypes: Class<*>): java.lang.reflect.Method? =
        findDeclaredMethod(clazz, name, *parameterTypes) ?: if (clazz == null || name.isNullOrEmpty()) null else
            runCatching { clazz.getMethod(name, *parameterTypes).apply { isAccessible = true } }.getOrNull()
    fun invoke(method: java.lang.reflect.Method?, receiver: Any?, vararg args: Any?): Any? =
        runCatching { method?.apply { isAccessible = true }?.invoke(receiver, *args) }.getOrNull()
    fun invokeOrThrow(method: java.lang.reflect.Method?, receiver: Any?, vararg args: Any?): Any? =
        requireNotNull(method).apply { isAccessible = true }.invoke(receiver, *args)
    fun isStatic(method: java.lang.reflect.Method?) = method != null && java.lang.reflect.Modifier.isStatic(method.modifiers)
    fun isAbstract(method: java.lang.reflect.Method?) = method != null && java.lang.reflect.Modifier.isAbstract(method.modifiers)
    fun isPublic(method: java.lang.reflect.Method?) = method != null && java.lang.reflect.Modifier.isPublic(method.modifiers)
    fun modifiers(method: java.lang.reflect.Method?): Int = method?.modifiers ?: 0
}
