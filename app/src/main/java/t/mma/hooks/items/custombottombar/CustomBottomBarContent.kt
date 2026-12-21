package t.mma.hooks.items.custombottombar

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import t.mma.hooks.items.monetengine.MonetEngineSettings
import kotlin.math.roundToInt

@Composable
internal fun navigationDark() = MonetEngineSettings.isDark(LocalContext.current, isSystemInDarkTheme())

@Composable
internal fun NavigationTheme(content: @Composable () -> Unit) {
    val dark = navigationDark()
    val scheme = MonetEngineSettings.scheme(LocalContext.current, dark)
        ?: if (dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(colorScheme = scheme, content = content)
}

// Small local vectors avoid resource lookups through the host's package ID.
internal object NavSymbols {
    private fun glyph(name: String, path: String) = ImageVector.Builder(
        name = "Hchat.Navigation.$name", defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f,
    ).addPath(addPathNodes(path), fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd).build()

    private const val HOUSE = "M3,10 L12,3 L21,10 V21 H14 V14 H10 V21 H3 Z"
    private const val BOOK = "M4,3 H20 V21 H4 Z M2,6 H4 V8 H2 Z M2,11 H4 V13 H2 Z M2,16 H4 V18 H2 Z"
    private const val AVATAR = "M12,4 A4,4 0,1 1,11.99,4 Z M4,20 V18 C4,12 20,12 20,18 V20 Z"
    private const val COMPASS = "M12,2 A10,10 0,1 1,11.99,2 Z"
    private const val NEEDLE = "M6,18 L10,10 L18,6 L14,14 Z M12,11 A1,1 0,1 1,11.99,11 Z"
    val Home = glyph("home", HOUSE + " M5,11 L12,5.5 L19,11 V19 H16 V12 H8 V19 H5 Z")
    val FilledHome = glyph("homeFilled", HOUSE)
    val Contacts = glyph("contacts", BOOK + " M6,5 H18 V19 H6 Z M12,7 A2.5,2.5 0,1 1,11.99,7 Z M8,17 C8,12 16,12 16,17 Z")
    val FilledContacts = glyph("contactsFilled", BOOK + " M12,6 A3,3 0,1 1,11.99,6 Z M7,18 C7,12 17,12 17,18 Z")
    val Explore = glyph("explore", COMPASS + " M12,4 A8,8 0,1 1,11.99,4 Z " + NEEDLE)
    val FilledExplore = glyph("exploreFilled", COMPASS + " " + NEEDLE)
    val Person = glyph("person", AVATAR + " M12,6 A2,2 0,1 1,11.99,6 Z M6,18 C6,15 18,15 18,18 Z")
    val FilledPerson = glyph("personFilled", AVATAR)
    val FilledNotifications = glyph("bell", "M4,18 V17 L6,15 V10 Q6,5 11,4 V2 H13 V4 Q18,5 18,10 V15 L20,17 V18 Z M10,19 A2,2 0,0 0,14,19 Z")
    val Notifications_off = glyph("bellOff", "M3,2 L22,21 L20.5,22.5 L16,18 H4 V17 L6,15 V8 L1.5,3.5 Z M8,10 V16 H14 Z M9,5 Q10,4 11,4 V2 H13 V4 Q18,5 18,10 V14 L16,12 V10 Q16,6 11,6 Z M10,19 A2,2 0,0 0,14,19 Z")
    val Check = glyph("done", "M2,12 L3.5,10.5 L9,16 L20.5,4.5 L22,6 L9,19 Z")
    val Arrow_back = glyph("back", "M20,11 H8 L13,6 L11.5,4.5 L4,12 L11.5,19.5 L13,18 L8,13 H20 Z")
    val Chevron_right = glyph("next", "M8,5 L9.5,3.5 L18,12 L9.5,20.5 L8,19 L15,12 Z")
}

internal data class DropdownOption<T>(val value: T, val label: String)

internal object EditorItems {
    @Composable
    fun item(visible: Boolean = true, content: @Composable () -> Unit) {
        AnimatedVisibility(visible) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceBright.copy(alpha = 0.78f),
                content = content,
            )
        }
    }
}

@Composable
internal fun EditorGroup(content: @Composable EditorItems.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) { EditorItems.content() }
}

@Composable
internal fun BaseWidget(
    title: String, description: String?, onClick: () -> Unit,
    trailingContent: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (description != null) Text(description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailingContent()
    }
}

@Composable
internal fun SwitchWidget(title: String, description: String?, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    BaseWidget(title, description, { onCheckedChange(!checked) }) {
        Switch(checked, onCheckedChange)
    }
}

@Composable
internal fun <T> DropDownMenuWidget(
    title: String, description: String?, value: T, options: List<DropdownOption<T>>, onValueChange: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    BaseWidget(title, description, { expanded = true }) {
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(options.first { it.value == value }.label, color = MaterialTheme.colorScheme.primary)
                Icon(NavSymbols.Chevron_right, null, Modifier.size(18.dp))
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                options.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(item.label) },
                        trailingIcon = { if (item.value == value) Icon(NavSymbols.Check, null) },
                        onClick = { expanded = false; onValueChange(item.value) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun IntNumberPickerWidget(
    title: String, value: Int, startInt: Int, endInt: Int, stepSize: Int, valueSuffix: String,
    onValueChange: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text("$value$valueSuffix", color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.toFloat(),
            valueRange = startInt.toFloat()..endInt.toFloat(),
            steps = (endInt - startInt) / stepSize - 1,
            onValueChange = { raw ->
                val selected = startInt + ((raw - startInt) / stepSize).roundToInt() * stepSize
                if (selected != value) onValueChange(selected)
            },
        )
    }
}
