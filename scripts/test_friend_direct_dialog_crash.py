"""Execute old/new production dialog paths against throwing Android JVM fixtures.

This is an isolated Kotlin/JVM regression, not an Android/R8/device test. The
Window fixture models AOSP Android 16 PhoneWindow's null-decor dereference when
cross-window blur is requested before show()/getDecorView() installs the decor.
The negative control is extracted verbatim from the shipped 676eddd source.

Usage:
    python3 scripts/test_friend_direct_dialog_crash.py
    KOTLIN_LIB_DIR=/path/to/jars python3 scripts/test_friend_direct_dialog_crash.py
    python3 scripts/test_friend_direct_dialog_crash.py --check-wiring

--check-wiring also checks that the current statistics Surface delegates dialog
creation to the production boundary. It never invokes Gradle or a workflow.
"""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / "app/src/main/java/t/mma/hooks/items/floatingchat"
OLD_REVISION = "676eddd"
OLD_PATH = "app/src/main/java/t/mma/hooks/items/floatingchat/GroupMemberStatisticsSurface.kt"


def extract_braced_function(source: str, declaration: str) -> str:
    """Keep the actual old function; avoid a hand-written lookalike implementation."""
    start = source.index(declaration)
    brace = source.index("{", start)
    depth = 0
    quoted = False
    escaped = False
    for pos in range(brace, len(source)):
        char = source[pos]
        if quoted:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == '"':
                quoted = False
            continue
        if char == '"':
            quoted = True
        elif char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return source[start:pos + 1]
    raise AssertionError(f"Unclosed old production function: {declaration}")


