// Navigation UI and pager behavior adapted from WeKit e09e52aa (1970), GPL-3.0.
package t.mma.hooks.items.custombottombar
import t.mma.utils.HLog

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import de.robv.android.xposed.XC_MethodHook
import t.mma.dexkit.DexMethodCache
import t.mma.event.Events
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.preferences.HchatStorage
import t.mma.ui.miuix.EmbeddedComposeOwnerInstaller
import t.mma.ui.miuix.EmbeddedComposeRuntime
import t.mma.utils.KavaReflector
import t.mma.dexkit.DexKitBridgeManager
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import android.animation.Animator
import android.content.Intent
import android.view.KeyEvent
import android.widget.AbsListView
import android.widget.Toast
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.view.children
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import kotlin.math.abs

class CustomBottomBarFeature : BaseFeature() {
    override fun featureId(): String = ID
    override fun name(): String = "自定义底栏"
    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(CustomBottomBarSettingsProvider())
        registerSettingsProvider(FloatingBottomBarSettingsProvider())
    }
    override fun onFeatureInstall(context: FeatureContext) {
        val owner = obtainRuntime(context)

        currentOwner = WeakReference(owner)
        trackResource { owner.destroy() }
        val chatPage = WeChatApis.chatPage()
        trackSubscription(chatPage?.subscribe { owner.onChatPageChanged(it.isEnter) })
        owner.onChatPageChanged(chatPage?.isInChatPage == true)
        val installation = DexInstallScheduler.installation(ID, name())
        trackResource { installation.close() }
        val schedule = {
            installation.schedule {
                val installed = owner.install(allowDexSearch = true)
                if (installed) owner.refreshCurrentActivity()
                installed
            }
        }
        if (!owner.install(allowDexSearch = false)) schedule()
        owner.refreshCurrentActivity()
        subscribe(Events.DexReady::class.java) { schedule() }
    }
    companion object {
        const val ID = "custom_bottom_bar"
        const val FLOATING_BOTTOM_BAR_TAG = "Hchat:FloatingBottomBar"

        @Volatile private var currentOwner = WeakReference<CustomBottomBarRuntime>(null)

        internal fun touchStateFor(bar: ViewGroup): FloatingBottomBarTouchState? =
            (bar.tag as? FloatingBottomBarTouchState) ?: currentOwner.get()?.touchStateFor(bar)

        internal fun openEditor(activity: Activity) {
            val owner = currentOwner.get()
            if (owner == null || !owner.requestEditor(activity)) {
                Toast.makeText(activity, "底栏尚未就绪，请返回微信首页重试", Toast.LENGTH_SHORT).show()
            }
        }
        private val earlyRuntimes = Collections.synchronizedMap(
            WeakHashMap<ClassLoader, CustomBottomBarRuntime>()
        )

        private val retired = linkedSetOf<CustomBottomBarRuntime>()
        private val cleanupHandler = Handler(Looper.getMainLooper())
        private val cleanup = Runnable { drainRetired() }
        internal fun retire(owner: CustomBottomBarRuntime) {
            synchronized(earlyRuntimes) { retired.add(owner) }
            if (Looper.myLooper() == Looper.getMainLooper()) drainRetired()
            else { cleanupHandler.removeCallbacks(cleanup); cleanupHandler.post(cleanup) }
        }
        internal fun drainRetired() {
            check(Looper.myLooper() == Looper.getMainLooper())
            val owners = synchronized(earlyRuntimes) { retired.toList().also { retired.clear() } }
            owners.forEach { owner ->
                try { owner.cleanupMain() } catch (error: Throwable) {
                    try { logFeatureError("底栏主线程清理失败", error) } catch (_: Throwable) { }
                }
            }
        }
        @JvmStatic
        fun installEarly(context: Context, classLoader: ClassLoader?): Boolean {
            if (classLoader == null) return false
            if (Looper.myLooper() == Looper.getMainLooper()) drainRetired()
            val runtime = synchronized(earlyRuntimes) {
                check(retired.size < 8) { "Bottom bar cleanup backlog full" }
                check(earlyRuntimes.containsKey(classLoader) || earlyRuntimes.size < 8) { "Bottom bar early owner cap reached" }
                earlyRuntimes[classLoader] ?: CustomBottomBarRuntime(
                    context,
                    classLoader,
                    null,
                    ::logFeatureError
                ).also { earlyRuntimes[classLoader] = it }
            }
            currentOwner = WeakReference(runtime)
            return runtime.install(allowDexSearch = false)
        }

        @JvmStatic
        fun destroyEarlyRuntimes() {
            val owners = synchronized(earlyRuntimes) {
                earlyRuntimes.values.toList().also { earlyRuntimes.clear() }
            }
            owners.forEach { owner ->
                try { owner.destroy() } catch (error: Throwable) {
                    try { logFeatureError("早期底栏释放失败", error) } catch (_: Throwable) { }
                }
            }
        }
        private fun obtainRuntime(context: FeatureContext): CustomBottomBarRuntime {
            if (Looper.myLooper() == Looper.getMainLooper()) drainRetired()
            val owner = synchronized(earlyRuntimes) {
                check(retired.size < 8) { "Bottom bar cleanup backlog full" }
                earlyRuntimes.remove(context.hostClassLoader())
            }
                ?: CustomBottomBarRuntime(context, ::logFeatureError)
            owner.attachDexKit(context)
            return owner
        }
        private fun logFeatureError(message: String, throwable: Throwable?) {
            HLog.e("[Hchat:自定义底栏] $message", throwable)
        }
    }
}

