package android.app
open class Activity : android.content.Context() {
    var isFinishing = false
    var isDestroyed = false
    val window = android.view.Window(this)
    open fun onCreate(bundle: android.os.Bundle?) {}
    open fun onResume() {}
    open fun onPause() {}
    open fun onDestroy() {}
    open fun onWindowFocusChanged(focus: Boolean) {}
    open fun onBackPressed() {}
    open fun moveTaskToBack(nonRoot: Boolean) = true
    open fun onActivityResult(request: Int, result: Int, intent: android.content.Intent?) {}
}
class Application : android.content.Context()
