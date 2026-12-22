"""Run the production shared outgoing-mention profile against synthetic host ABIs."""
from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/api/message/OutgoingAtMessageHook.kt"
ANDROID = '''package android.content
class PackageInfo(var versionName:String,var versionCode:Int){val longVersionCode:Long get()=versionCode.toLong()}
class PackageManager(var info:PackageInfo){fun getPackageInfo(name:String,flags:Int)=info}
open class Context(val info:PackageInfo){val packageName="com.tencent.mm";val packageManager=PackageManager(info)}
interface SharedPreferences
'''
BUILD = '''package android.os
object Build {object VERSION {const val SDK_INT=36}}
'''
XPOSED = '''package de.robv.android.xposed
open class XC_MethodHook {
 open fun beforeHookedMethod(p:MethodHookParam){}
 open fun afterHookedMethod(p:MethodHookParam){}
  class MethodHookParam {var args:Array<Any?> = emptyArray();var result:Any?=null}
 class Unhook
}
'''
CORE = '''package t.mma.hooks.core
class FeatureContext(val version:String,val code:Int){
 fun hostContext()=android.content.Context(android.content.PackageInfo(version,code))
 fun hostClassLoader()=javaClass.classLoader!!
 fun dexKitManager()=DexKitManager()
}
class DexKitManager {fun <T> withCurrentBridge(block:(Bridge)->T):T=block(Bridge())}
class Bridge {fun findMethod(query:org.luckypray.dexkit.query.FindMethod):List<org.luckypray.dexkit.query.Data> = emptyList()}
object HookRegistry {fun get()=this;fun hook(m:java.lang.reflect.Member,c:de.robv.android.xposed.XC_MethodHook)=de.robv.android.xposed.XC_MethodHook.Unhook();fun unhook(h:de.robv.android.xposed.XC_MethodHook.Unhook?) {}}
'''
DEXKIT = '''package org.luckypray.dexkit.query.matchers
class MethodMatcher {fun usingStrings(values:List<String>) {}}
'''
QUERY = '''package org.luckypray.dexkit.query
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.reflect.Method
class FindMethod {fun matcher(m:MethodMatcher) {}}
class Data(private val method:Method) {fun getMethodInstance(loader:ClassLoader)=method}
'''
CACHE = '''package t.mma.dexkit
import android.content.*
import java.lang.reflect.Method
object DexMethodCache {
 var cached:Method?=null;var clears=0;var saved:Method?=null
 fun prefs(c:Context,n:String):SharedPreferences=object:SharedPreferences{}
 fun runtimeKey(c:Context,l:ClassLoader)="key"
 fun load(p:SharedPreferences,k:String,l:ClassLoader,n:String)=cached
 fun clear(p:SharedPreferences,k:String,n:String){clears++;cached=null}
 fun save(p:SharedPreferences,k:String,n:String,m:Method?){saved=m}
}
'''
UTILS = '''package t.mma.utils
import java.lang.reflect.*
object HLog {fun e(message:String,error:Throwable) {}}
object KavaReflector {
  fun loadClass(name:String,loader:ClassLoader):Class<*>?=runCatching{loader.loadClass(name)}.getOrNull()
  fun findMethodRecursive(clazz:Class<*>?,name:String,vararg parameters:Class<*>):Method? {
  var current=clazz
  while(current!=null){current.declaredMethods.firstOrNull{it.name==name&&it.parameterTypes.contentEquals(parameters)}?.let{it.isAccessible=true;return it};current=current.superclass}
  return null
 }
 fun findFieldRecursive(clazz:Class<*>?,name:String):Field? {
  var current=clazz
  while(current!=null){runCatching{current.getDeclaredField(name)}.getOrNull()?.let{it.isAccessible=true;return it};current=current.superclass}
  return null
 }
 fun isStatic(m:Method?)=m!=null&&Modifier.isStatic(m.modifiers)
 fun isStatic(f:Field?)=f!=null&&Modifier.isStatic(f.modifiers)
 fun isAbstract(m:Method?)=m!=null&&Modifier.isAbstract(m.modifiers)
  var hideDirectionField=false
  fun readField(f:Field?,receiver:Any?):Any?=if(hideDirectionField&&f?.name=="field_isSend")null else f?.get(receiver)
 fun invokeOrThrow(m:Method?,receiver:Any?,vararg args:Any?):Any?=m?.invoke(receiver,*args)
}
'''
MESSAGES = '''package com.tencent.mm.storage
open class d8(send:Int) {
 private var field_isSend:Int=send
 @JvmField var G:String=""
 fun A0()=field_isSend
 fun O0():String="room@chatroom"
 fun getType()=1
 fun j()="text"
 fun getMsgId()=1L
 fun r3(value:String){G=value}
}
class f9(send:Int=0):d8(send) {fun z0():String="1"}
class e9(private val sent:Int=0) {
 @JvmField var G:String=""
 fun N0()="room@chatroom"
 fun z0()=sent
 fun getType()=1
 fun j()="text"
 fun getMsgId()=1L
 fun r3(value:String){G=value}
}
class g9 {fun a(msg:f9,first:Boolean,second:Boolean)=1L;fun Zb(msg:f9)=1L}
class yb {fun Bb(msg:e9,flag:Boolean)=1L}
class WrongOwner {fun a(msg:f9,first:Boolean,second:Boolean)=1L}
'''
SOURCE_OWNERS = '''package aw1
import com.tencent.mm.storage.f9
class d1 {fun a(message:f9):String=message.G}
'''
SOURCE_OWNERS_78 = '''package vu1
import com.tencent.mm.storage.e9
class d1 {fun a(message:e9):String=""}
'''
TEST = '''package t.mma.hooks.api.message
import t.mma.hooks.api.message.OutgoingAtMessageHook as Out
import t.mma.hooks.core.FeatureContext
import t.mma.dexkit.DexMethodCache as Cache
import com.tencent.mm.storage.*
fun main(){
 val p78=Out.profileFor("8.0.78",3180)!!
 val p80=Out.profileFor("8.0.80",3220)!!
 check(Out.profileFor("8.0.78",3220)==null&&Out.profileFor("8.0.80",3180)==null&&Out.profileFor("8.0.81",3221)==null)
  check(p78.talkerName=="N0"&&p78.directionName=="z0"&&!p78.directionIsField)
   check(p80.talkerName=="O0"&&p80.directionName=="field_isSend"&&p80.directionIsField&&p80.directionFallbackName=="A0"&&p80.routeName=="W"&&p80.routeStatic==true)
  check(p78.sourceOwner=="vu1.d1"&&p78.sourceName=="a")
  check(p80.sourceOwner=="aw1.d1"&&p80.sourceName=="a"&&p80.sourceUsesMessageFieldFallback)
  val source78=Out.locateSource(FeatureContext("8.0.78",3180),p78,e9::class.java)
  val source80=Out.locateSource(FeatureContext("8.0.80",3220),p80,f9::class.java)
  check(source78.declaringClass.name=="vu1.d1"&&source80.declaringClass.name=="aw1.d1")
 check(Out.readDirection(e9(1),p78)==1&&Out.readDirection(e9(0),p78)==0)
 val outgoing=f9(1);check(outgoing.z0() is String)
 check(Out.readDirection(outgoing,p80)==1)
  val incoming=f9(0);check(Out.readDirection(incoming,p80)==0)
  t.mma.utils.KavaReflector.hideDirectionField=true
  check(Out.readDirection(outgoing,p80)==1&&Out.readDirection(incoming,p80)==0)
  t.mma.utils.KavaReflector.hideDirectionField=false
 check(Out.readDirection(outgoing,p78)==null) // f9.z0():String is never parsed as a send flag.
 val m80=g9::class.java.getDeclaredMethod("a",f9::class.java,Boolean::class.javaPrimitiveType,Boolean::class.javaPrimitiveType)
 Cache.cached=m80
 check(Out.locate(FeatureContext("8.0.80",3220))==m80)
 val m78=yb::class.java.getDeclaredMethod("Bb",e9::class.java,Boolean::class.javaPrimitiveType)
 Cache.cached=m78
 check(Out.locate(FeatureContext("8.0.78",3180))==m78)
 val wrong=WrongOwner::class.java.getDeclaredMethod("a",f9::class.java,Boolean::class.javaPrimitiveType,Boolean::class.javaPrimitiveType)
 Cache.cached=wrong;val clears=Cache.clears
 check(runCatching{Out.locate(FeatureContext("8.0.80",3220))}.isFailure&&Cache.clears>clears)
 println("PASS production outgoing ABI: exact versions, 78 z0/int, 80 inherited field_isSend with z0/String conflict, exact g9/e9 cache signatures and invalid-owner cache rejection")
}
'''

