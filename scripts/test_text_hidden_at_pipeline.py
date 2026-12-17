"""Run production hidden-at text-card/runtime regressions with an XML-aware synthetic host.

The existing harnesses are parsed as AST data, never imported or executed.
No Gradle, device, or network sends; compiler artifacts live in a temporary directory.
"""
import ast
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
owner_tree = ast.parse((root / 'scripts/test_hidden_at_owner.py').read_text(encoding='utf-8'))
pipeline_tree = ast.parse((root / 'scripts/test_mention_all_pipeline.py').read_text(encoding='utf-8'))
fixtures = next(ast.literal_eval(node.value) for node in owner_tree.body
                if isinstance(node, ast.Assign)
                and any(isinstance(t, ast.Name) and t.id == 'fixtures' for t in node.targets))
# Reuse only literal host contracts, not either harness's top-level test runner.
for node in pipeline_tree.body:
    if not isinstance(node, ast.Assign) or not isinstance(node.value, ast.Constant):
        continue
    for target in node.targets:
        if (isinstance(target, ast.Subscript) and isinstance(target.value, ast.Name)
                and target.value.id == 'fixtures' and isinstance(target.slice, ast.Constant)
                and target.slice.value in ('Utils.kt', 'Outgoing.kt', 'Apis.kt')):
            fixtures[target.slice.value] = ast.literal_eval(node.value)

fixtures['Core.kt'] = fixtures['Core.kt'].replace(
    ' calls++;if(calls==failAt)', ' callbacks+=c;calls++;if(calls==failAt)').replace(
    ' val handles=mutableListOf<de.robv.android.xposed.XC_MethodHook.Unhook>();',
    ' val callbacks=mutableListOf<de.robv.android.xposed.XC_MethodHook>();val handles=mutableListOf<de.robv.android.xposed.XC_MethodHook.Unhook>();')
fixtures['Android.kt'] = r'''package android.content
open class Context
interface SharedPreferences {
 fun getString(k:String,d:String?):String?
 fun getBoolean(k:String,d:Boolean):Boolean
 fun edit():Editor
 interface Editor {fun putBoolean(k:String,v:Boolean):Editor;fun apply()}
 fun registerOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener)
 fun unregisterOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener)
 fun interface OnSharedPreferenceChangeListener {fun onSharedPreferenceChanged(p:SharedPreferences,k:String?)}
}
class Prefs:SharedPreferences {
 var enabled=false;var textEnabled=false;var command="#aa";var applies=0
 val listeners=mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
 val snapshots=mutableListOf<Pair<Boolean,Boolean>>()
 override fun getString(k:String,d:String?)=command
 override fun getBoolean(k:String,d:Boolean)=when(k){"enable"->enabled;"text_enable"->textEnabled;else->d}
 override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners+=l}
 override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners-=l}
 // FastKV 3.0.1 puts are immediately observable; each listener is posted separately.
 // apply() does not provide a dual-key transaction.
 val notifications=mutableListOf<()->Unit>()
 override fun edit()=object:SharedPreferences.Editor {
  override fun putBoolean(k:String,v:Boolean):SharedPreferences.Editor {
   when(k){"enable"->enabled=v;"text_enable"->textEnabled=v}
   snapshots+=enabled to textEnabled
   listeners.toList().forEach{listener->notifications+={listener.onSharedPreferenceChanged(this@Prefs,k)}}
   return this
  }
  override fun apply(){applies++}
 }
 fun drain(){while(notifications.isNotEmpty())notifications.removeAt(0).invoke()}
 fun toggle(v:Boolean,key:String="enable"){edit().putBoolean(key,v).apply();drain()}
 fun restore(original:Boolean,text:Boolean){enabled=original;textEnabled=text;listeners.toList().forEach{listener->notifications+={listener.onSharedPreferenceChanged(this,null)}};drain()}
}
'''
fixtures['Clock.kt'] = '''package android.os
object SystemClock {var now=0L;fun elapsedRealtime()=now}
'''
fixtures['Utils.kt'] = fixtures['Utils.kt'].replace(
    'private val type:Int=1', '@JvmField var type:Int=1').replace(
    'fun r3(value:String){G=value}',
    '''var setterCalls=0
 fun r3(value:String){
  setterCalls++
  val reentrant=t.mma.hooks.api.core.State.onSetter;t.mma.hooks.api.core.State.onSetter=null;reentrant?.invoke(this)
  when(t.mma.hooks.api.core.State.setterMode){"throw"->error("setter failure");"noop"->Unit;"noop-clobbered"->{G="<msgsource><host>changed-before-noop</host></msgsource>"};else->G=value}
  }''')
