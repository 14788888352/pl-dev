"""Execute verbatim modal routing and Back code extracted from the production shell.

The backing DetailPage object must remain identical while the modal opens/closes;
unchanged AnimatedContent target retains its composed page and remembered state.
"""
from pathlib import Path
import os
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SHELL = ROOT / "app/src/main/java/t/mma/ui/miuix/MiuixSettingsPage.kt"


def main():
    source = SHELL.read_text(encoding="utf-8")
    begin = source.index("        val menuExtensionPopup80 =")
    routing = source[begin:source.index("        val readmeDialogPlugin =", begin)]
    begin = source.index("        fun handleBack() {")
    back = source[begin:source.index("        hostTag.close =", begin)]
    assert "targetState = selected," in source
    assert "val selected = detailPage.value" in source and "val menuPopup = menuExtensionModal.value" in source
    assert source.count("openFeature(DetailPage.Feature(") == 3
    assert "onBack = { menuExtensionModal.value = null }" in source
    modal = source[source.index("                        menuPopup?.let"):source.index("        } catch (throwable: Throwable) {")]
    assert "MessageMenuExtensionMiuixPage(" in modal
    details = (SHELL.parent / "MiuixSettingsPagePart02.kt").read_text(encoding="utf-8")
    types = details[details.index("internal sealed class DetailPage {"):details.index("internal fun detailPageDepth(")]
    previous = details[details.index("internal fun previousDetailPage("):details.index("internal fun filterFeatureSearchResults(")]
    group = details[details.index("internal data class FeatureGroupEntry("):details.index("/** An open/deeplink")]
    # Reuse the same production normalization/support/handles blocks as the
    # settings-shell test; this keeps the 3220 gate and legacy behavior real.
    normalization = runpy.run_path(str(Path(__file__).with_name("test_wekit_settings_shell.py")))
    stubs = {
        "Android.kt": '''package android.content
interface SharedPreferences {
 fun getString(k:String,d:String?):String?;fun contains(k:String):Boolean;fun edit():Editor
 interface Editor {fun putBoolean(k:String,v:Boolean):Editor;fun putString(k:String,v:String?):Editor;fun remove(k:String):Editor;fun commit():Boolean}
}
 class Context {var packageName="com.tencent.mm";val packageManager=Manager()}
class Manager {var name="8.0.80";var code=3220;fun getPackageInfo(n:String,f:Int)=Info(name,code)}
class Info(val versionName:String,val versionCode:Int)
''',
        "Runtime.kt": '''package androidx.compose.runtime
class State<T>(var value:T)
fun <T> mutableStateOf(v:T)=State(v)
''',
        "Storage.kt": '''package t.mma.preferences
object HchatStorage {var writes=0;fun preferences(c:android.content.Context,n:String)=Prefs()}
class Prefs:android.content.SharedPreferences {
 override fun getString(k:String,d:String?)=d;override fun contains(k:String)=false;override fun edit()=Editor()
}
class Editor:android.content.SharedPreferences.Editor {
 override fun putBoolean(k:String,v:Boolean)=this.also{HchatStorage.writes++};override fun putString(k:String,v:String?)=this.also{HchatStorage.writes++}
 override fun remove(k:String)=this.also{HchatStorage.writes++};override fun commit()=true.also{HchatStorage.writes++}
}
''',
        "Log.kt": '''package t.mma.utils
object HLog {fun e(message:String,error:Throwable?=null){}}
''',
        "Ui.kt": '''package t.mma.ui
 open class FeatureSettingsProvider(private val id:String="other") {fun featureId()=id;fun category()=CATEGORY_ENHANCE;companion object{const val CATEGORY_PRACTICAL="practical";const val CATEGORY_ENHANCE="enhance"}}
open class SimpleFeatureSettingsProvider(id:String,title:String,summary:String,category:String,enabled:Boolean)
''',
        "Settings.kt": '''package t.mma.hooks.items.messagemenuextension
object MessageMenuExtensionSettings {const val ID="message_menu_extension"}
''',
        "Api.kt": '''package t.mma.hooks.api.message
object SingleMessageMenuAggregateApi {const val GROUP_TITLE="Hchat"}
''',
    }
    stubs.update(normalization["normalization_sources"]())
    stubs["Main.kt"] = '''package t.mma.ui.miuix
import androidx.compose.runtime.mutableStateOf
import android.content.Context
import t.mma.ui.FeatureSettingsProvider
 internal fun refreshedFeatureGroup(g:FeatureGroupEntry)=g
''' + group + types + previous + '''
private class Page {fun post(f:()->Unit){f()}}
private class Registry {var handled=0;fun handle():Boolean {handled++;return true}}
private fun probe(activity:Context,initialPage:DetailPage?,popupExpected:Boolean){
''' + routing + '''
 val page=Page();val settingsBackHandlers=Registry();var consumingBack=false
 var agentExitHandler:(()->Unit)?=null;var closes=0
 fun closePage(){closes++};fun hideImeIfVisible()=false
''' + back + '''
 val original=detailPage.value
 val popup=DetailPage.Feature(FeatureSettingsProvider("message_menu_extension"))
 openFeature(popup)
 if(popupExpected){
  check(menuExtensionModal.value===popup&&detailPage.value===original)
  handleBack();check(menuExtensionModal.value==null&&detailPage.value===original)
  check(settingsBackHandlers.handled==0&&closes==0)
 } else check(menuExtensionModal.value==null&&detailPage.value===popup)
 val other=DetailPage.Feature(FeatureSettingsProvider("other"));openFeature(other)
 check(menuExtensionModal.value==null&&detailPage.value===other)
}
fun main(){
 for(pair in listOf("8.0.80" to 3220,"8.0.78" to 3180,"8.0.80" to 3219,"8.0.81" to 3220)){
  val c=Context();c.packageManager.name=pair.first;c.packageManager.code=pair.second
   for(page in listOf(null,DetailPage.Search,DetailPage.FeatureGroup(FeatureGroupEntry("增强",emptyList())))){
    probe(c,page,pair.first=="8.0.80"&&pair.second==3220)
   }
   val provider=FeatureSettingsProvider("home_side_panel")
   UIRegistry.providers=listOf(provider)
   val target=DetailPage.Feature(provider)
   val before=t.mma.preferences.HchatStorage.writes
   val normalized=normalizeOriginalPanelRoute(c,target)
   if(pair.first=="8.0.80"&&pair.second==3220){
    check(normalized is DetailPage.FeatureGroup)
    check(normalized.group.title=="美化"&&normalized.group.focusFeatureId=="home_side_panel")
    check(normalized.group.providers.single()===provider)
   } else check(normalized===target)
   check(t.mma.preferences.HchatStorage.writes==before)
  }
  val foreign=Context();foreign.packageName="other.package"
  val foreignTarget=DetailPage.Feature(FeatureSettingsProvider("home_side_panel"))
  check(normalizeOriginalPanelRoute(foreign,foreignTarget)===foreignTarget)
  check(t.mma.preferences.HchatStorage.writes==0)
  println("PASS verbatim shell routing: modal state preserves exact prior page; Back closes only modal before background handlers; all three entry points")
  println("PASS real original-panel normalization: exact 8.0.80/3220 category route; legacy/build/package negatives unchanged; zero preference writes")
}
'''
    tools = runpy.run_path(str(Path(__file__).with_name("test_message_menu_settings_ui.py")))
    java, lib, std = tools["compiler_tools"]()
    with tempfile.TemporaryDirectory(prefix="menu-popup-route-", dir=os.getenv("HCHAT_TEST_TMP")) as folder:
        root = Path(folder)
        for name, content in stubs.items():
            (root / name).write_text(content, encoding="utf-8")
        production = ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuaggregate/MessageMenuAggregateSettings.kt"
        subprocess.run([java, "-Xmx384m", "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-nowarn",
                        "-no-stdlib", "-no-reflect", "-classpath", str(std), "-d", str(root / "classes"),
                        *[str(root / name) for name in stubs], str(production)], check=True, timeout=90)
        subprocess.run([java, "-cp", os.pathsep.join((str(root / "classes"), str(std))), "t.mma.ui.miuix.MainKt"], check=True, timeout=30)


if __name__ == "__main__":
    main()
