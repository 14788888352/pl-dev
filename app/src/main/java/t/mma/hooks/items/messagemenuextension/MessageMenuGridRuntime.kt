package t.mma.hooks.items.messagemenuextension

import android.graphics.Rect
import android.os.Looper
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.ScrollView
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.api.message.SingleMessageMenuAggregateApi
import t.mma.hooks.api.message.SingleMessageMenuLocator
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.IdentityHashMap

/** Reuse native item Views and native click dispatch on verified WeChat ABIs. */
internal class MessageMenuGridRuntime(private val context: FeatureContext) {
    private class Frame(val owner: Any, val previous: Frame?) {
        val views = IdentityHashMap<MenuItem, View>()
        val originals = IdentityHashMap<Any, Any?>()
        var changed = false
        var originalFlag: Any? = null
        var originalHeight = 0
        var originalWidth = 0
        var aggregateFallbackLogged = false
        var undo: (() -> Unit)? = null
    }
    private val prefs = MessageMenuExtensionSettings.preferences(context.hostContext())
    private val frames = ThreadLocal<Frame>()
    private val hooks = mutableListOf<XC_MethodHook.Unhook>()
    private lateinit var binding: Field
    private lateinit var model: Field
    private lateinit var popup: Field
    private lateinit var setContent: Method
    private lateinit var anchorField: Field
    private lateinit var flag: Field
    private lateinit var bindMethod: Method
    private lateinit var profile: AbiProfile
    private var nativeIconMethods: List<Method>? = null
    private var reportedIconBindingFailure = false
    private var installed = false
    @Volatile private var iconBindingRequested = false
    @Volatile private var gridRequested = false
    @Volatile private var active = true

    @Synchronized fun install(): Boolean {
        if (installed) return true
        if (!active) return false
        if (!prefs.getBoolean(MessageMenuExtensionSettings.KEY_ENABLE, false)) return true
        iconBindingRequested = true
        gridRequested = true
        return installHooks()
    }

    /** Retain the verified native binding hooks while independently gating grid reflow. */
    @Synchronized fun configure(iconBinding: Boolean, grid: Boolean): Boolean {
        if (!active) return false
        iconBindingRequested = iconBinding
        gridRequested = grid
        if (!iconBinding && !grid) return true
        return installHooks()
    }

