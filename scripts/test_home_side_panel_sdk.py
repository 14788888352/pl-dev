"""Compile the production negative-one host against Android 36 without Gradle.

Only surrounding Hchat services and the independently tested Compose editor are
compile boundaries. Android, reflection adapter, host, feature and gestures are real.
"""
from pathlib import Path
import hashlib
import os
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT.parent / '.toolchain'
MAIN = ROOT / 'app/src/main/java/t/mma'
PANEL = MAIN / 'hooks/items/homesidepanel'

STUBS = {
    'Framework.kt': '''package t.mma.hooks.core
abstract class BaseFeature {
 abstract fun featureId():String
 open fun name()=featureId()
 open fun isEnabled(context:FeatureContext)=true
 protected open fun onFeatureInit(context:FeatureContext){}
 protected abstract fun onFeatureInstall(context:FeatureContext)
 protected fun registerSettingsProvider(provider:t.mma.ui.FeatureSettingsProvider){}
 protected fun trackResource(release:()->Unit){}
 protected fun logError(message:String,error:Throwable?){}
}
class FeatureContext {
 fun hostContext():android.content.Context=TODO()
 fun hostClassLoader():ClassLoader=TODO()
}
''',
    'Storage.kt': '''package t.mma.preferences
object HchatStorage {
 fun preferences(context:android.content.Context,name:String):android.content.SharedPreferences=TODO()
 fun storageDir(context:android.content.Context):java.io.File=TODO()
}
''',
    'Api.kt': '''package t.mma.hooks.api.core
object WeChatApis {
 fun lifecycle():t.mma.hooks.api.ui.WeChatLifecycleApi?=TODO()
 fun chatPage():t.mma.hooks.api.ui.WeChatChatPageApi?=TODO()
 fun currentActivity():Current?=TODO()
 fun account():Account?=TODO()
 fun contacts():Contacts?=TODO()
}
class Current { fun currentActivity():android.app.Activity?=TODO() }
class Account { fun selfWxId():String=TODO(); fun selfName():String=TODO() }
class Contacts { fun getContact(id:String):Contact?=TODO() }
class Contact { val avatarUrl:String="" }
''',
    'Events.kt': '''package t.mma.hooks.api.ui
class Subscription { fun unsubscribe(){} }
class WeChatLifecycleApi {
 fun subscribe(listener:(ActivityEvent)->Unit):Subscription?=TODO()
 class ActivityEvent(val activity:android.app.Activity){fun isResume()=false;fun isPause()=false;fun isDestroy()=false}
}
class WeChatChatPageApi {
 val isInChatPage=false
 fun subscribe(listener:(ChatPageEvent)->Unit):Subscription?=TODO()
 class ChatPageEvent { fun isEnter()=false }
}
''',
    'Background.kt': '''package t.mma.hooks.items.backgroundbeauty
object BackgroundBeautySettings {
 const val PREFS_NAME="background"
 const val KEY_AVATAR_EFFECT="effect"
 const val KEY_AVATAR_LIGHTNING="lightning"
 const val KEY_AVATAR_COLOR="color"
 const val KEY_AVATAR_SPEED="speed"
 const val KEY_AVATAR_WIDTH="width"
}
''',
    'Gradient.kt': '''package t.mma.hooks.items.antirecall
object DynamicRecallGradient { const val DEFAULT="#123456";fun parts(value:String)=listOf(value) }
''',
    'Badge.kt': '''package t.mma.hooks.items.dynamicbadge
object DynamicBadgeSettings { const val MIN_SPEED=300;const val MAX_SPEED=10000 }
''',
    'Read.kt': '''package t.mma.hooks.items.quickread
object QuickMarkReadRuntime { fun install(context:t.mma.hooks.core.FeatureContext){} }
''',
    'Group.kt': '''package t.mma.hooks.items.groupbar
object ConversationGrouping {fun shouldDeferHomeSidePanel(pager:android.view.ViewGroup,event:android.view.MotionEvent)=false}
''',
    'Editor.kt': '''package t.mma.ui.miuix
object SidePanelSettingsEditor {
 fun mount(activity:android.app.Activity,parent:android.view.ViewGroup,closePanel:()->Unit,
  closePanelAndThen:((afterClosed:(()->Unit)?)->Unit)?=null):Session=TODO()
  class Session : t.mma.hooks.items.homesidepanel.HomeSidePanelContentSession {
   override fun refresh(){}
   override fun setActive(active:Boolean){}
   override fun canSwipeClose():Boolean=true
   override fun handleBack():Boolean=false
   override fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?):Boolean=false
   override fun dispose(){}
 }
}
''',
    'OriginalHost.kt': '''package t.mma.hooks.items.homesidepanel.original
class OriginalHomeSidePanelToolbar(activity:android.app.Activity,onAvatarClick:()->Unit):AutoCloseable {
 val view=android.widget.FrameLayout(activity)
 fun refresh(active:Boolean){}
 fun setActive(active:Boolean){}
 override fun close(){}
}
internal object OriginalHomeSidePanelSession {
 fun supports(activity:android.app.Activity)=false
 fun mount(activity:android.app.Activity,parent:android.view.ViewGroup,close:(afterClosed:(()->Unit)?)->Unit):t.mma.hooks.items.homesidepanel.HomeSidePanelContentSession=TODO()
}
object HomeSidePanelNative8080 {
 fun install(context:t.mma.hooks.core.FeatureContext):AutoCloseable=AutoCloseable{}
}
''',
    'Log.kt': '''package t.mma.utils
object HLog {fun e(message:String,error:Throwable?){};fun w(message:String){};fun i(message:String){}}
''',
    'Bridge.kt': '''package de.robv.android.xposed
object XposedBridge { @JvmStatic fun hookMethod(method:java.lang.reflect.Member,callback:XC_MethodHook):XC_MethodHook.Unhook=TODO() }
''',
}


