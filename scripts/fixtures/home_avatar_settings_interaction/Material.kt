package androidx.compose.material3

import androidx.compose.ui.Modifier
import androidx.compose.ui.window.PopupProperties

object MaterialTheme {
    object typography { val titleMedium = 1; val bodySmall = 2 }
    object colorScheme { val onSurfaceVariant = 3 }
}
object Captures {
    lateinit var open: () -> Unit
    var expanded = false
    var dismiss: () -> Unit = {}
    var properties = PopupProperties()
    val options = mutableListOf<() -> Unit>()
    val texts = mutableListOf<String>()
    data class SliderCallback(val value: Float, val range: ClosedFloatingPointRange<Float>,
                              val change: (Float) -> Unit, val finish: () -> Unit)
    val sliders = mutableListOf<SliderCallback>()
    fun begin() { options.clear(); texts.clear(); sliders.clear() }
}
fun Card(modifier: Modifier = Modifier, content: () -> Unit) { content() }
fun Text(text: String, style: Int = 0, color: Int = 0) { Captures.texts += text }
fun OutlinedButton(onClick: () -> Unit, content: () -> Unit) { Captures.open = onClick; content() }
// M3 AndroidMenu's *menu* default is focusable=true, unlike raw PopupProperties().
// The actual pinned dependency is also checked by SDK/K2/Compose compilation.
fun DropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit,
                 properties: PopupProperties = PopupProperties(focusable = true), content: () -> Unit) {
    Captures.expanded = expanded; Captures.dismiss = onDismissRequest; Captures.properties = properties
    if (expanded) content()
}
fun DropdownMenuItem(text: () -> Unit, onClick: () -> Unit) { text(); Captures.options += onClick }
fun Slider(value: Float, onValueChange: (Float) -> Unit, valueRange: ClosedFloatingPointRange<Float>,
           steps: Int, onValueChangeFinished: () -> Unit) {
    Captures.sliders += Captures.SliderCallback(value, valueRange, onValueChange, onValueChangeFinished)
}
