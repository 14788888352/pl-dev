"""Compile production Java/Kotlin consumers against real DexKit ABI; no Gradle/native load."""
from pathlib import Path
import os, subprocess, tempfile
r = Path(__file__).resolve().parents[1]
libs = Path(os.environ.get('KOTLIN_LIB_DIR', '/tmp/pl-kotlin-libs'))
std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
dex = Path(os.environ.get('DEXKIT_JAR', '/tmp/pl-dexkit.jar'))
compiler = ['java', '-Xmx256m', '-cp', os.pathsep.join(map(str, libs.glob('*.jar'))),
            'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect']
core = r / 'app/src/main/java/t/mma/hooks/core/DexInstallScheduler.kt'
manager = r / 'app/src/main/java/t/mma/dexkit/DexKitBridgeManager.java'
holder = r / 'app/src/main/java/t/mma/dexkit/DexBridgeHolder.java'
script = r / 'app/src/main/java/t/mma/hooks/items/script/ScriptDexKitBridge.kt'
query_api = r / 'app/src/main/java/t/mma/hooks/core/DexKitQueryApi.kt'
with tempfile.TemporaryDirectory() as td:
 p = Path(td)
 classes = p / 'classes'; classes.mkdir()
 (p/'Log.kt').write_text('''package t.mma.utils
object HLog {@JvmStatic fun d(s:String){};@JvmStatic fun i(s:String){};@JvmStatic fun w(s:String){};@JvmStatic fun e(s:String,t:Throwable?=null){}}
object KavaReflector {fun loadClass(n:String,l:ClassLoader):Class<*>?=runCatching{l.loadClass(n)}.getOrNull();fun declaredMethods(c:Class<*>)=c.declaredMethods;fun declaredConstructors(c:Class<*>)=c.declaredConstructors}
''')
 (p/'Handler.kt').write_text('''package android.os
class Looper {companion object {fun getMainLooper()=Looper()}}
class Handler(l:Looper){fun removeCallbacks(r:Runnable){};fun postDelayed(r:Runnable,d:Long)=true}
''')
 cp = os.pathsep.join(map(str, [classes, std, dex]))
 subprocess.run(compiler+['-classpath',cp,'-d',str(classes),str(core),str(p/'Log.kt'),str(p/'Handler.kt')],check=True,timeout=45)
 (p/'DexFinder.java').write_text('package t.mma.dexkit; public class DexFinder {}')
 subprocess.run(['javac','-cp',cp,'-d',str(classes),str(p/'DexFinder.java'),str(manager),str(holder)],check=True,timeout=20)
 (p/'Test.kt').write_text('''package t.mma.hooks.items.script
import t.mma.hooks.core.DexInstallScheduler as D
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
fun main(){
 val bridge=ScriptDexKitBridge(null,null,ClassLoader.getSystemClassLoader())
 check(bridge.bridge()==null && bridge.holder()==null)
 check(bridge.findClassList(listOf("anchor")).isEmpty())
 check(bridge.findMemberList(listOf("anchor")).isEmpty())
 check(bridge.findClassList(emptyList()).isEmpty())
 // Accessing a managed holder must not require a native generation or pin.
 val manager=t.mma.dexkit.DexKitBridgeManager()
 val holder=t.mma.dexkit.DexBridgeHolder.managed(manager,t.mma.dexkit.DexFinder(),ClassLoader.getSystemClassLoader(),"fixture.apk")
 val managed=ScriptDexKitBridge(null,holder,ClassLoader.getSystemClassLoader(),manager)
 check(managed.holder()===holder && managed.holder()?.dexFinder===holder.dexFinder)
 check(!manager.hasRawCompatibilityLease() && manager.currentGenerationId()==0L)
 val active=AtomicInteger();val max=AtomicInteger();val pool=Executors.newFixedThreadPool(6)
 val jobs=(0 until 120).map{index->pool.submit{
  val task={val n=active.incrementAndGet();max.updateAndGet{maxOf(n,it)};Thread.yield();active.decrementAndGet();42}
  if(index%2==0) D.queryDexKit{task()} else D.queryDexKitTask(Callable{task()})
 }}
 jobs.forEach{it.get(5,TimeUnit.SECONDS)};pool.shutdown();check(max.get()==1)
 check(D.queryDexKit{D.queryDexKitTask(Callable{D.queryDexKit{42}})}==42)
 try{D.queryDexKitTask(Callable<Int>{error("expected")})}catch(_:IllegalStateException){}
 check(D.queryDexKit{43}==43)
 println("PASS Dex consumers: real DexKit Java/Kotlin ABI, empty/unavailable bridge, shared Java/Kotlin concurrency, nesting, exception recovery")
}
''')
 tests = p / 'tests'; tests.mkdir()
 subprocess.run(compiler+['-classpath',cp,'-d',str(tests),str(query_api),str(script),str(p/'Test.kt')],check=True,timeout=60)
 subprocess.run(['java','-cp',os.pathsep.join([str(tests),cp]),'t.mma.hooks.items.script.TestKt'],check=True,timeout=15)
