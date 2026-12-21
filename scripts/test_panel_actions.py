"""Compile PanelActions against the SDK, then run it on controllable JVM fixtures.

Set KOTLIN_LIB_DIR, JAVA_HOME, ANDROID_JAR as in CI. Optional WECHAT_APK_8078
and WECHAT_APK_8080 plus AAPT2 verify native activity declarations offline.
No real activity, account, alarm or process is touched by the JVM test.
"""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
PANEL = ROOT / 'app/src/main/java/t/mma/hooks/items/homesidepanel/panel'
TOOLS = ROOT.parent / '.toolchain'
PAGES = {
    'ADD_FRIEND': 'com.tencent.mm.plugin.subapp.ui.pluginapp.AddMoreFriendsUI',
    'SCAN': 'com.tencent.mm.plugin.scanner.ui.BaseScanUI',
    'MOMENTS': 'com.tencent.mm.plugin.sns.ui.improve.ImproveSnsTimelineUI',
    'WALLET': 'com.tencent.mm.plugin.mall.ui.MallIndexUIv2',
    'CHANNELS': 'com.tencent.mm.plugin.finder.ui.FinderHomeAffinityUI',
    'WECHAT_SETTINGS': 'com.tencent.mm.plugin.setting.ui.setting_new.MainSettingsUI',
    'FAVORITES': 'com.tencent.mm.plugin.fav.ui.FavoriteIndexUI',
}

SERVICES = {
    'Api': '''package t.mma.hooks.api.core
object WeChatApis {
    fun runtime() = this
    fun config(): WeChatApis? = this
    var main = true
    fun packageName() = "com.tencent.mm"
    fun isMainProcess() = main
    fun tasks(): WeChatApis? = this
    var reject = false
    val queue = mutableListOf<Runnable>()
    fun runAsync(task: Runnable?) { check(!reject); queue.add(checkNotNull(task)) }
    fun runOnMain(task: Runnable?) { task?.run() }
}
''',
    'Settings': '''package t.mma.ui
object SettingsUI {
    var shown: android.content.Context? = null
    fun show(context: android.content.Context) { shown = context }
}
''',
    'Read': '''package t.mma.hooks.items.quickread
object QuickMarkReadRuntime {
    var prepared = 0
    var called = 0
    var fail = false
    fun requestPreparation() { prepared++ }
    fun markAllRead(context: android.content.Context?, showToast: Boolean): Int {
        check(context !is android.app.Activity && context != null && showToast)
        called++
        check(!fail)
        return -1 // UI feedback belongs to the real shared runtime, even when unavailable.
    }
}
''',
    'Exit': '''package t.mma.hooks.items.quickterminate
object QuickTerminateRuntime {
    var exits = 0
    fun terminateCurrentProcess() { exits++ }
}
''',
    'Log': '''package t.mma.utils
object HLog { fun e(message: String, error: Throwable) {} }
''',
}