def toolchain():
    libs = Path(os.environ.get('KOTLIN_LIB_DIR') or os.environ.get('PL_KOTLIN_LIBS') or TOOLS / 'folded-kotlin')
    home = os.environ.get('JAVA_HOME')
    java = os.environ.get('JAVA') or (str(Path(home) / 'bin/java') if home else None)
    java = java or str(next(TOOLS.glob('jdk-*/bin/java.exe'), shutil.which('java') or 'java'))
    return libs, java


def main():
    libs, java = toolchain()
    sdk = Path(os.environ.get('ANDROID_JAR', TOOLS / 'android-sdk/platforms/android-36/android.jar'))
    with ZipFile(sdk) as archive:
        archive.getinfo('android/os/Build$VERSION_CODES_FULL.class')
    std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    deps = Path(os.environ.get('MONET_TEST_DEPS', TOOLS / 'monet-1970/lead/ci-deps'))
    cp = [sdk, std]
    cp += [next(deps.glob(f'{name}-[0-9]*.jar')) for name in ('kavaref-core', 'kavaref-extension')]
    sources = [PANEL / f'{name}.kt' for name in (
        'HomeSidePanelFeature', 'HomeSidePanelRuntime', 'HomeSidePanelDrawer', 'HomeSidePanelHost', 'HomeSidePanelContentSession',
        'HomeSidePanelSettings', 'HomeSidePanelHostProfile', 'SidePanelEdgeGesture', 'AvatarHeaderEffect', 'GradientOrbitStroke',
        'HomeAvatarPreferences', 'HomeAvatarHeaderGeometry', 'AvatarEffectOptions',
    )]
    sources += [MAIN / name for name in (
        'hooks/core/FeatureResourceScope.kt', 'hooks/core/HookRegistry.kt',
        'utils/KavaReflector.kt', 'ui/FeatureSettingsProvider.kt', 'ui/SimpleFeatureSettingsProvider.kt',
    )]
    sources += [ROOT / 'app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java']
    before = {source: hashlib.sha256(source.read_bytes()).hexdigest() for source in sources}
    temporary = Path(os.environ.get('HCHAT_TEST_TMP', ROOT / '.toolchain'))
    temporary.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='home-side-panel-sdk-', dir=temporary) as temp:
        work = Path(temp)
        # This host-only closure keeps exact version isolation as production
        # code; module resource context and generated R are explicit ports.
        from test_wekit_settings_shell import production_blocks
        supports = production_blocks()['supports']
        stubs = {**STUBS, 'OriginalSettingsSupport.kt': '''package t.mma.hooks.items.homesidepanel.original
import android.content.Context
internal object OriginalHomeSidePanelSettings {
''' + supports + '''
}
internal fun homeSidePanelModuleContext(context: Context): Context = context
''', 'PanelMetadataResources.kt': '''package t.mma
object R { object string {
 const val feature_home_side_panel_name: Int = 0x7f010001
 const val feature_home_side_panel_description: Int = 0x7f010002
} }
'''}
        for name, text in stubs.items():
            (work / name).write_text(text, encoding='utf-8')
        out = work / 'classes'
        subprocess.run([
            java, '-Xmx512m', '-cp', str(libs / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
            '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', os.pathsep.join(map(str, cp)),
            '-d', str(out), *map(str, sources), *map(str, work.glob('*.kt')),
        ], check=True, timeout=150)
        for name in ('HomeSidePanelFeature', 'HomeSidePanelRuntime', 'HomeSidePanelDrawer', 'HomeSidePanelHost', 'SidePanelEdgeGesture',
                     'HomeAvatarPreferences', 'HomeAvatarAppearance', 'HomeAvatarHeaderGeometry', 'AvatarEffectOptions'):
            assert (out / 't/mma/hooks/items/homesidepanel' / f'{name}.class').is_file(), name
    assert before == {source: hashlib.sha256(source.read_bytes()).hexdigest() for source in sources}, 'Production inputs changed during SDK compile; rerun'
    print('PASS production negative-one Feature/Runtime/Host/Drawer/Gesture + real avatar preferences/geometry/options SDK compile (no Gradle)')
    print(f'ANDROID_JAR={sdk} SHA256={hashlib.sha256(sdk.read_bytes()).hexdigest()}')


if __name__ == '__main__':
    main()
