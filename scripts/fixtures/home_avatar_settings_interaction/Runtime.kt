package androidx.compose.runtime

import kotlin.reflect.KProperty

/** Deterministic callback/remember port, not a Compose renderer. */
annotation class Composable
class MutableState<T>(initial: T) {
    var value = initial
        set(next) {
            if (field == next) return
            field = next
            Slots.events += "state:$next"
            Slots.invalidated = true
        }
}
fun <T> mutableStateOf(value: T) = MutableState(value)
operator fun <T> MutableState<T>.getValue(owner: Any?, property: KProperty<*>) = value
operator fun <T> MutableState<T>.setValue(owner: Any?, property: KProperty<*>, value: T) { this.value = value }
object Slots {
    data class Entry(val keys: List<Any?>, val value: Any?)
    val entries = linkedMapOf<String, Entry>()
    val effects = linkedMapOf<String, Pair<List<Any?>, () -> Unit>>()
    val events = mutableListOf<String>()
    var invalidated = true
    fun site(): String = Throwable().stackTrace.first { it.className.endsWith("SettingsContentKt") }.toString()
    fun dispose() {
        effects.values.toList().forEach { it.second() }
        effects.clear(); entries.clear(); invalidated = true
    }
}
@Suppress("UNCHECKED_CAST")
fun <T> remember(vararg keys: Any?, calculation: () -> T): T {
    val site = Slots.site()
    val old = Slots.entries[site]
    if (old != null && old.keys == keys.toList()) return old.value as T
    return calculation().also { Slots.entries[site] = Slots.Entry(keys.toList(), it) }
}
class DisposeScope { fun onDispose(action: () -> Unit) = action }
fun DisposableEffect(vararg keys: Any?, effect: DisposeScope.() -> (() -> Unit)) {
    val site = Slots.site()
    val old = Slots.effects[site]
    if (old?.first == keys.toList()) return
    old?.second?.invoke()
    Slots.effects[site] = keys.toList() to DisposeScope().effect()
}
