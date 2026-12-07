package t.mma.hooks.items.floatingchat

import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider

/** Local list semantics; leave the shared contact/mention display-name APIs unchanged. */
internal object FriendDirectNames {
    fun display(remark: String?, roomNickname: String?, nickname: String?, wxId: String): String =
        sequenceOf(remark, roomNickname, nickname, wxId)
            .map { it.orEmpty().replace('\n', ' ').replace('\r', ' ').trim() }
            .firstOrNull { it.isNotBlank() } ?: wxId

    fun currentRoom(boundRoom: String, current: String): Boolean =
        boundRoom.isNotBlank() && (boundRoom.endsWith("@chatroom") || boundRoom.endsWith("@im.chatroom")) &&
            current == boundRoom

    /** Clip actual pixels rather than only drawing a circular background. */
    fun decorateAvatar(view: View) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(target: View, outline: Outline) {
                val edge = minOf(target.width, target.height)
                val left = (target.width - edge) / 2
                val top = (target.height - edge) / 2
                outline.setOval(left, top, left + edge, top + edge)
            }
        }
        view.clipToOutline = true
    }
}
