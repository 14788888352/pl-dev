"""Exercise the production super-pin settings, comparison, host ABI and hook lifecycle on the JVM."""
from pathlib import Path
import os
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT.parent / '.toolchain'
LIBS = Path(os.getenv('KOTLIN_LIB_DIR') or os.getenv('PL_KOTLIN_LIBS') or TOOLS / 'folded-kotlin')
STD = next(LIBS.glob('kotlin-stdlib-[0-9]*.jar'))
JSON = Path(os.getenv('JSON_JAR') or next(ROOT.parent.glob('*/deps/json-*.jar')))
JAVA = os.getenv('JAVA') or str(next(TOOLS.glob('jdk-*/bin/java.exe'), 'java'))
SRC = ROOT / 'app/src/main/java/t/mma/hooks'
PIN = SRC / 'items/globalprioritypin'
SOURCES = [PIN / f'{name}.kt' for name in (
    'GlobalPriorityPinSettings', 'SuperPinOrdering', 'GlobalPriorityPinRuntime', 'GlobalPriorityPinHostAbi'
)] + [SRC / 'core/FeatureResourceScope.kt']
FEATURE = ROOT / 'app/src/main/java/t/mma/hooks/items/globalprioritypin/GlobalPriorityPinFeature.kt'
PAGE = ROOT / 'app/src/main/java/t/mma/ui/miuix/GlobalPriorityPinMiuixPage.kt'
TOGGLE_REGISTRY = ROOT / 'app/src/main/java/t/mma/ui/FeatureToggleRegistry.kt'


def verify_switch_install_sources():
    feature = FEATURE.read_text(encoding='utf-8')
    page = PAGE.read_text(encoding='utf-8')
    toggles = TOGGLE_REGISTRY.read_text(encoding='utf-8')
    runtime = (PIN / 'GlobalPriorityPinRuntime.kt').read_text(encoding='utf-8')
    assert 'override fun isEnabled(context: FeatureContext): Boolean = true' in feature
    assert 'registerSettingsProvider(GlobalPriorityPinSettingsProvider())' in feature
    assert 'GlobalPriorityPinSettings.ID -> GlobalPriorityPinSettings.isEnabled(context)' in toggles
    assert 'GlobalPriorityPinSettings.setEnabled(context, state.account, checked)' in page
    assert 'if (!active.enabled || menu.findItem(MENU_ITEM_ID) != null) return' in runtime
    assert 'val compare = host.compare ?: run {' in runtime
    assert 'hook(create, object : XC_MethodHook()' in runtime

