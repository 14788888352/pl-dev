"""Execute unchanged production Composer/MemberDialog and memory UI callbacks on the JVM.

Full production method declarations/bodies are copied verbatim, with SHA256 evidence.
Only Compose slot state/layout widgets, coroutine dispatch/cancellation, Android and the
memory service are controlled doubles. These tests exercise real UI-owner branches,
not Android rendering, FastKV, device hooks or network sends. The complete production
file is separately compiled with real Compose by check_mention_selection_sdk.py.
"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/t/mma/ui/miuix/MentionSelectionDialogs.kt'
METHODS = ('Composer', 'MemberDialog', 'persistSelection', 'restoreSelection',
           'orderedMembers', 'resolveSelection', 'toggle', 'filterMembers', 'canClearAll', 'all')


def balanced(text: str, opening: int, left: str, right: str) -> int:
    depth, pos, quote = 0, opening, ''
    while pos < len(text):
        if quote:
            if text[pos] == '\\':
                pos += 2
                continue
            if text.startswith(quote, pos):
                pos += len(quote)
                quote = ''
                continue
        elif text.startswith('//', pos):
            end = text.find('\n', pos)
            pos = len(text) if end < 0 else end
            continue
        elif text.startswith('/*', pos):
            end = text.find('*/', pos + 2)
            if end < 0:
                raise ValueError('Unterminated comment')
            pos = end + 2
            continue
        elif text.startswith('"""', pos):
            quote = '"""'
            pos += 3
            continue
        elif text[pos] in ('"', "'"):
            quote = text[pos]
        elif text[pos] == left:
            depth += 1
        elif text[pos] == right:
            depth -= 1
            if depth == 0:
                return pos + 1
        pos += 1
    raise ValueError('Unterminated production fragment')


def method(text: str, name: str) -> str:
    match = re.search(r'^    (?:@Composable )?(?:(?:private|internal) )?(?:suspend )?fun '
                      + re.escape(name) + r'\(', text, re.M)
    if match is None:
        raise ValueError('Missing production method: ' + name)
    end_signature = balanced(text, text.index('(', match.start()), '(', ')')
    opening = text.index('{', end_signature)
    return text[match.start():balanced(text, opening, '{', '}')]


