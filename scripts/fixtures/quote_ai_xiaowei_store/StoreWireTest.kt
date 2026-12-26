package t.mma.hooks.items.quoteai.xiaowei

import storefixture.FixtureDb as db
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

private fun number(value: Long): ByteArray {
    var n = value
    val output = ByteArrayOutputStream()
    while (n and -128L != 0L) { output.write((n.toInt() and 127) or 128); n = n ushr 7 }
    output.write(n.toInt())
    return output.toByteArray()
}
private fun numeric(tag: Int, value: Long): ByteArray = number((tag shl 3).toLong()) + number(value)
private fun data(tag: Int, value: ByteArray): ByteArray = number(((tag shl 3) or 2).toLong()) + number(value.size.toLong()) + value
private fun text(tag: Int, value: String): ByteArray = data(tag, value.toByteArray(Charsets.UTF_8))
private fun meta(dialogue: Long, server: Long): ByteArray = numeric(5, dialogue) + numeric(6, server)
private fun textCard(dialogue: Long, server: Long, value: String): ByteArray = data(1,
    numeric(1, 30) + data(12, meta(dialogue, server)) + data(16, text(2, value)))
private fun imageCard(dialogue: Long, server: Long, url: String = "https://fixture.invalid/image",
                      fileId: String = "", key: String = ""): ByteArray = data(1,
    numeric(1, 1) + data(12, meta(dialogue, server)) + data(3, text(1, url) + text(2, fileId) + text(3, key) + text(4, "2")))

private fun markdownCases(root: File) {
    val url = "http://wxapp.tc.qq.com/285/20304/stodownload?m=&filekey=fixture%2Bkey&is_aigc=1&task_id=fixture"
    for (order in listOf("text-first", "resource-first", "both", "foreign", "different-url", "changed-credentials")) {
        db.reset(File(root, order))
        File(db.root, "ChatBot/chatbot_message.sqlite3").apply { parentFile.mkdirs(); writeText("synthetic presence") }
        val marker = "[请求编号 markdown-$order]"
        XiaoweiMessageStore(db.javaClass.classLoader) { true }.use { store ->
            store.begin(marker)
            db.add(1, direction = 1, type = 1, blob = XiaoweiWire.textRequest("hchat-fixture", "reuse-fixture",
                XiaoweiInput("改衣服", "quoted", null, marker)))
            fun addText() = db.add(2, server = 502, blob = textCard(if (order == "foreign") 78 else 77, 502, "已修改\n![]($url)"))
            fun addImage() = db.add(3, type = 1, server = 601, blob = imageCard(77, 601, url, "file", "key"))
            if (order == "resource-first") {
                addImage()
                check(store.read()!!.image!!.let { it.serverId == 601L && !it.fromMarkdown })
                addText()
            } else {
                addText()
                if (order == "text-first" || order == "different-url" || order == "changed-credentials") {
                    val first = checkNotNull(store.read())
                    check(first.text == "已修改" && first.textServerId == 502L)
                    check(first.image!!.let { it.fromMarkdown && it.serverId == 502L && it.queryId == 77L && it.url == url })
                }
                addImage()
            }
            val result = checkNotNull(store.read())
            check(result.image!!.let { it.url == url && it.fileId == "file" && it.key == "key" && it.serverId == 601L && !it.fromMarkdown })
            check(result.text == if (order == "foreign") null else "已修改")
            if (order == "different-url" || order == "changed-credentials") {
                val changed = imageCard(77, 601, if (order == "different-url") url + "-other" else url,
                    "file", if (order == "changed-credentials") "different-key" else "key")
                db.execute("UPDATE chatbot_message SET cardWrapListData=? WHERE localId=?", changed, 3)
                try { store.read(); error("expected conflicting resource rejection") } catch (_: IOException) { }
            }
        }
        check(db.cursorOpened == db.cursorClosed && db.coreClosed == 0)
    }
    val rich = XiaoweiImage(url, "file", "key", "2", 77, 601)
    val bare = XiaoweiImage(url, null, null, "2", 77, 502, fromMarkdown = true)
    check(bare.mergeDescriptor(rich) === rich && rich.mergeDescriptor(bare) === rich)
    val resourceUrlOnly = rich.copy(fileId = null, key = null)
    check(bare.mergeDescriptor(resourceUrlOnly) === resourceUrlOnly && resourceUrlOnly.mergeDescriptor(bare) === resourceUrlOnly)
    check(bare.copy(fileId = "file").mergeDescriptor(rich.copy(fileId = null))!!.let { it.fileId == null && it.key == "key" && !it.fromMarkdown })
    check(rich.mergeDescriptor(bare.copy(queryId = 78)) == null)
    check(rich.mergeDescriptor(bare.copy(key = "conflict")) == null)
    check(rich.mergeDescriptor(rich.copy(serverId = 602)) == null)
    check(bare.mergeDescriptor(bare.copy(serverId = 503)) == null)
    println("PASS production Store+Wire Markdown image integration: six SQLite scenarios, same-resource descriptor enrichment without credential mixing, unchanged ambiguity/identity/cursor gates")
}

