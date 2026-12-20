package t.mma.hooks.items.groupbar

import android.database.DataSetObserver
import android.app.Activity
import android.content.SharedPreferences
import android.os.Build
import t.mma.hooks.items.homeextension.HomeExtensionSurface
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.runtime.WeChatDatabaseListenerApi
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.hooks.items.monetengine.MonetSurfaces
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.roundToInt

private const val RECYCLER_SWITCH_QUIET_MS = 48L

/** Shared native MVVM data source for the verified 8.0.78 homepage list implementations. */
internal class GroupBarRuntime(private val context: FeatureContext) {
    private val prefs = GroupBarStore.prefs(context.hostContext())
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val hooks = ArrayList<XC_MethodHook.Unhook>()
    private val sessions = WeakHashMap<View, Session>()
    private val sources = java.util.Collections.synchronizedMap(WeakHashMap<Any, Boolean>())
    private var homepageSourceTypes = emptyList<Class<*>>()
    private var homepageAdapterSourceField: java.lang.reflect.Field? = null
    @Volatile private var hostProfile: GroupBarHostProfile? = null
    private fun isHomepageSource(value: Any): Boolean = sources.containsKey(value) || homepageSourceTypes.any { it.isInstance(value) }
    private val pending = java.util.Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private var groups = GroupBarStore.load(context.hostContext())
    @Volatile private var enabled = prefs.getBoolean(GroupBarStore.ENABLE, false)
    @Volatile private var ready = false
    private var handoff = 0
    private var selected = "all"
    private var friends = emptySet<String>()
    private var officials = emptySet<String>()
    @Volatile private var filter = GroupBarFilter(null)
    @Volatile private var destroyed = false
    private var loadingContacts = false
    private var contactsLoaded = false
    private var installed = false
    private var dataDirty = false
    private val reloadQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    private var querySubscription: WeChatDatabaseListenerApi.QuerySubscription? = null
    private var changes: t.mma.hooks.api.conversation.WeChatConversationChangeApi.Subscription? = null
    // A query sees one immutable selection, even if the user switches during background loading.
    private val queryScope = ThreadLocal<GroupBarFilter>()
    private val sqlCache = object : LinkedHashMap<Pair<GroupBarFilter, String>, String>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<GroupBarFilter, String>, String>?) = size > 64
    }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        main.post {
            if (!destroyed && key != GroupBarStore.NEXT) {
                if (key == null || key == GroupBarStore.ENABLE || key == GroupBarStore.GROUPS) dataDirty = true
                main.removeCallbacks(refresh); main.post(refresh)
            }
        }
    }
    private val refresh = Runnable {
        if (!destroyed) {
            val changed = dataDirty; dataDirty = false
            val wasEnabled = enabled
            enabled = prefs.getBoolean(GroupBarStore.ENABLE, false)
            val previousMembership = groups.associate { it.id to (it.enabled to it.members) }
            groups = GroupBarStore.load(context.hostContext())
            val membershipChanged = previousMembership != groups.associate { it.id to (it.enabled to it.members) }
            if (!enabled) {
                ready = false
                handoff++
                sessions.values.toList().forEach { it.cancelPendingSwitchReset() }
            }
            if (changed) updateFilter()
            if (enabled && !wasEnabled) prepareHandoff()
            if (enabled) loadContacts()
            sessions.values.toList().forEach { it.render() }
            if (changed && (membershipChanged || enabled != wasEnabled) && (enabled || wasEnabled) && !(enabled && !wasEnabled)) reload()
        }
    }
    private fun updateFilter() {
        if (groups.none { it.enabled && it.id == selected }) selected = groups.firstOrNull { it.enabled }?.id ?: "all"
        filter = GroupBarFilter(if (enabled && ready) groups.firstOrNull { it.enabled && it.id == selected } else null, friends, officials)
        synchronized(sqlCache) { sqlCache.clear() }
    }
    private fun prepareHandoff() {
        ready = false; updateFilter()
        val token = ++handoff
        t.mma.hooks.items.conversationgroup.ConversationGroupRuntime.afterDisabledRestore(context.hostContext()) { success ->
            if (!destroyed && enabled && token == handoff) {
                ready = success; updateFilter()
                if (success) reload() else {
                    prefs.edit().putBoolean(GroupBarStore.ENABLE, false).apply()
                    HLog.e("[Hchat:GroupBar] 未完成聊天分组恢复，已关闭横栏", IllegalStateException("restore failed"))
                }
            }
        }
    }
    private fun select(id: String) {
        selected = id; updateFilter()
        sessions.values.toList().forEach { it.switchGroup() }
    }
    private fun reload() { sessions.values.toList().forEach { it.reload() } }
    fun install(): Boolean {
        try {
            val host = context.hostContext()
            val info = host.packageManager.getPackageInfo(host.packageName, 0)
            @Suppress("DEPRECATION")
            val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            val profile = GroupBarHostProfile.from(info.versionName.orEmpty(), versionCode)
            if (profile == null) {
                HLog.w("[Hchat:GroupBar] 未核验微信版本，未安装 native 分组过滤: ${info.versionName}/$versionCode")
                destroy()
                return false
            }
            hostProfile = profile
            val loader = context.hostClassLoader()
            fun type(name: String) = Class.forName(name, false, loader)
            if (profile == GroupBarHostProfile.WX_8080) {
                val abi = runCatching { GroupBarHostProfile.probe8080(loader) }
                    .getOrElse { error ->
                        HLog.e("[Hchat:GroupBar] ${profile.versionName}/${profile.versionCode} ABI 探测失败，分组横栏保持关闭", error)
                        destroy()
                        return false
                    }
                HLog.i("[Hchat:GroupBar] ${profile.versionName}/${profile.versionCode} RecyclerView profile 已核验: $abi")
            }
            if (profile.probeOnly) {
                HLog.w("[Hchat:GroupBar] ${profile.versionName}/${profile.versionCode} profile 仍为 probe-only，保持关闭")
                destroy()
                return false
            }
            val source = type(profile.nativeSourceOwner ?: error("Missing source owner for ${profile.versionName}"))
            val row = type(profile.rowOwner)
            val conversation = KavaReflector.findFieldRecursive(row, "d")!!.apply { isAccessible = true }
            val nativeConversation = type(if (profile == GroupBarHostProfile.WX_8078) "com.tencent.mm.storage.k4" else "com.tencent.mm.storage.l4")
            val user = KavaReflector.findFieldRecursive(nativeConversation, "field_username")!!.apply { isAccessible = true }
            val unread = KavaReflector.findFieldRecursive(nativeConversation, "field_unReadCount")!!.apply { isAccessible = true }
            val parent = KavaReflector.findFieldRecursive(nativeConversation, "field_parentRef")!!.apply { isAccessible = true }
            val queryArgument = type(if (profile == GroupBarHostProfile.WX_8078) "jo5.m0" else "cp5.n0")
            val load = source.getDeclaredMethod("g", queryArgument)
            val membership = source.getDeclaredMethod("l", row)
            load.isAccessible = true; membership.isAccessible = true
            check(membership.returnType == Boolean::class.javaPrimitiveType)
            if (profile == GroupBarHostProfile.WX_8078) {
                check(load.returnType.name == "jo5.n0")
                // Constructors identify only the two verified homepage data sources, excluding forward pickers.
                homepageSourceTypes = listOf("jo5.y", "po5.l").map(::type)
                homepageAdapterSourceField = null
                for (sourceType in homepageSourceTypes) for (ctor in sourceType.declaredConstructors) {
                    hooks += HookRegistry.get().hook(ctor, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) { sources[param.thisObject] = true }
                    })
                }
            } else {
                check(load.returnType.name == "cp5.o0")
                homepageSourceTypes = emptyList()
                homepageAdapterSourceField = KavaReflector.findFieldRecursive(type("ip5.v"), "M")!!
                    .apply { isAccessible = true }
                check(homepageAdapterSourceField?.type?.name == "ip5.l")
            }
            hooks += HookRegistry.get().hook(load, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!destroyed && enabled && ready && isHomepageSource(param.thisObject)) queryScope.set(filter)
                }
                override fun afterHookedMethod(param: MethodHookParam) { queryScope.remove() }
            })
            // RecyclerView incremental add/update uses this same native parent-membership gate.
            hooks += HookRegistry.get().hook(membership, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (destroyed || !enabled || !ready || !isHomepageSource(param.thisObject)) return
                    val item = param.args.firstOrNull() ?: return
                    runCatching {
                        val native = conversation.get(item) ?: return
                        param.result = filter.acceptsNativeParent(param.result == true, parent.get(native) as? String, user.get(native) as? String ?: "") &&
                            filter.accepts(user.get(native) as? String ?: "", unread.getInt(native))
                    }.onFailure { HLog.e("[Hchat:GroupBar] 增量筛选失败，保留原生结果", it) }
                }
            })
            val database = WeChatApis.databaseChanges() ?: error("Database listener unavailable")
            database.install()
            querySubscription = database.subscribeQuery { sql ->
                val snapshot = queryScope.get()
                if (destroyed || snapshot == null) sql else synchronized(sqlCache) {
                    sqlCache.getOrPut(snapshot to sql) { GroupBarSql.rewrite(sql, snapshot.predicate(), snapshot.explicitOfficialPredicate()) }
                }
            }
            fun hookAttach(owner: Class<*>, name: String, vararg args: Class<*>) {
                val method = KavaReflector.findMethodRecursive(owner, name, *args) ?: return
                hooks += HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val view = param.thisObject as? View ?: return
                        if (view.javaClass.name !in setOf("com.tencent.mm.ui.conversation.ConversationListView", "com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView")) return
                        if (pending.add(view)) view.post { pending.remove(view); if (!destroyed) attach(view) }
                    }
                })
            }
            val list = type("com.tencent.mm.ui.conversation.ConversationListView")
            if (profile == GroupBarHostProfile.WX_8078) {
                hookAttach(list, "setAdapter", ListAdapter::class.java)
                hookAttach(list, "onAttachedToWindow")
            }
            fun nativeListHook(owner: Class<*>, name: String, vararg args: Class<*>, before: (Session) -> Unit = {}, after: (Session) -> Unit = {}) {
                val method = KavaReflector.findMethodRecursive(owner, name, *args) ?: error("Missing native list method: $name")
                hooks += HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        sessions[param.thisObject as? View]?.let { session ->
                            runCatching { before(session) }.onFailure { HLog.e("[Hchat:GroupBar] 原生前置协调失败: $name", it) }
                        }
                    }
                    override fun afterHookedMethod(param: MethodHookParam) {
                        sessions[param.thisObject as? View]?.let { session ->
                            runCatching { after(session) }.onFailure { HLog.e("[Hchat:GroupBar] 原生后置协调失败: $name", it) }
                        }
                    }
                })
            }
            if (profile == GroupBarHostProfile.WX_8078) {
                val taskBarResize = KavaReflector.findMethodRecursive(
                    type("com.tencent.mm.plugin.taskbar.ui.TaskBarContainer"),
                    "q",
                    Int::class.javaPrimitiveType!!,
                ) ?: error("Missing TaskBarContainer.q(I)")
                hooks += HookRegistry.get().hook(taskBarResize, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        sessions.values.forEach { it.beforeTaskBarResize(param.thisObject) }
                    }
                })
            }
            // Both native lists fill the viewport using only native chrome heights.
            fun hookFooterSpace(owner: Class<*>, name: String) {
                val method = KavaReflector.findMethodRecursive(owner, name,
                    Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!)
                    ?: error("Missing native footer calculator: $name(IIZ)")
                hooks += HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val session = sessions[param.thisObject as? View] ?: return
                        val space = param.result as? Float ?: return
                        param.result = session.availableFooterSpace(space)
                    }
                })
            }
            val recycler = type("com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView")
            hookFooterSpace(recycler, "j1")
            hookAttach(recycler, "setAdapter", type("androidx.recyclerview.widget.f2")); hookAttach(recycler, "onAttachedToWindow")
            nativeListHook(recycler, "u1", after = { it.syncHeaderVisibility() })
            if (profile == GroupBarHostProfile.WX_8078) {
                hookFooterSpace(list, "g")
                nativeListHook(list, "C", before = { it.beforeNativeOffset() }, after = { it.afterNativeOffset() })
                nativeListHook(list, "setSelection", Int::class.javaPrimitiveType!!, before = { it.beforeNativeSelection() })
                nativeListHook(list, "o", after = { it.headerState(true) })
                nativeListHook(list, "q", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, after = { it.headerState(false) })
                nativeListHook(list, "onScroll", android.widget.AbsListView::class.java, Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, after = { it.syncHeaderVisibility() })
                nativeListHook(recycler, "y1", before = { it.beforeNativeOffset() }, after = { it.afterNativeOffset() })
                nativeListHook(recycler, "setSelectionWithOffset", Int::class.javaPrimitiveType!!, before = { it.beforeNativeSelection() })
                nativeListHook(recycler, "o", after = { it.headerState(true) })
                nativeListHook(recycler, "q", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, after = { it.headerState(false) })
            } else {
                nativeListHook(recycler, "x1", before = { it.beforeNativeOffset8080() }, after = { it.afterNativeOffset8080() })
                nativeListHook(recycler, "setSelectionWithOffset", Int::class.javaPrimitiveType!!, before = { it.beforeNativeSelection8080() })
                nativeListHook(recycler, "m", after = { it.headerState(true) })
                nativeListHook(recycler, "p", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, after = { it.headerState(false) })
            }
            // Constant-time state reads only; no view search, layout mutation, SQL or reload on scroll.
            val touchLists = if (profile == GroupBarHostProfile.WX_8078) listOf(list, recycler) else listOf(recycler)
            for (owner in touchLists) {
                val dispatch = KavaReflector.findMethodRecursive(owner, "dispatchTouchEvent", android.view.MotionEvent::class.java)
                    ?: error("Missing homepage dispatchTouchEvent")
                hooks += HookRegistry.get().hook(dispatch, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val event = param.args.firstOrNull() as? android.view.MotionEvent ?: return
                        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN)
                            sessions[param.thisObject as? View]?.userTouchStarted()
                    }
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val event = param.args.firstOrNull() as? android.view.MotionEvent ?: return
                        if (event.actionMasked == android.view.MotionEvent.ACTION_UP || event.actionMasked == android.view.MotionEvent.ACTION_CANCEL)
                            sessions[param.thisObject as? View]?.userTouchEnded()
                    }
                })
            }
            KavaReflector.findMethodRecursive(Activity::class.java, "onResume")?.let { method ->
                hooks += HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        if (activity.javaClass.name == "com.tencent.mm.ui.LauncherUI") main.post { watchHomepage(activity) }
                    }
                })
            }
            val launcher = type("com.tencent.mm.ui.LauncherUI")
            KavaReflector.findMethodRecursive(launcher, "onResume")?.let { method ->
                hooks += HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!destroyed) main.post {
                            if (!destroyed) {
                                watchHomepage(param.thisObject as? Activity)
                                if (enabled) loadContacts()
                            }
                        }
                    }
                })
            }
            changes = WeChatApis.conversationChanges()?.subscribe {
                // Native MVVM owns incremental notifications. Re-evaluate only selected unread/custom rows
                // via its normal reload, debounced per burst, not per scroll/bind.
                if (enabled && ready && !destroyed && filter.group?.id != null && filter.group?.id != "all") {
                    if (reloadQueued.compareAndSet(false, true)) main.postDelayed(reloadChanged, 120)
                }
            }
            // Native MainUI changes title/multiwindow insets even when list bounds do not change.
            val mainUi = type("com.tencent.mm.ui.conversation.MainUI")
            KavaReflector.findMethodRecursive(mainUi, "onResume")?.let { method ->
                hooks += HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!destroyed) {
                            bootAttempts = 0
                            main.removeCallbacks(bootstrapHomepage)
                            main.post(bootstrapHomepage)
                        }
                    }
                })
            }
            KavaReflector.findMethodRecursive(mainUi, "F0", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)?.let { method ->
                hooks += HookRegistry.get().hook(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!destroyed) main.post {
                            if (!destroyed) sessions.values.toList().forEach { it.nativeInsetChanged() }
                        }
                    }
                })
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            installed = true; updateFilter()
            if (enabled) { prepareHandoff(); loadContacts() }
            // BRIDGE installation can happen after setAdapter/onAttachedToWindow already ran.
            bootAttempts = 0
            main.post(bootstrapHomepage)
            return true
        } catch (error: Throwable) {
            HLog.e("[Hchat:GroupBar] 安装失败", error); destroy(); return false
        }
    }
    private val reloadChanged = Runnable { reloadQueued.set(false); if (!destroyed && enabled && ready) reload() }
    private var bootAttempts = 0
    private val bootstrapHomepage = object : Runnable {
        override fun run() {
            if (destroyed) return
            val activity = WeChatApis.currentActivity()?.currentActivity()?.takeIf {
                it.javaClass.name == "com.tencent.mm.ui.LauncherUI" && !it.isDestroyed && !it.isFinishing
            } ?: runCatching {
                val launcher = context.hostClassLoader().loadClass("com.tencent.mm.ui.LauncherUI")
                launcher.getDeclaredMethod("getInstance").invoke(null) as? Activity
            }.getOrNull()
            watchHomepage(activity)
            if (sessions.isEmpty() && ++bootAttempts < 40) main.postDelayed(this, 250)
        }
    }
    private fun watchHomepage(activity: Activity?) {
        if (destroyed || activity == null || activity.isFinishing || activity.isDestroyed ||
            activity.javaClass.name != "com.tencent.mm.ui.LauncherUI") return
        if (sessions.keys.any { it.rootView === activity.window?.decorView }) return
        discoverHomepage(activity)
    }
    private fun discoverHomepage(activity: Activity?) {
        if (destroyed || activity == null || activity.javaClass.name != "com.tencent.mm.ui.LauncherUI") return
        val root = activity.window?.decorView ?: return
        fun visit(view: View) {
            if (view.javaClass.name in setOf("com.tencent.mm.ui.conversation.ConversationListView", "com.tencent.mm.ui.conversation.recycler.ConversationRecyclerView")) {
                attach(view)
                return
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(root)
    }
    private fun attach(view: View) {
        if (!view.isAttachedToWindow || destroyed) return
        runCatching {
            val profile = hostProfile ?: return
            val parent = view.parent as? RelativeLayout
            if (parent == null) {
                HLog.w("[Hchat:GroupBar] 首页容器不匹配: list=${view.javaClass.name} parent=${view.parent?.javaClass?.name}")
                return
            }
            var adapter: Any = if (view is ListView) view.adapter ?: return else
                KavaReflector.findMethodRecursive(view.javaClass, "getAdapter")?.invoke(view) ?: return
            while (adapter is HeaderViewListAdapter) adapter = adapter.wrappedAdapter ?: return
            val reset = KavaReflector.findMethodRecursive(adapter.javaClass, "S2")
            if (reset == null || reset.returnType != Void.TYPE) {
                HLog.w("[Hchat:GroupBar] 首页适配器无重载入口: ${adapter.javaClass.name}")
                return
            }
            reset.isAccessible = true
            val homepageSource = if (profile == GroupBarHostProfile.WX_8080) {
                val sourceField = homepageAdapterSourceField ?: error("8.0.80 homepage adapter source field missing")
                sourceField.get(adapter)?.also { source ->
                    check(sourceField.type.isInstance(source) && source.javaClass.name == "ip5.l") {
                        "Homepage adapter source mismatch: ${source.javaClass.name}"
                    }
                } ?: error("8.0.80 homepage adapter has no ip5.l source")
            } else null
            if (!sessions.containsKey(view)) {
                val root = view.rootView
                val titleExists = listOf("ez", "hb", "ih").any { name ->
                    val id = view.resources.getIdentifier(name, "id", view.context.packageName)
                    id != 0 && root.findViewById<View>(id) != null
                }
                if (!titleExists) return
            }
            sessions[view]?.let {
                if (it.adapter === adapter) {
                    homepageSource?.let { source -> sources[source] = true }
                    it.refreshPosition()
                    return
                }
                it.dispose()
            }
            homepageSource?.let { sources[it] = true }
            val session = Session(view, parent, adapter, reset, profile, homepageSource)
            sessions[view] = session; session.render(); if (enabled && ready) session.reload()
        }.onFailure { HLog.e("[Hchat:GroupBar] 挂载失败", it) }
    }
    private fun loadContacts() {
        if (loadingContacts || contactsLoaded || destroyed) return
        loadingContacts = true
        try { worker.execute {
            if (destroyed) return@execute
            val result = runCatching {
                val contacts = WeChatApis.contact().contacts() ?: error("Contacts not ready")
                contacts.getPickerContacts().mapTo(HashSet()) { it.wxId } to contacts.getPickerOfficialAccounts().mapTo(HashSet()) { it.wxId }
            }
            main.post {
                loadingContacts = false
                if (!destroyed) result.onSuccess { (a, b) ->
                    val changed = friends != a || officials != b
                    friends = a; officials = b; contactsLoaded = true
                    if (changed) { updateFilter(); if (enabled && selected in setOf("friends", "official")) reload() }
                }
            }
        } } catch (error: java.util.concurrent.RejectedExecutionException) {
            loadingContacts = false
            if (!destroyed) HLog.e("[Hchat:GroupBar] 联系人加载队列已关闭", error)
        }
    }
    private inner class Session(
        view: View,
        parent: RelativeLayout,
        val adapter: Any,
        private val reset: Method,
        private val profile: GroupBarHostProfile,
        private val homepageSource: Any?,
    ) {
        private val viewRef = WeakReference(view)
        private val parentRef = WeakReference(parent)
        private var nativeScrollOffset: Int? = null
        private var appliedScrollInset = 0
        private var pendingRecyclerInsetDelta = 0
        private var recyclerSwitchDataReady = false
        private var recyclerStateCommitPosted = false
        private val adapterUpdateHooks = ArrayList<XC_MethodHook.Unhook>()
        private val isNativeList = view is ListView
        private val scrollField = KavaReflector.findFieldRecursive(
            view.javaClass,
            when {
                isNativeList -> "s"
                profile == GroupBarHostProfile.WX_8080 -> "w2"
                else -> "v2"
            },
        )!!.apply { isAccessible = true }
        private val controllerField = KavaReflector.findFieldRecursive(
            view.javaClass,
            when {
                isNativeList -> "m"
                profile == GroupBarHostProfile.WX_8080 -> "a3"
                else -> "Z2"
            },
        )!!.apply { isAccessible = true }
        private val controllerEnabledField = if (profile == GroupBarHostProfile.WX_8080 && !isNativeList) {
            KavaReflector.findFieldRecursive(view.javaClass, "c3")!!.apply { isAccessible = true }
        } else null
        private val controllerOffsetField = if (profile == GroupBarHostProfile.WX_8080 && !isNativeList) {
            KavaReflector.findFieldRecursive(controllerField.type, "n")
                ?.takeIf { it.type == Integer.TYPE }
                ?.apply { isAccessible = true }
                ?: error("8.0.80 TaskBar controller has no n:int field")
        } else null
        private val recyclerSelectionMethod = if (profile == GroupBarHostProfile.WX_8080 && !isNativeList) {
            KavaReflector.findMethodRecursive(view.javaClass, "setSelectionWithOffset", Integer.TYPE)
                ?.apply { isAccessible = true }
        } else null
        private val recyclerChildPositionMethod = if (profile == GroupBarHostProfile.WX_8080 && !isNativeList) {
            KavaReflector.findMethodRecursive(view.javaClass, "getChildAdapterPosition", View::class.java)
                ?.apply { isAccessible = true }
        } else null
        private val recyclerItemCountMethod = if (profile == GroupBarHostProfile.WX_8080 && !isNativeList) {
            KavaReflector.findMethodRecursive(adapter.javaClass, "getItemCount")
                ?.takeIf { it.parameterTypes.isEmpty() && it.returnType == Integer.TYPE }
                ?.apply { isAccessible = true }
        } else null
        private val openField = KavaReflector.findFieldRecursive(
            view.javaClass,
            when {
                isNativeList -> "x"
                profile == GroupBarHostProfile.WX_8080 -> "e3"
                else -> "d3"
            },
        )!!.apply { isAccessible = true }
        private val reserveHeight = (44 * view.resources.displayMetrics.density + .5f).toInt()
        private var hasVisibleGroups = false
        private var controllerFailureLogged = false
        private var nativeOffsetUpdating = false
        private var offsetAppliedDuringUpdate = false
        private var initialAlignmentPending = true
        private var sortingTab = false
        private var headerOpen = false
        // MainUI places its list below the title using a dynamic top margin.
        private var nativeTopMargin = (view.layoutParams as RelativeLayout.LayoutParams).topMargin
        private var floatingInset = 0
        private var titleAnchor: View? = null
        private var stableTitleTop: Int? = null
        private var stableWindowTop: Int? = null
        private val barPosition = IntArray(2)
        private var positionDirty = true
        private var titleChain = emptyList<View>()
        private val preDrawListener = android.view.ViewTreeObserver.OnPreDrawListener {
            if (!disposed) { syncHeaderVisibility(); ensureBarOnTop(); syncFixedPosition() }
            true
        }
        private val titlePosition = IntArray(2)
        private val parentPosition = IntArray(2)
        private val positionListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!disposed) { positionDirty = true; if (bar.visibility == View.VISIBLE) safePosition() }
        }
        private val bar = object : HorizontalScrollView(view.context), HomeExtensionSurface.Root {
            private var down: android.view.MotionEvent? = null
            private var vertical = false
            private val slop = android.view.ViewConfiguration.get(view.context).scaledTouchSlop
            private val fromLocation = IntArray(2)
            private val toLocation = IntArray(2)
            private fun forward(event: android.view.MotionEvent): Boolean {
                val list = viewRef.get() ?: return false
                getLocationOnScreen(fromLocation); list.getLocationOnScreen(toLocation)
                val copy = android.view.MotionEvent.obtain(event)
                return try {
                    copy.offsetLocation((fromLocation[0] - toLocation[0]).toFloat(), (fromLocation[1] - toLocation[1]).toFloat())
                    list.dispatchTouchEvent(copy)
                } finally { copy.recycle() }
            }
            override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        down?.recycle(); down = android.view.MotionEvent.obtain(event); vertical = false
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val start = down
                        if (!sortingTab && !vertical && start != null && kotlin.math.abs(event.y - start.y) > slop &&
                            kotlin.math.abs(event.y - start.y) > kotlin.math.abs(event.x - start.x)) {
                            val cancel = android.view.MotionEvent.obtain(event)
                            cancel.action = android.view.MotionEvent.ACTION_CANCEL
                            try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                            vertical = true
                            parent.requestDisallowInterceptTouchEvent(true)
                            forward(start)
                        }
                    }
                }
                val handled = if (vertical) { forward(event); true } else super.dispatchTouchEvent(event)
                if (event.actionMasked == android.view.MotionEvent.ACTION_UP || event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                    down?.recycle(); down = null; vertical = false
                    parent.requestDisallowInterceptTouchEvent(false)
                }
                return handled
            }
            override fun onDetachedFromWindow() {
                down?.recycle(); down = null; vertical = false
                super.onDetachedFromWindow()
            }
        }.apply {
            id = View.generateViewId(); isHorizontalScrollBarEnabled = false; isFillViewport = true
            visibility = View.INVISIBLE
        }
        private val strip = LinearLayout(view.context).apply { gravity = Gravity.CENTER_VERTICAL }
        private val layoutListener = View.OnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ -> if (r-l != oldR-oldL) resize(r-l) }
        private var disposed = false
        private var pendingSwitchReset = false
        private var listSwitchDataReady = false
        private var userInteracting = false
        private var touchStartedWithHeaderOpen = false
        private var headerTransitionDuringTouch = false
        private var reloadDeferred = false
        private var recyclerSwitchCommitReady = false
        private val drainReload = Runnable {
            if (!disposed && !userInteracting && !nativeHeaderOpen() && reloadDeferred) {
                reloadDeferred = false
                reload()
            }
        }
        private val recyclerSwitchQuietPeriod = Runnable {
            if (!disposed && pendingSwitchReset && recyclerSwitchDataReady) {
                recyclerSwitchCommitReady = true
                scheduleRecyclerStateCommit()
            }
        }
        private val resetAfterData = Runnable {
            if (!disposed && enabled && pendingSwitchReset && !userInteracting && !nativeHeaderOpen() &&
                (if (isNativeList) listSwitchDataReady else recyclerSwitchCommitReady)
            ) {
                val list = viewRef.get() ?: return@Runnable
                if (!isNativeList && !recyclerDataLaidOut(list)) return@Runnable
                // ListView h() may select internally; apply our final selection afterward.
                if (isNativeList) runCatching {
                    KavaReflector.findMethodRecursive(list.javaClass, "h")?.invoke(list)
                }.onFailure { HLog.e("[Hchat:GroupBar] 切组页脚协调失败", it) }
                if (!selectNativeTop(list)) return@Runnable
                pendingSwitchReset = false
                listSwitchDataReady = false
                recyclerSwitchDataReady = false
                recyclerSwitchCommitReady = false
                main.removeCallbacks(recyclerSwitchQuietPeriod)
                pendingRecyclerInsetDelta = 0
                initialAlignmentPending = false
            }
        }
        private val switchObserver = object : DataSetObserver() {
            override fun onChanged() {
                if (pendingSwitchReset && !userInteracting) {
                    listSwitchDataReady = true
                    main.removeCallbacks(resetAfterData)
                    // DataSetObservable notifies before ListView's next layout. Commit
                    // selection synchronously so a short result never draws its task header.
                    resetAfterData.run()
                }
            }
        }
        private fun observeRecyclerAdapterUpdates() {
            if (profile != GroupBarHostProfile.WX_8080 || isNativeList) return
            val intType = Integer.TYPE
            val specs = listOf(
                "notifyDataSetChanged" to emptyArray<Class<*>>(),
                "notifyItemChanged" to arrayOf(intType),
                "notifyItemChanged" to arrayOf(intType, Any::class.java),
                "notifyItemInserted" to arrayOf(intType),
                "notifyItemMoved" to arrayOf(intType, intType),
                "notifyItemRangeChanged" to arrayOf(intType, intType),
                "notifyItemRangeChanged" to arrayOf(intType, intType, Any::class.java),
                "notifyItemRangeInserted" to arrayOf(intType, intType),
                "notifyItemRemoved" to arrayOf(intType),
                "notifyItemRangeRemoved" to arrayOf(intType, intType),
            )
            val methods = specs.mapNotNull { (name, args) ->
                KavaReflector.findMethodRecursive(adapter.javaClass, name, *args)
            }.distinctBy { it.toGenericString() }
            methods.forEach { method ->
                runCatching {
                    adapterUpdateHooks += HookRegistry.get().hook(method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!disposed && param.thisObject === adapter) onRecyclerAdapterChanged()
                        }
                    })
                }.onFailure { HLog.e("[Hchat:GroupBar] RecyclerView 数据通知 Hook 安装失败: ${method.name}", it) }
            }
        }
        private fun onRecyclerAdapterChanged() {
            val list = viewRef.get() ?: return
            list.post {
                if (disposed) return@post
                if (pendingSwitchReset) {
                    recyclerSwitchDataReady = true
                    recyclerSwitchCommitReady = false
                    // RecyclerView may emit several notifications for one
                    // asynchronous result. Wait for a quiet interval after the
                    // latest notification before consuming the pending reset.
                    main.removeCallbacks(recyclerSwitchQuietPeriod)
                    main.postDelayed(recyclerSwitchQuietPeriod, RECYCLER_SWITCH_QUIET_MS)
                }
                if (userInteracting || nativeHeaderOpen()) return@post
                if (!pendingSwitchReset) applyPendingRecyclerInsetDelta()
            }
        }
        private fun scheduleRecyclerStateCommit() {
            if (profile != GroupBarHostProfile.WX_8080 || isNativeList || recyclerStateCommitPosted) return
            if (!pendingSwitchReset && pendingRecyclerInsetDelta == 0) return
            if (pendingSwitchReset && !recyclerSwitchCommitReady) return
            val list = viewRef.get() ?: return
            if (pendingSwitchReset && !recyclerDataLaidOut(list)) return
            recyclerStateCommitPosted = true
            list.post {
                recyclerStateCommitPosted = false
                if (disposed || userInteracting || nativeHeaderOpen()) return@post
                if (pendingSwitchReset) {
                    if (recyclerSwitchCommitReady) resetAfterData.run()
                } else {
                    applyPendingRecyclerInsetDelta()
                }
            }
        }
        private fun applyPendingRecyclerInsetDelta() {
            if (disposed || userInteracting || nativeHeaderOpen() || pendingRecyclerInsetDelta == 0) return
            val list = viewRef.get() ?: return
            if (list.isLayoutRequested) return
            val positionMethod = recyclerChildPositionMethod ?: return
            val selectionMethod = recyclerSelectionMethod ?: return
            val parent = list as? ViewGroup ?: return
            var anchorPosition = -1
            var anchorTop = 0
            for (index in 0 until parent.childCount) {
                val child = parent.getChildAt(index)
                if (child.visibility != View.VISIBLE || child.bottom <= list.paddingTop ||
                    child.top >= list.height - list.paddingBottom
                ) continue
                val position = runCatching { positionMethod.invoke(list, child) as? Int ?: -1 }.getOrDefault(-1)
                if (position >= 0) {
                    anchorPosition = position
                    anchorTop = child.top - list.paddingTop
                    break
                }
            }
            if (anchorPosition < 0) return
            val delta = pendingRecyclerInsetDelta
            val finalOffset = scrollField.getInt(list)
            val targetOffset = anchorTop + delta
            var selectionSucceeded = false
            runCatching {
                scrollField.setInt(list, targetOffset)
                selectionMethod.invoke(list, anchorPosition)
            }
                .onSuccess { selectionSucceeded = true }
                .onFailure { HLog.e("[Hchat:GroupBar] RecyclerView 横栏偏移定位失败", it) }
            val offsetRestored = runCatching { scrollField.setInt(list, finalOffset) }
                .onFailure { HLog.e("[Hchat:GroupBar] RecyclerView 原生偏移恢复失败", it) }
                .isSuccess
            if (selectionSucceeded && offsetRestored) {
                pendingRecyclerInsetDelta = 0
                initialAlignmentPending = false
            }
        }
        private fun recyclerDataLaidOut(list: View): Boolean {
            if (list.isLayoutRequested) return false
            val itemCount = recyclerItemCountMethod?.let { method ->
                runCatching { (method.invoke(adapter) as? Number)?.toInt() }.getOrNull()
            }
            if (itemCount == 0) return true
            val parent = list as? ViewGroup ?: return false
            val positionMethod = recyclerChildPositionMethod ?: return false
            for (index in 0 until parent.childCount) {
                val child = parent.getChildAt(index)
                if (child.visibility != View.VISIBLE) continue
                val position = runCatching {
                    positionMethod.invoke(list, child) as? Int ?: -1
                }.getOrDefault(-1)
                if (position >= 0 && (itemCount == null || position < itemCount)) return true
            }
            return false
        }
        private val detachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                // Removing a sibling while ViewGroup dispatches detach corrupts its child loop.
                main.post { if (!v.isAttachedToWindow) { dispose(); if (sessions[v] === this@Session) sessions.remove(v) } }
            }
        }
        init {
            if (controllerEnabledField?.getBoolean(view) == true) {
                val controller = controllerField.get(view)
                check(controller != null && controllerOffsetField?.declaringClass?.isInstance(controller) == true) {
                    "8.0.80 active TaskBar controller or n:int field is unavailable"
                }
            }
            (adapter as? ListAdapter)?.registerDataSetObserver(switchObserver)
            observeRecyclerAdapterUpdates()
            bar.addView(strip, ViewGroup.LayoutParams(-2, -1))
            parent.addView(bar, RelativeLayout.LayoutParams(-1, dp(44)))
            bar.addOnLayoutChangeListener(layoutListener); view.addOnAttachStateChangeListener(detachListener)
            view.addOnLayoutChangeListener(positionListener)
            // HomeSidePanel verifies hb in Toolbar and ez/ih as the 8.0.78 title hosts.
            val decor = view.rootView
            for (name in listOf("ez", "hb", "ih")) {
                val id = view.resources.getIdentifier(name, "id", view.context.packageName)
                val candidate = if (id != 0) decor.findViewById<View>(id) else null
                if (candidate != null && candidate !== parent && candidate !== view) {
                    titleAnchor = candidate
                    val chain = ArrayList<View>()
                    var node: View? = candidate
                    while (node != null) { chain += node; node = node.parent as? View }
                    titleChain = chain
                    candidate.addOnLayoutChangeListener(positionListener)
                    break
                }
            }
            parent.addOnLayoutChangeListener(positionListener)
            parent.viewTreeObserver.addOnPreDrawListener(preDrawListener)
        }
        fun refreshPosition() { if (!disposed) { safePosition(); syncHeaderVisibility() } }
        fun nativeInsetChanged() {
            positionDirty = true
            val list = viewRef.get() ?: return
            val lp = list.layoutParams as RelativeLayout.LayoutParams
            nativeTopMargin = lp.topMargin
            if (bar.visibility == View.VISIBLE) positionBar()
        }
        fun userTouchStarted() {
            // Defer programmatic positioning while a gesture is active. A normal list
            // gesture cancels stale positioning on release; a TaskBar header transition
            // keeps the pending group reset until the header closes.
            userInteracting = true
            touchStartedWithHeaderOpen = nativeHeaderOpen()
            headerTransitionDuringTouch = false
            main.removeCallbacks(recyclerSwitchQuietPeriod)
            main.removeCallbacks(resetAfterData)
        }
        fun userTouchEnded() {
            userInteracting = false
            if (pendingSwitchReset && !touchStartedWithHeaderOpen &&
                !headerTransitionDuringTouch && !nativeHeaderOpen()
            ) {
                pendingSwitchReset = false
                listSwitchDataReady = false
                recyclerSwitchDataReady = false
                recyclerSwitchCommitReady = false
            }
            touchStartedWithHeaderOpen = false
            headerTransitionDuringTouch = false
            // Post after native dispatch so onOpenHeader state has been committed first.
            main.removeCallbacks(drainReload); main.post(drainReload)
            if (pendingSwitchReset && isNativeList && listSwitchDataReady && !nativeHeaderOpen()) {
                main.removeCallbacks(resetAfterData)
                main.post(resetAfterData)
            }
            scheduleRecyclerStateCommit()
        }
        fun switchGroup() {
            pendingSwitchReset = true
            listSwitchDataReady = false
            recyclerSwitchDataReady = false
            recyclerSwitchCommitReady = false
            main.removeCallbacks(recyclerSwitchQuietPeriod)
            userInteracting = false
            // Commit positioning once, with the NEW data; never force-close a header.
            // The old result must not be repositioned before the new result exists.
            reload()
        }
        private fun nativeHeaderOpen(): Boolean {
            val list = viewRef.get() ?: return headerOpen
            return headerOpen || openField.getBoolean(list)
        }
        private fun selectNativeTop(list: View): Boolean {
            return try {
                if (list is ListView) {
                    val first = KavaReflector.findMethodRecursive(list.javaClass, "getFirstHeaderVisible")
                        ?.invoke(list) as? Int ?: return false
                    list.setSelectionFromTop(first, scrollField.getInt(list) - list.paddingTop)
                } else {
                    val method = KavaReflector.findMethodRecursive(
                        list.javaClass,
                        "setSelectionWithOffset",
                        Int::class.javaPrimitiveType!!
                    ) ?: return false
                    method.invoke(list, 0)
                }
                true
            } catch (error: Throwable) {
                HLog.e("[Hchat:GroupBar] 返回原生会话顶部失败", error)
                false
            }
        }
        fun cancelPendingSwitchReset() {
            pendingSwitchReset = false
            listSwitchDataReady = false
            recyclerSwitchDataReady = false
            recyclerSwitchCommitReady = false
            main.removeCallbacks(recyclerSwitchQuietPeriod)
            main.removeCallbacks(resetAfterData)
        }
        fun reload(force: Boolean = false) {
            // A disabled pass must reset the adapter once without a query snapshot,
            // replacing the old filtered rows with the full native conversation list.
            if (disposed || (!force && (destroyed || (enabled && !ready)))) return
            if (!force && (userInteracting || nativeHeaderOpen())) { reloadDeferred = true; return }
            reloadDeferred = false
            if (!disposed && viewRef.get()?.isAttachedToWindow == true) runCatching { reset.invoke(adapter) }
                .onFailure { HLog.e("[Hchat:GroupBar] 原生重载失败", it) }
        }
        fun render() {
            val list = viewRef.get() ?: return
            hasVisibleGroups = groups.any { it.enabled }
            val visible = enabled && hasVisibleGroups
            if (!visible) bar.visibility = View.GONE
            strip.removeAllViews()
            val floating = prefs.getInt(GroupBarStore.STYLE, 0) == 1
            val alpha = ((100 - prefs.getInt(GroupBarStore.ALPHA, 0).coerceIn(0, 100)) * 255 / 100)
            val dark = list.resources.configuration.uiMode and 0x30 == 0x20
            val monet = MonetSurfaces.current(dark)
            val selectedColor = monet?.primary ?: 0xff1677ff.toInt()
            val normalColor = if (dark) Color.WHITE else Color.DKGRAY
            val backgroundColor = when {
                monet == null -> if (dark) 0xff202020.toInt() else 0xfff8f8f8.toInt()
                floating -> monet.surface
                else -> monet.page
            }
            // The user's transparency setting still applies on top of the floating glass tint.
            val tintAlpha = if (monet != null && floating) (alpha * if (dark) 0.55f else 0.58f).roundToInt() else alpha
            bar.background = GradientDrawable().apply {
                setColor((backgroundColor and 0x00ffffff) or (tintAlpha shl 24))
                cornerRadius = if (floating) dp(22).toFloat() else 0f
            }
            val params = bar.layoutParams as RelativeLayout.LayoutParams
            floatingInset = if (floating) dp(2) else 0
            params.setMargins(if (floating) dp(8) else 0, nativeTopMargin + floatingInset, if (floating) dp(8) else 0, 0)
            params.addRule(RelativeLayout.ALIGN_PARENT_TOP)
            bar.layoutParams = params
            if (visible) { positionBar(); ensureBarOnTop() }
            val visibleGroups = groups.filter { it.enabled }
            visibleGroups.forEach { group ->
                val text = TextView(list.context).apply {
                    this.text = group.name; textSize = 14f; gravity = Gravity.CENTER; isSingleLine = true
                    setTextColor(if (group.id == selected) selectedColor else normalColor)
                    setOnClickListener {
                        if (selected != group.id) {
                            select(group.id)
                            for (i in 0 until strip.childCount) (strip.getChildAt(i) as TextView).setTextColor(
                                if (visibleGroups.getOrNull(i)?.id == selected) selectedColor else normalColor)

                        }
                    }
                    var longPressed = false
                    var dragged = false
                    var downRawX = 0f
                    var targetIndex = -1
                    setOnLongClickListener {
                        longPressed = true; sortingTab = true
                        bar.requestDisallowInterceptTouchEvent(true)
                        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        true
                    }
                    setOnTouchListener { _, event ->
                        when (event.actionMasked) {
                            android.view.MotionEvent.ACTION_DOWN -> {
                                downRawX = event.rawX; longPressed = false; dragged = false
                                targetIndex = visibleGroups.indexOfFirst { it.id == group.id }
                                false
                            }
                            android.view.MotionEvent.ACTION_MOVE -> {
                                if (!longPressed) false else {
                                    val delta = event.rawX - downRawX
                                    if (kotlin.math.abs(delta) > android.view.ViewConfiguration.get(context).scaledTouchSlop) dragged = true
                                    if (dragged) {
                                        translationX = delta
                                        this.alpha = 0.7f
                                        val cell = width.coerceAtLeast(1)
                                        targetIndex = ((left + cell / 2f + delta) / cell).toInt().coerceIn(0, visibleGroups.lastIndex)
                                    }
                                    true
                                }
                            }
                            android.view.MotionEvent.ACTION_UP -> {
                                if (!longPressed) false else {
                                    translationX = 0f; this.alpha = 1f
                                    parent?.requestDisallowInterceptTouchEvent(false)
                                    if (dragged) {
                                        val targetId = visibleGroups.getOrNull(targetIndex)?.id
                                        val ordered = groups.toMutableList()
                                        val from = ordered.indexOfFirst { it.id == group.id }
                                        val to = ordered.indexOfFirst { it.id == targetId }
                                        if (from >= 0 && to >= 0 && from != to) {
                                            ordered.add(to, ordered.removeAt(from))
                                            GroupBarStore.save(list.context, ordered)
                                        }
                                    }
                                    longPressed = false; sortingTab = false
                                    true
                                }
                            }
                            android.view.MotionEvent.ACTION_CANCEL -> {
                                translationX = 0f; this.alpha = 1f; longPressed = false; sortingTab = false
                                parent?.requestDisallowInterceptTouchEvent(false)
                                false
                            }
                            else -> longPressed
                        }
                    }
                }
                strip.addView(text, LinearLayout.LayoutParams(1, -1))
            }
            val previousInset = appliedScrollInset
            applyNativeOffset(visible)
            val insetDelta = appliedScrollInset - previousInset
            if (insetDelta != 0) {
                if (list is ListView && !userInteracting && !nativeHeaderOpen() &&
                    list.childCount > 0 && !list.isLayoutRequested
                ) {
                    val first = list.firstVisiblePosition
                    val firstTop = list.getChildAt(0).top
                    // ListView's native method uses this top verbatim (no second s addition).
                    list.setSelectionFromTop(first, firstTop - list.paddingTop + insetDelta)
                    initialAlignmentPending = false
                } else if (profile == GroupBarHostProfile.WX_8080 && !isNativeList &&
                    !(initialAlignmentPending && !userInteracting && !nativeHeaderOpen())
                ) {
                    // Defer while a TaskBar header or user gesture owns the viewport.
                    // The correction later retains its first visible adapter row.
                    pendingRecyclerInsetDelta += insetDelta
                    scheduleRecyclerStateCommit()
                } else if (!userInteracting && !nativeHeaderOpen()) {
                    initialAlignmentPending = true
                }
            }
            syncHeaderVisibility()
            resize(bar.width)
        }
        private fun titleOpaque(): Boolean = titleChain.isNotEmpty() && titleChain.all {
            it.visibility == View.VISIBLE && it.alpha >= 0.99f && it.scaleY >= 0.99f
        }
        private fun titleTranslation(view: View): Int {
            var current: View? = view
            var translation = 0f
            while (current != null) {
                translation += current.translationY
                current = current.parent as? View
            }
            return translation.toInt()
        }
        private fun ensureBarOnTop() {
            val parent = parentRef.get() ?: return
            if (bar.parent === parent && parent.indexOfChild(bar) != parent.childCount - 1) bar.bringToFront()
            if (bar.visibility == View.VISIBLE) {
                bar.translationZ = maxOf(bar.translationZ, 1f)
                bar.elevation = maxOf(bar.elevation, dp(1).toFloat())
            }
        }
        // No layout, reflection, allocations or list selection on the scrolling path.
        private fun syncFixedPosition() {
            if (bar.visibility != View.VISIBLE) return
            val target = stableWindowTop ?: return
            bar.getLocationInWindow(barPosition)
            val delta = target + floatingInset - barPosition[1]
            if (delta != 0) bar.translationY += delta.toFloat()
        }
        fun availableFooterSpace(nativeSpace: Float): Float = nativeSpace - appliedScrollInset
        private fun safePosition() {
            runCatching { positionBar() }.onFailure { HLog.e("[Hchat:GroupBar] 横栏定位失败", it) }
        }
        private fun positionBar() {
            val list = viewRef.get() ?: return
            val lp = list.layoutParams as RelativeLayout.LayoutParams
            // A later native title/inset update is transferred to the bar once.
            nativeTopMargin = lp.topMargin
            val bp = bar.layoutParams as RelativeLayout.LayoutParams
            val parent = parentRef.get() ?: return
            val anchor = titleAnchor
            // A hidden title is a TaskBar transition, never a new zero-height anchor.
            // Retain the last measured closed-home coordinate until native geometry is valid.
            val titleBottom = if (anchor != null && anchor.isShown && anchor.height > 0 && !nativeHeaderOpen()) {
                anchor.getLocationInWindow(titlePosition)
                parent.getLocationInWindow(parentPosition)
                val measured = (titlePosition[1] + anchor.height - titleTranslation(anchor) - parentPosition[1] + titleTranslation(parent) - parent.paddingTop).coerceAtLeast(0)
                if (measured > 0) {
                    stableTitleTop = measured
                    stableWindowTop = titlePosition[1] + anchor.height - titleTranslation(anchor)
                }
                stableTitleTop ?: return
            } else stableTitleTop ?: return
            val top = titleBottom + floatingInset
            if (bp.topMargin != top) { bp.topMargin = top; bar.layoutParams = bp }
            positionDirty = false
        }
        private fun applyNativeOffset(active: Boolean) {
            val list = viewRef.get() ?: return
            if (nativeOffsetUpdating) return
            val current = scrollField.getInt(list)
            val base = nativeScrollOffset ?: current.also { nativeScrollOffset = it }
            val mirrorRequired = controllerEnabledField?.getBoolean(list) == true
            val mirrorEnabled = controllerEnabledField?.getBoolean(list) != false
            val controller = if (mirrorEnabled) controllerField.get(list) else null
            val controllerOffset = controller?.let { owner ->
                controllerOffsetField ?: KavaReflector.findFieldRecursive(owner.javaClass, "n")
                    ?.apply { isAccessible = true }
            }
            if ((mirrorRequired && controller == null) || (controller != null && controllerOffset == null)) {
                if (!controllerFailureLogged) {
                    controllerFailureLogged = true
                    HLog.e("[Hchat:GroupBar] TaskBar controller n:int 不可用，跳过横栏偏移以保持原生状态")
                }
                val restored = runCatching {
                    if (current != base) scrollField.setInt(list, base)
                }.onFailure { HLog.e("[Hchat:GroupBar] controller 不可用时恢复原生列表偏移失败", it) }
                    .isSuccess
                if (restored) appliedScrollInset = 0
                return
            }
            val reserve = if (active) reserveHeight + floatingInset else 0
            // Keep the native viewport and clipping unchanged. The same offset is
            // consumed by selection, title translation and TaskBar animations.
            if (current != base + reserve) scrollField.setInt(list, base + reserve)
            // Track the list field as soon as it is written. Controller reflection
            // can fail independently; after x1() must still know whether w2 includes
            // our reserve so it can recover without adding the reserve twice.
            appliedScrollInset = reserve
            // Keep the mirrored native animation offset aligned when its ABI is active.
            if (mirrorEnabled && controller != null) controllerOffset?.setInt(controller, base + reserve)
        }
        private fun writeNativeControllerOffset(offset: Int) {
            val list = viewRef.get() ?: return
            if (controllerEnabledField?.getBoolean(list) == false) return
            val controller = controllerField.get(list)
            val controllerOffset = if (controller == null) null else controllerOffsetField
                ?: KavaReflector.findFieldRecursive(controller.javaClass, "n")?.apply { isAccessible = true }
            if (controller == null || controllerOffset == null) {
                if (!controllerFailureLogged) {
                    controllerFailureLogged = true
                    HLog.e("[Hchat:GroupBar] TaskBar controller n:int 不可用，跳过偏移同步")
                }
                return
            }
            if (controllerOffset.getInt(controller) != offset) controllerOffset.setInt(controller, offset)
        }
        fun beforeNativeOffset() {
            // C/y1 first snapshots the PREVIOUS final offset, then overwrites s/v2
            // with a fresh base. Retain that final value for its equality comparison.
            nativeOffsetUpdating = true
            offsetAppliedDuringUpdate = false
        }
        fun beforeTaskBarResize(taskBar: Any) {
            if (!nativeOffsetUpdating) return
            val list = viewRef.get() ?: return
            // This field holds the actual native TaskBar; ignore unrelated containers.
            if (KavaReflector.findFieldRecursive(list.javaClass, if (list is ListView) "i" else "Y2")?.apply { isAccessible = true }?.get(list) === taskBar) {
                beforeNativeSelection()
            }
        }
        fun beforeNativeSelection() {
            if (!nativeOffsetUpdating || offsetAppliedDuringUpdate) return
            val list = viewRef.get() ?: return
            nativeScrollOffset = scrollField.getInt(list)
            nativeOffsetUpdating = false
            applyNativeOffset(enabled && hasVisibleGroups)
            nativeOffsetUpdating = true
            offsetAppliedDuringUpdate = true
        }
        fun afterNativeOffset() {
            val list = viewRef.get() ?: return
            nativeOffsetUpdating = false
            if (!offsetAppliedDuringUpdate) nativeScrollOffset = scrollField.getInt(list)
            applyNativeOffset(enabled && hasVisibleGroups)
            offsetAppliedDuringUpdate = false
            // Native C/y1 already owns orientation/inset positioning. Never force a second
            // selection here: it can run during a pull gesture or TaskBar transition.
        }
        fun beforeNativeOffset8080() {
            if (profile != GroupBarHostProfile.WX_8080) return
            val list = viewRef.get() ?: return
            // x1() replaces w2 with an absolute native offset. Remove our previous
            // reserve first so its old/new comparison stays entirely native.
            val baseline = scrollField.getInt(list) - appliedScrollInset
            nativeScrollOffset = baseline
            if (appliedScrollInset != 0) {
                if (scrollField.getInt(list) != baseline) scrollField.setInt(list, baseline)
                // The list is now at its native baseline. Commit that fact before
                // touching the separately reflected controller so the after-hook
                // can recover correctly if controller access fails.
                appliedScrollInset = 0
            }
            nativeOffsetUpdating = true
            offsetAppliedDuringUpdate = false
            writeNativeControllerOffset(baseline)
        }
        fun beforeNativeSelection8080() {
            if (profile != GroupBarHostProfile.WX_8080 || !nativeOffsetUpdating || offsetAppliedDuringUpdate) return
            val list = viewRef.get() ?: return
            // x1() reaches setSelectionWithOffset(1) only after writing the fresh
            // native baseline to w2/controller; attach the reserve to that baseline
            // before native selection consumes the offset.
            nativeScrollOffset = scrollField.getInt(list)
            nativeOffsetUpdating = false
            applyNativeOffset(enabled && hasVisibleGroups)
            nativeOffsetUpdating = true
            offsetAppliedDuringUpdate = true
        }
        fun afterNativeOffset8080() {
            if (profile != GroupBarHostProfile.WX_8080) return
            val list = viewRef.get() ?: return
            nativeOffsetUpdating = false
            // The selection hook may have already added the reserve. Record only
            // the native baseline, then make the final offset/controller pair idempotent.
            nativeScrollOffset = scrollField.getInt(list) - appliedScrollInset
            applyNativeOffset(enabled && hasVisibleGroups)
            offsetAppliedDuringUpdate = false
        }
        fun headerState(open: Boolean) {
            if (userInteracting && headerOpen != open) headerTransitionDuringTouch = true
            headerOpen = open
            if (open) {
                // Pause a pending group switch during the native header transition.
                // The new data may arrive while it is open; preserve readiness and
                // commit only after the header closes.
                main.removeCallbacks(recyclerSwitchQuietPeriod)
                main.removeCallbacks(resetAfterData)
            }
            syncHeaderVisibility()
            ensureBarOnTop()
            if (!open) {
                safePosition()
                main.removeCallbacks(drainReload); main.post(drainReload)
                if (pendingSwitchReset && isNativeList && listSwitchDataReady) {
                    main.removeCallbacks(resetAfterData)
                    main.post(resetAfterData)
                } else if (pendingSwitchReset && !isNativeList && recyclerSwitchDataReady &&
                    !recyclerSwitchCommitReady
                ) {
                    main.removeCallbacks(recyclerSwitchQuietPeriod)
                    main.postDelayed(recyclerSwitchQuietPeriod, RECYCLER_SWITCH_QUIET_MS)
                }
                scheduleRecyclerStateCommit()
            }
        }
        fun syncHeaderVisibility() {
            // Positive title translation also occurs during a harmless bounce. Only the
            // verified native open state owns visibility; never infer open from distance.
            val open = nativeHeaderOpen()
            val titleReady = titleAnchor?.let { it.isShown && it.height > 0 } == true && titleOpaque()
            val visible = enabled && hasVisibleGroups && !open && titleReady
            if (visible && initialAlignmentPending && !userInteracting) {
                viewRef.get()?.let { list ->
                    // The title can become visible before cold-start adapter rows exist.
                    if (list is ViewGroup && list.childCount > 0 && !list.isLayoutRequested) {
                        if (selectNativeTop(list)) initialAlignmentPending = false
                    }
                }
            }
            if (visible && (positionDirty || bar.visibility != View.VISIBLE)) safePosition()
            val listReady = viewRef.get()?.let { !it.isLayoutRequested } == true
            val visibility = when {
                !enabled || !hasVisibleGroups -> View.GONE
                visible && stableTitleTop != null && !initialAlignmentPending && listReady -> View.VISIBLE
                else -> View.INVISIBLE
            }
            if (bar.visibility != visibility) {
                bar.visibility = visibility
            }
            if (!open && !userInteracting &&
                (pendingSwitchReset && recyclerSwitchDataReady || pendingRecyclerInsetDelta != 0)
            ) scheduleRecyclerStateCommit()
        }
        private fun restoreAvoidance() {
            applyNativeOffset(false)
            if (appliedScrollInset == 0) nativeScrollOffset = null
        }
        private fun resize(width: Int) {
            if (width <= 0 || strip.childCount == 0) return
            val cell = width / minOf(6, strip.childCount)
            for (i in 0 until strip.childCount) {
                val child = strip.getChildAt(i)
                if (child.layoutParams.width != cell) child.layoutParams = LinearLayout.LayoutParams(cell, -1)
            }
        }
        fun dispose() {
            if (disposed) return
            disposed = true
            pendingSwitchReset = false
            recyclerSwitchDataReady = false
            recyclerSwitchCommitReady = false
            main.removeCallbacks(recyclerSwitchQuietPeriod)
            main.removeCallbacks(resetAfterData)
            main.removeCallbacks(drainReload)
            reloadDeferred = false
            (adapter as? ListAdapter)?.unregisterDataSetObserver(switchObserver)
            adapterUpdateHooks.asReversed().forEach { runCatching { HookRegistry.get().unhook(it) } }
            adapterUpdateHooks.clear()
            viewRef.get()?.let { view ->
                view.removeOnAttachStateChangeListener(detachListener)
                view.removeOnLayoutChangeListener(positionListener)
                restoreAvoidance()
            }
            titleAnchor?.removeOnLayoutChangeListener(positionListener)
            titleAnchor = null
            titleChain = emptyList()
            parentRef.get()?.let { host ->
                host.removeOnLayoutChangeListener(positionListener)
                if (host.viewTreeObserver.isAlive) host.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
            }
            bar.removeOnLayoutChangeListener(layoutListener)
            val parent = parentRef.get()
            main.post { if (parent != null && bar.parent === parent) parent.removeView(bar) }
        }
        private fun dp(value: Int) = (value * bar.resources.displayMetrics.density + .5f).toInt()
    }
    @Synchronized fun destroy() {
        if (destroyed) return
        destroyed = true; enabled = false; filter = GroupBarFilter(null)
        fun release(block: () -> Unit) {
            try { block() } catch (error: Throwable) { HLog.e("[Hchat:GroupBar] 资源释放失败", error) }
        }
        release { if (installed) prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        release { querySubscription?.unsubscribe() }; querySubscription = null
        release { changes?.unsubscribe() }; changes = null
        hooks.toList().forEach { hook -> release { HookRegistry.get().unhook(hook) } }; hooks.clear()
        release { main.removeCallbacksAndMessages(null) }
        sessions.values.toList().forEach { session ->
            release { session.reload(force = true) }; release { session.dispose() }
        }
        sessions.clear(); sources.clear()
        release { worker.shutdownNow() }
        synchronized(sqlCache) { sqlCache.clear() }
    }
}
