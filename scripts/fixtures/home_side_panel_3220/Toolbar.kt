package t.mma.hooks.items.homesidepanel.original
class OriginalHomeSidePanelToolbar(activity: android.app.Activity, toggle: () -> Unit) {
    init { attempts++; if (failures > 0) { failures--; error("injected Compose toolbar construction boundary") } }
    val view = android.widget.FrameLayout(activity).apply { setOnClickListener { toggle() } }
    var refreshes = 0; var closed = false; var currentlyActive = true
    fun refresh(value: Boolean) { refreshes++; currentlyActive = value }
    fun setActive(value: Boolean) { currentlyActive = value }
    fun close() { closed = true }
    companion object { var failures = 0; var attempts = 0 }
}
