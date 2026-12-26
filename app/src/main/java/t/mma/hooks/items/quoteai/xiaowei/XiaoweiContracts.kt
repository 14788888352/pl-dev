package t.mma.hooks.items.quoteai.xiaowei

import java.io.File
import java.io.IOException

/** Only fixed local labels may cross into the task panel; host payloads stay in the cause. */
internal enum class XiaoweiFailureStage(val code: String, val label: String) {
    INPUT("XW-I1", "准备引用内容"),
    STORE_OPEN("XW-D1", "读取消息水位"),
    STORE_READ("XW-D2", "读取回答记录"),
    SESSION("XW-S1", "初始化后台接口"),
    OBSERVER("XW-S2", "建立回答监听"),
    TEXT_START("XW-T1", "提交文字请求"),
    PICTURE_CONTEXT("XW-P1", "准备图片上下文"),
    PICTURE_START("XW-P2", "启动图片任务"),
    PICTURE_CLAIM("XW-P3", "认领图片会话"),
    PICTURE_SUBMIT("XW-P4", "提交图片要求"),
    REPORT("XW-R1", "接收回答回执"),
    IDENTITY("XW-R2", "核对回答归属"),
    DOWNLOAD("XW-M1", "下载结果图片"),
    CLEANUP("XW-C1", "释放后台会话")
}

internal class XiaoweiFailure(val stage: XiaoweiFailureStage, cause: Throwable) :
    IOException("小微${stage.label}失败（${stage.code}），请重试", cause)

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
