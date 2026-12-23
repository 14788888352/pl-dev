"""Compile quote-AI UI/settings and production backup with JVM host stubs; no Gradle.

Set JAVA_HOME / KOTLIN_LIB_DIR for a local Kotlin compiler installation.
JSON_JAR may point to org.json:json:20240303; otherwise Maven Central supplies it
inside the temporary test directory: https://repo.maven.apache.org/maven2/org/json/json/20240303/.
"""
from __future__ import annotations

import ast
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import urllib.request

REPO = Path(__file__).resolve().parents[1]
ROOT = REPO / "app/src/main/java/t/mma"


def compiler_tools() -> tuple[str, Path, Path]:
    java_home = os.environ.get("JAVA_HOME")
    java = str(Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")) if java_home else shutil.which("java")
    candidates = [Path(os.environ["KOTLIN_LIB_DIR"])] if os.environ.get("KOTLIN_LIB_DIR") else []
    candidates.append(Path("/tmp/pl-kotlin-libs"))
    for ancestor in REPO.parents:
        toolchain = ancestor / ".toolchain"
        if toolchain.is_dir():
            if not java:
                java = next((str(p) for p in toolchain.glob("jdk*/bin/java.exe")), None)
            candidates.extend(p.parent for p in toolchain.glob("gradle-home/wrapper/dists/gradle/*/gradle-*/lib/kotlin-compiler-embeddable-*.jar"))
    for lib in candidates:
        std = next(lib.glob("kotlin-stdlib-[0-9]*.jar"), None)
        if std and java:
            return java, lib, std
    raise RuntimeError("Set JAVA_HOME and KOTLIN_LIB_DIR to a JDK and Kotlin compiler libraries")


def archive_stubs() -> dict[str, str]:
    # Share the existing file-backed Android/FastKV doubles without running that suite.
    source = (REPO / "scripts/tests/config_backup/archive.py").read_text(encoding="utf-8")
    tree = ast.parse(source)
    assignment = next(n for n in tree.body if isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == "sources" for t in n.targets))
    return {name: code for name, code in ast.literal_eval(assignment.value).items() if name != "Main.kt"}


