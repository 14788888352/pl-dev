"""Execute the production background repair block, including a throwing drawable setter."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = (root/'app/src/main/java/t/mma/hooks/items/backgroundbeauty/BackgroundBeautyFeature.kt').read_text()
start = source.index('                            surfaceMutationDepth++', source.index('val applied = snapshot.appliedBackground'))
end = source.index('                        if (applied == null)', start)
block = source[start:end].rstrip()
block = block[:block.rfind('}')].rstrip()
start = source.index('    private fun replaceSurfaceBackground(')
end = source.index('    private fun applyWechatStatusMasks(', start)
helper = source[start:end]
code = '''
class Drawable
var fail=false
class View {
    var backgroundTintList:Any?=null;var backgroundTintMode:Any?=null
    var paddingLeft=1;var paddingTop=129;var paddingRight=3;var paddingBottom=217
    var minimumWidth=40;var minimumHeight=60
    var background:Drawable?=null
        set(value){field=value;paddingTop=0;paddingBottom=0;minimumHeight=0;if(fail)error("test")}
    fun setPadding(l:Int,t:Int,r:Int,b:Int){paddingLeft=l;paddingTop=t;paddingRight=r;paddingBottom=b}
}
class Snapshot
var surfaceMutationDepth=0
''' + helper + '''
fun repair(view:View,snapshot:Snapshot,applied:Drawable){
''' + block + '''
}
fun main(){
    val v=View();val snapshot=Snapshot();val applied=Drawable()
    repair(v,snapshot,applied)
    check(v.background===applied && surfaceMutationDepth==0)
    check(v.paddingTop==129 && v.paddingBottom==217 && v.minimumHeight==60)
    fail=true
    val failure=runCatching{repair(v,snapshot,applied)}.exceptionOrNull()
    check(failure?.message=="test" && surfaceMutationDepth==0)
    check(v.paddingTop==129 && v.paddingBottom==217 && v.minimumHeight==60)
    fail=false;v.paddingTop=84;v.paddingBottom=640
    repair(v,snapshot,applied)
    check(v.background===applied && surfaceMutationDepth==0)
    check(v.paddingTop==84 && v.paddingBottom==640)
    println("PASS production repair block: live geometry and depth cleanup on success, throwing setter and subsequent repair")
}
'''
libs=Path('/tmp/pl-kotlin-libs')
stdlib=next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
with tempfile.TemporaryDirectory() as temp:
    folder=Path(temp)
    kt=folder/'Main.kt'
    kt.write_text(code)
    jar=folder/'test.jar'
    subprocess.run(['java','-Xmx256m','-cp',':'.join(map(str,libs.glob('*.jar'))),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect',
                    '-classpath',str(stdlib),'-d',str(jar),str(kt)],check=True,timeout=60)
    subprocess.run(['java','-cp',f'{jar}:{stdlib}','MainKt'],check=True,timeout=20)
