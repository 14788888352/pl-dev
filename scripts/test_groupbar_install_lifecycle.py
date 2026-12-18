"""Real Feature lifecycle fixture plus host-profile/runtime source contracts; no host actions."""
from pathlib import Path
import os
import re
import shutil
import subprocess,tempfile
r=Path(__file__).resolve().parents[1]
toolchain=next((p for p in (r/'.toolchain',r.parent/'.toolchain') if (p/'folded-kotlin').exists()),r.parent/'.toolchain')
libs=Path(os.environ.get('KOTLIN_LIB_DIR') or os.environ.get('PL_KOTLIN_LIBS','')) if (os.environ.get('KOTLIN_LIB_DIR') or os.environ.get('PL_KOTLIN_LIBS')) else toolchain/'folded-kotlin'
std=next(libs.glob("kotlin-stdlib-[0-9]*.jar"))
java=os.environ.get('JAVA') or shutil.which('java')
if not java and os.environ.get('JAVA_HOME'):
 java=str(Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java'))
if not java:
 java_path=next((p for pattern in ('jdk-*/bin/java.exe','jdk-*/bin/java') for p in toolchain.glob(pattern)),None)
 java=str(java_path) if java_path else 'java'
test_tmp_root=Path(os.environ.get('HCHAT_TEST_TMPDIR',toolchain/'ct-tmp'))
test_tmp_root.mkdir(parents=True,exist_ok=True)
stubs = {
'Core.kt': """package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
import t.mma.ui.SimpleFeatureSettingsProvider
open class BaseFeature {val releases=mutableListOf<()->Unit>();open fun featureId()="";open fun name()="";open fun onFeatureInit(c:FeatureContext){};open fun onFeatureInstall(c:FeatureContext){};fun registerSettingsProvider(p:Any){};fun <T> subscribe(c:Class<T>,f:(T)->Unit){};fun trackResource(f:()->Unit){releases+=f};fun logError(s:String,t:Throwable){};fun destroy(){releases.asReversed().forEach{it()};releases.clear()}}
class FeatureContext(val prefs:android.content.Prefs){fun hostContext()=prefs;fun hostClassLoader()=javaClass.classLoader}
object DexInstallScheduler {enum class Stage{WARMUP,BRIDGE};class Installation {var closed=false;var job:(()->Boolean)?=null;fun schedule(f:()->Boolean){if(!closed)job=f};fun close(){closed=true;job=null};fun attempt():Boolean=job?.invoke()?:true};val tickets=mutableListOf<Installation>();fun installation(k:String,l:String,stage:Stage=Stage.WARMUP,priority:Int=0)=Installation().also{tickets+=it}}
object HookRegistry {val handles=mutableListOf<XC_MethodHook.Unhook>();var fail=false;var duringHook:(()->Unit)?=null;fun get()=this;fun hook(m:java.lang.reflect.Method,h:XC_MethodHook):XC_MethodHook.Unhook{if(fail){fail=false;error("synthetic hook failure")};val u=XC_MethodHook.Unhook(h);handles+=u;duringHook?.invoke();return u};fun unhook(u:XC_MethodHook.Unhook){u.active=false}}
""",
'X.kt': """package de.robv.android.xposed
open class XC_MethodHook(priority:Int=0) {open fun afterHookedMethod(p:MethodHookParam){};class MethodHookParam(val args:Array<Any?>);class Unhook(val callback:XC_MethodHook){var active=true}}
""",
'UI.kt': """package t.mma.ui
interface FeatureSettingsProvider {companion object{const val CATEGORY_ENHANCE=""}}
open class SimpleFeatureSettingsProvider(a:String,b:String,c:String,d:String,e:Boolean)
""",
'Prefs.kt': """package android.content
class Prefs
""",
'Runtime.kt': """package t.mma.hooks.items.groupbar
object GroupBarStore {const val ID="groupbar"}
class GroupBarRuntime(c:t.mma.hooks.core.FeatureContext) {var destroyed=false;init{all+=this};fun install():Boolean {check(!destroyed);entered?.invoke();release?.await();return succeed};fun destroy(){destroyed=true};companion object{val all=mutableListOf<GroupBarRuntime>();var succeed=false;var entered:(()->Unit)?=null;var release:java.util.concurrent.CountDownLatch?=null}}
""",
'Test.kt': """package t.mma.hooks.items.groupbar
import t.mma.hooks.core.*
fun main(){val f=GroupBarFeature();val c=FeatureContext(android.content.Prefs());f.onFeatureInstall(c);val old=DexInstallScheduler.tickets.last();val callback=old.job!!;f.destroy();check(old.closed&&GroupBarRuntime.all.all{it.destroyed});val n=GroupBarRuntime.all.size;check(callback());check(n==GroupBarRuntime.all.size)
 GroupBarRuntime.succeed=true;f.onFeatureInstall(c);val next=GroupBarRuntime.all.last();check(callback());check(!next.destroyed);f.destroy();check(next.destroyed)
 GroupBarRuntime.succeed=false;f.onFeatureInstall(c);val job=DexInstallScheduler.tickets.last().job!!;val entered=java.util.concurrent.CountDownLatch(1);val release=java.util.concurrent.CountDownLatch(1);GroupBarRuntime.entered={entered.countDown()};GroupBarRuntime.release=release
 val t=Thread{job()};t.start();check(entered.await(2,java.util.concurrent.TimeUnit.SECONDS));val closing=Thread{f.destroy()};closing.start();release.countDown();t.join(2000);closing.join(2000);check(!t.isAlive&&!closing.isAlive&&GroupBarRuntime.all.all{it.destroyed})
 println("PASS actual group bar feature: retry cancellation, stale callback inert after reinstall, install/destroy serialization")}
""",
}
with tempfile.TemporaryDirectory(prefix='hchat-groupbar-',dir=test_tmp_root) as td:
 p=Path(td)
 for n,s in stubs.items():(p/n).write_text(s)
 sources=list(map(str,p.glob('*.kt')))+[str(r/'app/src/main/java/t/mma/hooks/core'/n) for n in []]+[str(r/'app/src/main/java/t/mma/hooks/items/groupbar/GroupBarFeature.kt')]
 output=p/'classes'
 output.mkdir()
 subprocess.run([java,'-Xmx256m','-cp',os.pathsep.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(output)]+sources,check=True,timeout=60)
 subprocess.run([java,'-cp',os.pathsep.join((str(output),str(std))),'t.mma.hooks.items.groupbar.TestKt'],check=True,timeout=15)

profile=(r/'app/src/main/java/t/mma/hooks/items/groupbar/GroupBarHostProfile.kt').read_text(encoding='utf-8')
runtime=(r/'app/src/main/java/t/mma/hooks/items/groupbar/GroupBarRuntime.kt').read_text(encoding='utf-8')


def kotlin_code(source):
    """Ignore comments so commented-out production statements cannot satisfy a contract."""
    tokens = re.compile(
        r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|'
        r"'(?:\\.|[^'\\])*'|(?P<comment>//[^\n]*|/\*[\s\S]*?\*/)"
    )
    return ' '.join(tokens.sub(lambda m: '' if m.group('comment') else m.group(), source).split())


def section(source, start, end=None):
    start, end = ' '.join(start.split()), ' '.join(end.split()) if end is not None else None
    begin = source.find(start)
    assert begin >= 0, f'missing Kotlin section: {start}'
    if end is None:
        return source[begin:]
    finish = source.find(end, begin + len(start))
    assert finish >= 0, f'missing Kotlin section boundary: {end}'
    return source[begin:finish]


def require(source, *statements):
    for statement in statements:
        assert ' '.join(statement.split()) in source, f'missing Kotlin contract: {statement}'


def require_order(source, *statements):
    position = 0
    for statement in statements:
        statement = ' '.join(statement.split())
        position = source.find(statement, position)
        assert position >= 0, f'missing or reordered Kotlin contract: {statement}'
        position += len(statement)


def validate_groupbar_contracts(profile_source, runtime_source):
    """Complement the compiled real Feature fixture with version-specific runtime contracts."""
    profile_code, runtime_code = map(kotlin_code, (profile_source, runtime_source))
    profile78 = section(profile_code, 'WX_8078(', 'WX_8080(')
    profile80 = section(profile_code, 'WX_8080(', 'companion object {')
    require(profile78, 'versionName = "8.0.78"', 'versionCode = 3180L',
            'nativeSourceOwner = "jo5.e"', 'rowOwner = "jo5.z"', 'probeOnly = false')
    require(profile80, 'versionName = "8.0.80"', 'versionCode = 3220L',
            'nativeSourceOwner = "cp5.e"', 'rowOwner = "cp5.a0"', 'probeOnly = false',
            'nativeLoadDescriptor = "Lcp5/e;->g(Lcp5/n0;):Lcp5/o0;"',
            'nativeMembershipDescriptor = "Lcp5/e;->l(Lcp5/a0;):Z"')
    require(profile_code, 'entries.firstOrNull { it.versionName == versionName && it.versionCode == versionCode }',
            'val source = type("ip5.l")', 'check(source.superclass == queryOwner)',
            'val adapter = type("ip5.v")', 'field(adapter, "M", source)',
            'field(rowOwner, "d", type("com.tencent.mm.storage.l4"))',
            'field(recyclerView, "w2", Integer.TYPE)', 'field(recyclerView, "a3", taskBarController)',
            'field(recyclerView, "c3", Boolean::class.javaPrimitiveType!!)',
            'field(recyclerView, "e3", Boolean::class.javaPrimitiveType!!)',
            'method(recyclerView, "x1")', 'method(recyclerView, "setSelectionWithOffset", Integer.TYPE)',
            'method(recyclerView, "m")', 'method(recyclerView, "p", Integer.TYPE, Integer.TYPE)')

    install = section(runtime_code, 'fun install(): Boolean {', 'private val reloadChanged')
    probe80 = section(install, 'if (profile == GroupBarHostProfile.WX_8080) {', 'if (profile.probeOnly) {')
    require_order(probe80, 'GroupBarHostProfile.probe8080(loader)', '.getOrElse { error ->',
                  'destroy()', 'return false')
    require(install, 'if (profile.probeOnly) {',
            'val nativeConversation = type(if (profile == GroupBarHostProfile.WX_8078) "com.tencent.mm.storage.k4" else "com.tencent.mm.storage.l4")',
            'val queryArgument = type(if (profile == GroupBarHostProfile.WX_8078) "jo5.m0" else "cp5.n0")')
    binding80 = section(install, 'check(load.returnType.name == "cp5.o0")', 'hooks += HookRegistry.get().hook(load,')
    require(binding80, 'homepageSourceTypes = emptyList()',
            'homepageAdapterSourceField = KavaReflector.findFieldRecursive(type("ip5.v"), "M")!!',
            'check(homepageAdapterSourceField?.type?.name == "ip5.l")')
    require(runtime_code, 'private fun isHomepageSource(value: Any): Boolean = sources.containsKey(value) || homepageSourceTypes.any { it.isInstance(value) }')
    require(install, 'if (!destroyed && enabled && ready && isHomepageSource(param.thisObject)) queryScope.set(filter)',
            'if (destroyed || !enabled || !ready || !isHomepageSource(param.thisObject)) return',
            'if (destroyed || snapshot == null) sql else synchronized(sqlCache)')
    attach = section(runtime_code, 'private fun attach(view: View)', 'private fun loadContacts()')
    require(attach, 'val homepageSource = if (profile == GroupBarHostProfile.WX_8080)',
            'sourceField.get(adapter)?.also { source ->',
            'check(sourceField.type.isInstance(source) && source.javaClass.name == "ip5.l")',
            'homepageSource?.let { sources[it] = true }',
            'Session(view, parent, adapter, reset, profile, homepageSource)')

    hooks80 = section(install, 'nativeListHook(recycler, "x1",', 'val touchLists =')
    require(hooks80, 'before = { it.beforeNativeOffset8080() }, after = { it.afterNativeOffset8080() }',
            'nativeListHook(recycler, "setSelectionWithOffset", Int::class.javaPrimitiveType!!, before = { it.beforeNativeSelection8080() })',
            'nativeListHook(recycler, "m", after = { it.headerState(true) })',
            'nativeListHook(recycler, "p", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, after = { it.headerState(false) })')
    fields = section(runtime_code, 'private val scrollField', 'private val reserveHeight')
    require(fields, 'profile == GroupBarHostProfile.WX_8080 -> "w2"',
            'profile == GroupBarHostProfile.WX_8080 -> "a3"',
            'profile == GroupBarHostProfile.WX_8080 -> "e3"',
            'KavaReflector.findFieldRecursive(view.javaClass, "c3")',
            'KavaReflector.findFieldRecursive(controllerField.type, "n")')
    before80 = section(runtime_code, 'fun beforeNativeOffset8080()', 'fun beforeNativeSelection8080()')
    require_order(before80, 'val baseline = scrollField.getInt(list) - appliedScrollInset',
                  'nativeScrollOffset = baseline', 'scrollField.setInt(list, baseline)',
                  'appliedScrollInset = 0', 'writeNativeControllerOffset(baseline)')
    selection80 = section(runtime_code, 'fun beforeNativeSelection8080()', 'fun afterNativeOffset8080()')
    require_order(selection80, 'nativeScrollOffset = scrollField.getInt(list)',
                  'nativeOffsetUpdating = false', 'applyNativeOffset(enabled && hasVisibleGroups)',
                  'nativeOffsetUpdating = true', 'offsetAppliedDuringUpdate = true')
    after80 = section(runtime_code, 'fun afterNativeOffset8080()', 'fun headerState(')
    require_order(after80, 'nativeScrollOffset = scrollField.getInt(list) - appliedScrollInset',
                  'applyNativeOffset(enabled && hasVisibleGroups)')

    refresh = section(runtime_code, 'private val refresh = Runnable {', 'private fun updateFilter()')
    require_order(refresh, 'enabled = prefs.getBoolean(GroupBarStore.ENABLE, false)',
                  'if (!enabled) {', 'ready = false', 'handoff++',
                  'sessions.values.toList().forEach { it.cancelPendingSwitchReset() }',
                  'if (changed) updateFilter()', 'sessions.values.toList().forEach { it.render() }')
    require(refresh, 'if (changed && (membershipChanged || enabled != wasEnabled) && (enabled || wasEnabled) && !(enabled && !wasEnabled)) reload()')
    update = section(runtime_code, 'private fun updateFilter()', 'private fun prepareHandoff()')
    require(update, 'filter = GroupBarFilter(if (enabled && ready)', 'synchronized(sqlCache) { sqlCache.clear() }')
    render = section(runtime_code, 'fun render() {', 'private fun titleOpaque()')
    require_order(render, 'val visible = enabled && hasVisibleGroups',
                  'if (!visible) bar.visibility = View.GONE', 'applyNativeOffset(visible)')
    visibility = section(runtime_code, 'fun syncHeaderVisibility()', 'private fun restoreAvoidance()')
    require(visibility, '!enabled || !hasVisibleGroups -> View.GONE')
    offset = section(runtime_code, 'private fun applyNativeOffset(active: Boolean)', 'private fun writeNativeControllerOffset(')
    require_order(offset, 'val reserve = if (active) reserveHeight + floatingInset else 0',
                  'scrollField.setInt(list, base + reserve)', 'appliedScrollInset = reserve',
                  'controllerOffset?.setInt(controller, base + reserve)')

    reload = section(runtime_code, 'fun reload(force: Boolean = false)', 'fun render() {')
    require(reload, 'if (disposed || (!force && (destroyed || (enabled && !ready)))) return',
            'if (!force && (userInteracting || nativeHeaderOpen())) { reloadDeferred = true; return }',
            'if (!disposed && viewRef.get()?.isAttachedToWindow == true) runCatching { reset.invoke(adapter) }')
    restore = section(runtime_code, 'private fun restoreAvoidance()', 'private fun resize(')
    require_order(restore, 'applyNativeOffset(false)', 'if (appliedScrollInset == 0) nativeScrollOffset = null')
    dispose = section(runtime_code, 'fun dispose()', 'private fun dp(')
    require(dispose, 'adapterUpdateHooks.asReversed().forEach { runCatching { HookRegistry.get().unhook(it) } }',
            'restoreAvoidance()', 'parent.removeView(bar)')
    destroy = section(runtime_code, '@Synchronized fun destroy()')
    require(destroy, 'if (destroyed) return')
    require_order(destroy, 'destroyed = true; enabled = false; filter = GroupBarFilter(null)',
                  'querySubscription?.unsubscribe()', 'HookRegistry.get().unhook(hook)',
                  'main.removeCallbacksAndMessages(null)', 'session.reload(force = true)',
                  'session.dispose()', 'sessions.clear(); sources.clear()')


validate_groupbar_contracts(profile, runtime)

# Reuse the same validator against regressions; each mutation must be rejected.
mutations = [
    ('8.0.80 probe-only regression', 'profile', 'probeOnly = false,\n    );', 'probeOnly = true,\n    );'),
    ('8.0.80 ABI probe removed', 'runtime', 'GroupBarHostProfile.probe8080(loader)', '"unchecked ABI"'),
    ('broad 8.0.80 source matching', 'runtime', 'homepageSourceTypes = emptyList()', 'homepageSourceTypes = listOf(type("ip5.l"))'),
    ('wrong adapter source field', 'runtime', 'homepageAdapterSourceField = KavaReflector.findFieldRecursive(type("ip5.v"), "M")!!', 'homepageAdapterSourceField = KavaReflector.findFieldRecursive(type("ip5.v"), "L")!!'),
    ('missing exact source identity', 'runtime', 'check(sourceField.type.isInstance(source) && source.javaClass.name == "ip5.l")', 'check(sourceField.type.isInstance(source))'),
    ('legacy offset hook on 8.0.80', 'runtime', 'nativeListHook(recycler, "x1",', 'nativeListHook(recycler, "y1",'),
    ('double-counted 8.0.80 baseline', 'runtime', 'val baseline = scrollField.getInt(list) - appliedScrollInset', 'val baseline = scrollField.getInt(list) + appliedScrollInset'),
    ('disabled render retains bar', 'runtime', 'if (!visible) bar.visibility = View.GONE', '// if (!visible) bar.visibility = View.GONE'),
    ('disabled visibility retains placeholder', 'runtime', '!enabled || !hasVisibleGroups -> View.GONE', '!enabled || !hasVisibleGroups -> View.INVISIBLE'),
    ('disabled offset retains reserve', 'runtime', 'val reserve = if (active) reserveHeight + floatingInset else 0', 'val reserve = if (active) reserveHeight + floatingInset else reserveHeight'),
    ('disabled native reload blocked', 'runtime', 'if (disposed || (!force && (destroyed || (enabled && !ready)))) return', 'if (disposed || destroyed || !enabled || !ready) return'),
    ('destroy retains active filter', 'runtime', 'destroyed = true; enabled = false; filter = GroupBarFilter(null)', 'destroyed = true'),
    ('destroy omits forced reload', 'runtime', 'session.reload(force = true)', 'session.reload()'),
    ('dispose precedes restore reload', 'runtime', 'release { session.reload(force = true) }; release { session.dispose() }', 'release { session.dispose() }; release { session.reload(force = true) }'),
    ('dispose omits offset restore', 'runtime', '                restoreAvoidance()', '                // restoreAvoidance()'),
]
for label, target, old, new in mutations:
    sources = {'profile': profile, 'runtime': runtime}
    assert sources[target].count(old) == 1, f'{label}: mutation anchor must be unique'
    sources[target] = sources[target].replace(old, new, 1)
    try:
        validate_groupbar_contracts(sources['profile'], sources['runtime'])
    except AssertionError:
        pass
    else:
        raise AssertionError(f'GroupBar source contract accepted mutation: {label}')
print(f'PASS GroupBar 8.0.78/8.0.80 contracts: dedicated source/offset path, disabled placeholder/offset removal, forced native reload before dispose; {len(mutations)} negative controls')
