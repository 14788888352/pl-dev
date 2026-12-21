package t.mma.hooks.api.model

private var assertions = 0
private var cases = 0
private fun expect(value: Boolean, label: String) {
    assertions++
    check(value) { label }
}
private fun escaped(value: String): String = value.replace("&", "&amp;")
    .replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
private fun message(refer: String, before: String = "", after: String = ""): WeChatMessage =
    WeChatMessage(11, 12, 49, 1, 1, 100, "fixture@chatroom",
        "<msg><appmsg><title>#豆饱 蓝色头发</title><type>57</type>$before$refer$after</appmsg></msg>",
        "outer-row-path", "", "", 0, "outer-row-source", "account-a")
private fun reference(content: String, extra: String = ""): String =
    "<refermsg><type>3</type><svrid>88</svrid><fromusr>other-member</fromusr>" +
        "<chatusr>fixture@chatroom</chatusr><content>$content</content>$extra</refermsg>"
private fun quote(refer: String, before: String = "", after: String = ""): WeChatQuoteMsg =
    checkNotNull(message(refer, before, after).getQuoteMsg())

fun main() {
    val md5 = "ab".repeat(16)
    val sticker = "<emoji thumb-md5='ignored' info='md5=\"bogus\"' MD5 = '${md5.uppercase()}'/>"
    val xml = "<msg>$sticker</msg>"
    for (body in listOf("<?xml version='1.0'?>$xml", "member:\n$xml", "<content>[表情]</content>$sticker")) {
        expect(WeChatMessage.currentEmojiMd5(body) == md5, "native envelope and direct sibling: $body")
        cases++
    }
    val ownCommand = "<fromusername>account-a</fromusername><img fromusername='account-a'/><refermsgid>999</refermsgid>"
    for (type in listOf(3, 47)) {
        val inner = "<content><![CDATA[<msg><fromusr>account-a</fromusr><svrid>111</svrid></msg>]]></content>"
        val head = "<refermsg><type>$type</type>$inner<chatusr>fixture@chatroom</chatusr>"
        val absent = quote("$head<emoji fromusername='account-a'/></refermsg>", ownCommand)
        expect(absent.sendTalker.isEmpty() && absent.svrId == 0L, "command or nested body cannot supply media identity")
        val other = quote("$head<fromusr><![CDATA[member-b]]></fromusr><svrid>88</svrid></refermsg>", ownCommand)
        expect(other.sendTalker == "member-b" && other.svrId == 88L, "selected sender and server ID beat nested and command identity")
        val mine = quote("<refermsg><type>$type</type><fromusr>fixture@chatroom</fromusr><chatusr>account-a</chatusr></refermsg>",
            "<emoji fromusername='member-b'/>")
        expect(mine.sendTalker == "account-a", "own group media is identified in either field order")
        cases++
    }
    for (payload in listOf(xml, escaped(xml), "<![CDATA[$xml]]>")) {
        val q = quote(reference(payload).replace("<type>3", "<type>47"), "<emoji md5='${"d".repeat(32)}'/>")
        expect(WeChatMessage.currentEmojiMd5(q.imageMetadata) == md5, "selected sticker survives quote encoding")
        cases++
    }
    val decoys = listOf("<emoji-cover md5='$md5'/>", "<emoji thumb-md5='$md5'/>",
        "<emoji md5='$md5' md5='$md5'/>", "<emoji title='x > md5=\"$md5\"'/>", "<emoji md5='$md5'/>$sticker",
        "<img>$sticker</img>", "<msgsource>$sticker</msgsource>", "<refermsg>$sticker</refermsg>",
        "<!--$sticker-->", "<![CDATA[$sticker]]>", "<title>$xml</title>", "<cover>$sticker</msg>")
    for (decoy in decoys) {
        expect(WeChatMessage.currentEmojiMd5(decoy) == null, "reject ambiguous sticker or wrong owner: $decoy")
        cases++
    }
    val cover = "<img imgpath=\"outer-cover\" href=\"outer-href\" cdnthumburl=\"outer-cdn\"/>" +
        "<msgsource><img imgpath=\"outer-source\"/></msgsource>"
    val path = "vfs://接收/图片?x=1&y=2"
    val nodes = listOf(
        "<img href=\"${escaped(path)}\"/>",
        "<image href='${escaped(path)}'/>",
        "<IMAGE XLINK:HREF=\"${escaped(path)}\"/>",
        "<img><href><![CDATA[$path]]></href></img>",
        "<image><href>${escaped(path)}</href></image>"
    )
    for (node in nodes) for (envelope in 0..2) {
        val content = when (envelope) {
            0 -> "<msg>$node</msg>"
            1 -> escaped("<msg>$node</msg>")
            else -> "<![CDATA[<msg>$node</msg>]]>"
        }
        val q = quote(reference(content), cover, cover)
        expect(q.imagePath == path, "raw/escaped/CDATA image href decoded: $node envelope=$envelope: ${q.imagePath}")
        expect(q.imageMetadata.contains("<img imgpath=\"${escaped(path)}\"/>"), "href normalized into Source imgpath contract")
        expect(!q.imageMetadata.contains("outer-"), "outer appmsg cover and msgsource isolated")
        expect(q.sendTalker == "other-member" && q.talker == "fixture@chatroom", "quote identity retained")
        val transient = WeChatMessage.fromTransient(q.talker, q.sendTalker, q.imageMetadata, 100, false,
            q.type, q.svrId, q.msgSource, "account-a", q.imagePath)
        expect(transient.msgId == 0L && transient.msgSvrId == 88L && transient.selfWxId == "account-a", "transient has only real server/account identity")
        expect(transient.sendTalker() == "other-member" && transient.imagePath == path, "transient sender/path retained")
        cases++
    }
    val source = "<img cdnthumburl=\"thumb-cdn\" cdnthumbaeskey=\"thumb-secret\" cdnthumblength=\"123\"/>"
    for (value in listOf(source, escaped(source), "<![CDATA[$source]]>")) {
        val q = quote(reference("[图片]", "<msgsource>$value</msgsource><imgpath>vfs://引用/原图</imgpath>"), cover)
        expect(q.msgSource == source, "selected refermsg msgsource preserved")
        expect(q.imagePath == "vfs://引用/原图", "selected sibling imgpath preserved")
        val parsed = WeChatMessage.fromTransient(q.talker, q.sendTalker, "<img/>", 100, false, 3, q.svrId)
            .getImageMsg(q.imageMetadata)!!
        expect(parsed.thumbUrl == "thumb-cdn" && parsed.thumbKey == "thumb-secret" && parsed.thumbLength == 123,
            "selected msgsource reaches existing image parser without reverting thumbKey")
        cases++
    }
    val native = WeChatMessage(99, 88, 3, 1, 0, 100, "fixture@chatroom",
        "member:\n<msg><img cdnthumburl=\"native-thumb\" cdnthumbaeskey=\"native-key\"/></msg>", "native-token", "", "", 0)
    val q = quote(reference("<img href=\"quoted-href\"/>", "<msgsource>$source</msgsource>"))
    val nativeImage = native.getImageMsg(q.imageMetadata)!!
    expect(nativeImage.thumbUrl == "native-thumb" && nativeImage.thumbKey == "native-key", "stored metadata has priority over reference fallback")
    cases++

    val nested = "<refermsg><type>3</type><img imgpath=\"nested-path\" href=\"nested-href\" cdnthumburl=\"nested-cdn\"/></refermsg>"
    val fake = "<!-- <refermsg><img imgpath=\"comment-cover\"/></refermsg> -->" +
        "<title><![CDATA[<refermsg><img imgpath='title-cover'/></refermsg>]]></title>"
    for (payload in listOf("<img href=\"selected-path\"/>$nested", escaped("<img href=\"selected-path\"/>$nested"), "<![CDATA[<img href=\"selected-path\"/>$nested]]>")) {
        val selected = quote(reference(payload, "<!-- <img imgpath='comment-path'/> -->"), fake + cover, nested + cover)
        expect(selected.imagePath == "selected-path", "first real reference selected with nested/CDATA references")
        expect(listOf("nested-", "comment-", "title-cover", "outer-").none(selected.imageMetadata::contains),
            "nested forward reference, comments, fake references and second reference excluded")
        cases++
    }
    for (node in listOf("<a href=\"link-cover\"/>", "<href>bare-cover</href>", "<img data-href=\"data-cover\"/>", nested)) {
        val selected = quote(reference(node), cover)
        expect(selected.imagePath.isBlank(), "non-image href and nested forwarded images are not sources: $node")
        expect(!selected.imageMetadata.contains("<img imgpath="), "non-image href never gains path authority")
        cases++
    }
    val broken = quote("<refermsg><type>3</type><content>[图片]</content>", cover)
    expect(broken.imageMetadata.isBlank() && broken.imagePath.isBlank() && broken.msgSource.isBlank(),
        "incomplete reference cannot fall back to outer cover/source")
    cases++
    val old = WeChatQuoteMsg("title", "source", "sender", "name", "talker", 3, "content", 88, "str", 100)
    expect(old.imagePath.isEmpty() && old.imageMetadata.isEmpty(), "old Kotlin quote constructor keeps default fields")
    expect(old.getImagePath().isEmpty() && old.getImageMetadata().isEmpty(), "new Java getters match default fields")
    cases++
    println("PASS 引用图片元数据: $cases cases, $assertions assertions; raw/escaped href, refermsg scope, thumbKey and identity")
}
