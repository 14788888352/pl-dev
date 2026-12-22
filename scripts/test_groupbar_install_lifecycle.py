#!/usr/bin/env python3
"""Run the real GroupBarFeature lifecycle and check 1970 host/UI teardown contracts."""
from pathlib import Path
import os
import re
import subprocess
import tempfile

from check_folded_header_sdk import compile_kotlin, write_stubs

ROOT = Path(__file__).resolve().parents[1]
GROUP = ROOT / 'app/src/main/java/t/mma/hooks/items/groupbar'
STUBS = {
    'Core.kt': '''package t.mma.hooks.core
open class BaseFeature {
    private val releases = mutableListOf<() -> Unit>()
    open fun featureId() = ""
    open fun name() = ""
    open fun onFeatureInit(context: FeatureContext) {}
    open fun onFeatureInstall(context: FeatureContext) {}
    fun registerSettingsProvider(provider: Any) {}
    fun trackResource(callback: () -> Unit) { releases += callback }
    fun destroy() { releases.asReversed().forEach { it() }; releases.clear() }
}
class FeatureContext
object DexInstallScheduler {
    enum class Stage { WARMUP, BRIDGE }
    class Installation {
        var closed = false
        var job: (() -> Boolean)? = null
        fun schedule(f: () -> Boolean) { check(!closed); job = f }
        fun close() { closed = true; job = null }
    }
    val tickets = mutableListOf<Installation>()
    fun installation(id: String, name: String, stage: Stage, priority: Int): Installation {
        check(stage == Stage.BRIDGE && priority == -100)
        return Installation().also { tickets += it }
    }
}
''',
    'UI.kt': '''package t.mma.ui
interface FeatureSettingsProvider { companion object { const val CATEGORY_ENHANCE = "" } }
open class SimpleFeatureSettingsProvider(a: String, b: String, c: String, d: String, e: Boolean)
''',
    'Runtime.kt': '''package t.mma.hooks.items.groupbar
import java.util.concurrent.CountDownLatch
object GroupBarStore { const val ID = "groupbar" }
class GroupBarRuntime(context: t.mma.hooks.core.FeatureContext) {
    @Volatile var destroyed = false
    init { all += this }
    fun install(): Boolean {
        check(!destroyed)
        entered?.countDown()
        release?.await()
        check(!destroyed) { "destroy ran inside install" }
        return succeed
    }
    fun destroy() { destroyed = true }
    companion object {
        val all = mutableListOf<GroupBarRuntime>()
        var succeed = false
        var entered: CountDownLatch? = null
        var release: CountDownLatch? = null
    }
}
''',
    'Test.kt': '''package t.mma.hooks.items.groupbar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import t.mma.hooks.core.*

fun main() {
    val feature = GroupBarFeature()
    val context = FeatureContext()
    feature.onFeatureInstall(context)
    val old = DexInstallScheduler.tickets.single()
    val stale = old.job!!
    feature.destroy()
    check(old.closed && old.job == null && GroupBarRuntime.all.single().destroyed)
    check(stale() && GroupBarRuntime.all.size == 1)

    GroupBarRuntime.succeed = true
    feature.onFeatureInstall(context)
    val next = GroupBarRuntime.all.last()
    check(DexInstallScheduler.tickets.last().job == null)
    check(stale() && !next.destroyed && GroupBarRuntime.all.size == 2)
    feature.destroy()
    check(next.destroyed)

    GroupBarRuntime.succeed = false
    feature.onFeatureInstall(context)
    val job = DexInstallScheduler.tickets.last().job!!
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    GroupBarRuntime.entered = entered
    GroupBarRuntime.release = release
    val retry = FutureTask { job() }
    Thread(retry).start()
    check(entered.await(3, SECONDS))
    val close = FutureTask { feature.destroy() }
    val closer = Thread(close)
    closer.start()
    try {
        val until = System.nanoTime() + SECONDS.toNanos(3)
        while (closer.state != Thread.State.BLOCKED && !close.isDone && System.nanoTime() < until) {
            Thread.yield()
        }
        check(closer.state == Thread.State.BLOCKED && !GroupBarRuntime.all.last().destroyed)
    } finally { release.countDown() }
    check(!retry.get(3, SECONDS))
    close.get(3, SECONDS)
    check(GroupBarRuntime.all.all { it.destroyed } && DexInstallScheduler.tickets.all { it.closed })
    println("PASS actual group bar feature: retry cancellation, stale callback inert after reinstall, install/destroy serialization")
}
''',
}