ANDROID = {
    'Content': '''package android.content
open class Context
class ComponentName(val packageName: String, val page: String)
class Intent {
    var component: ComponentName? = null
    val extras = mutableMapOf<String, Boolean>()
    fun setClassName(pkg: String, page: String) = apply { component = ComponentName(pkg, page) }
    fun putExtra(key: String, value: Boolean) = apply { extras[key] = value }
}
''',
    'Activity': '''package android.app
import android.content.*
class Activity: Context() {
    var packageName = "com.tencent.mm"
    var isFinishing = false
    var isDestroyed = false
    val window = this
    val decorView = this
    val applicationContext = Context()
    var next: Runnable? = null
    fun postOnAnimation(task: Runnable) { next = task }
    var started: Intent? = null
    var fail = false
    fun startActivity(intent: Intent) { check(!fail); started = intent }
    val packageManager = this
    var launcher: Intent? = Intent().setClassName(packageName, "Launcher")
    fun getLaunchIntentForPackage(pkg: String) = launcher.also { check(pkg == packageName) }
    val alarms = AlarmManager()
    fun getSystemService(type: Class<AlarmManager>) = alarms
    var positive: ((Any, Int) -> Unit)? = null
}
class AlertDialog {
    class Builder(val activity: Activity) {
        fun setTitle(title: String) = this
        fun setMessage(message: String) = this
        fun setNegativeButton(label: String, listener: Any?) = apply { check(listener == null) }
        fun setPositiveButton(label: String, listener: (Any, Int) -> Unit) = apply { activity.positive = listener }
        fun show() {}
    }
}
class PendingIntent(val launch: Intent) {
    companion object {
        const val FLAG_ONE_SHOT = 1; const val FLAG_CANCEL_CURRENT = 2; const val FLAG_IMMUTABLE = 4
        fun getActivity(ctx: Context, id: Int, launch: Intent, flags: Int): PendingIntent {
            check(flags and 5 == 5)
            return PendingIntent(launch)
        }
    }
}
class AlarmManager {
    companion object { const val ELAPSED_REALTIME = 3 }
    var allowed = true
    var fail = false
    var scheduled: Intent? = null
    fun canScheduleExactAlarms() = allowed
    fun setExact(clock: Int, at: Long, pending: PendingIntent) {
        check(!fail && clock == ELAPSED_REALTIME && at > android.os.SystemClock.elapsedRealtime())
        scheduled = pending.launch
    }
}
''',
    'System': '''package android.os
object Build { object VERSION { const val SDK_INT = 36 } }
object SystemClock { fun elapsedRealtime() = 100L }
''',
    'Toast': '''package android.widget
object Toast {
    const val LENGTH_SHORT = 0
    var count = 0
    fun makeText(context: android.content.Context, text: String, length: Int) = this
    fun show() { count++ }
}
''',
}

TEST = '''package t.mma.hooks.items.homesidepanel.panel
import android.app.Activity
import android.content.Intent
import android.widget.Toast
import t.mma.hooks.api.core.WeChatApis as api
import t.mma.hooks.items.quickread.QuickMarkReadRuntime as read
import t.mma.hooks.items.quickterminate.QuickTerminateRuntime as exit
import t.mma.ui.SettingsUI
import t.mma.hooks.items.homesidepanel.panel.PanelActionKind.*

private fun click(kind: PanelActionKind, activity: Activity = Activity()): Activity {
    var closed = 0
    PanelActions.run(activity, kind) { closed++ }
    check(closed == 1 && activity.started == null && activity.positive == null)
    checkNotNull(activity.next).run()
    return activity
}

fun main() {
    check(PanelActionKind.entries.size == 11)
    for ((kind, name) in mapOf(PAGES)) {
        val intent = checkNotNull(click(kind).started)
        check(intent.component?.packageName == "com.tencent.mm" && intent.component?.page == name)
        check(intent.extras == if (kind == WALLET) mapOf("key_not_goto_launcher_ui_when_back" to true) else emptyMap())
    }
    check(click(WEKIT_SETTINGS) === SettingsUI.shown)
    val stale = Activity()
    PanelActions.run(stale, SCAN) { stale.isDestroyed = true }
    stale.next?.run(); check(stale.started == null)
    PanelActions.run(Activity().apply { packageName = "other" }, FORCE_STOP_WECHAT) { error("foreign activity") }
    click(SCAN, Activity().apply { fail = true }); check(Toast.count == 1)

    api.reject = true; click(MARK_ALL_READ); check(Toast.count == 2)
    api.reject = false; click(MARK_ALL_READ); click(MARK_ALL_READ)
    check(api.queue.size == 1 && read.called == 0 && read.prepared > 0)
    read.fail = true; api.queue.removeAt(0).run(); check(Toast.count == 3)
    read.fail = false; click(MARK_ALL_READ); api.queue.removeAt(0).run()
    check(read.called == 2 && Toast.count == 3)

    fun Activity.confirm() = checkNotNull(positive).invoke(this, 1)
    for (action in listOf(RESTART_WECHAT, FORCE_STOP_WECHAT)) {
        val dialog = click(action)
        check(dialog.positive != null && dialog.alarms.scheduled == null && exit.exits == 0)
        dialog.isFinishing = true; dialog.confirm()
        api.main = false; click(action).confirm(); api.main = true
        check(exit.exits == 0)
    }
    for (blocked in listOf(Activity().apply { launcher = null },
            Activity().apply { launcher = Intent().setClassName("other", "Bad") },
            Activity().apply { alarms.allowed = false }, Activity().apply { alarms.fail = true })) {
        click(RESTART_WECHAT, blocked).confirm()
        check(exit.exits == 0 && blocked.alarms.scheduled == null)
    }
    val stop = click(FORCE_STOP_WECHAT); stop.confirm()
    check(exit.exits == 1 && stop.alarms.scheduled == null)
    val restart = click(RESTART_WECHAT); restart.confirm()
    check(exit.exits == 2 && restart.alarms.scheduled === restart.launcher)
    println("PASS 11 panel actions: routing, next frame, read queue, confirmation and restart failures")
}
'''.replace('mapOf(PAGES)', 'mapOf(' + ', '.join(f'{k} to "{v}"' for k, v in PAGES.items()) + ')')


