"""Exercise the production feature, lifecycle, menu bridge and message parser on JVM hosts.

Only Android, Xposed, the WeChat ABI and the editor are doubles. The dialog also
has its own Android SDK compilation and interaction suite. No device or network.
"""
from pathlib import Path
import os
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
HOOKS = ROOT / "app/src/main/java/t/mma/hooks"
SOURCES = [HOOKS / relative for relative in (
    "items/askxiaowei/AskXiaoweiFeature.kt", "items/askxiaowei/AskXiaoweiSettings.kt",
    "items/askxiaowei/AskXiaoweiRuntime.kt", "api/message/WeChatAskXiaoweiApi.kt",
    "core/FeatureResourceScope.kt", "core/PreferenceRuntimeOwner.kt",
    "api/model/WeChatMessage.kt", "api/model/WeChatMessageTypes.kt",
)]
TOOLS = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_feature.py")))
BASE = TOOLS["FIXTURES"]
FIXTURES = {
    "Context.kt": BASE["Context.kt"], "Events.kt": BASE["Events.kt"],
    "Core.kt": BASE["Core.kt"].replace("fun hostContext()=context", """fun hostContext()=context
        fun hostClassLoader():ClassLoader=javaClass.classLoader""").replace("open class BaseFeature {", """open class BaseFeature {
        fun logError(message:String,error:Throwable?) { throw AssertionError(message,error) }""")
        .replace("stage:Stage)", "stage:Stage=Stage.WARMUP)")
        .replace('id=="quote_ai"&&name=="引用问AI"', 'id=="ask_xiaowei"&&name=="长按问小微"'),
    "Storage.kt": BASE["Storage.kt"].replace("Hchat_quote_ai_config", "Hchat_ask_xiaowei_config")
        .replace("var enabled=false", '''var enabled=false
        fun edit()=this
        fun putBoolean(k:String,v:Boolean)=apply { check(k=="ask_xiaowei_enable"); enabled=v }
        fun commit():Boolean { emit("ask_xiaowei_enable"); return true }
        fun getBoolean(k:String,d:Boolean):Boolean { check(k=="ask_xiaowei_enable" && !d); return enabled }'''),
    "Settings.kt": '''package t.mma.ui
object FeatureSettingsProvider { const val CATEGORY_ENHANCE=1 }
open class SimpleFeatureSettingsProvider(val id:String,val title:String,desc:String,category:Int,latest:Boolean)
''',
    "Activity.kt": '''package android.app
class Activity:android.content.Context() {
    var isDestroyed=false; var isFinishing=false; val window=android.view.Window()
}
''',
    "View.kt": '''package android.view
class Window { val decorView=View(null) }
class View(var tag:Any?) {
    var isAttachedToWindow=true
    private val frame=mutableListOf<Runnable>()
    fun postOnAnimation(r:Runnable) { frame+=r }
    fun drawFrame() { val tasks=frame.toList(); frame.clear(); tasks.forEach { it.run() } }
}
interface Menu { fun findItem(id:Int):MenuItem? }
interface ContextMenu:Menu { interface ContextMenuInfo }
class MenuItem(val groupId:Int, val itemId:Int, val title:CharSequence, val icon:Int=0) {
    var isVisible=true; var isEnabled=true
}
''',
    "Toast.kt": '''package android.widget
object Toast {
    const val LENGTH_SHORT=0; var count=0
    fun makeText(host:android.content.Context, message:String, length:Int)=this
    fun show(){ count++ }
}
''',
    "Hook.kt": '''package de.robv.android.xposed
open class XC_MethodHook {
    class MethodHookParam(val thisObject:Any,val args:Array<out Any?>) {
        var result:Any?=Unit; var failed=false; fun hasThrowable()=failed
    }
    class Unhook(val name:String)
    open fun afterHookedMethod(param:MethodHookParam) {}
    open fun beforeHookedMethod(param:MethodHookParam) {}
}
''',
    "Registry.kt": '''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
object HookRegistry {
    fun get()=this
    val hooks=mutableMapOf<String,XC_MethodHook>()
    var failCreate=false
    fun hook(method:java.lang.reflect.Method, hook:XC_MethodHook):XC_MethodHook.Unhook {
        check(!failCreate || method.name!="a")
        check(hooks.put(method.name,hook)==null)
        return XC_MethodHook.Unhook(method.name)
    }
    fun unhook(handle:XC_MethodHook.Unhook) { checkNotNull(hooks.remove(handle.name)) }
}
''',
    "Api.kt": '''package t.mma.hooks.api.core
object WeChatApis {
    var versionName="8.0.80"; var versionCode=3220L; var packageName="com.tencent.mm"
    var user="tester"; var activity=android.app.Activity(); var page="room"
    fun account()=this; fun version()=this; fun current()=this
    fun getSelfProfileField(fieldCode:Int):String { check(fieldCode==2); return user }
    fun currentActivity()=ActivityApi; object ActivityApi { fun currentActivity()=activity }
    fun chatPage()=this; fun currentTalker()=page
}
''',
    "Account.kt": '''package t.mma.hooks.api.contact
object WeChatAccountApi { const val FIELD_WXID=2 }
''',
    "Locator.kt": '''package t.mma.hooks.api.message
import t.mma.hooks.core.FeatureContext
import fixtures.*
object SingleMessageMenuLocator {
    var ready=true
    fun menuCreateMethods(c:FeatureContext, log:(String,Throwable?)->Unit)=Owner::class.java.declaredMethods.toList()
    fun menuClickMethods(c:FeatureContext, log:(String,Throwable?)->Unit)=
        if(ready) Select::class.java.declaredMethods.toList() else emptyList()
}
''',
    "Dialog.kt": '''package t.mma.hooks.items.askxiaowei
object AskXiaoweiDialog {
    var initial=""; var shown=0; var closed=0
    lateinit var send:(String,Boolean)->Unit
    fun show(host:android.app.Activity,text:String,callback:(String,Boolean)->Unit):AutoCloseable {
        initial=text; shown++; send=callback; return AutoCloseable { closed++ }
    }
}
''',
    "Reflect.kt": '''package t.mma.utils
import fixtures.*
import java.lang.reflect.*
import t.mma.hooks.api.core.WeChatApis as Host
object HLog {
    val lines=mutableListOf<String>()
    fun e(stage:String,error:Throwable?) { lines+=stage; check(error==null) }
}
object KavaReflector {
    fun loadClass(name:String,loader:ClassLoader):Class<*> {
        val v80=Host.versionCode==3220L
        fun host(old:String,new:String)=if(v80)new else old
        val prefix="com.tencent.mm.ui.chatting.viewitems."
        return when(name) {
            prefix+"o0" -> Owner::class.java; prefix+"r0" -> Select::class.java
            prefix+host("ps","ws") -> Tag::class.java
            host("kj5.i4","ak5.h4") -> Popup::class.java
            host("gk5.d","wk5.d") -> Chat::class.java
            "com.tencent.mm.storage."+host("e9","f9") -> Message::class.java
            host("b41.ma","w41.oa") -> Safety::class.java
            host("b41.aa","w41.ba") -> Sender::class.java
            host("oy.u1","uy.e3") -> Service::class.java
            host("oy.w5","uy.l8") -> Contract::class.java
            host("ph5.n0","fi5.n0") -> Provider::class.java
            host("ph5.m","fi5.m") -> Base::class.java
            else -> error(name)
        }
    }
    fun findMethodRecursive(owner:Class<*>,name:String,vararg params:Class<*>):Method? {
        val wrong=if(Host.versionCode==3220L) setOf("N0","z0","v","b","h") else setOf("O0","A0","G0","w","Lj","Xj")
        if(owner!=Chat::class.java && name in wrong) return null
        return owner.getMethod(name,*params)
    }
    fun findDeclaredField(owner:Class<*>,name:String)=owner.getDeclaredField(name)
    fun readField(field:Field,receiver:Any)=field.get(receiver)
    fun invokeOrThrow(method:Method,receiver:Any?,vararg args:Any?):Any?=method.invoke(receiver,*args)
}
''',
    "Host.kt": r'''package fixtures
import android.view.*
import android.app.Activity
import android.content.Context
import t.mma.hooks.api.core.WeChatApis as Host
class Popup:ContextMenu {
    val items=mutableListOf<MenuItem>()
    override fun findItem(id:Int)=items.find { it.itemId==id }
    fun c(group:Int,id:Int,order:Int,title:CharSequence,icon:Int)=MenuItem(group,id,title,icon).also { items+=it }
}
class Chat {
    val host=Host.activity; var name="room"; var group=false; var sender=false
    fun g()=host; fun x()=name; fun w()="会话昵称"; fun E()=group; fun D()=sender
}
class Owner(@JvmField val a:Chat) { fun a(p:Popup,v:View,info:ContextMenu.ContextMenuInfo) {} }
class Select {
    var cleaned=false
    fun onMMMenuItemSelected(item:MenuItem,index:Int) { check(index==8); cleaned=true }
}
class Tag(val msg:Message) { fun c()=msg }
open class Record {
    var local=17L; var server=903L; var talker="room"; var sent=0
    fun getMsgId()=local; fun G0()=server; fun O0()=talker; fun N0()=talker; fun z0()=sent; fun A0()=sent
}
class Message:Record() {
    var body="原文"; var kind=1; var blocked=false; var restricted=false
    fun Z2()=kind==1 || kind==0x42000031; fun getType()=kind; fun j()=body
}
object Safety { @JvmStatic fun z(m:Message)=m.blocked; @JvmStatic fun y(m:Message)=m.restricted }
object Sender { @JvmStatic fun w(s:String)=s.substringAfter(":\n"); @JvmStatic fun v(s:String)=w(s) }
interface Base
interface Contract:Base
object Provider {
    var available=true; var allowed=true; var fail=false
    @JvmStatic fun c(kind:Class<*>):Base? { check(kind==Contract::class.java); return if(available) Service else null }
}
data class Call(val activity:Context,val talker:String,val nick:String,val flag:Int,val id:Long,val input:String)
object Service:Contract {
    val calls=mutableListOf<Call>()
    fun b(t:String)=t==Host.page && Provider.allowed; fun Lj(t:String)=b(t)
    fun Xj(a:Context,t:String,n:String,g:Int,id:Long,s:String) {
        if(Provider.fail) error(s)
        calls+=Call(a,t,n,g,id,s)
    }
    fun h(a:Context,t:String,n:String,g:Int,id:Long,s:String)=Xj(a,t,n,g,id,s)
}
''',
}