def run_lifecycle():
    with tempfile.TemporaryDirectory(prefix='hchat-groupbar-', dir=os.getenv('HCHAT_TEST_TMP')) as td:
        temp = Path(td)
        files = [GROUP / 'GroupBarFeature.kt', *write_stubs(temp, STUBS)]
        java, stdlib, classes = compile_kotlin(temp, files)
        subprocess.run([java, '-cp', os.pathsep.join(map(str, [classes, stdlib])),
                        't.mma.hooks.items.groupbar.TestKt'], check=True, timeout=15)


def kotlin_code(source):
    """Ignore comments so commented-out production statements cannot satisfy a contract."""
    tokens = re.compile(
        r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|'
        r"'(?:\\.|[^'\\])*'|(?P<comment>//[^\n]*|/\*[\s\S]*?\*/)"
    )
    return ' '.join(tokens.sub(lambda m: '' if m.group('comment') else m.group(), source).split())


def section(source, start, end=None):
    begin = source.find(start)
    assert begin >= 0, f'missing Kotlin section: {start}'
    if end is None:
        return source[begin:]
    finish = source.find(end, begin + len(start))
    assert finish >= 0, f'missing Kotlin section boundary: {end}'
    return source[begin:finish]


def require_order(source, *statements):
    position = 0
    for statement in statements:
        position = source.find(statement, position)
        assert position >= 0, f'missing or reordered Kotlin contract: {statement}'
        position += len(statement)


