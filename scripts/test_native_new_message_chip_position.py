#!/usr/bin/env python3
"""Execute the production native unread-chip offset owner against a small View geometry stub."""
from pathlib import Path
import os
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/items/floatingchat/NativeNewMessageChipPosition.kt"
HEADER = ROOT / "app/src/main/java/t/mma/hooks/items/floatingchat/ChatHeaderMount.kt"


def method_body(source: str, signature: str) -> str:
    start = source.index(signature)
    brace = source.index("{", start)
    depth = 1
    end = brace + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[brace + 1:end - 1]


lib = Path(os.environ.get("KOTLIN_LIB_DIR", "/tmp/pl-kotlin-libs"))
if not lib.is_dir():
    raise SystemExit(f"Kotlin compiler libraries not found: {lib}")
stdlibs = sorted(lib.glob("kotlin-stdlib-*.jar"))
if not stdlibs:
    raise SystemExit(f"Kotlin stdlib not found in {lib}")
stdlib = stdlibs[-1]
classpath = os.pathsep.join(str(path) for path in lib.glob("*.jar"))

view_stub = r'''package android.view
import kotlin.math.roundToInt
open class View(var top: Int = 0, var parent: View? = null) {
    var writes = 0
    var height = 1000; var paddingBottom = 0
    var translationY: Float = 0f
        set(value) { field = value; writes++ }
    fun getLocationOnScreen(out: IntArray) {
        var y = top.toFloat() + translationY
        var node = parent
        while (node != null) { y += node.top + node.translationY; node = node.parent }
        out[0] = 0
        out[1] = y.roundToInt()
    }
}
open class ViewGroup(top: Int = 0, parent: View? = null): View(top, parent) {
    val children = mutableListOf<View>()
    fun add(view: View) { children += view; view.parent = this }
}
'''

behavior_test = r'''package t.mma.hooks.items.floatingchat
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs

private fun expect(value: Boolean, message: String) { check(value) { message } }
private fun visibleTop(view: View, content: View): Int {
    val viewLocation = IntArray(2)
    val contentLocation = IntArray(2)
    view.getLocationOnScreen(viewLocation)
    content.getLocationOnScreen(contentLocation)
    return viewLocation[1] - contentLocation[1]
}

fun main() {
    val owner = NativeNewMessageChipPosition()
    val content = ViewGroup(top = 100)
    val chip = View(top = 200).apply { translationY = 4.5f }
    content.add(chip)

    owner.place(chip, content, targetTop = 250)
    expect(abs(visibleTop(chip, content) - 250) <= 1, "top history chip lands below the floating header")
    val stableTranslation = chip.translationY
    val stableWrites = chip.writes
    repeat(1000) { owner.place(chip, content, targetTop = 250) }
    expect(chip.translationY == stableTranslation && chip.writes == stableWrites,
        "stable frames do not accumulate offsets or redundant writes")

    // WeChat changes the same native chip from top/history to bottom/new-message.
    chip.translationY = 17.25f
    val nativeBottomTranslation = chip.translationY
    owner.restore(chip)
    expect(chip.translationY == nativeBottomTranslation,
        "native top-to-bottom transition wins over the old module offset")

    // On a later top transition, clean release restores the new native baseline.
    owner.place(chip, content, targetTop = 250)
    expect(abs(visibleTop(chip, content) - 250) <= 1, "top positioning can be reacquired")
    owner.restore(chip)
    expect(chip.translationY == nativeBottomTranslation,
        "leaving top state restores the latest native baseline")

    // Disabling/detaching the floating header restores only a still-owned value.
    owner.place(chip, content, targetTop = 250)
    chip.translationY = 31.5f
    owner.restoreChildren(content)
    expect(chip.translationY == 31.5f,
        "native animation is preserved when releasing all chips for a chat")

    owner.place(chip, content, targetTop = 250)
    val latestNativeBaseline = 31.5f
    owner.restoreAll()
    expect(chip.translationY == latestNativeBaseline,
        "runtime destroy releases the owned offset")

    println("PASS native unread chip behavior: top/bottom transition, native-write ownership, 1000 stable frames")
}
'''

with tempfile.TemporaryDirectory(prefix="native-unread-chip-") as temp:
    temp = Path(temp)
    stubs = temp / "AndroidViewStub.kt"
    test = temp / "NativeUnreadChipTest.kt"
    output = temp / "test.jar"
    stubs.write_text(view_stub, encoding="utf-8")
    test.write_text(behavior_test, encoding="utf-8")
    subprocess.run([
        "java", "-Xmx256m", "-cp", classpath,
        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-nowarn",
        "-no-stdlib", "-no-reflect", "-classpath", str(stdlib),
        "-d", str(output), str(stubs), str(SOURCE), str(test)
    ], check=True, timeout=90)
    subprocess.run(["java", "-cp", os.pathsep.join((str(output), str(stdlib))),
                    "t.mma.hooks.items.floatingchat.NativeUnreadChipTestKt"],
                   check=True, timeout=20)

header = HEADER.read_text(encoding="utf-8")
apply = method_body(header, "private fun applyContentZoneCards(")
restore = method_body(header, "private fun restore(layout: ViewGroup)")
cleanup = method_body(header, "private fun restoreOwnedViews()")
restore_helper = method_body(header, "private fun restoreNewMessageChipPositions(")
assert "if (!isTopNewMessageChip(child))" in apply
assert "newMessageChipPosition.restore(child)" in apply
assert "newMessageChipPosition.place(child, content, chipTop)" in apply
assert "restoreNewMessageChipPositions(layout)" in restore
assert "newMessageChipPosition.restoreChildren(content)" in restore_helper
assert "newMessageChipPosition.restoreAll()" in cleanup
print("PASS native unread chip wiring: bottom/hidden, per-chat release and runtime cleanup")
