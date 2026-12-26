package t.mma.hooks.items.quoteai.xiaowei

import java.io.IOException

/** Combines two independent channels without equating a report query with a DB dialogue. */
internal class XiaoweiRequestCoordinator {
    private var report: XiaoweiReport? = null
    private var update: XiaoweiStoreUpdate? = null
    private var failure: Throwable? = null
    private var closed = false
    private var deliveredText: String? = null
    private var deliveredRow = 0L
    private var deliveredEnded = false

    @Synchronized
    fun report(value: XiaoweiReport) {
        if (closed || failure != null) return
        if (value.queryId <= 0 || value.answerId < 0 || !validTrace(value.trace)) {
            fail(IOException("小微报告缺少有效身份"))
            return
        }
        val old = report
        if (old != null && (old.queryId != value.queryId || old.trace != value.trace ||
                old.answerId > 0 && value.answerId > 0 && old.answerId != value.answerId)) {
            fail(IOException("小微报告身份发生变化"))
            return
        }
        report = if (old != null && old.answerId > 0 && value.answerId == 0L) old else value
        reconcile()
    }

    @Synchronized
    fun update(value: XiaoweiStoreUpdate) {
        if (closed || failure != null) return
        if (value.dialogueId <= 0 || !validTrace(value.trace) || value.textServerId < 0 ||
            value.text == null && value.textServerId != 0L ||
            value.text != null && (value.text.length > 65_536 || value.textServerId <= 0)) {
            fail(IOException("小微消息缺少有效身份"))
            return
        }
        val old = update
        if (old != null && (old.dialogueId != value.dialogueId || old.trace != value.trace)) {
            fail(IOException("小微消息归属发生变化"))
            return
        }
        val image = value.image
        if (image != null && (image.queryId != value.dialogueId || image.serverId <= 0)) {
            fail(IOException("小微图片身份不一致"))
            return
        }
        update = value
        reconcile()
    }

    private fun reconcile() {
        val signal = report ?: return
        val row = update ?: return
        if (signal.trace != row.trace) fail(IOException("小微报告与落库 trace 不一致"))
        // queryId and dialogueId are intentionally NOT compared. Store owns its
        // marker/baseline binding; the report owns its own SID/observer binding.
    }

    private fun validTrace(value: String): Boolean = value.isNotBlank() && value.length <= 4096 &&
        value.none { it == '\u0000' || it.isISOControl() }

    @Synchronized fun fail(error: Throwable) { if (!closed && failure == null) failure = error }

    @Synchronized
    fun snapshot(): Snapshot {
        if (closed) throw InterruptedException("小微请求已取消")
        failure?.let { if (it is XiaoweiFailure) throw it else throw IOException("小微请求处理失败", it) }
        val row = update
        val signal = report
        // This is the reference adapter's completion rule, additionally requiring the
        // independently marker-bound row and the owned report to agree on trace.
        val ended = row?.text?.isNotBlank() == true && signal != null &&
            signal.answerId > 0 && signal.answerId == row.textServerId && signal.trace == row.trace
        val fresh = row?.text != null && (deliveredRow != row.textServerId || deliveredText != row.text ||
            deliveredEnded != ended)
        if (fresh) {
            deliveredRow = row.textServerId
            deliveredText = row.text
            deliveredEnded = ended
        }
        return Snapshot(row?.text, fresh, ended, row?.image)
    }

    @Synchronized fun close() {
        closed = true
        report = null
        update = null
        failure = null
        deliveredText = null
    }

    internal data class Snapshot(
        val text: String?, val newText: Boolean, val textEnded: Boolean, val image: XiaoweiImage?
    )
}
