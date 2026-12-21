"""Exercise the actual native-input bridge, draft controller, quote routing and send-button registry.

Android views, reflection, IME delivery and host click callbacks are deterministic JVM doubles.
No Gradle, network, APK or device; no messages are sent.
"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
HOOKS = ROOT / 'app/src/main/java/t/mma/hooks'

FIXTURES = {
    'Context.kt': '''package android.content
import android.view.inputmethod.InputMethodManager
class Context {
 val classLoader=javaClass.classLoader
 val ime=InputMethodManager()
 fun getSystemService(type:Class<InputMethodManager>)=ime
 val resources=android.content.res.Resources()
}
''',
    'Resources.kt': '''package android.content.res
class Configuration {val uiMode=0; companion object {const val UI_MODE_NIGHT_MASK=48;const val UI_MODE_NIGHT_YES=32}}
class Resources {
 val displayMetrics=this;val density=1f;val configuration=Configuration()
 fun getResourceEntryName(id:Int)=when(id){10->"bkk";11->"bql";else->error("unknown id")}
}
''',
    'Geometry.kt': '''package android.graphics
class Rect
''',
    'Background.kt': '''package android.graphics.drawable
class GradientDrawable {var cornerRadius=0f;fun setColor(color:Int){}}
''',
    'Time.kt': '''package android.os
object SystemClock {var now=500L;fun uptimeMillis()=now}
''',
    'Ime.kt': '''package android.view.inputmethod
import android.view.View
class InputMethodManager {
 companion object {const val SHOW_IMPLICIT=1}
 val calls=mutableListOf<View>();var accepts=true
 fun showSoftInput(input:View,flags:Int):Boolean {
  check(flags==SHOW_IMPLICIT&&input.onCheckIsTextEditor()&&input.hasFocus()&&input.hasWindowFocus());calls+=input;return accepts
 }
}
''',
    'Editable.kt': '''package android.text
class Editable(var body:String):CharSequence {
 var start=0;var end=0;val span=Any()
 override val length get()=body.length
 override fun get(index:Int)=body[index]
 override fun subSequence(startIndex:Int,endIndex:Int)=body.subSequence(startIndex,endIndex)
 override fun toString()=body
 fun clear(){body="";start=0;end=0}
}
object Selection {
 fun getSelectionStart(v:Editable)=v.start
 fun getSelectionEnd(v:Editable)=v.end
 fun setSelection(v:Editable,s:Int,e:Int){v.start=s;v.end=e}
}
''',
    'View.kt': '''package android.view
import android.content.Context
object Gravity {const val TOP=1;const val LEFT=2;const val CENTER=4}
class ViewTreeObserver {
 fun interface OnGlobalLayoutListener {fun onGlobalLayout()}
 fun interface OnPreDrawListener {fun onPreDraw():Boolean}
 fun interface OnWindowFocusChangeListener {fun onWindowFocusChanged(focused:Boolean)}
 val isAlive=true
 val layout=mutableSetOf<OnGlobalLayoutListener>();val draw=mutableSetOf<OnPreDrawListener>()
 val window=mutableSetOf<OnWindowFocusChangeListener>()
 fun addOnGlobalLayoutListener(v:OnGlobalLayoutListener){layout+=v};fun removeOnGlobalLayoutListener(v:OnGlobalLayoutListener){layout-=v}
 fun addOnPreDrawListener(v:OnPreDrawListener){draw+=v};fun removeOnPreDrawListener(v:OnPreDrawListener){draw-=v}
 fun addOnWindowFocusChangeListener(v:OnWindowFocusChangeListener){window+=v};fun removeOnWindowFocusChangeListener(v:OnWindowFocusChangeListener){window-=v}
}
open class View(val context:Context) {
 companion object {const val NO_ID=-1;const val VISIBLE=0}
 var id=NO_ID;val resources=context.resources;var isEnabled=true;var alpha=1f;var visibility=VISIBLE;var isAttachedToWindow=true
 var tag:Any?=null
 var x=0f;var y=0f;var width=260;var height=60;var isFocusable=true;var elevation=0f;var background:Any?=null
 var parent:ViewGroup?=null;val rootView:View get()=parent?.rootView?:this
 val isShown:Boolean get()=visibility==VISIBLE&&isAttachedToWindow&&parent?.isShown!=false
 var token:Any?=Any();val windowToken get()=rootView.token
 var windowFocus=true;fun hasWindowFocus()=rootView.windowFocus
 var focused:View?=null;fun findFocus()=rootView.focused;fun hasFocus()=findFocus()===this
 open fun onCheckIsTextEditor()=false
 open fun requestFocus():Boolean {if(!isFocusable)return false;rootView.focused=this;return true}
 fun getGlobalVisibleRect(bounds:android.graphics.Rect)=isShown&&height>0
 val viewTreeObserver=ViewTreeObserver();val queue=mutableListOf<()->Unit>()
 fun postOnAnimation(r:()->Unit){queue+=r};fun postDelayed(r:()->Unit,delay:Long){check(delay==80L);queue+=r}
 fun tick(){queue.removeAt(0)()};fun drain(){var limit=8;while(queue.isNotEmpty()){check(limit-->0);tick()}}
 interface OnAttachStateChangeListener {fun onViewAttachedToWindow(v:View);fun onViewDetachedFromWindow(v:View)}
 val listeners=mutableSetOf<OnAttachStateChangeListener>()
 fun addOnAttachStateChangeListener(l:OnAttachStateChangeListener){listeners+=l}
 fun removeOnAttachStateChangeListener(l:OnAttachStateChangeListener){listeners-=l}
 fun detach(){isAttachedToWindow=false;listeners.toList().forEach{it.onViewDetachedFromWindow(this)}}
 fun getLocationInWindow(c:IntArray){c[0]=x.toInt();c[1]=y.toInt()}
 private var click:(()->Unit)?=null;fun setOnClickListener(f:()->Unit){click=f};fun fire(){click!!()}
}
open class ViewGroup(c:Context):View(c) {
 val children=mutableListOf<View>();val childCount get()=children.size;fun getChildAt(i:Int)=children[i]
 fun addView(v:View,p:Any?=null){check(v.parent==null);v.parent=this;children+=v}
 fun removeView(v:View?){if(v!=null){v.parent=null;children.remove(v)}}
}
''',
    'Widgets.kt': '''package android.widget
import android.view.*
import android.content.Context
open class FrameLayout(c:Context):ViewGroup(c){class LayoutParams(w:Int,h:Int,g:Int)}
class LinearLayout(c:Context):ViewGroup(c)
class Button(c:Context):View(c)
class ImageButton(c:Context):View(c)
class TextView(c:Context):View(c){
 var text="";var textSize=0f;var gravity=0
 fun setTextColor(color:Int){};fun setPadding(a:Int,b:Int,c:Int,d:Int){}
}
class Toast {fun show(){};companion object {const val LENGTH_SHORT=0;fun makeText(c:Context,t:String,d:Int)=Toast()}}
''',
    'Partial78.kt': 'package p95\nclass i\n',
    'Partial80.kt': 'package ga5\nclass i\n',
    'Host.kt': '''package com.tencent.mm.pluginsdk.ui.chat
import android.content.Context
import android.widget.*
import android.view.*
import android.text.Editable
class Editor(c:Context):View(c) {
 var data=Editable("A😀B正文")
 override fun onCheckIsTextEditor()=true
 fun getText()=data
 override fun requestFocus():Boolean {data.start=data.length;data.end=data.length;return super.requestFocus()}
}
class Flex(c:Context):FrameLayout(c) {
 val inner=Editor(c);val hidden=Editor(c)
 init {id=10;addView(hidden);addView(inner);x=115f;y=735f}
 fun getText()=inner.data
}
class ChatFooter(c:Context):FrameLayout(c) {
 @JvmField var m=Flex(c);@JvmField var n=Button(c);val popup=Editor(c)
 init {n.id=11;addView(popup);addView(m);addView(n)}
 var kind=1;var panel=0;var panelCalls=0;var modeCalls=0
 var quote:Any?=null;var at:String?=null;var users:List<String>?=null;var failRead=false
 fun getMode()=kind;fun getPanelType()=panel
 fun setMode(i:Int){check(i==1);kind=i;modeCalls++;m.visibility=VISIBLE}
 fun Q(i:Int,show:Boolean,delay:Int){check(i==1&&show&&delay==-1);panel=i;panelCalls++;trace+="keyboard"}
 fun getQuoteMsgInfo():Any? {check(!failRead);return quote}
 fun getAtSomebody()=at;fun getAtSomebodyList()=users
 @JvmField val L=View(c);@JvmField val N=View(c)
 val trace=mutableListOf<String>();var result="ok";var preview="";var thumb:Long?=null
 private data class Tag(val room:String,val id:Long)
 private val active get()=(L.tag?:N.tag) as? Tag
 fun getLastQuoteMsgId()=active?.id?:0L
 fun getLastQuoteMsgTalker()=active?.room?:""
 fun V1(room:String,id:Long,partial:p95.i?){check(partial==null);trace+="lookup78";lookup(L,room,id)}
 fun I1(room:String,id:Long,partial:ga5.i?){check(partial==null);trace+="lookup80";lookup(N,room,id)}
 private fun lookup(view:View,room:String,id:Long){
  view.tag=when(result){"missing"->null;"revoked"->return;"wrongId"->Tag(room,id+1);"other"->Tag("other",id);else->Tag(room,id)}
 }
 fun i2(show:Boolean,clear:Boolean){trace+="fill78";fill(L,show,clear)}
 fun V1(show:Boolean,clear:Boolean){trace+="fill80";fill(N,show,clear)}
 private fun fill(view:View,show:Boolean,clear:Boolean){
  check(show!=clear)
  if(clear){preview="";thumb=null;view.tag=null;return}
  val tag=view.tag as Tag;check(result!="throw");preview="${tag.room}:${tag.id}";thumb=tag.id.takeIf{it==2L}
 }
}
''',
    'Core.kt': '''package t.mma.hooks.core
class FeatureContext
''',
    'Handle.kt': '''package t.mma.ui.miuix
object VoiceForwardMiuixDialog {interface DialogHandle {fun isShowing():Boolean;fun close()}}
''',
    'Apis.kt': '''package t.mma.hooks.api.core
object WeChatApis {
 var version="8.0.80";var code=3220L;fun version()=this;fun versionName()=version;fun versionCode()=code
 var room="group";fun chatPage()=this;fun currentTalker()=room
}
''',
    'Utils.kt': '''package t.mma.utils
import java.lang.reflect.Method
object HLog {var errors=0; fun e(tag:String,x:Throwable){errors++}}
object KavaReflector {
 fun loadClass(name:String,loader:ClassLoader)=loader.loadClass(name)
 fun readField(v:Any,name:String)=runCatching {v.javaClass.getField(name).get(v)}.getOrNull()
 fun invokeMethod(v:Any,name:String)=runCatching {v.javaClass.getMethod(name).invoke(v)}.getOrNull()
 fun findMethodRecursive(clazz:Class<*>,name:String,vararg types:Class<*>)=runCatching {clazz.getMethod(name,*types)}.getOrNull()
 fun invokeOrThrow(m:Method?,v:Any,vararg args:Any?)=requireNotNull(m).invoke(v,*args)
 fun invoke(m:Method?,v:Any,vararg args:Any?)=runCatching{invokeOrThrow(m,v,*args)}.getOrNull()
}
''',
    'Main.kt': '''package test
import android.os.SystemClock
import android.view.*
import android.text.Editable
import android.widget.*
import com.tencent.mm.pluginsdk.ui.chat.*
import t.mma.hooks.api.core.WeChatApis as Api
import t.mma.hooks.api.ui.NativeChatInputFocus as Focus
import t.mma.hooks.items.mentionextension.NativeMentionDraft as Draft
import t.mma.hooks.items.script.ScriptSendButtonHook as Hook
private class Screen {
 val c=android.content.Context();val root=FrameLayout(c);val row=View(c);val footer=ChatFooter(c);val editor=footer.m.inner;val ime=c.ime
 var valid=true;var finished=0;val sent=mutableListOf<String>();var success=false
 init {root.width=640;root.height=920;root.x=15f;root.y=35f;root.addView(row);root.addView(footer)}
 fun capture()=Draft.capture(row,{valid},{finished++})!!
 fun start(submit:(String)->Boolean={sent+=it;success}):Draft {
  val d=capture();d.resume("匿名艾特",2,submit);check(root.childCount==2&&click()&&sent.isEmpty());root.drain();check(d.isShowing());return d
 }
 fun click()=Hook.click(footer.n)
 fun chip()=root.children.last() as LinearLayout
 fun released(){check(finished==1&&root.childCount==2&&footer.listeners.isEmpty()&&footer.n.listeners.isEmpty());
  with(root.viewTreeObserver){check(layout.isEmpty()&&window.isEmpty()&&draw.isEmpty())};check(!click())}
}
private fun scenario(name:String,block:Screen.()->Unit){
 Api.room="group";Api.version="8.0.80";Api.code=3220L;Hook.ready(true)
 try{Screen().block()}catch(e:Throwable){throw AssertionError(name,e)};println("PASS $name")
}
fun main(){
 for(branch in 1..3)scenario("legacy left swipe route $branch: keep original selection, real editor and spans") {
  Api.code=3221;val data=editor.data;val span=data.span;data.start=4;data.end=1;footer.panel=2
  val route=Route(branch);check(route.quote(row));check(ime.calls.single()===editor&&editor.data===data&&data.span===span&&data.start==4&&data.end==1)
  check(footer.panelCalls==0&&footer.modeCalls==0&&root.focused===editor&&footer.trace.isEmpty())
  check(route.legacy==when(branch){1->"info,id,show,component,";2->"info,lookup,show,";else->"info,lookup,id,show,component,"})
 }
 for(build in listOf(78,80))scenario("8.0.$build full native preview before IME, switch image/text and repeat") {
  Api.version="8.0.$build";Api.code=if(build==78)3180L else 3220L
  val data=editor.data;val span=data.span;data.start=4;data.end=1;footer.panel=2
  val route=Route(0);check(route.quote(row));check(footer.trace==listOf("lookup$build","fill$build","keyboard"))
  check(footer.preview=="group:1"&&footer.thumb==null&&ime.calls.single()===editor&&editor.data===data&&data.span===span&&data.start==4&&data.end==1)
  check(route.quote(row,2L)&&footer.preview=="group:2"&&footer.thumb==2L)
  check(route.quote(row,2L)&&footer.thumb==2L);check(route.quote(row)&&footer.preview=="group:1"&&footer.thumb==null)
  check(footer.panelCalls==1&&footer.modeCalls==0&&root.focused===editor&&route.legacy.isEmpty())
 }
 for(failure in listOf("missing","revoked","wrongId","other","throw"))scenario("$failure: no stale preview, IME or visibility fallback") {
  val route=Route(3);check(route.quote(row,2L));ime.calls.clear();footer.trace.clear();footer.panel=2;footer.result=failure
  check(!route.quote(row,if(failure=="revoked")2L else 1L));root.drain()
  check(route.legacy.isEmpty()&&ime.calls.isEmpty()&&footer.panel==2)
  if(failure=="revoked")check(footer.trace==listOf("lookup80")&&footer.preview=="group:2")
  else check(footer.preview.isEmpty()&&footer.thumb==null&&footer.N.tag==null)
  check(route.errors==(if(failure=="throw")1 else 0))
 }
 scenario("rejected, conflicting or cross-window quote never focuses") {
  check(!Route(0).quote(row,0L));Api.room="other";check(!Route(2).quote(row));Api.room="group"
  val other=ChatFooter(c);root.addView(other);check(!Route(1).quote(row));other.visibility=8
  root.windowFocus=false;check(!Route(1).quote(row));root.windowFocus=true;check(Focus.footerFor(row)===footer);check(ime.calls.isEmpty())
 }
 scenario("8.0.78 voice to keyboard with empty body; 8.0.80 popup is never touched") {
  Api.version="8.0.78";Api.code=3180L;footer.kind=2;footer.panel=4;footer.m.visibility=8;editor.data.clear()
  check(Route(1).quote(row));check(footer.modeCalls==1&&footer.panelCalls==1&&editor.hasFocus()&&!footer.popup.hasFocus())
 }
 scenario("unknown build never guesses obfuscated panel method; wrong holder has no focus") {
  Api.code=3221;footer.panel=3;check(Route(2).quote(row));check(footer.panelCalls==0&&ime.calls.size==1)
  footer.m.id=View.NO_ID;check(Route(1).quote(row));check(ime.calls.size==1&&Draft.capture(row,{true},{})==null)
 }
 scenario("bounded retries, no rewinding selection after user edit") {
  ime.accepts=false;check(Route(2).quote(row));editor.data.start=2;editor.data.end=3;root.drain()
  check(ime.calls.size==3&&editor.data.start==2&&editor.data.end==3)
 }
 for(userFocus in listOf(true,false))scenario("delayed editor keeps latest selection; already focused=$userFocus") {
  editor.visibility=8;check(Route(1).quote(row));check(ime.calls.isEmpty());editor.visibility=0
  if(userFocus)editor.requestFocus();editor.data.start=1;editor.data.end=4;root.drain()
  check(ime.calls.single()===editor&&editor.data.start==1&&editor.data.end==4)
 }
 for(race in 0..5)scenario("late IME race $race: page/mode/window/focus/ticket/panel") {
  ime.accepts=false;val route=Route(1);check(route.quote(row))
  when(race){0->Api.room="other";1->route.enabled=false;2->root.token=Any();3->row.requestFocus();4->{ime.accepts=true;route.quote(row)};5->footer.panel=2}
  val n=ime.calls.size;root.drain();check(ime.calls.size==n)
 }
 scenario("selection returns to native input once, keeps live body; floating coordinates and cancel") {
  editor.data.start=1;editor.data.end=4;val d=start();check(editor.hasFocus()&&editor.data.start==1&&editor.data.end==4)
  check((chip().getChildAt(0) as TextView).text.contains("2 人")&&chip().x==100f&&chip().y==634f)
  footer.m.y-=90f;root.viewTreeObserver.draw.single().onPreDraw();check(chip().y==544f)
  editor.data.body="保留草稿";chip().getChildAt(1).fire();d.close();released();check(sent.isEmpty()&&editor.data.body=="保留草稿")
 }
 scenario("native button consumes failure, double-click, retry and Enter-replaced Editable") {
  val d=start();editor.data=Editable("  新稿😀  ");check(click()&&click()&&sent==listOf("  新稿😀  ")&&d.isShowing())
  check(editor.data.body==sent.single());SystemClock.now+=500;success=true;check(click());check(sent.size==2&&editor.data.length==0);released()
 }
 scenario("hidden native button + empty draft: only explicit chip click sends") {
  editor.data.clear();footer.n.visibility=8;success=true;start();check(sent.isEmpty());chip().getChildAt(0).fire();check(sent==listOf(""));released()
 }
 scenario("native quote, explicit at and list metadata are retained; failures never fall through") {
  start();val saved=editor.data.body;footer.quote=Any();check(click());footer.quote=null;footer.at="alice";check(click())
  footer.at=null;footer.users=listOf("bob");check(click());footer.users=null;footer.failRead=true;check(click())
  check(sent.isEmpty()&&editor.data.body==saved);chip().getChildAt(1).fire();released()
 }
 scenario("synchronous re-entry and edits during submission cannot erase a newer body") {
  var n=0;start {n++;check(click());editor.data=Editable("new");true};check(click());check(n==1&&editor.data.body=="new");released()
 }
 scenario("in-place new edits are preserved on success") {
  start {editor.data.body="changed";true};check(click());check(editor.data.body=="changed");released()
 }
 scenario("click on a button in another window remains ordinary") {
  val second=Screen();start();check(!second.click());check(click()&&sent.size==1);chip().getChildAt(1).fire();released()
 }
 for(race in 0..6)scenario("draft release $race: stale/frame/window/footer/button/layout/owner") {
  val d=capture();d.resume("文本隐藏艾特",1){sent+=it;true};if(race==0)valid=false;root.drain()
  when(race){1->root.viewTreeObserver.window.single().onWindowFocusChanged(false);2->footer.detach();3->footer.n.detach();
   4->{valid=false;root.viewTreeObserver.layout.single().onGlobalLayout()};5->{valid=false;check(!click())};6->d.close()}
  check(sent.isEmpty()&&!d.isShowing());released()
 }
 scenario("only one binding, stale unsubscribe harmless; exceptions block ordinary send") {
  Hook.ready(false);check(Draft.capture(row,{true},{})==null);Hook.ready(true);val first=Hook.bindDraft(footer){true}!!
  check(Hook.bindDraft(footer){false}==null);first.unsubscribe();val next=Hook.bindDraft(footer){error("test")}!!
  first.unsubscribe();check(click());next.unsubscribe();check(!click())
 }
}
''',
}


def routing_fixtures():
    source = (HOOKS / 'items/script/ScriptSendButtonHook.kt').read_text(encoding='utf-8')

    def part(first, last):
        pos = source.index(first)
        return source[pos:source.index(last, pos)]

    registry = '''package t.mma.hooks.items.script
import android.view.View
import android.widget.*
import java.util.WeakHashMap
import java.lang.ref.WeakReference
import t.mma.utils.*
object ScriptSendButtonHook {
 private const val CHAT_FOOTER="com.tencent.mm.pluginsdk.ui.chat.ChatFooter"
 private const val TAG="fixture"
 private var clickHookInstalled=false
 fun ready(state:Boolean){clickHookInstalled=state}
 fun installDraftClick(context:t.mma.hooks.core.FeatureContext)=clickHookInstalled
 fun click(view:View)=dispatchDraft(view)
''' + part('    enum class LongPressTarget', '    fun interface LongPressHandler') + part(
        '    class Subscription', '    fun registerHandler(') + part(
        '    private val drafts =', '    fun install(context:') + part(
        '    private fun verifiedFooterForButton(', '    private fun hasLongPressHandler(') + '}\n'
    assert source.index('if (dispatchDraft(param.args.firstOrNull()))') < source.index('if (!regularSendRequested) return') < source.index('dispatchHandlers(text)')
    swipe = (HOOKS / 'items/swipequote/SwipeQuoteFeature.kt').read_text(encoding='utf-8')
    start = swipe.index('    private fun showNativeQuote(')
    route = '''package test
import android.view.View
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.ui.NativeChatInputFocus
import t.mma.hooks.items.swipequote.SwipeQuotePreview
class Route(val branch:Int) {
 var enabled=true;private val resources=this
 var legacy="";var errors=0;private val logger:(String,Throwable?)->Unit={_,_->errors++}
 private fun isClosed()=false;private fun isQuoteEnabled()=enabled
 class QuoteTarget(val talker:String="group",val msgId:Long=1,val nativeMessage:Any=Any())
 fun quote(row:View,id:Long=1L)=showNativeQuote(row,QuoteTarget(msgId=id))
 private fun invokeQuoteInfoMethod(v:View,m:Any):Boolean{legacy+="info,";return branch==1}
 private fun invokeNewQuoteMethod(v:View,t:String,id:Long,m:Any):Boolean{legacy+="lookup,";return branch==2}
 private fun invokeQuoteIdMethod(v:View,id:Long):Boolean{legacy+="id,";return branch==3}
 private fun refreshQuoteUi(v:View){legacy+="show,"}
 private fun refreshLegacyFooterComponent(v:View,id:Long){legacy+="component,"}
''' + swipe[start:swipe.index('\n    }', start) + 6] + '\n}\n'
    return {'ButtonRegistry.kt': registry, 'Quote.kt': route}


def main():
    java = os.environ.get('VOICE_TEST_JAVA') or shutil.which('java')
    lib = Path(os.environ.get('KOTLIN_LIB_DIR', ROOT.parent / '.toolchain/folded-kotlin'))
    std = next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
    report = Path(os.environ.get('HCHAT_TEST_TMP', ROOT / 'build/reports/chat-input-focus'))
    report.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=report) as temp:
        tmp = Path(temp)
        for name, body in {**FIXTURES, **routing_fixtures()}.items():
            (tmp / name).write_text(body, encoding='utf-8')
        jar = tmp / 'test.jar'
        subprocess.run([java, '-Xmx512m', '-cp', str(lib / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
                        '-no-stdlib', '-no-reflect', '-nowarn', '-classpath', str(std), '-d', str(jar),
                        str(HOOKS / 'api/ui/NativeChatInputFocus.kt'),
                        str(HOOKS / 'items/swipequote/SwipeQuotePreview.kt'),
                        str(HOOKS / 'items/mentionextension/NativeMentionDraft.kt'),
                        *map(str, tmp.glob('*.kt'))], check=True, timeout=120)
        subprocess.run([java, '-cp', os.pathsep.join((str(jar), str(std))), 'test.MainKt'], check=True, timeout=30)


if __name__ == '__main__':
    main()
