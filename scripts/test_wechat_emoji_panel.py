#!/usr/bin/env python3
"""Execute the actual native emoji-panel helper on reflective Kotlin/JVM fixtures.

The synthetic runtime shapes exercise ABI discovery/lifetime; they are not a
WeChat device, Android rendering, full application, or R8 verification.
KOTLIN_LIB_DIR can override /tmp/pl-kotlin-libs. No Gradle/workflows are invoked.
"""
from pathlib import Path
import os
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/api/media/WeChatEmojiPanel.kt"
FIXTURES = {
"Context.kt": '''package android.content
open class Context {
 val resources = android.content.res.Resources()
 val classLoader: ClassLoader get() = javaClass.classLoader
}
''',
"Configuration.kt": '''package android.content.res
class Resources { val configuration = Configuration() }
class Configuration { var uiMode = 0
 companion object { const val UI_MODE_NIGHT_MASK = 48; const val UI_MODE_NIGHT_YES = 32 }
}
''',
"AttributeSet.kt": '''package android.util
interface AttributeSet
''',
"Lifecycle.kt": '''package fixture.lifecycle
interface Observer
class Lifecycle {
 val observers = mutableSetOf<Observer>()
 val added = mutableListOf<Observer>(); val removed = mutableListOf<Observer>()
 fun addObserver(observer: Observer) { added.add(observer); check(observers.add(observer)) }
 fun removeObserver(observer: Observer) { removed.add(observer); check(observers.remove(observer)) }
}
class OwnerContext: android.content.Context() {
 private val ownerLifecycle = Lifecycle()
 fun getLifecycle(): Lifecycle = ownerLifecycle
}
''',
"View.kt": '''package android.view
open class View(val context: android.content.Context) {
 var visibility = 4; var attached = false
 val listeners = mutableListOf<OnAttachStateChangeListener>()
 interface OnAttachStateChangeListener {
  fun onViewAttachedToWindow(v: View); fun onViewDetachedFromWindow(v: View)
 }
 fun addOnAttachStateChangeListener(l: OnAttachStateChangeListener) { listeners.add(l) }
 fun removeOnAttachStateChangeListener(l: OnAttachStateChangeListener) { listeners.remove(l) }
 fun attach() { attached = true; listeners.toList().forEach { it.onViewAttachedToWindow(this) } }
 fun detach() { attached = false; listeners.toList().forEach { it.onViewDetachedFromWindow(this) } }
 companion object { const val VISIBLE = 0 }
}
''',
"EmojiApi.kt": '''package com.tencent.mm.api
interface IEmojiInfo
interface ParentCallback
interface EmptyCallback
''',
"EmojiInfo.kt": '''package com.tencent.mm.storage.emotion
open class EmojiInfo(private val md5: String): com.tencent.mm.api.IEmojiInfo {
 open fun getMd5(): String = md5
}
class BrokenInfo: EmojiInfo("ignored") {
 override fun getMd5(): String = throw IllegalArgumentException("broken native getter")
}
''',
"Manager.kt": '''package current.obfuscated
import com.tencent.mm.api.ParentCallback
interface SelectionCallback: ParentCallback {
 fun choose(info: com.tencent.mm.api.IEmojiInfo?); fun send()
 fun boolValue(): Boolean; fun intValue(): Int; fun longValue(): Long
 fun floatValue(): Float; fun doubleValue(): Double; fun shortValue(): Short
 fun byteValue(): Byte; fun charValue(): Char; fun objectValue(): Any?
}
interface RivalCallback: ParentCallback { fun pick(info: com.tencent.mm.api.IEmojiInfo?) }
class PanelManager { @JvmField var specific: SelectionCallback? = null }
class AmbiguousManager {
 @JvmField var left: SelectionCallback? = null
 @JvmField var right: RivalCallback? = null
}
''',
"Panel.kt": '''package com.tencent.mm.view
import android.content.Context
import android.view.View
import com.tencent.mm.api.*
import current.obfuscated.*
class SmileyPanelImpl(context: Context, val dark: Boolean): View(context), fixture.lifecycle.Observer {
 @JvmField val manager = PanelManager()
 val flags = linkedMapOf<String, Boolean>(); val tabs = mutableListOf<Pair<String, Boolean>>()
 var callbackWrites = 0; var destroys = 0; var talker = ""; var scene = 0
 init {
  Registry.created.add(this)
  (context as? fixture.lifecycle.OwnerContext)?.getLifecycle()?.addObserver(this)
 }
 fun setCallback(value: ParentCallback?) { callbackWrites++; manager.specific = value as SelectionCallback? }
 fun setShowSmiley(v: Boolean) { flags["smiley"] = v }
 fun setShowSend(v: Boolean) { flags["send"] = v }
 fun setShowStore(v: Boolean) { flags["store"] = v }
 fun setShowSearch(v: Boolean) { flags["search"] = v }
 fun setShowGame(v: Boolean) { flags["game"] = v }
 fun setShowClose(v: Boolean) { flags["close"] = v }
 fun setSmileyPanelExpandable(v: Boolean) { flags["expandable"] = v }
 fun setTalkerName(v: String) { talker = v }
 fun setEntranceScene(v: Int) { scene = v }
 fun setDefaultEmojiByDetail(v: String) { tabs.add(v to attached) }
 fun onActivityDestroy() { destroys++ }
}
class AmbiguousPanel(context: Context, dark: Boolean): View(context) {
 @JvmField val manager = AmbiguousManager()
 fun setCallback(value: ParentCallback?) {}
 fun setDefaultEmojiByDetail(v: String) {}; fun onActivityDestroy() {}
}
class NoCallbackPanel(context: Context, dark: Boolean): View(context) {
 fun setCallback(value: EmptyCallback?) {}
 fun setDefaultEmojiByDetail(v: String) {}; fun onActivityDestroy() {}
}
object Registry {
 val created = mutableListOf<SmileyPanelImpl>()
 var replacement: Class<*>? = null; var sends = 0
}
''',
"Reflection.kt": '''package t.mma.utils
import java.lang.reflect.*
object KavaReflector {
 fun loadClass(name: String, loader: ClassLoader): Class<*>? =
  if (name == "com.tencent.mm.view.SmileyPanelImpl" && com.tencent.mm.view.Registry.replacement != null)
   com.tencent.mm.view.Registry.replacement else runCatching { Class.forName(name, false, loader) }.getOrNull()
 fun declaredMethods(c: Class<*>): List<Method> = c.declaredMethods.onEach { it.isAccessible = true }.toList()
 fun declaredFields(c: Class<*>): List<Field> = c.declaredFields.onEach { it.isAccessible = true }.toList()
 fun findConstructor(c: Class<*>, vararg p: Class<*>): Constructor<*>? =
  runCatching { c.getDeclaredConstructor(*p).also { it.isAccessible = true } }.getOrNull()
 fun newInstance(c: Constructor<*>, vararg args: Any?): Any? = runCatching { c.newInstance(*args) }.getOrNull()
 fun findMethodRecursive(c: Class<*>, name: String, vararg p: Class<*>): Method? {
  var current: Class<*>? = c
  while (current != null) {
   val found = runCatching { current!!.getDeclaredMethod(name, *p).also { it.isAccessible = true } }.getOrNull()
   if (found != null) return found
   current = current.superclass
  }
  return runCatching { c.getMethod(name, *p).also { it.isAccessible = true } }.getOrNull()
 }
 fun invokeOrThrow(m: Method, target: Any?, vararg args: Any?): Any? = m.invoke(target, *args)
}
object HLog {
 val errors = mutableListOf<Pair<String, Throwable>>()
 fun e(stage: String, error: Throwable) { errors.add(stage to error) }
}
''',
"Main.kt": '''package t.mma.hooks.api.media
import android.content.Context
import android.content.res.Configuration
import android.view.View
import com.tencent.mm.api.*
import com.tencent.mm.storage.emotion.*
import com.tencent.mm.view.*
import current.obfuscated.*
import t.mma.utils.HLog

fun main() {
 var cases = 0
 fun pass(label: String) { cases++; println("PASS $label") }
 val context = fixture.lifecycle.OwnerContext()
 val lifecycle = context.getLifecycle()
 context.resources.configuration.uiMode = Configuration.UI_MODE_NIGHT_YES
 val nativePanel = SmileyPanelImpl(context, false)
 check(lifecycle.observers == setOf(nativePanel) && lifecycle.removed.isEmpty())
 val nativeCallback = object: SelectionCallback {
  override fun choose(info: IEmojiInfo?) { Registry.sends++ }; override fun send() { Registry.sends++ }
  override fun boolValue() = true; override fun intValue() = 7; override fun longValue() = 7L
  override fun floatValue() = 7f; override fun doubleValue() = 7.0; override fun shortValue() = 7.toShort()
  override fun byteValue() = 7.toByte(); override fun charValue() = 'x'; override fun objectValue(): Any? = Any()
 }
 nativePanel.setCallback(nativeCallback)
 val helper = WeChatEmojiPanel()
 val abi = helper.resolve(context.classLoader)
 check(abi.setCallback.parameterTypes.single() == ParentCallback::class.java)
 check(abi.callbackClass == SelectionCallback::class.java)
 pass("runtime ABI discovers manager's narrow interface instead of setter parent")
 val selected = mutableListOf<String>()
 val binding = helper.create(context, "room@chatroom") { selected.add(it) }
 val panel = binding.view as SmileyPanelImpl
 val cb = panel.manager.specific!!
 check(panel !== nativePanel && Registry.created.size == 2 && panel.dark)
 check(nativePanel.manager.specific === nativeCallback && nativePanel.callbackWrites == 1)
 check(nativePanel.tabs.isEmpty() && nativePanel.flags.isEmpty() && nativePanel.destroys == 0)
 check(panel.talker == "room@chatroom" && panel.scene == 1 && panel.visibility == View.VISIBLE)
 check(lifecycle.observers == setOf(nativePanel, panel) && lifecycle.removed.isEmpty())
 pass("owned panel is independent; existing native panel remains untouched")
 check(panel.flags.keys == setOf("smiley", "send", "store", "search", "game", "close", "expandable"))
 check(panel.flags.values.all { !it })
 check(panel.tabs == listOf("custom" to false))
 panel.attach()
 check(panel.tabs == listOf("custom" to false, "custom" to true))
 pass("custom tab selected before/after attach; text/send/store/search/game/close disabled")
 val md5 = "ABCDEF0123456789ABCDEF0123456789"
 cb.choose(EmojiInfo(md5)); cb.send()
 check(selected == listOf(md5.lowercase()) && Registry.sends == 0)
 pass("emoji callback only returns normalized MD5; no native sender invoked")
 check(cb == cb && cb != nativeCallback && !cb.equals(null))
 check(cb.hashCode() == System.identityHashCode(cb) && cb.toString() == "HchatEmojiSelectionCallback")
 check(!cb.boolValue() && cb.intValue() == 0 && cb.longValue() == 0L && cb.floatValue() == 0f)
 check(cb.doubleValue() == 0.0 && cb.shortValue() == 0.toShort() && cb.byteValue() == 0.toByte())
 check(cb.charValue() == '\\u0000' && cb.objectValue() == null)
 pass("proxy Object methods and all unsupported primitive/reference returns")
 val before = HLog.errors.size
 listOf("", "abc", "z".repeat(32)).forEach { cb.choose(EmojiInfo(it)) }
 cb.choose(null); cb.choose(BrokenInfo())
 check(HLog.errors.size == before + 5 && selected.size == 1)
 check(HLog.errors.last().second is java.lang.reflect.InvocationTargetException)
 pass("invalid/absent MD5 and throwing native getter are logged without escape")
 val consumerFailure = IllegalStateException("consumer error")
 val bad = helper.create(context, "friend") { throw consumerFailure }
 val badPanel = bad.view as SmileyPanelImpl
 badPanel.manager.specific!!.choose(EmojiInfo(md5))
 check(HLog.errors.last().second === consumerFailure)
 check(lifecycle.observers == setOf(nativePanel, panel, badPanel))
 bad.close(); bad.close()
 check(lifecycle.observers == setOf(nativePanel, panel) && lifecycle.removed == listOf(badPanel))
 pass("throwing selection consumer is contained and original error logged")
 binding.close(); binding.close(); panel.detach(); panel.attach()
 check(panel.manager.specific == null && panel.destroys == 1 && panel.callbackWrites == 2)
 check(panel.listeners.isEmpty() && panel.tabs.size == 2)
 check(lifecycle.observers == setOf(nativePanel))
 check(lifecycle.removed == listOf(badPanel, panel))
 cb.choose(EmojiInfo(md5)); check(selected.size == 1)
 pass("explicit close/detach are idempotent; retained proxy and reattach remain inactive")
 pass("explicit close removes only the owned native lifecycle observer exactly once")
 val detached = helper.create(context, "friend") { selected.add(it) }
 val detachedPanel = detached.view as SmileyPanelImpl
 val saved = detachedPanel.manager.specific!!
 detachedPanel.attach(); detachedPanel.detach(); detached.close(); detachedPanel.detach()
 saved.choose(EmojiInfo(md5))
 check(detachedPanel.destroys == 1 && detachedPanel.manager.specific == null && detachedPanel.listeners.isEmpty())
 check(selected.size == 1 && Registry.sends == 0)
 check(lifecycle.observers == setOf(nativePanel))
 check(lifecycle.removed == listOf(badPanel, panel, detachedPanel))
 check(lifecycle.added == listOf(nativePanel, panel, badPanel, detachedPanel))
 pass("detach owns release; later close/retained callbacks do not duplicate work")
 pass("detach unregisters owned observer while preserving existing panel's lifecycle registration")
 Registry.replacement = AmbiguousPanel::class.java
 val ambiguity = runCatching { WeChatEmojiPanel().resolve(context.classLoader) }.exceptionOrNull()
 check(ambiguity is IllegalStateException && ambiguity.message!!.contains("接口未匹配"))
 Registry.replacement = NoCallbackPanel::class.java
 val absent = runCatching { WeChatEmojiPanel().resolve(context.classLoader) }.exceptionOrNull()
 check(absent is IllegalStateException && absent.message!!.contains("接口未匹配"))
 Registry.replacement = null
 pass("ambiguous or absent callback runtime shapes fail closed")
 check(nativePanel.manager.specific === nativeCallback && nativePanel.callbackWrites == 1 && nativePanel.destroys == 0)
 println("PASS $cases native emoji-panel Kotlin/JVM cases; synthetic ABI fixtures, not device validation")
}
''',
}


