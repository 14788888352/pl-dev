"""Deterministic view, clipboard and chat doubles for test_quote_ai_panel.py.

Run the production plus guard and the exact handoff form, not a simulated policy.
The real SDK typecheck uses only the version and reflection signatures below.
"""
from pathlib import Path

HOST_VERSION = '''package t.mma.hooks.api.core
object WeChatApis {
 var info:Info?=Info()
 fun version():Version?=Version()
}
class Version { fun current()=WeChatApis.info }
data class Info(val packageName:String="com.tencent.mm",val versionName:String="8.0.80",val versionCode:Long=3220L)
'''
REFLECTOR = '''package t.mma.utils
object KavaReflector {
 var reads=0
 fun invokeMethod(receiver:Any?,name:String?,vararg args:Any?):Any? {
  reads++
  return receiver?.javaClass?.getMethod(name)?.invoke(receiver)
 }
 fun readField(receiver:Any?,fieldName:String?):Any?=receiver?.javaClass?.getField(fieldName)?.get(receiver)
}
'''

STUBS = {
    "Version.kt": HOST_VERSION, "Reflector.kt": REFLECTOR,
    "Rect.kt": "package android.graphics\nclass Rect",
    "Activity.kt": '''package android.app
import android.view.*
import android.widget.*
class Activity {
 var isFinishing=false; var isDestroyed=false; val window=Window(); val clipboard=ClipboardManager()
 fun getSystemService(type:Class<ClipboardManager>)=clipboard
}
class Window { val decorView:ViewGroup=FrameLayout() }
''',
    "View.kt": '''package android.view
import android.graphics.Rect
open class View {
 companion object { const val VISIBLE=0; const val GONE=8; const val FOCUS_DOWN=130 }
 var parent:ViewGroup?=null; var visibility=VISIBLE; var alpha=1f; var isAttachedToWindow=true
 var windowToken:Any?="window"; var isShown=true; var rect=true; var id=0; var isEnabled=true
 var isClickable=true; var listener=true; var clicks=0; var dispatch=true; var click:(()->Unit)?=null
 var longClick:(()->Boolean)?=null; var contentDescription=""
 fun getGlobalVisibleRect(out:Rect)=rect
 fun hasOnClickListeners()=listener
 fun setOnClickListener(action:()->Unit){click=action}
 fun setOnLongClickListener(action:()->Boolean){longClick=action}
 fun performClick():Boolean { clicks++; click?.invoke(); return dispatch }
 fun requestFocus()=true
}
open class ViewGroup:View(){
 val children=mutableListOf<View>(); val childCount get()=children.size
 fun getChildAt(i:Int)=children[i]
 fun addView(v:View,params:Any?=null){check(v.parent==null); children.add(v); v.parent=this}
 fun removeView(v:View){check(children.remove(v));v.parent=null}
 inline fun <reified T:View> findViewById(id:Int)=children.firstOrNull{it.id==id} as? T
}
''',
    "Widgets.kt": '''package android.widget
import android.app.Activity
import android.view.*
class ImageButton:View()
class FrameLayout:ViewGroup(){ class LayoutParams(w:Int,h:Int,g:Int){var topMargin=0;var marginEnd=0} }
open class LinearLayout(activity:Activity):ViewGroup(){
 companion object {const val VERTICAL=1}
 var orientation=0
 class LayoutParams(w:Int,h:Int){var topMargin=0}
}
class Field(var text:String=""):View(){
 var error=""; var changed:(()->Unit)?=null
 fun setText(t:CharSequence){text=t.toString(); changed?.invoke()}
 fun setTextColor(c:Int){}
 fun append(t:String){text+=t;changed?.invoke()}
 fun addTextChangedListener(w:()->Unit){changed=w}
}
class ClipboardManager {
 var fail=false; var writes=mutableListOf<ClipData>()
 fun setPrimaryClip(data:ClipData){check(!fail);writes.add(data)}
}
class ClipData(val body:String){
 companion object { fun newPlainText(label:String,text:String)=ClipData(text) }
 val description=ClipDescription()
}
class ClipDescription { companion object {const val EXTRA_IS_SENSITIVE="sensitive"};var extras:PersistableBundle?=null }
class PersistableBundle {var sensitive=false;fun putBoolean(key:String,b:Boolean){sensitive=b}}
object Build {object VERSION {var SDK_INT=33}}
object Toast {val LENGTH_SHORT=0;fun makeText(a:Activity,s:String,d:Int)=this;fun show(){} }
object Gravity {const val TOP=1;const val END=2}
object Color {const val WHITE=1}
''',
    "Chat.kt": '''package com.tencent.mm.pluginsdk.ui.chat
import android.view.*
import android.widget.ImageButton
class AppPanel:View(){ init {isShown=false} }
class Context(var chat:String="chat") {fun c()=chat}
class ChatFooter:ViewGroup(){
 var chattingContext:Context?=Context();var appPanel:View?=AppPanel();var panelType=0
 val real=ImageButton().also{it.id=0x7f0a0f5f;addView(it)}
 @JvmField var B:ImageButton?=real
}
''',
}

