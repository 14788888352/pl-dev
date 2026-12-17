"""Execute the production outgoing observer with synthetic host messages; no device/network sends."""
import ast
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
# Reuse the lifecycle harness's host contract, not its test body or production implementation.
tree = ast.parse((root / 'scripts/test_hidden_at_owner.py').read_text(encoding='utf-8'))
import os, shutil

def kotlin_tools(root):
    tool = next((p / '.toolchain' for p in (root, *root.parents) if (p / '.toolchain').is_dir()), None)
    configured = os.environ.get('KOTLIN_LIB_DIR')
    if configured:
        lib = Path(configured)
    elif Path('/tmp/pl-kotlin-libs').is_dir():
        lib = Path('/tmp/pl-kotlin-libs')
    elif tool:
        lib = next((tool / 'gradle-home/wrapper/dists/gradle').glob('*/gradle-*/lib'))
    else:
        raise FileNotFoundError('Set KOTLIN_LIB_DIR to cached Kotlin compiler dependencies')
    java = (str(Path(os.environ['JAVA_HOME']) / 'bin' / ('java.exe' if os.name == 'nt' else 'java'))
            if os.environ.get('JAVA_HOME') else None)
    java = java or (str(tool / 'jdk-21.0.13+9/bin' / ('java.exe' if os.name == 'nt' else 'java')) if tool else shutil.which('java'))
    return java, lib, next(lib.glob('kotlin-stdlib-[0-9]*.jar'))

fixtures = next(ast.literal_eval(node.value) for node in tree.body
                if isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'fixtures' for t in node.targets))
fixtures['Utils.kt'] = '''package t.mma.utils
object HLog {fun e(s:String,t:Throwable) {}}
class Host {fun U(x:Host)=true;fun a(x:Any)="";fun insert(x:Any)=1L
 companion object {@JvmStatic fun W(x:Host)=true}}
class Message(val talker:String="room@chatroom",val content:String="#aa hello",private val type:Int=1,val direction:Int=1,var id:Long=0L) {
 @JvmField var G=""
 @JvmField var field_isSend=direction
 fun N0()=talker;fun O0()=talker;fun j()=content;fun getType()=type;fun z0()=direction;fun getMsgId()=id
 fun r3(value:String){G=value}
}
object KavaReflector {
 fun loadClass(n:String,c:ClassLoader):Class<*>?=Host::class.java
 fun findMethodRecursive(c:Class<*>,n:String,vararg p:Class<*>):java.lang.reflect.Method?=c.methods.firstOrNull {it.name==n&&it.parameterCount==p.size}
 fun invokeOrThrow(m:java.lang.reflect.Method,o:Any,vararg args:Any?):Any?=m.invoke(o,*args)
 fun findFieldRecursive(c:Class<*>,n:String)=c.getField(n)
 fun readField(f:java.lang.reflect.Field,o:Any):Any?=f.get(o)
 fun isAbstract(m:java.lang.reflect.Method)=false
 fun isStatic(m:java.lang.reflect.Method)=java.lang.reflect.Modifier.isStatic(m.modifiers)
}
'''
fixtures['Outgoing.kt'] = '''package t.mma.hooks.api.message
object OutgoingAtMessageHook {
  data class HostProfile(val talkerName:String="N0",val directionName:String="z0",val directionIsField:Boolean=false,
   val routeName:String="U",val sourceOwner:String="vu1.d1",val sourceName:String="a",val routeStatic:Boolean?=null,
   val sourceUsesMessageFieldFallback:Boolean=false)
  var use80=false
  fun hostProfile(c:t.mma.hooks.core.FeatureContext)=if(use80) HostProfile("O0","field_isSend",true,"W","aw1.d1","a",true,true) else HostProfile()
  fun readDirection(m:Any,p:HostProfile):Int?=runCatching {
  val value=if(p.directionIsField)m.javaClass.getField(p.directionName).get(m) else m.javaClass.getMethod(p.directionName).invoke(m)
  (value as? Number)?.toInt()
  }.getOrNull()
  fun locateSource(c:t.mma.hooks.core.FeatureContext,p:HostProfile,m:Class<*>)=t.mma.utils.Host::class.java.getDeclaredMethod("a",Any::class.java)
 interface Observer {fun before(p:de.robv.android.xposed.XC_MethodHook.MethodHookParam);fun after(p:de.robv.android.xposed.XC_MethodHook.MethodHookParam)}
 var observer:Observer?=null
 fun locate(c:t.mma.hooks.core.FeatureContext)=t.mma.utils.Host::class.java.getDeclaredMethod("insert",Any::class.java)
 fun register(m:java.lang.reflect.Method,k:String,o:Observer):java.io.Closeable {observer=o;return java.io.Closeable {observer=null}}
}
'''
fixtures['Core.kt'] = fixtures['Core.kt'].replace(' calls++;if(calls==failAt)', ' callbacks+=c;calls++;if(calls==failAt)').replace(
    ' val handles=mutableListOf<de.robv.android.xposed.XC_MethodHook.Unhook>();',
    ' val callbacks=mutableListOf<de.robv.android.xposed.XC_MethodHook>();val handles=mutableListOf<de.robv.android.xposed.XC_MethodHook.Unhook>();')
