"""Compile complete native bubble/geometry against real Android APIs, without Gradle."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
LIB = Path(os.environ.get('PL_KOTLIN_LIBS', os.environ.get('KOTLIN_LIB_DIR', '/tmp/pl-kotlin-libs')))
STD = next(LIB.glob('kotlin-stdlib-[0-9]*.jar'))
SDK = Path(os.environ.get('ANDROID_JAR', '/usr/lib/android-sdk/platforms/android-36/android.jar'))
JAVA = os.environ.get('JAVA') or shutil.which('java')
STUBS = {
    'Storage.kt': '''package t.mma.preferences
object HchatStorage {
    fun preferences(context:android.content.Context,name:String):android.content.SharedPreferences = error("compile only")
}
''',
    'Handle.kt': '''package t.mma.ui.miuix
object VoiceForwardMiuixDialog { interface DialogHandle { fun close(); fun isShowing():Boolean } }
''',
    'Log.kt': '''package t.mma.utils
object HLog {fun e(message:String, error:Throwable) {}}
''',
}
with tempfile.TemporaryDirectory(prefix='chat-bubble-sdk-') as directory:
    work = Path(directory)
    for name, source in STUBS.items():
        (work / name).write_text(source, encoding='utf-8')
    ui = ROOT / 'app/src/main/java/t/mma/ui/miuix'
    sources = [*work.glob('*.kt'), ui / 'ChatInputBubbleMenu.kt', ui / 'ChatInputBubbleGeometry.kt',
               ROOT / 'app/src/main/java/t/mma/hooks/items/chatinputmenu/ChatInputMenuSettings.kt']
    subprocess.run([JAVA, '-Xmx256m', '-cp', str(LIB / '*'),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                    '-classpath', os.pathsep.join(map(str, [STD, SDK])), '-d', str(work / 'classes'),
                    *map(str, sources)], check=True, timeout=100)
print('PASS complete ChatInputBubbleMenu + geometry Android SDK compile; only module dependencies stubbed; not an APK/R8/device visual test')
