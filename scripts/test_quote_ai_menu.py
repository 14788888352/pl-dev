"""Exercise the real menu/aggregation hooks on the JVM and compile against Android 36."""
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
HOOKS = ROOT / "app/src/main/java/t/mma/hooks"
XPOSED = ROOT / "app/src/modern/java/de/robv/android/xposed"
SOURCES = [HOOKS / name for name in (
    "items/quoteai/QuoteAiMenu.kt", "items/quoteai/QuoteAiEmojiSource.kt",
    "api/message/SingleMessageMenuAggregateApi.kt", "core/FeatureOwnership.kt",
    "api/model/WeChatMessage.kt", "api/model/WeChatMessageTypes.kt",
)]
DIALOG = HOOKS / "items/messagemenuaggregate/MessageMenuAggregateDialog.kt"
TOOLS = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_runtime.py")))
SDK = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_sdk.py")))

COMMON = {
    "AggregateSettings.kt": '''package t.mma.hooks.items.messagemenuaggregate
object MessageMenuAggregateSettings {
 data class Appearance(val panel:String="",val moduleCapsule:String="",val pluginCapsule:String="",val foreground:String="")
 fun supportsAppearance(c:android.content.Context)=true
 fun preferences(c:android.content.Context)=Unit
 fun appearance(p:Unit)=Appearance()
}
''',
    "Surfaces.kt": '''package t.mma.hooks.items.monetengine
data class SurfaceColors(val page:Int,val surface:Int,val surfaceHigh:Int,val divider:Int,
                         val primary:Int,val primaryContainer:Int,val onPrimaryContainer:Int)
object MonetSurfaces { fun current(dark:Boolean):SurfaceColors? = null }
''',
    "Core.kt": '''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member
class FeatureContext
object HookRegistry {
    fun get() = this
    val hooks = java.util.concurrent.CopyOnWriteArrayList<Pair<String,XC_MethodHook>>()
    var beforeHook: (String) -> Unit = {}
    fun hook(method: Member, callback: XC_MethodHook): XC_MethodHook.Unhook {
        beforeHook(method.name)
        val entry = method.name to callback
        hooks += entry
        return XC_MethodHook.Unhook { check(hooks.remove(entry)) }
    }
    fun unhook(unhook: XC_MethodHook.Unhook) = unhook.unhook()
}
''',
    "Locator.kt": '''package t.mma.hooks.api.message
import t.mma.hooks.core.FeatureContext
object SingleMessageMenuLocator {
    const val HCHAT_REPEAT_MENU_ITEM_ID = 0x48435250
    const val HCHAT_FORWARD_MENU_ITEM_ID = 0x48434657
    var missing = false
    fun create(m:android.view.Menu,v:android.view.View,info:Any?) {}
    var replay: (android.view.MenuItem,Int)->Unit = { _,_ -> error("unexpected replay") }
    fun click(i:android.view.MenuItem,pos:Int) = replay(i,pos)
    fun menuCreateMethods(c:FeatureContext,l:(String,Throwable?)->Unit) = javaClass.methods.filter { it.name == "create" }
    fun menuClickMethods(c:FeatureContext,l:(String,Throwable?)->Unit) = javaClass.methods.filter { !missing && it.name == "click" }
}
''',
    "Utils.kt": '''package t.mma.utils
import java.lang.reflect.Method
object KavaReflector {
    fun accessible(m:Method) = m
    fun isStatic(m:Method) = java.lang.reflect.Modifier.isStatic(m.modifiers)
    fun isStatic(f:java.lang.reflect.Field) = java.lang.reflect.Modifier.isStatic(f.modifiers)
    fun declaredFields(c:Class<*>) = c.declaredFields.onEach { it.isAccessible=true }
    fun findMethodRecursive(c:Class<*>,name:String,vararg params:Class<*>) = runCatching { c.getMethod(name,*params) }.getOrNull()
    fun invoke(m:Method,o:Any,vararg args:Any?) = m.invoke(o,*args)
    fun invokeOrThrow(m:Method,o:Any,vararg args:Any?) = m.invoke(o,*args)
    fun findFieldRecursive(c:Class<*>,name:String) = runCatching { c.getField(name) }.getOrNull()
    fun readField(field:java.lang.reflect.Field?,o:Any) = field?.get(o)
}
object HLog {
    val errors = java.util.concurrent.CopyOnWriteArrayList<String>()
    fun e(s:String,t:Throwable?=null) { errors.add(s) }
}
''',
    "Account.kt": '''package t.mma.hooks.api.contact
class WeChatAccountApi {
    companion object { const val FIELD_WXID = 2 }
    var cached = "self"
    @Volatile var live = "self"
    private var primed = false
    fun selfWxId():String {
        check(primed || Thread.currentThread().name != "main")
        primed = true
        return cached
    }
    fun getSelfProfileField(code:Int):String {
        check(code == 2 && Thread.currentThread().name == "Hchat-QuoteAiMenu")
        return live
    }
}
''',
    "Apis.kt": '''package t.mma.hooks.api.core
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.api.contact.WeChatAccountApi
object WeChatApis {
    var user = WeChatAccountApi()
    var activity:android.app.Activity? = null
    var room = "room@chatroom"
    var record:WeChatMessage? = null
    var readCount = 0
    var duringRead:()->Unit = {}
    object Current { fun currentActivity() = activity }
    fun currentActivity() = Current
    fun chatPage() = this
    fun currentTalker() = room
    fun account() = user
    fun message() = this
    fun store() = this
    fun getMessageById(id:Long):WeChatMessage? {
        check(Thread.currentThread().name == "Hchat-QuoteAiMenu" && id == 42L)
        readCount++
        duringRead()
        return record
    }
    fun media() = this
    fun emojis() = this
    fun images() = this
    fun resolvePath(id:String):String = error("menu performed media IO")
    fun requestDownload(id:String):Boolean = error("menu performed media IO")
    fun resolveReadableImagePath(id:String):String = error("menu performed media IO")
    fun decodeData(id:String):ByteArray = error("menu performed media IO")
}
''',
}