def validate_groupbar_contracts(profile, runtime, tabs, session):
    """Check the Android/Compose glue outside the JVM filter and Feature fixtures."""
    profile, runtime, tabs, session = map(kotlin_code, (profile, runtime, tabs, session))
    require_order(profile, 'when (info.versionName to code)', '"8.0.78" to 3180L -> false',
                  '"8.0.80" to 3220L -> true', 'else -> error(')
    require_order(profile, 'val listAdapter = type(if (modern) "cp5.a1" else "jo5.y0")',
                  'val recyclerAdapter = type(if (modern) "ip5.v" else "po5.u")',
                  'val recyclerSource = type(if (modern) "ip5.l" else "po5.l")',
                  'val recyclerRow = type(if (modern) "cp5.a0" else "jo5.z")',
                  'typed(recyclerRow, "d", storage)', 'typed(recyclerAdapter, "M", recyclerSource)',
                  'method(recyclerSource, "g", type(if (modern) "cp5.n0" else "jo5.m0"))',
                  'check(queryPage.returnType.name == if (modern) "cp5.o0" else "jo5.n0")',
                  'check(apply.returnType == if (modern) java.lang.Boolean.TYPE else Void.TYPE)')
    require_order(runtime, 'private val running get() = enabled && ready && !destroyed',
                  'private val showing get() = enabled && !destroyed',
                  'if (Looper.myLooper() == Looper.getMainLooper()) refresh.run() else main.post(refresh)')
    install = section(runtime, 'fun install(): Boolean', 'private fun installPagerHooks()')
    require_order(install, 'val version = runCatching {', 'GroupBarHostProfile(app, context.hostClassLoader())',
                  'profile ready 微信=$version list=${host.listAdapter.name} recycler=${host.recyclerAdapter.name} source=${host.recyclerSource.name}',
                  'filter.install()',
                  'hooks.after(host.resume)', 'guarded { attach(source, owner) }',
                  'hooks.before(host.destroy)', 'it.owner?.get() === owner',
                  'installPagerHooks()', 'prefs.registerOnSharedPreferenceChangeListener(listener)',
                  'ConversationGrouping.bind(this)', 'catch (error: Throwable)', '安装失败 微信=$version', 'destroy()', 'false')
    pager = section(runtime, 'private fun installPagerHooks()', 'private fun applyPreferences()')
    require_order(pager, 'hooks.before(host.intercept)', 'session.shouldDeferInterception(',
                  'hooks.before(host.dispatch)', 'session.beforeDispatch(', 'hooks.after(host.dispatch)',
                  'session.afterDispatch(event)', 'val cancel = MotionEvent.obtain(event)', 'try {',
                  'cancel.action = MotionEvent.ACTION_CANCEL', '(thisObject as ViewGroup).dispatchTouchEvent(cancel)',
                  'finally {', 'cancel.recycle()', 'if (consumed) result = true')
    for method in ('beforeDispatch', 'shouldDeferInterception', 'afterDispatch'):
        require_order(section(session, f'fun {method}(', '}'), 'if (cancellingHost) return false')
    require_order(section(session, 'private fun beginTransition(', 'private fun handleOwnedEvent('),
                  'gesture.claimGroup()', 'cancellingHost = true', 'try {', 'cancelHost?.invoke()',
                  'finally {', 'cancellingHost = false', 'pager.requestDisallowInterceptTouchEvent(true)')
    preferences = section(runtime, 'private fun applyPreferences()', 'private fun refreshUnread()')
    require_order(preferences, 'GroupBarOptions.read(prefs)', 'enabled = options.enabled', 'if (!enabled)',
                  'if (wasEnabled) stop()', 'pinned = options.pinned', 'swipe = options.swipe',
                  'remember = options.remember', 'tabs.usesFloatingTabs = options.floating',
                  'tabs.showUnreadState.value = options.unread', 'tabs.countOfficialUnread = options.official',
                  'startBootstrap()', 'prepareHandoff()', 'home.session?.cancelImmediately()', 'home.tabHost.setPinned(pinned)',
                  'if (!remember) home.session?.forgetScrollPositions()', 'filter.selectTab(selected)',
                  'ready = false', 'val token = ++handoff', 'ConversationGroupRuntime.afterDisabledRestore(app)',
                  'if (destroyed || !enabled || token != handoff) return@post', 'if (!success)',
                  'putBoolean(GroupBarStore.ENABLE, false)', 'return@post', 'ready = true',
                  'filter.setBindingEnabled(true)', 'filter.attach(home.source)', 'startBootstrap()')
    require_order(section(runtime, 'private fun startBootstrap()', 'private fun attach(source:'),
                  'bootstrapHomepage.run()', 'if (!showing) return', '++attempts < 28', 'if (attempts <= 4) 16L else 250L')
    attach = section(runtime, 'private fun attach(source:', 'private inner class Home(')
    require_order(attach, 'if (!showing || !source.isAttachedToWindow', 'val adapter = host.adapter(source) ?: return',
                  'previous?.source === source', 'previous?.close()', 'sessions[pager] = home',
                  'home.install()',
                  '首页横栏已挂载 source=${source.javaClass.name} adapter=${adapter.javaClass.name}',
                  'catch (error: Throwable)', 'home.close()')
    home = section(runtime, 'private inner class Home(', 'private fun stop()')
    require_order(home, 'if (running) filter.attach(source)', 'lifecycle.install(compose)', 'tabHost.install()',
                  'enabled = { running && !closed }',
                  'filter.preparePagingGroup(source, id, completed)', 'filter.cancelPreparation(source)',
                  'selected = filter.commitPagingGroup(source, it)', 'filter.releasePagingFilter(source)',
                  'onTabSelected = select@', 'if (!running) return@select', 'filter.selectTab(id)',
                  'fun close()', 'if (closed) return', 'sessions.remove(pager)',
                  'source.removeOnAttachStateChangeListener(this)', 'session?.dispose()',
                  'filter.detach(source)', 'tabHost.dispose()', 'compose.disposeComposition()',
                  'lifecycle.clear(compose)', 'lifecycle.destroy()')
    stop = section(runtime, 'private fun stop()', 'fun destroy()')
    require_order(stop, 'handoff++', 'ready = false', 'main.removeCallbacks(bootstrapHomepage)',
                  'changes?.unsubscribe()', 'contactChanges?.unsubscribe()', 'filter.setBindingEnabled(false)',
                  'home.session?.cancelImmediately()', 'filter.reset()', 'selected = ALL_TAB_ID',
                  'sessions.values.toList().forEach { it.close() }')
    require_order(section(runtime, 'fun destroy()'), 'if (destroyed) return', 'destroyed = true',
                  'ConversationGrouping.unbind(this)', 'prefs.unregisterOnSharedPreferenceChangeListener(listener)',
                  'main.removeCallbacks(refresh)', 'filter.close()', 'hooks.close()',
                  'if (Looper.myLooper() == Looper.getMainLooper()) stop() else main.post { stop() }')
    assert 'addHeaderView(' not in tabs and 'setPadding(' not in tabs
    require_order(tabs, 'fun dispose()', 'reserve(0)', 'removeView(this)',
                  'removeOnPreDrawListener(this)', 'viewport.margin(params.topMargin, pixels)',
                  'params.topMargin = margin', 'conversationView.layoutParams = params',
                  'if (reserve(height)) return false', 'if (recentPageVisible(recent, actionBar))',
                  'val actionBarBottom = actionBarLocation[1] + actionBar.height',
                  'viewport.top(actionBarBottom, firstTop, pinned)', 'y = (top - parentLocation[1]')
    require_order(section(session, 'fun dispose()'), 'if (disposed) return', 'disposed = true',
                  'scrollPositions.clear()', 'sourceView.removeOnLayoutChangeListener(layoutListener)',
                  'pager.removeOnLayoutChangeListener(layoutListener)',
                  'sourceView.removeOnAttachStateChangeListener(attachListener)',
                  'lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)', 'cancelPreparation()',
                  'abortImmediately()')