def ui_stubs() -> dict[str, str]:
    return {
        "Log.kt": '''package t.mma.utils
object HLog { val events=java.util.concurrent.CopyOnWriteArrayList<Pair<String,Throwable?>>()
 fun e(s:String,t:Throwable?=null){events.add(s to t)} }
''',
        "Toast.kt": '''package android.widget
class Toast { companion object { const val LENGTH_SHORT=0; val shown=mutableListOf<String>()
 fun makeText(c:android.content.Context,text:CharSequence?,duration:Int):Toast { shown.add(text.toString()); return Toast() } }
 fun show() {} }
''',
        "Runtime.kt": '''package androidx.compose.runtime
import kotlin.reflect.KProperty
import kotlinx.coroutines.*
annotation class Composable
class MutableState<T>(var value:T)
fun <T> mutableStateOf(value:T)=MutableState(value)
operator fun <T> MutableState<T>.getValue(o:Any?,p:KProperty<*>)=value
operator fun <T> MutableState<T>.setValue(o:Any?,p:KProperty<*>,v:T){value=v}
object Memory {
 data class Slot(val keys:List<Any?>,val value:Any?)
 data class Effect(val keys:List<Any?>,val dispose:()->Unit)
 val slots=mutableMapOf<Int,Slot>();val effects=mutableMapOf<Int,Effect>();val touched=mutableSetOf<Int>()
 var index=0;lateinit var scope:CoroutineScope
 fun begin(){index=0;touched.clear()}
 fun end(){(effects.keys-touched).forEach{effects.remove(it)?.dispose?.invoke()}}
 fun reset(){effects.values.toList().forEach{it.dispose()};effects.clear();slots.clear();index=0;touched.clear()}
}
@Suppress("UNCHECKED_CAST") fun <T> remember(vararg keys:Any?,calculation:()->T):T {
 val i=Memory.index++;val old=Memory.slots[i]
 if(old==null || old.keys!=keys.toList())Memory.slots[i]=Memory.Slot(keys.toList(),calculation())
 return Memory.slots.getValue(i).value as T
}
fun rememberCoroutineScope()=Memory.scope
class DisposableEffectResult(val dispose:()->Unit)
class DisposableEffectScope {fun onDispose(block:()->Unit)=DisposableEffectResult(block)}
fun DisposableEffect(vararg keys:Any?,effect:DisposableEffectScope.()->DisposableEffectResult){
 val i=Memory.index++;Memory.touched.add(i);val old=Memory.effects[i]
 if(old==null || old.keys!=keys.toList()){
  old?.dispose?.invoke();val result=DisposableEffectScope().effect()
  Memory.effects[i]=Memory.Effect(keys.toList(),result.dispose)
 }
}
fun LaunchedEffect(vararg keys:Any?,block:suspend CoroutineScope.()->Unit){
 val i=Memory.index++;Memory.touched.add(i);val old=Memory.effects[i]
 if(old==null || old.keys!=keys.toList()){
  old?.dispose?.invoke();val job=Memory.scope.launch(block=block)
  Memory.effects[i]=Memory.Effect(keys.toList(),{job.cancel()})
 }
}
''',
        "Modifier.kt": '''package androidx.compose.ui
open class Modifier(val click:(()->Unit)?=null) { companion object:Modifier() }
''',
        "Units.kt": '''package androidx.compose.ui.unit
data class Dp(val value:Int) {operator fun plus(other:Dp)=Dp(value+other.value)}
val Int.dp get()=Dp(this)
val Int.sp get()=this
''',
        "Layout.kt": '''package androidx.compose.foundation.layout
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
class PaddingValues(val top:Dp=Dp(0),val bottom:Dp=Dp(0)){fun calculateTopPadding()=top;fun calculateBottomPadding()=bottom}
fun Modifier.fillMaxSize()=this
fun Modifier.fillMaxWidth()=this
fun Modifier.padding(horizontal:Dp=Dp(0),vertical:Dp=Dp(0),top:Dp=Dp(0),bottom:Dp=Dp(0),start:Dp=Dp(0),end:Dp=Dp(0))=this
fun Column(modifier:Modifier=Modifier,content:()->Unit){content()}
class RowScope {fun Modifier.weight(value:Float)=this}
fun Row(modifier:Modifier=Modifier,verticalAlignment:Any?=null,content:RowScope.()->Unit){RowScope().content()}
fun Modifier.size(size:Dp)=this
''',
        "Lazy.kt": '''package androidx.compose.foundation.lazy
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.PaddingValues
class LazyListState
fun rememberLazyListState()=LazyListState()
class LazyListScope {fun item(key:Any?=null,content:()->Unit){content()}}
fun LazyColumn(modifier:Modifier,state:LazyListState,contentPadding:PaddingValues,content:LazyListScope.()->Unit){LazyListScope().content()}
''',
        "Surface.kt": '''package androidx.compose.foundation
import androidx.compose.ui.Modifier
fun Modifier.background(color:Any)=this
fun Modifier.clickable(onClick:()->Unit)=Modifier(onClick)
fun Image(imageVector:Any,contentDescription:String?,colorFilter:Any?,modifier:Modifier){
 if(contentDescription!=null)t.mma.ui.miuix.Ui.icons[contentDescription]=modifier.click ?: error("missing image click")
}
''',
        "Alignment.kt": '''package androidx.compose.ui
object Alignment {val CenterVertically=Any()}
''',

        "Clip.kt": '''package androidx.compose.ui.draw
fun androidx.compose.ui.Modifier.clip(shape:Any)=this
''',
        "Shape.kt": '''package androidx.compose.foundation.shape
class RoundedCornerShape(val radius:androidx.compose.ui.unit.Dp)
''',
        "Scroll.kt": '''package androidx.compose.ui.input.nestedscroll
fun androidx.compose.ui.Modifier.nestedScroll(connection:Any)=this
''',
        "Text.kt": '''package androidx.compose.ui.text
class TextStyle(val color:Any,val fontSize:Any)
''',
        "Font.kt": '''package androidx.compose.ui.text.font
object FontWeight {val Medium=1;val Bold=2}
''',
        "Color.kt": '''package androidx.compose.ui.graphics
import kotlin.math.pow
data class Color(val argb:Long)
object ColorFilter {fun tint(color:Color)=color}
fun Color.luminance():Float {
 fun channel(shift:Int):Double {
  val c=((argb shr shift) and 255).toDouble()/255
  return if(c<=0.04045)c/12.92 else ((c+0.055)/1.055).pow(2.4)
 }
 return (0.2126*channel(16)+0.7152*channel(8)+0.0722*channel(0)).toFloat()
}
''',
        "Input.kt": '''package androidx.compose.ui.text.input
open class VisualTransformation {companion object {val None=VisualTransformation()}}
class PasswordVisualTransformation:VisualTransformation()
class KeyboardType {companion object {val Password=KeyboardType()}}
''',
        "Field.kt": '''package androidx.compose.foundation.text
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.*
class KeyboardOptions(val keyboardType:KeyboardType)
fun BasicTextField(value:String,onValueChange:(String)->Unit,singleLine:Boolean,visualTransformation:VisualTransformation,keyboardOptions:KeyboardOptions,textStyle:TextStyle,modifier:Modifier){
 val ui=t.mma.ui.miuix.Ui;ui.inputs[ui.keyTitle]=onValueChange;ui.values[ui.keyTitle]=value
 ui.masked[ui.keyTitle]=visualTransformation is PasswordVisualTransformation
}
''',
        "Miuix.kt": '''package top.yukonga.miuix.kmp.basic
import androidx.compose.ui.Modifier
class MiuixScrollBehavior {val nestedScrollConnection=Any()}
fun Text(text:String,color:Any,fontWeight:Any?=null,fontSize:Any?=null,modifier:Modifier=Modifier){
 val ui=t.mma.ui.miuix.Ui;ui.texts.add(text);ui.textStyles[text]=t.mma.ui.miuix.Ui.TextStyle(color,fontWeight,fontSize)
 if(text.endsWith("API 密钥"))ui.keyTitle=text
}
fun SmallTitle(text:String){t.mma.ui.miuix.Ui.titles.add(text)}
''',
        "Theme.kt": '''package top.yukonga.miuix.kmp.theme
import androidx.compose.ui.graphics.Color
object MiuixTheme {val colorScheme=Colors()}
class Colors {
 val onSurface=1;val onSurfaceVariantSummary=2;val secondaryVariant=3;val primary=4
 var background=Color(0xFFFFFFFF)
}
''',
        "Page.kt": '''package t.mma.ui.miuix
import androidx.compose.foundation.layout.PaddingValues
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
internal data class PopupChoice<T>(val label:String,val value:T)
internal object NavIcons {val Delete=Any()}
object Ui {
 data class TextStyle(val color:Any,val fontWeight:Any?,val fontSize:Any?)
 val textStyles=linkedMapOf<String,TextStyle>();val cards=mutableListOf<List<String>>();var cardInputs:MutableList<String>?=null
 val inputs=linkedMapOf<String,(String)->Unit>();val values=linkedMapOf<String,String>()
 val switches=linkedMapOf<String,(Boolean)->Unit>();val choices=linkedMapOf<String,List<String>>()
 val icons=linkedMapOf<String,()->Unit>();val switchEnabled=linkedMapOf<String,Boolean>();val checked=linkedMapOf<String,Boolean>()
 val choiceActions=linkedMapOf<String,(String)->Unit>();val actions=linkedMapOf<String,()->Unit>();val summaries=linkedMapOf<String,String>()
 val masked=linkedMapOf<String,Boolean>();val texts=mutableListOf<String>();val titles=mutableListOf<String>()
 var primary:(()->Unit)?=null;var back:(()->Unit)?=null;var keyTitle="";var pageTitle=""
 fun clear(){inputs.clear();values.clear();switches.clear();choices.clear();icons.clear();switchEnabled.clear();checked.clear();choiceActions.clear();actions.clear();summaries.clear();masked.clear();texts.clear();titles.clear();textStyles.clear();cards.clear();cardInputs=null;primary=null;back=null}
}
fun PageScaffold(title:String,largeTitle:String,scrollBehavior:MiuixScrollBehavior,onBack:(()->Unit)?=null,bottomBar:()->Unit,content:(PaddingValues)->Unit){Ui.pageTitle=title;Ui.back=onBack;bottomBar();content(PaddingValues())}
fun BottomActionBar(primaryText:String,onPrimaryClick:()->Unit,secondaryText:String?=null,onSecondaryClick:(()->Unit)?=null){
 if(primaryText=="保存设置")Ui.primary=onPrimaryClick else Ui.back=onPrimaryClick
}
fun SettingsCard(content:()->Unit){
 val previous=Ui.cardInputs;val inputs=mutableListOf<String>();Ui.cardInputs=inputs
 content();Ui.cards.add(inputs.toList());Ui.cardInputs=previous
}
fun SwitchRow(checked:Boolean,title:String,summary:String,enabled:Boolean=true,onCheckedChange:(Boolean)->Unit){Ui.switches[title]=onCheckedChange;Ui.summaries[title]=summary;Ui.switchEnabled[title]=enabled;Ui.checked[title]=checked}
fun InputRow(title:String,summary:String,value:String,minLines:Int=1,onValueChange:(String)->Unit){
 Ui.inputs[title]=onValueChange;Ui.values[title]=value;Ui.summaries[title]=summary;Ui.cardInputs?.add(title)
}
fun ActionRow(title:String,summary:String,onClick:()->Unit){Ui.actions[title]=onClick;Ui.summaries[title]=summary}
fun InsetDivider(){}
internal fun <T> SettingsRouteTransition(targetState:T,label:String,depthOf:(T)->Int,content:(T)->Unit){content(targetState)}
internal fun PopupChoiceRow(title:String,summary:String,options:List<PopupChoice<String>>,currentValue:String,onValueChanged:(String)->Unit){Ui.choices[title]=options.map{it.value};Ui.choiceActions[title]=onValueChanged;Ui.summaries[title]=summary}
''',
        "QuoteFeature.kt": '''package t.mma.hooks.items.quoteai
class QuoteAiFeature {companion object {const val ID="quote_ai"}}
''',
        "PackageManager.kt": '''package android.content.pm
class PackageInfo(var versionName:String="8.0.80",var versionCode:Int=3220)
class PackageManager {
 companion object {var versionName="8.0.80";var versionCode=3220;var missing=false}
 fun getPackageInfo(name:String,flags:Int):PackageInfo {
  check(!missing){"missing host"};check(name=="com.tencent.mm");return PackageInfo(versionName,versionCode)
 }
}
''',
        "QuoteClient.kt": '''package t.mma.hooks.items.quoteai
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
class QuoteAiClient {
 data class Call(val operation:String,val config:QuoteAiConfig,val image:Boolean,val client:QuoteAiClient)
 class Gate(val response:String?=null,val failure:String?=null) {
  val started=CountDownLatch(1);val release=CountDownLatch(1);val completed=CountDownLatch(1)
 }
 @Volatile var cancelled=false
 fun cancel(){cancelled=true}
 private fun record(operation:String,config:QuoteAiConfig,image:Boolean):String?{
  check(Thread.currentThread()!=mainThread){"network must run on IO"}
  calls.add(Call(operation,config,image,this))
  val address=if(image)config.imageBaseUrl else config.baseUrl
  val gate=gates[operation+address]
  try {
   gate?.let{it.started.countDown();check(it.release.await(5,TimeUnit.SECONDS))}
   (gate?.failure ?: failures.remove(operation+address))?.let{throw IllegalStateException(it)}
   return gate?.response
  } finally {gate?.completed?.countDown()}
  }
 fun fetchModels(config:QuoteAiConfig,image:Boolean=false):List<String>{
  record("models",config,image)?.let{return listOf(it)}
  return if(image)listOf("image-one","image-two","image-two")else listOf("chat-one","chat-two","vision-test")
 }
 fun testConnection(config:QuoteAiConfig,image:Boolean=false):String{
  return record("test",config,image) ?: (if(image)"图片" else "聊天")+"连接成功，模型 "+(if(image)config.imageModel else config.model)
 }
 companion object {
  var mainThread:Thread?=null
  val calls=CopyOnWriteArrayList<Call>();val gates=ConcurrentHashMap<String,Gate>();val failures=ConcurrentHashMap<String,String>()
  fun failureReason(error:Throwable,config:QuoteAiConfig):String{
   var text=error.message.orEmpty();for(key in listOf(config.apiKey,config.imageApiKey).filter{it.isNotBlank()})text=text.replace(key,"[redacted]")
   return text
  }
 }
}
''',
    }


