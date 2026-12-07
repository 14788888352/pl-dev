"""Execute the complete production statistics runtime and label-host helper on JVM.
Run from repository root: python3 scripts/test_group_statistics_recovery.py
Compiler jars are provisioned by the remote runner in /tmp/pl-kotlin-libs.
No Gradle, Android device, network, or database is used by this fixture.
"""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
production = root / 'app/src/main/java/t/mma/hooks/items/floatingchat'
if not production.exists():
    production = Path(__file__).resolve().parent / 'new/app/src/main/java/t/mma/hooks/items/floatingchat'
files = {
'Looper.kt': '''package android.os
class Looper {companion object {fun getMainLooper()=Looper()}}
class Handler(l:Looper) {
 companion object {
  val queue=java.util.concurrent.LinkedBlockingQueue<Runnable>()
  fun drain() {var budget=200;while(true){val r=queue.poll()?:return;check(budget-->0){"callback loop"};r.run()}}
 }
 fun post(r:Runnable):Boolean {queue.add(r);return true}
 fun removeCallbacksAndMessages(token:Any?){queue.clear()}
}
''',
'View.kt': '''package android.view
open class View {
 interface OnAttachStateChangeListener {fun onViewAttachedToWindow(v:View);fun onViewDetachedFromWindow(v:View)}
 companion object {const val VISIBLE=0;const val INVISIBLE=4;const val GONE=8}
 val context=android.content.Context();val resources=android.content.res.Resources()
 var height=60;var width=300;var background:Any?=null;var isClickable=false
 var parent:ViewGroup?=null;var visibility=VISIBLE;var alpha=1f;var isAttachedToWindow=true
 fun interface OnClickListener {fun onClick(v:View)}
 fun setOnClickListener(l:OnClickListener?){};fun bringToFront(){}
 var layoutParams:ViewGroup.LayoutParams=ViewGroup.LayoutParams(-2,-2)
 val listeners=mutableListOf<OnAttachStateChangeListener>()
 fun addOnAttachStateChangeListener(l:OnAttachStateChangeListener){listeners.add(l)}
 fun removeOnAttachStateChangeListener(l:OnAttachStateChangeListener){listeners.remove(l)}
 fun attach(value:Boolean){isAttachedToWindow=value;listeners.toList().forEach{if(value)it.onViewAttachedToWindow(this) else it.onViewDetachedFromWindow(this)}}
}
open class ViewGroup:View() {
 open class LayoutParams(var width:Int,var height:Int)
 val children=mutableListOf<View>();var adds=0
 val childCount:Int get()=children.size
 fun getChildAt(i:Int):View?=children.getOrNull(i)
 fun addView(v:View,p:LayoutParams){check(v.parent==null);v.parent=this;v.layoutParams=p;children.add(v);adds++}
 fun removeView(v:View){if(children.remove(v)){v.parent=null;v.attach(false)}}
 fun removeAllViews(){children.toList().forEach{removeView(it)}}
}
object Gravity {const val TOP=48;const val CENTER_HORIZONTAL=1;const val CENTER=17}
''',
'FrameLayout.kt': '''package android.widget
class FrameLayout {class LayoutParams(w:Int,h:Int,var gravity:Int):android.view.ViewGroup.LayoutParams(w,h)}
''',
'TextView.kt': '''package android.widget
class TextView(c:android.content.Context):android.view.View() {
 var text:CharSequence?=null;var ellipsize:Any?=null;var gravity=0
 fun setTextSize(unit:Int,value:Float){};fun setSingleLine(value:Boolean){}
 fun setPadding(a:Int,b:Int,c:Int,d:Int){}
}
''',
'Context.kt': '''package android.content
class Context
''',
'Resources.kt': '''package android.content.res
class Configuration {val uiMode=0;companion object{const val UI_MODE_NIGHT_MASK=48;const val UI_MODE_NIGHT_YES=32}}
class Metrics {val density=1f}
class Resources {val configuration=Configuration();val displayMetrics=Metrics()}
''',
'Drawable.kt': '''package android.graphics.drawable
open class Drawable
class GradientDrawable:Drawable(){var cornerRadius=0f}
''',
'Color.kt': '''package android.graphics
object Color{const val WHITE=-1}
''',
'TextUtils.kt': '''package android.text
object TextUtils{object TruncateAt{val END=Any()}}
''',
'TypedValue.kt': '''package android.util
object TypedValue{const val COMPLEX_UNIT_SP=2}
''',
'Prefs.kt': '''package t.mma.preferences
object HchatStorage{fun preferences(c:android.content.Context,n:String)=Prefs()}
class Prefs{fun getInt(k:String,d:Int)=d;fun getBoolean(k:String,d:Boolean)=d}
''',
'Contact.kt': '''package t.mma.hooks.api.model
class WeChatContact(private val friend:Boolean=true){fun isFriend()=friend}
''',
'Page.kt': '''package t.mma.hooks.api.ui
class WeChatChatPageApi {
 class Event(val talker:String,val exit:Boolean){fun isExit()=exit}
 inner class Subscription(val listener:(Event)->Unit){fun unsubscribe(){listeners.remove(listener)}}
 val listeners=mutableListOf<(Event)->Unit>();var current="a@chatroom"
 fun subscribe(l:(Event)->Unit):Subscription{listeners.add(l);return Subscription(l)}
 fun currentTalker()=current
 fun exit(room:String=current){listeners.toList().forEach{it(Event(room,true))}}
}
''',
'Apis.kt': '''package t.mma.hooks.api.core
import t.mma.hooks.api.ui.WeChatChatPageApi
import t.mma.hooks.api.model.WeChatContact
object WeChatApis {
 var page:WeChatChatPageApi?=WeChatChatPageApi();val contact=Contacts()
 fun chatPage()=page
 fun contacts()=contact
}
class Counts(val male:Int,val female:Int=2,val unknown:Int=3,val friends:Int=4)
class Read(val room:String) {
 val release=java.util.concurrent.CountDownLatch(1)
 var result:Counts?=Counts(if(room.startsWith("a"))1 else 9)
 fun await():Counts? {while(true){try{release.await();return result}catch(e:InterruptedException){/* native call may finish despite cancellation */}}}
}
class Contacts {
 val reads=java.util.concurrent.LinkedBlockingQueue<Read>()
 val calls=java.util.concurrent.atomic.AtomicInteger()
 fun getGroupMemberStatistics(room:String):Counts?{calls.incrementAndGet();val r=Read(room);reads.add(r);return r.await()}
 fun getGroupMembers(room:String)=listOf(WeChatContact())
 fun next():Read=reads.poll(5,java.util.concurrent.TimeUnit.SECONDS)?:error("read did not start")
}
''',
'Log.kt': '''package t.mma.utils
object HLog {fun e(s:String,e:Throwable){}}
''',
'Dialog.kt': '''package t.mma.hooks.items.floatingchat
object FriendDirectDialogs {fun guard(s:String,action:()->Unit){action()}}
object FloatingChatCardVisuals {fun ownPresentation(v:android.view.View){};fun releasePresentation(v:android.view.View){}}
''',
'Test.kt': '''package t.mma.hooks.items.floatingchat
import android.os.Handler
import android.view.View
import android.view.ViewGroup
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.ui.WeChatChatPageApi

fun until(test:()->Boolean) {
 val limit=System.nanoTime()+5_000_000_000L
 while(!test()){Handler.drain();check(System.nanoTime()<limit){"bounded fixture timeout"};Thread.yield()}
 Handler.drain()
}
fun main(){
 val api=WeChatApis.page!!;val db=WeChatApis.contact;var changed=0
 val runtime=GroupMemberStatisticsRuntime{changed++};val a=ViewGroup()
 check(runtime.bind(a,true)!!.contains("—"));val first=db.next()
 a.attach(false);first.release.countDown();until{changed>0}
 check(runtime.bind(a,true)!!.contains("男 1"));a.attach(true)
 val b=ViewGroup();check(runtime.bind(b,true)!!.contains("男 1"));check(a.listeners.isEmpty())
 check(db.calls.get()==1)
 WeChatApis.page=null;check(runtime.bind(b,true)==null);WeChatApis.page=api
 check(runtime.bind(b,true)!!.contains("男 1"));check(db.calls.get()==1)
 repeat(3000){check(runtime.bind(b,true)!!.contains("男 1"))};check(db.calls.get()==1)
 api.current="";check(runtime.bind(b,true)==null);api.current="a@chatroom"
 check(runtime.bind(b,true)!!.contains("男 1"));check(db.calls.get()==1)
 api.current="b@chatroom";check(runtime.bind(b,true)!!.contains("—"));val second=db.next()
 api.exit("a@chatroom");Handler.drain();check(runtime.bind(b,true)!!.contains("—"))
 second.result=null;second.release.countDown();until{runtime.bind(b,true)=="群员统计暂不可用"}
 api.current="a@chatroom";runtime.bind(b,true);val old=db.next()
 api.current="c@chatroom";runtime.bind(b,true);val fresh=db.next()
 fresh.release.countDown();until{runtime.bind(b,true)!!.contains("男 9")};old.release.countDown()
 Handler.drain();check(runtime.bind(b,true)!!.contains("男 9"))
 api.current="d@chatroom";runtime.bind(b,true);val exiting=db.next()
 api.current="";api.exit("d@chatroom");Handler.drain();val before=changed
 exiting.release.countDown();Thread.yield();Handler.drain();check(runtime.bind(b,true)==null)
 b.attach(false);b.attach(true);Handler.drain();check(changed==before)
 api.current="e@chatroom";runtime.bind(b,true);val disabled=db.next();runtime.bind(b,false)
 disabled.release.countDown();Handler.drain();check(b.listeners.isEmpty())
 // Queued subscription callbacks from a stopped epoch never revive a binding.
 api.current="f@chatroom";runtime.bind(b,true);val closing=db.next();api.exit()
 runtime.close();closing.release.countDown();Handler.drain();check(runtime.bind(b,true)==null)
 check(b.listeners.isEmpty());runtime.close()
 // Native removeAllViews, migration, invisibility and stable idle exercise actual helper.
 val host=ViewGroup();val other=ViewGroup();val label=View()
 GroupMemberStatisticsLabelHost.ensure(host,label);check(label.parent===host)
 host.removeAllViews();check(GroupMemberStatisticsLabelHost.needsRecovery(host,label))
 GroupMemberStatisticsLabelHost.ensure(host,label);check(label.parent===host)
 other.addView(View(),ViewGroup.LayoutParams(0,0));host.removeView(label)
 other.addView(label,ViewGroup.LayoutParams(-2,-2));label.alpha=0f;label.visibility=View.GONE
 GroupMemberStatisticsLabelHost.ensure(host,label)
 check(label.parent===host&&label.alpha==1f&&label.visibility==View.VISIBLE)
 val adds=host.adds
 repeat(3000){check(!GroupMemberStatisticsLabelHost.needsRecovery(host,label));GroupMemberStatisticsLabelHost.ensure(host,label)}
 check(host.adds==adds)
 val surface=GroupMemberStatisticsSurfaceFixture();val bar=ViewGroup();bar.height=60
 bar.layoutParams=ViewGroup.LayoutParams(-1,60)
 val title1=android.widget.TextView(bar.context);title1.layoutParams=ViewGroup.LayoutParams(-1,40)
 bar.addView(title1,title1.layoutParams)
 surface.apply(bar,title1,"男 1");val stat=surface.label(bar)!!
 check(bar.layoutParams.height==84);surface.apply(bar,null,"男 1");check(surface.label(bar)===stat)
 bar.removeAllViews();check(surface.needsRecovery(bar));surface.apply(bar,null,"男 1")
 check(surface.label(bar)===stat&&stat.parent==null)
 val title2=android.widget.TextView(bar.context);title2.layoutParams=ViewGroup.LayoutParams(-1,35)
 bar.addView(title2,title2.layoutParams);bar.height=84
 surface.apply(bar,title2,"男 1");check(stat.parent===bar);check(title1.layoutParams.height==40)
 check(title2.layoutParams.height==60&&bar.layoutParams.height==84)
 title2.layoutParams.height=-1;check(surface.needsRecovery(bar));surface.apply(bar,title2,"男 1")
 check(title2.layoutParams.height==60&&!surface.needsRecovery(bar))
 val stableAdds=bar.adds;repeat(3000){surface.apply(bar,title2,"男 1")}
 check(bar.adds==stableAdds&&bar.layoutParams.height==84)
 bar.removeView(stat);other.addView(stat,ViewGroup.LayoutParams(-2,-2));stat.alpha=0f;stat.visibility=View.GONE
 check(surface.needsRecovery(bar));surface.apply(bar,title2,"男 1")
 check(stat.parent===bar&&stat.alpha==1f&&stat.visibility==View.VISIBLE)
 surface.restore(bar);check(stat.parent==null&&bar.layoutParams.height==60&&title2.layoutParams.height==35)
 check(surface.label(bar)==null&&!surface.needsRecovery(bar))
 surface.apply(bar,title2,"男 1");surface.closed=true;surface.restore(bar)
 surface.apply(bar,title2,"男 1");check(surface.label(bar)==null)
 println("PASS production Surface apply/restore/needsRecovery/titleRoot: temporary null title, native removeAllViews, rebuilt title root, original root restoration, fixed base height, current-parent migration, closed guard, 3000 idle applies/no rebuild")
 println("PASS production Runtime: temporary detach/in-flight completion, reattach, same-room host migration, 3000 idle binds/one DB read, unknown identity, stale exit, failed read, multi-room generation, explicit exit/disable/close")
 println("PASS production LabelHost: native removeAllViews, same host rebuild, migration, alpha/visibility repair, 3000 idle checks/no rebuild")
}
'''
}
# Extract exact production method bodies, not a rewritten Surface algorithm.
surface_source=(production/'GroupMemberStatisticsSurface.kt').read_text(encoding='utf-8')
state=surface_source[surface_source.index('    private class State('):surface_source.index('    private val states =')]
methods=surface_source[surface_source.index('    fun apply(header:'):surface_source.index('    fun clear()')]
files['Surface.kt']='''package t.mma.hooks.items.floatingchat
import android.view.*
import android.widget.*
import android.text.TextUtils
import android.graphics.Color
import android.graphics.drawable.*
import android.content.res.Configuration
import java.util.WeakHashMap
class GroupMemberStatisticsSurfaceFixture {
'''+state+'''
 private val states=WeakHashMap<ViewGroup,State>()
 var closed=false
 private var memberLoader:((ViewGroup)->Unit)?=null
 private class Dialog{val isShowing=false}
 private var activeListDialog:Dialog?=null
 private fun dp(v:View,n:Int)=n
 // Geometry/style rendering is isolated: production apply owns base-height and
 // titleRoot restoration; this stub makes expansion measurable without Android.
 private fun applyStatistics(h:ViewGroup,s:State,t:String?,ink:Int,title:TextView,c:Int?) {
  s.statistics.visibility=View.VISIBLE
  h.layoutParams.height=s.baseHeight+24
 }
'''+methods+'\n}\n'
lib=Path('/tmp/pl-kotlin-libs')
std=next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
with tempfile.TemporaryDirectory() as td:
    tmp=Path(td)
    for name,source in files.items():
        (tmp/name).write_text(source,encoding='utf-8')
    for name in ('GroupMemberStatisticsRuntime.kt','GroupMemberStatisticsLabelHost.kt'):
        (tmp/name).write_text((production/name).read_text(encoding='utf-8'),encoding='utf-8')
    subprocess.run(['java','-Xmx256m','-cp',':'.join(map(str,lib.glob('*.jar'))),
        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect',
        '-classpath',str(std),'-d',str(tmp/'out'),*map(str,tmp.glob('*.kt'))],check=True,timeout=90)
    subprocess.run(['java','-cp',f'{tmp/"out"}:{std}',
        't.mma.hooks.items.floatingchat.TestKt'],check=True,timeout=30)
# Surface methods retain the original geometry snapshot and avoid stale-title writes.
s=(production/'GroupMemberStatisticsSurface.kt').read_text(encoding='utf-8')
assert 'if (text == null) { restore(header); return }' in s
assert 'states[header]?.title?.takeIf { titleRoot(header, it) != null }' in s
assert 'titleParams.height = state.baseHeight' in s
assert 'state.titleHeight = currentRoot.layoutParams.height' in s
assert 'GroupMemberStatisticsLabelHost.ensure(header, state.statistics)' in s
assert 'fun needsRecovery(header: ViewGroup): Boolean' in s
assert 'postOnAnimation' not in s and 'OnPreDrawListener' not in s
print('PASS Surface static contracts: valid-title fallback, new title root snapshot, stable base height, explicit restore and shared-watch API')
