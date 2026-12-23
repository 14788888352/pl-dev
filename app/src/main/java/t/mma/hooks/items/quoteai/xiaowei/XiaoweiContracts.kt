package t.mma.hooks.items.quoteai.xiaowei

import java.io.File

/** Immutable per-request values; no host-wide listener or model configuration lives here. */
internal data class XiaoweiInput(
    val question: String,
    val quotedText: String,
    val image: File?,
    val marker: String
)

internal data class XiaoweiStart(val roundId: Long, val error: Long)

internal data class XiaoweiReceipt(
    val key: String,
    val revision: Long,
    val error: Long,
    val pending: Boolean
)

/** Report identifiers remain separate from database dialogue identifiers. */
internal data class XiaoweiReport(val queryId: Long, val answerId: Long, val trace: String)

/** Resource credentials are passed only to the existing host download API. */
internal data class XiaoweiImage(
    val url: String,
    val fileId: String?,
    val key: String?,
    val fileType: String,
    val queryId: Long,
    val serverId: Long
)

internal data class XiaoweiCard(
    val serverId: Long,
    val text: String?,
    val image: XiaoweiImage?
)

internal data class XiaoweiStoreUpdate(
    val dialogueId: Long,
    val trace: String,
    val text: String?,
    val textServerId: Long,
    val image: XiaoweiImage?,
    val newText: Boolean
)
