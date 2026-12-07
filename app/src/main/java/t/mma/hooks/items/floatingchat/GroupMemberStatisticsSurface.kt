package t.mma.hooks.items.floatingchat
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ImageSpan
import android.text.TextUtils
import android.view.*
import android.widget.*
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatContact
import t.mma.hooks.api.media.WeChatEmojiPanel
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.util.WeakHashMap

/** Owns the statistics label and height reservation, never native title/menu presentation. */
internal class GroupMemberStatisticsSurface {
    private class State(val statistics: TextView, val baseHeight: Int, val originalHeight: Int, var titleRoot: View, var titleHeight: Int, var title: TextView) {
        var iconsLoaded = false
        var maleIcon: Drawable? = null
        var femaleIcon: Drawable? = null
        var statisticsWidth = -1
        var statisticsHeight = 0
    }
    private val states = WeakHashMap<ViewGroup, State>()
    private val quickReplies = FriendDirectPickerBridge()
    private val avatars = FriendDirectAvatarLoader()
    private val emojiPanels = WeChatEmojiPanel()
    private var emojiBinding: WeChatEmojiPanel.Binding? = null
    private var emojiDialog: AlertDialog? = null
    private val VISIBLE_FRIEND_ROWS = 8
    private val dialogs = mutableSetOf<AlertDialog>()
    private var memberLoader: ((ViewGroup) -> Unit)? = null
    private var activeListDialog: AlertDialog? = null
    private var activeReplyDialog: AlertDialog? = null
    @Volatile private var closed = false
    private var memberListGeneration = 0L
    private var loadingMemberNames = false
    fun setMemberLoader(loader: (ViewGroup) -> Unit) { memberLoader = loader }
    fun apply(header: ViewGroup, title: TextView?, text: String?, colorOverride: Int? = null, onClick: (() -> Unit)? = null) {
        if (closed) return
        if (text == null) { restore(header); return }
        // Native title replacement can span more than one traversal. Retain the
        // last valid state until a title in this host is available again.
        val currentTitle = title?.takeIf { titleRoot(header, it) != null }
            ?: states[header]?.title?.takeIf { titleRoot(header, it) != null }
            ?: return
        val state = states.getOrPut(header) {
            val label = TextView(header.context).apply {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                setSingleLine(true); ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER
                setPadding(dp(header, 10), dp(header, 4), dp(header, 10), dp(header, 4))
                background = GradientDrawable().apply { cornerRadius = dp(header, 24).toFloat() }
                visibility = View.INVISIBLE
            }
            val titleRoot = titleRoot(header, currentTitle)!!
            val titleHeight = titleRoot.layoutParams.height
            val titleParams = titleRoot.layoutParams
            titleParams.height = header.height
            titleRoot.layoutParams = titleParams
            val originalHeight = header.layoutParams.height
            val baseHeight = header.height
            FloatingChatCardVisuals.ownPresentation(label)
            header.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            State(label, baseHeight, originalHeight, titleRoot, titleHeight, currentTitle)
        }
        val currentRoot = titleRoot(header, currentTitle)!!
        if (state.titleRoot !== currentRoot) {
            val previousParams = state.titleRoot.layoutParams
            previousParams.height = state.titleHeight
            state.titleRoot.layoutParams = previousParams
            state.titleRoot = currentRoot
            state.titleHeight = currentRoot.layoutParams.height
        }
        // Native layout-param updates can also reuse the same title root.
        val titleParams = currentRoot.layoutParams
        if (titleParams.height != state.baseHeight) {
            titleParams.height = state.baseHeight
            currentRoot.layoutParams = titleParams
        }
        state.title = currentTitle
        GroupMemberStatisticsLabelHost.ensure(header, state.statistics)
        val dark = header.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val prefs = t.mma.preferences.HchatStorage.preferences(header.context, "Hchat_global_config")
        val capsuleColor = colorOverride ?: prefs.getInt(GroupMemberStatisticsRuntime.COLOR_KEY, GroupMemberStatisticsRuntime.DEFAULT_COLOR)
        val friendsOnly = prefs.getBoolean(GroupMemberStatisticsRuntime.FRIENDS_ONLY_KEY, false)
        applyStatistics(header, state, text, if (dark) Color.WHITE else 0xFF191D21.toInt(), currentTitle, capsuleColor)
        val memberClick: (() -> Unit)? = onClick ?: if (friendsOnly) {
            { memberLoader?.invoke(header) }
        } else null
        state.statistics.isClickable = memberClick != null
        state.statistics.setOnClickListener(memberClick?.let { click -> View.OnClickListener {
            if (!closed) FriendDirectDialogs.guard("统计胶囊点击") {
                if (activeListDialog?.isShowing != true) click()
            }
        } })
        if (header.getChildAt(header.childCount - 1) !== state.statistics) state.statistics.bringToFront()
    }
    fun restore(header: ViewGroup) {
        val state = states.remove(header) ?: return
        FloatingChatCardVisuals.releasePresentation(state.statistics)
        state.statistics.setOnClickListener(null)
        state.statistics.text = null
        val titleParams = state.titleRoot.layoutParams
        titleParams.height = state.titleHeight
        state.titleRoot.layoutParams = titleParams
        (state.statistics.parent as? ViewGroup)?.removeView(state.statistics)
        val lp = header.layoutParams
        if (lp.height != state.originalHeight) { lp.height = state.originalHeight; header.layoutParams = lp }
    }
    /** Constant-time check of owned nodes; the shared mount owns event scheduling. */
    fun needsRecovery(header: ViewGroup): Boolean {
        val state = states[header] ?: return false
        return GroupMemberStatisticsLabelHost.needsRecovery(header, state.statistics) ||
            state.titleRoot.parent !== header || state.title.parent == null ||
            state.titleRoot.layoutParams.height != state.baseHeight
    }
    private fun titleRoot(header: ViewGroup, title: TextView): View? {
        var root: View = title
        repeat(24) {
            if (root.parent === header) return root
            root = root.parent as? View ?: return null
        }
        return null
    }
    fun label(header: ViewGroup): View? = states[header]?.statistics
    fun clear() {
        closed = true
        memberListGeneration++
        states.keys.toList().forEach { header -> FriendDirectDialogs.guard("恢复统计胶囊") { restore(header) } }
        dialogs.toList().forEach(FriendDirectDialogs::dismiss)
        dialogs.clear()
        activeListDialog = null
        activeReplyDialog = null
        releaseEmojiPanel()
        avatars.close()
        quickReplies.close()
    }
    private fun resourceId(view: View, name: String, type: String) =
        view.resources.getIdentifier(name, type, view.context.packageName)
    private fun dp(view: View, value: Int) = (value * view.resources.displayMetrics.density + 0.5f).toInt()
    private fun applyStatistics(header: ViewGroup, state: State, text: String?, ink: Int, title: TextView, colorOverride: Int?) {
        val label = state.statistics
        val visible = text != null
        if (visible && title.height <= 0) {
            if (label.visibility != View.INVISIBLE) label.visibility = View.INVISIBLE
            return
        }
        if (label.visibility != if (visible) View.VISIBLE else View.GONE) label.visibility = if (visible) View.VISIBLE else View.GONE
        var height = state.baseHeight
        if (visible) {
            val textChanged = label.text.toString() != text
            if (textChanged) label.text = statisticsText(header, state, text!!)
            if (label.currentTextColor != ink) label.setTextColor(ink)
            val color = colorOverride ?: if (ink == Color.WHITE) 0xB3242424.toInt() else 0xB3F7F7F7.toInt()
            val background = label.background as GradientDrawable
            if (background.color?.defaultColor != color) background.setColor(color)
            // The title occupies the whole middle capsule. Use its real measured bottom.
            var titleBottom = title.bottom
            var parent = title.parent as? View
            while (parent != null && parent !== header) {
                titleBottom += parent.top
                parent = parent.parent as? View
            }
            if (parent !== header) { label.visibility = View.INVISIBLE; return }
            val top = titleBottom + dp(header, 3)
            val availableWidth = (header.width - dp(header, 8)).coerceAtLeast(1)
            if (textChanged || state.statisticsWidth != availableWidth || label.isLayoutRequested) {
                label.measure(View.MeasureSpec.makeMeasureSpec(availableWidth, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                state.statisticsWidth = availableWidth
                state.statisticsHeight = label.measuredHeight
            }
            val lp = label.layoutParams as FrameLayout.LayoutParams
            if (lp.topMargin != top) { lp.topMargin = top; label.layoutParams = lp }
            height = maxOf(height, top + state.statisticsHeight)
        }
        val lp = header.layoutParams
        val desired = if (visible) height else state.originalHeight
        if (lp.height != desired) { lp.height = desired; header.layoutParams = lp }
    }

    fun showMembers(context: Context, members: List<WeChatContact>) {
        if (closed) return
        val activity = resolveActivity(context) ?: return
        if (!FriendDirectDialogs.isUsable(activity)) return
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            activity.runOnUiThread { if (!closed) showMembers(activity, members) }
            return
        }
        if (loadingMemberNames || activeListDialog?.isShowing == true) return
        loadingMemberNames = true
        val boundRoom = WeChatApis.chatPage()?.currentTalker().orEmpty()
        val ticket = ++memberListGeneration
        Thread({
            // Read the room map once per opening, never query one row at a time.
            val roomNames = FriendDirectDialogs.guard("读取本群昵称") {
                WeChatApis.contacts()?.getGroupMemberRoomDisplayNames(boundRoom).orEmpty()
            }.orEmpty()
            activity.runOnUiThread {
                if (ticket == memberListGeneration) loadingMemberNames = false
                if (!closed && ticket == memberListGeneration && FriendDirectDialogs.isUsable(activity) &&
                    FriendDirectNames.currentRoom(boundRoom, WeChatApis.chatPage()?.currentTalker().orEmpty())) {
                    FriendDirectDialogs.guard("创建好友列表") { showMemberList(activity, members, boundRoom, roomNames) }
                }
            }
        }, "Hchat-FriendDirectNames").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    private fun resolveActivity(context: Context): Activity? {
        var current = context
        repeat(12) {
            if (current is Activity) return current as Activity
            val wrapper = current as? android.content.ContextWrapper ?: return WeChatApis.currentActivity()?.currentActivity()
            if (wrapper.baseContext === current) return WeChatApis.currentActivity()?.currentActivity()
            current = wrapper.baseContext
        }
        return WeChatApis.currentActivity()?.currentActivity()
    }

    private fun showMemberList(activity: Activity, members: List<WeChatContact>, boundRoom: String, roomNames: Map<String, String>) {
        if (closed || activeListDialog?.isShowing == true || !FriendDirectDialogs.isUsable(activity)) return
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpFromContext(activity, 18), dpFromContext(activity, 14),
                dpFromContext(activity, 18), dpFromContext(activity, 14))
        }
        val title = TextView(activity).apply {
            text = SpannableString("好友直达（点击头像查看资料）").apply {
                setSpan(android.text.style.RelativeSizeSpan(0.55f), 4, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            textSize = 24f
            setTextColor(0xFF26221F.toInt())
            typeface = Typeface.create(typeface, Typeface.BOLD)
            setPadding(dpFromContext(activity, 2), dpFromContext(activity, 2), 0, dpFromContext(activity, 12))
        }
        card.addView(title)
        val list = ListView(activity).apply {
            divider = null
            dividerHeight = dpFromContext(activity, 8)
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            adapter = object : BaseAdapter() {
                override fun getCount() = members.size
                override fun getItem(position: Int) = members[position]
                override fun getItemId(position: Int) = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = convertView as? FriendRow ?: FriendRow(activity)
                    FriendDirectDialogs.guard("绑定好友行") { row.bind(getItem(position), boundRoom, roomNames[getItem(position).wxId]) }
                    return row
                }
            }
        }
        if (members.isEmpty()) {
            card.addView(TextView(activity).apply {
                text = "当前没有可直达的好友"
                textSize = 15f
                setTextColor(0xFF756D65.toInt())
                gravity = Gravity.CENTER
                setPadding(0, dpFromContext(activity, 24), 0, dpFromContext(activity, 24))
            }, LinearLayout.LayoutParams(-1, -2))
        } else {
            val rowHeight = dpFromContext(activity, 78)
            val availableHeight = ((activity.resources.displayMetrics.heightPixels * 0.74f).toInt()
                - dpFromContext(activity, 110)).coerceAtLeast(rowHeight)
            val scrollHeight = minOf(rowHeight * VISIBLE_FRIEND_ROWS, rowHeight * members.size, availableHeight)
            card.addView(list, LinearLayout.LayoutParams(-1, scrollHeight))
        }
        activeListDialog = showBlurredOverlay(activity, card, widthRatio = 0.92f, maxHeightRatio = 0.74f)
    }

    private inner class FriendRow(context: Context) : LinearLayout(context) {
        private val avatarStack = FrameLayout(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFE8E4DE.toInt()) }
            FriendDirectNames.decorateAvatar(this)
        }
        private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val fallback = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(0xFF6E675F.toInt())
            textSize = 20f
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFE8E4DE.toInt()) }
        }
        private val name = TextView(context).apply {
            setTextColor(0xFF26221F.toInt())
            textSize = 17f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dpFromContext(context, 12), 0, dpFromContext(context, 6), 0)
        }
        private val reply = capsuleButton(context, "快捷回复", filled = true).apply {
            textSize = 14f
            setPadding(dpFromContext(context, 8), 0, dpFromContext(context, 8), 0)
            maxLines = 1
        }
        private val mention = capsuleButton(context, "@", filled = true).apply {
            textSize = 22f
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33204926),
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xAA72C97D.toInt())
                    setStroke(dpFromContext(context, 1), 0xFF63866A.toInt())
                }, GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
            )
        }
        init {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpFromContext(context, 10), dpFromContext(context, 8),
                dpFromContext(context, 8), dpFromContext(context, 8))
            background = capsuleBackground(context, 0xCCF8FFF8.toInt(), 0xFF65836A.toInt())
            avatarStack.addView(image, FrameLayout.LayoutParams(-1, -1))
            avatarStack.addView(fallback, FrameLayout.LayoutParams(-1, -1))
            addView(avatarStack, LinearLayout.LayoutParams(dpFromContext(context, 54), dpFromContext(context, 54)))
            addView(name, LinearLayout.LayoutParams(0, -2, 1f))
            addView(mention, LinearLayout.LayoutParams(dpFromContext(context, 44), dpFromContext(context, 44)).apply {
                marginEnd = dpFromContext(context, 6)
            })
            addView(reply, LinearLayout.LayoutParams(-2, dpFromContext(context, 48)))
            isClickable = false
            isFocusable = false
        }
        fun bind(contact: WeChatContact, boundRoom: String, roomNickname: String?) {
            val displayName = FriendDirectNames.display(contact.remarkName, roomNickname, contact.nickname, contact.wxId)
            name.text = displayName
            fallback.text = displayName.firstOrNull()?.toString() ?: "?"
            name.setOnClickListener(null)
            name.isClickable = false
            name.isFocusable = false
            avatars.bind(contact, image, fallback)
            val profile = View.OnClickListener {
                if (!closed) FriendDirectDialogs.guard("打开好友资料") { WeChatApis.ui()?.openContactProfile(contact.wxId) }
            }
            avatarStack.setOnClickListener(profile)
            avatarStack.contentDescription = "查看${displayName}资料"
            mention.contentDescription = "在当前群聊艾特${displayName}"
            mention.isEnabled = true
            mention.setOnClickListener {
                val activity = resolveActivity(context) ?: return@setOnClickListener
                if (closed || !FriendDirectNames.currentRoom(boundRoom, WeChatApis.chatPage()?.currentTalker().orEmpty())) {
                    Toast.makeText(context, "当前群聊已切换，请重新打开好友直达", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                mention.isEnabled = false
                Thread({
                    val success = FriendDirectDialogs.guard("发送群聊艾特") {
                        if (closed || !FriendDirectNames.currentRoom(boundRoom, WeChatApis.chatPage()?.currentTalker().orEmpty())) false
                        else WeChatApis.messages()?.sendAt(boundRoom, contact.wxId, "") == true
                    } == true
                    activity.runOnUiThread {
                        if (!closed && FriendDirectDialogs.isUsable(activity) && activeListDialog?.isShowing == true) {
                            mention.isEnabled = true
                            Toast.makeText(context, if (success) "已发送艾特" else "艾特发送失败", Toast.LENGTH_SHORT).show()
                        }
                    }
                }, "Hchat-FriendDirectMention").start()
            }
            reply.setOnClickListener {
                val activity = resolveActivity(context) ?: return@setOnClickListener
                if (!closed && FriendDirectDialogs.isUsable(activity)) FriendDirectDialogs.guard("快捷回复点击") {
                    showQuickReplyDialog(activity, contact, displayName)
                }
            }
        }
    }

    private fun showQuickReplyDialog(activity: Activity, contact: WeChatContact,
                                     displayName: String = FriendDirectNames.display(contact.remarkName, null, contact.nickname, contact.wxId)) {
        if (closed || activeReplyDialog?.isShowing == true || !FriendDirectDialogs.isUsable(activity)) return
        val context = activity
        val dialog = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpFromContext(context, 18), dpFromContext(context, 16), dpFromContext(context, 18), dpFromContext(context, 16))
            background = GradientDrawable().apply {
                cornerRadius = dpFromContext(context, 32).toFloat()
                setColor(0xFF90EC9C.toInt())
            }
        }
        val title = TextView(context).apply {
            text = "快捷回复"
            textSize = 24f
            setTextColor(0xFF26221F.toInt())
            typeface = Typeface.create(typeface, Typeface.BOLD)
        }
        val target = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dpFromContext(context, 10), 0, dpFromContext(context, 12))
        }
        val targetAvatar = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            FriendDirectNames.decorateAvatar(this)
        }
        val nameInGroup = displayName
        val targetName = TextView(context).apply {
            text = "发送给：$nameInGroup"
            textSize = 16f
            setTextColor(0xFF322C27.toInt())
            setPadding(dpFromContext(context, 10), 0, 0, 0)
        }
        target.addView(targetAvatar, LinearLayout.LayoutParams(dpFromContext(context, 44), dpFromContext(context, 44)))
        target.addView(targetName, LinearLayout.LayoutParams(0, -2, 1f))
        val editor = EditText(context).apply {
            hint = "输入文字，也可使用键盘表情"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            gravity = Gravity.TOP or Gravity.START
            minLines = 4
            maxLines = 6
            setTextSize(16f)
            setTextColor(0xFF322C27.toInt())
            setHintTextColor(0xFF8C8178.toInt())
            setPadding(dpFromContext(context, 14), dpFromContext(context, 12), dpFromContext(context, 14), dpFromContext(context, 12))
            background = capsuleBackground(context, 0xCCF8FFF8.toInt(), 0xFF65836A.toInt())
        }
        val preview = FriendDirectMediaPreview(context)
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(target)
            addView(editor, LinearLayout.LayoutParams(-1, dpFromContext(context, 156)))
            addView(preview, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpFromContext(context, 8) })
        }
        val bodyScroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maximum = (resources.displayMetrics.heightPixels * .42f).toInt().coerceAtLeast(1)
                val supplied = View.MeasureSpec.getSize(heightMeasureSpec)
                val cap = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) maximum
                    else minOf(maximum, supplied)
                val mode = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.EXACTLY && supplied <= maximum)
                    View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(cap, mode))
            }
        }.apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(body, ViewGroup.LayoutParams(-1, -2))
        }
        // Header, recipient, editor, preview and media actions scroll; final send/cancel stays reachable.
        dialog.addView(bodyScroll, LinearLayout.LayoutParams(-1, -2, 1f))
        var selectedMedia: FriendDirectPickerBridge.Media? = null
        var selectedEmojiMd5: String? = null
        var pickerRequest: AutoCloseable? = null
        var selectionGeneration = 0L
        var composerAlive = true
        var sending = false
        val mediaButtons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val emojiButton = capsuleButton(context, "表情", false)
        val albumButton = capsuleButton(context, "相册", false)
        mediaButtons.addView(emojiButton, LinearLayout.LayoutParams(0, dpFromContext(context, 54), 1f).apply { rightMargin = dpFromContext(context, 8) })
        mediaButtons.addView(albumButton, LinearLayout.LayoutParams(0, dpFromContext(context, 54), 1f))
        body.addView(mediaButtons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpFromContext(context, 10) })
        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val cancel = capsuleButton(context, "取消", false)
        val send = capsuleButton(context, "发送", true)
        actions.addView(cancel, LinearLayout.LayoutParams(0, dpFromContext(context, 54), 1f).apply { rightMargin = dpFromContext(context, 8) })
        actions.addView(send, LinearLayout.LayoutParams(0, dpFromContext(context, 54), 1f))
        dialog.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpFromContext(context, 10) })
        loadAvatarAsync(context, contact, targetAvatar, null)
        var replyDialog: AlertDialog? = null
        fun releaseReply() {
            composerAlive = false
            selectionGeneration++
            pickerRequest?.close()
            pickerRequest = null
            preview.close()
            selectedMedia?.discard()
            selectedMedia = null
            selectedEmojiMd5 = null
        }
        fun enableComposer(enabled: Boolean) {
            send.isEnabled = enabled
            emojiButton.isEnabled = enabled
            albumButton.isEnabled = enabled
            editor.isEnabled = enabled
        }
        emojiButton.setOnClickListener {
            if (!closed && composerAlive && !sending) FriendDirectDialogs.guard("微信表情点击") {
                val ticket = ++selectionGeneration
                pickerRequest?.close()
                pickerRequest = null
                showWeChatEmojiPicker(activity, contact.wxId) { md5 ->
                    if (composerAlive && !closed && !sending && replyDialog?.isShowing == true && ticket == selectionGeneration) {
                        selectionGeneration++
                        selectedMedia?.discard()
                        selectedMedia = null
                        selectedEmojiMd5 = md5
                        preview.showEmoji(md5)
                    }
                }
            }
        }
        albumButton.setOnClickListener {
            if (closed || !composerAlive || sending) return@setOnClickListener
            val ticket = ++selectionGeneration
            pickerRequest?.close()
            pickerRequest = quickReplies.pickMedia(activity) { media ->
                if (!composerAlive || closed || sending || replyDialog?.isShowing != true || ticket != selectionGeneration) {
                    media?.discard()
                } else if (media != null) {
                    selectionGeneration++
                    selectedEmojiMd5 = null
                    selectedMedia?.discard()
                    selectedMedia = media
                    preview.showMedia(media)
                }
                // Cancel keeps the previous selection; no URI is materialized on cancel.
            }
        }
        cancel.setOnClickListener {
            FriendDirectDialogs.dismiss(replyDialog)
            // The first-level dialog remains attached below this reply window.
        }
        send.setOnClickListener {
            if (closed || !composerAlive || sending || replyDialog?.isShowing != true) return@setOnClickListener
            val text = editor.text?.toString().orEmpty().trim()
            val media = selectedMedia
            val emojiMd5 = selectedEmojiMd5
            if (text.isBlank() && media == null && emojiMd5 == null) {
                Toast.makeText(context, "请输入回复内容", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            sending = true
            enableComposer(false)
            pickerRequest?.close()
            selectionGeneration++
            // send() can enqueue asynchronous host work. Keep this path even after dismiss/return.
            media?.retainForSend()
            val sendingDialog = replyDialog
            runCatching {
                Thread({
                    val success = runCatching {
                        // Preserve the existing single-message priority; text is not sent as a second message.
                        when {
                            emojiMd5 != null -> WeChatApis.media()?.sendEmoji(contact.wxId, emojiMd5) == true
                            media != null && media.kind == FriendDirectPickerBridge.Kind.VIDEO -> WeChatApis.media()?.videos()?.send(contact.wxId, media.path) == true
                            media != null -> WeChatApis.media()?.sendImage(contact.wxId, media.path) == true
                            else -> WeChatApis.messages()?.sendText(contact.wxId, text) == true
                        }
                    }.getOrDefault(false)
                    activity.runOnUiThread {
                        if (!closed && composerAlive && replyDialog === sendingDialog && FriendDirectDialogs.isUsable(activity)) {
                            FriendDirectDialogs.guard("发送结果回调") {
                                sending = false
                                enableComposer(true)
                                if (success) {
                                    Toast.makeText(context, "已发送", Toast.LENGTH_SHORT).show()
                                    FriendDirectDialogs.dismiss(sendingDialog)
                                } else Toast.makeText(context, "发送失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }, "Hchat-FriendQuickReply").start()
            }.onFailure { error ->
                sending = false
                enableComposer(true)
                FriendDirectDialogs.report("启动快捷回复发送", error)
                Toast.makeText(context, "发送失败", Toast.LENGTH_SHORT).show()
            }
        }
        replyDialog = showBlurredOverlay(activity, dialog, widthRatio = 0.92f, maxHeightRatio = 0.82f,
            onDismiss = { releaseReply() })
        activeReplyDialog = replyDialog
        if (replyDialog == null) releaseReply()
        else FriendDirectDialogs.guard("输入框焦点") {
            editor.requestFocus()
            replyDialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private fun showWeChatEmojiPicker(activity: Activity, talker: String, onSelected: (String) -> Unit) {
        if (closed || emojiDialog?.isShowing == true || !FriendDirectDialogs.isUsable(activity)) return
        try {
            val keyboard = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            keyboard?.hideSoftInputFromWindow(activeReplyDialog?.window?.decorView?.windowToken, 0)
            val binding = emojiPanels.create(activity, talker) { md5 ->
                if (!closed && activeReplyDialog?.isShowing == true) {
                    FriendDirectDialogs.guard("微信表情选择") { onSelected(md5) }
                    // Native item click still has work after its callback. Detach/destroy
                    // our panel only after that stack has returned to the UI queue.
                    val selectedDialog = emojiDialog
                    activity.window.decorView.post {
                        if (emojiDialog === selectedDialog) FriendDirectDialogs.dismiss(selectedDialog)
                    }
                }
            }
            emojiBinding = binding
            val content = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(binding.view, LinearLayout.LayoutParams(-1,
                    (activity.resources.displayMetrics.heightPixels * 0.52f).toInt()))
            }
            val close = capsuleButton(activity, "关闭", false)
            content.addView(close, LinearLayout.LayoutParams(-1, dpFromContext(activity, 44)).apply {
                topMargin = dpFromContext(activity, 8)
            })
            close.setOnClickListener { FriendDirectDialogs.dismiss(emojiDialog) }
            emojiDialog = showBlurredOverlay(activity, content, .92f, .68f, "微信表情 · 选择表情")
            if (emojiDialog == null) releaseEmojiPanel()
        } catch (error: Throwable) {
            releaseEmojiPanel()
            FriendDirectDialogs.report("打开微信表情", error)
            Toast.makeText(activity, "微信表情面板暂未就绪，请重试", Toast.LENGTH_SHORT).show()
        }
    }

    private fun releaseEmojiPanel() {
        val binding = emojiBinding
        emojiBinding = null
        emojiDialog = null
        if (binding != null) FriendDirectDialogs.guard("释放微信表情") { binding.close() }
    }

    private fun capsuleBackground(context: Context, fill: Int, stroke: Int): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dpFromContext(context, 28).toFloat()
        setColor(fill)
        setStroke(dpFromContext(context, 1), stroke)
    }

    private fun capsuleButton(context: Context, label: String, filled: Boolean): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 16f
        setTextColor(if (filled) 0xFF204926.toInt() else 0xFF204926.toInt())
        background = GradientDrawable().apply {
            cornerRadius = dpFromContext(context, 24).toFloat()
            setColor(if (filled) 0xAA72C97D.toInt() else 0xCCF8FFF8.toInt())
            setStroke(dpFromContext(context, 1), 0xFF63866A.toInt())
        }
        isClickable = true
        isFocusable = true
    }

    private fun showBlurredOverlay(activity: Activity, content: View, widthRatio: Float,
                                   maxHeightRatio: Float, title: String? = null, onDismiss: (() -> Unit)? = null): AlertDialog? {
        if (closed || !FriendDirectDialogs.isUsable(activity)) return null
        val dialogContent = object : LinearLayout(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maximum = (resources.displayMetrics.heightPixels * maxHeightRatio).toInt().coerceAtLeast(1)
                val supplied = View.MeasureSpec.getSize(heightMeasureSpec)
                val cap = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) maximum
                    else minOf(maximum, supplied)
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(cap, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpFromContext(activity, 14), dpFromContext(activity, 14),
                dpFromContext(activity, 14), dpFromContext(activity, 14))
            background = GradientDrawable().apply {
                cornerRadius = dpFromContext(activity, 34).toFloat()
                setColor(0xFF90EC9C.toInt())
            }
            if (title != null) addView(TextView(activity).apply {
                text = title
                textSize = 22f
                setTextColor(0xFF26221F.toInt())
                setPadding(dpFromContext(activity, 8), dpFromContext(activity, 4), 0, dpFromContext(activity, 10))
            })
            addView(content, LinearLayout.LayoutParams(-1, -2))
        }
        val shown = FriendDirectDialogs.show(activity, dialogContent, widthRatio) ?: return null
        dialogs.add(shown)
        val ownerDecor = activity.window.decorView
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) { FriendDirectDialogs.dismiss(shown) }
        }
        ownerDecor.addOnAttachStateChangeListener(detach)
        shown.setOnDismissListener {
            ownerDecor.removeOnAttachStateChangeListener(detach)
            dialogs.remove(shown)
            if (emojiDialog === shown) releaseEmojiPanel()
            if (activeReplyDialog === shown) {
                activeReplyDialog = null
                FriendDirectDialogs.dismiss(emojiDialog)
            }
            if (activeListDialog === shown) {
                activeListDialog = null
                dialogs.toList().forEach(FriendDirectDialogs::dismiss)
            }
            if (dialogs.isEmpty()) avatars.close()
            if (onDismiss != null) FriendDirectDialogs.guard("释放回复预览") { onDismiss() }
        }
        return shown
    }

    private fun loadAvatarAsync(context: Context, contact: WeChatContact, image: ImageView, fallback: View?) {
        if (!closed) avatars.bind(contact, image, fallback)
    }

    private fun dpFromContext(context: Context, value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()

    private fun statisticsText(header: ViewGroup, state: State, text: String): CharSequence {
        if (!text.startsWith("男 ")) return text
        if (!state.iconsLoaded) {
            state.iconsLoaded = true
            // 8.0.78 profile UI uses ke5.a.i(Context, rawId), without a color filter.
            try {
                val loader = KavaReflector.loadClass("ke5.a", header.context.classLoader)
                val method = KavaReflector.findDeclaredMethod(loader, "i", Context::class.java, Int::class.javaPrimitiveType!!)
                    ?: throw NoSuchMethodException("ke5.a.i(Context,int):Drawable")
                fun load(name: String): Drawable {
                    val id = resourceId(header, name, "raw")
                    check(id != 0) { "Missing native resource $name" }
                    return (KavaReflector.invokeOrThrow(method, null, header.context, id) as? Drawable)
                        ?.mutate() ?: error("Native icon $name unavailable")
                }
                state.maleIcon = load("ic_sex_male")
                state.femaleIcon = load("ic_sex_female")
            } catch (error: Throwable) {
                HLog.e("[Hchat:群员性别好友统计] 微信8.0.78 ke5.a.i 原生性别图标加载失败", error)
            }
        }
        val result = SpannableString(text)
        val size = dp(header, 14)
        fun insert(label: String, drawable: Drawable?) {
            val index = text.indexOf(label)
            if (index < 0 || drawable == null) return
            drawable.setBounds(0, 0, size, size)
            // Replace the existing separator space, retaining readable plain text.
            result.setSpan(ImageSpan(drawable, ImageSpan.ALIGN_CENTER), index + 1, index + 2,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        insert("男 ", state.maleIcon)
        insert("女 ", state.femaleIcon)
        return result
    }

}
