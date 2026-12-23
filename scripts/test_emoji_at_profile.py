"""Compile and execute the production EmojiAtLocator against two host ABIs.

The fixtures provide only host reflection/DexKit seams; all candidate filtering,
profile checks, cache reads and cache writes run through EmojiAtLocator.kt.
"""
from __future__ import annotations

import os
from pathlib import Path
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/items/emojiat/EmojiAtLocator.kt"


ANDROID = r'''
package android.content

open class PackageInfo(val versionName: String, val versionCode: Int) {
    val longVersionCode: Long get() = versionCode.toLong()
}
class PackageManager(private val info: PackageInfo) {
    fun getPackageInfo(name: String, flags: Int): PackageInfo = info
}
open class Context(val version: String, val versionCode: Int, val variant: String) {
    val packageName: String = "com.tencent.mm"
    val packageManager: PackageManager = PackageManager(PackageInfo(version, versionCode))
}
interface SharedPreferences
'''


CORE = r'''
package t.mma.hooks.core

import android.content.Context
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.ClassData

object Probe {
    var dexCalls: Int = 0
    var failDex: Boolean = false
    var variant: String = ""
}

class FeatureContext(
    private val version: String,
    private val versionCode: Int,
    private val variant: String = ""
) {
    fun hostContext(): Context = Context(version, versionCode, variant)
    fun hostClassLoader(): ClassLoader = FeatureContext::class.java.classLoader!!
    fun dexKitManager(): DexKitManager = DexKitManager()
}

class DexKitManager {
    fun <T> withCurrentBridge(block: (Bridge) -> T): T = block(Bridge())
}

class Bridge {
    fun findClass(query: FindClass): List<ClassData> {
        Probe.dexCalls++
        check(!Probe.failDex) { "DexKit was queried after a valid cache hit" }
        val names = when {
            query.anchor.contains("insert emoji msg") -> listOf(
                if (Probe.variant == "80") "com.tencent.mm.feature.emoji.b0"
                else "com.tencent.mm.feature.emoji.a0"
            )
            query.anchor.contains("NetSceneUploadEmoji") || query.anchor.contains("/cgi-bin/micromsg-bin/sendemoji") -> listOf(
                if (Probe.variant == "80") "j82.y" else "j82.x"
            )
            else -> emptyList()
        }
        return names.map(::ClassData)
    }
}
'''


DEX_QUERY = r'''
package org.luckypray.dexkit.query

import org.luckypray.dexkit.query.matchers.ClassMatcher

class FindClass {
    var anchor: String = ""
    fun matcher(value: ClassMatcher) { anchor = value.strings.firstOrNull().orEmpty() }
}
class ClassData(val name: String)
'''


DEX_MATCHER = r'''
package org.luckypray.dexkit.query.matchers

class ClassMatcher {
    var strings: List<String> = emptyList()
    fun usingStrings(values: List<String>) { strings = values }
}
'''


CACHE = r'''
package t.mma.dexkit

import android.content.Context
import android.content.SharedPreferences
import java.lang.reflect.Constructor
import java.lang.reflect.Method

object DexMethodCache {
    private val methods = linkedMapOf<Pair<String, String>, Method>()
    private val constructors = linkedMapOf<Pair<String, String>, Constructor<*>>()
    val methodSaves = linkedMapOf<Pair<String, String>, Method>()
    val constructorSaves = linkedMapOf<Pair<String, String>, Constructor<*>>()
    var methodLoads: Int = 0
    var constructorLoads: Int = 0

    fun reset() {
        methods.clear(); constructors.clear()
        methodSaves.clear(); constructorSaves.clear()
        methodLoads = 0; constructorLoads = 0
    }
    fun seedMethod(runtime: String, name: String, value: Method) { methods[runtime to name] = value }
    fun seedConstructor(runtime: String, name: String, value: Constructor<*>) { constructors[runtime to name] = value }
    fun prefs(context: Context, name: String): SharedPreferences = object : SharedPreferences {}
    fun runtimeKey(context: Context, classLoader: ClassLoader): String = context.version
    fun load(prefs: SharedPreferences, runtimeKey: String, classLoader: ClassLoader, name: String): Method? {
        methodLoads++
        return methods[runtimeKey to name]
    }
    fun save(prefs: SharedPreferences, runtimeKey: String, name: String, method: Method?) {
        if (method != null) {
            methods[runtimeKey to name] = method
            methodSaves[runtimeKey to name] = method
        }
    }
    fun loadConstructor(prefs: SharedPreferences, runtimeKey: String, classLoader: ClassLoader, name: String): Constructor<*>? {
        constructorLoads++
        return constructors[runtimeKey to name]
    }
    fun saveConstructor(prefs: SharedPreferences, runtimeKey: String, name: String, constructor: Constructor<*>?) {
        if (constructor != null) {
            constructors[runtimeKey to name] = constructor
            constructorSaves[runtimeKey to name] = constructor
        }
    }
}
'''


