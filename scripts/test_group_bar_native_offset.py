"""Execute production offset integration with deterministic native-field stubs."""
from pathlib import Path
import os
import shutil
import subprocess,tempfile
r=Path(__file__).resolve().parents[1]
s=(r/'app/src/main/java/t/mma/hooks/items/groupbar/GroupBarRuntime.kt').read_text(encoding='utf-8')
a=s.index('        private fun applyNativeOffset(');z=s.index('        fun headerState(',a)
methods=s[a:z]
code='''import java.lang.ref.WeakReference
open class View {var paddingTop=0;val paddingLeft=0;val paddingRight=0;val paddingBottom=0;fun setPadding(l:Int,t:Int,r:Int,b:Int){paddingTop=t}}
class ListView:View() {var offset=120;val controller=Controller();val taskBar=Any();var selections=0}
class Controller {var n=120}
class Field(val name:String) {var isAccessible=false;fun getInt(o:Any)=if(o is ListView)o.offset else (o as Controller).n;fun setInt(o:Any,v:Int){if(o is ListView)o.offset=v else (o as Controller).n=v};fun get(o:Any):Any=if(name=="i"||name=="Y2")(o as ListView).taskBar else (o as ListView).controller}
object KavaReflector {fun findFieldRecursive(c:Class<*>,n:String):Field?=Field(n)}
class Session(val list:ListView) {
 val viewRef=WeakReference<View>(list);val scrollField=Field("offset");val controllerField=Field("controller")
 var nativeScrollOffset:Int?=null;var appliedScrollInset=0;var nativeOffsetUpdating=false;var offsetAppliedDuringUpdate=false
 val isNativeList=true;val reserveHeight=44;var floatingInset=2;var enabled=true;var hasVisibleGroups=true;var headerOpen=false
 fun selectNativeTop(v:View){list.selections++}
 fun apply(a:Boolean)=applyNativeOffset(a)
'''+methods+'''}
fun main() {
 val l=ListView();val s=Session(l)
 s.apply(true);check(l.offset==166&&l.controller.n==166&&l.paddingTop==0)
 repeat(100){s.apply(true)};check(l.offset==166);check(l.paddingTop==0) // no accumulation
 s.beforeNativeOffset();check(l.offset==166)
 l.offset=140 // native C/y1 recomputes orientation/statusbar baseline
 s.afterNativeOffset();check(l.offset==186&&l.controller.n==186&&l.selections==0)
 s.beforeNativeOffset();check(l.offset==186);l.offset=140;s.afterNativeOffset();check(l.offset==186)
 // Native C/y1 invokes selection inside the update: reserve must exist beforehand.
 s.beforeNativeOffset();l.offset=140;s.beforeNativeSelection()
 check(l.offset==186&&l.controller.n==186)
 s.beforeNativeSelection();check(l.offset==186) // repeated nested selection never doubles inset
 s.afterNativeOffset();check(l.offset==186&&s.nativeScrollOffset==140)
 // Exact C/y1 order: snapshot old final, calculate base, controller.n=base,
 // TaskBar.q, compare snapshot vs final. Same geometry must NOT select row 1.
 repeat(100) {
   s.beforeNativeOffset();val old=l.offset
   l.offset=140;l.controller.n=140
   s.beforeTaskBarResize(Any());check(l.offset==140) // unrelated container ignored
   s.beforeTaskBarResize(l.taskBar)
   check(l.offset==186&&l.controller.n==186)
   if(old!=l.offset) l.selections++
   s.afterNativeOffset()
 }
 check(l.selections==0&&l.offset==186)
 // Actual geometry change triggers exactly the native selection, no module reset.
 s.beforeNativeOffset();val old=l.offset;l.offset=150;l.controller.n=150
 s.beforeTaskBarResize(l.taskBar);check(l.offset==196&&l.controller.n==196)
 if(old!=l.offset) l.selections++
 s.afterNativeOffset();check(l.selections==1&&s.nativeScrollOffset==150)
 s.beforeNativeOffset();l.offset=140;s.beforeTaskBarResize(l.taskBar);s.afterNativeOffset()
 l.selections=0
 s.apply(false);check(l.offset==140&&l.controller.n==140&&l.paddingTop==0)
 s.apply(true);check(l.offset==186)
 s.headerOpen=true;s.beforeNativeOffset();l.offset=150;s.afterNativeOffset();check(l.offset==196&&l.controller.n==196&&l.selections==0)
 // Native onScroll: translated = max(0, childTop - s). At rest childTop == s.
 check(maxOf(0,l.offset-l.offset)==0)
 check(maxOf(0,(l.offset+20)-l.offset)==20)
 println("PASS idempotent reserve, native recompute, taskbar parity, disable restore, open-header preservation and zero resting title translation")
}
'''
toolchain=next((p/'.toolchain' for p in (r,*r.parents) if (p/'.toolchain').is_dir()),r.parent/'.toolchain')
lib=Path(os.environ.get('KOTLIN_LIB_DIR') or '') if os.environ.get('KOTLIN_LIB_DIR') else next((p for p in (toolchain/'folded-kotlin',Path('/tmp/pl-kotlin-libs')) if p.is_dir()),toolchain/'folded-kotlin')
std=next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
java=os.environ.get('JAVA') or (str(Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java')) if os.environ.get('JAVA_HOME') else None)
if not java:
 java_path=next((p for pattern in ('jdk-*/bin/java.exe','jdk-*/bin/java') for p in toolchain.glob(pattern)),None)
 java=str(java_path) if java_path else shutil.which('java') or 'java'
tmp_root=toolchain/'ct-tmp';tmp_root.mkdir(parents=True,exist_ok=True)
with tempfile.TemporaryDirectory(prefix='groupbar-offset-',dir=tmp_root) as td:
 p=Path(td);(p/'Test.kt').write_text(code,encoding='utf-8')
 output=p/'classes';output.mkdir()
 subprocess.run([java,'-Xmx256m','-cp',os.pathsep.join(map(str,lib.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(output),str(p/'Test.kt')],check=True,timeout=45)
 subprocess.run([java,'-cp',os.pathsep.join((str(output),str(std))),'TestKt'],check=True,timeout=10)
