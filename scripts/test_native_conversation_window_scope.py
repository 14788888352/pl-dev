#!/usr/bin/env python3
"""Execute extracted production hooks/window policy plus the complete bounded native probe.

Default execution needs Kotlin/JVM jars (remote verification); --check validates
source/patch integration only and deliberately starts no compiler.
"""
from pathlib import Path
import argparse
import ast
import json
import os
import subprocess
import tempfile

here = Path(__file__).resolve().parent
repo = here.parent
if (here / 'app').is_dir():
    repo = here
source_path = repo / 'app/src/main/java/t/mma/hooks/items/backgroundbeauty/BackgroundBeautyFeature.kt'
probe_path = repo / 'app/src/main/java/t/mma/hooks/items/backgroundbeauty/NativeConversationWindowProbe.kt'
source = source_path.read_text(encoding='utf-8')
probe = probe_path.read_text(encoding='utf-8')


def method(name):
    start = source.index('    private fun ' + name + '(')
    end = source.find('\n    private ', start + 5)
    assert end != -1, name
    return source[start:end].replace('    private fun ', '    fun ', 1)


def validate():
    ast.parse(Path(__file__).read_text(encoding='utf-8'))
    for name in ('applySystemBars', 'restoreSystemBars'):
        body = method(name)
        assert 'if (isConversationActivity(state.activity)) return' in body
        assert body.index('if (isConversationActivity(state.activity)) return') < body.index('val window =')
    for name in ('setImageSurface', 'setTransparentSurface'):
        body = method(name)
        assert 'if (!ownsBackgroundSurface(state, view)) return' in body
        assert body.index('if (!ownsBackgroundSurface(state, view)) return') < body.index('surfaceMutationDepth++')
    hooks = method('installActivityHooks')
    assert hooks.count('isBackgroundActivity(activity)') == 4
    assert hooks.count('conversationWindowProbe.schedule(activity, "visible")') == 2
    native_hooks = source[source.index('    private fun installBackgroundWriteHook'):source.index('    private val dirtyBoundRows')]
    phone = native_hooks[native_hooks.index('val window = param.thisObject'):]
    assert phone.index('if (isConversationActivity(activity)) return') < phone.index('val slot = resolveTarget')
    decor = method('installDecorBackgroundHook')
    assert decor.index('if (isConversationActivity(state.activity)) return') < decor.index('val applied =')
    assert 'conversationWindowProbe.schedule(activity, "return")' in source
    assert 'conversationWindowProbe.schedule(activity, "close")' in source
    assert 'conversationWindowProbe.forget(activity)' in method('forgetActivity')
    assert 'conversationWindowProbe.close()' in source
    assert 'android.R.id.content' in probe and 'postOnAnimation(task)' in probe
    assert 'state.recorded.size + state.pending.size >= 3' in probe
    assert 'visited < 68' in probe and 'while (ancestor != null && chainLength++ < 12)' in probe
    assert 'activity.findViewById<' not in probe
    probe_state = source[source.index('    private val conversationWindowProbe'):source.index('    private fun isBackgroundActivity')]
    assert 'chatBackgroundHost(' not in probe_state
    assert source.count('states[activity]?.let { ownsBackgroundSurface(it, view) } != true') == 2
    assert 'capped || queue.isNotEmpty()' in probe
    assert 'name.contains("RecyclerView")' in probe and 'android.widget.AbsListView' in probe
    assert 'getIdentifier(' not in probe
    # Probe reads geometry only, never title/content identifiers or any layout setter.
    for forbidden in ('setPadding(', 'setSystemUiVisibility(', 'requestLayout(', '.text', 'wxid', 'talker'):
        assert forbidden not in probe, forbidden
    if (here / 'patch.json').is_file():
        patches = json.loads((here / 'patch.json').read_text(encoding='utf-8'))
        assert len(patches) == 19
        reverse = source
        for change in reversed(patches):
            assert reverse.count(change['new_string']) == 1
            reverse = reverse.replace(change['new_string'], change['old_string'], 1)
        assert 'NativeConversationWindowProbe(' not in reverse
        for change in patches:
            assert reverse.count(change['old_string']) == 1
            reverse = reverse.replace(change['old_string'], change['new_string'], 1)
        assert reverse == source
    print('PASS static: 19 exact ownership hunks round-trip, native window/ancestor exclusions, bounded read-only probe, lifecycle cleanup')


