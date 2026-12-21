package t.mma.ui.miuix

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 1970 设置面板，沿用 Hchat 的设置路由、主题和返回栈，不再创建第二个 Window。 */
@Composable
internal fun Reference1970Page(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val colors = MiuixTheme.colorScheme
    BoxWithConstraints(
        Modifier.fillMaxSize().background(colors.background).background(Color.Black.copy(alpha = .48f))
            .windowInsetsPadding(WindowInsets.safeDrawing).imePadding().padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        val narrow = maxWidth < 350.dp
        val short = maxHeight < 420.dp
        val inset = if (narrow || short) 16.dp else 24.dp
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth(if (narrow) 1f else .85f)
                .heightIn(max = maxHeight * if (short) 1f else .92f)
                .clip(RoundedCornerShape(28.dp)).background(colors.surfaceContainerHigh)
                .padding(start = inset, end = inset, top = inset, bottom = if (short) 4.dp else 12.dp)
        ) {
            Text(title, color = colors.onSurface, fontSize = 22.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(bottom = if (short) 8.dp else 16.dp))
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp), content = content
            )
            Text("关闭", color = colors.primary, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.align(Alignment.End).padding(top = if (short) 0.dp else 10.dp)
                    .clip(RoundedCornerShape(24.dp)).clickable(role = Role.Button, onClick = onBack)
                    .padding(horizontal = 16.dp, vertical = 14.dp))
        }
    }
}

@Composable
internal fun Reference1970Card(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)),
        verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
}

@Composable
internal fun Reference1970Section(title: String) {
    Text(title, fontSize = 14.sp, color = MiuixTheme.colorScheme.primary, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 12.dp, top = 6.dp))
}

@Composable
private fun ReferenceRow(
    title: String, summary: String, interaction: Modifier, selected: Boolean = false,
    trailing: @Composable () -> Unit = {}
) {
    val colors = MiuixTheme.colorScheme
    val fg = if (selected) colors.onPrimaryContainer else colors.onSurface
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp))
        .background(if (selected) colors.primaryContainer else colors.surface)
        .then(interaction).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = fg, fontWeight = FontWeight.Medium, fontSize = 16.sp)
            if (summary.isNotBlank()) Text(summary, fontSize = 13.sp,
                color = if (selected) fg.copy(alpha = .8f) else colors.onSurfaceVariantSummary)
        }
        trailing()
    }
}

@Composable
internal fun Reference1970Switch(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MiuixTheme.colorScheme
    ReferenceRow(title, summary, Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange)) {
        Switch(checked = checked, onCheckedChange = null, colors = SwitchDefaults.colors(
            checkedTrackColor = colors.primary, checkedThumbColor = colors.onPrimary,
            uncheckedTrackColor = colors.surfaceContainerHighest, uncheckedThumbColor = colors.outline,
            uncheckedBorderColor = colors.outline
        ), thumbContent = if (!checked) null else ({
            Canvas(Modifier.size(16.dp)) {
                val joint = Offset(size.width * .4f, size.height * .72f)
                drawLine(colors.primary, Offset(size.width * .15f, size.height * .48f), joint, 1.6.dp.toPx(), StrokeCap.Round)
                drawLine(colors.primary, joint, Offset(size.width * .85f, size.height * .27f), 1.6.dp.toPx(), StrokeCap.Round)
            }
        }))
    }
}

@Composable
internal fun Reference1970Choice(title: String, summary: String, selected: Boolean, onSelect: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    ReferenceRow(title, summary, Modifier.selectable(selected, role = Role.RadioButton, onClick = onSelect), selected) {
        RadioButton(selected, onClick = null, colors = RadioButtonDefaults.colors(
            selectedColor = colors.onPrimaryContainer, unselectedColor = colors.outline))
    }
}

@Composable
internal fun Reference1970Action(title: String, summary: String, onClick: () -> Unit) {
    ReferenceRow(title, summary, Modifier.clickable(role = Role.Button, onClick = onClick))
}

@Composable
internal fun Reference1970Action(title: String, summary: String, trailing: @Composable () -> Unit, onClick: () -> Unit) {
    ReferenceRow(title, summary, Modifier.clickable(role = Role.Button, onClick = onClick), trailing = trailing)
}

@Composable
internal fun Reference1970Slider(title: String, value: Int, range: IntRange, unit: String, onChange: (Int) -> Unit) {
    Reference1970Slider(title, value, range, unit, null, onChange)
}

@Composable
internal fun Reference1970Slider(
    title: String, value: Int, range: IntRange, unit: String, icon: (@Composable () -> Unit)?, onChange: (Int) -> Unit
) {
    val colors = MiuixTheme.colorScheme
    val current = value.coerceIn(range)
    val label = "$current$unit"
    val track = colors.primary.copy(alpha = .22f).compositeOver(colors.surface)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(colors.surface)
        .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            icon?.invoke()
            Text(title, color = colors.onSurface, fontWeight = FontWeight.Medium, fontSize = 16.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Slider(value = current.toFloat(), onValueChange = { raw ->
                val next = raw.roundToInt().coerceIn(range)
                if (next != current) onChange(next)
            }, modifier = Modifier.weight(1f).semantics { contentDescription = title; stateDescription = label },
                valueRange = range.first.toFloat()..range.last.toFloat(), steps = (range.last - range.first - 1).coerceAtLeast(0),
                colors = SliderDefaults.colors(thumbColor = colors.primary, activeTrackColor = colors.primary,
                    inactiveTrackColor = track, activeTickColor = colors.onPrimary, inactiveTickColor = colors.primary))
            Text(label, modifier = Modifier.widthIn(min = 48.dp), fontSize = 14.sp, color = colors.onSurfaceVariantSummary)
        }
    }
}
