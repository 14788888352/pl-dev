"""Production menu extension ownership with synthetic runtime; no host actions."""
from pathlib import Path
import os,shutil,subprocess,tempfile
r=Path(__file__).resolve().parents[1]
java=os.environ.get("JAVA") or (str(Path(os.environ["JAVA_HOME"])/"bin"/("java.exe" if os.name=="nt" else "java")) if os.environ.get("JAVA_HOME") else shutil.which("java"))
libs=Path(os.environ.get("KOTLIN_LIB_DIR","/tmp/pl-kotlin-libs"));std=next(libs.glob("kotlin-stdlib-[0-9]*.jar"))
if not java:raise RuntimeError("Set JAVA or JAVA_HOME for menu lifecycle regression")
stubs = {
'Prefs.kt': """package android.content
interface SharedPreferences {fun getBoolean(k:String,d:Boolean):Boolean;fun getInt(k:String,d:Int):Int;fun getString(k:String,d:String):String;fun registerOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener);fun unregisterOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener);fun interface OnSharedPreferenceChangeListener{fun onSharedPreferenceChanged(p:SharedPreferences,k:String?)}}
class Prefs:SharedPreferences {var enabled=false;var factor=2;val listeners=mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>();override fun getBoolean(k:String,d:Boolean)=enabled;override fun getInt(k:String,d:Int)=factor;override fun getString(k:String,d:String)=d;override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners+=l};override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners-=l};fun toggle(v:Boolean){enabled=v;listeners.toList().forEach{it.onSharedPreferenceChanged(this,"hide_chat_menu_enable")}}}
""",
'Core.kt': """package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
import t.mma.ui.SimpleFeatureSettingsProvider
open class BaseFeature {val releases=mutableListOf<()->Unit>();open fun featureId()="";open fun name()="";open fun onFeatureInit(c:FeatureContext){};open fun onFeatureInstall(c:FeatureContext){};fun registerSettingsProvider(p:Any){};fun <T> subscribe(c:Class<T>,f:(T)->Unit){};fun trackResource(f:()->Unit){releases+=f};fun logError(s:String,t:Throwable){};fun destroy(){releases.asReversed().forEach{it()};releases.clear()}}
class FeatureContext(val prefs:android.content.Prefs){fun hostContext()=prefs;fun hostClassLoader()=javaClass.classLoader}
object DexInstallScheduler {enum class Stage{WARMUP};class Installation {var closed=false;var job:(()->Boolean)?=null;fun schedule(f:()->Boolean){if(!closed)job=f};fun close(){closed=true;job=null};fun attempt():Boolean=job?.invoke()?:true};val tickets=mutableListOf<Installation>();fun installation(k:String,l:String,s:Stage=Stage.WARMUP)=Installation().also{tickets+=it}}
object HookRegistry {val handles=mutableListOf<XC_MethodHook.Unhook>();var fail=false;var duringHook:(()->Unit)?=null;fun get()=this;fun hook(m:java.lang.reflect.Method,h:XC_MethodHook):XC_MethodHook.Unhook{if(fail){fail=false;error("synthetic hook failure")};val u=XC_MethodHook.Unhook(h);handles+=u;duringHook?.invoke();return u};fun unhook(u:XC_MethodHook.Unhook){u.active=false}}
""",
'X.kt': """package de.robv.android.xposed
open class XC_MethodHook(priority:Int=0) {open fun afterHookedMethod(p:MethodHookParam){};class MethodHookParam(val args:Array<Any?>);class Unhook(val callback:XC_MethodHook){var active=true}}
""",
'UI.kt': """package t.mma.ui
interface FeatureSettingsProvider {companion object{const val CATEGORY_ENHANCE=""}}
open class SimpleFeatureSettingsProvider(a:String,b:String,c:String,d:String,e:Boolean)
""",
'Utils.kt': """package t.mma.utils
object HLog
""",
'Events.kt': """package t.mma.event
object Events {class DexReady}
""",
'Settings.kt': """package t.mma.hooks.items.messagemenuextension
object MessageMenuExtensionSettings {const val ID="menu_extension";const val KEY_ENABLE="hide_chat_menu_enable";fun preferences(c:android.content.Prefs):android.content.SharedPreferences=c}
class MessageMenuExtensionSettingsProvider
class MessageMenuGridRuntime(c:t.mma.hooks.core.FeatureContext){var destroyed=false;var count=0;init{all+=this};fun install():Boolean{check(!destroyed);count++;return true};fun destroy(){destroyed=true};companion object{val all=mutableListOf<MessageMenuGridRuntime>()}}
object MessageMenuGridBindings {var beforeReturn:(()->Unit)?=null;fun acquireGrid(c:t.mma.hooks.core.FeatureContext):AutoCloseable? {val runtime=MessageMenuGridRuntime(c);if(!runtime.install()){runtime.destroy();return null};beforeReturn?.also{beforeReturn=null;it()};return AutoCloseable{runtime.destroy()}}}
""",
 'Test.kt': """package t.mma.hooks.items.messagemenuextension
import t.mma.hooks.core.*
fun main(){
 val p=android.content.Prefs();val c=FeatureContext(p);val f=MessageMenuExtensionFeature();f.onFeatureInstall(c)
 check(MessageMenuGridRuntime.all.isEmpty()){"disabled startup constructed a grid binding"}
 p.toggle(true);val t=DexInstallScheduler.tickets.last();val old=t.job!!
 check(old()){"first grid lease acquisition failed"};val first=MessageMenuGridRuntime.all.last()
 p.toggle(false);check(t.closed&&first.destroyed){"disable did not release the grid lease"}
 check(old()){"stale installer failed closed"};check(first.count==1){"stale installer reacquired a closed lease"}
 p.toggle(true);val secondTicket=DexInstallScheduler.tickets.last()
 check(old()){"old ticket restarted after re-enable"}
 check(MessageMenuGridRuntime.all.last()===first){"new runtime was created before the new ticket ran"}
 check(secondTicket.attempt()){"new grid lease installation failed"};val second=MessageMenuGridRuntime.all.last()
 check(second!==first){"re-enable reused a destroyed runtime"}
 f.destroy();check(second.destroyed&&p.listeners.isEmpty()){"feature destruction leaked runtime or preference listener"}
 f.onFeatureInstall(c);check(DexInstallScheduler.tickets.last().attempt())
 f.destroy();check(MessageMenuGridRuntime.all.all{it.destroyed})
 val raceFeature=MessageMenuExtensionFeature();raceFeature.onFeatureInstall(c)
 val raceTicket=DexInstallScheduler.tickets.last()
 MessageMenuGridBindings.beforeReturn={p.toggle(false)}
 check(raceTicket.attempt()){"race installer failed"}
 val raceRuntime=MessageMenuGridRuntime.all.last()
 check(raceRuntime.destroyed){"disable during acquire leaked the late grid lease"}
 raceFeature.destroy();check(p.listeners.isEmpty())
 println("PASS actual menu extension feature: disabled startup, close/reopen, stale installer isolated, same feature reinstall, listeners/tickets/runtime released")
}
""",
}
temp_root=Path(os.environ.get("HCHAT_TEST_TMP",str(r.parent/".toolchain"/"test-tmp")))
temp_root.mkdir(parents=True,exist_ok=True)
with tempfile.TemporaryDirectory(dir=temp_root) as td:
 p=Path(td)
 out=p/'classes';out.mkdir()
 for n,s in stubs.items():(p/n).write_text(s)
 sources=list(map(str,p.glob('*.kt')))+[str(r/'app/src/main/java/t/mma/hooks/core'/n) for n in ['PreferenceRuntimeOwner.kt','FeatureResourceScope.kt']]+[str(r/'app/src/main/java/t/mma/hooks/items/messagemenuextension/MessageMenuExtensionFeature.kt')]
 subprocess.run([java,'-Xmx256m','-cp',os.pathsep.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(out)]+sources,check=True,timeout=60)
 subprocess.run([java,'-cp',os.pathsep.join([str(out),str(std)]),'t.mma.hooks.items.messagemenuextension.TestKt'],check=True,timeout=15)