internal class CustomBottomBarRuntime(
    private val hostContext: Context,
    private val hostClassLoader: ClassLoader,
    private var dexKitManager: DexKitBridgeManager?,
    private val logger: (String, Throwable?) -> Unit
) {
    constructor(context: FeatureContext, logger: (String, Throwable?) -> Unit) : this(
        context.hostContext(),
        context.hostClassLoader(),
        context.dexKitManager(),
        logger
    )

    @Volatile private var closed = false
    private val lifecycleLock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val pendingMain = linkedSetOf<MainTask>()
    private inner class MainTask(var action: (() -> Unit)?) : Runnable {
        override fun run() {
            CustomBottomBarFeature.drainRetired()
            val work = synchronized(lifecycleLock) {
                pendingMain.remove(this)
                val work = if (closed) null else action
                action = null
                work
            }
            if (work != null) safely(work)
        }
    }
    private fun runOnMain(delay: Long = 0L, action: () -> Unit) {
        val task = synchronized(lifecycleLock) {
            if (closed || pendingMain.size >= 64) return
            MainTask(action).also { pendingMain.add(it) }
        }
        if (delay == 0L && Looper.myLooper() == Looper.getMainLooper()) task.run()
        else synchronized(lifecycleLock) {
            if (closed || !main.postDelayed(task, delay)) {
                pendingMain.remove(task)
                task.action = null
            }
        }
    }
    private val ownedHooks = linkedMapOf<java.lang.reflect.Member, XC_MethodHook.Unhook>()
    private fun safely(action: () -> Unit) {
        try { action() } catch (error: Throwable) {
            try { logger("底栏资源释放失败", error) } catch (_: Throwable) { }
        }
    }
    @Synchronized
    private fun hookOwned(method: java.lang.reflect.Member, callback: XC_MethodHook) {
        if (closed || ownedHooks.containsKey(method)) return
        ownedHooks[method] = HookRegistry.get().hook(method, callback)
    }
    private val customPrefs = HchatStorage.preferences(hostContext, CustomBottomBarSettings.PREFS_NAME)
    private val floatingPrefs = HchatStorage.preferences(hostContext, FloatingBottomBarSettings.PREFS_NAME)
    private val methodPrefs = DexMethodCache.prefs(hostContext, METHOD_CACHE_PREFS)

    private var writingPreferences = false
    private val customPreferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (!writingPreferences) runOnMain { refreshKnownViews() }
    }
    private val floatingPreferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (!writingPreferences) runOnMain { refreshKnownViews() }
    }
    @Volatile private var lastLauncherActivity = WeakReference<Activity>(null)
    @Volatile private var changeTabMethod: Method? = null
    @Volatile private var mappingReady = false
    private val active = mutableStateOf(NavBarPrefs.enabled(customPrefs, floatingPrefs))
    val enabled: Boolean get() = active.value
    private val stock = NavBarConfig(NavBarStyle.NATIVE, NavIconStyle.NATIVE, NavLabelMode.ICON_AND_TEXT,
        NAV_TABS.indices.toList(), NAV_TABS.indices.toSet(), setOf(TAB_HOME, TAB_CONTACTS, TAB_DISCOVER),
        autoHide = false, blurRadius = 0, gravityHighlight = false, scalePercent = 100, animatePageChange = false)
    private val mutableConfigState = mutableStateOf(if (enabled) NavBarPrefs.load(customPrefs, floatingPrefs) else stock)
    val configState: State<NavBarConfig> get() = mutableConfigState
    val config: NavBarConfig get() = mutableConfigState.value

    /**
     * Logical tabs currently backing the pager positions. Follows [NavBarConfig.visibleTabs],
     * but only changes together with the adapter notification in [applyPageSet].
     */
    var pagerTabs: List<Int> = NAV_TABS.indices.toList()
        private set

    val unreadCountState = mutableIntStateOf(0)
    val finderUnreadCountState = mutableIntStateOf(0)
    val showFinderDotState = mutableStateOf(false)
    val contactUnreadCountState = mutableIntStateOf(0)

    // Always follow the host's Recent page, regardless of the scroll auto-hide setting.
    val recentPageHiddenState = mutableStateOf(false)
    var chatVisible = WeChatApis.chatPage()?.isInChatPage == true
        private set

    fun onChatPageChanged(visible: Boolean) = runOnMain {
        chatVisible = visible
        liveSessions().forEach { it.updateChatVisibility() }
    }

    // True while the bar should be hidden by the conversation-list scroll auto-hide.
    val barScrollHiddenState = mutableStateOf(false)

    private val sessions = mutableListOf<NavBarSession>()
    fun touchStateFor(bar: ViewGroup) = sessions.firstOrNull { it.bottomTab === bar }?.touchState
    private val focusAlphaStates = WeakHashMap<View, MutableIntState>()

    private val IDENTITY_TABS = NAV_TABS.indices.toList()
    // Newly attached pagers stay on their stock mapping until their first notification.
    private val managedAdapters = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private var pendingEditor = false
    private var remapPager: ViewGroup? = null
    private var animateNextPageChange = false
    private var allowLogicalTabCount = false
    private var pageSetChanging = false

    fun logFailure(message: String, error: Throwable) = logger(message, error)

    private fun liveSessions(): List<NavBarSession> {
        sessions.filter { it.activity.isDestroyed }.forEach(::releaseSession)
        return sessions.toList()
    }

    private fun releaseSession(session: NavBarSession) {
        sessions.remove(session)
        managedAdapters.remove(session.tabsAdapter)
        safely { session.destroy() }
    }

    private fun sessionFor(tabsAdapter: Any?) = sessions.firstOrNull { it.tabsAdapter === tabsAdapter }
    private fun sessionForActivity(activity: Activity) = sessions.firstOrNull { it.activity === activity }

    fun unregisterFocusAlpha(icon: View) { focusAlphaStates.remove(icon) }
    fun registerFocusAlpha(icon: View, state: MutableIntState) {
        focusAlphaStates[icon] = state
    }

    fun setEnabled(value: Boolean) {
        if (closed || value == enabled) return
        val saved = NavBarPrefs.load(customPrefs, floatingPrefs)
        editPreferences {
            NavBarPrefs.save(customPrefs, saved)
            customPrefs.edit().putBoolean(CustomBottomBarSettings.KEY_ENABLE, value).apply()
            floatingPrefs.edit().putBoolean(FloatingBottomBarSettings.KEY_ENABLE, false).apply()
        }
        refreshKnownViews()
    }

    fun updateConfig(transform: NavBarConfig.() -> NavBarConfig) {
        if (closed || !enabled) return
        val next = config.transform().normalized()
        if (next == config) return
        if (next.visibleTabs != pagerTabs && !canChangePages()) {
            Toast.makeText(hostContext, "当前版本的页面管理尚未就绪", Toast.LENGTH_SHORT).show()
            return
        }
        safely {
            applyConfiguration(next)
            editPreferences { NavBarPrefs.save(customPrefs, next) }
        }
    }

    private inline fun editPreferences(action: () -> Unit) {
        writingPreferences = true
        try { action() } finally { writingPreferences = false }
    }

    private fun refreshKnownViews() {
        if (closed) return
        active.value = NavBarPrefs.enabled(customPrefs, floatingPrefs)
        val next = if (enabled) NavBarPrefs.load(customPrefs, floatingPrefs) else stock
        if (next != config || pagerTabs != next.visibleTabs) applyConfiguration(next)
        if (enabled) refreshCurrentActivity() else onEditorRemoved()
    }

    fun onEditorRemoved() {
        if (!enabled) liveSessions().filter { it.editor == null }.forEach(::releaseSession)
    }

    private fun canChangePages() = mappingReady && sessions.all { it.supportsMapping }

    private fun applyConfiguration(request: NavBarConfig) {
        val old = config
        val new = if (request.visibleTabs != pagerTabs && !canChangePages()) {
            request.copy(order = old.order, enabledTabs = old.enabledTabs)
        } else request
        if (new.visibleTabs != pagerTabs) applyPageSet(new.visibleTabs)
        if (new.style != old.style || new.autoHide != old.autoHide) resetScrollTracking()
        mutableConfigState.value = new
        liveSessions().forEach { session -> session.safely { session.applyConfig(old, new) } }
    }

    private fun applyPageSet(tabs: List<Int>) {
        val hosts = liveSessions().filter { it.tabsAdapter in managedAdapters }
        val previous = pagerTabs
        hosts.forEach { it.switchAwayFrom(previous, tabs) }
        pagerTabs = tabs
        pageSetChanging = true
        try {
            hosts.forEach { it.syncPager() }
        } catch (error: Throwable) {
            pagerTabs = previous
            hosts.forEach { host -> safely { host.syncPager() } }
            throw error
        } finally {
            pageSetChanging = false
        }
    }

    fun changeTab(mainTabUI: Any, tab: Int) {
        KavaReflector.invokeOrThrow(changeTabMethod, mainTabUI, tab)
    }
    private fun resetScrollTracking() {
        barScrollHiddenState.value = false
        scrollUpdated = false
        scrollingManually = false
        dragSawDownward = false
    }

    init {
        try {
            customPrefs.registerOnSharedPreferenceChangeListener(customPreferenceListener)
            floatingPrefs.registerOnSharedPreferenceChangeListener(floatingPreferenceListener)
        } catch (error: Throwable) {
            safely { customPrefs.unregisterOnSharedPreferenceChangeListener(customPreferenceListener) }
            safely { floatingPrefs.unregisterOnSharedPreferenceChangeListener(floatingPreferenceListener) }
            throw error
        }
    }

    @Synchronized
    fun attachDexKit(context: FeatureContext) {
        if (closed) return
        dexKitManager = context.dexKitManager()
    }

    @Synchronized
    fun destroy() {
        if (closed) return
        closed = true
        dexKitManager = null
        val hooks = ownedHooks.values.toList()
        ownedHooks.clear()
        hooks.forEach { hook -> safely { HookRegistry.get().unhook(hook) } }
        safely { customPrefs.unregisterOnSharedPreferenceChangeListener(customPreferenceListener) }
        safely { floatingPrefs.unregisterOnSharedPreferenceChangeListener(floatingPreferenceListener) }
        synchronized(lifecycleLock) {
            pendingMain.forEach { it.action = null }
            pendingMain.clear()
            main.removeCallbacksAndMessages(null)
        }
        CustomBottomBarFeature.retire(this)
    }

    internal fun cleanupMain() {
        check(Looper.myLooper() == Looper.getMainLooper())
        pendingEditor = false
        lastLauncherActivity.clear()
        if (pagerTabs != IDENTITY_TABS) safely { applyPageSet(IDENTITY_TABS) }
        sessions.toList().forEach(::releaseSession)
        managedAdapters.clear()
        focusAlphaStates.clear()
        remapPager = null
    }

    private fun hook(
        method: Method?, before: (MethodHookParam.() -> Unit)? = null, after: (MethodHookParam.() -> Unit)? = null,
    ) {
        if (method == null) return
        hookOwned(method, object : XC_MethodHook(100) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!closed && before != null && Looper.myLooper() == Looper.getMainLooper()) safely { before(param) }
            }
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!closed && after != null && Looper.myLooper() == Looper.getMainLooper()) safely { after(param) }
            }
        })
    }

    private fun hostClass(name: String) = KavaReflector.loadClass(name, hostClassLoader)
    private fun method(type: Class<*>?, name: String, vararg params: Class<*>) =
        KavaReflector.findMethodRecursive(type, name, *params)

    val frostedMethod: Method? by lazy {
        KavaReflector.declaredMethods(hostClass(FROSTED_CONTENT_VIEW_CLASS)).singleOrNull {
            it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers) &&
                (it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType, Integer.TYPE, Float::class.javaPrimitiveType)) ||
                    it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType, Integer.TYPE)))
        }
    }

    @Synchronized
    fun install(allowDexSearch: Boolean): Boolean {
        if (closed) return false
        val launcher = hostClass(LAUNCHER_UI_CLASS) ?: return false
        val create = locateMainTabCreateMethod(allowDexSearch)
        hook(create, after = {
            recentPageHiddenState.value = false
            findActivity(thisObject)?.let { activity -> attachSession(activity, thisObject) }
        })
        hook(KavaReflector.findMethod(launcher, "onResume"), after = { applyFromActivity(thisObject as Activity) })
        hook(KavaReflector.findMethod(launcher, "onDestroy"), before = {
            sessionForActivity(thisObject as Activity)?.let(::releaseSession)
            if (lastLauncherActivity.get() === thisObject) lastLauncherActivity.clear()
        })
        hook(KavaReflector.findMethod(launcher, "onBackPressed"), before = {
            if (sessionForActivity(thisObject as Activity)?.editor?.onBack() == true) result = null
        })
        hook(KavaReflector.findMethod(launcher, "dispatchKeyEvent", KeyEvent::class.java), before = {
            val event = args[0] as? KeyEvent ?: return@hook
            val editor = sessionForActivity(thisObject as Activity)?.editor ?: return@hook
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) editor.onBack()
                result = true
            }
        })
        hook(method(hostClass("com.tencent.mm.ui.TabIconView"), "setFocusAlpha", Integer.TYPE), after = {
            focusAlphaStates[thisObject as View]?.intValue = args[0] as Int
        })
        hook(frostedMethod, before = {
            if (config.style != NavBarStyle.NATIVE && sessions.any { it.viewPager === (thisObject as View).parent }) args[0] = false
        })
        val allResolved = installDynamicHooks(allowDexSearch)
        return create != null && (allResolved || allowDexSearch)
    }
    fun refreshCurrentActivity() {
        if (closed) return
        val current = WeChatApis.currentActivity()?.currentActivity()
        val target = current?.takeIf(::isLauncherActivity) ?: lastLauncherActivity.get()
        if (target == null || target.isFinishing || target.isDestroyed) return
        if (target.window?.decorView == null) return
        val reference = WeakReference(target)
        runOnMain { applyFromActivity(reference.get()) }
    }

    private fun isLauncherActivity(activity: Activity) = activity.javaClass.name == LAUNCHER_UI_CLASS

    fun requestEditor(activity: Activity): Boolean {
        if (closed || activity.isDestroyed || activity.isFinishing) return false
        pendingEditor = true
        return try {
            if (isLauncherActivity(activity)) {
                applyFromActivity(activity)
            } else {
                activity.startActivity(Intent().setClassName(activity.packageName, LAUNCHER_UI_CLASS)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            true
        } catch (error: Throwable) {
            pendingEditor = false
            logFailure("打开微信主页底栏设置失败", error)
            false
        }
    }

    private fun applyFromActivity(activity: Activity?) {
        if (activity == null || closed || activity.isDestroyed || activity.isFinishing || !isLauncherActivity(activity)) return
        lastLauncherActivity = WeakReference(activity)
        if (!enabled && !pendingEditor) return
        chatVisible = WeChatApis.chatPage()?.isInChatPage == true
        val getter = KavaReflector.declaredMethods(activity.javaClass).singleOrNull {
            it.returnType.name == MAIN_TAB_UI_CLASS && it.parameterCount == 0 && !Modifier.isStatic(it.modifiers)
        }
        val mainTabUI = KavaReflector.invoke(getter, activity) ?: sessionForActivity(activity)?.mainTabUI
        if (mainTabUI != null) attachSession(activity, mainTabUI)
        if (pendingEditor) {
            val target = WeakReference(activity)
            runOnMain(320L) {
                if (pendingEditor && lastLauncherActivity.get() === target.get()) {
                    pendingEditor = false
                    Toast.makeText(hostContext, "未找到微信底栏，请回到微信主页后重试", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun attachSession(activity: Activity, mainTabUI: Any) {
        if (closed || (!enabled && !pendingEditor) || activity.isDestroyed || activity.isFinishing) return
        val pager = KavaReflector.readField(mainTabUI, "mViewPager") as? ViewGroup ?: return
        val adapter = KavaReflector.readField(mainTabUI, "mTabsAdapter") ?: return
        val bar = (pager.parent as? ViewGroup)?.children?.firstOrNull { it.javaClass.name == BOTTOM_TAB_CLASS } as? ViewGroup ?: return
        val existing = sessionForActivity(activity)
        if (existing != null && (existing.viewPager !== pager || existing.tabsAdapter !== adapter || existing.bottomTab !== bar)) {
            releaseSession(existing)
        }
        val session = sessionForActivity(activity) ?: NavBarSession(this, activity, mainTabUI, pager, adapter, bar)
            .also { sessions.add(it) }
        lastLauncherActivity = WeakReference(activity)
        if (mappingReady && session.supportsMapping && managedAdapters.add(adapter) && pagerTabs != IDENTITY_TABS) {
            pageSetChanging = true
            try {
                session.syncPager()
            } catch (error: Throwable) {
                managedAdapters.remove(adapter)
                releaseSession(session)
                throw error
            } finally { pageSetChanging = false }
        }
        val loaded = if (enabled) NavBarPrefs.load(customPrefs, floatingPrefs) else stock
        val effective = if (canChangePages()) loaded else loaded.copy(order = stock.order, enabledTabs = stock.enabledTabs)
        if (config != effective || effective.visibleTabs != pagerTabs) applyConfiguration(effective)
        unreadCountState.intValue = KavaReflector.invokeMethod(bar, GET_MAIN_TAB_UNREAD) as? Int ?: 0
        contactUnreadCountState.intValue = KavaReflector.invokeMethod(bar, GET_CONTACT_TAB_UNREAD) as? Int ?: 0
        finderUnreadCountState.intValue = KavaReflector.invokeMethod(bar, GET_FRIEND_TAB_UNREAD) as? Int ?: 0
        showFinderDotState.value = KavaReflector.invokeMethod(bar, GET_SHOW_FRIEND_POINT) == true
        try {
            if (enabled) session.applyConfig(null, config)
            if (pendingEditor) {
                pendingEditor = false
                session.openEditor()
            }
        } catch (error: Throwable) {
            if (pagerTabs == IDENTITY_TABS) releaseSession(session)
            throw error
        }
    }

    private fun installPagerHooks(change: Method): Boolean {
        val adapter = hostClass("com.tencent.mm.ui.MainTabUI\$TabsAdapter") ?: return false
        val pager = hostClass("com.tencent.mm.ui.mogic.WxViewPager") ?: return false
        val count = method(adapter, "getCount") ?: return false
        val item = method(adapter, "getItem", Integer.TYPE) ?: return false
        val click = method(adapter, "onTabClick", Integer.TYPE) ?: return false
        val scrolled = method(adapter, "onPageScrolled", Integer.TYPE, java.lang.Float.TYPE, Integer.TYPE) ?: return false
        val selected = method(adapter, "onPageSelected", Integer.TYPE) ?: return false
        val position = method(adapter, "getItemPosition", Any::class.java) ?: return false
        val destroy = method(adapter, "destroyItem", ViewGroup::class.java, Integer.TYPE, Any::class.java) ?: return false
        val setCurrent = method(pager, "setCurrentItem", Integer.TYPE, java.lang.Boolean.TYPE) ?: return false
        val notify = method(pager, "setCurrentItemNotify", Integer.TYPE, java.lang.Boolean.TYPE)
        method(adapter, "notifyDataSetChanged") ?: return false
        changeTabMethod = change

        hook(count, after = {
            if (thisObject in managedAdapters) result = if (allowLogicalTabCount) NAV_TABS.size else pagerTabs.size
        })
        hook(item, before = {
            if (thisObject in managedAdapters) args[0] = pagerTabs.getOrNull(args[0] as Int) ?: pagerTabs.first()
        })
        hook(scrolled, before = capture@{
            if (thisObject !in managedAdapters) return@capture
            val session = sessionFor(thisObject) ?: return@capture
            val index = args[0] as Int
            val logical = pagerTabs.getOrNull(index) ?: return@capture
            args[0] = logical
            session.selectedPageIndexState.intValue = index
            session.scrollOffsetState.floatValue = args[1] as Float
            if (logical != TAB_HOME) {
                recentPageHiddenState.value = false
                resetScrollTracking()
            }
        }, after = {
            if (thisObject in managedAdapters && pagerTabs != IDENTITY_TABS) {
                sessionFor(thisObject)?.syncNativeFocus(pagerTabs.indexOf(args[0] as Int), args[1] as Float)
            }
        })
        hook(selected, before = capture@{
            if (thisObject !in managedAdapters) return@capture
            val index = args[0] as Int
            args[0] = pagerTabs.getOrNull(index) ?: return@capture
            sessionFor(thisObject)?.targetPageIndexState?.intValue = index
        })
        hook(click, before = capture@{
            if (thisObject !in managedAdapters) return@capture
            if (args[0] as Int !in pagerTabs) result = null else {
                remapPager = sessionFor(thisObject)?.viewPager
                animateNextPageChange = true
            }
        }, after = {
            remapPager = null
            animateNextPageChange = false
        })
        // These methods are inherited by unrelated pagers. Match the exact managed adapter.
        hook(position, before = capture@{
            if (!pageSetChanging || thisObject !in managedAdapters) return@capture
            val logical = sessionFor(thisObject)?.fragmentTab(args[0])
            result = if (logical == null) -2 else pagerTabs.indexOf(logical).takeIf { it >= 0 } ?: -2
        })
        hook(destroy, before = capture@{
            if (!pageSetChanging || thisObject !in managedAdapters) return@capture
            sessionFor(thisObject)?.fragmentView(args[2])?.visibility = View.GONE
            result = null
        })
        hook(change, before = capture@{
            val session = sessions.firstOrNull { it.mainTabUI === thisObject } ?: return@capture
            if (session.tabsAdapter !in managedAdapters) return@capture
            if (args[0] as Int !in pagerTabs) args[0] = pagerTabs.first()
            remapPager = session.viewPager
            // MainTabUI validates against the logical count before entering setCurrentItem.
            allowLogicalTabCount = true
        }, after = capture@{
            remapPager = null
            allowLogicalTabCount = false
            val session = sessions.firstOrNull { it.mainTabUI === thisObject } ?: return@capture
            if (session.tabsAdapter !in managedAdapters) return@capture
            val target = pagerTabs.indexOf(args[0] as Int)
            if (target >= 0 && session.viewPager.currentItem != target) {
                KavaReflector.invoke(setCurrent, session.viewPager, target, false)
            }
        })
        listOfNotNull(setCurrent, notify).forEach { setter ->
            hook(setter, before = capture@{
                if (thisObject !== remapPager) return@capture
                // Consume once: setCurrentItemNotify can itself enter setCurrentItem.
                remapPager = null
                allowLogicalTabCount = false
                val index = pagerTabs.indexOf(args[0] as Int)
                if (index >= 0) args[0] = index
                // Animate taps only, never the host's temporary route/restore jumps.
                if (config.animatePageChange && animateNextPageChange) args[1] = true
            })
        }
        return true
    }

    private fun installDynamicHooks(allowDexSearch: Boolean): Boolean {
        val int = Integer.TYPE
        val bool = java.lang.Boolean.TYPE
        val change = resolve(allowDexSearch, "change_tab", MAIN_TAB_UI_CLASS, int,
            "change tab to %d, cur tab %d, has init tab %B, tab cache size %d")
        if (change != null && !mappingReady) mappingReady = installPagerHooks(change)
        val mainUnread = resolve(allowDexSearch, "main_unread", BOTTOM_TAB_CLASS, int,
            "MicroMsg.LauncherUITabView", "updateMainTabUnread %d")
        val contactUnread = resolve(allowDexSearch, "contact_unread", BOTTOM_TAB_CLASS, int, "[updateContactTabUnread] unread : ")
        val friendUnread = resolve(allowDexSearch, "friend_unread", BOTTOM_TAB_CLASS, int, "[updateFriendTabUnread] unread : ")
        val friendPoint = resolve(allowDexSearch, "friend_point", BOTTOM_TAB_CLASS, bool, "[showFriendPoint] show : ")
        hook(mainUnread, after = { unreadCountState.intValue = args[0] as Int })
        hook(contactUnread, after = { contactUnreadCountState.intValue = args[0] as Int })
        hook(friendUnread, after = { finderUnreadCountState.intValue = args[0] as Int })
        hook(friendPoint, after = { showFinderDotState.value = args[0] as Boolean })
        val close = resolve(allowDexSearch, "recent_close", null, bool,
            "com/tencent/mm/plugin/taskbar/ui/TaskBarAnimController", "onClose")
        val recentEnd = resolve(allowDexSearch, "recent_animation_end", null, Animator::class.java,
            "com/tencent/mm/plugin/taskbar/ui/TaskBarAnimController\$6", name = "onAnimationEnd")
        val start = KavaReflector.findDeclaredMethod(recentEnd?.declaringClass, "onAnimationStart", Animator::class.java)
        hook(start, after = { recentPageHiddenState.value = true })
        hook(close, after = { recentPageHiddenState.value = false })
        val list = hostClass("com.tencent.mm.ui.conversation.ConversationListView")
        hook(KavaReflector.findDeclaredMethod(list, "onScroll", AbsListView::class.java, int, int, int), after = scroll@{
            if (!config.style.isFloating || !config.autoHide) return@scroll
            val firstTop = (thisObject as AbsListView).getChildAt(0)?.top ?: return@scroll
            updateConversationScroll(args[1] as Int, firstTop)
        })
        hook(KavaReflector.findDeclaredMethod(list, "onScrollStateChanged", AbsListView::class.java, int), after = {
            scrollingManually = args[1] as Int == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL
            if (scrollingManually) dragSawDownward = false
        })
        val recycler = resolve(allowDexSearch, "conversation_scroll", null, null,
            "[onScrolled] stop fling at HC edge: dy=%d firstView.top=%d scrollOffset=%d", name = "onScrolled")
        recycler?.let { onScrolled ->
            val onState = KavaReflector.findDeclaredMethod(onScrolled.declaringClass, "onScrollStateChanged", onScrolled.parameterTypes.first(), int)
            val firstVisible = method(hostClass("com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView"), "getFirstVisiblePosition")
            hook(onScrolled, after = scroll@{
                if (!config.style.isFloating || !config.autoHide) return@scroll
                val view = args[0] as? ViewGroup ?: return@scroll
                val pos = KavaReflector.invoke(firstVisible, view) as? Int ?: return@scroll
                if (pos >= 0) updateConversationScroll(pos, view.getChildAt(0)?.top ?: return@scroll)
            })
            hook(onState, after = {
                scrollingManually = args[1] as Int == 1
                if (scrollingManually) dragSawDownward = false
            })
        }
        return mappingReady && listOf(mainUnread, contactUnread, friendUnread, friendPoint, close, start, recycler).all { it != null }
    }

    private fun resolve(
        allowDexSearch: Boolean, id: String, owner: String?, parameter: Class<*>?,
        vararg anchors: String, name: String? = null,
    ): Method? {
        val key = methodCacheKey()
        fun matches(method: Method): Boolean {
            if (method.returnType != Void.TYPE || Modifier.isStatic(method.modifiers) || Modifier.isAbstract(method.modifiers)) return false
            if (owner != null && method.declaringClass.name != owner || name != null && method.name != name) return false
            val params = method.parameterTypes
            return if (parameter != null) params.contentEquals(arrayOf(parameter)) else
                params.size == 3 && ViewGroup::class.java.isAssignableFrom(params[0]) && params[1] == Integer.TYPE && params[2] == Integer.TYPE
        }
        DexMethodCache.load(methodPrefs, key, hostClassLoader, id)?.let {
            if (matches(it)) return it
            DexMethodCache.clear(methodPrefs, key, id)
        }
        if (!allowDexSearch) return null
        val manager = dexKitManager ?: return null
        val match = runCatching {
            manager.withCurrentBridge { bridge ->
                bridge.findMethod(FindMethod().apply {
                    matcher(MethodMatcher().apply { usingEqStrings(*anchors) })
                }).mapNotNull { data -> runCatching { data.getMethodInstance(hostClassLoader) }.getOrNull() }
                    .filter(::matches).distinct().singleOrNull()
            }
        }.onFailure { logger("定位底栏方法 $id 失败", it) }.getOrNull()
        if (match != null) DexMethodCache.save(methodPrefs, key, id, match)
        return match
    }
    // Conversation-list scroll tracking, mirroring NagramXF's DialogsActivity logic:
    // direction is derived from the first visible item's position/top delta, and the
    // bar only reappears while the finger is actively dragging up — so it never pops
    // back the moment a downward fling settles. All touched from the main thread only.
    private var scrollPrevPosition = -1
    private var scrollPrevTop = 0
    private var scrollUpdated = false
    private var scrollingManually = false

    // Whether the current touch drag has scrolled the list downward yet, reset on each new
    // drag. A downward fling that follows a downward drag is a genuine user scroll, while a
    // downward motion during a fling that never had one is WeChat's top overscroll bounce.
    private var dragSawDownward = false

    private fun updateConversationScroll(firstPosition: Int, firstViewTop: Int) {
        val goingDown: Boolean
        val changed: Boolean
        if (scrollPrevPosition == firstPosition) {
            val topDelta = scrollPrevTop - firstViewTop
            goingDown = firstViewTop < scrollPrevTop
            changed = abs(topDelta) > 1
        } else {
            goingDown = firstPosition > scrollPrevPosition
            changed = true
        }
        // Pull-down overscroll springs the first row upward after release. Suppress that
        // bounce unless the same gesture actually dragged the list downward first.
        if (scrollingManually && goingDown) dragSawDownward = true
        val isOverscrollBounceBack = goingDown && !scrollingManually &&
            !dragSawDownward && firstPosition == scrollPrevPosition
        if (changed && scrollUpdated && (goingDown || scrollingManually) &&
            !isOverscrollBounceBack
        ) {
            barScrollHiddenState.value = goingDown
        }
        scrollPrevPosition = firstPosition
        scrollPrevTop = firstViewTop
        scrollUpdated = true
    }
    private fun locateMainTabCreateMethod(allowDexSearch: Boolean): Method? {
        val cacheKey = methodCacheKey()
        val cached = DexMethodCache.load(
            methodPrefs,
            cacheKey,
            hostClassLoader,
            CACHE_MAIN_TAB_CREATE
        )
        if (cached != null) {
            if (isMainTabCreateMethod(cached)) return cached
            DexMethodCache.clear(methodPrefs, cacheKey, CACHE_MAIN_TAB_CREATE)
        }
        if (!allowDexSearch) return null

        val manager = dexKitManager ?: return null
        val candidates = runCatching {
            manager.withCurrentBridge { bridge ->
            bridge.findMethod(
                FindMethod().apply {
                    matcher(
                        MethodMatcher().apply {
                            usingEqStrings(MAIN_TAB_LOG_TAG, MAIN_TAB_CREATE_LOG)
                        }
                    )
                }
            ).mapNotNull { data ->
                runCatching { data.getMethodInstance(hostClassLoader) }.getOrNull()
            }.filter(::isMainTabCreateMethod)
                .distinctBy(Method::toGenericString)
            }
        }.getOrElse {
            logger("定位微信底栏创建入口失败", it)
            emptyList()
        }

        val method = candidates.singleOrNull()
        if (method != null) {
            DexMethodCache.save(methodPrefs, cacheKey, CACHE_MAIN_TAB_CREATE, method)
        } else {
            DexMethodCache.clear(methodPrefs, cacheKey, CACHE_MAIN_TAB_CREATE)
            if (candidates.size > 1) {
                logger(
                    "微信底栏创建入口定位结果不唯一: ${candidates.joinToString { it.toGenericString() }}",
                    null
                )
            }
        }
        return method
    }

    private fun isMainTabCreateMethod(method: Method): Boolean {
        return method.declaringClass.name == MAIN_TAB_UI_CLASS &&
            method.returnType == Void.TYPE &&
            method.parameterTypes.isEmpty() &&
            !Modifier.isStatic(method.modifiers) &&
            !Modifier.isAbstract(method.modifiers)
    }

    private fun findActivity(owner: Any?): Activity? {
        if (owner is Activity) return owner
        if (owner is Context) {
            var context: Context? = owner
            while (context is ContextWrapper) {
                if (context is Activity) return context
                val base = context.baseContext
                if (base === context) break
                context = base
            }
        }
        val target = owner ?: return null
        var current: Class<*>? = target.javaClass
        while (current != null && current != Any::class.java) {
            KavaReflector.declaredFields(current).firstOrNull { field ->
                !Modifier.isStatic(field.modifiers) && Activity::class.java.isAssignableFrom(field.type)
            }?.let { field ->
                return KavaReflector.readField(field, target) as? Activity
            }
            current = current.superclass
        }
        return null
    }
    private fun methodCacheKey(): String {
        return DexMethodCache.runtimeKey(hostContext, hostClassLoader)
            .takeIf(String::isNotBlank)
            ?.let { "$it|$CACHE_SCHEMA" }
            .orEmpty()
    }
    private companion object {
        const val METHOD_CACHE_PREFS = "Hchat_custom_bottom_bar_method_cache"
        const val CACHE_SCHEMA = "custom_bottom_bar_v2_1970"
        const val CACHE_MAIN_TAB_CREATE = "main_tab_create_method"
        const val LAUNCHER_UI_CLASS = "com.tencent.mm.ui.LauncherUI"
        const val MAIN_TAB_UI_CLASS = "com.tencent.mm.ui.MainTabUI"
        const val BOTTOM_TAB_CLASS = "com.tencent.mm.ui.LauncherUIBottomTabView"
        const val FROSTED_CONTENT_VIEW_CLASS = "com.tencent.mm.ui.FrostedContentView"
        const val GET_MAIN_TAB_UNREAD = "getMainTabUnread"
        const val GET_CONTACT_TAB_UNREAD = "getContactTabUnread"
        const val GET_FRIEND_TAB_UNREAD = "getFriendTabUnread"
        const val GET_SHOW_FRIEND_POINT = "getShowFriendPoint"
        const val MAIN_TAB_LOG_TAG = "MicroMsg.LauncherUI.MainTabUI"
        const val MAIN_TAB_CREATE_LOG = "doOnCreate"
    }
}

/** Main-thread host work: bounded, cancellable, and never kept on a detached View queue. */
private class BottomBarHostTasks(private val logger: (String, Throwable?) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val tasks = linkedSetOf<Task>()
    @Volatile var closed = false
        private set
    private inner class Task(var action: (() -> Unit)?) : Runnable {
        override fun run() {
            check(Looper.myLooper() == Looper.getMainLooper())
            tasks.remove(this)
            val work = if (closed) null else action
            action = null
            if (work != null) safely(work)
        }
    }
    fun safely(action: () -> Unit) {
        try { action() } catch (error: Throwable) {
            try { logger("底栏宿主资源操作失败", error) } catch (_: Throwable) { }
        }
    }
    fun post(delay: Long = 0L, action: () -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (closed || tasks.size >= 16) return
        val task = Task(action)
        tasks.add(task)
        if (!main.postDelayed(task, delay)) { tasks.remove(task); task.action = null }
    }
    fun close() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (closed) return
        closed = true
        tasks.forEach { it.action = null }
        tasks.clear()
        main.removeCallbacksAndMessages(null)
    }
}

internal class BottomBarComposeOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner,
    NavigationEventDispatcherOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    private val navigationDispatcher = NavigationEventDispatcher()
    private val composeRuntime = lazy(LazyThreadSafetyMode.NONE) {
        EmbeddedComposeRuntime(lifecycleRegistry)
    }
    private var restored = false

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    override val viewModelStore: ViewModelStore
        get() = store

    override val navigationEventDispatcher: NavigationEventDispatcher
        get() = navigationDispatcher

    fun install(view: View) {
        EmbeddedComposeOwnerInstaller.install(view, this, this, this, this)
    }

    fun clear(view: View) {
        EmbeddedComposeOwnerInstaller.clear(view)
    }

    fun installComposition(view: ComposeView) {
        composeRuntime.value.install(view)
    }

    fun attach() {
        if (!restored) {
            savedStateRegistryController.performRestore(Bundle.EMPTY)
            restored = true
        }
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        runCatching { if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) lifecycleRegistry.currentState = Lifecycle.State.DESTROYED }
        runCatching { if (composeRuntime.isInitialized()) composeRuntime.value.destroy() }
        runCatching { navigationDispatcher.dispose() }
        runCatching { store.clear() }
    }
}
