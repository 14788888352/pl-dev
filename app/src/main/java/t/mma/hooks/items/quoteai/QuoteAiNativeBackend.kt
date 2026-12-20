package t.mma.hooks.items.quoteai

import java.io.File

/**
 * Internal answer contract, not a WeChat/JNI adapter. No real adapter is installed.
 * Runtime's constructor accepts an instance for deterministic tests (and a future,
 * separately verified adapter); production always defaults to [Unavailable].
 * There is deliberately no mutable process-wide registry or model-client wrapper.
 */
internal interface QuoteAiNativeBackend {
    /** Cheap, side-effect-free admission check, before any quoted media is prepared. */
    val available: Boolean

    /** Called on Runtime's worker. Return a fresh, inert request without starting work. */
    fun createRequest(): Request

    interface Request : AutoCloseable {
        /**
         * Runs on a worker, returning an answer only (never a launch/status token).
         * Input contains the instruction, selected quoted text/original image and
         * edit/generate/emoji flags. Treat input files as read-only; put output
         * images in directory. Runtime retains files for review and manual send.
         * Progress can arrive from any thread; Runtime gates it by owner/revision.
         * This contract grants no permission to send messages or launch host UI.
         * Called at most once. Abort if cancel/close happened before execute entry;
         * cancellation may race execution and callback delivery.
         */
        fun execute(input: QuoteAiInput, directory: File, onProgress: (String) -> Unit): QuoteAiResult

        /** Thread-safe, non-blocking terminal abort; safe even before execute or after close. */
        fun cancel()

        /** Thread-safe, non-blocking terminal release, also after success or failure. */
        override fun close()
    }

    object Unavailable : QuoteAiNativeBackend {
        const val REASON = "小微回答回传接口尚未就绪，模型方案已暂停"
        override val available = false
        override fun createRequest(): Request = error(REASON)
    }
}
