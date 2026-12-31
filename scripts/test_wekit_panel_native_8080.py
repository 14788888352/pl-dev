#!/usr/bin/env python3
"""Compile production native bridge against Android SDK, then run isolated JVM host fixtures.

Optional --apk validates exact sample hashes, DEX definitions, enum identity and native call sites.
No Gradle, device, network or APK extraction is required. Test outputs live in a temporary directory.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import zipfile

from check_voice_panel_native_apk import Dex
from test_superpin_native_menu import instruction_offsets

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app/src/main/java"
PANEL = JAVA / "t/mma/hooks/items/homesidepanel/original"
MANIFEST = ROOT / "docs/HOME_SIDE_PANEL_NATIVE_8080.json"


BOUNDARIES = {
    "core.kt": '''package t.mma.hooks.core
import android.content.Context
class FeatureContext(private val host:Context, private val loader:ClassLoader,
    private val process:String="com.tencent.mm") {
    class LoadParam(val processName:String)
    fun hostContext()=host
    fun hostClassLoader()=loader
    fun loadPackageParam()=LoadParam(process)
    fun dexFinder():Any=this
}
object DexInstallScheduler {
    private val pending=mutableListOf<Installation>()
    class Installation : AutoCloseable {
        var closed=false;var task:(()->Boolean)?=null
        fun schedule(installer:()->Boolean) { if(!closed){task=installer;pending+=this} }
        override fun close(){closed=true}
    }
    fun installation(key:String,label:String=key)=Installation()
    fun drain(){val work=pending.toList();pending.clear();work.forEach{if(!it.closed)it.task?.invoke()}}
    fun forceCancelled(){val work=pending.toList();pending.clear();work.forEach{it.task?.invoke()}}
}
''',
    "api.kt": '''package t.mma.hooks.api.core
class AccountApi {
    var id="wxid_a"
    fun refreshSelfWxId()=id
}
object WeChatApis {
    val accountApi=AccountApi()
    fun account()=accountApi
}
''',
    "service.kt": '''package t.mma.hooks.api.media
object WeChatInternalServices {
    var service:Any?=null
    fun getService(finder:Any?, owner:Class<*>?):Any?=service?.takeIf{owner?.isInstance(it)==true}
}
''',
    "service_native.kt": '''package fi5
interface m
class n0 { companion object {
    @JvmStatic fun c(type:Class<*>):m? =
        t.mma.hooks.api.media.WeChatInternalServices.service?.takeIf{type.isInstance(it)} as? m
} }
''',
    "version.kt": '''package t.mma.hooks.api.runtime
import android.content.Context
object WeChatVersionApi {
    var key="wx8080-3220-original"
    fun buildCacheKey(context:Context,loader:ClassLoader)=key+"|"+System.identityHashCode(loader)
}
''',
    "prefs.kt": '''package t.mma.preferences
import android.content.Context
import android.content.SharedPreferences
import java.lang.reflect.Proxy
object HchatStorage {
    val values=HashMap<String,String>()
    private val editor:Any=Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
        arrayOf(SharedPreferences.Editor::class.java)){proxy,method,args -> when(method.name){
            "clear"->{values.clear();proxy}
            "putString"->{values[args!![0] as String]=args[1] as String;proxy}
            "remove"->{values.remove(args!![0] as String);proxy}
            "commit"->true
            "apply"->null
            else->null
        }}
    private val prefs=Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
        arrayOf(SharedPreferences::class.java)){_,method,args->when(method.name){
            "getString"->values[args!![0] as String]?:args[1]
            "edit"->editor
            else->null
        }} as SharedPreferences
    fun runtimePreferences(context:Context,name:String)=prefs
}
''',
    "logging.kt": '''package t.mma.utils
object HLog {
    val errors=mutableListOf<String>()
    fun e(message:String,error:Throwable?){errors+=message+" "+error?.stackTraceToString()}
    fun w(message:String){}
}
''',
    "xposed.kt": '''package de.robv.android.xposed
import java.lang.reflect.Member
import java.lang.reflect.Method
open class XC_MethodHook {
    class MethodHookParam(val thisObject:Any?,val args:Array<Any?>){
        private val extras=HashMap<String,Any?>();var throwable:Throwable?=null
        fun setObjectExtra(key:String,value:Any?){extras[key]=value}
        fun getObjectExtra(key:String)=extras[key]
        fun hasThrowable()=throwable!=null
    }
    open fun beforeHookedMethod(param:MethodHookParam){}
    open fun afterHookedMethod(param:MethodHookParam){}
    class Unhook(val member:Member,val callback:XC_MethodHook){
        fun unhook(){XposedBridge.hooks.remove(this)}
    }
}
object XposedBridge {
    val hooks=mutableListOf<XC_MethodHook.Unhook>()
    fun hookMethod(member:Member,callback:XC_MethodHook)=XC_MethodHook.Unhook(member,callback).also{hooks+=it}
    fun fire(method:Method,receiver:Any?,args:Array<Any?>,body:()->Unit={}){
        val callbacks=hooks.filter{it.member==method};val param=XC_MethodHook.MethodHookParam(receiver,args)
        callbacks.forEach{it.callback.beforeHookedMethod(param)}
        try{body()}catch(t:Throwable){param.throwable=t}
        callbacks.asReversed().forEach{it.callback.afterHookedMethod(param)}
    }
}
''',
}

ANDROID = {
    "android_activity.kt": '''package android.app
open class Activity:android.content.Context() {var isFinishing=false;var isDestroyed=false}
''',
    "android_context.kt": '''package android.content
open class Context {
    val packageName="com.tencent.mm"
    val packageManager=android.content.pm.PackageManager()
}
interface SharedPreferences {
    fun getString(key:String,def:String?):String?
    fun edit():Editor
    interface Editor {
        fun clear():Editor
        fun remove(key:String):Editor
        fun putString(key:String,value:String?):Editor
        fun commit():Boolean
    }
}
''',
    "android_pm.kt": '''package android.content.pm
class PackageInfo { var versionName:String?="8.0.80";var versionCode=3220;val longVersionCode get()=versionCode.toLong() }
class PackageManager { val info=PackageInfo();fun getPackageInfo(name:String,flags:Int)=info }
''',
    "android_os.kt": '''package android.os
object Build { object VERSION {const val SDK_INT=36} }
class Looper { companion object {private val main=Looper();var isMain=true;fun getMainLooper()=main;fun myLooper()=if(isMain)main else null} }
class Handler(looper:Looper) {
    private val tasks=mutableListOf<Runnable>()
    init { handlers+=this }
    fun post(task:Runnable):Boolean{tasks+=task;return true}
    fun removeCallbacksAndMessages(token:Any?){tasks.clear()}
    companion object {
        private val handlers=mutableListOf<Handler>()
        fun drain(){handlers.toList().forEach{h->val work=h.tasks.toList();h.tasks.clear();work.forEach{it.run()}}}
        fun count()=handlers.sumOf{it.tasks.size}
    }
}
object SystemClock {fun elapsedRealtime()=System.nanoTime()/1_000_000L}
''',
    "android_image.kt": '''package android.widget
class ImageView {
    var rendered:String?=null
    fun setImageDrawable(drawable:Any?){rendered=null}
}
''',
}

HOST = {
    "record.kt": '''package as4
open class a {
    @JvmField var field_UserName="wxid_a"
    @JvmField var field_StatusID="status_a"
    @JvmField var field_ExpireTime=(System.currentTimeMillis()/1000L+3600L).toInt()
    @JvmField var field_Description="my own text"
    @JvmField var field_IconID="icon_work"
}
''',
    "wrapper.kt": '''package vr4
class a:as4.a()
interface h:hi0.j0
class k(@JvmField val b:a):h
''',
    "topic.kt": '''package hi0
interface j0 {
    companion object { @JvmStatic fun a(host:j0,flag:Boolean,mask:Int,marker:Any?):yr4.o0 {
        check(!flag && mask==1 && marker==null);return yr4.o0()
    } }
}
''',
    "topic_data.kt": '''package yr4
class o0
''',
    "storage.kt": '''package br4
interface a {fun b(id:String):vr4.h?}
class c:a {
    var current:vr4.h?=vr4.k(vr4.a())
    var afterRead:(()->Unit)?=null
    var fail=false
    override fun b(id:String):vr4.h?{if(fail)error("native read failure");val value=current;afterRead?.invoke();return value}
}
''',
    "service_storage.kt": '''package jq4
class m0 {
    fun H():br4.a=backing
    companion object { @JvmField val a=m0();@JvmField var backing=br4.c() }
}
''',
    "icon_params.kt": '''package kq4
class d
class b
class k1 {var g=3}
''',
    "actions.kt": '''package lr4
class i1(val parameters:kq4.k1) {
    @JvmField var f:android.content.Context?=null
    @JvmField var R:vr4.h?=null
    init { beforeConstruct?.invoke() }
    fun b(context:android.content.Context,status:vr4.h){
        check(context===f && status===R && parameters.g==3)
        if(fail)error("native menu failure")
        shown++;last=this
    }
    companion object {var shown=0;var last:i1?=null;var fail=false;var beforeConstruct:(()->Unit)?=null}
}
''',
    "icon.kt": '''package ks4
abstract class q {
    abstract fun m(topic:yr4.o0):String
    companion object { @JvmStatic fun V(helper:q,view:android.widget.ImageView,id:String,
        d:kq4.d?,b:kq4.b?,status:vr4.h?,one:Boolean,two:Boolean,mask:Int,marker:Any?){
        check(d==null && b==null && status==null && !one && !two && mask==124 && marker==null)
        view.rendered=id
    } }
}
class Helper:q(){override fun m(topic:yr4.o0)="Working"}
class t {companion object {@JvmStatic fun a():q=Helper()}}
''',
    "enum.kt": '''package com.tencent.mm.storage
enum class u3 { USERINFO_NEW_BALANCE_LONG_SYNC,OTHER }
''',
    "wallet_cache.kt": '''package com.tencent.mm.wallet_core.model
class j1 {
    var value:Any?=12345L;var afterRead:(()->Unit)?=null
    fun i(key:com.tencent.mm.storage.u3,default:Any?):Any?{val old=value;afterRead?.invoke();return old?:default}
    fun j(key:com.tencent.mm.storage.u3,value:Any?){this.value=value}
}
''',
    "wallet_plugin_api.kt": '''package com.tencent.mm.plugin.wxpay.api
interface IPluginWxPay:fi5.m {fun oh():com.tencent.mm.wallet_core.model.j1}
''',
    "wallet_plugin.kt": '''package com.tencent.mm.plugin.wxpay
class g:com.tencent.mm.plugin.wxpay.api.IPluginWxPay {
    var current=com.tencent.mm.wallet_core.model.j1()
    override fun oh()=current
    fun onAccountInitialized(context:android.content.Context){}
    fun onAccountReleased(context:android.content.Context){}
}
''',
    "wallet_query.kt": '''package mn3
interface p
class q {companion object {
    @JvmField var a=false
    var count=0
    @JvmStatic fun a(callback:p?,refresh:Boolean,other:Boolean,scene:Int){
        check(callback==null && refresh && !other && scene==0);count++
    }
}}
''',
}

HARNESS = '''package test
import com.highcapable.kavaref.KavaRef.Companion.resolve
import android.content.Context
import android.os.Handler
import android.widget.ImageView
import com.tencent.mm.plugin.wxpay.g
import com.tencent.mm.storage.u3
import com.tencent.mm.wallet_core.model.j1
import de.robv.android.xposed.XposedBridge
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.media.WeChatInternalServices
import t.mma.hooks.api.runtime.WeChatVersionApi
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.homesidepanel.original.*
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

private var checks=0
private fun verify(value:Boolean,label:String){check(value){label};checks++}
fun main(){
    val host=Context();val loader=Thread.currentThread().contextClassLoader
    val activity=android.app.Activity()
    fun menu()=HomeSidePanelNative8080.openCurrentStatusActions(activity,"wxid_a")
    verify(!menu(),"inactive menu")
    check(runCatching{jq4.m0::class.java.resolve().firstField{name="a"}.self}.getOrElse{
        throw IllegalStateException("Real KavaRef fixture bootstrap failed",it)
    }.name=="a")
    val feature=FeatureContext(host,loader)
    val plugin=g();WeChatInternalServices.service=plugin
    val write=j1::class.java.getDeclaredMethod("j",u3::class.java,Any::class.java)
    fun balanceWrite(cache:j1,value:Any?,body:()->Unit={cache.j(u3.USERINFO_NEW_BALANCE_LONG_SYNC,value)}){
        XposedBridge.fire(write,cache,arrayOf(u3.USERINFO_NEW_BALANCE_LONG_SYNC,value),body)
    }
    fun ready()=HomeSidePanelNative8080.readStatus("wxid_a") is HomeSidePanelStatusUiState.Ready
    host.packageManager.info.versionCode=3221
    HomeSidePanelNative8080.install(feature).close();DexInstallScheduler.drain()
    verify(XposedBridge.hooks.isEmpty() && !ready(),"version gate")
    host.packageManager.info.versionCode=3220
    HomeSidePanelNative8080.install(FeatureContext(host,loader,"com.tencent.mm:tools")).close()
    verify(XposedBridge.hooks.isEmpty(),"process gate")
    val first=HomeSidePanelNative8080.install(feature)
    verify(HomeSidePanelNative8080.readStatus("wxid_a")==HomeSidePanelStatusUiState.Loading,"pending ABI is precisely Loading, not Error or NoStatus")
    verify(!menu(),"menu waits for validated ABI")
    HomeSidePanelWalletBalanceSource.refresh()
    verify(HomeSidePanelWalletBalanceSource.updates.value==null,"panel refresh before native installation")
    DexInstallScheduler.drain()
    if(!ready())error("installation logs="+HLog.errors)
    val result=HomeSidePanelNative8080.readStatus("wxid_a") as HomeSidePanelStatusUiState.Ready
    verify(result.status==TextStatus("status_a","Working","icon_work","my own text"),"status data")
    verify(XposedBridge.hooks.size==3,"three owned hooks")
    verify(HomeSidePanelWalletBalanceSource.updates.value==12345L,"late native install publishes cached balance to already-open panel")
    verify(mn3.q.count==0,"late native install defers the one retained card refresh")
    DexInstallScheduler.drain()
    Handler.drain()
    verify(mn3.q.count==1,"late installation replays the one retained card refresh")
    mn3.q.count=0
    val image=ImageView()
    verify(HomeSidePanelNative8080.renderIcon(image,"icon_work") && image.rendered=="icon_work","native icon default arguments")
    val storage=jq4.m0.backing
    val valid=storage.current
    verify(menu() && lr4.i1.shown==1 && lr4.i1.last?.f===activity && lr4.i1.last?.R===valid,
        "native menu constructor parameters and Context/status fields")
    verify(!HomeSidePanelNative8080.openCurrentStatusActions(host,"wxid_a"),"menu rejects non Activity")
    activity.isFinishing=true;verify(!menu(),"menu rejects finishing Activity");activity.isFinishing=false
    activity.isDestroyed=true;verify(!menu(),"menu rejects destroyed Activity");activity.isDestroyed=false
    android.os.Looper.isMain=false;verify(!menu(),"menu requires main thread");android.os.Looper.isMain=true
    verify(!HomeSidePanelNative8080.openCurrentStatusActions(activity,"wxid_other"),"menu rejects wrong requested account")
    lr4.i1.fail=true;verify(!menu(),"menu native exception returns false");lr4.i1.fail=false
    storage.current=null
    verify(!menu(),"menu rejects absent status")
    verify(HomeSidePanelNative8080.readStatus("wxid_a")==HomeSidePanelStatusUiState.NoStatus,"authoritative empty")
    storage.current=valid
    val record=(valid as vr4.k).b
    val expiry=record.field_ExpireTime;record.field_ExpireTime=1
    verify(!menu(),"menu rejects expired status")
    verify(HomeSidePanelNative8080.readStatus("wxid_a")==HomeSidePanelStatusUiState.NoStatus,"expired")
    record.field_ExpireTime=expiry
    val statusId=record.field_StatusID;record.field_StatusID=""
    verify(!menu(),"menu rejects blank status ID");record.field_StatusID=statusId
    lr4.i1.beforeConstruct={record.field_ExpireTime=1}
    verify(!menu(),"menu rechecks expiration after construction")
    lr4.i1.beforeConstruct=null;record.field_ExpireTime=expiry
    record.field_UserName="wxid_other"
    verify(!menu(),"menu rejects foreign status record")
    verify(HomeSidePanelNative8080.readStatus("wxid_a")==HomeSidePanelStatusUiState.Error,"foreign record")
    record.field_UserName="wxid_a";storage.fail=true
    verify(HomeSidePanelNative8080.readStatus("wxid_a")==HomeSidePanelStatusUiState.Error,"native exception not NoStatus")
    storage.fail=false;storage.afterRead={WeChatApis.accountApi.id="wxid_b"}
    verify(HomeSidePanelNative8080.readStatus("wxid_a")==HomeSidePanelStatusUiState.Error,"status account race")
    storage.afterRead=null;WeChatApis.accountApi.id="wxid_a"
    storage.afterRead={WeChatApis.accountApi.id="wxid_b"}
    verify(!menu(),"menu rejects account change during storage read")
    storage.afterRead=null;WeChatApis.accountApi.id="wxid_a"
    lr4.i1.beforeConstruct={WeChatApis.accountApi.id="wxid_b"}
    verify(!menu(),"menu rechecks account after construction")
    lr4.i1.beforeConstruct=null;WeChatApis.accountApi.id="wxid_a"
    val shownBefore=lr4.i1.shown
    lr4.i1.beforeConstruct={HomeSidePanelNative8080.install(feature)}
    verify(!menu() && lr4.i1.shown==shownBefore,"old owner cannot show menu after replacement during construction")
    lr4.i1.beforeConstruct=null;DexInstallScheduler.drain()
    verify(HomeSidePanelWalletBalanceSource.read()==12345L,"native cached balance")
    HomeSidePanelWalletBalanceSource.refresh()
    verify(HomeSidePanelWalletBalanceSource.updates.value==12345L && mn3.q.count==0,"cache before queued refresh")
    DexInstallScheduler.drain()
    Handler.drain();verify(mn3.q.count==1,"native query arguments")
    balanceWrite(plugin.current,999L){plugin.current.value=6789L}
    verify(HomeSidePanelWalletBalanceSource.updates.value==6789L,"write hook rereads cache instead of displaying argument")
    balanceWrite(j1(),99999L)
    verify(HomeSidePanelWalletBalanceSource.updates.value==6789L,"foreign cache ignored")
    balanceWrite(plugin.current,123)
    verify(HomeSidePanelWalletBalanceSource.updates.value==6789L,"non-Long write ignored")
    XposedBridge.fire(write,plugin.current,arrayOf(u3.OTHER,777L)){plugin.current.value=6789L}
    verify(HomeSidePanelWalletBalanceSource.updates.value==6789L,"other key ignored")
    HomeSidePanelWalletBalanceSource.refresh();DexInstallScheduler.drain();WeChatApis.accountApi.id="wxid_b"
    Handler.drain();verify(mn3.q.count==1,"queued query cancelled by account change")
    val old=plugin.current
    balanceWrite(old,999L){WeChatApis.accountApi.id="wxid_c";plugin.current=j1().also{it.value=222L};old.value=999L}
    verify(HomeSidePanelWalletBalanceSource.updates.value==null,"write crossing accounts discarded")
    verify(HomeSidePanelWalletBalanceSource.read()==222L,"new account fresh cache")
    WeChatApis.accountApi.id="wxid_a";plugin.current.value=333L
    HomeSidePanelWalletBalanceSource.refresh()
    DexInstallScheduler.drain()
    val release=g::class.java.getDeclaredMethod("onAccountReleased",Context::class.java)
    XposedBridge.fire(release,plugin,arrayOf(host))
    verify(HomeSidePanelWalletBalanceSource.updates.value==null,"account release clears source")
    Handler.drain();verify(mn3.q.count==1,"same-id lifecycle generation cancels stale query")
    val cacheBefore=plugin.current
    cacheBefore.afterRead={plugin.current=j1().also{it.value=444L}}
    verify(HomeSidePanelWalletBalanceSource.read()==null,"cache replacement during read")
    cacheBefore.afterRead=null
    val second=HomeSidePanelNative8080.install(feature);DexInstallScheduler.drain()
    HomeSidePanelWalletBalanceSource.refresh();DexInstallScheduler.drain();Handler.drain()
    first.close()
    verify(HomeSidePanelWalletBalanceSource.updates.value==444L && XposedBridge.hooks.size==3,"old owner close preserves current owner")
    WeChatVersionApi.key="wx8080-3220-hotfix"
    verify(!menu(),"runtime-key change invalidates menu metadata before show")
    verify(!ready() && XposedBridge.hooks.isEmpty() && HomeSidePanelWalletBalanceSource.updates.value==null,"runtime-key change invalidates all bindings")
    DexInstallScheduler.drain();verify(ready() && XposedBridge.hooks.size==3,"fresh runtime reinstallation")
    second.close()
    verify(XposedBridge.hooks.isEmpty() && Handler.count()==0 && HomeSidePanelWalletBalanceSource.read()==null,"close releases hooks tasks source")
    verify(!HomeSidePanelNative8080.renderIcon(image,"icon_work") && image.rendered==null,"closed icon provider clears image")
    HchatStorage.values["status.latest"]="Lks4/t;->a()Lks4/q;"
    val repaired=HomeSidePanelNative8080.install(feature);DexInstallScheduler.drain()
    verify(ready() && HchatStorage.values["status.latest"]=="Lbr4/a;->b(Ljava/lang/String;)Lvr4/h;","cache hit self-validation repairs wrong descriptor")
    repaired.close()
    val cancelled=HomeSidePanelNative8080.install(feature);cancelled.close();DexInstallScheduler.forceCancelled()
    verify(XposedBridge.hooks.isEmpty() && HomeSidePanelWalletBalanceSource.read()==null,"late cancelled installers acquire no resources")
    val missing=object:ClassLoader(loader){override fun loadClass(name:String,resolve:Boolean):Class<*>{
        if(name=="ks4.q")throw ClassNotFoundException(name);return super.loadClass(name,resolve)
    }}
    val partial=HomeSidePanelNative8080.install(FeatureContext(host,missing));DexInstallScheduler.drain()
    verify(!ready() && HomeSidePanelWalletBalanceSource.read()==444L,"status ABI failure isolated from wallet")
    partial.close()
    val missingActions=object:ClassLoader(loader){override fun loadClass(name:String,resolve:Boolean):Class<*>{
        if(name=="lr4.i1")throw ClassNotFoundException(name);return super.loadClass(name,resolve)
    }}
    val readOnlyStatus=HomeSidePanelNative8080.install(FeatureContext(host,missingActions));DexInstallScheduler.drain()
    verify(ready() && !menu(),"missing menu ABI preserves status reading and fails closed")
    readOnlyStatus.close()
    val a=Any();val b=Any();val entered=CountDownLatch(1);val leave=CountDownLatch(1)
    HomeSidePanelWalletBalanceSource.install(a,{entered.countDown();leave.await();111L},{})
    val worker=thread{HomeSidePanelWalletBalanceSource.refresh()};entered.await()
    HomeSidePanelWalletBalanceSource.install(b,{222L},{})
    HomeSidePanelWalletBalanceSource.publish(b,222L);leave.countDown();worker.join()
    HomeSidePanelWalletBalanceSource.clear(a);HomeSidePanelWalletBalanceSource.publish(a,999L)
    verify(HomeSidePanelWalletBalanceSource.updates.value==222L,"late reader, publish and clear cannot overwrite new source owner")
    HomeSidePanelWalletBalanceSource.clear(b)
    println("PASS production Native8080 + WalletBalanceSource + DexMethodCache + KavaReflector: $checks JVM checks")
}
'''


def run(command: list[str | Path], label: str) -> None:
    print(label, flush=True)
    subprocess.run([str(item) for item in command], check=True)


def defined_fields(dex: Dex, owner: str) -> dict[str, int]:
    count, base = dex.words(96, 2)
    for index in range(count):
        if dex.types[dex.words(base + index * 32, 1)[0]] != owner:
            continue
        cursor = dex.words(base + index * 32 + 24, 1)[0]
        sizes = []
        for _ in range(4):
            size, cursor = dex.uleb(cursor)
            sizes.append(size)
        result = {}
        for size in sizes[:2]:
            field = 0
            for _ in range(size):
                delta, cursor = dex.uleb(cursor)
                flags, cursor = dex.uleb(cursor)
                field += delta
                result[dex.fields[field]] = flags
        return result
    raise AssertionError(owner)


def references(dex: Dex, descriptor: str) -> tuple[set[str], set[str], set[str]]:
    code = dex.defined[descriptor][1]
    methods, fields, strings = set(), set(), set()
    for offset, opcode in instruction_offsets(dex.data, code + 16, dex.words(code + 12, 1)[0]):
        if opcode in (*range(0x6e, 0x73), *range(0x74, 0x79)):
            methods.add(dex.methods[struct.unpack_from('<H', dex.data, offset + 2)[0]])
        elif 0x52 <= opcode <= 0x6d:
            fields.add(dex.fields[struct.unpack_from('<H', dex.data, offset + 2)[0]])
        elif opcode in (0x1a, 0x1b):
            index = struct.unpack_from('<H', dex.data, offset + 2)[0] if opcode == 0x1a else dex.words(offset + 2, 1)[0]
            strings.add(dex.strings[index])
    return methods, fields, strings


def manifest_activities(data: bytes) -> set[str]:
    """Read activity names from the APK's actual binary XML string pool/start tags."""
    word = lambda offset: struct.unpack_from('<I', data, offset)[0]
    short = lambda offset: struct.unpack_from('<H', data, offset)[0]
    strings, activities = [], set()
    cursor = 8
    while cursor < len(data):
        kind, header, size = struct.unpack_from('<HHI', data, cursor)
        assert size >= header > 0
        if kind == 1:
            start = cursor + word(cursor + 20)
            for index in range(word(cursor + 8)):
                position = start + word(cursor + header + index * 4)
                if word(cursor + 16) & 256:
                    length = data[position]; position += 1
                    if length & 128:
                        position += 1
                    length = data[position]; position += 1
                    if length & 128:
                        length = ((length & 127) << 8) | data[position]; position += 1
                    strings.append(data[position:position + length].decode('utf-8'))
                else:
                    length = short(position); position += 2
                    if length & 32768:
                        length = ((length & 32767) << 16) | short(position); position += 2
                    strings.append(data[position:position + length * 2].decode('utf-16le'))
        elif kind == 0x102 and strings[word(cursor + 20)] == 'activity':
            for index in range(short(cursor + 28)):
                position = cursor + 16 + short(cursor + 24) + index * short(cursor + 26)
                if strings[word(position + 4)] == 'name':
                    raw = word(position + 8)
                    assert raw != 0xffffffff or data[position + 15] == 3
                    activities.add(strings[raw if raw != 0xffffffff else word(position + 16)])
        cursor += size
    return activities


