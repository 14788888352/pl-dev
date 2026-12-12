"""Compile complete production ID-only memory; exercise file-backed JVM preference doubles.

Persistence is checked in a second JVM (fresh Kotlin singleton/Context/prefs wrappers).
The storage fixture implements the actual SharedPreferences signatures used by production;
this does not execute FastKV, Android UI, network calls, or device message sends.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
FIXTURES = {
    'Context.kt': '''package android.content
class Context(val root:java.io.File)
interface SharedPreferences {
 fun getString(key:String,defValue:String?):String?
 fun edit():Editor
 interface Editor {fun putString(key:String,value:String?):Editor;fun commit():Boolean}
}
''',
    'Log.kt': '''package t.mma.utils
object HLog {val errors=java.util.Collections.synchronizedList(mutableListOf<String>())
 fun e(message:String,error:Throwable){errors+=message+" "+error.toString()+" "+error.cause.toString()}
}
''',
    'Storage.kt': '''package t.mma.preferences
import android.content.*
import java.io.File
object HchatStorage {
 var mode="";var failName="";var reads=0;var commits=0;const val SECRET="sensitive-account-room-ID-token"
 val opens=mutableListOf<String>()
 private fun failing(name:String)=mode.isNotEmpty()&&(failName.isEmpty()||failName==name)
 fun preferences(context:Context,name:String):SharedPreferences {
  check(name in setOf("Hchat_mention_selection_memory","Hchat_text_hidden_selection_memory"));opens+=name
  if(failing(name)&&mode=="open")error(SECRET)
  return Prefs(File(context.root,name))
 }
 class Prefs(val file:File):SharedPreferences {
  override fun getString(key:String,defValue:String?):String? {
   check(key=="selections_v1");reads++
   if(failing(file.name)&&mode=="read")error(SECRET)
   if(failing(file.name)&&mode=="verify"&&commits>0)return "mismatch"
   return if(file.exists())file.readText(Charsets.UTF_8) else defValue
  }
  override fun edit():SharedPreferences.Editor {
   if(failing(file.name)&&mode=="edit")error(SECRET)
   return object:SharedPreferences.Editor {
    var value:String?=null
    override fun putString(key:String,value:String?):SharedPreferences.Editor {
     if(failing(file.name)&&mode=="put")error(SECRET);check(key=="selections_v1");this.value=value;return this
    }
    override fun commit():Boolean {
     commits++
     if(failing(file.name)&&mode=="throw")error(SECRET)
     if(failing(file.name)&&mode=="false")return false
     file.writeText(checkNotNull(value),Charsets.UTF_8);return true
    }
   }
  }
 }
}
''',
    'Test.kt': r'''package t.mma.hooks.items.mentionextension
import android.content.Context
import t.mma.preferences.HchatStorage as Store
import t.mma.utils.HLog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentLinkedQueue
fun main(args:Array<String>) {
 val root=File(args[1]);root.mkdirs();val context=Context(root)
 val disk=File(root,"Hchat_mention_selection_memory")
 val textDisk=File(root,"Hchat_text_hidden_selection_memory")
 fun load(kind:String="anonymous",account:String="self",room:String="room@chatroom")=
  MentionSelectionMemory.load(Context(root),kind,account,room)
 fun save(users:List<String>,kind:String="anonymous",account:String="self",room:String="room@chatroom")=
  MentionSelectionMemory.save(Context(root),kind,account,room,users)
 if(args[0]=="seed") {
  check(load()==null)
  check(save(listOf("alice","bob@openim")))
  check(save(emptyList(),"emoji"))
  val legacyBytes=disk.readBytes()
  check(!textDisk.exists());check(load("text_hidden")==null);check(!textDisk.exists())
  check(save(listOf("text-person"),"text_hidden"))
  check(disk.readBytes().contentEquals(legacyBytes))
  check(textDisk.readText().startsWith("1\n")&&textDisk.readText().contains(":text-person"))
  check(!textDisk.readText().contains("self")&&!textDisk.readText().contains("room@chatroom"))
  check(load()==listOf("alice","bob@openim"))
  check(load("emoji")==emptyList<String>())
  check(load("text_hidden")==listOf("text-person"))
  check(disk.readText().contains("alice,bob@openim"))
  check(!disk.readText().contains("self")&&!disk.readText().contains("room@chatroom"))
  println("PASS memory seed: actual production source, ID-only hash-scoped disk records, absent versus explicit empty")
  return
 }
 // A distinct JVM has a fresh Kotlin object and fresh HchatStorage wrappers.
 check(load()==listOf("alice","bob@openim"));check(load("emoji")==emptyList<String>())
 check(load("text_hidden")==listOf("text-person"))
 check(load(account="other")==null&&load(room="other@chatroom")==null)
 check(load("text_hidden",account="other")==null&&load("text_hidden",room="other@chatroom")==null)
 check(save(listOf("text-other-account"),"text_hidden","other","room@chatroom"))
 check(save(listOf("text-other-room"),"text_hidden","self","other@chatroom"))
 check(load("text_hidden")==listOf("text-person"))
 check(load("text_hidden","other")==listOf("text-other-account"))
 check(load("text_hidden",room="other@chatroom")==listOf("text-other-room"))
 check(save(emptyList(),"text_hidden"));check(load("text_hidden")==emptyList<String>())
 check(save(listOf("emoji-person"),"emoji","other","room@chatroom"))
 check(save(listOf("room-person"),"anonymous","self","other@chatroom"))
 check(load()==listOf("alice","bob@openim")&&load("emoji")==emptyList<String>())
 check(load("emoji","other")==listOf("emoji-person"))
 check(load(room="other@chatroom")==listOf("room-person"))
 check(save(listOf("first"),account="a",room="bc@chatroom"))
 check(save(listOf("second"),account="ab",room="c@chatroom"))
 check(load(account="a",room="bc@chatroom")==listOf("first")&&load(account="ab",room="c@chatroom")==listOf("second"))
 // The store does not replace roster filtering: legal current-self/left-member IDs survive load.
 check(save(listOf("self","left-member")))
 check(load()==listOf("self","left-member"))
 check(save(emptyList()));check(load()==emptyList<String>())
 val beforeInvalid=disk.readText();val beforeReads=Store.reads
 for(kind in listOf("","Anonymous","hidden","text-hidden","Text_hidden","text_hidden:emoji","anonymous:emoji")) {
  check(!save(listOf("alice"),kind));check(load(kind)==null)
 }
 for(account in listOf(""," ","a,b","a:b","room@chatroom","weixin","a\n","a".repeat(257))) {
  check(!save(listOf("alice"),account=account));check(load(account=account)==null)
 }
 for(room in listOf("","friend","@chatroom","a,b@chatroom","x@im.chatroom","x@chatroom ","a".repeat(257)+"@chatroom")) {
  check(!save(listOf("alice"),room=room));check(load(room=room)==null)
 }
 check(Store.reads==beforeReads)
 for(id in listOf(""," ","filehelper","weixin","notify@all","announcement@all","x@chatroom","x@im.chatroom",
   "a,b","a b","a<","a&","a]","a\"","a'","a\n","a\u0000","a\u200B","a".repeat(257)))check(!save(listOf(id)))
 for(kind in listOf("anonymous","text_hidden","emoji")) {
  check(!save(listOf("alice","alice"),kind));check(!save((1..500).map{"u$it"},kind))
 }
 check(disk.readText()==beforeInvalid)
 for(kind in listOf("anonymous","text_hidden","emoji")) {
  check(save((1..499).map{"u$it"},kind));check(load(kind)==(1..499).map{"u$it"})
 }
 check(save(listOf("x".repeat(256))));check(load()==listOf("x".repeat(256)))
 val longestRoom="r".repeat(247)+"@chatroom";val longestAccount="a".repeat(256)
 check(save(listOf("max-id"),account=longestAccount,room=longestRoom))
 check(load(account=longestAccount,room=longestRoom)==listOf("max-id"))
 println("PASS memory restart/isolation: fresh JVM, fresh prefs/context, kind/account/room separation, self/roster left to UI, empty semantics, input rejection, exact 499 cap")
 // Text capacity is physically isolated; old anonymous + emoji keep their shared legacy 64 scopes.
 disk.writeText("reset-legacy-capacity");textDisk.writeText("reset-text-capacity")
 for(i in 0..31)for(kind in listOf("anonymous","emoji"))
  check(save(listOf("$kind-$i"),kind,room="legacy$i@chatroom"))
 val legacyCapacityBytes=disk.readBytes()
 for(i in 0..63) {
  val opens=Store.opens.size
  check(save(listOf("text-$i"),"text_hidden",room="text$i@chatroom"))
  check(load("text_hidden",room="text$i@chatroom")==listOf("text-$i"))
  check(Store.opens.drop(opens).all{it==textDisk.name})
  check(disk.readBytes().contentEquals(legacyCapacityBytes))
 }
 for(i in 0..31)for(kind in listOf("anonymous","emoji"))
  check(load(kind,room="legacy$i@chatroom")==listOf("$kind-$i"))
 check(textDisk.readText().substring(2).split('\n').size==64)
 check(save(emptyList(),"text_hidden",room="text0@chatroom"))
 check(save(listOf("new-text"),"text_hidden",room="text64@chatroom"))
 check(load("text_hidden",room="text1@chatroom")==null)
 check(load("text_hidden",room="text0@chatroom")==emptyList<String>())
 check(load("text_hidden",room="text2@chatroom")==listOf("text-2"))
 check(disk.readBytes().contentEquals(legacyCapacityBytes))
 val textCapacityBytes=textDisk.readBytes()
 disk.writeText("reset-legacy-capacity-again")
 for(i in 0..31)for(kind in listOf("anonymous","emoji")) {
  val opens=Store.opens.size
  check(save(listOf("$kind-new-$i"),kind,room="legacy-new$i@chatroom"))
  check(Store.opens.drop(opens).all{it==disk.name})
  check(textDisk.readBytes().contentEquals(textCapacityBytes))
 }
 check(disk.readText().substring(2).split('\n').size==64)
 check(load("text_hidden",room="text0@chatroom")==emptyList<String>())
 for(i in 2..63)check(load("text_hidden",room="text$i@chatroom")==listOf("text-$i"))
 check(load("text_hidden",room="text64@chatroom")==listOf("new-text"))
 println("PASS memory independent capacity: 64 text scopes preserve all 32 anonymous + 32 emoji scopes byte-for-byte; 64 legacy scopes preserve text bytes; text LRU refresh/eviction is local")
 // A corrupt store is recovered only in that store; the other mode never opens or rewrites it.
 for(kind in listOf("anonymous","text_hidden","emoji")) {
  val affected=if(kind=="text_hidden")textDisk else disk
  val intact=if(kind=="text_hidden")disk else textDisk
  val intactBytes=intact.readBytes()
  affected.writeText("corrupt-$kind")
  val opens=Store.opens.size
  check(load(kind)==null);check(affected.readText()=="corrupt-$kind")
  check(save(listOf("recovered-$kind"),kind));check(load(kind)==listOf("recovered-$kind"))
  check(Store.opens.drop(opens).all{it==affected.name})
  check(intact.readBytes().contentEquals(intactBytes))
 }
 println("PASS memory cross-store corruption: text recovery never rewrites legacy bytes; anonymous/emoji recovery never rewrites text bytes")
 // Monotonic save order: replacing an existing scope refreshes it; oldest saved is evicted.
 disk.writeText("corrupt")
 for(i in 0..63)check(save(listOf("u$i"),room="r$i@chatroom"))
 check(save(emptyList(),room="r0@chatroom"))
 check(save(listOf("new"),room="r64@chatroom"))
 check(load(room="r1@chatroom")==null&&load(room="r0@chatroom")==emptyList<String>())
 check(load(room="r2@chatroom")==listOf("u2")&&load(room="r64@chatroom")==listOf("new"))
 check(disk.readText().substring(2).split('\n').size==64)
 check(save(listOf("before-corruption")))
 val valid=disk.readText();val hash=valid.substringAfterLast('\n').substring(0,64)
 val malformed=listOf("", "2\n$hash:alice", "1\nBAD:alice", "1\n$hash", "1\n$hash:alice\n$hash:bob",
  "1\n$hash:bad,id,", "1\n$hash:alice,alice", "1\n$hash:notify@all", "1\n$hash:"+"x".repeat(257),
  "1\n$hash:"+(1..500).joinToString(","){"u$it"}, "1\n"+(0..64).joinToString("\n"){"%064x:alice".format(it)},
  "1\n$hash:"+",".repeat(1_000_000), "1\n"+"\n".repeat(1_000_000),
   "1\n$hash:"+"x".repeat(8_300_000))
 for(raw in malformed) {
  disk.writeText(raw);check(load()==null)
  check(save(listOf("recovered")));check(load()==listOf("recovered"))
 }
 println("PASS memory capacity/corruption: 64 scopes, refresh-before-evict, invalid/version/duplicate/hash/size records, recovery")
 // Concurrent saves cannot lose the read-modify-write updates; callers never share mutable lists.
 disk.writeText("broken");val start=CountDownLatch(1);val done=CountDownLatch(40)
 val failures=ConcurrentLinkedQueue<Throwable>()
 repeat(40) { i -> Thread {
  try {start.await();check(save(listOf("u$i"),room="concurrent$i@chatroom"));check(load(room="concurrent$i@chatroom")==listOf("u$i"))}
  catch(error:Throwable){failures+=error}finally{done.countDown()}
 }.start() }
 start.countDown();done.await();check(failures.isEmpty())
 repeat(40){check(load(room="concurrent$it@chatroom")==listOf("u$it"))}
 val mutable=mutableListOf("before");check(save(mutable));mutable[0]="after";check(load()==listOf("before"))
 val returned=load() as MutableList<String>;runCatching{returned[0]="changed"};check(load()==listOf("before"))
 val intact=disk.readText()
 for(mode in listOf("open","edit","put","throw","false")) {
  Store.mode=mode;check(!save(listOf("failed")));Store.mode="";check(disk.readText()==intact&&load()==listOf("before"))
 }
 Store.mode="read";check(load()==null);check(!save(listOf("failed")));Store.mode="";check(disk.readText()==intact)
 Store.commits=0;Store.mode="verify";check(!save(listOf("verify-failed")));Store.mode=""
 // Target every storage failure at one physical store while the other remains fully usable.
 for(kind in listOf("anonymous","text_hidden","emoji"))for(mode in listOf("open","read","edit","put","throw","false","verify")) {
  check(save(listOf("legacy-before")));check(save(listOf("emoji-before"),"emoji"))
  check(save(listOf("text-before"),"text_hidden"))
  val affected=if(kind=="text_hidden")textDisk else disk
  val intact=if(kind=="text_hidden")disk else textDisk
  val affectedBytes=affected.readBytes();val intactBytes=intact.readBytes()
  Store.failName=affected.name;Store.commits=0;Store.mode=mode
  val opens=Store.opens.size
  if(mode=="open"||mode=="read")check(load(kind)==null)
  check(!save(listOf("cross-store-write-failed"),kind))
  check(Store.opens.drop(opens).all{it==affected.name})
  check(intact.readBytes().contentEquals(intactBytes))
  if(mode!="verify")check(affected.readBytes().contentEquals(affectedBytes))
  val afterFailure=affected.readBytes()
  for(otherKind in if(kind=="text_hidden")listOf("anonymous","emoji") else listOf("text_hidden")) {
   check(save(listOf("healthy-$otherKind"),otherKind))
   check(load(otherKind)==listOf("healthy-$otherKind"))
  }
  check(affected.readBytes().contentEquals(afterFailure))
  Store.mode="";Store.failName=""
 }
 check(HLog.errors.isNotEmpty())
 check(HLog.errors.none{it.contains(Store.SECRET)||it.contains("verify-failed")||it.contains("cross-store-write-failed")||it.contains("room@chatroom")||it.contains("alice")})
 println("PASS memory cross-store failures: all three kinds x open/read/edit/put/commit-throw/commit-false/readback; affected store fails locally and other store still reads/writes")
 println("PASS memory concurrency/failures: 40 parallel scopes, defensive copies, read/open/edit/put/commit-false/commit-throw/readback failures, sanitized HLog errors")
}
''',
}


def main():
    tool = next((p / '.toolchain' for p in (ROOT, *ROOT.parents) if (p / '.toolchain').is_dir()), None)
    configured = os.environ.get('KOTLIN_LIB_DIR')
    if configured:
        lib = Path(configured)
    elif Path('/tmp/pl-kotlin-libs').is_dir():
        lib = Path('/tmp/pl-kotlin-libs')
    elif tool:
        lib = next((tool / 'gradle-home/wrapper/dists/gradle').glob('*/gradle-*/lib'))
    else:
        raise FileNotFoundError('Set KOTLIN_LIB_DIR to cached Kotlin compiler JAR directory')
    java = os.environ.get('VOICE_TEST_JAVA') or (str(tool / 'jdk-21.0.13+9/bin' / ('java.exe' if os.name == 'nt' else 'java')) if tool else shutil.which('java'))
    stdlib = next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
    report = ROOT / 'build/reports/mention-selection-memory'
    report.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=report) as td:
        tmp = Path(td)
        for name, text in FIXTURES.items():
            (tmp / name).write_text(text, encoding='utf-8')
        source = ROOT / 'app/src/main/java/t/mma/hooks/items/mentionextension/MentionSelectionMemory.kt'
        jar = tmp / 'memory.jar'
        subprocess.run([str(java), '-Xmx512m', '-cp', str(lib / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-nowarn', '-no-stdlib', '-no-reflect', '-classpath', str(stdlib), '-d', str(jar),
                        str(source), *map(str, tmp.glob('*.kt'))], check=True, timeout=120)
        for phase in ('seed', 'verify'):
            subprocess.run([str(java), '-cp', os.pathsep.join((str(jar), str(stdlib))),
                            't.mma.hooks.items.mentionextension.TestKt', phase, str(tmp / 'store')],
                           check=True, timeout=45)


if __name__ == '__main__':
    main()
