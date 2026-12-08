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
        "Toast.kt": '''package android.widget
class Toast { companion object { const val LENGTH_SHORT=0; val shown=mutableListOf<String>()
 fun makeText(c:android.content.Context,text:CharSequence?,duration:Int):Toast { shown.add(text.toString()); return Toast() } }
 fun show() {} }
''',
        "Runtime.kt": '''package androidx.compose.runtime
import kotlin.reflect.KProperty
annotation class Composable
class MutableState<T>(var value:T)
fun <T> mutableStateOf(value:T)=MutableState(value)
operator fun <T> MutableState<T>.getValue(o:Any?,p:KProperty<*>)=value
operator fun <T> MutableState<T>.setValue(o:Any?,p:KProperty<*>,v:T){value=v}
object Memory { val slots=mutableListOf<Any?>();var index=0;fun reset(){slots.clear();index=0} }
@Suppress("UNCHECKED_CAST") fun <T> remember(vararg keys:Any?,calculation:()->T):T {
 val index=Memory.index++;if(index==Memory.slots.size)Memory.slots.add(calculation());return Memory.slots[index] as T
}
''',
        "Modifier.kt": '''package androidx.compose.ui
open class Modifier { companion object:Modifier() }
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
''',
        "Lazy.kt": '''package androidx.compose.foundation.lazy
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.PaddingValues
class LazyListState
fun rememberLazyListState()=LazyListState()
class LazyListScope {fun item(content:()->Unit){content()}}
fun LazyColumn(modifier:Modifier,state:LazyListState,contentPadding:PaddingValues,content:LazyListScope.()->Unit){LazyListScope().content()}
''',
        "Surface.kt": '''package androidx.compose.foundation
fun androidx.compose.ui.Modifier.background(color:Any)=this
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
object FontWeight {val Medium=1}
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
 t.mma.ui.miuix.Ui.inputs["API 密钥"]=onValueChange;t.mma.ui.miuix.Ui.masked=visualTransformation is PasswordVisualTransformation
}
''',
        "Miuix.kt": '''package top.yukonga.miuix.kmp.basic
import androidx.compose.ui.Modifier
class MiuixScrollBehavior {val nestedScrollConnection=Any()}
fun Text(text:String,color:Any,fontWeight:Any?=null,fontSize:Any?=null,modifier:Modifier=Modifier){}
fun SmallTitle(text:String){}
''',
        "Theme.kt": '''package top.yukonga.miuix.kmp.theme
object MiuixTheme {val colorScheme=Colors()}
class Colors {val onSurface=1;val onSurfaceVariantSummary=2;val secondaryVariant=3;val primary=4}
''',
        "Page.kt": '''package t.mma.ui.miuix
import androidx.compose.foundation.layout.PaddingValues
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
internal data class PopupChoice<T>(val label:String,val value:T)
object Ui {
 val inputs=linkedMapOf<String,(String)->Unit>();val switches=linkedMapOf<String,(Boolean)->Unit>();val choices=linkedMapOf<String,List<String>>()
 var primary:(()->Unit)?=null;var masked:Boolean?=null
 fun clear(){inputs.clear();switches.clear();choices.clear();primary=null;masked=null}
}
fun PageScaffold(title:String,largeTitle:String,scrollBehavior:MiuixScrollBehavior,bottomBar:()->Unit,content:(PaddingValues)->Unit){bottomBar();content(PaddingValues())}
fun BottomActionBar(primaryText:String,onPrimaryClick:()->Unit,secondaryText:String?=null,onSecondaryClick:(()->Unit)?=null){if(primaryText=="保存设置")Ui.primary=onPrimaryClick}
fun SettingsCard(content:()->Unit){content()}
fun SwitchRow(checked:Boolean,title:String,summary:String,enabled:Boolean=true,onCheckedChange:(Boolean)->Unit){Ui.switches[title]=onCheckedChange}
fun InputRow(title:String,summary:String,value:String,minLines:Int=1,onValueChange:(String)->Unit){Ui.inputs[title]=onValueChange}
internal fun PopupChoiceRow(title:String,summary:String,options:List<PopupChoice<String>>,currentValue:String,onValueChanged:(String)->Unit){Ui.choices[title]=options.map{it.value}}
''',
        "QuoteFeature.kt": '''package t.mma.hooks.items.quoteai
class QuoteAiFeature {companion object {const val ID="quote_ai"}}
''',
    }


