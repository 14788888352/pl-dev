"""Execute the unchanged half-screen dialog size/Back/retry policy on the JVM.

No Gradle or downloads. The production pure size object and dialog callbacks are
extracted verbatim, not translated into Python. Compose/Android window plumbing
is checked structurally and compiled by check_branch_authors_sdk.py separately.
Native measurement, input dispatch and screenshots remain device boundaries.
"""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import tempfile
sys.dont_write_bytecode = True
import test_branch_authors_ui as extraction
import check_native_jump_bar_sdk as tools
import check_voice_panel_ui_sdk as sdk
ROOT = Path(__file__).resolve().parents[1]
UI = ROOT / 'app/src/main/java/t/mma/ui/miuix'
DIALOG = UI / 'BranchAuthorsDialog.kt'
VIEW = UI / 'BranchAuthorsView.kt'
HARNESS = r'''
private var assertions=0
private fun verify(value:Boolean,message:String) { assertions++;check(value){message} }
private fun near(a:Float,b:Float)=kotlin.math.abs(a-b)<.001f
private class Surface(var layer:Boolean=false) {
    var backCalls=0
    fun handleBack():Boolean {backCalls++;if(!layer)return false;layer=false;return true}
}
private class Binding { var onRetry:()->Unit={} }
fun main() {
    for((w,h,ew,eh) in listOf(
        listOf(420f,900f,384f,403.2f),listOf(360f,800f,324f,340.2f),
        listOf(800f,360f,188.57144f,198f),listOf(1264f/3f,2600f/3f,385.33334f,404.6f))) {
        val size=BranchAuthorsDialogSizePolicy.fit(w,h)
        verify(near(size.widthDp,ew)&&near(size.heightDp,eh),"reference card dimensions")
    }
    val random=java.util.Random(91)
    repeat(25000) {
        val w=random.nextFloat()*4999f+1f;val h=random.nextFloat()*4999f+1f
        val s=BranchAuthorsDialogSizePolicy.fit(w,h)
        verify(s.widthDp.isFinite()&&s.heightDp.isFinite()&&s.widthDp>0&&s.heightDp>0,"finite positive card")
        verify(s.widthDp<=w && s.widthDp<=420f && s.heightDp<=h*.55f+.001f,"half-screen bounded card")
        val inset=kotlin.math.min(18f,w*.1f)
        verify(s.widthDp<=w-inset*2+.001f,"outside setting margins remain visible")
        verify(s.heightDp<=s.widthDp*1.05f+.001f,"near-square card")
        if(w>h)verify(near(s.heightDp,s.widthDp*1.05f),"landscape keeps compact ratio")
    }
    for(w in listOf(Float.MAX_VALUE,Float.MIN_VALUE,1e-35f,1e30f))for(h in listOf(Float.MAX_VALUE,Float.MIN_VALUE,1e-35f,1e30f)) {
        val s=BranchAuthorsDialogSizePolicy.fit(w,h)
        verify(s.widthDp.isFinite()&&s.heightDp.isFinite()&&s.widthDp>=0&&s.heightDp>=0,"finite extreme card")
        verify(s.widthDp<=w&&s.heightDp<=h,"extreme card inside window")
    }
    for(bad in listOf(0f,-1f,Float.NaN,Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY)) {
        for((w,h) in listOf(bad to 800f,420f to bad)) {
            val s=BranchAuthorsDialogSizePolicy.fit(w,h)
            verify(s.widthDp==0f&&s.heightDp==0f,"invalid constraints produce zero card")
        }
    }
    var surface:Surface?=Surface(true);var exits=0;val onDismiss={exits++}
    DISMISS_CALLBACK
    dismissLayerOrDialog()
    verify(!surface!!.layer && exits==0,"outside/back closes layer before dialog")
    dismissLayerOrDialog();verify(exits==1,"outside/back closes wall after layer")
    surface=null;dismissLayerOrDialog();verify(exits==2,"early Back closes pending dialog")
    val view=Binding();var failed=false;var members:List<String>?=listOf("old");var loadAttempt=0L
    RETRY_CALLBACK
    view.onRetry();verify(loadAttempt==0L&&members!=null,"loading cannot enqueue retry")
    failed=true;view.onRetry()
    verify(!failed&&members==null&&loadAttempt==1L,"error retry resets state and advances effect key")
    view.onRetry();verify(loadAttempt==1L,"rapid retry cannot enqueue duplicate effect")
    println("PASS half-screen policy: $assertions assertions; 25000 windows, extremes, verbatim Back and retry callbacks")
}
'''

def sha(path):return hashlib.sha256(path.read_bytes()).hexdigest()

def fragments(dialog, evidence):
    size=extraction.extract(dialog,'internal object BranchAuthorsDialogSizePolicy {',evidence,DIALOG.name,complete=dialog)
    dismiss=extraction.extract(dialog,'val dismissLayerOrDialog =',evidence,DIALOG.name,complete=dialog)
    retry=extraction.extract(dialog,'view.onRetry =',evidence,DIALOG.name,complete=dialog)
    return size,dismiss,retry

