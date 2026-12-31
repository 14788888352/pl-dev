package androidx.compose.material3

import androidx.compose.ui.graphics.Color
data class ColorScheme(val primary: Color = Color(1), val background: Color = Color(2), val surface: Color = Color(3))
fun darkColorScheme() = ColorScheme()
fun lightColorScheme() = ColorScheme()
fun MaterialTheme(colorScheme: ColorScheme, content: @androidx.compose.runtime.Composable () -> Unit) = content()
