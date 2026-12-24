package t.mma.hooks.api.message

import android.app.Activity
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.graphics.drawable.Drawable
import android.view.Menu
import android.view.MenuItem
import android.view.View
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.callbacks.XCallback
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Collapse only actions already contributed to this particular single-message menu. */
object SingleMessageMenuAggregateApi {
    const val GROUP_ITEM_ID = 0x48434D47
    const val GROUP_TITLE = "Hchat"
    private const val LEGACY_GROUP_TITLE = "Hchat操作"
    private val STATIC_ACTION_ITEM_IDS = setOf(
        SingleMessageMenuLocator.HCHAT_REPEAT_MENU_ITEM_ID,
        SingleMessageMenuLocator.HCHAT_FORWARD_MENU_ITEM_ID,
        0x48434553, // EmojiSaveFeature
        0x48434544, // EditMessageFeature
        0x4843414E, // ConversationAnalysisMessageMenuRuntime
        0x48435456, // TextVoiceRuntime
        0x48435141, // QuoteAiMenu
        0x48435650, // VoicePreviewFeature
        0x48435646, // VoiceForwardFeature: forward
        0x48435653  // VoiceForwardFeature: save
    )
    private val customIcons = Collections.synchronizedMap(WeakHashMap<MenuItem, Drawable>())

    /** Inputs to the aggregate dialog are already ownership-checked; never classify by title. */
    @JvmStatic
    fun isModuleAction(item: MenuItem): Boolean = item.itemId in STATIC_ACTION_ITEM_IDS

    @JvmStatic
    fun customIconFor(item: MenuItem): Drawable? = customIcons[item]

    /**
     * 8.0.80's menu adapter may hand the binding callback a wrapper MenuItem
     * instead of the instance that was inserted into Menu.
     * Keep the identity lookup as the fast path and expose an item-id fallback
     * for that host-only wrapper case.
     */
    @JvmStatic
    fun customIconForItemId(item: MenuItem): Drawable? = synchronized(customIcons) {
        customIcons[item] ?: customIcons.entries.firstOrNull { it.key.itemId == item.itemId }?.value
    }

