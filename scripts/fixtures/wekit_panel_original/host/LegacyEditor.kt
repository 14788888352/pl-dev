package t.mma.ui.miuix

/** Only the previous-version fallback editor is a boundary; original UI is real. */
object SidePanelSettingsEditor {
    fun mount(activity: android.app.Activity, parent: android.view.ViewGroup, closePanel: () -> Unit,
              closePanelAndThen: ((afterClosed: (() -> Unit)?) -> Unit)? = null): Session = TODO("legacy editor")
    class Session : t.mma.hooks.items.homesidepanel.HomeSidePanelContentSession {
        override fun refresh() = Unit
        override fun setActive(active: Boolean) = Unit
        override fun canSwipeClose(): Boolean = true
        override fun handleBack(): Boolean = false
        override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?): Boolean = false
        override fun dispose() = Unit
    }
}