# Ensure the entire helper and native-backed conversion remain inside the gate.
s = script.read_text()
for method, collector in [('findClassList','collectClassMatches'),('findMemberList','collectMemberMatches')]:
 block=s[s.index('    fun '+method+'(usingStrings: List'):]
 block=block[:block.index('    fun '+method+'(vararg')]
 assert block.index('queryDexKit {') < block.index(collector+'(') < block.index('ArrayList(out)') < block.index('}.onFailure')
s=holder.read_text()
for name in ['findClassesByStrings','findMethodsByStrings']:
 assert f'manager.withCurrentBridge(bridge -> {name}Locked(bridge, anchorStrings))' in s
 assert f'queryDexKitTask(() -> {name}Locked(dexKitBridge, anchorStrings))' in s

# Runtime locator entry contracts; whole-file Android linkage is checked by Actions.
base=r/'app/src/main/java/t/mma/hooks/items'
contracts={
 'shortvideo/FinderFeedDetailResolver.kt':'DexInstallScheduler.queryDexKit { locateLocked(context) }',
 'messageforward/ChatLivePhotoResolver.kt':'DexInstallScheduler.queryDexKit { locateFreshLocked(context, logger) }',
 'selectedmessages/OfficialMassSendSender.kt':'DexInstallScheduler.queryDexKit { locateRuntimeLocked() }',
 'realtail/BeforeTransferNameQuery.kt':'DexInstallScheduler.queryDexKit { ensureReadyLocked() }',
}
for file,contract in contracts.items():
 source=(base/file).read_text();assert contract in source,file
mass=(base/'selectedmessages/OfficialMassSendSender.kt').read_text()
a=mass.index('    private fun locateRuntimeLocked()');b=mass.index('    private fun locateNativeSubmitRuntime',a)
assert 'locateEmojiRuntime(cacheKey)' in mass[a:b] and 'locateNativeSubmitRuntime(' in mass[a:b]

transfer=(r/'app/src/main/java/t/mma/hooks/items/payment/transfer/TransferReceiveAccountStore.kt').read_text()
assert 'DexInstallScheduler.queryDexKit { installLocked(context, logger) }' in transfer

# Early installation entry points must own the gate even when called directly.
for file in ['tablet/WeChatTabletFeature.kt', 'hotupdate/DisableHotUpdateFeature.kt']:
 source=(base/file).read_text()
 assert 'DexInstallScheduler.queryDexKit { installLocked(context, classLoader, dexKit) }' in source,file
 assert source.index('queryDexKit { installLocked') < source.index('private fun installLocked'),file
monet=(base/'monetengine/engine/MonetDexEvidenceCollector.kt').read_text()
assert 'DexInstallScheduler.queryDexKit {\n        collectLocked(bridge, candidates)' in monet

# Compatibility exposure remains process-pinned; appbrand has no DexKit service.
context=(r/'app/src/main/java/t/mma/hooks/core/FeatureContext.kt').read_text()
assert 'dexKitManager.rawCompatibilityBridge("legacy-feature-context")' in context
assert 'manager.rawCompatibilityBridge("legacy-holder")' in holder.read_text()
assert 'manager?.rawCompatibilityBridge("legacy-script")' in script.read_text()
runtime=(base/'script/ScriptPluginRuntime.kt').read_text()
for name, expression in {
 'dexKit': 'currentBridge.dexKit',
 'dexKitBridge': 'currentBridge.dexKit?.bridge()',
 'dexFinder': 'currentBridge.dexKit?.holder()?.dexFinder',
 'dexBridgeHolder': 'currentBridge.dexKit?.holder()'
}.items():
 assert f'set("{name}", {expression})' in runtime
start=runtime.index('fun installAppBrandProcess(')
end=runtime.index('        bridge = currentBridge',start)
assert 'scriptDir(hostAppContext)' in runtime[start:end]
assert 'ScriptDexKitBridge(' not in runtime[start:end]
bridge_source=(base/'script/ScriptPluginBridge.kt').read_text()
assert 'val dexKit: ScriptDexKitBridge? = null' in bridge_source
for path in (r/'app/src/main/java').rglob('*'):
 if path.suffix in ('.kt','.java'):
  assert 'context.dexKitBridge()' not in path.read_text(), str(path)
print('PASS compatibility boundaries: holder access without native generation/pin; raw getters pinned; appbrand four null globals; no internal context raw getter calls')
