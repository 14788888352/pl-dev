"""Compile early installers and Monet collector with SDK and real DexKit ABI, without Gradle."""
from pathlib import Path
import os, subprocess, tempfile
r=Path(__file__).resolve().parents[1]
base=r/'app/src/main/java/t/mma'
libs=Path(os.environ.get('KOTLIN_LIB_DIR','/tmp/pl-kotlin-libs'))
std=next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
sdk=Path(os.environ.get('ANDROID_JAR','/usr/lib/android-sdk/platforms/android-36/android.jar'))
dex=Path(os.environ.get('DEXKIT_JAR','/tmp/pl-dexkit.jar'))
compiler=['java','-Xmx256m','-cp',os.pathsep.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-jvm-target','17']
# Keep the compiler result authoritative even when Windows briefly locks a
# generated class during best-effort cleanup of this test-owned directory.
with tempfile.TemporaryDirectory(dir=os.environ.get('HCHAT_TEST_TMP'), ignore_cleanup_errors=True) as td:
 p=Path(td)
 stubs={
 'Core.kt':'''package t.mma.hooks.core
 open class BaseFeature {open fun featureId()="";open fun name()="";open fun onFeatureInit(c:FeatureContext){};open fun onFeatureInstall(c:FeatureContext){};fun registerSettingsProvider(p:Any){};fun trackResource(close:()->Unit){}}
 class FeatureContext {fun hostContext():android.content.Context=error("fixture");fun hostClassLoader():ClassLoader=error("fixture");fun dexKitBridge():org.luckypray.dexkit.DexKitBridge=error("fixture");fun dexKitManager():t.mma.dexkit.DexKitBridgeManager=error("fixture")}
 object HookRegistry {fun get()=this;fun hook(m:java.lang.reflect.Member,c:de.robv.android.xposed.XC_MethodHook)=de.robv.android.xposed.XC_MethodHook.Unhook();fun unhook(handle:de.robv.android.xposed.XC_MethodHook.Unhook){}}
 ''',
  'Xposed.kt':'''package de.robv.android.xposed
 open class XC_MethodHook {class Unhook;class MethodHookParam{var result:Any?=null;var args:Array<Any?> = emptyArray();var thisObject:Any?=null};open fun beforeHookedMethod(param:MethodHookParam){};open fun afterHookedMethod(param:MethodHookParam){}}
 object XposedBridge
''',
  'Log.kt':'''package t.mma.utils
 object HLog {fun d(s:String){};fun i(s:String){};fun w(s:String){};fun e(s:String,t:Throwable?=null){}}
 object KavaReflector {
  fun loadClass(name:String?,loader:ClassLoader?):Class<*>?=null
  fun declaredMethods(type:Class<*>?):List<java.lang.reflect.Method> = emptyList()
  fun findDeclaredMethod(type:Class<*>?,name:String?,vararg params:Class<*>):java.lang.reflect.Method?=null
  fun isStatic(method:java.lang.reflect.Method?)=false
  fun isAbstract(method:java.lang.reflect.Method?)=false
  fun isPublic(method:java.lang.reflect.Method?)=false
  fun modifiers(method:java.lang.reflect.Method?)=0
  fun invokeOrThrow(method:java.lang.reflect.Method?,receiver:Any?,vararg args:Any?):Any?=null
 }
 ''',
 'Storage.kt':'''package t.mma.preferences
object HchatStorage {fun preferences(c:android.content.Context,n:String):android.content.SharedPreferences=error("fixture");fun runtimePreferences(c:android.content.Context,n:String):android.content.SharedPreferences=error("fixture")}
''',
 'Version.kt':'''package t.mma.hooks.api.runtime
object WeChatVersionApi {fun build(c:android.content.Context,l:ClassLoader)=t.mma.hooks.api.model.WeChatVersionInfo("","",0L,"","","",0L,"","");fun buildCacheKey(c:android.content.Context,l:ClassLoader)="fixture"}
''',
 'Tablet.kt':'''package t.mma.hooks.items.tablet
class WeChatTabletSettingsProvider
object WeChatTabletSettings {const val PREFS_NAME="fixture";const val KEY_ENABLE="enable";const val DEFAULT_ENABLE=false}
''',
 'Hot.kt':'''package t.mma.hooks.items.hotupdate
class DisableHotUpdateSettingsProvider
object DisableHotUpdateSettings {const val PREFS_NAME="fixture";const val KEY_ENABLE="enable";const val DEFAULT_ENABLE=false}
''',
 }
 for name,s in stubs.items():(p/name).write_text(s)
 sources=[base/'dexkit/DexKitBridgeManager.java',base/'hooks/core/DexInstallScheduler.kt',base/'hooks/api/model/WeChatVersionInfo.kt',base/'dexkit/DexMethodCache.kt',base/'hooks/items/tablet/WeChatTabletFeature.kt',base/'hooks/items/hotupdate/DisableHotUpdateFeature.kt',base/'hooks/items/monetengine/engine/MonetDexEvidenceCollector.kt',base/'hooks/items/monetengine/engine/MonetModels.kt']
 classes=p/'classes';classes.mkdir()
 subprocess.run(compiler+['-classpath',os.pathsep.join(map(str,[std,sdk,dex])),'-d',str(classes),*map(str,p.glob('*.kt')),*map(str,sources)],check=True,timeout=55)
print('PASS complete early tablet/hot-update installers and Monet collector: SDK + real DexKit ABI compile')
