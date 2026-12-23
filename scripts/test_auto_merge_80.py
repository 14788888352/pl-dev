"""Run 8.0.80 production gallery/picker hooks with exact, explicit JVM ABI fixtures.

The fixture models the verified DEX reducer/transition behavior, not an APK/device.
Runs the unchanged 8.0.78 regression first, without Gradle.
"""
from pathlib import Path
import os
import re
import runpy
import subprocess
import tempfile

repo = Path(__file__).resolve().parents[1]
runtime = (repo / "app/src/main/java/t/mma/hooks/items/automerge/AutoMergeRuntime.kt").read_text(encoding="utf-8")
doc = (repo / "docs/AUTO_MERGE.md").read_text(encoding="utf-8")

# Both version profiles must remain explicit and independently named.
assert 'val packageInfo = host.packageManager.getPackageInfo(host.packageName, 0)' in runtime
assert 'val versionCode = packageInfo.versionCode.toLong()' in runtime
assert '"8.0.78/3180" to PROFILE_8078' in runtime
assert '"8.0.80/3220" to PROFILE_8080' in runtime
assert 'PROFILE_BY_VERSION["$version/$versionCode"]' in runtime
assert '8.0.78/3180、8.0.80/3220' in runtime
assert 'albumTask = "l93.c0\\$\\$f"' in runtime
assert 'previewTask = "l93.q3\\$\\$k"' in runtime
assert 'albumTask = "db3.e0\\$\\$e"' in runtime
assert 'previewTask = "db3.s3\\$\\$k"' in runtime

# 8.0.80 AlbumPreviewUI ABI.
assert 'albumContainer = "l2"' in runtime
assert 'albumCheckbox = "m2"' in runtime
assert 'albumState = "k2"' in runtime

# 8.0.80 ImagePreviewUI ABI.
assert 'previewContainer = "V1"' in runtime
assert 'previewCheckbox = "W1"' in runtime
assert 'previewState = "U1"' in runtime

# Resolution must select the profile by exact host version before any hook is installed.
assert 'val profile = PROFILE_BY_VERSION["$version/$versionCode"]' in runtime
assert 'val bindings = listOf(resolve(false, profile), resolve(true, profile))' in runtime
assert 'requiredField(task, "d").also { check(it.type == page) }' in runtime
assert '自动勾选合并尚未适配微信 $version/$versionCode' in runtime

# The compatibility boundary and test contract must be visible to maintainers.
assert "8.0.78/3180、8.0.80/3220双 profile" in doc
assert "db3.e0$$e" in doc
assert "db3.s3$$k" in doc
assert "l2:View" in doc and "m2:CheckBox" in doc and "k2:boolean" in doc
assert "JADX 输出将该 DEX 字段 `m2` 显示为 `f710m2`" in doc
assert "V1:View" in doc and "W1:CheckBox" in doc and "U1:boolean" in doc

