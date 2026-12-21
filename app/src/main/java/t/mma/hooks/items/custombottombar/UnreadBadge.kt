// Adapted from WeKit e09e52aa (1970), GPL-3.0.
package t.mma.hooks.items.custombottombar

import androidx.compose.material3.Badge
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp

/** Shared unread count/dot for the injected navigation bar and conversation groups. */
@Composable
fun UnreadBadge(count: Long = 0, modifier: Modifier = Modifier) {
    val background = Color(0xFFFF3B30)
    val foreground = Color.White
    Badge(
        modifier = modifier,
        containerColor = background,
        contentColor = foreground,
        content = if (count > 0) {
            {
                Text(
                    text = if (count <= 99) count.toString() else "99+",
                    color = foreground,
                    fontSize = 10.sp,
                )
            }
        } else null,
    )
}
