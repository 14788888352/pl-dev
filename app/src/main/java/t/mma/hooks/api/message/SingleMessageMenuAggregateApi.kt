package t.mma.hooks.api.message

import android.view.Menu
import android.view.MenuItem
import android.view.SubMenu
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.callbacks.XCallback
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Groups existing Hchat items while routing clicks through their original MenuItem objects. */
object SingleMessageMenuAggregateApi {
    const val GROUP_ITEM_ID: Int = 0x48434D47
    const val GROUP_TITLE: String = "Hchat操作"

    private const val SCRIPT_MESSAGE_ITEM_START = 0x48486000
    private val STATIC_ACTION_ITEM_IDS = setOf(
        SingleMessageMenuLocator.HCHAT_REPEAT_MENU_ITEM_ID,
        SingleMessageMenuLocator.HCHAT_FORWARD_MENU_ITEM_ID,
        0x48434553, // EmojiSaveFeature
        0x48434544, // EditMessageFeature
        0x4843414E, // ConversationAnalysisMessageMenuRuntime
        0x48435456, // TextVoiceRuntime
        0x48435857, // AskXiaoweiFeature
        0x48435650, // VoicePreviewFeature, when present on this shared menu entry
        0x48435646, // VoiceForwardFeature chat action, when present on this shared menu entry
        0x48435653  // VoiceForwardFeature chat action, when present on this shared menu entry
    )

    private data class ItemSnapshot(
        val original: MenuItem,
        val groupId: Int,
        val itemId: Int,
        val order: Int,
        val title: CharSequence,
        val icon: android.graphics.drawable.Drawable?,
        val visible: Boolean,
        val enabled: Boolean,
        val checkable: Boolean,
        val checked: Boolean,
        val alphabeticShortcut: Char,
        val numericShortcut: Char,
        val contentDescription: CharSequence?,
        val tooltip: CharSequence?
    )

    private data class ItemVisibility(
        val item: WeakReference<MenuItem>,
        val visible: Boolean
    )

    private data class MenuMutation(
        val menu: WeakReference<Menu>,
        val items: List<ItemVisibility>
    )

    private class InstallState(
        val active: AtomicBoolean = AtomicBoolean(true),
        val originalsByChild: MutableMap<MenuItem, WeakReference<MenuItem>> =
            Collections.synchronizedMap(WeakHashMap()),
        val unsupportedMenuTypes: MutableSet<String> = ConcurrentHashMap.newKeySet(),
        val mutations: MutableList<MenuMutation> = Collections.synchronizedList(ArrayList())
    )

