package t.mma.utils

import java.lang.reflect.Modifier
import java.util.concurrent.CopyOnWriteArrayList

object HLog {
    data class Entry(val message: String, val error: Throwable?, val thread: String)
    val entries = CopyOnWriteArrayList<Entry>()
    fun e(message: String, error: Throwable? = null) { entries += Entry(message, error, Thread.currentThread().name) }
}

object KavaReflector {
    @Volatile var fault = ""
    val loads = CopyOnWriteArrayList<String>()
    val loaders = CopyOnWriteArrayList<ClassLoader>()
    val lookups = CopyOnWriteArrayList<String>()
    fun loadClass(name: String, loader: ClassLoader): Class<*>? {
        loads += name
        loaders += loader
        if (fault == "missing:$name") return null
        return runCatching { Class.forName(name, false, loader) }.getOrNull()
    }
    fun findDeclaredMethod(type: Class<*>, name: String, vararg args: Class<*>): java.lang.reflect.Method? {
        lookups += "${type.name}.$name(${args.joinToString { it.name }})"
        if (fault == "no-launch" && type.simpleName == "ZIDL__nzUsqdwB") return null
        if (fault == "wrong-launch" && type.simpleName == "ZIDL__nzUsqdwB") {
            return type.getDeclaredMethod(name, ByteArray::class.java, Long::class.javaPrimitiveType, ByteArray::class.java)
        }
        return runCatching { type.getDeclaredMethod(name, *args) }.getOrNull()
    }
    fun findConstructor(type: Class<*>, vararg args: Class<*>) =
        if (fault == "no-marker") null else runCatching { type.getDeclaredConstructor(*args) }.getOrNull()
    fun isStatic(method: java.lang.reflect.Method) = Modifier.isStatic(method.modifiers) ||
        (fault == "static-launch" && method.declaringClass.simpleName == "ZIDL__nzUsqdwB")
    fun isAbstract(method: java.lang.reflect.Method) = Modifier.isAbstract(method.modifiers) ||
        (fault == "abstract-launch" && method.declaringClass.simpleName == "ZIDL__nzUsqdwB")
}
