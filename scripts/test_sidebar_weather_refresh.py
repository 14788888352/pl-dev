"""Keep homepage manual-refresh/SDK coverage and run the replacement panel-data suite.

The negative-one screen no longer mounts HomeWeather.card. Its saved-city, request
ownership, refresh/cache and cancellation contract belongs to test_panel_data.py.
The legacy HomeWeather variant below remains covered for existing callers.
"""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile

root = Path(__file__).resolve().parents[1]
tools = root.parent / '.toolchain'


def regression_environment():
    """Propagate one explicit, repository-local temp directory to child suites."""
    env = os.environ.copy()
    temporary = Path(env.get('HCHAT_TEST_TMP', tools / 'after628/lead'))
    temporary.mkdir(parents=True, exist_ok=True)
    for name in ('HCHAT_TEST_TMP', 'TEMP', 'TMP'):
        env[name] = str(temporary)
    env['PYTHONUTF8'] = '1'
    return env


def kotlin_toolchain():
    candidates = [os.environ.get('KOTLIN_LIB_DIR'), os.environ.get('PL_KOTLIN_LIBS'),
                  tools / 'folded-kotlin', Path('/tmp/pl-kotlin-libs')]
    libs = next((Path(p) for p in candidates if p and any(Path(p).glob('kotlin-compiler*.jar'))), None)
    if libs is None:
        raise RuntimeError('Set KOTLIN_LIB_DIR to the Kotlin compiler dependency directory')
    home = os.environ.get('JAVA_HOME')
    executable = 'java.exe' if os.name == 'nt' else 'java'
    java = os.environ.get('JAVA') or (str(Path(home) / 'bin' / executable) if home else None)
    java = java or shutil.which('java') or next((str(p) for p in tools.glob(f'jdk-*/bin/{executable}')), None)
    if java is None:
        raise RuntimeError('Set JAVA_HOME or JAVA to an existing JDK')
    return libs, java


def run_panel_data():
    run_production_suite('test_panel_data.py')


def run_production_suite(filename):
    subprocess.run([sys.executable, '-B', str(root / 'scripts' / filename)],
                   cwd=root, env=regression_environment(), check=True, timeout=240)


def main():
    run_home_weather()
    run_panel_data()
    print('PASS legacy sidebar entry redirects to executable production panel-data SDK/JVM suite', flush=True)


