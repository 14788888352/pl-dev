"""Compile the complete home panel in one offline Android 36 / K2 Compose module.

Use the same JAVA_HOME, KOTLIN_LIB_DIR, ANDROID_JAR, COROUTINES_JAR and
MONET_TEST_DEPS as check_group_bar_sdk, plus OKHTTP_JAR and OKIO_JAR as in
test_panel_data. Miuix and both NavigationEvent jars come from the prepared
dependency directory or the local AAR cache. No Gradle, javac or device run.
"""
import os
from pathlib import Path
import re
import subprocess
import tempfile
from zipfile import ZipFile

from check_group_bar_sdk import jar
from test_home_side_panel_sdk import MAIN, PANEL, ROOT, STUBS, TOOLS, toolchain
from test_panel_data import CACHE, SDK_STUBS, dependency


UI = MAIN / 'ui/miuix'
HOST = (
    'HomeSidePanelFeature', 'HomeSidePanelRuntime', 'HomeSidePanelDrawer', 'HomeSidePanelHost',
    'HomeSidePanelSettings', 'HomeSidePanelHostProfile', 'HomeSidePanelPageLauncher', 'HomeSidePanelContentSession',
    'SidePanelEdgeGesture', 'SidePanelLunar', 'AvatarHeaderEffect', 'GradientOrbitStroke',
    'AvatarEffectOptions', 'HomeAvatarPreferences', 'HomeAvatarHeaderGeometry',
)


def sources():
    # Java sources supply actual method signatures to K2, including host event callbacks.
    return [
        *(PANEL / f'{name}.kt' for name in HOST),
        *sorted((PANEL / 'panel').rglob('*.kt')),
        UI / 'SidePanelSettingsEditor.kt', UI / 'HomeSidePanelMiuixPage.kt',
        *(MAIN / name for name in (
            'hooks/core/FeatureResourceScope.kt', 'hooks/core/HookRegistry.kt', 'utils/KavaReflector.kt',
            'ui/FeatureSettingsProvider.kt', 'ui/SimpleFeatureSettingsProvider.kt',
            'hooks/api/core/WeChatApis.java', 'hooks/api/contact/WeChatAccountApi.java',
            'hooks/api/contact/WeChatContactApi.java', 'hooks/api/model/WeChatContact.kt',
            'hooks/api/runtime/WeChatConfigApi.kt', 'hooks/api/runtime/WeChatTaskApi.kt',
            'hooks/api/ui/WeChatCurrentActivityApi.java', 'hooks/api/ui/WeChatLifecycleApi.java',
            'hooks/api/ui/WeChatChatPageApi.java', 'utils/HLog.java',
        )),
        ROOT / 'app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java',
    ]


def shared_ui():
    # Keep overloads, parameter names, defaults and Composable lambdas in sync with settings.
    text = '''package t.mma.ui.miuix
import android.content.Context
import android.content.SharedPreferences
import android.view.View
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.Backdrop

class EmbeddedComposeOwner : LifecycleOwner, NavigationEventDispatcherOwner {
    override val lifecycle: Lifecycle get() = TODO()
    override val navigationEventDispatcher: NavigationEventDispatcher get() = TODO()
    fun install(view: View) {}
    fun installComposition(view: ComposeView) {}
    fun attach() {}
    fun clear(view: View) {}
    fun destroy() {}
}
@Composable internal fun HchatMiuixTheme(context: Context, content: @Composable () -> Unit) {}
@Composable fun InsetDivider(start: Dp = 16.dp) {}
suspend fun loadAvatarBitmap(wxId: String, primary: String, backup: String): ImageBitmap? = TODO()
'''
    for part, names in ((20, ('PageScaffold', 'SettingsCard', 'SwitchRow', 'InputRow')), (21, ('BottomActionBar',))):
        source = (UI / f'MiuixSettingsPagePart{part}.kt').read_text(encoding='utf-8')
        for name in names:
            signatures = re.findall(rf'^@Composable\npublic fun {name}\(\n(?:[ \t].*\n)+\) \{{', source, re.M)
            if not signatures:
                raise RuntimeError(f'Missing shared settings signature: {name}')
            text += ''.join(signature + '}\n' for signature in signatures)
    return text


def stubs():
    # In particular, do not reuse the placeholder editor from the host-only test.
    result = {name: STUBS[name] for name in (
        'Framework.kt', 'Storage.kt', 'Background.kt', 'Gradient.kt', 'Badge.kt', 'Group.kt', 'Bridge.kt', 'OriginalHost.kt',
    )}
    result.update({
        'Weather.kt': SDK_STUBS['Weather.kt'],
        'SharedUi.kt': shared_ui(),
        'Settings.kt': '''package t.mma.ui
object SettingsUI { fun show(context: android.content.Context) {} }
''',
        'QuickRead.kt': '''package t.mma.hooks.items.quickread
object QuickMarkReadRuntime {
    fun install(context: t.mma.hooks.core.FeatureContext) {}
    fun requestPreparation() {}
    fun markAllRead(context: android.content.Context?, showToast: Boolean): Int = TODO()
}
''',
        'Terminate.kt': '''package t.mma.hooks.items.quickterminate
object QuickTerminateRuntime { fun terminateCurrentProcess() {} }
''',
    })
    # Keep exact version isolation real while the module resource context and R
    # remain explicit external ports of this legacy-editor-only SDK closure.
    from test_wekit_settings_shell import production_blocks
    supports = production_blocks()['supports']
    result['OriginalSettingsSupport.kt'] = '''package t.mma.hooks.items.homesidepanel.original
import android.content.Context
internal object OriginalHomeSidePanelSettings {
''' + supports + '''
}
internal fun homeSidePanelModuleContext(context: Context): Context = context
'''
    result['PanelMetadataResources.kt'] = '''package t.mma
object R { object string {
 const val feature_home_side_panel_name: Int = 0x7f010001
 const val feature_home_side_panel_description: Int = 0x7f010002
} }
'''
    return result


