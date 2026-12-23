package t.mma.hooks.items.quoteai.xiaowei

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Base64

private var passed = 0
private fun expect(value: Boolean, message: String) {
    check(value) { message }
    passed++
}

private fun rejects(message: String, action: () -> Unit) {
    var rejected = false
    try { action() } catch (_: IOException) { rejected = true }
    expect(rejected, message)
}

private fun base64(value: String?): String = value?.let {
    Base64.getEncoder().encodeToString(it.toByteArray(Charsets.UTF_8))
} ?: "-"

private fun result(operation: String, bytes: ByteArray, dialogue: Long, server: Long): String = try {
    when (operation) {
        "start" -> XiaoweiWire.readStart(bytes).let { "S\t${it.roundId}\t${it.error}" }
        "receipt", "claim" -> XiaoweiWire.readReceipt(bytes, operation == "claim").let {
            "R\t${base64(it.key)}\t${it.revision}\t${it.error}\t${it.pending}"
        }
        "card" -> XiaoweiWire.card(bytes, dialogue, server)?.let { card ->
            val image = card.image
            listOf("C", card.serverId.toString(), base64(card.text), if (image == null) "0" else "1",
                base64(image?.url), base64(image?.fileId), base64(image?.key), base64(image?.fileType),
                image?.queryId?.toString() ?: "0", image?.serverId?.toString() ?: "0").joinToString("\t")
        } ?: "NULL"
        else -> error("Unknown operation: $operation")
    }
} catch (_: IOException) { "ERROR" }

