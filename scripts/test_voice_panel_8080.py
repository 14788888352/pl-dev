"""Compile the production 8.0.80 voice bridges against exact ABI fixtures.

This host/JVM fixture checks four playback hooks, the h4 menu ABI, version
gating, partial-install retry and cleanup. It does not execute a WeChat APK.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
TOOLCHAIN = ROOT.parent / '.toolchain'
LIB = Path(os.environ.get('KOTLIN_LIB_DIR', TOOLCHAIN / 'folded-kotlin'))
JAVA = os.environ.get('JAVA') or shutil.which('java') or str(TOOLCHAIN / 'jdk-21.0.13+9/bin/java.exe')
STDLIB = next(LIB.glob('kotlin-stdlib-[0-9]*.jar'))
BASE = ROOT / 'app/src/main/java/t/mma'

STUBS = {
    'Context.kt': '''package android.content
 open class Context(open val packageName:String="com.tencent.mm") {
  open val applicationContext:Context get()=this
  val packageManager=android.content.pm.PackageManager(packageName)
 }
''',
    'Package.kt': '''package android.content.pm
class PackageInfo {var versionName:String?="8.0.80";var versionCode=3220;var longVersionCode=3220L}
class PackageManager(private val owner:String) {
 val info=PackageInfo();val queries=mutableListOf<String>();var missing=false
 fun getPackageInfo(name:String,flags:Int):PackageInfo {queries+=name;check(name==owner){"queried another package: $name"};if(missing)error("missing current package");return info}
}
''',
    'Os.kt': '''package android.os
object Build {object VERSION {var SDK_INT=36}}
''',
    'Activity.kt': '''package android.app
class Application(name:String="com.tencent.mm"):android.content.Context(name)
class Activity(val application:Application=Application(),name:String=application.packageName):android.content.Context(name){
 override val applicationContext get()=application
 var isFinishing=false;var isDestroyed=false
}
''',
    'View.kt': '''package android.view
open class View(val context:android.content.Context=android.content.Context()) {var tag:Any?=null}
interface MenuItem {val itemId:Int;val groupId:Int}
interface ContextMenu {interface ContextMenuInfo}
''',
    'Xposed.kt': '''package de.robv.android.xposed
import java.lang.reflect.Method
open class XC_MethodHook {
 open fun beforeHookedMethod(param:MethodHookParam){}
 open fun afterHookedMethod(param:MethodHookParam){}
 class MethodHookParam(val thisObject:Any?,val method:Method,val args:Array<Any?>) {
  var hasResult=false
  var result:Any?=null
   set(value){field=value;hasResult=true}
  fun hasThrowable()=false
 }
 class Unhook(val method:Method,val callback:XC_MethodHook){var active=true}
}
''',
    'Core.kt': '''package t.mma.hooks.core
import java.lang.reflect.Method
import de.robv.android.xposed.XC_MethodHook
class FeatureContext(private val host:android.content.Context=android.content.Context(),private val loader:ClassLoader=FeatureContext::class.java.classLoader!!) {
 fun hostContext()=host;fun hostClassLoader()=loader
}
object HookRegistry {
 val handles=mutableListOf<XC_MethodHook.Unhook>();var failNext=false
 fun get()=this
 fun hook(method:Method,callback:XC_MethodHook):XC_MethodHook.Unhook {
  if(failNext){failNext=false;error("fixture hook failure")}
  return XC_MethodHook.Unhook(method,callback).also{handles+=it}
 }
 fun unhook(handle:XC_MethodHook.Unhook){handle.active=false;handles.remove(handle)}
 fun active()=handles.count{it.active}
 fun reset(){handles.toList().forEach(::unhook);failNext=false}
 fun fire(method:Method,receiver:Any?,vararg args:Any?,original:()->Any?):Any? {
  val param=XC_MethodHook.MethodHookParam(receiver,method,arrayOf(*args))
  val selected=handles.filter{it.active&&it.method==method}
  selected.forEach{it.callback.beforeHookedMethod(param)}
  if(!param.hasResult) param.result=original()
  selected.asReversed().forEach{it.callback.afterHookedMethod(param)}
  return param.result
 }
}
''',
    'Log.kt': '''package t.mma.utils
object HLog {val messages=mutableListOf<String>();fun i(value:String){messages+=value}}
object KavaReflector {
 fun loadClass(name:String,loader:ClassLoader):Class<*>?=runCatching{Class.forName(name,false,loader)}.getOrNull()
 fun findDeclaredMethod(owner:Class<*>?,name:String?,vararg parameters:Class<*>):java.lang.reflect.Method? =
  if(owner==null||name==null)null else runCatching{owner.getDeclaredMethod(name,*parameters).apply{isAccessible=true}}.getOrNull()
 fun findMethod(owner:Class<*>?,name:String?,vararg parameters:Class<*>):java.lang.reflect.Method? =
  findDeclaredMethod(owner,name,*parameters) ?: if(owner==null||name==null)null else runCatching{owner.getMethod(name,*parameters).apply{isAccessible=true}}.getOrNull()
 fun findDeclaredField(owner:Class<*>?,name:String?):java.lang.reflect.Field? =
  if(owner==null||name==null)null else runCatching{owner.getDeclaredField(name).apply{isAccessible=true}}.getOrNull()
 fun findFieldRecursive(owner:Class<*>?,name:String?):java.lang.reflect.Field? {
  var current=owner
  while(current!=null){findDeclaredField(current,name)?.let{return it};current=current.superclass}
  return null
 }
 fun readField(field:java.lang.reflect.Field?,receiver:Any?):Any?=runCatching{field?.get(receiver)}.getOrNull()
 fun readField(receiver:Any?,name:String?):Any? {
  if(receiver==null||name==null)return null
  var owner:Class<*>?=receiver.javaClass
  while(owner!=null){findDeclaredField(owner,name)?.let{return readField(it,receiver)};owner=owner.superclass}
  return null
 }
 fun invokeOrThrow(method:java.lang.reflect.Method?,receiver:Any?,vararg args:Any?):Any? {
  requireNotNull(method);method.isAccessible=true;return method.invoke(receiver,*args)
 }
 fun invokeMethod(receiver:Any?,name:String?,vararg args:Any?):Any? {
  if(receiver==null||name==null)return null
  var owner:Class<*>?=receiver.javaClass
  while(owner!=null){
   owner.declaredMethods.firstOrNull{it.name==name&&it.parameterCount==args.size}?.let{it.isAccessible=true;return it.invoke(receiver,*args)}
   owner=owner.superclass
  }
  return null
 }
}
''',
    'Chat.kt': '''package wk5
class d(val fixtureActivity:android.app.Activity){fun g():android.app.Activity=fixtureActivity}
''',
    'MessageBase.kt': '''package lm
open class d8 {
 private var field_type=34
 private var field_msgId=80L
 fun fixtureTypeValue()=field_type
 fun fixtureType(value:Int){field_type=value}
 fun fixtureId(value:Long){field_msgId=value}
}
''',
    'MessageParent.kt': '''package xx0
open class q3:lm.d8()
''',
    'Message.kt': '''package com.tencent.mm.storage
class f9:xx0.q3(){fun getType()=fixtureTypeValue()}
''',
    'Quote.kt': '''package com.tencent.mm.plugin.msgquote.model
class MsgQuoteItem
''',
    'Host.kt': '''package com.tencent.mm.test
class Item(override val itemId:Int,override val groupId:Int,val title:String):android.view.MenuItem
''',
    'Menu.kt': '''package ak5
interface o4
interface u4
class h4:android.view.ContextMenu {
 private val items=mutableListOf<com.tencent.mm.test.Item>()
 fun c(group:Int,id:Int,order:Int,title:CharSequence,icon:Int):android.view.MenuItem =
  com.tencent.mm.test.Item(id,group,title.toString()).also{items+=it}
 fun findItem(id:Int):android.view.MenuItem?=items.firstOrNull{it.itemId==id}
 fun removeItem(id:Int){items.removeAll{it.itemId==id}}
 fun size()=items.size
 fun getItem(index:Int):android.view.MenuItem=items[index]
}
''',
    'VoiceHosts.kt': '''package com.tencent.mm.ui.chatting.viewitems
import android.app.Activity
import android.view.*
import com.tencent.mm.plugin.msgquote.model.MsgQuoteItem
import com.tencent.mm.storage.f9
import wk5.d
class ws(private val message:f9){fun c():f9=message}
class o0(@JvmField val a:d):ak5.o4 {
 var nativeCreates=0
 fun a(menu:ak5.h4,view:View,info:ContextMenu.ContextMenuInfo?){check(info==null);nativeCreates++;menu.c(7,8,0,"native",0)}
}
class r0:ak5.u4 {
 var nativeClicks=0
 fun onMMMenuItemSelected(item:MenuItem,index:Int){nativeClicks++}
}
class nq {companion object {@JvmStatic fun g0(view:View,chat:d,message:f9,tag:ws,quote:MsgQuoteItem?):Boolean=true}}
class gq {companion object {@JvmStatic fun g0(view:View,chat:d,message:f9,tag:ws,quote:MsgQuoteItem?):Boolean=true}}
class sq {companion object {@JvmStatic fun e(mode:Int,chat:d,message:f9){};@JvmStatic fun s(mode:Int,chat:d,message:f9){}}}
''',
    'Test.kt': '''package t.mma.hooks.items.voicepreview
import android.app.Activity
import android.view.*
import t.mma.hooks.core.*
import java.lang.reflect.Method
import com.tencent.mm.plugin.msgquote.model.MsgQuoteItem
import com.tencent.mm.storage.f9
import com.tencent.mm.ui.chatting.viewitems.*
import wk5.d

fun main(){
 val host=android.app.Application()
 val context=FeatureContext(host)
 val activity=Activity(host);val chat=d(activity);val message=f9();val tag=ws(message);val view=View(host).apply{this.tag=tag};val quote=MsgQuoteItem()
 check(VoicePanelHostProfile.from("8.0.80",3220L)==VoicePanelHostProfile.WX_8080)
 check(message.javaClass.getDeclaredMethod("getType").declaringClass==f9::class.java)
 check(runCatching{message.javaClass.getDeclaredMethod("getMsgId")}.isFailure)
 check(t.mma.utils.KavaReflector.findFieldRecursive(message.javaClass,"field_msgId")?.declaringClass?.name=="lm.d8")
 check(t.mma.utils.KavaReflector.findFieldRecursive(message.javaClass,"field_type")?.declaringClass?.name=="lm.d8")
 check(VoicePanelNativeMessages.isVoice(message)&&VoicePanelNativeMessages.id(message)==80L)
 var intercepts=0
 val hooks=VoicePanelMessageClicks(context,{true},{a,m->check(a===activity&&m===message);intercepts++;true},{_,_->})
 check(hooks.install()&&hooks.install());check(HookRegistry.active()==4)
 val bubbleTypes=arrayOf(View::class.java,d::class.java,f9::class.java,ws::class.java,MsgQuoteItem::class.java)
 val playback=listOf(
  nq::class.java.getDeclaredMethod("g0",*bubbleTypes),gq::class.java.getDeclaredMethod("g0",*bubbleTypes),
  sq::class.java.getDeclaredMethod("e",Integer.TYPE,d::class.java,f9::class.java),
  sq::class.java.getDeclaredMethod("s",Integer.TYPE,d::class.java,f9::class.java))
 var originalCalls=0
 fun invoke(method:Method,msg:f9=message):Any? {
  val args=if(method.name=="g0") arrayOf(view,chat,msg,tag,quote) else arrayOf(1,chat,msg)
  return HookRegistry.fire(method,null,*args){originalCalls++;if(method.returnType==java.lang.Boolean.TYPE)false else null}
 }
 for(method in playback){val before=intercepts;val result=invoke(method);check(intercepts==before+1);check(result==if(method.returnType==java.lang.Boolean.TYPE)true else null)}
 check(originalCalls==0)
 message.fixtureType(1);invoke(playback.last());check(originalCalls==1);message.fixtureType(34)
 message.fixtureId(0);invoke(playback.first());check(originalCalls==2);message.fixtureId(80)
 check(intercepts==4)
 hooks.close();hooks.close();check(HookRegistry.active()==0&&!hooks.install())
 println("PASS 8.0.80 four playback hooks, g0/e/s results, f9 type getter and inherited d8 message ID field")

 val wrongHost=android.content.Context().apply{packageManager.info.longVersionCode=3180L;packageManager.info.versionCode=3180}
 val wrong=VoicePanelMessageClicks(FeatureContext(wrongHost),{true},{_,_->error("wrong version intercepted")},{_,_->})
 check(!wrong.install()&&HookRegistry.active()==0);wrong.close()
 println("PASS 8.0.80 playback versionCode mismatch installs no hooks")

 val owner=o0(chat);val selection=r0();val create=owner.javaClass.getDeclaredMethod("a",ak5.h4::class.java,View::class.java,ContextMenu.ContextMenuInfo::class.java)
 val select=selection.javaClass.getDeclaredMethod("onMMMenuItemSelected",MenuItem::class.java,Integer.TYPE)
 check(!java.lang.reflect.Modifier.isStatic(create.modifiers)&&!java.lang.reflect.Modifier.isStatic(select.modifiers))
 val order=mutableListOf<String>();var menuCreates=0;var menuSelections=0
 val menus=VoicePanelMenus(context,{nativeMenu,v,native,a->
  check(nativeMenu is ak5.h4&&v===view&&native===message&&a===activity)
  check((nativeMenu.findItem(8) as? com.tencent.mm.test.Item)?.title=="native")
  nativeMenu.c(7,9,0,"Hchat",0);check(nativeMenu.size()==2&&nativeMenu.getItem(1).itemId==9)
  menuCreates++;order+="create-hook"
 },{item->check(item.itemId==9);menuSelections++;order+="select-hook"},{_,_->})
 check(menus.install()&&menus.install());check(HookRegistry.active()==2)
 val menu=ak5.h4()
 HookRegistry.fire(create,owner,menu,view,null){owner.nativeCreates++;menu.c(7,8,0,"native",0);order+="native-create";null}
 check(menuCreates==1&&owner.nativeCreates==1&&order==listOf("native-create","create-hook"))
 val item=menu.findItem(9)!!
 HookRegistry.fire(select,selection,item,0){selection.nativeClicks++;order+="native-click";null}
 check(menuSelections==1&&selection.nativeClicks==1&&order.takeLast(2)==listOf("select-hook","native-click"))
 menus.close();menus.close();check(HookRegistry.active()==0&&!menus.install())
 println("PASS 8.0.80 ak5.h4 menu interface/methods, o0/r0 instance hooks, callback order and cleanup")

 val wrongMenus=VoicePanelMenus(FeatureContext(wrongHost),{_,_,_,_->error("wrong menu version")},{error("wrong menu version")},{_,_->})
 check(!wrongMenus.install()&&HookRegistry.active()==0);wrongMenus.close()
 HookRegistry.failNext=true
 val retry=VoicePanelMessageClicks(context,{true},{_,_->true},{_,_->})
 check(!retry.install());check(HookRegistry.active()==3);check(retry.install()&&HookRegistry.active()==4)
 retry.close();check(HookRegistry.active()==0)
 println("PASS menu version mismatch and partial playback Hook retry/cleanup")

 // A clone may report a different Activity Context package while owning the
 // exact same Application. A package prefix alone never proves ownership.
 val clone=android.app.Application("com.tencent.mm.clone")
 val cloneContext=FeatureContext(clone)
 val cloneActivity=Activity(clone,"com.tencent.mm")
 var cloneIntercepts=0;var cloneMenus=0;var accepted=false
 val cloneHooks=VoicePanelMessageClicks(cloneContext,{true},{a,m->check(a===cloneActivity&&m===message);cloneIntercepts++;accepted},{_,_->})
 val cloneMenuHooks=VoicePanelMenus(cloneContext,{_,_,m,a->check(m===message&&a===cloneActivity);cloneMenus++},{},{_,_->})
 check(cloneHooks.install()&&cloneMenuHooks.install())
 fun dispatchTo(candidate:Activity):Int {
  var originals=0;val candidateChat=d(candidate)
  for(method in playback) {
   val args=if(method.name=="g0")arrayOf(view,candidateChat,message,tag,quote) else arrayOf(1,candidateChat,message)
   HookRegistry.fire(method,null,*args){originals++;if(method.returnType==java.lang.Boolean.TYPE)false else null}
  }
  val candidateOwner=o0(candidateChat)
  HookRegistry.fire(create,candidateOwner,ak5.h4(),view,null){null}
  return originals
 }
 check(dispatchTo(cloneActivity)==4&&cloneIntercepts==4&&cloneMenus==1){"same-Application clone Activity must reach all playback/menu callbacks"}
 accepted=true
 check(dispatchTo(cloneActivity)==0&&cloneIntercepts==8&&cloneMenus==2)
 for(foreign in listOf(Activity(android.app.Application("com.tencent.mm.clone"),"com.tencent.mm"),
     Activity(android.app.Application("com.tencent.mm.clone")),Activity(clone,"org.example.external"))) {
  check(dispatchTo(foreign)==4&&cloneIntercepts==8&&cloneMenus==2){"foreign Application or package accepted"}
 }
 cloneActivity.isFinishing=true;check(dispatchTo(cloneActivity)==4&&cloneIntercepts==8);cloneActivity.isFinishing=false
 cloneActivity.isDestroyed=true;check(dispatchTo(cloneActivity)==4&&cloneIntercepts==8);cloneActivity.isDestroyed=false
 cloneHooks.close();cloneMenuHooks.close()
 check(clone.packageManager.queries.isNotEmpty()&&clone.packageManager.queries.all{it==clone.packageName})
 for(badHost in listOf(android.app.Application("com.tencent.mm.clone").apply{packageManager.info.longVersionCode=3221L},
     android.app.Application("com.tencent.mm.clone").apply{packageManager.missing=true})) {
  val badContext=FeatureContext(badHost)
  val badClicks=VoicePanelMessageClicks(badContext,{true},{_,_->error("wrong clone version")},{_,_->})
  val badMenus=VoicePanelMenus(badContext,{_,_,_,_->error("wrong clone version")},{},{_,_->})
  check(!badClicks.install()&&!badMenus.install()&&HookRegistry.active()==0)
  check(badHost.packageManager.queries.all{it==badHost.packageName})
  badClicks.close();badMenus.close()
 }
 println("PASS clone ownership: same Application alias reaches four clicks and menu; failed opens preserve original calls; foreign/same-package Application, external package, dead Activity, wrong/missing current version rejected without querying main package")
}
''',
}

with tempfile.TemporaryDirectory(prefix='voice-panel-8080-') as td:
    temp = Path(td)
    for name, content in STUBS.items():
        (temp / name).write_text(content, encoding='utf-8')
    classes = temp / 'classes'
    classes.mkdir()
    compiler_cp = os.pathsep.join(map(str, LIB.glob('*.jar')))
    sources = [temp / name for name in STUBS]
    production = [
        BASE / 'hooks/items/voicepreview/VoicePanelMessageClicks.kt',
        BASE / 'hooks/items/voicepreview/VoicePanelMenus.kt',
        BASE / 'hooks/items/voicepreview/VoicePanelActivityIdentity.kt',
        BASE / 'hooks/api/model/WeChatMessageTypes.kt',
    ]
    subprocess.run([
        JAVA, '-Xmx256m', '-cp', compiler_cp,
        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
        '-classpath', str(STDLIB), '-d', str(classes), *map(str, sources + production),
    ], check=True, timeout=90)
    runtime_cp = os.pathsep.join(map(str, (classes, STDLIB)))
    subprocess.run([JAVA, '-cp', runtime_cp, 't.mma.hooks.items.voicepreview.TestKt'], check=True, timeout=30)
print('PASS production 8.0.80/3220 playback and menu bridge fixture')