def registry_stubs() -> dict[str, str]:
    registry = (ROOT / "ui/FeatureToggleRegistry.kt").read_text(encoding="utf-8")
    classes = {}
    for path in (ROOT / "hooks/items").rglob("*.kt"):
        text = path.read_text(encoding="utf-8")
        package = re.search(r"^package (\S+)", text, re.MULTILINE)
        if package:
            for name in re.findall(r"(?:object|class) (\w+)", text):
                classes[package[1] + "." + name] = text
    references = dict(re.findall(r"import ([\w.]+\.(\w+))", registry))
    for full in classes:
        if full in registry:
            references[full] = full.rsplit(".", 1)[1]
    sources = {}
    for full, name in references.items():
        if not full.startswith("t.mma.hooks.items.") or name in ("MeEntryVisibility", "ExtraEntryVisibility", "QuoteAiFeature", "QuoteAiSettings", "GroupAutoMuteSettings"):
            continue
        members = []
        feature_type = "Feature" in name
        for attr in set(re.findall(re.escape(name) + r"\.(\w+)", registry)):
            if (name, attr) == ("NavBarPrefs", "enabled"):
                members.append("fun enabled(custom:android.content.SharedPreferences,floating:android.content.SharedPreferences)=false")
            elif attr in ("enabled", "isEnabled", "dimmingDisabled"):
                members.append("fun " + attr + "(context:android.content.Context)=false")
            elif attr != "Entry":
                match = re.search(r"const val " + attr + r'\s*=\s*("[^"]*"|true|false)', classes.get(full, ""))
                assert match, (full, attr)
                members.append("const val " + attr + " = " + match[1])
        body = "class " + name + " {companion object {\n" + "\n".join(members) + "\n}}\n" if feature_type else "object " + name + " {\n" + "\n".join(members) + "\n}\n"
        sources["ToggleDep" + str(len(sources)) + ".kt"] = "package " + full.rsplit(".", 1)[0] + "\n" + body
    features = (ROOT / "hooks/core/FeatureRegistry.kt").read_text(encoding="utf-8")
    names = set(re.findall(r"import (t\.mma\.hooks\.[\w.]+Feature)", features))
    names.update(re.findall(r"\.register\((t\.mma\.hooks\.[\w.]+Feature)\(\)\)", features))
    for full in sorted(names):
        if full.endswith(".QuoteAiFeature") or (full in references and "Feature" in references[full]):
            continue
        sources["FeatureDep" + str(len(sources)) + ".kt"] = "package " + full.rsplit(".", 1)[0] + "\nclass " + full.rsplit(".", 1)[1] + "\n"
    sources["FeatureManager.kt"] = """package t.mma.hooks.core
class FeatureManager {val features=mutableListOf<Any>();fun register(feature:Any)=apply{features.add(feature)}}
"""
    return sources


def aggregate_stubs() -> str:
    page = (ROOT / "ui/miuix/MiuixSettingsPagePart02.kt").read_text(encoding="utf-8")
    enabled = page[page.index("internal fun enabledFeatureProviders("):page.index("internal fun practicalFeatureGroups(")]
    refresh = page[page.index("internal fun refreshedFeatureGroup("):page.index("internal data class FeatureSearchResult(")]
    return """package t.mma.ui.miuix
import t.mma.ui.*
internal data class FeatureGroupEntry(val title:String,val providers:List<FeatureSettingsProvider>)
""" + enabled + refresh