private fun requestChecks(directory: File) {
    val marker = "[请求编号 01234567-89ab-cdef-0123-456789abcdef]"
    val input = XiaoweiInput("解释这段话并保留表情🙂", "引用原文\n第二行：é / 🙂", null, marker)
    val request = XiaoweiWire.textRequest("hchat_quote_中文", "reuse_🙂", input)
    File(directory, "text-request.bin").writeBytes(request)
    expect(request.isNotEmpty() && request.size <= 65_536, "bounded text request")

    // Full original character quotas remain available; the marker has a separate allowance.
    val boundary = input.copy(question = "问".repeat(2_048), quotedText = "文".repeat(8_192), marker = "m".repeat(128))
    expect(XiaoweiWire.textRequest("business", "reuse", boundary).size < 65_536, "independent marker quota")
    expect(XiaoweiWire.textRequest("b".repeat(512), "r".repeat(512), input).isNotEmpty(), "identity byte boundary")
    rejects("question quota") { XiaoweiWire.textRequest("b", "r", input.copy(question = "问".repeat(2_049))) }
    rejects("quoted quota") { XiaoweiWire.textRequest("b", "r", input.copy(quotedText = "文".repeat(8_193))) }
    rejects("marker quota") { XiaoweiWire.textRequest("b", "r", input.copy(marker = "x".repeat(129))) }
    rejects("marker single line") { XiaoweiWire.textRequest("b", "r", input.copy(marker = "m\nx")) }
    rejects("marker NUL") { XiaoweiWire.textRequest("b", "r", input.copy(marker = "m\u0000x")) }
    rejects("blank question") { XiaoweiWire.textRequest("b", "r", input.copy(question = " \n\t")) }
    rejects("blank quote") { XiaoweiWire.textRequest("b", "r", input.copy(quotedText = "\u3000")) }
    rejects("blank marker") { XiaoweiWire.textRequest("b", "r", input.copy(marker = " \t")) }
    rejects("blank business") { XiaoweiWire.textRequest(" ", "r", input) }
    rejects("identity UTF8 byte quota") { XiaoweiWire.textRequest("中".repeat(171), "r", input) }
    rejects("reuse UTF8 byte quota") { XiaoweiWire.textRequest("b", "中".repeat(171), input) }
    rejects("identity line break") { XiaoweiWire.textRequest("b\nr", "r", input) }
    rejects("invalid UTF16 input") { XiaoweiWire.textRequest("b", "r", input.copy(question = "\uD800")) }
    rejects("invalid UTF16 marker") { XiaoweiWire.textRequest("b", "r", input.copy(marker = "\uDC00")) }
    rejects("invalid UTF16 quote") { XiaoweiWire.textRequest("b", "r", input.copy(quotedText = "\uDC00")) }

    val image = File(directory, "原图-🙂.image")
    val picture = input.copy(question = "换成浅蓝背景🙂", quotedText = "", image = image)
    File(directory, "picture-request.bin").writeBytes(XiaoweiWire.pictureRequest("hchat_picture_中文", picture))
    File(directory, "image-md5.txt").writeText(XiaoweiWire.imageMd5(image), Charsets.UTF_8)
    expect(XiaoweiWire.pictureRequest("picture", picture.copy(question = "问".repeat(2_048), marker = "m".repeat(128))).isNotEmpty(), "picture marker quota")
    rejects("text excludes image") { XiaoweiWire.textRequest("b", "r", picture) }
    rejects("picture requires image") { XiaoweiWire.pictureRequest("b", input) }
    rejects("picture question quota") { XiaoweiWire.pictureRequest("b", picture.copy(question = "x".repeat(2_049))) }
    rejects("image path byte bound") { XiaoweiWire.pictureRequest("b", picture.copy(image = File("x".repeat(4_097)))) }
    rejects("missing image") { XiaoweiWire.imageMd5(File(directory, "missing.image")) }
    rejects("directory image") { XiaoweiWire.imageMd5(directory) }
    val empty = File(directory, "empty.image").also { it.writeBytes(byteArrayOf()) }
    rejects("empty image") { XiaoweiWire.imageMd5(empty) }

    Thread.currentThread().interrupt()
    var interrupted = false
    try { XiaoweiWire.imageMd5(image) } catch (_: InterruptedIOException) { interrupted = true }
    expect(Thread.interrupted() && interrupted, "streaming digest honours interruption")

    // Override metadata reads deterministically, without timing a racing writer thread.
    val wrongSize = object : File(image.absolutePath) {
        override fun length(): Long = super.length() + 1L
    }
    rejects("digest exact length") { XiaoweiWire.imageMd5(wrongSize) }
    val changedTime = object : File(image.absolutePath) {
        var calls = 0
        override fun lastModified(): Long = super.lastModified() + calls++
    }
    rejects("digest modified time") { XiaoweiWire.imageMd5(changedTime) }
    val shrunk = object : File(image.absolutePath) {
        override fun length(): Long = super.length() - 1L
    }
    rejects("digest growing stream") { XiaoweiWire.imageMd5(shrunk) }
}

private fun adversarialChecks() {
    val random = java.util.Random(80_3220L)
    // These are safety probes, not claims about business meaning of random wire bytes.
    repeat(1_024) {
        val bytes = ByteArray(random.nextInt(129)).also(random::nextBytes)
        for (operation in listOf("start", "receipt", "claim", "card")) {
            result(operation, bytes, 101, 202)
            passed++ // result only handles expected IOException; unchecked failures escape.
        }
    }
}

fun main(arguments: Array<String>) {
    val directory = File(arguments.single())
    val rows = File(directory, "vectors.tsv").readLines(Charsets.UTF_8)
    for (row in rows) {
        val fields = row.split('\t')
        check(fields.size == 6) { "Invalid fixture: $row" }
        val bytes = Base64.getDecoder().decode(fields[2])
        val expected = String(Base64.getDecoder().decode(fields[5]), Charsets.UTF_8)
        val actual = result(fields[1], bytes, fields[3].toLong(), fields[4].toLong())
        expect(actual == expected, "${fields[0]}: expected <$expected>, got <$actual>")
    }
    requestChecks(directory)
    adversarialChecks()
    println("PASS $passed Kotlin runtime checks (${rows.size} independent protobuf vectors)")
}