def main():
    libraries = Path(os.environ.get("KOTLIN_LIB_DIR", "/tmp/pl-kotlin-libs"))
    jars = sorted(libraries.glob("*.jar"))
    std = next((j for j in jars if j.name.startswith("kotlin-stdlib-")), None)
    if not std or not any(j.name.startswith("kotlin-compiler-embeddable-") for j in jars):
        raise SystemExit(f"Missing Kotlin compiler/stdlib in {libraries}; no fixture executed")
    if not SOURCE.is_file() or not all(zipfile.is_zipfile(j) for j in jars):
        raise SystemExit("Production helper or complete compiler jars missing; no fixture executed")
    classpath = os.pathsep.join(map(str, jars))
    with tempfile.TemporaryDirectory(prefix="pl-emoji-panel-") as temporary:
        folder = Path(temporary)
        files = []
        for name, code in FIXTURES.items():
            target = folder / name
            target.write_text(code, encoding="utf-8")
            files.append(target)
        subprocess.run(["java", "-Xmx512m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-jvm-target", "17", "-nowarn", "-no-stdlib", "-no-reflect", "-classpath", str(std),
                        "-d", str(folder / "classes"), *map(str, files), str(SOURCE)], check=True, timeout=120)
        subprocess.run(["java", "-cp", str(folder / "classes") + os.pathsep + classpath,
                        "t.mma.hooks.api.media.MainKt"], check=True, timeout=30)


if __name__ == "__main__":
    main()