# Keep production files intact: only Android, the framework and the two host entry points are faked.
STUBS = {
    'Content': '''package android.content
open class Context { open val applicationContext: Context get() = this }
class SharedPreferences {
    val data = mutableMapOf<String, Any>()
    val listeners = mutableSetOf<OnSharedPreferenceChangeListener>()
    var fail = false
    fun interface OnSharedPreferenceChangeListener { fun changed(p: SharedPreferences, key: String) }
    fun registerOnSharedPreferenceChangeListener(l: OnSharedPreferenceChangeListener) { listeners += l }
    fun unregisterOnSharedPreferenceChangeListener(l: OnSharedPreferenceChangeListener) { listeners -= l }
    fun contains(k: String) = k in data
    fun getString(k: String, d: String?) = data[k] as? String ?: d
    fun getBoolean(k: String, d: Boolean) = data[k] as? Boolean ?: d
    fun edit() = Editor()
    inner class Editor {
        private val patch = mutableMapOf<String, Any?>()
        fun putString(k: String, v: String) = apply { patch[k] = v }
        fun putBoolean(k: String, v: Boolean) = apply { patch[k] = v }
        fun remove(k: String) = apply { patch[k] = null }
        fun commit(): Boolean {
            if (fail) return false
            patch.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
            listeners.forEach { l -> patch.keys.forEach { l.changed(this@SharedPreferences, it) } }
            return true
        }
    }
}
''',
    'App': '''package android.app
import android.os.Bundle
class Application: android.content.Context() {
    interface ActivityLifecycleCallbacks {
        fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?)
        fun onActivityStarted(activity: Activity)
        fun onActivityResumed(activity: Activity)
        fun onActivityPaused(activity: Activity)
        fun onActivityStopped(activity: Activity)
        fun onActivitySaveInstanceState(activity: Activity, outState: Bundle)
        fun onActivityDestroyed(activity: Activity)
    }
    val callbacks = mutableSetOf<ActivityLifecycleCallbacks>()
    fun registerActivityLifecycleCallbacks(c: ActivityLifecycleCallbacks) { callbacks += c }
    fun unregisterActivityLifecycleCallbacks(c: ActivityLifecycleCallbacks) { callbacks -= c }
}
class Activity: android.content.Context() {
    var isFinishing = false
    var isDestroyed = false
    fun getDrawable(id: Int) = id
}
''',
    'R': '''package android
object R { object drawable { const val ic_menu_edit = 123 } }
''',
    'Os': '''package android.os
class Bundle
object SystemClock { fun elapsedRealtime() = 10000L }
object Looper { fun myLooper() = this; fun getMainLooper() = this }
class Handler(looper: Looper) {
    companion object {
        val queue = mutableListOf<Runnable>()
        fun drain() { while (queue.isNotEmpty()) queue.removeAt(0).run() }
    }
    fun post(action: Runnable) = queue.add(action)
    fun removeCallbacks(action: Runnable) = queue.removeAll { it === action }
    fun removeCallbacksAndMessages(token: Any?) = queue.clear()
}
''',
    'Views': '''package android.view
class MenuItem(val groupId: Int, val itemId: Int, val text: String) { var icon: Int? = null }
class ContextMenu {
    val items = mutableListOf<MenuItem>()
    fun findItem(id: Int) = items.firstOrNull { it.itemId == id }
    fun add(group: Int, id: Int, order: Int, title: String): MenuItem? =
        MenuItem(group, id, title).also { items += it }
}
''',
    'Widget': '''package android.widget
class AdapterView { class AdapterContextMenuInfo(val position: Int) }
object Toast { const val LENGTH_SHORT = 0; fun makeText(a: Any, s: String, t: Int) = this; fun show() {} }
''',
    'Account': '''package t.mma.hooks.api.contact
object WeChatAccountApi {
    const val FIELD_WXID = 1
    var id = ""
    var reads = 0
    fun getSelfProfileField(field: Int): String { reads++; return id }
}
''',
    'Apis': '''package t.mma.hooks.api.core
object WeChatApis {
    fun account(): t.mma.hooks.api.contact.WeChatAccountApi? = t.mma.hooks.api.contact.WeChatAccountApi
    val storage = com.tencent.mm.storage.Storage()
    fun database(): WeChatApis? = this
    fun storageObjectForMethod(m: java.lang.reflect.Method) = storage.takeIf { m.declaringClass.isInstance(it) }
}
''',
    'Virtual': '''package t.mma.hooks.items.conversationgroup
object ConversationGroupRuntime { fun isVirtualTalker(name: String) = name.startsWith("virtual:") }
''',
    'Preferences': '''package t.mma.preferences
object HchatStorage {
    val prefs = android.content.SharedPreferences()
    fun preferences(context: android.content.Context, name: String) = prefs
}
''',
    'Utils': '''package t.mma.utils
import java.lang.reflect.*
object HLog { fun e(message: String, error: Throwable? = null) { println(message) } }
object KavaReflector {
    fun declaredFields(type: Class<*>) = type.declaredFields.toList()
    fun declaredMethods(type: Class<*>) = type.declaredMethods.toList()
    fun findFieldRecursive(type: Class<*>, name: String) = type.fields.firstOrNull { it.name == name }
    fun findDeclaredMethod(type: Class<*>, name: String, vararg args: Class<*>) =
        runCatching { type.getDeclaredMethod(name, *args) }.getOrNull()
    fun readField(f: Field, obj: Any?) = f.get(obj)
    fun isStatic(member: Member) = Modifier.isStatic(member.modifiers)
    fun isAbstract(member: Member) = Modifier.isAbstract(member.modifiers)
    fun accessible(m: Method): Method? = m
    fun invokeOrThrow(m: Method, obj: Any, vararg args: Any) = m.invoke(obj, *args)
}
''',
    'Xposed': '''package de.robv.android.xposed
open class XC_MethodHook {
    class MethodHookParam(val thisObject: Any, val args: Array<Any?>?) {
        var result: Any? = "native"
        fun hasThrowable() = false
    }
    open fun beforeHookedMethod(param: MethodHookParam) {}
    open fun afterHookedMethod(param: MethodHookParam) {}
}
''',
    'Core': '''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Method
class FeatureContext(val app: android.app.Application) {
    fun hostContext() = app
    fun hostClassLoader() = javaClass.classLoader
    fun dexKitManager() = t.mma.dexkit.FakeBridge
}
object HookRegistry {
    val hooks = mutableMapOf<Method, XC_MethodHook>()
    fun get() = this
    fun hook(m: Method, callback: XC_MethodHook): Method { check(hooks.put(m, callback) == null); return m }
    fun unhook(m: Method) { check(hooks.remove(m) != null) }
    fun named(name: String) = hooks.entries.single { it.key.name == name }.value
}
object DexInstallScheduler { fun <T> queryDexKit(task: () -> T) = task() }
''',
    'MenuLocator': '''package t.mma.hooks.items.quickcontactedit
object ConversationMenuLocator {
    fun menuCreateMethod(c: Any, log: (String, Throwable?) -> Unit): java.lang.reflect.Method? =
        com.tencent.mm.ui.conversation.Listener::class.java.getDeclaredMethod("onCreateContextMenu")
}
''',
    'Ui': '''package t.mma.ui.miuix
object VoiceForwardMiuixDialog {
    interface DialogHandle { fun close() }
    var shown = false
    var value = -1
    lateinit var confirm: (Int) -> Unit
    lateinit var cancel: () -> Unit
}
fun showSuperPinPriority(activity: android.app.Activity, initial: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit):
    VoiceForwardMiuixDialog.DialogHandle {
    val dialog = object: VoiceForwardMiuixDialog.DialogHandle {
        override fun close() { VoiceForwardMiuixDialog.shown = false; onDismiss() }
    }
    with(VoiceForwardMiuixDialog) {
        check(!shown); shown = true; value = initial
        confirm = { dialog.close(); onConfirm(it) }; cancel = { dialog.close() }
    }
    return dialog
}
''',
    'Query': '''package org.luckypray.dexkit.query
class FindMethod {
    var methodName = ""
    var matcherConfigured = false
    fun matcher(m: org.luckypray.dexkit.query.matchers.MethodMatcher) {
        matcherConfigured = true
        methodName = m.methodName
    }
}
''',
    'Matchers': '''package org.luckypray.dexkit.query.matchers
class FieldMatcher { fun type(c: ClassMatcher) {} }
class ClassMatcher {
    fun superClass(c: ClassMatcher) {}; fun usingEqStrings(vararg values: String) {}
    fun addField(f: FieldMatcher) {}; fun className(name: String) {}
}
class MethodMatcher {
    var methodName = ""
    fun name(s: String) { methodName = s }; fun returnType(t: String) {}; fun paramTypes(vararg names: String) {}
    fun declaredClass(c: ClassMatcher) {}; fun usingEqStrings(vararg values: String) {}
}
''',
    'Dex': '''package t.mma.dexkit
import java.lang.reflect.Method
object DexMethodCache {
    val methods = mutableMapOf<String, Method>()
    fun prefs(host: Any, name: String) = methods
    fun runtimeKey(host: Any, loader: ClassLoader) = "runtime"
    fun load(p: Any, r: String, cl: ClassLoader, k: String) = methods[k]
    fun clear(p: Any, r: String, k: String) = methods.remove(k)
    fun save(p: Any, r: String, k: String, m: Method) { methods[k] = m }
}
object FakeBridge {
    var calls = 0
    var comparisonAvailable = true
    var comparisonThrows = false
    class Data(val method: Method) { fun getMethodInstance(loader: ClassLoader) = method }
    fun findMethod(query: Any): List<Data> {
        calls++
        val configured = query as org.luckypray.dexkit.query.FindMethod
        check(configured.matcherConfigured) { "the production matcher must be attached to FindMethod" }
        if (comparisonThrows && configured.methodName == "compareTo") {
            error("simulated comparator resolution failure")
        }
        val methods = mutableListOf<Data>()
        if (comparisonAvailable) {
            methods += Data(com.tencent.mm.ui.conversation.Model::class.java.getDeclaredMethod("compareTo", Any::class.java))
        }
        methods += Data(com.tencent.mm.storage.Storage::class.java.getDeclaredMethod("isTop", String::class.java))
        return methods
    }
    fun <T> withCurrentBridge(action: (FakeBridge) -> T) = action(this)
}
''',
    'Storage': '''package com.tencent.mm.storage
open class Fields(@JvmField val field_username: String, @JvmField val field_flag: Long)
class Conversation(name: String, flag: Long): Fields(name, flag)
open class Base {
    var events = 0
    fun notifyChange(type: Int, sender: Base, value: Any) {
        check(type == 5 && sender === this && value == ""); events++
    }
}
class Storage: Base() { fun isTop(talker: String): Boolean = error("locator must not run") }
''',
    'Host': '''package com.tencent.mm.ui.conversation
import android.view.MenuItem
import com.tencent.mm.storage.Conversation
open class BaseModel
class Model(@JvmField val row: Conversation): BaseModel() { fun compareTo(any: Any): Int = 0 }
interface Callback { fun onMMMenuItemSelected(item: MenuItem, position: Int) }
class Click: Callback { override fun onMMMenuItemSelected(item: MenuItem, position: Int) {} }
class Listener(@JvmField val activity: android.app.Activity, @JvmField var talker: String) {
    @JvmField var row = Conversation(talker, 0)
    @JvmField val callback: Callback = Click()
    fun onCreateContextMenu() {}
}
''',
}

