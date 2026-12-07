"""Compile extracted production binding conversion with actual message model; no Gradle."""
from pathlib import Path
import tempfile, subprocess
r=Path(__file__).resolve().parents[1]
s=(r/'app/src/main/java/t/mma/hooks/items/mentionhighlight/MentionHighlightFeature.kt').read_text()
metadata=s[s.index('    private class BindingMembers'):s.index('    private val reentry')]
methods=s[s.index('    private fun messageFromNative'):s.index('    private fun locateBindMethod')]
libs=Path('/tmp/pl-kotlin-libs');std=next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
files={'Main.kt':'''import java.lang.reflect.Field
import java.lang.reflect.Method
import t.mma.hooks.api.model.*
import t.mma.hooks.items.mentionhighlight.MentionHighlightScope
import t.mma.hooks.items.mentionhighlight.MentionBindingLookup
import t.mma.hooks.api.core.WeChatApis
import t.mma.utils.KavaReflector
class Check {
val TAG="test"
fun debugLog(m:()->String){}
'''+metadata+methods+'''
fun convert(v:Any)=messageFromNative(v)
fun size()=bindingMembers.size
fun touch(c:Class<*>)=bindingMethod(c,"missing")
}
open class Native {
 @JvmField var field_msgId=1L
 @JvmField var field_type=1
 @JvmField var field_talker="room@chatroom"
 @JvmField var field_content="hello"
 @JvmField var field_msgSource=""
 @JvmField var field_reserved=""
}
class Child:Native()
class Unknown{@JvmField var field_msgId=2L}
class Getter:Native(){var kind=1;fun getType()=kind;fun getContent()="getter"}
class Broken:Native(){fun getType():Int=error("unavailable")}

fun main(){
 val c=Check();val n=Child()
 fun stored()=WeChatMessage(1,0,1,0,0,0,"room@chatroom","db text","","<reserved/>","",0,"<msgsource><atuserlist>alice</atuserlist></msgsource>","")
 WeChatApis.store.message=stored()
 val a=c.convert(n)!!;check(a.getEffectiveAtUserList()==listOf("alice"));check(a.reserved=="<reserved/>")
 val warm=KavaReflector.lookups
 repeat(3000){n.field_content="new$it";check(c.convert(n)!!.content==n.field_content)}
 check(KavaReflector.lookups==warm)
 val q=WeChatApis.store.queries
 n.field_type=3;check(c.convert(n)==null);check(WeChatApis.store.queries==q)
 n.field_type=1;n.field_talker="friend";check(c.convert(n)==null);check(WeChatApis.store.queries==q)
 n.field_talker="";check(c.convert(n)!!.talker=="room@chatroom");check(WeChatApis.store.queries==q+1)
 n.field_msgId=0;check(c.convert(n)==null);check(WeChatApis.store.queries==q+1)
 check(c.convert(Unknown())!!.content=="db text")
 n.field_msgId=1;n.field_talker="room@chatroom";n.field_type=0x31000031
 n.field_content="<appmsg><title><![CDATA[@alice 对的]]></title><type>57</type><refermsg><content>old</content></refermsg></appmsg>"
 val reply=c.convert(n)!!;check(MentionHighlightScope.accepts(reply,"@alice 对的"))
 check(reply.getEffectiveAtUserList()==listOf("alice"))
 val quoteBody=n.field_content
 for(kind in listOf(49,0x31000031)) {
  n.field_type=kind;n.field_content=quoteBody
  val parses=MentionHighlightScope.subtypeReads
  val queries=WeChatApis.store.queries
  check(c.convert(n)!=null)
  check(MentionHighlightScope.subtypeReads==parses+1)
  check(WeChatApis.store.queries==queries+1)
 }
 val quoteStored=WeChatMessage(1,0,49,0,0,0,"room@chatroom",quoteBody,"","","",0,"","")
 WeChatApis.store.message=quoteStored
 for(body in listOf("", "   ")) {
  n.field_content=body
  val parses=MentionHighlightScope.subtypeReads
  val queries=WeChatApis.store.queries
  check(c.convert(n)!!.content==quoteBody)
  check(MentionHighlightScope.subtypeReads==parses+2)
  check(WeChatApis.store.queries==queries+1)
 }
 n.field_content="<appmsg><title>unknown</title></appmsg>"
 val unknownParses=MentionHighlightScope.subtypeReads
 val unknownQueries=WeChatApis.store.queries
 check(c.convert(n)==null)
 check(MentionHighlightScope.subtypeReads==unknownParses+1)
 check(WeChatApis.store.queries==unknownQueries+1)
 n.field_type=0;n.field_content=quoteBody
 val resolvedParses=MentionHighlightScope.subtypeReads
 check(c.convert(n)!=null)
 check(MentionHighlightScope.subtypeReads==resolvedParses+1)
 n.field_type=49
 WeChatApis.store.message=stored()
 val beforeLink=WeChatApis.store.queries
 n.field_content="<appmsg><title>@alice link</title><type>5</type></appmsg>"
 check(c.convert(n)==null);check(WeChatApis.store.queries==beforeLink)
 n.field_content="";c.convert(n);check(WeChatApis.store.queries==beforeLink+1)
 n.field_type=1;n.field_content="hello"
 WeChatApis.store.message=null;n.field_msgId=1;n.field_talker="room@chatroom"
 check(c.convert(n)!!.content==n.field_content)
 val getter=Getter();check(c.convert(getter)!!.content=="getter")
 getter.kind=3;check(c.convert(getter)==null)
 check(c.convert(Broken())!=null)
 val bytes=Native::class.java.getResourceAsStream("Native.class")!!.readBytes()
 fun isolated():Class<*> = object:ClassLoader(null){fun make()=defineClass("Native",bytes,0,bytes.size)}.make()
 val one=isolated();val two=isolated();check(one!==two)
 check(c.convert(one.getConstructor().newInstance())!=null)
 check(c.convert(two.getConstructor().newInstance())!=null)
 repeat(140){c.touch(isolated())};check(c.size()==128)
 WeChatApis.store.fail=true;check(c.convert(n)!=null)
  WeChatApis.store.fail=false;WeChatApis.store.message=stored()
  n.field_type=1;n.field_talker="room@chatroom";n.field_content="@alice current"
  n.field_msgSource="<msgsource><atuserlist>alice</atuserlist></msgsource>"
  val nativeQueries=WeChatApis.store.queries
  repeat(3000){n.field_content="@alice current$it";val converted=c.convert(n)!!
   check(converted.content==n.field_content);check(converted.getEffectiveAtUserList()==listOf("alice"))
   check(converted.selfWxId=="self")}
  check(WeChatApis.store.queries==nativeQueries)
  // No reused content: both mutations and account/source changes are observed each call.
  n.field_content="edited";n.field_msgSource="<msgsource><atuserlist>bob</atuserlist></msgsource>"
  check(c.convert(n)!!.getEffectiveAtUserList()==listOf("bob"));check(c.convert(n)!!.content=="edited")
  check(WeChatApis.store.queries==nativeQueries)
  n.field_msgSource="";check(c.convert(n)!!.getEffectiveAtUserList()==listOf("alice"))
  check(WeChatApis.store.queries==nativeQueries+1)
  n.field_msgSource="<msgsource/>";n.field_content="";check(c.convert(n)!!.content=="db text")
  check(WeChatApis.store.queries==nativeQueries+2)
  n.field_content="@alice current";n.field_msgSource="<msgsource/>"
  val incompleteQueries=WeChatApis.store.queries
  check(c.convert(n)!=null);check(WeChatApis.store.queries==incompleteQueries+1)
  n.field_msgSource="   ";check(c.convert(n)!!.getEffectiveAtUserList()==listOf("alice"))
  check(WeChatApis.store.queries==incompleteQueries+2)
  var loads=0
  val nativeNames=MentionBindingLookup.fallbackNames(listOf("alice","alice","bob"),true){loads++;it}
  check(nativeNames.isEmpty());check(loads==0)
  val fallback=MentionBindingLookup.fallbackNames(listOf("alice","alice","bob"),false){loads++;it}
  check(loads==2);check(fallback.keys.toList()==listOf("alice","bob"))
  MentionBindingLookup.fallbackNames(listOf("alice"),false){loads++;"changed"}
  check(loads==3) // No TTL / cross-binding negative cache.
  println("PASS demand: 3000 complete native conversions = zero DB; edited/source mutation fresh; blank fields enrich; native ranges zero nickname calls; repeated member loads once per call")
 println("PASS: 3000 warm conversions no lookup; mutable/inherited fields, blank metadata DB enrichment, ineligible skip, unknown fallback, unavailable/failing store")
}
''','Api.kt':'''package t.mma.hooks.api.core
import t.mma.hooks.api.model.WeChatMessage
object WeChatApis {
 val store=Store()
 fun messageStore()=store
 fun account()=Account()
 class Account{fun selfWxId()="self"}
 fun chatPage()=Page()
 class Page{fun currentTalker()="fallback@chatroom"}
 class Store{var queries=0;var message:WeChatMessage?=null;var fail=false
 fun getMessageById(id:Long):WeChatMessage?{queries++;if(fail)error("db");return message}}
}
''','Reflect.kt':'''package t.mma.utils
import java.lang.reflect.*
object KavaReflector {
 var lookups=0
 fun findMethod(c:Class<*>,n:String):Method?{lookups++;return c.declaredMethods.firstOrNull{it.name==n&&it.parameterCount==0}?:c.methods.firstOrNull{it.name==n&&it.parameterCount==0}}
 fun findDeclaredField(c:Class<*>,n:String):Field?{lookups++;return c.declaredFields.firstOrNull{it.name==n}}
 fun invoke(m:Method?,v:Any):Any?=runCatching{m?.isAccessible=true;m?.invoke(v)}.getOrNull()
 fun readField(f:Field,v:Any):Any?=runCatching{f.isAccessible=true;f.get(v)}.getOrNull()
}
'''}
with tempfile.TemporaryDirectory() as td:
 p=Path(td)
 for n,v in files.items():(p/n).write_text(v)
 model=[r/'app/src/main/java/t/mma/hooks/api/model'/n for n in ['WeChatMessage.kt','WeChatMessageTypes.kt','WeChatParsedMessage.kt']]
 scope=(r/'app/src/main/java/t/mma/hooks/items/mentionhighlight/MentionHighlightScope.kt').read_text()
 scope=scope.replace('internal object MentionHighlightScope {', 'internal object MentionHighlightScope {\n var subtypeReads=0')
 old='fun knownAppSubtype(content: String): Int? =' + chr(10)
 assert scope.count(old)==1
 scope=scope.replace(old, 'fun knownAppSubtype(content: String): Int? { subtypeReads++; return ')
 end='            .toIntOrNull()?.takeIf { it > 0 }'
 assert scope.count(end)==1
 scope=scope.replace(end,end+'\n    }')
 (p/'Scope.kt').write_text(scope)
 jar=p/'check.jar'
 subprocess.run(['java','-Xmx256m','-cp',':'.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(jar),*[str(p/n) for n in files],*map(str,model),str(p/"Scope.kt"),str(r/"app/src/main/java/t/mma/hooks/items/mentionhighlight/MentionBindingLookup.kt")],check=True,timeout=60)
 subprocess.run(['java','-cp',f'{jar}:{std}','MainKt'],check=True,timeout=15)
