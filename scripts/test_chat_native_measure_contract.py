#!/usr/bin/env python3
"""Run retained production chrome code against adversarial native onMeasure fixtures.

This is a JVM Android-view substitute, not a device/Android rendering test.
The fixed 5.6.4 source is read with git show only for a separate negative control.
No network, repository mutation, Gradle or APK build is performed by this script.
"""
from pathlib import Path
import hashlib
import os
import re
import subprocess
import sys
import tempfile

BASE = 'f50de80168cf4e20c0e32b7697786c08496d9a68'
PRODUCTION = 'app/src/main/java/t/mma/hooks/items/backgroundbeauty/'
BASELINE_BLOBS = {
    'ChatInputMessageUnderlay.kt': '5b4c2643585e3d4401d87bb8c16df822f522d015',
    'ImageMeasureGuard.kt': 'd4476856ee27935986be7dde4ea920f9249593fc',
}
RETIRED = (
    'ChatInputMessageUnderlay.kt', 'ImageMeasureGuard.kt',
)


def method(source, name):
    """Keep the complete original method, including lambdas/comments/strings."""
    start = source.index('    private fun ' + name + '(')
    brace = source.index('{', start)
    depth, index, state = 1, brace + 1, 'code'
    while depth:
        if index >= len(source):
            raise AssertionError(f'unterminated production method {name}')
        char, pair = source[index], source[index:index + 2]
        if state == 'line':
            if char == '\n':
                state = 'code'
        elif state == 'block':
            if pair == '*/':
                state = 'code'
                index += 1
        elif state == 'string':
            if char == '\\':
                index += 1
            elif char == '"':
                state = 'code'
        elif pair == '//':
            state = 'line'
            index += 1
        elif pair == '/*':
            state = 'block'
            index += 1
        elif char == '"':
            state = 'string'
        elif char == '{':
            depth += 1
        elif char == '}':
            depth -= 1
        index += 1
    return source[start:index]


def assert_contract(source, repo=None):
    # Both historical production paths must be removed, not merely gated or no-op.
    for retired in ('ChatInputMessageUnderlay', 'ImageMeasureGuard', 'inputUnderlay', 'onContentMeasured'):
        assert retired not in source, f'retired runtime reference: {retired}'
    lifecycle = method(source, 'installChatChromeLifecycle')
    refresh = method(source, 'applyChatChromeRoot')
    footer = method(source, 'applyChatFooterTransparency')
    for body in (lifecycle, refresh, footer):
        assert not re.search(r'\.(?:measure|layout|scrollBy|setSelection|smoothScrollToPosition)\s*\(', body)
        assert 'com.tencent.mm.pluginsdk.ui.chat.ChattingScrollLayout' not in body
        assert 'com.tencent.mm.pluginsdk.ui.chat.ChattingContent' not in body
        assert 'dispatchTouchEvent' not in body
    assert 'applyChatFooterTransparency(state, layout ?: root)' in refresh
    assert 'applyChatFooterTransparency(state, view)' in lifecycle
    assert 'onLayout' in lifecycle and 'onAttachedToWindow' in lifecycle
    # Construction and both teardown paths have no hidden restore-time remeasure.
    assert 'inputUnderlay' not in method(source, 'restoreSlot')
    assert 'inputUnderlay' not in method(source, 'restoreState')
    if repo is not None:
        for filename in RETIRED:
            assert not (repo / PRODUCTION / filename).exists(), f'dead source retained: {filename}'
        workflow = (repo / '.github/workflows/android-verify.yml').read_text(encoding='utf-8')
        assert 'scripts/test_chat_native_measure_contract.py' in workflow
        for filename in ('test_chat_input_underlay.py', 'test_chat_input_image_measure_guard.py', 'check_chat_input_sdk.py'):
            assert not (repo / 'scripts' / filename).exists(), f'dead test retained: {filename}'
            assert filename not in workflow
    return lifecycle, refresh, footer


