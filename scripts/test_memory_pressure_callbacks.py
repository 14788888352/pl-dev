"""Run actual memory callback: registration, pressure gates, coalescing and failures."""
from pathlib import Path
import os
import subprocess,tempfile
r=Path(__file__).resolve().parents[1]
libs=Path(os.environ.get('KOTLIN_LIB_DIR','/tmp/pl-kotlin-libs'));std=next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
files={
'Android.kt':'''package android.content
import android.content.res.Configuration
interface ComponentCallbacks2 {fun onTrimMemory(level:Int);fun onLowMemory();fun onConfigurationChanged(newConfig:Configuration)
 companion object {const val TRIM_MEMORY_UI_HIDDEN=20;const val TRIM_MEMORY_RUNNING_LOW=10}}
open class Context {var registrations=0;val applicationContext:Context? get()=this;fun registerComponentCallbacks(c:ComponentCallbacks2){registrations++}}
''',
'Config.kt':'package android.content.res\nclass Configuration',
'Background.kt':'''package t.mma.hooks.items.backgroundbeauty
import java.util.concurrent.*
object BackgroundBeautyStore {
 var entered=CountDownLatch(1);var release=CountDownLatch(1);var calls=0;var fail=false
 fun trimMemory(){calls++;entered.countDown();check(release.await(3,TimeUnit.SECONDS));if(fail)error("decode lock failure")}
}
''',
'CustomNotify.kt':'''package t.mma.hooks.items.customnotify
object CustomNotificationRuntime {var calls=0;fun trimMemory(){calls++}}
''',
'KeywordNotify.kt':'''package t.mma.hooks.items.keywordnotify
object KeywordNotificationRuntime {var calls=0;fun trimMemory(){calls++}}
''',
'Avatar.kt':'package t.mma.ui.miuix\nobject AvatarMemoryCache {var calls=0;fun trimMemory(){calls++}}',
'Log.kt':'package t.mma.utils\nobject HLog {var errors=0;fun e(s:String,t:Throwable){errors++}}',
'Test.kt':'''import t.mma.hooks.core.ResourceMemoryCallbacks as C
import t.mma.hooks.items.backgroundbeauty.BackgroundBeautyStore as B
import t.mma.ui.miuix.AvatarMemoryCache as A
import t.mma.hooks.items.customnotify.CustomNotificationRuntime as N
import t.mma.hooks.items.keywordnotify.KeywordNotificationRuntime as K
import t.mma.utils.HLog
import android.content.Context
import java.util.concurrent.*
fun worker():ThreadPoolExecutor {val f=C.javaClass.getDeclaredField("cleaner");f.isAccessible=true;return f.get(C) as ThreadPoolExecutor}
fun flush(){worker().submit{}.get(3,TimeUnit.SECONDS)}
fun main(){
 val context=Context();C.install(context);C.install(context);check(context.registrations==1)
 C.onTrimMemory(5);C.onTrimMemory(20);check(worker().poolSize==0)
 C.onTrimMemory(10);check(B.entered.await(3,TimeUnit.SECONDS))
 repeat(100){C.onLowMemory()};check(worker().queue.isEmpty())
 B.release.countDown();flush();check(B.calls==1 && A.calls==1 && K.calls==1 && N.calls==1)
 B.fail=true;C.onLowMemory();flush();check(HLog.errors==1)
 check(A.calls==2 && K.calls==2 && N.calls==2)
 B.fail=false;C.onLowMemory();flush();check(B.calls==3 && A.calls==3 && K.calls==3 && N.calls==3)
 worker().shutdownNow()
 println("PASS production memory pressure callback: one registration, pressure gates, coalescing, isolated cache failures, all cache owners trimmed and retry")
}
'''}
with tempfile.TemporaryDirectory() as td:
 p=Path(td)
 classes=p/'classes';classes.mkdir()
 for name,content in files.items():(p/name).write_text(content)
 subprocess.run(['java','-Xmx256m','-cp',os.pathsep.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(classes),*map(str,p.glob('*.kt')),str(r/'app/src/main/java/t/mma/hooks/core/ResourceMemoryCallbacks.kt')],check=True,timeout=45)
 subprocess.run(['java','-cp',os.pathsep.join((str(classes),str(std))),'TestKt'],check=True,timeout=15)
