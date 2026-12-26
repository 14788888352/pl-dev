package t.mma.hooks.items.quoteai

import java.io.File

internal enum class QuoteAiTaskPhase {
    PREPARING, CONNECTING, WORKING, DOWNLOADING, READY, SENDING, FAILED, CANCELLED, SENT
}

internal data class QuoteAiTaskSnapshot(
    val id: String,
    val revision: Long = 0,
    val description: String,
    val imageTask: Boolean = false,
    val phase: QuoteAiTaskPhase = QuoteAiTaskPhase.PREPARING,
    val progressText: String = "准备中",
    val originalImage: File? = null,
    val resultImages: List<File> = emptyList(),
    val resultText: String = "",
    val error: String = "",
    val generationMode: Boolean = false,
    val sourceInfo: String = "",
    val nativeTextReview: Boolean = false
)

/** Single authority for revision changes, completion and one-shot send admission. */
internal class QuoteAiTaskState(initial: QuoteAiTaskSnapshot) {
    private var snapshot = initial

    @Synchronized fun snapshot(): QuoteAiTaskSnapshot = snapshot

    @Synchronized
    fun accepts(revision: Long): Boolean = snapshot.revision == revision &&
        snapshot.phase !in setOf(QuoteAiTaskPhase.CANCELLED, QuoteAiTaskPhase.SENT)

    @Synchronized
    fun progress(revision: Long, text: String, original: File? = snapshot.originalImage): Boolean {
        if (!accepts(revision) || snapshot.phase in setOf(QuoteAiTaskPhase.READY, QuoteAiTaskPhase.SENDING, QuoteAiTaskPhase.FAILED)) return false
        val phase = when {
            text.contains("下载") || text.contains("整理") -> QuoteAiTaskPhase.DOWNLOADING
            text.contains("连接") -> QuoteAiTaskPhase.CONNECTING
            text.contains("模型") || text.contains("小微") && text.contains("生成") -> QuoteAiTaskPhase.WORKING
            else -> QuoteAiTaskPhase.PREPARING
        }
        snapshot = snapshot.copy(phase = phase, progressText = text, originalImage = original,
            sourceInfo = if (text.startsWith("源图：")) text else snapshot.sourceInfo)
        return true
    }

    @Synchronized
    fun complete(revision: Long, result: QuoteAiResult): Boolean {
        if (!accepts(revision) || snapshot.phase in setOf(QuoteAiTaskPhase.SENDING, QuoteAiTaskPhase.FAILED, QuoteAiTaskPhase.READY)) return false
        require(result.text.isNotBlank() || result.images.isNotEmpty()) { "模型没有返回结果" }
        require(!snapshot.imageTask || result.images.isNotEmpty()) { "模型没有返回图片" }
        snapshot = snapshot.copy(phase = QuoteAiTaskPhase.READY, imageTask = snapshot.imageTask || result.images.isNotEmpty(),
            progressText = "任务完成，可确认后发送",
            resultText = result.text, resultImages = result.images.toList(), error = "")
        return true
    }

    /** Streaming is a full replacement. Even a confirmed end waits for execute's final result. */
    @Synchronized
    fun textSnapshot(revision: Long, text: String, ended: Boolean): Boolean {
        if (!accepts(revision) || snapshot.phase in setOf(QuoteAiTaskPhase.READY, QuoteAiTaskPhase.SENDING, QuoteAiTaskPhase.FAILED)) return false
        val progress = when {
            ended -> "小微回答已生成，正在整理"
            text.isNotBlank() -> "已收到小微文字，等待完成确认"
            else -> "小微正在生成"
        }
        if (snapshot.phase == QuoteAiTaskPhase.WORKING && snapshot.resultText == text && snapshot.progressText == progress) return false
        snapshot = snapshot.copy(phase = QuoteAiTaskPhase.WORKING, progressText = progress, resultText = text, error = "")
        return true
    }

    /** Explicit user choice, never a host-final signal; revoke every pending callback first. */
    @Synchronized
    fun adoptCurrentText(expectedRevision: Long, visibleText: String): Boolean {
        if (snapshot.revision != expectedRevision || !snapshot.nativeTextReview ||
            snapshot.phase != QuoteAiTaskPhase.WORKING || snapshot.imageTask || snapshot.resultImages.isNotEmpty() ||
            snapshot.resultText.isBlank() || snapshot.resultText != visibleText) return false
        snapshot = snapshot.copy(revision = snapshot.revision + 1, phase = QuoteAiTaskPhase.READY,
            progressText = "已采用当前文字，可编辑后发送", error = "")
        return true
    }

    @Synchronized
    fun fail(revision: Long, reason: String): Boolean {
        if (!accepts(revision)) return false
        snapshot = snapshot.copy(phase = QuoteAiTaskPhase.FAILED, progressText = "任务失败", error = reason.take(120))
        return true
    }

    /** A new prompt revokes old results while retaining the immutable quoted source. */
    @Synchronized
    fun regenerate(prompt: String): Long? {
        if (prompt.isBlank() || snapshot.phase in setOf(QuoteAiTaskPhase.CANCELLED, QuoteAiTaskPhase.SENT, QuoteAiTaskPhase.SENDING)) return null
        val revision = snapshot.revision + 1
        snapshot = snapshot.copy(revision = revision, description = prompt.trim(), imageTask = true,
            phase = QuoteAiTaskPhase.PREPARING, progressText = "准备生成新图",
            resultImages = emptyList(), resultText = "", error = "", generationMode = snapshot.originalImage == null)
        return revision
    }

    @Synchronized
    fun beginSend(text: String, imageIndex: Int): Boolean {
        if (snapshot.phase != QuoteAiTaskPhase.READY) return false
        if (snapshot.imageTask) {
            if (imageIndex !in snapshot.resultImages.indices || !snapshot.resultImages[imageIndex].isFile) return false
        } else if (text.isBlank()) return false
        snapshot = snapshot.copy(phase = QuoteAiTaskPhase.SENDING, progressText = "正在发送",
            resultText = if (snapshot.imageTask) snapshot.resultText else text)
        return true
    }

    @Synchronized
    fun sent(revision: Long): Boolean {
        if (!accepts(revision) || snapshot.phase != QuoteAiTaskPhase.SENDING) return false
        snapshot = snapshot.copy(phase = QuoteAiTaskPhase.SENT, progressText = "已提交微信发送")
        return true
    }

    @Synchronized
    fun cancel(): Boolean {
        if (snapshot.phase in setOf(QuoteAiTaskPhase.SENT, QuoteAiTaskPhase.CANCELLED)) return false
        snapshot = snapshot.copy(phase = QuoteAiTaskPhase.CANCELLED, progressText = "已取消", revision = snapshot.revision + 1)
        return true
    }
}