fun main(args: Array<String>) {
    db.start(args[1], args[2])
    try {
        db.reset(File(args[0]))
        File(db.root, "ChatBot/chatbot_message.sqlite3").apply { parentFile.mkdirs(); writeText("synthetic WCDB presence fixture") }
        var active = true
        val marker = "[请求编号 6b6291c5-ae55-40f7-83b5-5adfa209e580]"
        val input = XiaoweiInput("explain", "quoted", null, marker)
        val request = XiaoweiWire.textRequest("hchat-fixture", "reuse-fixture", input)
        db.add(1, direction = 1, type = 1, blob = request)
        db.add(2, server = 500, blob = textCard(77, 500, "旧缓存答案"))
        db.opened = false
        XiaoweiMessageStore(db.javaClass.classLoader) { active }.use { store ->
            store.begin(marker)
            check(db.nativeQueries == 0 && db.readOnlyOpened == 1 && db.readOnlyClosed == 1 && db.readOnlyFlags == 17)
            check(store.read() == null)
            db.opened = true
            check(store.read() == null) // The read-only watermark excludes the real old PB request and result.
            db.add(3, direction = 1, type = 1, blob = request)
            db.add(4, server = 501, blob = textCard(78, 501, "wrong query"))
            check(store.read() == null)
            db.add(5, server = 502, blob = textCard(77, 502, "完整答案一"))
            val old = checkNotNull(store.read())
            check(old.text == "完整答案一" && old.textServerId == 502L && old.newText)
            check(!store.read()!!.newText)
            XiaoweiRequestCoordinator().let { coordinator ->
                coordinator.report(XiaoweiReport(7001, 0, "trace-a"))
                coordinator.update(old)
                check(coordinator.snapshot().let { it.text == "完整答案一" && it.newText && !it.textEnded })
                // The same actual SQLite row/SVRID changes its complete body to empty.
                db.execute("UPDATE chatbot_message SET cardWrapListData=? WHERE localId=?", textCard(77, 502, ""), 5)
                val cleared = checkNotNull(store.read())
                check(cleared.text == "" && cleared.textServerId == 502L && cleared.newText)
                coordinator.update(cleared)
                check(coordinator.snapshot().let { it.text == "" && it.newText && !it.textEnded })
                coordinator.report(XiaoweiReport(7001, 502, "trace-a"))
                check(coordinator.snapshot().let { it.text == "" && !it.textEnded })
                val repeated = checkNotNull(store.read())
                check(repeated.text == "" && repeated.textServerId == 502L && !repeated.newText)
                coordinator.update(repeated)
                check(coordinator.snapshot().let { it.text == "" && !it.textEnded })
                // Pure whitespace also replaces the old full text and never completes.
                db.execute("UPDATE chatbot_message SET cardWrapListData=? WHERE localId=?", textCard(77, 502, " \n\t"), 5)
                val whitespace = checkNotNull(store.read())
                check(whitespace.text == " \n\t" && whitespace.textServerId == 502L && whitespace.newText)
                coordinator.update(whitespace)
                check(coordinator.snapshot().let { it.text == " \n\t" && it.newText && !it.textEnded })
                coordinator.close()
            }
            check(XiaoweiWire.card(imageCard(77, 601), 77, 601)?.text == null)
            db.add(6, server = 503, blob = textCard(77, 503, "完整答案二"))
            db.add(7, server = 601, type = 1, blob = imageCard(77, 601))
            check(store.read()!!.let { it.text == "完整答案二" && it.textServerId == 503L && it.image?.serverId == 601L })
            db.add(8, server = 602, type = 1, blob = imageCard(77, 602))
            try { store.read(); error("expected a second-image ambiguity") } catch (expected: IOException) { }
            active = false
            check(store.read() == null)
        }
        check(db.cursorOpened == db.cursorClosed && db.coreClosed == 0 && db.readOnlyOpened == db.readOnlyClosed)
        println("PASS production Store+Wire+Coordinator integration: unopened native pool/read-only baseline excludes old real PB; real SQLite old-to-empty same-SVRID then final never restores old text; whitespace clear, image-only null, marker, double identity, full snapshots and cursor lifecycle")
        markdownCases(File(args[0], "markdown"))
    } finally {
        db.stop()
    }
}
