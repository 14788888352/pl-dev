"""Execute MessageMenuAggregateFeature's real resource/version routing.

The module context deliberately falls back to a host Resources object that
returns a non-null *blank* Drawable for the colliding module resource ID.
The previous exception/null-only fallback would accept this icon as success.
"""
from pathlib import Path
import os
import runpy
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/messagemenuaggregate"
STUBS = {
    "Android.kt": '''package android.content
interface SharedPreferences {
 fun getString(k:String,d:String?):String?;fun getBoolean(k:String,d:Boolean):Boolean;fun contains(k:String):Boolean
 fun edit():Editor
 interface Editor {fun putBoolean(k:String,v:Boolean):Editor;fun putString(k:String,v:String?):Editor;fun remove(k:String):Editor;fun commit():Boolean}
}
class Context(val packageName:String="com.tencent.mm") {
 val packageManager=Manager();val resources=Resources()
}
class Manager {var name="8.0.80";var code=3220;fun getPackageInfo(n:String,f:Int)=Info(name,code)}
class Info(val versionName:String,val versionCode:Int)
class Resources {var reads=0;var fail=false;val blank=android.graphics.drawable.Drawable(false)
 fun getDrawable(id:Int,theme:Any?):android.graphics.drawable.Drawable {reads++;if(fail)error("module unavailable");return blank}}
''',
    "Drawable.kt": '''package android.graphics.drawable
class Drawable(val hasPixels:Boolean=true){fun mutate()=this}
''',
    "R.kt": '''package t.mma
object R {object drawable {const val hchat_message_menu_plugin=0x7f080123}}
''',
    "Events.kt": '''package t.mma.event
object Events {class DexReady}
''',
    "Core.kt": '''package t.mma.hooks.core
class FeatureContext {
 val host=android.content.Context();var moduleReads=0
 fun hostContext()=host
 fun moduleContext():android.content.Context {moduleReads++;return host}
}
open class BaseFeature {
 open fun featureId()="";open fun name()="";open fun isEnabled(c:FeatureContext)=true
 open fun onFeatureInit(c:FeatureContext){};open fun onFeatureInstall(c:FeatureContext){}
 fun registerSettingsProvider(p:Any){};fun trackResource(close:()->Unit){}
 fun <T> subscribe(c:Class<T>,f:(T)->Unit){};fun logError(s:String,t:Throwable){}
}
class FeatureResourceScope {fun isClosed()=false;fun register(close:()->Unit){}}
class PreferenceRuntimeOwner(prefs:t.mma.preferences.Prefs,keys:Set<String>,val enabled:()->Boolean,
 val create:(FeatureResourceScope)->Unit,onError:(Throwable)->Unit) {
 fun start(){if(enabled())create(FeatureResourceScope())};fun close(){}
}
object DexInstallScheduler {class Ticket {fun schedule(f:()->Boolean){check(f())};fun close(){}}
 fun installation(id:String,name:String)=Ticket()}
''',
    "Storage.kt": '''package t.mma.preferences
class Prefs:android.content.SharedPreferences {
 override fun getBoolean(k:String,d:Boolean)=d;override fun getString(k:String,d:String?)=d.orEmpty();override fun contains(k:String)=false
 override fun edit()=Editor();class Editor:android.content.SharedPreferences.Editor {
  override fun putBoolean(k:String,v:Boolean)=this;override fun putString(k:String,v:String?)=this
  override fun remove(k:String)=this;override fun commit()=true
 }
}
object HchatStorage {fun preferences(c:android.content.Context,n:String)=Prefs()}
''',
    "Ui.kt": '''package t.mma.ui
open class FeatureSettingsProvider {companion object{const val CATEGORY_ENHANCE=""}}
open class SimpleFeatureSettingsProvider(id:String,title:String,summary:String,category:String,enable:Boolean)
''',
    "Dependencies.kt": '''package t.mma.hooks.items.hidemenu
object HideChatMenuSettings {
 const val KEY_ENABLE="hide";const val DEFAULT_ENABLE=false;const val KEY_TITLES="titles";const val DEFAULT_TITLES=""
 fun preferences(c:android.content.Context)=t.mma.preferences.Prefs();fun parseTitles(s:String)=emptySet<String>()
}
''',
    "Script.kt": '''package t.mma.hooks.items.script
object ScriptMenuDispatcher {fun ownsMessageMenuItem(i:Any)=false}
''',
    "Bindings.kt": '''package t.mma.hooks.items.messagemenuextension
object MessageMenuGridBindings {fun acquireIcon(c:t.mma.hooks.core.FeatureContext)=AutoCloseable{}}
''',
    "Log.kt": '''package t.mma.utils
object HLog {fun e(s:String,t:Throwable?=null){}}
''',
    "Api.kt": '''package t.mma.hooks.api.message
import android.graphics.drawable.Drawable
object SingleMessageMenuAggregateApi {
 const val GROUP_TITLE="Hchat";var icon:Drawable?=null;var standard=false
 fun install(context:t.mma.hooks.core.FeatureContext,excludedTitles:()->Set<String>,ownsScriptItem:(Any)->Boolean,
 showDialog:(Any,List<Any>,(Any?)->Unit)->AutoCloseable,createGroupIcon:(()->Drawable?)?=null,
 standardIconAdd:Boolean=false,logger:(String,Throwable?)->Unit):AutoCloseable {
  icon=createGroupIcon?.invoke();standard=standardIconAdd;return AutoCloseable{}
 }
}
''',
    "Factory.kt": '''package t.mma.hooks.items.messagemenuaggregate
object MessageMenuAggregateIcon {var owner:android.content.Resources?=null
 fun createHostBitmap(r:android.content.Resources)=android.graphics.drawable.Drawable().also{owner=r}}
object MessageMenuAggregateDialog {fun show(a:Any,b:List<Any>,c:(Any?)->Unit)=AutoCloseable{}}
''',
    "Main.kt": '''package t.mma.hooks.items.messagemenuaggregate
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.api.message.SingleMessageMenuAggregateApi as Api
fun main(){
 for(fail in listOf(false,true)){
  val c=FeatureContext();c.host.resources.fail=fail
  MessageMenuAggregateFeature().onFeatureInstall(c)
  check(Api.icon?.hasPixels==true&&Api.standard)
  check(c.moduleReads==0&&c.host.resources.reads==0)
  check(MessageMenuAggregateIcon.owner===c.host.resources)
 }
 for(pair in listOf("8.0.78" to 3180,"8.0.80" to 3219,"8.0.81" to 3220)){
  val c=FeatureContext();c.host.packageManager.name=pair.first;c.host.packageManager.code=pair.second
  MessageMenuAggregateFeature().onFeatureInstall(c)
  check(!Api.standard&&c.moduleReads==1&&c.host.resources.reads==1)
  check(Api.icon===c.host.resources.blank&&Api.icon?.hasPixels==false)
 }
 println("PASS real Feature routing: 3220 ignores colliding blank/throwing module resources; exact-version host bitmap + ordinary add flag")
 println("PASS other builds retain original resource route; negative control reproduces non-null blank acceptance")
}
''',
}


def main():
    tools = runpy.run_path(str(Path(__file__).with_name("test_message_menu_settings_ui.py")))
    java, lib, std = tools["compiler_tools"]()
    with tempfile.TemporaryDirectory(prefix="menu-icon-source-", dir=os.getenv("HCHAT_TEST_TMP")) as folder:
        root = Path(folder)
        for name, source in STUBS.items():
            (root / name).write_text(source, encoding="utf-8")
        subprocess.run([java, "-Xmx384m", "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", str(std), "-d", str(root / "classes"),
                        *[str(root / name) for name in STUBS], str(BASE / "MessageMenuAggregateFeature.kt"),
                        str(BASE / "MessageMenuAggregateSettings.kt")], check=True, timeout=90)
        subprocess.run([java, "-cp", os.pathsep.join((str(root / "classes"), str(std))),
                        "t.mma.hooks.items.messagemenuaggregate.MainKt"], check=True, timeout=30)


if __name__ == "__main__":
    main()
