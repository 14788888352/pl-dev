package t.mma.hooks.items.conversationlistbeauty

import android.content.Context
import android.content.ComponentCallbacks
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.callbacks.XCallback
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import t.mma.dexkit.DexMethodCache
import t.mma.event.Events
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.ui.WeChatLifecycleApi
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.items.monetengine.MonetSurfaces
import t.mma.hooks.items.monetengine.SurfaceColors
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

class ConversationListBeautyFeature : BaseFeature() {
    private var runtime: ConversationListBeautyRuntime? = null
    private var installation: DexInstallScheduler.Installation? = null

    override fun featureId(): String = ConversationListBeautySettings.ID

    override fun name(): String = "美化对话列表"

    // The feature's own preferences control presentation; keep its runtime
    // installed so changing them does not depend on the generic legacy toggle.
    override fun isEnabled(context: FeatureContext): Boolean = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(ConversationListBeautySettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        val installed = ConversationListBeautyRuntime(context)
        runtime = installed
        val ticket = DexInstallScheduler.installation(
            ConversationListBeautySettings.ID,
            name(),
            stage = DexInstallScheduler.Stage.BRIDGE
        )
        installation = ticket
        trackResource {
            ticket.close()
            installed.destroy()
            if (runtime === installed) runtime = null
            if (installation === ticket) installation = null
        }
        if (!installed.install(allowDexSearch = false)) {
            ticket.schedule { runtime?.install(allowDexSearch = true) == true }
        }
        subscribe(Events.DexReady::class.java) {
            ticket.schedule { runtime?.install(allowDexSearch = true) == true }
        }
    }

    override fun onFeatureDestroy(context: FeatureContext) {
        installation?.close()
        installation = null
        runtime?.destroy()
        runtime = null
    }
}

