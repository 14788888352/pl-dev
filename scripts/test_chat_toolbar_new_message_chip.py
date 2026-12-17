#!/usr/bin/env python3
"""Run the real production quote coordinator against deterministic Android boundary doubles.

Uses an existing JDK/Kotlin compiler (JAVA/JAVA_HOME, KOTLIN_LIB_DIR, an ancestor
.toolchain, or /tmp/pl-kotlin-libs). No Gradle, downloads, APK or device execution.
--negative-controls also compiles temporary regressions and requires behavioral failures.
"""
from pathlib import Path
import argparse
import hashlib
import os
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/items/chattoolbar/ChatToolbarNewMessagePosition.kt"

STUBS = {
    "Package.kt": '''package android.content.pm
class Info { var versionName = "8.0.78"; var longVersionCode = 3180L; val versionCode = 3180 }
class PackageManager { val info = Info(); fun getPackageInfo(name: String, flags: Int) = info }
''',
    "Os.kt": '''package android.os
object Build { object VERSION { const val SDK_INT = 36 } }
''',
    "Context.kt": '''package android.content
class Context { val packageName = "com.tencent.mm"; val packageManager = android.content.pm.PackageManager() }
''',
    "Resources.kt": '''package android.content.res
class Metrics { var density = 1f }
class Resources {
    val displayMetrics = Metrics()
    val ids = mutableMapOf("bki" to 1, "bm2" to 2, "bm4" to 3, "ssr" to 4)
    val queries = mutableListOf<String>()
    fun getIdentifier(name: String, type: String, pkg: String): Int {
        queries += name
        return ids[name] ?: 0
    }
}
''',
    "View.kt": '''package android.view
import android.content.Context
import android.content.res.Resources
import kotlin.math.roundToInt
open class View {
    var parent: View? = null
    val context = Context()
    val resources = Resources()
    var id = 0
    var isShown = true
    var height = 20
    var width = 80
    var top = 0
    var left = 0
    var writes = 0
    var translationY = 0f
        set(value) { field = value; writes++ }
    var layoutParams: Any = android.widget.FrameLayout.LayoutParams()
    val viewTreeObserver = ViewTreeObserver()
    val findQueries = mutableListOf<Int>()
    var locations = 0
    var throwOnLocation = false
    var clickListener: (() -> Unit)? = null
    var unreadCount = 6
    var animation: Any? = null
    var animationStarts = 0
    var animationClears = 0
    fun startAnimation(value: Any) { animation = value; animationStarts++ }
    fun clearAnimation() { animation = null; animationClears++ }
    fun performClick() { clickListener?.invoke() }
    open fun <T: View> findViewById(id: Int): T? {
        findQueries += id
        return if (this.id == id) this as T else null
    }
    fun getLocationOnScreen(out: IntArray) {
        check(!throwOnLocation) { "synthetic coordinate failure" }
        locations++
        var x = left.toFloat()
        var y = top + translationY
        var node = parent
        while (node != null) {
            x += node.left
            y += node.top + node.translationY
            node = node.parent
        }
        out[0] = x.roundToInt()
        out[1] = y.roundToInt()
    }
}
open class ViewGroup: View() {
    val children = mutableListOf<View>()
    val childCount get() = children.size
    fun add(view: View) { children += view; view.parent = this }
    fun remove(view: View) { children.remove(view); view.parent = null }
    override fun <T: View> findViewById(id: Int): T? {
        findQueries += id
        if (this.id == id) return this as T
        for (view in children) view.findViewById<T>(id)?.let { return it }
        return null
    }
}
object Gravity { const val BOTTOM = 80; const val TOP = 48; const val VERTICAL_GRAVITY_MASK = 112 }
class ViewTreeObserver {
    var isAlive = true
    val listeners = mutableListOf<OnPreDrawListener>()
    fun interface OnPreDrawListener { fun onPreDraw(): Boolean }
    fun addOnPreDrawListener(listener: OnPreDrawListener) { listeners += listener }
    fun removeOnPreDrawListener(listener: OnPreDrawListener) { listeners -= listener }
    fun frame() { listeners.toList().forEach { check(it.onPreDraw()) } }
}
''',
    "Frame.kt": '''package android.widget
class FrameLayout { class LayoutParams(var gravity: Int = 80, var bottomMargin: Int = 24) }
''',
    "Native.kt": '''package com.tencent.mm.pluginsdk.ui.chat
class ChattingUILayout: android.view.ViewGroup()
class ChattingContent: android.view.ViewGroup()
''',
    "Test.kt": '''package t.mma.hooks.items.chattoolbar
import android.view.*
import android.widget.FrameLayout
import com.tencent.mm.pluginsdk.ui.chat.*
import kotlin.math.abs

private fun expect(value: Boolean, label: String) { check(value) { label } }
private fun near(actual: Float, expected: Float, label: String) {
    expect(abs(actual - expected) < 0.001f, "$label: expected=$expected actual=$actual")
}
private class Fixture(historyResource: Boolean = true, toolbarShown: Boolean = true) {
    val root = ChattingUILayout()
    val content = ChattingContent().apply { id = 1; height = 900; width = 1000 }
    val footer = ViewGroup().apply { top = 700; height = 500; width = 1000 }
    val toolbar = View().apply { top = 0; width = 900; height = 55; isShown = toolbarShown }
    val input = View().apply { id = 4; top = 55; height = 60; width = 900 }
    val quote = View().apply { id = 2; left = 700; top = 765; height = 40; width = 180 }
    val history = View().apply {
        id = 3; left = 700; top = 780; height = 40; width = 180
        translationY = 6.25f; writes = 0
    }
    val errors = mutableListOf<Throwable>()
    val owner = ChatToolbarNewMessagePosition(footer, toolbar) { errors += it }
    init {
        if (!historyResource) root.resources.ids.remove("bm4")
        root.add(content); root.add(footer)
        footer.add(input); footer.add(toolbar)
        content.add(quote); content.add(history)
    }
    fun frame() { footer.viewTreeObserver.frame(); expect(errors.isEmpty(), "coordinator error: $errors") }
    fun bottom(view: View): Float {
        val position = IntArray(2); view.getLocationOnScreen(position)
        return position[1] + view.height.toFloat()
    }
}

private fun historyNative() {
    for (toolbarShown in listOf(true, false)) {
        val f = Fixture(toolbarShown = toolbarShown)
        var clicks = 0
        val listener = { clicks++; Unit }
        val animation = Any()
        f.history.clickListener = listener
        f.history.startAnimation(animation)
        val params = f.history.layoutParams as FrameLayout.LayoutParams
        val starts = f.history.animationStarts
        f.owner.attach(); f.owner.attach()
        expect(f.footer.viewTreeObserver.listeners.size == 1, "one observer after repeated attach")
        f.frame()
        expect(f.history.writes == 0, "history translation writes: original bottom hint must stay native")
        expect(f.quote.translationY < 0f, "quote still receives actual production positioning")
        expect(3 !in f.content.findQueries, "history must never be selected by the coordinator")
        expect("bm4" !in f.root.resources.queries, "history resource must never be resolved")
        for (gravity in listOf(Gravity.TOP, Gravity.BOTTOM)) {
            params.gravity = gravity
            for (shown in listOf(false, true)) {
                f.history.isShown = shown
                for (nativeTranslation in listOf(-80f, 0f, 7.25f, 40f)) {
                    f.history.translationY = nativeTranslation // simulate the native animation/property owner
                    val writes = f.history.writes
                    repeat(50) { f.frame() }
                    near(f.history.translationY, nativeTranslation, "history native animation translation")
                    expect(f.history.writes == writes, "history translation writes during native animation")
                    expect(f.history.parent === f.content, "history native parent")
                    expect(f.history.layoutParams === params && params.gravity == gravity && params.bottomMargin == 24, "history native layout params")
                    expect(f.history.clickListener === listener, "history click listener identity")
                    expect(f.history.animation === animation && f.history.animationStarts == starts && f.history.animationClears == 0, "history animation identity")
                    expect(f.history.unreadCount == 6, "history native unread count")
                }
            }
        }
        f.history.performClick(); expect(clicks == 1, "original native click remains callable")
        f.toolbar.isShown = !toolbarShown
        f.footer.top = 500; f.input.top = 0
        val writes = f.history.writes
        f.frame(); f.footer.isShown = false; f.frame(); f.owner.close(); f.owner.close()
        expect(f.history.writes == writes, "history untouched during keyboard/hide/close")
        expect(f.history.locations == 0, "history must never be measured for module positioning")
        expect(f.footer.viewTreeObserver.listeners.isEmpty(), "observer released")
    }
    println("PASS history-native: unselected, zero coordinator translation writes; native gravity/visibility/property-animation/click/count state retained, toolbar ON and OFF")
}

private fun historyResourceOptional() {
    val f = Fixture(historyResource = false)
    f.owner.attach()
    expect(f.footer.viewTreeObserver.listeners.size == 1, "quote must attach without history resource")
    f.frame()
    near(f.bottom(f.quote), 692f, "quote geometry with missing history resource")
    expect("bm4" !in f.root.resources.queries && 3 !in f.content.findQueries, "history resource/target independence")
    f.owner.close()
    println("PASS history-resource-optional: real attach/update works when history resource is absent")
}

private fun quoteGeometry() {
    val f = Fixture(); f.owner.attach(); f.frame()
    near(f.bottom(f.quote), 692f, "quote above toolbar and footer")
    val first = f.quote.translationY; val writes = f.quote.writes
    repeat(5000) { f.frame(); near(f.quote.translationY, first, "stable quote") }
    expect(f.quote.writes == writes, "stable frames avoid redundant writes")
    f.quote.top = 735; f.frame(); near(f.bottom(f.quote), 692f, "native quote position rewrite")
    f.toolbar.top = -100; f.frame(); near(f.bottom(f.quote), 592f, "toolbar top change")
    f.footer.resources.displayMetrics.density = 2f
    f.frame(); near(f.bottom(f.quote), 584f, "8dp spacing at density two")
    f.quote.top = 400; f.frame(); near(f.quote.translationY, 0f, "already safe quote remains native")
    f.quote.top = 765; f.toolbar.isShown = false; f.frame()
    near(f.bottom(f.quote), 684f, "toolbar OFF keeps quote outside whole footer hit rectangle")
    f.footer.top = 500; f.input.top = 0; f.frame()
    near(f.bottom(f.quote), 484f, "keyboard/input-row movement")
    f.content.height = 450; f.frame(); near(f.bottom(f.quote), 434f, "content bottom clamp")
    f.content.top = 480; f.content.height = 900; f.frame()
    near(f.quote.translationY, 0f, "insufficient parent space restores native baseline")
    f.content.top = 0; f.content.height = 900
    (f.quote.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.TOP
    f.frame(); near(f.quote.translationY, 0f, "top quote stays native")
    (f.quote.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.BOTTOM
    f.frame(); expect(f.quote.translationY < 0f, "bottom quote resumes")
    f.quote.isShown = false; f.frame(); near(f.quote.translationY, 0f, "hidden quote restored")
    f.quote.isShown = true; f.quote.width = 0; f.frame(); near(f.quote.translationY, 0f, "zero width quote restored")
    f.quote.width = 180; f.frame(); f.footer.isShown = false; f.frame()
    near(f.quote.translationY, 0f, "hidden footer restores quote")
    f.owner.close()
    println("PASS quote-geometry: actual production update, 5000 stable frames, toolbar/input/keyboard/density/content bounds and native top/hidden states")
}

private fun ownershipAndReplacement() {
    val f = Fixture(); f.quote.translationY = .25f
    f.owner.attach(); f.frame()
    val fractional = f.quote.translationY; val writes = f.quote.writes
    repeat(5000) { f.frame(); near(f.quote.translationY, fractional, "fractional stability") }
    expect(f.quote.writes == writes, "fractional stable writes")
    f.owner.close(); near(f.quote.translationY, .25f, "fractional baseline restored")
    f.owner.attach(); f.frame(); f.quote.translationY = 7f
    f.owner.close(); near(f.quote.translationY, 7f, "unexpected native translation wins close")
    f.owner.attach(); f.frame(); f.quote.translationY = 9f; f.frame()
    f.owner.close(); near(f.quote.translationY, 9f, "native translation change becomes new baseline")
    f.quote.translationY = 0f; f.owner.attach(); f.frame()
    f.content.remove(f.quote)
    val replacement = View().apply { id = 2; top = 800; height = 40; width = 180 }
    f.content.add(replacement) // same child count: parent-identity change must invalidate cached target
    f.frame()
    near(f.quote.translationY, 0f, "old quote restored on replacement")
    near(f.bottom(replacement), 692f, "replacement quote gets production positioning")
    f.owner.close(); near(replacement.translationY, 0f, "replacement restored on close")
    expect(f.history.writes == 0, "replacement/cleanup never touches history")
    f.owner.attach(); f.frame(); replacement.throwOnLocation = true
    f.footer.viewTreeObserver.frame()
    expect(f.errors.size == 1 && f.footer.viewTreeObserver.listeners.isEmpty(), "error removes observer")
    near(replacement.translationY, 0f, "error restores owned quote")
    f.owner.close()
    println("PASS quote-ownership: 5000 fractional stable frames, host writes retained, equal-count replacement, cleanup and exception path")
}

private fun compatibilityGuards() {
    for (name in listOf("bki", "ssr", "bm2")) {
        val f = Fixture(); f.root.resources.ids.remove(name); f.owner.attach()
        expect(f.footer.viewTreeObserver.listeners.isEmpty(), "required quote resource guard: $name")
    }
    for ((version, code) in listOf("8.0.77" to 3180L, "8.0.78" to 3181L)) {
        val f = Fixture(); f.footer.context.packageManager.info.versionName = version
        f.footer.context.packageManager.info.longVersionCode = code; f.owner.attach()
        expect(f.footer.viewTreeObserver.listeners.isEmpty(), "host version guard")
    }
    val f = Fixture(); f.root.remove(f.content)
    f.root.add(ViewGroup().apply { id = 1 }); f.owner.attach()
    expect(f.footer.viewTreeObserver.listeners.isEmpty(), "native content class guard")
    val g = Fixture(); g.owner.attach(); g.frame(); g.root.remove(g.content); g.frame()
    near(g.quote.translationY, 0f, "changed content parent restores quote")
    g.owner.close()
    println("PASS compatibility: required quote IDs, exact host version/class and sibling-parent guards")
}

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "history-native" -> historyNative()
        "history-resource-optional" -> historyResourceOptional()
        else -> { historyNative(); historyResourceOptional(); quoteGeometry(); ownershipAndReplacement(); compatibilityGuards() }
    }
}
''',
}