fixtures['Utils.kt'] = fixtures['Utils.kt'].replace('fun z0()=direction', 'fun z0()=talker')
fixtures['Apis.kt'] = r'''package t.mma.hooks.api.core
import t.mma.utils.Message
import t.mma.hooks.api.message.OutgoingAtMessageHook as Out
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import org.w3c.dom.Element
import t.mma.hooks.core.HookRegistry
object WeChatApis {fun contact()=Contact();fun messages():Messages?=Messages()}
class Contact {fun account():Account?=Account();fun contacts():Contacts?=Contacts();fun chatrooms()=Chatrooms()}
class Account {fun selfWxId()=State.self}
class ContactProfile(val wxId:String,val nickname:String="",val avatarUrl:String="",val avatarBackupUrl:String="")
class Chatrooms {fun getMemberIds(t:String):List<String>?=null}
data class ParsedApp(val type:Int,val title:String,val des:String,val content:String)
object AppXml {
 fun parse(xml:String):ParsedApp {
  val factory=javax.xml.parsers.DocumentBuilderFactory.newInstance()
  factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true)
  val document=factory.newDocumentBuilder().parse(org.xml.sax.InputSource(java.io.StringReader(xml)))
  val app=document.getElementsByTagName("appmsg").item(0) as Element
  fun direct(tag:String):String {
   val children=(0 until app.childNodes.length).map{app.childNodes.item(it)}.filterIsInstance<Element>().filter{it.tagName==tag}
   check(children.size<=1){"duplicate direct appmsg node: $tag"}
   return children.firstOrNull()?.textContent.orEmpty()
  }
  return ParsedApp(direct("type").toInt(),direct("title"),direct("des"),direct("content"))
 }
}
object State {
 var self="self";var members=listOf("self","alice","bob","bob");var queries=0;var nameQueries=0
 var canSend=true;var sends=0;var inserted=0;var nextId=100L;var forcedResult:Long?=null
 var xml="";var replacement:Message?=null;var localResult:Long?=null;var routeResult:Any?=null
 var forcedRaw:Int?=null;var afterRaw:Int?=null;var setterMode="write";var forcedSource:String?=null
 var initialSource="";var duringSend:((Message)->Unit)?=null;var onSetter:((Message)->Unit)?=null
}
class Contacts {
 fun getGroupMemberIds(t:String):List<String>{State.queries++;return State.members}
 fun getGroupMemberDisplayName(t:String,i:String):String{State.nameQueries++;return i}
 fun getDisplayName(i:String):String{State.nameQueries++;return i}
 fun getGroupMemberRoomDisplayNames(t:String)=emptyMap<String,String>()
 fun getContactsByIds(ids:List<String>)=ids.map{ContactProfile(it)}
}
class Messages {
 fun canSendXml()=State.canSend
 fun sendAppMsgXmlWithLocalId(t:String,x:String):Long {
  State.sends++;State.xml=x
  // Parse the actual production XML: escaped title text cannot choose the carrier.
  val app=AppXml.parse(x)
  val raw=State.forcedRaw?:when(app.type){1->0x01000031;57->0x31000031;else->error("unexpected appmsg subtype")}
  val id=State.forcedResult?:State.nextId++
  // M.p12 is copied into G before Bb in the verified native path. Preserve its exact bytes.
  val rootSource=x.substring(x.indexOf("<msgsource>"),x.lastIndexOf("</msgsource>")+"</msgsource>".length)
  val initial=State.forcedSource?:if(app.type==1)rootSource else "<msgsource><native>local</native><atuserlist>old</atuserlist></msgsource>"
  val msg=Message(t,x,raw,1,id).also{it.G=initial}
  State.initialSource=initial;State.replacement=msg
  val route=MethodHookParam();route.result=true
  HookRegistry.callbacks[HookRegistry.callbacks.size-2].beforeHookedMethod(route)
  State.routeResult=route.result
  val nested=State.duringSend;State.duringSend=null;nested?.invoke(msg)
  val p=MethodHookParam();p.args=arrayOf(msg);Out.observer!!.before(p)
  if(p.result==null){p.result=id;if(id>0)State.inserted++}
  State.localResult=(p.result as Number).toLong()
  State.afterRaw?.let{msg.type=it}
  Out.observer!!.after(p)
  return (p.result as Number).toLong()
 }
}
'''
fixtures['Test.kt'] = r'''package t.mma.hooks.items.hiddenat
import android.os.SystemClock
import t.mma.hooks.core.*
import t.mma.preferences.HchatStorage as Store
import t.mma.hooks.api.message.OutgoingAtMessageHook as Out
import t.mma.hooks.api.core.State
import t.mma.hooks.api.core.AppXml
import t.mma.utils.Message
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
private var assertions=0
private fun expect(value:Boolean,label:String){assertions++;check(value){label}}
private fun users(source:String)=HiddenAtText.users(source.toByteArray(Charsets.UTF_8),"")
private fun sourceFor(vararg ids:String)="<msgsource><bizflag>original</bizflag><atuserlist>${ids.joinToString(",")}</atuserlist></msgsource>"
fun main() {
 val context=FeatureContext()
 Out.use80=true
 Store.prefs=android.content.Prefs();Store.allPrefs=android.content.Prefs()
 val prefs=Store.prefs
 HiddenAtSettings.setEnabled(context.hostContext(),true,true)
 expect(!prefs.enabled&&prefs.textEnabled&&prefs.applies==1,"text mode clears original before enabling text")
 expect(prefs.snapshots.none{it.first&&it.second},"FastKV immediate puts never expose two enabled modes")
 prefs.drain()
 val runtime=HiddenAtRuntime(context);runtime.install()
 expect(DexInstallScheduler.tickets.last().run()==true,"runtime installs")
 fun send(message:Message):MethodHookParam {
  val p=MethodHookParam();p.args=arrayOf(message);Out.observer!!.before(p);Out.observer!!.after(p);return p
 }
  fun native(text:String="@alice\u2005hello",source:String=sourceFor("alice"),type:Int=1,talker:String="room@chatroom",direction:Int=1)=
   Message(talker,text,type,direction).also{it.G=source;it.field_isSend=direction}
  fun uplink(message:Message,source:String="<msgsource><bizflag>uplink</bizflag><atuserlist>old</atuserlist></msgsource>"):String {
   val p=MethodHookParam();p.args=arrayOf(message);p.result=source;HookRegistry.callbacks.last().afterHookedMethod(p)
   // 8.0.80 returns empty from aw1.d1.a after updating G, so d4.doScene uses oa.a(G).
   return if(p.result=="")message.G else p.result as String
 }
  fun verifiedReplacement(expectedType:Int,expectedUsers:List<String>) {
  val msg=State.replacement!!
  expect(msg.getType()==expectedType,"exact database carrier type")
  expect(msg.setterCalls==1&&users(msg.G)==expectedUsers,"r3 wrote and verified local recipient list")
  expect(if(expectedType==0x01000031)msg.G==HiddenAtSource.merge(State.initialSource,expectedUsers) else msg.G.contains("<native>local</native>")&&!msg.G.contains(">old<"),
   "text keeps p12 metadata with normalized atuserlist; legacy retains native nodes and replaces old list")
  expect(State.routeResult==false,"only replacement takes synchronous AppMsg route")
  val source=uplink(msg)
   expect(users(source)==expectedUsers&&source==msg.G,
    "pending identity binds local ID and preserves original G through oa.a fallback: expected=$expectedUsers actual=${users(source)} source=$source G=${msg.G}")
   expect(uplink(msg,source)==source,"uplink retry is non-consuming and idempotent")
  }
   fun failedFallbackWriteKeepsProviderResult(mode:String) {
    val msg=State.replacement!!
     val original=msg.G
     msg.G="<msgsource><native>provider-before-write</native></msgsource>"
     val nativeResult="<msgsource><provider>native-default</provider></msgsource>"
    State.setterMode=mode
   val p=MethodHookParam();p.args=arrayOf(msg);p.result=nativeResult
   HookRegistry.callbacks.last().afterHookedMethod(p)
   expect(p.result==nativeResult,"fallback write mode=$mode preserves original provider result on failure")
    msg.G=original
    State.setterMode="write"
  }
 val selected=listOf("bob","alice")
 val untouched="<msgsource><bizflag>untouched</bizflag></msgsource>"
 // Independent snapshot of the pre-feature Type57 builder, with explicit byte-for-byte expectations.
 fun oldXml(title:String,source:String)="<msg><appmsg><title>"+
  title.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")+"</title><type>57</type></appmsg>"+source+"</msg>"
 for(body in listOf("", "\u200B", " \t<&>\r\n尾巴 ", "emoji 👨‍👩‍👧‍👦", "<type>1</type>")) {
  val src=sourceFor("alice","bob")
  expect(HiddenAtText.xml(body,src)==oldXml(body,src),"default Type57 XML equals pre-feature bytes")
  expect(HiddenAtText.xml(body,src,57)==oldXml(body,src),"explicit Type57 XML equals pre-feature bytes")
 }
 val retained=HiddenAtSource.merge("<msgsource><native>local</native><atuserlist>old</atuserlist></msgsource>",selected)
 expect(retained.contains("<native>local</native>")&&users(retained)==selected,"source helper keeps unrelated native metadata")
  fun nestedPassthrough(textCard:Boolean) {
   HiddenAtSettings.setEnabled(context.hostContext(),textCard,true);prefs.drain()
   val expectedRaw=if(textCard)0x01000031 else 0x31000031
    val nestedProbe:(Message)->Unit={owner->
   val differentRaw=listOf(1,47,49,57,if(textCard)0x31000031 else 0x01000031)
   val probes=differentRaw.mapIndexed{index,raw->Message(owner.talker,"other",raw,1,owner.id*100+index+10000)}+
    listOf(Message("different@chatroom","other",expectedRaw,1,owner.id*100+10010),
     Message(owner.talker,"incoming",expectedRaw,0,owner.id*100+10011))
   for(probe in probes) {
    probe.G="<msgsource><other>untouched</other><atuserlist>someone-else</atuserlist></msgsource>"
    val source=probe.G
    val param=MethodHookParam();param.args=arrayOf(probe)
    Out.observer!!.before(param)
    expect(param.result==null&&probe.G==source&&probe.setterCalls==0,"nested unowned type/group/direction before is untouched")
    param.result=probe.id;Out.observer!!.after(param)
    expect(param.result==probe.id&&probe.G==source&&probe.setterCalls==0,"nested unowned type/group/direction after leaves native result and G unchanged")
     val oldAssociation=!textCard&&probe.talker==owner.talker&&probe.direction==1&&(probe.getType() and 0xffff)==49&&
      (probe.getType()==0x01000031||probe.getType()==0x31000031)
    expect(if(oldAssociation)users(uplink(probe))==selected else uplink(probe,untouched)==untouched,
     "text isolates nested pending; original Type57 keeps its baseline low16 AppMsg after rule")
   }
   if(textCard) {
    // The wrong object has every scalar field, including the real local ID, but has no before ownership.
    val orphan=Message(owner.talker,"orphan",expectedRaw,1,owner.id).also{it.G=owner.G}
    val afterOnly=MethodHookParam();afterOnly.args=arrayOf(orphan);afterOnly.result=owner.id
    Out.observer!!.after(afterOnly)
    expect(afterOnly.result==owner.id&&orphan.setterCalls==0&&orphan.G==owner.G,"after-only object remains unmodified")
    expect(uplink(orphan,untouched)==untouched,"same type/talker/localId object without before proof cannot bind pending")
    // A second text card in the same call scope has a different pre-existing p12 source.
    val otherCard=Message(owner.talker,"other text card",expectedRaw,1,owner.id*100+10012)
     .also{it.G="<msgsource><other>another-text-card</other><atuserlist>unrelated</atuserlist></msgsource>"}
    val differentSource=otherCard.G;val card=MethodHookParam();card.args=arrayOf(otherCard)
    Out.observer!!.before(card);expect(card.result==null&&otherCard.setterCalls==0&&otherCard.G==differentSource,"same raw card with different source is not owned")
    card.result=otherCard.id;Out.observer!!.after(card)
    expect(card.result==otherCard.id&&otherCard.G==differentSource&&uplink(otherCard,untouched)==untouched,"same raw unrelated source after remains isolated")
    State.onSetter={writing->
     // r3 synchronously re-enters another observer before the first call returns.
     val reentrant=Message(writing.talker,"same source reentrant card",expectedRaw,1,writing.id*100+10013).also{it.G=writing.G}
     val source=reentrant.G;val p=MethodHookParam();p.args=arrayOf(reentrant)
     Out.observer!!.before(p)
     expect(p.result==null&&reentrant.G==source&&reentrant.setterCalls==0,"text object is reserved before setter re-entry")
     p.result=reentrant.id;Out.observer!!.after(p)
     expect(p.result==reentrant.id&&reentrant.G==source&&uplink(reentrant,untouched)==untouched,"setter-reentrant same source card never gets pending")
    }
   }
  }
  val directionCalls=State.sends
  val fieldSelected=native(direction=0).also{it.field_isSend=1}
  val fieldSelectedResult=send(fieldSelected).result as? Long
  expect(fieldSelectedResult==State.replacement!!.id&&State.sends==directionCalls+1,
   "8.0.80 field_isSend selects outbound send even though z0 returns String")
  val fieldRejected=native(direction=1).also{it.field_isSend=0}
  val beforeFieldRejected=State.sends
   expect(send(fieldRejected).result==null&&State.sends==beforeFieldRejected,
    "8.0.80 field_isSend rejects inbound message even when legacy direction accessor differs")
    val sends=State.sends
    State.duringSend=nestedProbe
    val nestedSent=runtime.sendSelected("room@chatroom","nested carrier isolation",selected,textCard)
    expect(nestedSent,"owned carrier still sends around nested native insertions textCard=$textCard sends=${State.sends} local=${State.localResult} next=${State.nextId} setter=${State.replacement?.setterCalls} route=${State.routeResult}")
   expect(State.sends==sends+1&&State.onSetter==null,"nested probes do not recursively send replacements: sends=$sends->${State.sends}, setter=${State.onSetter!=null}")
    verifiedReplacement(expectedRaw,selected)
  }
 nestedPassthrough(true)
 nestedPassthrough(false)
 HiddenAtSettings.setEnabled(context.hostContext(),true,true);prefs.drain()
 val literal="<&> <type>57</type> emoji 👨‍👩‍👧‍👦\n尾巴"
 val built=HiddenAtText.xml(literal,sourceFor("alice"),1)
 val app=AppXml.parse(built)
 expect(app.type==1&&app.title==literal&&app.des==literal&&app.content==literal,"production builder preserves text in title/des/content")
 expect(built.contains("&lt;type&gt;57&lt;/type&gt;")&&!built.contains("<type>57</type>"),"XML-looking body is escaped")
 expect(runCatching{HiddenAtText.xml("x","",2)}.isFailure,"unsupported carrier rejected")
 expect(runtime.sendSelected("room@chatroom",literal,selected,true),"text-card picker sends")
 verifiedReplacement(0x01000031,selected)
 expect(AppXml.parse(State.xml).type==1,"XML-looking title cannot select quote carrier")
 val saved=State.replacement!!
 for(other in listOf(Message("other@chatroom","",0x01000031,1,saved.id),Message(saved.talker,"",0x01000031,1,saved.id+1000),Message(saved.talker,"",0x01000031,0,saved.id)))
  expect(uplink(other,untouched)==untouched,"unrelated talker/id/direction untouched")
 val routeOutside=MethodHookParam();routeOutside.result=true
 HookRegistry.callbacks[HookRegistry.callbacks.size-2].beforeHookedMethod(routeOutside)
 expect(routeOutside.result==true,"ordinary AppMsg route unchanged")
 val original=native("前文@alice\u2005后文<&>")
 val originalSource=original.G
 expect((send(original).result as? Long)==State.replacement!!.id,"native mention replaced by real local ID")
 val cleaned=AppXml.parse(State.xml)
 expect(cleaned.type==1&&cleaned.title=="前文后文<&>"&&cleaned.des==cleaned.title&&cleaned.content==cleaned.title,"native mention is cleaned into text card")
 expect(original.j()=="前文@alice\u2005后文<&>"&&original.G==originalSource,"original native message remains unmodified")
 verifiedReplacement(0x01000031,listOf("alice"))
 val beforeSkipped=State.sends
 for(message in listOf(native(source=""),native(source=sourceFor("self")),native(type=0x31000031),native(type=49),native(talker="friend"),native(direction=0),native(text="ordinary text"),native(text="@unknown ordinary space")))
  expect(send(message).result==null,"ineligible message retains native send")
 expect(State.sends==beforeSkipped,"ineligible messages do not send replacements")
 expect(!runtime.sendSelected("room@chatroom","old callback",selected),"stale default quote picker fails in text mode")
 for(blank in listOf(""," ","\t\r\n\u2003")) {
  expect(runtime.sendSelected("room@chatroom",blank,selected,true),"empty or whitespace-only reminder sends")
  val parsed=AppXml.parse(State.xml)
  expect(parsed.type==1&&parsed.title=="\u200B"&&parsed.des==parsed.title&&parsed.content==parsed.title,"blank reminder has one invisible transport placeholder")
  verifiedReplacement(0x01000031,selected)
 }
 val meaningful=" \t正文<&>\r\n尾巴 "
 expect(runtime.sendSelected("room@chatroom",meaningful,selected,true),"meaningful whitespace send")
 for(tag in listOf("title","des","content"))
  expect(State.xml.contains("<$tag> \t正文&lt;&amp;&gt;\r\n尾巴 </$tag>"),"meaningful bytes preserved in $tag")
 val beforeInvalid=State.sends
 for(invalid in listOf(emptyList(),listOf("self"),listOf("alice","alice"),listOf("notify@all"),listOf("bad,id"),listOf("room@chatroom"),(1..500).map{"u$it"}))
  expect(!runtime.sendSelected("room@chatroom","body",invalid,true),"invalid recipients rejected")
 expect(!runtime.sendSelected("friend","",selected,true),"private talker rejected")
 State.self="";expect(!runtime.sendSelected("room@chatroom","body",selected,true),"missing account rejected");State.self="self"
 State.canSend=false;expect(!runtime.sendSelected("room@chatroom","body",selected,true),"missing XML transport rejected");State.canSend=true
 expect(State.sends==beforeInvalid,"invalid inputs never enter native transport")
 // A raw-type/source mismatch is not owned by this feature: keep the native insertion intact.
 // Positive local IDs still consume the original click, even when source binding was skipped,
 // because the native card may already be queued. Never send the original text a second time.
 for(wrongRaw in listOf(1,47,49,57,0x31000031)) {
  State.forcedRaw=wrongRaw
  val inserted=State.inserted;val calls=State.sends
  val result=send(native(text="@alice\u2005type passthrough")).result as? Long
  val msg=State.replacement!!
  expect(result==msg.id&&State.localResult==msg.id,"unowned type consumes positive native ID without cancelling insertion")
  expect(State.inserted==inserted+1&&State.sends==calls+1,"unowned type creates exactly one native send")
  expect(msg.setterCalls==0&&msg.G==State.initialSource,"unowned type leaves G and r3 untouched")
  expect(uplink(msg,untouched)==untouched,"unowned type does not bind recipients")
 }
 State.forcedRaw=null
 State.forcedSource="<msgsource><native>another card</native><atuserlist>other</atuserlist></msgsource>"
 val sourceMismatchSends=State.sends
 expect((send(native(text="@alice\u2005source mismatch")).result as? Long)==State.replacement!!.id,"same-type source mismatch consumes already accepted local ID")
 expect(State.sends==sourceMismatchSends+1&&State.replacement!!.setterCalls==0&&State.replacement!!.G==State.forcedSource,"different source receives no mutation and no duplicate send")
 expect(uplink(State.replacement!!,untouched)==untouched,"different source receives no pending association")
 State.forcedSource=null
 // A genuine no-op preserves an already-correct p12 source, so the final-readback contract succeeds.
 State.setterMode="noop"
 expect(runtime.sendSelected("room@chatroom","already correct p12",selected,true),"no-op with correct existing source remains valid")
 verifiedReplacement(0x01000031,selected)
 // Throwing setters and a host-clobbered no-op do leave the source unverified and stop insertion.
 for(failure in listOf("throw","noop-clobbered")) {
  State.setterMode=failure
  val inserted=State.inserted
  expect(send(native(text="@alice\u2005keep original")).result==null,"$failure preserves original text send")
  expect(State.localResult==-1L&&State.inserted==inserted,"$failure blocks replacement before insertion")
  expect(uplink(State.replacement!!,untouched)==untouched,"$failure never creates pending uplink association")
 }
 State.setterMode="write"
 State.forcedResult=-1L
 expect(send(native(text="@alice\u2005failed send")).result==null,"failed native AppMsg preserves original")
 expect(!runtime.sendSelected("room@chatroom","failed picker",selected,true),"failed native AppMsg picker returns false")
 State.forcedResult=null
 // Positive after results with the wrong raw type must not bind a pending association.
 State.afterRaw=0x31000031
 expect(runtime.sendSelected("room@chatroom","after mismatch",selected,true),"synthetic host returns positive ID after mutation")
 expect(uplink(State.replacement!!,untouched)==untouched,"after requires exact carrier instead of low16 AppMsg wildcard")
 State.afterRaw=null
 val hookCount=HookRegistry.handles.size
 prefs.snapshots.clear()
 HiddenAtSettings.setEnabled(context.hostContext(),false,true);prefs.drain()
 expect(prefs.enabled&&!prefs.textEnabled&&prefs.snapshots.none{it.first&&it.second},"original mode clears text first under immediate FastKV puts")
 expect(HookRegistry.handles.size==hookCount,"mode switch reuses one runtime and installed hooks")
 expect(!runtime.sendSelected("room@chatroom","stale text picker",selected,true),"text picker stale after switch")
 expect(runtime.sendSelected("room@chatroom","quote",selected),"legacy picker default remains quote")
 expect(AppXml.parse(State.xml).type==57,"legacy picker keeps internal Type57")
 verifiedReplacement(0x31000031,selected)
 prefs.restore(true,true)
 expect(HiddenAtSettings.mode(prefs)==57&&!HiddenAtSettings.textEnabled(prefs),"restored double true deterministically chooses original")
 expect((send(native(text="@alice\u2005original wins")).result as? Long)==State.replacement!!.id,"double true sends one quote replacement")
 expect(AppXml.parse(State.xml).type==57,"double true never silently selects text mode")
 HiddenAtSettings.setEnabled(context.hostContext(),true,true);prefs.drain()
 Store.allPrefs.toggle(true)
 expect((send(Message(content="#aa all body")).result as? Long)==State.replacement!!.id,"mention-all still sends")
 expect(AppXml.parse(State.xml).type==57,"mention-all retains Type57 under text mode")
 verifiedReplacement(0x31000031,listOf("alice","bob"))
 expect(State.queries==1,"mention-all loads member IDs once")
 val allOnlyObserver=Out.observer;val allOnlyHandles=HookRegistry.handles.takeLast(2)
 HiddenAtSettings.setEnabled(context.hostContext(),true,false);prefs.drain()
 expect(Out.observer===allOnlyObserver&&allOnlyHandles.all{it.releases==0},"turning off text retains independent mention-all observer and hooks")
 expect(!runtime.sendSelected("room@chatroom","disabled text",selected,true),"text picker is inactive while mention-all stays on")
 val allOnlyCalls=State.sends
 expect((send(Message(content="#aa all-only")).result as? Long)==State.replacement!!.id&&State.sends==allOnlyCalls+1,"mention-all still sends once with both hidden modes off")
 expect(AppXml.parse(State.xml).type==57&&State.queries==2,"mention-all carrier remains Type57 without hidden modes")
 verifiedReplacement(0x31000031,listOf("alice","bob"))
 HiddenAtSettings.setEnabled(context.hostContext(),true,true);prefs.drain()
 expect(Out.observer===allOnlyObserver&&allOnlyHandles.all{it.releases==0},"re-enabling text reuses the same independently needed hooks")
 expect(runtime.sendSelected("room@chatroom","TTL",selected,true),"TTL association created")
 val expires=State.replacement!!
 SystemClock.now=119999L
 expect(users(uplink(expires))==selected,"pending list valid before TTL boundary")
 SystemClock.now=120000L
 expect(uplink(expires,untouched)==untouched,"pending list expires exactly at 120 seconds")
 expect(runtime.sendSelected("room@chatroom","cleanup",selected,true),"cleanup association created")
 val cleanupMessage=State.replacement!!
 val oldSource=HookRegistry.callbacks.last()
 val oldHandles=HookRegistry.handles.takeLast(2)
 Store.allPrefs.toggle(false)
 HiddenAtSettings.setEnabled(context.hostContext(),true,false);prefs.drain()
 expect(Out.observer==null&&oldHandles.all{it.releases==1},"all disabled releases observer and both owned hooks")
 val stale=MethodHookParam();stale.args=arrayOf(cleanupMessage);stale.result=untouched;oldSource.afterHookedMethod(stale)
 expect(stale.result==untouched,"disabled stale source callback is inert")
 HiddenAtSettings.setEnabled(context.hostContext(),true,true);prefs.drain()
  expect(DexInstallScheduler.tickets.last().run()==true,"text mode re-enables cleanly")
  expect(uplink(cleanupMessage,untouched)==untouched,"disable cleared pending associations before re-enable")
  expect(runtime.sendSelected("room@chatroom","fallback failure fixture",selected,true),"fallback failure fixture sends")
  verifiedReplacement(0x01000031,selected)
  failedFallbackWriteKeepsProviderResult("throw")
  failedFallbackWriteKeepsProviderResult("noop")
  failedFallbackWriteKeepsProviderResult("noop-clobbered")
  runtime.destroy();runtime.destroy()
 expect(Out.observer==null&&prefs.listeners.isEmpty()&&Store.allPrefs.listeners.isEmpty(),"destroy is idempotent and removes both listeners")
 expect(HookRegistry.handles.all{it.releases==1},"each native Hook released exactly once")
 println("PASS text hidden-at pipeline: $assertions assertions; XML-aware type1/type57 raw carriers and baseline Type57 bytes, FastKV immediate-put mutual exclusion, nested unowned type/group/direction/source passthrough, exact pre-verified text object identity and setter re-entry isolation, positive-ID no duplicate, p12/r3 propagation, no-op/throw/clobbered setter, independent mention-all hooks, uplink identity/retry/TTL and lifecycle cleanup")
}
'''