def static_wiring_checks() -> None:
    registry = (ROOT / "hooks/core/FeatureRegistry.kt").read_text(encoding="utf-8")
    page2 = (ROOT / "ui/miuix/MiuixSettingsPagePart02.kt").read_text(encoding="utf-8")
    page3 = (ROOT / "ui/miuix/MiuixSettingsPagePart03.kt").read_text(encoding="utf-8")
    ui = (ROOT / "ui/miuix/QuoteAiMiuixPage.kt").read_text(encoding="utf-8")
    assert registry.count(".register(QuoteAiFeature())") == 1
    assert "QuoteAiFeature.ID -> QuoteAiMiuixPage(context, provider, onBack)" in page3
    assert 'FeatureGroupEntry(title = "增强", providers = enhanceProviders)' in page2
    terms = re.search(r"QuoteAiFeature\.ID -> listOf\((.*?)\n        \)", page2, re.S).group(1)
    for term in ("#豆包", "触发关键词", "API密钥", "图片协议", "改图要求", "Gemini",
                 "长按问豆包", "问豆包", "长按文字", "长按图片", "长按表情"):
        assert f'"{term}"' in terms
    assert "QuoteAiSettings.isEnabled(context)" in (ROOT / "ui/FeatureToggleRegistry.kt").read_text(encoding="utf-8")
    assert "padding.calculateBottomPadding() + 12.dp" in ui
    assert "nestedScroll(scrollBehavior.nestedScrollConnection)" in ui
    for message in ("读取方案失败", "切换方案失败", "删除方案失败", "保存设置失败"):
        calls = re.findall(r'HLog\.e\(([^\n]*' + re.escape(message) + r'[^\n]*)\)', ui)
        assert calls == ['"[Hchat:QuoteAi] ' + message + '"'], (message, calls)


