package t.mma.hooks.api.ui

class WeChatLifecycleApi {
    data class Event(val activity:android.app.Activity, val destroy:Boolean) {
        fun isDestroy()=destroy
        fun isResume()=!destroy
    }
    fun interface Subscription { fun unsubscribe() }
    var listener:((Event)->Unit)?=null
    fun subscribe(block:(Event)->Unit):Subscription { listener=block; return Subscription { listener=null } }
}
class WeChatChatPageApi {
    data class Event(val talker:String, val activityName:String, val enter:Boolean) {
        fun isEnter()=enter
        fun isExit()=!enter
    }
    fun interface Subscription { fun unsubscribe() }
    var name="alice"
    var reads=0
    var listener:((Event)->Unit)?=null
    fun currentTalker():String { reads++; return name }
    fun subscribe(block:(Event)->Unit):Subscription { listener=block; return Subscription { listener=null } }
}
