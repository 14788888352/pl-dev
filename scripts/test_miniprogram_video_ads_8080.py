#!/usr/bin/env python3
"""Execute whole 3220 production video-ad owner, actual JSON, native ABI doubles; no APK build."""
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile

from check_folded_header_sdk import compile_kotlin, write_stubs

ROOT = Path(__file__).resolve().parents[1]
PROD = ROOT / 'app/src/main/java/t/mma/hooks/items/miniprogramvideoad'
CORE = ROOT / 'app/src/main/java/t/mma/hooks/core'
HOST = ROOT / 'scripts/tests/miniprogramvideoad/host'

FIXTURES = {
    'Video.kt': '''package com.tencent.mm.plugin.appbrand.jsapi.video
class AppBrandVideoView: android.view.View() { @JvmField var C: pk1.p? = null }
''',
    'ApiTypes.kt': '''package com.tencent.mm.plugin.appbrand.jsapi
interface t
open class t5
''',
    'VideoInsert.kt': '''package com.tencent.mm.plugin.appbrand.jsapi.video.jsapi
class a { fun N(component: com.tencent.mm.plugin.appbrand.jsapi.t, id: Int, view: android.view.View, json: org.json.JSONObject) {} }
''',
    'Bridges.kt': '''package com.tencent.mm.appbrand.commonjni
class AppBrandJsBridgeBinding { fun subscribeHandler(name:String, data:String, id:Int, source:String) {} }
class AppBrandCommonBindingJni {
    var delivered: String? = null
    fun subscribeHandler(name:String, data:String, id:Int, source:String) { delivered=data }
}
''',
    'VideoCallback.kt': '''package pk1
class n: com.tencent.mm.plugin.appbrand.jsapi.t5()
class p(@JvmField val d: com.tencent.mm.plugin.appbrand.jsapi.video.AppBrandVideoView) {
    init { d.C=this }
    var delivered: String? = null
    val common = com.tencent.mm.appbrand.commonjni.AppBrandCommonBindingJni()
    fun a(event: com.tencent.mm.plugin.appbrand.jsapi.t5, json: org.json.JSONObject) {
        delivered = json.toString()
        common.subscribeHandler("onVideoTimeUpdate",delivered!!,7,"")
    }
    fun onDestroy() {}
}
''',
    'Regression8080.kt': r'''package t.mma.hooks.items.miniprogramvideoad
import android.content.Context
import org.json.JSONObject
import de.robv.android.xposed.XC_MethodHook
import com.tencent.mm.plugin.appbrand.jsapi.video.AppBrandVideoView
import com.tencent.mm.plugin.appbrand.jsapi.video.jsapi.a
import com.tencent.mm.plugin.appbrand.jsapi.t5
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.DexInstallScheduler
import t.mma.preferences.HchatStorage
import t.mma.utils.KavaReflector

private var assertions = 0
private fun eq(want: Any?, got: Any?, name: String) { assertions++; check(want == got) { "$name expected=$want actual=$got" } }
private val registry get() = HookRegistry.get()
private val context = Context().also { it.packageManager.info.versionName="8.0.80"; it.packageManager.info.versionCode=3220 }
private val loader = a::class.java.classLoader
private val prefs get() = HchatStorage.store(SkipMiniProgramVideoAdsSettings.PREFS_NAME)
private fun before(name: String, receiver: Any, vararg args: Any?) {
    val handle = registry.hooks.single { registry.members[it]?.name == name }
    val p=XC_MethodHook.MethodHookParam(arrayOf(*args), receiver)
    handle.callback.beforeHookedMethod(p)
    handle.callback.afterHookedMethod(p)
}
private fun mark(view: AppBrandVideoView, scene: String = "ad", live: Boolean = false) {
    val input = JSONObject().put("scene",scene).put("live",live).put("data","cookie").put("videoPlayerId",7)
    val original = input.toString()
    before("N", a(), null, 7, view, input)
    eq(original, input.toString(), "native initialization data unchanged")
}
private fun update(callback: pk1.p, json: JSONObject = JSONObject("""{"position":0.25,"duration":30,"data":{"id":7},"kept":"yes"}"""), event: t5 = pk1.n()): JSONObject {
    before("a", callback, event, json)
    callback.a(event,json) // The original native callback still delivers the same event.
    return json
}
fun main() {
    KavaReflector.native8080.add(loader)
    prefs.enabled = true
    eq(true, MiniProgramVideoAds8080.matches(context), "exact3220")
    for (pair in listOf("8.0.80" to 3221,"8.0.78" to 3180,"8.0.79" to 3220)) {
        val c=Context(); c.packageManager.info.versionName=pair.first; c.packageManager.info.versionCode=pair.second
        eq(false, MiniProgramVideoAds8080.matches(c), "other build")
    }
    val feature=SkipMiniProgramVideoAdsFeature()
    val fc=FeatureContext(context,loader)
    feature.onFeatureInstall(fc)
    eq(listOf(true),DexInstallScheduler.drain(),"3220 feature installs native source")
    eq(setOf("N","a","onDestroy"), registry.members.values.map { it.name }.toSet(),"no generic subscribeHandler hook")
    eq(3,registry.hooks.size,"three exact native hooks")
    val view=AppBrandVideoView(); val cb=pk1.p(view)
    mark(view)
    var json=update(cb)
    eq(60.0,json.getDouble("position"),"ad skip position"); eq(1,json.getInt("duration"),"ad skip duration")
    eq(7,json.getJSONObject("data").getInt("id"),"original nested cookie intact")
    eq("yes",json.getString("kept"),"extra fields intact")
    eq(json.toString(),cb.delivered,"native event still dispatched")
    eq(json.toString(),cb.common.delivered,"common binding receives scoped skip without old bridge hook")
    repeat(1000) { eq(60.0,update(cb).getDouble("position"),"stable ad callback $it") }
    json=update(cb,JSONObject("""{"position":0,"duration":120}"""))
    eq(120.0,json.getDouble("position"),"long ad not limited to60")
    val ordinary=AppBrandVideoView(); val ordinaryCb=pk1.p(ordinary)
    mark(ordinary,"default")
    fun unchanged(label:String, action:()->JSONObject) {
        val j=JSONObject("""{"position":1,"duration":45,"data":"ordinary"}""")
        val old=j.toString(); action()
        update(ordinaryCb,j); eq(old,j.toString(),label)
    }
    unchanged("same numeric player ID cannot contaminate ordinary video") { JSONObject() }
    for (scene in listOf("default","", "AD", "other")) {
        mark(view,scene); val j=JSONObject("""{"position":1,"duration":45}""");val old=j.toString()
        update(cb,j);eq(old,j.toString(),"unrecognized scene $scene")
    }
    mark(view,"ad",true);json=update(cb);eq(30.0,json.getDouble("duration"),"live ad untouched")
    mark(view)
    for (text in listOf("{}","""{"position":0,"duration":0}""","""{"position":-1,"duration":30}""","""{"position":0,"duration":"NaN"}""")) {
        val j=JSONObject(text);val old=j.toString();update(cb,j);eq(old,j.toString(),"malformed progress")
    }
    val other=JSONObject("""{"position":0,"duration":30}""");val old=other.toString()
    update(cb,other,t5());eq(old,other.toString(),"non-time event untouched")
    prefs.enabled=false;json=update(cb);eq(30.0,json.getDouble("duration"),"disabled gate")
    prefs.enabled=true
    before("onDestroy",cb);json=update(cb);eq(30.0,json.getDouble("duration"),"destroyed source no late rewrite")
    mark(view)
    val replacement=pk1.p(view)
    json=update(cb);eq(30.0,json.getDouble("duration"),"replaced callback no late rewrite")
    before("onDestroy",cb)
    json=update(replacement);eq(1,json.getInt("duration"),"old destroy cannot clear new callback")
    val initializeHandle=registry.hooks.single { registry.members[it]?.name=="N" }
    val failed=XC_MethodHook.MethodHookParam(arrayOf(null,7,view,JSONObject().put("scene","ad")),a())
    initializeHandle.callback.beforeHookedMethod(failed)
    failed.throwable=IllegalStateException("synthetic native initialization failure")
    initializeHandle.callback.afterHookedMethod(failed)
    json=update(replacement);eq(30.0,json.getDouble("duration"),"failed native initialization removes binding")
    val stale=registry.hooks.single { registry.members[it]?.name=="a" }
    feature.releaseAll();eq(0,registry.hooks.size,"feature teardown releases all")
    json=JSONObject("""{"position":0,"duration":30}""")
    stale.callback.beforeHookedMethod(XC_MethodHook.MethodHookParam(arrayOf(pk1.n(),json),cb))
    eq(30,json.getInt("duration"),"closed generation cannot mutate")

    for (name in listOf("N","a","onDestroy")) {
        registry.failMethod=name
        val owner=MiniProgramVideoAds8080(context,loader) { _,_ -> }
        eq(false,owner.install(),"failed $name install")
        eq(0,registry.hooks.size,"failed $name rolls back")
        registry.failMethod=null
        eq(true,owner.install(),"same owner retry after $name failure")
        owner.close();eq(0,registry.hooks.size,"retry owner teardown")
    }
    registry.failMethod="a"
    eq(false,SkipMiniProgramVideoAdsFeature.installAppBrandProcessHook(context,loader),"3220 source failure not legacy fallback")
    eq(0,registry.hooks.size,"3220 failed process has no generic video hook")
    registry.failMethod=null
    eq(true,SkipMiniProgramVideoAdsFeature.installAppBrandProcessHook(context,loader),"subprocess native install")
    val oldHandles=registry.hooks.toList()
    val next=object:ClassLoader(loader) {}
    KavaReflector.native8080.add(next)
    eq(true,SkipMiniProgramVideoAdsFeature.installAppBrandProcessHook(context,next),"subprocess loader replacement")
    eq(true,oldHandles.all { it.unhooked },"old loader fully released")
    eq(3,registry.hooks.size,"new loader no duplicate hooks")
    prefs.enabled=false
    eq(false,SkipMiniProgramVideoAdsFeature.installAppBrandProcessHook(context,next),"disabled process uninstall")
    eq(0,registry.hooks.size,"disabled process clean")
    println("PASS miniprogram3220 production: $assertions assertions + 1000 time updates; exact source/ad/live/ordinary gates, metadata, atomic failure, disable/close/reload")
}
'''
}