def main() -> None:
    configured = os.environ.get("KOTLIN_LIB_DIR")
    workspace_toolchain = ROOT.parent / ".toolchain"
    libs = Path(configured) if configured else workspace_toolchain / "folded-kotlin"
    java = os.environ.get("JAVA")
    if not java:
        java = os.environ.get("JAVA_HOME")
        java = str(Path(java) / "bin" / ("java.exe" if os.name == "nt" else "java")) if java else None
    java = java or str(workspace_toolchain / "jdk-21.0.13+9" / "bin" / ("java.exe" if os.name == "nt" else "java"))
    stdlib = next(libs.glob("kotlin-stdlib-[0-9]*.jar"))
    temp_root = ROOT / ".toolchain/ct-tmp"
    temp_root.mkdir(parents=True, exist_ok=True)
    fixtures = {"Android.kt":ANDROID,"Build.kt":BUILD,"Xposed.kt":XPOSED,"Core.kt":CORE,
                "Match.kt":DEXKIT,"Query.kt":QUERY,"Cache.kt":CACHE,"Utils.kt":UTILS,
                "Messages.kt":MESSAGES,"SourceOwners.kt":SOURCE_OWNERS,
                "SourceOwners78.kt":SOURCE_OWNERS_78,"Test.kt":TEST}
    with tempfile.TemporaryDirectory(prefix="outgoing-at-profile-",dir=temp_root) as directory:
        work=Path(directory);classes=work/"classes";classes.mkdir()
        files=[]
        for name,text in fixtures.items():
            path=work/name;path.write_text(text,encoding="utf-8");files.append(path)
        subprocess.run([java,"-Xmx512m","-cp",str(libs/"*"),"org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-nowarn","-no-stdlib","-no-reflect","-classpath",str(stdlib),"-d",str(classes),
                        str(SOURCE),*map(str,files)],check=True,timeout=120)
        subprocess.run([java,"-cp",os.pathsep.join((str(classes),str(stdlib))),
                        "t.mma.hooks.api.message.TestKt"],check=True,timeout=30)

if __name__ == "__main__":
    main()
