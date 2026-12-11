"""Execute exact production picker policies; UI is linked separately by SDK check.
No Gradle, network or device messages. Policies are copied without body rewriting.
"""
from pathlib import Path
import os, subprocess, tempfile
ROOT=Path(__file__).resolve().parents[1]
SOURCE=ROOT/'app/src/main/java/t/mma/ui/miuix/MentionSelectionDialogs.kt'

def method(text, name):
    start=text.index('    internal fun '+name+'(')
    opening=text.index('{',start); depth=0
    for pos in range(opening,len(text)):
        if text[pos]=='{':depth+=1
        elif text[pos]=='}':
            depth-=1
            if depth==0:return text[start:pos+1]
    raise ValueError(name)

def main():
    text=SOURCE.read_text(encoding='utf-8')
    tool=next(p/'.toolchain' for p in ROOT.parents if (p/'.toolchain').is_dir())
    java=tool/'jdk-21.0.13+9/bin'/('java.exe' if os.name=='nt' else 'java')
    lib=tool/'folded-kotlin'; std=next(lib.glob('kotlin-stdlib-*.jar'))
    report=ROOT/'build/reports/mention-selection-policy';report.mkdir(parents=True,exist_ok=True)
    code='''package t.mma.ui.miuix
import t.mma.ui.miuix.Policy.Member
object Policy {
 const val MAX_SELECTED=499
 data class Member(val id:String,val nickname:String,val avatarUrl:String="",val avatarBackupUrl:String="")
'''+ '\n'.join(method(text,n) for n in ('orderedMembers','resolveSelection','toggle','all'))+'''
}
fun main() {
 with(Policy) {
  val old=listOf(Member("b","placeholder"),Member("gone","stale"))
  val actual=listOf(Member("a","群A"),Member("b","群B","avatar"),Member("c","群C"),Member("b","duplicate"))
  val ordered=orderedMembers(old,actual)
  check(ordered.map{it.id}==listOf("b","a","c"))
  check(ordered.first().nickname=="群B"&&ordered.first().avatarUrl=="avatar")
  val chosen=resolveSelection(old,ordered)
  check(chosen.size==1&&chosen.first().nickname=="群B")
  var message="";val newer=toggle(chosen,actual.first()){message=it}
  check(newer.map{it.id}==listOf("b","a")&&chosen.size==1)
  check(ordered.map{it.id}==listOf("b","a","c"))
  check(toggle(newer,actual.first()){message=it}==chosen)
  check(all(ordered,chosen){message=it}.size==3)
  check(all(ordered,ordered){message=it}.isEmpty())
  val huge=(1..700).map{Member("user$it","群$it")}
  val roster=orderedMembers(listOf(huge.last()),huge)
  check(roster.size==700&&roster.first().id=="user700")
  val capped=all(huge,listOf(huge.last())){message=it}
  check(capped.size==499&&capped.first().id=="user700"&&message.isNotEmpty())
  check(toggle(capped,huge[600]){message=it}==capped&&message.isNotEmpty())
  check(all(huge,capped){message=it}.isEmpty())
  val smaller=toggle(capped,capped.first()){message=it}
  check(toggle(smaller,huge[600]){message=it}.size==499)
  check(resolveSelection(listOf(huge[600]),huge).single().id=="user601")
  println("PASS actual picker policy: fresh group nick/avatar, stale seed removal, selected-first order, immutable toggle, 700 candidates, late-member selection, 499 cap and all/clear")
 }
}
'''
    source=report/'PickerPolicy.kt';source.write_text(code,encoding='utf-8')
    jar=report/'policy.jar'
    subprocess.run([str(java),'-Dfile.encoding=UTF-8','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(jar),str(source)],check=True,timeout=90)
    subprocess.run([str(java),'-cp',os.pathsep.join((str(jar),str(std))),'t.mma.ui.miuix.PickerPolicyKt'],check=True,timeout=30)

if __name__=='__main__':main()