ANDROID = {
    "Context.kt": '''package android.content
open class Context
open class ContextWrapper(val baseContext:Context?):Context()
''',
    "Activity.kt": '''package android.app
class Activity:android.content.ContextWrapper(null) {
    var isFinishing=false; var isDestroyed=false; val window=Window()
    class Window { val decorView=android.view.View() }
}
''',
    "R.kt": '''package android
object R { object drawable { const val ic_menu_help=9; const val ic_menu_manage=11 } }
''',
    "Os.kt": '''package android.os
object Build { object VERSION { const val SDK_INT = 36 } }
object Looper { fun getMainLooper() = this; fun myLooper() = this.takeIf { Thread.currentThread().name=="main" } }
class Handler(looper:Looper) {
    companion object {
        val tasks = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        fun drain() { while (true) (tasks.poll() ?: return).run() }
    }
    fun post(task:Runnable) = tasks.add(task)
    fun postDelayed(task:Runnable,delay:Long) = post(task)
    fun removeCallbacks(task:Runnable) { tasks.remove(task) }
}
''',
    "Toast.kt": '''package android.widget
object Toast {
    const val LENGTH_SHORT=0; var count=0
    fun makeText(a:android.app.Activity,s:String,len:Int)=this
    fun show(){ check(Thread.currentThread().name == "main"); count++ }
}
''',
    "Bitmap.kt": '''package android.graphics
object BitmapFactory {
    class Options { var inJustDecodeBounds=false; var inSampleSize=1; var outWidth=0; var outHeight=0; var outMimeType="" }
    fun decodeByteArray(b:ByteArray,offset:Int,size:Int,o:Options):BitmapFactory = error("unexpected decode")
    fun recycle() {}
}
''',
    "Drawable.kt": '''package android.graphics.drawable
class Drawable
''',
    "View.kt": '''package android.view
class View(var tag:Any?=null) {
    interface OnAttachStateChangeListener {
        fun onViewAttachedToWindow(v:View)
        fun onViewDetachedFromWindow(v:View)
    }
    val listeners=mutableListOf<OnAttachStateChangeListener>()
    fun addOnAttachStateChangeListener(l:OnAttachStateChangeListener) { listeners+=l }
    fun removeOnAttachStateChangeListener(l:OnAttachStateChangeListener) { listeners-=l }
    fun detach() { isAttachedToWindow=false; listeners.toList().forEach { it.onViewDetachedFromWindow(this) } }
    fun postOnAnimation(task:Runnable) { android.os.Handler.tasks.add(task) }
    var context:android.content.Context=android.content.Context()
    var rootView:View=this; var isAttachedToWindow=true; var windowToken:Any?=Any()
}
open class Menu {
    val entries = mutableListOf<MenuItem>()
    fun add(group:Int,id:Int,order:Int,title:CharSequence) = MenuItem(group,id,order,title).also { entries += it }
    fun getItem(i:Int)=entries[i]
    fun size()=entries.size
    fun findItem(id:Int)=entries.firstOrNull { it.itemId==id }
    fun addSubMenu(group:Int,id:Int,order:Int,title:String):SubMenu?=null
    fun removeItem(id:Int) { entries.removeAll { it.itemId==id } }
}
class SubMenu:Menu()
class IconMenu:Menu() {
    var icon=0
    var failGroup=false
    fun c(group:Int,id:Int,order:Int,title:CharSequence,res:Int):MenuItem {
        icon=res; return add(group,id,order,title).also { if(failGroup && title=="Hchat") error("failed after add") }
    }
}
class AmbiguousMenu:Menu() { val mirror=mutableListOf<MenuItem>() }
class MenuItem(val groupId:Int,val itemId:Int,val order:Int,val title:CharSequence) {
    var isVisible=true; var isEnabled=true; var isCheckable=false; var isChecked=false
    var child:SubMenu?=null; fun hasSubMenu() = child!=null
    var icon:android.graphics.drawable.Drawable?=null; var iconRes=0; fun setIcon(res:Int) = apply { iconRes=res }
    var contentDescription:CharSequence?=null; var tooltipText:CharSequence?=null
    val alphabeticShortcut='a'; val numericShortcut='1'
    fun setAlphabeticShortcut(c:Char){}; fun setNumericShortcut(c:Char){}
}
''',
}