def main():
    sources = [PROD / n for n in ('MiniProgramVideoAds8080.kt', 'SkipMiniProgramVideoAdsFeature.kt', 'SkipMiniProgramVideoAdsSettings.kt')]
    before = {p: hashlib.sha256(p.read_bytes()).hexdigest() for p in sources}
    json = Path(os.environ.get('JSON_JAR', '/tmp/hchat-voice-json.jar'))
    if not json.is_file():
        raise RuntimeError('Set JSON_JAR to the existing org.json dependency')
    with tempfile.TemporaryDirectory(prefix='miniad8080-') as name:
        folder = Path(name)
        fixtures = write_stubs(folder, FIXTURES)
        hosts = [p for p in HOST.glob('*.kt') if p.name != 'JsonStubs.kt']
        java, stdlib, out = compile_kotlin(folder, [*sources, *hosts, *fixtures,
            CORE / 'PreferenceRuntimeOwner.kt', CORE / 'FeatureResourceScope.kt'], [json])
        subprocess.run([java, '-cp', os.pathsep.join(map(str,(out,stdlib,json))),
                        't.mma.hooks.items.miniprogramvideoad.Regression8080Kt'], check=True, timeout=30)
    sdk = Path(os.environ.get('ANDROID_JAR', '/usr/lib/android-sdk/platforms/android-36/android.jar'))
    if not sdk.is_file():
        raise RuntimeError('Set ANDROID_JAR to the existing Android API 36 dependency')
    with tempfile.TemporaryDirectory(prefix='miniad8080-sdk-') as name:
        folder = Path(name)
        fixtures = write_stubs(folder, {
            'Feature.kt': '''package t.mma.hooks.items.miniprogramvideoad
object SkipMiniProgramVideoAdsFeature { fun isEnabled(context: android.content.Context) = true }
''',
            'Hooks.kt': '''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Member
class HookRegistry {
    fun hook(member: Member, callback: XC_MethodHook) = XC_MethodHook.Unhook(callback) { }
    fun unhook(handle: XC_MethodHook.Unhook) { handle.unhook() }
    companion object { private val instance=HookRegistry(); fun get()=instance }
}
''',
        })
        compile_kotlin(folder, [PROD / 'MiniProgramVideoAds8080.kt', HOST / 'HostUtils.kt',
                              HOST / 'XposedStubs.kt', *fixtures], [sdk])
        print('PASS production MiniProgramVideoAds8080 compile against actual Android API36; only project/Xposed services doubled')
    assert before == {p: hashlib.sha256(p.read_bytes()).hexdigest() for p in sources}, 'Production changed during regression'


if __name__ == '__main__':
    main()
