/* Adapted from Ujhhgtg/WeKit SuperConversationPinning.kt, e09e52aabbfbf8370c1b149371821c76258c6c5d (GPL-3.0). */
package t.mma.hooks.items.globalprioritypin

/** A null decision continues WeChat's comparison, including its own equal-rank tie breakers. */
internal object SuperPinOrdering {
    private const val PLACED_TOP_BIT = 1L shl 62

    fun compare(
        priorities: Map<String, Int>,
        current: String?,
        currentFlag: Long,
        other: String?,
        otherFlag: Long
    ): Int? {
        if (priorities.isEmpty()) return null
        val currentPinned = currentFlag and PLACED_TOP_BIT != 0L
        val otherPinned = otherFlag and PLACED_TOP_BIT != 0L
        if (currentPinned != otherPinned) return if (currentPinned) -1 else 1
        val currentPriority = priorities[current] ?: 0
        val otherPriority = priorities[other] ?: 0
        return if (currentPriority == otherPriority) null else otherPriority.compareTo(currentPriority)
    }
}
