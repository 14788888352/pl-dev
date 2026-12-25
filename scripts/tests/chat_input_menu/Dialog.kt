package t.mma.ui.miuix

import android.app.Activity
import android.view.View
import t.mma.hooks.items.chatinputmenu.ChatInputAction
import t.mma.hooks.items.chatinputmenu.ChatInputMenuSettings

internal fun ChatInputMenuIcon(action:ChatInputAction) { VoiceForwardMiuixDialog.icons.add(action.title) }

object VoiceForwardMiuixDialog {
    enum class DialogPosition { CENTER }
    interface DialogHandle {
        fun isShowing():Boolean
        fun close()
    }
    class TestHandle(val dismissed:()->Unit,val cancelled:()->Unit) : DialogHandle {
        var open=true
        override fun isShowing()=open
        override fun close() { if (open) { open=false; dismissed(); cancelled() } }
        fun select() { check(open); open=false; dismissed() }
    }
    val icons=mutableListOf<String>()
    var kind=""
    var loadingCalls=0
    var anchor:View?=null
    internal var appearance:ChatInputMenuSettings.Appearance?=null
    lateinit var handle:DialogHandle
    lateinit var select:(Int)->Unit
    lateinit var confirm:(Int)->Unit
    fun showListChoices(activity:Activity,title:String,summary:String,position:DialogPosition,
                        choices:List<Pair<String,String>>,emptyText:String,dismissText:String,
                        leadingIcon:(Int)->Unit,onCancel:()->Unit,onSelected:(Int)->Unit,onDismiss:()->Unit):DialogHandle {
         check(title=="聊天功能" && emptyText.isNotBlank() && dismissText=="关闭")
         kind="legacy"; anchor=null; appearance=null
        icons.clear(); choices.indices.forEach(leadingIcon); check(icons==choices.map { it.first })
        val h=TestHandle(onDismiss,onCancel); handle=h
        select={ h.select(); onSelected(it) }
        return h
    }
    fun showNumberInput(activity:Activity,title:String,label:String,initialValue:Int,minValue:Int,invalidText:String,
                        onDismiss:()->Unit,onCancel:()->Unit,onConfirm:(Int)->Unit):DialogHandle {
        check(initialValue==3141 && minValue==1 && "毫秒" in label)
        val h=TestHandle(onDismiss,onCancel); handle=h
        confirm={ h.select(); onConfirm(it) }
        return h
    }
    fun showLoading(activity:Activity,onDismiss:()->Unit,title:String,message:String):DialogHandle {
        check(title=="天天动听" && "音乐工厂" in message)
        kind="loading"
        loadingCalls++
        return TestHandle(onDismiss,{}).also { handle=it }
    }
}

internal object ChatInputBubbleMenu {
    fun show(activity:Activity,anchor:View,actions:List<ChatInputAction>,appearance:ChatInputMenuSettings.Appearance,onCancel:()->Unit,
             onSelected:(Int)->Unit,onDismiss:()->Unit):VoiceForwardMiuixDialog.DialogHandle? {
        if (!anchor.isAttachedToWindow) return null
        return VoiceForwardMiuixDialog.run {
            kind="bubble"; this.anchor=anchor
            this.appearance=appearance
            icons.clear(); icons.addAll(actions.map { it.title })
            val h=VoiceForwardMiuixDialog.TestHandle(onDismiss,onCancel); handle=h
            select={ h.select(); onSelected(it) }
            h
        }
    }
}