FIXTURES = {
    "R.kt": r'''package android
object R {
    object color { const val transparent = 0 }
    object style { const val Theme_Material_Light_Dialog_Alert = 16974374 }
}
''',
    "Resources.kt": r'''package android.content.res
class DisplayMetrics {
    var widthPixels = 1080
    var heightPixels = 2400
    var density = 2f
}
class Resources { val displayMetrics = DisplayMetrics() }
''',
    "Context.kt": r'''package android.content
open class Context { val resources = android.content.res.Resources() }
''',
    "Build.kt": r'''package android.os
object Build { object VERSION { var SDK_INT = 36 } }
''',
    "Drawable.kt": r'''package android.graphics.drawable
class GradientDrawable {
    var cornerRadius = 0f
    fun setColor(color: Int) { }
}
''',
    "View.kt": r'''package android.view
import android.content.Context
open class View(val context: Context) {
    val resources get() = context.resources
    var isAttachedToWindow = true
    var windowToken: Any? = Any()
    var background: android.graphics.drawable.GradientDrawable? = null
    var parent: ViewGroup? = null
    fun setPadding(left: Int, top: Int, right: Int, bottom: Int) { }
}
open class ViewGroup(context: Context) : View(context) {
    val children = mutableListOf<View>()
    open class LayoutParams(val width: Int, val height: Int) {
        companion object { const val WRAP_CONTENT = -2; const val MATCH_PARENT = -1 }
    }
    fun addView(child: View, params: LayoutParams) {
        check(child.parent == null) { "The specified child already has a parent" }
        child.parent = this
        children.add(child)
    }
    fun addView(child: View, index: Int) {
        check(child.parent == null) { "The specified child already has a parent" }
        child.parent = this
        children.add(index, child)
    }
}
''',
    "Window.kt": r'''package android.view
import android.content.Context
import fixture.UiFixture
class WindowManager {
    class BadTokenException(message: String) : RuntimeException(message)
    class LayoutParams {
        var storedBlurRadius = 0
        fun setBlurBehindRadius(radius: Int) {
            UiFixture.events.add("blur-behind")
            storedBlurRadius = radius
        }
        companion object {
            const val FLAG_DIM_BEHIND = 2
            const val FLAG_BLUR_BEHIND = 4
            const val WRAP_CONTENT = -2
        }
    }
}
class Window(context: Context, installed: Boolean = false) {
    private class Decor(context: Context) : View(context) {
        fun setBackgroundBlurRadius(radius: Int) {
            UiFixture.blurFailure?.let { throw it }
        }
    }
    private var decor: Decor? = if (installed) Decor(context) else null
    private val ownerContext = context
    private var appliedBackgroundBlurRadius = 0
    val hasDecor get() = decor != null
    val decorView: View get() {
        if (decor == null) {
            UiFixture.events.add("install-decor")
            decor = Decor(ownerContext)
        }
        return decor!!
    }
    var attributes = WindowManager.LayoutParams()
    var lastWidth = 0
    var lastHeight = 0
    fun addFlags(flags: Int) { UiFixture.events.add("flags:$flags") }
    fun setDimAmount(amount: Float) { UiFixture.events.add("dim") }
    fun setBackgroundDrawableResource(resource: Int) { UiFixture.events.add("background") }
    fun setLayout(width: Int, height: Int) {
        UiFixture.events.add("layout")
        lastWidth = width
        lastHeight = height
    }
    fun setBackgroundBlurRadius(radius: Int) {
        UiFixture.events.add("blur")
        // Same conditional and dereference as Android 16 PhoneWindow. A builder
        // constructor does not implicitly call getDecorView()/installDecor().
        if (UiFixture.crossWindowBlurSupported && appliedBackgroundBlurRadius != maxOf(radius, 0)) {
            appliedBackgroundBlurRadius = maxOf(radius, 0)
            val target = decor ?: throw NullPointerException("PhoneWindow.mDecor is null")
            target.setBackgroundBlurRadius(appliedBackgroundBlurRadius)
        }
    }
}
''',
    "Activity.kt": r'''package android.app
import android.content.Context
import android.view.Window
open class Activity : Context() {
    var isFinishing = false
    var isDestroyed = false
    var window: Window? = Window(this, installed = true)
}
''',
    "AlertDialog.kt": r'''package android.app
import android.view.View
import android.view.Window
import fixture.UiFixture
class AlertDialog(private val activity: Activity) {
    val window: Window? = Window(activity)
    var isShowing = false
    var dismissCalls = 0
    var owner: Activity? = null
    private var showListener: ((AlertDialog) -> Unit)? = null
    fun setOwnerActivity(value: Activity) { owner = value }
    fun setCanceledOnTouchOutside(value: Boolean) { }
    fun setOnShowListener(listener: (AlertDialog) -> Unit) { showListener = listener }
    fun show() {
        UiFixture.events.add("show")
        // Dialog.show dispatches onCreate/installContent, then getDecorView,
        // before WindowManager.addView can throw BadTokenException.
        window!!.decorView
        UiFixture.showFailure?.let { throw it }
        isShowing = true
        showListener?.invoke(this)
    }
    fun dismiss() {
        UiFixture.events.add("dismiss")
        dismissCalls++
        UiFixture.dismissFailure?.let { throw it }
        isShowing = false
    }
    class Builder(private val activity: Activity, theme: Int = 0) {
        fun setView(content: View): Builder = this
        fun create(): AlertDialog {
            UiFixture.events.add("create")
            val dialog = AlertDialog(activity)
            UiFixture.created.add(dialog)
            UiFixture.afterCreate?.invoke(activity)
            return dialog
        }
    }
}
''',
    "Widgets.kt": r'''package android.widget
import android.content.Context
import android.view.View
import android.view.ViewGroup
import fixture.UiFixture
class LinearLayout(context: Context) : ViewGroup(context) {
    var orientation = 0
    class LayoutParams(width: Int, height: Int) : ViewGroup.LayoutParams(width, height)
    companion object { const val VERTICAL = 1 }
}
class TextView(context: Context) : View(context) {
    var text = ""
    var textSize = 0f
    fun setTextColor(color: Int) { }
}
class Toast private constructor(private val text: String) {
    fun show() { UiFixture.toasts.add(text) }
    companion object {
        const val LENGTH_SHORT = 0
        fun makeText(context: Context, text: String, duration: Int) = Toast(text)
    }
}
''',
    "Fixture.kt": r'''package fixture
import android.app.Activity
import android.app.AlertDialog
object UiFixture {
    var crossWindowBlurSupported = true
    var blurFailure: Throwable? = null
    var showFailure: Throwable? = null
    var dismissFailure: Throwable? = null
    var loggerFailure: Throwable? = null
    var afterCreate: ((Activity) -> Unit)? = null
    val events = mutableListOf<String>()
    val created = mutableListOf<AlertDialog>()
    val toasts = mutableListOf<String>()
    fun reset() {
        android.os.Build.VERSION.SDK_INT = 36
        crossWindowBlurSupported = true
        blurFailure = null
        showFailure = null
        dismissFailure = null
        loggerFailure = null
        afterCreate = null
        events.clear()
        created.clear()
        toasts.clear()
        t.mma.utils.HLog.entries.clear()
    }
}
''',
    "HLog.kt": r'''package t.mma.utils
import fixture.UiFixture
object HLog {
    data class Entry(val message: String, val error: Throwable)
    val entries = mutableListOf<Entry>()
    fun e(message: String, error: Throwable) {
        entries.add(Entry(message, error))
        UiFixture.loggerFailure?.let { throw it }
    }
}
''',
    "Main.kt": r'''package t.mma.hooks.items.floatingchat
import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowManager
import fixture.UiFixture as F
import t.mma.utils.HLog

private fun expect(condition: Boolean, label: String) {
    check(condition) { "$label; events=${F.events}; logs=${HLog.entries}" }
}
private fun owner(): Activity = Activity()

fun main() {
    var cases = 0
    F.reset()
    val originalOwner = owner()
    val originalFailure = try {
        OldFriendOverlay.invoke(originalOwner, View(originalOwner))
        null
    } catch (error: Throwable) { error }
    expect(originalFailure is NullPointerException, "old production helper must fail on null decor")
    expect(originalFailure?.message == "PhoneWindow.mDecor is null", "negative control reaches AOSP16 path")
    expect("blur" in F.events && "show" !in F.events, "old blur occurs before show")
    expect(F.created.single().window?.hasDecor == false, "builder has not installed decor")
    println("PASS old shipped helper reproduces pre-show PhoneWindow null-decor NPE")
    cases++

    F.reset()
    F.crossWindowBlurSupported = false
    val noBlurSupportOwner = owner()
    val conditionalControl = OldFriendOverlay.invoke(noBlurSupportOwner, View(noBlurSupportOwner))
    expect(conditionalControl.isShowing, "old helper only fails when framework dereferences supported blur decor")
    expect("show" in F.events, "unsupported-blur negative control reaches show")
    println("PASS old helper conditional control succeeds when cross-window blur is unsupported")
    cases++

    F.reset()
    val goodOwner = owner()
    val result = FriendDirectDialogs.show(goodOwner, View(goodOwner), .92f)
    expect(result != null && result.isShowing, "new production helper displays dialog")
    expect(F.events.indexOf("show") in 0 until F.events.indexOf("blur"), "show must precede blur")
    expect(F.events.indexOf("install-decor") in 0 until F.events.indexOf("blur"), "decor installed before blur")
    expect(result?.owner === goodOwner, "dialog owner remains original activity")
    expect(result?.window?.lastHeight == -2, "new helper preserves adaptive wrap-content height")
    expect(HLog.entries.isEmpty(), "ordinary show should not log failure")
    println("PASS production show installs decor before blur and returns usable adaptive dialog")
    cases++

    F.reset()
    Build.VERSION.SDK_INT = 30
    val oldApiOwner = owner()
    val oldApiDialog = FriendDirectDialogs.show(oldApiOwner, View(oldApiOwner), .9f)
    expect(oldApiDialog?.isShowing == true, "API30 still displays")
    expect("blur" !in F.events && "blur-behind" !in F.events, "API<31 must skip blur APIs")
    println("PASS API<31 uses visible dialog without invoking blur APIs")
    cases++

    F.reset()
    val oemBlurError = UnsupportedOperationException("OEM blur failure")
    F.blurFailure = oemBlurError
    val oemOwner = owner()
    val oemDialog = FriendDirectDialogs.show(oemOwner, View(oemOwner), .9f)
    expect(oemDialog?.isShowing == true, "optional blur failure keeps usable dialog")
    expect(oemDialog?.dismissCalls == 0, "optional blur failure does not dismiss dialog")
    expect(HLog.entries.single().error === oemBlurError, "preserve original OEM Throwable")
    expect(HLog.entries.single().message.contains("背景虚化"), "stage-specific blur error log")
    println("PASS OEM blur exception is logged and leaves visible dialog intact")
    cases++

    val invalidOwners: List<Pair<String, (Activity) -> Unit>> = listOf(
        "destroyed" to { a -> a.isDestroyed = true },
        "finishing" to { a -> a.isFinishing = true },
        "detached" to { a -> a.window!!.decorView.isAttachedToWindow = false },
        "missing-token" to { a -> a.window!!.decorView.windowToken = null },
        "missing-window" to { a -> a.window = null }
    )
    for ((name, invalidate) in invalidOwners) {
        F.reset()
        val invalid = owner()
        invalidate(invalid)
        expect(!FriendDirectDialogs.isUsable(invalid), "$name activity rejected")
        expect(FriendDirectDialogs.show(invalid, View(invalid), .9f) == null, "$name no dialog returned")
        expect("show" !in F.events && F.created.isEmpty(), "$name cannot reach framework show")
        println("PASS $name activity stops before dialog creation/show")
        cases++
    }

    F.reset()
    val racingOwner = owner()
    F.afterCreate = { it.isFinishing = true }
    expect(FriendDirectDialogs.show(racingOwner, View(racingOwner), .9f) == null, "recheck lifecycle after create")
    expect("show" !in F.events, "finish-between-create-and-show suppresses show")
    println("PASS lifecycle invalidation during creation is rechecked before show")
    cases++

    F.reset()
    val badToken = WindowManager.BadTokenException("token became invalid")
    F.showFailure = badToken
    val badOwner = owner()
    expect(FriendDirectDialogs.show(badOwner, View(badOwner), .9f) == null, "show failure returns null")
    expect(F.created.single().dismissCalls == 1, "partially created dialog is dismissed")
    expect(HLog.entries.single().error === badToken, "BadToken original stack retained")
    expect(HLog.entries.single().message.contains("显示弹窗"), "BadToken stage recorded")
    expect(F.toasts.size == 1 && "blur" !in F.events, "failure feedback occurs without optional blur")
    println("PASS BadToken show exception is caught, logged and partial dialog dismissed")
    cases++

    F.reset()
    val callbackError = IllegalStateException("callback failed")
    var calls = 0
    val guarded: Int? = FriendDirectDialogs.guard("点击回调") { calls++; throw callbackError }
    expect(guarded == null && calls == 1, "guard executes exactly once and contains callback error")
    expect(HLog.entries.single().error === callbackError, "guard preserves original callback Throwable")
    expect(HLog.entries.single().message.contains("点击回调"), "callback stage logged")
    expect(FriendDirectDialogs.guard("successful callback") { 73 } == 73, "guard returns successful result")
    println("PASS callback guard catches/logs original error and preserves successful return")
    cases++

    F.reset()
    F.loggerFailure = IllegalStateException("logger also failed")
    val loggingOwner = owner()
    val swallowed: String? = FriendDirectDialogs.guard("日志隔离") { throw callbackError }
    expect(swallowed == null, "logging failure cannot escape guard")
    expect(HLog.entries.single().error === callbackError, "logging attempt retains callback cause")
    FriendDirectDialogs.dismiss(null)
    println("PASS nested logging failure and null dismiss remain contained")
    cases++

    F.reset()
    val dismissOwner = owner()
    val dismissDialog = FriendDirectDialogs.show(dismissOwner, View(dismissOwner), .9f)!!
    val dismissError = IllegalArgumentException("window already removed")
    F.dismissFailure = dismissError
    FriendDirectDialogs.dismiss(dismissDialog)
    expect(HLog.entries.single().error === dismissError, "dismiss failure is contained and logged")
    println("PASS dismiss error boundary preserves original window failure")
    cases++
    println("PASS $cases executed production/negative-control dialog crash regression cases")
}
''',
}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check-wiring", action="store_true")
    args = parser.parse_args()
    production = BASE / "FriendDirectDialogs.kt"
    if not production.is_file():
        raise SystemExit(f"Missing production dialog helper: {production}")
    old_source = subprocess.check_output(
        ["git", "show", f"{OLD_REVISION}:{OLD_PATH}"], cwd=ROOT, text=True
    )
    old_method = extract_braced_function(old_source, "    private fun showBlurredOverlay(")
    old_dp = next(line for line in old_source.splitlines()
                  if line.startswith("    private fun dpFromContext("))
    old_wrapper = """package t.mma.hooks.items.floatingchat
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
internal object OldFriendOverlay {
    fun invoke(activity: Activity, content: View) =
        showBlurredOverlay(activity, content, .92f, .74f)
""" + old_method + "\n" + old_dp + "\n}\n"
    fixtures = dict(FIXTURES, OldFriendOverlay=old_wrapper)
    libraries = Path(os.environ.get("KOTLIN_LIB_DIR", "/tmp/pl-kotlin-libs"))
    jars = sorted(libraries.glob("*.jar"))
    compiler = [jar for jar in jars if jar.name.startswith("kotlin-compiler-embeddable-")]
    stdlib = [jar for jar in jars if jar.name.startswith("kotlin-stdlib-")]
    if not compiler or not stdlib:
        raise SystemExit(
            f"Missing Kotlin compiler/stdlib jars in {libraries}; set KOTLIN_LIB_DIR. "
            "No production regression was executed."
        )
    for jar in jars:
        if not zipfile.is_zipfile(jar):
            raise SystemExit(f"Incomplete/invalid dependency: {jar}; no regression executed")
    classpath = os.pathsep.join(map(str, jars))
    with tempfile.TemporaryDirectory(prefix="pl-friend-dialog-crash-") as temporary:
        folder = Path(temporary)
        files = []
        for name, text in fixtures.items():
            path = folder / (name if name.endswith(".kt") else name + ".kt")
            path.write_text(text, encoding="utf-8")
            files.append(path)
        classes = folder / "classes"
        subprocess.run([
            "java", "-Xmx512m", "-cp", classpath,
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-jvm-target", "17",
            "-nowarn", "-no-stdlib", "-no-reflect", "-classpath", str(stdlib[0]),
            "-d", str(classes), *map(str, files), str(production),
        ], check=True, timeout=120)
        subprocess.run([
            "java", "-cp", str(classes) + os.pathsep + classpath,
            "t.mma.hooks.items.floatingchat.MainKt",
        ], check=True, timeout=30)
    if args.check_wiring:
        surface = (BASE / "GroupMemberStatisticsSurface.kt").read_text(encoding="utf-8")
        assert "FriendDirectDialogs.show(" in surface, "Surface is not using tested helper"
        assert "setBackgroundBlurRadius(" not in surface, "Surface bypasses tested blur ordering"
        print("PASS current Surface delegates dialog creation to tested helper")


if __name__ == "__main__":
    main()