SCENARIOS = r'''package fixtures
import android.view.*
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import t.mma.hooks.api.core.WeChatApis as Host
import t.mma.hooks.api.message.SingleMessageMenuLocator as Locator
import t.mma.hooks.core.*
import t.mma.hooks.items.askxiaowei.*
import t.mma.hooks.items.askxiaowei.AskXiaoweiDialog as Editor
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import t.mma.event.Events
private const val ID=0x48435857
private val context=FeatureContext()
private fun enable(value:Boolean)=check(AskXiaoweiSettings.setEnabled(context.hostContext(),value))
private fun ticket()=DexInstallScheduler.tickets.last()
private val hooks=HookRegistry.hooks
private class Bubble {
    val msg=Message(); val row=View(Tag(msg)); val chat=Chat(); val menu=Popup()
    val reply=menu.c(7,34,0,"引用",0); val native=menu.c(7,185,0,"问小微",0)
    fun create(failed:Boolean=false):MenuItem? {
        val param=MethodHookParam(Owner(chat),arrayOf(menu,row,null)); param.failed=failed
        hooks.getValue("a").afterHookedMethod(param)
        check(menu.findItem(34)===reply)
        return menu.findItem(ID)
    }
    fun dispatch(item:MenuItem,failed:Boolean=false) {
        val before=Editor.shown; val select=Select()
        val param=MethodHookParam(select,arrayOf(item,8))
        val hook=hooks.getValue("onMMMenuItemSelected")
        hook.beforeHookedMethod(param)
        check(param.result===Unit && param.args[0]===item && param.args[1]==8)
        select.onMMMenuItemSelected(item,8); param.result=null; param.failed=failed
        hook.afterHookedMethod(param)
        check(select.cleaned && Editor.shown==before && param.result==null && param.failed==failed)
    }
    fun click(item:MenuItem,failed:Boolean=false):Boolean {
        val before=Editor.shown
        dispatch(item,failed); chat.host.window.decorView.drawFrame()
        return Editor.shown==before+1
    }
    fun open() {
        val before=Editor.shown
        check(click(checkNotNull(create())))
        check(Editor.shown==before+1)
    }
}
private fun runBuild(v80:Boolean) {
    val feature=AskXiaoweiFeature()
    Host.versionName=if(v80)"8.0.80" else "8.0.78"; Host.versionCode=if(v80)3220L else 3180L
    val expected=if(v80)903L else 17L
    feature.onFeatureInit(context); feature.onFeatureInstall(context)
    check(feature.providers.single() is AskXiaoweiSettingsProvider && hooks.isEmpty())
    val prefs=HchatStorage.prefs; check(prefs.listeners.size==1)
    enable(true); Locator.ready=false; check(!ticket().run() && hooks.isEmpty()); Locator.ready=true
    HookRegistry.failCreate=true; check(!ticket().run() && hooks.isEmpty()); HookRegistry.failCreate=false
    feature.emit(Events.DexReady()); check(ticket().run() && ticket().run() && hooks.size==2)
    Bubble().apply { menu.items.remove(native); menu.c(7,5,0,"问小微",0); check(create()==null) }
    Bubble().apply { native.isVisible=false; check(create()==null) }
    Bubble().apply { native.isEnabled=false; check(create()==null) }
    Bubble().apply { msg.kind=3; check(create()==null) }
    Bubble().apply { check(create(true)==null); row.tag=null; check(create()==null) }
    Bubble().apply { msg.server=0L; check((create()==null)==v80) }
    Bubble().apply {
        val item=checkNotNull(create()); check(item===create() && menu.items.size==3)
        check(item.title=="问小微＋" && item.groupId==7 && item.icon==if(v80)0x7f110c84 else 0x7f110ca1)
        check(!click(reply) && !click(native) && !click(MenuItem(7,ID,item.title)))
        check(!click(item,failed=true))
        val before=Service.calls.size
        check(click(item) && Editor.initial=="原文" && Service.calls.size==before)
        check(!click(item))
        Editor.send("  新问题  ",false); Editor.send("重复",true)
        check(Service.calls.size==before+1 && Service.calls.last()==Call(Host.activity,"room","会话昵称",0,expected,"新问题"))
        check(msg.body=="原文" && menu.findItem(185)===native)
    }
    Bubble().apply {
        chat.group=true; chat.sender=true; msg.body="wxid_fake:\n画一幅春天"
        open(); check(Editor.initial=="画一幅春天")
        Editor.send("构图:\n春天的江南",true)
        check(Service.calls.last()==Call(Host.activity,"room","会话昵称",1,expected,"请根据以下描述生成一张图片：\n构图：\n春天的江南"))
    }
    Bubble().apply { chat.group=true; chat.sender=true; msg.sent=1; msg.body="标题:\n正文"; open(); check(Editor.initial==msg.body) }
    Bubble().apply {
        msg.kind=0x42000031; msg.body="<msg><appmsg><title>提问 &amp; 测试</title><type>57</type><refermsg><content>历史</content></refermsg></appmsg></msg>"
        open(); check(Editor.initial=="提问 & 测试")
    }
    val calls=Service.calls.size
    fun reject(change:Bubble.()->Unit) {
        val bubble=Bubble(); bubble.open(); val notices=Toast.count; bubble.change(); Editor.send("私密草稿",false)
        check(Toast.count==notices+1 && Service.calls.size==calls)
        Host.page="room"; Host.user="tester"; Host.activity=android.app.Activity()
        Provider.allowed=true; Provider.available=true; Provider.fail=false
    }
    reject { Host.user="another" }; reject { Host.user="" }; reject { Host.page="other" }
    reject { chat.name="other" }; reject { msg.talker="other" }; reject { chat.group=true }
    reject { msg.blocked=true }; reject { msg.restricted=true }; reject { msg.local++ }; reject { msg.kind=3 }
    if(v80) reject { msg.server++ }
    reject { Host.activity=android.app.Activity() }; reject { Host.activity.isDestroyed=true }; reject { Host.activity.isFinishing=true }
    reject { row.tag=Tag(msg) }; reject { row.isAttachedToWindow=false }; reject { Provider.allowed=false }
    reject { Provider.available=false }; reject { Provider.fail=true }
    check(HLog.lines.none { "私密草稿" in it || "原文" in it })
    Bubble().apply { val item=checkNotNull(create()); msg.local++; val before=Toast.count; check(!click(item) && Toast.count==before+1) }
    Bubble().apply {
        val before=Editor.shown; val item=checkNotNull(create()); dispatch(item); dispatch(item)
        chat.host.window.decorView.drawFrame(); check(Editor.shown==before+1)
    }
    Bubble().apply {
        val before=Editor.shown; dispatch(checkNotNull(create())); Bubble().create()
        chat.host.window.decorView.drawFrame(); check(Editor.shown==before)
    }
    Bubble().open(); val old=Editor.send; Bubble().open(); old("旧",false); Editor.send("  ",true)
    Bubble().open(); val stale=Editor.send; val closed=Editor.closed; val first=ticket()
    val beforeClose=Editor.shown; Bubble().apply { dispatch(checkNotNull(create())) }
    enable(false); check(first.closed && hooks.isEmpty() && Editor.closed==closed+1)
    enable(true); check(ticket()!==first && ticket().run() && hooks.size==2)
    Host.activity.window.decorView.drawFrame(); check(Editor.shown==beforeClose)
    stale("关闭前的草稿",false); Bubble().open(); feature.dispose(); Editor.send("销毁后",false)
    check(hooks.isEmpty() && prefs.listeners.isEmpty() && Service.calls.size==calls); enable(false)
    println("PASS AskXiaowei ${Host.versionName}: independent menu, host cleanup, ask/draw, IDs, safety, account, row, lifecycle, rollback")
}
fun main() {
    val feature=AskXiaoweiFeature(); feature.onFeatureInstall(context)
    check(DexInstallScheduler.tickets.isEmpty()); Host.versionCode=3180L
    enable(true); check(ticket().run() && hooks.isEmpty()); enable(false)
    Host.versionName="8.0.78"; Host.packageName="other"; enable(true); check(ticket().run() && hooks.isEmpty())
    enable(false); feature.dispose(); Host.packageName="com.tencent.mm"
    runBuild(false); runBuild(true)
}
'''


def main():
    java, libs, std = TOOLS["TOOLS"]["compiler_tools"]()
    for source in SOURCES[:4]:
        assert "quoteai" not in source.read_text(encoding="utf-8").lower(), source
    assert "0x48435857" in (HOOKS / "api/message/SingleMessageMenuAggregateApi.kt").read_text(encoding="utf-8")
    with tempfile.TemporaryDirectory(prefix="ask-xiaowei-", dir=os.getenv("HCHAT_TEST_TMP")) as temp:
        work = Path(temp)
        for name, body in {**FIXTURES, "Main.kt": SCENARIOS}.items():
            (work / name).write_text(body, encoding="utf-8")
        jvm = [java, "-Dfile.encoding=UTF-8", "-Xmx384m", "-cp"]
        subprocess.run([*jvm, str(libs / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17",
                        "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", str(std), "-d", "out",
                        *map(str, SOURCES), *FIXTURES, "Main.kt"], cwd=work, check=True, timeout=150)
        subprocess.run([*jvm, os.pathsep.join(["out", str(std)]), "fixtures.MainKt"], cwd=work, check=True, timeout=45)


if __name__ == "__main__":
    main()
