"""Remote JVM fixture: executes production update/close and full padding owner, no layout simulation."""
from pathlib import Path
import subprocess
import tempfile
import os

ROOT = Path(__file__).resolve().parents[1]
LIB = Path('/tmp/pl-kotlin-libs')
BASE = ROOT / 'app/src/main/java/t/mma/hooks/items/mentionextension'

def method(text, signature):
    start = text.index(signature)
    brace = text.index('{', start)
    depth = 1
    end = brace + 1
    while depth:
        depth += (text[end] == '{') - (text[end] == '}')
        end += 1
    return text[start:end]

source = (BASE / 'AvatarMentionDecoration.kt').read_text()
update = method(source, '    fun update(')
close = method(source, '    fun close(')
negative = os.environ.get('EXPECT_LEGACY_PADDING_BUG') == '1'
if not negative:
    assert 'originalPadding' not in source
if not negative:
    assert 'row.setPadding(row.paddingLeft, top, row.paddingRight, bottom)' in update
    assert 'row.setPadding(row.paddingLeft, top, row.paddingRight, bottom)' in close
files = {
    'Harness.kt': '''package t.mma.hooks.items.mentionextension
import java.lang.ref.WeakReference
object AvatarMentionSettings { const val ABOVE="above" }
class Row(var paddingLeft:Int=11,var paddingTop:Int=13,var paddingRight:Int=17,var paddingBottom:Int=19) {
 var writes=0
 val overlay=Overlay()
 fun setPadding(l:Int,t:Int,r:Int,b:Int){writes++;paddingLeft=l;paddingTop=t;paddingRight=r;paddingBottom=b}
 fun removeOnLayoutChangeListener(x:Any){}
 fun removeOnAttachStateChangeListener(x:Any){}
}
class Overlay { fun remove(x:Any){} }
class Paint {var shader:Any?=null;fun getTextBounds(t:String,a:Int,b:Int,out:Any){} }
class Fixture(row:Row) {
 private val rowRef=WeakReference(row)
 private val avatarRef=WeakReference(row)
 private val intermediateViews=ArrayList<WeakReference<Row>>()
 private val padding=AvatarMentionPadding()
 private var closed=false
 private var label=""
 private var above=true
 private var colorSpec=""
 private var colors=intArrayOf()
 private var gradientWidth=-1f
 private val paint=Paint()
 private val textBounds=Any()
 private val reserve=23
 private fun place(){}
''' + update + '\n' + close + '\n}\n',
    'Main.kt': '''package t.mma.hooks.items.mentionextension
fun main(){
 for(self in listOf(false,true)) {
  val row=Row(paddingLeft=if(self) 41 else 11,paddingRight=if(self) 17 else 47)
  val decoration=Fixture(row)
  fun bind(pos:String="above",text:String="label")=decoration.update(text,pos,"solid",intArrayOf(1))
  bind();check(row.paddingTop==36 && row.paddingBottom==19)
  val writes=row.writes;repeat(1000){bind()};check(row.writes==writes)
  // Same avatar identity, new native message/row geometry: live side margins must survive.
  row.paddingLeft=61;row.paddingRight=67;row.paddingTop=31;row.paddingBottom=37
  bind();check(row.paddingLeft==61 && row.paddingRight==67 && row.paddingTop==54 && row.paddingBottom==37)
  // Async native top/bottom replacement is a fresh baseline, never a historical snapshot.
  row.paddingTop=71;row.paddingBottom=73
  bind("below");check(row.paddingTop==71 && row.paddingBottom==96)
  bind("below","");check(row.paddingTop==71 && row.paddingBottom==73)
  bind();check(row.paddingTop==94)
  // Reparenting has no geometry ownership: only current row values are consumed.
  row.paddingLeft=101;row.paddingRight=103
  decoration.close();check(row.paddingLeft==101 && row.paddingRight==103 && row.paddingTop==71 && row.paddingBottom==73)
  decoration.close();check(row.paddingTop==71)
  val next=Fixture(row);next.update("x","above","x",intArrayOf(1))
  row.paddingTop=107;row.paddingBottom=109
  next.close();check(row.paddingTop==107 && row.paddingBottom==109)
 }
 // Competing owners: release only the exact axis value still owned; preserve external edits.
 val row=Row();val a=Fixture(row);val b=Fixture(row)
 a.update("a","above","x",intArrayOf(1));b.update("b","below","x",intArrayOf(1))
 a.close();check(row.paddingTop==13 && row.paddingBottom==42)
 b.close();check(row.paddingTop==13 && row.paddingBottom==19)
 val owner=AvatarMentionPadding();check(owner.update(3,5,true,7)==(10 to 5))
 check(owner.release(22,5)==(22 to 5));check(owner.release(22,5)==(22 to 5))
 val mixed=AvatarMentionPadding();check(mixed.update(3,5,false,7)==(3 to 12))
 check(mixed.release(41,12)==(41 to 5))
 // Same-axis competing writes are conservatively retained; no historical restore.
 val same=Row();val first=Fixture(same);val second=Fixture(same)
 first.update("a","above","x",intArrayOf(1));second.update("b","above","x",intArrayOf(1))
 first.close();check(same.paddingTop==59);second.close();check(same.paddingTop==36)
 // 36 retains the first reservation: documented ambiguity, never pretend perfect ownership.
 println("PASS production update/close: right/left sides, 1000 stable binds, native rebind, async axes, empty label, close ownership, independent competing axes")
}
'''
}
if negative:
    files['Harness.kt'] = files['Harness.kt'].replace(' private val padding=AvatarMentionPadding()', ' private val originalPadding=intArrayOf(row.paddingLeft,row.paddingTop,row.paddingRight,row.paddingBottom)')
