package t.mma.hooks.items.homesidepanel
import t.mma.utils.HLog

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.ui.WeChatChatPageApi
import t.mma.hooks.api.ui.WeChatLifecycleApi
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.items.homesidepanel.original.OriginalHomeSidePanelToolbar
import t.mma.utils.KavaReflector
import java.util.Collections
import java.util.WeakHashMap
import java.lang.ref.WeakReference
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

internal class HomeSidePanelRuntime(private val context: FeatureContext) {
    private val active = AtomicBoolean(true)
    private val profileLoader = java.util.concurrent.ThreadPoolExecutor(
        1, 1, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue<Runnable>(),
        java.util.concurrent.ThreadFactory { task -> Thread(task, "Hchat-HomeProfile").apply { isDaemon = true } }
    ).apply { allowCoreThreadTimeOut(true) }
    private fun postActive(action: () -> Unit) {
        if (active.get()) handler.post { if (active.get()) action() }
    }
    private val HOME_TITLE = Regex("""微信(?:[（(]\d+\+?[）)])?""")
    private val installedAt = android.os.SystemClock.uptimeMillis()
    private val handler = Handler(Looper.getMainLooper())
    private val sessions = Collections.synchronizedMap(WeakHashMap<Activity, Session>())
    private val hooks = ArrayList<XC_MethodHook.Unhook>()
    private val scrollTitleSessions = WeakHashMap<View, Session>()
    private var restoringScrollTitles = false
    private val prefs = HomeSidePanelSettings.preferences(context.hostContext())
    private var hostProfile: HomeSidePanelHostProfile? = null
    private var dispatchingCancel = false
    private val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == HomeSidePanelSettings.KEY_SHOW_PROFILE || key == HomeSidePanelSettings.KEY_HIDE_TITLE || key == HomeSidePanelSettings.KEY_ENABLE || HomeAvatarPreferences.isPreferenceKey(key)) {
            postActive { sessions.values.toList().forEach { it.refreshContent(); it.refresh() } }
        }
    }

    private val effectPrefs = t.mma.preferences.HchatStorage.preferences(context.hostContext(),
        t.mma.hooks.items.backgroundbeauty.BackgroundBeautySettings.PREFS_NAME)
    private val effectListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key.startsWith("avatar_effect_")) postActive { sessions.values.toList().forEach { it.refreshEffectPreferences() } }
    }
    fun install(): Boolean {
        if (!active.get()) return false
        val packageInfo = runCatching {
            context.hostContext().packageManager.getPackageInfo(context.hostContext().packageName, 0)
        }.getOrNull() ?: return false
        val profile = HomeSidePanelHostProfile.from(packageInfo.versionName, packageInfo.versionCode.toLong())
            ?: run {
                HLog.w("[Hchat:HomeSidePanel] 未核实首页版本 ${packageInfo.versionName}/${packageInfo.versionCode}，停止安装")
                return false
            }
        if (!verifyHomeAbi(profile)) {
            HLog.w("[Hchat:HomeSidePanel] 首页 ABI 校验失败 ${profile.id}，停止安装")
            return false
        }
        val launcher = KavaReflector.loadClass("com.tencent.mm.ui.LauncherUI", context.hostClassLoader())
            ?: return false
        hostProfile = profile
        effectPrefs.registerOnSharedPreferenceChangeListener(effectListener)
        prefs.registerOnSharedPreferenceChangeListener(listener)
        KavaReflector.findMethodRecursive(View::class.java, "setVisibility", Int::class.javaPrimitiveType!!)?.let { method ->
            hooks += HookRegistry.get().hook(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!active.get() || restoringScrollTitles) return
                    val view = param.thisObject as? View ?: return
                    val session = scrollTitleSessions[view] ?: return
                    val requested = param.args.firstOrNull() as? Int ?: return
                    session.recordScrollTitleVisibility(view, requested)
                    if (session.hideScrollTitle()) param.args[0] = View.GONE
                }
            })
        }
        hook(launcher, "onCreate", arrayOf(Bundle::class.java)) { (it.thisObject as? Activity)?.let(::attach) }
        hook(launcher, "onPause", emptyArray()) { (it.thisObject as? Activity)?.let { activity -> sessions[activity]?.pauseEffect() } }
        hook(launcher, "onResume", emptyArray()) { (it.thisObject as? Activity)?.let { activity -> attach(activity); sessions[activity]?.resumeEffect() } }
        hook(launcher, "onDestroy", emptyArray()) { (it.thisObject as? Activity)?.let(::detach) }
        installPanelHooks(launcher)
        hook(launcher, "onWindowFocusChanged", arrayOf(Boolean::class.javaPrimitiveType!!)) {
            (it.thisObject as? Activity)?.let { activity ->
                if (it.args.firstOrNull() == true) { attach(activity); sessions[activity]?.resumeEffect() }
                else sessions[activity]?.pauseEffect()
            }
        }
        bootstrapHomepage(launcher)
        return true
    }

    private fun installPanelHooks(launcher: Class<*>) {
        val pagerClass = KavaReflector.loadClass("com.tencent.mm.ui.base.CustomViewPager", context.hostClassLoader())
            ?: error("CustomViewPager missing")
        fun before(owner: Class<*>, name: String, parameters: Array<out Class<*>>, action: (XC_MethodHook.MethodHookParam) -> Unit) {
            val method = requireNotNull(KavaReflector.findMethodRecursive(owner, name, *parameters)) { "${owner.name}.$name missing" }
            check(!KavaReflector.isAbstract(method)) { "Abstract host hook $name" }
            hooks += HookRegistry.get().hook(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) { if (active.get()) action(param) }
            })
        }
        fun sessionFor(pager: Any?): Session? = sessions.values.toList().firstOrNull { it.ownsPager(pager) }
        val dispatch = requireNotNull(KavaReflector.findMethodRecursive(pagerClass, "dispatchTouchEvent", MotionEvent::class.java))
        hooks += HookRegistry.get().hook(dispatch, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!active.get() || dispatchingCancel) return
                val event = param.args.firstOrNull() as? MotionEvent ?: return
                if (sessionFor(param.thisObject)?.onPagerTouch(event) == true) param.result = true
            }
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!active.get() || dispatchingCancel) return
                val pager = param.thisObject as? ViewGroup ?: return
                val event = param.args.firstOrNull() as? MotionEvent ?: return
                if (sessionFor(pager)?.onPagerTouchDispatched(event) {
                    // The modern HookRegistry has no invokeOriginal API: re-enter only this
                    // exact pager under a guard, delivering CANCEL to the original child stream.
                    val cancel = MotionEvent.obtain(event)
                    try {
                        cancel.action = MotionEvent.ACTION_CANCEL
                        dispatchingCancel = true
                        pager.dispatchTouchEvent(cancel)
                    } finally { dispatchingCancel = false; cancel.recycle() }
                } == true) param.result = true
            }
        })
        before(pagerClass, "onInterceptTouchEvent", arrayOf(MotionEvent::class.java)) { param ->
            if (dispatchingCancel) return@before
            val event = param.args.firstOrNull() as? MotionEvent ?: return@before
            if (sessionFor(param.thisObject)?.shouldDeferPagerInterception(event) == true) param.result = false
        }
        before(ViewGroup::class.java, "requestDisallowInterceptTouchEvent", arrayOf(Boolean::class.javaPrimitiveType!!)) { param ->
            if (!dispatchingCancel && param.args.firstOrNull() == true) sessionFor(param.thisObject)?.onPagerChildClaimedGesture()
        }
        listOf("onBackPressed" to emptyArray<Class<*>>(), "moveTaskToBack" to arrayOf(Boolean::class.javaPrimitiveType!!)).forEach { (name, parameters) ->
            before(launcher, name, parameters) { param ->
                val activity = param.thisObject as? Activity ?: return@before
                if (isLauncher(activity) && sessions[activity]?.handleBack() == true) param.result = if (name == "moveTaskToBack") false else null
            }
        }
        before(launcher, "onActivityResult", arrayOf(Integer.TYPE, Integer.TYPE, Intent::class.java)) { param ->
            val activity = param.thisObject as? Activity ?: return@before
            if (!isLauncher(activity)) return@before
            if (sessions[activity]?.onActivityResult(param.args[0] as Int, param.args[1] as Int, param.args[2] as? Intent) == true) param.result = null
        }
        val tabs = KavaReflector.loadClass("com.tencent.mm.ui.MainTabUI\$TabsAdapter", context.hostClassLoader())
        if (tabs != null) {
            hook(tabs, "onPageSelected", arrayOf(Integer.TYPE)) { param ->
                sessions.values.toList().firstOrNull { it.ownsTabs(param.thisObject) }?.refresh()
            }
            hook(tabs, "onPageScrolled", arrayOf(Integer.TYPE, java.lang.Float.TYPE, Integer.TYPE)) { param ->
                if ((param.args[1] as? Float ?: 0f) > .001f) sessions.values.toList().firstOrNull { it.ownsTabs(param.thisObject) }?.closePanel()
            }
        }
    }

    private fun verifyHomeAbi(profile: HomeSidePanelHostProfile): Boolean {
        val loader = context.hostClassLoader()
        val mainUi = KavaReflector.loadClass("com.tencent.mm.ui.conversation.MainUI", loader) ?: return false
        val mainList = KavaReflector.findDeclaredField(mainUi, profile.mainUiListField) ?: return false
        if (mainList.type.name != profile.mainUiListType) return false
        val conversation = KavaReflector.loadClass("com.tencent.mm.ui.conversation.ConversationListView", loader) ?: return false
        val adapter = KavaReflector.findDeclaredField(conversation, "n") ?: return false
        return adapter.type.name == profile.conversationListAdapterType
    }
    private fun bootstrapHomepage(launcher: Class<*>) {
        // Both lifecycle trackers may be installed after the first resume/focus.
        // Resolve the verified native accessor once; never scan the view tree here.
        val getInstance = KavaReflector.findMethod(launcher, "getInstance")
        val bootstrap = object : Runnable {
            private var attempts = 0
            private var currentFailureCount = 0
            override fun run() {
                if (!active.get() || hostProfile == null || sessions.isNotEmpty()) return
                attempts++
                fun usable(activity: Activity): Boolean =
                    isLauncher(activity) && !activity.isFinishing && !activity.isDestroyed
                val tracked = if (hostProfile?.let { it.versionName == "8.0.80" && it.versionCode == 3220L } == true) {
                    try {
                        WeChatApis.currentActivity()?.currentActivity()
                    } catch (error: Throwable) {
                        currentFailureCount++
                        if (currentFailureCount <= 3 || currentFailureCount % 10 == 0) {
                            HLog.e("[Hchat:HomeSidePanel] 3220 current Activity unavailable; try native Launcher accessor", error)
                        }
                        null
                    }
                } else WeChatApis.currentActivity()?.currentActivity()
                val current = tracked?.takeIf(::usable)
                    ?: (KavaReflector.invoke(getInstance, null) as? Activity)?.takeIf(::usable)
                current?.let(::attachNow)
                // Installation-only, at most 40 attempts / 9.75 seconds. destroy()
                // clears this Handler; the active gate also rejects raced callbacks.
                if (active.get() && sessions.isEmpty() && attempts < 40) {
                    handler.postDelayed(this, 250L)
                }
            }
        }
        postActive { bootstrap.run() }
    }
    private fun hook(owner: Class<*>, name: String, params: Array<Class<*>>, action: (XC_MethodHook.MethodHookParam) -> Unit) {
        KavaReflector.findMethodRecursive(owner, name, *params)?.let { method ->
            runCatching {
                hooks += HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) { if (active.get()) action(param) }
                })
            }.onFailure { HLog.e("[Hchat:HomeSidePanel] hook $name failed", it) }
        }
    }

    fun onActivityEvent(event: WeChatLifecycleApi.ActivityEvent) {
        if (!active.get() || hostProfile == null) return
        if (event.isResume()) attach(event.activity)
        if (event.isPause()) postActive { sessions[event.activity]?.pauseEffect() }
        if (event.isDestroy()) detach(event.activity)
    }

    fun onChatPageChanged(event: WeChatChatPageApi.ChatPageEvent) {
        if (!active.get() || hostProfile == null) return
        // ChattingUI can already be current when ENTER arrives; close the owned Launcher,
        // not a session looked up by the newly foreground chatting Activity.
        postActive { sessions.values.toList().forEach { it.setChatVisible(event.isEnter()) } }
    }

    fun attach(activity: Activity) {
        if (!active.get() || hostProfile == null || !isLauncher(activity)) return
        if (Looper.myLooper() == Looper.getMainLooper()) attachNow(activity)
        else postActive { attachNow(activity) }
    }

    private fun attachNow(activity: Activity) {
        if (!active.get() || hostProfile == null || !isLauncher(activity) || activity.isFinishing || activity.isDestroyed) return
        sessions[activity]?.let {
            it.recoverFromResume()
            return
        }
        val session = Session(activity)
        runCatching {
            session.attach()
            sessions[activity] = session
            HLog.i("[Hchat:HomeSidePanel] sessionAttached activity=${activity.javaClass.name}")
        }.onFailure {
            runCatching { session.detach() }.onFailure { cleanup -> HLog.e("[Hchat:HomeSidePanel] attach cleanup failed", cleanup) }
            HLog.e("[Hchat:HomeSidePanel] attach failed", it)
        }
    }

    private fun detach(activity: Activity) { postActive { sessions.remove(activity)?.detach() } }

    fun destroy() {
        if (!active.compareAndSet(true, false)) return
        hostProfile = null
        effectPrefs.unregisterOnSharedPreferenceChangeListener(effectListener)
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        handler.removeCallbacksAndMessages(null)
        // Drop only queued avatar work; let an in-progress decode/download finish without interruption.
        profileLoader.queue.clear()
        profileLoader.shutdown()
        val cleanup = {
            sessions.values.toList().forEach { session ->
                runCatching { session.detach() }.onFailure { HLog.e("[Hchat:HomeSidePanel] 页面清理失败", it) }
            }
            sessions.clear()
            scrollTitleSessions.clear()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) cleanup() else handler.post { cleanup() }
        hooks.forEach { runCatching { HookRegistry.get().unhook(it) } }
        hooks.clear()
    }
    private fun isLauncher(activity: Activity): Boolean = activity.javaClass.name.endsWith(".LauncherUI") || activity.javaClass.name == "com.tencent.mm.ui.LauncherUI"

    companion object {
        private val pagerOwners = WeakHashMap<ViewGroup, WeakReference<HomeSidePanelDrawer>>()
        fun blocksConversationGroupSwipe(pager: ViewGroup): Boolean =
            pagerOwners[pager]?.get()?.blocksConversationGroupSwipe() == true
    }

    private inner class Session(private val activity: Activity) {
        private val decor = activity.window.decorView as ViewGroup
        private val drawer = HomeSidePanelDrawer(activity)
        private val useOriginalUi = hostProfile?.let { it.versionName == "8.0.80" && it.versionCode == 3220L } == true
        private var avatarAppearance = if (useOriginalUi) HomeAvatarPreferences.read(prefs, effectPrefs) else null
        private var homeEffectSize = 1f
        private var originalToolbar: OriginalHomeSidePanelToolbar? = null
        private var pager: ViewGroup? = null
        private var tabs: Any? = null
        private var panelAttached = false
        fun ownsPager(candidate: Any?): Boolean = candidate != null && pager === candidate
        fun ownsTabs(candidate: Any?): Boolean = candidate != null && tabs === candidate
        fun onPagerTouch(event: MotionEvent): Boolean = drawer.onPagerTouch(event)
        fun onPagerTouchDispatched(event: MotionEvent, cancel: () -> Unit): Boolean = drawer.onPagerTouchDispatched(event, cancel)
        fun shouldDeferPagerInterception(event: MotionEvent): Boolean = drawer.shouldDeferPagerInterception(event)
        fun onPagerChildClaimedGesture() = drawer.onPagerChildClaimedGesture()
        fun handleBack(): Boolean = drawer.handleBack()
        fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean = drawer.onActivityResult(requestCode, resultCode, data)
        fun closePanel() = drawer.close(false)
        private var header: ViewGroup? = null
        private var avatarEffect: AvatarHeaderEffect? = null
        private var effectTarget: View? = null
        private var effectContent: View? = null
        private val nativeTitles = WeakHashMap<View, android.graphics.drawable.Drawable?>()
        private fun showProfile(): Boolean = prefs.getBoolean(HomeSidePanelSettings.KEY_SHOW_PROFILE, true)
        private fun hideTitle(): Boolean = showProfile() && prefs.getBoolean(HomeSidePanelSettings.KEY_HIDE_TITLE, false)
        private fun restoreNativeTitle() {
            if (nativeTitles.isEmpty()) return
            avatarEffect?.stop()
            nativeTitles.entries.toList().forEach { (view, original) ->
                if (view.foreground === avatarEffect) view.foreground = original
            }
            nativeTitles.clear()
        }
        private fun bindNativeTitle(visible: Boolean) {
            if (!visible || showProfile()) { restoreNativeTitle(); return }
            val host = header?.parent as? ViewGroup ?: findActionBarContent(decor) ?: return
            val titleRoot = host.findViewById<View>(hostResourceId("gp")) ?: return
            fun titleText(view: View): TextView? {
                if (view is TextView && view.text.toString().trim().startsWith("微信")) return view
                if (view is ViewGroup) for (i in 0 until view.childCount) titleText(view.getChildAt(i))?.let { return it }
                return null
            }
            val text = titleText(titleRoot) ?: return
            val target = if (titleRoot is TextView) titleRoot.parent as? ViewGroup ?: titleRoot else titleRoot
            if (effectTarget !== target) {
                restoreNativeTitle()
                avatarEffect?.stop(); avatarEffect = null
                effectTarget = target
            }
            effectContent = text
            if (!nativeTitles.containsKey(target)) nativeTitles[target] = target.foreground
        }
        fun refreshContent() { titleScanAt = 0L; if (useOriginalUi) avatarAppearance = HomeAvatarPreferences.read(prefs, effectPrefs); drawer.refresh() }
        fun refreshEffectPreferences() {
            if (useOriginalUi) { avatarAppearance = HomeAvatarPreferences.read(prefs, effectPrefs); refresh() }
            else refreshEffect()
        }
        private var effectPaused = false
        fun pauseEffect() { drawer.setActive(false); originalToolbar?.setActive(false); effectPaused = true; avatarEffect?.stop() }
        fun resumeEffect() { drawer.setActive(true); effectPaused = false; refresh(); refreshEffect() }
        fun refreshEffect() {
            val root = if (showProfile()) header?.findViewWithTag<View>("hchat_home_avatar_effect") else effectTarget
            root ?: return
            val keys = t.mma.hooks.items.backgroundbeauty.BackgroundBeautySettings
            val appearance = avatarAppearance
            val show = attached && !effectPaused && root.isShown && root.hasWindowFocus() && (!chatVisible || retainsHomeTitle()) && isWechatTab() &&
                HomeSidePanelSettings.enabled(activity) && (appearance?.enabled ?: (effectPrefs.getBoolean(keys.KEY_AVATAR_EFFECT, false) ||
                    effectPrefs.getBoolean(keys.KEY_AVATAR_LIGHTNING, false))) && (!useOriginalUi || !showProfile() || homeEffectSize > 0f)
            if (!show) {
                avatarEffect?.stop()
                if (root.foreground === avatarEffect) root.foreground = null
                return
            }
            val effect = avatarEffect ?: AvatarHeaderEffect(root, if (showProfile()) avatar else effectContent).also { avatarEffect = it }
            if (root.foreground !== effect) root.foreground = effect
            if (appearance != null) {
                effect.update(appearance.color, appearance.periodMs, appearance.strokeWidth,
                    appearance.mode == AvatarEffectOptions.MODE_LIGHTNING,
                    mode = appearance.mode, sizeScale = if (showProfile()) homeEffectSize else appearance.sizeScale)
                return
            }
            effect.update(effectPrefs.getString(keys.KEY_AVATAR_COLOR,
                t.mma.hooks.items.antirecall.DynamicRecallGradient.DEFAULT).orEmpty(),
                effectPrefs.getInt(keys.KEY_AVATAR_SPEED, 2400),
                effectPrefs.getFloat(keys.KEY_AVATAR_WIDTH, 1.4f),
                effectPrefs.getBoolean(keys.KEY_AVATAR_LIGHTNING, false))
        }
        private val replacedTitles = WeakHashMap<View, Int>()
        private val scrollTitles = WeakHashMap<View, Int>()
        fun hideScrollTitle(): Boolean = attached && isWechatTab() && HomeSidePanelSettings.enabled(activity) && hideTitle()
        fun recordScrollTitleVisibility(view: View, requested: Int) { scrollTitles[view] = requested }
        private fun restoreScrollTitles() {
            restoringScrollTitles = true
            try {
                scrollTitles.entries.toList().forEach { (view, requested) ->
                    scrollTitleSessions.remove(view)
                    view.visibility = requested
                }
                scrollTitles.clear()
            } finally { restoringScrollTitles = false }
        }
        private fun restoreTitles() {
            replacedTitles.entries.toList().forEach { (view, visibility) -> view.visibility = visibility }
            replacedTitles.clear()
        }
        // Fixed IDs for this Activity's host resources: never resolve names in global-layout callbacks.
        private val hostResourceIds = HashMap<String, Int>()
        private fun hostResourceId(name: String): Int = hostResourceIds.getOrPut(name) {
            activity.resources.getIdentifier(name, "id", activity.packageName)
        }
        // The chat ENTER event precedes the transition. Retain the home presentation until
        // the bound native title actually changes; a separate home toolbar stays owned by home.
        private fun retainsHomeTitle(): Boolean {
            val host = header?.parent as? ViewGroup ?: return false
            val titleId = hostResourceId("gp")
            if (titleId == 0) return false
            val title = host.findViewById<View>(titleId) ?: return false
            fun isHomeText(view: View): Boolean {
                if (view is TextView) return HOME_TITLE.matches(view.text?.toString()?.trim().orEmpty())
                if (view is ViewGroup) for (i in 0 until view.childCount) {
                    if (isHomeText(view.getChildAt(i))) return true
                }
                return false
            }
            return isHomeText(title)
        }
        private fun updateTitleSpace(visible: Boolean) {
            if (!visible) { restoreTitles(); return }
            val host = header?.parent as? ViewGroup ?: return
            val titleId = hostResourceId("gp")
            if (titleId == 0) return
            val title = host.findViewById<View>(titleId) ?: return
            if (!replacedTitles.containsKey(title)) replacedTitles[title] = title.visibility
            if (title.visibility != View.INVISIBLE) title.visibility = View.INVISIBLE
        }
        private fun updateScrollableTitle(visible: Boolean) {
            if (!visible || !hideScrollTitle()) { restoreScrollTitles(); return }
            fun walk(view: View, inTaskBar: Boolean, depth: Int) {
                if (depth > 24) return
                val task = inTaskBar || view.javaClass.name == "com.tencent.mm.plugin.taskbar.ui.TaskBarContainer"
                // 8078 cxw.xml：1620是重复文字及搜索/加号控件行，限定TaskBar子树。
                if (task && view.id == 0x7f0a1620 && view is RelativeLayout) {
                    if (!scrollTitles.containsKey(view)) {
                        scrollTitles[view] = view.visibility
                        scrollTitleSessions[view] = this@Session
                        HLog.i("[Hchat:HomeSidePanel] scrollTitleRegistered id=${view.id} class=${view.javaClass.name}")
                    }
                    if (view.visibility != View.GONE) {
                        restoringScrollTitles = true
                        try { view.visibility = View.GONE } finally { restoringScrollTitles = false }
                    }
                }
                if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i), task, depth + 1)
            }
            walk(decor, false, 0)
        }
        private fun sizeHeader(): Boolean {
            val root = header ?: return false
            val host = root.parent as? ViewGroup ?: return false
            // Its 32dp avatar, text and padding belong to the original composable, not this old View layout.
            if (useOriginalUi) {
                if (host.width <= 0 || host.height < dp(32)) return false
                val buttonsId = hostResourceId("coz")
                val buttons = if (buttonsId != 0) host.findViewById<View>(buttonsId) else null
                val right = if (buttons != null && buttons.visibility == View.VISIBLE && buttons.width > 0) {
                    buttons.left - dp(8)
                } else host.width - dp(14)
                val requested = ((avatarAppearance?.homeOffsetDp ?: 0f) * activity.resources.displayMetrics.density).toInt()
                val minimum = HomeAvatarHeaderGeometry.minimumWidth(
                    activity.resources.displayMetrics.density, avatarAppearance?.mode,
                    avatarAppearance?.sizeScale ?: 1f, avatarAppearance?.strokeWidth ?: 1.4f,
                )
                val left = HomeAvatarHeaderGeometry.start(requested, right, minimum)
                val available = HomeAvatarHeaderGeometry.width(left, right, dp(280))
                homeEffectSize = HomeAvatarHeaderGeometry.fitSize(
                    activity.resources.displayMetrics.density, avatarAppearance?.mode,
                    avatarAppearance?.sizeScale ?: 1f, avatarAppearance?.strokeWidth ?: 1.4f,
                    left, right, host.height,
                )
                val lp = root.layoutParams as? RelativeLayout.LayoutParams ?: return false
                if (lp.width != available || lp.marginStart != left) {
                    lp.width = available
                    lp.marginStart = left
                    root.layoutParams = lp
                }
                return available >= minimum
            }
            val verticalPadding = ((host.height - dp(58)) / 2).coerceIn(0, dp(9))
            if (root.paddingTop != verticalPadding) root.setPadding(dp(13), verticalPadding, dp(18), verticalPadding)
            header?.findViewWithTag<View>("hchat_home_avatar_effect")?.let { wrap ->
                val side = minOf(dp(58), host.height).coerceAtLeast(dp(38))
                if (wrap.layoutParams.width != side || wrap.layoutParams.height != side) {
                    wrap.layoutParams = LinearLayout.LayoutParams(side, side)
                }
                val image = wrap.findViewWithTag<View>("hchat_home_avatar") ?: avatar
                if (image != null) {
                    val imageSide = minOf(dp(38), side)
                    val imageLp = image.layoutParams as? android.widget.FrameLayout.LayoutParams
                    if (imageLp == null || imageLp.width != imageSide || imageLp.height != imageSide || imageLp.gravity != Gravity.CENTER) {
                        image.layoutParams = android.widget.FrameLayout.LayoutParams(imageSide, imageSide, Gravity.CENTER)
                    }
                }
            }

            val nick = name ?: return false
            if (host.width <= 0 || host.height < dp(38)) return false
            val buttonsId = hostResourceId("coz")
            val buttons = if (buttonsId != 0) host.findViewById<View>(buttonsId) else null
            val right = if (buttons != null && buttons.visibility == View.VISIBLE && buttons.width > 0) buttons.left - dp(8) else host.width - dp(14)
            // With the native title visible the profile occupies only its leading gutter.
            val keepTitle = !hideTitle()
            val title = if (keepTitle) host.findViewById<View>(hostResourceId("gp")) else null
            val titleStart = title?.left?.takeIf { it > dp(54) } ?: (host.width / 2 - dp(40))
            val available = (if (keepTitle) minOf(right, titleStart) - dp(4) else right - dp(14)).coerceAtLeast(dp(48))
            val textWidth = kotlin.math.ceil(nick.paint.measureText(nick.text.toString()).toDouble()).toInt()
            val statusWidth = status?.let { kotlin.math.ceil(it.paint.measureText(it.text.toString()).toDouble()).toInt() } ?: 0
            val desired = root.paddingLeft + dp(58) + dp(10) + maxOf(textWidth, statusWidth) + root.paddingRight
            val width = minOf(desired, available)
            val lp = root.layoutParams
            if (lp is RelativeLayout.LayoutParams) {
                lp.removeRule(RelativeLayout.CENTER_IN_PARENT)
                lp.addRule(RelativeLayout.CENTER_VERTICAL)
                lp.addRule(RelativeLayout.ALIGN_PARENT_START)
                val left = if (keepTitle) 0 else ((host.width - width) / 2).coerceIn(dp(14), maxOf(dp(14), right - width))
                if (lp.width != width || lp.marginStart != left) {
                    lp.width = width
                    lp.marginStart = left
                    root.layoutParams = lp
                }
            }
            return true
        }
        private var avatar: ImageView? = null
        private var name: TextView? = null
        private var status: TextView? = null
        private var attached = false
        private var chatVisible = false
        private var headerAttempts = 0
        private val avatarLoading = AtomicBoolean(false)
        private var avatarUrl: String? = null
        private var retainedAvatar: android.graphics.Bitmap? = null
        private val avatarRetry = Runnable { if (attached) loadAvatar() }
        private var loadedAvatarAccount: String? = null
        private var nextAvatarAttemptAt = 0L
        private var headerRetryPending = false
        private var headerFailureRetryAt = 0L
        private var headerFailureCount = 0
        private var lastHomeVisible: Boolean? = null
        private var profileRefreshAt = 0L
        private var titleScanAt = 0L
        private var panelResolveLogAt = 0L
        private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener {
            if (attached) refresh()
        }

        private val titleHandoffListener = ViewTreeObserver.OnPreDrawListener {
            if (attached && chatVisible && header?.visibility == View.VISIBLE && !retainsHomeTitle()) refresh()
            true
        }
        fun attach() {
            if (attached) return
            attached = true
            decor.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
            decor.viewTreeObserver.addOnPreDrawListener(titleHandoffListener)
            chatVisible = WeChatApis.chatPage()?.isInChatPage == true
            refresh()
        }
        fun recoverFromResume() {
            if (!attached) return
            resumeEffect()
            refresh()
            decor.postOnAnimation {
                if (attached) {
                    refresh()
                    refreshEffect()
                }
            }
        }
        fun refresh() {
            if (!attached) return
            ensurePanelHost()
            val enabled = HomeSidePanelSettings.enabled(activity)
            // Gesture ownership follows the native selected page, never a guessed title.
            val homeVisible = enabled && !chatVisible && isWechatTab()

            val stateChanged = lastHomeVisible != homeVisible
            if (stateChanged) drawer.setEnabled(homeVisible)
            if (header != null && header?.parent == null) {
                originalToolbar?.close(); originalToolbar = null
                header = null
            }
            val headerVisible = enabled && isWechatTab() && (!chatVisible || retainsHomeTitle())
            if (headerVisible && !chatVisible) {
                if (useOriginalUi) ensureOriginalHeaderSafely() else ensureHeader()
            }
            val profileVisible = headerVisible && showProfile()
            val headerReady = if (headerVisible) sizeHeader() else false
            val targetVisibility = when {
                !profileVisible -> View.GONE
                headerReady -> View.VISIBLE
                else -> View.INVISIBLE
            }
            if (header?.visibility != targetVisibility) header?.visibility = targetVisibility
            updateTitleSpace(profileVisible && headerReady && hideTitle())
            bindNativeTitle(headerVisible)
            if (profileVisible && effectTarget !== header) {
                avatarEffect?.stop()
                avatarEffect = null
                effectTarget = header
            }
            val now = android.os.SystemClock.uptimeMillis()
            originalToolbar?.refresh(profileVisible && headerReady && !effectPaused)
            if (!useOriginalUi && now >= profileRefreshAt) {
                profileRefreshAt = now + 1500L
                val currentName = accountName()
                if (name?.text?.toString() != currentName) name?.text = currentName
                if (homeVisible) loadAvatar()
            }
            if (!useOriginalUi && status?.text?.toString() != "在线") status?.text = "在线"
            if (stateChanged || now >= titleScanAt) {
                titleScanAt = now + 1000L
                updateScrollableTitle(headerVisible)
            }
            lastHomeVisible = homeVisible
            refreshEffect()
        }

        fun setChatVisible(visible: Boolean) {
            chatVisible = visible
            refresh()
            if (visible) drawer.close(false)
        }

        fun detach() {
            attached = false
            handler.removeCallbacks(avatarRetry)
            restoreNativeTitle()
            avatarEffect?.stop()
            avatarEffect = null
            if (decor.viewTreeObserver.isAlive) {
                decor.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
                decor.viewTreeObserver.removeOnPreDrawListener(titleHandoffListener)
            }
            drawer.detach()
            pager?.let { pagerOwners.remove(it) }
            panelAttached = false
            pager = null
            tabs = null
            effectTarget = null
            effectContent = null
            restoreScrollTitles()
            restoreTitles()
            originalToolbar?.close()
            originalToolbar = null
            (header?.parent as? ViewGroup)?.removeView(header)
            header = null
            avatar = null
            retainedAvatar = null
            lastHomeVisible = null
        }

        private fun close() { drawer.close(true) }

        private fun ensurePanelHost() {
            if (panelAttached) return
            fun fail(stage: String) {
                if (!useOriginalUi) return
                val now = android.os.SystemClock.uptimeMillis()
                if (now - panelResolveLogAt >= 3000L) {
                    panelResolveLogAt = now
                    HLog.w("[Hchat:HomeSidePanel] 3220 panel resolve failed stage=$stage activity=${activity.javaClass.name}")
                }
            }
            val candidates = KavaReflector.declaredMethods(activity.javaClass).filter {
                it.parameterCount == 0 && it.returnType.name == "com.tencent.mm.ui.MainTabUI" && !KavaReflector.isStatic(it)
            }
            val getter = candidates.singleOrNull() ?: run {
                if (useOriginalUi) fail("getter-count=${candidates.size}") else fail("getter")
                return
            }
            val mainTab = KavaReflector.invoke(getter, activity) ?: run { fail("invoke") ; return }
            val resolvedPager = KavaReflector.readField(mainTab, "mViewPager") as? ViewGroup
                ?: run { fail("mViewPager") ; return }
            val resolvedTabs = KavaReflector.readField(mainTab, "mTabsAdapter")
                ?: run { fail("mTabsAdapter") ; return }
            if (drawer.attachTo(decor, resolvedPager)) {
                pager = resolvedPager
                tabs = resolvedTabs
                panelAttached = true
                pagerOwners[resolvedPager] = WeakReference(drawer)
            } else fail("drawer.attachTo")
        }

        /** The optional Compose header must never retire an attached drawer on 3220. */
        private fun ensureOriginalHeaderSafely() {
            val now = android.os.SystemClock.uptimeMillis()
            if (now < headerFailureRetryAt) return
            try {
                ensureHeader()
                headerFailureRetryAt = 0L
            } catch (error: Throwable) {
                // Retry only on a later real layout/resume; never enqueue a retry loop.
                headerFailureRetryAt = now + 1500L
                val failedToolbar = originalToolbar
                val failedHeader = header
                originalToolbar = null
                header = null
                avatar = null
                name = null
                status = null
                effectTarget = null
                effectContent = null
                runCatching { failedToolbar?.close() }.onFailure {
                    HLog.e("[Hchat:HomeSidePanel] 3220 failed header cleanup", it)
                }
                runCatching { (failedHeader?.parent as? ViewGroup)?.removeView(failedHeader) }.onFailure {
                    HLog.e("[Hchat:HomeSidePanel] 3220 failed header view cleanup", it)
                }
                headerFailureCount++
                if (headerFailureCount <= 3 || headerFailureCount % 10 == 0) {
                    HLog.e("[Hchat:HomeSidePanel] 3220 optional header unavailable; keep drawer attached", error)
                }
            }
        }

        private fun ensureHeader() {
            val host = findActionBarContent(decor)
            if (host == null || !isWechatTab()) {
                if (!headerRetryPending && headerAttempts++ < 8) {
                    headerRetryPending = true
                    decor.postOnAnimation {
                        headerRetryPending = false
                        if (attached) refresh()
                    }
                }
                return
            }
            headerAttempts = 0
            if (header?.parent === host) return
            restoreTitles()
            originalToolbar?.close()
            originalToolbar = null
            (header?.parent as? ViewGroup)?.removeView(header)
            header = null
            avatarEffect?.stop()
            avatarEffect = null
            val old = host.findViewWithTag<View>("hchat_home_avatar_header")
            if (useOriginalUi) {
                if (old != null) host.removeView(old)
                val toolbar = OriginalHomeSidePanelToolbar(activity) { drawer.toggle() }
                originalToolbar = toolbar
                header = toolbar.view.apply { tag = "hchat_home_avatar_header" }
                avatar = toolbar.view.findViewWithTag("hchat_home_avatar")
                name = null
                status = null
                host.addView(toolbar.view, RelativeLayout.LayoutParams(-2, -1).apply {
                    addRule(RelativeLayout.ALIGN_PARENT_START)
                    addRule(RelativeLayout.CENTER_VERTICAL)
                })
                return
            }
            if (old is ViewGroup) { header = old; collect(old); return }
            val root = LinearLayout(activity).apply {
                tag = "hchat_home_avatar_header"
                minimumHeight = 0
                clipChildren = false; clipToPadding = false
                setPadding(dp(13), dp(9), dp(18), dp(9))
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setOnClickListener { drawer.toggle() }
            }
            val iv = ImageView(activity).apply {
                tag = "hchat_home_avatar"
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(210, 210, 210)) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                outlineProvider = ViewOutlineProvider.BACKGROUND
            }
            retainedAvatar?.takeUnless { it.isRecycled }?.let(iv::setImageBitmap)
            val avatarWrap = android.widget.FrameLayout(activity).apply {
                tag = "hchat_home_avatar_effect"
                clipChildren = false; clipToPadding = false
            }
            avatarWrap.addView(iv, android.widget.FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER))
            root.addView(avatarWrap, LinearLayout.LayoutParams(dp(58), dp(58)))
            val text = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
            val nick = TextView(activity).apply {
                tag = "hchat_home_avatar_name"
                setTextColor(if (night()) Color.WHITE else Color.rgb(30, 30, 30))
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val st = TextView(activity).apply {
                tag = "hchat_home_avatar_status"
                setTextColor(Color.rgb(7, 193, 96))
                textSize = 11.5f
                maxLines = 1
            }
            text.addView(nick); text.addView(st)
            text.setOnClickListener { drawer.toggle() }
            root.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            val lp: ViewGroup.LayoutParams = if (host is RelativeLayout) {
                RelativeLayout.LayoutParams(-2, -2).apply {
                    addRule(RelativeLayout.CENTER_IN_PARENT)
                }
            } else {
                LinearLayout.LayoutParams(-2, -2).apply {
                    gravity = Gravity.CENTER
                }
            }
            host.addView(root, lp)
            header = root; avatar = iv; name = nick; status = st
            HLog.i("[Hchat:HomeSidePanel] headerAttached tab=0 host=${host.javaClass.name} id=${host.id} startupMs=${android.os.SystemClock.uptimeMillis() - installedAt}")
            root.post {
                if (attached && header === root) {
                    val rect = Rect()
                    val visible = root.getGlobalVisibleRect(rect)
                    HLog.i("[Hchat:HomeSidePanel] headerLayout shown=${root.isShown} visible=$visible rect=$rect size=${root.width}x${root.height}")
                }
            }
        }

        private fun collect(root: View) {
            avatar = root.findViewWithTag("hchat_home_avatar")
            name = root.findViewWithTag("hchat_home_avatar_name")
            status = root.findViewWithTag("hchat_home_avatar_status")
        }

        private fun accountName(): String {
            val account = WeChatApis.account()
            val wxid = account?.selfWxId().orEmpty()
            val current = account?.selfName()?.takeIf { it.isNotBlank() }
            if (wxid.isBlank()) return current ?: "我"
            val key = "profile-name:$wxid"
            if (current != null) {
                if (prefs.getString(key, null) != current) prefs.edit().putString(key, current).apply()
                return current
            }
            return prefs.getString(key, null)?.takeIf { it.isNotBlank() } ?: "我"
        }
        private fun bindAvatar(bitmap: android.graphics.Bitmap) {
            val image = avatar ?: return
            // Inspect the actual drawable: another owner may have cleared or replaced it.
            if ((image.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap !== bitmap) image.setImageBitmap(bitmap)
        }
        private fun loadAvatar() {
            if (!active.get() || !attached) return
            val now = android.os.SystemClock.uptimeMillis()
            if (now < nextAvatarAttemptAt || !avatarLoading.compareAndSet(false, true)) return
            val wxid = WeChatApis.account()?.selfWxId().orEmpty()
            if (wxid.isBlank()) { avatarLoading.set(false); return }
            val retained = retainedAvatar
            if (loadedAvatarAccount == wxid && retained != null && !retained.isRecycled) {
                bindAvatar(retained)
                avatarLoading.set(false)
                return
            }
            val knownAccount = loadedAvatarAccount
            val knownUrl = avatarUrl
            nextAvatarAttemptAt = now + 1500L
            val started = now
            try {
                profileLoader.execute {
                    if (!active.get()) { avatarLoading.set(false); return@execute }
                    try {
                        // Contact lookup can query SQLite; keep it with the existing disk/network work.
                        val url = runCatching { WeChatApis.contacts()?.getContact(wxid)?.avatarUrl.orEmpty() }.getOrDefault("")
                        if (knownAccount == wxid && (url.isBlank() || knownUrl == url)) return@execute
                        val digest = MessageDigest.getInstance("SHA-256").digest(wxid.toByteArray()).joinToString("") { "%02x".format(it) }
                        val directory = File(t.mma.preferences.HchatStorage.storageDir(activity), "home_profile")
                        val file = File(directory, "$digest.png")
                        val cached = runCatching { if (file.isFile) BitmapFactory.decodeFile(file.absolutePath) else null }.getOrNull()
                        if (cached != null) postActive {
                            if (active.get() && attached && WeChatApis.account()?.selfWxId() == wxid) {
                                retainedAvatar = cached
                                bindAvatar(cached)
                                loadedAvatarAccount = wxid
                                HLog.i("[Hchat:HomeSidePanel] avatarCacheMs=${android.os.SystemClock.uptimeMillis() - started}")
                            }
                        }
                        val savedUrl = prefs.getString("profile-url:$wxid", null)
                        val checkedAt = prefs.getLong("profile-checked:$wxid", 0L)
                        val stale = System.currentTimeMillis() - checkedAt > 6L * 60L * 60L * 1000L
                        var refreshed = false
                        if (url.isNotBlank() && (cached == null || savedUrl != url || stale)) {
                            try {
                                val connection = URL(url).openConnection().apply { connectTimeout = 4000; readTimeout = 4000 }
                                val bitmap = connection.getInputStream().use { BitmapFactory.decodeStream(it) }
                                if (bitmap != null) {
                                    directory.mkdirs()
                                    val temporary = File(directory, "$digest.tmp")
                                    FileOutputStream(temporary).use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                                    java.nio.file.Files.move(temporary.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                                    prefs.edit().putString("profile-url:$wxid", url)
                                        .putLong("profile-checked:$wxid", System.currentTimeMillis()).apply()
                                    refreshed = true
                                    postActive {
                                        if (active.get() && attached && WeChatApis.account()?.selfWxId() == wxid) {
                                            retainedAvatar = bitmap
                                            bindAvatar(bitmap)
                                            loadedAvatarAccount = wxid
                                            avatarUrl = url
                                        }
                                    }
                                }
                            } catch (error: Throwable) {
                                HLog.e("[Hchat:HomeSidePanel] 头像刷新失败，保留本地缓存", error)
                            }
                        }
                        val complete = (cached != null && savedUrl == url) || refreshed
                        postActive {
                            if (active.get() && complete && attached && WeChatApis.account()?.selfWxId() == wxid) avatarUrl = url
                        }
                    } catch (error: Throwable) {
                        HLog.e("[Hchat:HomeSidePanel] 头像加载失败", error)
                    } finally {
                        postActive {
                            avatarLoading.set(false)
                            if (active.get() && attached && loadedAvatarAccount != wxid) handler.postDelayed(avatarRetry, 3000L)
                        }
                    }
                }
            } catch (error: java.util.concurrent.RejectedExecutionException) {
                avatarLoading.set(false)
                if (active.get()) HLog.e("[Hchat:HomeSidePanel] 头像任务提交失败", error)
            }
        }
        private fun findActionBarContent(root: ViewGroup): ViewGroup? {
            // 8078运行树确认hb为Toolbar内全宽自定义标题，gp为文字标题，coz为右侧按钮。
            val customId = hostResourceId("hb")
            if (customId != 0) {
                val custom = root.findViewById<View>(customId)
                if (custom is RelativeLayout && custom.parent?.javaClass?.name?.contains("Toolbar") == true) return custom
            }
            val id = hostResourceId("ih")
            if (id != 0) root.findViewById<ViewGroup>(id)?.let { return it }
            val toolbarId = hostResourceId("ez")
            if (toolbarId != 0) root.findViewById<ViewGroup>(toolbarId)?.let { tb ->
                for (i in 0 until tb.childCount) if (tb.getChildAt(i) is ViewGroup) return tb.getChildAt(i) as ViewGroup
                return tb
            }
            var found: ViewGroup? = null
            fun walk(v: View, depth: Int) {
                if (found != null || depth > 10) return
                if (v is ViewGroup && v.javaClass.name.contains("Toolbar")) { found = v; return }
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
            }
            walk(root, 0); return found
        }

        private fun isWechatTab(): Boolean {
            val home = KavaReflector.readField(activity, "i") ?: return false
            val tabs = KavaReflector.readField(home, "t") ?: return false
            return (KavaReflector.readField(tabs, "e") as? Int) == 0
        }
                private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density + .5f).toInt()
        private fun night(): Boolean = (activity.resources.configuration.uiMode and 0x30) == 0x20
    }
}
