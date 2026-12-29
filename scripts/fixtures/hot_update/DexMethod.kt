package org.luckypray.dexkit.wrap

import java.lang.reflect.Constructor
import java.lang.reflect.Method

class DexMethod(private val descriptor: String) {
    private fun parts(loader: ClassLoader): Pair<Class<*>, Array<Class<*>>> {
        val owner = descriptor.substringAfter('L').substringBefore(';').replace('/', '.')
        var args = descriptor.substringAfter('(').substringBefore(')')
        val parameters = mutableListOf<Class<*>>()
        while (args.isNotEmpty()) {
            val length = if (args[0] == 'L') args.indexOf(';') + 1 else 1
            val type = args.take(length)
            parameters += when (type) {
                "I" -> Integer.TYPE
                "Z" -> java.lang.Boolean.TYPE
                "J" -> java.lang.Long.TYPE
                "F" -> java.lang.Float.TYPE
                "D" -> java.lang.Double.TYPE
                "B" -> java.lang.Byte.TYPE
                "S" -> java.lang.Short.TYPE
                "C" -> java.lang.Character.TYPE
                else -> loader.loadClass(type.removePrefix("L").removeSuffix(";").replace('/', '.'))
            }
            args = args.drop(length)
        }
        return loader.loadClass(owner) to parameters.toTypedArray()
    }
    fun getMethodInstance(loader: ClassLoader): Method {
        val (owner, parameters) = parts(loader)
        return owner.getDeclaredMethod(descriptor.substringAfter("->").substringBefore('('), *parameters).apply { isAccessible = true }
    }
    fun getConstructorInstance(loader: ClassLoader): Constructor<*> {
        val (owner, parameters) = parts(loader)
        return owner.getDeclaredConstructor(*parameters).apply { isAccessible = true }
    }
}
