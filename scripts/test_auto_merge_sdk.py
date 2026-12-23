"""Compile auto-merge production sources against SDK and existing dependency ABI, without Gradle."""
from pathlib import Path
import os
import subprocess,tempfile
r=Path(__file__).resolve().parents[1];s=r/'app/src/main/java/t/mma'
workspace=r.parent;toolchain=workspace/'.toolchain'
libs=Path(os.environ.get('KOTLIN_LIB_DIR','')) if os.environ.get('KOTLIN_LIB_DIR') else None
libs=libs if libs and libs.exists() else next((p for p in (toolchain/'folded-kotlin',Path('/tmp/pl-kotlin-libs')) if p.exists()),None)
if libs is None: raise SystemExit('KOTLIN_LIB_DIR 未设置，且未找到工作区 .toolchain/folded-kotlin')
java_home=Path(os.environ['JAVA_HOME']) if os.environ.get('JAVA_HOME') else next((p for p in sorted(toolchain.glob('jdk*/')) if p.exists()),None)
java=Path(os.environ['JAVA_BIN']) if os.environ.get('JAVA_BIN') else None
if java is None and java_home:
 java=next((p for p in (java_home/'bin/java.exe',java_home/'bin/java') if p.exists()),None)
java=str(java or 'java')
pathsep=os.pathsep
abi_candidates=[
 Path(os.environ['HCHAT_KOTLIN_ABI']) if os.environ.get('HCHAT_KOTLIN_ABI') else None,
 r/'app/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes',
]
javac_candidates=[
 Path(os.environ['HCHAT_JAVA_ABI']) if os.environ.get('HCHAT_JAVA_ABI') else None,
 r/'app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes',
]
abi_roots=[p for p in abi_candidates+javac_candidates if p and p.exists()]
android_sdk=Path(os.environ['ANDROID_SDK_ROOT']) if os.environ.get('ANDROID_SDK_ROOT') else toolchain/'android-sdk'
android_jar=android_sdk/'platforms/android-36/android.jar'
cp=[*abi_roots,android_jar]
gradle_cache=toolchain/'gradle-home/caches'
if gradle_cache.exists():
 cp+=list((gradle_cache/'modules-2/files-2.1').glob('*/*/*/*/*.jar'))
 cp+=list(gradle_cache.glob('*/transforms/*/transformed/*/jars/classes.jar'))
