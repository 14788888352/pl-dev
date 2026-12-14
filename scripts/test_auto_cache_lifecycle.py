"""Compile real AutoCache code and exercise ownership and submit-boundary races.

Uses KOTLIN_LIB_DIR, ANDROID_JAR and JAVA/JAVA_HOME when supplied. --source-root
or PL_OVERLAY can select a frozen baseline without rewriting production files.
No Gradle, Android build, native download, or network is invoked.
"""
import argparse
from pathlib import Path
import os
import subprocess
import tempfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--source-root', type=Path, default=None)
parser.add_argument('--case', choices=('all', 'disabled-at-entry', 'disable-during-complete',
                                     'account-changed-by-store', 'normal-enabled'), default='all')
args = parser.parse_args()
r = args.source_root or Path(os.environ.get('PL_SOURCE_ROOT', Path(__file__).resolve().parents[1]))
overlay = Path(os.environ['PL_OVERLAY']) if os.environ.get('PL_OVERLAY') else None
libs = Path(os.environ.get('KOTLIN_LIB_DIR', '/tmp/pl-kotlin-libs'))
stdlibs = sorted(libs.glob('kotlin-stdlib-[0-9]*.jar'))
if not stdlibs:
 raise SystemExit('Set KOTLIN_LIB_DIR to the directory containing Kotlin compiler and stdlib JARs.')
std = stdlibs[0]
sdk = Path(os.environ.get('ANDROID_JAR', '/usr/lib/android-sdk/platforms/android-36/android.jar'))
if not sdk.is_file():
 raise SystemExit('Set ANDROID_JAR to the Android platform android.jar file.')
