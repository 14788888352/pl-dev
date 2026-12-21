/*
 * Adapted from Ujhhgtg/WeKit BeautifyConversationList.kt and WeConversationListViewApi.kt,
 * e09e52aabbfbf8370c1b149371821c76258c6c5d. GPL-3.0; see
 * docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.conversationlistbeauty

import t.mma.hooks.items.groupbar.AdapterPositionSnapshot

/** Bound conversations, not storage rows: this order already includes filtering and sorting. */
internal data class ConversationIsland(
    val conversation: Any,
    val first: Boolean,
    val last: Boolean,
    val gapBefore: Boolean,
) {
    companion object {
        private const val PLACED_TOP_BIT = 0x4000000000000000L

        fun resolve(
            raw: Int,
            snapshot: AdapterPositionSnapshot?,
            count: () -> Int,
            itemAt: (Int) -> Any?,
            readFlag: (Any) -> Long,
        ): ConversationIsland? {
            val size = snapshot?.itemCount ?: count()
            val position = snapshot?.visiblePosition ?: raw
            if (position !in 0 until size) return null
            val current = snapshot?.currentRawPosition ?: raw
            val item = itemAt(current) ?: return null
            // A null snapshot neighbour is the actual end of the filtered list; never inspect
            // raw +/- 1 in this case, including when only one conversation remains visible.
            val previous = if (snapshot != null) snapshot.previousRawPosition else (raw - 1).takeIf { raw > 0 }
            val next = if (snapshot != null) snapshot.nextRawPosition else (raw + 1).takeIf { it < size }
            val pinned = readFlag(item) and PLACED_TOP_BIT != 0L
            fun boundary(index: Int?): Boolean {
                val neighbour = index?.let(itemAt) ?: return false
                return (readFlag(neighbour) and PLACED_TOP_BIT != 0L) != pinned
            }
            val gapBefore = boundary(previous)
            return ConversationIsland(item, position == 0 || gapBefore, position == size - 1 || boundary(next), gapBefore)
        }
    }
}
