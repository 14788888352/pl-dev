"""Execute complete production header watch and extracted production mount ownership/scheduler."""
from pathlib import Path
import subprocess, tempfile, os
root=Path(__file__).resolve().parents[1]
pkg=root/'app/src/main/java/t/mma/hooks/items/floatingchat'
s=(pkg/'ChatHeaderMount.kt').read_text(encoding='utf-8')
def method(name):
 start=s.index('    private fun '+name+'(')
 end=s.index('\n    private fun ',start+10)
 return s[start:end].replace('private fun ','fun ',1)
methods='\n'.join(method(n) for n in ('scheduleApply','headerBelongsToLayout','resolveHeader'))
files={
'View.kt':'''package android.view
open class View {
 interface OnLayoutChangeListener {fun onLayoutChange(v:View,l:Int,t:Int,r:Int,b:Int,oldL:Int,oldT:Int,oldR:Int,oldB:Int)}
 interface OnAttachStateChangeListener {fun onViewAttachedToWindow(v:View);fun onViewDetachedFromWindow(v:View)}
 var parent:ViewGroup?=null;var isAttachedToWindow=true;var isShown=true;var isLayoutRequested=false
 val layoutListeners=mutableSetOf<OnLayoutChangeListener>();val attachListeners=mutableSetOf<OnAttachStateChangeListener>()
 var invalidates=0
 fun addOnLayoutChangeListener(l:OnLayoutChangeListener){layoutListeners.add(l)}
 fun removeOnLayoutChangeListener(l:OnLayoutChangeListener){layoutListeners.remove(l)}
 fun addOnAttachStateChangeListener(l:OnAttachStateChangeListener){attachListeners.add(l)}
 fun removeOnAttachStateChangeListener(l:OnAttachStateChangeListener){attachListeners.remove(l)}
 fun fireLayout(){layoutListeners.toList().forEach{it.onLayoutChange(this,0,0,100,60,0,0,100,60)}}
 fun fireAttach(attached:Boolean){isAttachedToWindow=attached;attachListeners.toList().forEach{if(attached)it.onViewAttachedToWindow(this) else it.onViewDetachedFromWindow(this)}}
 fun postInvalidateOnAnimation(){invalidates++}
}
open class ViewGroup:View(){val children=mutableListOf<View>();var reads=0;var viewTreeObserver=ViewTreeObserver()
 val childCount get()=children.size
 fun getChildAt(index:Int):View{reads++;return children[index]}
 fun add(v:View){v.parent=this;children.add(v)}
 fun remove(v:View){if(children.remove(v))v.parent=null}
}
class ViewTreeObserver {
 fun interface OnPreDrawListener{fun onPreDraw():Boolean}
 var isAlive=true;val listeners=linkedSetOf<OnPreDrawListener>()
 fun addOnPreDrawListener(l:OnPreDrawListener){check(isAlive);listeners.add(l)}
 fun removeOnPreDrawListener(l:OnPreDrawListener){listeners.remove(l)}
 fun dispatch():Boolean {var draw=true;listeners.toList().forEach{if(!it.onPreDraw())draw=false};return draw}
}
''',
'Layout.kt':'package fixture\nclass ChattingUILayout:android.view.ViewGroup()\nclass ActionBarContainer:android.view.ViewGroup()',
'Main.kt':'''package t.mma.hooks.items.floatingchat
import android.view.*
import java.util.WeakHashMap
class HeaderState(val originalParent:ViewGroup,var reparented:Boolean=true)
class Tracker {var settlePasses=0;var preDraw:ViewTreeObserver.OnPreDrawListener?=null;var preDrawObserver:ViewTreeObserver?=null}
class Harness {
 var closed=false;val layoutClass="fixture.ChattingUILayout";val headerClass="fixture.ActionBarContainer"
 val states=WeakHashMap<View,HeaderState>();val headersByLayout=WeakHashMap<View,View>();val layoutTrackers=WeakHashMap<ViewGroup,Tracker>()
 var applies=0;var restores=0;var layoutDuringApply=false;val removed=mutableListOf<View>();var reinserted=0
 fun HeaderLayoutTracker()=Tracker()
 fun apply(layout:ViewGroup){applies++;layout.isLayoutRequested=layoutDuringApply}
 fun restore(layout:ViewGroup){restores++}
 fun releaseSafely(action:()->Unit)=action()
 fun restoreView(view:View,reattach:Boolean=true){removed.add(view);if(reattach)reinserted++}
 fun find(root:View,predicate:(View)->Boolean):View? {if(predicate(root))return root;val group=root as? ViewGroup?:return null;for(v in group.children)find(v,predicate)?.let{return it};return null}
METHODS
}
fun main(){
 val layout=fixture.ChattingUILayout();val parent=ViewGroup();parent.add(layout)
 val header=fixture.ActionBarContainer();parent.add(header)
 var broken=false;var repairs=0;var checks=0
 val watch=HeaderPresentationWatch({_,_->checks++;broken},{repairs++})
 watch.bind(layout,header);layout.viewTreeObserver.dispatch();check(repairs==0)
 repeat(10000){layout.viewTreeObserver.dispatch()};check(repairs==0&&header.reads==0)
 header.add(View());layout.viewTreeObserver.dispatch();check(repairs==1)
 layout.viewTreeObserver.dispatch() // known healthy presentation releases the request latch
 val stableReads=header.reads
 broken=true;layout.viewTreeObserver.dispatch();check(repairs==2&&layout.invalidates==2)
 repeat(500){layout.viewTreeObserver.dispatch()};check(repairs==2)
 check(header.reads-stableReads==1002) // first/last references only; no descendants visited
 repeat(500){header.fireLayout()};check(repairs==2) // same pending damage is coalesced
 broken=false;layout.viewTreeObserver.dispatch();header.fireLayout();check(repairs==3)
 repeat(500){header.fireLayout()};check(repairs==3) // same-bounds native rebuild refreshes once
 layout.viewTreeObserver.dispatch();broken=true;header.fireLayout();check(repairs==4)
 layout.viewTreeObserver.dispatch();check(repairs==4)
 header.fireAttach(false);header.fireAttach(true);check(repairs==5)
 val oldObserver=layout.viewTreeObserver;oldObserver.isAlive=false
 layout.viewTreeObserver=ViewTreeObserver();header.fireAttach(true)
 check(!oldObserver.isAlive && layout.viewTreeObserver.listeners.size==1)
 val beforeOldSnapshot=repairs;oldObserver.listeners.toList().forEach{it.onPreDraw()}
 check(repairs==beforeOldSnapshot) // pending damage remains coalesced after observer migration
 val retained=layout.viewTreeObserver.listeners.single()
 watch.remove(layout);retained.onPreDraw();check(header.layoutListeners.isEmpty()&&header.attachListeners.isEmpty())
 check(layout.viewTreeObserver.listeners.isEmpty())
 val count=repairs;watch.bind(layout,header);watch.close();header.fireLayout();retained.onPreDraw();check(repairs==count)
 watch.bind(layout,header);check(header.attachListeners.isEmpty())
 val runtime=Harness();runtime.states[header]=HeaderState(layout);runtime.headersByLayout[layout]=header
 check(runtime.headerBelongsToLayout(layout,header));check(runtime.resolveHeader(layout)===header)
 val unrelated=fixture.ChattingUILayout();check(!runtime.headerBelongsToLayout(unrelated,header))
 val fresh=fixture.ActionBarContainer();layout.add(fresh)
 check(runtime.resolveHeader(layout)===fresh&&runtime.removed==listOf(header)&&runtime.reinserted==0)
 check(runtime.headersByLayout[layout]===fresh)
 // A dead observer must not retain tracker.preDraw forever after a root reattachment.
 val scheduled=fixture.ChattingUILayout();runtime.scheduleApply(scheduled)
 val first=scheduled.viewTreeObserver;check(first.listeners.size==1)
 val retiredCallback=first.listeners.single()
 first.isAlive=false;scheduled.viewTreeObserver=ViewTreeObserver();runtime.scheduleApply(scheduled)
 retiredCallback.onPreDraw();check(runtime.applies==0)
 check(scheduled.viewTreeObserver.listeners.size==1)
 check(scheduled.viewTreeObserver.dispatch());check(runtime.applies==1)
 check(runtime.layoutTrackers[scheduled]?.preDraw==null)
 // Migrated dispatch snapshots are removed from the actual live observer too.
 runtime.scheduleApply(scheduled);val second=scheduled.viewTreeObserver
 val queued=second.listeners.single();second.isAlive=false
 scheduled.viewTreeObserver=ViewTreeObserver();scheduled.viewTreeObserver.addOnPreDrawListener(queued)
 check(scheduled.viewTreeObserver.dispatch());check(scheduled.viewTreeObserver.listeners.isEmpty())
 runtime.closed=true;runtime.scheduleApply(scheduled);check(scheduled.viewTreeObserver.listeners.isEmpty())
 println("PASS complete header watch: 10000 stable frames no repair; direct-child-only checks; one repair per damage; layout/attach/rebuild recovery; observer migration; remove/close/stale snapshot cleanup")
 println("PASS production mount methods: reparented header ownership, unrelated scope exclusion, authoritative replacement without retired-native reinsert, dead/migrated observer recovery, closed gate")
}
'''.replace('METHODS',methods)
}
libs=Path('/tmp/pl-kotlin-libs');std=next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
with tempfile.TemporaryDirectory() as td:
 p=Path(td)
 for n,text in files.items():(p/n).write_text(text,encoding='utf-8')
 jar=p/'test.jar'
 subprocess.run(['java','-Xmx256m','-cp',os.pathsep.join(map(str,libs.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(jar),*map(str,p.glob('*.kt')),str(pkg/'HeaderPresentationWatch.kt')],check=True,timeout=90)
 subprocess.run(['java','-cp',os.pathsep.join((str(jar),str(std))),'t.mma.hooks.items.floatingchat.MainKt'],check=True,timeout=20)
apply=s[s.index('    private fun apply(sourceLayout:'):s.index('    private fun visibleChatLayout(')]
assert 'presentationWatch.bind(layout, group)' in apply
assert 'val title = nativeTitle ?: capsule.titleAnchor(group) ?: return' in apply
assert 'title == null' not in apply
assert 'presentationWatch.remove(layout)' in s and 'presentationWatch.close()' in s
assert 'restoreView(it, reattach = false)' in s
assert '(!state.reparented || header.parent === layout) && !reparentHeader(layout, header, state)' in apply
assert '(states[header]?.reparented == true && header.parent === layout)' in s
print('PASS production wiring preserves presentation through native anchor gaps and releases the scoped watch')