def unpack(aar, work):
    output = work / aar.with_suffix('.jar').name
    with ZipFile(aar) as archive:
        output.write_bytes(archive.read('classes.jar'))
    return output


def classpath(libs, deps, work):
    sdk = Path(os.environ.get('ANDROID_JAR', TOOLS / 'android-sdk/platforms/android-36/android.jar'))
    with ZipFile(sdk) as archive:
        archive.getinfo('android/os/Build$VERSION_CODES_FULL.class')
    cp = [
        sdk, jar(libs, 'kotlin-stdlib'),
        os.environ.get('COROUTINES_JAR') or jar(libs, 'kotlinx-coroutines-core-jvm'),
        dependency('com.squareup.okhttp3', 'okhttp', 'OKHTTP_JAR', 'okhttp3/OkHttpClient.class'),
        dependency('com.squareup.okio', 'okio-jvm', 'OKIO_JAR', 'okio/Buffer.class'),
    ]
    cp.extend(jar(deps, name) for name in (
        'kavaref-core', 'kavaref-extension', 'annotation-jvm', 'collection-jvm', 'lifecycle-common-jvm',
        'core', 'core-ktx', 'runtime-annotation-android', 'runtime-android', 'ui-android',
        'ui-unit-android', 'ui-util-android', 'ui-text-android', 'ui-graphics-android', 'ui-geometry-android',
        'animation-core-android', 'animation-android', 'foundation-android', 'foundation-layout-android',
        'material3-android',
    ))
    for module in ('blur', 'shader'):
        cp.append(unpack(ROOT / 'app/libs' / f'miuix-{module}-android-0.9.2-patched.aar', work))
    for group, name, version in (
        ('top.yukonga.miuix.kmp', 'miuix-android', '0.8.8'),
        ('androidx.navigationevent', 'navigationevent-android', '1.0.2'),
        ('androidx.navigationevent', 'navigationevent-compose-android', '1.0.2'),
    ):
        path = deps / f'{name}-{version}.jar'
        if name == 'miuix-android' and os.environ.get('MIUIX_JAR'):
            path = Path(os.environ['MIUIX_JAR'])
        elif not path.is_file():
            aar = next((CACHE / group / name / version).glob('*/*.aar'), None)
            if aar is None:
                raise RuntimeError(f'Prepare {group}:{name}:{version} in MONET_TEST_DEPS')
            path = unpack(aar, work)
        cp.append(path)
    return os.pathsep.join(map(str, cp))


def main():
    libs, java = toolchain()
    deps = Path(os.environ.get('MONET_TEST_DEPS', '/tmp/hchat-monet-regression'))
    plugin = jar(deps, 'kotlin-compose-compiler-plugin-embeddable')
    with tempfile.TemporaryDirectory(prefix='panel-sdk-', dir=os.environ.get('HCHAT_TEST_TMP')) as temporary:
        work = Path(temporary)
        for name, source in stubs().items():
            (work / name).write_text(source, encoding='utf-8')
        output = work / 'classes'
        result = subprocess.run([
            java, '-Dfile.encoding=UTF-8', '-Xmx1g', '-cp', str(libs / '*'),
            'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
            '-jvm-target', '17', f'-Xplugin={plugin}', '-classpath', classpath(libs, deps, work),
            '-d', str(output), *map(str, sources()), *map(str, sorted(work.glob('*.kt'))),
        ], timeout=240)
        if result.returncode:
            # K2 already printed file/line errors. Avoid flooding CI with its entire classpath.
            raise SystemExit(result.returncode)
        host = output / 't/mma/hooks/items/homesidepanel'
        ui = output / 't/mma/ui/miuix'
        for folder, names in (
            (host, HOST), (ui, ('SidePanelSettingsEditor', 'SidePanelSettingsEditor$Session', 'HomeSidePanelMiuixPageKt')),
            (host / 'panel', ('PanelLayout', 'PanelActions', 'PanelImages', 'PanelEditor', 'PanelDraft',
                              'PanelPicker', 'PanelContentKt', 'PanelCardsKt', 'PanelSort', 'PanelSortKt')),
            (host / 'panel/data', ('HomeSidePanelDataAdapter', 'PanelDataHttp', 'PanelDataRequests', 'PanelDataParsers')),
        ):
            for name in names:
                if not (folder / f'{name}.class').is_file():
                    raise RuntimeError(f'Missing production class: {name}')
    print('PASS integrated panel UI/editor, host, runtime, drawer and data: Android 36 + K2 Compose + Miuix + NavigationEvent')


if __name__ == '__main__':
    main()
