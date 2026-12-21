"""Offline K2 + Compose compile of the production group bar against Android 36.

Use JAVA_HOME, KOTLIN_LIB_DIR, ANDROID_JAR, COROUTINES_JAR and the MONET_TEST_DEPS
prepared by prepare_monet_regression_deps.py. No Gradle or host process is used.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT.parent / '.toolchain'
MAIN = ROOT / 'app/src/main/java/t/mma'
MODERN = ROOT / 'app/src/modern/java/de/robv/android/xposed'

# Java files supply production symbols to K2; this is not a javac or APK build.
SOURCES = [
    *sorted((MAIN / 'hooks/items/groupbar').glob('*.kt')),
    MAIN / 'hooks/api/conversation/ConversationListViewBridge.kt',
    MAIN / 'hooks/api/conversation/WeChatConversationChangeApi.java',
    MAIN / 'hooks/api/core/WeChatApis.java',
    MAIN / 'hooks/api/model/DatabaseChange.kt',
    MAIN / 'hooks/api/runtime/WeChatDatabaseApi.java',
    MAIN / 'hooks/api/runtime/WeChatDatabaseListenerApi.java',
    MAIN / 'hooks/api/ui/WeChatCurrentActivityApi.java',
    MAIN / 'hooks/core/DexInstallScheduler.kt',
    MAIN / 'hooks/core/HookRegistry.kt',
    MAIN / 'hooks/items/homeextension/HomeExtensionSurface.kt',
    MAIN / 'hooks/items/messageblock/MessageBlockSettings.kt',
    MAIN / 'hooks/items/monetengine/MonetSurfaces.kt',
    MAIN / 'ui/FeatureSettingsProvider.kt',
    MAIN / 'ui/SimpleFeatureSettingsProvider.kt',
    MAIN / 'ui/miuix/GroupBarDialogs.kt',
    MAIN / 'ui/miuix/ViewBackdrop.kt',
    MAIN / 'utils/HLog.java',
    MAIN / 'utils/KavaReflector.kt',
    MODERN / 'XC_MethodHook.java',
    MODERN / 'XposedBridge.java',
]

# Only surrounding project services are substituted, never Android or Compose APIs.
STUBS = {
    'Feature.kt': '''package t.mma.hooks.core
import t.mma.ui.FeatureSettingsProvider
abstract class BaseFeature {
    abstract fun featureId(): String
    open fun name() = featureId()
    protected open fun onFeatureInit(context: FeatureContext) {}
    protected abstract fun onFeatureInstall(context: FeatureContext)
    protected fun registerSettingsProvider(provider: FeatureSettingsProvider?) {}
    protected fun trackResource(release: () -> Unit) {}
}
class FeatureContext {
    fun hostContext(): android.content.Context = TODO()
    fun hostClassLoader(): ClassLoader = TODO()
}
''',
    'Storage.kt': '''package t.mma.preferences
object HchatStorage {
    fun preferences(context: android.content.Context, name: String): android.content.SharedPreferences = TODO()
}
''',
    'Group.kt': '''package t.mma.hooks.items.conversationgroup
object ConversationGroupRuntime {
    fun afterDisabledRestore(context: android.content.Context, complete: (Boolean) -> Unit) {}
    fun isVirtualTalker(value: String?): Boolean = TODO()
}
''',
    'Theme.kt': '''package t.mma.ui.miuix
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
class EmbeddedComposeOwner : LifecycleOwner {
    override val lifecycle: Lifecycle get() = TODO()
    fun install(view: View) {}
    fun installComposition(view: ComposeView) {}
    fun attach() {}
    fun clear(view: View) {}
    fun destroy() {}
}
@Composable
internal fun HchatMiuixTheme(context: android.content.Context, content: @Composable () -> Unit) = content()
''',
}


def jar(folder, name):
    matches = sorted(folder.glob(f'{name}-[0-9]*.jar'))
    if len(matches) != 1:
        raise RuntimeError(f'Expected one {name} jar in {folder}, found {len(matches)}')
    return matches[0]


def main():
    home = os.environ.get('JAVA_HOME')
    java = os.environ.get('JAVA') or (str(Path(home) / 'bin/java') if home else shutil.which('java'))
    if not java:
        raise RuntimeError('Set JAVA_HOME to the test JDK')
    libs = Path(os.environ.get('KOTLIN_LIB_DIR') or os.environ.get('PL_KOTLIN_LIBS') or TOOLS / 'folded-kotlin')
    deps = Path(os.environ.get('MONET_TEST_DEPS', '/tmp/hchat-monet-regression'))
    sdk = Path(os.environ.get('ANDROID_JAR', TOOLS / 'android-sdk/platforms/android-36/android.jar'))
    with ZipFile(sdk) as archive:
        archive.getinfo('android/os/Build$VERSION_CODES_FULL.class')  # Android API 36
    plugin = jar(deps, 'kotlin-compose-compiler-plugin-embeddable')
    coroutines = os.environ.get('COROUTINES_JAR') or jar(libs, 'kotlinx-coroutines-core-jvm')
    classpath = [sdk, jar(libs, 'kotlin-stdlib'), coroutines]
    classpath.extend(jar(deps, name) for name in (
        'kavaref-core', 'kavaref-extension', 'annotation-jvm', 'collection-jvm', 'lifecycle-common-jvm',
        'core', 'core-ktx', 'runtime-annotation-android',
        'runtime-android', 'ui-android', 'ui-unit-android', 'ui-util-android', 'ui-text-android',
        'ui-graphics-android', 'ui-geometry-android', 'animation-core-android', 'animation-android',
        'foundation-android', 'foundation-layout-android', 'material3-android',
    ))
    with tempfile.TemporaryDirectory(prefix='groupbar-sdk-', dir=os.environ.get('HCHAT_TEST_TMP')) as temp:
        work = Path(temp)
        for name, source in STUBS.items():
            (work / name).write_text(source, encoding='utf-8')
        for module in ('blur', 'shader'):
            path = ROOT / 'app/libs' / f'miuix-{module}-android-0.9.2-patched.aar'
            target = work / path.with_suffix('.jar').name
            with ZipFile(path) as archive:
                target.write_bytes(archive.read('classes.jar'))
            classpath.append(target)
        output = work / 'classes'
        command = [
            java, '-Xmx768m', '-cp', str(libs / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
            '-no-stdlib', '-no-reflect', '-jvm-target', '17', f'-Xplugin={plugin}',
            '-classpath', os.pathsep.join(map(str, classpath)), '-d', str(output),
            *map(str, SOURCES), *map(str, sorted(work.glob('*.kt'))),
        ]
        result = subprocess.run(command, timeout=180)
        if result.returncode:
            raise SystemExit(result.returncode)
        for name in ('GroupBarFeature', 'GroupBarRuntime', 'ConversationGroupTabs', 'GroupBarFilter'):
            if not (output / 't/mma/hooks/items/groupbar' / f'{name}.class').is_file():
                raise RuntimeError(f'Missing production class: {name}')
    print('PASS production group bar store, feature and runtime Android SDK compile (API 36 + Compose)')


if __name__ == '__main__':
    main()
