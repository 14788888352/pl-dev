package t.mma.hooks.items.quoteai

import java.io.File

/**
 * Request-scoped answer boundary. A launch token, progress label or a presented
 * half-screen is never an answer. Only a validated result can enter READY.
 */
internal interface QuoteAiNativeBackend {
    /** Side-effect-free admission, before preparing media or constructing a model client. */
    val available: Boolean
    fun createRequest(): Request

    interface Request : AutoCloseable {
        /** Worker only. Inputs are read-only; output images must belong to directory. */
        fun execute(input: QuoteAiInput, directory: File, onProgress: (String) -> Unit): QuoteAiResult
        /** Full text snapshots, never deltas. A snapshot is read-only until execution returns. */
        fun executeWithUpdates(input: QuoteAiInput, directory: File, onProgress: (String) -> Unit,
                               onText: (String, Boolean) -> Unit): QuoteAiResult = execute(input, directory, onProgress)
        /** Actual review-surface visibility; safe before execute and after cancellation. */
        fun presentation(visible: Boolean) {}
        /** Non-blocking, thread-safe terminal abort, including a race with execute entry. */
        fun cancel()
        /** Thread-safe terminal release; it must never destroy a host-wide observer. */
        override fun close()
    }

    object Unavailable : QuoteAiNativeBackend {
        const val REASON = "小微后台回答接口尚未接通，本次任务未提交"
        override val available = false
        override fun createRequest(): Request = error(REASON)
    }
}
