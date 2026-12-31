package androidx.compose.ui.platform

class ComposeView(context: android.content.Context) : android.view.View(context) {
    init { created++ }
    fun setContent(content: @androidx.compose.runtime.Composable () -> Unit) {}
    fun disposeComposition() { disposed++ }
    companion object { var created = 0; var disposed = 0 }
}