HOST = {
    "Native.kt": r'''package com.tencent.mm.storage
import t.mma.hooks.api.model.WeChatMessage
open class Base {
    @JvmField var field_msgId=42L; @JvmField var field_msgSvrId=345L
    @JvmField var field_type=1; @JvmField var field_status=2; @JvmField var field_isSend=0
    @JvmField var field_createTime=123L; @JvmField var field_talker="room@chatroom"
    @JvmField var field_content="sender:\nsecret"; @JvmField var field_imgPath=""
    fun stored(account:String="self") = WeChatMessage(field_msgId,field_msgSvrId,field_type,field_status,field_isSend,
        field_createTime,field_talker,field_content,field_imgPath,"original","translation",33,"source",account)
}
class Native:Base()
''',
    "Tag.kt": '''package com.tencent.mm.ui.chatting.viewitems
import com.tencent.mm.storage.Native
class Tag(var message:Native?) { fun c()=message }
class Other(val nested:Native) { fun c():Any=nested }
''',
}

CASES = r'''package fixtures
import android.app.Activity
import android.os.Handler
import android.view.*
import android.widget.Toast
import java.util.concurrent.*
import com.tencent.mm.storage.Native
import com.tencent.mm.ui.chatting.viewitems.*
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.api.core.WeChatApis as Api
import t.mma.hooks.api.message.*
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.core.*
import t.mma.hooks.items.quoteai.QuoteAiMenu
import t.mma.utils.HLog

private const val ID=0x48435141
private const val MD5="aabbccddeeff00112233445566778899"
private const val QUOTE="<appmsg><title>可见标题</title><type>57</type><refermsg><title>nested</title><type>1</type><content>original</content></refermsg></appmsg>"
private val activity=Activity()
private val results=mutableListOf<WeChatMessage>()
private var enabled=true
private val context=FeatureContext()
private var cleanup=0
private fun instance()=QuoteAiMenu(context,{enabled}) { host, message ->
    check(host===activity && Thread.currentThread().name=="main" && cleanup>0)
    results+=message
}
private val owner=instance()
private fun background(block:()->Boolean) = FutureTask(Callable(block)).also { Thread(it).start() }
private fun barrier() {
    val worker=owner.javaClass.getDeclaredField("worker").also { it.isAccessible=true }.get(owner) as OwnedExecutor
    val done=CountDownLatch(1)
    check(worker.submit { done.countDown() } && done.await(5,TimeUnit.SECONDS))
}
private fun drain() { barrier(); Handler.drain() }
private fun dispatch(name:String,args:Array<Any?>,failed:Boolean=false):Array<Any?> {
    val callbacks=HookRegistry.hooks.filter { it.first==name }.map { it.second }.sortedByDescending { it.priority }
    val param=XC_MethodHook.MethodHookParam().also { it.args=args; it.thisObject=SingleMessageMenuLocator }
    val invoked=mutableListOf<XC_MethodHook>()
    for(callback in callbacks) {
        invoked+=callback; callback.callBeforeHookedMethod(param)
        if(param.isReturnEarly) break
    }
    val consumed=param.isReturnEarly
    if(failed) param.throwable=IllegalStateException() else if(name=="click" && !consumed) cleanup++
    invoked.reversed().forEach { it.callAfterHookedMethod(param) }
    check(param.hasThrowable()==failed && param.isReturnEarly==(failed || consumed))
    return param.args
}
private fun click(item:MenuItem,failed:Boolean=false):MenuItem {
    val args=dispatch("click",arrayOf(item,17),failed); check(args[1]==17); return args[0] as MenuItem
}
private class Bubble(val n:Native=Native(), val menu:Menu=Menu()) {
    val tag=Tag(n); val row=View(tag).also { it.rootView=activity.window.decorView }
    init { menu.add(7,3,0,"复制") }
    val item get()=checkNotNull(menu.findItem(ID))
    fun open(failed:Boolean=false):Bubble {
        Api.record=n.stored()
        val before=Api.readCount
        dispatch("create",arrayOf(menu,row,null),failed)
        check(Api.readCount==before)
        return this
    }
}
private fun noDelivery(label:String,block:()->Unit) {
    val before=results.size
    block(); drain(); check(results.size==before) { label }
}
private fun checkAggregation() {
    val groupId=SingleMessageMenuAggregateApi.GROUP_ITEM_ID
    val scriptId=0x48486002
    var script:MenuItem?=null
    var hidden=emptySet<String>()
    val errors=mutableListOf<Throwable>()
    val customIcon=android.graphics.drawable.Drawable()
    var openings=0; var closes=0
    var choices=emptyList<MenuItem>()
    var dismiss:(MenuItem?)->Unit={ error("missing dialog") }
    fun install()=SingleMessageMenuAggregateApi.install(context,{hidden},{ it===script },{ host,items,callback ->
        check(host===activity && items.isNotEmpty()); openings++; choices=items; dismiss=callback
        AutoCloseable { closes++ }
    }, createGroupIcon={ customIcon }) { _,error -> if(error!=null) errors+=error }
    val replayed=mutableListOf<MenuItem>()
    SingleMessageMenuLocator.replay={ item,pos ->
        check(pos==17); replayed+=item; check(click(item)===item)
    }
    val before=HookRegistry.hooks.size
    SingleMessageMenuLocator.missing=true
    check(install()==null && HookRegistry.hooks.size==before)
    SingleMessageMenuLocator.missing=false
    HookRegistry.beforeHook={ check(it!="create") }
    check(install()==null && HookRegistry.hooks.size==before && errors.size==1)
    HookRegistry.beforeHook={}; errors.clear()
    val aggregate=checkNotNull(install())
    fun Bubble.group()=checkNotNull(menu.findItem(groupId))
    fun Bubble.show() {
        val count=openings
        click(group()); click(group()); check(count==openings); Handler.drain(); check(openings==count+1)
    }
    val single=Bubble().open(); val parent=single.group()
    check(parent.title=="Hchat" && parent.groupId==7 && parent.iconRes==0 && parent.icon===customIcon &&
        SingleMessageMenuAggregateApi.customIconFor(parent)===customIcon && !parent.hasSubMenu())
    check(single.menu.findItem(ID)==null && single.menu.size()==2 && single.menu.getItem(0).title=="复制")
    click(single.menu.getItem(0)); Handler.drain(); check(openings==0)
    val delivered=results.size
    single.show(); val quote=choices.single(); check(quote.itemId==ID && quote.isVisible)
    dismiss(quote); dismiss(quote); check(replayed.isEmpty()); Handler.drain(); drain()
    check(replayed.single()===quote && quote===single.item && results.size==delivered+1 && results.last()===Api.record)
    check(closes==1 && single.row.listeners.isEmpty())

    val grid=IconMenu(); val mixed=Bubble(menu=grid)
    val native=grid.getItem(0); val foreign=grid.add(7,0x7f0a1010,0,"高位原生 ID")
    val other=grid.add(7,scriptId+3,0,"其它插件")
    val repeat=grid.add(7,SingleMessageMenuLocator.HCHAT_REPEAT_MENU_ITEM_ID,0,"复读")
    grid.entries.remove(repeat); grid.entries.add(0,repeat)
    val action=grid.add(7,scriptId,0,"脚本"); script=action
    val disabled=grid.add(7,0x48434544,0,"编辑").also { it.isEnabled=false }
    grid.add(7,0x48435456,0,"文字转语音").also { it.isVisible=false }
    grid.add(7,0x48435653,0,"保存语音")
    hidden=setOf("保存语音")
    mixed.open()
    check(grid.entries==listOf(mixed.group(),native,foreign,other) && grid.icon==0 && mixed.group().icon===customIcon &&
        SingleMessageMenuAggregateApi.customIconFor(mixed.group())===customIcon)
    mixed.show()
    check(choices.map { it.title }==listOf("复读","脚本","编辑","问豆包") && choices[2]===disabled)
    val (moduleActions,pluginActions)=choices.partition(SingleMessageMenuAggregateApi::isModuleAction)
    check(moduleActions.map{it.title}==listOf("复读","编辑","问豆包"))
    check(pluginActions.single()===action && !SingleMessageMenuAggregateApi.isModuleAction(other))
    // Identical display titles must not turn script-owned objects into built-in actions.
    check(!SingleMessageMenuAggregateApi.isModuleAction(MenuItem(7,scriptId,0,"问豆包")))
    check(SingleMessageMenuAggregateApi.isModuleAction(MenuItem(7,ID,0,"任意改名")))
    var consumed=0
    val handler=HookRegistry.hook(SingleMessageMenuLocator.javaClass.methods.single { it.name=="click" },object:XC_MethodHook() {
        override fun beforeHookedMethod(param:MethodHookParam) {
            if(param.args[0]===action) { consumed++; param.result=null }
        }
    })
    val cleanups=cleanup
    dismiss(choices[1]); Handler.drain(); check(consumed==1 && cleanup==cleanups && replayed.last()===action)
    HookRegistry.unhook(handler)
    val seen=replayed.size
    mixed.open().show(); dismiss(disabled); Handler.drain(); check(replayed.size==seen)
    mixed.open().show(); script=null; dismiss(action); Handler.drain(); check(replayed.size==seen)
    for(title in listOf("Hchat","Hchat操作","问豆包")) {
        hidden=setOf(title); val filtered=Bubble().open()
        check(filtered.menu.size()==1 && filtered.menu.getItem(0).title=="复制")
    }
    hidden=emptySet()
    val unsupported=Bubble(Native().apply { field_type=34 }).open()
    check(unsupported.menu.size()==1 && unsupported.row.listeners.isEmpty())
    val failed=Bubble().open(failed=true); check(failed.menu.size()==1 && failed.row.listeners.isEmpty())
    val broken=Bubble(menu=IconMenu().apply { failGroup=true }).open()
    check(errors.size==1 && broken.menu.size()==2 && broken.item.isVisible && broken.menu.findItem(groupId)==null)
    errors.clear()
    val ambiguous=AmbiguousMenu(); val opaque=Bubble(Native().apply { field_type=34 },ambiguous)
    val opt=ambiguous.add(7,0x48435646,0,"转发语音"); ambiguous.mirror+=ambiguous.entries
    opaque.open(); check(ambiguous.entries==ambiguous.mirror && ambiguous.getItem(1)===opt)
    val collision=Bubble(); val existing=collision.menu.add(7,groupId,0,"已有同 ID 项")
    collision.open(); check(collision.group()===existing && collision.item.isVisible)
    val stale=Bubble().open(); val obsolete=stale.group(); stale.open()
    val shown=openings; click(obsolete); click(stale.group(),true); Handler.drain(); check(openings==shown)
    stale.show(); val old=choices.single(); val callback=dismiss
    val replaced=Bubble().open(); callback(old); Handler.drain(); check(replayed.size==seen && stale.row.listeners.isEmpty())
    replaced.show(); replaced.row.tag=Any(); dismiss(choices.single()); Handler.drain(); check(replayed.size==seen)
    val detached=Bubble().open(); click(detached.group()); detached.row.detach(); Handler.drain()
    check(detached.row.listeners.isEmpty() && detached.item.isVisible)
    val cancelled=Bubble().open(); cancelled.show(); dismiss(null); Handler.drain(); check(replayed.size==seen)
    val switched=Bubble().open(); switched.show(); Api.activity=Activity(); dismiss(choices.single()); Handler.drain()
    check(replayed.size==seen); Api.activity=activity
    val filtered=Bubble().open(); filtered.menu.removeItem(3); filtered.show(); dismiss(null); Handler.drain()
    check(filtered.menu.size()==1 && filtered.item.title=="问豆包" && filtered.menu.findItem(3)==null)
    val voice=Bubble(Native().apply { field_type=34 })
    val voiceActions=listOf(0x48435650,0x48435646,0x48435653).map { voice.menu.add(7,it,0,"voice-$it") }
    voice.open().show(); check(choices==voiceActions && voice.menu.size()==2)
    dismiss(choices[1]); Handler.drain(); check(replayed.last()===voiceActions[1] && replayed.size==seen+1)
    val last=Bubble().open(); last.show(); val original=choices.single(); val afterClose=dismiss
    aggregate.close(); aggregate.close(); afterClose(original); Handler.drain()
    check(last.item===original && last.menu.size()==2 && last.row.listeners.isEmpty() && replayed.size==seen+1)
    check(errors.isEmpty() && HookRegistry.hooks.size==before && openings==closes)
    println("PASS merged dialog: original item replay, native order, scripts, exclusions, rollback, stale rows and shutdown")
}
fun main() {
    Api.activity=activity
    SingleMessageMenuLocator.missing=true
    check(!background(owner::install).get() && HookRegistry.hooks.isEmpty())
    SingleMessageMenuLocator.missing=false
    HookRegistry.beforeHook={ check(it!="create") }
    check(!background(owner::install).get() && HookRegistry.hooks.isEmpty())
    val race=instance(); val entered=CountDownLatch(1); val release=CountDownLatch(1)
    HookRegistry.beforeHook={ if(it=="create"){ entered.countDown(); release.await() } }
    val installing=background(race::install); check(entered.await(5,TimeUnit.SECONDS))
    race.close(); release.countDown()
    check(!installing.get() && !race.install() && HookRegistry.hooks.isEmpty())
    HookRegistry.beforeHook={}
    check(background(owner::install).get() && owner.install() && HookRegistry.hooks.size==2)

    for(dir in 0..1) for(type in listOf(1,0x22000031,3,47)) {
        val n=Native().apply {
            field_isSend=dir; field_type=type
            field_content=when(type) { 1->"secret"; 3->"<img md5='$MD5'/>"; 47->"<emoji md5='$MD5'/>"; else->QUOTE }
            if(dir==0) field_content="member:\n"+field_content
        }
        val bubble=Bubble(n).open()
        check(bubble.item.title=="问豆包" && bubble.item.groupId==7 && bubble.menu.size()==2)
        val record=if(type==3) n.apply { field_content=field_content.replace("/>"," length='33'/>"); field_imgPath="downloaded" }.stored() else Api.record!!
        Api.record=record
        val reads=Api.readCount; val seen=results.size; val cleared=cleanup
        click(bubble.item); click(bubble.item); check(results.size==seen && cleanup==cleared+2)
        drain()
        check(results.size==seen+1 && results.last()===record && Api.readCount==reads+1) { "type=$type dir=$dir" }
        if(record.isApp()) check(results.last().getQuoteMsg()?.title=="可见标题")
    }
    checkAggregation()
    val grid=IconMenu(); val reused=Bubble(menu=grid).open(); val first=reused.item
    check(grid.icon!=0); reused.open(); check(reused.menu.size()==2 && reused.item!==first)
    reused.n.field_type=34; reused.open(); check(reused.menu.size()==1)
    val sent=Bubble(Native().apply { field_type=3; field_isSend=1; field_imgPath="/photo"; field_msgSvrId=0 }).open()
    Api.record=sent.n.apply { field_msgSvrId=45; field_content="<img/>" }.stored()
    click(sent.item); drain(); check(results.last()===Api.record)

    for(type in listOf(34,43,48,49,10000,10002)) check(Bubble(Native().apply { field_type=type }).open().menu.size()==1)
    fun hidden(block:Native.()->Unit) { check(Bubble(Native().apply(block)).open().menu.size()==1) }
    hidden { field_content="sender:\n  " }; hidden { field_msgId=0 }; hidden { field_isSend=2 }; hidden { field_createTime=0 }
    hidden { field_talker="other" }; hidden { field_type=49; field_content=QUOTE.replace("<title>可见标题</title>","") }
    hidden { field_type=49; field_content=QUOTE.replace("57","5") }; hidden { field_type=3; field_msgSvrId=0 }
    hidden { field_type=47; field_content="<refermsg><emoji md5='$MD5'/></refermsg>"; field_imgPath="vfs://x/thumb/a" }
    check(Bubble(Native().apply { field_type=47; field_imgPath=MD5 }).open().menu.size()==2)
    check(Bubble().apply { row.tag=Other(n) }.open().menu.size()==1)
    check(Bubble().apply { row.rootView=View() }.open().menu.size()==1)
    check(Bubble().open(true).menu.size()==1)
    val occupied=Bubble().apply { menu.add(1,ID,0,"host") }.open()
    noDelivery("collision") { click(occupied.item) }; check(occupied.menu.size()==2)
    noDelivery("forged id") { Bubble().open(); click(MenuItem(7,ID,0,"问豆包")) }
    noDelivery("native action") { click(Bubble().open().menu.getItem(0)) }
    noDelivery("host exception") { click(Bubble().open().item,true) }
    noDelivery("menu replaced") { val old=Bubble().open(); Bubble().open(); click(old.item) }
    val stale=Bubble().open(); val current=Bubble().open(); click(stale.item); click(current.item)
    drain(); check(results.last()===Api.record)
    noDelivery("row recycled") { val b=Bubble().open(); b.row.tag=Tag(b.n); click(b.item) }
    noDelivery("tag reused") { val b=Bubble().open(); b.tag.message=Native(); click(b.item) }
    noDelivery("row edited") { val b=Bubble().open(); b.n.field_content="changed"; click(b.item) }
    noDelivery("stale server id") { val b=Bubble().open(); b.n.field_msgSvrId++; click(b.item) }
    noDelivery("store self") { val b=Bubble().open(); Api.record=b.n.stored(""); click(b.item) }
    for(bad in listOf<Native.()->Unit>({field_msgId++},{field_msgSvrId++},{field_type=3},{field_isSend=1},
        {field_talker="other"},{field_createTime++},{field_content="changed"})) {
        noDelivery("different database record") { val b=Bubble().open(); Api.record=Native().apply(bad).stored(); click(b.item) }
    }
    noDelivery("conflicting image") {
        val b=Bubble(Native().apply { field_type=3; field_content="<img md5='$MD5'/>" }).open()
        Api.record=Native().apply { field_type=3; field_content="<img md5='another'/>" }.stored(); click(b.item)
    }
    noDelivery("conflicting new server IDs") {
        val b=Bubble(Native().apply { field_type=3; field_isSend=1; field_imgPath="/photo"; field_msgSvrId=0 }).open()
        Api.record=b.n.apply { field_msgSvrId=45 }.stored(); click(b.item); barrier(); b.n.field_msgSvrId=46
    }
    noDelivery("switch during read") { Api.duringRead={ Api.user.live="other" }; click(Bubble().open().item) }
    Api.duringRead={}; Api.user.live="self"
    noDelivery("switch before read") { val b=Bubble().open(); Api.user.live="other"; click(b.item) }; Api.user.live="self"
    noDelivery("switch before UI") { val b=Bubble().open(); click(b.item); barrier(); Api.user.cached="other" }; Api.user.cached="self"
    noDelivery("changed room") { val b=Bubble().open(); click(b.item); barrier(); Api.room="other" }; Api.room="room@chatroom"
    noDelivery("activity switch") { val b=Bubble().open(); click(b.item); barrier(); Api.activity=Activity() }; Api.activity=activity
    noDelivery("destroyed") { val b=Bubble().open(); click(b.item); barrier(); activity.isDestroyed=true }; activity.isDestroyed=false
    noDelivery("detached") { val b=Bubble().open(); click(b.item); barrier(); b.row.isAttachedToWindow=false }
    noDelivery("replaced after worker") { val b=Bubble().open(); click(b.item); barrier(); Bubble().open() }
    noDelivery("disabled") { val b=Bubble().open(); click(b.item); barrier(); enabled=false }
    check(Bubble().open().menu.size()==1 && Toast.count==0); enabled=true
    noDelivery("missing record") { val b=Bubble().open(); Api.record=null; click(b.item) }
    noDelivery("failed store") { Api.duringRead={ error("secret") }; click(Bubble().open().item) }; Api.duringRead={}
    check(Toast.count==2 && HLog.errors.none { it.contains("secret") })
    val last=Bubble().open(); val count=results.size
    click(last.item); barrier(); check(Handler.tasks.isNotEmpty())
    owner.close(); owner.close(); Handler.drain()
    check(results.size==count && HookRegistry.hooks.isEmpty() && !owner.install())
    println("PASS menu: both directions, four types, original records, aggregation, errors, stale rows, account and lifecycle")
}
'''