FILES = {
'Rect.kt': '''package android.graphics
class Rect(var left:Int=0,var top:Int=0,var right:Int=0,var bottom:Int=0)
object Color { const val TRANSPARENT=0 }
''',
'Drawable.kt': '''package android.graphics.drawable
open class Drawable {open fun getPadding(out:android.graphics.Rect):Boolean {out.top=129;return true}}
''',
'Bundle.kt': '''package android.os
class Bundle
object Build {var VERSION_SDK=34;object VERSION{var SDK_INT:Int get()=VERSION_SDK;set(value){VERSION_SDK=value}}}
''',
'View.kt': '''package android.view
import android.graphics.drawable.Drawable
open class View {
 var parent:View?=null;var id=0;var left=0;var top=0;var right=100;var bottom=100;var lookupReads=0
 var measuredWidth=100;var measuredHeight=100;var minimumWidth=0;var minimumHeight=0
 var paddingLeft=0;var paddingTop=129;var paddingRight=0;var paddingBottom=0
 var translationX=0f;var translationY=0f;var fitsSystemWindows=true;var visibility=0;var isShown=true;var isAttachedToWindow=true
 var layoutParams:ViewGroup.LayoutParams?=ViewGroup.MarginLayoutParams()
 var background:Drawable?=null;var rootWindowInsets:WindowInsets?=WindowInsets(129,false)
 var systemWrites=0;var systemUiVisibility=8;set(value){field=value;systemWrites++}
 val frames=mutableListOf<Runnable>();var locationReads=0
 fun postOnAnimation(task:Runnable){frames.add(task)}
 fun removeCallbacks(task:Runnable){frames.remove(task)}
 fun drain(){val batch=frames.toList();frames.clear();batch.forEach{it.run()}}
 fun getLocationOnScreen(out:IntArray){locationReads++;out[0]=left;out[1]=top;var p=parent;while(p!=null){out[0]+=p.left;out[1]+=p.top;p=p.parent}}
 open fun <T:View> findViewById(target:Int):T? {lookupReads++; @Suppress("UNCHECKED_CAST") return if(id==target)this as T else null }
 companion object {const val SYSTEM_UI_FLAG_LAYOUT_STABLE=256;const val SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN=1024;const val SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION=512}
}
open class ViewGroup:View(){
 open class LayoutParams
 open class MarginLayoutParams:LayoutParams(){var leftMargin=0;var topMargin=0;var rightMargin=0;var bottomMargin=0}
 private val children=mutableListOf<View>();var childReads=0
 val childCount get()=children.size
 fun getChildAt(i:Int):View {childReads++;return children[i]}
 fun add(child:View){children.add(child);child.parent=this}
 override fun <T:View> findViewById(target:Int):T? {super.findViewById<T>(target)?.let{return it};for(c in children)c.findViewById<T>(target)?.let{return it};return null}
}
class WindowInsets(val top:Int,val isConsumed:Boolean){val systemWindowInsetTop get()=top;fun getInsets(type:Int)=Insets(top);object Type{fun statusBars()=1}}
class Insets(val top:Int)
class Window {
 val decorView=ViewGroup();class Attributes {var flags=0};val attributes=Attributes()
 var colorWrites=0
 var statusBarColor=0xff123456.toInt();set(value){field=value;colorWrites++}
 var navigationBarColor=0xff345678.toInt();set(value){field=value;colorWrites++}
 var navigationBarDividerColor=0xff987654.toInt();set(value){field=value;colorWrites++}
 var isNavigationBarContrastEnforced=true;set(value){field=value;colorWrites++}
}
''',
'Activity.kt': '''package android.app
open class Activity {
 val window=android.view.Window();var isFinishing=false;var isDestroyed=false
 open fun onCreate(bundle:android.os.Bundle){}
 open fun onResume(){}
 open fun onWindowFocusChanged(focus:Boolean){}
 open fun onDestroy(){}
 fun <T:android.view.View> findViewById(id:Int):T?=window.decorView.findViewById(id)
}
''',
'R.kt': 'package android\nobject R {object id {const val content=100}}',
'Lists.kt': 'package android.widget\nopen class AbsListView:android.view.ViewGroup()',
'NativeActivity.kt': '''package com.tencent.mm.ui.conversation
open class BaseConversationUI:android.app.Activity()
class ConvBoxServiceConversationUI:BaseConversationUI()
class SuperConversationUI:BaseConversationUI()
''',
'Launcher.kt': 'package com.tencent.mm.ui\nopen class LauncherUI:android.app.Activity()',
'Chat.kt': 'package com.tencent.mm.ui.chatting\nopen class ChattingUI:android.app.Activity()',
'Tree.kt': '''package androidx.appcompat.widget
class ActionBarOverlayLayout:android.view.ViewGroup(){var mode=false;var writes=0;fun isInOverlayMode()=mode;fun setOverlayMode(v:Boolean){mode=v;writes++}}
class ActionBarContainer:android.view.ViewGroup()
class Toolbar:android.view.ViewGroup()
''',
'Fit.kt': 'package com.tencent.mm.ui\nclass HomeUI {class FitSystemWindowLayoutView:android.view.ViewGroup()}',
'ChatTree.kt': 'package com.tencent.mm.ui.tools\nclass TestTimeForChatting:android.view.ViewGroup()',
'Recycler.kt': 'package fixture\nclass RecyclerView:android.view.ViewGroup()',
'Xposed.kt': '''package de.robv.android.xposed
open class XC_MethodHook {
 class MethodHookParam(val thisObject:Any,val args:Array<Any?> = emptyArray())
 class Unhook
 open fun beforeHookedMethod(param:MethodHookParam){}
 open fun afterHookedMethod(param:MethodHookParam){}
}
''',
'Kava.kt': '''package t.mma.utils
import java.lang.reflect.Method
object KavaReflector {
 fun loadClass(name:String,loader:ClassLoader):Class<*>?=runCatching{Class.forName(name,false,loader)}.getOrNull()
 fun findMethodRecursive(type:Class<*>?,name:String,vararg types:Class<*>):Method? {
  var c=type;while(c!=null){try{return c.getDeclaredMethod(name,*types).apply{isAccessible=true}}catch(_:NoSuchMethodException){c=c.superclass}};return null
 }
 fun invoke(method:Method,owner:Any?,vararg args:Any?)=method.invoke(owner,*args)
}
object HLog {val lines=mutableListOf<String>();fun i(s:String){lines.add(s)};fun e(s:String,error:Throwable){throw AssertionError(s,error)}}
''',
'Hook.kt': '''package t.mma.hooks.core
import java.lang.reflect.Member
import de.robv.android.xposed.XC_MethodHook
object HookRegistry {
 val callbacks=linkedMapOf<Member,XC_MethodHook>()
 fun get()=this
 fun hook(member:Member,callback:XC_MethodHook):XC_MethodHook.Unhook {callbacks[member]=callback;return XC_MethodHook.Unhook()}
 fun unhook(handle:XC_MethodHook.Unhook){}
}
class FeatureResourceScope {fun register(block:()->Unit){}}
'''
}