FIXTURES = {
    'Android.kt': '''package android.content
open class Context {open val applicationContext:Context get()=this}
''',
    'Activity.kt': '''package android.app
class Activity:android.content.Context() {
 var isFinishing=false;var isDestroyed=false
 val app=android.content.Context();override val applicationContext get()=app
}
''',
    'Toast.kt': '''package android.widget
object Notices {val texts=mutableListOf<String>();var fail=""}
class Toast(val text:String) {fun show(){check(kotlinx.coroutines.Scheduler.lane=="MAIN");if(Notices.fail=="show")error("toast-show");Notices.texts+=text}
 companion object {const val LENGTH_SHORT=0;fun makeText(a:android.content.Context,text:String,d:Int):Toast {if(Notices.fail=="make")error("toast-make");return Toast(text)}}
}
''',
    'Log.kt': '''package t.mma.utils
object HLog {val errors=mutableListOf<String>();fun e(s:String,e:Throwable){errors+=s}}
''',
    'Coroutines.kt': '''package kotlinx.coroutines
import kotlin.coroutines.*
typealias CancellationException=java.util.concurrent.CancellationException
class Job(var active:Boolean=true):AbstractCoroutineContextElement(Key) {companion object Key:CoroutineContext.Key<Job>}
class CoroutineScope(val owner:t.mma.ui.miuix.Composition,val job:Job) {val coroutineContext:CoroutineContext get()=job}
object Dispatchers {val IO=Any()}
object Scheduler {
 var lane="MAIN";val main=ArrayDeque<()->Unit>();val io=ArrayDeque<()->Unit>();val errors=mutableListOf<Throwable>()
 fun start(scope:CoroutineScope,block:suspend CoroutineScope.()->Unit) {main.addLast {
  if(scope.job.active)block.startCoroutine(scope,object:Continuation<Unit> {
   override val context=scope.coroutineContext
   override fun resumeWith(result:Result<Unit>){result.exceptionOrNull()?.takeUnless{it is CancellationException}?.let{errors+=it}}
  })
 }}
 fun mainStep(){check(main.isNotEmpty());lane="MAIN";main.removeFirst()();check(errors.isEmpty()){errors.toString()}}
 fun mainAll(){var budget=100;while(main.isNotEmpty()){check(budget-->0);mainStep()}}
 fun ioStep(){check(io.isNotEmpty());lane="IO";try{io.removeFirst()()}finally{lane="MAIN"}}
 fun settle(){var budget=100;while(main.isNotEmpty()||io.isNotEmpty()){check(budget-->0);mainAll();if(io.isNotEmpty())ioStep()};check(errors.isEmpty())}
 fun reset(){check(main.isEmpty()&&io.isEmpty()&&errors.isEmpty());lane="MAIN"}
}
fun CoroutineScope.ensureActive(){if(!job.active||owner.disposed)throw CancellationException("disposed")}
fun CoroutineScope.launch(block:suspend CoroutineScope.()->Unit):Job {Scheduler.start(this,block);return job}
suspend fun <T> withContext(dispatcher:Any,block:suspend CoroutineScope.()->T):T {
 check(dispatcher===Dispatchers.IO)
 val job=coroutineContext[Job]?:error("No controlled job")
 val owner=t.mma.ui.miuix.Compositions.owner(job)
 return suspendCoroutine { outer -> Scheduler.io.addLast {
  block.startCoroutine(CoroutineScope(owner,job),object:Continuation<T> {
   override val context:CoroutineContext=job
   override fun resumeWith(result:Result<T>){Scheduler.main.addLast {
    if(!job.active||owner.disposed)outer.resumeWith(Result.failure(CancellationException("late IO after disposal")))
    else outer.resumeWith(result)
   }}
  })
 }}
}
''',
    'Memory.kt': '''package t.mma.hooks.items.mentionextension
import android.content.Context
import kotlinx.coroutines.Scheduler
object MentionSelectionMemory {
 data class Call(val kind:String,val account:String,val room:String,val ids:List<String>?,val application:Boolean)
 var remembered:List<String>?=null;var saveResult=true
 val loads=mutableListOf<Call>();val saves=mutableListOf<Call>()
 fun load(c:Context,kind:String,account:String,talker:String):List<String>? {
  check(Scheduler.lane=="IO");loads+=Call(kind,account,talker,null,c !is android.app.Activity)
  return if(account.isBlank()||talker.isBlank())null else remembered?.toList()
 }
 fun save(c:Context,kind:String,account:String,talker:String,users:List<String>):Boolean {
  check(Scheduler.lane=="IO");saves+=Call(kind,account,talker,users.toList(),c !is android.app.Activity)
  if(saveResult)remembered=users.toList();return saveResult
 }
 fun reset(value:List<String>?=null){remembered=value;saveResult=true;loads.clear();saves.clear()}
}
''',
    'Compose.kt': '''package t.mma.ui.miuix
import kotlin.reflect.KProperty
import kotlinx.coroutines.*
@Target(AnnotationTarget.FUNCTION,AnnotationTarget.TYPE) annotation class Composable
class MutableState<T>(val owner:Composition,var value:T)
operator fun <T> MutableState<T>.getValue(o:Any?,p:KProperty<*>)=value
operator fun <T> MutableState<T>.setValue(o:Any?,p:KProperty<*>,v:T){value=v;owner.dirty=true}
fun <T> mutableStateOf(value:T)=MutableState(Compositions.current,value)
@Suppress("UNCHECKED_CAST") fun <T> remember(block:()->T):T {
 val owner=Compositions.current;val slot=owner.cursor++
 if(slot==owner.slots.size)owner.slots+=block()
 return owner.slots[slot] as T
}
fun rememberCoroutineScope():CoroutineScope=remember {Compositions.current.newScope()}
fun LaunchedEffect(key:Any?,block:suspend CoroutineScope.()->Unit){remember {val scope=Compositions.current.newScope();Scheduler.start(scope,block);Unit}}
object Compositions {
 lateinit var current:Composition
 private val owners=java.util.IdentityHashMap<Job,Composition>()
 fun bind(job:Job,owner:Composition){owners[job]=owner};fun owner(job:Job)=checkNotNull(owners[job])
}
data class Button(val text:String,val enabled:Boolean,val action:()->Unit){fun click(){check(enabled){"disabled $text"};action()}}
data class Field(val value:String,val edit:(String)->Unit)
data class Page(val members:List<Member>,val selected:List<Member>,val loading:Boolean,val failed:Boolean,
 val error:String,val confirmText:String,val confirmEnabled:Boolean,val toggle:(Member)->Unit,val all:(List<Member>)->Unit,
 val confirm:()->Unit,val back:()->Unit)
class Composition {
 val slots=mutableListOf<Any?>();var cursor=0;var dirty=true;var disposed=false
 val jobs=mutableListOf<Job>();val buttons=mutableListOf<Button>();val texts=mutableListOf<String>()
 var page:Page?=null;var field:Field?=null;var dismiss:(()->Unit)?=null;var back:(()->Unit)?=null;var title=""
 var failure=""
 fun newScope():CoroutineScope {val job=Job(!disposed);jobs+=job;Compositions.bind(job,this);return CoroutineScope(this,job)}
 fun draw(render:()->Unit){if(disposed)return;cursor=0;dirty=false;buttons.clear();texts.clear();page=null;field=null;failure="";Compositions.current=this;render()}
 fun dispose(){disposed=true;jobs.forEach{it.active=false}}
}
interface Modifier {companion object:Modifier}
fun Modifier.fillMaxWidth()=this
fun Modifier.heightIn(min:Dp?=null,max:Dp?=null)=this
fun Modifier.weight(value:Float,fill:Boolean=true)=this
fun Modifier.verticalScroll(state:Any)=this
fun Modifier.clip(shape:Any)=this
fun Modifier.background(color:Color)=this
fun Modifier.padding(value:Dp)=this
class Dp(val value:Float)
val Int.dp get()=Dp(toFloat())
val Float.dp get()=Dp(this)
val Int.sp get()=this
object Arrangement {val SpaceBetween=Any();val End=Any();fun spacedBy(value:Dp)=Any()}
object Alignment {val CenterVertically=Any()}
data class Color(val alpha:Float=1f)
object MiuixTheme {val colorScheme=Scheme()}
class Scheme {val onSurface=Color();val primary=Color();val onSurfaceVariantSummary=Color()}
class TextStyle(val color:Color,val fontSize:Int)
class SolidColor(val color:Color)
class RoundedCornerShape(val radius:Dp)
object LocalMentionDialogMaxHeight {val current=500.dp}
fun rememberScrollState()=Any()
fun Column(modifier:Modifier,verticalArrangement:Any?=null,content:()->Unit){content()}
fun Row(modifier:Modifier,horizontalArrangement:Any?=null,verticalAlignment:Any?=null,content:()->Unit){content()}
fun Box(content:()->Unit){content()}
fun Text(text:String,fontSize:Int=14,color:Color=Color()){Compositions.current.texts+=text}
fun BasicTextField(value:String,onValueChange:(String)->Unit,textStyle:TextStyle,cursorBrush:SolidColor,modifier:Modifier,
 decorationBox:(()->Unit)->Unit){Compositions.current.field=Field(value,onValueChange);decorationBox{}}
fun Pill(text:String,click:()->Unit,primary:Boolean=false,modifier:Modifier=Modifier,enabled:Boolean=true,prominent:Boolean=false){Compositions.current.buttons+=Button(text,enabled,click)}
fun SelectedMembers(selected:List<Member>){Text("已选择 ${selected.size} 位");selected.forEach{Text(it.nickname.ifBlank{it.id})}}
fun Error(error:String){Compositions.current.failure=error}
fun MemberPage(members:List<Member>,selected:List<Member>,loading:Boolean,failed:Boolean,error:String,confirmText:String,
 confirmEnabled:Boolean,onToggle:(Member)->Unit,onAll:(List<Member>)->Unit,onConfirm:()->Unit,onBack:()->Unit){
 Compositions.current.page=Page(members,selected,loading,failed,error,confirmText,confirmEnabled,onToggle,onAll,onConfirm,onBack)
}
class MentionDialogAnchor(val activity:android.app.Activity)
fun AnchoredMentionDialog(activity:android.app.Activity,anchor:MentionDialogAnchor,title:String,onDismissRequest:()->Unit,content:()->Unit){Compositions.current.title=title;Compositions.current.dismiss=onDismissRequest;content()}
object NavigationEventInfo {object None}
fun rememberNavigationEventState(currentInfo:Any)=Any()
fun NavigationBackHandler(state:Any,isBackEnabled:Boolean,onBackCompleted:()->Unit){Compositions.current.back=onBackCompleted}
''',
    'Tests.kt': r'''package t.mma.ui.miuix
import android.app.Activity
import android.widget.Notices
import kotlinx.coroutines.Scheduler as Tasks
import t.mma.hooks.items.mentionextension.MentionSelectionMemory as Memory
import t.mma.utils.HLog
private var cases=0
private fun scenario(name:String,block:()->Unit){Tasks.reset();Memory.reset();Notices.texts.clear();Notices.fail="";HLog.errors.clear();try{block();Tasks.settle();cases++;println("PASS $name")}catch(error:Throwable){throw AssertionError(name,error)}}
private fun ids(members:List<Member>)=members.map{it.id}
private val alice=Member("alice","群内新Alice","new-avatar","new-backup")
private val bob=Member("bob","群内新Bob","bob-avatar","bob-backup")
private val seed=listOf(Member("bob","placeholder","stale-avatar"),Member("gone","left"))
private class Screen(val emoji:Boolean=false,val initial:List<Member> = seed,val account:String="self",val room:String="room@chatroom",
 val memoryKind:String="anonymous",val composerTitle:String="匿名艾特",val native:Boolean=false) {
 val state=Composition();val activity=Activity();var valid=true;var loadFails=false;var roster=listOf(alice,bob);var rosterLoads=0
 val sent=mutableListOf<Pair<String,List<Member>>>();val selected=mutableListOf<List<Member>>();val events=mutableListOf<String>()
 var sendResult=true;var sendThrows=false;var closes=0;var disposeOnClose=true
 fun load():List<Member>{check(Tasks.lane=="IO");rosterLoads++;if(loadFails)error("load failed");return roster.toList()}
 fun close(){check(Tasks.lane=="MAIN");closes++;events+="close";if(disposeOnClose)state.dispose()}
 fun draw(){state.draw {
  if(emoji)Production.renderMembers(activity,initial,::load,{valid},{members->events+="callback";selected+=members.toList()},::close,account,room)
  else Production.renderComposer(activity,initial,::load,{valid},{text,members->check(Tasks.lane=="MAIN");if(sendThrows)error("send");events+="send";sent+=text to members.toList();sendResult},::close,account,room,memoryKind,composerTitle,
    if(native) {members->check(Tasks.lane=="MAIN");events+="native";selected+=members.toList()} else null)
 }}
 fun open(){draw();check(rosterLoads==0);Tasks.settle();draw()}
 fun button(label:String)=state.buttons.single{it.text==label}
 fun choose(){button("选择其他群成员").click();draw()}
 fun page()=checkNotNull(state.page)
 fun edit(text:String){checkNotNull(state.field).edit(text);draw()}
 fun finishIo(){Tasks.settle();draw()}
}
fun main(){
 scenario("text-hidden Composer reuses member selection and persists all three memory paths in its captured kind") {
  Memory.remembered=listOf("alice");val s=Screen(memoryKind="text_hidden",composerTitle="文本隐藏艾特");s.open()
  check(Memory.loads.single().kind=="text_hidden"&&Memory.loads.single().account=="self"&&Memory.loads.single().room=="room@chatroom")
  check(s.state.title=="文本隐藏艾特"&&s.state.texts.contains("可留空，仅文本隐藏艾特已选成员"))
  s.choose();check(s.state.title=="选择群成员"&&ids(s.page().selected)==listOf("bob","alice"))
   check(s.page().selected[0]===bob&&s.page().selected[1]===alice&&Memory.saves.isEmpty())
  check(ids(s.page().members)==listOf("alice","bob"));s.page().toggle(bob);s.draw()
   s.page().toggle(bob);s.draw();s.page().confirm();s.finishIo()
  check(Memory.saves.single().kind=="text_hidden"&&Memory.saves.single().ids==listOf("alice","bob"))
  check(s.state.title=="文本隐藏艾特");s.edit("  文本正文<&>\r\n尾部  ");s.button("发送").click();s.finishIo()
  check(Memory.saves.size==2&&Memory.saves.all{it.kind=="text_hidden"&&it.account=="self"&&it.room=="room@chatroom"&&it.application})
  check(s.sent.single().first=="  文本正文<&>\r\n尾部  "&&ids(s.sent.single().second)==listOf("alice","bob")&&s.closes==1)
 }
 scenario("text-hidden empty memory keeps pressed avatar; manual deselection, cancel and failed save still work") {
  Memory.remembered=emptyList();val empty=Screen(memoryKind="text_hidden",composerTitle="文本隐藏艾特");empty.open()
   check(empty.state.texts.contains("已选择 1 位")&&Memory.saves.isEmpty())
   empty.choose();check(empty.page().selected.single()===bob);empty.page().toggle(bob);empty.draw()
   empty.page().confirm();empty.finishIo();check(Memory.saves.single().ids==emptyList<String>())
   empty.button("发送").click();empty.finishIo();check(empty.sent.isEmpty()&&Memory.saves.size==1)
  empty.choose();empty.page().toggle(alice);empty.draw();empty.page().back();empty.draw();empty.close();check(Memory.saves.size==1)
  Memory.reset();Memory.saveResult=false;val retry=Screen(memoryKind="text_hidden",composerTitle="文本隐藏艾特");retry.open()
  retry.button("发送").click();retry.finishIo();check(Memory.saves.single().kind=="text_hidden")
  check(retry.sent.single().first==""&&retry.sent.single().second.single()===bob&&Notices.texts.size==1&&retry.closes==1)
 }
 scenario("real Composer null memory restores only current avatar seed and fresh roster profile") {
  val s=Screen();s.open();check(s.rosterLoads==1&&Memory.loads.single().kind=="anonymous")
  check(Memory.loads.single().account=="self"&&Memory.loads.single().room=="room@chatroom")
  check(Memory.saves.isEmpty());s.choose();check(ids(s.page().selected)==listOf("bob"));check(s.page().selected.single()===bob)
  check(ids(s.page().members)==listOf("bob","alice"));s.close()
 }
 scenario("real Composer explicit empty memory beats avatar seed; blank send stays gated by recipients") {
   Memory.remembered=emptyList();val s=Screen();s.open();check(s.state.texts.contains("已选择 0 位"))
  check(s.state.texts.contains("可留空，仅匿名艾特已选成员"));s.button("发送").click();s.finishIo()
  check(s.sent.isEmpty()&&Memory.saves.isEmpty());s.choose();check(s.page().selected.isEmpty());s.close()
 }
 scenario("real MemberDialog restores IDs using fresh nickname/avatar and removes departed/self IDs") {
  Memory.remembered=listOf("bob","bob","gone","self");val s=Screen(emoji=true);s.open()
  check(ids(s.page().selected)==listOf("bob")&&s.page().selected.single()===bob)
  check(Memory.loads.single().kind=="emoji"&&Memory.saves.isEmpty());s.close()
  val next=Screen(emoji=true);val updated=bob.copy(nickname="刚修改群昵称",avatarUrl="latest-avatar")
  next.roster=listOf(alice,updated);next.open();check(next.page().selected.single()===updated);next.close()
 }
 scenario("real MemberDialog null versus explicit empty and initial fresh mapping") {
  val first=Screen(emoji=true);first.open();check(first.page().selected.single()===bob);first.close()
  Memory.remembered=emptyList();val empty=Screen(emoji=true);empty.open();check(empty.page().selected.isEmpty()&&!empty.page().confirmEnabled)
  empty.page().confirm();empty.finishIo();check(empty.selected.isEmpty()&&Memory.saves.isEmpty());empty.close()
 }
 scenario("confirmed selections survive close/reopen and resolve to refreshed roster objects") {
  for(emoji in listOf(false,true)) {
   Memory.reset();val first=Screen(emoji=emoji);first.open()
   if(emoji){first.page().toggle(bob);first.draw();first.page().toggle(alice);first.draw();first.page().confirm()}
   else {first.choose();first.page().toggle(bob);first.draw();first.page().toggle(alice);first.draw();first.page().confirm()}
   first.finishIo();check(Memory.remembered==listOf("alice"));if(!emoji)first.close()
   val updated=alice.copy(nickname="再次更新群昵称",avatarUrl="reopened-avatar");val reopened=Screen(emoji=emoji)
   reopened.roster=listOf(updated,bob);reopened.open();if(!emoji)reopened.choose()
   check(reopened.page().selected.single()===updated&&ids(reopened.page().members)==listOf("alice","bob"));reopened.close()
  }
 }
 scenario("toggle/all/draft edits never save; cancel/dismiss never persist pending selections") {
  val composer=Screen();composer.open();composer.edit("draft only");composer.choose();composer.page().toggle(alice);composer.draw()
  composer.page().all(composer.page().members);composer.draw();check(Memory.saves.isEmpty());composer.page().back();composer.draw()
  check(Memory.saves.isEmpty());composer.button("取消").click();Tasks.settle();check(Memory.saves.isEmpty()&&composer.sent.isEmpty())
  val members=Screen(emoji=true);members.open();members.page().toggle(alice);members.draw();members.page().all(members.page().members)
  members.draw();check(Memory.saves.isEmpty());members.state.dismiss!!();Tasks.settle();check(Memory.saves.isEmpty()&&members.selected.isEmpty())
 }
 scenario("real Composer member confirmation persists exactly once, on IO, including explicit empty") {
  val s=Screen();s.open();s.choose();s.page().toggle(bob);s.draw();check(s.page().selected.isEmpty()&&Memory.saves.isEmpty())
  val confirm=s.page().confirm;confirm();confirm();s.page().back();Tasks.mainAll();check(Memory.saves.isEmpty()&&Tasks.io.size==1)
  Tasks.settle();s.draw();check(Memory.saves.single().ids==emptyList<String>()&&Memory.saves.single().application)
  check(Memory.saves.single().kind=="anonymous"&&s.sent.isEmpty()&&s.closes==0)
   check(s.state.page==null&&s.state.texts.contains("已选择 0 位"));s.button("发送").click();s.finishIo();check(s.sent.isEmpty());s.close()
 }
 scenario("real Composer empty and pure whitespace drafts send; captured bytes survive late editing") {
  for(text in listOf("", " \t\r\n\u2003", " \t正文<&>\r\n末尾 ")) {
   Memory.reset();val s=Screen();s.open();s.edit(text);val send=s.button("发送").action
   send();send();Tasks.mainAll();check(Tasks.io.size==1&&Memory.saves.isEmpty());s.state.field!!.edit("edited-after-submit")
   send();s.finishIo();check(s.sent.single().first==text&&s.sent.single().second.single()===bob)
   check(Memory.saves.single().ids==listOf("bob")&&s.closes==1&&s.events==listOf("send","close"))
   send();Tasks.settle();check(s.sent.size==1&&Memory.saves.size==1)
  }
 }
 scenario("save false informs without blocking real Composer send and emoji dispatch") {
  Memory.saveResult=false;val composer=Screen();composer.open();composer.button("发送").click();composer.finishIo()
  check(composer.sent.size==1&&composer.closes==1&&Memory.saves.size==1&&Notices.texts.size==1)
  Memory.reset();Memory.saveResult=false;val emoji=Screen(emoji=true);emoji.open();val confirm=emoji.page().confirm
  confirm();confirm();Tasks.mainAll();check(Memory.saves.isEmpty());emoji.finishIo()
  check(Memory.saves.single().kind=="emoji"&&Memory.saves.single().application&&emoji.selected.single().single()===bob)
  check(emoji.closes==1&&emoji.events==listOf("close","callback")&&Notices.texts.size==2)
  confirm();Tasks.settle();check(emoji.selected.size==1&&Memory.saves.size==1)
 }
 scenario("false memory write plus Toast creation/show failure still sends and dispatches once") {
  for(emoji in listOf(false,true)) for(failure in listOf("make","show")) {
   Memory.reset();Memory.saveResult=false;Notices.fail=failure;Notices.texts.clear();HLog.errors.clear();val s=Screen(emoji=emoji);s.open()
   if(emoji)s.page().confirm() else s.button("发送").click();s.finishIo()
   check(Memory.saves.size==1&&s.closes==1&&HLog.errors.any{it.contains("反馈失败")})
   check(if(emoji)s.selected.size==1 else s.sent.size==1)
  }
  Notices.fail=""
 }
 scenario("successful emoji callback permanently gates retained confirm closure before scheduling") {
  val s=Screen(emoji=true);s.disposeOnClose=false;s.open();val confirm=s.page().confirm
  confirm();s.finishIo();check(s.selected.size==1&&s.closes==1&&!s.page().confirmEnabled)
  confirm();confirm();check(Tasks.main.isEmpty()&&Tasks.io.isEmpty())
  Tasks.settle();check(s.selected.size==1&&Memory.saves.size==1);s.state.dispose()
 }
 scenario("successful Composer submission permanently gates retained send closure before scheduling") {
  val s=Screen();s.disposeOnClose=false;s.open();val send=s.button("发送").action
  send();s.finishIo();check(s.sent.size==1&&s.closes==1&&!s.button("发送").enabled)
  send();send();check(Tasks.main.isEmpty()&&Tasks.io.isEmpty())
  Tasks.settle();check(s.sent.size==1&&Memory.saves.size==1);s.state.dispose()
 }
 scenario("real Composer confirmed selection remains usable after save false") {
  Memory.saveResult=false;val s=Screen();s.open();s.choose();s.page().toggle(alice);s.draw();s.page().confirm();s.finishIo()
  check(s.state.page==null&&Memory.saves.size==1&&s.sent.isEmpty());s.button("发送").click();s.finishIo()
  check(ids(s.sent.single().second)==listOf("bob","alice")&&Memory.saves.size==2&&s.closes==1)
 }
 scenario("late load with invalid account/room prevents selection publication and send in both owners") {
  for(emoji in listOf(false,true)) {
   Memory.reset();val s=Screen(emoji=emoji);s.draw();Tasks.mainAll();check(Tasks.io.size==1&&s.rosterLoads==0)
   Tasks.ioStep();s.valid=false;Tasks.mainAll();s.draw();check(Memory.saves.isEmpty()&&s.sent.isEmpty()&&s.selected.isEmpty())
   if(emoji){check(s.page().loading&&!s.page().confirmEnabled);s.page().confirm()}else{check(!s.button("发送").enabled);s.button("发送").action()}
   Tasks.settle();check(Memory.saves.isEmpty());s.close()
  }
 }
 scenario("loaded owner rejected by valid callback never starts a save or send") {
  for(emoji in listOf(false,true)) {
   Memory.reset();val s=Screen(emoji=emoji);s.open();s.valid=false
   if(emoji)s.page().confirm() else s.button("发送").click();s.finishIo()
   check(Memory.saves.isEmpty()&&s.sent.isEmpty()&&s.selected.isEmpty()&&s.closes==0);s.close()
  }
 }
 scenario("Composer pending confirmation canceled after IO never replaces the current selection") {
  val s=Screen();s.open();s.choose();s.page().toggle(alice);s.draw();s.page().confirm()
  Tasks.mainAll();Tasks.ioStep();s.valid=false;Tasks.mainAll();s.draw()
  check(ids(s.page().selected)==listOf("bob","alice")&&Memory.saves.single().ids==listOf("bob","alice"))
  check(s.sent.isEmpty()&&s.closes==0);s.valid=true;s.page().back();s.draw()
  s.choose();check(ids(s.page().selected)==listOf("bob"));s.close()
 }
 scenario("dispose before launch or after IO cancels effects and prevents late selections/sends") {
  for(emoji in listOf(false,true)) {
   Memory.reset();val early=Screen(emoji=emoji);early.draw();early.close();Tasks.settle();check(early.rosterLoads==0&&Memory.loads.isEmpty())
   val late=Screen(emoji=emoji);late.draw();Tasks.mainAll();Tasks.ioStep();late.close();Tasks.settle()
   check(Memory.saves.isEmpty()&&late.sent.isEmpty()&&late.selected.isEmpty())
  }
 }
 scenario("valid change during confirmed save prevents both send callbacks; writes stay in captured scope") {
  for(emoji in listOf(false,true)) {
   Memory.reset();val s=Screen(emoji=emoji);s.open();if(emoji)s.page().confirm() else s.button("发送").click()
   Tasks.mainAll();check(Tasks.io.size==1);Tasks.ioStep();s.valid=false;Tasks.mainAll();s.draw()
   check(Memory.saves.single().account=="self"&&Memory.saves.single().room=="room@chatroom")
   check(s.sent.isEmpty()&&s.selected.isEmpty()&&s.closes==0);s.close()
  }
 }
 scenario("disposed or finishing/destroyed owner after save rejects queued send and emoji callbacks") {
  for(emoji in listOf(false,true)) for(mode in 0..2) {
   Memory.reset();val s=Screen(emoji=emoji);s.open();if(emoji)s.page().confirm() else s.button("发送").click()
   Tasks.mainAll();if(mode==0)s.close() else if(mode==1)s.activity.isFinishing=true else s.activity.isDestroyed=true
   Tasks.settle();check(s.sent.isEmpty()&&s.selected.isEmpty());if(mode!=0)s.close()
  }
 }
 scenario("load failure keeps both UI owners failed and skips saves or send callbacks") {
  for(emoji in listOf(false,true)) {
   Memory.reset();val s=Screen(emoji=emoji);s.loadFails=true;s.open();check(HLog.errors.isNotEmpty())
   if(emoji){check(s.page().failed&&!s.page().confirmEnabled);s.page().confirm()}else{check(!s.button("发送").enabled);s.button("发送").action()}
   Tasks.settle();check(Memory.saves.isEmpty()&&s.sent.isEmpty()&&s.selected.isEmpty());s.close()
  }
 }
 scenario("legacy callers without scope still send while persistence is skipped") {
  for(emoji in listOf(false,true)) {
   Memory.reset();val s=Screen(emoji=emoji,account="",room="");s.open();if(emoji)s.page().confirm() else s.button("发送").click()
   s.finishIo();check(Memory.saves.isEmpty()&&s.closes==1)
   check(if(emoji)s.selected.size==1 else s.sent.size==1)
  }
 }
 scenario("UI confirmation stays single-shot before IO and duplicate taps cannot mutate captured members") {
  for(emoji in listOf(false,true)) {
   Memory.reset();val s=Screen(emoji=emoji);s.open()
   if(emoji) {
    val page=s.page();page.confirm();page.toggle(alice);page.all(page.members);page.confirm();s.draw()
    check(ids(s.page().selected)==listOf("bob")&&!s.page().confirmEnabled)
   } else {
    s.choose();val page=s.page();page.confirm();page.toggle(alice);page.all(page.members);page.confirm();s.draw()
    check(ids(s.page().selected)==listOf("bob")&&!s.page().confirmEnabled)
   }
   s.finishIo();check(Memory.saves.single().ids==listOf("bob"));if(!emoji)s.close()
  }
 }
 scenario("native picker only: no body field, fresh roster, confirmed IDs after persistence, no implicit submission") {
  Memory.remembered=listOf("alice");val s=Screen(memoryKind="text_hidden",native=true);s.open()
  check(s.state.field==null&&ids(s.page().selected)==listOf("bob","alice"));s.page().confirm()
  check(s.selected.isEmpty()&&s.closes==0);s.finishIo()
  check(s.events==listOf("native","close")&&ids(s.selected.single())==listOf("bob","alice")&&s.sent.isEmpty())
  check(Memory.saves.single().ids==listOf("bob","alice"))
 }
 scenario("native picker back/empty/invalid confirmation never creates a draft or opens a body dialog") {
  val cancel=Screen(native=true);cancel.open();cancel.page().back();check(cancel.closes==1&&cancel.selected.isEmpty()&&Memory.saves.isEmpty())
  val empty=Screen(native=true);empty.open();empty.page().toggle(bob);empty.draw();empty.page().confirm();empty.finishIo()
  check(empty.closes==1&&empty.selected.isEmpty()&&Memory.saves.single().ids==emptyList<String>())
  val stale=Screen(native=true);stale.open();stale.page().confirm();stale.valid=false;stale.finishIo();check(stale.selected.isEmpty()&&stale.sent.isEmpty())
 }
 scenario("real Composer failed send resets in-flight guard for an explicit retry") {
  val s=Screen();s.open();s.sendResult=false;s.button("发送").click();s.finishIo();check(s.sent.size==1&&s.closes==0&&s.state.failure.isNotBlank())
  s.sendResult=true;s.button("发送").click();s.finishIo();check(s.sent.size==2&&s.closes==1&&Memory.saves.size==2)
 }
 println("PASS production UI memory: $cases scenarios; unchanged Composer/MemberDialog/persistSelection/restoreSelection and policies; controlled Compose slots + cancellable MAIN/IO continuations")
}
''',
}

