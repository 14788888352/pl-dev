package t.mma.hooks.items.homesidepanel.original
class OriginalHomeSidePanelToolbar(activity: android.app.Activity, toggle: () -> Unit) {
    init { attempts++; if (failures > 0) { failures--; error("injected Compose toolbar construction boundary") } }
    // Observable Compose/View port: mirror only the published 32dp effect anchor,
    // not the original Compose implementation or its render behavior.
    val view = android.widget.FrameLayout(activity).apply {
        setOnClickListener { toggle() }
        val anchor = android.widget.FrameLayout(activity).apply { tag = "hchat_home_avatar_effect" }
        anchor.addView(android.widget.ImageView(activity).apply { tag = "hchat_home_avatar" })
        addView(anchor)
    }
    var refreshes = 0; var closed = false; var currentlyActive = true
    fun refresh(value: Boolean) { refreshes++; currentlyActive = value }
    fun setActive(value: Boolean) { currentlyActive = value }
    fun close() { closed = true }
    companion object { var failures = 0; var attempts = 0 }
}
