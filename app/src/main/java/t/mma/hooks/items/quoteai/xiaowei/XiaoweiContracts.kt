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
    IOException(failurePanelMessage(stage, cause), cause) {
    val panelMessage: String = failurePanelMessage(stage, cause)
}

/** Initialization subcodes are local constants; original host failures stay in the cause. */
internal enum class XiaoweiSessionStep(val code: String, val label: String) {
    INTERFACE("A1", "接口解析"),
    SERVICE("A2", "宿主服务"),
    REGISTRATION("A3", "接收器注册"),
    HANDLERS("A4", "原生句柄"),
    HOOKS("A5", "安装Hook")
}

internal class XiaoweiSessionFailure(val step: XiaoweiSessionStep, cause: Throwable) :
    IOException("小微初始化步骤失败：${step.code}/${step.label}", cause)

/** Stable local subcodes: never interpolate a host message, SQL, path or request value. */
internal enum class XiaoweiStoreStep(val code: String, val label: String) {
    INTERFACE("A1", "接口解析"),
    DIRECTORY("A2", "文档目录"),
    FILE("A3", "数据库文件"),
    CORE("B1", "WCDB构造"),
    WRAPPER("B2", "查询包装"),
    STATE("B3", "连接状态"),
    NATIVE_SCHEMA("C1", "WCDB字段"),
    NATIVE_BASELINE("C2", "WCDB水位"),
    READONLY_OPEN("R1", "只读打开"),
    READONLY_SCHEMA("R2", "只读字段"),
    READONLY_BASELINE("R3", "只读水位"),
    READONLY_CLOSE("R4", "只读关闭")
}

internal class XiaoweiStoreFailure(val step: XiaoweiStoreStep, cause: Throwable) :
    IOException("小微消息库步骤失败：${step.code}/${step.label}", cause)

private fun failurePanelMessage(stage: XiaoweiFailureStage, error: Throwable): String {
    if (stage == XiaoweiFailureStage.SESSION) {
        var cause: Throwable? = error
        repeat(12) {
            val detail = cause as? XiaoweiSessionFailure
            if (detail != null) {
                return "小微${stage.label}失败（${stage.code}-${detail.step.code}：${detail.step.label}/${failureErrorKind(detail)}），请导出运行日志"
            }
            val next = cause?.cause
            if (next === cause) return@repeat
            cause = next
        }
    }
    if (stage == XiaoweiFailureStage.STORE_OPEN) {
        var cause: Throwable? = error
        repeat(12) {
            val detail = cause as? XiaoweiStoreFailure
            if (detail != null) {
                return "小微${stage.label}失败（${stage.code}-${detail.step.code}：${detail.step.label}/${failureErrorKind(detail)}），请导出运行日志"
            }
            val next = cause?.cause
            if (next === cause) return@repeat
            cause = next
        }
    }
    return "小微${stage.label}失败（${stage.code}），请重试"
}

private fun failureErrorKind(error: Throwable): String {
    var root = error
    repeat(12) {
        val next = root.cause
        if (next != null && next !== root) root = next
    }
    // Exact known framework names map to fixed labels; arbitrary class names stay private.
    return when (root.javaClass.name) {
        "android.database.sqlite.SQLiteCantOpenDatabaseException" -> "SQLite打开"
        "android.database.sqlite.SQLiteDatabaseCorruptException" -> "SQLite格式"
        "android.database.sqlite.SQLiteException" -> "SQLite查询"
        else -> when (root) {
            is UnsatisfiedLinkError -> "原生库链接"
            is ClassNotFoundException, is NoClassDefFoundError -> "类加载"
            is NoSuchMethodException, is NoSuchMethodError, is NoSuchFieldException, is NoSuchFieldError -> "接口签名"
            is SecurityException, is IllegalAccessException -> "访问权限"
            is LinkageError -> "接口链接"
            is IOException -> "读写异常"
            is IllegalArgumentException -> "参数校验"
            is IllegalStateException -> "状态校验"
            else -> "宿主异常"
        }
    }
}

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
    val serverId: Long,
    val fromMarkdown: Boolean = false
) {
    /** The same signed URL can be repeated by text and resource cards with distinct SVRIDs.
     * Both cards must already have passed their own metadata identity checks. Never
     * combine credentials from separate descriptors; keep one complete descriptor.
     */
    fun mergeDescriptor(other: XiaoweiImage): XiaoweiImage? {
        if (this == other) return this
        if (queryId != other.queryId || serverId <= 0 || other.serverId <= 0 || url.isBlank() ||
            url != other.url || fileType != other.fileType ||
            serverId != other.serverId && fromMarkdown == other.fromMarkdown) return null
        if (!fileId.isNullOrBlank() && !other.fileId.isNullOrBlank() && fileId != other.fileId ||
            !key.isNullOrBlank() && !other.key.isNullOrBlank() && key != other.key) return null
        fun credentials(value: XiaoweiImage) = (if (value.fileId.isNullOrBlank()) 0 else 1) +
            (if (value.key.isNullOrBlank()) 0 else 1)
        val rank = credentials(this)
        val otherRank = credentials(other)
        return if (otherRank > rank || otherRank == rank && fromMarkdown && !other.fromMarkdown) other else this
    }
}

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
