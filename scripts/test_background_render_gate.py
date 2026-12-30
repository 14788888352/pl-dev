"""Exercise production rendering gate and installation transitions with JVM stubs."""
from pathlib import Path
import os,subprocess,tempfile
r=Path(__file__).resolve().parents[1];lib=Path(os.environ.get('KOTLIN_LIB_DIR','/tmp/pl-kotlin-libs'));std=next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
s=(r/'app/src/main/java/t/mma/hooks/items/backgroundbeauty/BackgroundBeautyFeature.kt').read_text(encoding='utf-8');a=s.index('    private fun updateBackgroundHooks()');z=s.index('    @Synchronized fun destroy()',a)
failure=s[s.index('    private fun reportHookFailure('):s.index('    @Volatile private var configuredBackgroundSlots')]
main='''package t.mma.hooks.items.backgroundbeauty
object BackgroundBeautyFeature {const val ID="background_beauty"}
object BackgroundBeautyStore {val images=mutableSetOf<BackgroundBeautySettings.Slot>();fun hasImage(c:Any,s:BackgroundBeautySettings.Slot)=s in images}
 object HLog {fun e(s:String){};fun e(s:String,t:Throwable){}}
 object WeChatApis {fun version()=Version()}
 class Version {fun versionName()="8.0.79";fun versionCode()=3200L}
object ChatBackgroundInit {
 var active=0; var subscriptions=0; var listener:((Any)->Unit)?=null
 fun observe(c:Any,f:(Any)->Unit):AutoCloseable {
  check(++active==1);subscriptions++;listener=f
  return AutoCloseable{check(--active==0);listener=null}
 }
}
class Prefs {var enabled=true;fun getBoolean(k:String,d:Boolean)=enabled}
class Ctx {fun hostContext()=this}
class Runtime {
 val prefs=Prefs();val context=Ctx();val TAG="test"
  var backgroundRenderingEnabled=false;var backgroundHooksInstalled=false;var installs=0;var hookFailureLogCount=0
 var configuredBackgroundSlots=emptySet<BackgroundBeautySettings.Slot>()
 fun installActivityHooks():Boolean {installs++;return true}
 fun installTabHooks()=true
 fun installFragmentHooks()=true
 fun installSurfaceHooks()=true
 fun installBackgroundWriteHook()=true
 fun installWechatVerifiedPaths()=true
 fun installChatChromeLifecycle(){}
 var destroyed=false; var chatBackgroundObserver:AutoCloseable?=null; var bound=0
 fun bindNativeChatBackground(component:Any){bound++}
 fun update()=updateBackgroundHooks()
 '''+failure+s[a:z]+'''}
fun main(){
 for(enabled in listOf(false,true)) for(mask in 0 until 32){
  var reads=0
  val actual=BackgroundBeautySettings.needsRendering(enabled){slot->reads++;mask and (1 shl slot.ordinal)!=0}
  check(actual==(enabled && mask!=0));if(!enabled)check(reads==0)
 }
 val runtime=Runtime();runtime.update();check(runtime.installs==0 && !runtime.backgroundRenderingEnabled)
 BackgroundBeautyStore.images.add(BackgroundBeautySettings.Slot.ME);runtime.update();check(runtime.installs==1 && runtime.backgroundRenderingEnabled)
 runtime.update();check(runtime.installs==1)
 BackgroundBeautyStore.images.clear();runtime.update();check(!runtime.backgroundRenderingEnabled)
 BackgroundBeautyStore.images.add(BackgroundBeautySettings.Slot.CONTACTS);runtime.update();check(runtime.installs==1 && runtime.backgroundRenderingEnabled)
  check(ChatBackgroundInit.subscriptions==0)
  BackgroundBeautyStore.images.add(BackgroundBeautySettings.Slot.CHAT);runtime.update();runtime.update()
  check(ChatBackgroundInit.subscriptions==1 && ChatBackgroundInit.active==1)
  val late=ChatBackgroundInit.listener!!; late(Any()); check(runtime.bound==1)
  BackgroundBeautyStore.images.remove(BackgroundBeautySettings.Slot.CHAT);runtime.update();late(Any())
  check(ChatBackgroundInit.active==0 && runtime.bound==1 && runtime.backgroundRenderingEnabled)
  BackgroundBeautyStore.images.add(BackgroundBeautySettings.Slot.CHAT);runtime.update();check(ChatBackgroundInit.active==1)
  runtime.prefs.enabled=false;runtime.update();check(!runtime.backgroundRenderingEnabled && ChatBackgroundInit.active==0)
  runtime.prefs.enabled=true;runtime.update();check(ChatBackgroundInit.subscriptions==3 && runtime.installs==1)
  runtime.destroyed=true;ChatBackgroundInit.listener!!(Any());runtime.update();check(runtime.bound==1)
 println("PASS 64 rendering combinations; hidden-only skips background hooks; first image installs once; remove/restore/disable transitions")
}
'''
with tempfile.TemporaryDirectory() as td:
 p=Path(td);(p/'Main.kt').write_text(main,encoding='utf-8');jar=p/'classes'
 subprocess.run(['java','-Dfile.encoding=UTF-8','-Xmx256m','-cp',os.pathsep.join(map(str,lib.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(jar),str(p/'Main.kt'),str(r/'app/src/main/java/t/mma/hooks/items/backgroundbeauty/BackgroundBeautySettings.kt')],check=True,timeout=60)
 subprocess.run(['java','-cp',os.pathsep.join((str(jar),str(std))),'t.mma.hooks.items.backgroundbeauty.MainKt'],check=True,timeout=30)
