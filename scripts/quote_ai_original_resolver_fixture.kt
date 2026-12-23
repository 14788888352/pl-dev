package t.mma.hooks.items.quoteai

import java.io.InterruptedIOException
import t.mma.hooks.api.model.WeChatMessage
import t.mma.hooks.api.model.WeChatQuoteMsg

private const val ACCOUNT = "wxid-self"
private const val CHAT = "friend"
private const val TIME = 1_800_000_000_123L
private val MD5 = "a".repeat(32)
private var assertions = 0
private fun expect(value: Boolean, reason: String) { assertions++; check(value) { reason } }
private fun image(md5: String = MD5) = "<msg><img md5=\"$md5\" imgpath=\"untrusted-quote-path\"/></msg>"
private fun row(id: Long = 10, time: Long = TIME, talker: String = CHAT, account: String = ACCOUNT,
                sent: Int = 1, type: Int = 3, xml: String = image()): WeChatMessage =
    WeChatMessage(id, 0, type, 1, sent, time, talker, xml, "stored-only-path", "", "", 0, "", account)
private fun quote(time: Long = TIME, sender: String = ACCOUNT, talker: String = CHAT,
                  type: Int = 3, strId: String = "", svr: Long = 0, metadata: String = image()): WeChatQuoteMsg =
    WeChatQuoteMsg("question", "", sender, "self", talker, type, "[图片]", svr, strId, time,
        "/poisoned/quote/path", metadata)

private class Query(var rows: List<WeChatMessage>) {
    var reads = 0
    var waits = 0
    var before: ((Int) -> Unit)? = null
    val ranges = mutableListOf<LongRange>()
    val read: (String, Long, Long, Int) -> List<WeChatMessage> = { talker, start, end, limit ->
        expect(talker == CHAT && limit == 32, "query is scoped and bounded")
        ranges += start..end
        reads++
        before?.invoke(reads)
        rows
    }
    fun resolve(q: WeChatQuoteMsg = quote(), enabled: Boolean = true, account: String = ACCOUNT,
                talker: String = CHAT, commandId: Long = 99, commandTime: Long = TIME + 1_000,
                active: () -> Boolean = { true }): WeChatMessage? =
        QuoteAiOriginalResolver.resolveMissingOutgoingImage(enabled, account, talker, commandId, commandTime,
            q, read, active, { waits++ })
}

