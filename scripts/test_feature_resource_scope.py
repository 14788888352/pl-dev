"""Compile production lifecycle classes with host fixtures, without Gradle."""
from pathlib import Path
import os, subprocess, tempfile
r=Path(__file__).resolve().parents[1]
libs=Path(os.environ.get('KOTLIN_LIB_DIR','/tmp/pl-kotlin-libs'));std=next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
fixtures={
'Log.kt': '''package t.mma.utils
object HLog {var fail=false;fun d(s:String){};fun i(s:String){if(fail)error("log")};fun w(s:String){};fun e(s:String,t:Throwable?){if(fail)error("log")}}
object KavaReflector {fun findMethod(c:Class<*>,n:String)=c.getMethod(n);fun invoke(m:java.lang.reflect.Method,o:Any)=m.invoke(o)}''',
'Event.kt': '''package t.mma.event
fun interface EventHandler<E>{fun handleEvent(e:E)}
class EventBus {val callbacks=mutableListOf<()->Unit>();fun post(e:Any){};var count=0;class Subscription{companion object{fun empty()=Subscription()}};fun <E> subscribe(c:Class<E>,h:EventHandler<E>,p:Int):Subscription {count++;if(c==String::class.java){callbacks+={h.handleEvent(c.cast("fixture"))}};return Subscription()};fun unsubscribe(s:Subscription){count--}}''',
'UI.kt': '''package t.mma.ui
interface FeatureSettingsProvider {fun featureId():String;companion object{const val CATEGORY_PRACTICAL="practical"}}
open class SimpleFeatureSettingsProvider(val id:String,a:String,b:String,c:String,d:Boolean):FeatureSettingsProvider{override fun featureId()=id}
object FeatureToggleRegistry{fun isEnabled(c:Any,id:String)=true}
class UIRegistry {var count=0;fun registerProvider(p:FeatureSettingsProvider,c:()->Boolean){count++};fun unregisterProvider(id:String){count--}}''',
'Settings.kt': 'package t.mma.hooks.items.settings\nobject SettingsFeature {const val ID="settings"}',
'Terms.kt': 'package t.mma.preferences\nobject TermsGate {fun isAccepted(c:Any)=true}',
'HchatStorage.kt': 'package t.mma.preferences\nobject HchatStorage {fun preferences(c:Any,n:String)=t.mma.hooks.items.musicorder.QQMusicOrderSettings.prefs}',
'MusicSettings.kt': 'package t.mma.hooks.items.musicorder\nimport android.content.SharedPreferences\nobject QQMusicOrderSettings {const val PREFS_NAME=\"fixture\";const val KEY_ENABLE=\"qq_music_order_enable\";const val DEFAULT_ENABLE=false;val prefs=t.mma.hooks.items.chattoolbar.Prefs()}',
'Core.kt': '''package t.mma.hooks.core
object DexInstallScheduler {
 enum class Stage{WARMUP}
 val tickets=mutableListOf<Installation>()
 class Installation {
  var closed=false;var installed=false
  fun schedule(task:()->Boolean){if(!closed&&!installed)installed=task()}
  fun close(){closed=true}
 }
 fun installation(k:String,l:String)=Installation().also{tickets+=it}
 fun markDexBridgeReady(){}
 fun schedule(k:String,l:String,stage:Stage,installer:()->Boolean){}
}
class HookRegistry {fun unhookAll(){};companion object {fun get()=HookRegistry()}}''',
'Events.kt': 'package t.mma.event\nobject Events {class FeatureInstalled(s:String);class DexReady}',
'Context.kt': '''package t.mma.hooks.core
class Config {fun getGlobalBoolean(k:String,d:Boolean)=d;fun getBoolean(f:String,k:String,d:Boolean)=d;fun getInt(f:String,k:String,d:Int)=d;fun getString(f:String,k:String,d:String)=d}
class FeatureContext{val bus=t.mma.event.EventBus();val ui=t.mma.ui.UIRegistry();fun hostContext()=this;fun eventBus()=bus;fun uiRegistry()=ui;fun configStore()=Config()}''',
'SendButton.kt': 'package t.mma.hooks.items.script\nobject ScriptSendButtonHook{fun install(c:Any)=true}',
'Music.kt': '''package t.mma.hooks.items.musicorder
object State {var fail=false;var closed=0;var sub:Any?=null;var lastSub:Any?=null;var track:((Any)->Unit)?=null}
class QQMusicOrderSettingsProvider:t.mma.ui.FeatureSettingsProvider{override fun featureId()="qq_music_order"}
class QQMusicOrderRuntime(c:Any,log:(String,Throwable?)->Unit){
 private var active=true
 fun install(track:(Any)->Unit){active=true;State.track=track;val sub=t.mma.hooks.core.Sub();State.sub=sub;State.lastSub=sub;track(sub);if(State.fail)error(\"music start\")}
 fun destroy(){if(active){active=false;State.closed++;State.sub=null}}
 fun isActive()=active
}''',
'Scheduled.kt': '''package t.mma.hooks.items.scheduledtask
object State {var fail=false;var closed=0;var attached:ScheduledTaskRuntime?=null}
class ScheduledTaskSettingsProvider:t.mma.ui.FeatureSettingsProvider{override fun featureId()="scheduled_task"}
object ScheduledTaskRuntimeCoordinator{fun attach(r:ScheduledTaskRuntime){State.attached=r};fun detach(r:ScheduledTaskRuntime){if(State.attached===r)State.attached=null}}
class ScheduledTaskRuntime(c:Any,log:(String,Throwable?)->Unit){fun start(){if(State.fail)error("scheduled start")};fun shutdown(){State.closed++}}
''',
'Preferences.kt': '''package android.content
interface SharedPreferences{fun getBoolean(k:String,d:Boolean):Boolean;fun registerOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener);fun unregisterOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener);fun interface OnSharedPreferenceChangeListener{fun onSharedPreferenceChanged(p:SharedPreferences,k:String?)}}
''',
'Toolbar.kt': '''package t.mma.hooks.items.chattoolbar
class Prefs:android.content.SharedPreferences{var enabled=false;var failRemove=false;val listeners=mutableListOf<android.content.SharedPreferences.OnSharedPreferenceChangeListener>();override fun getBoolean(k:String,d:Boolean)=enabled;override fun registerOnSharedPreferenceChangeListener(l:android.content.SharedPreferences.OnSharedPreferenceChangeListener){listeners+=l};override fun unregisterOnSharedPreferenceChangeListener(l:android.content.SharedPreferences.OnSharedPreferenceChangeListener){listeners-=l;if(failRemove)error("injected unregister failure")};fun toggle(v:Boolean){enabled=v;listeners.toList().forEach{it.onSharedPreferenceChanged(this,"enable")}}}
object ChatToolbarSettings{const val KEY_ENABLE="enable";const val DEFAULT_ENABLE=false;val prefs=Prefs();fun preferences(c:Any)=prefs}
class ChatToolbarSettingsProvider:t.mma.ui.FeatureSettingsProvider{override fun featureId()="chat_toolbar"}
object ToolbarState{var created=0;var destroyed=0;var fail=false;var last:ChatToolbarRuntime?=null}
class ChatToolbarRuntime(c:Any,logger:(String,Throwable?)->Unit){var active=true;init{ToolbarState.created++;ToolbarState.last=this};fun destroy(){check(active);active=false;ToolbarState.destroyed++};fun installBaseHooks(){if(ToolbarState.fail)error("toolbar install")};fun installDexHooks():Boolean{check(active);return true};fun onActivityDestroyed(a:Any){check(active)}}
''',
'Apis.kt': '''package t.mma.hooks.api.core
class Lifecycle{class Event{val isDestroy=true;val activity=Any()};var subscriptions=0;inner class Subscription{fun unsubscribe(){subscriptions--}};fun subscribe(callback:(Event)->Unit):Subscription{subscriptions++;return Subscription()}}
class Current{fun currentActivity():Any?=Any()}
object WeChatApis{val events=Lifecycle();val chats=Lifecycle();fun lifecycle()=events;fun chatPage()=chats;fun currentActivity()=Current()}
''',
'Home.kt': '''package t.mma.hooks.items.homesidepanel
object HomeSidePanelSettings{const val KEY_ENABLE="enable";const val DEFAULT_ENABLE=false;val prefs=t.mma.hooks.items.chattoolbar.Prefs();fun preferences(c:Any)=prefs}
object HomeState{var created=0;var destroyed=0;var fail=false}
class HomeSidePanelRuntime(c:Any){init{HomeState.created++};fun install():Boolean{if(HomeState.fail)error("home install");return true};fun destroy(){HomeState.destroyed++};fun onActivityEvent(e:Any){};fun onChatPageChanged(e:Any){};fun attach(a:Any){}}
''',
'QuickRead.kt': 'package t.mma.hooks.items.quickread\nobject QuickMarkReadRuntime{fun install(c:Any){}}',
'Test.kt': '''package t.mma.hooks.core
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
class Sub {var removed=0;var active=true;fun unsubscribe(){removed++;active=false};fun isActive()=active}
class F:BaseFeature(){var installs=0;var destroys=0;var fail=false;val sub=Sub()
 override fun featureId()="fixture"
 override fun onFeatureInit(c:FeatureContext){registerSettingsProvider(object:t.mma.ui.FeatureSettingsProvider{override fun featureId()="fixture"})}
 override fun onFeatureInstall(c:FeatureContext){installs++;subscribe(String::class.java){};trackSubscription(sub);if(fail)error("install")}
 override fun onFeatureDestroy(c:FeatureContext){destroys++}
 fun late(release:()->Unit)=trackResource(release)
 fun listen(action:()->Unit){subscribe(String::class.java){action()}}
 fun registrar()=subscriptionRegistrar()
 fun held()=context()!=null
}
fun main(){
 var errors=0;val order=mutableListOf<Int>();val scope=FeatureResourceScope{errors++}
 scope.register{order+=1};scope.register{error("cleanup")};scope.register{order+=2}
 scope.close();scope.close();scope.register{order+=3}
 check(order==listOf(2,1,3)&&errors==1)
 val throwingReporter=FeatureResourceScope{error("reporter failure")};var afterFailure=0
 throwingReporter.register{afterFailure++};throwingReporter.register{error("cleanup failure")}
 throwingReporter.close();throwingReporter.register{error("late cleanup failure")};check(afterFailure==1&&throwingReporter.isClosed())
 val released=AtomicInteger();val concurrent=FeatureResourceScope{throw it};val pool=Executors.newFixedThreadPool(4)
 repeat(1000){pool.submit{concurrent.register{released.incrementAndGet()}}};pool.submit{concurrent.close()}
 pool.shutdown();check(pool.awaitTermination(5,TimeUnit.SECONDS));concurrent.close();check(released.get()==1000)
 val c=FeatureContext();val f=F();f.onInit(c);f.onInit(c);f.install(c);f.install(c)
 check(c.ui.count==1&&c.bus.count==1&&f.installs==1)
 f.onDestroy(c);f.onDestroy(c);check(c.ui.count==0&&c.bus.count==0&&f.destroys==1&&!f.held()&&f.sub.removed==1)
 f.late{released.incrementAndGet()};check(released.get()==1001)
 f.onInit(c);f.install(c);f.onDestroy(c);check(f.installs==2&&f.destroys==2&&c.ui.count==0&&c.bus.count==0)
 val generations=F();generations.onInit(c);generations.install(c)
 val oldRegistrar=generations.registrar();generations.onDestroy(c)
 generations.onInit(c);generations.install(c)
 val oldSub=Sub();oldRegistrar(oldSub);check(oldSub.removed==1)
 val newSub=Sub();generations.registrar()(newSub);check(newSub.removed==0)
 generations.onDestroy(c);check(oldSub.removed==1&&newSub.removed==1&&c.ui.count==0&&c.bus.count==0)
 val eventsFeature=F();eventsFeature.onInit(c);eventsFeature.install(c)
 var callbacks=0;eventsFeature.listen{callbacks++};val oldCallback=c.bus.callbacks.last()
 oldCallback();check(callbacks==1);eventsFeature.onDestroy(c);eventsFeature.onInit(c);eventsFeature.install(c)
 oldCallback();check(callbacks==1)
 val enteredCallback=CountDownLatch(1);val finishCallback=CountDownLatch(1);val callbackReleased=AtomicInteger()
 eventsFeature.listen{enteredCallback.countDown();finishCallback.await(5,TimeUnit.SECONDS);eventsFeature.late{callbackReleased.incrementAndGet()}}
 val inFlight=c.bus.callbacks.last();val callbackThread=Thread{inFlight()};callbackThread.start();check(enteredCallback.await(3,TimeUnit.SECONDS))
 eventsFeature.onDestroy(c);eventsFeature.onInit(c);eventsFeature.install(c);finishCallback.countDown();callbackThread.join(3000)
 check(!callbackThread.isAlive&&callbackReleased.get()==1);eventsFeature.onDestroy(c)
 val failed=F();failed.fail=true;failed.onInit(c);try{failed.install(c);error("expected failure")}catch(_:IllegalStateException){}
 check(c.ui.count==0&&c.bus.count==0&&!failed.held()&&failed.sub.removed==1)
 val disabled=F();disabled.onInit(c);disabled.onDestroy(c);check(c.ui.count==0)
 val m=FeatureManager();val enabled=F();val disabledFeature=object:Feature{
 var inits=0;var ends=0
 override fun featureId()="disabled";override fun isEnabled(c:FeatureContext)=false
 override fun onInit(c:FeatureContext){inits++};override fun install(c:FeatureContext){error("disabled installed")}
 override fun onDestroy(c:FeatureContext){ends++}
 }
 m.register(enabled).register(disabledFeature);m.installAll(c);m.installAll(c)
 check(enabled.installs==1 && disabledFeature.inits==1 && c.ui.count==1)
 val dpi=t.mma.hooks.items.dpioverride.DpiOverrideFeature
 val dpiBefore=dpi.releases
 m.destroyAll(c);check(enabled.destroys==1&&disabledFeature.ends==1&&c.ui.count==0&&c.bus.count==0)
 check(dpi.releases==dpiBefore+1)
 m.installAll(c);check(enabled.installs==2);m.destroyAll(c)
 check(dpi.releases==dpiBefore+2)
 val cleanupManager=FeatureManager();var cleaned=0
 cleanupManager.register(object:Feature{override fun featureId()="clean";override fun install(c:FeatureContext){};override fun onDestroy(c:FeatureContext){cleaned++}})
 cleanupManager.register(object:Feature{override fun featureId()="failure";override fun install(c:FeatureContext){};override fun onDestroy(c:FeatureContext){error("cleanup")}})
 cleanupManager.installAll(c);t.mma.utils.HLog.fail=true;cleanupManager.destroyAll(c);cleanupManager.destroyAll(c);t.mma.utils.HLog.fail=false
 check(cleaned==1&&cleanupManager.installedFeatures().isEmpty())

 t.mma.hooks.items.musicorder.QQMusicOrderSettings.prefs.enabled=true
 t.mma.hooks.items.musicorder.State.fail=true
 val music=t.mma.hooks.items.musicorder.QQMusicOrderFeature()
 music.onInit(c)
 try{music.install(c);error("expected music failure")}catch(_:IllegalStateException){}
 check(t.mma.hooks.items.musicorder.State.closed==1 && (t.mma.hooks.items.musicorder.State.lastSub as Sub).removed==1)
 val musicOldTrack=t.mma.hooks.items.musicorder.State.track!!
 t.mma.hooks.items.musicorder.State.fail=false;music.onDestroy(c);music.onInit(c);t.mma.hooks.items.musicorder.QQMusicOrderSettings.prefs.enabled=true;music.install(c)
 val lateSub=Sub();musicOldTrack(lateSub);check(lateSub.removed==1)
 val musicOldInstallListener=t.mma.hooks.items.musicorder.QQMusicOrderSettings.prefs.listeners.last()
 music.onDestroy(c);music.onDestroy(c);check(t.mma.hooks.items.musicorder.State.closed==2 && t.mma.hooks.items.musicorder.State.sub == null)
 musicOldInstallListener.onSharedPreferenceChanged(t.mma.hooks.items.musicorder.QQMusicOrderSettings.prefs,"qq_music_order_enable")
 check(t.mma.hooks.items.musicorder.State.closed==2 && t.mma.hooks.items.musicorder.State.sub == null)
 val musicEnabled=t.mma.hooks.items.musicorder.QQMusicOrderSettings.prefs;musicEnabled.enabled=false;musicEnabled.listeners.toList().forEach{it.onSharedPreferenceChanged(musicEnabled,"qq_music_order_enable")};check(t.mma.hooks.items.musicorder.State.closed==2);musicEnabled.enabled=true
 t.mma.hooks.items.scheduledtask.State.fail=true
 val scheduled=t.mma.hooks.items.scheduledtask.ScheduledTaskFeature()
 try{scheduled.install(c);error("expected scheduler failure")}catch(_:IllegalStateException){}
 check(t.mma.hooks.items.scheduledtask.State.attached==null && t.mma.hooks.items.scheduledtask.State.closed==1)
 t.mma.hooks.items.scheduledtask.State.fail=false;scheduled.install(c)
 check(t.mma.hooks.items.scheduledtask.State.attached!=null)
 scheduled.onDestroy(c);scheduled.onDestroy(c)
 check(t.mma.hooks.items.scheduledtask.State.attached==null && t.mma.hooks.items.scheduledtask.State.closed==2 && c.ui.count==0)
 val toolbar=t.mma.hooks.items.chattoolbar.ChatToolbarFeature()
 val prefs=t.mma.hooks.items.chattoolbar.ChatToolbarSettings.prefs
 val state=t.mma.hooks.items.chattoolbar.ToolbarState
 val events=t.mma.hooks.api.core.WeChatApis.events
 val tickets=DexInstallScheduler.tickets
 // Input-row positioning stays live with the toolbar off. Only the grid ticket cycles.
 toolbar.install(c);check(state.created==1&&prefs.listeners.size==1&&events.subscriptions==1&&tickets.isEmpty())
 repeat(20){round->
  prefs.toggle(true);prefs.toggle(true)
  check(tickets.size==round+1&&tickets.last().installed&&!tickets.last().closed)
  prefs.toggle(false);prefs.toggle(false)
  check(tickets.all{it.closed}&&events.subscriptions==1&&state.created==1&&state.destroyed==0)
 }
 toolbar.onDestroy(c);check(state.destroyed==1&&events.subscriptions==0)
 state.fail=true;toolbar.install(c)
 check(state.destroyed==2&&events.subscriptions==0&&tickets.size==20)
 state.fail=false;prefs.toggle(true)
 check(state.created==3&&events.subscriptions==1&&tickets.size==21&&!tickets.last().closed)
 val oldListener=prefs.listeners.single();toolbar.onDestroy(c)
 check(prefs.listeners.isEmpty()&&state.destroyed==3&&events.subscriptions==0&&tickets.all{it.closed})
 toolbar.install(c);val before=state.created;val current=tickets.last()
 prefs.enabled=false;oldListener.onSharedPreferenceChanged(prefs,"enable")
 check(state.created==before&&!current.closed&&events.subscriptions==1)
 toolbar.onDestroy(c);check(prefs.listeners.isEmpty()&&c.ui.count==0&&c.bus.count==0&&current.closed&&events.subscriptions==0)
 val home=t.mma.hooks.items.homesidepanel.HomeSidePanelFeature()
 val homePrefs=t.mma.hooks.items.homesidepanel.HomeSidePanelSettings.prefs
 home.install(c);check(t.mma.hooks.items.homesidepanel.HomeState.created==0)
 repeat(20){homePrefs.toggle(true);homePrefs.toggle(true);check(t.mma.hooks.api.core.WeChatApis.events.subscriptions==1&&t.mma.hooks.api.core.WeChatApis.chats.subscriptions==1);homePrefs.toggle(false);homePrefs.toggle(false);check(t.mma.hooks.api.core.WeChatApis.events.subscriptions==0&&t.mma.hooks.api.core.WeChatApis.chats.subscriptions==0)}
 check(t.mma.hooks.items.homesidepanel.HomeState.created==20&&t.mma.hooks.items.homesidepanel.HomeState.destroyed==20)
 t.mma.hooks.items.homesidepanel.HomeState.fail=true;homePrefs.toggle(true);check(t.mma.hooks.items.homesidepanel.HomeState.destroyed==21)
 t.mma.hooks.items.homesidepanel.HomeState.fail=false;homePrefs.toggle(false);homePrefs.toggle(true)
 val homeOld=homePrefs.listeners.single();home.onDestroy(c);home.install(c)
 val homeBefore=t.mma.hooks.items.homesidepanel.HomeState.created;homeOld.onSharedPreferenceChanged(homePrefs,"enable");check(t.mma.hooks.items.homesidepanel.HomeState.created==homeBefore)
 home.onDestroy(c);check(homePrefs.listeners.isEmpty()&&c.ui.count==0&&t.mma.hooks.api.core.WeChatApis.events.subscriptions==0&&t.mma.hooks.api.core.WeChatApis.chats.subscriptions==0)

 // Exercise complete production features, not only extracted cleanup closures.
 run {
  val owner=t.mma.hooks.items.chattoolbar.ChatToolbarFeature()
  prefs.enabled=true;owner.install(c)
  val previous=prefs.listeners.single()
  val stopped=t.mma.hooks.items.chattoolbar.ToolbarState.destroyed
  prefs.failRemove=true;owner.onDestroy(c);owner.onDestroy(c)
  check(t.mma.hooks.items.chattoolbar.ToolbarState.destroyed==stopped+1)
  check(c.ui.count==0&&c.bus.count==0&&prefs.listeners.isEmpty())
  check(t.mma.hooks.api.core.WeChatApis.events.subscriptions==0)
  prefs.failRemove=false;owner.install(c)
  val created=t.mma.hooks.items.chattoolbar.ToolbarState.created
  previous.onSharedPreferenceChanged(prefs,"enable")
  check(t.mma.hooks.items.chattoolbar.ToolbarState.created==created)
  owner.onDestroy(c)
 }
 run {
  val owner=t.mma.hooks.items.homesidepanel.HomeSidePanelFeature()
  homePrefs.enabled=true;owner.install(c)
  val previous=homePrefs.listeners.single()
  val stopped=t.mma.hooks.items.homesidepanel.HomeState.destroyed
  homePrefs.failRemove=true;owner.onDestroy(c);owner.onDestroy(c)
  check(t.mma.hooks.items.homesidepanel.HomeState.destroyed==stopped+1)
  check(c.ui.count==0&&homePrefs.listeners.isEmpty())
  check(t.mma.hooks.api.core.WeChatApis.events.subscriptions==0&&t.mma.hooks.api.core.WeChatApis.chats.subscriptions==0)
  homePrefs.failRemove=false;owner.install(c)
  val created=t.mma.hooks.items.homesidepanel.HomeState.created
  previous.onSharedPreferenceChanged(homePrefs,"enable")
  check(t.mma.hooks.items.homesidepanel.HomeState.created==created)
  owner.onDestroy(c)
 }
 run {
  val owner=t.mma.hooks.items.musicorder.QQMusicOrderFeature()
  val musicPrefs=t.mma.hooks.items.musicorder.QQMusicOrderSettings.prefs
  musicPrefs.enabled=true;owner.install(c)
  val previous=musicPrefs.listeners.single()
  val stopped=t.mma.hooks.items.musicorder.State.closed
  musicPrefs.failRemove=true;owner.onDestroy(c);owner.onDestroy(c)
  check(t.mma.hooks.items.musicorder.State.closed==stopped+1)
  check(t.mma.hooks.items.musicorder.State.sub==null&&musicPrefs.listeners.isEmpty()&&c.ui.count==0)
  musicPrefs.failRemove=false;owner.install(c)
  val fresh=t.mma.hooks.items.musicorder.State.sub
  previous.onSharedPreferenceChanged(musicPrefs,"qq_music_order_enable")
  check(t.mma.hooks.items.musicorder.State.sub===fresh)
  owner.onDestroy(c)
 }
 println("PASS full production toolbar/home/music features: unregister throws, runtime closes once, subscriptions detach, reinstall succeeds, stale listeners inert")
 println("PASS lifecycle: reverse cleanup, failure isolation, late/racing registration, duplicate install/destroy, restart, partial failure, initialized-only release")
}
'''}
# Count early DPI release calls; the DPI fixture exercises the owner itself.
fixtures['ContactProcess.kt']='package t.mma.hooks.api.contact\nobject WeContactHeaderApi {fun resetRuntimeState(){}}'
fixtures['DpiProcess.kt']='package t.mma.hooks.items.dpioverride\nobject DpiOverrideFeature {var releases=0;fun destroyEarlyRuntimes(){releases++}}'
fixtures.update({'MediaProcess.kt': 'package t.mma.hooks.api.media\nobject WeChatImageApi {fun openMarsRuntime(){};fun closeMarsRuntime(){}}', 'FloatingProcess.kt': 'package t.mma.hooks.items.floatingshortcut\nobject FloatingShortcutRuntime {fun destroy(){}}', 'BottomProcess.kt': 'package t.mma.hooks.items.custombottombar\nobject CustomBottomBarFeature {fun destroyEarlyRuntimes(){}}\nobject CustomBottomBarIconPicker {fun destroy(){}}', 'LocationProcess.kt': 'package t.mma.hooks.items.fakelocation\nobject FakeLocationFeature {fun destroyProcessHooks(){}}', 'VideoProcess.kt': 'package t.mma.hooks.items.miniprogramvideoad\nobject SkipMiniProgramVideoAdsFeature {fun destroyProcessHooks(){}}', 'SplashProcess.kt': 'package t.mma.hooks.items.miniprogramsplashad\nobject SkipGlobalMiniProgramSplashAdsFeature {fun destroyProcessHooks(){}}'})
with tempfile.TemporaryDirectory() as td:
 p=Path(td)
 music=(r/'app/src/main/java/t/mma/hooks/items/musicorder/QQMusicOrderFeature.kt').read_text()
 scheduled=(r/'app/src/main/java/t/mma/hooks/items/scheduledtask/ScheduledTaskFeature.kt').read_text().split('object ScheduledTaskRuntimeCoordinator')[0]
 scheduled='\n'.join(line for line in scheduled.splitlines() if not line.startswith('import '))
 scheduled=scheduled.replace('package t.mma.hooks.items.scheduledtask','package t.mma.hooks.items.scheduledtask\nimport t.mma.hooks.core.BaseFeature\nimport t.mma.hooks.core.FeatureContext')
 (p/'HomeFeature.kt').write_text((r/'app/src/main/java/t/mma/hooks/items/homesidepanel/HomeSidePanelFeature.kt').read_text())
 (p/'ToolbarFeature.kt').write_text((r/'app/src/main/java/t/mma/hooks/items/chattoolbar/ChatToolbarFeature.kt').read_text())
 (p/'MusicFeature.kt').write_text(music)
 (p/'ScheduledFeature.kt').write_text(scheduled)
 for name,body in fixtures.items():(p/name).write_text(body)
 sources=[r/'app/src/main/java/t/mma/hooks/core'/name for name in ['FeatureResourceScope.kt','BaseFeature.kt','Feature.kt','FeatureManager.kt']]
 subprocess.run(['java','-Xmx256m','-cp',os.pathsep.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(p/'test.jar'),*map(str,sources),*map(str,p.glob('*.kt'))],check=True,timeout=45)
 subprocess.run(['java','-cp',os.pathsep.join(map(str,[p/'test.jar',std])),'t.mma.hooks.core.TestKt'],check=True,timeout=15)