def window_contract(dialog,view):
    assert 'dismissOnClickOutside = true' in dialog
    assert 'onDismissRequest = dismissLayerOrDialog' in dialog
    assert 'onClick = dismissLayerOrDialog' in dialog
    assert 'view.onExit = dismissLayerOrDialog' in dialog
    assert 'window?.setDimAmount(.55f)' in dialog
    assert 'ColorDrawable(android.graphics.Color.TRANSPARENT)' in dialog
    assert 'LaunchedEffect(application, loadAttempt)' in dialog
    assert 'runInterruptible(Dispatchers.IO) { BranchAuthorCatalog.load(application) }' in dialog
    android_view=dialog.split('AndroidView(',1)[1]
    assert 'modifier = Modifier.size(cardSize.widthDp.dp, cardSize.heightDp.dp)' in android_view
    assert 'modifier = Modifier.fillMaxSize()' not in android_view
    assert 'contentAlignment = Alignment.Center' in dialog
    wall=view.split('private class HeartWall',1)[1].split('private fun drawPortrait',1)[0]
    assert 'drawPath' not in wall and 'drawRoundRect' not in wall and 'private val heart' not in wall
    assert 'background = rounded(0xFF09090B.toInt(), 0xFF37333B.toInt(), 22f)' in view
    assert 'clipToOutline = true' in view
    assert 'View.MeasureSpec.AT_MOST' in view
    assert '点击头像查看昵称 · 双指缩放' in view

def execute(run,dialog,java,jars,classpath):
    run.mkdir(parents=True)
    evidence=[];size,dismiss,retry=fragments(dialog,evidence)
    harness=HARNESS.replace('DISMISS_CALLBACK',dismiss).replace('RETRY_CALLBACK',retry)
    source=run/'HalfDialogHarness.kt'
    source.write_text('package t.mma.ui.miuix\nimport kotlin.math.min\n'+size+'\n'+harness,encoding='utf-8')
    output=run/'classes';output.mkdir()
    options=['-jvm-target','17','-no-stdlib','-no-reflect','-nowarn','-classpath',classpath,'-d',str(output),str(source)]
    argfile=run/'compiler.args';argfile.write_text('\n'.join(sdk.arg_quote(x) for x in options),encoding='utf-8')
    command=[str(java),'-Xmx384m','-cp',os.pathsep.join(map(str,jars)),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','@'+str(argfile)]
    compiled=tools.run_logged(command,run/'compiler.log',90)
    cmd=[str(java),'-Xmx384m','-cp',os.pathsep.join((str(output),classpath)),'t.mma.ui.miuix.HalfDialogHarnessKt']
    runtime=tools.run_logged(cmd,run/'runtime.log',90) if compiled==0 else None
    text=(run/'runtime.log').read_text(encoding='utf-8',errors='replace') if (run/'runtime.log').exists() else ''
    count=re.search(r'PASS half-screen policy: (\d+) assertions',text)
    (run/'extraction.json').write_text(json.dumps(evidence,ensure_ascii=False,indent=2),encoding='utf-8')
    return dict(compile_exit_code=compiled,runtime_exit_code=runtime,assertions=int(count[1]) if count else None,run_dir=str(run),extracted_fragments=evidence,compile_command=command,runtime_command=cmd)

def main():
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--report-dir',type=Path,default=ROOT.parent/'branch-author-dialog');args=parser.parse_args()
    report=args.report_dir.resolve()
    if report==ROOT or ROOT in report.parents:parser.error('Report must stay outside repository')
    report.mkdir(parents=True,exist_ok=True);run=Path(tempfile.mkdtemp(prefix='run-',dir=report))
    before={p.name:sha(p) for p in (DIALOG,VIEW)};dialog=DIALOG.read_text(encoding='utf-8');view=VIEW.read_text(encoding='utf-8')
    window_contract(dialog,view)
    tc=tools.existing_toolchains(None);java,_=tools.discover_jdk(tc);jars,_,version,stdlib,annotations=tools.discover_compiler(tc);classpath=os.pathsep.join(map(str,(stdlib,annotations)))
    baseline=execute(run/'baseline',dialog,java,jars,classpath)
    code=baseline['compile_exit_code'] or baseline['runtime_exit_code'] or 0;controls=[]
    if code==0:
        for name,old,new,expected in (
            ('restore-fullscreen','return CardSize(width, height)','return CardSize(availableWidthDp, availableHeightDp)','reference card dimensions'),
            ('skip-layer-dismiss','val dismissLayerOrDialog = { if (surface?.handleBack() != true) onDismiss() }','val dismissLayerOrDialog = { onDismiss() }','outside/back closes layer before dialog')):
            assert dialog.count(old)==1;result=execute(run/name,dialog.replace(old,new,1),java,jars,classpath)
            text=(Path(result['run_dir'])/'runtime.log').read_text(encoding='utf-8',errors='replace')
            result.update(name=name,expected_assertion=expected,expected_assertion_failed=result['compile_exit_code']==0 and result['runtime_exit_code'] not in (None,0) and expected in text)
            controls.append(result)
        if not all(x['expected_assertion_failed'] for x in controls):code=1
    after={p.name:sha(p) for p in (DIALOG,VIEW)}
    if before!=after:code=2
    result=dict(status='passed' if code==0 else 'failed',exit_code=code,source_sha256_before=before,source_sha256_after=after,production_unchanged=before==after,baseline=baseline,negative_controls=controls,window_contract_passed=True,kotlin_version=version,real_android_window_dispatch=False,device_tested=False,gradle_invoked=False,network_downloads=False)
    (report/'result.json').write_text(json.dumps(result,ensure_ascii=False,indent=2),encoding='utf-8');print(f'Evidence: {report / "result.json"}');return code
if __name__=='__main__':raise SystemExit(main())
