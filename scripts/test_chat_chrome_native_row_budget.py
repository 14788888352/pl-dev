"""Execute production structural finders/notice/voice passes against native row boundaries."""
from pathlib import Path
import importlib.util
import os
import subprocess
import tempfile
root=Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('measure_contract', root/'scripts/test_chat_native_measure_contract.py')
contract=importlib.util.module_from_spec(spec);spec.loader.exec_module(contract)
source=(root/'app/src/main/java/t/mma/hooks/items/backgroundbeauty/BackgroundBeautyFeature.kt').read_text(encoding='utf-8')
header=(root/'app/src/main/java/t/mma/hooks/items/floatingchat/ChatHeaderMount.kt').read_text(encoding='utf-8')
background='\n'.join(contract.method(source,n).replace('private fun ','fun ',1) for n in ('findVisibleDescendant','findDescendant','isMajorSurface','applyChatNoticeSurfaces','applyChatVoiceSurfaces'))
header_helpers='\n'.join(contract.method(header,n).replace('private fun ','fun ',1) for n in ('isNativeListSurface','find'))
files={
'View.kt':'''package android.view
import android.graphics.Rect
open class View {
 var parent:ViewGroup?=null;var id=0;var isAttachedToWindow=true;var isShown=true
 var width=100;var height=100;var reads=0;var paints=0
 open fun getGlobalVisibleRect(rect:Rect):Boolean{rect.right=width;rect.bottom=height;return isShown}
 open fun <T:View> findViewById(key:Int):T?{reads++;@Suppress("UNCHECKED_CAST") return if(id==key)this as T else null}
}
open class ViewGroup:View(){val children=mutableListOf<View>();var childReads=0
 val childCount get()=children.size
 fun getChildAt(index:Int):View{childReads++;return children[index]}
 fun add(view:View){children.add(view);view.parent=this}
 override fun <T:View> findViewById(key:Int):T?{super.findViewById<T>(key)?.let{return it};for(v in children)v.findViewById<T>(key)?.let{return it};return null}
}
''',
'Rect.kt':'''package android.graphics
class Rect {var right=0;var bottom=0;fun width()=right;fun height()=bottom}
''',
'Widgets.kt':'''package android.widget
open class AbsListView:android.view.ViewGroup()
open class ScrollView:android.view.ViewGroup()
open class Button:android.view.View()
''',
'Recycler.kt':'package androidx.recyclerview.widget\nopen class RecyclerView:android.view.ViewGroup()',
'Custom.kt':'package nativehost\nclass OpaqueList:androidx.recyclerview.widget.RecyclerView()',
'Notice.kt':'package com.tencent.mm.ui.tipsbar\nclass ChatTipsBarGroup:android.view.ViewGroup()',
'Footer.kt':'package com.tencent.mm.pluginsdk.ui.chat\nclass ChatFooter:android.view.ViewGroup()',
'Speech.kt':'package com.tencent.mm.pluginsdk.ui\nclass SpeechInputLayout:android.view.ViewGroup()',
'Main.kt':'''import android.view.*
import android.widget.AbsListView
import android.widget.ScrollView
import android.graphics.Rect
import java.util.ArrayDeque
class HostState
object BackgroundBeautySettings {enum class Slot{CHAT}}
class Runtime {
 val MAX_SCAN_NODES=5000
 fun resourceId(name:String)=name.hashCode()
 fun hasClassName(view:View,name:String):Boolean{var c:Class<*>?=view.javaClass;while(c!=null){if(c.name==name)return true;c=c.superclass};return false}
 fun setTransparentSurface(state:HostState,view:View,slot:BackgroundBeautySettings.Slot,clearForeground:Boolean=false,preserveFeedback:Boolean=false){view.paints++}
BACKGROUND
}
class Header {
HEADER
}
fun main(){
 val runtime=Runtime();val h=Header();val state=HostState();val root=ViewGroup()
 val list=nativehost.OpaqueList();val row=ViewGroup();list.add(row);root.add(list)
 val fakeNotice=com.tencent.mm.ui.tipsbar.ChatTipsBarGroup();row.add(fakeNotice)
 val fakeVoice=android.widget.Button().apply{id="p6x".hashCode()};row.add(fakeVoice)
 repeat(10000){row.add(ViewGroup())}
 val footer=com.tencent.mm.pluginsdk.ui.chat.ChatFooter();root.add(footer)
 val voice=android.widget.Button().apply{id="p6x".hashCode()};footer.add(voice)
 val overlay=ViewGroup().apply{id="sub".hashCode()};val veil=View();overlay.add(veil);footer.add(overlay)
 val speech=com.tencent.mm.pluginsdk.ui.SpeechInputLayout();footer.add(speech)
 val notice=com.tencent.mm.ui.tipsbar.ChatTipsBarGroup();root.add(notice)
 val noticeRows=ViewGroup().apply{id="m98".hashCode()};notice.add(noticeRows);val noticeRow=ViewGroup();noticeRows.add(noticeRow)
 repeat(10){
  check(runtime.findVisibleDescendant(root,footer.javaClass.name)===footer)
  check(runtime.findDescendant(root,speech.javaClass.name)===speech)
  check(runtime.findDescendant(list,list.javaClass.name)===list)
  check(h.find(root){it===footer}===footer)
  check(h.find(root){it===list}===list)
  check(h.find(root){it===fakeVoice}==null)
  val noticeReads=noticeRows.childReads
  runtime.applyChatNoticeSurfaces(state,root)
  check(noticeRows.childReads-noticeReads==1)
  runtime.applyChatVoiceSurfaces(state,root)
 }
 check(list.childReads==0 && row.childReads==0 && fakeNotice.paints==0 && fakeVoice.paints==0)
 check(voice.paints==10 && veil.paints==10 && notice.paints==10 && noticeRow.paints==10)
 // The per-notice assertion above excludes unrelated voice-branch traversal.
 val nativeAbs=android.widget.AbsListView();nativeAbs.add(ViewGroup());root.add(nativeAbs)
 runtime.applyChatVoiceSurfaces(state,root);check(nativeAbs.childReads==0)
 val nativeScroll=android.widget.ScrollView();nativeScroll.add(ViewGroup());root.add(nativeScroll)
 check(runtime.findVisibleDescendant(nativeScroll,nativeScroll.javaClass.name)===nativeScroll)
 check(runtime.findDescendant(nativeScroll,"missing")==null && nativeScroll.childReads==0)
 println("PASS production background/header structural finders prune inherited native lists before reading 10000 media descendants; actual footer/voice/notice remain reachable, list itself resolves, notice rows handled once")
}
'''.replace('BACKGROUND',background).replace('HEADER',header_helpers)
}
libs=Path('/tmp/pl-kotlin-libs');std=next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
with tempfile.TemporaryDirectory() as td:
 d=Path(td)
 for name,text in files.items():(d/name).write_text(text,encoding='utf-8')
 jar=d/'test.jar'
 subprocess.run(['java','-Xmx256m','-cp',os.pathsep.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(jar),*map(str,d.glob('*.kt'))],check=True,timeout=90)
 subprocess.run(['java','-cp',os.pathsep.join((str(jar),str(std))),'MainKt'],check=True,timeout=20)
whitelist=contract.method(source,'applyWhitelistedSurfaces')
assert 'if (slot == BackgroundBeautySettings.Slot.CHAT && isMajorSurface(view)) continue' in whitelist
print('PASS production chat background whitelist also stops at native list boundary')
