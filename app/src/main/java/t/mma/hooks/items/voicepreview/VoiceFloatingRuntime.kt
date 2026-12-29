package t.mma.hooks.items.voicepreview

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.model.DatabaseChange
import t.mma.preferences.HchatStorage
import t.mma.ui.miuix.VoiceFloatingSettingsDialog
import t.mma.ui.miuix.VoiceForwardMiuixDialog
import t.mma.ui.miuix.VoicePanelAudio
import t.mma.ui.miuix.VoicePreviewPanelDialog
import t.mma.utils.HLog
import java.lang.ref.WeakReference

/** Activity-decor mounting follows the existing in-app floating shortcut mechanism: no overlay permission. */
internal class VoiceFloatingRuntime(
    context: Context,
    private val onTakeoverChanged: (Boolean) -> Unit,
    private val onAccountRetired: () -> Unit = {}
) : AutoCloseable {
    private val application = context.applicationContext as? Application
    private val activityIdentity = VoicePanelActivityIdentity(context, supports(context))
    private val prefs = HchatStorage.preferences(context, VoicePreviewSettings.PREFS_NAME)
    private val main = Handler(Looper.getMainLooper())
    private var owner = WeakReference<Activity>(null)
    private var resumed = WeakReference<Activity>(null)
    private var session: VoiceFloatingPlaybackSession? = null
    private var observation: AutoCloseable? = null
    private var panel: VoiceForwardMiuixDialog.DialogHandle? = null
    private var settings: VoiceForwardMiuixDialog.DialogHandle? = null
    private var view: VoiceFloatingPlayerView? = null
    private var artworkLoad: AutoCloseable? = null
    private var pickingArtwork = false
    private var decor: ViewGroup? = null
    private var layout: View.OnLayoutChangeListener? = null
    private var forward: ((Activity, VoicePanelAudio) -> Unit)? = null
    @Volatile private var closed = false
    private var updating = false
    private var started = false
    private var sessionAccount = ""
    private var accountIdentity = ""
    private var retiredAccountApi: Any? = null
    @Volatile private var accountEpoch = 0L
    private var accountUnsubscribe: (() -> Unit)? = null
    private var presentation = 0L
    private var pendingPanel = false
    private var pendingSettings = false
    private var xFraction = prefs.getFloat(VoicePreviewSettings.KEY_FLOATING_POSITION_X, 1f)
    private var yFraction = prefs.getFloat(VoicePreviewSettings.KEY_FLOATING_POSITION_Y, .5f)
    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) {
            if (!eligible(activity) || closed) return
            resumed = WeakReference(activity)
            session?.ownerResumed()
            if (floatingEnabled() && !hasPresentation()) { owner = WeakReference(activity); attach(activity) }
        }
        override fun onActivityPaused(activity: Activity) {
            val wasResumed = resumed.get() === activity
            if (wasResumed) resumed.clear()
            if (owner.get() === activity || decor?.context === activity) {
                // The system image picker temporarily covers the same settings owner.
                // Keep that layer so its request/result survives even with floating playback OFF.
                if (settings != null && pickingArtwork) {
                    session?.ownerPaused(floatingEnabled())
                    return
                }
                presentation++ // A queued panel/settings frame belongs to the old resumed Activity only.
                pendingPanel = false; pendingSettings = false
                val keep = floatingEnabled()
                session?.ownerPaused(keep)
                if (keep) dismissViews()
                else if (settings != null) retire()
                else if (panel == null && settings == null) retire() else detach()
            }
        }
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            if (owner.get() === activity) {
                if (floatingEnabled()) dismissViews() else retire()
                owner.clear()
            }
            if (decor?.context === activity) detach()
        }
    }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == VoicePreviewSettings.KEY_FLOATING_ENABLE || key == VoicePreviewSettings.KEY_FLOATING_STYLE ||
            key == VoicePreviewSettings.KEY_FLOATING_ARTWORK ||
            key == VoicePreviewSettings.KEY_FLOATING_POSITION_X || key == VoicePreviewSettings.KEY_FLOATING_POSITION_Y || key == null) {
            onMain {
                if (!closed && !updating) {
                    xFraction = prefs.getFloat(VoicePreviewSettings.KEY_FLOATING_POSITION_X, 1f)
                    yFraction = prefs.getFloat(VoicePreviewSettings.KEY_FLOATING_POSITION_Y, .5f)
                    if (!floatingEnabled()) {
                        detach()
                        // No visible panel owns a collapsed player after switching the feature off.
                        if (!hasPresentation()) retire()
                    } else if (!hasPresentation()) currentActivity()?.let(::attach)
                    view?.style = style()
                    if (key == VoicePreviewSettings.KEY_FLOATING_ARTWORK || key == VoicePreviewSettings.KEY_FLOATING_STYLE || key == null)
                        view?.let(::loadArtwork)
                    applyPosition()
                }
            }
        }
    }

    fun show(activity: Activity, messageId: Long, declared: Int, sender: String, sentAt: Long,
             prepare: () -> VoicePanelAudio?, release: () -> Unit,
             onForward: (Activity, VoicePanelAudio, () -> Boolean) -> Unit): Boolean {
        if (closed || !eligible(activity)) {
            runCatching(release)
            return false
        }
        return try {
            showOwned(activity, messageId, declared, sender, sentAt, prepare, release, onForward)
        } catch (error: Throwable) {
            HLog.e("[Hchat:VoiceFloating] 打开语音播放器失败", error)
            retire()
            runCatching(release)
            false
        }
    }

    private fun showOwned(activity: Activity, messageId: Long, declared: Int, sender: String, sentAt: Long,
                          prepare: () -> VoicePanelAudio?, release: () -> Unit,
                          onForward: (Activity, VoicePanelAudio, () -> Boolean) -> Unit): Boolean {
        ensureStarted()
        resumed = WeakReference(activity)
        val accountApi = WeChatApis.account()
        var account = accountApi?.selfWxId().orEmpty()
        // selfWxId is cached. A real userinfo account transition retires this API instance;
        // do not let its stale cached A identity admit another session after switching to B.
        if (retiredAccountApi != null && retiredAccountApi === accountApi) {
            // The shared API normally lives for the whole process, not one login.
            // Reconfirm the observed identity from userinfo once per new click;
            // never re-admit its old cached identity or permanently poison the API.
            val refreshed = accountApi?.refreshSelfWxId().orEmpty()
            if (refreshed.isBlank() || refreshed != accountIdentity) { retire(); release(); return false }
            account = refreshed
            retiredAccountApi = null
        }
        if (retiredAccountApi !== accountApi) retiredAccountApi = null
        if (accountIdentity != account) { accountEpoch++; accountIdentity = account; onAccountRetired() }
        if (account.isBlank()) { retire(); release(); return false }
        val retryPreparation = session?.snapshot?.let { !it.loading && it.preparedAudio == null } == true
        if (session?.messageId != messageId || session?.snapshot?.closed != false || sessionAccount != account || retryPreparation) {
            retire()
            val playback = VoiceFloatingPlaybackSession(messageId, declared, sender, sentAt, prepare, release,
                // selfWxId is cached in the shared API: this guard does not query per tick.
                accountIsCurrent = { WeChatApis.account() === accountApi && accountApi?.selfWxId() == account })
            session = playback
            sessionAccount = account
            val epoch = accountEpoch
            val accountIsCurrent = { accountEpoch == epoch && WeChatApis.account() === accountApi && accountApi?.selfWxId().orEmpty() == account }
            forward = { owner, audio ->
                if (!closed && accountIsCurrent()) onForward(owner, audio, accountIsCurrent)
            }
            observation = playback.observe { state ->
                view?.state = state
                if (state.closed && session === playback) retire()
            }
            playback.start()
        } else {
            // The discarded new preparation has never started and owns no decoder/file lease.
            release()
        }
        return openPanel(activity)
    }

    private fun ensureStarted() {
        if (!started) {
            started = true
            application?.registerActivityLifecycleCallbacks(callbacks)
            prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        }
        if (accountUnsubscribe != null) return
        // The shared listener already observes successful mutations; do not add another database Hook.
        // If that API was not ready on the first click, retry on a later user click.
        val subscription = WeChatApis.databaseChanges()?.subscribe(::accountChanged)
        accountUnsubscribe = subscription?.let { { it.unsubscribe() } }
    }

    private fun accountChanged(change: DatabaseChange?) {
        if (change?.table?.equals("userinfo", ignoreCase = true) != true || change.result < 0) return
        if (!change.isInsert() && change.result == 0L) return
        val values = change.values
        val id = values?.getAsString("id")?.toIntOrNull()
        val where = change.whereClause.orEmpty().replace(Regex("[\\s`\\\"\\[\\]()]"), "").lowercase()
        val wxid = WeChatAccountApi.FIELD_WXID
        val targetsSelf = id == wxid || where == "id=$wxid" ||
            (where == "id=?" && change.whereArgs?.singleOrNull()?.toIntOrNull() == wxid)
        val clearsAll = change.isDelete() && change.whereClause.isNullOrBlank()
        if (!targetsSelf && !clearsAll) return
        if (!change.isDelete() && values?.containsKey("value") != true) return
        val next = values?.getAsString("value").orEmpty()
        onMain {
            // Empty after a retirement is a real logout, not an uninitialized identity.
            // Falling back to the old cache here would swallow a same-account relogin.
            val previous = if (accountIdentity.isBlank() && retiredAccountApi == null)
                WeChatApis.account()?.selfWxId().orEmpty() else accountIdentity
            if (!closed && (change.isDelete() || next != previous)) {
                accountEpoch++
                accountIdentity = if (change.isDelete()) "" else next
                retiredAccountApi = WeChatApis.account()
                retire()
                onAccountRetired()
            }
        }
    }

    private fun openPanel(activity: Activity): Boolean {
        val playback = session ?: return false
        if (!eligible(activity) || playback.snapshot.closed) return false
        dismissViews()
        owner = WeakReference(activity)
        playback.ownerResumed()
        val token = presentation
        pendingPanel = true
        activity.window.decorView.postOnAnimation {
            if (!presentable(activity, playback, token)) return@postOnAnimation
            pendingPanel = false
            try {
                val forwardCallback = forward
                var handle: VoiceForwardMiuixDialog.DialogHandle? = null
                handle = VoicePreviewPanelDialog.show(activity, playback.declaredDurationMillis, playback.sender,
                    playback.sentAtMillis, false, onTakeoverChanged, { playback.snapshot.preparedAudio }, {
                        if (panel === handle) {
                            panel = null
                            if (floatingEnabled()) currentActivity()?.let(::attach) else retire()
                        }
                    }, onForward = { audio -> forwardCallback?.invoke(activity, audio) },
                    floatingSession = playback,
                    onFloatingSettings = { showSettings(activity) })
                panel = handle.takeIf { it.isShowing() }
                if (panel == null) retire()
            } catch (error: Throwable) {
                HLog.e("[Hchat:VoiceFloating] 创建语音面板失败", error)
                retire()
            }
        }
        return true
    }

    private fun showSettings(activity: Activity) {
        val playback = session ?: return
        dismissViews()
        val token = presentation
        pendingSettings = true
        // Reuse the existing embedded Compose owner; remove the old full-screen layer before the next frame.
        activity.window.decorView.postOnAnimation {
            if (!presentable(activity, playback, token)) return@postOnAnimation
            pendingSettings = false
            try {
                var collapse = false
                var handle: VoiceForwardMiuixDialog.DialogHandle? = null
                handle = VoiceFloatingSettingsDialog.show(activity, onTakeoverChanged, onCollapse = {
                    collapse = true
                }, onDismiss = {
                    if (settings === handle) {
                        settings = null
                        activity.window.decorView.postOnAnimation {
                            if (presentable(activity, playback, token)) {
                                if (collapse && floatingEnabled()) currentActivity()?.let(::attach)
                                else if (eligible(activity)) openPanel(activity)
                                else if (floatingEnabled()) currentActivity()?.let(::attach)
                                else retire()
                            }
                        }
                    }
                }, onArtworkPicking = { pickingArtwork = it })
                settings = handle.takeIf { it.isShowing() }
                if (settings == null && session === playback) retire()
            } catch (error: Throwable) {
                HLog.e("[Hchat:VoiceFloating] 创建悬浮设置失败", error)
                retire()
            }
        }
    }

    private fun attach(activity: Activity) {
        try { attachOwned(activity) }
        catch (error: Throwable) {
            HLog.e("[Hchat:VoiceFloating] 创建语音悬浮控件失败", error)
            retire()
        }
    }

    private fun attachOwned(activity: Activity) {
        val playback = session ?: return
        if (!floatingEnabled() || !eligible(activity) || playback.snapshot.closed || hasPresentation()) return
        val root = activity.window.decorView as? ViewGroup ?: return
        if (decor === root && view?.parent === root) { applyPosition(); view?.bringToFront(); return }
        detach()
        val playerView = VoiceFloatingPlayerView(activity).apply {
            style = this@VoiceFloatingRuntime.style()
            state = playback.snapshot
            onToggle = { if (session === playback) playback.togglePlayback() }
            onClose = { retire() }
            onOpen = { if (session === playback) openPanel(activity) }
            onSeek = { if (session === playback) playback.seek(it) }
            onDrag = { dx, dy ->
                val bounds = bounds(root)
                val current = layoutParams as? FrameLayout.LayoutParams
                if (current != null) {
                    val fraction = VoiceFloatingGeometry.fractions(bounds, current.width, current.height,
                        current.leftMargin + dx, current.topMargin + dy)
                    xFraction = fraction.first; yFraction = fraction.second
                    applyPosition()
                }
            }
            onDragEnd = { savePosition() }
        }
        val density = activity.resources.displayMetrics.density
        val initialBounds = bounds(root)
        val width = (playerView.style.widthDp * density).toInt().coerceAtMost(
            (initialBounds.right - initialBounds.left).coerceAtLeast(1))
        val height = (playerView.style.heightDp * density).toInt().coerceAtMost(
            (initialBounds.bottom - initialBounds.top).coerceAtLeast(1))
        val params = FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.START)
        decor = root; view = playerView
        loadArtwork(playerView)
        // Never display at 0,0 while the new decor is still being measured.
        if (root.width > 0 && root.height > 0) {
            val position = VoiceFloatingGeometry.position(bounds(root), width, height, xFraction, yFraction)
            params.leftMargin = position.x; params.topMargin = position.y
        } else playerView.visibility = View.INVISIBLE
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyPosition() }
        layout = listener
        root.addOnLayoutChangeListener(listener)
        try {
            root.addView(playerView, params)
            applyPosition()
        } catch (error: Throwable) {
            HLog.e("[Hchat:VoiceFloating] 挂载语音悬浮播放器失败", error)
            retire()
        }
    }

    private fun applyPosition() {
        val root = decor ?: return
        val playerView = view ?: return
        if (root.width <= 0 || root.height <= 0) { playerView.visibility = View.INVISIBLE; return }
        val params = playerView.layoutParams as? FrameLayout.LayoutParams ?: return
        val density = playerView.resources.displayMetrics.density
        val safe = bounds(root)
        params.width = (style().widthDp * density).toInt().coerceAtMost((safe.right - safe.left).coerceAtLeast(1))
        params.height = (style().heightDp * density).toInt().coerceAtMost((safe.bottom - safe.top).coerceAtLeast(1))
        val position = VoiceFloatingGeometry.position(safe, params.width, params.height, xFraction, yFraction)
        if (params.leftMargin != position.x || params.topMargin != position.y ||
            playerView.width != params.width || playerView.height != params.height) {
            params.leftMargin = position.x; params.topMargin = position.y
            playerView.layoutParams = params
        }
        playerView.visibility = View.VISIBLE
    }

    private fun bounds(root: ViewGroup): VoiceFloatingGeometry.Bounds {
        val margin = (8 * root.resources.displayMetrics.density).toInt()
        val insets = root.rootWindowInsets
        val safe = if (Build.VERSION.SDK_INT >= 30) insets?.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()) else null
        @Suppress("DEPRECATION")
        return VoiceFloatingGeometry.Bounds(margin + (safe?.left ?: insets?.systemWindowInsetLeft ?: 0),
            margin + (safe?.top ?: insets?.systemWindowInsetTop ?: 0),
            (root.width - margin - (safe?.right ?: insets?.systemWindowInsetRight ?: 0)).coerceAtLeast(margin),
            (root.height - margin - (safe?.bottom ?: insets?.systemWindowInsetBottom ?: 0)).coerceAtLeast(margin))
    }

    private fun savePosition() {
        updating = true
        try {
            prefs.edit().putFloat(VoicePreviewSettings.KEY_FLOATING_POSITION_X, xFraction)
                .putFloat(VoicePreviewSettings.KEY_FLOATING_POSITION_Y, yFraction).apply()
        } finally { updating = false }
    }
    private fun floatingEnabled() = prefs.getBoolean(VoicePreviewSettings.KEY_FLOATING_ENABLE, VoicePreviewSettings.DEFAULT_FLOATING_ENABLE)
    private fun style() = VoiceFloatingStyle.from(prefs.getString(VoicePreviewSettings.KEY_FLOATING_STYLE, VoicePreviewSettings.DEFAULT_FLOATING_STYLE))
    private fun currentActivity() = resumed.get()?.takeIf(::eligible)
    private fun eligible(activity: Activity) = activityIdentity.allows(activity)
    private fun loadArtwork(target: VoiceFloatingPlayerView) {
        artworkLoad?.close(); artworkLoad = null
        target.recordArtwork = null
        target.recordAnimation = null
        if (target.style == VoiceFloatingStyle.RECORD) {
            artworkLoad = VoiceFloatingArtwork.load(target.context) { image ->
                if (view === target && !closed) {
                    target.recordArtwork = image?.bitmap
                    target.recordAnimation = image?.movie
                } else image?.recycle()
            }
        }
    }
    private fun detach() {
        artworkLoad?.close(); artworkLoad = null
        val root = decor
        layout?.let { root?.removeOnLayoutChangeListener(it) }
        layout = null; decor = null
        val old = view; view = null
        runCatching { (old?.parent as? ViewGroup)?.removeView(old) }
        old?.recordArtwork = null
        old?.recordAnimation = null
    }
    private fun dismissViews() {
        presentation++
        pendingPanel = false; pendingSettings = false
        val oldPanel = panel; panel = null
        val oldSettings = settings; settings = null
        pickingArtwork = false
        runCatching { oldPanel?.close() }.onFailure { HLog.e("[Hchat:VoiceFloating] 关闭语音面板失败", it) }
        runCatching { oldSettings?.close() }.onFailure { HLog.e("[Hchat:VoiceFloating] 关闭悬浮设置失败", it) }
        detach()
    }
    private fun retire() {
        dismissViews()
        val old = session; session = null
        sessionAccount = ""
        observation?.close(); observation = null
        old?.close()
        forward = null
    }
    override fun close() = onMain {
        if (!closed) {
            closed = true
            if (started) {
                application?.unregisterActivityLifecycleCallbacks(callbacks)
                prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
                accountUnsubscribe?.invoke(); accountUnsubscribe = null
            }
            retire(); owner.clear(); resumed.clear()
        }
    }
    private fun onMain(action: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action) }
    private fun hasPresentation() = panel != null || settings != null || pendingPanel || pendingSettings
    private fun presentable(activity: Activity, playback: VoiceFloatingPlaybackSession, token: Long) =
        !closed && session === playback && !playback.snapshot.closed && presentation == token &&
            resumed.get() === activity && eligible(activity)
    companion object {
        fun supports(context: Context): Boolean = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            @Suppress("DEPRECATION")
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            info.versionName == "8.0.80" && code == 3220L
        }.getOrDefault(false)
    }
}
