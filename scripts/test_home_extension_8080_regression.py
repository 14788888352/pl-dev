"""Execute production 8080 header/lifecycle code; optionally inspect real host/release DEX.

No Gradle or APK build. Use --wechat-apk and --release-apk/--mapping for artifact evidence.
"""
from pathlib import Path
import argparse
import gzip
import hashlib
import os
import re
import struct
import subprocess
import tempfile
import zipfile

from test_sidebar_weather_refresh import kotlin_toolchain

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / 'app/src/main/java/t/mma/hooks/items/homeextension'


def jvm_regression():
    runtime = (BASE / 'HomeExtensionRuntime.kt').read_text(encoding='utf-8')
    host = (BASE / 'HomeExtension8080Host.kt').read_text(encoding='utf-8')
    assert 'HomeExtension8080Host.supports(hostInfo.versionName, hostCode)' in runtime
    assert 'if (recover8080) attachVisibleLists(param.thisObject as Activity)' in runtime
    assert 'if (list is ListView) list.removeHeaderView(session.root) else session.nativeHeader?.close()' in runtime
    assert 'private inner class Session(list: View)' in runtime
    assert 'qw5.n0' in host and '"t0"' in host and 'KavaReflector.invokeOrThrow' in host
    assert 'removeHeaderView"' not in host
    production = runtime[runtime.index('    private fun reportStage('):runtime.index('    private val guardedAdapters')]
    session_dispose = runtime[runtime.index('        fun dispose() {'):runtime.index('        private fun clearMedia() {')]
    session_render = runtime[runtime.index('        private fun resizeHeader('):runtime.index('        private fun render() {')]
    assert 'if (closed) return' in runtime[runtime.index('        private fun observeContactVisibility()'):runtime.index('        private fun stopContactVisibility()')]
    files = {
        'Context.kt': 'package android.content\nopen class Context',
        'View.kt': '''package android.view
import android.content.Context
object Ui {val jobs=java.util.ArrayDeque<Runnable>();fun drain(){var n=0;while(jobs.isNotEmpty()){check(n++<100);jobs.removeFirst().run()}}}
open class View(val context:Context=Context()) {var isAttachedToWindow=true;var parent:ViewGroup?=null;var layoutParams:ViewGroup.LayoutParams?=null;var adds=0;fun post(r:Runnable):Boolean {Ui.jobs.addLast(r);return true};open fun onAttachedToWindow(){};open fun onDetachedFromWindow(){}}
open class ViewGroup:View(){open class LayoutParams(var width:Int,var height:Int);val children=mutableListOf<View>();val childCount get()=children.size;fun getChildAt(i:Int)=children[i];fun add(v:View){children+=v;v.parent=this}}
class Window(var decorView:View)
''',
        'Widget.kt': '''package android.widget
import android.view.*
interface ListAdapter
class Adapter:ListAdapter
class AbsListView {class LayoutParams(width:Int,height:Int):ViewGroup.LayoutParams(width,height)}
open class ListView:ViewGroup(){var adapter:ListAdapter?=null;val headers=mutableListOf<View>();fun addHeaderView(v:View,data:Any?,selectable:Boolean){check(!selectable);headers+=v};fun removeHeaderView(v:View)=headers.remove(v)}
''',
        'Activity.kt': '''package android.app
import android.view.*
open class Activity {var isFinishing=false;var isDestroyed=false;var window:Window?=Window(ViewGroup())}
''',
        'Handler.kt': 'package android.os\nclass Handler {fun post(r:Runnable):Boolean {android.view.Ui.jobs.addLast(r);return true}}\nobject SystemClock {fun uptimeMillis()=0L}',
        'Hook.kt': '''package de.robv.android.xposed
open class XC_MethodHook {class Unhook;class MethodHookParam(val thisObject:Any);open fun afterHookedMethod(param:MethodHookParam){}}
''',
        'Core.kt': '''package t.mma.hooks.core
import de.robv.android.xposed.XC_MethodHook
import java.lang.reflect.Method
class FeatureContext {fun hostClassLoader():ClassLoader=javaClass.classLoader}
object HookRegistry {val entries=mutableListOf<Pair<Method,XC_MethodHook>>();fun get()=this;fun hook(m:Method,h:XC_MethodHook):XC_MethodHook.Unhook {entries+=m to h;return XC_MethodHook.Unhook()};fun fire(name:String,owner:Any){entries.filter{it.first.name==name&&it.first.declaringClass.isInstance(owner)}.toList().forEach{it.second.afterHookedMethod(XC_MethodHook.MethodHookParam(owner))}}}
''',
        'Reflect.kt': '''package t.mma.utils
import java.lang.reflect.*
object KavaReflector {fun loadClass(n:String,l:ClassLoader)=Class.forName(n,false,l);fun findDeclaredMethod(c:Class<*>,n:String,vararg p:Class<*>):Method?=runCatching{c.getDeclaredMethod(n,*p)}.getOrNull();fun findMethodRecursive(c:Class<*>,n:String,vararg p:Class<*>):Method? {var v:Class<*>?=c;while(v!=null){findDeclaredMethod(v,n,*p)?.let{return it};v=v.superclass};return null};fun isStatic(m:Method)=Modifier.isStatic(m.modifiers);fun isAbstract(m:Method)=Modifier.isAbstract(m.modifiers);fun invokeOrThrow(m:Method?,o:Any?,vararg p:Any?):Any?=m!!.invoke(o,*p)}
object HLog {var errors=0;var last:Throwable?=null;fun e(s:String,t:Throwable){errors++;last=t};fun e(s:String){}}
''',
        'Apis.kt': '''package t.mma.hooks.api.core
object WeChatApis {var activity:android.app.Activity?=null;fun currentActivity()=Current();class Current {fun currentActivity()=activity}}
''',
        'Framework.kt': 'package androidx.recyclerview.widget\nopen class f2',
        'Native.kt': '''package qw5
import android.view.View
interface c {fun getItemId():Long}
open class w(private val id:Long):c {override fun getItemId()=id}
class Token(id:Long):w(id)
open class n0:androidx.recyclerview.widget.f2() {val headers=linkedMapOf<Long,View>();var adds=0;var removes=0;var fullRefreshes=0;var fail=false;fun Z(root:View,id:Int,incremental:Boolean):w {check(!incremental);if(fail)error("native add failed");adds++;val token=Token(id.toLong()+70000);headers[token.getItemId()]=root;fullRefreshes++;return token};fun t0(id:Long,incremental:Boolean){check(!incremental);removes++;check(headers.remove(id)!=null){"must use returned native ID"};fullRefreshes++}}
''',
        'Recycler.kt': '''package com.tencent.mm.ui.conversation.recycler
import android.view.*
import androidx.recyclerview.widget.f2
class ConversationRecyclerView:ViewGroup(){private var current:f2?=null;fun getAdapter():f2?=current;fun setAdapter(a:f2?){current=a};override fun onAttachedToWindow(){};override fun onDetachedFromWindow(){}}
''',
        'MainUi.kt': 'package com.tencent.mm.ui.conversation\nclass MainUI {fun onResume(){}}\nclass ConversationListView:android.widget.ListView()',
        'Runtime.kt': '''package t.mma.hooks.items.homeextension
import android.app.Activity
import android.os.Handler
import android.view.*
import android.widget.*
import java.util.WeakHashMap
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.*
import t.mma.utils.*
class Session(source:View){val root=View();var nativeHeader:HomeExtension8080Host.Header?=null;var renders=0;var disposed=0;fun safeRender(){renders++};fun dispose(){disposed++}}
class Runtime {val context=FeatureContext();val main=Handler();var destroyed=false;val sessions=WeakHashMap<View,Session>();val hooks=mutableListOf<XC_MethodHook.Unhook>();val reportedStages=mutableSetOf<String>();var host8080:HomeExtension8080Host?=null;var guards=0
fun start(){val host=HomeExtension8080Host(context.hostClassLoader());host8080=host;install8080Hooks(host);attachVisibleLists()}
fun recover(activity:Activity?=null){if(activity==null)attachVisibleLists()else attachVisibleLists(activity)}
fun releaseSafely(f:()->Unit){f()};fun installRecycleGuard(v:ListView){guards++}
''' + production + '\n}\n',
        'SessionLifetime.kt': '''package t.mma.hooks.items.homeextension
import android.os.*
import android.view.*
import android.widget.*
import t.mma.utils.HLog
class SessionLifetime(private val listHeader:Boolean){val root=View();val main=Handler();var closed=false;var destroyed=false;var renderQueued=false;var refreshing=false;var rendered=0;var contactsGeneration=0;var mediaDisposals=0;var observerDisposals=0;val cardCache=mutableMapOf<String,Any>();val activeAvatarTargets=mutableSetOf<Any>();val missingAvatars=mutableSetOf<String>();val avatarTargets=mutableMapOf<String,Any>();var contactsPanel:View?=null;var cache=emptyList<Any>();fun releaseSafely(f:()->Unit){f()};fun stopContactVisibility(){observerDisposals++};fun clearMedia(){mediaDisposals++};fun render(){rendered++};fun size(h:Int)=resizeHeader(h)
''' + session_dispose + session_render + '\n}\n',
        'Test.kt': '''package t.mma.hooks.items.homeextension
import android.app.Activity
import android.view.*
import android.widget.*
import com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView
import com.tencent.mm.ui.conversation.MainUI
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
fun main(){
check(HomeExtension8080Host.supports("8.0.80",3220));for(pair in listOf("8.0.80" to 3221L,"8.0.78" to 3180L,"8.0.79" to 3220L))check(!HomeExtension8080Host.supports(pair.first,pair.second))
val old=SessionLifetime(true);old.size(-2);check(old.root.layoutParams is AbsListView.LayoutParams)
val live=SessionLifetime(false);class NativeParams:ViewGroup.LayoutParams(12,34);val native=NativeParams();live.root.layoutParams=native;live.size(-2);check(live.root.layoutParams===native&&native.width==-1&&native.height==-2);live.size(0);check(live.root.layoutParams===native&&native.height==0)
live.safeRender();live.dispose();live.dispose();Ui.drain();check(live.rendered==0&&live.contactsGeneration==1&&live.mediaDisposals==1&&live.observerDisposals==1);live.safeRender();Ui.drain();check(live.rendered==0)
val runtime=Runtime();WeChatApis.activity=null;runtime.start();Ui.drain();check(runtime.sessions.isEmpty())
val activity=Activity();val decor=activity.window!!.decorView as ViewGroup;val view=ConversationRecyclerView();val adapter=qw5.n0();decor.add(view);WeChatApis.activity=activity
// First observation has no adapter: the real setAdapter hook must recover it later.
runtime.recover();Ui.drain();check(runtime.sessions.isEmpty());view.setAdapter(adapter);HookRegistry.fire("setAdapter",view);HookRegistry.fire("onAttachedToWindow",view);Ui.drain()
check(adapter.adds==1&&adapter.headers.size==1&&runtime.sessions.size==1);val first=runtime.sessions[view]!!
check(adapter.fullRefreshes==1)
repeat(3){HookRegistry.fire("onResume",MainUI());runtime.recover(activity)};Ui.drain();check(adapter.adds==1&&first.renders>=2)
// Changing the native adapter removes only the exact old native ID, then rebinds once.
val second=qw5.n0();view.setAdapter(second);HookRegistry.fire("setAdapter",view);Ui.drain();check(first.disposed==1&&adapter.headers.isEmpty()&&adapter.removes==1&&second.adds==1)
check(adapter.fullRefreshes==2&&second.fullRefreshes==1)
view.setAdapter(null);HookRegistry.fire("setAdapter",view);Ui.drain();check(second.removes==1&&second.headers.isEmpty()&&runtime.sessions.isEmpty());view.setAdapter(second);HookRegistry.fire("setAdapter",view);Ui.drain();check(second.adds==2)
// A transient detach/reattach before the posted cleanup retains the same session.
view.isAttachedToWindow=false;HookRegistry.fire("onDetachedFromWindow",view);view.isAttachedToWindow=true;Ui.drain();check(second.removes==1)
view.isAttachedToWindow=false;HookRegistry.fire("onDetachedFromWindow",view);Ui.drain();check(second.headers.isEmpty()&&second.removes==2&&runtime.sessions.isEmpty())
view.isAttachedToWindow=true;HookRegistry.fire("onAttachedToWindow",view);Ui.drain();check(second.adds==3);val header=runtime.sessions[view]!!.nativeHeader!!;header.close();header.close();check(second.removes==3)
// Late launcher discovery uses the provided Activity and no global current-Activity cache.
val list=com.tencent.mm.ui.conversation.ConversationListView().apply{this.adapter=Adapter()};decor.add(list);WeChatApis.activity=null;runtime.recover(activity);Ui.drain();check(list.headers.size==1&&runtime.guards==1);runtime.recover(activity);Ui.drain();check(list.headers.size==1)
// A native reflection failure logs its original cause once and creates no live session.
val failed=ConversationRecyclerView();failed.setAdapter(qw5.n0().apply{fail=true});decor.add(failed);runtime.recover(activity);Ui.drain();runtime.recover(activity);Ui.drain();check(failed !in runtime.sessions&&HLog.errors==1&&HLog.last is IllegalStateException)
runtime.destroyed=true;val before=second.adds;HookRegistry.fire("setAdapter",view);Ui.drain();check(second.adds==before)
println("PASS exact version gate, late discovery/adapter readiness, native token identity, repeat resume dedup, adapter replacement/null, detach/rebind, old ListView, original failure once, destroyed callback gate, native LayoutParams retained, disposed Session queue blocked")
}
''',
    }
    # Kotlin visibility follows the production internal class boundary.
    files['Runtime.kt'] = files['Runtime.kt'].replace('class Session(', 'internal class Session(').replace('class Runtime {', 'internal class Runtime {')
    files['HomeExtension8080Host.kt'] = host
    libs, java = kotlin_toolchain()
    stdlib = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    temporary = os.environ.get('HCHAT_TEST_TMP')
    if temporary:
        Path(temporary).mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=temporary) as directory:
        target = Path(directory)
        for name, text in files.items():
            (target / name).write_text(text, encoding='utf-8')
        output = target / 'classes'
        output.mkdir()
        subprocess.run([java, '-Xmx384m', '-cp', str(libs / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-nowarn', '-no-stdlib', '-no-reflect', '-classpath', str(stdlib), '-d', str(output),
                        *map(str, target.glob('*.kt'))], check=True, timeout=60)
        subprocess.run([java, '-cp', os.pathsep.join(map(str, (output, stdlib))),
                        't.mma.hooks.items.homeextension.TestKt'], check=True, timeout=15)


def native_regression(path):
    from check_voice_panel_native_apk import Dex
    expected = '024c53bfc192c463d56b66a676d9133f6d5b1cdcd435601d02d4f6632a333152'
    assert hashlib.sha256(path.read_bytes()).hexdigest() == expected, 'Different host APK sample'
    targets = {
        'Lcom/tencent/mm/ui/conversation/recycler/ConversationRecyclerView;->setAdapter(Landroidx/recyclerview/widget/f2;)V',
        'Lcom/tencent/mm/ui/conversation/recycler/ConversationRecyclerView;->onAttachedToWindow()V',
        'Lcom/tencent/mm/ui/conversation/recycler/ConversationRecyclerView;->onDetachedFromWindow()V',
        'Lqw5/n0;->Z(Landroid/view/View;IZ)Lqw5/w;', 'Lqw5/n0;->t0(JZ)V',
        'Lqw5/c;->getItemId()J', 'Lcom/tencent/mm/ui/conversation/MainUI;->onResume()V',
    }
    found = set()
    with zipfile.ZipFile(path) as archive:
        for name in archive.namelist():
            if not re.fullmatch(r'classes\d*\.dex', name):
                continue
            dex = Dex(archive.read(name))
            for descriptor in targets & dex.defined.keys():
                flags, code = dex.defined[descriptor]
                assert not flags & 8, descriptor
                assert code > 0 or descriptor == 'Lqw5/c;->getItemId()J', descriptor
                found.add(descriptor)
            empty = 'Lip5/n0;->removeHeaderView(Landroid/view/View;)V'
            if empty in dex.defined:
                _, code = dex.defined[empty]
                count = dex.words(code + 12, 1)[0]
                assert count == 12, 'Delegate removal changed; re-audit semantics'
                words = struct.unpack_from('<12H', dex.data, code + 16)
                assert [words[i] & 255 for i in (0, 3, 6, 8, 11)] == [0x1b, 0x71, 0x54, 0x6e, 0x0e]
                assert dex.methods[words[9]] == 'Ljava/lang/Object;->getClass()Ljava/lang/Class;'
    assert found == targets, targets - found
    print('PASS real 8.0.80/3220 APK SHA, 7 native method ABIs and no-op delegate removal fingerprint')


def release_regression(apk, mapping):
    from check_voice_panel_native_apk import Dex
    text = gzip.decompress(mapping.read_bytes()).decode('utf-8')
    assert '# compiler: R8' in text
    def mapped(name):
        match = re.search(r'^' + re.escape(name) + r' -> ([^:]+):$', text, re.M)
        assert match, name
        return 'L' + match.group(1).replace('.', '/') + ';'
    runtime = mapped('t.mma.hooks.items.homeextension.HomeExtensionRuntime')
    root = mapped('t.mma.hooks.items.homeextension.HomeExtensionRuntime$Session$root$1')
    callback = mapped('t.mma.hooks.items.homeextension.HomeExtensionRuntime$install$4$1')
    seen = set()
    with zipfile.ZipFile(apk) as archive:
        for name in archive.namelist():
            if not re.fullmatch(r'classes\d*\.dex', name):
                continue
            dex = Dex(archive.read(name))
            for owner in (runtime, root, callback):
                if owner in dex.classes:
                    seen.add(owner)
            if root in dex.classes:
                assert dex.classes[root]['super'] == 'Landroid/widget/LinearLayout;'
                assert root + '->onAttachedToWindow()V' in dex.defined
                assert root + '->onDetachedFromWindow()V' in dex.defined
            if callback in dex.classes:
                assert dex.classes[callback]['super'] == 'Lde/robv/android/xposed/XC_MethodHook;'
                assert callback + '->afterHookedMethod(Lde/robv/android/xposed/XC_MethodHook$MethodHookParam;)V' in dex.defined
    assert seen == {runtime, root, callback}
    print('PASS supplied R8 final APK runtime, Android LinearLayout boundary and Xposed callback descriptors')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--wechat-apk', type=Path)
    parser.add_argument('--release-apk', type=Path)
    parser.add_argument('--mapping', type=Path)
    args = parser.parse_args()
    assert bool(args.release_apk) == bool(args.mapping), 'Supply release APK and mapping together'
    jvm_regression()
    if args.wechat_apk:
        native_regression(args.wechat_apk)
    if args.release_apk:
        release_regression(args.release_apk, args.mapping)
    print('BOUNDARY: production Kotlin/JVM and optional static final APK evidence; no Android phone execution')


if __name__ == '__main__':
    main()