def baseline(repo, filename):
    result = subprocess.run(['git', 'show', f'{BASE}:{PRODUCTION}{filename}'], cwd=repo,
                            check=True, capture_output=True)
    data = result.stdout
    git_sha = hashlib.sha1(b'blob ' + str(len(data)).encode() + b'\0' + data).hexdigest()
    assert git_sha == BASELINE_BLOBS[filename], f'negative control baseline changed: {filename}'
    # Only rename the old production symbols to isolate them from current production.
    return data.decode('utf-8').replace('ChatInputMessageUnderlay', 'LegacyUnderlay').replace(
        'ImageMeasureGuard', 'LegacyMediaGuard')


FILES = {
'Rect.kt': r'''package android.graphics
class Canvas
class Paint { var alpha=255 }
data class Rect(var left:Int=0,var top:Int=0,var right:Int=0,var bottom:Int=0) {
 fun set(l:Int,t:Int,r:Int,b:Int){left=l;top=t;right=r;bottom=b}
 fun width()=right-left;fun height()=bottom-top
}
''',
'Drawable.kt': r'''package android.graphics.drawable
open class Drawable
''',
'View.kt': r'''package android.view
import t.mma.hooks.items.backgroundbeauty.Probe
import t.mma.hooks.items.backgroundbeauty.HookBus
import android.graphics.Rect
interface ViewParent
open class Context { val packageName="com.tencent.mm" }
class Resources { fun getIdentifier(name:String,type:String,pkg:String)=name.hashCode() }
open class View {
 var parent:ViewParent?=null;var id=0;var visibility=VISIBLE;var tag:Any?=null
 var left=0;var top=0;var width=0;var height=0;val bottom get()=top+height
 var measuredWidth=0;var measuredHeight=0;var measureCalls=0;var layoutCalls=0
 var isLayoutRequested=false;var isAttachedToWindow=true;var isShown=true
 var alpha=1f;var elevation=0f;var z=0f;var background:Any?=null
 var layoutParams:ViewGroup.LayoutParams?=ViewGroup.LayoutParams()
 var paddingLeft=0;var paddingTop=0;var paddingRight=0;var paddingBottom=0
 var context:Context=Context();val resources=Resources()
 var messageBranch=false;var transparent=false;var feedback=false
 val clickToken=Any();var touchCalls=0
 fun measure(w:Int,h:Int) {
  if(Probe.inModule)Probe.moduleMeasures++
  measureCalls++
  HookBus.call(this,"onMeasure",arrayOf(w,h)){args -> onMeasure(args[0] as Int,args[1] as Int)}
  isLayoutRequested=false
 }
 open fun onMeasure(w:Int,h:Int){measuredWidth=MeasureSpec.getSize(w);measuredHeight=MeasureSpec.getSize(h)}
 fun layout(l:Int,t:Int,r:Int,b:Int) {
  if(Probe.inModule)Probe.moduleLayouts++
  layoutCalls++;val changed=left!=l||top!=t||width!=r-l||height!=b-t
  left=l;top=t;width=r-l;height=b-t
  HookBus.call(this,"onLayout",arrayOf(changed,l,t,r,b)){args ->
   onLayout(args[0] as Boolean,args[1] as Int,args[2] as Int,args[3] as Int,args[4] as Int)
  }
  isLayoutRequested=false
 }
 open fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int){}
 open fun onAttachedToWindow(){}
 open fun dispatchDraw(canvas:android.graphics.Canvas){}
 open fun dispatchTouchEvent(event:MotionEvent):Boolean {
  HookBus.call(this,"dispatchTouchEvent",arrayOf(event)){touchCalls++}
  return true
 }
 open fun canScrollVertically(direction:Int)=false
 open fun scrollBy(x:Int,y:Int){if(Probe.inModule)Probe.moduleScrolls++}
 fun setPadding(l:Int,t:Int,r:Int,b:Int) {
  if(Probe.inModule&&messageBranch)Probe.moduleGeometryWrites++
  paddingLeft=l;paddingTop=t;paddingRight=r;paddingBottom=b
 }
 fun getLocationOnScreen(out:IntArray) {
  out[0]=left;out[1]=top;var p=parent as? View
  while(p!=null){out[0]+=p.left;out[1]+=p.top;p=p.parent as? View}
 }
 fun getGlobalVisibleRect(out:Rect):Boolean {
  val p=IntArray(2);getLocationOnScreen(p);out.set(p[0],p[1],p[0]+width,p[1]+height)
  return isShown&&width>0&&height>0
 }
 open fun <T:View> findViewById(id:Int):T? {
  if(Probe.inModule&&messageBranch)Probe.messageTreeReads++
  @Suppress("UNCHECKED_CAST")return if(this.id==id)this as T else null
 }
 object MeasureSpec {
  const val EXACTLY=0x40000000;const val AT_MOST=Int.MIN_VALUE;const val UNSPECIFIED=0
  fun makeMeasureSpec(size:Int,mode:Int)=(size and 0x3fffffff) or mode
  fun getSize(spec:Int)=spec and 0x3fffffff
  fun getMode(spec:Int)=spec and -0x40000000
 }
 companion object {const val VISIBLE=0;const val GONE=8;const val NO_ID=-1}
}
open class ViewGroup:View(),ViewParent {
 open class LayoutParams(var width:Int=WRAP_CONTENT,var height:Int=WRAP_CONTENT) {
  companion object {const val WRAP_CONTENT=-2;const val MATCH_PARENT=-1}
 }
 var clipToPadding=true;var clipChildren=true;var foreground:Any?=null
 val children=mutableListOf<View>()
 val childCount:Int get(){if(Probe.inModule&&messageBranch)Probe.messageTreeReads++;return children.size}
 fun getChildAt(index:Int):View {
  if(Probe.inModule&&messageBranch)Probe.messageTreeReads++
  return children[index]
 }
 fun add(view:View){children.add(view);view.parent=this;view.context=context}
 override fun <T:View> findViewById(id:Int):T? {
  super.findViewById<T>(id)?.let{return it}
  for(child in children)child.findViewById<T>(id)?.let{return it}
  return null
 }
}
class MotionEvent(val actionMasked:Int) {companion object {const val ACTION_DOWN=0;const val ACTION_UP=1;const val ACTION_MOVE=2;const val ACTION_CANCEL=3}}
''',
'Widget.kt': r'''package android.widget
import android.view.*
import android.graphics.drawable.Drawable
open class LinearLayout:ViewGroup() {class LayoutParams:ViewGroup.LayoutParams(){var bottomMargin=0}}
open class EditText:View(){var text="native editor"}
open class Button:View()
open class AbsListView:ViewGroup()
open class ScrollView:ViewGroup()
open class ImageView:View() {
 var drawable:Drawable?=Drawable()
 fun setImageResource(id:Int){drawable=Drawable()}
}
''',
'Hook.kt': r'''package de.robv.android.xposed
open class XC_MethodHook {
 open fun beforeHookedMethod(param:MethodHookParam){}
 open fun afterHookedMethod(param:MethodHookParam){}
 class MethodHookParam(val thisObject:Any?,val args:Array<Any?>) {
  var result:Any?=null;private val extras=HashMap<String,Any?>()
  fun setObjectExtra(key:String,value:Any?){extras[key]=value}
  fun getObjectExtra(key:String)=extras[key]
 }
 class Unhook
}
''',
'Reflect.kt': r'''package t.mma.utils
import java.lang.reflect.Method
object HLog {fun e(message:String,error:Throwable){throw AssertionError(message,error)}}
object KavaReflector {
 fun loadClass(name:String,loader:ClassLoader):Class<*>?=when(name){
  "com.tencent.mm.pluginsdk.ui.chat.ChattingUILayout"->com.tencent.mm.pluginsdk.ui.chat.ChattingUILayout::class.java
  "com.tencent.mm.pluginsdk.ui.chat.ChatFooter"->com.tencent.mm.pluginsdk.ui.chat.ChatFooter::class.java
  "com.tencent.mm.pluginsdk.ui.chat.ChattingScrollLayout"->com.tencent.mm.pluginsdk.ui.chat.ChattingScrollLayout::class.java
  "com.tencent.mm.pluginsdk.ui.chat.ChattingContent"->com.tencent.mm.pluginsdk.ui.chat.ChattingContent::class.java
  else->null
 }
 fun findMethodRecursive(type:Class<*>?,name:String,vararg types:Class<*>):Method?=
  if(types.isEmpty())type?.methods?.firstOrNull{it.name==name&&it.parameterCount==0}
  else runCatching{type?.getMethod(name,*types)}.getOrNull()
 fun invokeOrThrow(method:Method,owner:Any):Any?=method.invoke(owner)
 fun invoke(method:Method,owner:Any?):Any?=method.invoke(owner)
 fun readField(owner:Any,name:String):Any?=runCatching{owner.javaClass.getField(name).get(owner)}.getOrNull()
}
''',
'Native.kt': r'''package com.tencent.mm.pluginsdk.ui.chat
import android.view.*
import android.graphics.Paint
class ChattingUILayout:ViewGroup(){@JvmField val q=Paint();override fun onLayout(c:Boolean,l:Int,t:Int,r:Int,b:Int){};override fun onAttachedToWindow(){};override fun dispatchDraw(c:android.graphics.Canvas){}}
class ChatFooter:ViewGroup(){override fun onLayout(c:Boolean,l:Int,t:Int,r:Int,b:Int){};override fun onAttachedToWindow(){}}
class ChattingScrollLayout:android.widget.LinearLayout(){
 override fun onMeasure(w:Int,h:Int){super.onMeasure(w,h)}
 override fun onLayout(c:Boolean,l:Int,t:Int,r:Int,b:Int){
  val content=children[0];val footer=children[1]
  content.layout(0,0,width,content.measuredHeight)
  footer.layout(0,content.measuredHeight,width,content.measuredHeight+500)
 }
 override fun dispatchTouchEvent(e:MotionEvent)=super.dispatchTouchEvent(e)
}
class ChattingContent:ViewGroup(){
 override fun onMeasure(w:Int,h:Int){super.onMeasure(w,h);for(child in children)child.measure(w,h)}
 override fun onLayout(c:Boolean,l:Int,t:Int,r:Int,b:Int){for(child in children)child.layout(0,0,width,height)}
}
''',
'Wrapper.kt': r'''package com.tencent.mm.ui.chatting.view
import android.view.*
class MMChattingListView(private val list:ViewGroup):ViewGroup(){
 fun getListView()=list
 override fun onMeasure(w:Int,h:Int){super.onMeasure(w,h);list.measure(w,h)}
 override fun onLayout(c:Boolean,l:Int,t:Int,r:Int,b:Int){list.layout(0,0,width,height)}
}
''',
'Runtime.kt': r'''package t.mma.hooks.items.backgroundbeauty
import android.view.*
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Method
object Probe {
 var inModule=false;var moduleMeasures=0;var moduleLayouts=0;var moduleScrolls=0
 var moduleGeometryWrites=0;var messageTreeReads=0
 fun <T> module(block:()->T):T {val old=inModule;inModule=true;try{return block()}finally{inModule=old}}
 fun reset(){moduleMeasures=0;moduleLayouts=0;moduleScrolls=0;moduleGeometryWrites=0;messageTreeReads=0}
}
object HookBus {
 data class Entry(val method:Method,val hook:XC_MethodHook)
 val entries=mutableListOf<Entry>()
 fun install(method:Method,hook:XC_MethodHook){entries+=Entry(method,hook)}
 fun call(owner:Any,name:String,args:Array<Any?>,native:(Array<Any?>)->Unit){
  val hooks=entries.filter{it.method.name==name&&it.method.declaringClass.isInstance(owner)&&it.method.parameterCount==args.size}
  val param=XC_MethodHook.MethodHookParam(owner,args)
  hooks.forEach{Probe.module{it.hook.beforeHookedMethod(param)}}
  try{native(param.args)}finally{hooks.asReversed().forEach{Probe.module{it.hook.afterHookedMethod(param)}}}
 }
}
class HookRegistry {fun hook(method:Method,hook:XC_MethodHook):XC_MethodHook.Unhook {HookBus.install(method,hook);return XC_MethodHook.Unhook()};companion object{private val one=HookRegistry();fun get()=one}}
class Activity:Context()
class FeatureContext{fun hostClassLoader()=FeatureContext::class.java.classLoader}
object BackgroundBeautySettings{const val KEY_ENABLE="enabled";const val DEFAULT_ENABLE=true;enum class Slot{CHAT}}
class Prefs{var enabled=true;fun getBoolean(key:String,default:Boolean)=enabled}
class HostState(val activity:Activity){var lastLoggedSlot:BackgroundBeautySettings.Slot?=BackgroundBeautySettings.Slot.CHAT;val nativeImages=HashMap<android.widget.ImageView,NativeImageSnapshot>()}
class NativeImageSnapshot(view:android.widget.ImageView){var originalDrawable=view.drawable;var appliedDrawable:android.graphics.drawable.Drawable?=null;var slot:BackgroundBeautySettings.Slot?=null}
''',
'Main.kt': r'''package t.mma.hooks.items.backgroundbeauty
import android.view.*
import android.widget.*
import android.graphics.drawable.Drawable
import com.tencent.mm.pluginsdk.ui.chat.*
import com.tencent.mm.ui.chatting.view.MMChattingListView

// The adverse behavior lives in native media onMeasure, not in a copy of the
// deleted controller or guard: a changed viewport selects a resident thumbnail.
// This intentionally adversarial substitute is not claimed as WeChat's formula.
interface Media {
 var nativeViewportWidth:Int;var nativeViewportHeight:Int
 var nativeMediaWidth:Int;var nativeMediaHeight:Int
}
fun sizeMedia(view:View,media:Media,w:Int,h:Int){
 val nativeSpecs=View.MeasureSpec.getSize(w)==media.nativeViewportWidth&&View.MeasureSpec.getSize(h)==media.nativeViewportHeight
 val desiredW=if(nativeSpecs)media.nativeMediaWidth else 135
 val desiredH=if(nativeSpecs)media.nativeMediaHeight else 300
 view.measuredWidth=view.layoutParams?.width?.takeIf{it>0}?:desiredW
 view.measuredHeight=view.layoutParams?.height?.takeIf{it>0}?:desiredH
}
class NativeImage:ImageView(),Media {
 override var nativeViewportWidth=1164;override var nativeViewportHeight=2000
 override var nativeMediaWidth=326;override var nativeMediaHeight=600
 override fun onMeasure(w:Int,h:Int)=sizeMedia(this,this,w,h)
}
class NativeSurfaceMedia:View(),Media {
 override var nativeViewportWidth=1164;override var nativeViewportHeight=2000
 override var nativeMediaWidth=326;override var nativeMediaHeight=600
 override fun onMeasure(w:Int,h:Int)=sizeMedia(this,this,w,h)
}
class NativeRow(val media:View):ViewGroup(){
 var reservedHeight=600
 init{messageBranch=true;add(media);media.messageBranch=true}
 override fun onMeasure(w:Int,h:Int){media.measure(w,h);measuredWidth=View.MeasureSpec.getSize(w);measuredHeight=reservedHeight}
 override fun onLayout(c:Boolean,l:Int,t:Int,r:Int,b:Int){media.layout(0,0,media.measuredWidth,media.measuredHeight)}
}
class NativeList(val row:NativeRow):ViewGroup(){
 var scrollOffset=0;var nativeScrollCalls=0;var history=false
 init{messageBranch=true;add(row)}
 fun getCount()=30;fun getLastVisiblePosition()=if(history)15 else 29
 override fun canScrollVertically(d:Int)=if(d<0)scrollOffset>0 else history
 override fun scrollBy(x:Int,y:Int){super.scrollBy(x,y);nativeScrollCalls++;scrollOffset+=y}
 override fun onMeasure(w:Int,h:Int){super.onMeasure(w,h);row.measure(w,h)}
 override fun onLayout(c:Boolean,l:Int,t:Int,r:Int,b:Int){row.layout(0,row.top,width,row.top+row.measuredHeight)}
}
class Scene(val surface:Boolean=false,val boundTag:Boolean=false){
 val activity=Activity();val root=ChattingUILayout().apply{context=activity}
 val scroll=ChattingScrollLayout().apply{context=activity}
 val content=ChattingContent().apply{id="bki".hashCode();layoutParams=LinearLayout.LayoutParams().apply{bottomMargin=3};messageBranch=true}
 val footer=ChatFooter().apply{id="k52".hashCode()}
 val strip=ViewGroup().apply{id="ssr".hashCode()}
 val editor=EditText();val icon=ImageView();val panel=ViewGroup()
 val media:View=if(surface)NativeSurfaceMedia()else NativeImage()
 val row=NativeRow(media).apply{tag=if(boundTag)Any()else null}
 val list=NativeList(row).apply{setPadding(1,2,3,7)}
 val wrapper=MMChattingListView(list).apply{id="bm6".hashCode();messageBranch=true}
 var viewport=2000;var windowWidth=1164
 init{
  root.add(scroll);scroll.add(content);scroll.add(footer)
  content.add(wrapper);wrapper.add(list)
  footer.add(strip);strip.add(editor);strip.add(icon);footer.add(panel)
  strip.layout(0,0,1164,171);editor.layout(80,10,980,160);icon.layout(1000,10,1100,160)
  panel.layout(0,171,1164,500)
  measureNative();root.layout(0,0,1164,2197);layoutNative()
 }
 fun measureNative(width:Int=windowWidth,height:Int=viewport,passes:Int=2){
  viewport=height;windowWidth=width
  val native=media as Media
  native.nativeViewportWidth=width;native.nativeViewportHeight=height
  native.nativeMediaWidth=if(width==1164)326 else 240
  native.nativeMediaHeight=if(width==1164)600 else 480
  row.reservedHeight=native.nativeMediaHeight
  repeat(passes){content.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))}
 }
 fun layoutNative(){scroll.layout(0,0,windowWidth,viewport+197)}
 fun checkNative(){
  val native=media as Media
  check(media.width==native.nativeMediaWidth&&media.height==native.nativeMediaHeight)
  check(row.height==native.nativeMediaHeight&&row.height==media.height)
  check(content.measuredHeight==viewport&&content.height==viewport&&footer.top==viewport)
  check((content.layoutParams as LinearLayout.LayoutParams).bottomMargin==3)
  check(list.paddingBottom==7&&list.clipToPadding)
  check(media.layoutParams!!.width==-2&&media.layoutParams!!.height==-2)
 }
}
fun main(){
 // The old, byte-verified controller really invokes native onMeasure again.
 // Row tag null and media not deriving ImageView are separate missed branches.
 for(surface in listOf(false,true)){
  HookBus.entries.clear();val old=Scene(surface,boundTag=surface);old.checkNative()
  val legacy=LegacyUnderlay();val before=old.content.measureCalls
  Probe.module{legacy.apply(old.scroll)}
  check(old.content.measureCalls>before)
  check(old.media.width==135&&old.media.height==300&&old.row.height==600)
  check(old.footer.top==2000)
 }
 println("PASS negative control: original 5.6.4 source remeasures native image/surface and leaves a 600px row around 300px media")
 HookBus.entries.clear();val harness=Harness();harness.install()
 check(HookBus.entries.none{it.method.declaringClass==ChattingContent::class.java||it.method.declaringClass==ChattingScrollLayout::class.java})
 check(HookBus.entries.none{it.method.name=="onMeasure"||it.method.name=="dispatchTouchEvent"})
 for(surface in listOf(false,true)){
  val scene=Scene(surface,boundTag=false);harness.bind(scene.activity)
  val iconDrawable=scene.icon.drawable;val editorParams=scene.editor.layoutParams;val click=scene.editor.clickToken
  Probe.reset();Probe.module{harness.refresh(scene.root)};scene.checkNative()
  check(scene.footer.transparent&&scene.editor.transparent)
  check(scene.icon.drawable===iconDrawable&&scene.editor.layoutParams===editorParams&&scene.editor.clickToken===click)
  check(scene.editor.text=="native editor")
  repeat(4){
   scene.measureNative(passes=3);scene.layoutNative();Probe.module{harness.refresh(scene.root)};scene.checkNative()
  }
  // Keyboard, app panel, multiline and width changes remain native-owned.
  for((width,height) in listOf(1164 to 1100,1164 to 2400,720 to 1700,1164 to 2000)){
   scene.measureNative(width,height,3);scene.layoutNative();scene.checkNative()
   check(scene.footer.top==height)
  }
  scene.panel.height=1200;scene.strip.height=250
  scene.measureNative();scene.layoutNative();scene.checkNative()
  scene.list.history=true;scene.list.scrollOffset=444
  val scrolls=scene.list.nativeScrollCalls
  scene.scroll.dispatchTouchEvent(MotionEvent(MotionEvent.ACTION_DOWN))
  scene.scroll.dispatchTouchEvent(MotionEvent(MotionEvent.ACTION_MOVE))
  scene.measureNative();scene.layoutNative()
  scene.scroll.dispatchTouchEvent(MotionEvent(MotionEvent.ACTION_UP))
  check(scene.scroll.touchCalls==3&&scene.list.scrollOffset==444&&scene.list.nativeScrollCalls==scrolls)
  harness.prefs.enabled=false;scene.measureNative();scene.layoutNative();scene.checkNative()
  harness.prefs.enabled=true;scene.layoutNative();scene.checkNative()
  // Measure-only thumbnail/decoder changes are accepted, never pinned by plugin.
  (scene.media as Media).nativeMediaWidth=280;(scene.media as Media).nativeMediaHeight=520;scene.row.reservedHeight=520
  repeat(3){scene.content.measure(View.MeasureSpec.makeMeasureSpec(scene.windowWidth,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(scene.viewport,View.MeasureSpec.EXACTLY))}
  scene.layoutNative();scene.checkNative()
  check(Probe.moduleMeasures==0&&Probe.moduleLayouts==0&&Probe.moduleScrolls==0&&Probe.moduleGeometryWrites==0)
  // Real native layouts still perform native child layout. There is no plugin
  // content/scroll callback and no plugin access to any message subtree at idle.
  Probe.reset();val measurements=scene.media.measureCalls
  repeat(10000){scene.layoutNative()}
  check(scene.media.measureCalls==measurements)
  check(Probe.moduleMeasures==0&&Probe.moduleLayouts==0&&Probe.moduleScrolls==0&&Probe.moduleGeometryWrites==0)
  check(Probe.messageTreeReads==0)
 }
 println("PASS retained production lifecycle + refresh + footer transparency; no content/scroll/touch hooks installed")
 println("PASS native repeated onMeasure, empty tag, non-ImageView, keyboard/width/panel, native scroll/touch, decoder resize, 10000 idle layouts")
}
''',
}