REFLECTOR = r'''
package t.mma.utils

import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

object KavaReflector {
    fun loadClass(name: String, loader: ClassLoader): Class<*>? = runCatching { loader.loadClass(name) }.getOrNull()
    fun declaredMethods(type: Class<*>): List<Method> = type.declaredMethods.toList()
    fun declaredConstructors(type: Class<*>): List<Constructor<*>> = type.declaredConstructors.toList()
    fun findFieldRecursive(type: Class<*>?, name: String): Field? {
        var current = type
        while (current != null) {
            current.declaredFields.firstOrNull { it.name == name }?.let { it.isAccessible = true; return it }
            current = current.superclass
        }
        return null
    }
    fun isStatic(method: Method): Boolean = Modifier.isStatic(method.modifiers)
    fun isStatic(field: Field): Boolean = Modifier.isStatic(field.modifiers)
    fun isAbstract(method: Method): Boolean = Modifier.isAbstract(method.modifiers)
    fun readField(field: Field, receiver: Any?): Any? = field.get(receiver)
    fun invokeOrThrow(method: Method, receiver: Any?, vararg args: Any?): Any? = method.invoke(receiver, *args)
}
'''


HOST_ABI = r'''
package com.tencent.mm.storage

class e9
class f9
'''


HOST_EMOJI_TYPES = r'''
package com.tencent.mm.storage.emotion
class EmojiInfo
'''


HOST_MSG_TYPES = r'''
package com.tencent.mm.plugin.msg
class MsgIdTalker
'''


HOST_GA5 = r'''
package ga5
class d
'''


HOST_SEND = r'''
package com.tencent.mm.feature.emoji

import com.tencent.mm.storage.e9
import com.tencent.mm.storage.f9
import com.tencent.mm.storage.emotion.EmojiInfo
import com.tencent.mm.plugin.msg.MsgIdTalker
import ga5.d

class a0 {
    fun send(talker: String, emoji: EmojiInfo, message: e9, msgId: MsgIdTalker, ext: d, flags: Int) {}
}

class b0 {
    fun Vj(talker: String, emoji: EmojiInfo, message: f9, msgId: MsgIdTalker, ext: d, flags: Int) {}
}

class WrongOwner {
    fun Vj(talker: String, emoji: EmojiInfo, message: f9, msgId: MsgIdTalker, ext: d, flags: Int) {}
}

class WrongParameters {
    fun Vj(talker: String, emoji: EmojiInfo, message: f9, msgId: String, ext: d, flags: Int) {}
}
'''


HOST_SCENES = r'''
package j82

import com.tencent.mm.storage.emotion.EmojiInfo

class x(a: String, b: String, c: EmojiInfo, d: Long, e: Int, f: Int)
class y(a: String, b: String, c: EmojiInfo, d: Long, e: Int, f: Int) {
    constructor(a: String, b: String, c: EmojiInfo, d: Long, e: Int, f: Int, g: String):this(a,b,c,d,e,f)
}
class WrongScene(a: String, b: String, c: EmojiInfo, d: Long, e: Int, f: Int)
class WrongSceneParameters(a: String, b: String, c: String, d: Long, e: Int, f: Int)
'''


HOST_STORAGE = r'''
package com.tencent.mm.storage

class yb {
    fun Bb(message: e9, first: Boolean): Long = 1L
}
class g9 {
    fun a(message: f9, first: Boolean, second: Boolean): Long = 1L
}
'''


HOST_ITEMS = r'''
package pc5
class kk0 {
    @JvmField var p: String = ""
    fun op(tag: Int, output: ByteArray): Int = tag
}
'''


