package androidx.compose.runtime
@Target(AnnotationTarget.FUNCTION,AnnotationTarget.TYPE) annotation class Composable
class MutableState<T>(var value:T)
fun <T> mutableStateOf(value:T)=MutableState(value)
object Effects { val pending=mutableListOf<suspend ()->Unit>() }
fun LaunchedEffect(key:Any?,block:suspend ()->Unit) { Effects.pending.add(block) }