def harness_source(source):
    lifecycle, refresh, footer = assert_contract(source)
    helpers = '\n'.join(method(source, name) for name in ('findAncestor', 'findVisibleDescendant', 'isMajorSurface'))
    return r'''package t.mma.hooks.items.backgroundbeauty
import android.view.*
import android.widget.*
import android.graphics.*
import de.robv.android.xposed.XC_MethodHook
import t.mma.utils.KavaReflector
import t.mma.utils.HLog
import java.lang.reflect.Method
import java.util.WeakHashMap
class Harness {
 private val context=FeatureContext();val prefs=Prefs();private var destroyed=false
 private val backgroundRenderingEnabled=true
 private val states=HashMap<Activity,HostState>()
 private val appGridItems=WeakHashMap<View,Boolean>()
 // Cross-feature boundary used by the retained closeChatting callback.
 // Its concrete behavior is covered by the folded-window probe regression.
 private class ConversationWindowProbe {fun schedule(activity:Activity,reason:String){}}
 private val conversationWindowProbe=ConversationWindowProbe()
 private fun isConversationActivity(activity:Activity)=false
 private val BASE_CONVERSATION_ACTIVITY="com.tencent.mm.ui.conversation.BaseConversationUI"
 private val TAG="native-measure-fixture"
 fun bind(activity:Activity){states[activity]=HostState(activity)}
 fun install()=installChatChromeLifecycle()
 fun refresh(root:View){val a=findActivity(root)?:return;applyChatChromeRoot(states.getValue(a),root)}
 private fun findWechatVerifiedMethod(type:Class<*>?,name:String,vararg args:Class<*>)=KavaReflector.findMethodRecursive(type,name,*args)
 private fun ownHook(handle:XC_MethodHook.Unhook){}
 private fun hookOnce(method:Method,before:((XC_MethodHook.MethodHookParam)->Unit)?=null,after:((XC_MethodHook.MethodHookParam)->Unit)?=null){
  HookBus.install(method,object:XC_MethodHook(){
   override fun beforeHookedMethod(param:MethodHookParam){before?.invoke(param)}
   override fun afterHookedMethod(param:MethodHookParam){after?.invoke(param)}
  })
 }
 private fun findActivity(view:View)=view.context as? Activity
 private fun hasClassName(view:View,name:String)=view.javaClass.name==name
 private fun hasConfiguredBackground(activity:Activity)=prefs.enabled
 private fun resolveTarget(activity:Activity)=BackgroundBeautySettings.Slot.CHAT
 private fun ensureState(activity:Activity)=states[activity]
 private fun resourceId(name:String)=name.hashCode()
 private fun chatBackgroundHost(activity:Activity):View?=null
 private fun scheduleRefresh(activity:Activity,reason:Int=0){}
 private fun restoreNativeImage(view:ImageView,snapshot:NativeImageSnapshot){}
 private fun applyChatNoticeSurfaces(state:HostState,root:View){}
 private fun applySpeechSurfaces(state:HostState,root:View){}
 private fun applyChatVoiceSurfaces(state:HostState,root:View){}
 private fun applyEmojiPanelSurfaces(root:View){}
 private fun setTransparentSurface(state:HostState,view:View,slot:BackgroundBeautySettings.Slot,clearForeground:Boolean=false,preserveFeedback:Boolean=false){
  view.transparent=true;view.feedback=preserveFeedback
 }
''' + '\n'.join((lifecycle, refresh, footer, helpers)) + '\n}\n'


