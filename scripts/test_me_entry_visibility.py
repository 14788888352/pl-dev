"""Exercise production filter and compile extracted runtime hook with host stubs; no Gradle."""
from pathlib import Path
import os
import subprocess,tempfile
r=Path(__file__).resolve().parents[1]
lib=Path(os.environ.get('KOTLIN_LIB_DIR','/tmp/pl-kotlin-libs'))
if not lib.is_dir(): lib=r.parent/'.toolchain'/'folded-kotlin'
std=next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
java=os.environ.get('JAVA','java')
feature=(r/'app/src/main/java/t/mma/hooks/items/backgroundbeauty/MeEntryVisibilityFeature.kt').read_text(encoding='utf-8')
start=feature.index('    private fun installMeEntryVisibility()');end=feature.index('    companion object',start)
main='''package t.mma.hooks.items.backgroundbeauty
fun main(){
  val runtime=Runtime()
  runtime.attempt();check(KavaReflector.lookups==0)
  runtime.requestedMeHiddenKeys=setOf("settings_mm_favorite")
  runtime.attempt();check(KavaReflector.lookups==1)
  runtime.installed=true;runtime.attempt();check(KavaReflector.lookups==1)
  runtime.installed=false;runtime.destroyed=true;runtime.attempt();check(KavaReflector.lookups==1)

  WeChatApis.currentName="8.0.80";WeChatApis.currentCode=3220L
  KavaReflector.ready=true;KavaReflector.malformed=false;HookRegistry.reset()
  val lookupBefore80=KavaReflector.lookups
  val newer=Runtime();newer.requestedMeHiddenKeys=setOf("settings_mm_favorite");newer.attempt()
  check(newer.installed){"8.0.80/3220 must resolve and install the complete hook set"}
  check(KavaReflector.lookups==lookupBefore80+2){"8.0.80 must resolve both host classes"}
  check(HookRegistry.calls==3 && HookRegistry.handles.count{it.active}==3){"8.0.80 must install q plus both lifecycle hooks"}
  check(HookRegistry.registered.map{it.method.name}.toSet()==setOf("q","onActivityCreated","onResume"))
  newer.attempt();check(HookRegistry.calls==3){"successful 8.0.80 install must be idempotent"}
  newer.resources.close();check(HookRegistry.handles.none{it.active})
  println("PASS 8.0.80/3220 resolves verified structure, installs all three hooks and closes them")

  val lookupBeforeMismatch=KavaReflector.lookups
  WeChatApis.currentCode=3180L
  val mismatch=Runtime();mismatch.requestedMeHiddenKeys=setOf("settings_mm_favorite");mismatch.attempt()
  check(KavaReflector.lookups==lookupBeforeMismatch){"8.0.80 with wrong versionCode must stay gated"}
  check(!mismatch.installed && HookRegistry.handles.none{it.active})

  WeChatApis.currentCode=3220L;KavaReflector.malformed=true;HookRegistry.reset()
  val lookupBeforeMalformed=KavaReflector.lookups
  val malformed=Runtime();malformed.requestedMeHiddenKeys=setOf("settings_mm_favorite");malformed.attempt()
  check(KavaReflector.lookups==lookupBeforeMalformed+2)
  check(!malformed.installed && HookRegistry.calls==0 && HookRegistry.handles.none{it.active}){"wrong g field type must fail closed before hooks"}
  KavaReflector.malformed=false;KavaReflector.inheritedLifecycle=true;HookRegistry.reset()
  val inherited=Runtime();inherited.requestedMeHiddenKeys=setOf("settings_mm_favorite");inherited.attempt()
  check(!inherited.installed && HookRegistry.calls==0 && HookRegistry.handles.none{it.active}){"inherited MoreTabUI lifecycle must fail closed"}
  KavaReflector.inheritedLifecycle=false
  println("PASS 8.0.80 wrong g field type and inherited lifecycle owner fail closed")

  WeChatApis.currentName="8.0.78";WeChatApis.currentCode=3180L
  KavaReflector.malformed=false;val retry=Runtime();retry.requestedMeHiddenKeys=setOf("x")
  HookRegistry.reset();HookRegistry.failAt=2
  retry.attempt();check(!retry.installed && HookRegistry.handles.none{it.active})
  HookRegistry.failAt=0;retry.attempt();check(retry.installed && HookRegistry.handles.count{it.active}==3)
  retry.resources.close();check(HookRegistry.handles.none{it.active})
  println("PASS partial hook rollback/retry and scope close")
  println("PASS no hooks/lookup when all off; enabled install attempt; installed/destroyed guard")
  val entries=MeEntryVisibility.Entry.values()
  check(MeEntryVisibility.hiddenKeys{false}.isEmpty())
  for(mask in 0 until 32){
   val requested=MeEntryVisibility.hiddenKeys{key -> entries.withIndex().any{(i,e)->e.key==key && mask and (1 shl i)!=0}}
   val nativeHidden=mutableSetOf("settings_mm_cardpackage","unrelated")
   val original=nativeHidden.toSet()
   val added=MeEntryVisibility.overlay(nativeHidden,requested)
   check(nativeHidden.containsAll(requested))
   nativeHidden.removeAll(added);check(nativeHidden==original)
  }
  val all=MeEntryVisibility.hiddenKeys{true};check(all.size==7)
  check("more_setting" !in all && "settings_mm_wallet" !in all)
  println("PASS 32 switch combinations, both gray branches, host-hidden preservation and restore")
 }
'''
# A syntax/type check of the exact runtime methods, with only platform types stubbed.
stub='''package t.mma.hooks.items.backgroundbeauty
 import java.util.*
 class Bundle
open class XC_MethodHook {
 class MethodHookParam(val thisObject:Any)
 class Unhook {var active=true}
 open fun beforeHookedMethod(param:MethodHookParam){}
 open fun afterHookedMethod(param:MethodHookParam){}
}
 class HostAdapter {
  @JvmField var g=HashSet<String>()
  @JvmField var s:Any?=null
  fun q(){}
  fun l(key:String,hidden:Boolean):com.tencent.mm.ui.base.preference.CheckBoxPreference=com.tencent.mm.ui.base.preference.CheckBoxPreference()
 }
 class BadHostAdapter {
  @JvmField var g=LinkedHashSet<String>()
  @JvmField var s:Any?=null
  fun q(){}
  fun l(key:String,hidden:Boolean):com.tencent.mm.ui.base.preference.CheckBoxPreference=com.tencent.mm.ui.base.preference.CheckBoxPreference()
 }
 open class LifecycleBase {fun onActivityCreated(bundle:Bundle){};fun onResume(){}}
 class HostFragment {
  @JvmField var s:HostAdapter?=HostAdapter()
  fun onActivityCreated(bundle:Bundle){}
  fun onResume(){}
 }
  class InheritedHostFragment:LifecycleBase(){@JvmField var s:HostAdapter?=HostAdapter()}
 class BadHostFragment {
  @JvmField var s:BadHostAdapter?=BadHostAdapter()
  fun onActivityCreated(bundle:Bundle){}
  fun onResume(){}
 }
  object KavaReflector {
   var lookups=0
   var ready=false;var malformed=false;var inheritedLifecycle=false
   fun loadClass(n:String,l:ClassLoader):Class<*>? {
    lookups++;if(!ready)return null
    return when(n){
     "com.tencent.mm.ui.base.preference.g0" -> if(malformed) BadHostAdapter::class.java else HostAdapter::class.java
     "com.tencent.mm.ui.MoreTabUI" -> when { malformed -> BadHostFragment::class.java; inheritedLifecycle -> InheritedHostFragment::class.java; else -> HostFragment::class.java }
     else -> null
    }
   }
  fun findMethod(c:Class<*>,n:String,vararg p:Class<*>):java.lang.reflect.Method?=try{c.getDeclaredMethod(n,*p)}catch(_:Throwable){try{c.getMethod(n,*p)}catch(_:Throwable){null}}
  fun findMethodRecursive(c:Class<*>,n:String,vararg p:Class<*>):java.lang.reflect.Method?=null
  fun findFieldRecursive(c:Class<*>,n:String):java.lang.reflect.Field?=try{c.getDeclaredField(n)}catch(_:Throwable){null}
  fun readField(f:java.lang.reflect.Field,o:Any):Any?=f.get(o)
  fun invokeOrThrow(m:java.lang.reflect.Method,o:Any):Any?=m.invoke(o)
 }
  data class Registered(val method:java.lang.reflect.Method,val callback:XC_MethodHook)
 object HookRegistry {
  var calls=0;var failAt=0;val handles=mutableListOf<XC_MethodHook.Unhook>();val registered=mutableListOf<Registered>()
  fun reset(){calls=0;failAt=0;handles.clear();registered.clear()}
  fun get()=this
  fun hook(m:java.lang.reflect.Method,c:XC_MethodHook):XC_MethodHook.Unhook {
   calls++;if(calls==failAt)error("hook failed")
   registered+=Registered(m,c)
   return XC_MethodHook.Unhook().also{handles+=it}
 }
 fun unhook(h:XC_MethodHook.Unhook){h.active=false}
}
object HLog {fun e(s:String,t:Throwable){}}
class Ctx {fun hostClassLoader()=javaClass.classLoader}
class Prefs {fun getBoolean(k:String,d:Boolean)=d}
 object WeChatApis {
  var currentName="8.0.78";var currentCode=3180L
  fun version()=this;fun versionName()=currentName;fun versionCode()=currentCode
 }
internal class Runtime {
 val resources=t.mma.hooks.core.FeatureResourceScope {throw it}
 val context=Ctx(); val prefs=Prefs();val ownedHooks=mutableListOf<XC_MethodHook.Unhook>()
 val meEntryAdapters=Collections.newSetFromMap(WeakHashMap<Any,Boolean>())
 val meEntryOverlays=IdentityHashMap<Any,Set<String>>()
  var requestedMeHiddenKeys=emptySet<String>()
  var destroyed=false;var meEntryFailureLogged=false;var installed=false;var meEntryHostVersion="unknown"
 val TAG="test";val ME_FRAGMENT="com.tencent.mm.ui.MoreTabUI"
 fun attempt()=installMeEntryVisibility()
'''+feature[start:end]+'}\n'
with tempfile.TemporaryDirectory() as td:
 p=Path(td);(p/'Main.kt').write_text(main,encoding='utf-8');(p/'Runtime.kt').write_text(stub,encoding='utf-8')
 (p/'Preference.kt').write_text('package com.tencent.mm.ui.base.preference\nclass CheckBoxPreference\n',encoding='utf-8')
 jar=p/'test.jar'
 subprocess.run([java,'-Xmx256m','-cp',os.pathsep.join(map(str,lib.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(jar),str(p/'Main.kt'),str(p/'Runtime.kt'),str(p/'Preference.kt'),str(r/'app/src/main/java/t/mma/hooks/items/backgroundbeauty/MeEntryVisibility.kt'),str(r/'app/src/main/java/t/mma/hooks/core/FeatureResourceScope.kt')],check=True,timeout=60)
 subprocess.run([java,'-cp',os.pathsep.join((str(jar),str(std))),'t.mma.hooks.items.backgroundbeauty.MainKt'],check=True,timeout=30)
