"""Execute the real bounded native metadata decoder and identity matcher.

Fixtures encode only descriptor-confirmed fields; they are not captured answers
or evidence that a WeChat callback/role/final contract has been integrated.
No Android, host library, network, Gradle, or native execution is used.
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
SOURCE = ROOT / "app/src/main/java/t/mma/hooks/items/quoteai/QuoteAiNativeWire.kt"

TEST = r'''package t.mma.hooks.items.quoteai

import java.io.ByteArrayOutputStream
import kotlin.random.Random

private var checks = 0
private fun expect(value: Boolean, label: String) {
    check(value) { label }; checks++
}
private fun malformed(label: String, block: () -> Unit) {
    try { block() } catch (_: QuoteAiNativeWire.Malformed) { checks++; return }
    error("accepted malformed: $label")
}
private fun varint(value: Long): ByteArray {
    val out = ByteArrayOutputStream()
    var n = value
    while (n and -128L != 0L) { out.write(((n and 127) or 128).toInt()); n = n ushr 7 }
    out.write(n.toInt()); return out.toByteArray()
}
private fun join(vararg parts: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(); parts.forEach(out::write); return out.toByteArray()
}
private fun number(tag: Int, value: Long) = join(varint(tag.toLong() shl 3), varint(value))
private fun bytes(tag: Int, value: ByteArray) = join(varint((tag.toLong() shl 3) or 2), varint(value.size.toLong()), value)
private fun text(tag: Int, value: String) = bytes(tag, value.toByteArray(Charsets.UTF_8))
private fun wrap(id: Long, client: String) = join(number(1, id), text(2, client), number(3, 1), number(4, 0))
private fun query(client: String, id: Long, qa: Long = 7) = join(text(1, client), number(2, id), number(3, qa), number(4, 12345))
private fun answer(client: String?, query: Long, id: Long? = null, qa: Long? = null) = join(
    number(1, query), id?.let { number(2, it) } ?: byteArrayOf(), number(3, 12346),
    client?.let { text(4, it) } ?: byteArrayOf(), qa?.let { number(5, it) } ?: byteArrayOf())
private fun event(query: ByteArray? = null, answer: ByteArray? = null, body: String? = null, seq: Long? = null) =
    QuoteAiNativeWire.downlink(join(query?.let { bytes(29, it) } ?: byteArrayOf(),
        answer?.let { bytes(30, it) } ?: byteArrayOf(), body?.let { text(6, it) } ?: byteArrayOf(),
        seq?.let { number(17, it) } ?: byteArrayOf()))

private fun testPresenceAndLaunch() {
    val empty = QuoteAiNativeWire.launchResult(byteArrayOf())
    expect(empty.instanceKey == null && empty.launchRevision == null && empty.errorCode == null && empty.wraps.isEmpty(), "missing fields stay absent")
    val zero = QuoteAiNativeWire.launchResult(join(text(1, ""), number(2, 0), number(3, 0), number(4, 0), text(5, "")))
    expect(zero.instanceKey == "" && zero.launchRevision == 0L && zero.errorCode == 0 && zero.errorMessage == "", "present defaults differ from absence")
    val launch = QuoteAiNativeWire.launchResult(join(text(1, "own-instance"), number(2, 42), number(3, 2), number(4, 0),
        bytes(6, wrap(0xffffffffL, "own-image")), bytes(6, wrap(2, "own-text"))))
    expect(launch.instanceKey == "own-instance" && launch.launchRevision == 42L && launch.reuseAction == 2, "launch identity and revision")
    expect(launch.wraps.map { it.clientMessageId } == listOf("own-image", "own-text"), "submit client IDs preserved separately")
    expect(launch.wraps.first().wrapId == 0xffffffffL && launch.wraps.last().isText == true && launch.wraps.last().displayOnScreen == false, "wrap uint32 and booleans")
    expect(QuoteAiNativeWire.launchResult(bytes(6, byteArrayOf())).wraps.single().clientMessageId == null, "empty child does not invent submitted ID")
    val max = QuoteAiNativeWire.launchResult(join(*Array(32) { bytes(6, wrap(it.toLong(), "c$it")) }))
    expect(max.wraps.size == 32, "bounded wraps accept limit")
    malformed("33 submitted wraps") { QuoteAiNativeWire.launchResult(join(*Array(33) { bytes(6, wrap(it.toLong(), "c$it")) })) }
    malformed("duplicate instance identity") { QuoteAiNativeWire.launchResult(join(text(1, "own"), text(1, "other"))) }
    malformed("duplicate nested identity") { QuoteAiNativeWire.launchResult(bytes(6, join(text(2, "own"), text(2, "other")))) }
    malformed("uint32 overflow") { QuoteAiNativeWire.launchResult(bytes(6, number(1, 0x100000000L))) }
    malformed("boolean is not enum") { QuoteAiNativeWire.launchResult(bytes(6, number(3, 2))) }
    malformed("unsupported uint64 range") { QuoteAiNativeWire.launchResult(number(2, Long.MIN_VALUE)) }
    malformed("negative revision") { QuoteAiNativeWire.launchResult(number(2, -1)) }
}

private fun testSubmitAdmission() {
    fun receipt(key: String = "own-instance", revision: Long = 42, error: Long? = 0,
                wraps: List<ByteArray> = listOf(wrap(0, "own-image"), wrap(1, "own-text"))) =
        join(text(1, key), number(2, revision), error?.let { number(4, it) } ?: byteArrayOf(),
            *wraps.map { bytes(6, it) }.toTypedArray())
    fun accepted(raw: ByteArray) = QuoteAiNativeWire.submittedClientIds(raw, "own-instance", 42)
    expect(accepted(receipt()) == setOf("own-image", "own-text"), "own successful receipt establishes only submitted IDs")
    expect(accepted(receipt(key = "other-instance")) == null, "foreign instance receipt rejected")
    expect(accepted(receipt(revision = 41)) == null && accepted(receipt(revision = 43)) == null, "stale and future revisions rejected")
    expect(accepted(receipt(error = null)) == null, "absent error is not successful default")
    for (error in 1L..27L) expect(accepted(receipt(error = error)) == null, "error receipt $error rejected even with IDs")
    expect(accepted(receipt(error = 999)) == null, "unknown error rejected")
    expect(accepted(receipt(wraps = emptyList())) == null, "prepareLaunch-only receipt cannot establish submitted IDs")
    expect(accepted(receipt(wraps = listOf(text(2, "own")))) == null, "missing wrap ID rejected")
    expect(accepted(receipt(wraps = listOf(number(1, 0)))) == null, "missing client ID rejected")
    expect(accepted(receipt(wraps = listOf(wrap(0, " ")))) == null, "blank client ID rejected")
    expect(accepted(receipt(wraps = listOf(wrap(0, "own"), wrap(1, "own")))) == null, "duplicate client ID ambiguous")
    expect(accepted(receipt(wraps = listOf(wrap(0, "image"), wrap(0, "text")))) == null, "duplicate wrap ID ambiguous")
    expect(QuoteAiNativeWire.submittedClientIds(receipt(), "", 42) == null, "missing expected instance rejected")
    expect(QuoteAiNativeWire.submittedClientIds(receipt(), "own-instance", -1) == null, "invalid expected revision rejected")
    malformed("receipt wire errors stay explicit") { accepted(byteArrayOf(0)) }
}

private fun testDownlinkAndStorage() {
    val opaque = byteArrayOf(0, -1, 2, 127)
    val raw = join(text(6, "回答\nemoji 😀"), bytes(7, text(1, "meta-trace")), number(17, -2), number(18, 0xffffffffL),
        bytes(20, opaque), text(21, "output-1"), text(22, "trace-1"), text(24, "app-trace-1"), bytes(28, number(1, -7)),
        bytes(29, query("own", 555, 9)), bytes(30, answer("own", 555, 888, 9)))
    val down = QuoteAiNativeWire.downlink(raw)
    expect(down.textOutput == "回答\nemoji 😀" && down.textOutputSequence == -2, "text exact and negative sequence retained without final inference")
    expect(down.textOutputSource == 0xffffffffL && down.textOutputId == "output-1", "source remains raw uint32")
    expect(down.traceMessageId == "trace-1" && down.appTraceMessageId == "app-trace-1" && down.metaTraceMessageId == "meta-trace", "trace fields distinct")
    expect(down.errorCode == -7L && down.opaqueAssistantCard!!.contentEquals(opaque), "error and opaque card")
    expect(down.query == QuoteAiNativeWire.QueryInfo("own", 555, 9, 12345), "query descriptor mapping")
    expect(down.answer == QuoteAiNativeWire.AnswerInfo(555, 888, 12346, "own", 9), "answer descriptor mapping")
    raw.fill(0); opaque.fill(0)
    expect(down.textOutput == "回答\nemoji 😀" && down.opaqueAssistantCard!!.contentEquals(byteArrayOf(0, -1, 2, 127)), "decoder owns byte snapshot")
    val absent = QuoteAiNativeWire.downlink(byteArrayOf())
    expect(absent.query == null && absent.answer == null && absent.textOutput == null && absent.textOutputSequence == null, "missing payload stays missing")
    val explicit = QuoteAiNativeWire.downlink(join(text(6, ""), number(17, 0), number(18, 0), bytes(29, byteArrayOf()), bytes(30, byteArrayOf())))
    expect(explicit.textOutput == "" && explicit.textOutputSequence == 0 && explicit.textOutputSource == 0L && explicit.query != null && explicit.answer != null, "empty submessages retain presence")
    val storage = QuoteAiNativeWire.storageInfo(join(number(1, -1), number(2, Long.MAX_VALUE), number(3, 23),
        number(4, 1234), text(5, "own"), text(6, "trace"), number(7, 9)))
    expect(storage == QuoteAiNativeWire.StorageInfo(-1, Long.MAX_VALUE, 23, 1234, "own", "trace", 9), "storage named fields")
    expect(QuoteAiNativeWire.storageInfo(byteArrayOf()) == QuoteAiNativeWire.StorageInfo(null, null, null, null, null, null, null), "storage missing fields")
    malformed("duplicate query metadata") { QuoteAiNativeWire.downlink(join(bytes(29, query("own", 1)), bytes(29, query("other", 2)))) }
    malformed("nested duplicate query ID") { QuoteAiNativeWire.downlink(bytes(29, join(number(2, 1), number(2, 2)))) }
    malformed("duplicate text body") { QuoteAiNativeWire.downlink(join(text(6, "a"), text(6, "b"))) }
    malformed("text wire mismatch") { QuoteAiNativeWire.downlink(number(6, 1)) }
    malformed("nested query wire mismatch") { QuoteAiNativeWire.downlink(bytes(29, text(2, "bad"))) }
    malformed("source uint32 overflow") { QuoteAiNativeWire.downlink(number(18, 0x100000000L)) }
    malformed("sequence int32 overflow") { QuoteAiNativeWire.downlink(number(17, 0x100000000L)) }
    expect(QuoteAiNativeWire.downlink(number(17, 0xfffffffeL)).textOutputSequence == -2, "protobuf int32 low32 convention")
}

private fun testTtsExtraInfo() {
    expect(QuoteAiNativeWire.ttsExtraInfo(byteArrayOf()) == QuoteAiNativeWire.TtsExtraInfo(null, null), "TTS fields retain absence")
    expect(QuoteAiNativeWire.ttsExtraInfo(join(text(1, ""), number(2, 0))) == QuoteAiNativeWire.TtsExtraInfo("", 0), "TTS explicit defaults")
    for (reason in listOf(1L, 2L, 99L, -1L)) {
        expect(QuoteAiNativeWire.ttsExtraInfo(join(text(1, "tts-msg"), number(2, reason))) ==
            QuoteAiNativeWire.TtsExtraInfo("tts-msg", reason.toInt()), "TTS enum retained $reason")
    }
    malformed("duplicate TTS msg id") { QuoteAiNativeWire.ttsExtraInfo(join(text(1, "one"), text(1, "two"))) }
    malformed("duplicate TTS reason") { QuoteAiNativeWire.ttsExtraInfo(join(number(2, 1), number(2, 2))) }
    malformed("TTS id is not numeric") { QuoteAiNativeWire.ttsExtraInfo(number(1, 1)) }
    malformed("TTS reason is not string") { QuoteAiNativeWire.ttsExtraInfo(text(2, "1")) }
    malformed("TTS invalid UTF8") { QuoteAiNativeWire.ttsExtraInfo(bytes(1, byteArrayOf(-64, -128))) }
    malformed("TTS ID cap") { QuoteAiNativeWire.ttsExtraInfo(text(1, "x".repeat(1025))) }
    malformed("TTS reason overflow") { QuoteAiNativeWire.ttsExtraInfo(number(2, 0x100000000L)) }
    malformed("duplicate app trace") { QuoteAiNativeWire.downlink(join(text(24, "one"), text(24, "two"))) }
    malformed("app trace is not numeric") { QuoteAiNativeWire.downlink(number(24, 1)) }
}

private fun testMalformedAndBounds() {
    val decoders = listOf<(ByteArray) -> Any>(QuoteAiNativeWire::launchResult, QuoteAiNativeWire::downlink, QuoteAiNativeWire::storageInfo, QuoteAiNativeWire::ttsExtraInfo)
    val invalid = listOf(byteArrayOf(0), byteArrayOf(8), byteArrayOf(10, 2, 65), byteArrayOf(9, 1), byteArrayOf(13, 1),
        byteArrayOf(11), byteArrayOf(12), byteArrayOf(14), byteArrayOf(15), byteArrayOf(-128),
        ByteArray(10) { -128 }, ByteArray(11) { if (it == 10) 0 else -128 },
        join(varint(1L shl 32), byteArrayOf(0)), join(byteArrayOf(10), varint(Long.MIN_VALUE)))
    for ((index, bad) in invalid.withIndex()) for ((decoderIndex, decode) in decoders.withIndex()) {
        malformed("wire $index decoder $decoderIndex") { decode(bad) }
    }
    for (decode in decoders) malformed("message bytes cap") { decode(ByteArray(QuoteAiNativeWire.MAX_MESSAGE_BYTES + 1)) }
    val unknowns = join(number(100, 12), bytes(101, byteArrayOf(1, 2, 3)),
        varint((102L shl 3) or 1), ByteArray(8), varint((103L shl 3) or 5), ByteArray(4), number(100, 14))
    expect(QuoteAiNativeWire.downlink(unknowns).textOutput == null, "unknown repeated fields skipped")
    val field = number(100, 0)
    expect(QuoteAiNativeWire.downlink(join(*Array(4096) { field })).query == null, "field limit accepted")
    malformed("field budget") { QuoteAiNativeWire.downlink(join(*Array(4097) { field })) }
    malformed("nested fields share budget") { QuoteAiNativeWire.downlink(join(bytes(29, join(*Array(4095) { field })), field)) }
    for (bad in listOf(byteArrayOf(-64, -128), byteArrayOf(-19, -96, -128), byteArrayOf(-12, -112, -128, -128), byteArrayOf(-30, -126))) {
        malformed("strict UTF8 text") { QuoteAiNativeWire.downlink(bytes(6, bad)) }
        malformed("strict UTF8 identity") { QuoteAiNativeWire.launchResult(bytes(1, bad)) }
    }
    for (control in listOf('\u0000', '\n', '\r', '\u001f', '\u007f')) {
        malformed("identity control character") { QuoteAiNativeWire.launchResult(text(1, "id${control}value")) }
    }
    expect(QuoteAiNativeWire.launchResult(text(1, "x".repeat(1024))).instanceKey!!.length == 1024, "ID limit accepted")
    malformed("ID bytes cap") { QuoteAiNativeWire.launchResult(text(1, "x".repeat(1025))) }
    malformed("UTF8 ID bytes not character count") { QuoteAiNativeWire.launchResult(text(1, "中".repeat(342))) }
    expect(QuoteAiNativeWire.downlink(text(6, "x".repeat(256 * 1024))).textOutput!!.length == 256 * 1024, "text limit accepted")
    malformed("text bytes cap") { QuoteAiNativeWire.downlink(text(6, "x".repeat(256 * 1024 + 1))) }
    malformed("opaque card bytes cap") { QuoteAiNativeWire.downlink(bytes(20, ByteArray(256 * 1024 + 1))) }
    val valid = join(text(6, "body"), bytes(29, query("own", 22)), bytes(30, answer("own", 22, 33)))
    for (size in valid.indices) {
        // Cuts exactly between fields are valid partial messages; all other cuts
        // must either decode with preserved presence or throw only Malformed.
        try { QuoteAiNativeWire.downlink(valid.copyOf(size)) } catch (_: QuoteAiNativeWire.Malformed) { }
        checks++
    }
    val random = Random(71023)
    repeat(3000) {
        val blob = random.nextBytes(random.nextInt(0, 129))
        for (decode in decoders) {
            try { decode(blob) } catch (_: QuoteAiNativeWire.Malformed) { }
            checks++
        }
    }
}

private fun testIdentity() {
    val own = QuoteAiNativeIdentity(setOf("own", "image"))
    expect(own.observe(event(body = "same body", seq = -2)) == null, "same content/negative sequence not ownership")
    expect(own.observe(event(answer = answer(null, 11, 99))) == null, "unknown query cannot be claimed")
    expect(own.observe(event(query = query("other", 11))) == null, "foreign client ignored")
    expect(own.observe(event(query = query("own", 0))) == null, "nonpositive query ignored")
    expect(own.observe(event(query = byteArrayOf())) == null, "missing metadata not defaults")
    expect(own.observe(event(query = query("own", 11), answer = answer("other", 11, 99))) == null, "contradictory clients reject atomically")
    expect(own.observe(event(answer = answer(null, 11, 99))) == null, "rejected event did not bind query")
    expect(own.observe(event(query = query("own", 11), answer = answer("own", 12, 99))) == null, "contradictory query IDs reject atomically")
    expect(own.observe(event(query = query("own", 11), answer = answer("own", 11, 99, 8))) == null, "contradictory QA sequence")
    val match = own.observe(event(query = query("own", 11), answer = answer("own", 11, 99, 7), body = "not yet assistant", seq = -2))
    expect(match == QuoteAiNativeIdentity.Match(11, "own", 99), "explicit own identities match metadata only")
    expect(own.observe(event(answer = answer(null, 11, 99))) == match, "known query without client accepted")
    expect(own.observe(event(answer = answer(null, 11, 101, 8))) == null, "cross-event answer QA sequence mismatch")
    expect(own.observe(event(query = query("own", 11, 8))) == null, "cross-event query QA sequence mismatch")
    expect(own.observe(event(query = query("image", 13, 7), answer = answer("image", 13, 101, 7))) != null, "rejected QA event did not claim answer ID")
    expect(own.observe(event(answer = answer(null, 11, 99, 7))) == match, "absent sequence never clears known QA sequence")
    expect(own.observe(event(query = query("image", 11))) == null, "query cannot be rebound to another own wrap")
    expect(own.observe(event(answer = answer("other", 11, 99))) == null, "known query plus foreign client rejected")
    expect(own.observe(event(answer = answer("own", 12, 99))) == null, "answer cannot be rebound to different query")
    expect(own.observe(event(answer = answer("own", 12, -1))) == null, "invalid answer ID rejected")
    expect(own.observe(event(answer = answer("own", 12, 100))) == QuoteAiNativeIdentity.Match(12, "own", 100), "own answer metadata can establish query")
    own.close(); own.close()
    expect(own.observe(event(query = query("own", 11))) == null, "closed identity terminal")
    val capacity = QuoteAiNativeIdentity(setOf("own"))
    repeat(32) { expect(capacity.observe(event(query = query("own", it + 1L))) != null, "query capacity entry $it") }
    expect(capacity.observe(event(query = query("own", 33))) == null, "query map bounded")
    expect(capacity.observe(event(query = query("own", 1))) != null, "known query allowed at capacity")
    val answers = QuoteAiNativeIdentity(setOf("own"))
    repeat(64) { expect(answers.observe(event(answer = answer("own", 1, it + 1L))) != null, "answer capacity entry $it") }
    expect(answers.observe(event(answer = answer("own", 1, 65))) == null, "answer map bounded")
    expect(answers.observe(event(answer = answer("own", 1, 1))) != null, "known answer allowed at capacity")
    val original = mutableSetOf("own")
    val copied = QuoteAiNativeIdentity(original); original.clear(); original.add("other")
    expect(copied.observe(event(query = query("own", 1))) != null && copied.observe(event(query = query("other", 2))) == null, "owns client ID snapshot")
    val delayed = QuoteAiNativeIdentity(setOf("own"))
    expect(delayed.observe(event(answer = answer("own", 1, 1))) != null, "binding may initially lack QA sequence")
    expect(delayed.observe(event(answer = answer(null, 1, 1, 5))) != null, "first present sequence augments binding")
    expect(delayed.observe(event(answer = answer(null, 1, 1, 6))) == null, "augmented sequence cannot change")
    val separate = QuoteAiNativeIdentity(setOf("other"))
    expect(separate.observe(event(answer = answer(null, 1, 1, 5))) == null, "separate matcher has no shared query registry")
    for (ids in listOf(emptySet(), setOf(" "), setOf("own\n"), setOf("中".repeat(342)),
            setOf("x".repeat(1025)), setOf("\ud800"), setOf("\udc00"), setOf("own\ud800tail"),
            setOf("\ud800\ud800"), setOf("😀".repeat(257)), (1..33).map { "c$it" }.toSet())) {
        try { QuoteAiNativeIdentity(ids); error("accepted invalid client IDs") }
        catch (_: IllegalArgumentException) { checks++ }
    }
    for (client in listOf("x".repeat(1024), "中".repeat(341) + "a", "😀".repeat(256))) {
        val unicode = QuoteAiNativeIdentity(setOf(client))
        expect(unicode.observe(event(query = query(client, 1)))?.clientMessageId == client,
            "strict client ID UTF8 boundary retains exact Unicode identity")
        unicode.close()
    }
}

fun main() {
    testPresenceAndLaunch(); testSubmitAdmission(); testDownlinkAndStorage(); testTtsExtraInfo(); testMalformedAndBounds(); testIdentity()
    println("PASS native wire/identity: $checks checks")
    println("Boundary: descriptor-field fixtures only; no WeChat/native callback, assistant-role inference, image decode or task-final detector")
}
'''


def main() -> None:
    before = hashlib.sha256(SOURCE.read_bytes()).hexdigest()
    java, libraries, stdlib = HELPERS["compiler_tools"]()
    temp_root = Path(os.environ.get("HCHAT_TEST_TMP", str(ROOT.parent.parent)))
    try:
        with tempfile.TemporaryDirectory(prefix=".native-wire-", dir=temp_root) as td:
            folder = Path(td)
            output = folder / "out"
            output.mkdir()
            test = folder / "Main.kt"
            test.write_text(TEST, encoding="utf-8")
            arguments = ["-jvm-target", "17", "-no-stdlib", "-no-reflect", "-Werror", "-classpath", str(stdlib),
                         "-d", str(output), str(SOURCE), str(test)]
            argfile = folder / "compile.args"
            argfile.write_text("\n".join('"' + arg.replace("\\", "/").replace('"', '\\"') + '"' for arg in arguments), encoding="utf-8")
            utf8 = ["-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]
            subprocess.run([java, *utf8, "-Xmx384m", "-cp", str(libraries / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argfile)], check=True, timeout=90)
            subprocess.run([java, *utf8, "-cp", os.pathsep.join([str(output), str(stdlib)]), "t.mma.hooks.items.quoteai.MainKt"], check=True, timeout=90)
    finally:
        after = hashlib.sha256(SOURCE.read_bytes()).hexdigest()
        assert before == after, "production decoder changed during tests"
        print("PASS frozen native decoder SHA256:", after)


if __name__ == "__main__":
    main()
