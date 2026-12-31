package t.mma.ui.miuix

class EmbeddedComposeOwner {
    fun install(view: android.view.View) {}
    fun installComposition(view: androidx.compose.ui.platform.ComposeView) {}
    fun attach() {}
    fun clear(view: android.view.View) {}
    fun destroy() {}
}
sealed class GroupBarDialog {
    class Edit(group: t.mma.hooks.items.groupbar.ChatGroup?) : GroupBarDialog()
    class Delete(group: t.mma.hooks.items.groupbar.ChatGroup) : GroupBarDialog()
    class Block(group: t.mma.hooks.items.groupbar.ChatGroup) : GroupBarDialog()
}
fun HchatMiuixTheme(context: android.content.Context, content: @androidx.compose.runtime.Composable () -> Unit) = content()
fun GroupBarDialogs(context: android.content.Context, dialog: GroupBarDialog?, changed: (GroupBarDialog?) -> Unit) {}
