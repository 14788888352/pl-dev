package t.mma.dexkit

import android.content.Context
import android.content.SharedPreferences
import t.mma.hooks.api.runtime.WeChatVersionApi
import t.mma.preferences.HchatStorage
import org.luckypray.dexkit.wrap.DexMethod
import java.lang.reflect.Constructor
import java.lang.reflect.Method

object DexMethodCache {
    private const val CACHE_KEY = "cache.key"

    fun prefs(context: Context, name: String): SharedPreferences {
        return HchatStorage.runtimePreferences(context, name)
    }

    fun runtimeKey(context: Context, classLoader: ClassLoader): String {
        return WeChatVersionApi.buildCacheKey(context, classLoader)
    }

    fun load(
        prefs: SharedPreferences,
        runtimeKey: String,
        classLoader: ClassLoader,
        name: String
    ): Method? {
        if (runtimeKey.isBlank()) return null
        if (!ensureRuntimeKey(prefs, runtimeKey)) return null
        val descriptor = prefs.getString(name, "")?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { DexMethod(descriptor).getMethodInstance(classLoader) }
            .onFailure { removeDescriptor(prefs, name) }
            .getOrNull()
    }

    /**
     * Reuses a descriptor located in another process of the same WeChat runtime.
     * The final cache-key segment is the process ClassLoader fingerprint; every
     * package, version, APK and Tinker segment before it must still match. The
     * descriptor is resolved again against the current process ClassLoader.
     */
    fun loadCrossProcess(
        prefs: SharedPreferences,
        runtimeKey: String,
        classLoader: ClassLoader,
        name: String
    ): Method? {
        if (runtimeKey.isBlank()) return null
        val cachedRuntimeKey = prefs.getString(CACHE_KEY, "").orEmpty()
        if (!sameRuntimeAcrossProcesses(cachedRuntimeKey, runtimeKey)) return null
        val descriptor = prefs.getString(name, "")?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { DexMethod(descriptor).getMethodInstance(classLoader) }
            .onFailure { removeDescriptor(prefs, name) }
            .getOrNull()
    }

    fun save(
        prefs: SharedPreferences,
        runtimeKey: String,
        name: String,
        method: Method?
    ) {
        if (runtimeKey.isBlank() || method == null) return
        runCatching {
            val editor = prefs.edit()
            if (prefs.getString(CACHE_KEY, "") != runtimeKey) {
                editor.clear()
            }
            editor
                .putString(CACHE_KEY, runtimeKey)
                .putString(name, method.toDexDescriptor())
                .commit()
        }
    }

    fun loadConstructor(
        prefs: SharedPreferences,
        runtimeKey: String,
        classLoader: ClassLoader,
        name: String
    ): Constructor<*>? {
        if (runtimeKey.isBlank()) return null
        if (!ensureRuntimeKey(prefs, runtimeKey)) return null
        val descriptor = prefs.getString(name, "")?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { DexMethod(descriptor).getConstructorInstance(classLoader) }
            .onFailure { removeDescriptor(prefs, name) }
            .getOrNull()
    }

    fun saveConstructor(
        prefs: SharedPreferences,
        runtimeKey: String,
        name: String,
        constructor: Constructor<*>?
    ) {
        if (runtimeKey.isBlank() || constructor == null) return
        runCatching {
            val editor = prefs.edit()
            if (prefs.getString(CACHE_KEY, "") != runtimeKey) {
                editor.clear()
            }
            editor
                .putString(CACHE_KEY, runtimeKey)
                .putString(name, constructor.toDexDescriptor())
                .commit()
        }
    }

    fun loadList(
        prefs: SharedPreferences,
        runtimeKey: String,
        classLoader: ClassLoader,
        name: String
    ): List<Method> {
        if (runtimeKey.isBlank()) return emptyList()
        if (!ensureRuntimeKey(prefs, runtimeKey)) return emptyList()
        val descriptors = prefs.getString(name, "")?.takeIf { it.isNotBlank() } ?: return emptyList()
        var failed = false
        val methods = descriptors.split('\n').mapNotNull { descriptor ->
            descriptor.takeIf { it.isNotBlank() }?.let {
                runCatching { DexMethod(it).getMethodInstance(classLoader) }
                    .onFailure { failed = true }
                    .getOrNull()
            }
        }
        if (failed) removeDescriptor(prefs, name)
        return methods
    }