def kotlin_tools():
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
    java = java or (str(tool / 'jdk-21.0.13+9/bin' / ('java.exe' if os.name == 'nt' else 'java'))
                    if tool else shutil.which('java'))
    return java, lib, next(lib.glob('kotlin-stdlib-[0-9]*.jar'))


if __name__ == '__main__':
    java, lib, stdlib = kotlin_tools()
    production = root / 'app/src/main/java/t/mma/hooks/items'
    hidden = production / 'hiddenat'
    sources = [hidden / 'HiddenAtFeature.kt', hidden / 'HiddenAtState.kt', hidden / 'HiddenAtText.kt',
               production / 'mentionall/MentionAllSettings.kt', production / 'mentionall/MentionAllCommand.kt',
               production / 'mentionextension/MentionMemberDirectory.kt']
    temp_root = root / '.toolchain/ct-tmp'
    temp_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='text-hidden-at-', dir=temp_root) as td:
        tmp = Path(td)
        for name, text in fixtures.items():
            (tmp / name).write_text(text, encoding='utf-8')
        classes = tmp / 'classes'
        classes.mkdir()
        subprocess.run([str(java), '-Xmx512m', '-cp', str(lib / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                        '-classpath', str(stdlib), '-d', str(classes), *map(str, sources), *map(str, tmp.glob('*.kt'))],
                       check=True, timeout=120)
        subprocess.run([str(java), '-cp', os.pathsep.join((str(classes), str(stdlib))),
                        't.mma.hooks.items.hiddenat.TestKt'], check=True, timeout=30)