def registry_stubs() -> dict[str, str]:
    registry = (ROOT / "ui/FeatureToggleRegistry.kt").read_text(encoding="utf-8")
    classes = {}
    for path in (ROOT / "hooks/items").rglob("*.kt"):
        text = path.read_text(encoding="utf-8")
        package = re.search(r"^package (\S+)", text)
        if package:
            for name in re.findall(r"(?:object|class) (\w+)", text):
                classes[package[1] + "." + name] = text
    references = dict(re.findall(r"import ([\w.]+\.(\w+))", registry))
    for full in classes:
        if full in registry:
            references[full] = full.rsplit(".", 1)[1]
    sources = {}
    for full, name in references.items():
        if not full.startswith("t.mma.hooks.items.") or name in ("MeEntryVisibility", "ExtraEntryVisibility", "QuoteAiFeature", "QuoteAiSettings"):
            continue
        members = []
        feature_type = "Feature" in name
        for attr in set(re.findall(re.escape(name) + r"\.(\w+)", registry)):
            if attr in ("enabled", "isEnabled"):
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
    for term in ("#豆包", "触发关键词", "API密钥", "图片协议", "改图要求", "Gemini"):
        assert term in terms
    assert "QuoteAiSettings.isEnabled(context)" in (ROOT / "ui/FeatureToggleRegistry.kt").read_text(encoding="utf-8")
    assert "长按" not in ui and "消息菜单" not in ui
    assert "padding.calculateBottomPadding() + 12.dp" in ui
    assert "nestedScroll(scrollBehavior.nestedScrollConnection)" in ui


