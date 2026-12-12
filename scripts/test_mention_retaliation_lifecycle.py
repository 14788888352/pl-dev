"""Execute real mention-retaliation Feature/Runtime/Settings/owner lifecycle, offline.

Real Engine, Config, WeChatMessage, PreferenceRuntimeOwner and FeatureResourceScope
are compiled unmodified. Android preferences, public API, Dex scheduler, BaseFeature
and AI are explicit deterministic host boundaries. No Gradle/network/live sends.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile

from test_quote_ai_runtime import compiler_tools

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/t/mma"
SOURCES = [MAIN / "hooks/items/mentionretaliation" / name for name in (
    "MentionRetaliationConfig.kt", "MentionRetaliationEngine.kt", "MentionRetaliationSettings.kt",
    "MentionRetaliationRuntime.kt", "MentionRetaliationFeature.kt",
)] + [MAIN / "hooks/core" / name for name in ("PreferenceRuntimeOwner.kt", "FeatureResourceScope.kt")] + [
    MAIN / "hooks/api/model" / name for name in ("WeChatMessage.kt", "WeChatMessageTypes.kt")]
FIXTURE = ROOT / "scripts/mention_retaliation_lifecycle_fixture.kt"

STUBS = {
    "Android.kt": '''package android.content
open class Context
interface SharedPreferences {
 val all:Map<String,Any?>
 fun contains(key:String):Boolean
 fun getBoolean(key:String,default:Boolean):Boolean
 fun edit():Editor
 fun registerOnSharedPreferenceChangeListener(listener:OnSharedPreferenceChangeListener)
 fun unregisterOnSharedPreferenceChangeListener(listener:OnSharedPreferenceChangeListener)
 fun interface OnSharedPreferenceChangeListener {fun onSharedPreferenceChanged(p:SharedPreferences,key:String?)}
 interface Editor {
  fun putBoolean(key:String,value:Boolean):Editor
  fun putString(key:String,value:String?):Editor
  fun putStringSet(key:String,value:Set<String>?):Editor
  fun putLong(key:String,value:Long):Editor
  fun remove(key:String):Editor
  fun commit():Boolean
  fun apply()
 }
}
class MemoryPreferences:SharedPreferences {
 private val values=linkedMapOf<String,Any?>()
 val listeners=java.util.concurrent.CopyOnWriteArrayList<SharedPreferences.OnSharedPreferenceChangeListener>()
 @Volatile var commitAccepted=true
 override val all:Map<String,Any?> get()=synchronized(values){values.toMap()}
 override fun contains(key:String)=synchronized(values){values.containsKey(key)}
 override fun getBoolean(key:String,default:Boolean)=synchronized(values){values[key] as? Boolean?:default}
 override fun registerOnSharedPreferenceChangeListener(listener:SharedPreferences.OnSharedPreferenceChangeListener){listeners+=listener}
 override fun unregisterOnSharedPreferenceChangeListener(listener:SharedPreferences.OnSharedPreferenceChangeListener){listeners-=listener}
 override fun edit()=object:SharedPreferences.Editor {
  val changes=linkedMapOf<String,Any?>()
  override fun putBoolean(key:String,value:Boolean)=apply{changes[key]=value}
  override fun putString(key:String,value:String?)=apply{changes[key]=value}
  override fun putStringSet(key:String,value:Set<String>?)=apply{changes[key]=value?.toSet()}
  override fun putLong(key:String,value:Long)=apply{changes[key]=value}
  override fun remove(key:String)=apply{changes[key]=null}
  override fun commit():Boolean {
   if(!commitAccepted)return false
   synchronized(values){changes.forEach{(key,value)->if(value==null)values.remove(key)else values[key]=value}}
   changes.keys.forEach{key->listeners.toList().forEach{it.onSharedPreferenceChanged(this@MemoryPreferences,key)}}
   return true
  }
  override fun apply(){commit()}
 }
 fun seed(entries:Map<String,Any?>){synchronized(values){values.clear();values.putAll(entries)}}
}
''',
    "Storage.kt": '''package t.mma.preferences
import android.content.Context
import android.content.MemoryPreferences
object HchatStorage {
 private val configs=java.util.concurrent.ConcurrentHashMap<String,MemoryPreferences>()
 private val runtimes=java.util.concurrent.ConcurrentHashMap<String,MemoryPreferences>()
 fun preferences(context:Context,name:String)=configs.computeIfAbsent(name){MemoryPreferences()}
 fun runtimePreferences(context:Context,name:String)=runtimes.computeIfAbsent(name){MemoryPreferences()}
 fun reset(){configs.clear();runtimes.clear()}
}
''',
    "Apis.kt": '''package t.mma.hooks.api.core
import t.mma.hooks.api.model.WeChatMessage
object WeChatApis {
 val accountApi=Account();val messages=Messages()
 fun account():Account?=accountApi
 fun message()=messages
 fun reset(){accountApi.live="self";accountApi.fields.clear();accountApi.cachedReads=0;messages.observer=Observer();messages.senderApi=Sender()}
}
class Account {
 @Volatile var live="self";var cachedReads=0;val fields=java.util.concurrent.CopyOnWriteArrayList<Int>()
 fun selfWxId():String {cachedReads++;return "stale-cached-account"}
 fun getSelfProfileField(field:Int):String {fields+=field;return live}
}
class Messages {
 var observer:Observer?=Observer();var senderApi:Sender?=Sender()
 fun observe()=observer
 fun sender()=senderApi
}
data class Observed(val source:String,val outgoing:Boolean,val message:WeChatMessage?)
class Observer {
 var isAvailable=true;var subscriptions=0;var unsubscriptions=0
 val listeners=java.util.concurrent.CopyOnWriteArrayList<(Observed)->Unit>()
 inner class Subscription(val action:(Observed)->Unit){var active=true;fun unsubscribe(){if(active){active=false;listeners-=action;unsubscriptions++}}}
 fun subscribe(action:(Observed)->Unit):Subscription? {subscriptions++;listeners+=action;return Subscription(action)}
 fun emit(message:WeChatMessage?,source:String="add_msg",outgoing:Boolean=false){val event=Observed(source,outgoing,message);listeners.toList().forEach{it(event)}}
}
data class Sent(val group:String,val body:String,val users:List<String>,val hidden:Boolean)
class Sender {
 @Volatile var available=true;@Volatile var accepted=true
 @Volatile var duringSend:(()->Unit)?=null
 val sent=java.util.concurrent.CopyOnWriteArrayList<Sent>()
 fun canSendAt()=available
 fun sendAt(group:String,sender:String,text:String):Boolean {sent+=Sent(group,text,listOf(sender),false);duringSend?.invoke();return accepted}
 fun sendTextWithAtList(group:String,text:String,users:List<String>):Boolean {sent+=Sent(group,text,users.toList(),true);duringSend?.invoke();return accepted}
}
''',
    "Account.kt": '''package t.mma.hooks.api.contact
object WeChatAccountApi {const val FIELD_WXID=2}
''',
    "Events.kt": '''package t.mma.event
object Events {class DexReady}
''',
    "Core.kt": '''package t.mma.hooks.core
import android.content.Context
class LoadPackageParam(var processName:String="com.tencent.mm",var packageName:String="com.tencent.mm")
class FeatureContext(val context:Context=Context(),val process:LoadPackageParam=LoadPackageParam()) {
 fun hostContext()=context;fun loadPackageParam()=process
}
abstract class BaseFeature {
 private val releases=mutableListOf<()->Unit>()
 private val listeners=mutableMapOf<Class<*>,MutableList<(Any)->Unit>>()
 abstract fun featureId():String
 abstract fun name():String
 open fun onFeatureInit(context:FeatureContext){}
 open fun onFeatureInstall(context:FeatureContext){}
 protected fun registerSettingsProvider(provider:Any,enabled:(()->Boolean)?=null){}
 protected fun trackResource(action:()->Unit){releases+=action}
 protected fun <T:Any> subscribe(type:Class<T>,action:(T)->Unit){listeners.getOrPut(type){mutableListOf()}+={event->action(type.cast(event))}}
 protected fun logError(message:String,error:Throwable?){t.mma.utils.HLog.e(message,error)}
 fun emit(event:Any){listeners[event.javaClass]?.toList()?.forEach{it(event)}}
 fun destroy(){releases.asReversed().toList().also{releases.clear()}.forEach{it()};listeners.clear()}
}
object DexInstallScheduler {
 enum class Stage {WARMUP,BRIDGE,EARLY}
 class Installation(val id:String,val stage:Stage) {
  var closed=false;var scheduled=0;var task:(()->Boolean)?=null
  fun schedule(action:()->Boolean){check(!closed);scheduled++;task=action}
  fun run():Boolean=if(closed)false else task?.invoke()?:false
  fun close(){closed=true;task=null}
 }
 val tickets=java.util.concurrent.CopyOnWriteArrayList<Installation>()
 fun installation(id:String,name:String,stage:Stage)=Installation(id,stage).also{tickets+=it}
 fun reset(){tickets.clear()}
}
''',
    "Ai.kt": '''package t.mma.hooks.items.mentionretaliation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
internal class MentionRetaliationSettingsProvider
internal class MentionRetaliationAiClient:AutoCloseable {
 @Volatile var closed=false
 @Volatile var block=false
 @Volatile var output="AI-body"
 val entered=CountDownLatch(1);val release=CountDownLatch(1)
 val inputs=CopyOnWriteArrayList<String>()
 init{instances+=this}
 fun generate(config:MentionRetaliationConfig,content:String):String {
  inputs+=content;entered.countDown()
  if(block)check(release.await(10,TimeUnit.SECONDS)){"AI fixture release timed out"}
  return output
 }
 override fun close(){closed=true;release.countDown()}
 companion object {val instances=CopyOnWriteArrayList<MentionRetaliationAiClient>()}
}
''',
    "Log.kt": '''package t.mma.utils
object HLog {val errors=java.util.concurrent.CopyOnWriteArrayList<String>();fun e(message:String,error:Throwable?=null){errors+=message}}
''',
}


def hashes() -> dict[str, str]:
    return {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in SOURCES + [FIXTURE]}


def main() -> None:
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    before = hashes()
    java, libraries, stdlib = compiler_tools()
    utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
    try:
        with tempfile.TemporaryDirectory(prefix=".mention-lifecycle-", dir=ROOT / "scripts") as td:
            temp = Path(td)
            stubs = []
            for name, content in STUBS.items():
                path = temp / name
                path.write_text(content, encoding="utf-8")
                stubs.append(path)
            arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", str(stdlib),
                         "-d", str(temp / "out"), *map(str, SOURCES + stubs + [FIXTURE])]
            argfile = temp / "compile.args"
            argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in arguments), encoding="utf-8")
            subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(libraries / "*"),
                            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
            subprocess.run([java, *utf8, "-cp", os.pathsep.join([str(temp / "out"), str(stdlib)]),
                            "t.mma.hooks.items.mentionretaliation.Mention_retaliation_lifecycle_fixtureKt"], check=True, timeout=60)
    finally:
        after = hashes()
        changed = [name for name in before if before[name] != after[name]]
        if changed:
            raise RuntimeError("Sources changed during regression; rerun required: " + ", ".join(changed))
        digest = hashlib.sha256("\n".join(f"{name}:{value}" for name, value in sorted(after.items())).encode()).hexdigest()
        print(f"PASS lifecycle production/fixture SHA256 unchanged: {digest} ({len(after)} sources)")


if __name__ == "__main__":
    main()
