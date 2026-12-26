package t.mma.hooks.items.quoteai

import kotlin.math.min

/** Pure geometry shared by the Canvas renderer and the offline regression suite. */
internal object QuoteAiCompareGeometry {
    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = (right - left).coerceAtLeast(0f)
        val height: Float get() = (bottom - top).coerceAtLeast(0f)
    }

    data class Wipe(val original: Bounds, val result: Bounds, val dividerX: Float)
    data class Size(val width: Int, val height: Int)

    /** Window caps include the complete task surface, not only the image. */
    fun windowLimit(available: Int): Int = (available.coerceAtLeast(1).toLong() * 9L / 10L)
        .coerceAtLeast(1L).toInt()

    /** Aspect-fit the image into the budget; a pending preview uses a 4:3 placeholder. */
    fun previewSize(imageWidth: Int, imageHeight: Int, maxWidth: Int, maxHeight: Int): Size {
        val sourceWidth = if (imageWidth > 0 && imageHeight > 0) imageWidth.toDouble() else 4.0
        val sourceHeight = if (imageWidth > 0 && imageHeight > 0) imageHeight.toDouble() else 3.0
        val width = maxWidth.coerceAtLeast(1)
        val height = maxHeight.coerceAtLeast(1)
        return if (width * sourceHeight <= height * sourceWidth) {
            Size(width, (width * sourceHeight / sourceWidth).toInt().coerceIn(1, height))
        } else {
            Size((height * sourceWidth / sourceHeight).toInt().coerceIn(1, width), height)
        }
    }

    fun fitCenter(width: Int, height: Int, frame: Bounds): Bounds {
        if (width <= 0 || height <= 0 || frame.width <= 0f || frame.height <= 0f) {
            return Bounds(frame.left, frame.top, frame.left, frame.top)
        }
        val scale = min(frame.width / width, frame.height / height)
        val fittedWidth = width * scale
        val fittedHeight = height * scale
        val left = frame.left + (frame.width - fittedWidth) / 2f
        val top = frame.top + (frame.height - fittedHeight) / 2f
        return Bounds(left, top, left + fittedWidth, top + fittedHeight)
    }

    /** Drag left to see the original, right to see the new image.
     * The handle follows the finger; at intermediate positions the new image
     * occupies the left clip and the original occupies the right clip.
     */
    fun wipe(frame: Bounds, position: Float): Wipe {
        val safePosition = if (position.isFinite()) position.coerceIn(0f, 1f) else .5f
        val divider = frame.left + frame.width * safePosition
        return Wipe(Bounds(divider, frame.top, frame.right, frame.bottom),
            Bounds(frame.left, frame.top, divider, frame.bottom), divider)
    }

    fun positionAt(frame: Bounds, x: Float): Float =
        if (frame.width <= 0f || !x.isFinite()) .5f else ((x - frame.left) / frame.width).coerceIn(0f, 1f)

    fun sampleSize(width: Int, height: Int, maxSide: Int = 1440, maxPixels: Long = 1_500_000L): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        while (sample < (1 shl 30) &&
            (width.toLong() / sample > maxSide.coerceAtLeast(1) ||
                height.toLong() / sample > maxSide.coerceAtLeast(1) ||
                (width.toLong() / sample).coerceAtLeast(1) *
                (height.toLong() / sample).coerceAtLeast(1) > maxPixels.coerceAtLeast(1))) {
            sample *= 2
        }
        return sample
    }
}

/** Dialog bounds are display/window bounds, never the wrap-content decor's own size. */
internal object QuoteAiPanelGeometry {
    data class Insets(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

    fun availableSize(windowWidth: Int, windowHeight: Int, insets: Insets?, visibleFrame: QuoteAiCompareGeometry.Size?): QuoteAiCompareGeometry.Size {
        val width = windowWidth.coerceAtLeast(1)
        val height = windowHeight.coerceAtLeast(1)
        // WindowMetrics + insets are authoritative; a floating decor size must never feed back
        // into the next window cap. The display frame is the fallback for older platforms.
        val visible = if (insets == null) visibleFrame?.takeIf { it.width > 0 && it.height > 0 } else null
        fun axis(size: Int, leading: Int, trailing: Int, frame: Int?): Int {
            val insetSize = (size.toLong() - leading.coerceAtLeast(0).toLong() - trailing.coerceAtLeast(0).toLong())
                .coerceIn(1L, size.toLong()).toInt()
            return minOf(insetSize, frame?.coerceIn(1, size) ?: size)
        }
        return QuoteAiCompareGeometry.Size(axis(width, insets?.left ?: 0, insets?.right ?: 0, visible?.width),
            axis(height, insets?.top ?: 0, insets?.bottom ?: 0, visible?.height))
    }

    fun panelWidth(availableWidth: Int, readableWidth: Int): Int =
        minOf(QuoteAiCompareGeometry.windowLimit(availableWidth), readableWidth.coerceAtLeast(1))

    /** Leave a small usable comparison target when chrome itself needs scrolling. */
    fun previewHeight(availableHeight: Int, chromeHeight: Int, minimumHeight: Int): Int {
        val available = availableHeight.coerceAtLeast(1)
        val minimum = minOf(minimumHeight.coerceAtLeast(1), (available / 4).coerceAtLeast(1))
        return (available.toLong() - chromeHeight.coerceAtLeast(0).toLong())
            .coerceIn(minimum.toLong(), available.toLong()).toInt()
    }
}

/** No invented progress: animation describes activity, while task phases carry status. */
internal class QuoteAiCompareMotion {
    var position = .5f
        private set
    var busy = false
        private set
    var attached = false
        private set
    var released = false
        private set
    val shouldAnimate: Boolean get() = busy && attached && !released

