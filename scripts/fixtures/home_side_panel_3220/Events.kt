package t.mma.hooks.api.ui
class WeChatLifecycleApi {
    class ActivityEvent(val activity: android.app.Activity, val type: String) {
        fun isResume() = type == "resume"; fun isPause() = type == "pause"; fun isDestroy() = type == "destroy"
    }
}
class WeChatChatPageApi {
    var isInChatPage = false
    class ChatPageEvent(private val enter: Boolean) { fun isEnter() = enter }
}
