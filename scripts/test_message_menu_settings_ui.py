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
    fun edit():Editor
    interface Editor {
        fun putBoolean(key:String,value:Boolean):Editor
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

class TestPreferences:SharedPreferences {
    var value=true
    var commitMode=CommitMode.SUCCESS
    enum class CommitMode { SUCCESS, FALSE, THROW }
    var commits=0
    override fun getBoolean(key:String,defaultValue:Boolean)=if(key=="message_menu_aggregate_enable") value else defaultValue
    override fun edit()=EditorImpl(this)
    class EditorImpl(private val owner:TestPreferences):SharedPreferences.Editor {
        private var next=owner.value
        override fun putBoolean(key:String,value:Boolean):SharedPreferences.Editor {
            check(key=="message_menu_aggregate_enable")
            next=value; return this
        }
        override fun commit():Boolean {
            owner.commits++
            return when(owner.commitMode) {
                CommitMode.SUCCESS -> { owner.value=next; true }
                CommitMode.FALSE -> false
                CommitMode.THROW -> error("commit exploded")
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
    var primary:(()->Unit)?=null
    var back:(()->Unit)?=null
    var pageTitle=""
    fun clear(){switches.clear();checked.clear();summaries.clear();primary=null;back=null;pageTitle=""}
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
''',
    "Main.kt": r'''package t.mma.ui.miuix
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Memory
import t.mma.preferences.HchatStorage
import t.mma.preferences.TestPreferences
import t.mma.ui.FeatureSettingsProvider
import t.mma.utils.HLog

private const val TITLE="合并展示 Hchat 菜单项"
private fun render(context:Context){
    Memory.begin(); Ui.clear()
    MessageMenuAggregateMiuixPage(context,FeatureSettingsProvider(),::back)
}
private fun back() {}
private fun checkImmediate(context:Context){
    val prefs=HchatStorage.prefs
    prefs.value=true; prefs.commitMode=TestPreferences.CommitMode.SUCCESS; prefs.commits=0; Toast.shown.clear()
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
    prefs.value=false; prefs.commitMode=TestPreferences.CommitMode.SUCCESS; prefs.commits=0; Toast.shown.clear()
    Memory.reset()
    context.packageManager.versionName=version; context.packageManager.versionCode=code
    render(context)
    check(Ui.checked[TITLE]==false)
    check(Ui.primary!=null) { "legacy host must expose explicit Save" }
    check(Ui.back!=null) { "legacy host must expose bottom Back" }
    check(Ui.summaries.getValue(TITLE).startsWith("修改后点击底部保存设置"))
    Ui.switches.getValue(TITLE).invoke(true)
    check(!prefs.value && prefs.commits==0) { "legacy switch must remain draft-only" }
    render(context); check(Ui.checked[TITLE]==true)
    Ui.primary!!.invoke()
    check(prefs.value && prefs.commits==1)
    check(Toast.shown.last()=="设置已保存")
}
fun main(){
    val context=Context()
    checkImmediate(context)
    checkExplicit("8.0.78",3180); checkExplicit("8.0.80",3219); checkExplicit("8.0.81",3220)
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
                 "test_message_menu_extension_sdk.py"):
        subprocess.run([__import__("sys").executable, "-B", str(Path(__file__).with_name(name))],
                       check=True, timeout=360)


if __name__ == "__main__":
    main()
