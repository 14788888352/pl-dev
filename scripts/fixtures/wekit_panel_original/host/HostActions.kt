package t.mma.hooks.items.homesidepanel.panel

import android.app.Activity

internal object PanelActions {
    fun run(activity: Activity, kind: PanelActionKind, closePanel: () -> Unit) = Unit
}
