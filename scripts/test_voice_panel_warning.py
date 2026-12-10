"""Run the production mismatch-warning draw body with its real lexical close callback.

DrawScope/Path are command-recording JVM doubles, not Android rendering.  Kotlin's
name resolution is real: the historical Path.apply { close() } calls the enclosing
Panel(close: () -> Unit), so the mismatch-only draw can dispose its own composition.
The negative control runs that historical spelling and requires the callback hit.
No Gradle, JNI, device execution or dependency downloads.
"""
from pathlib import Path
import hashlib,json,os,subprocess,tempfile
from test_voice_panel_lifecycle import JAVA,LIB,STDLIB,production_block
ROOT=Path(__file__).resolve().parents[1]
SOURCE=ROOT/'app/src/main/java/t/mma/ui/miuix/VoicePreviewPanelDialog.kt'

def body(source):
    block=production_block(source,'Canvas(Modifier.padding(end = 10.dp).size(24.dp)) {')
    return block[block.index('{')+1:-1]

STUBS='''
import kotlin.math.abs
class Offset(val x: Float, val y: Float)
class Size(val width: Float, val height: Float)
class Color
class Stroke(val width: Float)
enum class StrokeCap { Round }
class Dp(val value: Float)
val Int.dp get()=Dp(toFloat())
val Double.dp get()=Dp(toFloat())
class Path {
 val points=mutableListOf<Offset>();var closed=false
 fun moveTo(x:Float,y:Float){points+=Offset(x,y)}
 fun lineTo(x:Float,y:Float){points+=Offset(x,y)}
 fun close(){closed=true}
}
class DrawScope(val size:Size) {
 val paths=mutableListOf<Path>();var lines=0;var circles=0
 fun Dp.toPx()=value
 fun drawPath(path:Path,color:Color,style:Stroke){paths+=path}
 fun drawLine(color:Color,start:Offset,end:Offset,width:Float,cap:StrokeCap){lines++}
 fun drawCircle(color:Color,radius:Float,center:Offset){circles++}
}
'''

def main():
    before=SOURCE.read_bytes();source=before.decode('utf8')
    draw=body(source)
    assert 'this.close()' in draw,'Warning Path must explicitly close itself, never invoke the panel callback'
    mutant=draw.replace('this.close()','close()')
    predicate=source.split('val mismatch = ',1)[1].split('\n',1)[0]
    code=STUBS+'''
fun fixed(scope:DrawScope,close:()->Unit){val warning=Color();with(scope){FIXED}}
fun historical(scope:DrawScope,close:()->Unit){val warning=Color();with(scope){MUTANT}}
fun mismatch(duration:Int,declared:Int):Boolean=PREDICATE
fun main(){
 var callbackCount=0
 val old=DrawScope(Size(24f,24f));historical(old){callbackCount++}
 check(callbackCount==1 && !old.paths.single().closed){"Historical name-resolution regression did not reproduce"}
 var cases=0
 for(real in listOf(-1,0,1,2000,258500,Int.MAX_VALUE))
  for(declared in listOf(Int.MIN_VALUE,-1,0,1,2000,258500,Int.MAX_VALUE)){
   val expected=real>0&&declared>0&&abs(real.toLong()-declared.toLong())>600L
   check(mismatch(real,declared)==expected)
   if(mismatch(real,declared)){
    val scope=DrawScope(Size(24f,24f));val count=callbackCount
    fixed(scope){callbackCount++}
    check(callbackCount==count){"Drawing a warning dismissed its own panel"}
    check(scope.paths.single().closed&&scope.paths.single().points.size==3&&scope.lines==1&&scope.circles==1)
   };cases++
  }
 check(mismatch(258500,2000)&&!mismatch(2000,2000))
 // Repeated redraws must never release the player/composition or deliver onDismiss.
 repeat(500){fixed(DrawScope(Size(24f,24f))){error("Unexpected panel disposal while drawing")}}
 println("PASS historical mismatch warning calls outer close once; fixed Path.this.close preserves panel across 500 redraws")
 println("PASS $cases real/declared duration cases, including 258.5s versus spoofed 2s, Long-safe boundaries and matched/unknown times")
}
'''.replace('FIXED',draw).replace('MUTANT',mutant).replace('PREDICATE',predicate)
    report=ROOT/'build/reports/voice-panel-warning';report.mkdir(parents=True,exist_ok=True)
    (report/'executed-production.kt').write_text(code,encoding='utf8')
    with tempfile.TemporaryDirectory(prefix='.voice-warning-test-',dir=ROOT) as td:
        p=Path(td);src=p/'Main.kt';src.write_text(code,encoding='utf8');classes=p/'classes';classes.mkdir()
        subprocess.run([JAVA,'-Xmx256m','-cp',str(LIB/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(STDLIB),'-d',str(classes),str(src)],check=True,timeout=90)
        completed=subprocess.run([JAVA,'-cp',os.pathsep.join(map(str,[classes,STDLIB])),'MainKt'],capture_output=True,encoding='utf8',check=True,timeout=20)
    print(completed.stdout,end='')
    assert SOURCE.read_bytes()==before,'Production changed during warning regression'
    (report/'result.json').write_text(json.dumps({'production_sha256':hashlib.sha256(before).hexdigest(),'draw_body_sha256':hashlib.sha256(draw.encode()).hexdigest(),'historical_outer_close_reproduced':True,'fixed_outer_close_calls':0,'redraw_cases':500,'duration_cases':42,'phone_execution':False,'gradle_invoked':False,'boundary':'real Kotlin lexical resolution and extracted draw body, DrawScope/Path record commands; no Android crash stack or device execution'},indent=2),encoding='utf8')
if __name__=='__main__':main()
