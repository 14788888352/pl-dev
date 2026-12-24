"""Execute the complete production extension settings page with narrow UI ports.

Checks real page branches, rendered modifier alpha/shape, draft/save/failure,
choices, and back ownership. SDK/Compose ABI compilation is a separate check.
"""
from pathlib import Path
import importlib.util
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java"
spec = importlib.util.spec_from_file_location("menu_settings_fixture", Path(__file__).with_name("test_message_menu_settings_ui.py"))
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)
STUBS = dict(base.STUBS)
STUBS["Runtime.kt"] = STUBS["Runtime.kt"].replace("annotation class Composable", "@Target(AnnotationTarget.FUNCTION,AnnotationTarget.TYPE) annotation class Composable")
STUBS["Context.kt"] = STUBS["Context.kt"].replace("    fun edit():Editor", "    fun getInt(key:String,defaultValue:Int):Int\n    fun edit():Editor").replace(
    "        fun putBoolean(key:String,value:Boolean):Editor", "        fun putBoolean(key:String,value:Boolean):Editor\n        fun putInt(key:String,value:Int):Editor")
STUBS["Storage.kt"] = '''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
class TestPreferences:SharedPreferences {
 var enabled=false;var columns=5;var rows=3;var commits=0;var mode=0
 override fun getBoolean(k:String,d:Boolean)=enabled
 override fun contains(key:String)=false
 override fun getInt(k:String,d:Int)=if(k=="message_menu_extension_columns")columns else rows
 override fun edit()=Editor(this)
 class Editor(val p:TestPreferences):SharedPreferences.Editor {
  var e=p.enabled;var c=p.columns;var r=p.rows
  override fun putBoolean(k:String,v:Boolean):SharedPreferences.Editor {e=v;return this}
  override fun putInt(k:String,v:Int):SharedPreferences.Editor {if(k=="message_menu_extension_columns")c=v else r=v;return this}
  override fun remove(key:String):SharedPreferences.Editor=this
  override fun commit():Boolean {p.commits++;if(p.mode==2)error("commit exploded");if(p.mode==1)return false;p.enabled=e;p.columns=c;p.rows=r;return true}
 }
}
object HchatStorage {val prefs=TestPreferences();fun preferences(c:Context,n:String):SharedPreferences=prefs}
'''
STUBS["Log.kt"] = STUBS["Log.kt"].replace("    fun e(", "    fun i(message:String){}\n    fun e(")
STUBS["Modifier.kt"] = '''package androidx.compose.ui
open class Modifier(val operations:List<String> = emptyList()) {
 fun mark(s:String)=Modifier(operations+s);companion object:Modifier()
}
object Alignment {val Center=Any()}
'''
STUBS["Units.kt"] = '''package androidx.compose.ui.unit
data class Dp(val value:Float) {operator fun plus(x:Dp)=Dp(value+x.value);operator fun times(x:Float)=Dp(value*x)}
val Int.dp get()=Dp(toFloat());val Int.sp get()=this
'''
STUBS["Layout.kt"] = '''package androidx.compose.foundation.layout
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
class PaddingValues(val top:Dp=Dp(0f),val bottom:Dp=Dp(0f)) {fun calculateTopPadding()=top;fun calculateBottomPadding()=bottom}
fun Modifier.fillMaxSize()=mark("fillMaxSize")
fun Modifier.fillMaxWidth(fraction:Float=1f)=mark("fillMaxWidth:$fraction")
fun Modifier.widthIn(max:Dp)=mark("widthIn:${max.value}")
fun Modifier.heightIn(max:Dp)=mark("heightIn:${max.value}")
fun Modifier.padding(all:Dp)=this
fun Modifier.padding(horizontal:Dp=Dp(0f),vertical:Dp=Dp(0f))=this
fun Modifier.windowInsetsPadding(w:WindowInsets)=this
fun Modifier.imePadding()=this
class WindowInsets {companion object{val safeDrawing=WindowInsets()}}
class ColumnScope {fun Modifier.weight(weight:Float,fill:Boolean=true)=this}
class RowScope {fun Modifier.weight(weight:Float)=this}
class BoxWithConstraintsScope {val maxHeight=Dp(800f)}
object Arrangement {fun spacedBy(d:Dp)=Any()}
fun BoxWithConstraints(modifier:Modifier,contentAlignment:Any,content:BoxWithConstraintsScope.()->Unit){
 t.mma.ui.miuix.Ui.boxes+=modifier.operations;BoxWithConstraintsScope().content()}
fun Column(modifier:Modifier,content:ColumnScope.()->Unit){t.mma.ui.miuix.Ui.columns+=modifier.operations;ColumnScope().content()}
fun Row(modifier:Modifier,horizontalArrangement:Any,content:RowScope.()->Unit){RowScope().content()}
'''
STUBS["Foundation.kt"] = '''package androidx.compose.foundation
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.interaction.MutableInteractionSource
fun Modifier.background(color:Color)=mark("background:${color.name}:${color.alpha}")
fun Modifier.verticalScroll(state:Any)=mark("scroll")
fun rememberScrollState()=Any()
fun Modifier.clickable(interactionSource:MutableInteractionSource,indication:Any?,onClick:()->Unit):Modifier {
 t.mma.ui.miuix.Ui.clicks+=onClick;return mark("clickable")}
'''
STUBS["Interaction.kt"] = '''package androidx.compose.foundation.interaction
class MutableInteractionSource
'''
STUBS["Shape.kt"] = '''package androidx.compose.foundation.shape
class RoundedCornerShape(val radius:androidx.compose.ui.unit.Dp)
'''
STUBS["Clip.kt"] = '''package androidx.compose.ui.draw
fun androidx.compose.ui.Modifier.clip(shape:androidx.compose.foundation.shape.RoundedCornerShape)=mark("clip:${shape.radius.value}")
'''
STUBS["Color.kt"] = '''package androidx.compose.ui.graphics
data class Color(val name:String,val alpha:Float=1f) {fun copy(alpha:Float)=Color(name,alpha);companion object{val Black=Color("black")}}
'''
STUBS["Font.kt"] = '''package androidx.compose.ui.text.font
object FontWeight {val Medium=Any()}
'''
STUBS["Theme.kt"] = '''package top.yukonga.miuix.kmp.theme
import androidx.compose.ui.graphics.Color
object MiuixTheme {val colorScheme=Colors()}
class Colors {val surfaceContainerHigh=Color("card");val onSurface=Color("text")}
'''
STUBS["Miuix.kt"] += '''
fun Text(text:String,color:androidx.compose.ui.graphics.Color,fontSize:Int,fontWeight:Any,modifier:androidx.compose.ui.Modifier){}
fun TextButton(text:String,modifier:androidx.compose.ui.Modifier,onClick:()->Unit){
 if(text=="保存设置")t.mma.ui.miuix.Ui.primary=onClick
 if(text=="返回")t.mma.ui.miuix.Ui.back=onClick
}
'''
STUBS["Page.kt"] = STUBS["Page.kt"].replace('    var primary:', '''    val boxes=mutableListOf<List<String>>()
    val columns=mutableListOf<List<String>>()
    val clicks=mutableListOf<()->Unit>()
    val choices=mutableMapOf<String,(String)->Unit>()
    val values=mutableMapOf<String,String>()
    var primary:''').replace("fun clear(){switches.clear();", "fun clear(){boxes.clear();columns.clear();clicks.clear();choices.clear();values.clear();switches.clear();")
