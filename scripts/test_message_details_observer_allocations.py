"""Run the complete production observer: unchanged global layouts enqueue no work."""
from pathlib import Path
import subprocess
import tempfile

root=Path(__file__).resolve().parents[1]
lib=Path('/tmp/pl-kotlin-libs')
std=next(lib.glob('kotlin-stdlib-[0-9]*.jar'))
files={
'View.kt':'''package android.view
open class View {
 interface OnAttachStateChangeListener {fun onViewAttachedToWindow(view:View);fun onViewDetachedFromWindow(view:View)}
 var parent:View?=null;var visibility=0;var left=0;var top=0;var right=100;var bottom=100
 var minimumHeight=0;var layoutParams:ViewGroup.LayoutParams?=null;var alpha=1f
 var isAttachedToWindow=true;val viewTreeObserver=ViewTreeObserver();val attached=mutableListOf<OnAttachStateChangeListener>()
 val queue=mutableListOf<Runnable>();var posts=0;var acceptPosts=true
 fun addOnAttachStateChangeListener(listener:OnAttachStateChangeListener){attached.add(listener)}
 fun removeOnAttachStateChangeListener(listener:OnAttachStateChangeListener){attached.remove(listener)}
 fun post(task:Runnable):Boolean {posts++;if(acceptPosts)queue.add(task);return acceptPosts}
 fun removeCallbacks(task:Runnable){queue.remove(task)}
 fun drain(){val work=queue.toList();queue.clear();work.forEach{it.run()}}
 fun detach(){isAttachedToWindow=false;attached.toList().forEach{it.onViewDetachedFromWindow(this)}}
 fun attach(){isAttachedToWindow=true;attached.toList().forEach{it.onViewAttachedToWindow(this)}}
}
open class ViewGroup:View(){class LayoutParams(var height:Int);val children=mutableListOf<View>();val childCount get()=children.size
 fun getChildAt(index:Int)=children[index];fun add(child:View){children.add(child);child.parent=this}}
class ViewTreeObserver {
 fun interface OnGlobalLayoutListener {fun onGlobalLayout()}
 var isAlive=true;val listeners=mutableSetOf<OnGlobalLayoutListener>()
 fun addOnGlobalLayoutListener(listener:OnGlobalLayoutListener){listeners.add(listener)}
 fun removeOnGlobalLayoutListener(listener:OnGlobalLayoutListener){listeners.remove(listener)}
 fun dispatch(){listeners.toList().forEach{it.onGlobalLayout()}}
}
''',
'Text.kt':'package android.widget\nclass TextView:android.view.View()',
'Main.kt':'''package t.mma.hooks.items.hchatextra
import android.view.*
import android.widget.TextView
fun main(){
 val root=ViewGroup();val label=TextView();root.add(label)
 val child=View().apply{layoutParams=ViewGroup.LayoutParams(40)};root.add(child)
 val observer=MessageDetailsLayoutObserver();var calls=0
 observer.observe(root,label){r,l->check(r===root && l===label);calls++}
 repeat(20){root.viewTreeObserver.dispatch()};check(root.queue.size==1)
 root.drain();check(calls==1)
 val stablePosts=root.posts
 repeat(10000){root.viewTreeObserver.dispatch();root.drain()}
 check(root.posts==stablePosts && calls==1)
 child.bottom=110;root.viewTreeObserver.dispatch();child.alpha=0.5f
 root.viewTreeObserver.dispatch();check(root.queue.size==1);root.drain();check(calls==2)
 child.layoutParams!!.height=41;root.viewTreeObserver.dispatch();root.drain();check(calls==3)
 child.minimumHeight=11;root.viewTreeObserver.dispatch();root.drain();check(calls==4)
 // Grow the primitive buffer and detect same-bounds hierarchy replacement exactly.
 repeat(60){root.add(View())};root.viewTreeObserver.dispatch();root.drain();check(calls==5)
 val old=root.children[10];root.children[10]=View().apply{parent=root};old.parent=null
 root.viewTreeObserver.dispatch();root.drain();check(calls==6)
 child.top=9;root.viewTreeObserver.dispatch();val late=root.queue.single()
 root.detach();check(root.queue.isEmpty() && root.viewTreeObserver.listeners.isEmpty())
 late.run();check(calls==6)
 root.attach();root.drain();check(calls==7)
 // Observer replacement cancels pending old callbacks even if native dispatch retained them.
 child.top=10;root.viewTreeObserver.dispatch();val stale=root.queue.single()
 val newLabel=TextView();root.add(newLabel);observer.observe(root,newLabel){_,l->check(l===newLabel);calls+=10}
 stale.run();root.drain();check(calls==17)
 observer.cancel(root);check(root.attached.isEmpty() && root.viewTreeObserver.listeners.isEmpty())
 val rejecting=View();rejecting.acceptPosts=false
 observer.observe(rejecting,label){_,_->calls++};check(rejecting.queue.isEmpty())
 rejecting.acceptPosts=true;rejecting.viewTreeObserver.dispatch();rejecting.drain();check(calls==18)
 observer.clear();check(rejecting.attached.isEmpty())
 println("PASS complete production observer: 10000 unchanged layouts with zero queued work; coalescing, child bounds/alpha/LP/min-height/hierarchy, growth, detach/rebind/failed-post cleanup")
}
'''}
with tempfile.TemporaryDirectory() as td:
 d=Path(td)
 for name,text in files.items():(d/name).write_text(text)
 jar=d/'test.jar'
 subprocess.run(['java','-Xmx256m','-cp',':'.join(map(str,lib.glob('*.jar'))),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-nowarn','-no-stdlib','-no-reflect','-classpath',str(std),'-d',str(jar),*map(str,d.glob('*.kt')),str(root/'app/src/main/java/t/mma/hooks/items/hchatextra/MessageDetailsLayoutObserver.kt')],check=True,timeout=60)
 subprocess.run(['java','-cp',f'{jar}:{std}','t.mma.hooks.items.hchatextra.MainKt'],check=True,timeout=20)
source=(root/'app/src/main/java/t/mma/hooks/items/hchatextra/MessageDetailsLayoutObserver.kt').read_text()
assert 'ArrayList<Int>' not in source and 'List<Int>' not in source
print('PASS geometry snapshots retain a reused IntArray rather than per-event boxed Lists')