MAIN = r'''package t.mma.ui.miuix
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Memory
import java.io.File
import java.util.zip.ZipFile
import org.json.JSONObject
import t.mma.hooks.items.quoteai.*
import t.mma.preferences.HchatStorage as Store
import t.mma.ui.*
fun main(args:Array<String>){
 val base=File(args[0]);val context=Context(File(base,"source"),"com.quote.source")
 val prefs=Store.preferences(context,QuoteAiSettings.PREFS_NAME)
 val provider=QuoteAiSettingsProvider()
 check(provider.featureId()=="quote_ai" && provider.category()==FeatureSettingsProvider.CATEGORY_ENHANCE)
 check(provider.isNewFeature() && "#豆包" in provider.subtitle())
 check(!QuoteAiSettings.isEnabled(context) && QuoteAiSettings.keyword(context)=="#豆包")
 check(!FeatureToggleRegistry.isEnabled(context,QuoteAiFeature.ID))
 val installed=t.mma.hooks.core.FeatureRegistry.createDefaultManager().features
 check(installed.count{it is QuoteAiFeature}==1)
 UIRegistry.get().registerProvider(provider){FeatureToggleRegistry.isEnabled(context,provider.featureId())}
 val enabledGroup=FeatureGroupEntry("已开启功能",emptyList())
 check(refreshedFeatureGroup(enabledGroup).providers.isEmpty())
 fun render(){Memory.index=0;Ui.clear();QuoteAiMiuixPage(context,provider,{})}
 render();check(Ui.inputs.isEmpty() && Ui.choices.isEmpty() && Ui.primary==null)
 io.fastkv.FastKV.failName=QuoteAiSettings.PREFS_NAME;io.fastkv.FastKV.failOnce=true
 Ui.switches.getValue("引用问 AI")(true);check(!QuoteAiSettings.isEnabled(context))
 render();check(Ui.inputs.isEmpty())
 Ui.switches.getValue("引用问 AI")(true)
 check(QuoteAiSettings.isEnabled(context) && FeatureToggleRegistry.isEnabled(context,QuoteAiFeature.ID))
 check(refreshedFeatureGroup(enabledGroup).providers.single()===provider)
 check(enabledFeatureProviders(listOf(provider,provider)).size==1)
 render();check(Ui.masked==true)
 check(Ui.choices.getValue("聊天协议")==listOf("openai_chat","openai_responses","anthropic","gemini"))
 check(Ui.choices.getValue("图片协议")==listOf("openai_images","gemini"))
 Ui.switches.getValue("显示密钥")(true);render();check(Ui.masked==false)
 val invalidBefore=prefs.all
 Ui.primary!!.invoke();check(prefs.all==invalidBefore);check(Toast.shown.last().contains("站点"))
 Ui.inputs.getValue("API 站点")("https://quote.example/v1")
 Ui.inputs.getValue("API 密钥")("  quote-test-secret  ")
 Ui.inputs.getValue("聊天模型")("  vision-test  ")
 Ui.inputs.getValue("触发关键词")("  #测试  ")
 Ui.inputs.getValue("请求超时（秒）")("0")
 Ui.primary!!.invoke();check(prefs.all==invalidBefore);check(Toast.shown.last().contains("1–900"))
 Ui.inputs.getValue("请求超时（秒）")("180")
 io.fastkv.FastKV.failName=QuoteAiSettings.PREFS_NAME;io.fastkv.FastKV.failOnce=true
 Ui.primary!!.invoke();check(prefs.all==invalidBefore);check(Toast.shown.last().contains("保存失败"))
 Ui.primary!!.invoke()
 val expected=QuoteAiConfig(baseUrl="https://quote.example/v1",apiKey="quote-test-secret",model="vision-test",timeoutSeconds=180)
 check(QuoteAiSettings.load(context)==expected && QuoteAiSettings.keyword(context)=="#测试")
 check(QuoteAiSettings.isEnabled(context))
 check(Toast.shown.last().contains("已保存"))
 // Boundary validation runs the production function with each supported protocol.
 for(protocol in listOf("openai_chat","openai_responses","anthropic","gemini")){
  for(imageProtocol in listOf("openai_images","gemini")){
   check(quoteAiSettingsValidationError("#AI",expected.copy(protocol=protocol,imageProtocol=imageProtocol),"1")==null)
   check(quoteAiSettingsValidationError("#AI",expected.copy(protocol=protocol,imageProtocol=imageProtocol),"900")==null)
  }
 }
 for(url in listOf("", "ftp://quote.example", "https://", "https://user:secret@quote.example", "https://quote.example/#fragment", "https://quote .example", "https://quote.example:99999")){
  check(quoteAiSettingsValidationError("#AI",expected.copy(baseUrl=url),"120")!=null)
 }
 for(url in listOf("http://127.0.0.1:8080/v1", "https://quote.example/api/v1?tenant=one")){
  check(quoteAiSettingsValidationError("#AI",expected.copy(baseUrl=url),"120")==null)
 }
 for(keyword in listOf("", " ", "#A B", "#A\nB"))check(quoteAiSettingsValidationError(keyword,expected,"120")!=null)
 for(timeout in listOf("0","901","no","1.5","999999999999"))check(quoteAiSettingsValidationError("#AI",expected,timeout)!=null)
 check(quoteAiSettingsValidationError("#AI",expected.copy(apiKey=" "),"120")!=null)
 check(quoteAiSettingsValidationError("#AI",expected.copy(model=" "),"120")!=null)
 check(quoteAiSettingsValidationError("#AI",expected.copy(protocol="unknown"),"120")!=null)
 check(quoteAiSettingsValidationError("#AI",expected.copy(imageProtocol="unknown"),"120")!=null)
 check(Store.isBackupPreference(context,QuoteAiSettings.PREFS_NAME))
 check(QuoteAiSettings.PREFS_NAME in Store.backupPreferenceNames(context))
 val runtimeName="Hchat_quote_ai_test_runtime"
 Store.runtimePreferences(context,runtimeName).edit().putString("pending","ignore").commit()
 val archive=File(base,"quote.zip")
 val exported=HchatConfigBackup.exportToUri(context,Uri(archive))
 check(exported.stores==1 && exported.items==10)
 ZipFile(archive).use { zip ->
  val manifest=JSONObject(zip.getInputStream(zip.getEntry("config.json")).reader().readText())
  check(manifest.getJSONObject("prefs").has(QuoteAiSettings.PREFS_NAME))
  check(!manifest.getJSONObject("prefs").has(runtimeName))
 }
 val restored=Context(File(base,"restored"),"com.quote.restored")
 HchatConfigBackup.importFromUri(restored,Uri(archive))
 check(QuoteAiSettings.load(restored)==expected && QuoteAiSettings.keyword(restored)=="#测试" && QuoteAiSettings.isEnabled(restored))
 Ui.switches.getValue("引用问 AI")(false);check(!QuoteAiSettings.isEnabled(context))
 check(!FeatureToggleRegistry.isEnabled(context,QuoteAiFeature.ID) && refreshedFeatureGroup(enabledGroup).providers.isEmpty())
 render();check(Ui.inputs.isEmpty() && Ui.choices.isEmpty() && Ui.primary==null)
 check(QuoteAiSettings.load(context)==expected)
 // Disabled state and deliberately nondefault image settings also survive a round trip.
 val imageConfig=expected.copy(protocol="anthropic",imageProtocol="gemini",imageModel="gemini-image-test",systemPrompt="简洁回答\n保留引用语义",timeoutSeconds=900)
 QuoteAiSettings.save(context,imageConfig)
 HchatConfigBackup.exportToUri(context,Uri(archive));HchatConfigBackup.importFromUri(restored,Uri(archive))
 check(QuoteAiSettings.load(restored)==imageConfig && !QuoteAiSettings.isEnabled(restored))
 check(QuoteAiSettings.keyword(restored)=="#测试")
 println("PASS quote-AI production page: hidden/visible controls; masked/show key; live toggle; all protocol choices; validation; normalized save; 10-field automatic backup round trips (enabled/disabled/custom image); runtime exclusion")
}
'''


