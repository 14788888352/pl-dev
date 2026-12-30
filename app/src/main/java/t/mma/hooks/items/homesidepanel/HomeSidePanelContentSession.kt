package t.mma.hooks.items.homesidepanel

import android.content.Intent

/** The drawer owns either the preserved old-version panel or the original WeKit panel, never both. */
internal interface HomeSidePanelContentSession {
    val retainContentForClosingAnimation: Boolean get() = false
    fun refresh()
    fun setActive(active: Boolean)
    fun canSwipeClose(): Boolean
    fun handleBack(): Boolean
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean
    fun dispose()
}
