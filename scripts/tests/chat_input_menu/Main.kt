package t.mma.hooks.items.chatinputmenu

import android.app.Activity
import android.os.Handler
import android.widget.Button
import android.widget.ImageButton
import android.widget.Toast
import com.tencent.mm.pluginsdk.ui.chat.ChatFooter
import com.tencent.mm.pluginsdk.ui.chat.FlexEdit
import fixture.Sender
import java.io.File
import t.mma.hooks.api.core.WeChatApis as Host
import t.mma.hooks.api.ui.WeChatChatPageApi
import t.mma.hooks.api.ui.WeChatLifecycleApi
import t.mma.hooks.items.conversationgroup.ConversationGroupSendPicker as Picker
import t.mma.hooks.items.script.ScriptSendButtonHook as Buttons
import t.mma.hooks.items.script.ScriptSendButtonHook.LongPressTarget.*
import t.mma.preferences.HchatStorage
import t.mma.ui.miuix.VoiceForwardMiuixDialog as Dialog

private const val xml="<appmsg appid=\"demo\"><title><![CDATA[A&B]]></title><type>5</type></appmsg>"

fun main() {
    val activity=Activity()
    Host.current=activity
    val prefs=HchatStorage.prefs
    checkAppearanceSettings(prefs)
    t.mma.ui.miuix.checkSettingsUi(activity)
    val api=Host.api
    val runtime=ChatInputMenuRuntime(activity) { label, error -> throw AssertionError(label,error) }
    Host.pkg="other"
    runtime.install(); check(Buttons.registered.isEmpty())
    Host.pkg="com.tencent.mm"
    runtime.install(); check(Buttons.registered.size==2)
    val footer=ChatFooter(activity,false)
    val old=ChatFooter(activity,true)
    check(ChatInputMenuSettings.actions(prefs).isEmpty() && !Buttons.press(footer.n,SEND))
    prefs[ChatInputMenuSettings.KEY_ENABLE]=true
    check(ChatInputMenuSettings.actions(prefs)==ChatInputAction.entries)
    check(!Buttons.press(Button(footer.row,1),SEND) && !Buttons.press(ImageButton(footer.row,2),PLUS))
    check(!Buttons.press(footer.n,PLUS) && !Buttons.press(old.z!!,SEND))
    footer.n.id=4; footer.B!!.id=5
    check(!Buttons.press(footer.n,SEND) && !Buttons.press(footer.B,PLUS))
    footer.n.id=1; footer.B.id=2
    for (button in listOf(old.n,footer.n,old.z!!,footer.B)) {
        check(Buttons.press(button,if(button is Button) SEND else PLUS))
        check(Dialog.icons==listOf("发送卡片消息","发送语音文件"))
        check(Dialog.kind=="bubble" && Dialog.anchor===button)
        check(Dialog.appearance==ChatInputMenuSettings.appearance(prefs))
        check(!Buttons.press(footer.n,SEND))
        Dialog.handle.close()
    }
    for ((name, code) in listOf("8.0.78" to 3180L, "8.0.80" to 3221L, "8.0.81" to 3220L)) {
        Host.hostName=name; Host.hostCode=code
        check(Buttons.press(footer.n,SEND) && Dialog.kind=="legacy" && Dialog.anchor==null && Dialog.appearance==null)
        Dialog.handle.close()
    }
    Host.hostName="8.0.80"; Host.hostCode=3220L
    prefs[ChatInputMenuSettings.KEY_BUBBLE_TRANSPARENCY]=37
    prefs[ChatInputMenuSettings.KEY_BUBBLE_BACKGROUND]="#a1b2c3"
    check(Buttons.press(footer.B,PLUS) && Dialog.appearance!!.transparency==37)
    check(Dialog.appearance!!.background=="#A1B2C3")
    Dialog.handle.close()
    prefs.remove(ChatInputMenuSettings.KEY_BUBBLE_TRANSPARENCY)
    prefs.remove(ChatInputMenuSettings.KEY_BUBBLE_BACKGROUND)
    footer.B.isAttachedToWindow=false
    check(!Buttons.press(footer.B,PLUS))
    footer.B.isAttachedToWindow=true
    check(Buttons.press(footer.B,PLUS) && Dialog.kind=="bubble")
    Host.life.listener!!(WeChatLifecycleApi.Event(activity,true))
    check(!Dialog.handle.isShowing())
    prefs[ChatInputMenuSettings.KEY_CARD]=false; prefs[ChatInputMenuSettings.KEY_VOICE]=false
    check(Buttons.press(footer.n,SEND) && Dialog.icons.isEmpty()); Dialog.handle.close()
    println("PASS input menu: exact 8.0.80/3220 bubble gate; actual send/plus anchor; other builds retain legacy; detach/destroy; preferences; empty/duplicate menus")

    prefs[ChatInputMenuSettings.KEY_CARD]=true
    fun card(text:String) {
        footer.m.setText(text)
        check(Buttons.press(footer.n,SEND) && Dialog.icons==listOf("发送卡片消息"))
        Dialog.select(0)
    }
    footer.popup.setText("untouched")
    card(" "); check("空" in Toast.last)
    footer.m.isAttachedToWindow=false; card(xml); check("未找到" in Toast.last); footer.m.isAttachedToWindow=true
    for (bad in listOf("plain text", "<msg><img/></msg>","<other>$xml</other>", "<msg>$xml$xml</msg>",
        "<msg><appmsg><a></appmsg></msg>","<msg>$xml</msg><more/>","<!DOCTYPE msg><msg>$xml</msg>")) {
        card(bad); Handler.next(); check(footer.m.getText()==bad && "失败" in Toast.last)
    }
    check(Sender.cardCalls==0)
    card("  $xml  "); Handler.next()
    check(Sender.cardXml=="<msg>$xml</msg>" && footer.m.getText()=="" && footer.popup.getText()=="untouched")
    card("<msg>$xml</msg>"); footer.m.setText("new draft"); Handler.next(); check(footer.m.getText()=="new draft")
    card(xml); footer.m=FlexEdit(footer).apply { setText(xml) }; Handler.next(); check(footer.m.getText()==xml)
    api.success=false; card(xml); Handler.next(); check(footer.m.getText()==xml && "失败" in Toast.last)
    api.success=true
    var permitted=true
    api.beforeInvoke=Runnable { permitted=false }
    check(!api.sendCardXml("alice",xml) { permitted } && Sender.cardCalls==4)
    api.beforeInvoke=Runnable {}
    println("PASS cards: AppMsg only, SAX validation, pre-dispatch cancellation, nonzero host return, draft identity and edits")

    prefs[ChatInputMenuSettings.KEY_CARD]=false; prefs[ChatInputMenuSettings.KEY_VOICE]=true
    val voice=File(activity.cacheDir,"source.dat").apply { parentFile.mkdirs() }
    val staged=File(activity.cacheDir,"hchat_chat_input_menu_voice")
    fun empty()=staged.listFiles().isNullOrEmpty()
    fun pick(contents:String, pause:Boolean=false) {
        voice.writeText(contents)
        check(Buttons.press(footer.B,PLUS) && Dialog.icons==listOf("发送语音文件")); Dialog.select(0)
        if (pause) {
            Host.current=null
            Host.page.listener!!(WeChatChatPageApi.Event("alice",activity.javaClass.name,false))
        }
        Picker.result(Picker.PickedFile(voice)); Handler.next()
        if (pause) {
            check(empty() && !Dialog.handle.isShowing()); Host.current=activity
            Host.life.listener!!(WeChatLifecycleApi.Event(activity,false)); Handler.next()
        }
        Handler.next()
    }
    for (bad in listOf("bogus", "#!AMR\n", "1234ftypvideo")) {
        pick(bad); check(!Dialog.handle.isShowing() && "有效" in Toast.last)
    }
    val silk="#!SILK_V3abc"
    pick(silk,true); check(Dialog.handle.isShowing()); Dialog.handle.close(); check(empty() && api.voiceCalls==0)
    pick(silk); Host.page.listener!!(WeChatChatPageApi.Event("bob","other",true)); check(!Dialog.handle.isShowing() && empty())
    pick(silk); runtime.cancelOpenMenu(); check(empty() && !Dialog.handle.isShowing())
    for ((index, value) in listOf(silk,"#!AMR\nabc","#!AMR-WB\nabc","ID3audio").withIndex()) {
        pick(value); check(Dialog.handle.isShowing()); Dialog.confirm(63001+index); Handler.next()
        check(api.voiceCalls==index+1 && api.millis==63001+index && api.type==if (index in 1..2) 0 else 1)
        check(api.conversions==if(index==3) 1 else 0)
    }
    check(!api.converted.exists())
    check(!api.sendPickedVoice("alice",voice,"MP3",0) { true })
    permitted=true; api.beforeInvoke=Runnable { permitted=false }
    check(!api.sendPickedVoice("alice",voice,"MP3",200) { permitted } && !api.converted.exists())
    api.convertFails=true
    check(!api.sendPickedVoice("alice",voice,"MP3",200) { true } && api.voiceCalls==4)
    pick(silk); runtime.destroy()
    check(empty() && voice.exists() && !Dialog.handle.isShowing() && Buttons.registered.isEmpty())
    check(Host.life.listener==null && Host.page.listener==null)
    println("PASS voice: picker pause/resume, headers, audio-track gate, duration override, direct/converted send, cancellation and cleanup")
}
