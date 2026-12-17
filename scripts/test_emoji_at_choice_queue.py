"""Execute production request queue with search-window lifecycle transitions."""
from pathlib import Path
import os, shutil, subprocess, tempfile
r=Path(__file__).resolve().parents[1]
_toolchain_candidates=[r/'.toolchain',r.parent/'.toolchain']
toolchain=next((p for p in _toolchain_candidates if (p/'folded-kotlin').exists()),r.parent/'.toolchain')
lib=Path(os.environ.get('PL_KOTLIN_LIBS','')) if os.environ.get('PL_KOTLIN_LIBS') else toolchain/'folded-kotlin'
std=next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
java=os.environ.get('JAVA') or shutil.which('java')
if not java and os.environ.get('JAVA_HOME'):
 java=str(Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java'))
if not java:
 java_path=next((p for pattern in ('jdk-*/bin/java.exe','jdk-*/bin/java') for p in toolchain.glob(pattern)),None)
 java=str(java_path) if java_path else 'java'
code='''package t.mma.hooks.items.emojiat
class Request(val args:Array<Any?>)
fun main(){
 val q=EmojiAtChoiceQueue<Request>();val emoji=Any();val extension=Any()
 val first=Request(arrayOf("group@chatroom",emoji,null,Any(),extension,7))
 val second=Request(arrayOf("other@chatroom",Any(),null,Any(),null,0))
 q.offer(first);q.offer(second)
 check(q.acquire()===first);check(q.acquire()==null)
 check(q.retry(first));check(q.acquire()===first)
 check(first.args[1]===emoji&&first.args[4]===extension&&first.args[5]==7)
 check(q.complete(first));check(!q.complete(first));check(!q.retry(first))
 check(q.acquire()===second);check(q.complete(second));check(q.acquire()==null)
 q.offer(first);check(q.acquire()===first);q.clear()
 check(!q.complete(first)&&q.acquire()==null)
 repeat(1000){check(q.acquire()==null)}
 println("PASS retained search args, host destroy/retry, FIFO, single dialog, duplicate completion, cancel/disable cleanup and idle no work")
}
'''
with tempfile.TemporaryDirectory(dir=toolchain/'ct-tmp' if (toolchain/'ct-tmp').exists() else None) as td:
 p=Path(td);(p/'Test.kt').write_text(code, encoding='utf-8')
 classes=p/'classes'; classes.mkdir()
 compiler_cp=os.pathsep.join(map(str,lib.glob('*.jar')))
 subprocess.run([java,'-Xmx256m','-cp',compiler_cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(classes),str(r/'app/src/main/java/t/mma/hooks/items/emojiat/EmojiAtChoiceQueue.kt'),str(p/'Test.kt')],check=True,timeout=40)
 subprocess.run([java,'-cp',os.pathsep.join((str(classes),str(std))),'t.mma.hooks.items.emojiat.TestKt'],check=True,timeout=10)