HOST_ITEMS_80 = r'''
package gd5
class el0 {
    @JvmField var p: String = ""
    fun op(tag: Int, output: ByteArray): Int = tag
}
'''


BAD_ITEMS = r'''
package baditem

class BadField {
    @JvmField var p: Int = 0
    fun op(tag: Int, output: ByteArray): Int = tag
}
class BadOp {
    @JvmField var p: String = ""
    fun op(tag: String, output: ByteArray): Int = output.size
}
'''


PROFILE = r'''
package t.mma.hooks.api.message

import java.lang.reflect.Method
import t.mma.hooks.core.FeatureContext

object OutgoingAtMessageHook {
    data class HostProfile(
        val versionName: String,
        val emojiItemOwner: String,
        val talkerName: String,
    )

    fun hostProfile(context: FeatureContext): HostProfile {
        return when (context.hostContext().version to context.hostContext().versionCode) {
            "8.0.78" to 3180 -> when (context.hostContext().variant) {
                "bad-field" -> HostProfile("8.0.78", "baditem.BadField", "N0")
                "bad-op" -> HostProfile("8.0.78", "baditem.BadOp", "N0")
                else -> HostProfile("8.0.78", "pc5.kk0", "N0")
            }
            "8.0.80" to 3220 -> HostProfile("8.0.80", "gd5.el0", "O0")
            else -> error("发送艾特 ABI 未核验: ${context.hostContext().version}/${context.hostContext().versionCode}")
        }
    }

    fun locate(context: FeatureContext): Method {
        return if (context.hostContext().version == "8.0.80") {
            com.tencent.mm.storage.g9::class.java.getDeclaredMethod(
                "a", com.tencent.mm.storage.f9::class.java,
                Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType
            )
        } else {
            com.tencent.mm.storage.yb::class.java.getDeclaredMethod(
                "Bb", com.tencent.mm.storage.e9::class.java, Boolean::class.javaPrimitiveType
            )
        }
    }
}
'''


