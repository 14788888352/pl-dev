package t.mma.hooks.items.quoteai.xiaowei

import java.io.IOException

/** This suite exercises Store; the actual PB codec has its own suite. */
internal object XiaoweiWire {
    var forceWrongCard = false
    var forceWrongImage = false
    fun card(bytes: ByteArray, dialogueId: Long, serverId: Long): XiaoweiCard? {
        val fields = bytes.toString(Charsets.UTF_8).split('|', limit = 4)
        if (fields.size != 4) throw IOException("synthetic malformed card")
        if (fields[1].toLong() != dialogueId || fields[2].toLong() != serverId) return null
        return when (fields[0]) {
            "T" -> XiaoweiCard(if (forceWrongCard) serverId + 1 else serverId, fields[3], null)
            "I" -> XiaoweiCard(serverId, null, XiaoweiImage(fields[3], null, null, "2",
                if (forceWrongImage) dialogueId + 1 else dialogueId, serverId))
            else -> null
        }
    }
}
