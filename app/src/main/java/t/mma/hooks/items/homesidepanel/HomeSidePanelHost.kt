package t.mma.hooks.items.homesidepanel

import android.content.Intent
import t.mma.ui.miuix.SidePanelSettingsEditor

/** The content and its requests exist only between a real open and close. */
internal class HomeSidePanelHost(private val mount: () -> SidePanelSettingsEditor.Session) {
    private var session: SidePanelSettingsEditor.Session? = null
    private var disposed = false
    private var active = true

    fun open(): Boolean {
        if (disposed) return false
        if (session == null) session = mount().also { if (!active) it.setActive(false) }
        return true
    }
    fun refresh() { session?.refresh() }
    fun setActive(value: Boolean) { active = value; session?.setActive(value) }
    fun canSwipeClose(): Boolean = session?.canSwipeClose() != false
    fun handleBack(): Boolean = session?.handleBack() == true
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean =
        session?.onActivityResult(requestCode, resultCode, data) == true

    fun close() {
        val closing = session
        session = null
        closing?.dispose()
    }
    fun dispose() { disposed = true; close() }
}
