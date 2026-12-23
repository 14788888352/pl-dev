package t.mma.hooks.items.quoteai

import android.app.Activity
import t.mma.hooks.api.model.WeChatMessage
import java.io.File

/**
 * Request-scoped answer boundary. A launch token or a presented half-screen is
 * never an answer. Production stays unavailable until the host's submission,
 * request ownership and final text/image result contracts have all been proved.
 */
internal interface QuoteAiNativeBackend {
    /** Side-effect-free admission, before preparing media or constructing a model client. */
    val available: Boolean
    fun createRequest(): Request

    interface Request : AutoCloseable {
        /** Worker only. Inputs are read-only; output images must belong to directory. */
        fun execute(input: QuoteAiInput, directory: File, onProgress: (String) -> Unit): QuoteAiResult
        /** Non-blocking, thread-safe terminal abort, including a race with execute entry. */
        fun cancel()
        /** Thread-safe terminal release; it must never destroy a host-wide observer. */
        override fun close()
    }

    object Unavailable : QuoteAiNativeBackend {
        const val REASON = "小微回答回传接口尚未就绪，引用模型方案已暂停；长按问豆包仍可使用"
        override val available = false
        override fun createRequest(): Request = error(REASON)
    }
}

/**
 * An explicitly UI-owned submission, separate from the answer-returning backend.
 * A successful open only dispatches the native screen; it never creates a READY answer.
 */
internal interface QuoteAiNativeHandoff {
    /** Main thread; preserve the host's current eligibility and anti-nesting checks. */
    fun checkAvailable(activity: Activity, source: WeChatMessage, image: Boolean)
    /** Worker only; hash/read media here, never in the UI launch callback. */
    fun prepare(input: QuoteAiInput, requestId: String, chatName: String): Launch

    fun interface Launch {
        /** Main thread, after closing the Hchat window and revalidating its owner. */
        fun open(activity: Activity, source: WeChatMessage)
    }

    class Failure(val status: String) : IllegalStateException(status)
}