    @Synchronized private fun installHooks(): Boolean {
        if (installed) return true
        if (!active) return false
        try {
            val host = context.hostContext()
            val info = host.packageManager.getPackageInfo(host.packageName, 0)
            @Suppress("DEPRECATION")
            val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            profile = PROFILES["${info.versionName}/$code"] ?:
                error("Unsupported version ${info.versionName}/$code")
            val owner = requireNotNull(KavaReflector.loadClass(profile.ownerClass, context.hostClassLoader()))
            binding = requireNotNull(KavaReflector.findDeclaredField(owner, profile.bindingField))
            model = requireNotNull(KavaReflector.findDeclaredField(owner, profile.modelField))
            popup = requireNotNull(KavaReflector.findDeclaredField(owner, profile.popupField))
            anchorField = requireNotNull(KavaReflector.findDeclaredField(owner, profile.anchorField))
            flag = requireNotNull(KavaReflector.findDeclaredField(owner, profile.flagField))
            check(popup.type.name == profile.popupClass) { "Unsupported popup type ${popup.type.name}" }
            // The concrete popup override wraps the native menu root before calling PopupWindow.setContentView.
            // Intercept the verified concrete override, not the base method's wrapper argument.
            setContent = requireNotNull(KavaReflector.findDeclaredMethod(popup.type, "setContentView", View::class.java))
            check(setContent.declaringClass.name == profile.popupClass) { "Unsupported popup content owner" }
            check(binding.type.isInterface && flag.type == java.lang.Boolean.TYPE)
            bindMethod = KavaReflector.declaredMethods(binding.type).single {
                it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(View::class.java, Integer.TYPE, MenuItem::class.java))
            }
            val show = requireNotNull(KavaReflector.findDeclaredMethod(owner, "p", Integer.TYPE, Integer.TYPE))
            check(show.returnType == java.lang.Boolean.TYPE)
            if (profile.version == "8.0.80/3220") {
                // Keep the independently observed adapter/recycled-row path covered.
                // The actual message long-press drawing also has a direct s0.p loop;
                // it calls t.a(view,index,item) and never has to enter getView().
                val adapter = requireNotNull(KavaReflector.loadClass("zu5.r0", context.hostClassLoader()))
                val adapterOwner = requireNotNull(KavaReflector.findDeclaredField(adapter, "d"))
                check(adapterOwner.type == owner)
                val getView = requireNotNull(KavaReflector.findDeclaredMethod(adapter, "getView",
                    Integer.TYPE, View::class.java, ViewGroup::class.java))
                check(getView.returnType == View::class.java)
                hook(getView, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!active || param.hasThrowable() || Looper.myLooper() != Looper.getMainLooper() ||
                            !iconBindingRequested && !gridRequested) return
                        val view = param.result as? View ?: return
                        val index = (param.args.getOrNull(0) as? Number)?.toInt() ?: return
                        attempt("lateAdapterIcon") {
                            val menuOwner = KavaReflector.readField(adapterOwner, param.thisObject) ?: return@attempt
                            val menu = KavaReflector.readField(model, menuOwner) as? Menu ?: return@attempt
                            if (index in 0 until menu.size()) applyAggregateIcon(view, menu.getItem(index))
                        }
                    }
                })
            }
            val create = SingleMessageMenuLocator.menuCreateMethods(context) { message, error -> HLog.e("$TAG $message", error) }
            check(create.isNotEmpty()) { "Menu creation callback unavailable" }
            create.forEach { method ->
                hook(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val frame = frames.get() ?: return
                        if (param.hasThrowable() || param.args.getOrNull(0) !== KavaReflector.readField(model, frame.owner)) return
                        attempt("captureAfterCreate") { wrapBinding(frame) }
                    }
                })
            }
            hook(setContent, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val frame = target(param.thisObject) ?: return
                    val content = param.args.getOrNull(0) as? View ?: return
                    attempt("setContentView") { reflow(frame, content) }
                }
            })
            hook(requireNotNull(KavaReflector.findDeclaredMethod(PopupWindow::class.java, "showAtLocation", View::class.java, Integer.TYPE, Integer.TYPE, Integer.TYPE)), object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val frame = target(param.thisObject) ?: return
                    attempt("beforeShow") {
                        val window = param.thisObject as PopupWindow
                        if (!frame.changed) window.contentView?.let { wrapped ->
                            val row = wrapped.findViewById<View>(profile.rowIds.first())
                            val menuRoot = (row?.parent as? View)?.parent as? View
                            if (menuRoot != null) reflow(frame, menuRoot)
                        }
                        if (frame.changed) fitPosition(window, param)
                    }
                }
            })
            hook(show, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!active || Looper.myLooper() != Looper.getMainLooper() ||
                        !iconBindingRequested && (!gridRequested || !prefs.getBoolean(MessageMenuExtensionSettings.KEY_ENABLE, false))) return
                    val frame = Frame(param.thisObject, frames.get())
                    frames.set(frame)
                    param.setObjectExtra(EXTRA, frame)
                    attempt("captureBeforeShow") { wrapBinding(frame) }
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    val frame = param.getObjectExtra(EXTRA) as? Frame ?: return
                    try {
                        if (!param.hasThrowable() && param.result == true && profile.version == "8.0.80/3220") {
                            // s0.p() builds message-menu views itself, calls its
                            // temporary t.a(View,int,MenuItem) binding, then shows
                            // the popup. Reapply after that full native draw loop so
                            // item-id-bound icon state wins over any later host bind.
                            frame.views.forEach { (item, view) ->
                                if (item.itemId == SingleMessageMenuAggregateApi.GROUP_ITEM_ID) {
                                    attempt("finalNativeDrawBindIcon") { applyAggregateIcon(view, item) }
                                }
                            }
                        }
                        if (param.hasThrowable() || param.result != true) frame.undo?.invoke()
                    } catch (error: Throwable) { HLog.e("$TAG stage=rollback", error) }
                    finally {
                        if (frame.changed) KavaReflector.writeField(flag, frame.owner, frame.originalFlag)
                        var current = KavaReflector.readField(binding, frame.owner)
                        var remaining = frame.originals.size
                        while (current != null && frame.originals.containsKey(current) && remaining-- > 0) {
                            current = frame.originals[current]
                        }
                        val installedCallback = KavaReflector.readField(binding, frame.owner)
                        if (installedCallback != null && frame.originals.containsKey(installedCallback)) {
                            if (!KavaReflector.writeField(binding, frame.owner, current)) HLog.e("$TAG stage=restoreBinding failed")
                        }
                        frame.originals.clear()
                        frame.views.clear()
                        frame.undo = null
                        if (frame.previous == null) frames.remove() else frames.set(frame.previous)
                    }
                }
            })
            installed = true
            HLog.i("$TAG stage=install version=${profile.version} mode=${if (gridRequested) "grid" else "aggregate-icon"} configurable=$gridRequested")
            return true
        } catch (error: Throwable) {
            hooks.forEach { HookRegistry.get().unhook(it) }; hooks.clear()
            HLog.e("$TAG stage=install", error)
            return false
        }
    }

    private fun wrapBinding(frame: Frame) {
        val original = KavaReflector.readField(binding, frame.owner)
        if (original != null && frame.originals.containsKey(original)) return
        val proxy = Proxy.newProxyInstance(binding.type.classLoader, arrayOf(binding.type)) { receiver, method, args ->
            when {
                method.name == "equals" && method.parameterTypes.size == 1 -> receiver === args?.getOrNull(0)
                method.name == "hashCode" && method.parameterTypes.isEmpty() -> System.identityHashCode(receiver)
                method.name == "toString" && method.parameterTypes.isEmpty() -> "HchatMenuGridBinding"
                else -> {
                    val result = if (original != null) try {
                        KavaReflector.invokeOrThrow(method, original, *(args ?: emptyArray()))
                    } catch (error: InvocationTargetException) { throw error.targetException } else null
                    if (method.name == bindMethod.name && method.parameterTypes.contentEquals(bindMethod.parameterTypes) && frames.get() === frame) {
                        val view = args?.getOrNull(0) as? View
                        val item = args?.getOrNull(2) as? MenuItem
                        if (view != null && item != null) {
                            applyAggregateIcon(view, item)
                            frame.views[item] = view
                        }
                    }
                    result
                }
            }
        }
        check(KavaReflector.writeField(binding, frame.owner, proxy)) { "Cannot install binding proxy" }
        frame.originals[proxy] = original
    }

    /** The native item view may already contain a cached wrench drawable at bind time. */
    private fun applyAggregateIcon(view: View, item: MenuItem) {
        if (!iconBindingRequested && !gridRequested) return
        if (item.itemId != SingleMessageMenuAggregateApi.GROUP_ITEM_ID) return
        val icon: android.graphics.drawable.Drawable = (SingleMessageMenuAggregateApi.customIconFor(item)
            ?: if (profile.version == "8.0.80/3220") {
                // The 8.0.80 adapter wraps the MenuItem before binding it,
                // so identity-only icon lookup misses the inserted group item.
                SingleMessageMenuAggregateApi.customIconForItemId(item)
            } else null
            ) ?: return
        if (profile.version == "8.0.80/3220") {
            bindNativeAggregateIcon80(view, icon)
            return
        }
        val queue = ArrayDeque<View>()
        queue.add(view)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 64) {
            val current = queue.removeFirst()
            when (current) {
                is ImageView -> current.setImageDrawable(icon)
                is ViewGroup -> for (index in 0 until current.childCount) queue.addLast(current.getChildAt(index))
            }
        }
    }

    private fun bindNativeAggregateIcon80(row: View, icon: android.graphics.drawable.Drawable) {
        try {
            // Both s0.p's actual grid item and r0's icon row use this verified ID.
            // Never overwrite decorative arrows or every ImageView in a custom row.
            val image = row.findViewById<ImageView>(0x7f0a3896) ?: error("Native menu icon View missing")
            check(image.javaClass.name == "com.tencent.mm.ui.widget.imageview.WeImageView") {
                "Unsupported native menu icon ${image.javaClass.name}"
            }
            val methods = nativeIconMethods ?: listOf(
                "setClearColorFilter" to Boolean::class.javaPrimitiveType!!,
                "setEnableColorFilter" to Boolean::class.javaPrimitiveType!!,
                "setIconAlpha" to Float::class.javaPrimitiveType!!,
                "setIconColor" to Integer.TYPE
            ).map { (name, type) ->
                requireNotNull(KavaReflector.findDeclaredMethod(image.javaClass, name, type))
            }.also { nativeIconMethods = it }
            val color = t.mma.hooks.items.messagemenuaggregate.MessageMenuAggregateTint.colorForNativeRow(row)
            // Clearing only the current filter leaves WeImageView's g/i/m alpha
            // cache and one-shot o/n flag untouched. Its next draw or state change
            // can therefore hide a replacement Drawable again. Rebind through the
            // verified public host setters; retain normal host onDraw semantics.
            KavaReflector.invokeOrThrow(methods[0], image, false)
            // false resets the host's cached i alpha to 255 immediately;
            // setIconAlpha(1f) alone only updates g until the next onDraw.
            KavaReflector.invokeOrThrow(methods[1], image, false)
            KavaReflector.invokeOrThrow(methods[1], image, true)
            KavaReflector.invokeOrThrow(methods[2], image, 1f)
            KavaReflector.invokeOrThrow(methods[3], image, color)
            image.imageTintList = null
            image.clearColorFilter()
            image.imageAlpha = 255
            image.alpha = 1f
            image.visibility = View.VISIBLE
            val drawable = t.mma.hooks.items.messagemenuaggregate.MessageMenuAggregateTint.forNativeRow(icon, row)
            drawable.alpha = 255
            drawable.setVisible(true, false)
            image.setImageDrawable(drawable)
        } catch (error: Throwable) {
            if (!reportedIconBindingFailure) {
                reportedIconBindingFailure = true
                HLog.e("$TAG version=${profile.version} stage=nativeAggregateIcon descriptor=WeImageView#0x7f0a3896", error)
            }
        }
    }
    private fun target(receiver: Any?): Frame? {
        if (!active || Looper.myLooper() != Looper.getMainLooper()) return null
        val frame = frames.get() ?: return null
        return frame.takeIf { receiver === KavaReflector.readField(popup, frame.owner) }
    }

    private fun reflow(frame: Frame, content: View) {
        if (!gridRequested || !prefs.getBoolean(MessageMenuExtensionSettings.KEY_ENABLE, false)) return
        if (frame.changed) return
        val menu = KavaReflector.readField(model, frame.owner) as? Menu ?: error("Menu model unavailable")
        val aggregateItem = menu.findItem(SingleMessageMenuAggregateApi.GROUP_ITEM_ID)
        if (aggregateItem != null && frame.views[aggregateItem] == null) {
            if (!frame.aggregateFallbackLogged) {
                frame.aggregateFallbackLogged = true
                HLog.i("$TAG 聚合子菜单未经过原生绑定，保留微信原生菜单布局")
            }
            return
        }
        val items = (0 until menu.size()).map { menu.getItem(it) }.filter { it.isVisible }
        if (items.isEmpty()) return
        val allViews = items.map { frame.views[it] ?: error("Capture incomplete: visible=${items.size} captured=${frame.views.size}") }
        check(allViews.toSet().size == allViews.size) { "Duplicate item Views" }
        val nativeRows = profile.rowIds.map { content.findViewById<View>(it) as? LinearLayout ?: error("Missing native row ${Integer.toHexString(it)}") }
        val parent = nativeRows.first().parent as? LinearLayout ?: error("Unsupported row parent")
        check(parent.orientation == LinearLayout.VERTICAL && nativeRows.all { it.parent === parent && it.orientation == LinearLayout.HORIZONTAL })
        // Resource order is not necessarily visual order; native separators may sit between rows.
        val rows = nativeRows.sortedBy { parent.indexOfChild(it) }
        val indices = rows.map { parent.indexOfChild(it) }
        check(indices.all { it >= 0 } && indices.distinct().size == rows.size) { "Invalid native row indices" }
        check(allViews.all { it.parent == null || it.parent in rows }) { "Unexpected item parent" }
        val columns = MessageMenuExtensionSettings.columns(prefs)
        val maxRows = MessageMenuExtensionSettings.maxRows(prefs)
        val count = (allViews.size + columns - 1) / columns
        val anchor = KavaReflector.readField(anchorField, frame.owner) as? View ?: error("Anchor unavailable")
        val outer = parent.parent as? LinearLayout ?: error("Unsupported popup root")
        check(outer === content) { "Unexpected popup hierarchy" }
        val parentIndex = outer.indexOfChild(parent)
        val parentParams = parent.layoutParams
        val separators = (0 until parent.childCount).map { parent.getChildAt(it) }.filter { it !in rows }
        val separatorVisibility = separators.associateWith { it.visibility }
        val window = KavaReflector.readField(popup, frame.owner) as? PopupWindow ?: error("Popup unavailable")
        val childSnapshots = rows.map { row -> (0 until row.childCount).map { row.getChildAt(it) } }
        check(childSnapshots.flatten().all { it in allViews }) { "Uncaptured row child" }
        val rowParams = rows.map { LinearLayout.LayoutParams(it.layoutParams) }
        val rowVisibility = rows.map { it.visibility }
        val itemParams = allViews.associateWith { it.layoutParams }
        val resizedChildren = IdentityHashMap<View, ViewGroup.LayoutParams>()
        var viewport: ScrollView? = null
        val extra = mutableListOf<LinearLayout>()
        frame.originalFlag = KavaReflector.readField(flag, frame.owner)
        frame.originalHeight = window.height; frame.originalWidth = window.width
        val restore = {
            viewport?.let { scroll ->
                scroll.removeView(parent); outer.removeView(scroll)
                if (parent.parent == null) outer.addView(parent, parentIndex, parentParams)
            }
            resizedChildren.forEach { (view, params) -> view.layoutParams = params }
            separatorVisibility.forEach { (view, visibility) -> view.visibility = visibility }
            extra.forEach { it.removeAllViews(); parent.removeView(it) }
            rows.forEach { it.removeAllViews() }
            allViews.forEach { view -> (view.parent as? ViewGroup)?.removeView(view); itemParams[view]?.let { view.layoutParams = it } }
            rows.forEachIndexed { index, row ->
                row.layoutParams = rowParams[index]; row.visibility = rowVisibility[index]
                childSnapshots[index].forEach { child -> row.addView(child) }
            }
            window.height = frame.originalHeight; window.width = frame.originalWidth
            KavaReflector.writeField(flag, frame.owner, frame.originalFlag)
            frame.changed = false
        }
        frame.undo = restore
        try {
            // Native setContentView precedes native measurement. Use this anchor's current window.
            val metrics = anchor.resources.displayMetrics
            val visibleFrame = Rect().also { anchor.getWindowVisibleDisplayFrame(it) }
            if (visibleFrame.isEmpty) visibleFrame.set(0, 0, metrics.widthPixels, metrics.heightPixels)
            val gap = (12 * metrics.density).toInt()
            val available = (visibleFrame.width() - 2 * gap).coerceAtLeast(columns)
            val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            content.measure(unspecified, unspecified)
            allViews.forEach { it.measure(unspecified, unspecified) }
            val horizontalPadding = parent.paddingLeft + parent.paddingRight +
                rows.first().paddingLeft + rows.first().paddingRight + content.paddingLeft + content.paddingRight
            val nativeItemWidth = allViews.maxOf { it.measuredWidth }.coerceAtLeast(1)
            val geometry = MessageMenuGridGeometry.width(available, horizontalPadding,
                rows.first().paddingLeft + rows.first().paddingRight, columns, nativeItemWidth)
            val itemWidth = geometry.item
            val rowWidth = geometry.row
            // c_6's fixed-width inner LinearLayout must shrink with its outer clickable View.
            allViews.forEach { view ->
                if (view is LinearLayout) {
                    for (index in 0 until view.childCount) {
                        val child = view.getChildAt(index)
                        val lp = child.layoutParams
                        if (lp.width > itemWidth) {
                            resizedChildren[child] = lp
                            child.layoutParams = LinearLayout.LayoutParams(lp).apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
                        }
                        // Also fit fixed-size icons inside the now-narrower native inner container.
                        if (child is LinearLayout) {
                            for (innerIndex in 0 until child.childCount) {
                                val inner = child.getChildAt(innerIndex)
                                val innerParams = inner.layoutParams
                                val innerWidth = (itemWidth - child.paddingLeft - child.paddingRight).coerceAtLeast(1)
                                if (innerParams.width > innerWidth) {
                                    resizedChildren[inner] = innerParams
                                    inner.layoutParams = LinearLayout.LayoutParams(innerParams).apply {
                                        width = innerWidth
                                        if (innerParams.height == innerParams.width) height = innerWidth
                                    }
                                }
                            }
                        }
                    }
                }
                view.measure(View.MeasureSpec.makeMeasureSpec(itemWidth, View.MeasureSpec.EXACTLY), unspecified)
            }
            val rowHeight = allViews.maxOf { it.measuredHeight } + rows.first().paddingTop + rows.first().paddingBottom
            check(rowHeight > 0) { "Unmeasured native items" }
            rows.forEach { it.removeAllViews() }
            while (rows.size + extra.size < count) {
                val row = LinearLayout(content.context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = rows.first().gravity
                    setPadding(
                        rows.first().paddingLeft,
                        rows.first().paddingTop,
                        rows.first().paddingRight,
                        rows.first().paddingBottom
                    )
                }
                parent.addView(row, indices.last() + 1 + extra.size, LinearLayout.LayoutParams(rowWidth, rowHeight))
                extra.add(row)
            }
            (rows + extra).forEachIndexed { index, row ->
                row.visibility = if (index < count) View.VISIBLE else View.GONE
                row.layoutParams = LinearLayout.LayoutParams(rowWidth, rowHeight)
                allViews.drop(index * columns).take(columns).forEach { view ->
                    row.addView(view, LinearLayout.LayoutParams(itemWidth, rowHeight - row.paddingTop - row.paddingBottom))
                }
            }
            separators.forEach { separator ->
                val index = parent.indexOfChild(separator)
                val precedingRows = rows.count { parent.indexOfChild(it) < index }
                separator.visibility = if (precedingRows in 1 until count) View.VISIBLE else View.GONE
            }
            parent.measure(View.MeasureSpec.makeMeasureSpec(rowWidth + parent.paddingLeft + parent.paddingRight, View.MeasureSpec.EXACTLY), unspecified)
            val chromeHeight = content.paddingTop + content.paddingBottom +
                (0 until outer.childCount).map { outer.getChildAt(it) }
                    .filter { it !== parent && it.visibility != View.GONE }.sumOf { it.measuredHeight }
            val maxHeight = (visibleFrame.height() - 2 * gap - chromeHeight).coerceAtLeast(1)
            val viewportHeight = MessageMenuGridGeometry.viewport(parent.measuredHeight, rowHeight, maxRows,
                parent.paddingTop + parent.paddingBottom,
                separators.filter { it.visibility == View.VISIBLE }.sumOf { it.measuredHeight }, maxHeight)
            val scroll = ScrollView(content.context).apply {
                isFillViewport = false
                isHorizontalScrollBarEnabled = false
                isVerticalScrollBarEnabled = true
            }
            viewport = scroll
            outer.removeView(parent)
            scroll.addView(parent, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            outer.addView(scroll, parentIndex, LinearLayout.LayoutParams(rowWidth + parent.paddingLeft + parent.paddingRight, viewportHeight))
            check(KavaReflector.writeField(flag, frame.owner, false)) { "Cannot override popup height flag" }
            window.height = ViewGroup.LayoutParams.WRAP_CONTENT
            window.width = ViewGroup.LayoutParams.WRAP_CONTENT
            frame.changed = true
            content.requestLayout()
        } catch (error: Throwable) {
            restore(); frame.undo = null; throw error
        }
    }
    private fun fitPosition(window: PopupWindow, param: XC_MethodHook.MethodHookParam) {
        val anchor = param.args[0] as? View ?: return
        val content = window.contentView ?: return
        val rect = Rect(); anchor.getWindowVisibleDisplayFrame(rect)
        if (rect.isEmpty) return
        val gravity = param.args[1] as? Int ?: return
        // Native reference uses absolute x/y; fail back to native coordinates for other gravities.
        if ((gravity and Gravity.HORIZONTAL_GRAVITY_MASK) !in listOf(0, Gravity.LEFT) ||
            (gravity and Gravity.VERTICAL_GRAVITY_MASK) !in listOf(0, Gravity.TOP)) return
        content.measure(View.MeasureSpec.makeMeasureSpec(rect.width(), View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(rect.height(), View.MeasureSpec.AT_MOST))
        param.args[2] = (param.args[2] as Int).coerceIn(rect.left, maxOf(rect.left, rect.right - content.measuredWidth))
        param.args[3] = (param.args[3] as Int).coerceIn(rect.top, maxOf(rect.top, rect.bottom - content.measuredHeight))
    }
    private fun hook(method: Method, callback: XC_MethodHook) { hooks += HookRegistry.get().hook(method, callback) }
    private inline fun attempt(stage: String, block: () -> Unit) {
        try { block() } catch (error: Throwable) { HLog.e("$TAG stage=$stage native fallback", error) }
    }
    @Synchronized fun destroy() {
        active = false
        hooks.toList().forEach { hook -> attempt("destroy hook") { HookRegistry.get().unhook(hook) } }
        hooks.clear(); frames.remove(); installed = false
    }
    companion object {
        private const val TAG = "[Hchat:消息菜单扩展]"
        private const val EXTRA = "hchat.menuGrid.frame"
        private data class AbiProfile(
            val version: String,
            val ownerClass: String,
            val bindingField: String,
            val modelField: String,
            val popupField: String,
            val anchorField: String,
            val flagField: String,
            val popupClass: String,
            val rowIds: List<Int>
        )

        private val PROFILES = mapOf(
            "8.0.78/3180" to AbiProfile(
                version = "8.0.78/3180",
                ownerClass = "eu5.s0",
                bindingField = "t",
                modelField = "x",
                popupField = "m",
                anchorField = "f",
                flagField = "F",
                popupClass = "kj5.f5",
                rowIds = listOf(0x7f0a48cf, 0x7f0a48d2, 0x7f0a48d1)
            ),
            "8.0.80/3220" to AbiProfile(
                version = "8.0.80/3220",
                ownerClass = "zu5.s0",
                bindingField = "t",
                modelField = "x",
                popupField = "m",
                anchorField = "f",
                flagField = "F",
                popupClass = "ak5.e5",
                rowIds = listOf(0x7f0a4811, 0x7f0a4814, 0x7f0a4813)
            )
        )
    }
}

/** One native binding hook serves the default-on Hchat group and optional grid reflow. */
internal object MessageMenuGridBindings {
    private val lock = Any()
    private var runtime: MessageMenuGridRuntime? = null
    private var iconOwners = 0
    private var gridOwners = 0

    fun acquireIcon(context: FeatureContext): AutoCloseable? = acquire(context, icon = true)
    fun acquireGrid(context: FeatureContext): AutoCloseable? = acquire(context, icon = false)

    private fun acquire(context: FeatureContext, icon: Boolean): AutoCloseable? = synchronized(lock) {
        var current = runtime
        if (current == null) {
            current = MessageMenuGridRuntime(context)
            runtime = current
        }
        if (icon) iconOwners++ else gridOwners++
        if (!current.configure(iconOwners > 0, gridOwners > 0)) {
            if (icon) iconOwners-- else gridOwners--
            if (iconOwners + gridOwners == 0) {
                current.destroy()
                runtime = null
            } else current.configure(iconOwners > 0, gridOwners > 0)
            return@synchronized null
        }
        var closed = false
        AutoCloseable {
            synchronized(lock) {
                if (closed) return@synchronized
                closed = true
                if (icon) iconOwners-- else gridOwners--
                val shared = runtime ?: return@synchronized
                if (iconOwners + gridOwners == 0) {
                    shared.destroy()
                    runtime = null
                } else shared.configure(iconOwners > 0, gridOwners > 0)
            }
        }
    }
}
