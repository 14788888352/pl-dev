"""Compile real QuoteAiFeature against deterministic host/lifecycle fixtures.

No Gradle, Android execution, network or live WeChat.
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
 var enabled=false
 var longPress=false
 var xiaowei=false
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
class FeatureContext {private val context=Context();fun hostContext()=context;fun hostClassLoader():ClassLoader=FeatureContext::class.java.classLoader}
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
  fun installation(id:String,name:String,stage:Stage):Ticket {
   check(stage==Stage.WARMUP && (id=="quote_ai"&&name=="引用问AI" || id=="quote_ai_menu"&&name=="长按问豆包"))
   return Ticket().also{tickets+=it}
  }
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
 const val PREFS_NAME="Hchat_quote_ai_config";const val KEY_ENABLE="enabled"
 const val KEY_LONG_PRESS="quote_ai_long_press"
 const val KEY_XIAOWEI_TAKEOVER="xiaowei_takeover"
 fun isEnabled(context:Context)=HchatStorage.prefs.enabled
 fun longPressEnabled(context:Context)=HchatStorage.prefs.longPress
}
class QuoteAiSettingsProvider
internal interface QuoteAiNativeHandoff
internal object QuoteAiXiaoweiHandoff80 {
 var supported=true;val contexts=mutableListOf<t.mma.hooks.core.FeatureContext>()
 val adapter=object:QuoteAiNativeHandoff{}
 fun create(context:t.mma.hooks.core.FeatureContext):QuoteAiNativeHandoff? {contexts+=context;return if(supported)adapter else null}
}
internal class QuoteAiMenu(context:t.mma.hooks.core.FeatureContext,val enabled:()->Boolean,val click:(String,String)->Unit) {
 var closed=false;var ready=true;var installs=0
 init {created+=this}
 fun install():Boolean {check(!closed);installs++;return ready}
 fun close(){check(!closed);closed=true}
 companion object {val created=mutableListOf<QuoteAiMenu>()}
}
internal class QuoteAiRuntime(context:Context,val nativeHandoff:QuoteAiNativeHandoff?=null) {
 var closed=false;var closes=0;val messages=mutableListOf<String>()
 var cancellations=0;var routingChanges=0;val prompts=mutableListOf<Pair<String,String>>()
 init {created+=this}
 fun onMessage(message:String){check(!closed);messages+=message}
 fun onLongPress(activity:String,message:String){check(!closed);prompts+=activity to message}
 fun cancelLongPress(){check(!closed);cancellations++}
 fun onRoutingChanged(){check(!closed);routingChanges++}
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
private fun reset(){HchatStorage.prefs=MemoryPrefs();QuoteAiRuntime.created.clear();QuoteAiXiaoweiHandoff80.contexts.clear();QuoteAiXiaoweiHandoff80.supported=true;DexInstallScheduler.tickets.clear();WeChatApis.messages.api=WeChatMessageChangeApi();WeChatApis.image.ready=true;WeChatApis.image.attempts=0;WeChatApis.mediaAvailable=true}
private fun lifecycle(){
 reset();val context=FeatureContext();val feature=QuoteAiFeature();val prefs=HchatStorage.prefs
 feature.onFeatureInit(context);expect(feature.providers.single() is QuoteAiSettingsProvider,"one settings provider")
 expect(feature.featureId()=="quote_ai"&&feature.name()=="引用问AI"&&feature.isEnabled(context),"feature registration metadata")
 feature.onFeatureInstall(context);val ticket=DexInstallScheduler.tickets.single();val changes=WeChatApis.messages.api!!
 expect(prefs.listeners.size==1&&QuoteAiRuntime.created.isEmpty()&&ticket.schedules==0,"disabled master registers listener, creates no backend")
 prefs.emit("presets_json")
 expect(QuoteAiRuntime.created.isEmpty()&&ticket.schedules==0,"preset change alone never enables master")
 prefs.enabled=true;prefs.emit(QuoteAiSettings.KEY_ENABLE)
  val model=QuoteAiRuntime.created.single()
  expect(!model.closed&&ticket.schedules==1,"enable creates model owner")
  expect(model.nativeHandoff===QuoteAiXiaoweiHandoff80.adapter&&QuoteAiXiaoweiHandoff80.contexts.single()===context,"Feature wires native UI adapter from the exact installation context")
 expect(ticket.run()&&changes.listeners.size==1&&changes.installCalls==1,"one insert-only subscription installed")
 changes.emit("first");changes.emit("update",false)
 expect(model.messages==listOf("first"),"database updates never trigger backend")
 val count=ticket.schedules;prefs.emit("model");expect(ticket.schedules==count&&QuoteAiRuntime.created.size==1,"unrelated model preference does not recreate owner")
 prefs.emit(QuoteAiSettings.KEY_ENABLE);feature.emit(Events.DexReady());expect(QuoteAiRuntime.created.size==1&&!model.closed,"matching refresh and DexReady retain owner")
  expect(ticket.run()&&changes.listeners.size==1&&changes.installCalls==1,"supplemental install never duplicates message subscription")
  expect(QuoteAiXiaoweiHandoff80.contexts.size==1,"retained Runtime never reconstructs its handoff adapter")
 prefs.enabled=false;prefs.emit(null)
 expect(model.closed&&model.closes==1,"imported disabled state closes the runtime")
 prefs.enabled=true;prefs.emit(null);val imported=QuoteAiRuntime.created.last()
 expect(imported!==model&&!imported.closed&&QuoteAiRuntime.created.size==2,"imported enabled state creates a fresh owner")
 prefs.emit(null);expect(QuoteAiRuntime.created.size==2&&!imported.closed,"same import state does not restart current owner")
 changes.emit("resumed");expect(imported.messages==listOf("resumed")&&model.messages==listOf("first"),"existing subscription dispatches to current owner only")
 prefs.enabled=false;prefs.emit(QuoteAiSettings.KEY_ENABLE)
 expect(imported.closed&&imported.closes==1&&changes.listeners.size==1,"disable cancels current owner while retaining observation source")
 changes.emit("disabled");expect(imported.messages==listOf("resumed"),"disabled master admits no messages")
 prefs.enabled=true;prefs.emit(QuoteAiSettings.KEY_ENABLE);val enabled=QuoteAiRuntime.created.last()
 expect(enabled!==imported&&!enabled.closed&&ticket.run()&&changes.listeners.size==1,"master restart creates fresh owner with one subscription")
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
 retiredPreference.onSharedPreferenceChanged(prefs,QuoteAiSettings.KEY_ENABLE)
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
private fun longPress(){
 reset();val prefs=HchatStorage.prefs;val feature=QuoteAiFeature();prefs.longPress=true
 feature.onFeatureInstall(FeatureContext());val base=DexInstallScheduler.tickets.single();val db=WeChatApis.messages.api!!
 expect(QuoteAiMenu.created.isEmpty()&&base.schedules==0,"master off suppresses even a restored child switch")
 prefs.enabled=true;prefs.emit(QuoteAiSettings.KEY_ENABLE)
 val owner=QuoteAiRuntime.created.single();val menu=QuoteAiMenu.created.single();val ticket=DexInstallScheduler.tickets.last()
 expect(base!==ticket&&menu.enabled(),"two independent scheduler keys")
 db.isAvailable=false;WeChatApis.image.ready=false
 expect(!base.run()&&ticket.run(),"pending insert and image locators never block manual questions")
 menu.click("chat","historical");expect(owner.prompts==listOf("chat" to "historical")&&owner.messages.isEmpty(),"menu submits to same runtime, never inserts")
 db.isAvailable=true;WeChatApis.image.ready=true;feature.emit(Events.DexReady());prefs.emit(null)
 expect(base.run()&&db.listeners.size==1&&QuoteAiMenu.created.size==1,"DexReady and import retain menu and DB owner")
 prefs.longPress=false;expect(!menu.enabled(),"preference disables click even before refresh")
 prefs.emit(QuoteAiSettings.KEY_LONG_PRESS)
 expect(ticket.closed&&menu.closed&&!owner.closed&&owner.cancellations==1,"child off removes only its menu and drafts")
 db.emit("keyword");expect(owner.messages==listOf("keyword"),"ordinary quotes continue when menu off")
 prefs.longPress=true;prefs.emit(null);val next=QuoteAiMenu.created.last();val second=DexInstallScheduler.tickets.last()
 expect(next!==menu&&second!==ticket&&next.enabled()&&!menu.enabled(),"re-enable uses a fresh menu binding")
 val installs=menu.installs;menu.click("stale","previous");expect(ticket.installer!!()&&menu.installs==installs&&owner.prompts.size==1,"retired callbacks cannot restart")
 next.ready=false;expect(!second.run()&&db.listeners.size==1,"menu installation failure does not tear down quote listener")
 next.ready=true;feature.emit(Events.DexReady());expect(second.run()&&QuoteAiRuntime.created.single()===owner,"retry reuses original runtime")
 prefs.enabled=false;prefs.emit(QuoteAiSettings.KEY_ENABLE);next.click("late","old")
 expect(next.closed&&second.closed&&owner.closed&&owner.cancellations==2&&owner.prompts.size==1,"master off closes both paths")
 prefs.enabled=true;prefs.emit(null);val revived=QuoteAiMenu.created.last();val replacement=QuoteAiRuntime.created.last()
 expect(DexInstallScheduler.tickets.last().run()&&revived.enabled()&&replacement!==owner,"master restore respects retained child flag")
 revived.click("page","selected");feature.dispose();revived.click("late","retired")
 expect(revived.closed&&replacement.closed&&replacement.prompts==listOf("page" to "selected")&&DexInstallScheduler.tickets.all{it.closed},"dispose retires both installations")
}
private fun takeoverRouting(){
 reset();val prefs=HchatStorage.prefs;prefs.enabled=true;prefs.longPress=true
 val feature=QuoteAiFeature();feature.onFeatureInstall(FeatureContext())
 val owner=QuoteAiRuntime.created.single();val menu=QuoteAiMenu.created.last()
 val tickets=DexInstallScheduler.tickets.toList();tickets.forEach{it.run()}
 val schedules=tickets.map{it.schedules};val changes=WeChatApis.messages.api!!
 prefs.xiaowei=true;prefs.emit(QuoteAiSettings.KEY_XIAOWEI_TAKEOVER)
 expect(owner.routingChanges==1&&!owner.closed&&owner.cancellations==0,"takeover transition invalidates automatic route without cancelling manual owner")
 expect(menu.enabled()&&!menu.closed&&DexInstallScheduler.tickets==tickets&&tickets.map{it.schedules}==schedules,"takeover neither removes nor reinstalls independent long-press menu")
 menu.click("page","selected");changes.emit("native quote")
 expect(owner.prompts==listOf("page" to "selected")&&owner.messages==listOf("native quote"),"both paths continue through same runtime after takeover")
 prefs.xiaowei=false;prefs.emit(QuoteAiSettings.KEY_XIAOWEI_TAKEOVER);prefs.xiaowei=true;prefs.emit(QuoteAiSettings.KEY_XIAOWEI_TAKEOVER)
 expect(owner.routingChanges==3&&QuoteAiRuntime.created.single()===owner&&owner.cancellations==0,"every ABA preference event advances route on retained runtime")
 val before=owner.routingChanges;prefs.emit("model")
 expect(owner.routingChanges==before,"model preference never invalidates routing epoch")
 prefs.emit(null);expect(owner.routingChanges==before+1&&QuoteAiRuntime.created.single()===owner,"configuration import invalidates old automatic route without replacing runtime")
 val retired=prefs.listeners.single();feature.dispose();val routed=owner.routingChanges
 retired.onSharedPreferenceChanged(prefs,QuoteAiSettings.KEY_XIAOWEI_TAKEOVER)
  expect(owner.closed&&owner.routingChanges==routed,"retired takeover callback never touches closed owner")
}
private fun unsupportedHandoff(){
 reset();QuoteAiXiaoweiHandoff80.supported=false;HchatStorage.prefs.enabled=true
 val feature=QuoteAiFeature();val context=FeatureContext();feature.onFeatureInstall(context)
 expect(QuoteAiRuntime.created.single().nativeHandoff==null&&QuoteAiXiaoweiHandoff80.contexts.single()===context,"unsupported adapter stays null without replacing the existing Runtime path")
 feature.dispose();expect(QuoteAiRuntime.created.single().closed,"null-adapter Runtime retains normal lifecycle cleanup")
}
fun main(){lifecycle();supplementation();ownership();longPress();takeoverRouting();unsupportedHandoff();println("PASS real QuoteAiFeature lifecycle: $checks checks");println("Boundary: deterministic preference/Dex scheduler/host/Runtime fixtures; real Feature compiled and executed; no Android/native/network/Gradle")}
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
