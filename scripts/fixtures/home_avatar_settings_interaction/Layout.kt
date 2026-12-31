package androidx.compose.foundation.layout
import androidx.compose.ui.Modifier
object Arrangement { fun spacedBy(value: Float) = value }
fun Modifier.fillMaxWidth() = this
fun Modifier.padding(value: Float) = this
fun Column(modifier: Modifier = Modifier, verticalArrangement: Float = 0f, content: () -> Unit) { content() }
fun Box(content: () -> Unit) { content() }
