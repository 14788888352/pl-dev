"""Compile real QuoteAiFeature against deterministic host/lifecycle fixtures.

No Gradle, Android execution, network, native service calls or live WeChat.
Runtime is a narrow ownership fixture; real Runtime has its separate regression.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/items/quoteai/QuoteAiFeature.kt"
TOOLS = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_runtime.py")))

FIXTURES = {
    "Context.kt": '''package android.content
open class Context
interface SharedPreferences {
 fun interface OnSharedPreferenceChangeListener { fun onSharedPreferenceChanged(prefs:SharedPreferences,key:String?) }
 fun registerOnSharedPreferenceChangeListener(listener:OnSharedPreferenceChangeListener)
 fun unregisterOnSharedPreferenceChangeListener(listener:OnSharedPreferenceChangeListener)
}
''',
    "Storage.kt": '''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
class MemoryPrefs:SharedPreferences {
 var enabled=false;var takeover=false
 val listeners=linkedSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()
 override fun registerOnSharedPreferenceChangeListener(listener:SharedPreferences.OnSharedPreferenceChangeListener){check(listeners.add(listener))}
 override fun unregisterOnSharedPreferenceChangeListener(listener:SharedPreferences.OnSharedPreferenceChangeListener){check(listeners.remove(listener))}
 fun emit(key:String?){listeners.toList().forEach{it.onSharedPreferenceChanged(this,key)}}
}
object HchatStorage {
 var prefs=MemoryPrefs()
 fun preferences(context:Context,name:String):MemoryPrefs {check(name=="Hchat_quote_ai_config");return prefs}
}
''',
    "Events.kt": '''package t.mma.event
object Events { class DexReady }
''',
    "Core.kt": '''package t.mma.hooks.core
import android.content.Context
class FeatureContext {private val context=Context();fun hostContext()=context}
open class BaseFeature {
 private val resources=mutableListOf<()->Unit>()
 private val handlers=mutableMapOf<Class<*>,(Any)->Unit>()
 val providers=mutableListOf<Any>()
 open fun featureId()="";open fun name()="";open fun isEnabled(context:FeatureContext)=false
 open fun onFeatureInit(context:FeatureContext){};open fun onFeatureInstall(context:FeatureContext){}
 fun registerSettingsProvider(provider:Any){providers+=provider}
 fun trackResource(close:()->Unit){resources+=close}
 @Suppress("UNCHECKED_CAST") fun <E:Any> subscribe(type:Class<E>,handler:(E)->Unit){check(type !in handlers);handlers[type]={handler(it as E)}}
 fun emit(event:Any){handlers[event.javaClass]?.invoke(event)}
 fun dispose(){resources.asReversed().forEach{it()};resources.clear();handlers.clear()}
}
object DexInstallScheduler {
 enum class Stage {WARMUP}
 class Ticket {
  var closed=false;var schedules=0;var installed=false
  var installer:(()->Boolean)?=null
  fun schedule(installer:()->Boolean){check(!closed);schedules++;this.installer=installer}
  fun run():Boolean {if(closed)return true;return installer?.invoke()?.also{installed=it}?:false}
  fun close(){closed=true}
 }
 val tickets=mutableListOf<Ticket>()
 fun installation(id:String,name:String,stage:Stage):Ticket {check(id=="quote_ai"&&name=="引用问AI"&&stage==Stage.WARMUP);return Ticket().also{tickets+=it}}
}
''',
    "Messages.kt": '''package t.mma.hooks.api.message
class Change(val message:String,val inserted:Boolean){fun isInsert()=inserted}
class WeChatMessageChangeApi {
 var isAvailable=true;var isInstalled=false;var installSucceeds=true;var installCalls=0
 val listeners=linkedSetOf<(Change)->Unit>()
 inner class Subscription(private val listener:(Change)->Unit){var active=true;fun unsubscribe(){check(active);active=false;check(listeners.remove(listener))}}
 fun install(){installCalls++;isInstalled=installSucceeds}
 fun subscribe(listener:(Change)->Unit):Subscription {check(isInstalled);check(listeners.add(listener));return Subscription(listener)}
 fun emit(message:String,inserted:Boolean=true){listeners.toList().forEach{it(Change(message,inserted))}}
}
''',
    "Apis.kt": '''package t.mma.hooks.api.core
import t.mma.hooks.api.message.WeChatMessageChangeApi
import t.mma.hooks.core.FeatureContext
object WeChatApis {
 val messages=Messages();val image=Images()
 fun message()=messages
 fun media():Media?=if(mediaAvailable)Media() else null
 var mediaAvailable=true
 class Media {fun images():Images?=image}
 class Messages {var api:WeChatMessageChangeApi?=WeChatMessageChangeApi();fun changes()=api}
 class Images {var ready=true;var attempts=0;fun installNativeDownload(context:FeatureContext):Boolean {attempts++;return ready}}
}
''',
    "QuoteAi.kt": '''package t.mma.hooks.items.quoteai
import android.content.Context
import t.mma.preferences.HchatStorage
object QuoteAiSettings {
 const val PREFS_NAME="Hchat_quote_ai_config";const val KEY_ENABLE="enabled";const val KEY_XIAOWEI_TAKEOVER="xiaowei_takeover"
 fun isEnabled(context:Context)=HchatStorage.prefs.enabled
 fun isXiaoweiTakeover(context:Context)=HchatStorage.prefs.takeover
}
class QuoteAiSettingsProvider
internal class QuoteAiRuntime(context:Context) {
 val xiaoweiTakeover=QuoteAiSettings.isXiaoweiTakeover(context)
 var closed=false;var closes=0;val messages=mutableListOf<String>()
 init {created+=this}
 fun onMessage(message:String){check(!closed);messages+=message}
 fun close(){check(!closed);closed=true;closes++}
 companion object {val created=mutableListOf<QuoteAiRuntime>()}
}
''',
    "Main.kt": '''package t.mma.hooks.items.quoteai
import t.mma.event.Events
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.message.WeChatMessageChangeApi
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.preferences.HchatStorage
import t.mma.preferences.MemoryPrefs
private var checks=0
private fun expect(value:Boolean,message:String){checks++;check(value){message}}
private fun reset(){HchatStorage.prefs=MemoryPrefs();QuoteAiRuntime.created.clear();DexInstallScheduler.tickets.clear();WeChatApis.messages.api=WeChatMessageChangeApi();WeChatApis.image.ready=true;WeChatApis.image.attempts=0;WeChatApis.mediaAvailable=true}
private fun lifecycle(){
 reset();val context=FeatureContext();val feature=QuoteAiFeature();val prefs=HchatStorage.prefs
 feature.onFeatureInit(context);expect(feature.providers.single() is QuoteAiSettingsProvider,"one settings provider")
 expect(feature.featureId()=="quote_ai"&&feature.name()=="引用问AI"&&feature.isEnabled(context),"feature registration metadata")
 feature.onFeatureInstall(context);val ticket=DexInstallScheduler.tickets.single();val changes=WeChatApis.messages.api!!
 expect(prefs.listeners.size==1&&QuoteAiRuntime.created.isEmpty()&&ticket.schedules==0,"disabled master registers listener, creates no backend")
 prefs.takeover=true;prefs.emit(QuoteAiSettings.KEY_XIAOWEI_TAKEOVER)
 expect(QuoteAiRuntime.created.isEmpty()&&ticket.schedules==0,"takeover flag alone never enables master")
 prefs.takeover=false;prefs.enabled=true;prefs.emit(QuoteAiSettings.KEY_ENABLE)
 val model=QuoteAiRuntime.created.single()
 expect(!model.xiaoweiTakeover&&!model.closed&&ticket.schedules==1,"enable creates model owner")
 expect(ticket.run()&&changes.listeners.size==1&&changes.installCalls==1,"one insert-only subscription installed")
 changes.emit("first");changes.emit("update",false)
 expect(model.messages==listOf("first"),"database updates never trigger backend")
 val count=ticket.schedules;prefs.emit("model");expect(ticket.schedules==count&&QuoteAiRuntime.created.size==1,"unrelated model preference does not recreate owner")
 prefs.emit(QuoteAiSettings.KEY_ENABLE);feature.emit(Events.DexReady());expect(QuoteAiRuntime.created.size==1&&!model.closed,"matching refresh and DexReady retain owner")
 expect(ticket.run()&&changes.listeners.size==1&&changes.installCalls==1,"supplemental install never duplicates message subscription")
 prefs.takeover=true;prefs.emit(QuoteAiSettings.KEY_XIAOWEI_TAKEOVER);val native=QuoteAiRuntime.created.last()
 expect(model.closed&&model.closes==1&&native!==model&&native.xiaoweiTakeover,"model to native closes old backend before admitting native")
 changes.emit("native");expect(native.messages==listOf("native")&&model.messages==listOf("first"),"existing subscription dispatches to current owner only")
 prefs.takeover=false;prefs.emit(QuoteAiSettings.KEY_XIAOWEI_TAKEOVER);val resumed=QuoteAiRuntime.created.last()
 expect(native.closed&&native.closes==1&&resumed!==model&&!resumed.xiaoweiTakeover,"rapid native to model creates fresh owner, no ABA resurrection")
 changes.emit("resumed");expect(resumed.messages==listOf("resumed")&&model.closed,"old model owner stays closed after ABA")
 prefs.takeover=true;prefs.emit(null);val imported=QuoteAiRuntime.created.last()
 expect(resumed.closed&&imported.xiaoweiTakeover&&QuoteAiRuntime.created.size==4,"null preference key from import reconciles backend mode")
 prefs.emit(null);expect(QuoteAiRuntime.created.size==4&&!imported.closed,"same import mode does not restart current owner")
 prefs.enabled=false;prefs.emit(QuoteAiSettings.KEY_ENABLE)
 expect(imported.closed&&imported.closes==1&&changes.listeners.size==1,"disable cancels current owner while retaining observation source")
 changes.emit("disabled");expect(imported.messages.isEmpty(),"disabled master admits no messages")
 prefs.enabled=true;prefs.emit(QuoteAiSettings.KEY_ENABLE);val enabled=QuoteAiRuntime.created.last()
 expect(enabled!==imported&&enabled.xiaoweiTakeover,"master restart creates fresh native owner")
 feature.dispose()
 expect(enabled.closed&&enabled.closes==1&&prefs.listeners.isEmpty()&&ticket.closed&&changes.listeners.isEmpty(),"dispose removes preference/message subscriptions, ticket and backend")
 val retired=ticket.installer!!;expect(retired(),"queued installer after dispose exits without side effect")
 val size=QuoteAiRuntime.created.size;prefs.emit(null);changes.emit("after close");feature.emit(Events.DexReady())
 expect(QuoteAiRuntime.created.size==size,"all late lifecycle signals remain inert after cleanup")
}
private fun supplementation(){
 reset();val prefs=HchatStorage.prefs;prefs.enabled=true
 val feature=QuoteAiFeature();feature.onFeatureInstall(FeatureContext());val ticket=DexInstallScheduler.tickets.single();val changes=WeChatApis.messages.api!!
 changes.isAvailable=false;expect(!ticket.run()&&changes.listeners.isEmpty(),"unavailable message API leaves installation pending")
 changes.isAvailable=true;changes.installSucceeds=false;feature.emit(Events.DexReady());expect(!ticket.run()&&changes.listeners.isEmpty(),"failed message hook never subscribes")
 changes.installSucceeds=true;WeChatApis.image.ready=false;feature.emit(Events.DexReady());expect(!ticket.run()&&changes.listeners.size==1,"message subscription may be ready before native image locator")
 val installs=changes.installCalls;WeChatApis.image.ready=true;feature.emit(Events.DexReady());expect(ticket.run()&&changes.listeners.size==1&&changes.installCalls==installs,"image-only retry completes without rehooking message source")
 expect(QuoteAiRuntime.created.size==1&&!QuoteAiRuntime.created.single().closed,"supplemental installation preserves matching runtime")
  feature.dispose();expect(prefs.listeners.isEmpty()&&changes.listeners.isEmpty()&&ticket.closed,"supplemental path releases all resources")
}
private fun ownership(){
 reset();val context=FeatureContext();val prefs=HchatStorage.prefs;prefs.enabled=true
 val feature=QuoteAiFeature();feature.onFeatureInstall(context)
 val firstTicket=DexInstallScheduler.tickets.last();expect(firstTicket.run(),"first owner installs")
 val changes=WeChatApis.messages.api!!;val retiredMessage=changes.listeners.single()
 val retiredPreference=prefs.listeners.single();val firstRuntime=QuoteAiRuntime.created.single()
 feature.dispose();feature.onFeatureInstall(context)
 val replacementTicket=DexInstallScheduler.tickets.last();expect(replacementTicket.run(),"same feature instance reinstalls")
 val replacement=QuoteAiRuntime.created.last();val replacementSchedules=replacementTicket.schedules
 expect(firstRuntime.closed&&replacement!==firstRuntime&&!replacement.closed,"reinstallation owns a fresh runtime")
 retiredMessage(t.mma.hooks.api.message.Change("retired insert",true))
 retiredPreference.onSharedPreferenceChanged(prefs,QuoteAiSettings.KEY_XIAOWEI_TAKEOVER)
 expect(firstTicket.installer!!.invoke()&&replacementTicket.schedules==replacementSchedules,"old preference and installer callbacks stay retired")
 expect(replacement.messages.isEmpty(),"retired message snapshot cannot deliver to replacement runtime")
 changes.emit("current insert");expect(replacement.messages==listOf("current insert"),"new subscription remains active after retired callback")
 feature.dispose()
 // A replacement Feature object reuses the scheduler key only after its predecessor closes.
 val first=QuoteAiFeature();first.onFeatureInstall(context);val firstLive=QuoteAiRuntime.created.last()
 val firstLiveTicket=DexInstallScheduler.tickets.last();expect(firstLiveTicket.run(),"first feature object installs")
 val firstLiveMessage=changes.listeners.single()
 first.dispose()
 val second=QuoteAiFeature();second.onFeatureInstall(context);val secondLive=QuoteAiRuntime.created.last()
 val secondLiveTicket=DexInstallScheduler.tickets.last();expect(secondLiveTicket.run(),"second feature object installs")
 expect(firstLive!==secondLive&&firstLive.closed&&!secondLive.closed&&changes.listeners.size==1,"feature objects own separate runtimes and subscriptions")
 first.dispose();expect(!secondLive.closed&&changes.listeners.size==1&&!secondLiveTicket.closed,"retired feature cleanup preserves replacement owner")
 firstLiveMessage(t.mma.hooks.api.message.Change("late first-object insert",true))
 changes.emit("second-object insert")
 expect(secondLive.messages==listOf("second-object insert"),"retired first-object callback never crosses into live second object")
 second.dispose();expect(prefs.listeners.isEmpty()&&changes.listeners.isEmpty()&&secondLive.closed,"all instance-owned resources released")
}
fun main(){lifecycle();supplementation();ownership();println("PASS real QuoteAiFeature lifecycle: $checks checks");println("Boundary: deterministic preference/Dex scheduler/host/Runtime fixtures; real Feature compiled and executed; no Android/native/network/Gradle")}
''',
}


def main() -> None:
    java, libraries, stdlib = TOOLS["compiler_tools"]()
    before = hashlib.sha256(SOURCE.read_bytes()).hexdigest()
    try:
        with tempfile.TemporaryDirectory(prefix=".quote-feature-", dir=os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent))) as td:
            temp = Path(td)
            output = temp / "out"
            output.mkdir()
            fixtures = []
            for name, text in FIXTURES.items():
                path = temp / name
                path.write_text(text, encoding="utf-8")
                fixtures.append(path)
            args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", str(stdlib), "-d", str(output), str(SOURCE), *map(str, fixtures)]
            argfile = temp / "compile.args"
            argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in args), encoding="utf-8")
            utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
            subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(libraries / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
            subprocess.run([java, *utf8, "-cp", os.pathsep.join([str(output), str(stdlib)]), "t.mma.hooks.items.quoteai.MainKt"], check=True, timeout=45)
    finally:
        after = hashlib.sha256(SOURCE.read_bytes()).hexdigest()
        if after != before:
            raise RuntimeError("Production Feature changed during regression; rerun against frozen sources")
        print(f"PASS production QuoteAiFeature SHA256 unchanged: {after}")


if __name__ == "__main__":
    main()
