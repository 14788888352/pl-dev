"""Compile production aggregate settings, popup and shell blocks with Compose/Miuix/Android.

Project-only UI ports are stubs; Android, Compose, Miuix and the Compose compiler
are real, matching the existing pinned regression dependency set. No Gradle.
"""
from pathlib import Path
import os
import runpy
import subprocess
import tempfile

from check_group_bar_sdk import jar
from test_wekit_settings_shell import normalization_sources

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main/java"


def main():
    tools = runpy.run_path(str(Path(__file__).with_name("test_message_menu_settings_ui.py")))
    java, libs, std = tools["compiler_tools"]()
    sdk = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_sdk.py")))["sdk_path"]()
    candidates = [Path(os.environ["MONET_TEST_DEPS"])] if os.environ.get("MONET_TEST_DEPS") else []
    candidates += [Path("/tmp/hchat-monet-regression"), ROOT.parent / ".toolchain/ui1970/group-sdk/ci-deps"]
    deps = next((p for p in candidates if list(p.glob("foundation-android-*.jar"))), None)
    if deps is None:
        raise RuntimeError("Prepare pinned MONET_TEST_DEPS before this Compose SDK regression")
    cp = [sdk, std] + [jar(deps, name) for name in (
        "annotation-jvm", "collection-jvm", "runtime-android", "runtime-annotation-android",
        "ui-android", "ui-unit-android", "ui-util-android", "ui-graphics-android", "ui-geometry-android",
        "ui-text-android", "animation-android", "animation-core-android", "foundation-android", "foundation-layout-android")]
    # This suite must check the app's actual Miuix 0.8.8 API, not a nearby version.
    cp += [Path(os.environ["MIUIX_JAR"]) if os.environ.get("MIUIX_JAR") else jar(deps, "miuix-android"),
           jar(libs, "kotlinx-coroutines-core-jvm")]
    plugin = jar(deps, "kotlin-compose-compiler-plugin-embeddable")
    shell = (SRC / "t/mma/ui/miuix/MiuixSettingsPage.kt").read_text(encoding="utf-8")
    begin = shell.index("        val menuExtensionPopup80 =")
    routing = shell[begin:shell.index("        val readmeDialogPlugin =", begin)]
    details = (SRC / "t/mma/ui/miuix/MiuixSettingsPagePart02.kt").read_text(encoding="utf-8")
    types = details[details.index("internal sealed class DetailPage {"):details.index("internal fun detailPageDepth(")]
    previous = details[details.index("internal fun previousDetailPage("):details.index("internal fun filterFeatureSearchResults(")]
    stubs = {
        "Storage.kt": '''package t.mma.preferences
object HchatStorage {fun preferences(c:android.content.Context,n:String):android.content.SharedPreferences=TODO()}
''',
        "Log.kt": '''package t.mma.utils
object HLog {fun i(s:String){};fun e(s:String,t:Throwable?=null){}}
''',
        "Api.kt": '''package t.mma.hooks.api.message
object SingleMessageMenuAggregateApi {const val GROUP_TITLE="Hchat"}
''',
        "Ui.kt": '''package t.mma.ui.miuix
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.PaddingValues
@Composable fun RegisterSettingsBackHandler(onBack:(()->Unit)?){}
@Composable fun PageScaffold(title:String,largeTitle:String,scrollBehavior:Any,onBack:(()->Unit)?=null,bottomBar:@Composable ()->Unit,content:@Composable (PaddingValues)->Unit){}
@Composable fun BottomActionBar(primaryText:String,onPrimaryClick:()->Unit,secondaryText:String?,onSecondaryClick:(()->Unit)?){}
@Composable fun SwitchRow(checked:Boolean,title:String,summary:String,onCheckedChange:(Boolean)->Unit){}
@Composable fun SettingsCard(content:@Composable ()->Unit){}
@Composable fun InfoRow(label:String,value:String,onClick:(()->Unit)?=null){}
@Composable fun InsetDivider(){}
@Composable fun ColorPickerRow(title:String,summary:String,value:String,allowGradient:Boolean=true,onReset:(()->Unit)?=null,
 threeColorGradient:Boolean=false,showSummary:Boolean=true,onValueChange:(String)->Unit){}
data class PopupChoice<T>(val label:String,val value:T)
@Composable fun PopupChoiceRow(title:String,summary:String,options:List<PopupChoice<String>>,currentValue:String,onValueChanged:(String)->Unit){}
''',
        "ShellProbe.kt": '''package t.mma.ui.miuix
import android.app.Activity
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import t.mma.ui.FeatureSettingsProvider
internal data class FeatureGroupEntry(val title:String,val providers:List<FeatureSettingsProvider>,val focusFeatureId:String?=null)
internal fun refreshedFeatureGroup(g:FeatureGroupEntry)=g
''' + types + previous + '''
@Composable internal fun ShellModalProbe(activity:Activity,initialPage:DetailPage?){
''' + routing + '''
 val selected=detailPage.value
 val menuPopup=menuExtensionModal.value
 Box {
  AnimatedContent(targetState=selected,label="probe") { target ->
   when(target) {
    null -> openFeature(DetailPage.Feature(object:t.mma.ui.FeatureSettingsProvider{
     override fun featureId()="message_menu_extension";override fun title()="Menu";override fun subtitle()=""
    }))
    else -> Unit
   }
  }
  menuPopup?.let { popup -> MessageMenuExtensionMiuixPage(activity,popup.provider){menuExtensionModal.value=null} }
 }
}
''',
    }
    stubs.update(normalization_sources())
    files = [SRC / "t/mma/ui/miuix/MessageMenuExtensionMiuixPage.kt",
             SRC / "t/mma/ui/miuix/MessageMenuAggregateMiuixPage.kt",
             SRC / "t/mma/hooks/items/messagemenuextension/MessageMenuExtensionSettings.kt",
             SRC / "t/mma/hooks/items/messagemenuaggregate/MessageMenuAggregateSettings.kt",
             SRC / "t/mma/ui/FeatureSettingsProvider.kt", SRC / "t/mma/ui/SimpleFeatureSettingsProvider.kt"]
    with tempfile.TemporaryDirectory(prefix="menu-extension-sdk-", dir=os.getenv("HCHAT_TEST_TMP")) as folder:
        work = Path(folder)
        for name, source in stubs.items():
            (work / name).write_text(source, encoding="utf-8")
        subprocess.run([java, "-Xmx512m", "-Dfile.encoding=UTF-8", "-cp", str(libs / "*"),
                        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-nowarn",
                        "-jvm-target", "17", f"-Xplugin={plugin}", "-classpath", os.pathsep.join(map(str, cp)),
                        "-d", str(work / "classes"), *map(str, files), *[str(work / name) for name in stubs]], check=True, timeout=150)
    print(f"PASS production aggregate settings + extension popup + verbatim modal route + real original-panel normalization: actual Compose K2, Miuix 0.8.8; SDK {sdk}")


if __name__ == "__main__":
    main()
