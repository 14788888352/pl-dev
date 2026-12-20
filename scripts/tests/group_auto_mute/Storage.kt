package t.mma.preferences

import android.content.Context
import android.content.MemoryPreferences
import java.util.IdentityHashMap

object HchatStorage {
    private val configurations = IdentityHashMap<Context, MutableMap<String, MemoryPreferences>>()
    private val runtimes = IdentityHashMap<Context, MutableMap<String, MemoryPreferences>>()
    fun preferences(context: Context, name: String): MemoryPreferences =
        configurations.getOrPut(context) { linkedMapOf() }.getOrPut(name) { MemoryPreferences() }
    fun runtimePreferences(context: Context, name: String): MemoryPreferences =
        runtimes.getOrPut(context) { linkedMapOf() }.getOrPut(name) { MemoryPreferences() }
}
