"""Execute the unchanged mention settings UI and real HiddenAtSettings API on JVM doubles.

The settings-page function and HiddenAtSettings object are copied verbatim, hashed,
and exercised with controlled Compose slots/SharedPreferences. A second invocation
compiles the complete page against cached Android/Compose/Miuix and the real Compose
compiler, using explicit project-only collaborators. No Gradle/network/device sends.
"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

import check_voice_panel_ui_sdk as sdk
import check_mention_selection_sdk as mention_sdk
import test_mention_selection_ui_memory as ui_memory

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main/java/t/mma"
PAGE = MAIN / "ui/miuix/MentionExtensionMiuixPage.kt"
HIDDEN = MAIN / "hooks/items/hiddenat/HiddenAtFeature.kt"
PROVIDER = MAIN / "hooks/items/mentionextension/MentionExtensionSettingsProvider.kt"
SEARCH = MAIN / "ui/miuix/MiuixSettingsPagePart02.kt"
REGISTRY = MAIN / "ui/FeatureToggleRegistry.kt"
HIGHLIGHT_FEATURE = MAIN / "hooks/items/mentionhighlight/MentionHighlightFeature.kt"

PROJECT = {
    "Storage.kt": '''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
object HchatStorage {
 fun preferences(context:Context,name:String):SharedPreferences = STORAGE_BODY
}
''',
    "Highlight.kt": '''package t.mma.hooks.items.mentionhighlight
object MentionHighlightSettings {
 const val PREFS_NAME="highlight";const val KEY_COLOR="color";const val DEFAULT_COLOR="#ffffff";const val KEY_ENABLE="enable"
 const val KEY_CAPSULE_COLOR="capsule";const val DEFAULT_CAPSULE_COLOR="#22FF0000"
 fun cleanCapsuleColor(value:String?)=value.orEmpty()
 fun capsuleOpacityPercent(value:String?)=13
 fun withCapsuleOpacity(value:String?,percent:Int)=value.orEmpty()
 fun preferences(c:android.content.Context)=t.mma.preferences.HchatStorage.preferences(c,PREFS_NAME)
 fun cleanColorSpec(value:String)=value
}
''',
    "MentionAll.kt": '''package t.mma.hooks.items.mentionall
object MentionAllSettings {
 const val ENABLE="enable";const val COMMAND="command";const val DEFAULT_COMMAND="#aa"
 fun preferences(c:android.content.Context)=t.mma.preferences.HchatStorage.preferences(c,"all")
}
object MentionAllCommand {const val MAX_COMMAND_LENGTH=128;fun normalize(value:String)=value}
''',
    "Emoji.kt": '''package t.mma.hooks.items.emojiat
object EmojiAtSettings {const val ENABLE="enable";fun preferences(c:android.content.Context)=t.mma.preferences.HchatStorage.preferences(c,"emoji")}
''',
    "Extensions.kt": '''package t.mma.hooks.items.mentionextension
object AvatarMentionSettings {
 const val BACKGROUND_COLOR="background";const val DEFAULT_BACKGROUND_COLOR="#22000000"
 const val ENABLE="enable";const val POSITION="position";const val ABOVE="above";const val BELOW="below";const val COLOR="color";const val DEFAULT_COLOR="#ffffff"
 fun preferences(c:android.content.Context)=t.mma.preferences.HchatStorage.preferences(c,"avatar")
 fun position(value:String?)=if(value==BELOW)BELOW else ABOVE
}
object MentionNoticeSettings {
 const val PREFS="notice";const val ENABLE="enable";const val COLOR="color";const val DEFAULT_COLOR="#ffffff"
 fun enabled(c:android.content.Context)=t.mma.preferences.HchatStorage.preferences(c,PREFS).getBoolean(ENABLE,false)
}
''',
    "Gradient.kt": '''package t.mma.hooks.items.antirecall
object DynamicRecallGradient {fun parts(value:String)=value.split(',')}
''',
    "Provider.kt": '''package t.mma.ui
interface FeatureSettingsProvider {fun title():String}
''',
}

CONTROLLED = {
    "Layout.kt": '''package androidx.compose.foundation.layout
fun Column(modifier:t.mma.ui.miuix.Modifier,content:()->Unit){content()}
''',
    "Android.kt": '''package android.content
class Context
interface SharedPreferences {
 fun getBoolean(key:String,default:Boolean):Boolean
 fun getString(key:String,default:String?):String?
 fun edit():Editor
 fun registerOnSharedPreferenceChangeListener(listener:OnSharedPreferenceChangeListener)
 fun unregisterOnSharedPreferenceChangeListener(listener:OnSharedPreferenceChangeListener)
 fun interface OnSharedPreferenceChangeListener {fun onSharedPreferenceChanged(prefs:SharedPreferences,key:String?)}
 interface Editor {fun putBoolean(key:String,value:Boolean):Editor;fun putString(key:String,value:String?):Editor;fun remove(key:String):Editor;fun apply()}
}
''',
    "Prefs.kt": '''package t.mma.preferences
import android.content.*
object Stores {
 private val all=java.util.IdentityHashMap<Context,MutableMap<String,Prefs>>()
 @Synchronized fun prefs(c:Context,name:String)=all.getOrPut(c){mutableMapOf()}.getOrPut(name){Prefs()}
 @Synchronized fun immediate(c:Context,name:String)=ImmediatePrefs().also{all.getOrPut(c){mutableMapOf()}[name]=it}
}
open class Prefs:SharedPreferences {
 val values=mutableMapOf<String,Any?>();val listeners=mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
 val edits=mutableListOf<Map<String,Any?>>()
 var registrations=0;var removals=0;var notify=true;var reads=0
 open override fun getBoolean(key:String,default:Boolean):Boolean {reads++;return values[key] as? Boolean?:default}
 override fun getString(key:String,default:String?):String?=values[key] as? String?:default
 override fun registerOnSharedPreferenceChangeListener(listener:SharedPreferences.OnSharedPreferenceChangeListener){registrations++;listeners+=listener}
 override fun unregisterOnSharedPreferenceChangeListener(listener:SharedPreferences.OnSharedPreferenceChangeListener){removals++;check(listeners.remove(listener))}
 fun emit(key:String?){listeners.toList().forEach{it.onSharedPreferenceChanged(this,key)}}
 open override fun edit():SharedPreferences.Editor=object:SharedPreferences.Editor {
  val pending=linkedMapOf<String,Any?>()
  override fun putBoolean(key:String,value:Boolean):SharedPreferences.Editor {pending[key]=value;return this}
  override fun putString(key:String,value:String?):SharedPreferences.Editor {pending[key]=value;return this}
  override fun remove(key:String):SharedPreferences.Editor {pending[key]=null;return this}
  override fun apply(){edits+=pending.toMap();for((key,value)in pending)if(value==null)values.remove(key)else values[key]=value;if(notify)pending.keys.forEach(::emit)}
 }
}
/** FastKV-style contract: edit returns this; put writes now; apply never batches writes. */
class ImmediatePrefs:Prefs(),SharedPreferences.Editor {
 data class Step(val key:String,val original:Boolean,val text:Boolean,val locked:Boolean)
 val steps=mutableListOf<Step>();val delayed=mutableListOf<String>()
 var enforceWrites=false;var enforceReads=false;var applies=0;var editCalls=0;var lockedReads=0
 override fun edit():SharedPreferences.Editor {editCalls++;if(enforceWrites)check(Thread.holdsLock(this)){"setEnabled must lock the shared prefs instance before edit"};return this}
 override fun getBoolean(key:String,default:Boolean):Boolean {
  if(enforceReads){check(Thread.holdsLock(this)){"mode must hold the shared prefs monitor across both reads"};lockedReads++}
  return super.getBoolean(key,default)
 }
 private fun record(key:String){steps+=Step(key,values["enable"]==true,values["text_enable"]==true,Thread.holdsLock(this));if(notify)delayed+=key}
 override fun putBoolean(key:String,value:Boolean):SharedPreferences.Editor {
  if(enforceWrites)check(Thread.holdsLock(this)){"every immediate put must share the mode reader monitor"}
  values[key]=value;record(key);Thread.yield();return this
 }
 override fun putString(key:String,value:String?):SharedPreferences.Editor {values[key]=value;if(notify)delayed+=key;return this}
 override fun remove(key:String):SharedPreferences.Editor {values.remove(key);if(notify)delayed+=key;return this}
 override fun apply(){if(enforceWrites)check(Thread.holdsLock(this)){"apply must complete inside the mode write monitor"};applies++}
 fun flush(){val keys=synchronized(this){delayed.toList().also{delayed.clear()}};keys.forEach(::emit)}
}
''',
    "Toast.kt": '''package android.widget
class Toast {fun show(){};companion object {const val LENGTH_SHORT=0;fun makeText(c:android.content.Context,text:String,duration:Int)=Toast()}}
''',
    "Compose.kt": '''package t.mma.ui.miuix
import kotlin.reflect.KProperty
@Target(AnnotationTarget.FUNCTION,AnnotationTarget.TYPE) annotation class Composable
class State<T>(val owner:Composition,var value:T)
operator fun <T> State<T>.getValue(o:Any?,p:KProperty<*>)=value
operator fun <T> State<T>.setValue(o:Any?,p:KProperty<*>,v:T){value=v;owner.writes++}
fun <T> mutableStateOf(value:T)=State(Current.composition,value)
data class Slot(val keys:List<Any?>,val value:Any?)
@Suppress("UNCHECKED_CAST") fun <T> remember(vararg keys:Any?,block:()->T):T {
 val c=Current.composition;val i=c.cursor++;val k=keys.toList()
 if(i==c.slots.size)c.slots+=Slot(k,block())else if(c.slots[i].keys!=k)c.slots[i]=Slot(k,block())
 return c.slots[i].value as T
}
class EffectScope {var cleanup:()->Unit={};fun onDispose(block:()->Unit){cleanup=block}}
fun DisposableEffect(vararg keys:Any?,block:EffectScope.()->Unit){remember(*keys){EffectScope().also{it.block();Current.composition.effects+=it}}}
object Current {lateinit var composition:Composition}
data class Switch(val checked:Boolean,val title:String,val summary:String,val change:(Boolean)->Unit)
class Composition {
 val slots=mutableListOf<Slot>();val effects=mutableListOf<EffectScope>();val switches=mutableListOf<Switch>()
 var cursor=0;var writes=0
 fun draw(context:android.content.Context){Current.composition=this;cursor=0;switches.clear();MentionExtensionMiuixPage(context,object:t.mma.ui.FeatureSettingsProvider {override fun title()="艾特扩展"},{})}
 fun dispose(){effects.toList().forEach{it.cleanup()};effects.clear()}
 fun row(title:String)=switches.single{it.title==title}
}
interface Modifier {companion object:Modifier}
fun Modifier.fillMaxSize()=this
fun Modifier.fillMaxWidth()=this
fun Modifier.padding(horizontal:Dp,vertical:Dp)=this
val Int.sp get()=this
object MiuixTheme {object colorScheme {const val onSurface=0}}
fun Text(text:String,color:Int,fontSize:Int){}
fun Slider(value:Float,onValueChange:(Float)->Unit,valueRange:ClosedFloatingPointRange<Float>,modifier:Modifier){}
fun Modifier.nestedScroll(connection:Any)=this
class Dp(val value:Int){operator fun plus(other:Dp)=Dp(value+other.value)}
val Int.dp get()=Dp(this)
class PaddingValues(val top:Dp=0.dp,val bottom:Dp=0.dp){fun calculateTopPadding()=top;fun calculateBottomPadding()=bottom}
object Arrangement {fun spacedBy(value:Dp)=Any()}
fun rememberLazyListState()=Any()
class LazyScope {fun item(content:()->Unit){content()}}
fun LazyColumn(modifier:Modifier,state:Any,verticalArrangement:Any,contentPadding:PaddingValues,content:LazyScope.()->Unit){LazyScope().content()}
class MiuixScrollBehavior {val nestedScrollConnection=Any()}
fun PageScaffold(title:String,largeTitle:String,scrollBehavior:MiuixScrollBehavior,bottomBar:()->Unit,content:(PaddingValues)->Unit){content(PaddingValues())}
fun BottomActionBar(primaryText:String,onPrimaryClick:()->Unit,secondaryText:String,onSecondaryClick:()->Unit){}
fun SettingsCard(content:()->Unit){content()}
fun SwitchRow(checked:Boolean,title:String,summary:String,onCheckedChanged:(Boolean)->Unit){Current.composition.switches+=Switch(checked,title,summary,onCheckedChanged)}
fun InputRow(title:String,summary:String,value:String,onValueChange:(String)->Unit){}
fun ColorPickerRow(title:String,summary:String,value:String,threeColorGradient:Boolean=false,showSummary:Boolean=true,allowGradient:Boolean=true,onReset:()->Unit,onValueChange:(String)->Unit){}
data class PopupChoice(val title:String,val value:String)
fun PopupChoiceRow(title:String,summary:String,choices:List<PopupChoice>,selected:String,onValueChanged:(String)->Unit){}
fun InsetDivider(){}
''',
    "Tests.kt": '''package t.mma.ui.miuix
import android.content.Context
import t.mma.hooks.items.hiddenat.HiddenAtSettings as Hidden
import t.mma.preferences.Stores
private val assertions=java.util.concurrent.atomic.AtomicInteger()
private fun expect(value:Boolean,label:String){assertions.incrementAndGet();check(value){label}}
fun main(){
 val context=Context();val prefs=Stores.prefs(context,Hidden.PREFS);val page=Composition();page.draw(context)
 expect(prefs.registrations==1&&prefs.listeners.size==1,"register one listener")
 expect(page.switches.map{it.title}.windowed(2).any{it==listOf("隐藏艾特","文本隐藏艾特")},"adjacent settings entries")
 expect(page.row("隐藏艾特").summary.contains("互斥")&&page.row("文本隐藏艾特").summary.contains("互斥"),"both summaries explain exclusion")
 expect(!page.row("隐藏艾特").checked&&!page.row("文本隐藏艾特").checked,"initial off")
 // Suppressed notifications prove each UI callback independently refreshes BOTH state holders.
 prefs.notify=false;page.row("文本隐藏艾特").change(true);page.draw(context)
 expect(prefs.edits.last()==mapOf(Hidden.TEXT_ENABLE to true,Hidden.ENABLE to false),"text enable is one atomic two-key edit")
 expect(!page.row("隐藏艾特").checked&&page.row("文本隐藏艾特").checked,"text enable refreshes both states without listener")
 page.row("隐藏艾特").change(true);page.draw(context)
 expect(prefs.edits.last()==mapOf(Hidden.ENABLE to true,Hidden.TEXT_ENABLE to false),"old enable is one atomic two-key edit")
 expect(page.row("隐藏艾特").checked&&!page.row("文本隐藏艾特").checked,"old enable refreshes both states")
 page.row("隐藏艾特").change(false);page.draw(context)
 expect(!page.row("隐藏艾特").checked&&!page.row("文本隐藏艾特").checked,"disable old leaves both off")
 page.row("文本隐藏艾特").change(true);page.draw(context);page.row("文本隐藏艾特").change(false);page.draw(context)
 expect(!page.row("隐藏艾特").checked&&!page.row("文本隐藏艾特").checked,"disable text leaves both off")
 expect(prefs.registrations==1,"recomposition does not duplicate listener")
 // External writes and backup/clear notifications update both states, including old dual-enabled backups.
 prefs.notify=true;prefs.edit().putBoolean(Hidden.TEXT_ENABLE,true).putBoolean(Hidden.ENABLE,false).apply();page.draw(context)
 expect(!page.row("隐藏艾特").checked&&page.row("文本隐藏艾特").checked,"external text write reflected")
 prefs.edit().putBoolean(Hidden.ENABLE,true).putBoolean(Hidden.TEXT_ENABLE,true).apply();page.draw(context)
 expect(page.row("隐藏艾特").checked&&!page.row("文本隐藏艾特").checked,"old hidden mode wins conflicting backup")
 prefs.values.clear();prefs.emit(null);page.draw(context)
 expect(!page.row("隐藏艾特").checked&&!page.row("文本隐藏艾特").checked,"clear notification reflected")
 val reads=prefs.reads;prefs.emit("unrelated");expect(prefs.reads==reads,"unrelated prefs ignored")
 val late=prefs.listeners.single();page.dispose();expect(prefs.listeners.isEmpty()&&prefs.removals==1,"dispose unregisters listener")
 val writes=page.writes;late.onSharedPreferenceChanged(prefs,Hidden.TEXT_ENABLE)
 expect(page.writes==writes&&prefs.reads==reads,"retained callback is inert after disposal")
 val reopened=Composition();prefs.values[Hidden.ENABLE]=true;prefs.values[Hidden.TEXT_ENABLE]=true;reopened.draw(context)
 expect(reopened.row("隐藏艾特").checked&&!reopened.row("文本隐藏艾特").checked,"initial conflicting backup also prefers old hidden mode")
 expect(prefs.registrations==2&&prefs.listeners.size==1,"reopen owns a fresh listener")
 reopened.dispose();expect(prefs.listeners.isEmpty()&&prefs.removals==2,"reopen listener cleaned")
 // Preserve independent configuration stores, including switches, colors and hidden-store extras.
 fun seedOtherSettings(c:Context){
  for((name,color)in listOf("all" to "#123456","emoji" to "#234567","highlight" to "#345678,#456789","notice" to "#56789a","avatar" to "#6789ab")){
   val other=Stores.prefs(c,name);other.values["enable"]=true;other.values["color"]=color
   other.values["command"]="#configured";other.values["position"]="below";other.values["custom_extra"]="keep-$name"
  }
  val hidden=Stores.prefs(c,Hidden.PREFS);hidden.values["custom_color"]="#abcdef";hidden.values["backup_marker"]="keep-hidden"
 }
 fun independentSnapshot(c:Context)=listOf("all","emoji","highlight","notice","avatar").associateWith{Stores.prefs(c,it).values.toMap()}
 fun sameIndependent(c:Context,expected:Map<String,Map<String,Any?>>){
  for((name,values)in expected)expect(Stores.prefs(c,name).values==values,"$name switch/color/extra settings preserved")
  val hidden=Stores.prefs(c,Hidden.PREFS)
  expect(hidden.values["custom_color"]=="#abcdef"&&hidden.values["backup_marker"]=="keep-hidden","other hidden-store keys preserved")
 }
 seedOtherSettings(context);val transactionOthers=independentSnapshot(context)
 for(text in listOf(true,false))for(enabled in listOf(true,false)){
  Hidden.setEnabled(context,text,enabled);sameIndependent(context,transactionOthers)
 }
 // edit()===this and each put takes effect immediately, as in the real FastKV adapter.
 val immediateContext=Context();val fast=Stores.immediate(immediateContext,Hidden.PREFS)
 seedOtherSettings(immediateContext);val fastOthers=independentSnapshot(immediateContext)
 expect(fast.edit()===fast,"FastKV edit returns the shared preference/editor instance")
 fast.values[Hidden.ENABLE]=true;fast.values[Hidden.TEXT_ENABLE]=false;fast.enforceWrites=true
 val immediatePage=Composition();immediatePage.draw(immediateContext)
 expect(immediatePage.row("隐藏艾特").checked&&!immediatePage.row("文本隐藏艾特").checked,"FastKV initial original mode")
 val writesBefore=immediatePage.writes
 immediatePage.row("文本隐藏艾特").change(true);immediatePage.draw(immediateContext)
 expect(fast.steps.takeLast(2).map{it.key}==listOf(Hidden.ENABLE,Hidden.TEXT_ENABLE),"FastKV text switch clears original BEFORE enabling text")
 expect(fast.delayed.size==2&&immediatePage.writes==writesBefore+2,"FastKV listeners remain delayed while callback refreshes both states")
 expect(!immediatePage.row("隐藏艾特").checked&&immediatePage.row("文本隐藏艾特").checked,"FastKV text state refreshes before listener dispatch")
 fast.flush();immediatePage.draw(immediateContext)
 expect(fast.delayed.isEmpty()&&immediatePage.row("文本隐藏艾特").checked,"delayed FastKV callbacks see final text mode")
 sameIndependent(immediateContext,fastOthers)
 immediatePage.row("隐藏艾特").change(true);immediatePage.draw(immediateContext)
 expect(fast.steps.takeLast(2).map{it.key}==listOf(Hidden.TEXT_ENABLE,Hidden.ENABLE),"FastKV original switch clears text BEFORE enabling original")
 expect(immediatePage.row("隐藏艾特").checked&&!immediatePage.row("文本隐藏艾特").checked,"FastKV original callback refreshes both states")
 fast.flush();immediatePage.draw(immediateContext);sameIndependent(immediateContext,fastOthers)
 Hidden.setEnabled(immediateContext,true,false);fast.flush();immediatePage.draw(immediateContext)
 expect(immediatePage.row("隐藏艾特").checked&&!immediatePage.row("文本隐藏艾特").checked,"disabling inactive text preserves original mode")
 immediatePage.row("隐藏艾特").change(false);immediatePage.draw(immediateContext)
 expect(!immediatePage.row("隐藏艾特").checked&&!immediatePage.row("文本隐藏艾特").checked,"FastKV disable original leaves both off")
 immediatePage.row("文本隐藏艾特").change(true);immediatePage.draw(immediateContext)
 immediatePage.row("文本隐藏艾特").change(false);immediatePage.draw(immediateContext)
 expect(!immediatePage.row("隐藏艾特").checked&&!immediatePage.row("文本隐藏艾特").checked,"FastKV disable text leaves both off")
 fast.flush();sameIndependent(immediateContext,fastOthers)
 for(step in fast.steps){
  expect(!(step.original&&step.text),"each immediate put has at most one enabled mode: ${step.key}")
  expect(step.locked,"every immediate put holds the exact shared prefs monitor")
 }
 expect(fast.applies==6,"FastKV apply observes six mode changes without transaction semantics")
 immediatePage.dispose();expect(fast.listeners.isEmpty()&&fast.removals==1,"FastKV listener disposed before worker stress")
 // Force both mode reads to assert the same monitor used by every writer, then stress interleaving.
 fast.enforceReads=true;fast.steps.clear();fast.delayed.clear();fast.notify=false
 val start=java.util.concurrent.CountDownLatch(1)
 val pool=java.util.concurrent.Executors.newFixedThreadPool(5)
 val tasks=mutableListOf<java.util.concurrent.Future<*>>()
 try {
  repeat(3){writer->tasks+=pool.submit{
   start.await()
   repeat(200){iteration->
    Hidden.setEnabled(immediateContext,(iteration+writer)%2==0,true)
    val mode=Hidden.mode(fast);expect(mode==1||mode==57,"concurrent writer sees one stable enabled mode")
   }
  }}
  repeat(2){tasks+=pool.submit{
   start.await()
   repeat(400){
    val mode=Hidden.mode(fast);expect(mode==0||mode==1||mode==57,"concurrent mode reads execute under their own monitor")
    synchronized(fast){
     val original=fast.values[Hidden.ENABLE]==true;val text=fast.values[Hidden.TEXT_ENABLE]==true
     expect(!(original&&text),"reader observes mutually exclusive preferences")
     val expected=if(original)57 else if(text)1 else 0
     expect(Hidden.mode(fast)==expected,"mode result matches one coherent preference snapshot")
    }
   }
  }}
  start.countDown();tasks.forEach{it.get(20,java.util.concurrent.TimeUnit.SECONDS)}
 } finally {start.countDown();pool.shutdownNow()}
 expect(fast.steps.size==1200,"three writers complete all 600 two-put mode changes")
 for(step in fast.steps){expect(step.locked&&!(step.original&&step.text),"concurrent immediate intermediate state remains locked and exclusive")}
 expect(fast.lockedReads>=2200,"mode takes synchronized reads under concurrent access")
 fast.enforceReads=false;sameIndependent(immediateContext,fastOthers)
 // Execute the actual registration enabledCheck lambda copied verbatim from MentionHighlightFeature.
 val aggregateContext=Context();val aggregateHost=NativeFeatureContext(aggregateContext)
 expect(!nativeEnabled(aggregateHost),"real registration closure initially disabled")
 Hidden.setEnabled(aggregateContext,true,true)
 expect(nativeEnabled(aggregateHost),"text-only mode enables real registration closure")
 Hidden.setEnabled(aggregateContext,true,false)
 expect(!nativeEnabled(aggregateHost),"disabling text-only mode disables real registration closure")
 Hidden.setEnabled(aggregateContext,false,true)
 expect(nativeEnabled(aggregateHost),"original hidden mode still enables registration")
 Hidden.setEnabled(aggregateContext,false,false)
 for(name in listOf("emoji","highlight","notice")){
  Stores.prefs(aggregateContext,name).edit().putBoolean("enable",true).apply()
  expect(nativeEnabled(aggregateHost),"$name independently retains aggregate registration")
  Stores.prefs(aggregateContext,name).edit().putBoolean("enable",false).apply()
  expect(!nativeEnabled(aggregateHost),"$name can return aggregate registration to disabled")
 }
 println("PASS unchanged mention settings UI + real HiddenAtSettings: ${assertions.get()} assertions; Android transactions, FastKV immediate puts/delayed listeners, per-put exclusion, monitor ownership, 3-writer/2-reader concurrency, independent settings isolation, native registration closure, dual-state refresh, external prefs, backup precedence, lifecycle")
}
''',
}

SDK_IMPORTS = '''package t.mma.ui.miuix
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.*
import t.mma.ui.FeatureSettingsProvider
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.blur.Backdrop
'''


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def run(command: list[str], report: Path, label: str, timeout: int = 120) -> str:
    result = subprocess.run(command, cwd=ROOT, capture_output=True, encoding="utf-8", errors="replace", timeout=timeout)
    (report / (label + ".log")).write_text(result.stdout + result.stderr, encoding="utf-8")
    print(result.stdout + result.stderr, end="", flush=True)
    result.check_returncode()
    return result.stdout + result.stderr


def main() -> None:
    sources = (PAGE, HIDDEN, PROVIDER, SEARCH, REGISTRY, HIGHLIGHT_FEATURE)
    before = {str(file.relative_to(ROOT)): file.read_bytes() for file in sources}
    page = sdk.production_composable(PAGE, "MentionExtensionMiuixPage")[0]
    hidden_text = HIDDEN.read_text(encoding="utf-8")
    start = hidden_text.index("object HiddenAtSettings {")
    end = ui_memory.balanced(hidden_text, hidden_text.index("{", start), "{", "}")
    hidden = hidden_text[start:end]
    highlight_source = HIGHLIGHT_FEATURE.read_text(encoding="utf-8")
    init_start = highlight_source.index("override fun onFeatureInit(")
    check_start = highlight_source.index("enabledCheck = {", init_start)
    closure_start = highlight_source.index("{", check_start)
    closure_end = ui_memory.balanced(highlight_source, closure_start, "{", "}")
    registration_closure = highlight_source[closure_start:closure_end]
    assert "HiddenAtSettings.textEnabled(" in registration_closure, "Native registration closure must include text-only mode"
    report = ROOT / "build/reports/text-hidden-at-ui"
    controlled = report / "controlled"
    controlled.mkdir(parents=True, exist_ok=True)
    for name, content in CONTROLLED.items():
        (controlled / name).write_text(content, encoding="utf-8")
    for name, content in PROJECT.items():
        (controlled / name).write_text(content.replace("STORAGE_BODY", "Stores.prefs(context,name)"), encoding="utf-8")
    hidden_source = "package t.mma.hooks.items.hiddenat\nimport android.content.*\nimport t.mma.preferences.HchatStorage\n" + hidden + "\n"
    (controlled / "HiddenSettings.kt").write_text(hidden_source, encoding="utf-8")
    (controlled / "NativeRegistration.kt").write_text(
        "package t.mma.ui.miuix\nimport t.mma.hooks.items.mentionhighlight.MentionHighlightSettings\n"
        "class NativeFeatureContext(private val host:android.content.Context){fun hostContext()=host}\n"
        "fun nativeEnabled(context:NativeFeatureContext):Boolean = (" + registration_closure + ")()\n",
        encoding="utf-8")
    imports = '''package t.mma.ui.miuix
import kotlin.math.roundToInt
import android.content.*
import android.widget.Toast
import t.mma.hooks.items.mentionhighlight.MentionHighlightSettings
import t.mma.hooks.items.mentionall.MentionAllSettings
import t.mma.hooks.items.mentionall.MentionAllCommand
import t.mma.hooks.items.mentionextension.AvatarMentionSettings
import t.mma.hooks.items.hiddenat.HiddenAtSettings
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
'''
    (controlled / PAGE.name).write_text(imports + page + "\n", encoding="utf-8")
    toolchain = (Path(os.environ["HCHAT_TOOLCHAIN"]).resolve()
                 if os.environ.get("HCHAT_TOOLCHAIN") else sdk.discover_toolchain())
    java = toolchain / "jdk-21.0.13+9/bin" / ("java.exe" if os.name == "nt" else "java")
    lib = Path(os.environ["KOTLIN_LIB_DIR"]) if os.environ.get("KOTLIN_LIB_DIR") else toolchain / "folded-kotlin"
    stdlib = next(lib.glob("kotlin-stdlib-[0-9]*.jar"))
    jar = report / "settings-callbacks.jar"
    commands = {
        "controlled-compile": [str(java), "-Dfile.encoding=UTF-8", "-cp", str(lib / "*"),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-nowarn",
            "-classpath", str(stdlib), "-d", str(jar), *map(str, controlled.glob("*.kt"))],
        "controlled-execute": [str(java), "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join((str(jar), str(stdlib))),
            "t.mma.ui.miuix.TestsKt"],
    }
    controlled_output = ""
    for label, command in commands.items():
        output = run(command, report, label)
        if label == "controlled-execute":
            controlled_output = output
    assertion_match = re.search(r"real HiddenAtSettings: (\d+) assertions", controlled_output)
    assert assertion_match, "Missing actual controlled assertion count"
    controlled_assertions = int(assertion_match.group(1))
    assert controlled_assertions >= 4200, "FastKV and concurrency assertion coverage did not execute"
    # Compile full page unchanged against real Android/Compose/Miuix + plugin.
    real = report / "sdk"
    real.mkdir(exist_ok=True)
    real_java, compiler_lib, version, plugin, classpath = mention_sdk.dependencies(toolchain, real)
    production = real / "production"
    production.mkdir(exist_ok=True)
    (production / PAGE.name).write_bytes(before[str(PAGE.relative_to(ROOT))])
    (production / "HiddenSettings.kt").write_text(hidden_source, encoding="utf-8")
    for name, content in PROJECT.items():
        (production / name).write_text(content.replace("STORAGE_BODY", "TODO()"), encoding="utf-8")
    specifications = [
        ("MiuixSettingsPagePart20.kt", "PageScaffold"),
        ("MiuixSettingsPagePart20.kt", "SettingsCard"),
        ("MiuixSettingsPagePart20.kt", "SwitchRow"),
        ("MiuixSettingsPagePart20.kt", "InputRow"),
        ("MiuixSettingsPagePart20.kt", "PopupChoiceRow"),
        ("MiuixSettingsPagePart20.kt", "ColorPickerRow"),
        ("MiuixSettingsPagePart21.kt", "BottomActionBar"),
        ("MiuixSettingsPagePart22.kt", "InsetDivider"),
    ]
    declarations = []
    for filename, name in specifications:
        declaration, _ = sdk.production_composable(MAIN / "ui/miuix" / filename, name, 1 if name == "SwitchRow" else 0)
        body = re.search(r"\)\s*\{", declaration)
        declarations.append(declaration[:body.end() - 1].rstrip() + " { }\n")
    # The data class belongs to the shared project UI, so copy its exact declaration.
    common = (MAIN / "ui/miuix/MiuixSettingsPagePart22.kt").read_text(encoding="utf-8")
    popup = re.search(r"^internal data class PopupChoice<T>\(", common, re.M)
    if popup is None:
        raise ValueError("Missing PopupChoice declaration")
    popup_end = ui_memory.balanced(common, common.index("(", popup.start()), "(", ")")
    popup_declaration = common[popup.start():popup_end]
    (production / "ProjectUi.kt").write_text(SDK_IMPORTS + popup_declaration + "\n" + "\n".join(declarations), encoding="utf-8")
    args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-nowarn", "-Xplugin=" + str(plugin),
            "-classpath", os.pathsep.join(map(str, classpath)), "-d", str(real / "mention-settings.jar"),
            *map(str, production.glob("*.kt"))]
    argfile = real / "compiler.args"
    argfile.write_text("\n".join(map(sdk.arg_quote, args)) + "\n", encoding="utf-8")
    commands["sdk-compile"] = [str(real_java), "-Xmx768m", "-Dfile.encoding=UTF-8", "-cp", str(compiler_lib / "*"),
        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)]
    run(commands["sdk-compile"], report, "sdk-compile", 180)
    print(f"PASS complete mention settings page + real Android SDK36/Compose/Miuix; Kotlin {version}; {len(classpath)} cached dependencies", flush=True)
    provider = PROVIDER.read_text(encoding="utf-8")
    terms = re.search(r'MentionExtensionSettingsProvider\.ID -> listOf\(([^\n]+)\)', SEARCH.read_text(encoding="utf-8")).group(1)
    assert "文本隐藏艾特" in provider and all(term in terms for term in ("文本隐藏艾特", "文本艾特", "互斥"))
    registry = REGISTRY.read_text(encoding="utf-8")
    aggregate = registry[registry.index('"mention_extension" ->'):registry.index('"special_message" ->')]
    assert 'boolean(context, "Hchat_hidden_at_config", "text_enable")' in aggregate
    after = {str(file.relative_to(ROOT)): file.read_bytes() for file in sources}
    assert before == after, "Production source changed during verification; rerun after collaborator edits settle"
    evidence = {"passed": True, "source_sha256_before": {name: sha(data) for name, data in before.items()},
        "source_sha256_after": {name: sha(data) for name, data in after.items()}, "production_sources_unchanged": before == after,
        "settings_function_copied_verbatim": True, "hidden_settings_object_copied_verbatim": True,
        "settings_function_sha256": sha(page.encode("utf-8")), "hidden_settings_object_sha256": sha(hidden.encode("utf-8")),
        "provider_and_search_terms_verified": True, "feature_toggle_aggregate_verified": True,
        "native_registration_closure_copied_verbatim": True, "native_registration_closure_executed": True,
        "native_registration_closure_sha256": sha(registration_closure.encode("utf-8")),
        "controlled_assertions": controlled_assertions, "fastkv_immediate_put_delayed_listener_verified": True,
        "preference_monitor_ownership_verified": True, "concurrent_writers": 3, "concurrent_readers": 2,
        "concurrent_mode_changes": 600, "each_immediate_intermediate_state_verified": True,
        "independent_mention_settings_and_colors_preserved": True, "commands": commands, "kotlin_version": version,
        "real_cached_classpath_entries": len(classpath), "controlled_preferences_and_compose": True,
        "gradle_invoked": False, "network_downloads": False, "android_rendering": False, "device_tested": False}
    (report / "result.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("PASS text-hidden UI discoverability: provider summary + search terms + enabled aggregate", flush=True)
    print("Evidence: " + str(report), flush=True)


if __name__ == "__main__":
    main()