def main() -> None:
    static_wiring_checks()
    java, lib, std = compiler_tools()
    # Keep Windows generated class paths below MAX_PATH in deeply nested checkouts.
    temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(REPO.parent.parent)))
    with tempfile.TemporaryDirectory(prefix=".quote-ui-", dir=temp_root) as td:
        tmp = Path(td)
        jsonjar = Path(os.environ["JSON_JAR"]) if os.environ.get("JSON_JAR") else tmp / "json-20240303.jar"
        if not jsonjar.exists():
            urllib.request.urlretrieve("https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar", jsonjar)
        sources = archive_stubs() | ui_stubs() | registry_stubs() | {"Main.kt": MAIN, "Aggregation.kt": aggregate_stubs()}
        for name, code in sources.items():
            (tmp / name).write_text(code, encoding="utf-8")
        production = [ROOT / path for path in (
            "hooks/items/quoteai/QuoteAiModels.kt", "hooks/items/quoteai/QuoteAiSettingsProvider.kt",
            "preferences/HchatStorage.kt", "preferences/ConversationGroupingExclusion.kt",
            "ui/FeatureSettingsProvider.kt", "ui/SimpleFeatureSettingsProvider.kt", "ui/UIRegistry.kt", "ui/FeatureToggleRegistry.kt",
            "hooks/core/FeatureRegistry.kt", "hooks/items/backgroundbeauty/MeEntryVisibility.kt", "hooks/items/backgroundbeauty/ExtraEntryVisibility.kt",
            "ui/miuix/HchatConfigBackup.kt", "ui/miuix/QuoteAiMiuixPage.kt",
        )]
        jar = tmp / "classes"
        jar.mkdir()
        compiler_args = ["-nowarn", "-no-stdlib", "-no-reflect", "-classpath",
                         os.pathsep.join(map(str, [std, jsonjar])), "-d", str(jar),
                         *[str(tmp / name) for name in sources], *map(str, production)]
        argfile = tmp / "compiler.args"
        argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in compiler_args), encoding="utf-8")
        subprocess.run([java, "-Xmx384m", "-cp", str(lib / "*"),
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
        subprocess.run([java, "-cp", os.pathsep.join(map(str, [jar, std, jsonjar])),
                        "t.mma.ui.miuix.MainKt", str(tmp / "data")], check=True, timeout=30)
    print("PASS quote-AI wiring: enhance provider, feature registration, search terms, detail route, live enabled registry")


if __name__ == "__main__":
    main()
