package t.mma.hooks.api.model

class WeChatMessage(
    @JvmField val msgId: Long,
    @JvmField val msgSvrId: Long,
    @JvmField val type: Int,
    @JvmField val status: Int,
    @JvmField val isSend: Int,
    @JvmField val createTime: Long,
    talker: String?,
    content: String?,
    imagePath: String?,
    reserved: String?,
    translatedContent: String?,
    @JvmField val flag: Int,
    msgSource: String?,
    selfWxId: String?
) {
    @JvmField val talker: String = talker.orEmpty()
    @JvmField val content: String = content.orEmpty()
    @JvmField val imagePath: String = imagePath.orEmpty()
    @JvmField val reserved: String = reserved.orEmpty()
    @JvmField val translatedContent: String = translatedContent.orEmpty()
    @JvmField val msgSource: String = msgSource.orEmpty()
    @JvmField val selfWxId: String = selfWxId.orEmpty()

    constructor(
        msgId: Long,
        msgSvrId: Long,
        type: Int,
        status: Int,
        isSend: Int,
        createTime: Long,
        talker: String?,
        content: String?,
        imagePath: String?,
        reserved: String?,
        translatedContent: String?,
        flag: Int
    ) : this(
        msgId,
        msgSvrId,
        type,
        status,
        isSend,
        createTime,
        talker,
        content,
        imagePath,
        reserved,
        translatedContent,
        flag,
        "",
        ""
    )

    fun getMsgId(): Long = msgId

    fun getType(): Int = type

    fun getCreateTime(): Long = createTime

    fun getTalker(): String = talker

    fun getSendTalker(): String = sendTalker()

    fun getContent(): String = content

    fun getMsgSource(): String {
        // Preserve source priority while avoiding XML work after an earlier hit.
        val raw = msgSource.takeIf { it.isNotBlank() }
            ?: xmlSection(withoutQuotedMessage(content), "msgsource").takeIf { it.isNotBlank() }
            ?: xmlSection(withoutQuotedMessage(bodyContent()), "msgsource").takeIf { it.isNotBlank() }
            ?: xmlSection(withoutQuotedMessage(reserved), "msgsource")
        return unescapeXml(raw)
    }

    fun getAtUserList(): List<String> {
        return parseAtUserList(getMsgSource())
    }

    fun getEffectiveAtUserList(): List<String> {
        return when (getAtMentionType()) {
            AtMentionType.AT_ALL -> listOf("notify@all")
            AtMentionType.ANNOUNCEMENT_ALL -> listOf("announcement@all")
            else -> getAtUserList()
        }
    }

    fun getAtMentionType(): AtMentionType {
        return classifyAtMention(getMsgSource(), bodyContent(), selfWxId)
    }

    fun isAnnounceAll(): Boolean {
        return getAtMentionType() == AtMentionType.ANNOUNCEMENT_ALL
    }

    fun isNotifyAll(): Boolean {
        return getAtMentionType() == AtMentionType.AT_ALL
    }

    fun isAtMe(selfWxId: String?): Boolean {
        return classifyAtMention(getMsgSource(), bodyContent(), selfWxId) == AtMentionType.AT_ME
    }

    fun isAtMe(): Boolean = isAtMe(selfWxId)

    fun isOutgoing(): Boolean = isSend == 1

    fun isIncoming(): Boolean = isSend == 0

    fun isSend(): Boolean = isOutgoing()

    fun isFromGroup(): Boolean = isGroupChat()

    fun isPrivateChat(): Boolean = talker.isNotBlank() && !isGroupChat() && !isOfficialAccount()

    fun isOpenIM(): Boolean = talker.endsWith("@openim")

    fun isGroupChat(): Boolean = isGroupTalker(talker)

    fun isChatroom(): Boolean = talker.endsWith("@chatroom")

    fun isImChatroom(): Boolean = talker.endsWith("@im.chatroom")

    fun isOfficialAccount(): Boolean = talker.endsWith("@app") ||
        talker.startsWith("gh_") ||
        talker == "newsapp"

    fun sendTalker(): String {
        if (isOutgoing()) return talker
        val prefixEnd = content.indexOf(":\n")
        if (isGroupChat() && prefixEnd > 0) return normalizeUsername(content.substring(0, prefixEnd))
        if (isGroupChat() && isEmoji()) {
            val emojiSender = cleanXmlText(firstNotBlank(
                xmlAttr(bodyContent(), "fromusername"),
                xmlTag(bodyContent(), "fromusername")
            ))
            if (emojiSender.isNotBlank() && !isGroupTalker(emojiSender)) return emojiSender
        }
        return talker
    }

    fun bodyContent(): String {
        val prefixEnd = content.indexOf(":\n")
        if (isGroupChat() && prefixEnd > 0) {
            return content.substring(prefixEnd + 2)
        }
        return content
    }

    fun xml(): String = extractXml(bodyContent())

    fun isText(): Boolean = WeChatMessageTypes.isText(type)

    fun isImage(): Boolean = WeChatMessageTypes.isImage(type)

    fun isVoice(): Boolean = WeChatMessageTypes.isVoice(type)

    fun isVideo(): Boolean = WeChatMessageTypes.isVideo(type)

    fun isEmoji(): Boolean = WeChatMessageTypes.isEmoji(type)

    fun isLocation(): Boolean = WeChatMessageTypes.isLocation(type)

    fun isApp(): Boolean = WeChatMessageTypes.isApp(type)

    fun isShareCard(): Boolean = type == 42 || type == 66

    fun isVoip(): Boolean = type == 50 || type == 1000052 || type == 1000053

    fun isVoipVoice(): Boolean = type == 50 || type == 1000052

    fun isVoipVideo(): Boolean = type == 1000053

    fun isSystem(): Boolean = WeChatMessageTypes.isSystem(type)

    fun isRecalled(): Boolean = type == WeChatMessageTypes.RECALLED ||
        content.contains("<revokemsg", ignoreCase = true) ||
        content.contains("revokemsg", ignoreCase = true) ||
        content.contains("revoke_msg", ignoreCase = true) ||
        content.contains("撤回")

    fun isRedPacket(): Boolean {
        val raw = bodyContent()
        val nativeUrl = xmlTag(raw, "nativeurl").lowercase()
        return nativeUrl.contains("receivehongbao", ignoreCase = true) ||
            nativeUrl.contains("wxhb", ignoreCase = true) ||
            nativeUrl.contains("hongbao", ignoreCase = true) ||
            raw.contains("receivehongbao", ignoreCase = true) ||
            raw.contains("wxhb_personalreceive", ignoreCase = true) ||
            raw.contains("/hongbao/", ignoreCase = true) ||
            xmlTag(raw, "type") == "2001"
    }

    fun isTransfer(): Boolean {
        val raw = bodyContent()
        val appType = appMsgType()
        return (isApp() && (appType == 2000 || appType == 2011)) ||
            (raw.contains("<wcpayinfo>", ignoreCase = true) &&
                (raw.contains("<transferid>", ignoreCase = true) ||
                raw.contains("<transcationid>", ignoreCase = true) ||
                raw.contains("<transactionid>", ignoreCase = true) ||
                raw.contains("transfer_id=", ignoreCase = true) ||
                raw.contains("trans_id=", ignoreCase = true) ||
                raw.contains("transferoperation", ignoreCase = true)))
    }

    fun isQuote(): Boolean {
        val raw = bodyContent()
        return appMsgType() == 57 ||
            raw.contains("<refermsg>", ignoreCase = true) ||
            raw.contains("<referfromusr>", ignoreCase = true) ||
            raw.contains("<refermsgid>", ignoreCase = true)
    }

    fun isPat(): Boolean {
        val raw = bodyContent()
        return isSystem() && (
            raw.contains("pattedUser", ignoreCase = true) ||
            raw.contains("pattedusername", ignoreCase = true) ||
            raw.contains("拍了拍")
        )
    }

    fun isFile(): Boolean {
        val raw = bodyContent()
        if (!isApp()) return false
        val appType = appMsgType()
        if (appType > 0) return appType == 6
        return raw.contains("<fileext>", ignoreCase = true) ||
            raw.contains("<filename>", ignoreCase = true) ||
            raw.contains("<cdnattachurl>", ignoreCase = true)
    }

    fun isLink(): Boolean = isApp() && (appMsgType() == 4 || appMsgType() == 5)

    fun isMusic(): Boolean = isApp() && (appMsgType() == 3 || appMsgType() == 76)

    fun isMiniProgram(): Boolean = isApp() && (appMsgType() == 33 || appMsgType() == 36)

    fun appMsgType(): Int = xmlTag(bodyContent(), "type").toIntOrNull() ?: 0

    fun getAppMsgType(): Int = appMsgType()

    fun nativeUrl(): String = xmlTag(bodyContent(), "nativeurl")

    fun getImageMsg(): WeChatImageMsg? = getImageMsg("")

    /** The fallback belongs to this already identity-checked quote; the database message wins. */
    fun getImageMsg(fallbackContent: String): WeChatImageMsg? {
        if (!isImage()) return null
        fun imageXml(value: String): String {
            val raw = extractXml(value).trim()
            // Quoted content may still have one XML-escaped/CDATA envelope around its image XML.
            return unescapeXml(raw.removePrefix("<![CDATA[").removeSuffix("]]>"))
        }
        val primary = imageXml(bodyContent())
        val fallback = imageXml(fallbackContent)
        fun value(name: String): String = firstNotBlank(
            xmlAttr(primary, name), xmlTag(primary, name), xmlAttr(fallback, name), xmlTag(fallback, name)
        ).trim()
        fun length(name: String): Int {
            // Keep malformed/overflowing declarations positive so callers enforce their size limit.
            fun parsed(raw: String): Int? = raw.trim().takeIf { it.isNotEmpty() }?.let {
                it.toLongOrNull()?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt()
                    ?: if (it.all(Char::isDigit)) Int.MAX_VALUE else null
            }
            val primaryLength = parsed(firstNotBlank(xmlAttr(primary, name), xmlTag(primary, name)))
            val fallbackLength = parsed(firstNotBlank(xmlAttr(fallback, name), xmlTag(fallback, name)))
            return primaryLength?.takeIf { it > 0 } ?: fallbackLength ?: primaryLength ?: 0
        }
        return WeChatImageMsg(
            md5 = value("md5"),
            bigImgUrl = value("cdnbigimgurl"),
            midImgUrl = value("cdnmidimgurl"),
            thumbUrl = value("cdnthumburl"),
            key = value("aeskey"),
            bigLength = length("hdlength"),
            midLength = length("length"),
            thumbLength = length("cdnthumblength"),
            thumbKey = value("cdnthumbaeskey")
        )
    }

    fun getVideoMsg(): WeChatVideoMsg? {
        if (!isVideo() && type != 62) return null
        val raw = bodyContent()
        return WeChatVideoMsg(
            md5 = firstNotBlank(xmlAttr(raw, "md5"), xmlTag(raw, "md5")),
            newMd5 = firstNotBlank(xmlAttr(raw, "newmd5"), xmlTag(raw, "newmd5")),
            cdnVideoUrl = firstNotBlank(xmlAttr(raw, "cdnvideourl"), xmlTag(raw, "cdnvideourl")),
            aesKey = firstNotBlank(xmlAttr(raw, "aeskey"), xmlTag(raw, "aeskey")),
            length = firstNotBlank(xmlAttr(raw, "length"), xmlTag(raw, "length")).toLongOrNull() ?: 0L,
            playLength = firstNotBlank(xmlAttr(raw, "playlength"), xmlTag(raw, "playlength")).toIntOrNull() ?: 0
        )
    }

    // Internal text-only readers share decoding/fallback with the full model.
    internal fun quoteTitle(): String? =
        if (isQuote()) quoteTitleFrom(bodyContent()) else null

    internal fun quoteContent(): String? {
        if (!isQuote()) return null
        val raw = bodyContent()
        return quoteContentFrom(raw, firstNotBlank(xmlSection(raw, "refermsg"), raw))
    }

    /** Identity recovery must use the selected envelope, never a forwarded body's time. */
    internal fun selectedQuoteCreateTime(): Long {
        if (!isQuote()) return 0L
        val selected = quotedMessageSection(bodyContent())
        return quoteEnvelopeFields(selected)["createtime"]?.toLongOrNull()?.takeIf { it > 0L } ?: 0L
    }

    /** Identity readers must not mistake our normalized path fragments for a second photo. */
    internal fun selectedQuoteImageMetadata(): String = if (isQuote()) {
        quoteImageMetadata(quotedMessageSection(bodyContent()), includeNormalizedPaths = false).second
    } else ""

    private fun quoteTitleFrom(raw: String): String = cleanXmlText(xmlTag(raw, "title"))

    private fun quoteContentFrom(raw: String, refer: String): String =
        cleanXmlText(firstNotBlank(xmlTag(refer, "content"), xmlTag(raw, "refermsgcontent")))

    fun getQuoteMsg(): WeChatQuoteMsg? {
        if (!isQuote()) return null
        val raw = bodyContent()
        val selectedRefer = quotedMessageSection(raw)
        val refer = firstNotBlank(selectedRefer, xmlSection(raw, "refermsg"), raw)
        val fields = quoteEnvelopeFields(selectedRefer)
        val type = firstNotBlank(fields["type"], xmlTag(raw, "refermsgtype"), xmlTag(refer, "type")).toIntOrNull() ?: 0
        val media = selectedRefer.isNotBlank() && (type and 0xffff == 3 || type and 0xffff == 47)
        val fromUser = if (media) fields["fromusr"].orEmpty() else
            cleanXmlText(firstNotBlank(xmlTag(refer, "fromusr"), xmlTag(raw, "referfromusr"), xmlTag(raw, "fromusername")))
        val chatUser = if (media) fields["chatusr"].orEmpty() else
            cleanXmlText(firstNotBlank(xmlTag(refer, "chatusr"), xmlTag(raw, "refertowusr")))
        val referContent = quoteContentFrom(raw, refer)
        val (imagePath, imageMetadata) = quoteImageMetadata(selectedRefer)
        // The outer message is our command, not the sender of the selected photo/sticker.
        val sender = if (media) quoteSender(fromUser, chatUser) else quoteSender(fromUser, chatUser, cleanXmlText(firstNotBlank(
            xmlAttr(referContent, "fromusername"), xmlAttr(refer, "fromusername"), xmlAttr(raw, "fromusername")
        )))
        return WeChatQuoteMsg(
            title = quoteTitleFrom(raw),
            msgSource = cleanXmlText(xmlTag(imageMetadata, "msgsource")),
            sendTalker = sender,
            displayName = cleanXmlText(xmlTag(refer, "displayname")),
            talker = quoteTalker(fromUser, chatUser),
            type = type,
            content = referContent,
            svrId = (if (media) fields["svrid"] else firstNotBlank(xmlTag(refer, "svrid"), xmlTag(raw, "refermsgid")))
                ?.toLongOrNull() ?: 0L,
            strId = cleanXmlText(xmlTag(refer, "strid")),
            createTime = xmlTag(refer, "createtime").toLongOrNull() ?: 0L,
            imagePath = imagePath,
            imageMetadata = imageMetadata
        )
    }

    private fun quoteSender(fromUser: String, chatUser: String, explicitSender: String = ""): String {
        return when {
            !isGroupTalker(explicitSender) && explicitSender.isNotBlank() -> explicitSender
            isGroupTalker(fromUser) -> firstNonGroup(chatUser)
            isGroupTalker(chatUser) -> firstNonGroup(fromUser)
            isGroupChat() -> firstNonGroup(chatUser, fromUser)
            else -> firstNotBlank(chatUser, fromUser)
        }
    }

    private fun quoteTalker(fromUser: String, chatUser: String): String {
        return when {
            isGroupTalker(fromUser) -> fromUser
            isGroupTalker(chatUser) -> chatUser
            talker.isNotBlank() -> talker
            else -> firstNotBlank(fromUser, chatUser)
        }
    }

    fun getFileMsg(): WeChatFileMsg? {
        if (!isFile()) return null
        val raw = bodyContent()
        val title = firstNotBlank(xmlTag(raw, "title"), xmlTag(raw, "filename"))
        return WeChatFileMsg(
            title = title,
            size = xmlTag(raw, "totallen").toLongOrNull() ?: xmlTag(raw, "length").toLongOrNull() ?: 0L,
            ext = firstNotBlank(xmlTag(raw, "fileext"), title.substringAfterLast('.', "")),
            md5 = firstNotBlank(xmlTag(raw, "filemd5"), xmlTag(raw, "md5"), xmlTag(raw, "cdnthumbmd5")),
            url = firstNotBlank(xmlTag(raw, "cdnattachurl"), xmlTag(raw, "attachid"), xmlTag(raw, "url")),
            key = firstNotBlank(xmlTag(raw, "aeskey"), xmlTag(raw, "cdnthumbaeskey")),
            attachId = xmlTag(raw, "attachid"),
            fileName = xmlTag(raw, "filename")
        )
    }

    fun getTransferMsg(): WeChatTransferMsg? {
        if (!isTransfer()) return null
        val raw = bodyContent()
        val fee = firstNotBlank(xmlTag(raw, "total_fee"), xmlTag(raw, "feederval"), xmlTag(raw, "fee")).toLongOrNull() ?: 0L
        return WeChatTransferMsg(
            transactionId = firstNotBlank(xmlTag(raw, "transcationid"), xmlTag(raw, "transactionid"), xmlTag(raw, "transaction_id")),
            transId = firstNotBlank(xmlTag(raw, "transferid"), xmlTag(raw, "transfer_id"), xmlTag(raw, "trans_id")),
            payer = firstNotBlank(xmlTag(raw, "payer_username"), xmlTag(raw, "payerusername"), xmlTag(raw, "username"), sendTalker()),
            receiver = firstNotBlank(xmlTag(raw, "receiver_username"), xmlTag(raw, "receiverusername")),
            invalidTime = xmlTag(raw, "invalidtime").toLongOrNull() ?: 0L,
            fee = fee,
            description = firstNotBlank(xmlTag(raw, "pay_memo"), xmlTag(raw, "feedesc"), xmlTag(raw, "desc"), xmlTag(raw, "title")),
            rawXml = extractXml(raw)
        )
    }

    fun getPatMsg(): WeChatPatMsg? {
        if (!isPat()) return null
        val raw = bodyContent()
        return WeChatPatMsg(
            talker = talker,
            fromUser = sendTalker(),
            pattedUser = "",
            template = raw,
            createTime = createTime
        )
    }

    fun isRedBag(): Boolean = isRedPacket()

    fun isVideoNumberVideo(): Boolean {
        return WeChatMessageTypes.isVideoAccount(type) ||
            (isApp() && isVideoNumberContent(bodyContent()))
    }

    fun isNote(): Boolean {
        val raw = bodyContent()
        return isApp() && (appMsgType() == 53 ||
            raw.contains("solitaire", ignoreCase = true) ||
            raw.contains("接龙"))
    }

    enum class AtMentionType {
        NONE,
        AT_ME,
        AT_ALL,
        ANNOUNCEMENT_ALL,
        OTHERS
    }

    companion object {
        private val quoteTokens by lazy { Regex("<!\\[CDATA\\[.*?]]>|<!--.*?-->|</?([A-Za-z_][A-Za-z0-9_:.-]*)\\b[^>]*>",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)) }
        private class XmlTagRules(private val tag: String) {
            val cdata by lazy {
                Regex("<$tag>\\s*<!\\[CDATA\\[(.*?)]]>\\s*</$tag>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            }
            val plain by lazy {
                Regex("<$tag>(.*?)</$tag>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            }
        }
        // Only fixed literal hot tags are retained. Dynamic caller expressions keep their old path.
        private val atUserRules = XmlTagRules("atuserlist")
        private val atAllRules = XmlTagRules("atall")
        private val typeRules = XmlTagRules("type")
        private val titleRules = XmlTagRules("title")
        private fun fixedXmlTagRules(tag: String): XmlTagRules? = when (tag) {
            "atuserlist" -> atUserRules
            "atall" -> atAllRules
            "type" -> typeRules
            "title" -> titleRules
            else -> null
        }
        private const val WECHAT_AT_SEPARATOR = '\u2005'
        private const val MAX_WECHAT_AT_LENGTH = 40
        private val AT_ALL_LABELS = setOf("所有人", "all", "everyone", "全員", "모두")

        @JvmStatic
        fun parseAtUserList(msgSource: String?): List<String> {
            val source = withoutQuotedMessage(msgSource.orEmpty())
            val atUsers = xmlTag(source, "atuserlist")
                .ifBlank { msgSourceValue(source, ".msgsource.atuserlist") }
                .ifBlank { msgSourceValue(source, "atuserlist") }
            if (atUsers.isBlank()) return emptyList()
            return atUsers.split(',', ';', '|', ' ')
                .map { it.trim() }
                .filter { it.isNotBlank() }
        }

        @JvmStatic
        fun classifyAtMention(
            msgSource: String?,
            content: String?,
            selfWxId: String?
        ): AtMentionType {
            val source = withoutQuotedMessage(unescapeXml(msgSource.orEmpty()))
            val atUsers = parseAtUserList(source)
            if (atUsers.any { it.equals("announcement@all", ignoreCase = true) } ||
                source.contains("announcement@all", ignoreCase = true)
            ) {
                return AtMentionType.ANNOUNCEMENT_ALL
            }
            val explicitAtAll = atUsers.any {
                it.equals("notify@all", ignoreCase = true) ||
                    it.equals("all", ignoreCase = true) ||
                    it.equals("@all", ignoreCase = true)
            } || source.contains("notify@all", ignoreCase = true) || hasPositiveAtAllFlag(source)
            val self = selfWxId.orEmpty()
            val expandedAtAll = self.isNotBlank() &&
                atUsers.any { it.equals(self, ignoreCase = true) } &&
                containsWechatAtAllMention(withoutQuotedMessage(content.orEmpty()))
            if (explicitAtAll ||
                expandedAtAll
            ) {
                return AtMentionType.AT_ALL
            }
            if (self.isNotBlank() && atUsers.any { it.equals(self, ignoreCase = true) }) {
                return AtMentionType.AT_ME
            }
            return if (atUsers.isEmpty()) AtMentionType.NONE else AtMentionType.OTHERS
        }

        @JvmStatic
        fun isNotifyAllMessage(
            msgSource: String?,
            content: String?,
            selfWxId: String?
        ): Boolean {
            return classifyAtMention(msgSource, content, selfWxId) == AtMentionType.AT_ALL
        }

        @JvmStatic
        fun isAtMeMessage(
            msgSource: String?,
            content: String?,
            selfWxId: String?
        ): Boolean {
            return classifyAtMention(msgSource, content, selfWxId) == AtMentionType.AT_ME
        }

        @JvmStatic
        fun effectiveAtUserList(
            msgSource: String?,
            content: String?,
            selfWxId: String?
        ): List<String> {
            return when (classifyAtMention(msgSource, content, selfWxId)) {
                AtMentionType.AT_ALL -> listOf("notify@all")
                AtMentionType.ANNOUNCEMENT_ALL -> listOf("announcement@all")
                else -> parseAtUserList(msgSource)
            }
        }

        /** Select the first real reference; CDATA/comment payloads cannot close or impersonate it. */
        private fun quotedMessageSection(raw: String): String {
            var depth = 0
            var start = -1
            for (token in quoteTokens.findAll(raw)) {
                if (!token.groupValues[1].equals("refermsg", ignoreCase = true)) continue
                if (token.value.startsWith("</")) {
                    if (depth > 0 && --depth == 0) return raw.substring(start, token.range.first).trim()
                } else {
                    if (depth == 0) start = token.range.last + 1
                    if (token.value.endsWith("/>")) {
                        if (depth == 0) return ""
                    } else depth++
                }
            }
            return ""
        }

        /** Only direct children identify a reference. A forwarded XML body can contain the same tags. */
        private fun quoteEnvelopeFields(refer: String): Map<String, String> {
            if (refer.isBlank()) return emptyMap()
            val fields = HashMap<String, String>(4)
            var depth = 0
            var start = 0
            for (token in quoteTokens.findAll(refer)) {
                val name = token.groupValues[1]
                if (name.isEmpty() || token.value.endsWith("/>")) continue
                if (!token.value.startsWith("</")) {
                    if (depth++ == 0) start = token.range.last + 1
                } else if (depth > 0 && --depth == 0) {
                    when (val key = name.lowercase()) {
                        "createtime" -> {
                            val text = refer.substring(start, token.range.first).trim().removeSurrounding("<![CDATA[", "]]>")
                            // Recovery has no reason to choose one of two conflicting identities.
                            fields[key] = if (key in fields) "" else cleanXmlText(text)
                        }
                        "type", "fromusr", "chatusr", "svrid" -> if (key !in fields) {
                            val text = refer.substring(start, token.range.first).trim().removeSurrounding("<![CDATA[", "]]>")
                            fields[key] = cleanXmlText(text)
                        }
                    }
                }
            }
            return fields
        }

        /** Image fallback metadata belongs only to the selected reference, never an outer cover. */
        private fun quoteImageMetadata(refer: String, includeNormalizedPaths: Boolean = true): Pair<String, String> {
            if (refer.isBlank()) return "" to ""
            val decoded = cleanXmlText(refer).replace("<![CDATA[", "").replace("]]>", "")
            val metadata = withoutQuotedMessage(quoteTokens.replace(decoded) {
                if (it.value.startsWith("<!--")) "" else it.value
            })
            if (!includeNormalizedPaths) return "" to metadata
            val paths = LinkedHashSet<String>()
            var imageDepth = 0
            var hrefStart = -1
            for (token in quoteTokens.findAll(metadata)) {
                val tag = token.groupValues[1].substringAfterLast(':').lowercase()
                val closing = token.value.startsWith("</")
                if (tag == "img" || tag == "image") {
                    if (closing) imageDepth = (imageDepth - 1).coerceAtLeast(0)
                    else {
                        val href = Regex("\\s(?:xlink:)?href\\s*=\\s*(['\"])(.*?)\\1", RegexOption.IGNORE_CASE)
                            .find(token.value)?.groupValues?.getOrNull(2).orEmpty()
                        cleanXmlText(href).takeIf { it.isNotBlank() }?.let(paths::add)
                        if (!token.value.endsWith("/>")) imageDepth++
                    }
                } else if (tag == "href" && imageDepth > 0) {
                    if (!closing) hrefStart = token.range.last + 1
                    else if (hrefStart >= 0) {
                        cleanXmlText(metadata.substring(hrefStart, token.range.first)).takeIf { it.isNotBlank() }?.let(paths::add)
                        hrefStart = -1
                    }
                }
            }
            val path = cleanXmlText(firstNotBlank(xmlTag(metadata, "imgpath"), xmlAttr(metadata, "imgpath"), paths.firstOrNull()))
            // Source already consumes imgpath. Normalize only image-owned hrefs into that contract.
            val normalized = paths.joinToString("") {
                val escaped = it.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
                "<img imgpath=\"$escaped\"/>"
            }
            return path to (metadata + normalized)
        }

        private val emojiTagName by lazy { Regex("[A-Za-z_][A-Za-z0-9_:.-]*") }
        private val emojiAttribute by lazy {
            Regex("""([A-Za-z_][A-Za-z0-9_:.-]*)\s*=\s*(?:"([^"<]*)"|'([^'<]*)')""")
        }
        private val emojiDigest by lazy { Regex("[a-fA-F0-9]{32}") }

        /** A stored body or the already isolated, decoded refermsg fragment. Never search a cover,
         * forwarded message, attribute value or comment for a sticker. No entity or URL resolution. */
        @JvmStatic
        fun currentEmojiMd5(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val parents = ArrayList<String>()
            var offset = 0
            var selected: String? = null
            while (offset < raw.length) {
                val start = raw.indexOf('<', offset)
                if (start < 0) break
                val terminator = when {
                    raw.startsWith("<!--", start) -> "-->"
                    raw.startsWith("<![CDATA[", start) -> "]]>"
                    raw.startsWith("<?", start) -> "?>"
                    else -> null
                }
                if (terminator != null) {
                    val end = raw.indexOf(terminator, start + 2)
                    if (end < 0) return null
                    offset = end + terminator.length
                    continue
                }
                val closing = raw.startsWith("</", start)
                val tag = emojiTagName.matchAt(raw, start + if (closing) 2 else 1) ?: return null
                val name = tag.value.lowercase()
                val sticker = !closing && name == "emoji" && (parents.isEmpty() ||
                    parents.size == 1 && (parents[0] == "msg" || parents[0] == "content") ||
                    parents.size == 2 && parents[0] == "content" && parents[1] == "msg")
                offset = tag.range.last + 1
                var digest: String? = null
                while (true) {
                    val last = offset
                    while (offset < raw.length && raw[offset].isWhitespace()) offset++
                    if (raw.startsWith(">", offset) || raw.startsWith("/>", offset)) break
                    if (closing || offset == last) return null
                    val attr = emojiAttribute.matchAt(raw, offset) ?: return null
                    if (sticker && attr.groupValues[1].equals("md5", true)) {
                        if (digest != null) return null
                        digest = (attr.groups[2] ?: attr.groups[3])?.value?.trim()?.lowercase()
                    }
                    offset = attr.range.last + 1
                }
                if (sticker) {
                    if (selected != null) return null
                    selected = digest?.takeIf(emojiDigest::matches) ?: return null
                }
                val empty = raw[offset] == '/'
                if (closing) {
                    if (empty || parents.isEmpty() || parents.removeAt(parents.lastIndex) != name) return null
                } else if (!empty) {
                    if (parents.size >= 64) return null
                    parents.add(name)
                }
                offset += if (empty) 2 else 1
            }
            return selected.takeIf { parents.isEmpty() }
        }

        /** Strip reference provenance before a caller extracts msgsource and loses its owner. */
        @JvmStatic
        fun currentMessageXml(raw: String?): String = withoutQuotedMessage(raw.orEmpty())

        // Walk XML tokens before searching metadata. CDATA and comments are opaque:
        // quoted XML must not become metadata belonging to the new sender.
        private fun withoutQuotedMessage(raw: String): String {
            if (!raw.contains("refermsg", ignoreCase = true)) return raw
            val result = StringBuilder(raw.length)
            var depth = 0
            var cursor = 0
            for (token in quoteTokens.findAll(raw)) {
                if (!token.groupValues[1].equals("refermsg", ignoreCase = true)) continue
                val closing = token.value.startsWith("</")
                val selfClosing = token.value.endsWith("/>")
                if (!closing) {
                    if (depth == 0) result.append(raw, cursor, token.range.first)
                    if (!selfClosing) depth++ else if (depth == 0) cursor = token.range.last + 1
                } else if (depth > 0) {
                    depth--
                    if (depth == 0) cursor = token.range.last + 1
                }
            }
            // An incomplete reference must not expose its partial metadata.
            if (depth == 0) result.append(raw, cursor, raw.length)
            return result.toString()
        }

        private fun hasPositiveAtAllFlag(source: String): Boolean {
            val value = xmlTag(source, "atall")
                .ifBlank { msgSourceValue(source, ".msgsource.atall") }
                .ifBlank { msgSourceValue(source, "atall") }.trim()
            return value.toIntOrNull()?.let { it > 0 } == true ||
                value.equals("true", ignoreCase = true)
        }

        private fun containsWechatAtAllMention(rawContent: String): Boolean {
            val senderPrefix = rawContent.indexOf(":\n")
            val content = if (senderPrefix > 0) rawContent.substring(senderPrefix + 2) else rawContent
            var cursor = 0
            while (cursor < content.length) {
                val at = content.indexOf('@', cursor)
                if (at < 0) return false
                val end = content.indexOf(WECHAT_AT_SEPARATOR, at + 1)
                if (end < 0) return false
                if (end - at <= MAX_WECHAT_AT_LENGTH) {
                    val label = content.substring(at + 1, end).substringAfterLast('@').trim()
                    if (AT_ALL_LABELS.any { it.equals(label, ignoreCase = true) }) return true
                }
                cursor = end + 1
            }
            return false
        }

        @JvmStatic
        fun isVideoNumberContent(content: String?): Boolean {
            val raw = content.orEmpty()
            val appType = xmlTag(raw, "type").toIntOrNull() ?: 0
            if (appType == 51) return true
            if (appType != 0) return false
            return raw.contains("<finderFeed>", ignoreCase = true) ||
                raw.contains("<finderObject>", ignoreCase = true) ||
                raw.contains("<finderUsername>", ignoreCase = true) ||
                raw.contains("<objectId>", ignoreCase = true) &&
                raw.contains("<objectNonceId>", ignoreCase = true)
        }

        @JvmStatic
        fun inferType(content: String?): Int {
            val raw = content.orEmpty()
            return when {
                raw.contains(":\n<msg>", ignoreCase = true) || raw.contains("<appmsg", ignoreCase = true) -> WeChatMessageTypes.APP
                raw.contains("<img", ignoreCase = true) -> WeChatMessageTypes.IMAGE
                raw.contains("<voicemsg", ignoreCase = true) -> WeChatMessageTypes.VOICE
                raw.contains("<videomsg", ignoreCase = true) -> WeChatMessageTypes.VIDEO
                raw.contains("<emoji", ignoreCase = true) -> WeChatMessageTypes.EMOJI
                raw.contains("<location", ignoreCase = true) -> WeChatMessageTypes.LOCATION
                raw.contains("revoke", ignoreCase = true) || raw.contains("撤回") -> WeChatMessageTypes.RECALLED
                else -> WeChatMessageTypes.TEXT
            }
        }

        @JvmStatic
        fun transient(
            talker: String?,
            sender: String?,
            content: String?,
            createTime: Long,
            outgoing: Boolean
        ): WeChatMessage {
            return transient(talker, sender, content, createTime, outgoing, inferType(content), 0L)
        }

        @JvmStatic
        fun fromTransient(
            talker: String?,
            sender: String?,
            content: String?,
            createTime: Long,
            outgoing: Boolean
        ): WeChatMessage {
            return transient(talker, sender, content, createTime, outgoing)
        }

        @JvmStatic
        fun fromTransient(
            talker: String?,
            sender: String?,
            content: String?,
            createTime: Long,
            outgoing: Boolean,
            type: Int,
            msgSvrId: Long
        ): WeChatMessage {
            return transient(talker, sender, content, createTime, outgoing, type, msgSvrId, "", "")
        }

        @JvmStatic
        @JvmOverloads
        fun fromTransient(
            talker: String?,
            sender: String?,
            content: String?,
            createTime: Long,
            outgoing: Boolean,
            type: Int,
            msgSvrId: Long,
            msgSource: String?,
            selfWxId: String?,
            imagePath: String? = ""
        ): WeChatMessage {
            return transient(talker, sender, content, createTime, outgoing, type, msgSvrId, msgSource, selfWxId, imagePath)
        }

        @JvmStatic
        fun transient(
            talker: String?,
            sender: String?,
            content: String?,
            createTime: Long,
            outgoing: Boolean,
            type: Int,
            msgSvrId: Long
        ): WeChatMessage {
            return transient(talker, sender, content, createTime, outgoing, type, msgSvrId, "", "")
        }

        @JvmStatic
        @JvmOverloads
        fun transient(
            talker: String?,
            sender: String?,
            content: String?,
            createTime: Long,
            outgoing: Boolean,
            type: Int,
            msgSvrId: Long,
            msgSource: String?,
            selfWxId: String?,
            imagePath: String? = ""
        ): WeChatMessage {
            val safeTalker = talker.orEmpty()
            val safeSender = sender.orEmpty()
            val safeContent = content.orEmpty()
            val contentWithSender = if (!outgoing &&
                isGroupTalker(safeTalker) &&
                safeSender.isNotBlank() &&
                !safeContent.startsWith("$safeSender:\n")
            ) {
                "$safeSender:\n$safeContent"
            } else {
                safeContent
            }
            return WeChatMessage(
                0L,
                msgSvrId,
                if (type > 0) type else inferType(contentWithSender),
                0,
                if (outgoing) 1 else 0,
                createTime,
                safeTalker,
                contentWithSender,
                imagePath,
                "",
                "",
                0,
                msgSource,
                selfWxId
            )
        }

        @JvmStatic
        fun isGroupTalker(value: String?): Boolean {
            val talker = value.orEmpty()
            return talker.endsWith("@chatroom") ||
                talker.endsWith("@im.chatroom") ||
                talker.endsWith("@openim")
        }

        @JvmStatic
        fun xmlTag(xml: String?, tag: String): String {
            if (xml.isNullOrBlank() || tag.isBlank()) return ""
            val rules = fixedXmlTagRules(tag)
            val cdata = (rules?.cdata ?: Regex("<$tag>\\s*<!\\[CDATA\\[(.*?)]]>\\s*</$tag>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)))
                .find(xml)
            if (cdata != null) return cdata.groupValues[1]
            val plain = (rules?.plain ?: Regex("<$tag>(.*?)</$tag>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)))
                .find(xml)
            return plain?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }

        @JvmStatic
        fun xmlSection(xml: String?, tag: String): String {
            if (xml.isNullOrBlank() || tag.isBlank()) return ""
            val section = Regex("<$tag\\b[^>]*>(.*?)</$tag>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(xml)
            return section?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }

        @JvmStatic
        fun xmlAttr(xml: String?, attr: String): String {
            if (xml.isNullOrBlank() || attr.isBlank()) return ""
            val pattern = Regex("\\b$attr\\s*=\\s*(['\"])(.*?)\\1", RegexOption.IGNORE_CASE)
            return pattern.find(xml)?.groupValues?.getOrNull(2).orEmpty()
        }

        @JvmStatic
        fun msgSourceValue(source: String?, key: String): String {
            val raw = unescapeXml(source.orEmpty())
            if (raw.isBlank() || key.isBlank()) return ""
            val escaped = Regex.escape(key)
            val match1 = Regex("$escaped\\s*=\\s*(['\"])(.*?)\\1", RegexOption.IGNORE_CASE).find(raw)
            if (match1 != null) return match1.groupValues.last().trim()
            val match2 = Regex("$escaped\\s*=\\s*<!\\[CDATA\\[(.*?)]]>", RegexOption.IGNORE_CASE).find(raw)
            if (match2 != null) return match2.groupValues.last().trim()
            val match3 = Regex("$escaped\\s*=\\s*([^,;\\s}]+)", RegexOption.IGNORE_CASE).find(raw)
            if (match3 != null) return match3.groupValues.last().trim()
            return ""
        }

        @JvmStatic
        fun extractXml(content: String?): String {
            val raw = content.orEmpty()
            val prefixEnd = raw.indexOf(":\n")
            return if (prefixEnd > 0 && raw.indexOf('<') > prefixEnd) {
                raw.substring(prefixEnd + 2)
            } else {
                raw
            }
        }

        private fun normalizeUsername(value: String): String {
            var result = value.trim()
            while (result.endsWith("]") || result.endsWith(")") ||
                result.endsWith(",") || result.endsWith(";")
            ) {
                result = result.dropLast(1).trim()
            }
            val newline = result.indexOf('\n')
            if (newline > 0) result = result.substring(0, newline).trim()
            return result
        }

        private fun firstNotBlank(vararg values: String?): String {
            return values.firstOrNull { !it.isNullOrBlank() }.orEmpty()
        }

        private fun firstNonGroup(vararg values: String?): String {
            return values.firstOrNull { !it.isNullOrBlank() && !isGroupTalker(it) }.orEmpty()
        }

        private fun cleanXmlText(value: String): String {
            return unescapeXmlNumeric(unescapeXml(value.trim())).trim()
        }

        private fun unescapeXmlNumeric(value: String): String {
            if (value.isBlank()) return value
            return Regex("&#(x[0-9a-fA-F]+|[0-9]+);").replace(value) { match ->
                val raw = match.groupValues[1]
                val codePoint = runCatching {
                    if (raw.startsWith("x", ignoreCase = true)) {
                        raw.substring(1).toInt(16)
                    } else {
                        raw.toInt()
                    }
                }.getOrNull()
                if (codePoint == null) {
                    match.value
                } else {
                    runCatching { String(Character.toChars(codePoint)) }.getOrDefault(match.value)
                }
            }
        }

        private fun unescapeXml(value: String): String {
            return value
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&")
        }
    }
}

data class WeChatQuoteMsg @JvmOverloads constructor(
    @JvmField val title: String,
    @JvmField val msgSource: String,
    @JvmField val sendTalker: String,
    @JvmField val displayName: String,
    @JvmField val talker: String,
    @JvmField val type: Int,
    @JvmField val content: String,
    @JvmField val svrId: Long,
    @JvmField val strId: String,
    @JvmField val createTime: Long,
    @JvmField val imagePath: String = "",
    @JvmField val imageMetadata: String = ""
) {
    fun getTitle(): String = title
    fun getMsgSource(): String = msgSource
    fun getSendTalker(): String = sendTalker
    fun getDisplayName(): String = displayName
    fun getTalker(): String = talker
    fun getType(): Int = type
    fun getContent(): String = content
    fun getSvrId(): Long = svrId
    fun getStrId(): String = strId
    fun getCreateTime(): Long = createTime
    fun getImagePath(): String = imagePath
    fun getImageMetadata(): String = imageMetadata
}

data class WeChatImageMsg(
    @JvmField val md5: String,
    @JvmField val bigImgUrl: String,
    @JvmField val midImgUrl: String,
    @JvmField val thumbUrl: String,
    @JvmField val key: String,
    @JvmField val bigLength: Int = 0,
    @JvmField val midLength: Int = 0,
    @JvmField val thumbLength: Int = 0,
    @JvmField val thumbKey: String = key
) {
    fun getMd5(): String = md5
    fun getBigImgUrl(): String = bigImgUrl
    fun getMidImgUrl(): String = midImgUrl
    fun getThumbUrl(): String = thumbUrl
    fun getBigLength(): Int = bigLength
    fun getMidLength(): Int = midLength
    fun getThumbLength(): Int = thumbLength
    fun getThumbKey(): String = thumbKey
    fun getKey(): String = key
}

data class WeChatVideoMsg(
    @JvmField val md5: String,
    @JvmField val newMd5: String,
    @JvmField val cdnVideoUrl: String,
    @JvmField val aesKey: String,
    @JvmField val length: Long,
    @JvmField val playLength: Int
) {
    fun getMd5(): String = md5
    fun getNewMd5(): String = newMd5
    fun getCdnVideoUrl(): String = cdnVideoUrl
    fun getAesKey(): String = aesKey
    fun getLength(): Long = length
    fun getPlayLength(): Int = playLength
}

data class WeChatFileMsg(
    @JvmField val title: String,
    @JvmField val size: Long,
    @JvmField val ext: String,
    @JvmField val md5: String,
    @JvmField val url: String,
    @JvmField val key: String,
    @JvmField val attachId: String,
    @JvmField val fileName: String
) {
    fun getTitle(): String = title
    fun getSize(): Long = size
    fun getExt(): String = ext
    fun getMd5(): String = md5
    fun getUrl(): String = url
    fun getKey(): String = key
    fun getAttachId(): String = attachId
    fun getFileName(): String = fileName
}

data class WeChatTransferMsg(
    @JvmField val transactionId: String,
    @JvmField val transId: String,
    @JvmField val payer: String,
    @JvmField val receiver: String,
    @JvmField val invalidTime: Long,
    @JvmField val fee: Long,
    @JvmField val description: String,
    @JvmField val rawXml: String
) {
    @JvmField val transferId: String = transId
    @JvmField val payerUsername: String = payer

    fun getTransactionId(): String = transactionId
    fun getTransferId(): String = transferId
    fun getTransId(): String = transId
    fun getPayerUsername(): String = payerUsername
    fun getPayer(): String = payer
    fun getReceiver(): String = receiver
    fun getInvalidTime(): Long = invalidTime
    fun getFee(): Long = fee
    fun getDescription(): String = description
    fun getRawXml(): String = rawXml
}

data class WeChatPatMsg(
    @JvmField val talker: String,
    @JvmField val fromUser: String,
    @JvmField val pattedUser: String,
    @JvmField val template: String,
    @JvmField val createTime: Long
) {
    fun getTalker(): String = talker
    fun getFromUser(): String = fromUser
    fun getPattedUser(): String = pattedUser
    fun getTemplate(): String = template
    fun getCreateTime(): Long = createTime
}
