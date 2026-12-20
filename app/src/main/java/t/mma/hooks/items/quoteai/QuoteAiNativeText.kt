package t.mma.hooks.items.quoteai

/**
 * Pure text-snapshot reducer for events whose request ownership has ALREADY
 * been established by the caller. This class cannot establish that ownership:
 * a session ID, a TTS msg_id, or a similar timestamp alone is insufficient.
 *
 * Verified 8.0.80 c91.m consumer behavior: source=1 is the ASR branch; the other
 * branch resets on seq=0 and appends each fragment, including negative seqs.
 * TTS COMPLETED (1) snapshots the nonblank buffer. It is neither an image/tool
 * completion signal nor proof that the whole request has finished.
 *
 * Stricter admission than the host: require an observed seq=0; malformed text,
 * interrupted snapshots and resource exhaustion invalidate this reducer. No
 * timeout, sequence heuristic, guessed ID equality, sorting or deduplication.
 * Not installed in the production backend while message-level ownership and
 * the real image/request lifecycle remain unproven.
 */
internal class QuoteAiNativeText : AutoCloseable {
    enum class Phase { WAITING, COLLECTING, INVALID, CLOSED }
    enum class Update { APPENDED, RESET, ASR_IGNORED, REJECTED }

    private var phase = Phase.WAITING
    private var buffer = StringBuilder()
    private var utf8Bytes = 0
    private var fragments = 0

    @Synchronized fun phase(): Phase = phase

    /** Only call after independently proving this exact text event is owned. */
    @Synchronized fun onText(text: String?, sequence: Int?, source: Long?): Update {
        if (phase == Phase.INVALID || phase == Phase.CLOSED) return Update.REJECTED
        if (source == ASR_SOURCE) return Update.ASR_IGNORED
        if (text == null || sequence == null || source == null || source !in 0..0xffffffffL) {
            return invalidate()
        }
        val size = utf8Size(text) ?: return invalidate()
        val reset = sequence == 0
        if (!reset && phase != Phase.COLLECTING) return invalidate()
        val priorBytes = if (reset) 0 else utf8Bytes
        val priorFragments = if (reset) 0 else fragments
        if (size > MAX_UTF8_BYTES - priorBytes || priorFragments >= MAX_FRAGMENTS) return invalidate()
        if (reset) clear()
        buffer.append(text)
        utf8Bytes = priorBytes + size
        fragments = priorFragments + 1
        phase = Phase.COLLECTING
        return if (reset) Update.RESET else Update.APPENDED
    }

    /**
     * The caller must prove ownership of this TTS event separately from text.
     * msg_id is preserved by the wire parser but is NOT assumed equal to any
     * text_output_id, trace ID, client ID or query ID here.
     */
    @Synchronized fun onTtsExtraInfo(info: QuoteAiNativeWire.TtsExtraInfo): String? {
        if (phase == Phase.INVALID || phase == Phase.CLOSED) return null
        if (info.finishReason == INTERRUPTED) {
            invalidate()
            return null
        }
        if (info.finishReason != COMPLETED || phase != Phase.COLLECTING || buffer.isBlank()) return null
        val snapshot = buffer.toString()
        clear()
        phase = Phase.WAITING
        return snapshot
    }

    @Synchronized override fun close() {
        clear()
        phase = Phase.CLOSED
    }

    private fun invalidate(): Update {
        clear()
        phase = Phase.INVALID
        return Update.REJECTED
    }

    private fun clear() {
        // Release the old backing storage as well as its visible contents.
        buffer = StringBuilder()
        utf8Bytes = 0
        fragments = 0
    }

    private fun utf8Size(text: String): Int? {
        if (text.length > MAX_UTF8_BYTES) return null
        var bytes = 0
        var index = 0
        while (index < text.length) {
            val char = text[index++]
            bytes += when {
                char.code < 0x80 -> 1
                char.code < 0x800 -> 2
                Character.isHighSurrogate(char) -> {
                    if (index == text.length || !Character.isLowSurrogate(text[index++])) return null
                    4
                }
                Character.isLowSurrogate(char) -> return null
                else -> 3
            }
            if (bytes > MAX_UTF8_BYTES) return null
        }
        return bytes
    }

    companion object {
        const val MAX_UTF8_BYTES = 256 * 1024
        const val MAX_FRAGMENTS = 4096
        private const val ASR_SOURCE = 1L
        private const val COMPLETED = 1
        private const val INTERRUPTED = 2
    }
}