cp+=list(libs.glob('*.jar'))
feature_sources=list((s/'hooks/items/automerge').glob('*.kt'))+list((s/'hooks/items/autooriginal').glob('*.kt'))
sources=feature_sources+[s/'hooks/core'/n for n in ['BaseFeature.kt','Feature.kt','FeatureContext.kt','FeatureResourceScope.kt','PreferenceRuntimeOwner.kt','HookRegistry.kt']]+[s/'ui/SimpleFeatureSettingsProvider.kt',s/'dexkit/DexKitBridgeManager.java']
test_tmp_root=Path(os.environ.get('HCHAT_TEST_TMPDIR',toolchain/'ct-tmp'))
test_tmp_root.mkdir(parents=True,exist_ok=True)
with tempfile.TemporaryDirectory(dir=test_tmp_root) as td:
    if not abi_roots:
        # A clean checkout may not contain Gradle's compiled project ABI. Keep this
        # regression runnable on Windows by compiling the production AutoMerge
        # sources against a minimal source SDK that models only their public seams.
        sources=list(feature_sources)
        fallback={
            'Core.kt': '''package t.mma.hooks.core
import android.content.Context
import android.content.SharedPreferences
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Method
class FeatureContext(private val host: Context) { fun hostContext()=host; fun hostClassLoader()=javaClass.classLoader }
class FeatureResourceScope(private val onError:(Throwable)->Unit) { fun isClosed()=false; fun register(action:()->Unit){}; fun close(){} }
class PreferenceRuntimeOwner(prefs:SharedPreferences, keys:Set<String>, enabled:()->Boolean, create:(FeatureResourceScope)->Unit, onError:(Throwable)->Unit) { fun start(){}; fun close(){} }
abstract class BaseFeature { abstract fun featureId():String; abstract fun name():String; protected open fun onFeatureInit(context:FeatureContext){}; protected abstract fun onFeatureInstall(context:FeatureContext); protected open fun onFeatureDestroy(context:FeatureContext){}; protected fun registerSettingsProvider(provider:Any?){} }
object HookRegistry { private val hooks=mutableListOf<Any>(); fun get()=this; fun hook(method:Method, callback:XC_MethodHook):Any { val h=Any(); hooks+=h; return h }; fun unhook(handle:Any){hooks.remove(handle)} }
''',
            'Utils.kt': '''package t.mma.utils
import java.lang.reflect.Field
import java.lang.reflect.Method
object HLog { fun e(message:String, error:Throwable?=null){} }
object KavaReflector { fun loadClass(name:String?, loader:ClassLoader?):Class<*>?=null; fun findDeclaredMethod(c:Class<*>, n:String, vararg p:Class<*>):Method?=null; fun findMethodRecursive(c:Class<*>,n:String,vararg p:Class<*>):Method?=null; fun findDeclaredField(c:Class<*>,n:String):Field?=null; fun readField(f:Field?,o:Any?):Any?=null; fun invokeOrThrow(m:Method?,o:Any?,vararg args:Any?):Any?=null }
''',
            'Ui.kt': '''package t.mma.ui
interface FeatureSettingsProvider { companion object { const val CATEGORY_PRACTICAL="practical"; const val CATEGORY_ENHANCE="enhance" } }
open class SimpleFeatureSettingsProvider(val id:String,val title:String,val subtitle:String,val category:String,val newFeature:Boolean=false):FeatureSettingsProvider
''',
            'Prefs.kt': '''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
object HchatStorage { fun preferences(context:Context,name:String):SharedPreferences = context.getSharedPreferences(name,0) }
''',
            'Xposed.kt': '''package de.robv.android.xposed
open class XC_MethodHook { open class MethodHookParam { val thisObject:Any?=null; val args=emptyArray<Any?>();var result:Any?=null;fun setObjectExtra(k:String,v:Any?){};fun getObjectExtra(k:String):Any?=null; fun hasThrowable()=false }; protected open fun beforeHookedMethod(param:MethodHookParam){}; protected open fun afterHookedMethod(param:MethodHookParam){} }
'''
        }
        for name,text in fallback.items():
            path=Path(td)/name
            path.write_text(text,encoding='utf-8')
            sources.append(path)
    p=Path(td)/'Toggle.kt'
    p.write_text('package t.mma.ui\nobject FeatureToggleRegistry {fun isEnabled(c:android.content.Context,id:String)=false}')
    sources.append(p)
    classes=Path(td)/'classes';classes.mkdir()
    friend_args=[]
    if abi_roots: friend_args=['-Xfriend-paths='+pathsep.join(map(str,abi_roots))]
    compiler_args=['-Xmx512m','-cp',pathsep.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-jvm-target','17',*friend_args,'-nowarn','-no-stdlib','-no-reflect','-classpath',pathsep.join(map(str,cp)),'-d',str(classes),*map(str,sources)]
    arg_file=Path(td)/'kotlinc.args'
    arg_file.write_text('\n'.join(compiler_args),encoding='utf-8')
    result=subprocess.run([java,'@'+str(arg_file)],capture_output=True,text=True,timeout=90)
    print(result.stdout,end='');print(result.stderr,end='');
    if result.returncode: raise SystemExit(result.returncode)
mode='cached project/dependency ABI with production core' if abi_roots else 'explicit source fixture for core/dependency seams'
print(f'PASS {len(feature_sources)} complete auto merge/original production sources + SDK36 compile ({mode}); UI/Gradle/R8/device excluded')
