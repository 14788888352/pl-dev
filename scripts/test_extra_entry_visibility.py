"""Compile actual extra visibility runtime against host stubs; no Gradle/APK/device."""
from pathlib import Path
import os
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
lib = Path(os.environ.get('KOTLIN_LIB_DIR', '/tmp/pl-kotlin-libs'))
if not lib.is_dir():
    lib = root.parent / '.toolchain' / 'folded-kotlin'
std = next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
java = os.environ.get('JAVA', 'java')
sources = {
'Context.kt': '''package android.content
open class Context
interface SharedPreferences {
 fun getBoolean(k:String,d:Boolean):Boolean
 fun registerOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener)
 fun unregisterOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener)
 fun interface OnSharedPreferenceChangeListener { fun changed(p:SharedPreferences,k:String?) }
}
''',
'Os.kt': '''package android.os
class Looper { companion object { val main=Looper(); fun getMainLooper()=main; fun myLooper()=main } }
class Handler(l:Looper) {
 fun post(r:Runnable):Boolean {r.run();return true}
 fun removeCallbacks(r:Runnable){}
 fun removeCallbacksAndMessages(t:Any?){}
}
''',
'Util.kt': 'package android.util\ninterface AttributeSet\n',
'Widget.kt': '''package android.widget
open class LinearLayout:android.view.ViewGroup()
''',
'WeImageView.kt': '''package com.tencent.mm.ui.widget.imageview
class WeImageView:android.view.View()
''',
'View.kt': '''package android.view
open class View {
 var visibility=0;var tag:Any?=null;var id=0;var parent:View?=null
 open fun <T:View> findViewById(target:Int):T? = if(id==target) this as T else null
 companion object {const val GONE=8}
}
open class ViewGroup:View(){
 val children=mutableListOf<View>();val childCount get()=children.size;fun getChildAt(i:Int)=children[i]
 fun add(v:View){children.add(v);v.parent=this}
 override fun <T:View> findViewById(target:Int):T? = super.findViewById<T>(target) ?: children.firstNotNullOfOrNull{it.findViewById<T>(target)}
}
class Window { val decorView=ViewGroup() }
class Activity { val window=Window() }
''',
'Xposed.kt': '''package de.robv.android.xposed
import java.lang.reflect.Member
open class XC_MethodHook {
 open fun beforeHookedMethod(param:MethodHookParam){}
 open fun afterHookedMethod(param:MethodHookParam){}
 class MethodHookParam(val thisObject:Any,val method:Member,val args:Array<Any?>) {
  var result:Any?=null;var failed=false;fun hasThrowable()=failed
 }
 class Unhook(val member:Member,val callback:XC_MethodHook){var active=true}
}
''',
'Core.kt': '''package t.mma.hooks.core
import java.lang.reflect.Member
import de.robv.android.xposed.XC_MethodHook
class FeatureContext {fun hostContext()=android.content.Context();fun hostClassLoader()=javaClass.classLoader}
object HookRegistry {
 val handles=mutableListOf<XC_MethodHook.Unhook>();var calls=0;var failAt=0
 fun get()=this
 fun hook(m:Member,c:XC_MethodHook):XC_MethodHook.Unhook {
  calls++;if(calls==failAt)error("install failure")
  return XC_MethodHook.Unhook(m,c).also{handles.add(it)}
 }
 fun unhook(h:XC_MethodHook.Unhook){h.active=false;handles.remove(h)}
 fun fire(o:Any,n:String,vararg args:Any?,body:()->Any?):Any? {
  val method=o.javaClass.methods.first{it.name==n && it.parameterCount==args.size}
  val p=XC_MethodHook.MethodHookParam(o,method,arrayOf(*args))
  val hs=handles.filter{it.active && it.member==method}.toList()
  hs.forEach{it.callback.beforeHookedMethod(p)}
  p.result=body()
  hs.asReversed().forEach{it.callback.afterHookedMethod(p)}
  return p.result
 }
}
''',
'Apis.kt': '''package t.mma.hooks.api.core
object WeChatApis {
 var version="8.0.78"
 fun version()=this;fun versionName()=version
 fun currentActivity()=this
 fun currentActivity():android.view.Activity?=null
}
'''.replace(' fun currentActivity():android.view.Activity?=null',''),
'Storage.kt': '''package t.mma.preferences
import android.content.*
class Prefs:SharedPreferences {
 val values=mutableMapOf<String,Boolean>();val listeners=mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
 var failRegistration=false
 override fun getBoolean(k:String,d:Boolean)=values[k]?:d
 override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners.add(l);if(failRegistration)error("retained then throws")}
 override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners.remove(l)}
 fun set(k:String,v:Boolean){values[k]=v;listeners.toList().forEach{it.changed(this,k)}}
}
object HchatStorage {var prefs=Prefs();fun preferences(c:Context,n:String)=prefs}
''',
 'Utils.kt': '''package t.mma.utils
 import java.lang.reflect.*
 object HLog { val errors=mutableListOf<String>();fun e(s:String,t:Throwable){errors.add(s)} }
 object KavaReflector {
  var inheritedMainUI=false
  fun loadClass(n:String,l:ClassLoader):Class<*>?=when(n){
 "com.tencent.mm.pluginsdk.ui.chat.ChatFooter"->com.tencent.mm.pluginsdk.ui.chat.ChatFooter::class.java
 "com.tencent.mm.pluginsdk.ui.SpeechInputLayout"->com.tencent.mm.pluginsdk.ui.SpeechInputLayout::class.java
  "com.tencent.mm.ui.conversation.banner.l0"->if(t.mma.hooks.api.core.WeChatApis.version=="8.0.80") fake.Banner80::class.java else fake.Banner78::class.java
  "com.tencent.mm.ui.conversation.MainUI"->if(inheritedMainUI) fake.InheritedMainUI::class.java else fake.MainUI::class.java
 else->null }
  fun findFieldRecursive(c:Class<*>,n:String):Field?=runCatching{c.getField(n)}.getOrNull()
  fun findDeclaredField(c:Class<*>,n:String):Field?=runCatching{c.getDeclaredField(n)}.getOrNull()
  fun findMethod(c:Class<*>,n:String,vararg p:Class<*>):Method?=runCatching{c.getMethod(n,*p)}.getOrNull()
  fun findDeclaredMethod(c:Class<*>,n:String,vararg p:Class<*>):Method?=runCatching{c.getDeclaredMethod(n,*p)}.getOrNull()
 fun readField(f:Field?,o:Any?):Any?=f?.get(o)
 fun readField(o:Any,n:String):Any?=runCatching{o.javaClass.getField(n).get(o)}.getOrNull()
 fun invokeOrThrow(m:Method?,o:Any,vararg a:Any?):Any?=m?.invoke(o,*a)
}
''',
'Fake.kt': '''package fake
import android.view.*
 import com.tencent.mm.ui.widget.imageview.WeImageView
 class Banner78:qb5.b(){
  @JvmField var n=View();@JvmField var p=WeImageView()
  override fun h(v:View){}
  fun i()=true;fun k(v:Int){}
 }
 class Banner80:hc5.b(){
  @JvmField var n=View();@JvmField var p=WeImageView()
  override fun h(v:View){}
  fun i()=true;fun k(v:Int){}
 }
  open class MainUIBase {fun onResume(){}}
  class MainUI {@JvmField var x=com.tencent.mm.ui.conversation.r();@JvmField var w=com.tencent.mm.ui.conversation.r();fun onResume(){}}
 class InheritedMainUI:MainUIBase(){@JvmField var x=com.tencent.mm.ui.conversation.r();@JvmField var w=com.tencent.mm.ui.conversation.r()}
''',
'BannerBases.kt': '''package qb5
import android.view.View
abstract class b {
 @JvmField var f=View()
 @JvmField var h=android.widget.LinearLayout()
 abstract fun h(view:View)
}
''',
'BannerBase80.kt': '''package hc5
import android.view.View
abstract class b {
 @JvmField var f=View()
 @JvmField var h=android.widget.LinearLayout()
 abstract fun h(view:View)
}
''',
'ConversationR.kt': '''package com.tencent.mm.ui.conversation
class r {var calls=0;fun h(){calls++}}
''',
'Settings.kt': '''package t.mma.hooks.items.backgroundbeauty
object BackgroundBeautySettings {const val PREFS_NAME="Hchat_background_beauty_config"}
''',
'Test.kt': '''package t.mma.hooks.items.backgroundbeauty
import t.mma.preferences.*
import t.mma.hooks.core.*
import t.mma.hooks.api.core.WeChatApis
import android.view.View
fun main(){
 for(mask in 0..3){
  HchatStorage.prefs=Prefs();val p=HchatStorage.prefs
  p.values[ExtraEntryVisibility.VOICE]=mask and 1 != 0
  p.values[ExtraEntryVisibility.COMPUTER]=mask and 2 != 0
  val runtime=ExtraEntryVisibilityRuntime(FeatureContext());runtime.install()
  check(HookRegistry.handles.size==listOf(0,4,3,7)[mask])
  runtime.destroy();runtime.destroy();check(HookRegistry.handles.isEmpty() && p.listeners.isEmpty())
 }
 println("PASS four independent switch combinations and idempotent release")
 HchatStorage.prefs=Prefs();val p=HchatStorage.prefs
 val runtime=ExtraEntryVisibilityRuntime(FeatureContext());runtime.install()
 p.set(ExtraEntryVisibility.VOICE,true)
 val footer=com.tencent.mm.pluginsdk.ui.chat.ChatFooter()
 val right=footer.right
 HookRegistry.fire(footer,"onAttachedToWindow"){null}
 check(right.visibility==8 && footer.q.visibility==0 && footer.emoji.visibility==0 && footer.plus.visibility==0)
 check(HookRegistry.handles.none{it.member.name in listOf("M2","m0")})
 HookRegistry.fire(right,"c",1){null};check(right.visibility==8 && footer.q.visibility==0)
 HookRegistry.fire(right,"onWindowVisibilityChanged",0){null};check(right.visibility==8)
 p.set(ExtraEntryVisibility.VOICE,false)
 check(right.visibility==0 && footer.q.visibility==0 && HookRegistry.handles.isEmpty())
 for(native in listOf(4,8)) {
  right.visibility=native;p.set(ExtraEntryVisibility.VOICE,true)
  HookRegistry.fire(footer,"onAttachedToWindow"){null};check(right.visibility==8)
  p.set(ExtraEntryVisibility.VOICE,false);check(right.visibility==native)
 }
 right.visibility=0;p.set(ExtraEntryVisibility.VOICE,true)
 HookRegistry.fire(footer,"onAttachedToWindow"){null}
 HookRegistry.fire(right,"c",2){right.visibility=4;null}
 p.set(ExtraEntryVisibility.VOICE,false);check(right.visibility==4)
 p.set(ExtraEntryVisibility.VOICE,true)
  val unrelated=com.tencent.mm.pluginsdk.ui.SpeechInputLayout()
  unrelated.id=ExtraEntryVisibility.profile("8.0.78",3180L)!!.rightVoiceId
 HookRegistry.fire(unrelated,"c",1){null};check(unrelated.visibility==0)
 val wrong=com.tencent.mm.pluginsdk.ui.SpeechInputLayout();footer.add(wrong)
 HookRegistry.fire(wrong,"c",1){null};check(wrong.visibility==0)
 p.set(ExtraEntryVisibility.VOICE,false)
 // Already-open chat must update on enable, without waiting for another attach.
 val active=android.view.Activity();active.window.decorView.add(footer)
 right.visibility=0;WeChatApis.activity=active
 p.set(ExtraEntryVisibility.VOICE,true);check(right.visibility==8 && footer.q.visibility==0)
 p.set(ExtraEntryVisibility.VOICE,false);check(right.visibility==0)
 WeChatApis.activity=null
 println("PASS right microphone only; left/emoji/plus unchanged; native visibility restored; shared search inputs excluded")
  p.set(ExtraEntryVisibility.COMPUTER,true)
  val banner=fake.Banner78();banner.p.tag=0x7f11028b
 check(HookRegistry.fire(banner,"i"){banner.n.visibility=0;true}==false)
 check(banner.n.visibility==8 && banner.f.visibility==8 && banner.h.visibility==8)
 // Native i() calls k(): nested callbacks preserve the host snapshot.
 check(HookRegistry.fire(banner,"i") {
  HookRegistry.fire(banner,"k",0){banner.n.visibility=0;null};true
 }==false)
 p.set(ExtraEntryVisibility.COMPUTER,false)
 check(banner.n.visibility==0 && banner.f.visibility==0 && banner.h.visibility==0)
 p.set(ExtraEntryVisibility.COMPUTER,true)
 HookRegistry.fire(banner,"i") {
  HookRegistry.fire(banner,"k",8){banner.n.visibility=8;null};false
 }
 p.set(ExtraEntryVisibility.COMPUTER,false);check(banner.n.visibility==8)
 p.set(ExtraEntryVisibility.COMPUTER,true)
 banner.p.tag=0x7f1109dc
 check(HookRegistry.fire(banner,"i"){banner.n.visibility=0;true}==true)
 check(banner.n.visibility==0 && banner.h.visibility==0)
 banner.p.tag=0x7f110289
 HookRegistry.fire(banner,"k",0){banner.n.visibility=0;null};check(banner.n.visibility==8)
 val main=fake.MainUI();HookRegistry.fire(main,"onResume"){null};check(main.x.calls==1)
 p.set(ExtraEntryVisibility.COMPUTER,false);check(banner.n.visibility==0 && HookRegistry.handles.isEmpty() && main.x.calls==2)
  val oldProfile=ExtraEntryVisibility.profile("8.0.78",3180L)!!
  for(tag in listOf(null,0x7f110050,0x7f1109dc,0x7f110c45,"computer")) check(!oldProfile.isComputerIcon(tag))
 runtime.destroy();check(p.listeners.isEmpty())
  println("PASS computer tags, tablet passthrough, nested i/k snapshots, resume and shared-header restore")

  WeChatApis.version="8.0.80";WeChatApis.code=3220L
  HchatStorage.prefs=Prefs();val newerPrefs=HchatStorage.prefs
  newerPrefs.values[ExtraEntryVisibility.VOICE]=true;newerPrefs.values[ExtraEntryVisibility.COMPUTER]=true
  val newer=ExtraEntryVisibilityRuntime(FeatureContext());newer.install()
  check(HookRegistry.handles.size==7){"8.0.80 must install four voice and three computer hooks"}
   val footer80=com.tencent.mm.pluginsdk.ui.chat.ChatFooter();footer80.right.id=0x7f0a5b33
    HookRegistry.fire(footer80,"onAttachedToWindow"){null};check(footer80.right.visibility==0){"the unrelated w2n ID is not the SpeechInputLayout node"}
   footer80.right.id=0x7f0a6372
   HookRegistry.fire(footer80,"onAttachedToWindow"){null};check(footer80.right.visibility==8)
  HookRegistry.fire(footer80,"U0",android.content.Context(),object:android.util.AttributeSet {}){null}
  check(footer80.right.visibility==8)
  HookRegistry.fire(footer80.right,"e",1){null};check(footer80.right.visibility==8)
  footer80.right.visibility=0;HookRegistry.fire(footer80.right,"c",0){null};check(footer80.right.visibility==0){"8.0.80 must not use c(int) as status entry"}
   val banner80=fake.Banner80();banner80.p.tag=0x7f110295
  check(HookRegistry.fire(banner80,"i"){banner80.n.visibility=0;true}==false)
  check(banner80.n.visibility==8 && banner80.f.visibility==8 && banner80.h.visibility==8)
  val main80=fake.MainUI();HookRegistry.fire(main80,"onResume"){null}
  check(main80.w.calls==1 && main80.x.calls==0){"8.0.80 refresh must bind MainUI.w"}
  newerPrefs.set(ExtraEntryVisibility.COMPUTER,false)
  check(banner80.n.visibility==0 && main80.w.calls==2)
  newerPrefs.set(ExtraEntryVisibility.VOICE,false)
  check(footer80.right.visibility==0 && HookRegistry.handles.isEmpty())
  val newProfile=ExtraEntryVisibility.profile("8.0.80",3220L)!!
  check(newProfile.isComputerIcon(0x7f110295) && newProfile.isComputerIcon(0x7f110293))
  check(!newProfile.isComputerIcon(0x7f11028b) && !newProfile.isComputerIcon(0x7f110289))
   println("PASS 8.0.80/3220 speech U0/e, we0 ID, Banner tags and MainUI.w refresh")
   HchatStorage.prefs=Prefs().also{it.values[ExtraEntryVisibility.VOICE]=true;it.values[ExtraEntryVisibility.COMPUTER]=true}
  t.mma.utils.KavaReflector.inheritedMainUI=true
   val inheritedMain=ExtraEntryVisibilityRuntime(FeatureContext());inheritedMain.install()
   check(HookRegistry.handles.size==4){"inherited MainUI.onResume must roll back both Banner hooks while retaining the independent speech hooks"}
   check(HookRegistry.handles.none{it.member.declaringClass in setOf(fake.Banner78::class.java,fake.Banner80::class.java) || it.member.name=="onResume"})
   val inheritedBanner=fake.Banner80();inheritedBanner.p.tag=0x7f110295
   check(HookRegistry.fire(inheritedBanner,"i"){inheritedBanner.n.visibility=0;true}==true && inheritedBanner.n.visibility==0)
  inheritedMain.destroy();check(HookRegistry.handles.isEmpty());t.mma.utils.KavaReflector.inheritedMainUI=false
   println("PASS inherited MainUI.onResume rejects the Banner profile and rolls back its partial hook set")
 HchatStorage.prefs=Prefs();HchatStorage.prefs.values[ExtraEntryVisibility.VOICE]=true
 HookRegistry.failAt=HookRegistry.calls+2
 val failed=ExtraEntryVisibilityRuntime(FeatureContext());failed.install();check(HookRegistry.handles.isEmpty())
 HookRegistry.failAt=0;HchatStorage.prefs.set(ExtraEntryVisibility.VOICE,true);check(HookRegistry.handles.size==4)
  failed.destroy();check(HookRegistry.handles.isEmpty())
  HchatStorage.prefs=Prefs().also{it.failRegistration=true}
  ExtraEntryVisibilityRuntime(FeatureContext()).install();check(HchatStorage.prefs.listeners.isEmpty())
  WeChatApis.version="8.0.80";WeChatApis.code=3180L
  HchatStorage.prefs=Prefs().also{it.values[ExtraEntryVisibility.VOICE]=true;it.values[ExtraEntryVisibility.COMPUTER]=true}
  val mismatch=ExtraEntryVisibilityRuntime(FeatureContext());mismatch.install();check(HookRegistry.handles.isEmpty());mismatch.destroy()
  WeChatApis.version="other";WeChatApis.code=0L;HchatStorage.prefs=Prefs();HchatStorage.prefs.values[ExtraEntryVisibility.VOICE]=true
 val other=ExtraEntryVisibilityRuntime(FeatureContext());other.install();check(HookRegistry.handles.isEmpty());other.destroy()
 println("PASS partial install rollback/retry, retained-listener failure and unsupported host")
}
'''
}
sources['Footer.kt'] = '''package com.tencent.mm.pluginsdk.ui.chat
import android.view.*
class ChatFooter:ViewGroup() {
 val q=View();val emoji=View();val plus=View()
  val right=com.tencent.mm.pluginsdk.ui.SpeechInputLayout()
  init {right.id=0x7f0a64c1;add(q);add(right);add(emoji);add(plus)}
  fun Z0(c:android.content.Context,a:android.util.AttributeSet){}
  fun U0(c:android.content.Context,a:android.util.AttributeSet){}
  fun M2(i:Int){};fun m0(){};fun onAttachedToWindow(){}
}
'''
sources['Speech.kt'] = '''package com.tencent.mm.pluginsdk.ui
class SpeechInputLayout:android.view.ViewGroup(){
 fun c(status:Int){};fun e(status:Int){};fun onWindowVisibilityChanged(v:Int){}
}
'''
# Chained public API has two distinct receiver types.
sources['Apis.kt'] = '''package t.mma.hooks.api.core
object WeChatApis {
  var version="8.0.78"
  var code=3180L
  var activity:android.view.Activity?=null
  fun version()=this;fun versionName()=version;fun versionCode()=code
 fun currentActivity()=Current()
 class Current {fun currentActivity():android.view.Activity?=activity}
}
'''
with tempfile.TemporaryDirectory() as td:
    p = Path(td)
    for name, text in sources.items():
     (p/name).write_text(text,encoding='utf-8')
    jar = p/'test.jar'
    production = root/'app/src/main/java/t/mma/hooks/items/backgroundbeauty'
    subprocess.run([java,'-Xmx256m','-cp',os.pathsep.join(map(str,lib.glob('*.jar'))),
        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect',
        '-classpath',str(std),'-d',str(jar),*[str(p/n) for n in sources],
        str(production/'ExtraEntryVisibility.kt'),str(production/'ExtraEntryVisibilityRuntime.kt')],check=True,timeout=60)
    subprocess.run([java,'-cp',os.pathsep.join((str(jar),str(std))),'t.mma.hooks.items.backgroundbeauty.TestKt'],check=True,timeout=30)
