"""Compile and execute the production message-menu aggregate settings page with narrow UI stubs.

This test never changes production files and does not run Gradle or Android.
It exercises the exact MessageMenuAggregateMiuixPage.kt and Settings.kt sources.
"""
from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java"


def compiler_tools() -> tuple[str, Path, Path]:
    java_home = os.environ.get("JAVA_HOME")
    java = str(Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")) if java_home else shutil.which("java")
    candidates = [Path(os.environ["KOTLIN_LIB_DIR"])] if os.environ.get("KOTLIN_LIB_DIR") else []
    candidates.append(Path("/tmp/pl-kotlin-libs"))
    for ancestor in ROOT.parents:
        toolchain = ancestor / ".toolchain"
        if toolchain.is_dir():
            if not java:
                java = next((str(p) for p in toolchain.glob("jdk*/bin/java.exe")), None)
            candidates.extend(p.parent for p in toolchain.glob("gradle-home/wrapper/dists/gradle/*/gradle-*/lib/kotlin-compiler-embeddable-*.jar"))
    for lib in candidates:
        std = next(lib.glob("kotlin-stdlib-[0-9]*.jar"), None)
        if std and java:
            return java, lib, std
    raise RuntimeError("Set JAVA_HOME / KOTLIN_LIB_DIR or provide the repository toolchain")


STUBS = {
    "Context.kt": r'''package android.content

interface SharedPreferences {
    fun getBoolean(key:String, defaultValue:Boolean):Boolean
    fun getString(key:String, defaultValue:String?):String? = defaultValue
    fun contains(key:String):Boolean
    fun edit():Editor
    interface Editor {
        fun putBoolean(key:String,value:Boolean):Editor
        fun putString(key:String,value:String?):Editor = this
        fun remove(key:String):Editor
        fun commit():Boolean
    }
}
class PackageInfo(var versionName:String, var versionCode:Int)
class PackageManager {
    var versionName="8.0.80"; var versionCode=3220
    var throwOnRead=false
    fun getPackageInfo(name:String, flags:Int):PackageInfo {
        check(!throwOnRead) { "package info unavailable" }
        check(name=="com.tencent.mm")
        return PackageInfo(versionName,versionCode)
    }
}
open class Context { val packageManager=PackageManager() }
''',
    "Toast.kt": r'''package android.widget
class Toast private constructor() {
    companion object {
        const val LENGTH_SHORT=0
        val shown=mutableListOf<String>()
        fun makeText(context:android.content.Context,text:CharSequence?,duration:Int):Toast {
            shown += text.toString(); return Toast()
        }
    }
    fun show() {}
}
''',
    "Storage.kt": r'''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences

class TestPreferences:SharedPreferences,SharedPreferences.Editor {
    var value=true
    val strings=linkedMapOf<String,String?>()
    var commitMode=CommitMode.SUCCESS
    enum class CommitMode { SUCCESS, FALSE, THROW }
    enum class WriteMode { STAGED, IMMEDIATE }
    var writeMode=WriteMode.STAGED
    val commitModes=java.util.ArrayDeque<CommitMode>()
    val throwingStringWrites=mutableSetOf<Int>()
    var throwAfterStringWrite=false
    var stringWrites=0
    var commits=0
    override fun getBoolean(key:String,defaultValue:Boolean)=if(key=="message_menu_aggregate_enable") value else defaultValue
    override fun getString(key:String,defaultValue:String?)=if(strings.containsKey(key)) strings[key] else defaultValue
    override fun contains(key:String)=key=="message_menu_aggregate_enable" || strings.containsKey(key)
    override fun edit():SharedPreferences.Editor=if(writeMode==WriteMode.IMMEDIATE) this else EditorImpl(this)
    private fun stringWrite(change:()->Unit) {
        val fails=throwingStringWrites.remove(++stringWrites)
        if(fails && !throwAfterStringWrite) error("string write exploded at $stringWrites")
        change()
        if(fails) error("string write exploded at $stringWrites")
    }
    private fun finishCommit(save:()->Unit):Boolean {
        commits++
        return when(if(commitModes.isEmpty()) commitMode else commitModes.removeFirst()) {
            CommitMode.SUCCESS -> { save(); true }
            CommitMode.FALSE -> false
            CommitMode.THROW -> error("commit exploded")
        }
    }
    override fun putBoolean(key:String,value:Boolean):SharedPreferences.Editor {
        check(key=="message_menu_aggregate_enable"); this.value=value; return this
    }
    override fun putString(key:String,value:String?):SharedPreferences.Editor {
        stringWrite { if(value==null) strings.remove(key) else strings[key]=value }; return this
    }
    override fun remove(key:String):SharedPreferences.Editor=putString(key,null)
    override fun commit():Boolean=finishCommit {}
    fun reset(mode:WriteMode=WriteMode.STAGED) {
        value=true; strings.clear(); commitMode=CommitMode.SUCCESS; writeMode=mode
        commitModes.clear(); throwingStringWrites.clear(); throwAfterStringWrite=false; stringWrites=0; commits=0
    }
    class EditorImpl(private val owner:TestPreferences):SharedPreferences.Editor {
        private var next:Boolean?=null
        private val nextStrings=linkedMapOf<String,String?>()
        override fun putBoolean(key:String,value:Boolean):SharedPreferences.Editor {
            check(key=="message_menu_aggregate_enable")
            next=value; return this
        }
        override fun putString(key:String,value:String?):SharedPreferences.Editor {
            owner.stringWrite { nextStrings[key]=value }; return this
        }
        override fun remove(key:String):SharedPreferences.Editor=putString(key,null)
        override fun commit():Boolean=owner.finishCommit {
            next?.let { owner.value=it }
            for((key,value) in nextStrings) {
                if(value==null) owner.strings.remove(key) else owner.strings[key]=value
            }
        }
    }
}
object HchatStorage {
    val prefs=TestPreferences()
    fun preferences(context:Context,name:String):SharedPreferences=prefs
}
''',
    "Log.kt": r'''package t.mma.utils
object HLog {
    val errors=mutableListOf<Pair<String,Throwable?>>()
    fun e(message:String,error:Throwable?=null){errors += message to error}
}
''',
    "MenuApi.kt": r'''package t.mma.hooks.api.message
object SingleMessageMenuAggregateApi { const val GROUP_TITLE="Hchat" }
''',
    "FeatureSettings.kt": r'''package t.mma.ui
open class FeatureSettingsProvider {
    companion object { const val CATEGORY_ENHANCE="enhance" }
    fun title()="消息长按菜单项合并展示"
}
open class SimpleFeatureSettingsProvider(
    id:String,title:String,summary:String,category:String,enabled:Boolean
):FeatureSettingsProvider()
''',
    "Runtime.kt": r'''package androidx.compose.runtime
import kotlin.reflect.KProperty
annotation class Composable
class MutableState<T>(var value:T)
fun <T> mutableStateOf(value:T)=MutableState(value)
operator fun <T> MutableState<T>.getValue(receiver:Any?,property:KProperty<*>)=value
operator fun <T> MutableState<T>.setValue(receiver:Any?,property:KProperty<*>,next:T){value=next}
object Memory {
    private val slots=mutableMapOf<Int,Pair<List<Any?>,Any?>>()
    var index=0
    fun begin(){index=0}
    fun reset(){slots.clear();index=0}
    @Suppress("UNCHECKED_CAST")
    fun <T> remember(vararg keys:Any?, factory:()->T):T {
        val slot=index++; val key=keys.toList(); val old=slots[slot]
        if(old==null || old.first!=key) slots[slot]=key to factory()
        return slots.getValue(slot).second as T
    }
}
@Suppress("UNCHECKED_CAST")
fun <T> remember(vararg keys:Any?,calculation:()->T):T=Memory.remember(*keys,factory=calculation)
''',
    "Modifier.kt": r'''package androidx.compose.ui
open class Modifier { companion object:Modifier() }
''',
    "Units.kt": r'''package androidx.compose.ui.unit
data class Dp(val value:Int) { operator fun plus(other:Dp)=Dp(value+other.value) }
val Int.dp get()=Dp(this)
''',
    "Layout.kt": r'''package androidx.compose.foundation.layout
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
class PaddingValues(val top:Dp=Dp(0),val bottom:Dp=Dp(0)) {
    fun calculateTopPadding()=top
    fun calculateBottomPadding()=bottom
}
fun Modifier.fillMaxSize()=this
''',
    "Lazy.kt": r'''package androidx.compose.foundation.lazy
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.PaddingValues
class LazyListState
fun rememberLazyListState()=LazyListState()
class LazyListScope { fun item(key:Any?=null,content:()->Unit){content()} }
fun LazyColumn(modifier:Modifier,state:LazyListState,contentPadding:PaddingValues,content:LazyListScope.()->Unit){LazyListScope().content()}
''',
    "Scroll.kt": r'''package androidx.compose.ui.input.nestedscroll
fun androidx.compose.ui.Modifier.nestedScroll(connection:Any)=this
''',
    "Miuix.kt": r'''package top.yukonga.miuix.kmp.basic
class MiuixScrollBehavior { val nestedScrollConnection=Any() }
fun SmallTitle(text:String){}
''',
    "Page.kt": r'''package t.mma.ui.miuix
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.PaddingValues
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import android.content.Context

object Ui {
    val switches=linkedMapOf<String,(Boolean)->Unit>()
    val checked=linkedMapOf<String,Boolean>()
    val summaries=linkedMapOf<String,String>()
    val colors=linkedMapOf<String,(String)->Unit>()
    val colorValues=linkedMapOf<String,String>()
    val resets=linkedMapOf<String,()->Unit>()
    var primary:(()->Unit)?=null
    var back:(()->Unit)?=null
    var pageTitle=""
    fun clear(){switches.clear();checked.clear();summaries.clear();colors.clear();colorValues.clear();resets.clear();primary=null;back=null;pageTitle=""}
}
@Composable fun PageScaffold(
    title:String, largeTitle:String, scrollBehavior:MiuixScrollBehavior,
    onBack:(()->Unit)?=null, bottomBar:(()->Unit)?=null,
    content:(PaddingValues)->Unit
){
    Ui.pageTitle=title; Ui.back=onBack; bottomBar?.invoke(); content(PaddingValues())
}
@Composable fun BottomActionBar(primaryText:String,onPrimaryClick:()->Unit,secondaryText:String?=null,onSecondaryClick:(()->Unit)?=null){
    if(primaryText=="保存设置")Ui.primary=onPrimaryClick
    if(secondaryText=="返回")Ui.back=onSecondaryClick
}
@Composable fun SwitchRow(checked:Boolean,title:String,summary:String,enabled:Boolean=true,onCheckedChange:(Boolean)->Unit){
    Ui.checked[title]=checked;Ui.summaries[title]=summary;Ui.switches[title]=onCheckedChange
}
@Composable fun SettingsCard(content:()->Unit){content()}
@Composable fun InsetDivider(){}
@Composable fun InfoRow(title:String,summary:String){}
@Composable fun ColorPickerRow(title:String,summary:String,value:String,allowGradient:Boolean=true,onReset:(()->Unit)?=null,onValueChange:(String)->Unit){
    check(!allowGradient)
    Ui.colors[title]=onValueChange;Ui.colorValues[title]=value
    if(onReset!=null)Ui.resets[title]=onReset
}
''',
    "Main.kt": r'''package t.mma.ui.miuix
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Memory
import t.mma.preferences.HchatStorage
import t.mma.preferences.TestPreferences
import t.mma.ui.FeatureSettingsProvider
import t.mma.utils.HLog
import t.mma.hooks.items.messagemenuaggregate.MessageMenuAggregateSettings as Settings

private const val TITLE="合并展示 Hchat 菜单项"
private fun render(context:Context){
    Memory.begin(); Ui.clear()
    MessageMenuAggregateMiuixPage(context,FeatureSettingsProvider(),::back)
}
private fun back() {}
private fun checkImmediate(context:Context){
    val prefs=HchatStorage.prefs
    prefs.reset(); Memory.reset(); Toast.shown.clear()
    render(context)
    check(Ui.checked[TITLE]==true)
    check(Ui.primary==null) { "8.0.80 must not expose explicit Save" }
    check(Ui.back!=null) { "8.0.80 must retain top back" }
    check(Ui.summaries.getValue(TITLE).startsWith("开关立即保存"))
    Ui.switches.getValue(TITLE).invoke(false)
    check(!prefs.value && prefs.commits==1) { "successful immediate save" }
    render(context); check(Ui.checked[TITLE]==false)
    prefs.commitMode=TestPreferences.CommitMode.FALSE; Toast.shown.clear()
    Ui.switches.getValue(TITLE).invoke(true)
    render(context)
    check(!prefs.value && Ui.checked[TITLE]==false) { "false commit must retain old UI value" }
    check(Toast.shown.last()=="保存失败，请重试") { "false commit toast" }
    check(HLog.errors.last().first.contains("保存菜单聚合开关失败") && HLog.errors.last().second==null)
    prefs.commitMode=TestPreferences.CommitMode.THROW; Toast.shown.clear()
    Ui.switches.getValue(TITLE).invoke(true)
    render(context)
    check(!prefs.value && Ui.checked[TITLE]==false) { "throwing commit must retain old UI value" }
    check(Toast.shown.last()=="保存失败，请重试") { "throwing commit toast" }
    check(HLog.errors.last().first.contains("保存菜单聚合开关失败") && HLog.errors.last().second?.message=="commit exploded")
}
private fun checkExplicit(version:String,code:Int){
    val context=Context()
    val prefs=HchatStorage.prefs
    prefs.reset(); prefs.value=false; Toast.shown.clear()
    Memory.reset()
    context.packageManager.versionName=version; context.packageManager.versionCode=code
    render(context)
    check(Ui.colors.isEmpty()) { "other builds must not expose new appearance settings" }
    check(Ui.checked[TITLE]==false)
    check(Ui.primary!=null) { "legacy host must expose explicit Save" }
    check(Ui.back!=null) { "legacy host must expose bottom Back" }
    check(Ui.summaries.getValue(TITLE).startsWith("修改后点击底部保存设置"))
    Ui.switches.getValue(TITLE).invoke(true)
    check(!prefs.value && prefs.commits==0) { "legacy switch must remain draft-only" }
    render(context); check(Ui.checked[TITLE]==true)
    check(Ui.colors.isEmpty())
    Ui.primary!!.invoke()
    check(prefs.value && prefs.commits==1)
    check(Toast.shown.last()=="设置已保存")
}
private fun checkAppearance(writeMode:TestPreferences.WriteMode){
    val context=Context();val prefs=HchatStorage.prefs
    prefs.reset(writeMode)
    Memory.reset();render(context)
    check(Ui.colors.keys==setOf("菜单面板颜色","模块胶囊颜色","插件胶囊颜色","文字与图标颜色"))
    check(Ui.colorValues.values.all{it.isEmpty()} && prefs.commits==0)
    val keys=mapOf("菜单面板颜色" to Settings.KEY_PANEL_COLOR,"模块胶囊颜色" to Settings.KEY_MODULE_CAPSULE_COLOR,
        "插件胶囊颜色" to Settings.KEY_PLUGIN_CAPSULE_COLOR,"文字与图标颜色" to Settings.KEY_FOREGROUND_COLOR)
    for((title,key) in keys){
        Ui.colors.getValue(title)("#8012abEF");render(context)
        check(prefs.strings[key]=="#8012ABEF")
        check(Ui.colorValues[title]=="#8012abEF")
    }
    val saved=prefs.strings.toMap();val commits=prefs.commits
    Ui.colors.getValue("菜单面板颜色")("#12");render(context)
    check(prefs.strings==saved && prefs.commits==commits && Ui.colorValues["菜单面板颜色"]=="#12")
    Ui.colors.getValue("模块胶囊颜色")("#abcdef");render(context)
    check(prefs.strings[Settings.KEY_MODULE_CAPSULE_COLOR]=="#ABCDEF" && prefs.commits==commits+1)
    check(prefs.strings[Settings.KEY_PANEL_COLOR]==saved[Settings.KEY_PANEL_COLOR] && Ui.colorValues["菜单面板颜色"]=="#12")
    Ui.colors.getValue("菜单面板颜色")("#112233");render(context)
    check(prefs.strings[Settings.KEY_PANEL_COLOR]=="#112233" && prefs.commits==commits+2)
    for(mode in listOf(TestPreferences.CommitMode.FALSE,TestPreferences.CommitMode.THROW)){
        val before=prefs.strings.toMap();val beforeCommits=prefs.commits
        prefs.commitModes.addAll(listOf(mode,TestPreferences.CommitMode.SUCCESS))
        Ui.colors.getValue("菜单面板颜色")("#FFFFFF");render(context)
        check(prefs.strings==before && prefs.commits==beforeCommits+2 && Ui.colorValues["菜单面板颜色"]=="#112233")
        check(Toast.shown.last()=="保存失败，请重试" && HLog.errors.last().first.contains("保存菜单外观失败"))
        Memory.reset();render(context)
        check(Ui.colorValues["菜单面板颜色"]=="#112233") { "$writeMode: reopen must read restored preferences" }
    }
    prefs.commitMode=TestPreferences.CommitMode.SUCCESS
    Ui.resets.getValue("菜单面板颜色")();render(context)
    check(prefs.strings[Settings.KEY_PANEL_COLOR]=="" && Ui.colorValues["菜单面板颜色"]=="")
    check(prefs.strings[Settings.KEY_PLUGIN_CAPSULE_COLOR]=="#8012ABEF")
    Memory.reset();render(context)
    check(Ui.colorValues["插件胶囊颜色"]=="#8012ABEF")
    Ui.switches.getValue(TITLE)(false);render(context)
    check(Ui.colors.isEmpty())
    for(bad in listOf("red","#12","#12345G","#1234567","#123456789","#112233,#445566"))check(Settings.normalizeColor(bad)=="")
    check(Settings.normalizeColor(" #12aBcD ")=="#12ABCD")
    prefs.strings[Settings.KEY_PANEL_COLOR]="broken"
    check(Settings.appearance(prefs).panel=="")
    context.packageManager.throwOnRead=true;check(!Settings.supportsAppearance(context))
    println("PASS production appearance $writeMode: four independent palettes, alpha/normalization, incomplete drafts, false/throw real-storage and UI rollback, reset, reopen and version/switch gates")
}
private val appearanceKeys=listOf(Settings.KEY_PANEL_COLOR,Settings.KEY_MODULE_CAPSULE_COLOR,
    Settings.KEY_PLUGIN_CAPSULE_COLOR,Settings.KEY_FOREGROUND_COLOR)
private val nextAppearance=Settings.Appearance(" #112233 ","#8012abef","","#aBcDeF")
private val normalizedAppearance=Settings.Appearance("#112233","#8012ABEF","","#ABCDEF")
private data class Failure(val commit:TestPreferences.CommitMode?=null,val put:Int?=null,val after:Boolean=false)
private fun checkStorageSemantics(writeMode:TestPreferences.WriteMode){
    val prefs=HchatStorage.prefs;prefs.reset(writeMode)
    val editor=prefs.edit()
    check((editor===prefs)==(writeMode==TestPreferences.WriteMode.IMMEDIATE))
    editor.putString("probe","visible before commit")
    check(prefs.contains("probe")== (writeMode==TestPreferences.WriteMode.IMMEDIATE))
    prefs.commitMode=TestPreferences.CommitMode.FALSE
    check(!editor.commit())
    check(prefs.contains("probe")== (writeMode==TestPreferences.WriteMode.IMMEDIATE)) {
        "the FastKV fixture must expose failed writes instead of staging them"
    }
}
private fun checkAppearanceTransactions(writeMode:TestPreferences.WriteMode){
    val context=Context();val prefs=HchatStorage.prefs
    val raw=listOf(" #12abCd ","","#aBcDeF01","legacy invalid color")
    val fixtures=(0..15).map { mask -> appearanceKeys.withIndex().filter { mask and (1 shl it.index)!=0 }
        .associate { it.value to raw[it.index] } } + listOf(appearanceKeys.associateWith { "" })
    val failures=listOf(Failure(commit=TestPreferences.CommitMode.FALSE),Failure(commit=TestPreferences.CommitMode.THROW)) +
        (1..4).flatMap { listOf(Failure(put=it),Failure(put=it,after=true)) }
    var cases=0
    for(fixture in fixtures) for(failure in failures){
        prefs.reset(writeMode);prefs.value=false;prefs.strings.putAll(fixture);prefs.strings["unrelated"]="keep exactly"
        val before=prefs.strings.toMap();val oldAppearance=Settings.appearance(prefs)
        HLog.errors.clear()
        failure.commit?.let { prefs.commitModes.addAll(listOf(it,TestPreferences.CommitMode.SUCCESS)) }
        failure.put?.let { prefs.throwingStringWrites+=it;prefs.throwAfterStringWrite=failure.after }
        val result=runCatching { Settings.setAppearance(context,nextAppearance) }
        if(failure.commit==TestPreferences.CommitMode.FALSE) check(result.getOrNull()==false)
        else check(result.exceptionOrNull()?.message==if(failure.put!=null) "string write exploded at ${failure.put}" else "commit exploded")
        check(prefs.strings==before) { "$writeMode / $fixture / $failure changed raw values or key presence: ${prefs.strings}" }
        check(!prefs.value && prefs.commits==if(failure.put==null) 2 else 1)
        check(HLog.errors.isEmpty()) { "successful rollback must not report a rollback failure" }
        val reopened=Settings.preferences(Context())
        for(key in appearanceKeys){
            check(reopened.contains(key)==fixture.containsKey(key))
            check(reopened.getString(key,null)==fixture[key])
        }
        check(Settings.appearance(reopened)==oldAppearance) { "fresh appearance must read the restored storage" }
        check(Settings.setAppearance(context,nextAppearance))
        check(Settings.appearance(Settings.preferences(Context()))==normalizedAppearance)
        check(appearanceKeys.all { prefs.contains(it) } && !prefs.value && prefs.strings["unrelated"]=="keep exactly")
        cases++
    }
    println("PASS production appearance $writeMode: $cases failure/retry cases, all 16 presence masks plus empty values, raw legacy strings, commit false/throw, every partial put before/after failure, untouched switch/other keys, fresh reads")
}
private fun checkRollbackFailures(writeMode:TestPreferences.WriteMode){
    val prefs=HchatStorage.prefs;val context=Context()
    for(mode in listOf(TestPreferences.CommitMode.FALSE,TestPreferences.CommitMode.THROW)){
        prefs.reset(writeMode);HLog.errors.clear()
        prefs.commitModes.addAll(listOf(TestPreferences.CommitMode.FALSE,mode))
        check(!Settings.setAppearance(context,nextAppearance) && prefs.commits==2)
        check(HLog.errors.single().first.contains("回滚菜单外观配置失败"))
        check((HLog.errors.single().second!=null)==(mode==TestPreferences.CommitMode.THROW))
    }
    prefs.reset(writeMode);HLog.errors.clear()
    val before=appearanceKeys.associateWith { "#556677" };prefs.strings.putAll(before)
    prefs.commitModes.add(TestPreferences.CommitMode.FALSE);prefs.throwingStringWrites+=6
    check(!Settings.setAppearance(context,nextAppearance) && prefs.commits==2 && prefs.stringWrites==8)
    check(HLog.errors.single().first.contains("回滚菜单外观配置失败: ${Settings.KEY_MODULE_CAPSULE_COLOR}"))
    check(HLog.errors.single().second?.message=="string write exploded at 6")
    for(key in appearanceKeys.filter { it!=Settings.KEY_MODULE_CAPSULE_COLOR }) check(prefs.strings[key]==before[key])
    println("PASS production appearance $writeMode: rollback commit false/throw and individual restore failure emit HLog errors; remaining keys and final commit are still attempted")
}
fun main(){
    val context=Context()
    checkImmediate(context)
    checkExplicit("8.0.78",3180); checkExplicit("8.0.80",3219); checkExplicit("8.0.81",3220)
    for(mode in TestPreferences.WriteMode.values()){
        checkStorageSemantics(mode)
        checkAppearance(mode)
        checkAppearanceTransactions(mode)
        checkRollbackFailures(mode)
    }
    println("PASS production menu settings UI: 8.0.80 immediate success/false/throw preserve UI and show failure Toast; no bottom Save; top Back")
    println("PASS production menu settings UI: 8.0.78/3180, 8.0.80/3219 and 8.0.81/3220 retain explicit Save and success Toast")
}
''',
}


def main() -> None:
    java, lib, std = compiler_tools()
    production = [
        SRC / "t/mma/hooks/items/messagemenuaggregate/MessageMenuAggregateSettings.kt",
        SRC / "t/mma/ui/miuix/MessageMenuAggregateMiuixPage.kt",
    ]
    with tempfile.TemporaryDirectory(prefix="menu-settings-ui-", dir=os.environ.get("HCHAT_TEST_TMP")) as td:
        root=Path(td)
        for name,text in STUBS.items(): (root/name).write_text(text,encoding="utf-8")
        classes=root/"classes"; classes.mkdir()
        args=[java,"-Xmx384m","-cp",str(lib/"*"),"org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
              "-nowarn","-no-stdlib","-no-reflect","-classpath",str(std),"-d",str(classes),
              *[str(root/name) for name in STUBS],*[str(path) for path in production]]
        subprocess.run(args,check=True,timeout=90)
        subprocess.run([java,"-cp",os.pathsep.join((str(classes),str(std))),
                        "t.mma.ui.miuix.MainKt"],check=True,timeout=30)
    print("PASS production MessageMenuAggregateMiuixPage.kt + Settings.kt compile with narrow Compose/Android signatures")
    # The existing release-CI entry owns every related regression, so new
    # suites cannot silently remain local-only when the workflow is unchanged.
    for name in ("test_message_menu_icon_source.py", "test_message_menu_aggregate_insert.py",
                  "test_message_menu_extension_ui.py", "test_message_menu_popup_route.py",
                  "test_message_menu_extension_sdk.py", "test_message_menu_capsule_dialog.py"):
        subprocess.run([__import__("sys").executable, "-B", str(Path(__file__).with_name(name))],
                       check=True, timeout=360)


if __name__ == "__main__":
    main()