TEST = r'''package t.mma.hooks.items.globalprioritypin
import android.app.*
import android.os.Handler
import android.view.*
import android.widget.AdapterView
import com.tencent.mm.storage.Conversation
import com.tencent.mm.ui.conversation.*
import de.robv.android.xposed.XC_MethodHook.MethodHookParam as Param
import t.mma.hooks.api.contact.WeChatAccountApi as Account
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.*
import t.mma.ui.miuix.VoiceForwardMiuixDialog as Dialog
import t.mma.hooks.items.globalprioritypin.GlobalPriorityPinSettings as Settings
import t.mma.dexkit.*

fun suffix(id: String) = java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
    .joinToString("") { "%02x".format(it) }

fun main() {
    val app = Application()
    val prefs = Settings.preferences(app)
    val top = 4611686018427387904L
    val values = mapOf("a" to 10, "b" to 3, "c" to 3)
    val names = listOf("a", "b", "c", "z", null)
    val flags = listOf(0L, 777L, Long.MIN_VALUE, top, top + 32, -1L)
    var pairs = 0
    for (a in names) for (b in names) for (x in flags) for (y in flags) {
        val actual = SuperPinOrdering.compare(values, a, x, b, y)
        val bucket = (y and top).compareTo(x and top)
        val expected = if (bucket != 0) bucket else (values[b] ?: 0).compareTo(values[a] ?: 0)
        check(actual == expected.takeUnless { it == 0 })
        check(SuperPinOrdering.compare(emptyMap(), a, x, b, y) == null)
        pairs++
    }
    check(!Settings.isEnabled(app) && !Settings.setEnabled(app, "", true))
    Account.id = "acct"
    check(!Settings.isEnabled(app))
    val hash = suffix("acct")
    val legacy = "priority_order_v1_$hash"
    val key = "super_conversation_pinning_priorities_$hash"
    prefs.data[legacy] = """[" a ","a","virtual:1","",false,"b","c","d","e","f","g","h","i","j","k"]"""
    prefs.fail = true
    check(!Settings.isEnabled(app) && legacy in prefs.data && key !in prefs.data)
    prefs.fail = false
    val migrated = Settings.read(app)
    check(migrated.enabled && migrated.priorities.size == 11 && legacy !in prefs.data)
    check(migrated.priorities["a"] == 10 && migrated.priorities["b"] == 9 && migrated.priorities["k"] == 1)
    prefs.data[key] = """{"a":3,"b":0,"c":11,"d":-1,"e":"5","f":4.5," ":3,"virtual:2":9}"""
    check(Settings.read(app).priorities == mapOf("a" to 3))
    check(!Settings.setPriority(app,"acct","virtual:1",2))
    check(Settings.setPriority(app,"acct","a",42) && Settings.read(app).priorities["a"] == 10)
    check(Settings.setPriority(app,"acct","a",0) && Settings.read(app).priorities.isEmpty())
    check(Settings.isEnabled(app))
    check(Settings.setPriority(app,"acct","a",4))
    Account.id = "other"
    check(!Settings.setPriority(app,"acct","a",1) && !Settings.setEnabled(app,"acct",false))
    check(!Settings.isEnabled(app) && Settings.read(app).priorities.isEmpty())
    Account.id = "acct"
    check(Settings.read(app).priorities == mapOf("a" to 4))
    val activity = Activity()
    val listener = Listener(activity, "a")
    fun create(menu: ContextMenu = ContextMenu()): ContextMenu {
        HookRegistry.named("onCreateContextMenu").afterHookedMethod(
            Param(listener, arrayOf(menu, null, AdapterView.AdapterContextMenuInfo(17))))
        return menu
    }
    fun click(item: MenuItem): Any? {
        val p = Param(listener.callback, arrayOf(item, 17))
        HookRegistry.named("onMMMenuItemSelected").beforeHookedMethod(p)
        Handler.drain()
        return p.result
    }
    fun compare(a: Long, b: Long): Any? {
        val p = Param(Model(Conversation("a", a)), arrayOf(Model(Conversation("b", b))))
        HookRegistry.named("compareTo").beforeHookedMethod(p)
        return p.result
    }
    val ctx = FeatureContext(app)
    val runtime = GlobalPriorityPinRuntime(ctx)
    FakeBridge.comparisonThrows = true
    check(!runtime.install()) { "a comparator resolution error must keep menu installation alive" }
    Handler.drain()
    check(create().items.single().text == "设置优先级") {
        "menu injection must survive a throwing comparison resolver"
    }
    FakeBridge.comparisonThrows = false
    FakeBridge.comparisonAvailable = false
    check(!runtime.install()) { "a missing comparator must leave install pending for scheduler retry" }
    Handler.drain()
    check(prefs.listeners.size == 1 && app.callbacks.size == 1 && WeChatApis.storage.events == 1)
    check(HookRegistry.hooks.keys.map { it.name }.toSet() == setOf("onCreateContextMenu", "onMMMenuItemSelected")) {
        "the real menu path must install before comparator discovery succeeds"
    }
    check(create().items.single().text == "设置优先级") {
        "menu injection must survive a missing comparison method"
    }
    FakeBridge.comparisonAvailable = true
    check(runtime.install() && runtime.install())
    val reads = Account.reads
    check(compare(0, 0) == -1 && compare(0, top) == 1 && compare(top, top) == -1)
    check(Account.reads == reads)
    listener.talker = "bad"
    check(create().items.isEmpty())
    listener.talker = "a"
    val foreign = ContextMenu().apply { add(1, 777021, 0, "foreign") }
    check(create(foreign).items.size == 1)
    val menu = create()
    val item = menu.items.single()
    check(item.itemId == 777021 && item.groupId == 17 && item.text == "设置优先级" && item.icon != null)
    check(click(foreign.items.single()) == "native" && !Dialog.shown)
    check(click(item) == null && Dialog.shown && Dialog.value == 4)
    Dialog.cancel()
    check(Settings.read(app).priorities["a"] == 4 && !Dialog.shown)
    click(create().items.single())
    Dialog.confirm(0); Handler.drain()
    check(Settings.isEnabled(app) && compare(top, 0) == "native" && WeChatApis.storage.events == 2)
    click(create().items.single()); check(Dialog.value == 0)
    Dialog.confirm(7); Handler.drain()
    check(Settings.read(app).priorities == mapOf("a" to 7) && WeChatApis.storage.events == 3)
    check(Settings.setEnabled(app, "acct", false)); Handler.drain()
    check(compare(0, 0) == "native" && create().items.isEmpty() && WeChatApis.storage.events == 4)
    check(Settings.setEnabled(app, "acct", true)); Handler.drain()
    click(create().items.single()); check(Dialog.value == 7)
    Account.id = "other"; app.callbacks.single().onActivityResumed(activity)
    check(!Dialog.shown && create().items.isEmpty() && compare(0, 0) == "native")
    Account.id = "acct"; app.callbacks.single().onActivityResumed(activity)
    click(create().items.single()); app.callbacks.single().onActivityDestroyed(activity)
    check(!Dialog.shown)
    click(create().items.single()); check(Dialog.shown)
    runtime.destroy(); runtime.destroy()
    check(!Dialog.shown && HookRegistry.hooks.isEmpty() && prefs.listeners.isEmpty())
    check(app.callbacks.isEmpty() && Handler.queue.isEmpty() && FakeBridge.calls == 4)
    val cached = GlobalPriorityPinRuntime(ctx)
    check(cached.install() && FakeBridge.calls == 4)
    Handler.drain()
    check(create().items.single().text == "设置优先级") { "priority menu must survive runtime restart" }
    cached.destroy(); check(Handler.queue.isEmpty())
    println("PASS: $pairs pairs + empty passthrough, account migration, menu identity, refresh, cache and teardown")
}
'''


def main():
    verify_switch_install_sources()
    with tempfile.TemporaryDirectory(prefix='superpin-', dir=os.getenv('HCHAT_TEST_TMP')) as temp:
        work = Path(temp)
        for name, content in {**STUBS, 'Test': TEST}.items():
            (work / f'{name}.kt').write_text(content, encoding='utf-8')
        compiler = os.pathsep.join(map(str, sorted(LIBS.glob('*.jar'))))
        cp = os.pathsep.join(map(str, (STD, JSON)))
        out = work / 'classes'
        subprocess.run([JAVA, '-Xmx320m', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-classpath', cp, '-d', str(out),
                        *map(str, SOURCES), *map(str, work.glob('*.kt'))], check=True, timeout=120)
        subprocess.run([JAVA, '-cp', str(out) + os.pathsep + cp, 't.mma.hooks.items.globalprioritypin.TestKt'],
                       check=True, timeout=20)


if __name__ == '__main__':
    main()
