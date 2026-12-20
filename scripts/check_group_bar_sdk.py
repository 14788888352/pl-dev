"""Compile group-bar production classes against Android SDK; project service stubs only."""
from pathlib import Path
import os,shutil,subprocess,tempfile
r=Path(__file__).resolve().parents[1]
toolchain=next((p/'.toolchain' for p in (r,*r.parents) if (p/'.toolchain').is_dir()),r.parent/'.toolchain')
libs=Path(os.environ.get('KOTLIN_LIB_DIR') or os.environ.get('PL_KOTLIN_LIBS') or '') if (os.environ.get('KOTLIN_LIB_DIR') or os.environ.get('PL_KOTLIN_LIBS')) else next((p for p in (toolchain/'folded-kotlin',Path('/tmp/pl-kotlin-libs')) if p.is_dir()),toolchain/'folded-kotlin')
std=next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
java=os.environ.get('JAVA') or (str(Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java')) if os.environ.get('JAVA_HOME') else None)
if not java:
 java_path=next((p for pattern in ('jdk-*/bin/java.exe','jdk-*/bin/java') for p in toolchain.glob(pattern)),None)
 java=str(java_path) if java_path else shutil.which('java') or 'java'
sdk=Path(os.environ.get('ANDROID_JAR') or toolchain/'android-sdk/platforms/android-36/android.jar')
tmp_root=toolchain/'ct-tmp';tmp_root.mkdir(parents=True,exist_ok=True)
sources={
'Core.kt':'''package t.mma.hooks.core
open class BaseFeature {open fun featureId()="";open fun name()="";open fun onFeatureInit(context:FeatureContext){};open fun onFeatureInstall(context:FeatureContext){};open fun onFeatureDestroy(context:FeatureContext){};fun registerSettingsProvider(p:Any){};fun trackResource(release:()->Unit){}}
class FeatureContext {fun hostContext():android.content.Context=TODO();fun hostClassLoader():ClassLoader=TODO()}
object HookRegistry {fun get()=this;fun hook(m:java.lang.reflect.Member,h:de.robv.android.xposed.XC_MethodHook):de.robv.android.xposed.XC_MethodHook.Unhook=TODO();fun unhook(h:de.robv.android.xposed.XC_MethodHook.Unhook?){}}
''',
'Xposed.kt':'''package de.robv.android.xposed
open class XC_MethodHook {class Unhook;class MethodHookParam(val thisObject:Any,val args:Array<Any?>){var result:Any?=null};open fun beforeHookedMethod(param:MethodHookParam){};open fun afterHookedMethod(param:MethodHookParam){}}
object XposedBridge {fun invokeOriginalMethod(m:java.lang.reflect.Member,o:Any,a:Array<Any?>):Any?=null}
''',
'Store.kt':'''package t.mma.preferences
object HchatStorage {fun preferences(c:android.content.Context,n:String):android.content.SharedPreferences=TODO()}
''',
'Ui.kt':'''package t.mma.ui
object FeatureSettingsProvider {const val CATEGORY_ENHANCE="enhance"}
open class SimpleFeatureSettingsProvider(a:String,b:String,c:String,d:String,e:Boolean)
''',
'Utils.kt':'''package t.mma.utils
object HLog {fun w(s:String){};fun d(s:String){};fun i(s:String){};fun e(s:String,t:Throwable?=null){}}
object KavaReflector {fun findFieldRecursive(c:Class<*>,n:String):java.lang.reflect.Field?=null;fun findMethodRecursive(c:Class<*>,n:String,vararg t:Class<*>):java.lang.reflect.Method?=null}
''',
'Api.kt':'''package t.mma.hooks.api.core
object WeChatApis {fun currentActivity():ActivityApi?=null;fun contact()=Contact();fun databaseChanges():t.mma.hooks.api.runtime.WeChatDatabaseListenerApi?=null;fun conversationChanges():t.mma.hooks.api.conversation.WeChatConversationChangeApi?=null}
class ActivityApi {fun currentActivity():android.app.Activity?=null}
class Contact {fun contacts():Contacts?=null}
class Contacts {fun getPickerContacts()=listOf<User>();fun getPickerOfficialAccounts()=listOf<User>()}
class User(val wxId:String)
'''}

sources['Database.kt']='package t.mma.hooks.api.runtime\nclass WeChatDatabaseListenerApi {class QuerySubscription {fun unsubscribe(){}};fun install(){};fun subscribeQuery(callback:(String)->String):QuerySubscription?=null}\n'
sources['Change.kt']='package t.mma.hooks.api.conversation\nclass WeChatConversationChangeApi {class Subscription {fun unsubscribe(){}};fun subscribe(callback:(Any?)->Unit):Subscription?=null}\n'
sources['Group.kt']='package t.mma.hooks.items.conversationgroup\nobject ConversationGroupRuntime {fun afterDisabledRestore(context:android.content.Context,complete:(Boolean)->Unit){}}\n'
sources['ComposeRuntime.kt']='''package androidx.compose.runtime
class MutableState<T>(var value:T)
fun <T> mutableStateOf(value:T)=MutableState(value)
'''
with tempfile.TemporaryDirectory(prefix='groupbar-sdk-',dir=tmp_root) as td:
 p=Path(td)
 for name,text in sources.items():(p/name).write_text(text,encoding='utf-8')
 output=p/'classes';output.mkdir()
 cmd=[java,'-Xmx384m','-cp',os.pathsep.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',os.pathsep.join((str(std),str(sdk))),'-d',str(output),*map(str,p.glob('*.kt')),str(r/'app/src/main/java/t/mma/hooks/items/monetengine/MonetSurfaces.kt'),*map(str,(r/'app/src/main/java/t/mma/hooks/items/groupbar').glob('*.kt')),str(r/'app/src/main/java/t/mma/hooks/core/DexInstallScheduler.kt'),str(r/'app/src/main/java/t/mma/hooks/items/homeextension/HomeExtensionSurface.kt')]
 subprocess.run(cmd,check=True,timeout=45)
print('PASS production group bar store, feature and runtime Android SDK compile')