def toolchain():
    bases = [p / ".toolchain" for p in [ROOT, *ROOT.parents] if (p / ".toolchain").is_dir()]
    java = os.environ.get("JAVA")
    if not java and os.environ.get("JAVA_HOME"):
        java = str(Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    java = java or next((str(p) for b in bases for p in b.glob("jdk*/bin/java.exe")), None) or shutil.which("java")
    candidates = [Path(os.environ["KOTLIN_LIB_DIR"])] if os.environ.get("KOTLIN_LIB_DIR") else []
    candidates += [p.parent for b in bases for p in b.glob("gradle-home/wrapper/dists/*/*/gradle-*/lib/kotlin-compiler-embeddable-*.jar")]
    candidates += [Path("/tmp/pl-kotlin-libs")]
    libs = next((p for p in candidates if list(p.glob("kotlin-compiler*.jar")) and list(p.glob("kotlin-stdlib-[0-9]*.jar"))), None)
    if not java or not libs:
        raise RuntimeError("Set JAVA/JAVA_HOME and KOTLIN_LIB_DIR to an existing JDK/Kotlin compiler")
    return java, libs, next(libs.glob("kotlin-stdlib-[0-9]*.jar"))


def compile_and_run(directory, java, libs, stdlib, production, case="", expected_failure=""):
    directory.mkdir()
    for name, text in STUBS.items():
        (directory / name).write_text(text, encoding="utf-8")
    # Positive run compiles the production file itself; mutations exist only in temporary files.
    source = SOURCE
    if production is not None:
        source = directory / SOURCE.name
        source.write_text(production, encoding="utf-8")
    classes = directory / "classes"
    classes.mkdir()
    arguments = ["-nowarn", "-no-stdlib", "-no-reflect", "-classpath", str(stdlib), "-d", str(classes)]
    arguments += [str(directory / name) for name in STUBS] + [str(source)]
    argfile = directory / "compiler.args"
    argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in arguments), encoding="utf-8")
    subprocess.run([java, "-Xmx384m", "-cp", str(libs / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
    command = [java, "-cp", os.pathsep.join([str(classes), str(stdlib)]), "t.mma.hooks.items.chattoolbar.TestKt"]
    if case:
        command.append(case)
    if expected_failure:
        result = subprocess.run(command, capture_output=True, text=True, timeout=30)
        if result.returncode == 0 or expected_failure not in result.stdout + result.stderr:
            raise AssertionError(f"Negative control did not fail at {expected_failure!r}:\n{result.stdout}\n{result.stderr}")
        print(f"PASS negative control: {case} rejected at {expected_failure}", flush=True)
    else:
        subprocess.run(command, check=True, timeout=30)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--negative-controls", action="store_true")
    args = parser.parse_args()
    java, libs, stdlib = toolchain()
    original = SOURCE.read_text(encoding="utf-8")
    before = hashlib.sha256(SOURCE.read_bytes()).hexdigest()
    print("Compile and execute real ChatToolbarNewMessagePosition.kt; no Gradle/download", flush=True)
    # Keep all compiler output inside this task's workspace, not the system TEMP tree.
    with tempfile.TemporaryDirectory(prefix=".chat-quote-regression-", dir=ROOT / "scripts") as temporary:
        work = Path(temporary)
        compile_and_run(work / "production", java, libs, stdlib, None)
        if args.negative_controls:
            selector = "chips = arrayOf(Chip(quoteId))"
            if original.count(selector) != 1:
                raise AssertionError("Quote-only selector changed; review the mutation fixture")
            selected_history = original.replace(
                'val quoteId = named(profile.quoteIdName)',
                'val historyId = named("bm4")\n        val quoteId = named(profile.quoteIdName)',
            )
            selected_history = selected_history.replace(selector, "chips = arrayOf(Chip(historyId), Chip(quoteId))")
            compile_and_run(work / "history-selected", java, libs, stdlib, selected_history, "history-native", "history translation writes")
            dependency = "if (contentId == 0 || inputId == 0 || quoteId == 0) return"
            if original.count(dependency) != 1:
                raise AssertionError("Resource guard changed; review the mutation fixture")
            required_history = original.replace(dependency, 'if (contentId == 0 || inputId == 0 || quoteId == 0 || named("bm4") == 0) return')
            compile_and_run(work / "history-required", java, libs, stdlib, required_history, "history-resource-optional", "quote must attach without history resource")
    if hashlib.sha256(SOURCE.read_bytes()).hexdigest() != before:
        raise RuntimeError("Production source changed concurrently; rerun the regression")
    print("PASS production source hash unchanged; synthetic Android boundaries, real production attach/update/restore/close execution", flush=True)


if __name__ == "__main__":
    main()