def run_home_weather():
    """Execute the verbatim production click gate and compile all of HomeWeather."""
    base = root / 'app/src/main/java/t/mma'
    path = base / 'hooks/items/homeextension/HomeWeather.kt'
    source = path.read_text(encoding='utf-8')
    start = source.index('        manualRefresh = manual@{')
    end = source.index('            val fine = context.checkSelfPermission', start)
    gate = source[start:end] + '            locationCalls++\n        }\n'
    assert 'locateOnRefresh: Boolean = true' in source
    assert 'HomeWeather.card(ctx, compactCard)' in (base / 'hooks/items/homeextension/HomeExtensionRuntime.kt').read_text(encoding='utf-8')
    # Retain the original protection against modifying homepage permission/location/cleanup.
    original = subprocess.check_output(['git', 'show', 'HEAD:app/src/main/java/t/mma/hooks/items/homeextension/HomeWeather.kt'], cwd=root, text=True, encoding='utf-8')
    marker = '            val fine = context.checkSelfPermission'
    assert source[source.index(marker):source.index('        panel.addOnAttachStateChangeListener')] == original[original.index(marker):original.index('        panel.addOnAttachStateChangeListener')]
    assert 'val cachePrefix = if (locateOnRefresh) "" else "sidebar:"' in source
    assert 'var key = cachePrefix + "$lat,$lon" + if (showWeek) ":week7" else ""' in source
    print('PASS retained HomeWeather variant: opt-in, unchanged homepage call/default/location path, isolated cache/request/listener key', flush=True)

    fixture = '''
class Panel { var isAttachedToWindow = true }
class TestCard(val locateOnRefresh: Boolean) {
 val panel = Panel(); val context = Any(); val key = "test"
 val inFlight = mutableSetOf<String>()
 var locating = false; var lat = "30.0"; var lon = "120.0"
 var manualRefresh: () -> Unit = {}; var fetches = 0; var locationCalls = 0
 fun fetch(force: Boolean = false) { check(force); fetches++ }
 init {
GATE
 }
}
fun main() {
 val sidebar = TestCard(false)
 sidebar.manualRefresh(); check(sidebar.fetches == 1 && sidebar.locationCalls == 0)
 for (pair in listOf("" to "120", "bad" to "120", "NaN" to "120", "91" to "120", "30" to "181", "30" to "Infinity")) {
  sidebar.lat = pair.first; sidebar.lon = pair.second
  sidebar.manualRefresh(); check(sidebar.fetches == 1 && sidebar.locationCalls == 0)
 }
 check(android.widget.Toast.messages == 6)
 sidebar.lat = "-90"; sidebar.lon = "180"; sidebar.manualRefresh(); check(sidebar.fetches == 2)
 sidebar.inFlight.add("test"); sidebar.manualRefresh(); check(sidebar.fetches == 2)
 sidebar.inFlight.clear(); sidebar.locating = true; sidebar.manualRefresh(); check(sidebar.fetches == 2)
 sidebar.locating = false; sidebar.panel.isAttachedToWindow = false; sidebar.manualRefresh(); check(sidebar.fetches == 2)
 check(sidebar.locationCalls == 0)
 val home = TestCard(true); home.manualRefresh(); check(home.locationCalls == 1 && home.fetches == 0)
 println("PASS production click gate: saved coordinates, invalid/missing/boundary inputs, busy/detach guards; sidebar never enters location, homepage still does")
}
'''.replace('GATE', gate)
    libs, java = kotlin_toolchain()
    std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    compiler = [java, '-Dfile.encoding=UTF-8', '-Xmx256m', '-cp', str(libs / '*'),
                'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect']
    environment = regression_environment()
    with tempfile.TemporaryDirectory(prefix='sidebar-weather-', dir=environment['HCHAT_TEST_TMP']) as directory:
        p = Path(directory)
        (p / 'Test.kt').write_text(fixture, encoding='utf-8')
        (p / 'Toast.kt').write_text('package android.widget\nclass Toast { fun show() { messages++ }; companion object { var messages = 0; const val LENGTH_SHORT=0; fun makeText(c:Any,s:String,d:Int)=Toast() } }', encoding='utf-8')
        subprocess.run(compiler + ['-classpath', str(std), '-d', str(p / 'test.jar'), str(p / 'Test.kt'), str(p / 'Toast.kt')], env=environment, check=True, timeout=60)
        subprocess.run([java, '-Dfile.encoding=UTF-8', '-cp', os.pathsep.join(map(str, (p / 'test.jar', std))), 'TestKt'], env=environment, check=True, timeout=15)
        (p / 'Storage.kt').write_text('package t.mma.preferences\nobject HchatStorage { fun preferences(c:android.content.Context,n:String):android.content.SharedPreferences=TODO() }', encoding='utf-8')
        (p / 'Settings.kt').write_text('package t.mma.hooks.items.homeextension\nobject HomeExtensionSettings { fun preferences(c:android.content.Context):android.content.SharedPreferences=TODO() }', encoding='utf-8')
        (p / 'Executor.kt').write_text('package t.mma.hooks.core\nobject IdleSerialExecutor { fun create(n:String):java.util.concurrent.Executor=TODO() }', encoding='utf-8')
        sdk_candidates = [os.environ.get('ANDROID_JAR'), tools / 'android-sdk/platforms/android-36/android.jar',
                          Path(os.environ.get('ANDROID_HOME', os.environ.get('ANDROID_SDK_ROOT', '/usr/lib/android-sdk'))) / 'platforms/android-36/android.jar']
        sdk = next((Path(s) for s in sdk_candidates if s and Path(s).is_file()), None)
        if sdk is None:
            raise RuntimeError('Set ANDROID_JAR to Android API 36 android.jar')
        subprocess.run(compiler + ['-classpath', os.pathsep.join(map(str, (std, sdk))), '-d', str(p / 'sdk.jar'), str(path), str(p / 'Storage.kt'), str(p / 'Settings.kt'), str(p / 'Executor.kt')], env=environment, check=True, timeout=75)
    print('PASS full production HomeWeather.kt Android SDK compile (project services stubbed); no Gradle/APK/device execution')


if __name__ == '__main__':
    main()