STUBS["Page.kt"] += '''
fun RegisterSettingsBackHandler(onBack:(()->Unit)?){Ui.back=onBack}
data class PopupChoice<T>(val label:String,val value:T)
fun PopupChoiceRow(title:String,summary:String,options:List<PopupChoice<String>>,currentValue:String,onValueChanged:(String)->Unit){
 Ui.choices[title]=onValueChanged;Ui.values[title]=currentValue}
'''
STUBS["Main.kt"] = '''package t.mma.ui.miuix
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Memory
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
private var backs=0
private fun render(c:Context){Memory.begin();Ui.clear();MessageMenuExtensionMiuixPage(c,FeatureSettingsProvider()){backs++}}
fun main(){
 val p=HchatStorage.prefs;val c=Context()
 render(c)
 check(Ui.boxes.single().contains("background:black:0.32"))
 check(Ui.boxes.single().none{it.contains("background:card")})
 val card=Ui.columns.single{it.contains("clip:28.0")};check(card.contains("background:card:0.88"))
 check(Ui.columns.any{it.contains("scroll")})
 check(!Ui.checked.getValue("消息菜单扩展")&&Ui.choices.isEmpty()&&p.commits==0)
 Ui.switches.getValue("消息菜单扩展")(true);render(c)
 Ui.choices.getValue("横向图标数量")("8");Ui.choices.getValue("竖向最多排数")("5");render(c)
 check(!p.enabled&&p.columns==5&&p.rows==3&&p.commits==0)
 Ui.primary!!();check(p.enabled&&p.columns==8&&p.rows==5&&p.commits==1)
 check(Toast.shown.last()=="设置已保存")
 for(mode in listOf(1,2)){p.mode=mode;Ui.choices.getValue("横向图标数量")("6");render(c);Ui.primary!!()
  check(p.columns==8&&Ui.values.getValue("横向图标数量")=="6"&&Toast.shown.last()=="保存失败，请重试")}
 val count=backs;Ui.clicks.first()();check(backs==count+1);Ui.clicks[1]();check(backs==count+1)
 Ui.back!!();check(backs==count+2)
 for(pair in listOf("8.0.78" to 3180,"8.0.80" to 3219,"8.0.81" to 3220)){
  Memory.reset();c.packageManager.versionName=pair.first;c.packageManager.versionCode=pair.second
  render(c);check(Ui.boxes.isEmpty()&&Ui.primary!=null&&Ui.back!=null)
 }
 println("PASS production extension UI: 28dp/.88 card and .32 transparent scrim; scroll; modal clicks/back; saved drafts and false/throw")
 println("PASS production extension UI: only 8.0.80/3220 popup; other builds retain explicit-save PageScaffold")
}
'''


def main():
    java, lib, std = base.compiler_tools()
    production = [SOURCE / "t/mma/ui/miuix/MessageMenuExtensionMiuixPage.kt",
                  SOURCE / "t/mma/hooks/items/messagemenuextension/MessageMenuExtensionSettings.kt",
                  SOURCE / "t/mma/hooks/items/messagemenuaggregate/MessageMenuAggregateSettings.kt"]
    with tempfile.TemporaryDirectory(prefix="menu-extension-ui-", dir=os.getenv("HCHAT_TEST_TMP")) as folder:
        root = Path(folder)
        for name, source in STUBS.items():
            (root / name).write_text(source, encoding="utf-8")
        subprocess.run([java, "-Xmx384m", "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", str(std), "-d", str(root / "classes"),
                        *[str(root / name) for name in STUBS], *map(str, production)], check=True, timeout=90)
        subprocess.run([java, "-cp", os.pathsep.join((str(root / "classes"), str(std))),
                        "t.mma.ui.miuix.MainKt"], check=True, timeout=30)


if __name__ == "__main__":
    main()
