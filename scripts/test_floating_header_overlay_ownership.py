"""Execute production overlay enable/release helpers with partial setter failures and multiple windows."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = (root/'app/src/main/java/t/mma/hooks/items/floatingchat/ChatHeaderMount.kt').read_text()
start = source.index('    private fun enableWindowOverlay(')
end = source.index('    private fun createState(', start)
helpers = source[start:end].replace('private fun ', 'fun ')
code = '''import java.util.WeakHashMap
import fixture.View
object HLog { fun e(message:String,error:Throwable) {} }
class Runtime {
    var closed=false
    val TAG="Test"
    val windowOverlayStates=WeakHashMap<View,Boolean>()
    val windowOverlayOwners=WeakHashMap<View,MutableSet<View>>()
HELPERS
}
fun main() {
    val r=Runtime()
    val overlay=androidx.appcompat.widget.ActionBarOverlayLayout()
    val header=View().apply { parent=overlay }
    val first=View();val second=View()
    r.enableWindowOverlay(header,first)
    r.enableWindowOverlay(header,second)
    check(overlay.isInOverlayMode())
    r.releaseWindowOverlay(first)
    check(overlay.isInOverlayMode() && r.windowOverlayStates.size==1)
    r.releaseWindowOverlay(second)
    check(!overlay.isInOverlayMode() && r.windowOverlayStates.isEmpty())
    val other=androidx.appcompat.widget.ActionBarOverlayLayout().apply { mode=true }
    val otherHeader=View().apply { parent=other };val otherChat=View()
    r.enableWindowOverlay(header,first);r.enableWindowOverlay(otherHeader,otherChat)
    r.releaseWindowOverlay(first)
    check(!overlay.isInOverlayMode() && other.isInOverlayMode() && r.windowOverlayStates.size==1)
    r.restoreWindowOverlays()
    check(other.isInOverlayMode() && r.windowOverlayStates.isEmpty())
    // Setter mutates mode then throws; immediate rollback must retain its original false value.
    overlay.failures=1
    r.enableWindowOverlay(header,first)
    check(!overlay.isInOverlayMode() && r.windowOverlayStates.isEmpty())
    // If rollback fails too, retain the saved original until a later layout release succeeds.
    overlay.failures=2
    r.enableWindowOverlay(header,first)
    check(r.windowOverlayStates[overlay]==false)
    r.releaseWindowOverlay(first)
    check(!overlay.isInOverlayMode() && r.windowOverlayStates.isEmpty())
    // Restore failure retains state so shutdown can retry.
    r.enableWindowOverlay(header,first);overlay.failures=1
    r.releaseWindowOverlay(first)
    check(r.windowOverlayStates.containsKey(overlay))
    r.restoreWindowOverlays()
    check(!overlay.isInOverlayMode() && r.windowOverlayOwners.isEmpty())
    println("PASS production overlay ownership: last chat exit, independent windows, original true mode, partial-enable rollback, failed-restore retry")
}
'''.replace('HELPERS', helpers)
files = {
    'View.kt': 'package fixture\nopen class View { var parent: View?=null }',
    'Overlay.kt': '''package androidx.appcompat.widget
class ActionBarOverlayLayout:fixture.View() {
    var mode=false;var failures=0
    fun isInOverlayMode()=mode
    fun setOverlayMode(enabled:Boolean) {mode=enabled;if(failures>0){failures--;throw IllegalStateException("partial setter failure")}}
}
''',
    'Main.kt': code,
}
libs = Path('/tmp/pl-kotlin-libs')
stdlib = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
with tempfile.TemporaryDirectory() as temp:
    folder = Path(temp)
    for name, text in files.items():
        (folder/name).write_text(text)
    jar=folder/'test.jar'
    subprocess.run(['java','-Xmx256m','-cp',':'.join(map(str,libs.glob('*.jar'))),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect',
                    '-classpath',str(stdlib),'-d',str(jar),*map(str,folder.glob('*.kt'))],check=True,timeout=60)
    subprocess.run(['java','-cp',f'{jar}:{stdlib}','MainKt'],check=True,timeout=20)
restore=source[source.index('    private fun restore(layout:'):source.index('    private fun restoreView(')]
assert 'releaseWindowOverlay(layout)' in restore
assert 'if (!isEnabled()) restoreWindowOverlays()' not in restore
print('PASS real chat restore always releases its window overlay ownership')