fixtures['Apis.kt'] = '''package t.mma.hooks.api.core
import t.mma.utils.Message
import t.mma.hooks.api.message.OutgoingAtMessageHook as Out
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
object WeChatApis {fun contact()=Contact();fun messages():Messages?=Messages()}
class Contact {fun account():Account?=Account();fun contacts():Contacts?=Contacts();fun chatrooms()=Chatrooms()}
class Account {fun selfWxId()=State.self}
class ContactProfile(val wxId:String,val nickname:String="",val avatarUrl:String="",val avatarBackupUrl:String="")
class Chatrooms {fun getMemberIds(t:String):List<String>?=null}
object State {
 var self="self";var members=listOf("self","alice","bob","bob");var queries=0;var nameQueries=0
 var failNames=false;var canSend=true;var result=42L;var sends=0;var xml="";var replacement:Message?=null
}
class Contacts {
 fun getGroupMemberIds(t:String):List<String>{State.queries++;return State.members}
 fun getGroupMemberDisplayName(t:String,i:String):String{State.nameQueries++;if(State.failNames)error("name lookup");return i}
 fun getDisplayName(i:String):String{State.nameQueries++;if(State.failNames)error("name lookup");return i}
 fun getGroupMemberRoomDisplayNames(t:String)=emptyMap<String,String>()
 fun getContactsByIds(ids:List<String>)=ids.map{ContactProfile(it)}
}
class Messages {
 fun canSendXml()=State.canSend
 fun sendAppMsgXmlWithLocalId(t:String,x:String):Long {
  State.sends++;State.xml=x
  val msg=Message(t,"replacement",0x31000031,1,State.result);State.replacement=msg
  val p=MethodHookParam();p.args=arrayOf(msg);Out.observer!!.before(p)
  if(p.result==null)p.result=State.result
  Out.observer!!.after(p)
  return (p.result as Number).toLong()
 }
}
'''
fixtures['Test.kt'] = '''package t.mma.hooks.items.hiddenat
import t.mma.hooks.core.*
import t.mma.preferences.HchatStorage as Store
import t.mma.hooks.api.message.OutgoingAtMessageHook as Out
import t.mma.hooks.api.core.State
import t.mma.utils.Message
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
fun main() {
 val profileMessage=Message(direction=1).also{it.field_isSend=0}
 Out.use80=false
 check(Out.readDirection(profileMessage,Out.hostProfile(FeatureContext()))==1)
 Out.use80=true
 check(Out.readDirection(profileMessage,Out.hostProfile(FeatureContext()))==0)
  Out.use80=true
  Store.prefs=android.content.Prefs().also{it.enabled=false}
 Store.allPrefs=android.content.Prefs().also{it.enabled=true}
 val runtime=HiddenAtRuntime(FeatureContext());runtime.install();check(DexInstallScheduler.tickets.last().run()==true)
 fun send(msg:Message):MethodHookParam {val p=MethodHookParam();p.args=arrayOf(msg);Out.observer!!.before(p);return p}
 check(send(Message()).result==42L)
 check(State.queries==1&&State.nameQueries==0&&State.sends==1)
 check(State.xml.contains("<title>hello</title>")&&!State.xml.contains("#aa"))
 check(HiddenAtText.users(State.replacement!!.G.toByteArray(),"self")==listOf("alice","bob"))
  State.replacement!!.r3("<msgsource><bizflag>1</bizflag></msgsource>")
  val source=MethodHookParam();source.args=arrayOf(State.replacement);source.result="<msgsource><native>ignored</native></msgsource>"
  HookRegistry.callbacks.last().afterHookedMethod(source)
  check(source.result=="") // Force d4.doScene through oa.a(G), which preserves atuserlist-bearing input.
  check(State.replacement!!.G.contains("<bizflag>1</bizflag>"))
  check(HiddenAtText.users(State.replacement!!.G.toByteArray(),"")==listOf("alice","bob"))
 val unrelated=MethodHookParam();unrelated.args=arrayOf(Message(type=0x31000031,id=99));unrelated.result="unchanged"
 HookRegistry.callbacks.last().afterHookedMethod(unrelated);check(unrelated.result=="unchanged")
 for(msg in listOf(Message(talker="friend"),Message(direction=0),Message(type=49),Message(content="#aabb"),Message(content="prefix #aa")))check(send(msg).result==null)
 check(State.queries==1&&State.sends==1)
 Store.allPrefs.command="#notify";Store.allPrefs.toggle(true,"command")
 check(send(Message(content="#aa hello")).result==null)
 check(send(Message(content="#notify <hello>&")).result==42L&&State.xml.contains("&lt;hello&gt;&amp;"))
 State.members=(1..700).map{"user$it"}+"self";check(send(Message(content="#notify")).result==42L)
 check(HiddenAtText.users(State.replacement!!.G.toByteArray(),"").size==499)
 State.self="";val before=State.sends;check(send(Message(content="#notify")).result==null&&State.sends==before)
 State.self="self";State.members=emptyList();check(send(Message(content="#notify")).result==null)
 State.members=listOf("alice");State.canSend=false;check(send(Message(content="#notify")).result==null)
 State.canSend=true;State.result=-1L;check(send(Message(content="#notify")).result==null)
 Store.prefs.toggle(true);Store.allPrefs.toggle(false)
 val hidden=Message(content="@alice\u2005hello").also{it.G="<msgsource><atuserlist>alice</atuserlist></msgsource>"}
 State.result=42L;check(send(hidden).result==42L)
 check(send(Message(content="#notify")).result==null)
 // Explicit member sends must use the same production Type57 observer/pending source path.
  Store.prefs.toggle(false);Store.allPrefs.toggle(true)
  check(DexInstallScheduler.tickets.last().run()==true)
   val beforeDisabled=State.sends
  check(!runtime.sendSelected("room@chatroom","manual",listOf("alice"))&&State.sends==beforeDisabled)
  Store.prefs.toggle(true);Store.allPrefs.toggle(false);State.result=42L
  val selected=listOf("bob","alice")
  check(runtime.sendSelected("room@chatroom","selected text",selected))
  check(State.xml.contains("<title>selected text</title>")&&!State.xml.contains("#aa"))
  check(HiddenAtText.users(State.replacement!!.G.toByteArray(),"")==selected)
   State.replacement!!.r3("<msgsource><bizflag>1</bizflag><atuserlist>old</atuserlist></msgsource>")
   val selectedSource=MethodHookParam();selectedSource.args=arrayOf(State.replacement);selectedSource.result="<msgsource><native>ignored</native></msgsource>"
   HookRegistry.callbacks.last().afterHookedMethod(selectedSource)
   check(selectedSource.result=="")
   check(State.replacement!!.G.contains("<bizflag>1</bizflag>"))
   check(HiddenAtText.users(State.replacement!!.G.toByteArray(),"")==selected)
  // Empty and whitespace-only bodies are real sends, with a single invisible transport title.
  for(blank in listOf("", " ", "\\t\\r\\n\\u2003")) {
   check(runtime.sendSelected("room@chatroom",blank,selected))
   check(State.xml.contains("<title>\\u200B</title>")&&State.xml.contains("<type>57</type>"))
   check(HiddenAtText.users(State.xml.toByteArray(),"")==selected)
   check(HiddenAtText.users(State.replacement!!.G.toByteArray(),"")==selected)
    State.replacement!!.r3("<msgsource><bizflag>1</bizflag></msgsource>")
    val reminder=MethodHookParam();reminder.args=arrayOf(State.replacement);reminder.result="<msgsource><native>ignored</native></msgsource>"
    HookRegistry.callbacks.last().afterHookedMethod(reminder)
    check(reminder.result=="")
    check(HiddenAtText.users(State.replacement!!.G.toByteArray(),"")==selected)
    check(State.replacement!!.G.contains("<bizflag>1</bizflag>"))
  }
  val meaningful=" \\t正文<&>\\r\\n尾巴 "
  check(runtime.sendSelected("room@chatroom",meaningful,selected))
  check(State.xml.contains("<title> \\t正文&lt;&amp;&gt;\\r\\n尾巴 </title>"))
  val attempts=State.sends
  for(invalid in listOf(emptyList(),listOf("self"),listOf("alice","alice"),listOf("notify@all"),listOf("bad,id"),listOf("room@chatroom"),(1..500).map{"u$it"})) check(!runtime.sendSelected("room@chatroom","manual",invalid))
  check(!runtime.sendSelected("friend","manual",selected));check(!runtime.sendSelected("friend","",selected))
   check(!runtime.sendSelected("room@chatroom","",listOf("alice","alice")))
   check(!runtime.sendSelected("room@chatroom"," ",listOf("bad,id")))
  State.self="";check(!runtime.sendSelected("room@chatroom","manual",selected));check(!runtime.sendSelected("room@chatroom","",selected));State.self="self"
  State.canSend=false;check(!runtime.sendSelected("room@chatroom","manual",selected));State.canSend=true
  State.result=-1L;check(!runtime.sendSelected("room@chatroom","manual",selected));State.result=42L
  check(State.sends==attempts+1)
  Store.prefs.toggle(false);Store.allPrefs.toggle(true);val noHiddenSends=State.sends
  check(!runtime.sendSelected("room@chatroom","manual",selected)&&State.sends==noHiddenSends)
  runtime.destroy();check(Out.observer==null)
 println("PASS production observer: independent switches, command refresh, group/type/direction scope, 499 recipients, XML escaping, local/source propagation, unrelated-source isolation, fallback, original hidden mention, real sendSelected empty/whitespace Type57 XML + local/uplink selected users + meaningful whitespace bytes")
}
'''
import os
report = root / 'build/reports/mention-all-pipeline'
report.mkdir(parents=True, exist_ok=True)
with tempfile.TemporaryDirectory(dir=report) as td:
    tmp = Path(td)
    for name, text in fixtures.items():
        (tmp / name).write_text(text,encoding='utf-8')
    java, lib, stdlib = kotlin_tools(root)
    production = root / 'app/src/main/java/t/mma/hooks/items'
    hidden = production / 'hiddenat'
    sources = [hidden / 'HiddenAtFeature.kt', hidden / 'HiddenAtState.kt', hidden / 'HiddenAtText.kt',
               production / 'mentionall/MentionAllSettings.kt', production / 'mentionall/MentionAllCommand.kt',
               root / 'app/src/main/java/t/mma/hooks/items/mentionextension/MentionMemberDirectory.kt']
    jar = tmp / 'test.jar'
    subprocess.run([str(java), '-Xmx512m', '-cp', str(lib / '*'),
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                    '-classpath', str(stdlib), '-d', str(jar), *map(str, sources), *map(str, tmp.glob('*.kt'))],
                   check=True, timeout=120)
    subprocess.run([str(java), '-cp', os.pathsep.join((str(jar), str(stdlib))),
                    't.mma.hooks.items.hiddenat.TestKt'], check=True, timeout=30)