    fun loadListCrossProcess(
        prefs: SharedPreferences,
        runtimeKey: String,
        classLoader: ClassLoader,
        name: String
    ): List<Method> {
        if (runtimeKey.isBlank()) return emptyList()
        val cachedRuntimeKey = prefs.getString(CACHE_KEY, "").orEmpty()
        if (!sameRuntimeAcrossProcesses(cachedRuntimeKey, runtimeKey)) return emptyList()
        val descriptors = prefs.getString(name, "")?.takeIf { it.isNotBlank() } ?: return emptyList()
        var failed = false
        val methods = descriptors.split('\n').mapNotNull { descriptor ->
            descriptor.takeIf { it.isNotBlank() }?.let {
                runCatching { DexMethod(it).getMethodInstance(classLoader) }
                    .onFailure { failed = true }
                    .getOrNull()
            }
        }
        if (failed) removeDescriptor(prefs, name)
        return methods
    }

    fun saveList(
        prefs: SharedPreferences,
        runtimeKey: String,
        name: String,
        methods: List<Method>
    ) {
        if (runtimeKey.isBlank() || methods.isEmpty()) return
        runCatching {
            val editor = prefs.edit()
            if (prefs.getString(CACHE_KEY, "") != runtimeKey) {
                editor.clear()
            }
            editor
                .putString(CACHE_KEY, runtimeKey)
                .putString(name, methods.distinctBy { it.toGenericString() }.joinToString("\n") { it.toDexDescriptor() })
                .commit()
        }
    }

    fun clear(
        prefs: SharedPreferences,
        runtimeKey: String,
        name: String
    ) {
        runCatching {
            val editor = prefs.edit()
            if (prefs.getString(CACHE_KEY, "") != runtimeKey) {
                editor.clear().putString(CACHE_KEY, runtimeKey)
            }
            editor.remove(name).commit()
        }
    }

    private fun removeDescriptor(prefs: SharedPreferences, name: String) {
        runCatching { prefs.edit().remove(name).commit() }
    }

    private fun Method.toDexDescriptor(): String {
        return buildString {
            append('L')
            append(declaringClass.name.replace('.', '/'))
            append(";->")
            append(name)
            append('(')
            parameterTypes.forEach { append(it.toDexType()) }
            append(')')
            append(returnType.toDexType())
        }
    }

    private fun Constructor<*>.toDexDescriptor(): String {
        return buildString {
            append('L')
            append(declaringClass.name.replace('.', '/'))
            append(";-><init>(")
            parameterTypes.forEach { append(it.toDexType()) }
            append(")V")
        }
    }

    private fun Class<*>.toDexType(): String {
        if (isPrimitive) {
            return when (this) {
                java.lang.Void.TYPE -> "V"
                java.lang.Boolean.TYPE -> "Z"
                java.lang.Byte.TYPE -> "B"
                java.lang.Character.TYPE -> "C"
                java.lang.Short.TYPE -> "S"
                java.lang.Integer.TYPE -> "I"
                java.lang.Long.TYPE -> "J"
                java.lang.Float.TYPE -> "F"
                java.lang.Double.TYPE -> "D"
                else -> "V"
            }
        }
        if (isArray) return name.replace('.', '/')
        return "L${name.replace('.', '/')};"
    }

    private fun ensureRuntimeKey(prefs: SharedPreferences, runtimeKey: String): Boolean {
        if (runtimeKey.isBlank()) return false
        if (prefs.getString(CACHE_KEY, "") == runtimeKey) return true
        val updated = runCatching {
            prefs.edit()
                .clear()
                .putString(CACHE_KEY, runtimeKey)
                .commit()
        }.getOrDefault(false)
        return updated && prefs.getString(CACHE_KEY, "") == runtimeKey
    }

    private fun sameRuntimeAcrossProcesses(cachedRuntimeKey: String, runtimeKey: String): Boolean {
        if (cachedRuntimeKey.isBlank() || runtimeKey.isBlank()) return false
        if (cachedRuntimeKey == runtimeKey) return true
        val cachedIdentity = cachedRuntimeKey.substringBeforeLast('|', "")
        val runtimeIdentity = runtimeKey.substringBeforeLast('|', "")
        return cachedIdentity.isNotBlank() && cachedIdentity == runtimeIdentity
    }
}
