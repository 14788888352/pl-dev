"""Integrate the real avatar Composer, Directory, UI owners and selection Memory on JVM.

Reuses controlled Compose slots/coroutines from test_mention_selection_ui_memory.py
and explicit Android/host collaborators from test_mention_member_runtime.py.
The complete production HiddenAtComposerRuntime, MentionMemberDirectory and
MentionSelectionMemory are compiled directly, unchanged. Complete production
showComposer/showMembers/Composer/MemberDialog and picker-policy declarations are
copied verbatim; only imports/layout/dialog plumbing are controlled collaborators.

Real file-backed selection records cross fresh Context/preferences wrappers.
This is not Android rendering, FastKV, the native avatar locator or actual message
transport. No Gradle, downloads, credentials or device/network sends are involved.
Use --ui-source with the pre-fix UI source and a separate --report-dir for a
negative control: the explicit-empty text-avatar scenario must reject that source.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

# Importing reusable fixtures must not rewrite an existing __pycache__ file.
sys.dont_write_bytecode = True
import test_mention_selection_ui_memory as ui
import test_mention_member_runtime as avatar

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'app/src/main/java/t/mma'
UI_SOURCE = MAIN / 'ui/miuix/MentionSelectionDialogs.kt'
PRODUCTION = (
    MAIN / 'hooks/items/hiddenat/HiddenAtComposerRuntime.kt',
    MAIN / 'hooks/items/mentionextension/MentionMemberDirectory.kt',
    MAIN / 'hooks/items/mentionextension/MentionSelectionMemory.kt',
)
METHODS = ('showComposer', 'showMembers', *ui.METHODS)

ANDROID = r'''package android.content
open class Context(val root:java.io.File) {open val applicationContext:Context get()=this}
open class ContextWrapper(val baseContext:Context):Context(baseContext.root) {
 override val applicationContext:Context get()=baseContext.applicationContext
}
interface SharedPreferences {
 fun getBoolean(k:String,d:Boolean):Boolean
 fun getString(key:String,default:String?):String?
 fun edit():Editor
 fun registerOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener)
 fun unregisterOnSharedPreferenceChangeListener(l:OnSharedPreferenceChangeListener)
 fun interface OnSharedPreferenceChangeListener {fun onSharedPreferenceChanged(p:SharedPreferences,k:String?)}
 interface Editor {fun putString(key:String,value:String?):Editor;fun commit():Boolean}
}
class Prefs:SharedPreferences {
 var enabled=false;var textEnabled=true
 val listeners=mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
 override fun getBoolean(k:String,d:Boolean)=if(k=="text_enable")textEnabled else enabled
 override fun getString(key:String,default:String?)=default
 override fun edit():SharedPreferences.Editor=error("Config edits belong to the separate real-settings test")
 override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners+=l}
 override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){listeners-=l}
}
'''
ACTIVITY = r'''package android.app
import android.os.Bundle
open class Application(root:java.io.File):android.content.Context(root) {
 val callbacks=mutableListOf<ActivityLifecycleCallbacks>()
 fun registerActivityLifecycleCallbacks(c:ActivityLifecycleCallbacks){callbacks+=c}
 fun unregisterActivityLifecycleCallbacks(c:ActivityLifecycleCallbacks){callbacks-=c}
 interface ActivityLifecycleCallbacks {
  fun onActivityPaused(a:Activity);fun onActivityDestroyed(a:Activity)
  fun onActivityCreated(a:Activity,b:Bundle?);fun onActivityStarted(a:Activity);fun onActivityResumed(a:Activity)
  fun onActivityStopped(a:Activity);fun onActivitySaveInstanceState(a:Activity,b:Bundle)
 }
}
class Activity(val app:Application):android.content.ContextWrapper(app) {
 var isFinishing=false;var isDestroyed=false
}
'''
STORAGE = r'''package t.mma.preferences
import android.content.*
import java.io.File
import kotlinx.coroutines.Scheduler
object HchatStorage {
 data class Call(val operation:String,val name:String,val application:Boolean,val lane:String)
 val calls=mutableListOf<Call>();var mode="";var failName="";var commits=0
 private fun fail(name:String,stage:String)=mode==stage&&(failName.isEmpty()||failName==name)
 private fun record(c:Context,name:String,operation:String) {
  check(Scheduler.lane=="IO"){"Real Memory must run on IO, operation=$operation"}
  calls+=Call(operation,name,c !is android.app.Activity,Scheduler.lane)
 }
 fun preferences(c:Context,name:String):SharedPreferences {
  check(name in setOf("Hchat_mention_selection_memory","Hchat_text_hidden_selection_memory"))
  record(c,name,"open");if(fail(name,"open"))error("fixture storage-open failure")
  return Prefs(c,File(c.root,name))
 }
 class Prefs(val context:Context,val file:File):SharedPreferences {
  override fun getBoolean(k:String,d:Boolean)=d
  override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){}
  override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener){}
  override fun getString(key:String,default:String?):String? {
   check(key=="selections_v1");record(context,file.name,"read")
   if(fail(file.name,"read"))error("fixture storage-read failure")
   return if(file.exists())file.readText(Charsets.UTF_8) else default
  }
  override fun edit():SharedPreferences.Editor {
   record(context,file.name,"edit")
   return object:SharedPreferences.Editor {
    var value:String?=null
    override fun putString(key:String,value:String?):SharedPreferences.Editor {
     check(key=="selections_v1");record(context,file.name,"put");this.value=value;return this
    }
    override fun commit():Boolean {
     record(context,file.name,"commit");commits++
     if(fail(file.name,"commit"))return false
     file.writeText(checkNotNull(value),Charsets.UTF_8);return true
    }
   }
  }
 }
 fun reset(){calls.clear();mode="";failName="";commits=0}
}
'''
APIS = r'''package t.mma.hooks.api.core
object State {
 var self="self";var talker="room@chatroom";var raw:List<String>?=listOf("alice","bob","self")
 var fallback=listOf("alice","bob");var names=mapOf("bob" to "最新群Bob","alice" to "最新群Alice")
 var roomQueries=0;var fallbackQueries=0;var nameQueries=0
 var omitProfiles=false;var switchAccount=false
 val batches=mutableListOf<List<String>>()
 fun reset(){
  self="self";talker="room@chatroom";raw=listOf("alice","bob","self");fallback=listOf("alice","bob")
  names=mapOf("bob" to "最新群Bob","alice" to "最新群Alice");roomQueries=0;fallbackQueries=0;nameQueries=0
  omitProfiles=false;switchAccount=false;batches.clear()
 }
}
object WeChatApis {fun contact()=Contact();fun chatPage():ChatPage?=ChatPage()}
class ChatPage {fun currentTalker()=State.talker}
class Contact {fun account():Account?=Account();fun contacts():Contacts?=Contacts();fun chatrooms():Chatrooms?=Chatrooms()}
class Account {fun selfWxId()=State.self}
data class Profile(val wxId:String,val nickname:String,val avatarUrl:String="",val avatarBackupUrl:String="")
class Chatrooms {fun getMemberIds(t:String):List<String>? {State.roomQueries++;return State.raw}}
class Contacts {
 fun getGroupMemberIds(t:String):List<String>{State.fallbackQueries++;return State.fallback}
 fun getGroupMemberRoomDisplayNames(t:String):Map<String,String>{State.nameQueries++;return State.names}
 fun getContactsByIds(ids:List<String>):List<Profile>{
  State.batches+=ids.toList();if(State.switchAccount)State.self="other"
  return if(State.omitProfiles)emptyList() else ids.map{Profile(it,"新昵称-$it","new-avatar-$it","new-backup-$it")}
 }
}
'''
DIALOG = r'''package t.mma.ui.miuix
import android.app.Activity
object VoiceForwardMiuixDialog {
 interface DialogHandle {fun close();fun isShowing():Boolean}
 class Handle(val activity:Activity,val dismissed:()->Unit,val content:((()->Unit)->Unit)):DialogHandle {
  val state=Composition();var showing=true;var closes=0
  fun draw(){if(showing)state.draw{content{close()}}}
  override fun isShowing()=showing
  override fun close(){if(showing){showing=false;closes++;state.dispose();dismissed()}}
 }
 val handles=mutableListOf<Handle>()
 fun show(activity:Activity,onDismiss:()->Unit,content:((()->Unit)->Unit)):DialogHandle =
  Handle(activity,onDismiss,content).also{handles+=it}
}
'''
TESTS = r'''package t.mma.ui.miuix
import android.app.Application
import android.app.Activity
import android.content.Context
import android.view.View
import java.io.File
import kotlinx.coroutines.Scheduler as Tasks
import t.mma.hooks.api.core.State
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.hiddenat.HiddenAtComposerRuntime
import t.mma.hooks.items.hiddenat.HiddenAtRuntime
import t.mma.hooks.items.hiddenat.Store as Config
import t.mma.hooks.items.hideavatar.ChatAvatarBinding as Avatar
import t.mma.hooks.items.mentionextension.MentionMemberDirectory as Directory
import t.mma.hooks.items.mentionextension.MentionSelectionMemory as Memory
import t.mma.preferences.HchatStorage as Storage
import t.mma.utils.HLog

private const val TEXT="Hchat_text_hidden_selection_memory"
private const val LEGACY="Hchat_mention_selection_memory"
private var cases=0
private val rigs=mutableListOf<Rig>()
private var assertions=0
private fun expect(value:Boolean,message:String){assertions++;check(value){message}}
private fun ids(values:List<Member>)=values.map{it.id}
private fun <T> io(block:()->T):T {val old=Tasks.lane;Tasks.lane="IO";try{return block()}finally{Tasks.lane=old}}
private fun save(root:File,kind:String,users:List<String>,account:String="self",room:String="room@chatroom") {
 expect(io{Memory.save(Context(root),kind,account,room,users)},"fixture seed save failed for $kind")
}
private fun load(root:File,kind:String="text_hidden",account:String="self",room:String="room@chatroom") =
 io{Memory.load(Context(root),kind,account,room)}
private fun text(root:File,name:String):String?=File(root,name).takeIf{it.exists()}?.readText(Charsets.UTF_8)
private fun legacySeed(root:File):String {
 save(root,"anonymous",listOf("legacy-person"));save(root,"emoji",listOf("legacy-emoji"))
 return checkNotNull(text(root,LEGACY))
}
private fun assertOnly(name:String,from:Int=0) {
 val calls=Storage.calls.drop(from)
 expect(calls.isNotEmpty(),"expected actual Memory to open $name")
 expect(calls.all{it.name==name&&it.lane=="IO"},"unexpected store or IO lane: $calls")
 expect(calls.filter{it.operation in listOf("edit","put","commit")}.all{it.application},"UI writes require application context")
}
private fun selected(h:VoiceForwardMiuixDialog.Handle)=checkNotNull(h.state.page).selected
private fun page(h:VoiceForwardMiuixDialog.Handle)=checkNotNull(h.state.page)
private fun button(h:VoiceForwardMiuixDialog.Handle,name:String)=h.state.buttons.single{it.text==name}
private fun settle(h:VoiceForwardMiuixDialog.Handle){Tasks.settle();h.draw()}
private fun choose(h:VoiceForwardMiuixDialog.Handle){button(h,"选择其他群成员").click();h.draw()}
private fun confirm(h:VoiceForwardMiuixDialog.Handle){page(h).confirm();settle(h)}
private fun edit(h:VoiceForwardMiuixDialog.Handle,value:String){checkNotNull(h.state.field).edit(value);h.draw()}
private fun send(h:VoiceForwardMiuixDialog.Handle){button(h,"发送").click();settle(h)}

private class Rig(root:File,val account:String="self",val room:String="room@chatroom",val textMode:Boolean=true) {
 val app=Application(root);val activity=Activity(app);val sender=HiddenAtRuntime()
 val owner:HiddenAtComposerRuntime
 val view=View(activity);var nativeCalls=0
 init {
  expect(Avatar.subscribers.isEmpty(),"previous avatar subscriber leaked")
  State.self=account;State.talker=room
  Config.prefs.enabled=!textMode;Config.prefs.textEnabled=textMode
  owner=HiddenAtComposerRuntime(FeatureContext(app),sender)
  owner.install();expect(DexInstallScheduler.tickets.last().run()==true,"avatar subscription failed")
  view.setOnLongClickListener{nativeCalls++;true};view.isLongClickable=false
  rigs+=this
 }
 fun start(member:String="bob"):VoiceForwardMiuixDialog.Handle {
  val before=State.roomQueries
  Avatar.emit(view,room,member)
  expect(State.roomQueries==before,"row binding queried roster")
  val count=VoiceForwardMiuixDialog.handles.size
  expect(view.performLongClick(),"native long press did not open Composer")
  expect(VoiceForwardMiuixDialog.handles.size==count+1,"production showComposer was not reached")
  expect(nativeCalls==0,"owned group avatar fell back to native listener")
  return VoiceForwardMiuixDialog.handles.last().also{it.draw()}
 }
 fun open(member:String="bob")=start(member).also{settle(it)}
 fun close(){owner.destroy();android.os.Tasks.drain()}
}
private fun emoji(root:File,initial:List<Member> = emptyList()):Pair<VoiceForwardMiuixDialog.Handle,MutableList<List<Member>>> {
 val out=mutableListOf<List<Member>>()
 val activity=Activity(Application(root))
 MentionSelectionDialogs.showMembers(activity,initialMembers=initial,
  loadMembers={Directory.load(State.talker)},isValid={true},
  onSelected={out+=it.toList()},memoryAccount=State.self,memoryTalker=State.talker)
 val h=VoiceForwardMiuixDialog.handles.last();h.draw();settle(h)
 return h to out
}
private fun scenario(root:File,name:String,block:(File)->Unit) {
 Tasks.reset();Storage.reset();State.reset();HLog.errors.clear();android.widget.Notices.texts.clear()
 expect(Avatar.subscribers.isEmpty()&&Config.prefs.listeners.isEmpty(),"prior runtime leaked")
 val dir=File(root,"case-${cases+1}");expect(dir.mkdirs(),"expected a fresh scenario storage directory")
 try {
  block(dir)
  cases++;println("PASS $name")
 } catch(cause:Throwable){throw AssertionError(name,cause)}
 finally {
  VoiceForwardMiuixDialog.handles.toList().forEach{it.close()}
  rigs.toList().forEach{it.close()};rigs.clear();Tasks.settle();Storage.mode="";Storage.failName=""
  expect(Avatar.subscribers.isEmpty()&&Config.prefs.listeners.isEmpty(),"runtime cleanup leaked")
 }
}
fun main(args:Array<String>) {
 val root=File(args.single());expect(root.mkdirs(),"expected unique integration storage root")
 scenario(root,"real avatar first-use text Composer uses roster-fresh seed with no eager persistence") { dir ->
  val legacy=legacySeed(dir);val commits=Storage.commits;val mark=Storage.calls.size
  expect(load(dir)==null,"text scope should be absent")
  val rig=Rig(dir);val h=rig.open()
  expect(State.roomQueries==1&&State.fallbackQueries==0&&State.nameQueries==1,"expected one roster snapshot")
  expect(h.state.title=="文本隐藏艾特","runtime chose wrong Composer kind/title")
  expect(Storage.commits==commits&&!File(dir,TEXT).exists(),"opening first-use picker must not create memory")
  choose(h);val current=selected(h).single()
  expect(current.id=="bob"&&current.nickname=="最新群Bob","avatar seed lost roster nickname")
  expect(current.avatarUrl=="new-avatar-bob"&&current.avatarBackupUrl=="new-backup-bob","avatar seed kept placeholder payload")
  expect(text(dir,LEGACY)==legacy,"text initialization changed legacy bytes")
  h.close();assertOnly(TEXT,mark);expect(Storage.commits==commits,"cancel persisted automatic seed")
 }
 for((label,remembered,wanted) in listOf(
  Triple("explicit empty",emptyList<String>(),listOf("bob")),
  Triple("nonempty old selection",listOf("alice"),listOf("bob","alice")),
  Triple("all departed or current-self",listOf("gone","self"),listOf("bob")),
  Triple("already contains avatar",listOf("alice","bob"),listOf("bob","alice"))
 )) scenario(root,"real avatar text $label merges current seed and real stored IDs without opening legacy store") { dir ->
  val legacy=legacySeed(dir);save(dir,"text_hidden",remembered)
  val before=text(dir,TEXT);val commits=Storage.commits;val mark=Storage.calls.size
  val rig=Rig(dir);val h=rig.open();choose(h)
  expect(ids(selected(h))==wanted,"wrong merged text selection for $label: ${ids(selected(h))}")
  expect(text(dir,TEXT)==before&&Storage.commits==commits,"initialization silently rewrote memory")
  expect(page(h).members.first().id in wanted,"selected-first roster ordering changed")
  expect(selected(h).all{it.id!="self"&&it.id!="gone"},"stale/current-self memory survived roster filtering")
  confirm(h);expect(load(dir)==wanted,"real confirmed selection did not round-trip")
  val payload="  文本正文<&>\r\n尾部  ";edit(h,payload);send(h)
  val sent=rig.sender.sent.single()
  expect(sent.users==wanted&&sent.text==payload&&sent.textCard,"runtime callback lost selected IDs or content")
  expect(!h.isShowing()&&h.closes==1,"successful send did not close exactly once")
  expect(text(dir,LEGACY)==legacy,"text UI writes changed legacy bytes")
  assertOnly(TEXT,mark)
 }
 scenario(root,"499 remembered IDs retain current avatar first and leave all 700 roster candidates reachable") { dir ->
  val legacy=legacySeed(dir);save(dir,"text_hidden",(1..499).map{"u$it"})
  State.raw=(1..700).map{"u$it"}+listOf("self"," u1 ");State.names=emptyMap()
  val mark=Storage.calls.size;val rig=Rig(dir);val h=rig.open("u700");choose(h)
  val wanted=listOf("u700")+(1..498).map{"u$it"}
  expect(ids(selected(h))==wanted,"499 cap dropped current avatar or changed memory order")
  expect(page(h).members.size==700&&page(h).members.any{it.id=="u499"},"cap truncated candidate roster")
  expect(State.batches.map{it.size}==listOf(200,200,200,100),"directory SQL batching changed")
  confirm(h);send(h);expect(rig.sender.sent.single().users==wanted,"499 capped selection failed real callback")
  expect(load(dir)==wanted&&text(dir,LEGACY)==legacy,"499 result failed isolated Memory round-trip")
  assertOnly(TEXT,mark)
 }
 scenario(root,"499 history containing avatar deduplicates it before applying cap") { dir ->
  save(dir,"text_hidden",(1..499).map{"u$it"});State.raw=(1..700).map{"u$it"};State.names=emptyMap()
  val rig=Rig(dir);val h=rig.open("u250");choose(h)
  val wanted=listOf("u250")+(1..499).map{"u$it"}.filter{it!="u250"}
  expect(ids(selected(h))==wanted&&selected(h).size==499,"duplicate seed consumed an extra selection slot")
 }
 scenario(root,"manual avatar deselection is effective for current send and next long press explicitly re-adds it") { dir ->
  val legacy=legacySeed(dir);save(dir,"text_hidden",listOf("alice"));val rig=Rig(dir);val h=rig.open();choose(h)
  page(h).toggle(page(h).members.single{it.id=="bob"});h.draw()
  expect(ids(selected(h))==listOf("alice"),"manual deselection immediately re-added avatar")
  confirm(h);expect(load(dir)==listOf("alice"),"manual deselection was not persisted")
  send(h);expect(rig.sender.sent.single().users==listOf("alice"),"send callback re-added manually removed avatar")
  val reopened=rig.open();choose(reopened)
  expect(ids(selected(reopened))==listOf("bob","alice"),"new long press should establish its own current seed")
  expect(text(dir,LEGACY)==legacy,"manual text editing changed legacy bytes")
 }
 scenario(root,"manual clear-all confirms an explicit empty record and current-session send remains recipient-gated") { dir ->
  val legacy=legacySeed(dir);save(dir,"text_hidden",listOf("alice"));val rig=Rig(dir);val h=rig.open();choose(h)
  val chosen=ids(selected(h))
  for(id in chosen){page(h).toggle(page(h).members.single{it.id==id});h.draw()}
  expect(selected(h).isEmpty(),"manual clear-all did not remain empty")
  confirm(h);expect(load(dir)==emptyList<String>(),"explicit empty confirmation was not persisted")
  val commits=Storage.commits;send(h)
  expect(rig.sender.sent.isEmpty()&&h.state.failure=="至少选择1位成员","empty current-session selection bypassed send gate")
  expect(Storage.commits==commits&&text(dir,LEGACY)==legacy,"blocked empty send touched storage")
 }
 scenario(root,"canceling pending edits and closing Composer never saves automatic seed or pending changes") { dir ->
  val legacy=legacySeed(dir);save(dir,"text_hidden",listOf("alice"));val before=text(dir,TEXT);val commits=Storage.commits
  val rig=Rig(dir);val h=rig.open();choose(h)
  page(h).toggle(page(h).members.single{it.id=="bob"});h.draw();page(h).back();h.draw()
  choose(h);expect(ids(selected(h))==listOf("bob","alice"),"back published unconfirmed pending edit")
  h.close();expect(Storage.commits==commits&&text(dir,TEXT)==before&&text(dir,LEGACY)==legacy,"cancel persisted changes")
  expect(rig.sender.sent.isEmpty(),"cancel sent a message")
 }
 scenario(root,"real Memory hashes isolate text account and room scopes across avatar openings") { dir ->
  val legacy=legacySeed(dir)
  save(dir,"text_hidden",listOf("alice"))
  save(dir,"text_hidden",listOf("carol"),account="other")
  save(dir,"text_hidden",listOf("dave"),room="other@chatroom")
  val mark=Storage.calls.size
  for((account,room,wanted) in listOf(
   Triple("self","room@chatroom",listOf("bob","alice")),
   Triple("other","room@chatroom",listOf("bob","carol")),
   Triple("self","other@chatroom",listOf("bob","dave")),
   Triple("other","other@chatroom",listOf("bob"))
  )) {
   State.raw=listOf("alice","bob","carol","dave",account)
   val rig=Rig(dir,account,room);val h=rig.open();choose(h)
   expect(ids(selected(h))==wanted,"scope leaked selection into $account / $room")
   confirm(h);rig.close()
  }
  expect(load(dir)==listOf("bob","alice"),"default captured scope changed")
  expect(load(dir,account="other")==listOf("bob","carol"),"other account scope changed")
  expect(load(dir,room="other@chatroom")==listOf("bob","dave"),"other room scope changed")
  expect(load(dir,account="other",room="other@chatroom")==listOf("bob"),"new scope failed round-trip")
  expect(text(dir,LEGACY)==legacy,"scope writes changed legacy bytes");assertOnly(TEXT,mark)
 }
 for((label,remembered,wanted) in listOf(
  Triple("null",null,listOf("bob")),Triple("explicit empty",emptyList<String>(),emptyList()),
  Triple("nonempty",listOf("alice"),listOf("alice")),Triple("all departed",listOf("gone","self"),emptyList())
 )) scenario(root,"legacy anonymous $label preserves memory-over-seed semantics with real Memory") { dir ->
  save(dir,"text_hidden",listOf("text-person"));val textBefore=text(dir,TEXT)
  if(remembered!=null)save(dir,"anonymous",remembered)
  val before=text(dir,LEGACY);val commits=Storage.commits;val mark=Storage.calls.size
  val rig=Rig(dir,textMode=false);val h=rig.open();choose(h)
  expect(h.state.title=="选择群成员"&&ids(selected(h))==wanted,"legacy anonymous restore changed for $label")
  expect(Storage.commits==commits&&text(dir,LEGACY)==before,"legacy initialization saved unexpectedly")
  confirm(h);send(h)
  if(wanted.isEmpty())expect(rig.sender.sent.isEmpty(),"legacy empty selection sent")
  else expect(rig.sender.sent.single().users==wanted&&!rig.sender.sent.single().textCard,"legacy sender carrier changed")
  expect(text(dir,TEXT)==textBefore,"legacy anonymous UI touched text memory")
  assertOnly(LEGACY,mark)
 }
 for((label,remembered,wanted) in listOf(
  Triple("null",null,listOf("bob")),Triple("explicit empty",emptyList<String>(),emptyList()),
  Triple("nonempty",listOf("alice"),listOf("alice")),Triple("all departed",listOf("gone","self"),emptyList())
 )) scenario(root,"legacy emoji $label preserves MemberDialog restoration and dispatch gate with real Memory") { dir ->
  save(dir,"text_hidden",listOf("text-person"));val textBefore=text(dir,TEXT)
  save(dir,"anonymous",listOf("legacy-anonymous"));val anonymous=load(dir,"anonymous")
  if(remembered!=null)save(dir,"emoji",remembered)
  val commits=Storage.commits;val before=text(dir,LEGACY);val mark=Storage.calls.size
  val(h,out)=emoji(dir,listOf(Member("bob","placeholder","stale-avatar")))
  expect(ids(selected(h))==wanted,"legacy emoji restore changed for $label")
  expect(Storage.commits==commits&&text(dir,LEGACY)==before,"MemberDialog initialization saved")
  expect(page(h).confirmEnabled==wanted.isNotEmpty(),"emoji confirmation empty gate changed")
  page(h).confirm();settle(h)
  if(wanted.isEmpty())expect(out.isEmpty()&&h.isShowing(),"empty emoji confirmation dispatched")
  else {
   expect(ids(out.single())==wanted&&!h.isShowing(),"emoji real callback selected wrong IDs")
   expect(out.single().single().avatarUrl=="new-avatar-${wanted.single()}","emoji kept stale payload")
  }
  expect(load(dir,"anonymous")==anonymous&&text(dir,TEXT)==textBefore,"emoji crossed kind/store boundary")
  assertOnly(LEGACY,mark)
 }
 scenario(root,"emoji runtime-style default empty seed with absent history stays empty") { dir ->
  val(h,out)=emoji(dir)
  expect(selected(h).isEmpty()&&!page(h).confirmEnabled,"emoji default seed gained avatar behavior")
  page(h).confirm();settle(h);expect(out.isEmpty()&&Storage.commits==0,"empty default emoji dispatched or persisted")
 }
 scenario(root,"missing roster avatar still stays excluded and never bypasses recipient gate") { dir ->
  val legacy=legacySeed(dir);save(dir,"text_hidden",listOf("gone"));State.raw=listOf("alice","self")
  val rig=Rig(dir);val h=rig.open();choose(h)
  expect(selected(h).isEmpty()&&page(h).members.none{it.id=="bob"},"text fix trusted an avatar absent from roster")
  page(h).back();h.draw();send(h)
  expect(rig.sender.sent.isEmpty()&&text(dir,LEGACY)==legacy,"missing-roster seed sent or changed legacy")
 }
 scenario(root,"missing contact profiles preserve valid roster ID while empty primary roster uses existing fallback") { dir ->
  State.raw=emptyList();State.fallback=listOf("bob","bob","self");State.names=emptyMap();State.omitProfiles=true
  val rig=Rig(dir);val h=rig.open();choose(h)
  val member=selected(h).single()
  expect(member.id=="bob"&&member.nickname=="bob"&&member.avatarUrl=="","profile absence wrongly removed valid roster ID")
  expect(State.roomQueries==1&&State.fallbackQueries==1,"directory fallback changed")
 }
 scenario(root,"self avatar is not reintroduced by text merge") { dir ->
  save(dir,"text_hidden",listOf("self","alice"));val rig=Rig(dir);val h=rig.open("self");choose(h)
  expect(ids(selected(h))==listOf("alice"),"invalid/self seed bypassed production Directory filtering")
 }
 scenario(root,"corrupt text memory falls back to avatar without eager repair and repairs only text on send") { dir ->
  val legacy=legacySeed(dir);File(dir,TEXT).writeText("corrupt-fixture",Charsets.UTF_8)
  val mark=Storage.calls.size;val rig=Rig(dir);val h=rig.open();choose(h)
  expect(ids(selected(h))==listOf("bob")&&text(dir,TEXT)=="corrupt-fixture","corrupt load lost seed or auto-repaired")
  page(h).back();h.draw();send(h)
  expect(rig.sender.sent.single().users==listOf("bob")&&load(dir)==listOf("bob"),"corrupt text recovery failed")
  expect(text(dir,LEGACY)==legacy,"text recovery rebuilt legacy store");assertOnly(TEXT,mark)
 }
 scenario(root,"text commit failure preserves current merged selection for send and leaves legacy bytes intact") { dir ->
  val legacy=legacySeed(dir);save(dir,"text_hidden",emptyList());val before=text(dir,TEXT)
  Storage.mode="commit";Storage.failName=TEXT;val rig=Rig(dir);val h=rig.open();send(h)
  expect(rig.sender.sent.single().users==listOf("bob"),"failed memory save blocked current selection")
  expect(android.widget.Notices.texts.any{it.contains("选人记忆保存失败")},"save failure was not surfaced")
  expect(text(dir,TEXT)==before&&text(dir,LEGACY)==legacy,"failed commit changed isolated files")
 }
 for(change in listOf("account","room")) scenario(root,"real avatar $change switch after IO prevents selection publication and sends") { dir ->
  val legacy=legacySeed(dir);val rig=Rig(dir);val h=rig.start()
  Tasks.mainAll();Tasks.ioStep()
  if(change=="account")State.self="other" else State.talker="other@chatroom"
  Tasks.mainAll();h.draw()
  expect(!button(h,"发送").enabled,"late invalid scope enabled send")
  button(h,"发送").action();Tasks.settle()
  expect(rig.sender.sent.isEmpty()&&!File(dir,TEXT).exists()&&text(dir,LEGACY)==legacy,"late invalid load persisted or sent")
 }
 for(change in listOf("account","room")) scenario(root,"real avatar $change switch during save prevents send and retains captured storage scope") { dir ->
  val legacy=legacySeed(dir);save(dir,"text_hidden",listOf("alice"));val rig=Rig(dir);val h=rig.open()
  button(h,"发送").click();Tasks.mainAll();Tasks.ioStep()
  if(change=="account")State.self="other" else State.talker="other@chatroom"
  Tasks.settle();h.draw()
  expect(rig.sender.sent.isEmpty()&&h.isShowing(),"invalid scope still reached sender or closed")
  expect(load(dir)==listOf("bob","alice"),"confirmed IDs were not saved in captured original scope")
  expect(load(dir,account="other")==null&&load(dir,room="other@chatroom")==null,"late scope switch redirected memory")
  expect(text(dir,LEGACY)==legacy,"late text save changed legacy bytes")
 }
 println("PASS integrated text-avatar selection: $cases scenarios; $assertions assertions; actual avatar owner + Directory + UI owners + Memory")
}
'''


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def toolchain() -> tuple[Path, Path]:
    tool = next((p / '.toolchain' for p in (ROOT, *ROOT.parents)
                 if (p / '.toolchain').is_dir()), None)
    configured = os.environ.get('KOTLIN_LIB_DIR') or os.environ.get('VOICE_TEST_KOTLIN_LIB')
    if configured:
        lib = Path(configured)
    elif tool and (tool / 'folded-kotlin').is_dir():
        lib = tool / 'folded-kotlin'
    elif Path('/tmp/pl-kotlin-libs').is_dir():
        lib = Path('/tmp/pl-kotlin-libs')
    elif tool:
        lib = next((tool / 'gradle-home/wrapper/dists/gradle').glob('*/gradle-*/lib'))
    else:
        raise FileNotFoundError('Set KOTLIN_LIB_DIR to cached Kotlin compiler dependencies')
    java = os.environ.get('VOICE_TEST_JAVA')
    if not java and os.environ.get('JAVA_HOME'):
        java = str(Path(os.environ['JAVA_HOME']) / 'bin' / ('java.exe' if os.name == 'nt' else 'java'))
    if not java and tool:
        java = str(tool / 'jdk-21.0.13+9/bin' / ('java.exe' if os.name == 'nt' else 'java'))
    java = java or shutil.which('java')
    if not java:
        raise FileNotFoundError('Set VOICE_TEST_JAVA to the cached JDK executable')
    return Path(java), lib


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--ui-source', type=Path, default=UI_SOURCE,
                        help='UI source under test; may point to pre-fix source for a negative control')
    parser.add_argument('--report-dir', type=Path,
                        default=ROOT / 'build/reports/text-hidden-at-avatar-selection')
    args = parser.parse_args()
    source = args.ui_source.resolve()
    report = args.report_dir.resolve()
    fixtures_dir = report / 'fixtures'
    fixtures_dir.mkdir(parents=True, exist_ok=True)
    # Unique roots avoid deleting prior evidence and allow repeated independent runs.
    import uuid
    storage_root = report / ('storage-' + uuid.uuid4().hex)
    tracked = (source, *PRODUCTION, Path(ui.__file__).resolve(), Path(avatar.__file__).resolve())
    before = {path: path.read_bytes() for path in tracked}
    text = before[source].decode('utf-8')
    fragments = {name: ui.method(text, name) for name in METHODS}
    const = re.search(r'^    private const val MAX_SELECTED = \d+\s*$', text, re.M).group()
    member = re.search(r'^    data class Member\([^\n]+\)\s*$', text, re.M).group()
    production_ui = ('package t.mma.ui.miuix\nimport android.app.Activity\nimport android.widget.Toast\n'
                     'import kotlinx.coroutines.*\nimport t.mma.utils.HLog\n'
                     'import t.mma.hooks.items.mentionextension.MentionSelectionMemory\n'
                     'typealias Member=MentionSelectionDialogs.Member\nobject MentionSelectionDialogs {\n'
                     + const + '\n' + member + '\n' + '\n\n'.join(fragments.values()) + '\n}\n')
    fixtures = {name: ui.FIXTURES[name]
                for name in ('Toast.kt', 'Log.kt', 'Coroutines.kt', 'Compose.kt')}
    fixtures.update({name: avatar.FIXTURES[name]
                     for name in ('Os.kt', 'View.kt', 'Core.kt', 'Bindings.kt', 'Sender.kt', 'Draft.kt')})
    # KavaReflector is an explicit reflection collaborator; keep a single reused HLog.
    fixtures['Reflector.kt'] = avatar.FIXTURES['Utils.kt'].replace(
        'object HLog {fun e(s:String,t:Throwable){}}\n', '')
    fixtures.update({'Android.kt': ANDROID, 'Activity.kt': ACTIVITY, 'Storage.kt': STORAGE,
                     'Apis.kt': APIS, 'Dialog.kt': DIALOG, 'AvatarSelectionMain.kt': TESTS,
                     'MentionSelectionDialogs.kt': production_ui,
                     'Outgoing.kt': 'package t.mma.hooks.api.message\nobject OutgoingAtMessageHook {data class HostProfile(val talkerName:String="N0");fun hostProfile(c:t.mma.hooks.core.FeatureContext)=HostProfile()}\n'})
    fixture_paths = []
    for name, content in fixtures.items():
        path = fixtures_dir / name
        path.write_text(content, encoding='utf-8')
        fixture_paths.append(path)
    (report / 'production-ui-source.kt.txt').write_bytes(before[source])
    java, lib = toolchain()
    stdlib = next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
    jar = report / 'avatar-selection.jar'
    compile_command = [str(java), '-Xmx512m', '-Dfile.encoding=UTF-8', '-cp', str(lib / '*'),
                       'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                       '-classpath', str(stdlib), '-d', str(jar),
                       *map(str, PRODUCTION), *map(str, fixture_paths)]
    run_command = [str(java), '-Dfile.encoding=UTF-8', '-cp', os.pathsep.join((str(jar), str(stdlib))),
                   't.mma.ui.miuix.AvatarSelectionMainKt', str(storage_root)]
    commands = {'compile': compile_command, 'execute': run_command}
    (report / 'commands.json').write_text(json.dumps(commands, indent=2), encoding='utf-8')
    compiled = subprocess.run(compile_command, cwd=ROOT, capture_output=True, encoding='utf-8',
                              errors='replace', timeout=120)
    (report / 'compiler.log').write_text(compiled.stdout + compiled.stderr, encoding='utf-8')
    print(compiled.stdout + compiled.stderr, end='', flush=True)
    result = None
    if compiled.returncode == 0:
        result = subprocess.run(run_command, cwd=ROOT, capture_output=True, encoding='utf-8',
                                errors='replace', timeout=60)
        (report / 'execution.log').write_text(result.stdout + result.stderr, encoding='utf-8')
        print(result.stdout + result.stderr, end='', flush=True)
    after = {path: path.read_bytes() for path in tracked}
    unchanged = all(before[path] == after[path] for path in tracked)
    passed = compiled.returncode == 0 and result is not None and result.returncode == 0 and unchanged
    executed = re.findall(r'^PASS (.+)$', result.stdout, re.M) if result else []
    scenarios = [label for label in executed if not label.startswith('integrated text-avatar selection:')]
    counted = re.search(r'PASS integrated text-avatar selection: (\d+) scenarios; (\d+) assertions;',
                        result.stdout) if result else None
    evidence = {
        'passed': passed, 'scenario_count': len(scenarios), 'scenarios': scenarios,
        'assertion_count': int(counted.group(2)) if counted else None,
        'compile_exit': compiled.returncode, 'execution_exit': result.returncode if result else None,
        'production_source_unchanged': unchanged,
        'source_hashes': {str(path): {'before': digest(before[path]), 'after': digest(after[path])}
                          for path in tracked},
        'methods_copied_verbatim': {name: digest(fragment.encode('utf-8'))
                                    for name, fragment in fragments.items()},
        'complete_production_files_compiled': [str(path.relative_to(ROOT)) for path in PRODUCTION],
        'real_entry_chain': ['HiddenAtComposerRuntime avatar bind/long-click', 'showComposer',
                             'Composer', 'MentionMemberDirectory', 'MentionSelectionMemory'],
        'additional_real_ui_owner': 'MemberDialog via showMembers',
        'storage': 'file-backed controlled HchatStorage implementing production-used SharedPreferences signatures',
        'controlled_doubles': ['Compose state/layout/dispatch', 'coroutine MAIN/IO/cancellation',
                               'Android Views/Application/Activity/dialog window', 'ChatAvatarBinding native locator',
                               'WeChat contact/account/chat-page API', 'HiddenAtSettings configuration',
                               'HiddenAtRuntime send transport', 'HchatStorage preferences'],
        'fixture_sha256': {name: digest(content.encode('utf-8')) for name, content in fixtures.items()},
        'android_rendering': False, 'fastkv_executed': False, 'gradle_invoked': False,
        'network_or_device_sends': False, 'commands': commands,
    }
    (report / 'result.json').write_text(json.dumps(evidence, indent=2, ensure_ascii=False), encoding='utf-8')
    if not passed:
        raise SystemExit('FAIL integrated avatar selection or concurrent input edit; see ' + str(report))
    print('Evidence: ' + str(report), flush=True)


if __name__ == '__main__':
    main()