TEST = r'''
package t.mma.hooks.items.emojiat

import t.mma.dexkit.DexMethodCache as Cache
import t.mma.hooks.api.message.OutgoingAtMessageHook as Out
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.Probe

private fun expectFailure(block: () -> Unit) {
    check(runCatching(block).isFailure) { "expected ABI rejection" }
}

private fun locate(version: String, code: Int, variant: String = ""): EmojiAtLocator.Targets {
    Probe.variant = if (version == "8.0.80") "80" else "78"
    return EmojiAtLocator(FeatureContext(version, code, variant)).locate()
}

fun main() {
    val e9 = com.tencent.mm.storage.e9::class.java
    val f9 = com.tencent.mm.storage.f9::class.java
    val emoji = com.tencent.mm.storage.emotion.EmojiInfo::class.java
    val msgId = com.tencent.mm.plugin.msg.MsgIdTalker::class.java
    val ext = ga5.d::class.java

    // 8.0.78: send/scene/storage item ABI and profile talker are located from production code.
    Cache.reset(); Probe.failDex = false
    val t78 = locate("8.0.78", 3180)
    val send78 = com.tencent.mm.feature.emoji.a0::class.java.getDeclaredMethod(
        "send", String::class.java, emoji, e9, msgId, ext, Integer.TYPE
    )
    val scene78 = j82.x::class.java.getDeclaredConstructor(
        String::class.java, String::class.java, emoji, Long::class.javaPrimitiveType,
        Integer.TYPE, Integer.TYPE
    )
    val serialize78 = pc5.kk0::class.java.getDeclaredMethod("op", Integer.TYPE, ByteArray::class.java)
    check(t78.send == send78 && t78.scene == scene78 && t78.serialize == serialize78)
    check(t78.storage.parameterTypes.contentEquals(arrayOf(e9, Boolean::class.javaPrimitiveType)))
    check(t78.talkerName == "N0")
    check(pc5.kk0::class.java.getDeclaredField("p").type == String::class.java)
    check(serialize78.returnType == Integer.TYPE && serialize78.parameterTypes.contentEquals(arrayOf(Integer.TYPE, ByteArray::class.java)))

    // A valid 78 cache hit must skip both DexKit class scans while retaining profile output.
    val callsAfter78 = Probe.dexCalls
    Probe.failDex = true
    val t78Cached = locate("8.0.78", 3180)
    check(Probe.dexCalls == callsAfter78 && t78Cached.send == send78 && t78Cached.scene == scene78)
    Probe.failDex = false

    // 8.0.80: exact owner/name and parameter ABI, including f9 storage linkage.
    Cache.reset(); Probe.failDex = false
    val t80 = locate("8.0.80", 3220)
    val send80 = com.tencent.mm.feature.emoji.b0::class.java.getDeclaredMethod(
        "Vj", String::class.java, emoji, f9, msgId, ext, Integer.TYPE
    )
    val scene80 = j82.y::class.java.getDeclaredConstructor(
        String::class.java, String::class.java, emoji, Long::class.javaPrimitiveType,
        Integer.TYPE, Integer.TYPE
    )
    val serialize80 = gd5.el0::class.java.getDeclaredMethod("op", Integer.TYPE, ByteArray::class.java)
    check(t80.send == send80 && t80.scene == scene80 && t80.serialize == serialize80)
    check(t80.send.declaringClass.name == "com.tencent.mm.feature.emoji.b0" && t80.send.name == "Vj")
    check(t80.scene.declaringClass.name == "j82.y")
    check(t80.storage.parameterTypes.contentEquals(arrayOf(f9, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)))
    check(t80.talkerName == "O0")
    check(t80.modern?.gate?.declaringClass?.name == "i82.h")
    check(t80.modern?.entries?.map { it.name } == listOf("W", "Z"))
    check(t80.modern?.task?.declaringClass?.name == "k60.p0")
    check(t80.modern?.prepare?.name == "v" && t80.modern?.dispatch?.name == "l")
    check(t80.modern?.scene?.parameterCount == 7 && t78.modern == null)
    check(gd5.el0::class.java.getDeclaredField("p").type == String::class.java)
    check(serialize80.returnType == Integer.TYPE && serialize80.parameterTypes.contentEquals(arrayOf(Integer.TYPE, ByteArray::class.java)))

    // Wrong cached owners are rejected, replaced by valid production-selected methods, then cache-hit cleanly.
    Cache.seedMethod("8.0.80", "send", com.tencent.mm.feature.emoji.WrongParameters::class.java.getDeclaredMethod(
        "Vj", String::class.java, emoji, f9, String::class.java, ext, Integer.TYPE
    ))
    Cache.seedConstructor("8.0.80", "scene", j82.WrongSceneParameters::class.java.getDeclaredConstructor(
        String::class.java, String::class.java, String::class.java, Long::class.javaPrimitiveType,
        Integer.TYPE, Integer.TYPE
    ))
    val beforeWrong = Probe.dexCalls
    val repaired = locate("8.0.80", 3220)
    check(repaired.send == send80 && repaired.scene == scene80)
    check(Cache.methodSaves["8.0.80" to "send"] == send80)
    check(Cache.constructorSaves["8.0.80" to "scene"] == scene80)
    check(Probe.dexCalls > beforeWrong)

    Cache.seedMethod("8.0.80", "send", com.tencent.mm.feature.emoji.WrongOwner::class.java.getDeclaredMethod(
        "Vj", String::class.java, emoji, f9, msgId, ext, Integer.TYPE
    ))
    Cache.seedConstructor("8.0.80", "scene", j82.WrongScene::class.java.getDeclaredConstructor(
        String::class.java, String::class.java, emoji, Long::class.javaPrimitiveType,
        Integer.TYPE, Integer.TYPE
    ))
    val beforeOwnerMismatch = Probe.dexCalls
    val ownerRepaired = locate("8.0.80", 3220)
    check(ownerRepaired.send == send80 && ownerRepaired.scene == scene80)
    check(Cache.methodSaves["8.0.80" to "send"] == send80)
    check(Cache.constructorSaves["8.0.80" to "scene"] == scene80)
    check(Probe.dexCalls > beforeOwnerMismatch)
    Probe.failDex = true
    val cleanHit = locate("8.0.80", 3220)
    check(cleanHit.send == send80 && cleanHit.scene == scene80)
    Probe.failDex = false

    // Profile-owned item ABI rejects a wrong p field or op signature.
    Cache.reset()
    expectFailure { locate("8.0.78", 3180, "bad-field") }
    Cache.reset()
    expectFailure { locate("8.0.78", 3180, "bad-op") }

    // Unknown host versions fail closed in the profile stub before any guessed ABI is used.
    Cache.reset(); Probe.failDex = false
    expectFailure { locate("8.0.81", 3221) }
    expectFailure { locate("8.0.80", 3180) }

    println("PASS production EmojiAtLocator ABI: 78/80 send-scene-serialize, profile talker, exact 80 owners, cache hit/replacement, p:String/op signature and unknown-version closure")
}
'''


