"""Exercise production store and projections, without Gradle or device writes."""
from pathlib import Path
import os,shutil,subprocess,tempfile
r=Path(__file__).resolve().parents[1]
toolchain=next((p/'.toolchain' for p in (r,*r.parents) if (p/'.toolchain').is_dir()),r.parent/'.toolchain')
libs=Path(os.environ.get('KOTLIN_LIB_DIR') or os.environ.get('PL_KOTLIN_LIBS') or '') if (os.environ.get('KOTLIN_LIB_DIR') or os.environ.get('PL_KOTLIN_LIBS')) else next((p for p in (toolchain/'folded-kotlin',Path('/tmp/pl-kotlin-libs')) if p.is_dir()),toolchain/'folded-kotlin')
std=next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
java=os.environ.get('JAVA') or (str(Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java')) if os.environ.get('JAVA_HOME') else None)
if not java:
 java_path=next((p for pattern in ('jdk-*/bin/java.exe','jdk-*/bin/java') for p in toolchain.glob(pattern)),None)
 java=str(java_path) if java_path else shutil.which('java') or 'java'
json_candidates=([Path(os.environ['JSON_JAR'])] if os.environ.get('JSON_JAR') else [])+list(r.parent.glob('*/deps/json-*.jar'))+[Path('/tmp/backup-json.jar')]
json=next((p for p in json_candidates if p.is_file()),None)
if json is None: raise FileNotFoundError('Set JSON_JAR or provide an existing org.json jar')
tmp_root=toolchain/'ct-tmp';tmp_root.mkdir(parents=True,exist_ok=True)
source=r/'app/src/main/java/t/mma/hooks/items/groupbar/GroupBarStore.kt'
stubs='''package android.content
open class Context
class Prefs {val data=mutableMapOf<String,Any>();fun getString(k:String,d:String)=data[k] as? String?:d;fun getInt(k:String,d:Int)=data[k] as? Int?:d;fun edit()=Editor(data)}
class Editor(val data:MutableMap<String,Any>){fun putString(k:String,v:String)=apply{data[k]=v};fun putInt(k:String,v:Int)=apply{data[k]=v};fun apply(){}}
'''
store='''package t.mma.preferences
object HchatStorage {val prefs=android.content.Prefs();fun preferences(c:android.content.Context,n:String)=prefs}
'''
main='''package t.mma.hooks.items.groupbar
import android.content.Context
fun main(){
  val c=Context();val defaults=GroupBarStore.load(c).map{it.id};check(defaults==listOf("all","friends","rooms","official","unread")){"defaults=$defaults"}
  repeat(5){check(GroupBarStore.add(c))};check(!GroupBarStore.add(c));check(GroupBarStore.load(c).size==10)
  check(GroupBarStore.load(c).last().name=="分组5")
 val named=GroupBarStore.load(c).map { if(!it.fixed)it.copy(name="自定义昵称",members=setOf("friend","room@chatroom")) else it }
 GroupBarStore.save(c,named);check(GroupBarStore.load(c).last().members==setOf("friend","room@chatroom"))
 check(GroupBarStore.load(c).last().name=="自定义昵称")
 val list=GroupBarStore.load(c);GroupBarStore.save(c,list.map{if(it.id=="all")it.copy(enabled=false) else it})
 check(!GroupBarStore.load(c).first().enabled)
 GroupBarStore.move(c,"unread",-1);check(GroupBarStore.load(c)[3].id=="unread")
 data class Row(val id:String,val count:Int)
 val rows=listOf(Row("a",1),Row("g@chatroom",0),Row("gh_b",2),Row("system",0))
 val groups=GroupBarStore.normalize(listOf(BarGroup("custom_a","自定义",members=setOf("a","g@chatroom"))))
 var reads=0;val index=GroupBarIndex(rows,groups,{reads++;it.id},{it.count},setOf("a"),setOf("gh_b"))
 check(reads==4);check(index.rows("all")==rows);check(index.rows("friends").map{it.id}==listOf("a"))
 check(index.rows("rooms").map{it.id}==listOf("g@chatroom"));check(index.rows("official").map{it.id}==listOf("gh_b"))
 check(index.rows("unread").map{it.id}==listOf("a","gh_b"));check(index.rows("custom_a").size==2)
 val cached=index.rows("rooms");repeat(100000){check(index.rows("rooms")===cached)};check(reads==4)
 val changed=GroupBarIndex(rows+Row("new",3),groups,{it.id},{it.count},setOf("a","new"),emptySet())
 check(changed.rows("unread").size==3);check(index.rows("all").size==4)
 println("PASS defaults, 10-group cap, numbering, rename/order persistence; all/friend/room/official/unread/custom; 100000 cached switches without row reads")
}
'''
with tempfile.TemporaryDirectory(prefix='groupbar-store-',dir=tmp_root) as td:
 p=Path(td);(p/'Context.kt').write_text(stubs,encoding='utf-8');(p/'Storage.kt').write_text(store,encoding='utf-8');(p/'Test.kt').write_text(main,encoding='utf-8')
 output=p/'classes';output.mkdir()
 cmd=[java,'-Xmx256m','-cp',os.pathsep.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',os.pathsep.join((str(std),str(json))),'-d',str(output),str(source),*map(str,p.glob('*.kt'))]
 subprocess.run(cmd,check=True,timeout=45)
 subprocess.run([java,'-cp',os.pathsep.join((str(output),str(std),str(json))),'t.mma.hooks.items.groupbar.TestKt'],check=True,timeout=15)
