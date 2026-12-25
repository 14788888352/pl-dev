#!/usr/bin/env python3
"""Exercise module-owned sessions with production BeanShell and extracted Kotlin.

No Gradle, Android build, HTTP, or music source is used. Android/WA host boundaries
are declaration-only doubles; the complete production newInterpreter alias setup,
session factory, locking, invocation, cleanup, and loadDex are compiled unchanged.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import os
import re
import shutil
import subprocess
import sys
import tempfile

from test_script_media_subscription import (
    JVM_LOADER, balanced_end, extract_data_class, extract_functions, find_tools,
    masked_kotlin, run,
)

ROOT = Path(__file__).resolve().parents[1]
SOURCE = Path("app/src/main/java/t/mma/hooks/items/script/ScriptPluginRuntime.kt")


def extract_class(text: str, name: str) -> str:
    masked = masked_kotlin(text)
    match = re.search(rf"(?m)^    internal class {name}\b", masked)
    if not match:
        raise ValueError(f"Missing production class {name}")
    brace = masked.index("{", match.start())
    return text[match.start():balanced_end(masked, brace, "{", "}")]


def extract_generic_function(text: str, name: str) -> str:
    masked = masked_kotlin(text)
    match = re.search(rf"(?m)^    private inline fun <T> {name}\s*\(", masked)
    if not match:
        raise ValueError(f"Missing production generic method {name}")
    signature = balanced_end(masked, masked.index("(", match.start()), "(", ")")
    brace = masked.index("{", signature)
    return text[match.start():balanced_end(masked, brace, "{", "}")]


STUBS = {
    "android/content/Context.kt": '''package android.content
import java.io.File
open class Context(val codeCacheDir: File, val app: Context? = null) {
    open val applicationContext: Context? get() = app
}
class ContentValues
''',
    "android/app/Activity.kt": "package android.app\nclass Activity\n",
    "android/database/Cursor.kt": "package android.database\ninterface Cursor\n",
    "android/view/View.kt": "package android.view\nclass View\n",
    "org/json/JSONObject.kt": "package org.json\nclass JSONObject\n",
    "dalvik/system/DexClassLoader.kt": '''package dalvik.system
class DexClassLoader(val dexPath: String, val optimizedDirectory: String,
    val libraryPath: String?, parent: ClassLoader) : ClassLoader(parent) {
    companion object { var instances = 0 }
    init { instances++ }
}
''',
    "de/robv/android/xposed/Xposed.kt": '''package de.robv.android.xposed
open class XC_MethodHook { class MethodHookParam }
class XposedBridge
class XposedHelpers
''',
    "t/mma/dexkit/Dex.kt": "package t.mma.dexkit\nclass DexFinder\nclass DexBridgeHolder\n",
    "org/luckypray/dexkit/DexKitBridge.kt": "package org.luckypray.dexkit\nclass DexKitBridge\n",
    "me/yun/silk/Codecs.kt": "package me.yun.silk\nclass SilkCodec\nclass AacCodec\n",
    "me/yun/silk/utils/Conversion.kt": "package me.yun.silk.utils\nclass Conversion\n",
    "me/hd/wauxv/data/bean/MsgInfoBean.kt": "package me.hd.wauxv.data.bean\nclass MsgInfoBean\n",
    "me/hd/wauxv/plugin/api/callback/PluginCallBack.kt": '''package me.hd.wauxv.plugin.api.callback
class PluginCallBack {
    interface HttpCallback { fun onSuccess(status: Int, value: String); fun onError(error: Exception) }
    interface DownloadCallback { fun onSuccess(file: java.io.File); fun onError(error: Exception) }
}
''',
    "t/mma/hooks/api/model/ContactLabelBean.kt": "package t.mma.hooks.api.model\nclass ContactLabelBean\n",
    "t/mma/hooks/api/core/WeChatApis.kt": '''package t.mma.hooks.api.core
object WeChatApis {
    fun version(): Version? = null
    class Version {
        fun current(): Version = this
        val versionName = "8.0.80"; val versionCode = 3220L; val clientVersion = "fixture"
    }
}
''',
    "t/mma/hooks/api/runtime/WeChatVersionApi.kt": '''package t.mma.hooks.api.runtime
import android.content.Context
import t.mma.hooks.api.core.WeChatApis
object WeChatVersionApi {
    fun build(context: Context, loader: ClassLoader): WeChatApis.Version = WeChatApis.Version()
}
''',
    "t/mma/BuildConfig.kt": "package t.mma\nobject BuildConfig { const val VERSION_NAME = \"fixture\" }\n",
    "fixture/module/ModuleOnly.kt": '''package fixture.module
class ModuleOnly { fun marker(): String = "module-only" }
''',
    "t/mma/utils/Utils.kt": '''package t.mma.utils
object KavaReflector
object HLog {
    val errors = mutableListOf<String>()
    fun e(message: String, error: Throwable?) { errors += message }
}
''',
    "t/mma/hooks/items/script/Host.kt": '''package t.mma.hooks.items.script
import android.content.Context
import java.io.File
import t.mma.hooks.api.core.WeChatApis
class ScriptPluginBridge(val hostContext: Context, val classLoader: ClassLoader, val scriptDir: File) {
    val apis = WeChatApis::class.java
    val dexKit: ScriptDexKitBridge? = null
    var unhookCount = 0
    val unhooked = mutableListOf<String>()
    var failCleanup = false
    var cleanupProbe: (() -> Unit)? = null
    fun unhookPlugin(id: String) { unhookCount++; unhooked += id; cleanupProbe?.invoke(); if (failCleanup) error("bridge cleanup") }
    fun getString(directory: File, key: String, defaultValue: String): String = defaultValue
}
class ScriptDexKitBridge {
    fun bridge(): Any? = null
    fun holder(): Holder? = null
    class Holder { val dexFinder: Any? = null }
}
class ScriptAudioBridge(val bridge: ScriptPluginBridge) {
    fun getFileType(path: String): Int = 17
}
class ScriptWaBridge(val bridge: ScriptPluginBridge) {
    var disposeCount = 0
    var pluginName = ""; var pluginDir: File? = null
    var failCleanup = false
    fun bindPluginLog(name: String, directory: File) { pluginName = name; pluginDir = directory }
    fun dispose() { disposeCount++; if (failCleanup) error("wa cleanup") }
    fun getTargetTalker(): String = "fixture@chatroom"
    fun sendVoice(talker: String, path: String, duration: Int): Boolean = duration == 3
}
''',
}


FIXTURE_HEADER = '''package t.mma.hooks.items.script
import android.content.Context
import bsh.Interpreter
import bsh.Primitive
import dalvik.system.DexClassLoader
import t.mma.BuildConfig
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import t.mma.dexkit.DexBridgeHolder
import t.mma.dexkit.DexFinder
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.runtime.WeChatVersionApi
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.XC_MethodHook
import org.luckypray.dexkit.DexKitBridge
import me.yun.silk.SilkCodec
import me.yun.silk.AacCodec
import me.yun.silk.utils.Conversion
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

object ScriptPluginRuntime {
    private const val TAG = "fixture"
    private const val MAIN_FILE = "main.java"
    private const val PROCESS_MAIN = "main"
    private const val PROCESS_APPBRAND = "appbrand"
    private val interpreterLocks = WeakHashMap<Interpreter, ReentrantLock>()
    var appContext: Context? = null
    var runtimeProcess = PROCESS_MAIN
    var runtimeProcessName = ""
    val lifecycleClosed = AtomicBoolean(true)
    val loadedPlugins = mutableMapOf<String, Any>("existing" to Any())
    var callbackRefreshes = 0
    fun refreshCallbacks(pluginId: String, interpreter: Interpreter) {
        if (loadedPlugins.containsKey(pluginId)) callbackRefreshes++
    }
    fun legacy(context: Context, loader: ClassLoader, directory: File): Interpreter {
        val bridge = ScriptPluginBridge(context, loader, File(directory, "Script"))
        val plugin = ScriptPlugin("legacy", "legacy", directory, File(directory, MAIN_FILE), "", "", "")
        return newInterpreter(bridge, plugin, ScriptWaBridge(bridge))
    }
/* PRODUCTION */
}
'''

FIXTURE_MAIN = '''
fun reflected(target: Any, name: String): Any? {
    var type: Class<*>? = target.javaClass
    while (type != null) {
        try { return type.getDeclaredField(name).apply { isAccessible = true }.get(target) }
        catch (_: NoSuchFieldException) { type = type.superclass }
    }
    error("missing fixture field: $name")
}
fun cachedGenerated(): Set<Class<*>> =
    (bsh.loader.BshLoaderHelper::class.java.getDeclaredField("clazzMap").apply { isAccessible = true }
        .get(null) as Map<*, *>).values.map { it as Class<*> }.toSet()
fun memberCached(type: Class<*>): Boolean {
    val cache = bsh.BshClassManager::class.java.getDeclaredField("memberCache").apply { isAccessible = true }.get(null)
    return (reflected(cache, "map") as Map<*, *>).containsKey(type)
}
fun cancelled(failure: Throwable?): Boolean {
    var current = failure
    repeat(12) {
        if (current is java.util.concurrent.CancellationException) return true
        current = current?.cause
    }
    return false
}

fun main(args: Array<String>) {
    val root = File(args[0]).apply { mkdirs() }
    val application = Context(File(root, "code-cache"))
    val context = Context(File(root, "wrong-code-cache"), application)
    val loader = Thread.currentThread().contextClassLoader
    val existing = ScriptPluginRuntime.loadedPlugins.getValue("existing")
    fun session(name: String) = ScriptPluginRuntime.openModuleSession(context, loader,
        File(root, "plugins/$name"), File(root, "cache/$name"))
    val first = session("first")
    // Previously a Java inner-class allocation could be the first root getThis
    // call and cache a This with no declaring interpreter before invoke existed.
    first.eval("java.util.AbstractMap.SimpleEntry firstInner = new java.util.AbstractMap.SimpleEntry(1, 2);")
    val callbackHits = java.util.concurrent.atomic.AtomicInteger()
    first.bind("callbackHits", callbackHits)
    first.eval("void run() { callbackHits.incrementAndGet(); } Runnable rootCallback = (Runnable)this;")
    (first.read("rootCallback") as Runnable).run()
    check(callbackHits.get() == 1)
    val second = session("second")
    check(ScriptPluginRuntime.appContext == null)
    check(ScriptPluginRuntime.lifecycleClosed.get())
    check(ScriptPluginRuntime.loadedPlugins.size == 1 && ScriptPluginRuntime.loadedPlugins["existing"] === existing)
    check(first.read("hostContext") === application)
    check(first.read("classLoader") === loader)
    check(first.read("pluginDirFile") == File(root, "plugins/first").canonicalFile)
    check(first.read("cacheDirFile") == File(root, "cache/first").canonicalFile)
    check(first.read("pluginId") != second.read("pluginId"))
    val bridge = first.read("bridge") as ScriptPluginBridge
    val wa = first.read("wa") as ScriptWaBridge
    check(bridge !== second.read("bridge"))
    check(wa !== second.read("wa"))
    check(wa.pluginDir == File(root, "plugins/first").canonicalFile)
    check(first.eval("1 + 2;") == 3)
    val lifecycleCalls = java.util.concurrent.atomic.AtomicInteger()
    first.bind("lifecycleCalls", lifecycleCalls)
    first.eval("int calls = 0; void onLoad() { calls++; lifecycleCalls.incrementAndGet(); } void onUnload() { calls++; lifecycleCalls.incrementAndGet(); } int answer(int x) { return x + 1; }")
    check(first.read("calls") == 0)
    check(first.invoke("answer", 41) == 42)
    val raw = "quotes \\\"; calls = 999; //\\n雪"
    first.eval("String echo(String value) { return value; } Object echoNull(Object value) { return value; }")
    check(first.invoke("echo", raw) == raw)
    check(first.invoke("echoNull", null) == null)
    first.bind("bound", raw)
    check(first.read("bound") == raw)
    first.bind("nothing", null)
    check(first.read("nothing") == null)
    check(first.read("calls") == 0)
    check(first.invoke("getTargetTalker") == "fixture@chatroom")
    check(first.invoke("getFileType", "unused") == 17)
    check(first.invoke("sendVoice", "fixture@chatroom", "unused", 3) == true)
    check(first.invoke("getString", "unset", "fallback") == "fallback")
    first.eval("eval(\\"int nested = 7;\\");")
    check(first.read("nested") == 7)
    check(ScriptPluginRuntime.callbackRefreshes == 0)
    check(runCatching { first.invoke("answer(); calls = 77;", 0) }.isFailure)
    check(first.read("calls") == 0)

    first.eval("int count = 0; int increment() { int before = count; Thread.yield(); count = before + 1; return count; }")
    val failures = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
    val threads = (1..6).map { Thread {
        try { repeat(150) { first.invoke("increment") } } catch (error: Throwable) { failures.add(error) }
    }.apply { start() } }
    threads.forEach { it.join() }
    check(failures.isEmpty()) { failures.toString() }
    check(first.read("count") == 900)

    val source = File(root, "plugins/first/helper.dex").apply { writeText("fixture-only-dex-boundary") }
    val dex = first.invoke("loadDex", source.absolutePath) as DexClassLoader
    check(File(dex.dexPath).isFile)
    check(File(dex.dexPath).readBytes().contentEquals(source.readBytes()))
    check(dex.parent === loader)
    check(File(dex.dexPath).canonicalPath.startsWith(application.codeCacheDir.canonicalPath))
    check(ScriptPluginRuntime.appContext == null)
    check(ScriptPluginRuntime.lifecycleClosed.get())
    check(ScriptPluginRuntime.loadedPlugins.size == 1)

    val interpreter = first.read("__hchat_interpreter") as Interpreter
    val secondInterpreter = second.read("__hchat_interpreter") as Interpreter
    val firstOwner = android.app.Activity()
    val secondOwner = android.app.Activity()
    val legacy = ScriptPluginRuntime.legacy(application, loader, root)
    val legacyOwner = Any()
    first.bind("ownedUi", firstOwner); second.bind("ownedUi", secondOwner); legacy.set("ownedUi", legacyOwner)
    val ownedSource = "class OwnedGenerated { Object owner() { return ownedUi; } } OwnedGenerated generatedOwner = new OwnedGenerated();"
    first.eval(ownedSource); second.eval(ownedSource); legacy.eval(ownedSource)
    check(first.eval("generatedOwner.owner();") === firstOwner)
    check(second.eval("generatedOwner.owner();") === secondOwner)
    check(bsh.Primitive.unwrap(legacy.eval("generatedOwner.owner();")) === legacyOwner)
    val firstGenerated = first.read("generatedOwner")!!.javaClass
    val secondGenerated = second.read("generatedOwner")!!.javaClass
    val legacyGenerated = legacy.get("generatedOwner").javaClass
    check(firstGenerated !== secondGenerated && firstGenerated !== legacyGenerated)
    val staticThis = firstGenerated.getDeclaredFields().single { it.name.startsWith("_bshStatic") }.get(null) as bsh.This
    check(staticThis.nameSpace.parent === interpreter.nameSpace)
    check(staticThis.nameSpace.getVariable("ownedUi") === firstOwner)
    check(cachedGenerated().containsAll(listOf(firstGenerated, secondGenerated, legacyGenerated)))
    check(memberCached(firstGenerated) && memberCached(secondGenerated) && memberCached(legacyGenerated))
    val firstId = first.read("pluginId")
    val cleanupUnlocked = AtomicBoolean(false)
    bridge.cleanupProbe = {
        val callback = Thread {
            check(runCatching { first.read("bound") }.isFailure)
            cleanupUnlocked.set(true)
        }.apply { start() }
        callback.join(2_000)
        check(cleanupUnlocked.get()) { "cleanup retained interpreter lock across bridge dispatch" }
    }
    first.close(); first.close()
    check(bridge.unhookCount == 1 && wa.disposeCount == 1)
    check(cleanupUnlocked.get())
    check(lifecycleCalls.get() == 0) // close clears bindings without invoking lifecycle
    check(bridge.unhooked.single() == firstId)
    check(interpreter.nameSpace.variableNames.isEmpty() && interpreter.nameSpace.methodNames.isEmpty())
    check(bsh.Primitive.unwrap(staticThis.nameSpace.parent.getVariable("ownedUi")) == null)
    check(firstGenerated !in cachedGenerated() && !memberCached(firstGenerated))
    check(cachedGenerated().containsAll(listOf(secondGenerated, legacyGenerated)))
    check(memberCached(secondGenerated) && memberCached(legacyGenerated))
    check(reflected(interpreter.classManager, "pluginLoader") == null)
    check(reflected(interpreter.classManager, "declaringInterpreter") == null)
    check((reflected(interpreter.classManager, "loaderMap") as Map<*, *>).isEmpty())
    listOf<() -> Any?>( { first.eval("1;") }, { first.read("bound") },
        { first.bind("late", 1) }, { first.invoke("answer", 1) }).forEach { check(runCatching(it).isFailure) }
    check(second.eval("9;") == 9)
    check(second.eval("generatedOwner.owner();") === secondOwner)
    check(bsh.Primitive.unwrap(legacy.eval("generatedOwner.owner();")) === legacyOwner)
    val secondBridge = second.read("bridge") as ScriptPluginBridge
    val secondWa = second.read("wa") as ScriptWaBridge
    secondBridge.failCleanup = true; secondWa.failCleanup = true
    second.close(); second.close()
    check(secondBridge.unhookCount == 1 && secondWa.disposeCount == 1)
    check(HLog.errors.size == 2)
    check(secondGenerated !in cachedGenerated() && !memberCached(secondGenerated))
    check(secondInterpreter.nameSpace.variableNames.isEmpty() && secondInterpreter.nameSpace.methodNames.isEmpty())
    check(legacyGenerated in cachedGenerated() && memberCached(legacyGenerated))
    check(bsh.Primitive.unwrap(legacy.eval("generatedOwner.owner();")) === legacyOwner)
    check(ScriptPluginRuntime.loadedPlugins.getValue("existing") === existing)
    check(ScriptPluginRuntime.legacy(application, loader, root).get("cacheDirFile") == File(root, "Cache"))
    val badDirectory = File(root, "file-directory").apply { writeText("x") }
    check(runCatching { ScriptPluginRuntime.openModuleSession(context, loader, badDirectory, File(root, "cache/invalid")) }.isFailure)

    val partial = session("partial")
    val partialInterpreter = partial.read("__hchat_interpreter") as Interpreter
    val partialBridge = partial.read("bridge") as ScriptPluginBridge
    val partialWa = partial.read("wa") as ScriptWaBridge
    partial.bind("ownedUi", android.app.Activity())
    partial.eval(ownedSource)
    val partialGenerated = partial.read("generatedOwner")!!.javaClass
    check(runCatching { partial.eval("class FailedOwned { static int broken = Integer.parseInt(\\\"bad\\\"); } new FailedOwned();") }.isFailure)
    // Conversion/static-initializer failures may leave an unpulled namespace.
    val pending = bsh.NameSpace(partialInterpreter.nameSpace, "unpulled-owned")
    val otherPending = bsh.NameSpace(legacy.nameSpace, "unpulled-other")
    bsh.This.contextStore["fixture-owned-pending"] = pending
    bsh.This.contextStore["fixture-other-pending"] = otherPending
    check(bsh.This.contextStore.values.any { it.classManager === partialInterpreter.classManager })
    partial.close(); partial.close()
    check(partialBridge.unhookCount == 1 && partialWa.disposeCount == 1)
    check(partialGenerated !in cachedGenerated() && !memberCached(partialGenerated))
    check(partialInterpreter.nameSpace.variableNames.isEmpty() && partialInterpreter.nameSpace.methodNames.isEmpty())
    check(bsh.This.contextStore.values.none { it.classManager === partialInterpreter.classManager })
    check(bsh.This.contextStore["fixture-other-pending"] === otherPending)
    bsh.This.contextStore.remove("fixture-other-pending")
    check(legacyGenerated in cachedGenerated())

    val failedConversion = session("failed-conversion")
    val failedInterpreter = failedConversion.read("__hchat_interpreter") as Interpreter
    failedConversion.bind("ownedUi", android.app.Activity())
    bsh.loader.BshConvertHelper.failGenerated = true
    val conversionError = try {
        runCatching { failedConversion.eval("class ConversionFailedOwned { Object owner() { return ownedUi; } }") }.exceptionOrNull()
    } finally { bsh.loader.BshConvertHelper.failGenerated = false }
    check(conversionError != null)
    check(bsh.This.contextStore.values.any { it.classManager === failedInterpreter.classManager })
    failedConversion.close(); failedConversion.close()
    check(bsh.This.contextStore.values.none { it.classManager === failedInterpreter.classManager })
    check(failedInterpreter.nameSpace.variableNames.isEmpty() && failedInterpreter.nameSpace.methodNames.isEmpty())
    check(legacyGenerated in cachedGenerated())

    val cancellable = session("cancellable")
    val allowed = AtomicBoolean(false)
    val effects = java.util.concurrent.atomic.AtomicInteger()
    cancellable.bind("allowed", allowed); cancellable.bind("effects", effects)
    val preCancelled = runCatching { cancellable.eval("effects.incrementAndGet();") { allowed.get() } }.exceptionOrNull()
    check(cancelled(preCancelled)) { "pre-cancelled eval lost cancellation: $preCancelled" }
    check(effects.get() == 0)
    allowed.set(true)
    val declarations = (1..300).joinToString(" ") { "int cancelledNode$it = $it;" }
    val interrupted = runCatching {
        cancellable.eval("allowed.set(false); $declarations effects.incrementAndGet();") { allowed.get() }
    }.exceptionOrNull()
    check(cancelled(interrupted)) { "mid-eval cancellation lost cause: $interrupted" }
    check(effects.get() == 0 && cancellable.read("cancelledNode1") == null)
    check(cancellable.eval("effects.incrementAndGet();") == 1)
    check(bsh.Primitive.unwrap(legacy.eval("generatedOwner.owner();")) === legacyOwner)
    cancellable.close(); cancellable.close()

    // The host loader has platform classes but no module classes; the module loader
    // has ModuleOnly and BeanShell but cannot see the host-only fixture directory.
    java.net.URLClassLoader(arrayOf(File(args[1]).toURI().toURL()), ClassLoader.getPlatformClassLoader()).use { hostLoader ->
        check(runCatching { hostLoader.loadClass("fixture.module.ModuleOnly") }.isFailure)
        check(runCatching { loader.loadClass("fixture.host.HostOnly") }.isFailure)
        val dual = ScriptPluginRuntime.openModuleSession(context, hostLoader,
            File(root, "plugins/dual"), File(root, "cache/dual"))
        check(dual.read("classLoader") === hostLoader) // stable host ABI binding
        dual.eval("import fixture.host.HostOnly; import fixture.module.ModuleOnly; HostOnly topHost = new HostOnly(); ModuleOnly topModule = new ModuleOnly();")
        check(dual.eval("""topHost.marker() + ":" + topModule.marker();""") == "host-only:module-only")
        dual.eval("""class DualGenerated extends HostOnly { ModuleOnly module = new ModuleOnly(); HostOnly host = new HostOnly(); String combined() { return super.marker() + ":" + host.marker() + ":" + module.marker(); } }""")
        dual.eval("DualGenerated generated = new DualGenerated();")
        check(dual.eval("generated.combined();") == "host-only:host-only:module-only")
        val generated = dual.read("generated")!!
        check(generated.javaClass.superclass === hostLoader.loadClass("fixture.host.HostOnly"))
        check(generated.javaClass.classLoader.loadClass("fixture.module.ModuleOnly") === fixture.module.ModuleOnly::class.java)
        val generatedParent = generated.javaClass.classLoader.parent
        check(generatedParent.getResource("fixture-host.txt")?.readText() == "host-resource")
        check(generatedParent.getResource("fixture-module.txt")?.readText() == "module-resource")
        dual.eval("class DualChild extends DualGenerated { String child() { return combined(); } } DualChild child = new DualChild();")
        check(dual.eval("child.child();") == "host-only:host-only:module-only")
        dual.close()
    }
    println("PASS module sessions: full production aliases, isolated caches/bridges, lock serialization, argument-safe invocation")
    println("PASS lifecycle independence: disabled/uninitialized user runtime, no load/unload callbacks, idempotent owned cleanup")
    println("PASS owned release: generated static This/root UI binding chain; exact cache eviction, member cache eviction, namespace clear, other module/user script alive")
    println("PASS failed/partial initialization: pending class namespaces released only for owner; bridge failures and repeated close still clear owned references")
    println("PASS bounded cancellation: pre-cancel executes nothing, top-level boundary stops later nodes, default eval and other sessions unchanged")
    println("PASS fresh module root: first Java inner-class allocation and root proxy callback succeed before the first invoke without reflection binding")
    println("PASS loadDex: interpreter hostContext and copied bytes without global appContext")
    println("PASS dual loaders: isolated host/module classes and resources, generated inheritance/fields and generated subclass")
}
'''


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-root", type=Path, default=ROOT)
    parser.add_argument("--toolchain", type=Path)
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--kotlin-lib", type=Path)
    parser.add_argument("--temp-root", type=Path)
    args = parser.parse_args()
    args.source_root = args.source_root.resolve()
    text = (args.source_root / SOURCE).read_text(encoding="utf-8")
    factory = extract_functions(text, "openModuleSession")
    for forbidden in ("loadedPlugins[", "appContext =", "lifecycleClosed.", "loadPlugin(", "callLifecycle(", "ScriptPluginSettings"):
        if forbidden in factory:
            raise ValueError(f"Module factory touched user-plugin state: {forbidden}")
    members = [extract_data_class(text.replace("    data class ScriptPlugin(", "    private data class ScriptPlugin("), "ScriptPlugin", False),
               extract_class(text, "ModuleScriptSession")]
    members.extend(extract_functions(text, name) for name in (
        "openModuleSession", "newInterpreter", "loadDex", "resolvePluginFile", "safeFileName", "sha256",
        "processScopedCacheRoot", "interpreterLock", "evalCode", "loadJava"))
    members.append(extract_generic_function(text, "withInterpreterLock"))
    fixture = FIXTURE_HEADER.replace("/* PRODUCTION */", "\n\n".join(members)) + FIXTURE_MAIN
    java, javac, jars = find_tools(args)
    if args.temp_root:
        args.temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="hchat-module-session-", dir=args.temp_root) as directory:
        tmp = Path(directory)
        bsh_classes = tmp / "bsh-classes"
        bsh_classes.mkdir()
        sources = sorted(p for p in (args.source_root / "app/src/main/java/bsh").rglob("*.java") if p.name != "BshConvertHelper.java")
        adapter = tmp / "BshConvertHelper.java"
        loader_fixture = JVM_LOADER.replace("public class BshConvertHelper {", "public class BshConvertHelper { public static boolean failGenerated;")
        loader_fixture = loader_fixture.replace("Loader loader = new Loader(parent);", "if (failGenerated) throw new IllegalStateException(\"synthetic conversion failure\"); Loader loader = new Loader(parent);")
        adapter.write_text(loader_fixture, encoding="utf-8")
        source_list = tmp / "bsh-sources.args"
        source_list.write_text("\n".join('"' + p.as_posix() + '"' for p in [*sources, adapter]), encoding="utf-8")
        run([javac, "-encoding", "UTF-8", "-nowarn", "-d", bsh_classes, f"@{source_list}"], "compile vendored production BeanShell")
        resources = args.source_root / "app/src/main/resources"
        if resources.is_dir():
            shutil.copytree(resources, bsh_classes, dirs_exist_ok=True)
        kt_sources = []
        for name, content in STUBS.items():
            target = tmp / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content, encoding="utf-8")
            kt_sources.append(target)
        source = tmp / "ModuleScriptSessionFixture.kt"
        source.write_text(fixture, encoding="utf-8")
        classes = tmp / "fixture-classes"
        compiler_cp = os.pathsep.join(str(p) for p in jars)
        runtime_jars = [p for p in jars if p.name.startswith(("kotlin-stdlib", "kotlin-reflect", "annotations-"))]
        fixture_cp = os.pathsep.join(str(p) for p in [bsh_classes, *runtime_jars])
        run([java, "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
             "-jvm-target", "17", "-classpath", fixture_cp, "-d", classes, source, *kt_sources], "compile unchanged production session/factory/aliases/loadDex")
        host_sources = tmp / "host-src/fixture/host"
        host_sources.mkdir(parents=True)
        host_java = host_sources / "HostOnly.java"
        host_java.write_text('package fixture.host; public class HostOnly { public String marker() { return "host-only"; } }', encoding="utf-8")
        host_classes = tmp / "host-only-classes"
        host_classes.mkdir()
        run([javac, "-encoding", "UTF-8", "-d", host_classes, host_java], "compile host-only isolated loader fixture")
        (host_classes / "fixture-host.txt").write_text("host-resource", encoding="utf-8")
        (classes / "fixture-module.txt").write_text("module-resource", encoding="utf-8")
        opens = [f"--add-opens=java.base/{p}=ALL-UNNAMED" for p in (
            "java.lang", "java.lang.reflect", "java.lang.invoke", "java.util", "java.util.function", "java.util.concurrent",
            "java.util.concurrent.atomic", "java.io", "java.net", "java.nio")]
        run([java, *opens, "-cp", os.pathsep.join([str(classes), fixture_cp]),
             "t.mma.hooks.items.script.ModuleScriptSessionFixtureKt", tmp / "session-root", host_classes], "run module-session regressions")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode)
    except (OSError, ValueError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        raise SystemExit(2)
