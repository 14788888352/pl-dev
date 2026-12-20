"""Execute the production text-snapshot reducer with already-owned event fixtures.

The 8.0.80 consumer's append/reset/TTS enum semantics have static DEX evidence.
These tests do not establish event ownership, install a callback adapter, submit
to WeChat, or treat a text snapshot as whole image/tool/request completion.
No Gradle, Android/device, network or native execution.
"""
from __future__ import annotations

import hashlib
import os
from pathlib import Path
import runpy
import subprocess
import tempfile

HELPERS = runpy.run_path(str(Path(__file__).with_name("test_quote_ai_runtime.py")))
ROOT = HELPERS["ROOT"]
SOURCES = [ROOT / "app/src/main/java/t/mma/hooks/items/quoteai" / name for name in
           ("QuoteAiNativeWire.kt", "QuoteAiNativeText.kt")]

TEST = r'''package t.mma.hooks.items.quoteai

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

private var checks = 0
private fun expect(value: Boolean, label: String) {
    check(value) { label }; checks++
}
private fun info(reason: Int? = 1, id: String? = "opaque-tts-id") =
    QuoteAiNativeWire.TtsExtraInfo(id, reason)
private fun complete(reducer: QuoteAiNativeText) = reducer.onTtsExtraInfo(info())

private fun testAppendAndReset() {
    val reducer = QuoteAiNativeText()
    expect(reducer.phase() == QuoteAiNativeText.Phase.WAITING, "initially waiting")
    expect(complete(reducer) == null && reducer.phase() == QuoteAiNativeText.Phase.WAITING, "completion without text is not an answer")
    expect(reducer.onText("第一", 0, 0) == QuoteAiNativeText.Update.RESET, "seq0 starts text")
    expect(reducer.onText("段", 1, 0) == QuoteAiNativeText.Update.APPENDED, "positive sequence appends")
    expect(reducer.onText("旧尾", -2, 0) == QuoteAiNativeText.Update.APPENDED, "negative sequence appends without completing")
    expect(reducer.phase() == QuoteAiNativeText.Phase.COLLECTING, "minus two is not whole request final")
    expect(reducer.onText("新", 0, 0) == QuoteAiNativeText.Update.RESET, "next seq0 replaces previous buffer")
    expect(reducer.onText("回答", -1, 0) == QuoteAiNativeText.Update.APPENDED, "minus one appends")
    for (reason in listOf<Int?>(null, 0, 99, -1)) {
        expect(reducer.onTtsExtraInfo(info(reason)) == null, "unrecognized TTS reason $reason is not completion")
        expect(reducer.phase() == QuoteAiNativeText.Phase.COLLECTING, "unrecognized reason preserves buffer")
    }
    expect(complete(reducer) == "新回答", "COMPLETED snapshots current nonblank text")
    expect(reducer.phase() == QuoteAiNativeText.Phase.WAITING && complete(reducer) == null, "snapshot clears old buffer; repeat completion has no payload")
    expect(reducer.onText("另一次", 0, 0) == QuoteAiNativeText.Update.RESET && complete(reducer) == "另一次", "owned event batches are independent")

    val duplicates = QuoteAiNativeText()
    duplicates.onText("a", 0, 0)
    duplicates.onText("b", 1, 0)
    duplicates.onText("b", 1, 0)
    duplicates.onText("c", 9, 0)
    expect(complete(duplicates) == "abbc", "no guessed ordering, cumulative replacement or deduplication")

    val defaultReason = QuoteAiNativeText()
    defaultReason.onText("kept", 0, 0)
    expect(defaultReason.onTtsExtraInfo(info(0, "different-id")) == null, "opaque msg_id is not a final signal")
    expect(defaultReason.onTtsExtraInfo(info(1, null)) == "kept", "reducer does not pretend to validate TTS ownership or ID equivalence")
}

private fun testAsrAndSources() {
    val reducer = QuoteAiNativeText()
    expect(reducer.onText("我没听清，请再说一遍", -2, 1) == QuoteAiNativeText.Update.ASR_IGNORED, "ASR failure text never becomes an answer")
    expect(reducer.onText(null, null, 1) == QuoteAiNativeText.Update.ASR_IGNORED, "ignored ASR payload need not enter text decoder")
    expect(reducer.phase() == QuoteAiNativeText.Phase.WAITING && complete(reducer) == null, "ASR does not start answer buffer")
    reducer.onText("原", 0, 0)
    for (sequence in listOf(0, 1, -1, -2, Int.MAX_VALUE, Int.MIN_VALUE)) {
        expect(reducer.onText("识别文字", sequence, 1) == QuoteAiNativeText.Update.ASR_IGNORED, "ASR ignored seq $sequence")
    }
    expect(complete(reducer) == "原", "ASR seq0 cannot reset answer buffer")

    // The consumer's other branch is not evidence for a complete source enum.
    for (source in listOf(0L, 2L, 0xffffffffL)) {
        val other = QuoteAiNativeText()
        expect(other.onText("source=$source", 0, source) == QuoteAiNativeText.Update.RESET, "raw non-ASR source $source follows neutral branch")
        expect(complete(other) == "source=$source", "source number does not create an assistant-role label")
    }
}

private fun testMalformedAndLifecycle() {
    val bad = listOf<Triple<String?, Int?, Long?>>(
        Triple(null, 0, 0L), Triple("text", null, 0L), Triple("text", 0, null),
        Triple("text", 0, -1L), Triple("text", 0, 0x100000000L),
        Triple("\ud800", 0, 0L), Triple("\udc00", 0, 0L),
        Triple("x\ud800z", 0, 0L), Triple("\ud800\ud800", 0, 0L))
    for ((index, event) in bad.withIndex()) {
        val reducer = QuoteAiNativeText()
        reducer.onText("old", 0, 0)
        expect(reducer.onText(event.first, event.second, event.third) == QuoteAiNativeText.Update.REJECTED, "malformed owned event $index rejected")
        expect(reducer.phase() == QuoteAiNativeText.Phase.INVALID && complete(reducer) == null, "malformed event invalidates and clears $index")
        expect(reducer.onText("new", 0, 0) == QuoteAiNativeText.Update.REJECTED, "invalid reducer cannot revive $index")
    }
    for (sequence in listOf(1, -1, -2, Int.MAX_VALUE)) {
        val reducer = QuoteAiNativeText()
        expect(reducer.onText("orphan", sequence, 0) == QuoteAiNativeText.Update.REJECTED, "fragment before observed start $sequence rejected")
        expect(complete(reducer) == null, "orphan fragment cannot produce snapshot")
    }
    val interrupted = QuoteAiNativeText()
    interrupted.onText("partial", 0, 0)
    expect(interrupted.onTtsExtraInfo(info(2)) == null && interrupted.phase() == QuoteAiNativeText.Phase.INVALID, "interruption clears partial answer")
    expect(interrupted.onText("late", 0, 0) == QuoteAiNativeText.Update.REJECTED && complete(interrupted) == null, "interruption is terminal for this reducer")

    val closed = QuoteAiNativeText()
    closed.onText("secret", 0, 0); closed.close(); closed.close()
    expect(closed.phase() == QuoteAiNativeText.Phase.CLOSED, "close idempotent")
    expect(complete(closed) == null && closed.onText("late", 0, 0) == QuoteAiNativeText.Update.REJECTED, "closed reducer ignores all late results")
    expect(closed.onText("ASR", 0, 1) == QuoteAiNativeText.Update.REJECTED, "closed takes priority over ASR")

    val blank = QuoteAiNativeText()
    blank.onText(" \n\t", 0, 0)
    expect(complete(blank) == null && blank.phase() == QuoteAiNativeText.Phase.COLLECTING, "blank TTS snapshot not emitted, matching host nonblank check")
    blank.onText("文字", 1, 0)
    expect(complete(blank) == " \n\t文字", "whitespace preserved exactly")
    val unicode = QuoteAiNativeText()
    val value = "\u0000中😀e\u0301\r\n"
    unicode.onText(value, 0, 0)
    expect(complete(unicode) == value, "valid Unicode, NUL and line breaks preserved without normalization")
}

private fun testBounds() {
    val cap = QuoteAiNativeText.MAX_UTF8_BYTES
    val exact = QuoteAiNativeText()
    exact.onText("x".repeat(cap), 0, 0)
    expect(complete(exact)?.length == cap, "ASCII bytes cap accepted")
    val utf8 = QuoteAiNativeText()
    val payload = "😀".repeat(cap / 4)
    utf8.onText(payload, 0, 0)
    expect(complete(utf8) == payload, "supplementary UTF8 counts four bytes")
    val chinese = QuoteAiNativeText()
    chinese.onText("中".repeat(cap / 3), 0, 0)
    expect(chinese.onText("a", 1, 0) == QuoteAiNativeText.Update.APPENDED, "UTF8 aggregate exactly at limit")
    expect(chinese.onText("b", -2, 0) == QuoteAiNativeText.Update.REJECTED && complete(chinese) == null, "aggregate byte overflow invalidates")
    for (value in listOf("x".repeat(cap + 1), "中".repeat(cap / 3 + 1), payload + "x")) {
        val overflow = QuoteAiNativeText()
        expect(overflow.onText(value, 0, 0) == QuoteAiNativeText.Update.REJECTED && complete(overflow) == null, "single fragment byte overflow")
    }
    val reset = QuoteAiNativeText()
    reset.onText("x".repeat(cap), 0, 0)
    expect(reset.onText("small", 0, 0) == QuoteAiNativeText.Update.RESET && complete(reset) == "small", "reset releases prior byte budget")
    val fragments = QuoteAiNativeText()
    fragments.onText("a", 0, 0)
    repeat(QuoteAiNativeText.MAX_FRAGMENTS - 1) {
        expect(fragments.onText("", 1, 0) == QuoteAiNativeText.Update.APPENDED, "empty fragment counted $it")
    }
    expect(fragments.onText("", 1, 0) == QuoteAiNativeText.Update.REJECTED && complete(fragments) == null, "empty fragment flood has bounded count")
    val completeAtCap = QuoteAiNativeText()
    completeAtCap.onText("a", 0, 0)
    repeat(QuoteAiNativeText.MAX_FRAGMENTS - 1) { completeAtCap.onText("", -2, 0) }
    expect(complete(completeAtCap) == "a", "fragment cap accepted; negative sequence never final by itself")
}

private fun testIndependentAndConcurrent() {
    val first = QuoteAiNativeText(); val second = QuoteAiNativeText()
    first.onText("first", 0, 0); second.onText("second", 0, 0)
    first.close()
    expect(complete(first) == null && complete(second) == "second", "instances never share buffers or cancellation")
    val reducer = QuoteAiNativeText()
    reducer.onText("start", 0, 0)
    val threads = Executors.newFixedThreadPool(4)
    val start = CountDownLatch(1)
    try {
        val futures = (1..4).map {
            threads.submit {
                start.await()
                repeat(100) { check(reducer.onText("x", 1, 0) == QuoteAiNativeText.Update.APPENDED) }
            }
        }
        start.countDown()
        futures.forEach { it.get(5, TimeUnit.SECONDS) }
        expect(complete(reducer) == "start" + "x".repeat(400), "synchronized append has no lost fragments")
        reducer.close()
        val late = (1..4).map { threads.submit<Boolean> { reducer.onText("late", 0, 0) == QuoteAiNativeText.Update.REJECTED } }
        expect(late.all { it.get(5, TimeUnit.SECONDS) } && complete(reducer) == null, "concurrent late callbacks cannot revive closed owner")
    } finally {
        threads.shutdownNow()
        check(threads.awaitTermination(5, TimeUnit.SECONDS))
    }
}

private fun testDeterministicSequences() {
    val random = Random(82080)
    repeat(200) { index ->
        val reducer = QuoteAiNativeText()
        var expected = ""
        repeat(50) { fragment ->
            val reset = fragment == 0 || random.nextInt(10) == 0
            val sequence = if (reset) 0 else listOf(1, 3, -1, -2)[random.nextInt(4)]
            val text = listOf("中", "😀", "a", "\n", "")[random.nextInt(5)]
            reducer.onText(text, sequence, 0)
            expected = if (reset) text else expected + text
            reducer.onText("foreign-asr", -2, 1)
            expect(reducer.phase() == QuoteAiNativeText.Phase.COLLECTING, "random sequence remains collecting $index/$fragment")
        }
        expect(complete(reducer) == expected.takeUnless { it.isBlank() }, "deterministic host append/reset replay $index")
        reducer.close()
    }
}

fun main() {
    testAppendAndReset(); testAsrAndSources(); testMalformedAndLifecycle()
    testBounds(); testIndependentAndConcurrent(); testDeterministicSequences()
    println("PASS native text snapshot reducer: $checks checks")
    println("Boundary: already-owned event fixtures; no request ownership inference, callback installation, image/tool final, WeChat submission or device execution")
}
'''


def main() -> None:
    before = {source: hashlib.sha256(source.read_bytes()).hexdigest() for source in SOURCES}
    java, libraries, stdlib = HELPERS["compiler_tools"]()
    temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent.parent)))
    try:
        with tempfile.TemporaryDirectory(prefix=".native-text-", dir=temp_root) as td:
            folder = Path(td)
            output = folder / "out"
            output.mkdir()
            test = folder / "Main.kt"
            test.write_text(TEST, encoding="utf-8")
            arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-Werror", "-classpath", str(stdlib),
                         "-d", str(output), *map(str, SOURCES), str(test)]
            argfile = folder / "compile.args"
            argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in arguments), encoding="utf-8")
            utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
            subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(libraries / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
            subprocess.run([java, *utf8, "-cp", os.pathsep.join([str(output), str(stdlib)]), "t.mma.hooks.items.quoteai.MainKt"], check=True, timeout=90)
    finally:
        after = {source: hashlib.sha256(source.read_bytes()).hexdigest() for source in SOURCES}
        assert before == after, "production sources changed during text regression"
        for source, digest in after.items():
            print("PASS frozen production source SHA256:", source.name, digest)


if __name__ == "__main__":
    main()