MAIN = r'''package t.mma.ui.miuix
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Memory
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.*
import org.json.JSONObject
import t.mma.hooks.items.quoteai.*
import t.mma.preferences.HchatStorage as Store
import t.mma.ui.*

suspend fun until(description:String,condition:()->Boolean){
 withTimeout(3000){while(!condition())delay(10)}
 check(condition()){description}
}
fun main(args:Array<String>)=runBlocking {
 Memory.scope=this;QuoteAiClient.mainThread=Thread.currentThread()
 val base=File(args[0]);val context=Context(File(base,"source"),"com.quote.source")
 // Run the real migration and Storage adapter before rendering a fresh production page.
 val legacy=Context(File(base,"legacy"),"com.quote.legacy")
 val old=Store.preferences(legacy,QuoteAiSettings.PREFS_NAME)
 check(old.edit().putBoolean("enabled",true).putString("keyword","#旧助手")
  .putString("base_url","https://legacy.example/v1").putString("api_key","legacy-secret")
  .putString("protocol","anthropic").putString("model","legacy-chat").putString("image_protocol","gemini")
  .putString("image_model","").putString("system_prompt","old prompt").putInt("timeout_seconds",222).commit())
 val migrated=QuoteAiSettings.load(legacy)
 check(migrated.imageBaseUrl==migrated.baseUrl && migrated.imageApiKey==migrated.apiKey && migrated.imageModel=="legacy-chat")
 check(old.all.size==13 && old.contains("image_base_url") && old.contains("image_api_key") && old.contains("image_keyword"))
 check(QuoteAiSettings.keyword(legacy)=="#旧助手" && QuoteAiSettings.imageKeyword(legacy)=="#豆饱")
 QuoteAiSettings.saveKeywords(legacy,"#旧助手","#旧画师")
 check(QuoteAiSettings.load(legacy)==migrated && QuoteAiSettings.keyword(legacy)=="#旧助手" && QuoteAiSettings.imageKeyword(legacy)=="#旧画师")
 val legacyConflict=Context(File(base,"legacy-keyword-conflict"),"com.quote.legacy.conflict")
 Store.preferences(legacyConflict,QuoteAiSettings.PREFS_NAME).edit().putString("keyword","#豆饱").commit()
 QuoteAiSettings.load(legacyConflict)
 val conflictImage=QuoteAiSettings.imageKeyword(legacyConflict)
 check(QuoteAiSettings.keyword(legacyConflict)=="#豆饱" && conflictImage!="#豆饱")
 check(QuoteAiSettings.keywordsValidationError("#豆饱",conflictImage)==null)
 check(QuoteAiSettings.imageKeyword(legacyConflict)==conflictImage)
 check(old.edit().putString("base_url","https://changed.example").putString("api_key","changed-secret").putString("model","changed-chat").commit())
 check(QuoteAiSettings.load(legacy).let{it.imageBaseUrl==migrated.imageBaseUrl && it.imageApiKey==migrated.imageApiKey && it.imageModel==migrated.imageModel})
 val explicitBlank=QuoteAiSettings.load(legacy).copy(imageBaseUrl="",imageApiKey="",imageModel="")
 QuoteAiSettings.save(legacy,explicitBlank);check(QuoteAiSettings.load(legacy)==explicitBlank)
 val migrationArchive=File(base,"legacy.zip")
 check(HchatConfigBackup.exportToUri(legacy,Uri(migrationArchive)).items==14)
 val migratedRestore=Context(File(base,"legacy-restored"),"com.quote.legacy.restored")
 HchatConfigBackup.importFromUri(migratedRestore,Uri(migrationArchive))
 check(QuoteAiSettings.load(migratedRestore)==explicitBlank && QuoteAiSettings.keyword(migratedRestore)=="#旧助手" && QuoteAiSettings.imageKeyword(migratedRestore)=="#旧画师")

 val prefs=Store.preferences(context,QuoteAiSettings.PREFS_NAME)
 val provider=QuoteAiSettingsProvider()
 check(provider.featureId()=="quote_ai" && provider.category()==FeatureSettingsProvider.CATEGORY_ENHANCE)
 check(provider.isNewFeature() && "#豆包" in provider.subtitle() && "长按问豆包" in provider.subtitle())
 check(!QuoteAiSettings.isEnabled(context) && QuoteAiSettings.keyword(context)=="#豆包" && QuoteAiSettings.imageKeyword(context)=="#豆饱")
 check(!FeatureToggleRegistry.isEnabled(context,QuoteAiFeature.ID))
 check(t.mma.hooks.core.FeatureRegistry.createDefaultManager().features.count{it is QuoteAiFeature}==1)
 UIRegistry.get().registerProvider(provider){FeatureToggleRegistry.isEnabled(context,provider.featureId())}
 val enabledGroup=FeatureGroupEntry("已开启功能",emptyList())
 check(refreshedFeatureGroup(enabledGroup).providers.isEmpty())
 fun render(){Memory.begin();Ui.clear();QuoteAiMiuixPage(context,provider,{});Memory.end()}
 fun input(title:String,value:String){Ui.inputs.getValue(title)(value);render()}
 fun action(title:String){Ui.actions.getValue(title)()}
 fun calls(operation:String,image:Boolean)=QuoteAiClient.calls.count{it.operation==operation && it.image==image}
 render();check(Ui.inputs.isEmpty() && Ui.choices.isEmpty() && Ui.primary==null)
 check(Ui.switches.keys==setOf("引用问 AI") && !Ui.checked.getValue("引用问 AI"))
 io.fastkv.FastKV.failName=QuoteAiSettings.PREFS_NAME;io.fastkv.FastKV.failOnce=true
 Ui.switches.getValue("引用问 AI")(true);check(!QuoteAiSettings.isEnabled(context))
 render();check(Ui.inputs.isEmpty())
 Ui.switches.getValue("引用问 AI")(true)
 check(QuoteAiSettings.isEnabled(context) && FeatureToggleRegistry.isEnabled(context,QuoteAiFeature.ID))
 check(refreshedFeatureGroup(enabledGroup).providers.single()===provider && enabledFeatureProviders(listOf(provider,provider)).size==1)
 render();check(Ui.masked==mapOf("聊天 API 密钥" to true,"图片 API 密钥" to true))
 check(Ui.switches.keys==setOf("引用问 AI","长按问豆包","小微接管（实验）","显示聊天密钥","显示图片密钥","生成图片去水印") && Ui.checked.getValue("引用问 AI"))
 check(!Ui.checked.getValue("长按问豆包") && !prefs.contains(QuoteAiSettings.KEY_LONG_PRESS))
 check(Ui.summaries.getValue("长按问豆包").let{summary->
  listOf("长按文字、图片或表情","点“问豆包”","输入问题或要求","不用发关键词","当前方案","提问、识图用聊天模型","改图、生图用图片模型").all{it in summary}
 })
 check(Ui.values.getValue("聊天触发关键词")=="#豆包" && Ui.values.getValue("图片触发关键词")=="#豆饱")
 check("触发关键词" !in Ui.inputs && "触发方式" !in Ui.titles)
 check(Ui.cards.single{"聊天触发关键词" in it}.first()=="聊天触发关键词")
 check(Ui.cards.single{"图片触发关键词" in it}.first()=="图片触发关键词")
 check(Ui.summaries.getValue("引用问 AI").let{"#豆包 用于文字回答/识图" in it && "#豆饱 用于生图/改图" in it})
 check(Ui.texts.any{"#豆包 请解释" in it && "引用图片或微信表情" in it && "支持识图" in it && "始终走聊天模型" in it && "不自动生图" in it})
 check(Ui.texts.any{"#豆饱 改成" in it && "默认修改原图或原表情" in it && "明确要求生成新图或引用文字时生成新图" in it && "图片服务单独配置" in it})
 fun titleStyles()=listOf(Ui.textStyles.getValue("聊天模型设置"),Ui.textStyles.getValue("图片模型设置"))
 val lightTitles=titleStyles()
 check(lightTitles.all{it.fontSize==22 && it.fontWeight==FontWeight.Bold})
 check(lightTitles[0].color!=lightTitles[1].color)
 check("聊天模型设置" !in Ui.titles && "图片模型设置" !in Ui.titles)
 fun contrast(first:Color,second:Color):Float {
  val a=first.luminance();val b=second.luminance();return (maxOf(a,b)+0.05f)/(minOf(a,b)+0.05f)
 }
 check(lightTitles.all{contrast(it.color as Color,MiuixTheme.colorScheme.background)>=4.5f})
 MiuixTheme.colorScheme.background=Color(0xFF121212);render()
 val darkTitles=titleStyles()
 check(darkTitles.all{it.fontSize==22 && it.fontWeight==FontWeight.Bold})
 check(darkTitles[0].color!=darkTitles[1].color && darkTitles.indices.all{darkTitles[it].color!=lightTitles[it].color})
 check(darkTitles.all{contrast(it.color as Color,MiuixTheme.colorScheme.background)>=4.5f})
 MiuixTheme.colorScheme.background=Color(0xFFFFFFFF);render()
 check(Ui.choices.getValue("聊天协议")==listOf("openai_chat","openai_responses","anthropic","gemini"))
 check(Ui.choices.getValue("图片协议")==listOf("openai_images","ark_images","gemini","openai_chat","openai_responses"))
 Ui.switches.getValue("显示聊天密钥")(true);render();check(Ui.masked==mapOf("聊天 API 密钥" to false,"图片 API 密钥" to true))
 Ui.switches.getValue("显示图片密钥")(true);render();check(Ui.masked.values.all{!it})
 Ui.switches.getValue("显示聊天密钥")(false);render();check(Ui.masked==mapOf("聊天 API 密钥" to true,"图片 API 密钥" to false))
 val beforeDraft=prefs.all
 Ui.primary!!.invoke();check(prefs.all==beforeDraft && Toast.shown.last().contains("聊天站点"))
 input("聊天 API 站点","  https://quote.example/v1  ");input("聊天 API 密钥","  quote-test-secret  ")
 input("聊天模型","  vision-test  ")
 action("拉取图片模型");action("测试图片连接");check(QuoteAiClient.calls.isEmpty())
 render();check(Ui.summaries.getValue("测试图片连接").contains("图片站点"))
 input("图片 API 站点","bad-image-url");input("图片 API 密钥","  image-test-secret  ");input("图片模型","  image-custom  ")
 Ui.primary!!.invoke();check(prefs.all==beforeDraft && Toast.shown.last().contains("图片站点"))
 input("图片 API 站点","  https://images.example/v1  ")
 input("聊天触发关键词","  #测试  ");input("图片触发关键词","  #画图  ")
 check(QuoteAiSettings.keyword(context)=="#测试" && QuoteAiSettings.imageKeyword(context)=="#画图")
 check(Ui.summaries.getValue("引用问 AI").let{"#测试 用于文字回答/识图" in it && "#画图 用于生图/改图" in it})
 check(Ui.texts.any{"#测试 请解释" in it} && Ui.texts.any{"#画图 改成" in it})
 val savedKeywords=prefs.all
 for(invalid in listOf("", " ", "#A B", "#A\nB")){
  input("聊天触发关键词",invalid);check(prefs.all==savedKeywords)
  Ui.primary!!.invoke();check(prefs.all==savedKeywords && Toast.shown.last().contains("聊天关键词"))
 }
 input("聊天触发关键词","#测试")
 for(invalid in listOf("", " ", "#A B", "#A\nB", "#测试", "#测试：画", "#测试,图")){
  input("图片触发关键词",invalid);check(prefs.all==savedKeywords)
  check(Ui.texts.any{it==QuoteAiSettings.keywordsValidationError("#测试",invalid)})
  Ui.primary!!.invoke();check(prefs.all==savedKeywords)
 }
 input("图片触发关键词","#画图")
 input("聊天触发关键词","#画图:文");check(prefs.all==savedKeywords)
 input("聊天触发关键词","#测试")
 io.fastkv.FastKV.failName=QuoteAiSettings.PREFS_NAME;io.fastkv.FastKV.failOnce=true
 input("聊天触发关键词","#失败")
 check(prefs.all==savedKeywords && Toast.shown.last().contains("关键词保存失败"))
 input("聊天触发关键词","#测试")
 val keywordOnly=prefs.all;check(QuoteAiSettings.load(context).baseUrl.isBlank())
 input("请求超时（秒）","0");Ui.primary!!.invoke();check(prefs.all==keywordOnly && Toast.shown.last().contains("1–900"))
 input("请求超时（秒）","180")
 io.fastkv.FastKV.failName=QuoteAiSettings.PREFS_NAME;io.fastkv.FastKV.failOnce=true
 Ui.primary!!.invoke();check(prefs.all==keywordOnly && Toast.shown.last().contains("保存失败"))
 Ui.primary!!.invoke()
 val expected=QuoteAiConfig(baseUrl="https://quote.example/v1",apiKey="quote-test-secret",model="vision-test",timeoutSeconds=180,
  imageBaseUrl="https://images.example/v1",imageApiKey="image-test-secret",imageModel="image-custom")
 check(QuoteAiSettings.load(context)==expected && QuoteAiSettings.keyword(context)=="#测试" && QuoteAiSettings.imageKeyword(context)=="#画图" && QuoteAiSettings.isEnabled(context))
 check(prefs.all.size==15 && Toast.shown.last().contains("已保存"))
 // A complete pair remains recoverable after a transient atomic keyword commit failure.
 io.fastkv.FastKV.failName=QuoteAiSettings.PREFS_NAME;io.fastkv.FastKV.failOnce=true
 input("聊天触发关键词","#画图");check(QuoteAiSettings.keyword(context)=="#测试")
 input("图片触发关键词","#测试");check(QuoteAiSettings.keyword(context)=="#测试" && QuoteAiSettings.imageKeyword(context)=="#画图")
 check(Toast.shown.last().contains("关键词保存失败"))
 Ui.primary!!.invoke()
 check(QuoteAiSettings.keyword(context)=="#画图" && QuoteAiSettings.imageKeyword(context)=="#测试" && Toast.shown.last().contains("已保存"))
 // Swap back through an invalid intermediate draft; the first valid pair is saved together.
 input("聊天触发关键词","#测试");check(QuoteAiSettings.keyword(context)=="#画图" && QuoteAiSettings.imageKeyword(context)=="#测试")
 input("图片触发关键词","#画图");check(QuoteAiSettings.keyword(context)=="#测试" && QuoteAiSettings.imageKeyword(context)=="#画图")
 render();delay(800);until("automatic model fetch"){calls("models",false)==1 && calls("models",true)==1}
 render();check(Ui.values.getValue("聊天模型")=="vision-test" && Ui.values.getValue("图片模型")=="image-custom")
 check(Ui.summaries.getValue("拉取聊天模型").contains("3 个模型") && Ui.summaries.getValue("拉取图片模型").contains("2 个模型"))
 check(QuoteAiClient.calls.all{if(it.image)it.config.imageBaseUrl==expected.imageBaseUrl && it.config.imageApiKey==expected.imageApiKey else it.config.baseUrl==expected.baseUrl && it.config.apiKey==expected.apiKey})
 input("聊天模型","manual-chat");render();delay(740)
 check(calls("models",false)==1 && Ui.summaries.getValue("拉取聊天模型").contains("3 个模型"))
 action("拉取聊天模型");action("拉取聊天模型");until("manual reload"){calls("models",false)==2};delay(25)
 action("拉取聊天模型");until("second manual reload"){calls("models",false)==3};delay(25)
 action("选择图片模型");render();check(Ui.pageTitle=="图片模型选择" && "image-one" in Ui.actions && "chat-one" !in Ui.actions)
 input("搜索模型","two");render();check("image-two" in Ui.actions && "image-one" !in Ui.actions)
 action("image-two");render();check(Ui.pageTitle=="图片模型选择" && Ui.values.getValue("图片模型")=="image-two")
 input("图片模型","manual-image");Ui.back!!.invoke();render()
 check(Ui.values.getValue("图片模型")=="manual-image" && Ui.values.getValue("聊天模型")=="manual-chat")
 check(QuoteAiSettings.load(context)==expected)
 action("选择聊天模型");render();check("chat-one" in Ui.actions && "image-one" !in Ui.actions)
 action("chat-two");render();check(Ui.pageTitle=="聊天模型选择" && Ui.values.getValue("聊天模型")=="chat-two")
 Ui.back!!.invoke();render();check(Ui.values.getValue("图片模型")=="manual-image")
 action("测试聊天连接");action("测试图片连接");until("separate connection tests"){calls("test",false)==1 && calls("test",true)==1};delay(25)
 render();check(Ui.summaries.getValue("测试聊天连接").contains("聊天连接成功，模型 chat-two"))
 check(Ui.summaries.getValue("测试图片连接").contains("图片连接成功，模型 manual-image"))
 check(QuoteAiSettings.load(context)==expected)
 // Invalid input never dispatches; only the final valid connection is auto-fetched.
 val imageBefore=calls("models",true);val chatBefore=calls("models",false)
 input("图片 API 站点","ftp://images.example");render();action("拉取图片模型");action("测试图片连接")
 Ui.primary!!.invoke();check(Toast.shown.last().contains("图片站点"));delay(740);check(calls("models",true)==imageBefore)
 for(index in 1..3){input("图片 API 站点","https://debounce-$index.example/v1");render();delay(80)}
 check(calls("models",true)==imageBefore);delay(730);until("debounced image fetch"){calls("models",true)==imageBefore+1}
 check(calls("models",false)==chatBefore)
 // Page callbacks cancel real clients immediately, before any next recomposition.
 render();val slowUrl="https://slow.example/v1";val gate=QuoteAiClient.Gate();QuoteAiClient.gates["models"+slowUrl]=gate
 input("聊天 API 站点",slowUrl);render();action("拉取聊天模型")
 until("blocked model request"){gate.started.count==0L}
 val oldCall=QuoteAiClient.calls.last{it.operation=="models" && !it.image}
 input("聊天 API 站点","https://replacement.example/v1");check(oldCall.client.cancelled)
 gate.release.countDown();delay(40);render();check(!Ui.summaries.getValue("拉取聊天模型").contains("已获取"))
 action("拉取聊天模型");until("replacement fetch"){QuoteAiClient.calls.any{it.operation=="models" && it.config.baseUrl=="https://replacement.example/v1"}};delay(25)
 render();check(Ui.summaries.getValue("拉取聊天模型").contains("3 个模型"))
 val imageUrl=Ui.values.getValue("图片 API 站点");val testGate=QuoteAiClient.Gate();QuoteAiClient.gates["test"+imageUrl]=testGate
 action("测试图片连接");until("blocked test"){testGate.started.count==0L}
 val oldTest=QuoteAiClient.calls.last{it.operation=="test" && it.image}
 input("图片模型","different-image");check(oldTest.client.cancelled);testGate.release.countDown();delay(40)
 render();check(!Ui.summaries.getValue("测试图片连接").contains("manual-image"))
 check(Ui.summaries.getValue("拉取图片模型").contains("2 个模型"))
 // Failures use the client redactor and never replace a user-entered model.
 QuoteAiClient.failures["models"+imageUrl]="denied image-test-secret quote-test-secret"
 action("拉取图片模型");delay(40);render()
 check(Ui.summaries.getValue("拉取图片模型").contains("[redacted]") && !Ui.summaries.getValue("拉取图片模型").contains("image-test-secret"))
 check(Ui.values.getValue("图片模型")=="different-image")
 val disposeUrl="https://dispose.example/v1";val disposeGate=QuoteAiClient.Gate();QuoteAiClient.gates["models"+disposeUrl]=disposeGate
 input("聊天 API 站点",disposeUrl);render();action("拉取聊天模型");until("disposal request"){disposeGate.started.count==0L}
 val disposed=QuoteAiClient.calls.last{it.operation=="models" && !it.image}
 val states=Memory.slots.values.map{it.value}.filterIsInstance<QuoteAiConnectionUiState>()
 val disposedState=states.first{it.key.baseUrl==disposeUrl}
 Memory.reset();check(disposed.client.cancelled);disposeGate.release.countDown();delay(50)
 check(disposedState.models.isEmpty() && !disposedState.modelLoading)
 render();check(Ui.values.getValue("聊天 API 站点")==expected.baseUrl && Ui.values.getValue("图片模型")==expected.imageModel)
 check(Ui.masked.values.all{it})
 // Boundary validation calls the production functions with every supported combination.
 for(protocol in listOf("openai_chat","openai_responses","anthropic","gemini")){
  for(imageProtocol in listOf("openai_images","ark_images","gemini","openai_chat","openai_responses")){
   check(quoteAiSettingsValidationError("#AI","#图",expected.copy(protocol=protocol,imageProtocol=imageProtocol),"1")==null)
   check(quoteAiSettingsValidationError("#AI","#图",expected.copy(protocol=protocol,imageProtocol=imageProtocol),"900")==null)
  }
 }
 for(url in listOf("", "ftp://quote.example", "https://", "https://user:secret@quote.example", "https://quote.example/#fragment", "https://quote .example", "https://quote.example:99999")){
  check(quoteAiSettingsValidationError("#AI","#图",expected.copy(baseUrl=url),"120")!=null)
  check(quoteAiSettingsValidationError("#AI","#图",expected.copy(imageBaseUrl=url),"120")!=null)
 }
 for(url in listOf("http://127.0.0.1:8080/v1", "https://quote.example/api/v1?tenant=one")){
  check(quoteAiSettingsValidationError("#AI","#图",expected.copy(baseUrl=url,imageBaseUrl=url),"120")==null)
 }
 for(keyword in listOf("", " ", "#A B", "#A\nB")){
  check(quoteAiSettingsValidationError(keyword,"#图",expected,"120")!=null)
  check(quoteAiSettingsValidationError("#AI",keyword,expected,"120")!=null)
 }
 for((chatKeyword,imageKeyword) in listOf("#AI" to "#AI","#AI" to "#AI：画","#AI:文" to "#AI","#AI" to "#AI,画")){
  check(quoteAiSettingsValidationError(chatKeyword,imageKeyword,expected,"120")!=null)
  val before=prefs.all
  check(runCatching{QuoteAiSettings.saveKeywords(context,chatKeyword,imageKeyword)}.isFailure)
  check(prefs.all==before)
 }
 for(pair in listOf("#AI" to "#AImage","#豆包" to "#豆饱"," #问 " to " #画 ")){
  check(quoteAiSettingsValidationError(pair.first,pair.second,expected,"120")==null)
 }
 for(timeout in listOf("0","901","no","1.5","999999999999"))check(quoteAiSettingsValidationError("#AI","#图",expected,timeout)!=null)
 for(invalid in listOf(expected.copy(apiKey=" "),expected.copy(model=" "),expected.copy(protocol="unknown"),
  expected.copy(imageProtocol="unknown"),expected.copy(imageApiKey=" "),expected.copy(imageModel=" "))){
  check(quoteAiSettingsValidationError("#AI","#图",invalid,"120")!=null)
 }
 val textOnly=expected.copy(imageBaseUrl="",imageApiKey="",imageModel="")
 check(quoteAiSettingsValidationError("#AI","#图",textOnly,"120")==null)
 check(quoteAiConnectionValidationError(textOnly,true,requireModel=false)!=null)
 check(quoteAiConnectionKey(expected,false)==quoteAiConnectionKey(expected.copy(model="changed",imageModel="changed"),false))
 check(quoteAiConnectionKey(expected,true)==quoteAiConnectionKey(expected.copy(model="changed",imageModel="changed"),true))
 check(Store.isBackupPreference(context,QuoteAiSettings.PREFS_NAME) && QuoteAiSettings.PREFS_NAME in Store.backupPreferenceNames(context))
 val runtimeName="Hchat_quote_ai_test_runtime"
 Store.runtimePreferences(context,runtimeName).edit().putString("pending","ignore").commit()
 val archive=File(base,"quote.zip");val exported=HchatConfigBackup.exportToUri(context,Uri(archive))
 check(exported.stores==1 && exported.items==15)
 ZipFile(archive).use { zip ->
  val manifest=JSONObject(zip.getInputStream(zip.getEntry("config.json")).reader().readText())
  check(manifest.getJSONObject("prefs").has(QuoteAiSettings.PREFS_NAME) && !manifest.getJSONObject("prefs").has(runtimeName))
  val entries=manifest.getJSONObject("prefs").getJSONObject(QuoteAiSettings.PREFS_NAME)
  check(entries.has("image_base_url") && entries.has("image_api_key") && entries.has("image_model") && entries.has("image_keyword"))
  check(!entries.has(QuoteAiSettings.KEY_LONG_PRESS))
 }
 val restored=Context(File(base,"restored"),"com.quote.restored")
 HchatConfigBackup.importFromUri(restored,Uri(archive))
 check(QuoteAiSettings.load(restored)==expected && QuoteAiSettings.keyword(restored)=="#测试" && QuoteAiSettings.imageKeyword(restored)=="#画图" && QuoteAiSettings.isEnabled(restored))
 check(!QuoteAiSettings.longPressEnabled(restored))
 Ui.switches.getValue("引用问 AI")(false);check(!QuoteAiSettings.isEnabled(context))
 check(!FeatureToggleRegistry.isEnabled(context,QuoteAiFeature.ID) && refreshedFeatureGroup(enabledGroup).providers.isEmpty())
 render();check(Ui.inputs.isEmpty() && Ui.choices.isEmpty() && Ui.primary==null && QuoteAiSettings.load(context)==expected)
 // Disabled, independently configured image settings and explicit blanks survive round trips.
 val imageConfig=expected.copy(protocol="anthropic",imageProtocol="gemini",imageModel="gemini-image-test",
  imageBaseUrl="https://independent.example/v1beta",imageApiKey="independent-image-key",systemPrompt="简洁回答\n保留引用语义",timeoutSeconds=900)
 for(config in listOf(imageConfig,textOnly)){
  QuoteAiSettings.save(context,config)
  check(HchatConfigBackup.exportToUri(context,Uri(archive)).items==15)
  HchatConfigBackup.importFromUri(restored,Uri(archive))
  check(QuoteAiSettings.load(restored)==config && !QuoteAiSettings.isEnabled(restored) && QuoteAiSettings.keyword(restored)=="#测试" && QuoteAiSettings.imageKeyword(restored)=="#画图")
 }
 Memory.reset()
 // Official legacy Images settings display Ark semantics without rewriting storage.
 val arkContext=Context(File(base,"ark-ui"),"com.quote.ark.ui")
 val arkLegacy=expected.copy(imageBaseUrl="https://ark.cn-beijing.volces.com/api/v3/images/generations",
  imageProtocol="openai_images",imageModel="doubao-seedream-5-5-261028")
 QuoteAiSettings.save(arkContext,arkLegacy);QuoteAiSettings.saveKeywords(arkContext,"#问","#画")
 Store.preferences(arkContext,QuoteAiSettings.PREFS_NAME).edit().putBoolean("enabled",true).commit()
 fun renderArk(){Memory.begin();Ui.clear();QuoteAiMiuixPage(arkContext,provider,{});Memory.end()}
 renderArk()
 check(quoteAiConnectionKey(arkLegacy,true).protocol==QuoteAiProtocols.ARK_IMAGES)
 check(Ui.summaries.getValue("图片协议").contains("火山方舟"))
 check(Ui.texts.any{"JSON" in it && "/images/generations" in it && "引用原图" in it})
 check(QuoteAiSettings.load(arkContext)==arkLegacy)
 Ui.choiceActions.getValue("图片协议")(QuoteAiProtocols.ARK_IMAGES);renderArk()
 check(QuoteAiSettings.load(arkContext)==arkLegacy)
 Ui.primary!!.invoke()
 val arkExplicit=arkLegacy.copy(imageProtocol=QuoteAiProtocols.ARK_IMAGES)
 check(QuoteAiSettings.load(arkContext)==arkExplicit && Toast.shown.last().contains("已保存"))
 val arkArchive=File(base,"ark-ui.zip")
 check(HchatConfigBackup.exportToUri(arkContext,Uri(arkArchive)).items==15)
 val arkRestored=Context(File(base,"ark-ui-restored"),"com.quote.ark.ui.restored")
 HchatConfigBackup.importFromUri(arkRestored,Uri(arkArchive))
 check(QuoteAiSettings.load(arkRestored)==arkExplicit)
 check(QuoteAiSettings.keyword(arkRestored)=="#问" && QuoteAiSettings.imageKeyword(arkRestored)=="#画")
 Memory.reset()
 println("PASS quote-AI Ark UI/storage: explicit protocol; effective official legacy selection; unchanged raw legacy settings; draft-only protocol changes; explicit save and all 15 backup fields restored")
 println("PASS quote-AI production page: separate first-item chat/image keywords; blank/conflict atomic preservation and swapped-pair recovery; independent routing text; 22sp bold blue/orange titles with light/dark contrast; credentials/protocols/models; both keys masked; live keyword/toggle; normalized draft save; searchable model subpages/manual IDs; debounce/manual reload; IO/cancel/stale response/disposal; separate non-generating tests; redacted errors")
 println("PASS quote-AI real Storage/Backup: 14 flat / 15 preset fields; old custom chat preserved; default image keyword persisted; custom dual keywords and collision migration; independent image fields; enabled/disabled/custom image/explicit blanks round trips; runtime exclusion")
}
'''


