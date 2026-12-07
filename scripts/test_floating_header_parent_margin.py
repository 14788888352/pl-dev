"""Extract and execute the production margin helper over realistic root/parent geometry."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = (root / "app/src/main/java/t/mma/hooks/items/floatingchat/ChatHeaderMount.kt").read_text()
start = source.index("    private fun floatingHeaderTopMargin(")
end = source.index("    private fun statisticsEnabled()", start)
helper = source[start:end].replace("private fun ", "fun ")
libs = Path("/tmp/pl-kotlin-libs")
stdlib = next(libs.glob("kotlin-stdlib-[0-9]*.jar"))
fixture = '''
open class View(var screenY: Int = 0) {
    var rootWindowInsets: Int? = null
    var scrollY: Int = 0
    var paddingTop: Int = 0
    var parent: View? = null
    val rootView: View get() = parent?.rootView ?: this
    fun getLocationOnScreen(out: IntArray) { out[1] = screenY }
}
class ViewGroup(screenY: Int = 0) : View(screenY)
class Runtime {
    fun statusBarInset(view: View) = view.rootWindowInsets ?: 0
    fun dp(value: Int) = value
    val TOP_GAP_DP = 4
HELPER
}
fun main() {
    val r = Runtime()
    val root = ViewGroup(70).apply { rootWindowInsets = 24 }
    val parent = ViewGroup(100).apply { paddingTop = 20; scrollY = 3; this.parent = root }
    val layout = View(70).apply { rootWindowInsets = 31; this.parent = root }
    check(r.floatingHeaderTopMargin(layout, parent) == 0) // local coordinate is negative; clamp avoids moving header below screen
    parent.screenY = 70; parent.paddingTop = 0; parent.scrollY = 0
    check(r.floatingHeaderTopMargin(layout, parent) == 28) // nonzero root origin is included
    // Missing root inset falls back to current chat layout inset.
    root.rootWindowInsets = null
    check(r.floatingHeaderTopMargin(layout, parent) == 35)
    // Present root with consumed (zero) inset must not use stale layout inset (140).
    root.rootWindowInsets = 0; layout.rootWindowInsets = 140
    check(r.floatingHeaderTopMargin(layout, parent) == 4)
    // Redispatched live root inset is read on every call, no stale cache.
    root.rootWindowInsets = 24
    check(r.floatingHeaderTopMargin(layout, parent) == 28)
    root.rootWindowInsets = 35
    check(r.floatingHeaderTopMargin(layout, parent) == 39)
    repeat(1000) { check(r.floatingHeaderTopMargin(layout, parent) == 39) }
    println("PASS: production helper root origin, missing/consumed inset, parent padding/scroll, live redispatch, 1000 stable calls")
}
'''.replace("HELPER", helper)
with tempfile.TemporaryDirectory() as temp:
    folder = Path(temp)
    kt = folder / "Test.kt"
    kt.write_text(fixture)
    jar = folder / "test.jar"
    subprocess.run(["java", "-Xmx512m", "-cp", ":".join(map(str, libs.glob("*.jar"))),
                    "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                    "-classpath", str(stdlib), "-d", str(jar), str(kt)], check=True)
    subprocess.run(["java", "-cp", f"{jar}:{stdlib}", "TestKt"], check=True)
