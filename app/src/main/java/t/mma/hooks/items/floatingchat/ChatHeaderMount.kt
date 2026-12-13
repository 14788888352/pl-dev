package t.mma.hooks.items.floatingchat
import t.mma.utils.HLog
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureResourceScope
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.utils.KavaReflector
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** One host hook installation shared by independently registered features. */
internal object ChatHeaderMount {
    private var runtime: HeaderRuntime? = null
    private var owners = 0
    @Synchronized fun acquire(context: FeatureContext): HeaderRuntime {
        runtime?.let { owners++; return it }
        val current = HeaderRuntime(context)
        runtime = current
        owners = 1
        val installation = DexInstallScheduler.installation("chat_header_mount", "聊天页顶部挂载")
        // The runtime owns the scheduler lease as well as hooks.
        current.ownInstallation { installation.close() }
        installation.schedule { current.install() }
        return current
    }
    @Synchronized fun release() {
        if (owners <= 0) return
        owners--
        if (owners == 0) { runtime?.destroy(); runtime = null }
    }
}

internal class HeaderRuntime(private val context: FeatureContext) {
    private val resources = FeatureResourceScope { HLog.e("[Hchat:$TAG] Hook释放失败", it) }
    @Volatile private var closed = false

    private val livePrefs = t.mma.preferences.HchatStorage.preferences(context.hostContext(), "Hchat_global_config")
    private var backgroundTransparency = livePrefs.getInt("floating_chat_header_transparency", -1)
    private var shadowStrength = FloatingChatHeaderShadow.normalize(livePrefs.getInt(FloatingChatHeaderShadow.KEY, FloatingChatHeaderShadow.DEFAULT_STRENGTH))
    private val configHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val liveListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == FloatingChatHeaderShadow.KEY ||
            key == "floating_chat_header_enabled" || key == "floating_chat_header_transparency" ||
            key == GroupMemberStatisticsRuntime.KEY || key == GroupMemberStatisticsRuntime.COLOR_KEY ||
            key == GroupMemberStatisticsRuntime.HEADER_COLOR_KEY ||
            key == GroupMemberStatisticsRuntime.FRIENDS_ONLY_KEY) configHandler.post {
            if (closed) return@post
            backgroundTransparency = livePrefs.getInt("floating_chat_header_transparency", -1)
            shadowStrength = FloatingChatHeaderShadow.normalize(livePrefs.getInt(FloatingChatHeaderShadow.KEY, FloatingChatHeaderShadow.DEFAULT_STRENGTH))
            if (!statisticsEnabled()) memberStatistics.stop()
            refreshVisible()
        }
    }
    init { livePrefs.registerOnSharedPreferenceChangeListener(liveListener) }
    private val hooked = HashSet<Member>()
    private val capsule = FloatingChatHeaderCapsule()
    private val statisticsSurface = GroupMemberStatisticsSurface()
    private val presentationModes = WeakHashMap<ViewGroup, Boolean>()
    fun ownInstallation(release: () -> Unit) { resources.register(release) }
    private val memberStatistics = GroupMemberStatisticsRuntime { if (!closed) refreshVisible() }
    init { statisticsSurface.setMemberLoader { header -> memberStatistics.loadMembers { members, error ->
        if (closed) return@loadMembers
        if (error != null) HLog.e("[Hchat:$TAG] 读取群成员失败", error)
        else statisticsSurface.showMembers(header.context, members.orEmpty())
    } } }
    private val resourceIds = java.util.WeakHashMap<android.content.res.Resources, MutableMap<Pair<String, String>, Int>>()
    private fun resourceId(view: View, name: String): Int {
        val key = view.context.packageName to name
        return resourceIds.getOrPut(view.resources) { HashMap() }.getOrPut(key) {
            view.resources.getIdentifier(name, "id", key.first)
        }
    }
    private val states = WeakHashMap<View, HeaderState>()
    private val headersByLayout = WeakHashMap<View, View>()
    private val headerZoneStates = WeakHashMap<View, HeaderZoneState>()
    private val windowOverlayStates = WeakHashMap<View, Boolean>()
    private val windowOverlayOwners = WeakHashMap<View, MutableSet<View>>()
    private val statusWrapperBackgrounds = WeakHashMap<View, Drawable?>()
    private val statusWrapperColors = WeakHashMap<View, Int?>()
    private val statusWrappersByLayout = WeakHashMap<ViewGroup, View>()
    private val contentCardTranslations = WeakHashMap<View, Float>()
    private val newMessageChipPosition = NativeNewMessageChipPosition()
    private val nativeJumpBarPosition = NativeNewMessageChipPosition()
    private val nativeJumpBars = WeakHashMap<View, java.lang.ref.WeakReference<View>>()

    private val initializedStatusWrappers = WeakHashMap<View, Boolean>()
    private val chatTopPaddings = WeakHashMap<ViewGroup, Int>()
    private val raisedTipsGroups = WeakHashMap<View, Boolean>()
    private val tipsGroups = WeakHashMap<View, View>()
    private val tipsAttachListeners = WeakHashMap<View, View.OnAttachStateChangeListener>()
    private val tipsLayoutListeners = WeakHashMap<View, View.OnLayoutChangeListener>()
    private val tipsCardStates = WeakHashMap<View, TipsCardState>()
    private val tipsDimStates = WeakHashMap<View, TipsDimState>()
    private val tipsGroupElevations = WeakHashMap<View, Float>()
    private val tipsRecyclerMargins = WeakHashMap<View, IntArray>()
    private val tipsRecyclerRules = WeakHashMap<View, IntArray>()
    private val tipsRecyclerBackgrounds = WeakHashMap<View, Drawable?>()
    private val tipsContentBackgrounds = WeakHashMap<View, Drawable?>()
    private val layoutTrackers = WeakHashMap<ViewGroup, HeaderLayoutTracker>()
    private val tipsCardBottoms = WeakHashMap<ViewGroup, Int>()
    private val chatListPaddings = WeakHashMap<ViewGroup, Pair<ViewGroup, Int>>()
    private var reparentFailureReported = false

    private var installed = false
    private val headerClass = "androidx.appcompat.widget.ActionBarContainer"
    private val layoutClass = "com.tencent.mm.pluginsdk.ui.chat.ChattingUILayout"
    private val presentationWatch = HeaderPresentationWatch(
        damaged = { layout, header ->
            !headerBelongsToLayout(layout, header) || !header.isAttachedToWindow ||
                (states[header]?.reparented == true && header.parent === layout) ||
                capsule.needsRecovery(header) || statisticsSurface.needsRecovery(header)
        },
        repair = ::scheduleApply
    )

    fun refreshVisibleOnMain() {
        if (!closed) configHandler.post { if (!closed) refreshVisible() }
    }
    fun refreshVisible() {
        if (closed) return
        layoutTrackers.keys.toList().forEach {
            if (mountEnabled()) scheduleApply(it) else {
                restore(it)
            }
        }
        val root = t.mma.hooks.api.core.WeChatApis.currentActivity()?.currentActivity()?.window?.decorView ?: return
        fun visit(view: View) {
            if (view.javaClass.name == layoutClass && view is ViewGroup) scheduleApply(view)
            else if (!isNativeListSurface(view) && view is ViewGroup) {
                for (i in 0 until view.childCount) visit(view.getChildAt(i))
            }
        }
        visit(root)
    }
    @Synchronized
    fun install(): Boolean {
        if (closed) return false
        if (installed) return true
        val clazz = KavaReflector.loadClass(layoutClass, context.hostClassLoader())
        if (clazz == null) {
            HLog.e("[Hchat:$TAG] 功能未生效: 未找到目标类 $layoutClass")
            return false
        }
        var count = 0
        KavaReflector.findMethodRecursive(clazz, "onAttachedToWindow")?.let {
            count += hook(it) { param ->
                (param.thisObject as? ViewGroup)?.let { layout ->
                    scheduleApply(layout)
                }
            }
        }
        KavaReflector.findMethodRecursive(clazz, "onDetachedFromWindow")?.let {
            count += hook(it) { param ->
                (param.thisObject as? ViewGroup)?.let { layout ->
                    if (layout.javaClass.name == layoutClass) restore(layout)
                    disposeLayoutTracker(layout)
                }
            }
        }
        KavaReflector.findMethodRecursive(clazz, "onLayout", Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)?.let {
            count += hook(it) { param ->
                val layout = param.thisObject as? ViewGroup ?: return@hook
                if (layout.javaClass.name != layoutClass) return@hook
                // Prepare in native layout, before the enter animation's first preDraw.
                if (mountEnabled() && layout.isAttachedToWindow && layout.isShown && headersByLayout[layout]?.let { states[it]?.reparented } != true) apply(layout)
                scheduleApply(layout)
            }
        }
        KavaReflector.findMethodRecursive(clazz, "fitSystemWindows", Rect::class.java)?.let {
            count += hook(it) { param -> (param.thisObject as? ViewGroup)?.let(::scheduleApply) }
        }
        val actionBar = KavaReflector.loadClass(headerClass, context.hostClassLoader())
        for (name in listOf("setPrimaryBackground", "setStackedBackground", "setSplitBackground")) {
            KavaReflector.findMethodRecursive(actionBar, name, Drawable::class.java)?.let { method ->
                count += hookBefore(method) { param ->
                    val view = param.thisObject as? View ?: return@hookBefore
                    if (FloatingChatActionBarBackgrounds.onNativeWrite(view, method, param.args.firstOrNull() as? Drawable)) {
                        param.args[0] = null
                    }
                }
            }
        }
        installTipsGroupTracking()?.let { count += it }
        installed = count > 0
        if (installed) configHandler.post { refreshVisible() }

        if (!installed) HLog.e("[Hchat:$TAG] 功能未生效: 未找到 ChattingUILayout 生命周期方法")
        return installed
    }

    private fun installTipsGroupTracking(): Int? {
        val clazz = KavaReflector.loadClass(TIPS_BAR_GROUP_CLASS, context.hostClassLoader()) ?: return null
        val constructors = clazz.declaredConstructors.filter { ctor ->
            ctor.parameterTypes.firstOrNull() == Context::class.java
        }
        if (constructors.isEmpty()) return null
        var count = 0
        constructors.forEach { constructor ->
            count += hook(constructor) { param ->
                val group = param.thisObject as? View ?: return@hook
                ensureTipsAttachListener(group)
            }
        }
        KavaReflector.findDeclaredMethod(clazz, "setVisibility", Int::class.javaPrimitiveType!!)?.let { method ->
            count += hook(method) { param ->
                val group = param.thisObject as? View ?: return@hook
                if (!mountEnabled()) return@hook
                ensureTipsAttachListener(group)
                val layout = findAncestorLayout(group) ?: return@hook
                tipsGroups[layout] = group
                scheduleApply(layout)
            }
        }
        return count
    }

    private fun ensureTipsAttachListener(group: View) {
        if (closed || tipsAttachListeners[group] != null) return
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                if (closed) return
                val sourceLayout = findAncestorLayout(view) ?: visibleChatLayoutFromRoot(view) ?: return
                val layout = visibleChatLayout(sourceLayout) ?: return
                tipsGroups[layout] = view
                scheduleApply(layout)
            }
            override fun onViewDetachedFromWindow(view: View) {
                if (closed) return
                tipsGroups.entries.removeAll { it.value === view }
            }
        }
        tipsAttachListeners[group] = listener
        group.addOnAttachStateChangeListener(listener)
        val layoutListener = View.OnLayoutChangeListener { view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (closed) return@OnLayoutChangeListener
            // Native positioning may be restored even when all four bounds stay equal.
            val sourceLayout = findAncestorLayout(view) ?: visibleChatLayoutFromRoot(view) ?: return@OnLayoutChangeListener
            val layout = visibleChatLayout(sourceLayout) ?: return@OnLayoutChangeListener
            tipsGroups[layout] = view
            scheduleApply(layout)
        }
        tipsLayoutListeners[group] = layoutListener
        group.addOnLayoutChangeListener(layoutListener)
        if (group.isAttachedToWindow) listener.onViewAttachedToWindow(group)
    }

    private fun findAncestorLayout(view: View): ViewGroup? {
        var current = view.parent as? View
        while (current != null) {
            if (current.javaClass.name == layoutClass && current is ViewGroup) return current
            current = current.parent as? View
        }
        return null
    }

    private fun visibleChatLayoutFromRoot(view: View): ViewGroup? {
        val root = view.rootView
        val source = find(root) { it.javaClass.name == layoutClass } as? ViewGroup ?: return null
        return visibleChatLayout(source)
    }

    @Synchronized
    private fun hookBefore(method: Member, before: (XC_MethodHook.MethodHookParam) -> Unit): Int {
        if (closed) return 0
        if (!hooked.add(method)) return 1
        return runCatching {
            val handle = HookRegistry.get().hook(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (closed) return
                    runCatching { before(param) }
                        .onFailure { HLog.e("[Hchat:$TAG] 背景更新失败", it) }
                }
            })
            resources.register { HookRegistry.get().unhook(handle) }
            1
        }.getOrElse { hooked.remove(method); HLog.e("[Hchat:$TAG] Hook 安装失败", it); 0 }
    }

    @Synchronized
    private fun hook(method: Member, after: (XC_MethodHook.MethodHookParam) -> Unit): Int {
        if (closed) return 0
        if (!hooked.add(method)) return 1
        return runCatching {
            val handle = HookRegistry.get().hook(method, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (closed) return
                    runCatching { after(param) }
                        .onFailure { HLog.e("[Hchat:$TAG] 布局更新失败", it) }
                }
            })
            resources.register { HookRegistry.get().unhook(handle) }
            1
        }.getOrElse { hooked.remove(method); HLog.e("[Hchat:$TAG] Hook 安装失败", it); 0 }
    }

    private fun scheduleApply(layout: ViewGroup) {
        if (closed) return
        // Inherited ViewGroup lifecycle hooks can receive unrelated page instances.
        if (layout.javaClass.name != layoutClass) return
        val tracker = layoutTrackers.getOrPut(layout) { HeaderLayoutTracker() }
        if (!layout.isAttachedToWindow) return
        val observer = layout.viewTreeObserver
        tracker.preDraw?.let { queued ->
            if (tracker.preDrawObserver === observer && observer.isAlive) return
            tracker.preDrawObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(queued)
            if (observer.isAlive) observer.removeOnPreDrawListener(queued)
            tracker.preDraw = null
            tracker.preDrawObserver = null
        }
        if (!observer.isAlive) return
        val listener = object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val active = !closed && layoutTrackers[layout] === tracker && tracker.preDraw === this
                if (observer.isAlive) observer.removeOnPreDrawListener(this)
                val currentObserver = layout.viewTreeObserver
                if (currentObserver !== observer && currentObserver.isAlive) currentObserver.removeOnPreDrawListener(this)
                if (!active) return true
                tracker.preDraw = null
                tracker.preDrawObserver = null
                if (layout.isAttachedToWindow && layout.isShown) apply(layout) else restore(layout)
                // Reparenting, top inset and capsule creation request another layout.
                // Never expose the old bounds in the same frame as these mutations.
                val pendingLayout = layout.isLayoutRequested || (layout.parent as? View)?.isLayoutRequested == true
                if (pendingLayout && tracker.settlePasses < 3) {
                    tracker.settlePasses++
                    scheduleApply(layout)
                    return false
                }
                tracker.settlePasses = 0
                return true
            }
        }
        tracker.preDraw = listener
        tracker.preDrawObserver = observer
        observer.addOnPreDrawListener(listener)
    }

    private fun disposeLayoutTracker(layout: ViewGroup) {
        presentationWatch.remove(layout)
        layoutTrackers.remove(layout)?.let { tracker ->
            tracker.preDraw?.let { listener ->
                runCatching {
                    tracker.preDrawObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(listener)
                    val current = layout.viewTreeObserver
                    if (current.isAlive) current.removeOnPreDrawListener(listener)
                }
            }
        }
        tipsCardBottoms.remove(layout)
    }

    private fun headerBelongsToLayout(layout: ViewGroup, header: View): Boolean {
        var current: View? = header
        while (current != null) {
            if (current === layout) return true
            current = current.parent as? View
        }
        val state = states[header] ?: return false
        return state.reparented && state.originalParent === layout &&
            layout.parent != null && header.parent === layout.parent
    }

    private fun resolveHeader(layout: ViewGroup): View? {
        val cached = headersByLayout[layout]
        val native = find(layout) { it.javaClass.name == headerClass }
        if (native != null && native !== cached) {
            headersByLayout.remove(layout)
            // A replacement native bar is authoritative. Never reinsert its retired
            // predecessor into the rebuilt layout while releasing our presentation.
            cached?.let { releaseSafely { restoreView(it, reattach = false) } }
            headersByLayout[layout] = native
            return native
        }
        return cached?.takeIf { it.isAttachedToWindow && headerBelongsToLayout(layout, it) }
            ?: native?.also { headersByLayout[layout] = it }
    }

    private fun apply(sourceLayout: ViewGroup) {
        if (closed) return
        drainPendingRestores()
        if (!mountEnabled()) {
            memberStatistics.stop()
            restore(sourceLayout)
            visibleChatLayout(sourceLayout)?.takeIf { it !== sourceLayout }?.let(::restore)
            return
        }
        val layout = visibleChatLayout(sourceLayout) ?: run {
            restore(sourceLayout)
            return
        }
        // Never select an activity's shared ActionBarContainer from rootView.
        val header = resolveHeader(layout) ?: return
        fun named(name: String): View? {
            val id = resourceId(layout, name)
            return if (id != 0) layout.findViewById<View>(id) else null
        }
        val titleId = resourceId(layout, "obn")
        val group = header as? ViewGroup ?: return
        val nativeTitle = if (titleId != 0) header.findViewById<TextView>(titleId) else null
        if (named("bki")?.javaClass?.name != CHATTING_CONTENT_CLASS ||
            named("k52")?.javaClass?.name != "com.tencent.mm.pluginsdk.ui.chat.ChatFooter") {
            // Native menu/content replacement is not a chat exit. Keep owned state;
            // layout/attach and the registered header watch schedule a later repair.
            return
        }
        presentationWatch.bind(layout, group)
        val title = nativeTitle ?: capsule.titleAnchor(group) ?: return
        val floating = isEnabled()
        if (presentationModes[group]?.let { it != floating } == true) {
            statisticsSurface.restore(group)
            restore(layout)
            presentationModes.remove(group)
            scheduleApply(layout)
            return
        }
        presentationModes[group] = floating
        val preferences = livePrefs
        val statistics = memberStatistics.bind(
            group,
            capsule.supportsHost() && statisticsEnabled(),
            preferences.getBoolean(GroupMemberStatisticsRuntime.FRIENDS_ONLY_KEY, false)
        )
        val statisticsColor = if (preferences.contains(GroupMemberStatisticsRuntime.COLOR_KEY)) {
            preferences.getInt(GroupMemberStatisticsRuntime.COLOR_KEY, GroupMemberStatisticsRuntime.DEFAULT_COLOR)
        } else null
        if (!floating) {
            restoreNativeJumpBarPosition(layout)
            statisticsSurface.apply(group, title, statistics, statisticsColor)
            return
        }
        val state = states[header] ?: createState(header) ?: return
        if (isWindowBar(header, layout)) {
            enableWindowOverlay(header, layout)
        } else if ((!state.reparented || header.parent === layout) && !reparentHeader(layout, header, state)) return
        // ss.xml stacks the native bar above bqh. Reparenting removes that bar's
        // height, but fitSystemWindows still leaves a status-bar-sized top pad.
        // Remove that remaining reservation only after the bar is an overlay.
        applyChatTopInset(layout)
        applyChatStatusWrapper(layout)
        // State-area transparency already verified; no first-frame full-tree dump.
        val marginLp = header.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val side = dp(SIDE_MARGIN_DP)
        val left = side
        val right = side
        // Margins belong to the actual parent, which may already consume native insets.
        // Convert the current window target into that parent's padded content coordinates.
        val top = floatingHeaderTopMargin(layout, header.parent as? ViewGroup)
        if (marginLp.leftMargin != left || marginLp.rightMargin != right || marginLp.topMargin != top) {
            marginLp.leftMargin = left
            marginLp.rightMargin = right
            marginLp.topMargin = top
            header.layoutParams = marginLp
        }

        FloatingChatActionBarBackgrounds.claim(header)
        val headerColor = if (preferences.contains(GroupMemberStatisticsRuntime.HEADER_COLOR_KEY)) preferences.getInt(GroupMemberStatisticsRuntime.HEADER_COLOR_KEY, GroupMemberStatisticsRuntime.DEFAULT_HEADER_COLOR) else null
        val split = capsule.apply(group, backgroundTransparency, statisticsSurface.label(group), headerColor, shadowStrength)
        statisticsSurface.apply(group, capsule.titleAnchor(group), statistics, statisticsColor)
        applyHeaderZoneCards(layout, header)
        tipsCardBottoms.remove(layout)
        applyTrackedTipsGroup(layout, header)
        applyContentZoneCards(layout, header)
        applyNativeJumpBarPosition(layout, header)
        // Native menu/title readiness must not select a full-width grey fallback
        // on a verified capsule host. Keep native children until the capsule is ready.
        val legacyCard = capsule.usesLegacyPresentation() && !split
        val tracker = layoutTrackers.getOrPut(layout) { HeaderLayoutTracker() }

        // Only capsule children cast a shadow on split hosts; legacy uses one
        // borderless rounded hardware shadow with the exact same saved strength.
        FloatingChatHeaderShadow.apply(header, if (legacyCard) shadowStrength else 0,
            CORNER_RADIUS_DP * header.resources.displayMetrics.density, clipToOutline = legacyCard)
        val shadowParent = (header.parent as? ViewGroup)?.takeUnless {
            it.javaClass.name == "androidx.appcompat.widget.ActionBarOverlayLayout"
        }
        FloatingChatHeaderShadow.allowOverflow(header, shadowParent, if (legacyCard || split) shadowStrength else 0)
        if (legacyCard) FloatingChatCardVisuals.apply(header, CORNER_RADIUS_DP, transparency = backgroundTransparency, borderless = true)
        applyChatListTopInset(layout, header)
        val headerParent = header.parent as? ViewGroup
        if (headerParent != null && headerParent.getChildAt(headerParent.childCount - 1) !== header) {
            header.bringToFront()
        }

    }

    private fun visibleChatLayout(source: ViewGroup): ViewGroup? {
        if (source.javaClass.name != layoutClass || !source.isAttachedToWindow ||
            !source.isShown || source.width <= 0 || source.height <= 0) return null
        val location = IntArray(2).also(source::getLocationOnScreen)
        val screenWidth = source.resources.displayMetrics.widthPixels
        return source.takeIf { location[0] <= screenWidth && location[0] + source.width >= 0 }
    }

    private fun isWindowBar(header: View, layout: View): Boolean {
        var current = header.parent as? View
        while (current != null && current !== layout) {
            if (current.javaClass.name == "androidx.appcompat.widget.ActionBarOverlayLayout") return true
            current = current.parent as? View
        }
        return false
    }

    private fun enableWindowOverlay(header: View, layout: View) {
        if (closed) return
        var current: View? = header.parent as? View
        while (current != null) {
            val overlay = current
            if (overlay.javaClass.name == "androidx.appcompat.widget.ActionBarOverlayLayout") {
                if (!windowOverlayStates.containsKey(overlay)) {
                    runCatching {
                        val original = overlay.javaClass.getMethod("isInOverlayMode").invoke(overlay) as? Boolean
                            ?: return@runCatching
                        windowOverlayStates[overlay] = original
                        val owners = java.util.Collections.newSetFromMap(WeakHashMap<View, Boolean>())
                        owners.add(layout)
                        windowOverlayOwners[overlay] = owners
                        overlay.javaClass.getMethod("setOverlayMode", Boolean::class.javaPrimitiveType).invoke(overlay, true)
                    }.onFailure { error ->
                        HLog.e("[Hchat:$TAG] Window overlay 启用失败", error)
                        // The setter may mutate before throwing. Keep the snapshot until
                        // rollback succeeds so detach/close can retry a failed restoration.
                        restoreWindowOverlay(overlay)
                    }
                } else {
                    windowOverlayOwners.getOrPut(overlay) { java.util.Collections.newSetFromMap(WeakHashMap<View, Boolean>()) }.add(layout)
                }
                return
            }
            current = overlay.parent as? View
        }
    }
    private fun releaseWindowOverlay(layout: View) {
        val owned = windowOverlayOwners.entries.mapNotNull { (overlay, owners) ->
            owners.remove(layout)
            // WeakHashMap-backed owners discard collected layouts without affecting
            // another live owner (including one attached to a different window).
            if (owners.isEmpty()) overlay to windowOverlayStates[overlay] else null
        }
        owned.forEach { (overlay, _) -> restoreWindowOverlay(overlay) }
    }
    private fun restoreWindowOverlay(overlay: View) {
        val original = windowOverlayStates[overlay] ?: return
        try {
            overlay.javaClass.getMethod("setOverlayMode", Boolean::class.javaPrimitiveType).invoke(overlay, original)
            windowOverlayOwners.remove(overlay)
            windowOverlayStates.remove(overlay)
        } catch (error: Throwable) {
            HLog.e("[Hchat:$TAG] Window overlay 恢复失败", error)
        }
    }
    private fun restoreWindowOverlays() {
        windowOverlayStates.keys.toList().forEach(::restoreWindowOverlay)
    }

    private fun createState(header: View): HeaderState? {
        val parent = header.parent as? ViewGroup ?: return null
        val index = parent.indexOfChild(header)
        if (index < 0) return null
        val params = header.layoutParams ?: return null
        return HeaderState(
            originalParent = parent,
            originalIndex = index,
            originalLayoutParams = copyLayoutParams(params),
            elevation = header.elevation,
            outlineProvider = header.outlineProvider,
            clipToOutline = header.clipToOutline
        ).also { states[header] = it }
    }

    private fun reparentHeader(layout: ViewGroup, header: View, state: HeaderState): Boolean {
        if (header.parent !== layout) {
            if (!reparentFailureReported) {
                reparentFailureReported = true
                HLog.e(
                    "[Hchat:$TAG] 标题栏未重排: parent=${header.parent?.javaClass?.name} " +
                        "layout=${layout.javaClass.name}"
                )
            }
            return false
        }
        val root = layout.parent as? RelativeLayout
        if (root == null) {
            if (!reparentFailureReported) {
                reparentFailureReported = true
                HLog.e("[Hchat:$TAG] 标题栏未重排: 外层不是 RelativeLayout")
            }
            return false
        }
        return runCatching {
            val original = header.layoutParams
            val height = original?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
            val rootLocation = IntArray(2).also(root::getLocationOnScreen)
            val layoutLocation = IntArray(2).also(layout::getLocationOnScreen)
            state.topOffset = layoutLocation[1] + layout.paddingTop - rootLocation[1]
            layout.removeView(header)
            val params = RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)
            params.addRule(RelativeLayout.ALIGN_PARENT_TOP)
            params.leftMargin = 0
            params.rightMargin = 0
            params.topMargin = 0
            root.addView(header, params)
            state.reparented = true

            true
        }.getOrElse {
            HLog.e("[Hchat:$TAG] 标题栏结构重排失败", it)
            false
        }
    }

    private fun applyHeaderZoneCards(layout: ViewGroup, header: View) {
        val hostIndex = (0 until layout.childCount).firstOrNull { index ->
            find(layout.getChildAt(index)) { view ->
                view.javaClass.name == "com.tencent.mm.pluginsdk.ui.chat.ChattingScrollLayout"
            } != null
        } ?: return
        val density = layout.resources.displayMetrics.density
        val side = (SIDE_MARGIN_DP * density).roundToInt()
        val gap = (CARD_GAP_DP * density).roundToInt()
        val state = headerZoneStates.getOrPut(layout) { HeaderZoneState() }
        val headerLocation = IntArray(2).also(header::getLocationOnScreen)
        val layoutLocation = IntArray(2).also(layout::getLocationOnScreen)
        var first = true
        for (index in 0 until hostIndex) {
            val child = layout.getChildAt(index)
            if (child === header || child.visibility != View.VISIBLE) continue
            val lp = child.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            if (!state.originalMargins.containsKey(child)) {
                state.originalMargins[child] = intArrayOf(lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin)
            }
            val top = if (first) (headerLocation[1] + header.height + gap - layoutLocation[1] - layout.paddingTop).coerceAtLeast(0) else gap
            first = false
            if (lp.leftMargin != side || lp.rightMargin != side || lp.topMargin != top) {
                lp.leftMargin = side
                lp.rightMargin = side
                lp.topMargin = top
                child.layoutParams = lp
            }
            FloatingChatCardVisuals.apply(child, CARD_CORNER_RADIUS_DP, transparency = backgroundTransparency)
        }
    }

    private fun applyTrackedTipsGroup(layout: View, header: View) {
        val group = tipsGroups[layout]?.takeIf {
            it.isAttachedToWindow && it.visibility == View.VISIBLE && it.width > 0 && it.height > 0
        }
            ?: tipsGroups.entries.firstOrNull { (_, view) ->
                view.isAttachedToWindow && view.visibility == View.VISIBLE &&
                    view.width > 0 && view.height > 0 && findAncestorLayout(view) === layout
            }?.value
            ?: return
        val headerLocation = IntArray(2).also(header::getLocationOnScreen)
        val groupLocation = IntArray(2).also(group::getLocationOnScreen)
        val base = contentCardTranslations.getOrPut(group) { group.translationY }
        val baseTop = groupLocation[1] - group.translationY.roundToInt() + base.roundToInt()
        val targetTop = headerLocation[1] + header.height + dp(CARD_GAP_DP)
        val translation = base + targetTop - baseTop
        if (group.translationY != translation) group.translationY = translation
        val layoutGroup = layout as? ViewGroup
        if (layoutGroup != null) {
            val layoutLocation = IntArray(2).also(layoutGroup::getLocationOnScreen)
            tipsCardBottoms[layoutGroup] = targetTop - layoutLocation[1] + group.height
        }
        val lp = group.layoutParams as? ViewGroup.MarginLayoutParams
        val side = dp(SIDE_MARGIN_DP)
        if (lp != null && (lp.leftMargin != side || lp.rightMargin != side)) {
            lp.leftMargin = side
            lp.rightMargin = side
            group.layoutParams = lp
        }
        suppressTipsGroupDim(group)
        if (!tipsGroupElevations.containsKey(group)) tipsGroupElevations[group] = group.elevation
        if (group.elevation != 0f) group.elevation = 0f
        styleTipsCardBody(group)
        if (raisedTipsGroups.put(group, true) == null) group.bringToFront()

    }

    private fun suppressTipsGroupDim(group: View) {
        collect(group) { view ->
            if (view === group || view.javaClass.name != "android.view.View") return@collect
            val lp = view.layoutParams ?: return@collect
            if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT ||
                lp.height != ViewGroup.LayoutParams.MATCH_PARENT
            ) return@collect
            if (!tipsDimStates.containsKey(view)) {
                tipsDimStates[view] = TipsDimState(view.visibility, view.alpha, view.background)
            }
            view.visibility = View.GONE
            view.alpha = 0f
            view.background = null
        }
    }

    private fun styleTipsCardBody(group: View) {
        val body = find(group) { it !== group && it is RelativeLayout } ?: return
        if (!tipsCardStates.containsKey(body)) {
            tipsCardStates[body] = TipsCardState(
                body.elevation,
                body.outlineProvider,
                body.clipToOutline,
                body.paddingLeft,
                body.paddingTop,
                body.paddingRight,
                body.paddingBottom
            )
        }
        FloatingChatCardVisuals.apply(body, CARD_CORNER_RADIUS_DP, transparency = backgroundTransparency)
        if (body.outlineProvider !== FloatingTipsCardOutlineProvider) body.outlineProvider = FloatingTipsCardOutlineProvider
        if (!body.clipToOutline) body.clipToOutline = true
        if (body.elevation != 0f) body.elevation = 0f
        val recycler = find(group) { it.javaClass.name == TIPS_RECYCLER_CLASS }
        val recyclerLp = recycler?.layoutParams as? RelativeLayout.LayoutParams
        if (recycler != null && recyclerLp != null) {
            if (!tipsRecyclerBackgrounds.containsKey(recycler)) {
                tipsRecyclerBackgrounds[recycler] = recycler.background
            }
            if (recycler.background != null) recycler.background = null
            val recyclerGroup = recycler as? ViewGroup
            if (recyclerGroup != null) {
                for (index in 0 until recyclerGroup.childCount) {
                    clearTipsItemBackground(recyclerGroup.getChildAt(index))
                }
            }
            if (!tipsRecyclerMargins.containsKey(recycler)) {
                tipsRecyclerRules[recycler] = recyclerLp.rules.copyOf()
            }
            if (!tipsRecyclerMargins.containsKey(recycler)) {
                tipsRecyclerMargins[recycler] = intArrayOf(
                    recyclerLp.leftMargin,
                    recyclerLp.topMargin,
                    recyclerLp.rightMargin,
                    recyclerLp.bottomMargin
                )
            }
            var layoutChanged = false
            val rules = tipsRecyclerRules[recycler]
            if (rules != null && recyclerLp.rules.withIndex().any { (verb, anchor) ->
                    anchor != if (verb == RelativeLayout.CENTER_VERTICAL) RelativeLayout.TRUE else 0
                }) {
                for (verb in recyclerLp.rules.indices) recyclerLp.removeRule(verb)
                recyclerLp.addRule(RelativeLayout.CENTER_VERTICAL)
                layoutChanged = true
            }
            val originalMargins = tipsRecyclerMargins[recycler]
            if (originalMargins != null && originalMargins[1] != originalMargins[3] &&
                (recyclerLp.topMargin != (originalMargins[1] + originalMargins[3]) / 2 ||
                    recyclerLp.bottomMargin != (originalMargins[1] + originalMargins[3]) / 2)) {
                val vertical = (originalMargins[1] + originalMargins[3]) / 2
                recyclerLp.topMargin = vertical
                recyclerLp.bottomMargin = vertical
                layoutChanged = true
            }
            if (layoutChanged) recycler.layoutParams = recyclerLp
        }
        val original = tipsCardStates[body]
        if (original != null && original.paddingTop != original.paddingBottom) {
            val vertical = (original.paddingTop + original.paddingBottom) / 2
            if (body.paddingLeft != original.paddingLeft || body.paddingTop != vertical ||
                body.paddingRight != original.paddingRight || body.paddingBottom != vertical) {
                body.setPadding(original.paddingLeft, vertical, original.paddingRight, vertical)
            }
        }
    }

    private fun clearTipsItemBackground(item: View) {
        if (item.background != null && !tipsContentBackgrounds.containsKey(item)) {
            tipsContentBackgrounds[item] = item.background
            item.background = null
        }
        val group = item as? ViewGroup ?: return
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index)
            if (child is TextView || child.javaClass.name == WE_IMAGE_VIEW_CLASS) continue
            if (child.background != null && !tipsContentBackgrounds.containsKey(child)) {
                tipsContentBackgrounds[child] = child.background
                child.background = null
            }
        }
    }

    private fun findVisibleChatContent(layout: View, header: View): ViewGroup? {
        val id = resourceId(layout, "bki")
        return (if (id != 0) layout.findViewById<View>(id) else null)?.takeIf {
            it.javaClass.name == CHATTING_CONTENT_CLASS && it.isShown
        } as? ViewGroup
    }
    private fun applyChatListTopInset(layout: ViewGroup, header: View) {
        // Wait for post-reparent bounds. Reuse the resolved list on later layout changes.
        if (layout.isLayoutRequested || header.isLayoutRequested) return
        val saved = chatListPaddings[layout]
        val list = saved?.first ?: run {
            val content = findVisibleChatContent(layout, header) ?: return
            // 8.0.78 ss.xml has MMChattingListView (bm6); prefer its inner scrolling child when present.
            val container = find(content) { it.javaClass.name == CHATTING_LIST_CLASS } as? ViewGroup
            (container?.let { find(it) { v -> (v.javaClass.name == CHATTING_RECYCLER_CLASS || v.javaClass.name == CHATTING_SCROLL_RECYCLER_CLASS) } }
                ?: find(content) { (it.javaClass.name == CHATTING_RECYCLER_CLASS || it.javaClass.name == CHATTING_SCROLL_RECYCLER_CLASS) }
                ?: container) as? ViewGroup
                ?: return
        }
        val original = saved?.second ?: list.paddingTop.also { chatListPaddings[layout] = list to it }
        val headerLocation = IntArray(2).also(header::getLocationOnScreen)
        val listLocation = IntArray(2).also(list::getLocationOnScreen)
        val targetTop = maxOf(original, headerLocation[1] + header.height + dp(CARD_GAP_DP) - listLocation[1])
        if (list.paddingTop != targetTop) list.setPadding(list.paddingLeft, targetTop, list.paddingRight, list.paddingBottom)
    }
    private fun restoreChatListTopInset(layout: ViewGroup) {
        val (list, top) = chatListPaddings.remove(layout) ?: return
        if (list.paddingTop != top) list.setPadding(list.paddingLeft, top, list.paddingRight, list.paddingBottom)
    }
    private fun collect(root: View, visitor: (View) -> Unit) {
        visitor(root)
        val group = root as? ViewGroup ?: return
        for (index in 0 until group.childCount) collect(group.getChildAt(index), visitor)
    }

    private fun applyContentZoneCards(layout: View, header: View) {
        val content = findVisibleChatContent(layout, header) ?: return
        val density = layout.resources.displayMetrics.density
        val gap = (CARD_GAP_DP * density).roundToInt()
        val contentLocation = IntArray(2).also(content::getLocationOnScreen)
        val headerLocation = IntArray(2).also(header::getLocationOnScreen)
        val targetTop = (headerLocation[1] - contentLocation[1] + header.height + gap).coerceAtLeast(0)
        var nextTop = targetTop
        for (index in 0 until content.childCount) {
            val child = content.getChildAt(index)
            if (isNativeJumpBar(child)) continue
            if (child.visibility != View.VISIBLE || child.height <= 0 || !isFloatingContentCard(child, content)) continue
            val baseTranslation = contentCardTranslations.getOrPut(child) { child.translationY }
            val currentTop = child.top + baseTranslation.roundToInt()
            val delta = nextTop - currentTop
            val targetTranslation = baseTranslation + delta
            if (child.translationY != targetTranslation) child.translationY = targetTranslation
            FloatingChatCardVisuals.apply(child, CARD_CORNER_RADIUS_DP, transparency = backgroundTransparency)
            nextTop += child.height + gap
        }
        val layoutGroup = layout as? ViewGroup
        val layoutLocation = IntArray(2).also(layout::getLocationOnScreen)
        val tipsBottomInContent = layoutGroup?.let { tipsCardBottoms[it] }
            ?.let { it + layoutLocation[1] - contentLocation[1] + gap }
        for (index in 0 until content.childCount) {
            val child = content.getChildAt(index)
            // Native bm4 is not part of this card stack. Its separate bounded
            // header clearance must never depend on notice/file card heights.
            if (isNativeJumpBar(child)) continue
            if (!isNewMessageChip(child)) continue
            if (!isTopNewMessageChip(child)) {
                // WeChat reuses this native View for bottom/new-message state; never
                // carry the old top-history offset into that native placement.
                newMessageChipPosition.restore(child)
                continue
            }
            val chipTop = maxOf(nextTop, tipsBottomInContent ?: 0)
            newMessageChipPosition.place(child, content, chipTop)
            nextTop = chipTop + child.height + gap
        }
    }

    private fun applyNativeJumpBarPosition(layout: View, header: View) {
        val content = findVisibleChatContent(layout, header)
        val id = content?.let { resourceId(it, "bm4") } ?: 0
        // Only direct native content children; never scan message rows for a lookalike.
        val bar = if (content != null && id != 0) (0 until content.childCount)
            .asSequence().map(content::getChildAt).firstOrNull { it.id == id } else null
        val previous = nativeJumpBars[layout]?.get()
        if (previous !== bar) {
            previous?.let(nativeJumpBarPosition::restore)
            nativeJumpBars.remove(layout)
        }
        if (content == null || bar == null) return
        val params = bar.layoutParams as? FrameLayout.LayoutParams
        if (bar.visibility != View.VISIBLE || params == null ||
            params.gravity and android.view.Gravity.VERTICAL_GRAVITY_MASK != android.view.Gravity.TOP) {
            nativeJumpBarPosition.restore(bar)
            nativeJumpBars.remove(layout)
            return
        }
        nativeJumpBars[layout] = java.lang.ref.WeakReference(bar)
        // Statistics/capsule changes can request a second layout. Release bottom/hidden
        // states above immediately, but wait for final bounds before measuring top ones.
        if (layout.isLayoutRequested || header.isLayoutRequested || content.isLayoutRequested ||
            bar.isLayoutRequested || header.height <= 0 || content.height <= 0 || bar.height <= 0) return
        val contentLocation = IntArray(2).also(content::getLocationOnScreen)
        val headerLocation = IntArray(2).also(header::getLocationOnScreen)
        val gap = (CARD_GAP_DP * layout.resources.displayMetrics.density).roundToInt()
        val minimumTop = maxOf(content.paddingTop,
            headerLocation[1] + header.height + gap - contentLocation[1])
        nativeJumpBarPosition.placeBelow(bar, content, minimumTop)
    }

    private fun restoreNativeJumpBarPosition(layout: View) {
        nativeJumpBars.remove(layout)?.get()?.let(nativeJumpBarPosition::restore)
    }

    private fun isTopNewMessageChip(view: View): Boolean {
        if (view.visibility != View.VISIBLE || !isNewMessageChip(view)) return false
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return false
        return lp.gravity and android.view.Gravity.VERTICAL_GRAVITY_MASK == android.view.Gravity.TOP
    }

    private fun isNewMessageChip(view: View): Boolean {
        val group = view as? LinearLayout ?: return false
        var hasText = false
        var hasIcon = false
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index)
            if (child is TextView) hasText = true
            if (child.javaClass.name == WE_IMAGE_VIEW_CLASS) hasIcon = true
        }
        return hasText && hasIcon
    }

    /** The native @me/history/unread tongue is one View in ss.xml, not a floating card. */
    private fun isNativeJumpBar(view: View): Boolean {
        val id = resourceId(view, "bm4")
        return id != 0 && view.id == id
    }

    private fun isFloatingContentCard(view: View, content: ViewGroup): Boolean {
        // Keep this exclusion here too: alternate native child shapes must not hit the generic fallback.
        if (isNativeJumpBar(view)) return false
        if (view.javaClass.name == CHATTING_SCROLL_LAYOUT_CLASS) return false
        if (view.javaClass.name == TIPS_BAR_GROUP_CLASS && tipsGroups.containsValue(view)) return false
        if (view.javaClass.name == "android.view.ViewStub") return false
        if (view.height >= content.height / 2 || view.width <= 0 || view.height <= 0) return false
        if (find(view) { it.javaClass.name == CHATTING_SCROLL_LAYOUT_CLASS } != null) return false
        if (isNewMessageChip(view)) return false
        val name = view.javaClass.name
        if (name == TIPS_BAR_GROUP_CLASS || name.contains("Tips", true) ||
            name.contains("Notice", true) || name.contains("File", true)
        ) return true
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return false
        val vertical = lp.gravity and android.view.Gravity.VERTICAL_GRAVITY_MASK
        return lp.height == ViewGroup.LayoutParams.WRAP_CONTENT || vertical == android.view.Gravity.TOP
    }

    private fun applyChatTopInset(layout: ViewGroup) {
        if (!chatTopPaddings.containsKey(layout)) chatTopPaddings[layout] = layout.paddingTop
        // Insets may be dispatched again after rotation/keyboard changes. Retain
        // the latest nonzero native value for restoration, without accumulating it.
        if (layout.paddingTop != 0) {
            chatTopPaddings[layout] = layout.paddingTop
            layout.setPadding(layout.paddingLeft, 0, layout.paddingRight, layout.paddingBottom)
        }
    }
    private fun restoreChatTopInset(layout: ViewGroup) {
        val originalTop = chatTopPaddings.remove(layout) ?: return
        if (layout.paddingTop == 0 && originalTop != 0) {
            layout.setPadding(layout.paddingLeft, originalTop, layout.paddingRight, layout.paddingBottom)
        }
    }
    private fun applyChatStatusWrapper(layout: ViewGroup) {
        var current: View? = layout
        var wrapper: View? = null
        while (current != null) {
            if (current.javaClass.name == STATUS_WRAPPER_CLASS) {
                wrapper = current
                break
            }
            current = current.parent as? View
        }
        val target = wrapper ?: return
        statusWrappersByLayout[layout] = target
        if (!statusWrapperBackgrounds.containsKey(target)) {
            statusWrapperBackgrounds[target] = target.background
            statusWrapperColors[target] = readStatusBarColor(target)
        }
        val clearStatus = target.background != null || initializedStatusWrappers[target] != true
        if (target.background != null) target.background = null
        if (clearStatus) invokeStatusBarColor(target, Color.TRANSPARENT)
        if (initializedStatusWrappers[target] != true) {
            initializedStatusWrappers[target] = true

        }
    }

    private fun findStatusBarMethod(view: View, name: String): Method? {
        var type: Class<*>? = view.javaClass
        while (type != null) {
            type.declaredMethods.firstOrNull {
                it.name == name && it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))
            }?.let {
                it.isAccessible = true
                return it
            }
            type = type.superclass
        }
        return null
    }

    private fun hasStatusBarMethod(view: View, name: String): Boolean =
        findStatusBarMethod(view, name) != null

    private fun readStatusBarColor(view: View): Int? =
        (view.background as? android.graphics.drawable.ColorDrawable)?.color

    private fun invokeStatusBarColor(view: View, color: Int) {
        runCatching {
            findStatusBarMethod(view, "setStatusBarBackgroundColor")?.invoke(view, color)
            findStatusBarMethod(view, "setStatusBarColor")?.invoke(view, color)
        }
    }

    private fun restoreChatStatusWrapper(layout: ViewGroup) {
        val wrapper = statusWrappersByLayout.remove(layout)
            ?: statusWrapperBackgrounds.keys.firstOrNull { saved ->
            var current: View? = layout
            while (current != null) {
                if (current === saved) return@firstOrNull true
                current = current.parent as? View
            }
            false
        } ?: return
        wrapper.background = statusWrapperBackgrounds.remove(wrapper)
        statusWrapperColors.remove(wrapper)?.let { originalColor ->
            if (originalColor != null) invokeStatusBarColor(wrapper, originalColor)
        }
    }

    private fun restore(layout: ViewGroup) {
        presentationWatch.remove(layout)
        releaseSafely { restoreNativeJumpBarPosition(layout) }
        releaseSafely { restoreNewMessageChipPositions(layout) }
        releaseSafely { restoreChatListTopInset(layout) }
        releaseSafely { restoreChatTopInset(layout) }
        releaseSafely { restoreChatStatusWrapper(layout) }
        headersByLayout.remove(layout)?.let { header -> releaseSafely { restoreView(header) } }
        headerZoneStates.remove(layout)?.originalMargins?.forEach { (view, margins) ->
            releaseSafely {
                val lp = view.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null) {
                    lp.leftMargin = margins[0]; lp.topMargin = margins[1]
                    lp.rightMargin = margins[2]; lp.bottomMargin = margins[3]
                    view.layoutParams = lp
                }
            }
            releaseSafely { FloatingChatCardVisuals.restore(view) }
        }
        releaseWindowOverlay(layout)
    }
    private fun restoreNewMessageChipPositions(layout: ViewGroup) {
        val contentId = resourceId(layout, "bki")
        val content = if (contentId != 0) layout.findViewById<View>(contentId) as? ViewGroup else null
        if (content?.javaClass?.name == CHATTING_CONTENT_CLASS) {
            newMessageChipPosition.restoreChildren(content)
        }
    }

    private fun restoreView(view: View, reattach: Boolean = true) {
        (view as? ViewGroup)?.let { statisticsSurface.restore(it); presentationModes.remove(it) }
        releaseSafely { (view as? ViewGroup)?.let(capsule::restore) }
        releaseSafely { FloatingChatActionBarBackgrounds.restore(view) }
        releaseSafely { FloatingChatHeaderShadow.restore(view) }
        releaseSafely { FloatingChatHeaderShadow.releaseOverflow(view) }
        val state = states.remove(view) ?: return
        releaseSafely {
            if (state.reparented) {
                (view.parent as? ViewGroup)?.removeView(view)
                if (reattach) state.originalParent.addView(
                    view,
                    state.originalIndex.coerceAtMost(state.originalParent.childCount),
                    copyLayoutParams(state.originalLayoutParams)
                )
            } else if (reattach) {
                view.layoutParams = copyLayoutParams(state.originalLayoutParams)
            }
        }
        releaseSafely { view.elevation = state.elevation }
        releaseSafely { view.outlineProvider = state.outlineProvider }
        releaseSafely { view.clipToOutline = state.clipToOutline }
        releaseSafely { FloatingChatCardVisuals.restore(view) }
        releaseSafely { view.invalidateOutline() }
    }
    private fun releaseSafely(action: () -> Unit) {
        try { action() } catch (error: Throwable) {
            runCatching { HLog.e("[Hchat:$TAG] 恢复标题栏资源失败", error) }
        }
    }
    private fun <K, V> releaseEntries(map: MutableMap<K, V>, restore: (K, V) -> Unit) {
        val entries = map.entries.map { it.key to it.value }
        entries.forEach { (key, value) -> releaseSafely { restore(key, value) } }
        map.clear()
    }
    @Synchronized
    fun destroy() {
        if (closed) return
        closed = true
        resources.close()
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) memberStatistics.close()
        hooked.clear()
        installed = false
        releaseSafely { livePrefs.unregisterOnSharedPreferenceChangeListener(liveListener) }
        releaseSafely { configHandler.removeCallbacksAndMessages(null) }
        synchronized(pendingRestores) { pendingRestores.add(this); hasPendingRestores = true }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) drainPendingRestores()
        else configHandler.post { drainPendingRestores() }
    }
    private fun restoreOwnedViews() {
        releaseSafely { presentationWatch.close() }
        releaseSafely { memberStatistics.close() }
        releaseSafely { statisticsSurface.clear() }
        presentationModes.clear()
        releaseSafely { capsule.destroy() }
        chatTopPaddings.keys.toList().forEach { view -> releaseSafely { restoreChatTopInset(view) } }
        chatTopPaddings.clear()
        states.keys.toList().forEach { view -> releaseSafely { restoreView(view) } }
        states.clear()
        releaseEntries(headerZoneStates) { _, state ->
            state.originalMargins.forEach { (view, margins) ->
                releaseSafely {
                    val lp = view.layoutParams as? ViewGroup.MarginLayoutParams
                    if (lp != null) {
                        lp.leftMargin = margins[0]; lp.topMargin = margins[1]
                        lp.rightMargin = margins[2]; lp.bottomMargin = margins[3]
                        view.layoutParams = lp
                    }
                }
                releaseSafely { FloatingChatCardVisuals.restore(view) }
            }
        }
        releaseEntries(statusWrapperBackgrounds) { view, background -> view.background = background }
        releaseEntries(statusWrapperColors) { view, color -> if (color != null) invokeStatusBarColor(view, color) }
        statusWrappersByLayout.clear()
        headersByLayout.clear()
        releaseSafely { newMessageChipPosition.restoreAll() }
        releaseSafely { nativeJumpBarPosition.restoreAll() }
        nativeJumpBars.clear()
        releaseEntries(contentCardTranslations) { view, translation ->
            releaseSafely { view.translationY = translation }
            releaseSafely { FloatingChatCardVisuals.restore(view) }
        }
        chatListPaddings.keys.toList().forEach { view -> releaseSafely { restoreChatListTopInset(view) } }
        chatListPaddings.clear()
        releaseEntries(tipsCardStates) { view, state ->
            view.elevation = state.elevation
            view.outlineProvider = state.outlineProvider
            view.clipToOutline = state.clipToOutline
            view.setPadding(state.paddingLeft, state.paddingTop, state.paddingRight, state.paddingBottom)
            FloatingChatCardVisuals.restore(view)
            view.invalidateOutline()
        }
        releaseEntries(tipsDimStates) { view, state ->
            view.visibility = state.visibility
            view.alpha = state.alpha
            view.background = state.background
        }
        releaseEntries(tipsGroupElevations) { view, elevation -> view.elevation = elevation }
        releaseEntries(tipsRecyclerMargins) { view, margins ->
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                lp.leftMargin = margins[0]; lp.topMargin = margins[1]
                lp.rightMargin = margins[2]; lp.bottomMargin = margins[3]
                view.layoutParams = lp
            }
        }
        releaseEntries(tipsRecyclerRules) { view, rules ->
            val lp = view.layoutParams as? RelativeLayout.LayoutParams
            if (lp != null) {
                for (verb in lp.rules.indices) lp.removeRule(verb)
                rules.forEachIndexed { verb, anchor -> if (anchor != 0) lp.addRule(verb, anchor) }
                view.layoutParams = lp
            }
        }
        releaseEntries(tipsRecyclerBackgrounds) { view, background -> view.background = background }
        releaseEntries(tipsContentBackgrounds) { view, background -> view.background = background }
        releaseEntries(layoutTrackers) { layout, tracker ->
            tracker.preDraw?.let { listener ->
                tracker.preDrawObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(listener)
                val observer = layout.viewTreeObserver
                if (observer.isAlive) observer.removeOnPreDrawListener(listener)
            }
        }
        tipsCardBottoms.clear()
        releaseEntries(tipsAttachListeners) { view, listener -> view.removeOnAttachStateChangeListener(listener) }
        releaseEntries(tipsLayoutListeners) { view, listener -> view.removeOnLayoutChangeListener(listener) }
        tipsGroups.clear()
        raisedTipsGroups.clear()
        restoreWindowOverlays()
        initializedStatusWrappers.clear()
        resourceIds.clear()
    }
    private fun statusBarInset(layout: View): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0
        return layout.rootWindowInsets?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0
    }

    private fun floatingHeaderTopMargin(layout: View, parent: ViewGroup?): Int {
        val parentView = parent ?: layout
        val rootView = parentView.rootView
        // Treat a present root insets object with zero status inset as consumed, not stale.
        val inset = if (rootView.rootWindowInsets != null) statusBarInset(rootView) else statusBarInset(layout)
        val rootLocation = IntArray(2).also(rootView::getLocationOnScreen)
        val parentLocation = IntArray(2).also(parentView::getLocationOnScreen)
        val targetScreenTop = rootLocation[1] + inset + dp(TOP_GAP_DP)
        return (targetScreenTop - parentLocation[1] - parentView.paddingTop + parentView.scrollY).coerceAtLeast(0)
    }

    private fun statisticsEnabled() = livePrefs.getBoolean(GroupMemberStatisticsRuntime.KEY, false)
    private fun mountEnabled() = isEnabled() || (capsule.supportsHost() && statisticsEnabled())
    private fun isEnabled() = context.configStore().getGlobalBoolean("${FloatingChatHeaderFeature.ID}_enabled", false)
    private fun dp(value: Int) = (value * context.hostContext().resources.displayMetrics.density).roundToInt()
    private fun isNativeListSurface(view: View): Boolean {
        if (view is android.widget.AbsListView) return true
        var type: Class<*>? = view.javaClass
        while (type != null) {
            if (type.name.contains("RecyclerView")) return true
            type = type.superclass
        }
        return false
    }
    private fun find(root: View, predicate: (View) -> Boolean): View? {
        if (predicate(root)) return root
        // Header, input and notice containers are not message row descendants.
        // Resolve the scrolling child itself before stopping at its native boundary.
        if (isNativeListSurface(root)) return null
        val group = root as? ViewGroup ?: return null
        for (index in 0 until group.childCount) {
            find(group.getChildAt(index), predicate)?.let { return it }
        }
        return null
    }
    private fun copyLayoutParams(params: ViewGroup.LayoutParams): ViewGroup.LayoutParams =
        when (params) {
            is RelativeLayout.LayoutParams -> RelativeLayout.LayoutParams(params)
            is ViewGroup.MarginLayoutParams -> ViewGroup.MarginLayoutParams(params)
            else -> ViewGroup.LayoutParams(params)
        }

    private data class HeaderLayoutTracker(

        var settlePasses: Int = 0,
        var preDraw: android.view.ViewTreeObserver.OnPreDrawListener? = null,
        var preDrawObserver: android.view.ViewTreeObserver? = null
    )

    private data class TipsCardState(
        val elevation: Float,
        val outlineProvider: ViewOutlineProvider?,
        val clipToOutline: Boolean,
        val paddingLeft: Int,
        val paddingTop: Int,
        val paddingRight: Int,
        val paddingBottom: Int
    )

    private data class TipsDimState(
        val visibility: Int,
        val alpha: Float,
        val background: Drawable?
    )

    private data class HeaderZoneState(
        val originalMargins: MutableMap<View, IntArray> = WeakHashMap()
    )

    private data class HeaderState(
        val originalParent: ViewGroup,
        val originalIndex: Int,
        val originalLayoutParams: ViewGroup.LayoutParams,
        val elevation: Float = 0f,
        val outlineProvider: ViewOutlineProvider?,
        val clipToOutline: Boolean,
        var topOffset: Int = 0,
        var reparented: Boolean = false
    )
    private object FloatingTipsCardOutlineProvider : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(
                0,
                0,
                view.width,
                view.height.coerceAtLeast(1),
                CARD_CORNER_RADIUS_DP * view.resources.displayMetrics.density
            )
        }
    }

    companion object {
        // Main-thread UI mutations drain retired generations before taking a new
        // snapshot. A delayed old destroy therefore cannot restore over a new UI.
        private val pendingRestores = LinkedHashSet<HeaderRuntime>()
        @Volatile private var hasPendingRestores = false
        private fun drainPendingRestores() {
            if (!hasPendingRestores) return
            val retired = synchronized(pendingRestores) {
                pendingRestores.toList().also { pendingRestores.clear(); hasPendingRestores = false }
            }
            retired.forEach { runtime -> runtime.releaseSafely { runtime.restoreOwnedViews() } }
        }
        private const val TAG = "悬浮标题栏"
        private const val SIDE_MARGIN_DP = 12
        private const val TOP_GAP_DP = 4
        private const val CARD_GAP_DP = 8
        private const val CARD_CORNER_RADIUS_DP = 24
        private const val CHATTING_CONTENT_CLASS = "com.tencent.mm.pluginsdk.ui.chat.ChattingContent"
        private const val CHATTING_LIST_CLASS = "com.tencent.mm.ui.chatting.view.MMChattingListView"
        private const val CHATTING_SCROLL_RECYCLER_CLASS = "com.tencent.mm.pluginsdk.ui.tools.ScrollControlRecyclerView"
        private const val CHATTING_RECYCLER_CLASS = "com.tencent.mm.pluginsdk.ui.tools.ChattingRecyclerView"
        private const val STATUS_WRAPPER_CLASS = "com.tencent.mm.ui.widget.EdgeToEdgeWrapperLayout"
        private const val TIPS_BAR_GROUP_CLASS = "com.tencent.mm.ui.tipsbar.ChatTipsBarGroup"
        private const val TIPS_RECYCLER_CLASS = "com.tencent.mm.view.recyclerview.MaxHeightWxRecyclerView"
        private const val WE_IMAGE_VIEW_CLASS = "com.tencent.mm.ui.widget.imageview.WeImageView"
        private const val CHATTING_SCROLL_LAYOUT_CLASS = "com.tencent.mm.pluginsdk.ui.chat.ChattingScrollLayout"
        private const val CORNER_RADIUS_DP = 24
    }
}
