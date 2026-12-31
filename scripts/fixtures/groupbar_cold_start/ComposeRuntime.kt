package androidx.compose.runtime

import kotlin.reflect.KProperty
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE) annotation class Composable
class State<T>(var value: T)
fun <T> mutableStateOf(value: T) = State(value)
operator fun <T> State<T>.getValue(owner: Any?, property: KProperty<*>) = value
operator fun <T> State<T>.setValue(owner: Any?, property: KProperty<*>, next: T) { value = next }