fun main() {
    val real = row()
    Query(listOf(real)).also { q ->
        expect(q.resolve() === real, "unique complete identity returns the exact stored row")
        expect(q.reads == 1 && q.waits == 0 && q.ranges.single() == TIME..TIME, "millisecond precision is exact")
        expect(real.imagePath == "stored-only-path", "resolver never imports quote path")
    }
    Query(listOf(real)).also { q ->
        expect(q.resolve(quote(time = TIME / 1000)) === real, "second timestamp matches stored milliseconds only in that second")
        expect(q.ranges.single() == TIME / 1000 * 1000..TIME / 1000 * 1000 + 999, "seconds map to one bounded second")
    }
    for (bad in listOf(
        row(talker = "other"), row(account = "other"), row(account = ""), row(sent = 0), row(type = 47),
        row(id = 0), row(id = 99), row(time = TIME + 1), row(xml = image("b".repeat(32))),
        row(xml = "[图片]"), row(xml = "<msg><img cdnthumbmd5=\"$MD5\"/></msg>"),
        row(xml = "<msg><appmsg><img md5=\"$MD5\"/></appmsg></msg>"),
        row(xml = "<msg><refermsg><img md5=\"$MD5\"/></refermsg></msg>"),
        row(xml = "<!-- ${image()} -->"), row(xml = "<![CDATA[${image()}]]>"),
        row(xml = "<msg><img md5=\"$MD5\" md5=\"$MD5\"/></msg>"),
        row(xml = "<msg><img md5=\"$MD5\"/><img md5=\"$MD5\"/></msg>"),
        row(xml = "<msg><img md5=\"$MD5\"></wrong>"),
        row(xml = image() + "<other/>"), row(xml = "<other/>" + image()),
        row(xml = image() + "<!-- comment -->"), row(xml = "<!-- comment -->" + image()),
        row(xml = "text" + image()), row(xml = image() + "text"),
        row(xml = "<msg><img md5=\"$MD5\"/><appmsg/></msg>"),
        row(xml = "<msg><img md5=\"$MD5\"/><![CDATA[${image()}]]></msg>")
    )) Query(listOf(bad)).also { q ->
        expect(q.resolve() == null, "foreign, ambiguous, wrong-time or non-image identity rejected")
        expect(q.reads == 3 && q.waits == 2, "unmatched identity has finite retries")
    }
    for (bad in listOf(
        quote(time = 0), quote(time = -1), quote(sender = "other"), quote(talker = "other"),
        quote(type = 47), quote(strId = "10"), quote(svr = 100), quote(time = TIME + 10_000),
        quote(metadata = ""), quote(metadata = "[图片]"), quote(metadata = image("xyz")),
        quote(metadata = "<appmsg><img md5=\"$MD5\"/></appmsg>"),
        quote(metadata = "<!-- ${image()} -->"), quote(metadata = "<![CDATA[${image()}]]>"),
        quote(metadata = "<refermsg>${image()}</refermsg>"),
        quote(metadata = "<msg><img md5=\"$MD5\"/><img md5=\"$MD5\"/></msg>")
    )) Query(listOf(real)).also { q ->
        expect(q.resolve(bad) == null && q.reads == 0, "ineligible reference never queries storage")
    }
    Query(listOf(real)).also { q ->
        expect(q.resolve(enabled = false) == null && q.reads == 0, "non-target version gate avoids all work")
        expect(q.resolve(account = "") == null && q.reads == 0, "unknown account fails closed")
        expect(q.resolve(commandId = 0) == null && q.reads == 0, "only a real command row can own fallback")
    }
    Query(listOf(real, row(id = 11))).also { q ->
        expect(q.resolve() == null && q.reads == 1 && q.waits == 0, "duplicate image/time identity is ambiguous")
    }
    Query(List(32) { row(id = it.toLong() + 100) }).also { q ->
        expect(q.resolve() == null && q.reads == 1 && q.waits == 0, "saturated query cannot establish uniqueness")
    }
    Query(emptyList()).also { q ->
        q.before = { if (it == 3) q.rows = listOf(real) }
        expect(q.resolve() === real && q.reads == 3 && q.waits == 2, "late committed original binds within fixed read budget")
    }
    Query(listOf(real)).also { q ->
        expect(q.resolve(quote(strId = "not-a-local-id")) === real, "non-numeric strid uses strict identity evidence")
        expect(q.resolve(quote(metadata = image(MD5.uppercase()))) === real, "digest comparison ignores hex case only")
    }
    Query(listOf(row(time = TIME + 100))).also { q ->
        expect(q.resolve(quote(time = TIME / 1000), commandTime = TIME) == null,
            "same-second reference cannot bind a row created after the command's exact millisecond")
    }
    Query(listOf(row(xml = "<?xml version=\"1.0\"?>" + image()))).also { q ->
        expect(q.resolve()?.msgId == real.msgId, "stored image permits one leading XML declaration")
    }
    Query(listOf(real)).also { q ->
        var activeReads = 0
        try { q.resolve(active = { ++activeReads < 3 }); error("expected revoked result") }
        catch (_: InterruptedIOException) { expect(q.reads == 1 && activeReads == 3, "task/account epoch is checked again immediately before delivery") }
    }
    Query(listOf(real)).also { q ->
        try { q.resolve(active = { false }); error("expected cancellation") }
        catch (_: InterruptedIOException) { expect(q.reads == 0, "cancelled task does not query") }
    }
    Query(listOf(real)).also { q ->
        q.before = { Thread.currentThread().interrupt() }
        try { q.resolve(); error("expected interruption") }
        catch (_: InterruptedIOException) { expect(q.reads == 1, "cancelled result is discarded") }
        finally { Thread.interrupted() }
    }
    // Parse a real outgoing command envelope: outer covers and nested references stay unselected.
    val commandXml = "<msg><appmsg><title>#豆包 识图</title><type>57</type><img md5=\"${"b".repeat(32)}\"/>" +
        "<refermsg><type>3</type><fromusr>$CHAT</fromusr><chatusr>$ACCOUNT</chatusr>" +
        "<svrid>0</svrid><createtime>$TIME</createtime><content><![CDATA[${image()}]]></content>" +
        "</refermsg></appmsg></msg>"
    val command = WeChatMessage(99, 0, 49, 1, 1, TIME + 1_000, CHAT, commandXml, "outer-cover", "", "", 0, "", ACCOUNT)
    val parsed = checkNotNull(command.getQuoteMsg())
    Query(listOf(real)).also { q ->
        expect(parsed.strId.isBlank() && parsed.svrId == 0L && parsed.sendTalker == ACCOUNT, "real XML exposes missing-ID self quote")
        expect(command.selectedQuoteCreateTime() == TIME, "direct refermsg createtime is selected")
        expect(q.resolve(parsed) === real, "production parser and resolver recover the stored outgoing row")
    }
    for (selected in listOf(
        "<msg><img md5=\"$MD5\" href=\"vfs://selected-original\"/></msg>",
        "<msg><img md5=\"$MD5\"><href>vfs://selected-original</href></img></msg>"
    )) {
        val source = WeChatMessage(104, 0, 49, 1, 1, TIME + 1_000, CHAT,
            commandXml.replace(image(), selected), "outer-cover", "", "", 0, "", ACCOUNT)
        val publicQuote = checkNotNull(source.getQuoteMsg())
        expect(publicQuote.imageMetadata.contains("<img imgpath=\"vfs://selected-original\"/>"),
            "public parser keeps its existing href-to-path normalization")
        Query(listOf(real)).also { q ->
            expect(q.resolve(publicQuote.copy(createTime = source.selectedQuoteCreateTime(),
                imageMetadata = source.selectedQuoteImageMetadata())) === real,
                "identity recovery reads selected image before synthetic path fragments")
            expect(q.reads == 1, "href normalization does not suppress a unique original lookup")
        }
    }
    val nestedOnlyXml = "<msg><createtime>${TIME + 10_000}</createtime><appmsg><type>57</type>" +
        "<refermsg><type>3</type><fromusr>$CHAT</fromusr><chatusr>$ACCOUNT</chatusr>" +
        "<content><![CDATA[<msg><createtime>$TIME</createtime>${image()}</msg>]]></content>" +
        "</refermsg></appmsg></msg>"
    val nestedOnly = WeChatMessage(100, 0, 49, 1, 1, TIME + 1_000, CHAT, nestedOnlyXml, "outer-cover", "", "", 0, "", ACCOUNT)
    expect(nestedOnly.selectedQuoteCreateTime() == 0L, "nested content createtime is never promoted to selected envelope")
    val outerOnlyXml = "<msg><createtime>$TIME</createtime><appmsg><type>57</type>" +
        "<refermsg><type>3</type><fromusr>$CHAT</fromusr><chatusr>$ACCOUNT</chatusr>" +
        "<content><![CDATA[${image()}]]></content></refermsg></appmsg></msg>"
    val outerOnly = WeChatMessage(101, 0, 49, 1, 1, TIME + 1_000, CHAT, outerOnlyXml, "outer-cover", "", "", 0, "", ACCOUNT)
    expect(outerOnly.selectedQuoteCreateTime() == 0L, "outer command createtime is never used as selected time")
    val cdataTimeXml = "<msg><appmsg><type>57</type><refermsg><type>3</type>" +
        "<fromusr>$CHAT</fromusr><chatusr>$ACCOUNT</chatusr>" +
        "<createtime><![CDATA[$TIME]]></createtime><content><![CDATA[${image()}]]></content>" +
        "</refermsg></appmsg></msg>"
    val cdataTime = WeChatMessage(102, 0, 49, 1, 1, TIME + 1_000, CHAT, cdataTimeXml, "outer-cover", "", "", 0, "", ACCOUNT)
    expect(cdataTime.selectedQuoteCreateTime() == TIME, "direct CDATA createtime is decoded")
    val duplicateTimeXml = "<msg><appmsg><type>57</type><refermsg><type>3</type>" +
        "<fromusr>$CHAT</fromusr><chatusr>$ACCOUNT</chatusr>" +
        "<createtime>$TIME</createtime><createtime>${TIME + 1}</createtime>" +
        "<content><![CDATA[${image()}]]></content></refermsg></appmsg></msg>"
    val duplicateTime = WeChatMessage(103, 0, 49, 1, 1, TIME + 1_000, CHAT, duplicateTimeXml, "outer-cover", "", "", 0, "", ACCOUNT)
    expect(duplicateTime.selectedQuoteCreateTime() == 0L, "duplicate direct createtime fails closed")
    val duplicateSameTimeXml = "<msg><appmsg><type>57</type><refermsg><type>3</type>" +
        "<fromusr>$CHAT</fromusr><chatusr>$ACCOUNT</chatusr>" +
        "<createtime>$TIME</createtime><createtime>$TIME</createtime>" +
        "<content><![CDATA[${image()}]]></content></refermsg></appmsg></msg>"
    val duplicateSameTime = WeChatMessage(104, 0, 49, 1, 1, TIME + 1_000, CHAT, duplicateSameTimeXml, "outer-cover", "", "", 0, "", ACCOUNT)
    expect(duplicateSameTime.selectedQuoteCreateTime() == 0L, "duplicate equal direct createtime fails closed")
    val missingTimeXml = "<msg><appmsg><type>57</type><refermsg><type>3</type>" +
        "<fromusr>$CHAT</fromusr><chatusr>$ACCOUNT</chatusr>" +
        "<content><![CDATA[${image()}]]></content></refermsg></appmsg></msg>"
    val missingTime = WeChatMessage(105, 0, 49, 1, 1, TIME + 1_000, CHAT, missingTimeXml, "outer-cover", "", "", 0, "", ACCOUNT)
    expect(missingTime.selectedQuoteCreateTime() == 0L, "missing direct createtime fails closed")
    println("PASS missing-ID original resolver: $assertions assertions")
}