    /**
     * Installs against the verified single-message menu callbacks. `excludedTitles`
     * carries the existing hide-menu preference so hidden actions stay hidden after
     * aggregation.
     */
    @JvmStatic
    fun install(
        context: FeatureContext,
        excludedTitles: () -> Set<String>,
        logger: (String, Throwable?) -> Unit
    ): AutoCloseable? {
        val state = InstallState()
        val hooks = ArrayList<XC_MethodHook.Unhook>()
        val createMethods = SingleMessageMenuLocator.menuCreateMethods(context, logger)
            .distinctBy { it.toGenericString() }
        val clickMethods = SingleMessageMenuLocator.menuClickMethods(context, logger)
            .distinctBy { it.toGenericString() }

        var createHooked = 0
        createMethods.forEach { method ->
            if (hook(method, hooks, logger, "单消息菜单聚合创建 Hook", object : XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!state.active.get()) return
                    (param.args?.getOrNull(0) as? Menu)?.let { restoreMenu(it, state) }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!state.active.get()) return
                    val menu = param.args?.getOrNull(0) as? Menu ?: run {
                        val type = param.args?.getOrNull(0)?.javaClass?.name ?: "null"
                        if (state.unsupportedMenuTypes.add(type)) {
                            logger("单消息菜单聚合跳过：菜单参数未实现 android.view.Menu，类型=$type", null)
                        }
                        return
                    }
                    runCatching { aggregate(menu, state, excludedTitles) }
                        .onFailure { logger("单消息菜单聚合失败: ${method.toGenericString()}", it) }
                }
            })) createHooked++
        }

        var clickHooked = 0
        clickMethods.forEach { method ->
            if (hook(method, hooks, logger, "单消息菜单聚合点击 Hook", object : XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!state.active.get()) return
                    val args = param.args ?: return
                    // SingleMessageMenuLocator verifies (MenuItem, int) -> void.
                    if (args.size != 2) return
                    val child = args[0] as? MenuItem ?: return
                    val original = state.originalsByChild[child]?.get() ?: return
                    // Keep the host-supplied int argument unchanged; existing module hooks
                    // receive the original item identity and their captured bindings.
                    args[0] = original
                }
            })) clickHooked++
        }

        if (createHooked == 0 || clickHooked == 0) {
            logger("单消息菜单聚合 Hook 未完整安装: create=$createHooked click=$clickHooked", null)
            state.active.set(false)
            hooks.asReversed().forEach { runCatching { HookRegistry.get().unhook(it) } }
            state.originalsByChild.clear()
            return null
        }

        logger("单消息菜单聚合 Hook 已安装: create=$createHooked click=$clickHooked", null)
        return AutoCloseable {
            if (state.active.compareAndSet(true, false)) {
                state.originalsByChild.clear()
                restoreAllMenus(state)
                hooks.asReversed().forEach { handle ->
                    runCatching { HookRegistry.get().unhook(handle) }
                        .onFailure { logger("单消息菜单聚合 Hook 释放失败", it) }
                }
            }
        }
    }

    private fun hook(
        method: Method,
        hooks: MutableList<XC_MethodHook.Unhook>,
        logger: (String, Throwable?) -> Unit,
        label: String,
        callback: XC_MethodHook
    ): Boolean {
        if (Modifier.isAbstract(method.modifiers) || method.declaringClass.isInterface) return false
        return runCatching {
            hooks += HookRegistry.get().hook(
                KavaReflector.accessible(method) ?: method,
                callback
            )
            true
        }.onFailure { logger("$label 安装失败: ${method.toGenericString()}", it) }
            .getOrDefault(false)
    }

    private fun aggregate(
        menu: Menu,
        state: InstallState,
        excludedTitles: () -> Set<String>
    ) {
        if (menu.findItem(GROUP_ITEM_ID) != null) return

        val excluded = runCatching { excludedTitles().mapTo(HashSet<String>()) { it.trim() } }
            .getOrDefault(emptySet())
        val snapshots = (0 until menu.size()).mapNotNull { index ->
            val item = runCatching { menu.getItem(index) }.getOrNull() ?: return@mapNotNull null
            if (!isHchatAction(item.itemId) || item.itemId == GROUP_ITEM_ID || item.hasSubMenu()) {
                return@mapNotNull null
            }
            ItemSnapshot(
                original = item,
                groupId = item.groupId,
                itemId = item.itemId,
                order = item.order,
                title = item.title ?: "",
                icon = item.icon,
                visible = item.isVisible,
                enabled = item.isEnabled,
                checkable = item.isCheckable,
                checked = item.isChecked,
                alphabeticShortcut = item.alphabeticShortcut,
                numericShortcut = item.numericShortcut,
                contentDescription = if (android.os.Build.VERSION.SDK_INT >= 26) item.contentDescription else null,
                tooltip = if (android.os.Build.VERSION.SDK_INT >= 26) item.tooltipText else null
            )
        }
        if (snapshots.isEmpty()) return

        val groupHidden = GROUP_TITLE in excluded
        val candidates = if (groupHidden) emptyList() else snapshots.filter { snapshot ->
            snapshot.visible && snapshot.title.toString().trim() !in excluded
        }
        if (candidates.isEmpty()) {
            val toHide = snapshots.filter { snapshot ->
                snapshot.visible && (groupHidden || snapshot.title.toString().trim() in excluded)
            }
            hideOriginals(menu, state, toHide)
            return
        }

        val maxOrder = (0 until menu.size())
            .mapNotNull { index -> runCatching { menu.getItem(index).order }.getOrNull() }
            .maxOrNull() ?: 0
        val groupOrder = if (maxOrder < Int.MAX_VALUE) maxOrder + 1 else maxOrder
        val subMenu = runCatching {
            menu.addSubMenu(0, GROUP_ITEM_ID, groupOrder, GROUP_TITLE)
        }.getOrElse { throw IllegalStateException("Menu.addSubMenu failed for ${menu.javaClass.name}", it) }

        val created = ArrayList<Pair<ItemSnapshot, MenuItem>>(candidates.size)
        try {
            candidates.forEach { snapshot ->
                val child = addChild(subMenu, snapshot)
                created += snapshot to child
            }

            check(created.all { (snapshot, child) -> subMenu.findItem(snapshot.itemId) === child }) {
                "SubMenu child items were not retained by the Menu implementation"
            }
            created.forEach { (snapshot, child) ->
                state.originalsByChild[child] = WeakReference(snapshot.original)
            }
            hideOriginals(menu, state, snapshots.filter { it.visible })
        } catch (error: Throwable) {
            created.forEach { (snapshot, child) ->
                state.originalsByChild.remove(child)
                runCatching { subMenu.removeItem(snapshot.itemId) }
            }
            runCatching { menu.removeItem(GROUP_ITEM_ID) }
            snapshots.forEach { snapshot ->
                runCatching { snapshot.original.isVisible = snapshot.visible }
            }
            removeMutation(menu, state)
            throw error
        }
    }

    private fun hideOriginals(menu: Menu, state: InstallState, snapshots: List<ItemSnapshot>) {
        if (snapshots.isEmpty()) return
        try {
            snapshots.forEach { it.original.isVisible = false }
            synchronized(state.mutations) {
                state.mutations.removeAll { it.menu.get() == null }
                state.mutations += MenuMutation(
                    menu = WeakReference(menu),
                    items = snapshots.map { ItemVisibility(WeakReference(it.original), it.visible) }
                )
            }
        } catch (error: Throwable) {
            snapshots.forEach { snapshot ->
                runCatching { snapshot.original.isVisible = snapshot.visible }
            }
            removeMutation(menu, state)
            throw error
        }
    }

    private fun restoreMenu(menu: Menu, state: InstallState) {
        val mutations = synchronized(state.mutations) {
            val matching = state.mutations.filter { it.menu.get() === menu }
            state.mutations.removeAll(matching.toSet())
            matching
        }
        if (mutations.isEmpty()) return
        runCatching { menu.removeItem(GROUP_ITEM_ID) }
        mutations.flatMap { it.items }.forEach { visibility ->
            runCatching { visibility.item.get()?.isVisible = visibility.visible }
        }
    }

    private fun restoreAllMenus(state: InstallState) {
        val mutations = synchronized(state.mutations) {
            state.mutations.toList().also { state.mutations.clear() }
        }
        mutations.forEach { mutation ->
            val menu = mutation.menu.get() ?: return@forEach
            runCatching { menu.removeItem(GROUP_ITEM_ID) }
            mutation.items.forEach { visibility ->
                runCatching { visibility.item.get()?.isVisible = visibility.visible }
            }
        }
    }

    private fun removeMutation(menu: Menu, state: InstallState) {
        synchronized(state.mutations) {
            state.mutations.removeAll { it.menu.get() === menu }
        }
    }

    private fun addChild(subMenu: SubMenu, snapshot: ItemSnapshot): MenuItem {
        val child = subMenu.add(
            snapshot.groupId,
            snapshot.itemId,
            snapshot.order,
            snapshot.title
        )
        child.icon = snapshot.icon
        child.isVisible = snapshot.visible
        child.isEnabled = snapshot.enabled
        child.isCheckable = snapshot.checkable
        child.isChecked = snapshot.checked
        child.setAlphabeticShortcut(snapshot.alphabeticShortcut)
        child.setNumericShortcut(snapshot.numericShortcut)
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            child.contentDescription = snapshot.contentDescription
            child.tooltipText = snapshot.tooltip
        }
        return child
    }

    private fun isHchatAction(itemId: Int): Boolean {
        return itemId in STATIC_ACTION_ITEM_IDS || itemId >= SCRIPT_MESSAGE_ITEM_START
    }
}