def check_contracts():
    files = dict(profile='GroupBarHostProfile', runtime='GroupBarRuntime',
                 tabs='ConversationGroupTabsHost', session='ConversationGroupSwipeSession')
    sources = {key: (GROUP / f'{name}.kt').read_text(encoding='utf-8') for key, name in files.items()}
    validate_groupbar_contracts(**sources)
    mutations = [
        ('profile', '"8.0.78" to 3180L', '"8.0.78" to 3220L'),
        ('profile', '"8.0.80" to 3220L -> true', '"8.0.80" to 3220L -> false'),
        ('profile', 'typed(recyclerAdapter, "M", recyclerSource)', 'typed(recyclerAdapter, "L", recyclerSource)'),
        ('profile', 'if (modern) "cp5.n0" else "jo5.m0"', '"jo5.m0"'),
        ('profile', 'if (modern) java.lang.Boolean.TYPE else Void.TYPE', 'Void.TYPE'),
        ('runtime', 'enabled && ready && !destroyed', 'enabled && !destroyed'),
        ('runtime', 'it.owner?.get() === owner', 'true'),
        ('runtime', '(thisObject as ViewGroup).dispatchTouchEvent(cancel)', 'Unit'),
        ('runtime', 'cancel.recycle()', 'Unit'),
        ('session', 'cancellingHost = true', 'cancellingHost = false'),
        ('session', 'cancelHost?.invoke()', 'Unit'),
        ('runtime', 'if (wasEnabled) stop()', ''),
        ('runtime', ' || token != handoff', ''),
        ('runtime', 'previous?.close()', '// previous?.close()'),
        ('runtime', 'filter.releasePagingFilter(source)', 'Unit'),
        ('runtime', 'filter.setBindingEnabled(false)', 'filter.setBindingEnabled(true)'),
        ('runtime', 'filter.reset()', 'Unit'),
        ('runtime', 'filter.detach(source)', 'Unit'),
        ('runtime', 'contactChanges?.unsubscribe()', 'Unit'),
        ('runtime', 'hooks.close()', '// hooks.close()'),
        ('runtime', 'lifecycle.destroy()', 'Unit'),
        ('runtime', 'refresh.run() else main.post(refresh)', 'main.post(refresh) else main.post(refresh)'),
        ('runtime', 'bootstrapHomepage.run()', 'main.post(bootstrapHomepage)'),
        ('runtime', 'if (!showing || !source.isAttachedToWindow', 'if (!running || !source.isAttachedToWindow'),
        ('runtime', 'if (!running) return@select', 'Unit'),
        ('tabs', 'reserve(0)', 'Unit'),
        ('tabs', 'if (reserve(height)) return false', 'reserve(height)'),
        ('tabs', 'params.topMargin = margin', 'params.topMargin += margin'),
        ('tabs', 'viewport.top(actionBarBottom, firstTop, pinned)', 'firstTop'),
        ('session', 'pager.removeOnLayoutChangeListener(layoutListener)', 'Unit'),
    ]
    for target, old, new in mutations:
        assert sources[target].count(old) == 1, f'{target}: ambiguous mutation anchor: {old}'
        changed = dict(sources)
        changed[target] = changed[target].replace(old, new, 1)
        try:
            validate_groupbar_contracts(**changed)
        except AssertionError:
            continue
        raise AssertionError(f'GroupBar source contract accepted mutation: {target}: {old}')
    print(f'PASS 1970 8.0.78/8.0.80 profile, handoff, paging, restore before detach, viewport and listener teardown; {len(mutations)} negative controls')


if __name__ == '__main__':
    check_contracts()
    run_lifecycle()