def _java_tool(root: Path) -> str:
    configured = os.environ.get("JAVA")
    if configured:
        return configured
    home = os.environ.get("JAVA_HOME")
    if home:
        return str(Path(home) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    toolchain = root.parent / ".toolchain"
    return str(toolchain / "jdk-21.0.13+9" / "bin" / ("java.exe" if os.name == "nt" else "java"))


def main() -> None:
    libs = Path(os.environ.get("KOTLIN_LIB_DIR", ROOT.parent / ".toolchain/folded-kotlin"))
    stdlib = next(libs.glob("kotlin-stdlib-[0-9]*.jar"))
    java = _java_tool(ROOT)
    temp_root = ROOT / ".toolchain/ct-tmp"
    temp_root.mkdir(parents=True, exist_ok=True)
    fixtures = {
        "Android.kt": ANDROID,
        "Core.kt": CORE,
        "DexQuery.kt": DEX_QUERY,
        "DexMatcher.kt": DEX_MATCHER,
        "Cache.kt": CACHE,
        "Reflector.kt": REFLECTOR,
        "HostAbi.kt": HOST_ABI,
        "HostEmojiTypes.kt": HOST_EMOJI_TYPES,
        "HostMsgTypes.kt": HOST_MSG_TYPES,
        "HostGa5.kt": HOST_GA5,
        "HostSend.kt": HOST_SEND,
        "HostScenes.kt": HOST_SCENES,
        "HostModern.kt": '''package i82
class h {
 fun Y(t:String,e:com.tencent.mm.storage.emotion.EmojiInfo,m:com.tencent.mm.storage.f9,id:com.tencent.mm.plugin.msg.MsgIdTalker,x:ga5.d,i:Int)=true
 fun W(c:android.content.Context,t:String,md5:String,id:com.tencent.mm.plugin.msg.MsgIdTalker,i:Int)=true
 fun Z(t:String,e:com.tencent.mm.storage.emotion.EmojiInfo,m:com.tencent.mm.storage.f9,x:ga5.d,i:Int){}
}
''',
        "HostParams.kt": '''package com.tencent.mm.feature.emoji
class kb
''',
        "HostTask.kt": '''package k60
class p0(@JvmField val i:com.tencent.mm.feature.emoji.kb) {
 fun v(callback:eb6.l)=hr3.j0()
 fun l(c:kotlin.coroutines.Continuation<Any?>):Any=Any()
}
''',
        "HostCallback.kt": '''package eb6
interface l
''',
        "HostPrepare.kt": '''package hr3
class j0
''',
        "HostStorage.kt": HOST_STORAGE,
        "HostItems.kt": HOST_ITEMS,
        "HostItems80.kt": HOST_ITEMS_80,
        "BadItems.kt": BAD_ITEMS,
        "Profile.kt": PROFILE,
        "Test.kt": TEST,
    }
    with tempfile.TemporaryDirectory(prefix="emoji-at-profile-", dir=temp_root) as directory:
        work = Path(directory)
        classes = work / "classes"
        classes.mkdir()
        paths = []
        for name, text in fixtures.items():
            path = work / name
            path.write_text(text, encoding="utf-8")
            paths.append(path)
        compiler = [
            java,
            "-Xmx512m",
            "-cp",
            str(libs / "*"),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
            "-nowarn",
            "-no-stdlib",
            "-no-reflect",
            "-classpath",
            str(stdlib),
            "-d",
            str(classes),
            str(SOURCE),
            *map(str, paths),
        ]
        subprocess.run(compiler, check=True, timeout=120)
        runtime_cp = os.pathsep.join((str(classes), str(stdlib)))
        subprocess.run([java, "-cp", runtime_cp, "t.mma.hooks.items.emojiat.TestKt"], check=True, timeout=30)


if __name__ == "__main__":
    main()