def main() -> None:
    static_wiring_checks()
    java, lib, std = compiler_tools()
    coroutines = next(lib.glob("kotlinx-coroutines-core-jvm-*.jar"), None)
    if coroutines is None:
        raise RuntimeError("Kotlin test toolchain requires kotlinx-coroutines-core-jvm")
    # Keep Windows generated class paths below MAX_PATH in deeply nested checkouts.
    temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(REPO.parent.parent)))
    with tempfile.TemporaryDirectory(prefix=".quote-ui-", dir=temp_root) as td:
        tmp = Path(td)
        jsonjar = Path(os.environ["JSON_JAR"]) if os.environ.get("JSON_JAR") else tmp / "json-20240303.jar"
        if not jsonjar.exists():
            urllib.request.urlretrieve("https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar", jsonjar)
        runtime = (ROOT / "hooks/items/quoteai/QuoteAiRuntime.kt").read_text(encoding="utf-8")
        facade = "package t.mma.hooks.items.quoteai\nimport java.io.File\nimport android.content.Context\n" + runtime[runtime.index("internal object QuoteAiFiles {"):]
        sources = archive_stubs() | ui_stubs() | registry_stubs() | {"Main.kt": MAIN, "Aggregation.kt": aggregate_stubs(), "ProductionFiles.kt": facade}
        sources["Context.kt"] = sources["Context.kt"].replace(
            ' val applicationContext:Context get()=this',
            ' val packageManager=android.content.pm.PackageManager()\n val applicationContext:Context get()=this')
        for name, code in sources.items():
            (tmp / name).write_text(code, encoding="utf-8")
        production = [ROOT / path for path in (
            "hooks/items/quoteai/QuoteAiModels.kt", "hooks/items/quoteai/QuoteAiSettingsProvider.kt", "hooks/items/quoteai/QuoteAiCache.kt",
            "hooks/items/groupautomute/GroupAutoMuteSettings.kt",
            "preferences/HchatStorage.kt", "preferences/ConversationGroupingExclusion.kt",
            "ui/FeatureSettingsProvider.kt", "ui/SimpleFeatureSettingsProvider.kt", "ui/UIRegistry.kt", "ui/FeatureToggleRegistry.kt",
            "hooks/core/FeatureRegistry.kt", "hooks/items/backgroundbeauty/MeEntryVisibility.kt", "hooks/items/backgroundbeauty/ExtraEntryVisibility.kt",
            "ui/miuix/HchatConfigBackup.kt", "ui/miuix/QuoteAiMiuixPage.kt",
        )]
        jar = tmp / "classes"
        jar.mkdir()
        compiler_args = ["-nowarn", "-no-stdlib", "-no-reflect", "-classpath",
                         os.pathsep.join(map(str, [std, jsonjar, coroutines])), "-d", str(jar),
                         *[str(tmp / name) for name in sources], *map(str, production)]
        argfile = tmp / "compiler.args"
        argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in compiler_args), encoding="utf-8")
        subprocess.run([java, "-Xmx384m", "-cp", str(lib / "*"),
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [jar, std, jsonjar, coroutines])),
                        "t.mma.ui.miuix.MainKt", str(tmp / "data")], check=True, timeout=30)
    print("PASS quote-AI wiring: enhance provider, feature registration, search terms, detail route, live enabled registry")


if __name__ == "__main__":
    main()