MAIN = r'''package t.mma.hooks.items.quoteai
import android.app.Activity
import android.view.*
import android.widget.*
import com.tencent.mm.pluginsdk.ui.chat.*
import t.mma.hooks.api.core.*
import t.mma.utils.KavaReflector

private class TestPanel(val activity:Activity,question:String="问题") {
 val content=LinearLayout(activity); val progress=Field(); val errorText=Field(); val neutralColor=0; val secondary=1
 var disposed=false; var hidden=false; var failShow=false; var owner:String?="chat";var result:Pair<String,String>?=null
 val dialog=this;val actions=this;val scroll=this
 fun handoffChat()=owner
 fun review(q:String,a:String){result=q to a}
 fun report(s:String,e:Throwable){};fun isUsable(a:Activity)=!a.isDestroyed
 fun hide(){hidden=true}; fun show(){check(!failShow);hidden=false}; fun close(){disposed=true;form.detach()}
 fun post(work:()->Unit)=work();fun fullScroll(direction:Int){}; fun updateBounds(){};fun hideKeyboard(){}
 fun editor(text:String,n:Int)=Field(); fun pill(text:String,c:Int)=Field(text); fun label(t:String,s:Float)=Field(t)
 fun row(n:Int=0)=n;fun dp(n:Int)=n;fun watcher(f:()->Unit)=f
 /*FORM*/
 private val form=HandoffForm(QuoteAiHandoff("原文",false),question)
 val fields get()=form.box.children.filterIsInstance<Field>()
 fun button(prefix:String)=fields.single{it.text.startsWith(prefix)}
 val ask get()=fields.first();val reply get()=fields[fields.size-2]
 val back get()=(activity.window.decorView.children.last() as ReturnStrip).children.last()
}
private val Activity.footer get()=window.decorView.children.first() as ChatFooter
fun main(){
 var checks=0;fun expect(value:Boolean,msg:String){checks++;check(value){msg}}
 val plus=QuoteAiChatPlus
 fun host()=Activity().also{it.window.decorView.addView(ChatFooter())}
 fun reject(why:String,mutate:(Activity,ChatFooter)->Unit){
  val a=host();val f=a.footer;mutate(a,f)
  expect(!plus.expand(a,"chat") && f.real.clicks==0 && (f.B?.clicks?:0)==0,why)
 }
 for(v in listOf(null,Info(versionName="8.0.79"),Info(versionCode=3219),Info(packageName="other"))){
  WeChatApis.info=v;KavaReflector.reads=0;reject("wrong version"){_,_->}
  expect(plus.inChat(host(),"chat") && KavaReflector.reads==0,"manual route: no obfuscated access")
 }
 WeChatApis.info=Info()
 reject("destroyed"){a,_->a.isDestroyed=true};reject("finishing"){a,_->a.isFinishing=true}
 reject("root detached"){a,_->a.window.decorView.isAttachedToWindow=false}
 reject("hidden footer"){_,f->f.visibility=View.GONE};reject("invisible"){_,f->f.alpha=0f}
 reject("ambiguous"){a,_->a.window.decorView.addView(ChatFooter())};reject("wrong window"){_,f->f.windowToken=Any()}
 reject("detached"){_,f->f.isAttachedToWindow=false};reject("offscreen"){_,f->f.rect=false}
 reject("wrong chat"){_,f->f.chattingContext!!.chat="other"};reject("missing context"){_,f->f.chattingContext=null}
 reject("wrong panel"){_,f->f.appPanel=View()};reject("no panel"){_,f->f.appPanel=null}
 reject("wrong identity"){_,f->f.B=ImageButton()};reject("wrong resource"){_,f->f.real.id++}
 reject("missing button"){_,f->f.B=null};reject("hidden button"){_,f->f.real.isShown=false}
 reject("button detached"){_,f->f.real.isAttachedToWindow=false};reject("wrong token"){_,f->f.real.windowToken=Any()}
 reject("disabled"){_,f->f.real.isEnabled=false};reject("inert"){_,f->f.real.isClickable=false}
 reject("no listener"){_,f->f.real.listener=false};reject("clipped"){_,f->f.real.rect=false}
 expect(!plus.inChat(Activity(),"chat") && !plus.inChat(host()," "),"no chat / empty chat")
 val a=host(); val f=a.footer; val clipboard=a.clipboard;val root=a.window.decorView
 f.panelType=3;expect(plus.expand(a,"chat")&&f.real.clicks==0,"no toggle")
 f.panelType=0;f.appPanel!!.isShown=true;expect(plus.expand(a,"chat")&&f.real.clicks==0,"already visible")
 f.appPanel!!.isShown=false;f.real.dispatch=false
 expect(!plus.expand(a,"chat")&&f.real.clicks==1,"no retry");f.real.dispatch=true
 val p=TestPanel(a,""); val copy=p.button("复制问题");expect(!copy.isEnabled,"empty question")
 p.ask.setText("a".repeat(60001));copy.performClick()
 expect(p.ask.error.isNotEmpty()&&!p.hidden&&clipboard.writes.isEmpty()&&root.childCount==1,"oversize")
 p.ask.setText("提问");p.button("加入引用").performClick();expect(p.ask.text=="提问\n\n引用：原文"&&copy.isEnabled,"opt-in")
 clipboard.fail=true;copy.performClick();expect(!p.hidden&&root.childCount==1&&f.real.clicks==1,"clipboard error")
 clipboard.fail=false;copy.performClick();copy.performClick()
 expect(p.hidden&&f.real.clicks==2&&clipboard.writes.single().body==p.ask.text,"one copy, one click")
 expect(clipboard.writes.single().description.extras?.sensitive==true,"sensitive clipboard")
 f.chattingContext!!.chat="other";p.back.performClick();expect(p.hidden&&root.childCount==2,"wrong chat blocks restore")
 f.chattingContext!!.chat="chat";p.failShow=true;p.back.performClick();expect(p.hidden&&root.childCount==2,"retry after show failure")
 p.failShow=false;p.back.performClick();expect(!p.hidden&&root.childCount==1&&p.reply.visibility==View.VISIBLE,"return")
 p.button("审核").performClick();expect(p.result==null&&p.reply.error.isNotEmpty(),"empty reply")
 p.reply.text=" 回答 ";p.button("审核").performClick();expect(p.result==(p.ask.text to "回答"),"manual paste only")
 p.close();val first=TestPanel(a);val second=TestPanel(a)
 first.button("仅收起").performClick();second.button("仅收起").performClick()
 expect(first.hidden&&second.hidden&&root.childCount==2&&clipboard.writes.size==1&&f.real.clicks==2,"shared strip without copy")
 second.back.longClick!!.invoke();expect(second.disposed&&root.childCount==2,"close one")
 first.back.longClick!!.invoke();expect(first.disposed&&root.childCount==1,"last close detaches strip")
 WeChatApis.info=null;Build.VERSION.SDK_INT=32;val manual=TestPanel(a,"a".repeat(60000))
 manual.button("复制问题并收起").performClick();expect(manual.hidden&&clipboard.writes.last().body.length==60000&&f.real.clicks==2,"manual version and exact limit")
 manual.owner=null;manual.back.performClick();expect(manual.hidden,"invalidated task");manual.close()
 println("PASS production ChatPlus + extracted HandoffForm: $checks checks (fake views, clipboard, host and dialog)")
}
'''


def fixtures(panel: Path) -> dict[str, str]:
    source = panel.read_text(encoding="utf-8")
    form = source[source.index("    private inner class HandoffForm"):source.index("    private fun visibleSize()")]
    return STUBS | {"Main.kt": MAIN.replace("/*FORM*/", form)}