def harness():
    methods = '\n'.join(method(name) for name in (
        'isBackgroundActivity', 'installActivityHooks', 'hookOnce', 'isConversationActivity',
        'hasClassName', 'isDescendantOf', 'ownsBackgroundSurface', 'applySystemBars', 'restoreSystemBars'))
    return '''package t.mma.hooks.items.backgroundbeauty
import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.graphics.Color
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.core.FeatureResourceScope
import t.mma.utils.KavaReflector
import t.mma.utils.HLog
import java.lang.reflect.Member
object BackgroundBeautySettings {enum class Slot{CHAT,WECHAT,CONTACTS}}
class Context {fun hostClassLoader()=javaClass.classLoader}
class HostState(val activity:Activity) {
 var systemBarsApplied=false
 val originalSystemUiVisibility=activity.window.decorView.systemUiVisibility
 val originalStatusBarColor=activity.window.statusBarColor
 val originalNavigationBarColor=activity.window.navigationBarColor
 val originalNavigationBarDividerColor:Int?=activity.window.navigationBarDividerColor
 val originalNavigationBarContrast:Boolean?=activity.window.isNavigationBarContrastEnforced
}
internal class Runtime {
 val context=Context();var destroyed=false;var backgroundRenderingEnabled=true
 val hookedMembers=mutableSetOf<java.lang.reflect.Member>();val hookResources=FeatureResourceScope()
 val CHAT_ACTIVITY="com.tencent.mm.ui.chatting.ChattingUI"
 val LAUNCHER_ACTIVITY="com.tencent.mm.ui.LauncherUI"
 val BASE_CONVERSATION_ACTIVITY="com.tencent.mm.ui.conversation.BaseConversationUI"
 val CHAT_CONTAINER="com.tencent.mm.ui.tools.TestTimeForChatting"
 val MAX_INITIAL_REFRESHES=2;val TAG="test"
 val IMMERSIVE_FLAGS=View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
 val conversationWindowProbe=NativeConversationWindowProbe(::isConversationActivity){"fixture"}
 var refreshes=0;var forgets=0;var masks=0;var surfaceMutationDepth=0
 val chats=mutableMapOf<Activity,View>()
 fun scheduleRefresh(activity:Activity,retries:Int=0){refreshes++}
 fun forgetActivity(activity:Activity){forgets++}
 fun chatBackgroundHost(activity:Activity)=chats[activity]
 fun readNativeField(owner:Any?,name:String)=(owner as? Activity)?.let{chats[it]}
 fun applyWechatStatusMasks(activity:Activity,phase:String){masks++}
METHODS
}
fun main(){
 val runtime=Runtime();check(runtime.installActivityHooks())
 // All three classes inherit the same four Activity members: actual production
 // hookOnce dedup must still preserve every intended receiver family.
 check(HookRegistry.callbacks.size==4)
 val native=com.tencent.mm.ui.conversation.ConvBoxServiceConversationUI()
 val other=Activity();val launcher=com.tencent.mm.ui.LauncherUI();val chat=com.tencent.mm.ui.chatting.ChattingUI()
 for((member,callback) in HookRegistry.callbacks){
  val args=when(member.name){"onCreate"->arrayOf<Any?>(Bundle());"onWindowFocusChanged"->arrayOf<Any?>(true);else->emptyArray()}
  val before=runtime.refreshes to runtime.forgets
  callback.beforeHookedMethod(XC_MethodHook.MethodHookParam(other,args));callback.afterHookedMethod(XC_MethodHook.MethodHookParam(other,args))
  check((runtime.refreshes to runtime.forgets)==before){"wrong inherited receiver: ${member.name}"}
  for(target in listOf(native,launcher,chat)){
   val old=runtime.refreshes to runtime.forgets
   callback.beforeHookedMethod(XC_MethodHook.MethodHookParam(target,args));callback.afterHookedMethod(XC_MethodHook.MethodHookParam(target,args))
   if(member.name=="onDestroy")check(runtime.forgets==old.second+1) else check(runtime.refreshes==old.first+1)
  }
 }
 check(native.window.decorView.frames.size==1) // resume/focus coalesced
 native.window.decorView.drain()
 check(HLog.lines.count{it.contains("phase=visible")}==1)
 for(target in listOf(native,com.tencent.mm.ui.conversation.SuperConversationUI())){
  val state=HostState(target);val window=target.window
  val colors=listOf(window.statusBarColor,window.navigationBarColor,window.navigationBarDividerColor)
  repeat(1000){runtime.applySystemBars(state);runtime.restoreSystemBars(state)}
  check(!state.systemBarsApplied && window.colorWrites==0 && window.decorView.systemWrites==0)
  check(colors==listOf(window.statusBarColor,window.navigationBarColor,window.navigationBarDividerColor))
  // Even an injected stale applied marker must never replay historic window policy.
  state.systemBarsApplied=true;runtime.restoreSystemBars(state)
  check(!state.systemBarsApplied && window.colorWrites==0 && window.decorView.systemWrites==0)
 }
 val homeState=HostState(launcher);runtime.applySystemBars(homeState)
 check(homeState.systemBarsApplied && launcher.window.statusBarColor==0)
 check(launcher.window.decorView.systemUiVisibility and runtime.IMMERSIVE_FLAGS==runtime.IMMERSIVE_FLAGS)
 runtime.restoreSystemBars(homeState)
 check(!homeState.systemBarsApplied && launcher.window.statusBarColor==homeState.originalStatusBarColor)
 val decor=native.window.decorView;val wrapper=com.tencent.mm.ui.HomeUI.FitSystemWindowLayoutView()
 val overlay=androidx.appcompat.widget.ActionBarOverlayLayout();val title=androidx.appcompat.widget.ActionBarContainer()
 val content=ViewGroup();content.id=android.R.id.content
 val chatting=com.tencent.mm.ui.tools.TestTimeForChatting();val innerTitle=androidx.appcompat.widget.ActionBarContainer()
 decor.add(wrapper);wrapper.add(overlay);overlay.add(title);overlay.add(content);content.add(chatting);chatting.add(innerTitle)
 val state=HostState(native)
 for(v in listOf(decor,wrapper,overlay,title,content,chatting))check(!runtime.ownsBackgroundSurface(state,v))
 runtime.chats[native]=chatting
 check(runtime.ownsBackgroundSurface(state,chatting) && runtime.ownsBackgroundSurface(state,innerTitle))
 chatting.isShown=false // Real exit animation retains only this subtree until native cleanup.
 check(runtime.ownsBackgroundSurface(state,innerTitle))
 chatting.isAttachedToWindow=false;check(!runtime.ownsBackgroundSurface(state,innerTitle))
 chatting.isAttachedToWindow=true;chatting.isShown=true
 for(v in listOf(decor,wrapper,overlay,title,content))check(!runtime.ownsBackgroundSurface(state,v))
 runtime.chats.remove(native);check(!runtime.ownsBackgroundSurface(state,chatting))
 check(runtime.ownsBackgroundSurface(homeState,launcher.window.decorView))
 println("PASS production methods: inherited shared-member callbacks reject unrelated Activity; all three host families preserved; native system bars untouched; only actual embedded chat surfaces owned; launcher behavior retained")

 HLog.lines.clear()
 val native2=com.tencent.mm.ui.conversation.ConvBoxServiceConversationUI()
 val root=native2.window.decorView
 val list=android.widget.AbsListView();root.add(list);repeat(10000){list.add(View())}
 val container=ViewGroup();container.id=android.R.id.content;root.add(container)
 repeat(300){root.add(ViewGroup().apply{repeat(10){add(View())}})}
 root.background=android.graphics.drawable.Drawable()
 val pendingBefore=root.frames.size
 val probe=NativeConversationWindowProbe(runtime::isConversationActivity){"managed=0,outsideChat=0,bars=false"}
 probe.schedule(other,"visible");check(other.window.decorView.frames.isEmpty())
 repeat(1000){probe.schedule(native2,"visible")}
 probe.schedule(native2,"close");probe.schedule(native2,"return")
 check(root.frames.size==pendingBefore+1)
 root.drain()
 val phase=HLog.lines.filter{it.contains(" phase=")};check(phase.size==1)
 check(phase.single().contains("visible+close+return"))
 val budget=HLog.lines.last().substringAfter("scanned=").substringBefore(' ').toInt()
 check(budget<=80 && list.childReads==0 && list.lookupReads==0 && root.lookupReads==0)
 check(HLog.lines.last().contains("contentFound=true"))
 check(HLog.lines.last().contains("capped=true"))
 check(HLog.lines.any{it.contains("drawablePadding=true:0,129,0,0")})
 repeat(1000){probe.schedule(native2,"visible");probe.schedule(native2,"close");probe.schedule(native2,"return")};check(root.frames.isEmpty())
 val dying=com.tencent.mm.ui.conversation.SuperConversationUI();probe.schedule(dying,"visible");check(dying.window.decorView.frames.size==1)
 probe.forget(dying);check(dying.window.decorView.frames.isEmpty())
 probe.schedule(dying,"visible");probe.close();check(dying.window.decorView.frames.isEmpty())
 probe.schedule(native2,"visible");check(root.frames.isEmpty())
 // Actual probe must remain read-only, including overlay policy, window and top padding.
 check(root.paddingTop==129 && root.systemWrites==0 && native2.window.colorWrites==0)
 println("PASS complete production probe: resume/focus coalescing; per-reason once and total-three cap; <=80 nodes including parent chain; 10000 list rows untouched; drawable padding reported; destroy/close cancel callbacks; no layout/window writes")
}
'''.replace('METHODS', methods)


def run():
    lib = Path(os.environ.get('KOTLIN_LIB_DIR', '/tmp/pl-kotlin-libs'))
    std = next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
    with tempfile.TemporaryDirectory(prefix='native-conversation-scope-') as td:
        temp = Path(td)
        for name, text in FILES.items():
            (temp / name).write_text(text, encoding='utf-8')
        (temp / 'Main.kt').write_text(harness(), encoding='utf-8')
        jar = temp / 'tests.jar'
        subprocess.run(['java', '-Xmx256m', '-cp', os.pathsep.join(map(str, lib.glob('*.jar'))),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                        '-classpath', str(std), '-d', str(jar), *map(str, temp.glob('*.kt')), str(probe_path)],
                       check=True, timeout=90)
        subprocess.run(['java', '-cp', os.pathsep.join((str(jar), str(std))),
                        't.mma.hooks.items.backgroundbeauty.MainKt'], check=True, timeout=20)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    validate()
    if not args.check:
        run()
