package t.mma.hooks.items.quoteai

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import t.mma.utils.HLog

/** Native, bounded task surface. All entry points are called on the main thread by the runtime. */
internal class QuoteAiTaskPanel private constructor(
    private val activity: Activity,
    initial: QuoteAiTaskSnapshot,
    private val actions: Actions
) {
    interface Actions {
        fun cancel()
        fun send(text: String, imageIndex: Int)
        fun generate(prompt: String)
    }

    private val dark = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val panelTextColor = if (dark) 0xfff3f5fa.toInt() else 0xff202636.toInt()
    private val secondary = if (dark) 0xffb6becf.toInt() else 0xff58647b.toInt()
    private val fieldColor = if (dark) 0x3c080b13 else 0x96ffffff.toInt()
    private val neutralColor = if (dark) 0x2effffff else 0x24506487
    private val state = QuoteAiPanelState(initial)
    private val dialog = Dialog(activity, android.R.style.Theme_Material_Light_Dialog_NoActionBar)
    private val content = PreviewContent(activity)
    private val scroll = BoundedScroll(activity)
    private val title = label("引用问 AI", 21f, true)
    private val description = label("", 15f)
    private val progressRow = LinearLayout(activity)
    private val progress = label("准备中", 14f)
    private val busyIndicator = ProgressBar(activity, null, android.R.attr.progressBarStyleSmall).apply {
        isIndeterminate = true
        setPadding(dp(3), dp(3), dp(3), dp(3))
        indeterminateTintList = ColorStateList.valueOf(if (dark) 0xffb2c8ed.toInt() else 0xff5378ad.toInt())
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val errorText = label("", 14f)
    private val resultEditor = editor("AI 结果，可编辑后发送", 4)
    private val promptBox = LinearLayout(activity)
    private val promptInput = editor("描述想生成的新图", 2)
    private val generateToggle = pill("描述生新图", 0xc7bc3949.toInt()).apply { setTextColor(Color.WHITE) }
    private val generateButton = pill("生图", 0xc7bc3949.toInt()).apply { setTextColor(Color.WHITE) }
    private val imageSection = LinearLayout(activity)
    private val compare = QuoteAiCompareView(activity)
    private val imageHint = label("左拖看原图 · 右拖看新图", 12f)
    private val imagePager = LinearLayout(activity)
    private val previous = pill("上一张", neutralColor)
    private val next = pill("下一张", neutralColor)
    private val imageCount = label("", 13f)
    private val saveButton = pill("保存到相册", 0x754d8fdb)
    private val album = QuoteAiAlbum(activity.applicationContext) {
        if (!disposed) { updateSaveButton(); updateBounds() }
    }
    private val bottom = LinearLayout(activity)
    private val cancelButton = pill("取消", neutralColor)
    private val sendButton = pill("发送", 0x754d8fdb)
    private var writingEditor = false
    private var registeredLifecycle = false
    private var ownerStarted = true
    private var disposed = false
    private var lastWidth = 0
    private var lastMaxHeight = 0
    private val frame = Rect()
    private val bitmaps = QuoteAiPanelBitmaps { original, bitmap ->
        if (disposed) bitmap?.let { if (!it.isRecycled) it.recycle() }
        else {
            if (original) compare.setOriginal(bitmap) else compare.setResult(bitmap)
            updateSendButton()
            updateSaveButton()
            updateBounds()
        }
    }
    private val geometryListener = ViewTreeObserver.OnGlobalLayoutListener { updateBounds() }
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityDestroyed(destroyed: Activity) { if (destroyed === activity) close() }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(started: Activity) { if (started === activity) setOwnerStarted(true) }
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(stopped: Activity) { if (stopped === activity) setOwnerStarted(false) }
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setOwnerActivity(activity)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnDismissListener { dispose() }
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dp(22), dp(22), dp(22), dp(18))
        content.background = rounded(if (dark) 0xe8202430.toInt() else 0xe8f4f6fa.toInt(), 28,
            if (dark) 0x38ffffff else 0x33ffffff)
        content.isFocusableInTouchMode = true
        content.addView(title, row(top = 0))
        description.setTextColor(if (dark) 0xffd6d9e3.toInt() else panelTextColor)
        description.setLineSpacing(dp(3).toFloat(), 1f)
        content.addView(description, row(top = 9))
        progress.setTextColor(if (dark) 0xffb2c8ed.toInt() else 0xff426899.toInt())
        progress.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        progress.setHorizontallyScrolling(false)
        progressRow.orientation = LinearLayout.HORIZONTAL
        progressRow.gravity = Gravity.CENTER_VERTICAL
        // A 28dp slot with 3dp padding leaves a 22dp animated circular drawable.
        progressRow.addView(busyIndicator, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(8) })
        progressRow.addView(progress, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(progressRow, row(top = 12))
        errorText.setTextColor(if (dark) 0xffffb0b4.toInt() else 0xffad243c.toInt())
        errorText.setTextIsSelectable(true)
        content.addView(errorText, row(top = 9))

        content.addView(generateToggle, row(top = 16))
        promptBox.orientation = LinearLayout.VERTICAL
        promptBox.addView(promptInput, row(top = 0))
        promptBox.addView(generateButton, row(top = 10))
        content.addView(promptBox, row(top = 10))
        generateToggle.setOnClickListener {
            if (state.expandPrompt()) {
                promptInput.setText("")
                bindCurrent()
                promptInput.requestFocus()
                promptInput.post {
                    if (!disposed) (activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as? InputMethodManager)
                        ?.showSoftInput(promptInput, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        }
        generateButton.setOnClickListener {
            val prompt = promptInput.text.toString().trim()
            if (state.beginGeneration(prompt)) {
                hideKeyboard()
                bindCurrent()
                try { actions.generate(prompt) } catch (error: Exception) {
                    state.generationRejected()
                    report("启动生图", error)
                    bindCurrent()
                    errorText.text = "生图任务未启动，请重试"
                    errorText.visibility = View.VISIBLE
                }
            }
        }
        promptInput.addTextChangedListener(watcher { updateGenerateButton() })

        imageSection.orientation = LinearLayout.VERTICAL
        imageSection.addView(compare, LinearLayout.LayoutParams(-1, -2))
        imageHint.setTextColor(secondary)
        imageHint.gravity = Gravity.CENTER
        imageSection.addView(imageHint, row(top = 8))
        imagePager.gravity = Gravity.CENTER_VERTICAL
        imageCount.gravity = Gravity.CENTER
        imagePager.addView(previous, LinearLayout.LayoutParams(0, -2, 1f))
        imagePager.addView(imageCount, LinearLayout.LayoutParams(0, -2, 1f))
        imagePager.addView(next, LinearLayout.LayoutParams(0, -2, 1f))
        imageSection.addView(imagePager, row(top = 10))
        content.addView(imageSection, row(top = 16))
        previous.setOnClickListener { if (state.select(state.selectedIndex - 1)) bindCurrent() }
        next.setOnClickListener { if (state.select(state.selectedIndex + 1)) bindCurrent() }

        resultEditor.addTextChangedListener(watcher {
            if (!writingEditor) state.edit(resultEditor.text.toString())
            updateSendButton()
        })
        content.addView(resultEditor, row(top = 16))
        content.addView(saveButton, row(top = 18))
        saveButton.setOnClickListener {
            val selected = state.selectedImage
            if (selected != null && state.canSave(selectedImageFileExists())) {
                album.save(selected)
                updateSaveButton()
            }
        }
        bottom.gravity = Gravity.CENTER_VERTICAL
        bottom.addView(cancelButton, LinearLayout.LayoutParams(0, -2, 1f))
        bottom.addView(sendButton, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
        content.addView(bottom, row(top = 18))
        cancelButton.setOnClickListener { close() }
        sendButton.setOnClickListener {
            if (state.beginSend(selectedImageExists())) {
                hideKeyboard()
                bindCurrent()
                try { actions.send(state.draft, state.selectedIndex) } catch (error: Exception) {
                    state.sendRejected()
                    report("发送结果", error)
                    bindCurrent()
                    errorText.text = "发送未启动，请重试"
                    errorText.visibility = View.VISIBLE
                }
            }
        }
        scroll.addView(content, ViewGroup.LayoutParams(-1, -2))
        dialog.setContentView(scroll)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.35f)
            setWindowAnimations(0)
        }
        bindCurrent()
    }

    fun render(snapshot: QuoteAiTaskSnapshot) {
        if (disposed || !state.accept(snapshot)) return
        if (snapshot.phase == QuoteAiTaskPhase.SENT || snapshot.phase == QuoteAiTaskPhase.CANCELLED) {
            close()
            return
        }
        bindCurrent()
    }

    fun close() {
        if (disposed) return
        try { dialog.dismiss() } catch (error: Exception) { report("关闭任务面板", error) }
        finally { dispose() }
    }

    private fun open(): Boolean {
        if (!isUsable(activity)) { dispose(); return false }
        return try {
            // No OEM blur before show: some PhoneWindow implementations require an installed decor.
            dialog.show()
            dialog.window?.apply {
                decorView.setPadding(0, 0, 0, 0)
                decorView.setOnApplyWindowInsetsListener { _, insets -> updateBounds(); insets }
                setGravity(Gravity.CENTER)
            }
            activity.application.registerActivityLifecycleCallbacks(lifecycle)
            registeredLifecycle = true
            scroll.viewTreeObserver.addOnGlobalLayoutListener(geometryListener)
            updateBounds()
            true
        } catch (error: Exception) {
            report("显示任务面板", error)
            close()
            false
        }
    }

    private fun bindCurrent() {
        if (disposed) return
        val task = state.snapshot
        title.text = if (task.imageTask) "引用问 AI · 图片" else "引用问 AI"
        description.text = task.description
        description.visibility = if (task.description.isBlank()) View.GONE else View.VISIBLE
        bindProgress()
        errorText.text = task.error
        errorText.visibility = if (task.error.isBlank()) View.GONE else View.VISIBLE
        val isSending = state.sendRequested || task.phase == QuoteAiTaskPhase.SENDING
        generateToggle.visibility = if (state.canDescribeNewImage) View.VISIBLE else View.GONE
        generateToggle.isEnabled = !isSending && task.phase != QuoteAiTaskPhase.SENT
        generateToggle.alpha = if (generateToggle.isEnabled) 1f else .45f
        promptBox.visibility = if (task.imageTask && state.promptExpanded) View.VISIBLE else View.GONE
        promptInput.isEnabled = !state.generationRequested && !isSending
        updateGenerateButton()
        imageSection.visibility = if (task.imageTask) View.VISIBLE else View.GONE
        if (task.imageTask) {
            compare.setTaskState(state.busy, task.phase == QuoteAiTaskPhase.READY && !state.previewCleared,
                if (state.previewCleared || task.generationMode) "新图将在这里显示" else "正在准备原图")
            bitmaps.load(task.revision, state.originalImage, state.selectedImage)
            imagePager.visibility = if (state.resultImages.size > 1) View.VISIBLE else View.GONE
            imageCount.text = "${state.selectedIndex + 1} / ${state.resultImages.size}"
            imageCount.contentDescription = "当前第${state.selectedIndex + 1}张，共${state.resultImages.size}张"
            previous.isEnabled = state.selectedIndex > 0 && !isSending
            next.isEnabled = state.selectedIndex < state.resultImages.lastIndex && !isSending
            previous.alpha = if (previous.isEnabled) 1f else .35f
            next.alpha = if (next.isEnabled) 1f else .35f
            imageHint.text = sourceImageHint(task, state.selectedImage != null, state.promptExpanded, state.busy)
        }
        resultEditor.visibility = if (!task.imageTask && (task.resultText.isNotEmpty() || task.phase == QuoteAiTaskPhase.READY)) View.VISIBLE else View.GONE
        if (resultEditor.text.toString() != state.draft) {
            writingEditor = true
            resultEditor.setText(state.draft)
            resultEditor.setSelection(resultEditor.text.length)
            writingEditor = false
        }
        resultEditor.isEnabled = task.phase == QuoteAiTaskPhase.READY && !isSending
        cancelButton.text = if (isSending) "取消剩余" else "取消"
        updateSendButton()
        updateSaveButton()
        updateBounds()
    }

    private fun bindProgress() {
        val task = state.snapshot
        progress.text = when {
            state.generationRequested -> "准备生成新图"
            state.previewCleared && state.promptExpanded && task.phase == QuoteAiTaskPhase.READY -> "填写描述后点击生图"
            else -> task.progressText.ifBlank { phaseText(task.phase) }
        }
        updateBusyIndicator()
    }

    /** Native ProgressBar owns animation on attach/detach and window visibility changes.
     * GONE also stops its indeterminate drawable; keeping it visible on return lets the
     * framework resume it. No independent animator or delayed callbacks outlive the View.
     */
    private fun updateBusyIndicator() {
        busyIndicator.visibility = when {
            disposed -> View.GONE
            // Keep the busy slot measured while backgrounded; native visibility stops drawing.
            state.busy || state.sendRequested -> if (ownerStarted) View.VISIBLE else View.INVISIBLE
            else -> View.GONE
        }
    }

    private fun setOwnerStarted(started: Boolean) {
        ownerStarted = started
        updateBusyIndicator()
    }

    private fun updateSendButton() {
        if (disposed) return
        val task = state.snapshot
        val enabled = state.canSend(selectedImageExists())
        sendButton.visibility = if (task.imageTask) {
            if (enabled) View.VISIBLE else View.GONE
        } else if (task.phase == QuoteAiTaskPhase.READY || task.phase == QuoteAiTaskPhase.SENDING || state.sendRequested) View.VISIBLE else View.GONE
        sendButton.isEnabled = enabled
        sendButton.alpha = if (enabled) 1f else .4f
        sendButton.text = if (state.sendRequested || task.phase == QuoteAiTaskPhase.SENDING) "发送中" else "发送"
        sendButton.contentDescription = if (task.imageTask) "发送当前第${state.selectedIndex + 1}张新图" else "发送编辑后的结果"
    }

    private fun updateSaveButton() {
        if (disposed) return
        val available = state.canSave(selectedImageFileExists())
        val saved = album.isSaved(state.selectedImage)
        saveButton.visibility = if (available) View.VISIBLE else View.GONE
        saveButton.isEnabled = available && !album.saving && !saved
        saveButton.alpha = if (saveButton.isEnabled) 1f else .4f
        saveButton.text = when { album.saving -> "保存中"; saved -> "已保存到相册"; else -> "保存到相册" }
        saveButton.contentDescription = "保存当前第${state.selectedIndex + 1}张完整新图到相册"
    }

    private fun updateGenerateButton() {
        if (disposed) return
        generateButton.isEnabled = state.canGenerate(promptInput.text.toString())
        generateButton.alpha = if (generateButton.isEnabled) 1f else .4f
    }

    private fun selectedImageFileExists(): Boolean = state.selectedImage?.let { it.isFile && it.length() > 0L } == true
    private fun selectedImageExists(): Boolean = compare.hasResult && selectedImageFileExists()

    private fun dispose() {
        if (disposed) return
        disposed = true
        updateBusyIndicator()
        val cancel = state.dismissShouldCancel()
        if (scroll.viewTreeObserver.isAlive) scroll.viewTreeObserver.removeOnGlobalLayoutListener(geometryListener)
        dialog.window?.decorView?.setOnApplyWindowInsetsListener(null)
        if (registeredLifecycle) {
            activity.application.unregisterActivityLifecycleCallbacks(lifecycle)
            registeredLifecycle = false
        }
        hideKeyboard()
        album.close()
        bitmaps.close()
        compare.release()
        if (cancel) try { actions.cancel() } catch (error: Exception) { report("取消任务", error) }
    }

    private fun hideKeyboard() {
        runCatching { (activity.getSystemService(Activity.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(content.windowToken, 0) }
        content.requestFocus()
    }

    private fun visibleSize(): QuoteAiCompareGeometry.Size {
        val window = dialog.window
        val decor = window?.decorView
        val metrics = activity.resources.displayMetrics
        val windowMetrics = if (Build.VERSION.SDK_INT >= 30) window?.windowManager?.currentWindowMetrics else null
        val bounds = windowMetrics?.bounds
        val insets = if (Build.VERSION.SDK_INT >= 30) {
            val bars = windowMetrics?.windowInsets?.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = (decor?.rootWindowInsets ?: windowMetrics?.windowInsets)?.getInsets(WindowInsets.Type.ime())
            if (bars != null) QuoteAiPanelGeometry.Insets(maxOf(bars.left, ime?.left ?: 0),
                maxOf(bars.top, ime?.top ?: 0), maxOf(bars.right, ime?.right ?: 0), maxOf(bars.bottom, ime?.bottom ?: 0)) else null
        } else null
        // The display frame is a fallback for API 27-29/OEMs without current WindowMetrics.
        // Query our own window first: the activity may retain its pre-keyboard frame.
        frame.setEmpty()
        decor?.getWindowVisibleDisplayFrame(frame)
        if (frame.width() <= 0 || frame.height() <= 0) activity.window.decorView.getWindowVisibleDisplayFrame(frame)
        val visibleFrame = if (frame.width() > 0 && frame.height() > 0)
            QuoteAiCompareGeometry.Size(frame.width(), frame.height()) else null
        return QuoteAiPanelGeometry.availableSize(bounds?.width() ?: metrics.widthPixels,
            bounds?.height() ?: metrics.heightPixels, insets, visibleFrame)
    }

    private fun updateBounds() {
        if (disposed || !dialog.isShowing) return
        val visible = visibleSize()
        val availableHeight = QuoteAiCompareGeometry.windowLimit(visible.height)
        if (lastMaxHeight != availableHeight) {
            lastMaxHeight = availableHeight
            scroll.maxHeight = availableHeight
            scroll.requestLayout()
        }
        // Width depends only on the usable window, never on a speculative child measurement.
        val width = QuoteAiPanelGeometry.panelWidth(visible.width, dp(520))
        if (lastWidth != width) {
            lastWidth = width
            dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    /** Both passes use the real width; only the preview's height changes between them. */
    private inner class PreviewContent(activity: Activity) : LinearLayout(activity) {
        var heightBudget = QuoteAiCompareGeometry.windowLimit(activity.resources.displayMetrics.heightPixels)
            set(value) {
                val next = value.coerceAtLeast(1)
                if (field != next) { field = next; forceLayout() }
            }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (imageSection.visibility == View.VISIBLE) {
                compare.setPreviewHeightLimit(1, relayout = false)
                imageSection.forceLayout()
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                val chrome = (measuredHeight - compare.measuredHeight).coerceAtLeast(0)
                compare.setPreviewHeightLimit(QuoteAiPanelGeometry.previewHeight(heightBudget, chrome, dp(48)), relayout = false)
                imageSection.forceLayout()
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private inner class BoundedScroll(activity: Activity) : ScrollView(activity) {
        var maxHeight = QuoteAiCompareGeometry.windowLimit(activity.resources.displayMetrics.heightPixels)
        init { isFillViewport = false; isVerticalScrollBarEnabled = false; clipToPadding = false }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val specHeight = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) maxHeight
                else minOf(maxHeight, View.MeasureSpec.getSize(heightMeasureSpec))
            content.heightBudget = specHeight.coerceAtLeast(1)
            super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(specHeight.coerceAtLeast(1), View.MeasureSpec.AT_MOST))
        }
    }

    private fun label(text: String, size: Float, bold: Boolean = false) = TextView(activity).apply {
        this.text = text
        textSize = size
        setTextColor(panelTextColor)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun editor(hint: String, lines: Int) = EditText(activity).apply {
        this.hint = hint
        textSize = 15f
        setTextColor(panelTextColor)
        setHintTextColor(secondary)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = rounded(fieldColor, 18, if (dark) 0x29ffffff else 0x24435c83)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        gravity = Gravity.TOP or Gravity.START
        minLines = lines
        maxLines = 8
        isVerticalScrollBarEnabled = true
        setHorizontallyScrolling(false)
        contentDescription = hint
        setOnTouchListener { view, event ->
            if (view.hasFocus()) {
                val intercept = event.actionMasked != android.view.MotionEvent.ACTION_UP && event.actionMasked != android.view.MotionEvent.ACTION_CANCEL
                view.parent?.requestDisallowInterceptTouchEvent(intercept && view.canScrollVertically(if (event.y < view.height / 2f) -1 else 1))
            }
            false
        }
    }

    private fun pill(text: String, color: Int) = label(text, 15f, true).apply {
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        setHorizontallyScrolling(false)
        minHeight = dp(48)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = rounded(color, 80, 0x27ffffff)
        isClickable = true
        isFocusable = true
        contentDescription = text
    }

    private fun row(top: Int = 10) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun rounded(color: Int, radius: Int, stroke: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), stroke)
    }
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density + .5f).toInt()
    private fun watcher(changed: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) { changed() }
        override fun afterTextChanged(text: Editable?) = Unit
    }

    companion object {
        /** Source quality remains visible independently of transient model progress. */
        internal fun sourceImageHint(task: QuoteAiTaskSnapshot, hasResult: Boolean, promptExpanded: Boolean, busy: Boolean): String {
            val hint = when {
                task.originalImage != null && hasResult -> "左拖看引用图 · 右拖看新图"
                hasResult -> "新图预览"
                promptExpanded && !busy -> "引用图片 · 填写描述后点击生图"
                task.originalImage != null -> "引用图片预览 · 等待新图"
                else -> "等待新图"
            }
            return if (task.originalImage != null && task.sourceInfo.isNotBlank()) "$hint\n${task.sourceInfo}" else hint
        }

        fun show(activity: Activity, initial: QuoteAiTaskSnapshot, actions: Actions): QuoteAiTaskPanel? {
            if (!isUsable(activity)) return null
            var panel: QuoteAiTaskPanel? = null
            return try {
                panel = QuoteAiTaskPanel(activity, initial, actions)
                panel.takeIf { it.open() }
            } catch (error: Exception) {
                report("创建任务面板", error)
                panel?.close()
                null
            }
        }

        private fun isUsable(activity: Activity): Boolean = try {
            !activity.isFinishing && !activity.isDestroyed &&
                activity.window?.decorView?.let { it.isAttachedToWindow && it.windowToken != null } == true
        } catch (error: Exception) { report("检查任务窗口", error); false }

        private fun report(stage: String, error: Throwable) { runCatching { HLog.e("[Hchat:QuoteAi] $stage", error) } }
        private fun phaseText(phase: QuoteAiTaskPhase) = when (phase) {
            QuoteAiTaskPhase.PREPARING -> "准备中"
            QuoteAiTaskPhase.CONNECTING -> "正在连接 AI"
            QuoteAiTaskPhase.WORKING -> "处理中"
            QuoteAiTaskPhase.DOWNLOADING -> "正在下载结果"
            QuoteAiTaskPhase.READY -> "已完成，可编辑或发送"
            QuoteAiTaskPhase.SENDING -> "正在发送"
            QuoteAiTaskPhase.FAILED -> "任务失败"
            QuoteAiTaskPhase.CANCELLED -> "已取消"
            QuoteAiTaskPhase.SENT -> "已发送"
        }
    }
}
