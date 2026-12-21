"""Execute the production hook registrar with typed Launcher/pager boundary doubles.

The registrar and its callbacks are extracted unchanged, so this checks actual
before/after phase, matching, real result/back routes and CANCEL re-entry gates.
"""
from pathlib import Path
import os
import subprocess
import tempfile

from test_home_side_panel_sdk import ROOT, PANEL, toolchain

STUBS = {
    'Activity.kt': '''package android.app
open class Activity {
 open fun onBackPressed(){}
 open fun moveTaskToBack(nonRoot:Boolean)=true
 open fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?){}
}
''',
    'Intent.kt': '''package android.content
class Intent
''',
    'View.kt': '''package android.view
open class ViewGroup {
 open fun dispatchTouchEvent(event:MotionEvent):Boolean=false
 open fun onInterceptTouchEvent(event:MotionEvent):Boolean=true
 open fun requestDisallowInterceptTouchEvent(value:Boolean){}
}
class MotionEvent(var action:Int) {
 val actionMasked get()=action
 var recycled=false
 fun recycle(){recycled=true}
 companion object {const val ACTION_CANCEL=3;fun obtain(event:MotionEvent)=MotionEvent(event.action)}
}
''',
    'Xposed.kt': '''package de.robv.android.xposed
open class XC_MethodHook {
 class Unhook
 open fun beforeHookedMethod(param:MethodHookParam){}
 open fun afterHookedMethod(param:MethodHookParam){}
 class MethodHookParam(val thisObject:Any,val args:Array<Any?>) {
  var early=false
  var result:Any?=null
   set(value){field=value;early=true}
 }
}
''',
    'Hook.kt': '''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
object HookRegistry {
 val callbacks=linkedMapOf<java.lang.reflect.Method,MutableList<XC_MethodHook>>()
 fun get()=this
 fun hook(method:java.lang.reflect.Method,callback:XC_MethodHook):XC_MethodHook.Unhook {
  callbacks.getOrPut(method){mutableListOf()}.add(callback);return XC_MethodHook.Unhook()
 }
 fun call(owner:Class<*>,name:String,types:Array<Class<*>>,target:Any,args:Array<Any?>,original:()->Any?):XC_MethodHook.MethodHookParam {
  val method=t.mma.utils.KavaReflector.findMethodRecursive(owner,name,*types)!!
  val param=XC_MethodHook.MethodHookParam(target,args)
  callbacks[method].orEmpty().forEach{it.beforeHookedMethod(param)}
  if(!param.early){param.result=original();param.early=false}
  callbacks[method].orEmpty().asReversed().forEach{it.afterHookedMethod(param)}
  return param
 }
}
class FeatureContext {fun hostClassLoader()=javaClass.classLoader}
''',
    'Reflect.kt': '''package t.mma.utils
object KavaReflector {
 fun loadClass(name:String,loader:ClassLoader):Class<*>?=Class.forName(name,false,loader)
 fun findMethodRecursive(owner:Class<*>,name:String,vararg types:Class<*>):java.lang.reflect.Method? {
  var type:Class<*>?=owner
  while(type!=null){try{return type.getDeclaredMethod(name,*types)}catch(_:NoSuchMethodException){};type=type.superclass}
  return null
 }
 fun isAbstract(method:java.lang.reflect.Method)=java.lang.reflect.Modifier.isAbstract(method.modifiers)
}
object HLog {fun e(message:String,error:Throwable){throw error}}
''',
    'Launcher.kt': '''package com.tencent.mm.ui
class LauncherUI:android.app.Activity()
class MainTabUI {
 class TabsAdapter {
  fun onPageSelected(index:Int){}
  fun onPageScrolled(index:Int,offset:Float,pixels:Int){}
 }
}
''',
    'Pager.kt': '''package com.tencent.mm.ui.base
import android.view.MotionEvent
import t.mma.hooks.core.HookRegistry
class CustomViewPager:android.view.ViewGroup() {
 var cancels=0
 override fun dispatchTouchEvent(event:MotionEvent):Boolean {
  val param=HookRegistry.call(javaClass,"dispatchTouchEvent",arrayOf(MotionEvent::class.java),this,arrayOf(event)){
   if(event.action==MotionEvent.ACTION_CANCEL)cancels++
   false
  }
  return param.result==true
 }
 override fun onInterceptTouchEvent(event:MotionEvent)=true
}
''',
}