common = runpy.run_path(str(repo / 'scripts/test_auto_merge.py'))
sources = dict(common['sources'])
sources['Ui.kt'] = sources['Ui.kt'].replace('val newFeature:Boolean)', 'val newFeature:Boolean=false)')
sources.update({
'Context.kt': '''package android.content
open class Context {val packageName="com.tencent.mm";val packageManager=android.content.pm.PackageManager()}
class Intent {
 var source:Int?=3;var toUser:String?="room@chatroom";val extras=mutableMapOf<String,Any?>()
 fun getIntExtra(k:String,d:Int)=if(k=="query_source_type") source?:d else extras[k] as? Int?:d
 fun getStringExtra(k:String)=if(k=="GalleryUI_ToUser") toUser else extras[k] as? String
 fun getBooleanExtra(k:String,d:Boolean)=extras[k] as? Boolean?:d
 fun putExtra(k:String,v:Boolean):Intent {extras[k]=v;return this}
}
interface SharedPreferences {
 fun getBoolean(k:String,d:Boolean):Boolean
 fun registerOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener)
 fun unregisterOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener)
 fun interface OnSharedPreferenceChangeListener {fun onSharedPreferenceChanged(p:SharedPreferences,k:String?)}
}
class Prefs:SharedPreferences {
 var value:Boolean?=null;val listeners=mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
 override fun getBoolean(k:String,d:Boolean)=value?:d
 override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners.add(l)}
 override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners.remove(l)}
 fun set(v:Boolean){value=v;listeners.toList().forEach{it.onSharedPreferenceChanged(this,"auto_merge_enable")}}
}
''',
'Pm.kt': '''package android.content.pm
class PackageInfo {var versionName:String?="8.0.80";var versionCode=3220}
class PackageManager {val info=PackageInfo();fun getPackageInfo(n:String,f:Int)=info}
''',
'Activity.kt': '''package android.app
open class Activity:android.content.Context() {var intent=android.content.Intent();var isFinishing=false;var isDestroyed=false}
''',
'Bundle.kt': 'package android.os\nclass Bundle\n',
'Xposed.kt': '''package de.robv.android.xposed
open class XC_MethodHook {
 class MethodHookParam(val thisObject:Any,val args:Array<Any?>,var result:Any?=null,var failure:Throwable?=null){fun hasThrowable()=failure!=null}
 protected open fun beforeHookedMethod(p:MethodHookParam){}
 protected open fun afterHookedMethod(p:MethodHookParam){}
 fun before(p:MethodHookParam)=beforeHookedMethod(p)
 fun after(p:MethodHookParam)=afterHookedMethod(p)
}
''',
'Core.kt': '''package t.mma.hooks.core
import java.lang.reflect.Method
import de.robv.android.xposed.XC_MethodHook
class FeatureContext(val host:android.content.Context=android.content.Context()) {fun hostContext()=host;fun hostClassLoader()=javaClass.classLoader}
class Handle(val m:Method)
class HookRegistry {
  val hooks=linkedMapOf<Method,XC_MethodHook>()
  var failHookClass:String?=null
  fun hook(m:Method,c:XC_MethodHook):Handle {check(m.declaringClass.name!=failHookClass){"fixture hook failure"};check(!hooks.containsKey(m));hooks[m]=c;return Handle(m)}
 fun unhook(h:Handle){hooks.remove(h.m)}
 fun fire(o:Any){hooks.entries.firstOrNull{it.key.declaringClass==o.javaClass}?.value?.after(XC_MethodHook.MethodHookParam(o,emptyArray()))}
 fun call(m:Method,o:Any,args:Array<Any?> = emptyArray(),body:()->Any?):Any? {
  val callback=hooks[m];val p=XC_MethodHook.MethodHookParam(o,args);callback?.before(p)
  try {p.result=body()} catch(t:Throwable){p.failure=t}
  callback?.after(p);p.failure?.let{throw it};return p.result
 }
 companion object {val instance=HookRegistry();fun get()=instance}
}
abstract class BaseFeature {
 abstract fun featureId():String;abstract fun name():String
 protected open fun onFeatureInit(c:FeatureContext){};protected abstract fun onFeatureInstall(c:FeatureContext)
 protected open fun onFeatureDestroy(c:FeatureContext){};protected fun registerSettingsProvider(p:Any){}
 fun start(c:FeatureContext){onFeatureInit(c);onFeatureInstall(c)};fun stop(c:FeatureContext){onFeatureDestroy(c)}
}
''',
'Util.kt': '''package t.mma.utils
import java.lang.reflect.Field
import java.lang.reflect.Method
object HLog {val errors=mutableListOf<String>();fun e(s:String,t:Throwable?=null){errors.add(s+":"+t?.message)}}
object KavaReflector {
 var missingClass:String?=null
 fun loadClass(n:String,c:ClassLoader):Class<*>?=if(n==missingClass)null else runCatching{Class.forName(n,false,c)}.getOrNull()
 fun findDeclaredMethod(c:Class<*>,n:String,vararg p:Class<*>):Method?=runCatching{c.getDeclaredMethod(n,*p).apply{isAccessible=true}}.getOrNull()
 fun findMethodRecursive(c:Class<*>,n:String):Method?=runCatching{c.getMethod(n).apply{isAccessible=true}}.getOrNull()
 fun findDeclaredField(c:Class<*>,n:String):Field?=runCatching{c.getDeclaredField(n).apply{isAccessible=true}}.getOrNull()
 fun readField(f:Field?,o:Any?):Any?=f?.get(o)
 fun invokeOrThrow(m:Method?,o:Any?,vararg a:Any?):Any?=m!!.invoke(o,*a)
}
''',
'Storage.kt': '''package t.mma.preferences
object HchatStorage {
 val prefs=android.content.Prefs();val originalPrefs=android.content.Prefs()
 fun preferences(c:android.content.Context,n:String):android.content.SharedPreferences=if(n.contains("original"))originalPrefs else prefs
}
''',
'Pages.kt': '''package com.tencent.mm.plugin.gallery.ui
class AlbumPreviewUI:android.app.Activity() {
 val m=db3.a();val l2=android.view.View();val m2=android.widget.CheckBox();var k2=false;var original=false;var R1=3;var v2=0
  init {l2.action={k2=!k2;m2.isChecked=k2}}
  fun onCreate(b:android.os.Bundle?) {t.mma.hooks.core.HookRegistry.get().call(javaClass.getDeclaredMethod("onCreate",android.os.Bundle::class.java),this,arrayOf(b)){R1=intent.getIntExtra("query_source_type",3);original=intent.getBooleanExtra("key_send_raw_image",false)||intent.getBooleanExtra("send_raw_img",false)}}
}
class ImagePreviewUI:android.app.Activity() {
  val n=arrayListOf<com.tencent.mm.plugin.gallery.model.GalleryItem.MediaItem>();val m=arrayListOf<String>()
  val V1=android.view.View();val W1=android.widget.CheckBox();var U1=false;var original=false;var x2=0
 init {V1.action={U1=!U1;W1.isChecked=U1}}
 fun onCreate(b:android.os.Bundle?) {t.mma.hooks.core.HookRegistry.get().call(javaClass.getDeclaredMethod("onCreate",android.os.Bundle::class.java),this,arrayOf(b)){original=intent.getBooleanExtra("send_raw_img",false)}}
}
''',
'Adapter.kt': '''package db3
class a {val g=arrayListOf<com.tencent.mm.plugin.gallery.model.GalleryItem.MediaItem>()}
class `e0$$e`(val d:com.tencent.mm.plugin.gallery.ui.AlbumPreviewUI,val e:Int=d.v2,val f:Int=d.m.g.size):Runnable {
 override fun run(){if(e==d.v2&&f<3){d.k2=false;d.m2.isChecked=false};t.mma.hooks.core.HookRegistry.get().fire(this)}
}
class `s3$$k`(val d:com.tencent.mm.plugin.gallery.ui.ImagePreviewUI,val e:Int=d.x2,val f:Int=d.m.size):Runnable {
 override fun run(){if(e==d.x2&&f<3){d.U1=false;d.W1.isChecked=false};t.mma.hooks.core.HookRegistry.get().fire(this)}
}
''',
'Arguments.kt': '''package com.tencent.mm.plugin.picker.scene.chatting
class ChattingLocalMediaPickerFeatureArguments(val toUser:String?="room@chatroom",private val initial:Boolean=false) {
 fun getInitialSendOriginal():Boolean = t.mma.hooks.core.HookRegistry.get().call(javaClass.getDeclaredMethod("getInitialSendOriginal"),this){initial} as Boolean
}
''',
'BaseState.kt': '''package eg5
open class a
open class d
''',
'Transition.kt': '''package com.tencent.mm.sdk.statecenter.enhanced
class l(val a:eg5.a,val b:List<Any>) {
 companion object {@JvmStatic fun a(old:l,state:eg5.a?,effects:List<Any>?,mask:Int,unused:Any?):l=l(state?:old.a,if(mask and 2!=0)old.b else effects!!)}
}
''',
'Picker.kt': '''package tx3
import com.tencent.mm.plugin.picker.scene.chatting.ChattingLocalMediaPickerFeatureArguments
import com.tencent.mm.sdk.statecenter.enhanced.l
class e(val count:Int,val canShow:Boolean=true,val effects:List<Any> = emptyList()):eg5.d()
class c:eg5.d(){companion object {@JvmField val b=c()}}
class h:eg5.d()
// Use real obfuscated DEX field names, not JADX's restored enum labels.
enum class e1 {d,e}
enum class j2 {d,e,f,g}
data class r2(val count:Int=0,val g:Boolean=false,val h:Int=0,val i:Boolean=false,val m:Boolean=false,val n:e1=e1.d,val o:j2=j2.d):eg5.a()
class w2(val a:ChattingLocalMediaPickerFeatureArguments) {
 var state=r2(g=a.getInitialSendOriginal());var nativeClicks=0;var originalValidationRequested=0
 fun d(s:eg5.a,action:eg5.d):l = t.mma.hooks.core.HookRegistry.get().call(javaClass.getDeclaredMethod("d",eg5.a::class.java,eg5.d::class.java),this,arrayOf(s,action)){
  val old=s as r2
  when(action){
   is e->{val visible=action.canShow&&action.count>=3;l(old.copy(count=action.count,h=action.count,i=visible,m=old.m&&visible),action.effects)}
   is c->{nativeClicks++;l(if(old.i&&old.n==e1.d&&old.o==j2.d)old.copy(m=!old.m)else old,emptyList())}
   is h->{originalValidationRequested++;l(old.copy(g=!old.g,n=if(old.count>0)e1.e else e1.d),emptyList())}
   else->l(old,emptyList())
  }
 } as l
 fun select(count:Int,canShow:Boolean=true,effects:List<Any> = emptyList()):l {val t=d(state,e(count,canShow,effects));state=t.a as r2;return t}
 fun uncheck(){state=d(state,c.b).a as r2}
}
''',
'Main.kt': '''package t.mma.hooks.items.automerge
import t.mma.hooks.core.*
import t.mma.hooks.items.autooriginal.*
import t.mma.preferences.HchatStorage
import com.tencent.mm.plugin.gallery.ui.*
import com.tencent.mm.plugin.gallery.model.GalleryItem.MediaItem
import com.tencent.mm.plugin.picker.scene.chatting.ChattingLocalMediaPickerFeatureArguments as Args
import tx3.*
var assertions=0
fun verify(value:Boolean){assertions++;check(value)}
fun main(){
 val ctx=FeatureContext();val hooks=HookRegistry.get();val prefs=HchatStorage.prefs;val original=HchatStorage.originalPrefs
 val originalFeature=AutoOriginalImageFeature();originalFeature.start(ctx)
 check(hooks.hooks.size==3);check(!Args().getInitialSendOriginal());original.set(true)
 check(Args().getInitialSendOriginal());check(Args(initial=true).getInitialSendOriginal())
 check(!Args(toUser=" ").getInitialSendOriginal());check(!Args(toUser=null).getInitialSendOriginal())
 val picker=w2(Args());check(picker.state.g);picker.state=picker.d(picker.state,h()).a as r2;check(!picker.state.g)
 picker.select(3);check(!picker.state.g) // initial preference is never re-applied to an existing session
 picker.state=picker.d(picker.state,h()).a as r2;check(picker.state.n==e1.e&&picker.originalValidationRequested==2)
 val originalAlbum=AlbumPreviewUI();originalAlbum.onCreate(null);check(originalAlbum.original)
 val originalImage=ImagePreviewUI();originalImage.onCreate(null);check(originalImage.original)
 val nonchat=AlbumPreviewUI();nonchat.intent.source=4;nonchat.onCreate(null);check(!nonchat.original)
 original.set(false);check(!Args().getInitialSendOriginal());check(Args(initial=true).getInitialSendOriginal())
 val staleOriginal=hooks.hooks.entries.single{it.key.name=="getInitialSendOriginal"}.value
 originalFeature.stop(ctx);original.set(true)
 val p=de.robv.android.xposed.XC_MethodHook.MethodHookParam(Args(),emptyArray(),false);staleOriginal.after(p);check(p.result==false)
 // Existing legacy original hooks are deliberately unchanged; isolate merge ownership below.
 hooks.hooks.clear()
 val feature=AutoMergeFeature();feature.start(ctx);check(hooks.hooks.isEmpty())
 prefs.set(true);check(hooks.hooks.size==3)
  val album=AlbumPreviewUI();album.m.g.addAll(listOf(MediaItem(1,"a"),MediaItem(2,"b"),MediaItem(1,"c")))
  db3.`e0$$e`(album).run();check(album.k2&&album.m2.isChecked)
  album.k2=false;album.m2.isChecked=false;album.intent.source=null;db3.`e0$$e`(album).run();check(album.k2&&album.m2.isChecked) // host Album default is 3, not -1
  album.k2=false;album.m2.isChecked=false;album.R1=4;album.intent.source=3;db3.`e0$$e`(album).run();check(!album.k2) // restored native source is authoritative
  album.R1=3;album.intent.source=4;db3.`e0$$e`(album).run();check(album.k2) // never override a restored chatting source with a stale Intent
  album.k2=false;album.m2.isChecked=false;album.intent.toUser=" ";db3.`e0$$e`(album).run();check(!album.k2);album.intent.toUser="room"
  val staleAlbum=db3.`e0$$e`(album);album.v2++;staleAlbum.run();check(!album.k2&&album.l2.clicks==3) // host discarded obsolete async result
  db3.`e0$$e`(album,f=2).run();check(!album.k2) // native filtered count, even if the raw list still has three
  db3.`e0$$e`(album).run();check(album.k2)
  val image=ImagePreviewUI();image.n.addAll(album.m.g);image.m.addAll(listOf("a","b"));db3.`s3$$k`(image).run();check(!image.U1)
  image.m.add("c");db3.`s3$$k`(image).run();check(image.U1&&image.W1.isChecked)
  image.U1=false;image.W1.isChecked=false;image.intent.source=null;db3.`s3$$k`(image).run();check(!image.U1) // ImagePreview has no Album-style source default
  image.intent.source=3;val staleImage=db3.`s3$$k`(image);image.x2++;staleImage.run();check(!image.U1&&image.V1.clicks==1)
  db3.`s3$$k`(image,f=2).run();check(!image.U1)
  db3.`s3$$k`(image).run();check(image.U1)
 val modern=w2(Args());modern.select(1);check(!modern.state.m);modern.select(2);check(!modern.state.m)
 val effects=listOf(Any());val result=modern.select(3,effects=effects);check(modern.state.m&&modern.nativeClicks==1&&result.b===effects)
 modern.select(4);check(modern.state.m&&modern.nativeClicks==1)
 modern.uncheck();check(!modern.state.m&&modern.nativeClicks==2) // manual click is never immediately forced back
 modern.select(3);check(modern.state.m&&modern.nativeClicks==3)
 modern.select(2);check(!modern.state.m) // native lower-than-three behavior
 modern.select(3,false);check(!modern.state.m) // group/business/gif/file eligibility remains native
 for(count in listOf(0,1,2)) {modern.state=r2();modern.select(count);check(!modern.state.m)}
 // Explicitly separate total selection size from host-filtered available media count.
 val filtered=com.tencent.mm.sdk.statecenter.enhanced.l(r2(count=4,h=2,i=true),effects)
 val filteredParam=de.robv.android.xposed.XC_MethodHook.MethodHookParam(modern,arrayOf(r2(),e(4)),filtered)
 hooks.hooks.entries.single{it.key.declaringClass.name=="tx3.w2"}.value.after(filteredParam);check(filteredParam.result===filtered)
 val before=modern.nativeClicks;modern.state=modern.state.copy(n=e1.e);modern.select(3);check(!modern.state.m&&modern.nativeClicks==before)
 modern.state=modern.state.copy(n=e1.d,o=j2.g);modern.select(3);check(!modern.state.m)
 for(phase in listOf(j2.e,j2.f)) {modern.state=modern.state.copy(o=phase);modern.select(3);check(!modern.state.m)}
 modern.state=modern.state.copy(o=j2.d);android.os.Looper.mainThread=false;modern.select(3);check(!modern.state.m)
 android.os.Looper.mainThread=true;modern.select(3);check(modern.state.m)
 val blank=w2(Args(toUser=""));blank.select(3);check(!blank.state.m)
 val staleMerge=hooks.hooks.entries.single{it.key.declaringClass.name=="tx3.w2"}.value
 prefs.set(false);check(hooks.hooks.isEmpty());val disabled=w2(Args());disabled.select(3);check(!disabled.state.m)
 val oldResult=com.tencent.mm.sdk.statecenter.enhanced.l(r2(h=3,i=true),effects)
 val oldParam=de.robv.android.xposed.XC_MethodHook.MethodHookParam(disabled,arrayOf(r2(),e(3)),oldResult)
 staleMerge.after(oldParam);check(oldParam.result===oldResult)
 repeat(20){prefs.set(true);check(hooks.hooks.size==3);prefs.set(false);check(hooks.hooks.isEmpty())}
 prefs.set(true);feature.stop(ctx);check(hooks.hooks.isEmpty()&&prefs.listeners.isEmpty())
  t.mma.utils.KavaReflector.missingClass="tx3.w2";val missing=AutoMergeFeature();missing.start(ctx);check(hooks.hooks.size==2);missing.stop(ctx);check(hooks.hooks.isEmpty())
  for(missingClass in listOf("db3.e0\\$\\$e","db3.s3\\$\\$k")) {
   t.mma.utils.KavaReflector.missingClass=missingClass;val isolated=AutoMergeFeature();isolated.start(ctx);check(hooks.hooks.size==2)
   val working=w2(Args());working.select(3);check(working.state.m);isolated.stop(ctx);check(hooks.hooks.isEmpty())
  }
  t.mma.utils.KavaReflector.missingClass=null
  for(failedClass in listOf("db3.e0\\$\\$e","db3.s3\\$\\$k","tx3.w2")) {
   hooks.failHookClass=failedClass;val isolated=AutoMergeFeature();isolated.start(ctx);check(hooks.hooks.size==2)
   if(failedClass!="tx3.w2") {val working=w2(Args());working.select(3);check(working.state.m)}
   isolated.stop(ctx);check(hooks.hooks.isEmpty())
  }
  hooks.failHookClass=null
 ctx.host.packageManager.info.versionCode=3221;val wrong=AutoMergeFeature();wrong.start(ctx);check(hooks.hooks.isEmpty());wrong.stop(ctx)
 val wrongOriginal=AutoOriginalImageFeature();wrongOriginal.start(ctx);check(hooks.hooks.keys.none{it.name=="getInitialSendOriginal"});wrongOriginal.stop(ctx);hooks.hooks.clear()
 ctx.host.packageManager.info.versionName="8.0.78";ctx.host.packageManager.info.versionCode=3180
 val otherOriginal=AutoOriginalImageFeature();otherOriginal.start(ctx);check(hooks.hooks.keys.none{it.name=="getInitialSendOriginal"})
 val oldOriginal=AlbumPreviewUI();oldOriginal.onCreate(null);check(oldOriginal.original);otherOriginal.stop(ctx);hooks.hooks.clear()
 ctx.host.packageManager.info.versionName="8.0.80";ctx.host.packageManager.info.versionCode=3220
 t.mma.utils.KavaReflector.missingClass=Args::class.java.name
 val absentOriginal=AutoOriginalImageFeature();absentOriginal.start(ctx);check(hooks.hooks.size==2)
 val stillLegacy=ImagePreviewUI();stillLegacy.onCreate(null);check(stillLegacy.original);absentOriginal.stop(ctx)
  check(t.mma.utils.HLog.errors.size==8)
  println("PASS 8.0.80 production hooks: legacy Album/Image, native/restored Album source, missing Intent extra, obsolete async/filter result guards, new picker/preview shared reducer, initial original state, manual original/group cancellation, threshold, native filtered visibility, original validation/send/thread guards, original effect identity, disable/stale callback/20 cycles/destroy, all three binding/hook failures isolated and exact version gate")
 println("PASS 8.0.80 JVM assertions: $assertions")
}
'''
})
sources['Main.kt'] = re.sub(r'\bcheck\(', 'verify(', sources['Main.kt']).replace('assertions++;verify(value)', 'assertions++;check(value)')
base = repo / 'app/src/main/java/t/mma'
production = list((base / 'hooks/items/automerge').glob('*.kt')) + list((base / 'hooks/items/autooriginal').glob('*.kt'))
production += [base / 'hooks/core' / name for name in ('PreferenceRuntimeOwner.kt', 'FeatureResourceScope.kt')]
libs, java, stdlib = common['libs'], common['java'], common['stdlib']
root = Path(os.environ.get('HCHAT_TEST_TMPDIR', common['toolchain'] / 'ct-tmp'))
root.mkdir(parents=True, exist_ok=True)
with tempfile.TemporaryDirectory(dir=root) as td:
    folder = Path(td)
    for name, text in sources.items():
        (folder / name).write_text(text, encoding='utf-8')
    classes = folder / 'classes'
    classes.mkdir()
    subprocess.run([java, '-Xmx384m', '-cp', os.pathsep.join(map(str, libs.glob('*.jar'))),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
                    '-classpath', str(stdlib), '-d', str(classes), *map(str, folder.glob('*.kt')),
                    *map(str, production)], check=True, timeout=60)
    subprocess.run([java, '-cp', os.pathsep.join((str(classes), str(stdlib))),
                    't.mma.hooks.items.automerge.MainKt'], check=True, timeout=20)
print('PASS exact 8.0.80 ABI contract plus production JVM runtime; Gradle/APK/R8/device excluded')