    fun update(busy: Boolean, ready: Boolean) {
        if (released) return
        this.busy = busy
        if (ready) position = .5f
    }

    fun attach() { if (!released) attached = true }
    fun detach() { attached = false }
    fun move(value: Float) { if (!released && value.isFinite()) position = value.coerceIn(0f, 1f) }
    fun release() { released = true; attached = false; busy = false }
}

/** Panel-local UI state; the runtime remains the authority for task phases and revisions. */
internal class QuoteAiPanelState(initial: QuoteAiTaskSnapshot) {
    var snapshot = initial
        private set
    var selectedIndex = 0
        private set
    var draft = initial.resultText
        private set
    var edited = false
        private set
    var promptExpanded = false
        private set
    var previewCleared = false
        private set
    var generationRequested = false
        private set
    var sendRequested = false
        private set
    var closed = false
        private set

    private var awaitingGenerationResult = false

    val busy: Boolean get() = generationRequested || snapshot.phase in BUSY_PHASES
    val originalImage get() = snapshot.originalImage
    val resultImages get() = if (previewCleared) emptyList() else snapshot.resultImages
    val selectedImage get() = resultImages.getOrNull(selectedIndex)
    val canDescribeNewImage: Boolean get() = !closed && !sendRequested && !generationRequested &&
        snapshot.imageTask && snapshot.phase == QuoteAiTaskPhase.READY && originalImage != null &&
        resultImages.isNotEmpty() && !promptExpanded

    fun accept(next: QuoteAiTaskSnapshot): Boolean {
        if (closed || next.id != snapshot.id || next.revision < snapshot.revision) return false
        if (next.revision > snapshot.revision) {
            selectedIndex = 0
            edited = false
            draft = next.resultText
            previewCleared = false
            generationRequested = false
            sendRequested = false
            awaitingGenerationResult = promptExpanded
        } else if (!edited) {
            draft = next.resultText
        }
        if (awaitingGenerationResult && !previewCleared && next.phase == QuoteAiTaskPhase.READY && next.resultImages.isNotEmpty()) {
            promptExpanded = false
            awaitingGenerationResult = false
        }
        if (next.phase == QuoteAiTaskPhase.FAILED) sendRequested = false
        snapshot = next
        selectedIndex = selectedIndex.coerceIn(0, resultImages.lastIndex.coerceAtLeast(0))
        return true
    }

    fun edit(text: String) { if (!closed && !sendRequested) { draft = text; edited = true } }
    fun select(index: Int): Boolean {
        if (closed || index !in resultImages.indices || index == selectedIndex) return false
        selectedIndex = index
        return true
    }

    /** Expanding discards only generated previews; the quoted original stays visible. */
    fun expandPrompt(): Boolean {
        if (!canDescribeNewImage) return false
        promptExpanded = true
        previewCleared = true
        awaitingGenerationResult = false
        selectedIndex = 0
        return true
    }

    fun canGenerate(prompt: String): Boolean = promptExpanded && !closed && !generationRequested &&
        !sendRequested && prompt.isNotBlank() && originalImage != null &&
        snapshot.phase in setOf(QuoteAiTaskPhase.READY, QuoteAiTaskPhase.FAILED)

    fun beginGeneration(prompt: String): Boolean {
        if (!canGenerate(prompt)) return false
        previewCleared = true
        generationRequested = true
        return true
    }

    fun generationRejected() { generationRequested = false }

    fun canSave(imageExists: Boolean): Boolean = !closed && !sendRequested && !generationRequested &&
        snapshot.imageTask && snapshot.phase == QuoteAiTaskPhase.READY &&
        !previewCleared && selectedImage != null && imageExists

    fun canSend(imageExists: Boolean): Boolean = !closed && !sendRequested && !generationRequested &&
        snapshot.phase == QuoteAiTaskPhase.READY &&
        if (snapshot.imageTask) !previewCleared && selectedImage != null && imageExists else draft.isNotBlank()

    fun canAdoptCurrentText(): Boolean = !closed && !sendRequested && !generationRequested &&
        snapshot.nativeTextReview && snapshot.phase == QuoteAiTaskPhase.WORKING && !snapshot.imageTask &&
        snapshot.resultImages.isEmpty() && snapshot.resultText.isNotBlank()

    fun beginSend(imageExists: Boolean): Boolean {
        if (!canSend(imageExists)) return false
        sendRequested = true
        return true
    }

    fun sendRejected() { sendRequested = false }

    /** Exactly one cancellation for all dismiss/close/destroy paths, including SENDING. */
    fun dismissShouldCancel(): Boolean {
        if (closed) return false
        closed = true
        return snapshot.phase != QuoteAiTaskPhase.SENT && snapshot.phase != QuoteAiTaskPhase.CANCELLED
    }

    companion object {
        private val BUSY_PHASES = setOf(QuoteAiTaskPhase.PREPARING, QuoteAiTaskPhase.CONNECTING,
            QuoteAiTaskPhase.WORKING, QuoteAiTaskPhase.DOWNLOADING, QuoteAiTaskPhase.SENDING)
    }
}
