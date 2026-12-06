package t.mma.hooks.items.floatingchat
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.io.File
import java.io.FileOutputStream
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
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.util.WeakHashMap

/** Owns the statistics label and height reservation, never native title/menu presentation. */
internal class GroupMemberStatisticsSurface {
    private class State(val statistics: TextView, val baseHeight: Int, val originalHeight: Int, val titleRoot: View, val titleHeight: Int) {
        var iconsLoaded = false
        var maleIcon: Drawable? = null
        var femaleIcon: Drawable? = null
        var statisticsWidth = -1
        var statisticsHeight = 0
    }
    private val states = WeakHashMap<ViewGroup, State>()
    private val quickReplies = FriendDirectPickerBridge()
    private val avatars = FriendDirectAvatarLoader()
    private val VISIBLE_FRIEND_ROWS = 8
    private val dialogs = mutableSetOf<AlertDialog>()
    private var memberLoader: ((ViewGroup) -> Unit)? = null
    private var activeListDialog: AlertDialog? = null
    private var activeReplyDialog: AlertDialog? = null
    private var closed = false
    fun setMemberLoader(loader: (ViewGroup) -> Unit) { memberLoader = loader }
    fun apply(header: ViewGroup, title: TextView?, text: String?, colorOverride: Int? = null, onClick: (() -> Unit)? = null) {
        if (text == null || title == null) { restore(header); return }
        val state = states.getOrPut(header) {
            val label = TextView(header.context).apply {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                setSingleLine(true); ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER
                setPadding(dp(header, 10), dp(header, 4), dp(header, 10), dp(header, 4))
                background = GradientDrawable().apply { cornerRadius = dp(header, 24).toFloat() }
                visibility = View.INVISIBLE
            }
            var titleRoot: View = title
            while (titleRoot.parent is View && titleRoot.parent !== header) titleRoot = titleRoot.parent as View
            val titleHeight = titleRoot.layoutParams.height
            val titleParams = titleRoot.layoutParams
            titleParams.height = header.height
            titleRoot.layoutParams = titleParams
            val originalHeight = header.layoutParams.height
            val baseHeight = header.height
            FloatingChatCardVisuals.ownPresentation(label)
            header.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            State(label, baseHeight, originalHeight, titleRoot, titleHeight)
        }
        val dark = header.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val prefs = t.mma.preferences.HchatStorage.preferences(header.context, "Hchat_global_config")
        val capsuleColor = colorOverride ?: prefs.getInt(GroupMemberStatisticsRuntime.COLOR_KEY, GroupMemberStatisticsRuntime.DEFAULT_COLOR)
        val friendsOnly = prefs.getBoolean(GroupMemberStatisticsRuntime.FRIENDS_ONLY_KEY, false)
        applyStatistics(header, state, text, if (dark) Color.WHITE else 0xFF191D21.toInt(), title, capsuleColor)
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
        header.removeView(state.statistics)
        val lp = header.layoutParams
        if (lp.height != state.originalHeight) { lp.height = state.originalHeight; header.layoutParams = lp }
    }
    fun label(header: ViewGroup): View? = states[header]?.statistics
    fun clear() {
        closed = true
        states.keys.toList().forEach { header -> FriendDirectDialogs.guard("恢复统计胶囊") { restore(header) } }
        dialogs.toList().forEach(FriendDirectDialogs::dismiss)
        dialogs.clear()
        activeListDialog = null
        activeReplyDialog = null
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
        FriendDirectDialogs.guard("创建好友列表") { showMemberList(activity, members) }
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

    private fun showMemberList(activity: Activity, members: List<WeChatContact>) {
        if (closed || activeListDialog?.isShowing == true || !FriendDirectDialogs.isUsable(activity)) return
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpFromContext(activity, 18), dpFromContext(activity, 14),
                dpFromContext(activity, 18), dpFromContext(activity, 14))
        }
        val title = TextView(activity).apply {
            text = "好友直达"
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
                    FriendDirectDialogs.guard("绑定好友行") { row.bind(getItem(position)) }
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
            clipToOutline = true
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
        private val reply = capsuleButton(context, "快捷回复", filled = true)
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
            addView(reply, LinearLayout.LayoutParams(dpFromContext(context, 106), dpFromContext(context, 54)))
        }
        fun bind(contact: WeChatContact) {
            name.text = contact.displayName()
            fallback.text = contact.displayName().firstOrNull()?.toString() ?: "?"
            avatars.bind(contact, image, fallback)
            val profile = View.OnClickListener {
                if (!closed) FriendDirectDialogs.guard("打开好友资料") { WeChatApis.ui()?.openContactProfile(contact.wxId) }
            }
            avatarStack.setOnClickListener(profile)
            name.setOnClickListener(profile)
            reply.setOnClickListener {
                val activity = resolveActivity(context) ?: return@setOnClickListener
                if (!closed && FriendDirectDialogs.isUsable(activity)) FriendDirectDialogs.guard("快捷回复点击") {
                    showQuickReplyDialog(activity, contact)
                }
            }
        }
    }

    private fun showQuickReplyDialog(activity: Activity, contact: WeChatContact) {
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
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFE8E4DE.toInt()) }
        }
        val nameInGroup = contact.displayName()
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
        dialog.addView(title)
        dialog.addView(target)
        dialog.addView(editor, LinearLayout.LayoutParams(-1, dpFromContext(context, 156)))
        var selectedImagePath: String? = null
        var selectedFavoriteId: Long? = null
        val selectedImageLabel = TextView(context).apply {
            textSize = 13f
            setTextColor(0xFF315B36.toInt())
            visibility = View.GONE
            setPadding(dpFromContext(context, 4), dpFromContext(context, 6), 0, 0)
        }
        dialog.addView(selectedImageLabel, LinearLayout.LayoutParams(-1, -2))
        val mediaButtons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val emojiButton = capsuleButton(context, "表情", false)
        val albumButton = capsuleButton(context, "相册", false)
        mediaButtons.addView(emojiButton, LinearLayout.LayoutParams(0, dpFromContext(context, 54), 1f).apply { rightMargin = dpFromContext(context, 8) })
        mediaButtons.addView(albumButton, LinearLayout.LayoutParams(0, dpFromContext(context, 54), 1f))
        dialog.addView(mediaButtons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpFromContext(context, 10) })
        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val cancel = capsuleButton(context, "取消", false)
        val send = capsuleButton(context, "发送", true)
        actions.addView(cancel, LinearLayout.LayoutParams(0, dpFromContext(context, 54), 1f).apply { rightMargin = dpFromContext(context, 8) })
        actions.addView(send, LinearLayout.LayoutParams(0, dpFromContext(context, 54), 1f))
        dialog.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpFromContext(context, 10) })
        loadAvatarAsync(context, contact, targetAvatar, null)
        var replyDialog: AlertDialog? = null
        emojiButton.setOnClickListener {
            if (!closed) FriendDirectDialogs.guard("收藏表情点击") {
                showFavoriteEmojiPicker(activity) { localId ->
                    if (replyDialog?.isShowing == true) {
                        selectedFavoriteId = localId
                        selectedImagePath = null
                        selectedImageLabel.text = "已选择收藏表情，可点发送"
                        selectedImageLabel.visibility = View.VISIBLE
                    }
                }
            }
        }
        albumButton.setOnClickListener {
            quickReplies.pickImage(activity) { path ->
                if (path != null && !closed && replyDialog?.isShowing == true) {
                    selectedFavoriteId = null
                    selectedImagePath = path
                    selectedImageLabel.text = "已选择图片，可点发送"
                    selectedImageLabel.visibility = View.VISIBLE
                }
            }
        }
        cancel.setOnClickListener {
            FriendDirectDialogs.dismiss(replyDialog)
            replyDialog = null
            // The first-level dialog remains attached below this reply window.
        }
        send.setOnClickListener {
            val text = editor.text?.toString().orEmpty().trim()
            val imagePath = selectedImagePath
            val favoriteId = selectedFavoriteId
            if (text.isBlank() && imagePath.isNullOrBlank() && favoriteId == null) {
                Toast.makeText(context, "请输入回复内容", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Thread({
                val success = runCatching {
                    when {
                        favoriteId != null -> WeChatApis.media()?.sendFavorite(contact.wxId, favoriteId) == true
                        !imagePath.isNullOrBlank() -> WeChatApis.media()?.sendImage(contact.wxId, imagePath) == true
                        else -> WeChatApis.messages()?.sendText(contact.wxId, text) == true
                    }
                }.getOrDefault(false)
                activity.runOnUiThread {
                    if (!closed && FriendDirectDialogs.isUsable(activity)) FriendDirectDialogs.guard("发送结果回调") {
                        if (success) {
                            Toast.makeText(context, "已发送", Toast.LENGTH_SHORT).show()
                            FriendDirectDialogs.dismiss(replyDialog)
                        } else Toast.makeText(context, "发送失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }, "Hchat-FriendQuickReply").start()
        }
        replyDialog = showBlurredOverlay(activity, dialog, widthRatio = 0.92f, maxHeightRatio = 0.82f)
        activeReplyDialog = replyDialog
        if (replyDialog != null) FriendDirectDialogs.guard("输入框焦点") {
            editor.requestFocus()
            replyDialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private fun showFavoriteEmojiPicker(activity: Activity, onSelected: (Long) -> Unit) {
        val items = runCatching { WeChatApis.media()?.favorites()?.listRecent(60).orEmpty().filter { it.type == 2 } }.getOrDefault(emptyList())
        if (items.isEmpty()) {
            Toast.makeText(activity, "微信收藏中暂时没有可用图片表情", Toast.LENGTH_SHORT).show()
            return
        }
        var pickerDialog: AlertDialog? = null
        val list = ScrollView(activity)
        val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dpFromContext(activity, 16), dpFromContext(activity, 10), dpFromContext(activity, 16), dpFromContext(activity, 10)) }
        list.addView(rows)
        items.forEach { item ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dpFromContext(activity, 10), dpFromContext(activity, 6), dpFromContext(activity, 10), dpFromContext(activity, 6))
                background = capsuleBackground(activity, 0xCCF8FFF8.toInt(), 0xFF65836A.toInt())
            }
            val preview = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply { cornerRadius = dpFromContext(activity, 12).toFloat(); setColor(0xFFE8E4DE.toInt()) }
            }
            val label = TextView(activity).apply {
                text = item.displayTitle().ifBlank { "收藏表情" }
                textSize = 15f
                setTextColor(0xFF26221F.toInt())
                setPadding(dpFromContext(activity, 10), 0, dpFromContext(activity, 10), 0)
            }
            row.addView(preview, LinearLayout.LayoutParams(dpFromContext(activity, 48), dpFromContext(activity, 48)))
            row.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            val choose = View.OnClickListener {
                pickerDialog?.dismiss()
                onSelected(item.localId)
            }
            row.setOnClickListener(choose)
            val previewPath = runCatching { WeChatApis.media()?.favorites()?.previewPath(item.localId) }.getOrNull()
            if (!previewPath.isNullOrBlank()) {
                Thread({
                    val bitmap = runCatching { BitmapFactory.decodeFile(previewPath) }.getOrNull()
                    if (bitmap != null) preview.post { preview.setImageBitmap(bitmap) }
                }, "Hchat-FavoriteEmojiPreview").start()
            }
            rows.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dpFromContext(activity, 6) })
        }
        pickerDialog = showBlurredOverlay(activity, list, widthRatio = 0.82f, maxHeightRatio = 0.60f, title = "微信收藏表情")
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
                                   maxHeightRatio: Float, title: String? = null): AlertDialog? {
        if (closed || !FriendDirectDialogs.isUsable(activity)) return null
        val dialogContent = LinearLayout(activity).apply {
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
            if (activeReplyDialog === shown) activeReplyDialog = null
            if (activeListDialog === shown) {
                activeListDialog = null
                dialogs.toList().forEach(FriendDirectDialogs::dismiss)
            }
            if (dialogs.isEmpty()) avatars.close()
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
