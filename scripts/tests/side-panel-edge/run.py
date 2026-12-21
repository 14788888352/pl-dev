"""Legacy edge entry: execute the actual replacement 1970 gesture and host suites.

The fixed 72dp overlay/old edge-only policy was removed from production. Keep
tap, vertical, short drag, reopen and disabled coverage using its current API.
"""
from pathlib import Path
import os
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'scripts'))
from test_sidebar_weather_refresh import kotlin_toolchain, regression_environment, run_production_suite


TEST = '''package t.mma.hooks.items.homesidepanel
import kotlin.math.abs
fun near(a:Float,b:Float) {check(abs(a-b)<.0001f) {"$a != $b"}}
fun main() {
 val g=SidePanelEdgeGesture()
 g.onDown(10f,200f,1000f,0);check(g.isTracking)
 check(g.onMove(12f,202f,10)==SidePanelGestureDecision.TRACKING)
 check(g.onUp()==0f && !g.isTracking)
 check(g.onMove(500f,200f,20)==SidePanelGestureDecision.PASS)
 g.onDown(10f,200f,1000f,0)
 check(g.onMove(12f,240f,10)==SidePanelGestureDecision.PASS)
 check(g.onMove(900f,241f,20)==SidePanelGestureDecision.PASS)
 g.close();g.onDown(10f,200f,1000f,0)
 check(g.onMove(-5f,200f,10)==SidePanelGestureDecision.PASS)
 check(g.onMove(900f,200f,20)==SidePanelGestureDecision.PASS)
 // Unlike the removed edge view, the new native-pager stream may start anywhere on home.
 g.close();g.onDown(600f,200f,1000f,0)
 check(g.onMove(1000f,202f,1000)==SidePanelGestureDecision.CONSUME)
 near(g.progress,400f/840f);check(g.onCancel()==1f)
 g.onDown(700f,200f,1000f,0)
 check(g.onMove(0f,200f,1000)==SidePanelGestureDecision.CONSUME)
 check(g.onCancel()==0f)
 g.onDown(200f,100f,1000f,0)
 check(g.onMove(400f,100f,100)==SidePanelGestureDecision.CONSUME)
 check(g.onUp()==1f) // Velocity projection opens an otherwise short drag.
 g.close();g.setSelectedTab(-1);g.onDown(10f,200f,1000f,0)
 check(!g.isTracking && g.onMove(900f,200f,10)==SidePanelGestureDecision.PASS)
 g.setSelectedTab(0);g.onDown(10f,200f,1000f,0)
 check(g.onMove(20f,200f,1000)==SidePanelGestureDecision.CONSUME)
 check(g.onCancel()==0f)
 repeat(1000) {g.onDown(5f,5f,1000f,0);check(g.onMove(6f,6f,10)==SidePanelGestureDecision.TRACKING);check(g.onCancel()==0f)}
 val threshold=SidePanelEdgeGesture(SidePanelGestureConfig(drawerWidthFraction=1f,velocityProjectionMs=0f))
 threshold.onDown(0f,0f,1000f,0);threshold.onMove(379f,0f,1000);check(threshold.onUp()==0f)
 threshold.onDown(0f,0f,1000f,0);threshold.onMove(380f,0f,1000);check(threshold.onUp()==1f)
 threshold.snapTo(-1f);check(threshold.progress==0f);threshold.snapTo(2f);check(threshold.progress==1f)
 threshold.setSelectedTab(2);check(threshold.progress==0f)
 val scaled=SidePanelEdgeGesture(SidePanelGestureConfig(touchSlopPx=30f))
 scaled.onDown(116.71875f,1536.3867f,1080f,0)
 check(scaled.onMove(116.71875f,1536.3867f,10)==SidePanelGestureDecision.TRACKING)
 check(scaled.onMove(960.46875f,1571.4258f,100)==SidePanelGestureDecision.CONSUME)
 check(scaled.onCancel()==1f)
 scaled.close();scaled.onDown(116.71875f,1536.3867f,1080f,0)
 check(scaled.onMove(120f,1600f,10)==SidePanelGestureDecision.PASS)
 check(scaled.onMove(960f,1601f,20)==SidePanelGestureDecision.PASS)
 println("PASS production 1970 gesture: tap/jitter/vertical/left pass-through, whole-home drag, reverse close, short/threshold/fling, tab gate, repeated cancel, density slop")
}
'''


def main():
    libs, java = kotlin_toolchain()
    std = next(libs.glob('kotlin-stdlib-[0-9]*.jar'))
    env = regression_environment()
    with tempfile.TemporaryDirectory(prefix='side-panel-edge-', dir=env['HCHAT_TEST_TMP']) as directory:
        work = Path(directory)
        test = work / 'Test.kt'
        test.write_text(TEST, encoding='utf-8')
        output = work / 'test.jar'
        source = ROOT / 'app/src/main/java/t/mma/hooks/items/homesidepanel/SidePanelEdgeGesture.kt'
        subprocess.run([java, '-Dfile.encoding=UTF-8', '-Xmx256m', '-cp', str(libs / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-nowarn', '-no-stdlib', '-no-reflect',
                        '-classpath', str(std), '-d', str(output), str(source), str(test)],
                       env=env, check=True, timeout=75)
        subprocess.run([java, '-Dfile.encoding=UTF-8', '-cp', os.pathsep.join(map(str, (output, std))),
                        't.mma.hooks.items.homesidepanel.TestKt'], env=env, check=True, timeout=15)
    feature = (ROOT / 'app/src/main/java/t/mma/hooks/items/homesidepanel/HomeSidePanelFeature.kt').read_text(encoding='utf-8')
    assert 'CATEGORY_PRACTICAL' in feature and 'CATEGORY_ENHANCE' not in feature
    run_production_suite('test_home_side_panel_1970.py')
    print('PASS legacy edge entry now exercises replacement production gesture + real Host/Drawer arbitration/lifecycle')


if __name__ == '__main__':
    main()
