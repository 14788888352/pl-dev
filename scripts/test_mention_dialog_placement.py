"""Execute exact production placement/anchor bodies and compile the full Compose helper.

Android fixtures are explicit deterministic doubles for capture/geometry execution,
not a rendered UI/device test. A separate compiler invocation compiles the complete
unmodified helper against the real cached Android/Compose/Miuix + Compose plugin.
No Gradle, network, APK, host window mutation or message send is performed.
"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import subprocess

import check_voice_panel_ui_sdk as sdk
import check_mention_selection_sdk as mention_sdk

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/ui/miuix/MentionDialogPlacement.kt"

FIXTURES = {
    "Rect.kt": '''package android.graphics
class Rect(var left:Int=0,var top:Int=0,var right:Int=0,var bottom:Int=0) {
 fun width()=right-left;fun height()=bottom-top
}
''',
    "View.kt": '''package android.view
import android.graphics.Rect
open class View {
 var parent:View?=null;var width=100;var height=100;var isAttachedToWindow=true;var isShown=true
 var windowToken:Any?=TOKEN;var tag:Any?=null;var screenX=0;var screenY=0;var id=0
 var visible=true;var locReads=0;var childReads=0
 var viewTreeObserver=ViewTreeObserver();val attachedListeners=mutableListOf<OnAttachStateChangeListener>()
 val posted=mutableListOf<Runnable>()
 interface OnAttachStateChangeListener {fun onViewAttachedToWindow(v:View);fun onViewDetachedFromWindow(v:View)}
 fun addOnAttachStateChangeListener(l:OnAttachStateChangeListener){attachedListeners+=l}
 fun removeOnAttachStateChangeListener(l:OnAttachStateChangeListener){attachedListeners-=l}
 fun post(r:Runnable):Boolean{posted+=r;return true}
 fun removeCallbacks(r:Runnable):Boolean=posted.remove(r)
 fun attach(){isAttachedToWindow=true;attachedListeners.toList().forEach{it.onViewAttachedToWindow(this)}}
 fun detach(){isAttachedToWindow=false;attachedListeners.toList().forEach{it.onViewDetachedFromWindow(this)}}
 open fun <T:View> findViewById(id:Int):T? { @Suppress("UNCHECKED_CAST") return if(this.id==id)this as T else null }
 fun getLocationOnScreen(out:IntArray){locReads++;out[0]=screenX;out[1]=screenY}
 fun getGlobalVisibleRect(out:Rect):Boolean {out.left=screenX;out.top=screenY;out.right=screenX+width;out.bottom=screenY+height;return visible}
 companion object {val TOKEN=Any()}
}
open class ViewGroup:View() {
 val children=mutableListOf<View>();val childCount get()=children.size
 fun add(v:View){children+=v;v.parent=this}
 fun remove(v:View){children.remove(v);v.parent=null}
 fun getChildAt(i:Int):View {childReads++;return children[i]}
 override fun <T:View> findViewById(id:Int):T? {super.findViewById<T>(id)?.let{return it};for(c in children)c.findViewById<T>(id)?.let{return it};return null}
}
class Window(val decorView:ViewGroup)
class ViewTreeObserver {
 var isAlive=true
 fun interface OnGlobalLayoutListener {fun onGlobalLayout()}
 fun interface OnPreDrawListener {fun onPreDraw():Boolean}
 val layouts=mutableListOf<OnGlobalLayoutListener>();val draws=mutableListOf<OnPreDrawListener>()
 fun addOnGlobalLayoutListener(l:OnGlobalLayoutListener){layouts+=l}
 fun removeOnGlobalLayoutListener(l:OnGlobalLayoutListener){layouts-=l}
 fun addOnPreDrawListener(l:OnPreDrawListener){draws+=l}
 fun removeOnPreDrawListener(l:OnPreDrawListener){draws-=l}
 fun layout(){layouts.toList().forEach{it.onGlobalLayout()}}
 fun draw(){draws.toList().forEach{it.onPreDraw()}}
}
''',
    "Activity.kt": '''package android.app
class Activity(val window:android.view.Window)
''',
    "R.kt": '''package android
object R {object id {const val content=16908290}}
''',
    "Footer.kt": '''package com.tencent.mm.pluginsdk.ui.chat
class ChatFooter:android.view.ViewGroup()
''',
    "Compose.kt": '''package androidx.compose.ui.platform
class ComposeView:android.view.ViewGroup()
''',
}

SCENARIOS = r'''package t.mma.ui.miuix
import android.app.Activity
import android.view.*
import com.tencent.mm.pluginsdk.ui.chat.ChatFooter
import androidx.compose.ui.platform.ComposeView
import t.mma.ui.miuix.MentionDialogGeometry.Bounds as B
import t.mma.ui.miuix.MentionDialogGeometry.Insets as I
private var assertions=0
private var scenarios=0
private fun expect(value:Boolean,label:String){assertions++;check(value){label}}
private fun scenario(name:String,body:()->Unit){body();scenarios++;println("PASS $name")}
private class Host {
 val decor=ViewGroup().apply{width=1080;height=2400}
 val root=ViewGroup().apply{id=android.R.id.content;width=1080;height=2400}
 val activity=Activity(Window(decor))
 init {decor.add(root)}
 fun footer(y:Int=2200,w:Int=1080,h:Int=80)=ChatFooter().apply{screenY=y;width=w;height=h;root.add(this)}
}
fun main(){with(MentionDialogGeometry){
 val full=B(0,0,1080,2400);val native=B(0,80,1080,2280)
 scenario("portrait footer TOP anchors the entire surface above the native input") {
  val a=available(full,native,full,I(0,80,0,120))!!
  expect(a==native,"native safe bounds")
  val p=place(a,2200,12,72,100)!!
  expect(p.bounds==B(12,92,1068,2188)&&p.anchored&&!p.centered,"footer.top minus 12, not bottom")
 }
 scenario("IME occlusion is deducted once for full and already-resized roots") {
  val ime=B(0,80,1080,1500)
  expect(available(full,ime,full,I(0,80,0,900))==ime,"full root")
  expect(available(B(0,0,1080,1500),ime,full,I(0,80,0,900))==ime,"already resized root")
  expect(available(full,native,full,I(0,80,0,900))==ime,"stale pre-IME visible frame")
  val p=place(ime,1440,12,72,100)!!
  expect(p.bounds.bottom==1428,"visible host footer moves with IME")
  expect(place(ime,2200,12,72,100)!!.bounds.bottom==1488,"unresized footer bounded above IME")
 }
 scenario("legacy window visible frame owns system bars and IME") {
  expect(available(full,B(0,80,1080,1500),null,null)==B(0,80,1080,1500),"API27-29")
  expect(available(full,B(0,0,0,0),null,null)==full,"invalid frame ignored")
 }
 scenario("72px no-anchor reserve restores identically across keyboard toggles") {
  repeat(1000){
   val a=available(full,native,full,I(0,80,0,120))!!
   expect(place(a,null,12,72,100)!!.bounds==B(12,92,1068,2196),"restore $it")
   val ime=available(B(0,0,1080,1500),B(0,80,1080,1500),full,I(0,80,0,900))!!
   expect(place(ime,null,12,72,100)!!.bounds==B(12,92,1068,1416),"IME fallback $it")
  }
 }
 scenario("small floating window keeps nonzero screen origin and independent bounds") {
  val window=B(300,400,1100,1400);val expected=B(310,420,1090,1200)
  expect(available(window,expected,window,I(10,20,10,200))==expected,"screen-coordinate intersection")
  expect(place(expected,1140,12,72,100)!!.bounds==B(322,432,1078,1128),"window-specific footer")
 }
 scenario("extremely high footer uses safe center rather than clipping controls") {
  val p=place(native,150,12,72,100)!!
  expect(p.centered&&!p.anchored&&p.bounds==B(12,92,1068,2268),"safe center fallback")
  expect(place(native,-50,12,72,100)!!.centered,"above-window footer")
  expect(place(B(0,0,400,90),null,12,72,300)!!.bounds==B(12,12,388,78),"short fallback reduces reserve first")
 }
 scenario("one-pixel and invalid windows, negative insets and integer overflow") {
  expect(place(B(4,5,5,6),null,12,72,100)!!.bounds==B(4,5,5,6),"one pixel")
  expect(place(B(0,0,0,10),null,12,72,100)==null,"invalid placement")
  expect(available(B(0,0,0,10),null,null,null)==null,"invalid viewport")
  expect(available(full,null,full,I(-5,-5,-5,-5))==full,"negative inset")
  expect(available(full,null,full,I(Int.MAX_VALUE,Int.MAX_VALUE,Int.MAX_VALUE,Int.MAX_VALUE))==null,"overflow inset")
  expect(available(full,B(2000,3000,2100,3100),null,null)==null,"disjoint frame")
 }
 scenario("bounded content budget leaves measured shell chrome and a finite short-screen scroll body") {
  expect(bodyHeight(900,88,280)==812,"normal measured title+padding")
  expect(bodyHeight(190,88,280)==280,"short outer scroll viewport with finite inner body")
  expect(bodyHeight(1,Int.MAX_VALUE,280)==280,"tiny scroll body")
  expect(bodyHeight(Int.MAX_VALUE,0,1)==Int.MAX_VALUE,"large arithmetic")
 }
 scenario("window/anchor combinations remain bounded and deterministic") {
  for(w in listOf(1,2,12,24,100,400,1080))for(h in listOf(1,2,12,24,60,90,180,320,1000))
   for(y in listOf<Int?>(null,-50,0,30,100,250,9999)) {
    val a=B(200,300,200+w,300+h);val p=place(a,y,12,72,136)!!
    expect(p.bounds.valid&&p.bounds.left>=a.left&&p.bounds.right<=a.right&&p.bounds.top>=a.top&&p.bounds.bottom<=a.bottom,"bounded $w/$h/$y")
    expect(p==place(a,y,12,72,136),"no placement feedback $w/$h/$y")
    if(p.anchored)expect(p.bounds.bottom.toLong()<=y!!.toLong()-12,"above anchor $y")
   }
 }
 scenario("capture retains only visible exact native footer under the main content root") {
  val h=Host();val wrongWindow=h.footer(1000).apply{windowToken=Any()}
  val hidden=h.footer(1100).apply{isShown=false}
  val detached=h.footer(1200).apply{isAttachedToWindow=false}
  val zero=h.footer(1300).apply{height=0}
  val clipped=h.footer(1400).apply{visible=false}
  val real=h.footer(2200)
  val outside=ChatFooter().apply{width=1080;height=1000;screenY=100};h.decor.add(outside)
  expect(MentionDialogAnchor(h.activity).footerTopScreen()==2200,"only main-content live exact footer")
 }
 scenario("module Compose, marked overlay, and post-mount candidates never feed capture") {
  val h=Host();val real=h.footer(2200)
  val compose=ComposeView();h.root.add(compose)
  compose.add(ChatFooter().apply{width=1080;height=1600;screenY=300})
  val overlay=ViewGroup().apply{tag="Hchat:Overlay"};h.root.add(overlay)
  overlay.add(ChatFooter().apply{width=1080;height=1500;screenY=400})
  val a=MentionDialogAnchor(h.activity)
  expect(a.footerTopScreen()==2200&&compose.childReads==0&&overlay.childReads==0,"overlay branches pruned")
  h.root.add(ChatFooter().apply{width=1080;height=1700;screenY=500})
  expect(a.footerTopScreen()==2200,"no rescan after mounting")
  real.screenY=1430
  expect(a.footerTopScreen()==1430,"retained anchor follows native resize")
 }
 scenario("capture chooses largest visible native footer, then weak-scope invalidation fails closed") {
  val h=Host();h.footer(1000,300,50);val real=h.footer(2200,1080,80)
  val a=MentionDialogAnchor(h.activity)
  expect(a.footerTopScreen()==2200,"largest visible footer")
  real.isShown=false;expect(a.footerTopScreen()==null,"hidden")
  real.isShown=true;real.windowToken=Any();expect(a.footerTopScreen()==null,"foreign window")
  real.windowToken=h.decor.windowToken;h.root.remove(real);expect(a.footerTopScreen()==null,"reparented outside captured scope")
  h.root.add(real);expect(a.footerTopScreen()==2200,"same native anchor restored")
  h.decor.remove(h.root);expect(a.footerTopScreen()==null,"scope detached from original decor")
 }
 scenario("empty main content or absent footer stays fallback even if overlay adds one later") {
  val h=Host();val a=MentionDialogAnchor(h.activity);h.footer()
  expect(a.footerTopScreen()==null,"no late capture")
  val absent=Activity(Window(ViewGroup()))
  expect(MentionDialogAnchor(absent).footerTopScreen()==null,"no android content root")
 }
 println("PASS placement production policy: $scenarios scenarios, $assertions assertions; no Gradle/APK/network/device")
}}
'''


def block(text: str, declaration: str) -> str:
    start = text.index(declaration)
    # Both selected top-level declarations end at column zero, with nested braces indented.
    finish = text.index("\n}\n", start) + 2
    return text[start:finish]


LIFECYCLE = r'''package t.mma.ui.miuix
import android.app.Activity
import android.view.*
private class EffectScope {var cleanup:()->Unit={};fun onDispose(action:()->Unit){cleanup=action}}
private class Effect(val scope:EffectScope){private var closed=false;fun close(){if(!closed){closed=true;scope.cleanup()}}}
private fun DisposableEffect(a:Activity,v:View,anchor:MentionDialogAnchor,action:EffectScope.()->Unit):Effect=
 EffectScope().also{it.action()}.let(::Effect)
private class Probe {
 var viewport:Int?=null;var samples=0
 private fun mentionViewport(a:Activity,v:View,anchor:MentionDialogAnchor):Int? {samples++;return if(v.isAttachedToWindow)samples else null}
 fun bind(activity:Activity,view:View,anchor:MentionDialogAnchor):Effect {
  return EFFECT_BODY
 }
}
fun main(){
 var assertions=0
 fun expect(v:Boolean,label:String){assertions++;check(v){label}}
 val decor=ViewGroup();val activity=Activity(Window(decor));val anchor=MentionDialogAnchor(activity)
 val view=View();val probe=Probe();val old=view.viewTreeObserver
 val effect=probe.bind(activity,view,anchor)
 expect(old.layouts.size==1&&old.draws.size==1&&view.attachedListeners.size==1,"register once")
 old.layout();old.draw();expect(probe.samples==3,"global-layout and pre-draw sample live window")
 val lateLayout=old.layouts.single();val lateDraw=old.draws.single();val lateAttach=view.attachedListeners.single()
 view.detach()
 expect(old.layouts.isEmpty()&&old.draws.isEmpty()&&probe.viewport==null,"detach unregisters both listeners")
 view.viewTreeObserver=ViewTreeObserver();val replacement=view.viewTreeObserver;view.attach()
 expect(replacement.layouts.size==1&&replacement.draws.size==1&&probe.viewport!=null,"reattach registers replacement observer")
 effect.close();effect.close()
 expect(replacement.layouts.isEmpty()&&replacement.draws.isEmpty()&&view.attachedListeners.isEmpty(),"dispose removes listeners exactly once")
 val before=probe.samples;val last=probe.viewport
 lateLayout.onGlobalLayout();lateDraw.onPreDraw();lateAttach.onViewAttachedToWindow(view);lateAttach.onViewDetachedFromWindow(view)
 expect(probe.samples==before&&probe.viewport==last&&replacement.layouts.isEmpty(),"all retained callbacks inert after disposal")
 val queued=View().apply{isAttachedToWindow=false};val waiting=Probe();val pendingEffect=waiting.bind(activity,queued,anchor)
 expect(waiting.samples==0&&queued.posted.size==1&&queued.attachedListeners.size==1,"unattached initialization queued")
 val lateInitial=queued.posted.single();pendingEffect.close()
 expect(queued.posted.isEmpty()&&queued.attachedListeners.isEmpty(),"dispose cancels queued initialization")
 lateInitial.run();queued.attach()
 expect(waiting.samples==0&&queued.viewTreeObserver.layouts.isEmpty(),"late initialization inert after disposal")
 val race=View().apply{isAttachedToWindow=false};val raced=Probe();val raceEffect=raced.bind(activity,race,anchor)
 race.attach();race.posted.toList().forEach{it.run()}
 expect(race.viewTreeObserver.layouts.size==1&&race.viewTreeObserver.draws.size==1,"attach/post race deduplicates observer")
 raceEffect.close()
 println("PASS exact production DisposableEffect execution: $assertions assertions; attach/detach/replacement/dispose/late-callback/initial-post race")
}
'''


def main() -> None:
    before = SOURCE.read_bytes()
    # The extraction delimiters use LF; retain original bytes for SDK compilation + evidence.
    text = before.decode("utf-8").replace("\r\n", "\n")
    anchor = block(text, "internal class MentionDialogAnchor(")
    geometry = block(text, "internal object MentionDialogGeometry {")
    report = ROOT / "build/reports/mention-dialog-placement"
    report.mkdir(parents=True, exist_ok=True)
    fixture_dir = report / "fixtures"
    fixture_dir.mkdir(exist_ok=True)
    for name, code in FIXTURES.items():
        (fixture_dir / name).write_text(code, encoding="utf-8")
    extracted = ("package t.mma.ui.miuix\nimport android.app.Activity\nimport android.graphics.Rect\n"
                 "import android.view.View\nimport android.view.ViewGroup\nimport android.view.ViewTreeObserver\nimport java.lang.ref.WeakReference\n"
                 + anchor + "\n\n" + geometry + "\n")
    target = fixture_dir / "ProductionPlacement.kt"
    target.write_text(extracted, encoding="utf-8")
    (fixture_dir / "PlacementRegression.kt").write_text(SCENARIOS, encoding="utf-8")
    effect_start = text.index("DisposableEffect(activity, view, anchor) {")
    effect_end = text.index("\n    }", effect_start) + len("\n    }")
    effect = text[effect_start:effect_end]
    (fixture_dir / "LifecycleRegression.kt").write_text(LIFECYCLE.replace("EFFECT_BODY", effect), encoding="utf-8")
    toolchain = Path(os.environ["MENTION_TOOLCHAIN"]).resolve() if os.environ.get("MENTION_TOOLCHAIN") else sdk.discover_toolchain()
    java = toolchain / "jdk-21.0.13+9/bin" / ("java.exe" if os.name == "nt" else "java")
    lib = toolchain / "folded-kotlin"
    stdlib = next(lib.glob("kotlin-stdlib-*.jar"))
    jar = report / "placement-fixtures.jar"
    commands = {
        "fixture-compile": [str(java), "-Dfile.encoding=UTF-8", "-cp", str(lib / "*"),
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-nowarn",
            "-classpath", str(stdlib), "-d", str(jar), *map(str, fixture_dir.glob("*.kt"))],
        "fixture-execute": [str(java), "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join((str(jar), str(stdlib))),
            "t.mma.ui.miuix.PlacementRegressionKt"],
        "lifecycle-execute": [str(java), "-Dfile.encoding=UTF-8", "-cp", os.pathsep.join((str(jar), str(stdlib))),
            "t.mma.ui.miuix.LifecycleRegressionKt"],
    }
    evidence = {"production_source": str(SOURCE.relative_to(ROOT)),
        "source_sha256_before": hashlib.sha256(before).hexdigest(),
        "extracted_bodies_unchanged": True, "fixture_kind": "explicit deterministic Android capture doubles + exact production geometry",
        "gradle_invoked": False, "network_downloads": False, "device_tested": False,
        "commands": commands}
    try:
        for name, command in commands.items():
            result = subprocess.run(command, cwd=ROOT, capture_output=True, encoding="utf-8", errors="replace", timeout=90)
            log = result.stdout + result.stderr
            (report / f"{name}.log").write_text(log, encoding="utf-8")
            print(log, end="", flush=True)
            evidence[name + "_exit_code"] = result.returncode
            result.check_returncode()
        # The complete helper is compiled separately: no Android/Compose stubs in this invocation.
        sdk_report = report / "sdk"
        sdk_report.mkdir(exist_ok=True)
        real_java, compiler_lib, version, plugin, classpath = mention_sdk.dependencies(toolchain, sdk_report)
        production = sdk_report / SOURCE.name
        production.write_bytes(before)
        output = sdk_report / "mention-placement.jar"
        args = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-Xplugin=" + str(plugin),
                "-classpath", os.pathsep.join(map(str, classpath)), "-d", str(output), str(production)]
        argfile = sdk_report / "compiler.args"
        argfile.write_text("\n".join(sdk.arg_quote(value) for value in args) + "\n", encoding="utf-8")
        command = [str(real_java), "-Xmx768m", "-Dfile.encoding=UTF-8", "-cp", str(compiler_lib / "*"),
                   "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)]
        evidence["full_helper_sdk_command"] = command
        result = subprocess.run(command, cwd=ROOT, capture_output=True, encoding="utf-8", errors="replace", timeout=120)
        log = result.stdout + result.stderr
        (sdk_report / "compiler.log").write_text(log, encoding="utf-8")
        print(log, end="", flush=True)
        evidence["full_helper_sdk_exit_code"] = result.returncode
        evidence["real_cached_classpath_entries"] = len(classpath)
        evidence["kotlin_version"] = version
        result.check_returncode()
        print(f"PASS complete unmodified helper + real SDK36/Compose/Miuix/Compose compiler; {len(classpath)} cached entries", flush=True)
        # Source contracts supplement, rather than replace, the executed effect/capture policies.
        requirements = {
            "captured footer is weak and no runtime rescanning": "WeakReference(capture(scope.get(), decor.get()))" in text and text.count("capture(scope.get()") == 1,
            "DisposableEffect late callbacks and observer/attach cleanup": all(value in text for value in (
                "DisposableEffect(activity, view, anchor)", "disposed = true", "if (!disposed)",
                "removeCallbacks(initial)", "removeOnAttachStateChangeListener(attached)",
                "removeOnGlobalLayoutListener(globalLayout)", "removeOnPreDrawListener(preDraw)")),
            "pre-draw follows screen origin and footer movement": "addOnPreDrawListener(preDraw)" in text and "current.windowOrigin + local" in text,
            "finite surface and body scroll areas": ".heightIn(max = with(density) { region.height.toDp() })" in text and ".verticalScroll(rememberScrollState())" in text and "LocalMentionDialogMaxHeight provides" in text,
            "shell title is actually measured": ".onSizeChanged { titleHeight = it.height }" in text,
            "window insets have SDK30 gate": "Build.VERSION.SDK_INT >= 30" in text and "currentWindowMetrics" in text and "WindowInsets.Type.ime()" in text,
            "placement leaves host input mode and insets untouched": all(value not in text for value in (
                "setSoftInputMode", "setOnApplyWindowInsetsListener", "translationY", ".imePadding()", ".navigationBarsPadding()", "WindowDialog(")),
        }
        for name, ok in requirements.items():
            if not ok:
                raise AssertionError(name)
            print("PASS source wiring: " + name, flush=True)
        evidence["source_wiring_checks"] = list(requirements)
    finally:
        after = SOURCE.read_bytes()
        evidence["source_sha256_after"] = hashlib.sha256(after).hexdigest()
        evidence["production_source_unchanged"] = before == after
        (report / "result.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if before != SOURCE.read_bytes():
        raise AssertionError("Production source changed during verification")
    print(f"Evidence: {report}", flush=True)


if __name__ == "__main__":
    main()