java = os.environ.get('JAVA')
if not java:
 java = str(Path(os.environ['JAVA_HOME']) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')) if os.environ.get('JAVA_HOME') else 'java'


def source_path(relative):
 if overlay is not None and (overlay / relative).is_file():
  return overlay / relative
 return r / relative


with tempfile.TemporaryDirectory() as td:
 p=Path(td)
 stubs={
 'Core.kt':'''package t.mma.hooks.core
class FeatureContext{fun hostContext():android.content.Context?=null}
open class BaseFeature {private val scope=FeatureResourceScope{};open fun featureId()="";open fun name()="";open fun onFeatureInit(c:FeatureContext){};open fun onFeatureInstall(c:FeatureContext){};fun registerSettingsProvider(p:Any){};fun logError(s:String,t:Throwable){};fun trackResource(r:()->Unit){scope.register(r)};fun subscriptionRegistrar():(Any)->Unit={s->scope.register{(s as t.mma.hooks.api.core.Subscription).unsubscribe()}}}
''',
 'Log.kt':'''package t.mma.utils
object KavaReflector {fun findMethod(c:Class<*>,n:String)=c.getDeclaredMethod(n);fun invoke(m:java.lang.reflect.Method,o:Any)=m.invoke(o)}
object HLog {fun d(s:String){};fun i(s:String){};fun w(s:String){};fun e(s:String,t:Throwable?=null){}}
''',
  'Handler.kt':'''package android.os
class Looper {companion object{fun getMainLooper()=Looper()}}
class Handler(l:Looper){fun removeCallbacks(r:Runnable){};fun postDelayed(r:Runnable,d:Long)=true}
object SystemClock {fun elapsedRealtime():Long=System.nanoTime()/1_000_000L}
''',
 'UI.kt':'''package t.mma.ui
interface FeatureSettingsProvider{companion object{const val CATEGORY_ENHANCE="enhance"}}
open class SimpleFeatureSettingsProvider(a:String,b:String,c:String,d:String,e:Boolean):FeatureSettingsProvider
''',
 'Storage.kt':'''package t.mma.preferences
object HchatStorage {
 @Volatile var enabled=false
 @Volatile var failReads=false
 val listeners=mutableSetOf<android.content.SharedPreferences.OnSharedPreferenceChangeListener>()
 val prefs=java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,arrayOf(android.content.SharedPreferences::class.java)){_,m,a->when(m.name){
  "getBoolean"->if(failReads) error("injected preferences failure") else enabled
  "getString"->a!![1]
  "getStringSet"->a!![1]
  "registerOnSharedPreferenceChangeListener"->{listeners.add(a!![0] as android.content.SharedPreferences.OnSharedPreferenceChangeListener);null}
 "unregisterOnSharedPreferenceChangeListener"->{listeners.remove(a!![0]);null}
 else->error(m.name)
 }} as android.content.SharedPreferences
 fun preferences(c:android.content.Context?,n:String)=prefs
 fun toggle(value:Boolean){enabled=value;listeners.toList().forEach{it.onSharedPreferenceChanged(prefs,"enable")}}
}
''',
 'Message.kt':'''package t.mma.hooks.api.model
class FileMsg(val ext:String="pdf")
class WeChatMessage(val msgSvrId:Long=1,val msgId:Long=1,val talker:String="fixture",val type:Int=3){fun isImage()=type==3;fun isVideo()=type==43;fun isFile()=type==49;fun isIncoming()=true;fun getFileMsg()=FileMsg()}
''',
 'API.kt':'''package t.mma.hooks.api.core
import t.mma.hooks.api.model.WeChatMessage
class Subscription {fun unsubscribe(){}}
class Event {val outgoing=false;val storedMessage:WeChatMessage?=null;val message:WeChatMessage?=null}
class Observer{val isAvailable=true;fun install(){};fun subscribe(f:(Event)->Unit)=Subscription()}
class Store {
 fun getMessageById(id:Long):WeChatMessage?{WeChatApis.onStoreRead?.invoke();return WeChatMessage(msgId=id)}
 fun getMessageBySvrId(t:String,id:Long):WeChatMessage?{WeChatApis.onStoreRead?.invoke();return WeChatMessage(msgSvrId=id,talker=t)}
}
class MessageApi {fun observe():Observer?=null;fun store():Store?=Store()}
class Account {fun selfWxId()=WeChatApis.accountId}
object WeChatApis {
 @Volatile var accountId="fixture"
 @Volatile var onStoreRead:(()->Unit)?=null
 fun message()=MessageApi();fun account():Account?=Account()
 fun reset(){accountId="fixture";onStoreRead=null}
}
''',
  'Native.kt':'''package t.mma.hooks.items.autocache
import java.util.concurrent.atomic.AtomicInteger
class NativeMediaCache(c:t.mma.hooks.core.FeatureContext){
 fun install()=false
 fun complete(m:t.mma.hooks.api.model.WeChatMessage):Boolean{completeCalls.incrementAndGet();onComplete?.invoke();return false}
 fun submit(m:t.mma.hooks.api.model.WeChatMessage):Boolean{submitCalls.incrementAndGet();return true}
 companion object {
  val completeCalls=AtomicInteger();val submitCalls=AtomicInteger()
  @Volatile var onComplete:(()->Unit)?=null
  fun reset(){completeCalls.set(0);submitCalls.set(0);onComplete=null}
 }
}
''',
  'Test.kt':'''package t.mma.hooks.items.autocache
import t.mma.hooks.core.*
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatMessage
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
fun field(o:Any,n:String):java.lang.reflect.Field=o.javaClass.getDeclaredField(n).apply{isAccessible=true}
fun lifecycle(){
 val c=FeatureContext()
 val feature=AutoCacheFeature();val storage=t.mma.preferences.HchatStorage
 feature.onFeatureInstall(c);check(field(feature,"runningResources").get(feature)==null)
 repeat(20){
  storage.toggle(true);val scope=field(feature,"runningResources").get(feature) as FeatureResourceScope
  check(!scope.isClosed());storage.toggle(true);check(field(feature,"runningResources").get(feature)===scope)
  storage.toggle(false);check(scope.isClosed() && field(feature,"runningResources").get(feature)==null)
 }
 storage.toggle(true);val late=storage.listeners.single()
 val own=feature.javaClass.superclass.getDeclaredField("scope").apply{isAccessible=true}.get(feature) as FeatureResourceScope
 own.close();check(storage.listeners.isEmpty());late.onSharedPreferenceChanged(storage.prefs,"enable")
 check(field(feature,"runningResources").get(feature)==null)
 storage.enabled=false
 repeat(30){
  val runtime=AutoCacheRuntime(c){}
  val worker=field(runtime,"worker").get(runtime) as ScheduledExecutorService
  worker.schedule({error("closed task executed")},1,TimeUnit.DAYS)
  val pending=field(runtime,"pending").get(runtime) as MutableSet<String>
  val submitted=field(runtime,"lastSubmitted").get(runtime) as MutableMap<String,Long>
  pending.add("old");submitted["old"]=1L
  runtime.shutdown();runtime.shutdown();runtime.start()
  check(worker.isShutdown && worker.awaitTermination(3,TimeUnit.SECONDS));check(pending.isEmpty()&&submitted.isEmpty())
  val ticket=field(runtime,"installation").get(runtime)
  val f=ticket.javaClass.getDeclaredField("closed").apply{isAccessible=true}
  check(f.getBoolean(ticket))
 }
 // Force rejection while runtime is active; both admission maps must be released.
 val rejected=AutoCacheRuntime(c){}
 val rw=field(rejected,"worker").get(rejected) as ScheduledExecutorService;rw.shutdown()
 val rp=field(rejected,"pending").get(rejected) as MutableSet<String>
 val rs=field(rejected,"lastSubmitted").get(rejected) as MutableMap<String,Long>
 val enqueue=rejected.javaClass.getDeclaredMethod("enqueue",FeatureContext::class.java,t.mma.hooks.api.model.WeChatMessage::class.java,String::class.java,String::class.java,Integer.TYPE).apply{isAccessible=true}
 rp.add("rejected");rs["rejected"]=1L
 enqueue.invoke(rejected,c,t.mma.hooks.api.model.WeChatMessage(),"fixture","rejected",0)
 check(rp.isEmpty() && rs.isEmpty());rejected.shutdown()
 rp.add("late");rs["late"]=1L
 enqueue.invoke(rejected,c,t.mma.hooks.api.model.WeChatMessage(),"fixture","late",0)
 check(rp.isEmpty() && rs.isEmpty())
 val failedRead=AutoCacheRuntime(c){}
 val fp=field(failedRead,"pending").get(failedRead) as MutableSet<String>
 val fs=field(failedRead,"lastSubmitted").get(failedRead) as MutableMap<String,Long>
 fp.add("read");fs["read"]=1L;storage.failReads=true
 enqueue.invoke(failedRead,c,t.mma.hooks.api.model.WeChatMessage(),"fixture","read",720)
 val fw=field(failedRead,"worker").get(failedRead) as ScheduledExecutorService
 fw.schedule({},5100,TimeUnit.MILLISECONDS).get(8,TimeUnit.SECONDS)
 check(fp.isEmpty() && fs.isEmpty());storage.failReads=false;failedRead.shutdown()
 val old=AutoCacheRuntime(c){};old.shutdown();val fresh=AutoCacheRuntime(c){}
 check(!(field(fresh,"worker").get(fresh) as ScheduledExecutorService).isShutdown)
 fresh.shutdown()
  println("PASS lifecycle: disabled feature has no runtime; 20 preference toggles, stale listener rejection; 30 fresh workers, delayed-task cancellation, ticket close, maps cleared, idempotence, closed start, rejected enqueue and failed preference read")
}

fun submitBoundary(caseName:String){
 val c=FeatureContext();val storage=t.mma.preferences.HchatStorage
 storage.enabled=caseName!="disabled-at-entry";storage.failReads=false
 WeChatApis.reset();NativeMediaCache.reset()
 val runtime=AutoCacheRuntime(c){}
 val pending=field(runtime,"pending").get(runtime) as MutableSet<String>
 val submitted=field(runtime,"lastSubmitted").get(runtime) as MutableMap<String,Long>
 val worker=field(runtime,"worker").get(runtime) as ScheduledExecutorService
 val stopped=field(runtime,"stopped").get(runtime) as AtomicBoolean
 val native=NativeMediaCache(c)
 field(runtime,"native").set(runtime,native)
 val key="fixture:boundary:$caseName"
 pending.add(key);submitted[key]=-120_000L
 var storeRead=false
 when(caseName){
  "disable-during-complete"->NativeMediaCache.onComplete={
   // Change the backing value only: no preference listener / stopRuntime is delivered.
   check(!stopped.get());check(storage.enabled)
   storage.enabled=false
  }
  "account-changed-by-store"->WeChatApis.onStoreRead={
   check(WeChatApis.accountId=="fixture")
   storeRead=true;WeChatApis.accountId="other-account"
  }
 }
 val enqueue=runtime.javaClass.getDeclaredMethod("enqueue",FeatureContext::class.java,WeChatMessage::class.java,String::class.java,String::class.java,Integer.TYPE).apply{isAccessible=true}
 try {
  enqueue.invoke(runtime,c,WeChatMessage(),"fixture",key,0)
  // The single worker runs the 500ms enqueue before this barrier; no polling is used.
  worker.schedule({},700,TimeUnit.MILLISECONDS).get(8,TimeUnit.SECONDS)
  check(!stopped.get()){ "$caseName accidentally stopped the runtime; submission guard was not exercised" }
  if(caseName=="normal-enabled"){
   check(NativeMediaCache.completeCalls.get()==1){"enabled task skipped native completion check"}
   check(NativeMediaCache.submitCalls.get()==1){"enabled task must submit once"}
   check(key in pending && (submitted[key]?:0)>0){"successful submission lost retry/dedup state"}
  }else{
   check(NativeMediaCache.submitCalls.get()==0){"$caseName submitted after its enable/account became invalid"}
   check(pending.isEmpty()&&submitted.isEmpty()){"$caseName retained admission state"}
   if(caseName=="disabled-at-entry")check(NativeMediaCache.completeCalls.get()==0)
   else check(NativeMediaCache.completeCalls.get()==1){"$caseName did not reach the real completion/submission boundary"}
   if(caseName=="disable-during-complete")check(!storage.enabled)
   if(caseName=="account-changed-by-store")check(storeRead && WeChatApis.accountId=="other-account")
  }
  println("PASS submit boundary: $caseName")
 }finally{
  runtime.shutdown();check(worker.awaitTermination(3,TimeUnit.SECONDS))
  NativeMediaCache.reset();WeChatApis.reset();storage.enabled=false
 }
}

fun main(args:Array<String>){
 val selected=args.firstOrNull()?:"all"
 if(selected=="all")lifecycle()
 val cases=listOf("disabled-at-entry","disable-during-complete","account-changed-by-store","normal-enabled")
 for(caseName in cases)if(selected=="all"||selected==caseName)submitBoundary(caseName)
}
'''
 }
 for n,s in stubs.items():(p/n).write_text(s,encoding='utf-8')
 source=source_path('app/src/main/java/t/mma/hooks/items/autocache/AutoCacheFeature.kt')
 s=source.read_text(encoding='utf-8');assert 'resources.register {' in s and 'registerSubscription(observer.subscribe' in s
 assert s.index('resources.register { runtime.shutdown() }')<s.index('runtime.start()')
 assert 'catch (error: java.util.concurrent.RejectedExecutionException)' in s
 sources=[source,source_path('app/src/main/java/t/mma/hooks/core/DexInstallScheduler.kt'),source_path('app/src/main/java/t/mma/hooks/core/FeatureResourceScope.kt')]
 compiler_cp=os.pathsep.join(map(str,sorted(libs.glob('*.jar'))))
 compile_cp=os.pathsep.join(map(str,(std,sdk)))
 classes=p/'classes'
 classes.mkdir()
 runtime_cp=os.pathsep.join(map(str,(classes,std,sdk)))
 subprocess.run([java,'-Xmx256m','-cp',compiler_cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',compile_cp,'-d',str(classes),*map(str,p.glob('*.kt')),*map(str,sources)],check=True,timeout=90)
 subprocess.run([java,'-cp',runtime_cp,'t.mma.hooks.items.autocache.TestKt',args.case],check=True,timeout=40)