private class ConversationListBeautyRuntime(
    private val context: FeatureContext
) {
    private companion object {
        const val TAG = "[Hchat:ConversationListBeauty]"
        const val METHOD_CACHE_PREFS = "Hchat_conversation_list_beauty_method_cache"
        const val CACHE_BIND = "conversation_bind_8080_v1"
        const val CACHE_HOLDER = "conversation_holder_8080_v1"
        const val ADAPTER_BASE = "com.tencent.mm.view.recyclerview.WxRecyclerAdapter"
        const val TITLE_ANCHOR = "nickname_tv"
        const val TITLE_ANCHOR_ALT = "kbq"
        const val SUBTITLE_ANCHOR = "last_msg_tv"
        const val SUBTITLE_ANCHOR_ALT = "ht5"
        const val TIME_ANCHOR = "update_time_tv"
        const val TIME_ANCHOR_ALT = "otg"
        const val MAX_TEXT_DEPTH = 12
        const val MARGIN_DP = 6f
        const val VERTICAL_MARGIN_DP = 3f
        const val PADDING_DP = 8f
    }

    private val prefs = HchatStorage.preferences(
        context.hostContext(),
        ConversationListBeautySettings.PREFS_NAME
    )
    private val hostContext = context.hostContext().applicationContext ?: context.hostContext()
    private val methodPrefs = DexMethodCache.prefs(context.hostContext(), METHOD_CACHE_PREFS)
    private val main = Handler(Looper.getMainLooper())
    private val hooks = ArrayList<XC_MethodHook.Unhook>()
    private val holderRows = Collections.synchronizedMap(
        WeakHashMap<Any, WeakReference<View>>()
    )
    private val trackedRows = Collections.synchronizedMap(
        WeakHashMap<View, Int>()
    )
    private val pendingRows = Collections.synchronizedMap(
        WeakHashMap<View, Boolean>()
    )
    private val styledRows = Collections.synchronizedMap(
        WeakHashMap<View, RowState>()
    )
    private val resourceNameCache = HashMap<Int, String?>()
    private var profile: ConversationListBeautyHostProfile? = null
    private var installed = false
    private var unsupported = false
    @Volatile private var destroyed = false
    private var unsupportedLogged = false
    private var componentCallbacksRegistered = false
    private var lifecycleSubscription: WeChatLifecycleApi.Subscription? = null

    private val configurationCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            main.post { refreshTrackedRows() }
        }

        override fun onLowMemory() = Unit
    }

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == ConversationListBeautySettings.KEY_ENABLE ||
            key == ConversationListBeautySettings.KEY_ISLAND ||
            key == ConversationListBeautySettings.KEY_UNREAD_HIGHLIGHT ||
            key == ConversationListBeautySettings.KEY_DIVIDER
        ) {
            main.post { refreshTrackedRows() }
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        componentCallbacksRegistered = runCatching {
            hostContext.registerComponentCallbacks(configurationCallbacks)
            true
        }.onFailure { HLog.e("$TAG 配置变化监听注册失败", it) }
            .getOrDefault(false)
        lifecycleSubscription = WeChatApis.lifecycle()?.subscribe { event ->
            if (event.isResume()) main.post { refreshTrackedRows() }
        }
    }

    /**
     * Install only after the exact 8.0.80/3220 profile and the modern binding
     * method pair have both been verified.  A missing/ambiguous entry returns
     * false so the shared scheduler can retry after DexKit warm-up; unknown
     * host versions are terminal for this runtime and remain fail-closed.
     */
    @Synchronized
    fun install(allowDexSearch: Boolean): Boolean {
        if (destroyed || installed || unsupported) return true
        val host = context.hostContext()
        val info = runCatching { host.packageManager.getPackageInfo(host.packageName, 0) }
            .getOrElse {
                logUnsupported("读取微信版本失败", it)
                unsupported = true
                return true
            }
        @Suppress("DEPRECATION")
        val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        val versionName = info.versionName.orEmpty()
        val verified = ConversationListBeautyHostProfile.from(
            versionName,
            versionCode,
            context.hostClassLoader()
        )
        if (verified == null) {
            logUnsupported("未核验微信版本，保持关闭: $versionName/$versionCode")
            unsupported = true
            return true
        }
        profile = verified
        val runtimeKey = DexMethodCache.runtimeKey(host, context.hostClassLoader())
        val methods = locateBinding(verified, runtimeKey, allowDexSearch)
        if (methods == null) return false
        if (!installHooks(methods, verified)) {
            clearHooks()
            return false
        }
        installed = true
        main.post { refreshTrackedRows() }
        HLog.i("$TAG 已挂接 ${verified.versionName}/${verified.versionCode} 首页会话绑定")
        return true
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        runCatching { lifecycleSubscription?.unsubscribe() }
        lifecycleSubscription = null
        if (componentCallbacksRegistered) {
            runCatching { hostContext.unregisterComponentCallbacks(configurationCallbacks) }
            componentCallbacksRegistered = false
        }
        main.removeCallbacksAndMessages(null)
        synchronized(styledRows) {
            styledRows.keys.toList().forEach(::restoreRow)
            styledRows.clear()
        }
        synchronized(trackedRows) { trackedRows.clear() }
        synchronized(pendingRows) { pendingRows.clear() }
        synchronized(holderRows) { holderRows.clear() }
        clearHooks()
        profile = null
        installed = false
    }

    private fun locateBinding(
        hostProfile: ConversationListBeautyHostProfile,
        runtimeKey: String,
        allowDexSearch: Boolean
    ): BindingMethods? {
        val cachedBind = DexMethodCache.load(
            methodPrefs,
            runtimeKey,
            context.hostClassLoader(),
            CACHE_BIND
        )?.takeIf { isBindingMethod(it, hostProfile) }
        val cachedHolder = DexMethodCache.load(
            methodPrefs,
            runtimeKey,
            context.hostClassLoader(),
            CACHE_HOLDER
        )?.takeIf { cachedBind != null && isHolderMethod(it, cachedBind.parameterTypes[1]) }
        if (cachedBind != null && cachedHolder != null) {
            return BindingMethods(cachedHolder, cachedBind)
        }
        DexMethodCache.clear(methodPrefs, runtimeKey, CACHE_BIND)
        DexMethodCache.clear(methodPrefs, runtimeKey, CACHE_HOLDER)
        if (!allowDexSearch) return null

        val candidates = runCatching {
            context.dexKitManager().withCurrentBridge { bridge ->
                bridge.findMethod(
                    FindMethod().apply {
                        matcher(MethodMatcher().apply {
                            usingStrings(listOf("[getView] position=", "handleShowTipCnt"))
                        })
                    }
                ).asSequence()
                    .mapNotNull { data ->
                        runCatching { data.getMethodInstance(context.hostClassLoader()) }.getOrNull()
                    }
                    .filter { isBindingMethod(it, hostProfile) }
                    .distinctBy { ConversationListBeautyHostProfile.descriptor(it) }
                    .toList()
            }
        }.getOrElse {
            HLog.e("$TAG 定位 8.0.80 首页会话绑定入口失败", it)
            return null
        }
        val bind = candidates.singleOrNull()
        if (bind == null) {
            HLog.e(
                "$TAG 8.0.80 首页会话绑定入口不唯一，保持关闭: count=${candidates.size} " +
                    "methods=${candidates.joinToString { ConversationListBeautyHostProfile.descriptor(it) }}"
            )
            return null
        }
        val holderCandidates = KavaReflector.declaredMethods(bind.declaringClass)
            .filter { isHolderMethod(it, bind.parameterTypes[1]) }
        val holder = holderCandidates.singleOrNull()
        if (holder == null) {
            HLog.e(
                "$TAG 8.0.80 首页会话 Holder 初始化入口不唯一，保持关闭: " +
                    "class=${bind.declaringClass.name} count=${holderCandidates.size}"
            )
            return null
        }
        DexMethodCache.save(methodPrefs, runtimeKey, CACHE_BIND, bind)
        DexMethodCache.save(methodPrefs, runtimeKey, CACHE_HOLDER, holder)
        return BindingMethods(holder, bind)
    }

    private fun isBindingMethod(
        method: Method,
        hostProfile: ConversationListBeautyHostProfile
    ): Boolean {
        val types = method.parameterTypes
        val ownerPackage = method.declaringClass.name.substringBeforeLast('.', "")
        val adapterBase = KavaReflector.loadClass(ADAPTER_BASE, context.hostClassLoader()) ?: return false
        return !Modifier.isStatic(method.modifiers) &&
            !Modifier.isAbstract(method.modifiers) &&
            method.returnType == Void.TYPE &&
            types.size == 4 &&
            types[0] == Integer.TYPE &&
            types[1].name.substringBeforeLast('.', "") == ownerPackage &&
            types[2].name.substringBeforeLast('.', "") == ownerPackage &&
            types[3] == hostProfile.rowClass &&
            adapterBase.isAssignableFrom(method.declaringClass)
    }

    private fun isHolderMethod(method: Method, holderClass: Class<*>): Boolean {
        val types = method.parameterTypes
        return !Modifier.isStatic(method.modifiers) &&
            !Modifier.isAbstract(method.modifiers) &&
            method.returnType == Void.TYPE &&
            types.contentEquals(arrayOf(holderClass, View::class.java))
    }

    private fun installHooks(
        methods: BindingMethods,
        hostProfile: ConversationListBeautyHostProfile
    ): Boolean {
        return runCatching {
            hooks += HookRegistry.get().hook(
                methods.holder,
                object : XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (destroyed || param.hasThrowable()) return
                        val holder = param.args?.getOrNull(0) ?: return
                        val row = param.args?.getOrNull(1) as? View ?: return
                        holderRows[holder] = WeakReference(row)
                    }
                }
            )
            hooks += HookRegistry.get().hook(
                methods.bind,
                object : XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val holder = param.args?.getOrNull(1) ?: return
                        rowFor(holder)?.let(::restoreRow)
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (destroyed || param.hasThrowable()) return
                        val holder = param.args?.getOrNull(1) ?: return
                        val row = rowFor(holder) ?: return
                        val item = param.args?.getOrNull(3)
                        if (!hostProfile.rowClass.isInstance(item)) return
                        val unread = readUnread(hostProfile, item)
                        trackedRows[row] = unread ?: 0
                        if (isHomepageConversationRow(row, hostProfile)) {
                            applyRow(row, unread ?: 0)
                        } else {
                            scheduleHomepageApply(row, unread ?: 0, hostProfile)
                        }
                    }
                }
            )
            true
        }.getOrElse {
            HLog.e("$TAG 安装 8.0.80 首页会话绑定 Hook 失败", it)
            false
        }
    }

    private fun rowFor(holder: Any): View? {
        holderRows[holder]?.get()?.let { return it }
        // RecyclerView.ViewHolder.itemView is the only fallback allowed here.
        val row = KavaReflector.readField(holder, "itemView") as? View ?: return null
        holderRows[holder] = WeakReference(row)
        return row
    }

    private fun readUnread(hostProfile: ConversationListBeautyHostProfile, item: Any?): Int? {
        if (item == null || !hostProfile.rowClass.isInstance(item)) return null
        return (KavaReflector.readField(hostProfile.unreadField, item) as? Number)
            ?.toInt()
            ?.coerceAtLeast(0)
    }

    private fun refreshTrackedRows() {
        if (destroyed) return
        val rows = synchronized(trackedRows) { trackedRows.entries.map { it.key to it.value } }
        rows.forEach { (row, unread) ->
            restoreRow(row)
            val hostProfile = profile
            if (row.isAttachedToWindow && hostProfile != null && isHomepageConversationRow(row, hostProfile)) {
                applyRow(row, unread)
            }
        }
    }

    private fun scheduleHomepageApply(
        row: View,
        unread: Int,
        hostProfile: ConversationListBeautyHostProfile
    ) {
        synchronized(pendingRows) {
            if (pendingRows.containsKey(row)) return
            pendingRows[row] = true
        }
        row.post {
            synchronized(pendingRows) { pendingRows.remove(row) }
            if (destroyed || trackedRows[row] != unread) return@post
            if (isHomepageConversationRow(row, hostProfile)) applyRow(row, unread)
        }
    }

    private fun isHomepageConversationRow(
        row: View,
        hostProfile: ConversationListBeautyHostProfile
    ): Boolean {
        var current: View? = row
        repeat(MAX_TEXT_DEPTH) {
            if (current?.javaClass?.name == hostProfile.conversationRecyclerClass.name) return true
            current = current?.parent as? View
        }
        return false
    }

    private fun applyRow(row: View, unreadCount: Int) {
        if (destroyed) return
        val hostProfile = profile ?: return
        if (!isHomepageConversationRow(row, hostProfile)) return
        val config = readConfig()
        if (!config.enabled || (!config.island && !config.unreadHighlight && !config.divider)) return
        restoreRow(row)
        val state = RowState(
            originalBackground = row.background,
            originalForeground = row.foreground,
            originalPaddingLeft = row.paddingLeft,
            originalPaddingTop = row.paddingTop,
            originalPaddingRight = row.paddingRight,
            originalPaddingBottom = row.paddingBottom,
            originalLayoutParams = row.layoutParams as? ViewGroup.MarginLayoutParams
        )
        val unread = config.unreadHighlight && unreadCount > 0
        val night = (row.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val monet = MonetSurfaces.current(night)
        if (config.island) {
            val background = islandBackground(row.context, unread, night, monet)
            row.background = background
            state.appliedBackground = background
            val pad = dp(row.context, PADDING_DP)
            row.setPadding(
                state.originalPaddingLeft + pad,
                state.originalPaddingTop,
                state.originalPaddingRight + pad,
                state.originalPaddingBottom
            )
            state.appliedPadding = intArrayOf(row.paddingLeft, row.paddingTop, row.paddingRight, row.paddingBottom)
            state.originalLayoutParams?.let { params ->
                val left = dp(row.context, MARGIN_DP)
                val vertical = dp(row.context, VERTICAL_MARGIN_DP)
                params.setMargins(left, vertical, left, vertical)
                state.appliedMargins = intArrayOf(params.leftMargin, params.topMargin, params.rightMargin, params.bottomMargin)
                row.requestLayout()
            }
        } else if (unread && monet != null) {
            val tint = (monet.primary and 0x00ffffff) or (if (night) 0x24000000 else 0x14000000)
            val background = LayerDrawable(arrayOf(state.originalBackground ?: ColorDrawable(), ColorDrawable(tint)))
            row.background = background
            state.appliedBackground = background
        }
        if (unread) {
            findConversationTextViews(row).forEach { textView ->
                val original = textView.typeface
                val applied = Typeface.create(original ?: Typeface.DEFAULT, Typeface.BOLD)
                textView.typeface = applied
                state.textStates += TextState(textView, original, applied)
            }
        }
        if (config.divider) {
            val dividerColor = monet?.divider ?: if (night) 0x28ffffff else 0x18000000
            val divider = ConversationListBeautyDividerDrawable(row.context, dividerColor)
            val current = state.originalForeground
            val foreground = if (current == null) {
                divider
            } else {
                LayerDrawable(arrayOf(current, divider))
            }
            row.foreground = foreground
            state.appliedForeground = foreground
        }
        if (state.appliedBackground != null || state.appliedForeground != null ||
            state.appliedPadding != null || state.appliedMargins != null || state.textStates.isNotEmpty()
        ) {
            styledRows[row] = state
        }
    }

    private fun restoreRow(row: View) {
        val state = synchronized(styledRows) { styledRows.remove(row) } ?: return
        if (state.appliedBackground != null && row.background === state.appliedBackground) {
            row.background = state.originalBackground
        }
        if (state.appliedForeground != null && row.foreground === state.appliedForeground) {
            row.foreground = state.originalForeground
        }
        state.appliedPadding?.let { applied ->
            if (row.paddingLeft == applied[0] && row.paddingTop == applied[1] &&
                row.paddingRight == applied[2] && row.paddingBottom == applied[3]
            ) {
                row.setPadding(
                    state.originalPaddingLeft,
                    state.originalPaddingTop,
                    state.originalPaddingRight,
                    state.originalPaddingBottom
                )
            }
        }
        val params = state.originalLayoutParams
        val margins = state.appliedMargins
        if (params != null && margins != null && row.layoutParams === params &&
            params.leftMargin == margins[0] && params.topMargin == margins[1] &&
            params.rightMargin == margins[2] && params.bottomMargin == margins[3]
        ) {
            params.setMargins(
                state.originalLeftMargin,
                state.originalTopMargin,
                state.originalRightMargin,
                state.originalBottomMargin
            )
            row.requestLayout()
        }
        state.textStates.forEach { text ->
            if (text.textView.typeface === text.appliedTypeface || text.textView.typeface == text.appliedTypeface) {
                text.textView.typeface = text.originalTypeface
            }
        }
    }

    private fun findConversationTextViews(row: View): List<TextView> {
        val result = ArrayList<TextView>(3)
        fun visit(view: View, depth: Int) {
            if (depth > MAX_TEXT_DEPTH || view.visibility != View.VISIBLE) return
            if (view is TextView && resourceAnchor(view) in TEXT_ANCHORS) {
                result += view
                return
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) visit(view.getChildAt(index), depth + 1)
            }
        }
        visit(row, 0)
        return result.distinctBy { it }
    }

    private fun resourceAnchor(view: View): String? {
        val id = view.id
        if (id == View.NO_ID) return (view.tag as? String)
        synchronized(resourceNameCache) {
            if (resourceNameCache.containsKey(id)) return resourceNameCache[id]
        }
        val name = runCatching { view.resources.getResourceEntryName(id) }.getOrNull()
        synchronized(resourceNameCache) { resourceNameCache[id] = name }
        return name
    }

    private fun islandBackground(context: Context, unread: Boolean, night: Boolean, monet: SurfaceColors?): Drawable {
        val card = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, 18f).toFloat()
            setColor(
                when {
                    monet != null -> if (unread) monet.primaryContainer else monet.surface
                    night && unread -> 0xff42272c.toInt()
                    night -> 0xff2a2c30.toInt()
                    unread -> 0xfffff0f0.toInt()
                    else -> 0xfff7f8fa.toInt()
                }
            )
            if (unread) {
                setStroke(dp(context, 1f), monet?.primary ?: if (night) 0xffb75a67.toInt() else 0xffe58b96.toInt())
            }
        }
        // Only paint behind this row's corners; the host owns the list background and its animations.
        return if (monet == null) card else LayerDrawable(arrayOf(ColorDrawable(monet.page), card))
    }

    private fun readConfig(): BeautyConfig = BeautyConfig(
        enabled = prefs.getBoolean(
            ConversationListBeautySettings.KEY_ENABLE,
            ConversationListBeautySettings.DEFAULT_ENABLE
        ),
        island = prefs.getBoolean(
            ConversationListBeautySettings.KEY_ISLAND,
            ConversationListBeautySettings.DEFAULT_ISLAND
        ),
        unreadHighlight = prefs.getBoolean(
            ConversationListBeautySettings.KEY_UNREAD_HIGHLIGHT,
            ConversationListBeautySettings.DEFAULT_UNREAD_HIGHLIGHT
        ),
        divider = prefs.getBoolean(
            ConversationListBeautySettings.KEY_DIVIDER,
            ConversationListBeautySettings.DEFAULT_DIVIDER
        )
    )

    private fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt().coerceAtLeast(1)

    private fun clearHooks() {
        val snapshot = hooks.toList()
        hooks.clear()
        snapshot.forEach { handle -> runCatching { HookRegistry.get().unhook(handle) } }
    }

    private fun logUnsupported(reason: String, error: Throwable? = null) {
        if (unsupportedLogged) return
        unsupportedLogged = true
        if (error == null) HLog.w("$TAG $reason") else HLog.e("$TAG $reason", error)
    }

    private data class BindingMethods(val holder: Method, val bind: Method)

    private data class BeautyConfig(
        val enabled: Boolean,
        val island: Boolean,
        val unreadHighlight: Boolean,
        val divider: Boolean
    )

    private data class TextState(
        val textView: TextView,
        val originalTypeface: Typeface?,
        val appliedTypeface: Typeface
    )

    private class RowState(
        val originalBackground: Drawable?,
        val originalForeground: Drawable?,
        val originalPaddingLeft: Int,
        val originalPaddingTop: Int,
        val originalPaddingRight: Int,
        val originalPaddingBottom: Int,
        val originalLayoutParams: ViewGroup.MarginLayoutParams?
    ) {
        var appliedBackground: Drawable? = null
        var appliedForeground: Drawable? = null
        var appliedPadding: IntArray? = null
        var appliedMargins: IntArray? = null
        val textStates = ArrayList<TextState>(3)
        val originalLeftMargin: Int = originalLayoutParams?.leftMargin ?: 0
        val originalTopMargin: Int = originalLayoutParams?.topMargin ?: 0
        val originalRightMargin: Int = originalLayoutParams?.rightMargin ?: 0
        val originalBottomMargin: Int = originalLayoutParams?.bottomMargin ?: 0
    }

    private class ConversationListBeautyDividerDrawable(context: Context, dividerColor: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = dividerColor
            style = Paint.Style.FILL
        }
        private val height = (context.resources.displayMetrics.density + 0.5f).toInt().coerceAtLeast(1)

        override fun draw(canvas: Canvas) {
            val bottom = bounds.bottom.toFloat()
            canvas.drawRect(bounds.left.toFloat(), bottom - height, bounds.right.toFloat(), bottom, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha.coerceIn(0, 255)
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Drawable opacity is not used by the divider")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private val TEXT_ANCHORS = setOf(
        TITLE_ANCHOR,
        TITLE_ANCHOR_ALT,
        SUBTITLE_ANCHOR,
        SUBTITLE_ANCHOR_ALT,
        TIME_ANCHOR,
        TIME_ANCHOR_ALT
    )
}