else:
    legacy_source = subprocess.run(['git', 'show', 'cb84d78de56b6f3c96d27562b7294f046eb68a23:app/src/main/java/t/mma/hooks/items/mentionextension/AvatarMentionDecoration.kt'], cwd=ROOT, text=True, capture_output=True, check=True).stdout
    legacy_update = method(legacy_source, '    fun update(')
    legacy_close = method(legacy_source, '    fun close(')
    legacy_fixture = files['Harness.kt'].replace('class Fixture(row:Row)', 'class LegacyFixture(row:Row)').replace(' private val padding=AvatarMentionPadding()', ' private val originalPadding=intArrayOf(row.paddingLeft,row.paddingTop,row.paddingRight,row.paddingBottom)').replace(update, legacy_update).replace(close, legacy_close)
    # Shared boundary classes remain single definitions; only the production-method host is duplicated.
    files['LegacyFixture.kt'] = 'package t.mma.hooks.items.mentionextension\nimport java.lang.ref.WeakReference\n' + legacy_fixture[legacy_fixture.index('class LegacyFixture(row:Row)'):]
    files['Main.kt'] = files['Main.kt'].replace('fun main(){', '''fun main(){
 val legacyRow=Row();val legacy=LegacyFixture(legacyRow)
 legacy.update("mention","above","x",intArrayOf(1))
 legacyRow.paddingLeft=61;legacyRow.paddingRight=67;legacyRow.paddingTop=71;legacyRow.paddingBottom=73
 legacy.close()
 check(legacyRow.paddingLeft==11 && legacyRow.paddingRight==17 && legacyRow.paddingTop==13 && legacyRow.paddingBottom==19)
 val fixedRow=Row();val fixed=Fixture(fixedRow)
 fixed.update("mention","above","x",intArrayOf(1))
 fixedRow.paddingLeft=61;fixedRow.paddingRight=67;fixedRow.paddingTop=71;fixedRow.paddingBottom=73
 fixed.close()
 check(fixedRow.paddingLeft==61 && fixedRow.paddingRight==67 && fixedRow.paddingTop==71 && fixedRow.paddingBottom==73)
 println("PASS fixed-base production legacy close overwrites native media row padding; patched close preserves it")
''')
with tempfile.TemporaryDirectory(prefix='avatar-padding-') as directory:
    out=Path(directory)
    for name,text in files.items():
        (out/name).write_text(text)
    std=next(LIB.glob('kotlin-stdlib-[0-9]*.jar'))
    jar=out/'test.jar'
    subprocess.run(['java','-Xmx256m','-cp',str(LIB/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(jar),*map(str,out.glob('*.kt')),str(BASE/'AvatarMentionPadding.kt')],check=True,timeout=60)
    subprocess.run(['java','-ea','-cp',str(jar)+':'+str(std),'t.mma.hooks.items.mentionextension.MainKt'],check=True,timeout=20)