def verify_manifest(env, version, code):
    apk = os.environ.get(env)
    if not apk:
        return
    aapt = os.environ.get('AAPT2') or shutil.which('aapt2') or 'aapt2'
    tree = subprocess.run([aapt, 'dump', 'xmltree', apk, '--file', 'AndroidManifest.xml'],
                          capture_output=True, check=True, timeout=60).stdout.decode('utf-8', 'replace')
    assert re.search(r':versionCode\(.*?\)=' + str(code) + r'\b', tree)
    assert re.search(r':versionName\(.*?\)="' + re.escape(version) + '"', tree)
    activities = re.findall(r'E: activity \(.*?\n(.*?)(?=\n\s*E: |\Z)', tree, re.S)
    for page in PAGES.values():
        assert any(f'="{page}"' in block for block in activities), page
    print(f'PASS WeChat {version}/{code} seven declared activities')


def main():
    java = os.environ.get('JAVA') or (str(Path(os.environ['JAVA_HOME']) / 'bin/java')
                                      if os.environ.get('JAVA_HOME') else 'java')
    libs = Path(os.environ.get('KOTLIN_LIB_DIR', TOOLS / 'folded-kotlin'))
    std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    sdk = Path(os.environ.get('ANDROID_JAR', TOOLS / 'android-sdk/platforms/android-36/android.jar'))
    compiler = [java, '-Xmx512m', '-cp', str(libs / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                '-no-stdlib', '-no-reflect', '-jvm-target', '17']
    layout = (PANEL / 'PanelLayout.kt').read_text(encoding='utf-8')
    enum = re.search(r'internal enum class PanelActionKind\b.*?\n}', layout, re.S).group()
    fixtures = dict(SERVICES, Kind='package t.mma.hooks.items.homesidepanel.panel\n' + enum)
    with tempfile.TemporaryDirectory(prefix='panel-actions-', dir=os.environ.get('HCHAT_TEST_TMP')) as tmp:
        work = Path(tmp)
        for target in ('sdk', 'jvm'):
            cp = [std]
            if target == 'sdk':
                cp.append(sdk)
            else:
                fixtures.update(ANDROID, Test=TEST)
            files = [PANEL / 'PanelActions.kt']
            for name, source in fixtures.items():
                path = work / (name + '.kt')
                path.write_text(source, encoding='utf-8')
                files.append(path)
            subprocess.run([*compiler, '-classpath', os.pathsep.join(map(str, cp)), '-d', str(work / target),
                            *map(str, files)], check=True, timeout=150)
        subprocess.run([java, '-cp', os.pathsep.join(map(str, [work / 'jvm', std])),
                        't.mma.hooks.items.homesidepanel.panel.TestKt'], check=True, timeout=30)
    print('PASS PanelActions Android SDK and JVM K2 compilation')
    verify_manifest('WECHAT_APK_8078', '8.0.78', 3180)
    verify_manifest('WECHAT_APK_8080', '8.0.80', 3220)


if __name__ == '__main__':
    main()