def main():
    java, lib, std = TOOLS["compiler_tools"]()
    javac = Path(shutil.which(java) or java).with_name("javac.exe" if os.name == "nt" else "javac")
    android = SDK["sdk_path"]()
    with tempfile.TemporaryDirectory(prefix="quote-menu-", dir=os.getenv("HCHAT_TEST_TMP")) as folder:
        root = Path(folder)
        (root / "xposed").mkdir()
        (root / "jvm").mkdir()
        (root / "sdk").mkdir()
        subprocess.run([javac, "-encoding", "UTF-8", "-d", "xposed", XPOSED / "XC_MethodHook.java",
                        XPOSED / "callbacks/XCallback.java"], cwd=root, check=True, timeout=60)
        jvm = [java, "-Dfile.encoding=UTF-8", "-Xmx512m", "-cp"]
        for mode in ("jvm", "sdk"):
            fixtures = COMMON if mode == "sdk" else COMMON | ANDROID | HOST | {"Main.kt": CASES}
            for name, text in fixtures.items():
                (root / name).write_text(text, encoding="utf-8")
            cp = [str(std), "xposed"] + ([str(android)] if mode == "sdk" else [])
            sources = SOURCES + ([DIALOG] if mode == "sdk" else [])
            subprocess.run([*jvm, str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17",
                            "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", os.pathsep.join(cp), "-d", mode,
                            *sources, *fixtures], cwd=root, check=True, timeout=180)
            if mode == "jvm":
                subprocess.run([*jvm, os.pathsep.join([mode, *cp]), "fixtures.MainKt"], cwd=root, check=True, timeout=60)
            else:
                print("PASS real Android 36 SDK + modern Xposed + production ownership, menu, aggregation and message parsing")


if __name__ == "__main__":
    main()