    @JvmStatic
    fun install(
        context: FeatureContext,
        excludedTitles: () -> Set<String>,
        ownsScriptItem: (MenuItem) -> Boolean,
        showDialog: (Activity, List<MenuItem>, (MenuItem?) -> Unit) -> AutoCloseable,
        createGroupIcon: (() -> Drawable?)? = null,
        standardIconAdd: Boolean = false,
        logger: (String, Throwable?) -> Unit
    ): AutoCloseable? {
        val create = SingleMessageMenuLocator.menuCreateMethods(context, logger).distinct()
        val click = SingleMessageMenuLocator.menuClickMethods(context, logger).distinct()
        if (create.isEmpty() || click.isEmpty()) return null
        val runtime = Runtime(excludedTitles, ownsScriptItem, showDialog, createGroupIcon, standardIconAdd, logger)
        val hooks = ArrayList<XC_MethodHook.Unhook>()
        fun unhook() = hooks.asReversed().forEach { handle ->
            runCatching { HookRegistry.get().unhook(handle) }
                .onFailure { logger("释放消息菜单合并 Hook 失败", it) }
        }
        try {
            for (method in click) {
                hooks += HookRegistry.get().hook(KavaReflector.accessible(method) ?: method,
                    object : XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!runtime.active.get() || param.hasThrowable()) return
                            val args = param.args ?: return
                            val receiver = param.thisObject ?: return
                            val item = args.getOrNull(0) as? MenuItem ?: return
                            val position = args.getOrNull(1) as? Int ?: return
                            // Let WeChat finish the native selection before opening the dialog.
                            runtime.select(item, method, receiver, position)
                        }
                    })
            }
            for (method in create) {
                // afterHook runs in reverse priority order. The hide-menu filter may share
                // this priority, so merge() also applies its exclusions independently.
                hooks += HookRegistry.get().hook(KavaReflector.accessible(method) ?: method,
                    object : XC_MethodHook(XCallback.PRIORITY_HIGHEST) {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (runtime.active.get()) runtime.reset()
                        }

                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (!runtime.active.get() || param.hasThrowable()) return
                            val args = param.args ?: return
                            val menu = args.getOrNull(0) as? Menu ?: return
                            val row = args.getOrNull(1) as? View ?: return
                            runCatching { runtime.merge(menu, row) }
                                .onFailure { logger("合并消息菜单失败，保留原有操作", it) }
                        }
                    })
            }
        } catch (error: Throwable) {
            unhook()
            logger("安装消息菜单合并 Hook 失败", error)
            return null
        }
        runtime.active.set(true)
        return AutoCloseable {
            if (runtime.active.compareAndSet(true, false)) {
                unhook()
                if (Looper.myLooper() === Looper.getMainLooper()) runtime.reset()
                else Handler(Looper.getMainLooper()).post { runtime.reset() }
            }
        }
    }

    private class Runtime(
        val excludedTitles: () -> Set<String>,
        val ownsScriptItem: (MenuItem) -> Boolean,
        val showDialog: (Activity, List<MenuItem>, (MenuItem?) -> Unit) -> AutoCloseable,
        val createGroupIcon: (() -> Drawable?)?,
        val standardIconAdd: Boolean,
        val logger: (String, Throwable?) -> Unit
    ) {
        val active = AtomicBoolean(false)
        // The attached message row, not the process-wide hook, owns the original MenuItems.
        private var current = WeakReference<Binding>(null)

        private inner class Binding(
            val row: View,
            val activity: Activity,
            val entries: MutableList<MenuItem>,
            val original: List<MenuItem>,
            val merged: List<MenuItem>,
            val group: MenuItem?,
            val actions: List<MenuItem>
        ) : View.OnAttachStateChangeListener {
            val tag = row.tag
            var opening = false
            var dialog: AutoCloseable? = null
            fun valid() = active.get() && current.get() === this && row.isAttachedToWindow &&
                row.tag === tag && activityFor(row) === activity

            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                if (current.get() === this) reset()
            }
        }

        fun reset() {
            val binding = current.get() ?: return
            current.clear()
            binding.row.removeOnAttachStateChangeListener(binding)
            runCatching { binding.dialog?.close() }.onFailure { logger("关闭消息操作弹窗失败", it) }
            // A same-priority title filter may have removed a native item after our hook.
            // Restore only our own slot in that case; never resurrect filtered native items.
            runCatching {
                val entries = binding.entries
                if (entries.matches(binding.merged)) {
                    entries.replaceWith(binding.original)
                } else if (binding.group != null) {
                    val index = entries.indexOfFirst { it === binding.group }
                    if (index >= 0) {
                        val missing = binding.actions.filter { action -> entries.none { it.itemId == action.itemId } }
                        entries.removeAt(index)
                        entries.addAll(index, missing)
                    }
                }
            }.onFailure { logger("恢复消息菜单失败", it) }
        }

        private fun owned(item: MenuItem) = isModuleAction(item) || ownsScriptItem(item)

        fun merge(menu: Menu, row: View) {
            if (!row.isAttachedToWindow || menu.findItem(GROUP_ITEM_ID) != null) return
            val original = List(menu.size()) { menu.getItem(it) }
            val moduleItems = original.filter { owned(it) && !it.hasSubMenu() }
            if (moduleItems.isEmpty()) return
            val excluded = excludedTitles().mapTo(HashSet()) { it.trim() }
            val actions = if (GROUP_TITLE in excluded || LEGACY_GROUP_TITLE in excluded) emptyList()
                else moduleItems.filter { it.isVisible && it.title.toString().trim() !in excluded }
            val activity = activityFor(row) ?: return
            val entries = backingItems(menu, original) ?: return
            try {
                val first = actions.firstOrNull()
                val icon = runCatching { createGroupIcon?.invoke() }
                    .onFailure { logger("创建 Hchat 菜单图标失败", it) }
                    .getOrNull()
                val group = first?.let { addGroup(menu, it.groupId, icon, standardIconAdd) }
                if (group != null) {
                    check(entries.size == original.size + 1 && group.itemId == GROUP_ITEM_ID &&
                        entries.any { it === group } && menu.findItem(GROUP_ITEM_ID) === group)
                }
                val merged = original.mapNotNull { item ->
                    when {
                        item === first -> group
                        moduleItems.any { it === item } -> null
                        else -> item
                    }
                }
                entries.replaceWith(merged)
                check(menu.size() == merged.size && merged.indices.all { menu.getItem(it) === merged[it] })
                val binding = Binding(row, activity, entries, original, merged, group, actions)
                row.addOnAttachStateChangeListener(binding)
                current = WeakReference(binding)
            } catch (error: Throwable) {
                // A failed icon/add or a vendor list that cannot be rewritten must stay flat.
                runCatching { if (!entries.matches(original)) entries.replaceWith(original) }
                    .onFailure { error.addSuppressed(it) }
                if (menu.findItem(GROUP_ITEM_ID) != null) menu.removeItem(GROUP_ITEM_ID)
                throw error
            }
        }

        fun select(item: MenuItem, method: Method, receiver: Any, position: Int) {
            val binding = current.get() ?: return
            if (item !== binding.group || binding.opening || !binding.valid()) return
            binding.opening = true
            val decor = binding.activity.window.decorView
            decor.postOnAnimation {
                if (!binding.valid()) {
                    if (current.get() === binding) reset()
                    return@postOnAnimation
                }
                try {
                    binding.dialog = showDialog(binding.activity, binding.actions) { selected ->
                        // Dismissal precedes selection. An action may open a second window.
                        decor.postOnAnimation {
                            if (current.get() === binding) {
                                val valid = binding.valid()
                                reset()
                                if (valid && selected != null && binding.actions.any { it === selected }) {
                                    runCatching {
                                        // Do not bypass installed before/after hooks: they own message
                                        // bindings, script de-duplication and native voice dispatch.
                                        if (selected.isEnabled && selected.isVisible && owned(selected)) {
                                            KavaReflector.invokeOrThrow(method, receiver, selected, position)
                                        }
                                    }.onFailure { logger("执行合并菜单操作失败", it) }
                                }
                            }
                        }
                    }
                } catch (error: Throwable) {
                    reset()
                    logger("显示消息操作弹窗失败", error)
                }
            }
        }
    }

    private fun activityFor(row: View): Activity? {
        var context = row.context
        while (context is ContextWrapper && context !is Activity) {
            val base = context.baseContext ?: break
            if (context === base) break
            context = base
        }
        val host = WeChatApis.currentActivity()?.currentActivity() ?: context as? Activity ?: return null
        val decor = host.window?.decorView ?: return null
        return host.takeIf { !it.isFinishing && !it.isDestroyed && decor.isAttachedToWindow &&
            decor.rootView === row.rootView }
    }

    // WeChat's ContextMenu.addSubMenu returns null and MenuItem.setVisible is a no-op.
    // Validate the actual backing list by object identity before touching anything.
    @Suppress("UNCHECKED_CAST")
    private fun backingItems(menu: Menu, original: List<MenuItem>): MutableList<MenuItem>? {
        var type: Class<*>? = menu.javaClass
        var found: MutableList<MenuItem>? = null
        while (type != null && type != Any::class.java) {
            for (field in KavaReflector.declaredFields(type)) {
                if (KavaReflector.isStatic(field) || !List::class.java.isAssignableFrom(field.type)) continue
                val list = KavaReflector.readField(field, menu) as? MutableList<*> ?: continue
                if (!list.matches(original)) continue
                if (found != null && found !== list) return null
                found = list as MutableList<MenuItem>
            }
            type = type.superclass
        }
        return found
    }

    private fun List<*>.matches(expected: List<MenuItem>) =
        size == expected.size && indices.all { this[it] === expected[it] }

    private fun MutableList<MenuItem>.replaceWith(items: List<MenuItem>) {
        clear()
        addAll(items)
    }

    private fun addGroup(menu: Menu, groupId: Int, customIcon: Drawable?, standardIconAdd: Boolean): MenuItem {
        if (standardIconAdd) {
            // Verified 8.0.80/3220: ak5.i4#getIcon reads the Drawable field first,
            // and s0.p/r0.getView pass it directly to setImageDrawable. Match the
            // working script path: ordinary add + setIcon(Drawable), never a
            // module resource ID or a placeholder. Failed creation stays flat.
            checkNotNull(customIcon) { "8.0.80/3220 Hchat 菜单位图为空" }
            return rememberIcon(menu.add(groupId, GROUP_ITEM_ID, 0, GROUP_TITLE), customIcon)
        }
        // Preserve other hosts' existing drawable-aware insertion route.
        if (customIcon != null) {
            findDrawableAddMethod(menu)?.let { addDrawable ->
                runCatching {
                    KavaReflector.invokeOrThrow(
                        addDrawable,
                        menu,
                        GROUP_ITEM_ID,
                        GROUP_TITLE,
                        customIcon,
                    )
                }.getOrNull()?.let { item ->
                    if (item is MenuItem) return rememberIcon(item, customIcon)
                    menu.findItem(GROUP_ITEM_ID)?.let { return rememberIcon(it, customIcon) }
                }
            }
        }
        val int = Integer.TYPE
        // No placeholder resource is needed when a Drawable is available.
        val icon = 0
        val add = KavaReflector.findMethodRecursive(menu.javaClass, "c", int, int, int, CharSequence::class.java, int)
        if (add != null && !KavaReflector.isStatic(add) && MenuItem::class.java.isAssignableFrom(add.returnType)) {
            val item = KavaReflector.invokeOrThrow(add, menu, groupId, GROUP_ITEM_ID, 0, GROUP_TITLE, icon)
            if (item is MenuItem) return rememberIcon(item, customIcon)
            menu.findItem(GROUP_ITEM_ID)?.let { return rememberIcon(it, customIcon) }
        }
        return menu.add(groupId, GROUP_ITEM_ID, 0, GROUP_TITLE).apply {
            if (customIcon != null) this.icon = customIcon
            rememberIcon(this, customIcon)
        }
    }

    private fun rememberIcon(item: MenuItem, icon: Drawable?): MenuItem {
        if (icon != null) {
            customIcons[item] = icon
            item.icon = icon
        }
        return item
    }

    private fun findDrawableAddMethod(menu: Menu): Method? {
        var type: Class<*>? = menu.javaClass
        while (type != null && type != Any::class.java) {
            type.declaredMethods.firstOrNull { method ->
                !KavaReflector.isStatic(method) &&
                    MenuItem::class.java.isAssignableFrom(method.returnType) &&
                    method.parameterTypes.contentEquals(
                        arrayOf(Integer.TYPE, CharSequence::class.java, Drawable::class.java)
                    )
            }?.let { return KavaReflector.accessible(it) ?: it }
            type = type.superclass
        }
        return null
    }
}