WRAPPERS = '''
    fun renderComposer(activity:Activity,initial:List<Member>,load:()->List<Member>,valid:()->Boolean,
        send:(String,List<Member>)->Boolean,close:()->Unit,account:String,room:String,
        memoryKind:String="anonymous",composerTitle:String="匿名艾特",native:((List<Member>)->Unit)?=null) =
        Composer(activity,initial,load,valid,send,close,account,room,memoryKind,composerTitle,MentionDialogAnchor(activity),native)
    fun renderMembers(activity:Activity,initial:List<Member>,load:()->List<Member>,valid:()->Boolean,
        selected:(List<Member>)->Unit,close:()->Unit,account:String,room:String) =
        MemberDialog(activity,initial,load,valid,"发送",selected,close,account,room,MentionDialogAnchor(activity))
'''


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def main() -> None:
    before = SOURCE.read_bytes()
    text = before.decode('utf-8')
    fragments = {name: method(text, name) for name in METHODS}
    const = re.search(r'^    private const val MAX_SELECTED = \d+\s*$', text, re.M).group()
    member = re.search(r'^    data class Member\([^\n]+\)\s*$', text, re.M).group()
    production = ('package t.mma.ui.miuix\nimport android.app.Activity\nimport android.widget.Toast\n'
                  'import kotlinx.coroutines.*\nimport t.mma.utils.HLog\n'
                  'import t.mma.hooks.items.mentionextension.MentionSelectionMemory\n'
                  'typealias Member=Production.Member\nobject Production {\n' + const + '\n' + member + '\n'
                  + '\n\n'.join(fragments.values()) + '\n' + WRAPPERS + '}\n')
    report = ROOT / 'build/reports/mention-selection-ui-memory'
    fixtures = report / 'fixtures'
    fixtures.mkdir(parents=True, exist_ok=True)
    (report / 'MentionSelectionDialogs.kt').write_bytes(before)
    (fixtures / 'Production.kt').write_text(production, encoding='utf-8')
    for name, content in FIXTURES.items():
        (fixtures / name).write_text(content, encoding='utf-8')
    tool = next((p / '.toolchain' for p in (ROOT, *ROOT.parents) if (p / '.toolchain').is_dir()), None)
    configured = os.environ.get('KOTLIN_LIB_DIR')
    if configured:
        lib = Path(configured)
    elif Path('/tmp/pl-kotlin-libs').is_dir():
        lib = Path('/tmp/pl-kotlin-libs')
    elif tool:
        lib = next((tool / 'gradle-home/wrapper/dists/gradle').glob('*/gradle-*/lib'))
    else:
        raise FileNotFoundError('Set KOTLIN_LIB_DIR to cached Kotlin compiler dependencies')
    executable = 'java.exe' if os.name == 'nt' else 'java'
    java = os.environ.get('VOICE_TEST_JAVA')
    if not java and os.environ.get('JAVA_HOME'):
        java = str(Path(os.environ['JAVA_HOME']) / 'bin' / executable)
    if not java:
        java = shutil.which('java') or next((str(jdk) for parent in (ROOT, *ROOT.parents)
                                             for jdk in (parent / '.toolchain').glob(f'jdk-*/bin/{executable}')), None)
    if not java:
        raise FileNotFoundError('Set JAVA_HOME or VOICE_TEST_JAVA to a JDK installation')
    stdlib = next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
    jar = report / 'ui-memory.jar'
    command = [str(java), '-Xmx512m', '-cp', str(lib / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
               '-nowarn', '-no-stdlib', '-no-reflect', '-classpath', str(stdlib), '-d', str(jar),
               *map(str, fixtures.glob('*.kt'))]
    compiled = subprocess.run(command, cwd=ROOT, capture_output=True, encoding='utf-8', errors='replace', timeout=120)
    (report / 'command.json').write_text(json.dumps(command, indent=2), encoding='utf-8')
    (report / 'compiler.log').write_text(compiled.stdout + compiled.stderr, encoding='utf-8')
    print(compiled.stdout + compiled.stderr, end='', flush=True)
    result = None
    if compiled.returncode == 0:
        result = subprocess.run([str(java), '-cp', os.pathsep.join((str(jar), str(stdlib))),
                                 't.mma.ui.miuix.TestsKt'], cwd=ROOT, capture_output=True,
                                encoding='utf-8', errors='replace', timeout=45)
        (report / 'execution.log').write_text(result.stdout + result.stderr, encoding='utf-8')
        print(result.stdout + result.stderr, end='', flush=True)
    after = SOURCE.read_bytes()
    passed = compiled.returncode == 0 and result is not None and result.returncode == 0 and before == after
    executed = re.findall(r'^PASS (.+)$', result.stdout, re.M) if result is not None else []
    scenarios = [label for label in executed if not label.startswith('production UI memory:')]
    summary = {'passed': passed, 'scenario_count': len(scenarios), 'scenarios': scenarios,
               'compile_exit': compiled.returncode,
               'execution_exit': result.returncode if result is not None else None,
               'production_source': str(SOURCE.relative_to(ROOT)),
               'source_sha256_before': digest(before), 'source_sha256_after': digest(after),
               'source_unchanged': before == after, 'unchanged_method_sha256': {
                   name: digest(fragment.encode('utf-8')) for name, fragment in fragments.items()},
               'methods_copied_verbatim': list(fragments), 'controlled_doubles': list(FIXTURES),
               'android_rendering': False, 'gradle_invoked': False, 'network_or_device_sends': False}
    (report / 'result.json').write_text(json.dumps(summary, indent=2), encoding='utf-8')
    if not passed:
        raise SystemExit('FAIL UI memory execution or concurrent source edit; see ' + str(report))
    print('Evidence: ' + str(report), flush=True)


if __name__ == '__main__':
    main()