def apk_evidence(path: Path) -> None:
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    assert path.stat().st_size == manifest["sample"]["bytes"]
    with path.open("rb") as stream:
        assert hashlib.file_digest(stream, "sha256").hexdigest() == manifest["sample"]["sha256"]
    with zipfile.ZipFile(path) as archive:
        activities = manifest_activities(archive.read('AndroidManifest.xml'))
        dexes = {}
        for name, digest in manifest["dex_sha256"].items():
            data = archive.read(name)
            assert hashlib.sha256(data).hexdigest() == digest, name
            dexes[name] = Dex(data)
    status, wallet = manifest["status"], manifest["wallet"]
    status_dex = dexes[status["dex"]]
    for key in ("storage", "anchoredLatest", "topic", "helper", "icon"):
        flags, code = status_dex.defined[status[key]]
        assert flags & 1 and code > 0 and not flags & 0x500, key
    for key in ("latest", "label"):
        flags, code = status_dex.defined[status[key]]
        assert flags & 0x401 == 0x401 and code == 0, key
    for key in ("topic", "helper", "icon"):
        assert status_dex.defined[status[key]][0] & 8, key
    assert status["latestAnchor"] in references(status_dex, status["anchoredLatest"])[2]
    assert status["topicAnchor"] in references(status_dex, status["topic"])[2]
    assert status["iconAnchor"] in references(status_dex, status["icon"])[2]
    assert status["storageDispatch"] in references(status_dex, status["storage"])[0]
    assert defined_fields(status_dex, "Ljq4/m0;")[status["serviceSingleton"]] & 8
    assert status_dex.classes[status["record"]]["super"] == status["recordSuper"]
    assert status["wrapperField"] in defined_fields(status_dex, status["wrapper"])
    assert [owner for owner, data in status_dex.classes.items() if "Lvr4/h;" in data["interfaces"]] == status["wrapperImplementations"]
    assert status["wrapperConstructor"] in references(status_dex, status["affConverter"])[0]
    assert status["wrapperConstructor"] in references(status_dex, status["legacyCache"])[0]
    assert status["legacyCache"] in references(status_dex, status["legacyLatest"])[0]
    assert status["affCache"] in references(status_dex, status["anchoredLatest"])[0]
    assert status["affConverter"] in references(dexes[status["affCacheDex"]], status["affCache"])[0]
    for field in status["fields"]:
        assert field in defined_fields(status_dex, status["recordSuper"])
    actions = status['actions']
    for key in ('show', 'logicConstructor', 'parameterConstructor', 'menuCreate', 'menuSelected'):
        flags, code = status_dex.defined[actions[key]]
        assert flags & 1 and code > 0 and not flags & 0x408, key
    assert set(actions['anchors']) <= references(status_dex, actions['show'])[2]
    for key in ('contextField', 'statusField'):
        assert defined_fields(status_dex, 'Llr4/i1;')[actions[key]] & 1
    assert actions['username'] in references(status_dex, actions['show'])[0]
    assert 'Las4/a;->field_UserName:Ljava/lang/String;' in references(status_dex, actions['username'])[1]
    assert {actions['edit'], actions['end']} <= references(status_dex, actions['menuSelected'])[0]
    profile = manifest['personalProfile']
    assert profile['activity'] in activities and profile['legacyAbsent'] not in activities
    descriptor = lambda value: 'L' + value.replace('.', '/') + ';'
    assert descriptor(profile['activity']) in dexes[profile['classDex']].classes
    assert all(descriptor(profile['legacyAbsent']) not in dex.classes for dex in dexes.values())
    callsite = dexes[profile['callsiteDex']]
    assert {profile['key'], profile['value'], profile['nativeRelativeClass']} <= references(callsite, profile['callsite'])[2]
    assert profile['value'] in references(callsite, profile['configIdentity'])[2]
    for key, dex_key in (("cache", "pluginDex"), ("implementationCache", "pluginDex"),
                         ("initialized", "pluginDex"), ("released", "pluginDex"),
                         ("read", "cacheDex"), ("write", "cacheDex"), ("query", "queryDex")):
        flags, code = dexes[wallet[dex_key]].defined[wallet[key]]
        assert flags & 1 and (code > 0 or key == "cache"), key
    enum_dex = dexes[wallet["enumDex"]]
    code = enum_dex.defined["Lcom/tencent/mm/storage/u3;-><clinit>()V"][1]
    instructions = list(instruction_offsets(enum_dex.data, code + 16, enum_dex.words(code + 12, 1)[0]))
    for index, (offset, opcode) in enumerate(instructions):
        if opcode != 0x1a:
            continue
        string = enum_dex.strings[struct.unpack_from('<H', enum_dex.data, offset + 2)[0]]
        if string != wallet["balanceEnumName"]:
            continue
        assert (offset - code - 16) // 2 == wallet["balanceEnumConstructorCodeUnit"]
        stored = [enum_dex.fields[struct.unpack_from('<H', enum_dex.data, following + 2)[0]]
                  for following, op in instructions[index + 1:index + 8] if op == 0x69]
        assert stored[0] == wallet["balanceEnumField"]
        break
    else:
        raise AssertionError("Missing native balance enum name")
    query_dex = dexes[wallet["queryDex"]]
    assert set(wallet["queryAnchors"]) <= references(query_dex, wallet["query"])[2]
    read_methods, read_fields, _ = references(query_dex, wallet["nativeReadEvidence"])
    write_methods, write_fields, _ = references(query_dex, wallet["nativeWriteEvidence"])
    assert wallet["read"] in read_methods and wallet["balanceEnumField"] in read_fields
    assert wallet["write"] in write_methods and wallet["balanceEnumField"] in write_fields
    print("PASS exact 8.0.80/3220 APK + seven DEX hashes + status/icon/wrapper/actions + personal profile DEX/Manifest + wallet enum/cache/query/native call sites", flush=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--apk-only", action="store_true")
    parser.add_argument("--source-root", type=Path, default=ROOT)
    parser.add_argument("--compiled-classes", type=Path, help="reuse unified suite's actual full production model classes")
    parser.add_argument("--toolchain", type=Path, default=ROOT.parent / ".toolchain")
    parser.add_argument("--deps", type=Path)
    parser.add_argument("--android-jar", type=Path)
    args = parser.parse_args()
    if args.apk:
        apk_evidence(args.apk)
    if args.apk_only:
        assert args.apk is not None
        return
    # Use the same verified, fixed dependency cache as the unified CI entrypoint.
    # In particular never silently reach into another feature's or Gradle's cache.
    import test_wekit_panel_original as suite
    chain = args.toolchain
    provided = args.deps or Path(os.environ.get("WEKIT_PANEL_TEST_DEPS", str(chain / "wekit-panel-regression")))
    records = suite.dependencies.verify(provided)
    java = Path(suite.java_executable())
    android = args.android_jar or Path(os.environ.get("ANDROID_JAR", str(chain / "android-sdk/platforms/android-36/android.jar")))
    assert android.is_file(), "Set ANDROID_JAR to the real Android 36+ SDK jar"
    compiler = [suite.classpath_file(provided, record) for record in records if record["role"] != "plugin"]
    dependencies = [suite.classpath_file(provided, record) for record in records if
                    record["role"] != "plugin" and any(token in record["filename"] for token in
                    ("kavaref", "dexkit", "flatbuffers", "stdlib", "reflect", "coroutines-core", "annotations"))]
    assert sum("kavaref" in path.name for path in dependencies) >= 2 and any("dexkit" in path.name for path in dependencies)
    source_java = args.source_root / "app/src/main/java"
    source_panel = source_java / "t/mma/hooks/items/homesidepanel/original"
    production = [source_panel / "HomeSidePanelNative8080.kt", source_panel / "HomeSidePanelWallet.kt",
                  source_java / "t/mma/dexkit/DexMethodCache.kt", source_java / "t/mma/utils/KavaReflector.kt",
                  *(source_java / "t/mma/compat/kavaref").rglob("*.kt")]
    compiler_cp = os.pathsep.join(map(str, compiler))
    temporary_root = Path(os.environ.get("HCHAT_TEST_TMP", str(chain / "wekit-panel-tests")))
    temporary_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="hchat-panel-native8080-", dir=temporary_root) as temporary:
        folder = Path(temporary)
        if args.compiled_classes:
            base = args.compiled_classes.resolve()
        else:
            full = folder / "full-production"
            full.mkdir()
            manifest = suite.fidelity(None)
            sources = suite.production_sources()
            references = suite.resource_ids(sources, manifest)
            base, _ = suite.compile_sdk(provided, android, sources, references, full)
        for name in ("TextStatus.class", "HomeSidePanelStatusUiState.class", "HomeSidePanelStatusUiState$Ready.class", "WeLogger.class"):
            assert (base / "t/mma/hooks/items/homesidepanel/original" / name).is_file(), "Missing actual production model " + name
        for name, source in {**BOUNDARIES, **ANDROID, **HOST, "harness.kt": HARNESS}.items():
            (folder / name).write_text(source, encoding="utf-8")
        common = [folder / name for name in BOUNDARIES]
        for label, inputs, platform in (
            ("sdk", [*production, *common], [android]),
            ("jvm", [*production, *common, *(folder / name for name in ANDROID), *(folder / name for name in HOST), folder / "harness.kt"], []),
        ):
            output = folder / label
            output.mkdir()
            classpath = os.pathsep.join(map(str, [*dependencies, base, *platform]))
            run([java, "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                 "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath,
                 "-d", output, *inputs], "Compile actual production Native/Wallet/Cache/KavaReflector: " + label)
            if label == "sdk":
                print("PASS actual production sources compile against real Android SDK " + str(android), flush=True)
            else:
                run([java, "-cp", os.pathsep.join(map(str, [output, base, *dependencies])), "test.HarnessKt"],
                    "Run actual native bridge against deterministic fake native classes and Hook boundary")


if __name__ == "__main__":
    main()
