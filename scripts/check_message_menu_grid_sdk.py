"""Compile complete production menu runtime/settings against Android SDK; no Gradle/APK."""
from pathlib import Path
import os, shutil, subprocess, tempfile
r = Path(__file__).resolve().parents[1]
libs = Path(os.environ.get('PL_KOTLIN_LIBS', '')) if os.environ.get('PL_KOTLIN_LIBS') else None
libs = libs or (r/'.toolchain/folded-kotlin' if (r/'.toolchain/folded-kotlin').exists() else Path('/tmp/pl-kotlin-libs'))
std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
sdk = Path(os.environ.get('ANDROID_JAR', '')) if os.environ.get('ANDROID_JAR') else None
sdk = sdk or (r/'.toolchain/android-sdk/platforms/android-36/android.jar' if (r/'.toolchain/android-sdk/platforms/android-36/android.jar').exists() else Path('/usr/lib/android-sdk/platforms/android-36/android.jar'))
stubs = {
'X.kt': '''package de.robv.android.xposed
open class XC_MethodHook {
 open fun beforeHookedMethod(param:MethodHookParam){}
 open fun afterHookedMethod(param:MethodHookParam){}
 class Unhook
 class MethodHookParam {val thisObject:Any=Any();val args:Array<Any?> = emptyArray();val result:Any?=null;fun hasThrowable()=false;fun setObjectExtra(k:String,v:Any?){};fun getObjectExtra(k:String):Any?=null}
}
''',
'Core.kt': '''package t.mma.hooks.core
class FeatureContext {fun hostContext():android.content.Context=TODO();fun hostClassLoader():ClassLoader=TODO()}
class HookRegistry {fun hook(m:java.lang.reflect.Method,h:de.robv.android.xposed.XC_MethodHook)=de.robv.android.xposed.XC_MethodHook.Unhook();fun unhook(h:de.robv.android.xposed.XC_MethodHook.Unhook){};companion object{fun get()=HookRegistry()}}
''',
'Api.kt': '''package t.mma.hooks.api.message
object SingleMessageMenuLocator {fun menuCreateMethods(c:t.mma.hooks.core.FeatureContext,e:(String,Throwable)->Unit):List<java.lang.reflect.Method> = emptyList()}
object SingleMessageMenuAggregateApi {const val GROUP_ITEM_ID:Int=0x48434D47;fun customIconFor(item:android.view.MenuItem):android.graphics.drawable.Drawable?=null;fun customIconForItemId(item:android.view.MenuItem):android.graphics.drawable.Drawable?=null}
''',
'Reflect.kt': '''package t.mma.utils
object HLog {fun i(s:String){};fun e(s:String,t:Throwable?=null){}}
object KavaReflector {
 fun loadClass(n:String,c:ClassLoader):Class<*>?=null
 fun findDeclaredField(c:Class<*>,n:String):java.lang.reflect.Field?=null
 fun findDeclaredMethod(c:Class<*>,n:String,vararg t:Class<*>):java.lang.reflect.Method?=null
 fun declaredMethods(c:Class<*>):List<java.lang.reflect.Method> = emptyList()
 fun readField(f:java.lang.reflect.Field,o:Any):Any?=null
 fun writeField(f:java.lang.reflect.Field,o:Any,v:Any?)=true
 fun invokeOrThrow(m:java.lang.reflect.Method,o:Any,vararg a:Any?):Any?=null
}
''',
'Storage.kt': '''package t.mma.preferences
object HchatStorage {fun preferences(c:android.content.Context,n:String):android.content.SharedPreferences=TODO()}
''',
'Ui.kt': '''package t.mma.ui
interface FeatureSettingsProvider {companion object{const val CATEGORY_ENHANCE=""}}
open class SimpleFeatureSettingsProvider(a:String,b:String,c:String,d:String,e:Boolean)
'''
}
tmp_root = r/'.toolchain/ct-tmp'
tmp_root.mkdir(parents=True, exist_ok=True)
with tempfile.TemporaryDirectory(dir=tmp_root) as td:
 p=Path(td)
 for n,s in stubs.items(): (p/n).write_text(s)
 src = r/'app/src/main/java/t/mma/hooks/items/messagemenuextension'
 output=p/'classes'; output.mkdir()
 java=os.environ.get('JAVA') or shutil.which('java')
 if not java and os.environ.get('JAVA_HOME'):
  java=str(Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java'))
 if not java:
  toolchain=next((p for p in (r/'.toolchain',r.parent/'.toolchain') if (p/'folded-kotlin').exists()),r.parent/'.toolchain')
  java_path=next((p for pattern in ('jdk-*/bin/java.exe','jdk-*/bin/java') for p in toolchain.glob(pattern)),None)
  java=str(java_path) if java_path else 'java'
 command=[java,'-Xmx256m','-cp',os.pathsep.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',os.pathsep.join([str(std),str(sdk)]),'-d',str(output)]
 tint = r/'app/src/main/java/t/mma/hooks/items/messagemenuaggregate/MessageMenuAggregateTint.kt'
 subprocess.run(command + [str(f) for f in p.glob('*.kt')] + [str(src/n) for n in ['MessageMenuExtensionSettings.kt','MessageMenuGridGeometry.kt','MessageMenuGridRuntime.kt']] + [str(tint)],check=True,timeout=90)
 print('PASS complete production MessageMenuGridRuntime + settings Android SDK compilation; dependency stubs only; not APK/R8/host execution')