def main():
    root = Path(__file__).resolve().parents[1]
    source = (root / PRODUCTION / 'BackgroundBeautyFeature.kt').read_text(encoding='utf-8')
    assert_contract(source, root)
    if '--static-only' in sys.argv:
        print('PASS exact source contract: both historical remeasure paths and teardown references removed')
        return
    libs = Path('/tmp/pl-kotlin-libs')
    stdlib = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    files = dict(FILES)
    files['Harness.kt'] = harness_source(source)
    for name in RETIRED:
        files['Legacy' + name] = baseline(root, name)
    with tempfile.TemporaryDirectory() as temp:
        folder = Path(temp)
        for name, text in files.items():
            (folder / name).write_text(text, encoding='utf-8')
        jar = folder / 'test.jar'
        compiler_cp = os.pathsep.join(map(str, libs.glob('*.jar')))
        subprocess.run(['java', '-Xmx256m', '-cp', compiler_cp,
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                        '-classpath', str(stdlib), '-d', str(jar), *map(str, folder.glob('*.kt'))],
                       check=True, timeout=90)
        subprocess.run(['java', '-cp', os.pathsep.join((str(jar), str(stdlib))),
                        't.mma.hooks.items.backgroundbeauty.MainKt'], check=True, timeout=30)


if __name__ == '__main__':
    main()
