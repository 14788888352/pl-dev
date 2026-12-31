package android.app

import t.mma.hooks.core.HookRegistry

open class Activity : android.content.Context() {
    var isDestroyed = false
    var isFinishing = false
    val window = android.view.Window(this)
    open fun onResume() { HookRegistry.dispatch(this, "onResume") }
    open fun onPause() { HookRegistry.dispatch(this, "onPause") }
    open fun onDestroy() { isDestroyed = true; HookRegistry.dispatch(this, "onDestroy") }
}