TEST = '''
class Session(val pager:android.view.ViewGroup,val tabs:Any) {
 var beforeCalls=0;var afterCalls=0;var children=0;var backs=0;var results=0;var refreshes=0;var closes=0
 var consume=false;var claim=false;var defer=false;var handle=true
 fun ownsPager(value:Any?)=value===pager
 fun ownsTabs(value:Any?)=value===tabs
 fun onPagerTouch(event:android.view.MotionEvent):Boolean {beforeCalls++;return consume}
 fun onPagerTouchDispatched(event:android.view.MotionEvent,cancel:()->Unit):Boolean {afterCalls++;if(claim)cancel();return claim}
 fun shouldDeferPagerInterception(event:android.view.MotionEvent)=defer
 fun onPagerChildClaimedGesture(){children++}
 fun handleBack():Boolean {backs++;return handle}
 fun onActivityResult(requestCode:Int,resultCode:Int,data:android.content.Intent?):Boolean {results++;return requestCode==1970}
 fun refresh(){refreshes++}
 fun closePanel(){closes++}
}
fun main(){
 val runtime=Runtime();runtime.install()
 val launcher=com.tencent.mm.ui.LauncherUI();val other=android.app.Activity()
 val pager=com.tencent.mm.ui.base.CustomViewPager();val otherPager=com.tencent.mm.ui.base.CustomViewPager()
 val tabs=com.tencent.mm.ui.MainTabUI.TabsAdapter();val session=Session(pager,tabs);runtime.sessions[launcher]=session
 pager.dispatchTouchEvent(android.view.MotionEvent(2));check(session.beforeCalls==1&&session.afterCalls==1)
 otherPager.dispatchTouchEvent(android.view.MotionEvent(2));check(session.beforeCalls==1&&session.afterCalls==1)
 session.claim=true;check(pager.dispatchTouchEvent(android.view.MotionEvent(2)))
 check(session.beforeCalls==2&&session.afterCalls==2&&pager.cancels==1) // guarded CANCEL never calls back into the panel
 session.claim=false;session.consume=true;check(pager.dispatchTouchEvent(android.view.MotionEvent(1)))
 val registry=t.mma.hooks.core.HookRegistry
 fun call(name:String,types:Array<Class<*>>,target:Any,args:Array<Any?>,original:()->Any?)=
  registry.call(target.javaClass,name,types,target,args,original)
 session.defer=true
 val intercept=call("onInterceptTouchEvent",arrayOf(android.view.MotionEvent::class.java),pager,arrayOf(android.view.MotionEvent(2))){true}
 check(intercept.result==false)
 call("requestDisallowInterceptTouchEvent",arrayOf(java.lang.Boolean.TYPE),pager,arrayOf(true)){null};check(session.children==1)
 val back=call("onBackPressed",emptyArray(),launcher,emptyArray()){error("host back leaked")};check(back.early&&session.backs==1)
 val move=call("moveTaskToBack",arrayOf(java.lang.Boolean.TYPE),launcher,arrayOf(true)){error("host background leaked")};check(move.result==false&&session.backs==2)
 var original=false
 call("moveTaskToBack",arrayOf(java.lang.Boolean.TYPE),other,arrayOf(true)){original=true;true};check(original&&session.backs==2)
 val resultTypes=arrayOf<Class<*>>(Integer.TYPE,Integer.TYPE,android.content.Intent::class.java)
 call("onActivityResult",resultTypes,launcher,arrayOf(1970,-1,android.content.Intent())){error("picker result leaked")}
 original=false;call("onActivityResult",resultTypes,launcher,arrayOf(12,-1,null)){original=true;null};check(original&&session.results==2)
 call("onPageSelected",arrayOf(Integer.TYPE),tabs,arrayOf(0)){null};check(session.refreshes==1)
 call("onPageScrolled",arrayOf(Integer.TYPE,java.lang.Float.TYPE,Integer.TYPE),tabs,arrayOf(0,.3f,300)){null};check(session.closes==1)
 runtime.stop();val before=session.beforeCalls;val backs=session.backs
 pager.dispatchTouchEvent(android.view.MotionEvent(2));call("onBackPressed",emptyArray(),launcher,emptyArray()){null}
 check(session.beforeCalls==before&&session.backs==backs)
 println("PASS production registrar: owned pager before/after phases, exact Session identity, guarded native CANCEL, child-disallow, real back/moveTask/result/tab routes, inactive gate")
}
'''


def main():
    source = (PANEL / 'HomeSidePanelRuntime.kt').read_text(encoding='utf-8')
    registrar = source[source.index('    private fun installPanelHooks('):source.index('    private fun verifyHomeAbi(')]
    hook = source[source.index('    private fun hook('):source.index('    fun onActivityEvent(')]
    runtime = '''import android.app.Activity
import android.content.Intent
import android.view.ViewGroup
import android.view.MotionEvent
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.HookRegistry
import t.mma.utils.KavaReflector
import t.mma.utils.HLog
class Runtime {
 private val context=t.mma.hooks.core.FeatureContext()
 private val active=java.util.concurrent.atomic.AtomicBoolean(true)
 private var dispatchingCancel=false
 val sessions=linkedMapOf<Activity,Session>()
 private val hooks=mutableListOf<XC_MethodHook.Unhook>()
 fun install()=installPanelHooks(com.tencent.mm.ui.LauncherUI::class.java)
 fun stop(){active.set(false)}
 private fun isLauncher(activity:Activity)=activity is com.tencent.mm.ui.LauncherUI
''' + registrar + hook + '}\n' + TEST
    libs, java = toolchain()
    std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    temporary = Path(os.environ.get('HCHAT_TEST_TMP', ROOT / '.toolchain'))
    temporary.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='home-side-panel-hooks-', dir=temporary) as temp:
        work = Path(temp)
        for name, text in {**STUBS, 'Test.kt': runtime}.items():
            (work / name).write_text(text, encoding='utf-8')
        out = work / 'test.jar'
        subprocess.run([
            java, '-Xmx320m', '-cp', str(libs / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
            '-nowarn', '-no-stdlib', '-no-reflect', '-classpath', str(std), '-d', str(out), *map(str, work.glob('*.kt')),
        ], check=True, timeout=90)
        subprocess.run([java, '-cp', os.pathsep.join(map(str, (out, std))), 'TestKt'], check=True, timeout=20)


if __name__ == '__main__':
    main()
