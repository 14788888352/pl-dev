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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import t.mma.hooks.api.core.WeChatApis as Host
import t.mma.hooks.api.ui.WeChatChatPageApi
import t.mma.hooks.api.ui.WeChatLifecycleApi
import t.mma.hooks.items.sendcardvoice.SendCardVoiceFilePicker as Picker
import t.mma.hooks.items.script.ScriptSendButtonHook as Buttons
import t.mma.hooks.items.script.ScriptSendButtonHook.LongPressTarget.*
import t.mma.preferences.HchatStorage
import t.mma.ui.miuix.VoiceForwardMiuixDialog as Dialog
import t.mma.hooks.items.chatinputmenu.TiantianMusicModuleSession as Music

private const val xml="<appmsg appid=\"demo\"><title><![CDATA[A&B]]></title><type>5</type></appmsg>"

fun main() {
    val activity=Activity()
    Host.current=activity
    val prefs=HchatStorage.prefs
    checkAppearanceSettings(prefs)
    t.mma.ui.miuix.checkSettingsUi(activity)
    val api=Host.api
    val errors=mutableListOf<String>()
    fun newRuntime()=ChatInputMenuRuntime(activity) { label, _ -> synchronized(errors) { errors+=label }; Unit }
    val runtime=newRuntime()
    Host.pkg="other"
    runtime.install(); check(Buttons.registered.isEmpty())
    Host.pkg="com.tencent.mm"
    runtime.install(); check(Buttons.registered.size==2)
    val footer=ChatFooter(activity,false)
    val old=ChatFooter(activity,true)
    check(ChatInputMenuSettings.actions(prefs).isEmpty() && !Buttons.press(footer.n,SEND))
    prefs[ChatInputMenuSettings.KEY_ENABLE]=true
    check(ChatInputMenuSettings.actions(prefs)==listOf(ChatInputAction.CARD, ChatInputAction.VOICE))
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
        val selected=File(activity.cacheDir,"picked_voice.dat").apply { writeBytes(voice.readBytes()) }
        Picker.result(Picker.Result.Selected(selected.absolutePath)); Handler.next()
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
    api.convertFails=false; api.beforeInvoke=Runnable {}
    prefs[ChatInputMenuSettings.KEY_VOICE]=false
    prefs[ChatInputMenuSettings.KEY_MUSIC]=true
    for ((name,code) in listOf("8.0.78" to 3180L,"8.0.80" to 3221L,"8.0.81" to 3220L)) {
        Host.hostName=name; Host.hostCode=code
        check(Buttons.press(footer.B,PLUS) && Dialog.icons.isEmpty()); Dialog.handle.close()
    }
    Host.hostName="8.0.80"; Host.hostCode=3220
    fun beginMusic(showLoading:Boolean=false):Dialog.DialogHandle {
        val calls=Music.prepareCalls.get()
        check(Buttons.press(footer.B,PLUS) && Dialog.icons==listOf("天天动听"))
        check(Music.prepareCalls.get()==calls) { "Browsing must not evaluate the music program" }
        Dialog.select(0)
        check(Dialog.kind=="bubble" && !Dialog.handle.isShowing())
        check(Handler.pendingDelayed()==1)
        if(showLoading) { Handler.advance(180); Handler.next(); check(Dialog.kind=="loading" && Dialog.handle.isShowing()) }
        return Dialog.handle
    }
    fun music():Music {
        val loading=beginMusic()
        val session=Music.nextPrepared()
        val frame=android.view.View.animationFrames
        check(session.prepareThread!==Thread.currentThread() && session.showCalls==0)
        Handler.next()
        check(!loading.isShowing() && session.showCalls==0 && android.view.View.animationFrames==frame)
        Handler.next()
        check(Dialog.kind=="music" && Dialog.handle===session && session.isShowing() && session.showCalls==1)
        check(session.frame==frame+1)
        return session
    }
    fun blockPrepare():CountDownLatch {
        val gate=CountDownLatch(1)
        Music.prepareHook.set {
            // Match a decoder/interpreter that returns after cancellation or shutdownNow.
            var done=false
            while (!done) try { check(gate.await(4,TimeUnit.SECONDS)); done=true } catch (_:InterruptedException) {}
        }
        return gate
    }
    val loadingBefore=Dialog.loadingCalls
    val idleCalls=Music.prepareCalls.get()
    check(Buttons.press(footer.B,PLUS));Dialog.handle.close();Handler.drain()
    check(Music.prepareCalls.get()==idleCalls && Handler.pendingDelayed()==0)
    var session=music()
    check(Dialog.loadingCalls==loadingBefore && Handler.pendingDelayed()==0)
    check(session.prepareThread.name=="Hchat-InputMusic" && android.os.Process.backgroundThreads>0)
    check(session.isAllowed())
    var reads=Host.page.reads
    check(session.sendAllowed() && Host.page.reads==reads)
    Host.page.name="bob"
    check(!session.isAllowed() && Host.page.reads>reads)
    Host.page.name="alice"
    check(session.isAllowed())
    session.dismiss();check(session.isClosed() && !session.sendAllowed())

    var gate=blockPrepare()
    beginMusic();session=Music.nextPrepared()
    val activeRequestField=runtime.javaClass.getDeclaredField("activeRequest").apply { isAccessible=true }
    val openMusicMethod=runtime.javaClass.declaredMethods.single { it.name=="openTiantianMusic" }.apply { isAccessible=true }
    val preparingRequest=(activeRequestField.get(runtime) as java.util.concurrent.atomic.AtomicReference<*>).get()
    val singleCalls=Music.prepareCalls.get()
    openMusicMethod.invoke(runtime,activity,preparingRequest)
    check(Music.prepareCalls.get()==singleCalls && Handler.pendingDelayed()==1)
    val beforeDelayed=Dialog.loadingCalls
    Handler.advance(179);Handler.drain()
    check(Dialog.loadingCalls==beforeDelayed && Handler.pendingDelayed()==1)
    runtime.cancelOpenMenu();Handler.advance(1);Handler.drain()
    check(Dialog.loadingCalls==beforeDelayed && Handler.pendingDelayed()==0)
    gate.countDown();session.awaitClosed()
    check(session.showCalls==0 && !session.sendAllowed())

    gate=blockPrepare()
    var loading=beginMusic(true);session=Music.nextPrepared()
    loading.close();check(!loading.isShowing())
    gate.countDown();session.awaitClosed()
    check(session.showCalls==0 && !session.sendAllowed())

    gate=blockPrepare();loading=beginMusic(true);session=Music.nextPrepared()
    Host.page.name="bob"
    Host.page.listener!!(WeChatChatPageApi.Event("bob","same Activity, new chat",true))
    check(!loading.isShowing())
    gate.countDown();session.awaitClosed();check(session.showCalls==0)
    Host.page.name="alice"

    // A host query can observe the new talker before its ENTER event is delivered.
    gate=blockPrepare();loading=beginMusic(true);session=Music.nextPrepared()
    Host.page.name="bob";gate.countDown();session.awaitClosed();Handler.next()
    check(!loading.isShowing() && session.showCalls==0)
    Host.page.name="alice"

    loading=beginMusic();session=Music.nextPrepared();Handler.next()
    check(!loading.isShowing() && session.showCalls==0)
    runtime.cancelOpenMenu();Handler.next()
    check(session.isClosed() && session.showCalls==0)

    session=music();session.beginPicker();Host.current=null
    Host.page.listener!!(WeChatChatPageApi.Event("alice",activity.javaClass.name,false))
    check(!session.isClosed() && session.picking)
    Host.current=activity
    // No picker result is delivered: onResume alone clears the cancellation pause.
    Host.life.listener!!(WeChatLifecycleApi.Event(activity,false));Handler.next()
    check(!session.isClosed() && !session.picking && session.resumeCalls==1 && session.isAllowed())
    Host.page.listener!!(WeChatChatPageApi.Event("alice",activity.javaClass.name,false))
    check(session.isClosed())

    session=music();session.beginPicker()
    Host.page.listener!!(WeChatChatPageApi.Event("alice","ChatFragment#onExit",false))
    check(session.isClosed())
    session=music();session.beginPicker();Host.page.name="bob"
    Host.page.listener!!(WeChatChatPageApi.Event("bob",activity.javaClass.name,true))
    check(session.isClosed());Host.page.name="alice"
    session=music()
    Host.life.listener!!(WeChatLifecycleApi.Event(Activity(),true))
    check(!session.isClosed())
    Host.life.listener!!(WeChatLifecycleApi.Event(activity,true))
    check(session.isClosed())

    gate=blockPrepare();beginMusic(true);val running=Music.nextPrepared()
    runtime.cancelOpenMenu()
    val beforeQueued=Music.prepareCalls.get()
    repeat(6) {
        beginMusic()
        check(Music.prepareCalls.get()==beforeQueued)
        runtime.cancelOpenMenu();Handler.drain()
        check(Handler.pendingDelayed()==0)
    }
    prefs[ChatInputMenuSettings.KEY_MUSIC]=false;prefs[ChatInputMenuSettings.KEY_VOICE]=true
    pick(silk)
    check(Music.prepareCalls.get()==beforeQueued && Dialog.handle.isShowing())
    runtime.cancelOpenMenu()
    prefs[ChatInputMenuSettings.KEY_VOICE]=false;prefs[ChatInputMenuSettings.KEY_CARD]=true
    card(xml);Handler.next()
    check(footer.m.getText().isEmpty() && Music.prepareCalls.get()==beforeQueued)
    prefs[ChatInputMenuSettings.KEY_CARD]=false;prefs[ChatInputMenuSettings.KEY_MUSIC]=true
    val finalLoading=beginMusic(true)
    check(finalLoading.isShowing() && Music.prepareCalls.get()==beforeQueued)
    gate.countDown();running.awaitClosed()
    session=Music.nextPrepared();Handler.next();Handler.next()
    check(session.isShowing() && session.prepareThread===running.prepareThread && !finalLoading.isShowing())
    session.dismiss()
    check(Handler.pendingDelayed()==0)
    println("PASS music scheduling: no menu pre-eval; single request preparation; background-priority independent worker; fast ready skips loading; bounded queue removes cancelled work; card/voice never queue behind music")

    check(errors.isEmpty()) { errors.joinToString() }
    Music.prepareHook.set { error("fixture preparation failure") }
    loading=beginMusic();session=Music.nextPrepared();Handler.next()
    check(session.isClosed() && !loading.isShowing() && errors.any { "准备天天动听" in it })
    check(Toast.last == "准备天天动听失败")
    Music.prepareHook.set { throw Music.PrepareException("读取内置资源", java.io.FileNotFoundException("fixture private path")) }
    loading=beginMusic();session=Music.nextPrepared();Handler.next()
    check(session.isClosed() && !loading.isShowing())
    check(Toast.last == "天天动听准备失败（读取内置资源 · FileNotFoundException）")
    check(!Toast.last.contains("private path"))
    Music.prepareHook.set { it.failShow=true }
    loading=beginMusic();session=Music.nextPrepared();Handler.next();Handler.next()
    check(session.isClosed() && !loading.isShowing() && errors.any { "原面板" in it })
    println("PASS music module entry: independent exact opt-in; worker prepare -> loading removal -> next-frame UI show; request/talker admission; local-only send guard; cancel/late prepare; switch/exit/destroy; SAF cancel/resume; prepare/show failure cleanup")

    prefs[ChatInputMenuSettings.KEY_MUSIC]=false; prefs[ChatInputMenuSettings.KEY_VOICE]=true
    pick(silk); runtime.destroy()
    check(empty() && voice.exists() && !Dialog.handle.isShowing() && Buttons.registered.isEmpty())
    check(Host.life.listener==null && Host.page.listener==null)
    println("PASS voice: picker pause/resume, headers, audio-track gate, duration override, direct/converted send, cancellation and cleanup")

    prefs[ChatInputMenuSettings.KEY_VOICE]=false;prefs[ChatInputMenuSettings.KEY_MUSIC]=true
    val reopened=newRuntime().also { it.install() }
    session=music();reopened.destroy()
    check(session.isClosed() && !session.sendAllowed() && Buttons.registered.isEmpty())
    check(Host.life.listener==null && Host.page.listener==null)
    val loadingRuntime=newRuntime().also { it.install() }
    gate=blockPrepare();loading=beginMusic(true);session=Music.nextPrepared()
    loadingRuntime.destroy();check(!loading.isShowing())
    gate.countDown();session.awaitClosed();Handler.drain()
    check(session.showCalls==0 && !session.sendAllowed() && !Dialog.handle.isShowing())
    check(Buttons.registered.isEmpty() && Host.life.listener==null && Host.page.listener==null)
    println("PASS music feature destroy: shown module closes; in-flight prepare returning after interrupt closes without UI; all subscriptions released")
}
