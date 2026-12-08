package t.mma.hooks.items.encryptedbadge

import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import de.robv.android.xposed.XC_MethodHook
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import t.mma.R
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Decorates a current binding only; media inspection never changes or downloads a message. */
internal class EncryptedMessageBadgeRenderer(private val feature: FeatureContext) {
    private val prefs = HchatStorage.preferences(feature.hostContext(), EncryptedMessageBadgeSettings.PREFS_NAME)
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(64),
        { task -> Thread(task, "Hchat-EncryptedBadge").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
    private val media = ZdyMediaSource(feature)
    private val rootFields = ConcurrentHashMap<Class<*>, Field>()
    private val nestedFields = ConcurrentHashMap<Class<*>, List<Field>>()
    private val nativeClasses = ConcurrentHashMap<Class<*>, Boolean>()
    private val rows = WeakHashMap<View, Binding>() // main-thread only; values hold weak view references
    private val bodyIds by lazy {
        listOf("bkg", "bkl", "brp", "brl", "bro", "bs0", "bs2").mapNotNull {
            feature.hostContext().resources.getIdentifier(it, "id", "com.tencent.mm").takeIf { id -> id != 0 }
        }
    }
    @Volatile private var closed = false
    private var bindHook: XC_MethodHook.Unhook? = null
    private var listening = false
    private fun enabled() = !closed && prefs.getBoolean(EncryptedMessageBadgeSettings.KEY_ENABLE, false)
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == EncryptedMessageBadgeSettings.KEY_ENABLE || key == EncryptedMessageBadgeSettings.KEY_COLOR) {
            main.post {
                if (closed) return@post
                rows.values.toList().forEach { binding ->
                    if (!enabled()) binding.hide()
                    else {
                        binding.badge?.badgeColor = markerColor()
                        binding.quoteBadge?.badgeColor = markerColor()
                        binding.checkedAt = 0L
                        binding.requestCheck()
                        binding.position()
                    }
                }
            }
        }
    }

    @Synchronized fun install(): Boolean {
        if (closed) return true
        if (bindHook != null) return true
        val method = locateBindMethod() ?: return false
        return runCatching {
            bindHook = HookRegistry.get().hook(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (closed) return
                    runCatching { prepareBind(param.args) }.onFailure {
                        root(param.args)?.let { view -> rows.remove(view)?.dispose() }
                        HLog.e("[Hchat:EncryptedBadge] 准备消息绑定失败", it)
                    }
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (closed) return
                    if (param.hasThrowable()) {
                        root(param.args)?.let { view -> rows.remove(view)?.dispose() }
                        return
                    }
                    runCatching { bind(param.args) }.onFailure {
                        root(param.args)?.let { view -> rows.remove(view)?.dispose() }
                        HLog.e("[Hchat:EncryptedBadge] 消息绑定失败", it)
                    }
                }
            })
            if (!listening) {
                prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
                listening = true
            }
            true
        }.getOrElse {
            HLog.e("[Hchat:EncryptedBadge] 安装消息标记失败", it)
            false
        }
    }

    private fun boundMessage(args: Array<Any?>?): ZdyMediaSource.Message? {
        // A recycled holder still carries the previous row's data. Only inspect the bound item.
        val native = args?.filterNotNull()?.filter { it !is View && rootField(it.javaClass) == null }
            ?.firstNotNullOfOrNull { resolveMessage(it,
                Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()), 0) } ?: return null
        return snapshot(native)?.takeIf { it.type and 0xFFFF in setOf(1, 3, 34, 43, 49, 62) }
    }

    private fun prepareBind(args: Array<Any?>?) {
        val root = root(args) ?: return
        val previous = rows[root] ?: return
        val next = boundMessage(args)
        // Keep the overlay across a payload refresh of this exact message, including unchanged content.
        // A different/unknown item is cleared before the host can display a recycled holder.
        if (next == null || !previous.message.sameIdentity(next) || !previous.current()) {
            rows.remove(root)?.dispose()
        }
    }

    private fun bind(args: Array<Any?>?) {
        val root = root(args) ?: return
        val snapshot = boundMessage(args)
        if (snapshot == null) {
            rows.remove(root)?.dispose()
            return
        }
        val holder = root.tag?.takeIf { it.javaClass.name.startsWith("com.tencent.mm.ui.chatting.viewitems.") }
        val previous = rows[root]
        if (previous != null && !previous.disposed && previous.message.sameIdentity(snapshot)) {
            previous.rebind(holder, snapshot)
            return
        }
        rows.remove(root)?.dispose()
        val binding = Binding(root, holder, snapshot)
        rows[root] = binding
        root.setTag(R.id.hchat_encrypted_badge_message_id, binding) // unique generation, not just msgId
        binding.attach()
    }

    private fun snapshot(native: Any): ZdyMediaSource.Message? {
        val id = number(native, "field_msgId")
        val talker = string(native, "field_talker")
        if (id <= 0 || talker.isBlank()) return null
        return ZdyMediaSource.Message(WeChatApis.account()?.selfWxId().orEmpty(), id,
            number(native, "field_msgSvrId"), talker, number(native, "field_type").toInt(),
            string(native, "field_content"), string(native, "field_imgPath"), number(native, "field_isSend") == 1L, native)
    }

    private inner class Binding(root: View, holder: Any?, var message: ZdyMediaSource.Message) :
        View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        val view = WeakReference(root)
        var holder = WeakReference(holder)
        private var checkEpoch = 0L
        private var checkTask: Runnable? = null
        var badge: LockBadge? = null
        var quoteBadge: LockBadge? = null
        var inspection = ZdyMediaSource.Inspection()
        var checkedAt = 0L
        var pending = false
        var disposed = false
        private var observer: ViewTreeObserver? = null
        private val rootPosition = IntArray(2)
        private val anchorPosition = IntArray(2)
        private var quoteTarget = WeakReference<View>(null)
        private val retry = Runnable { requestCheck() }

        fun current(): Boolean {
            val root = view.get() ?: return false
            val native = message.native ?: return false
            return !closed && !disposed && root.getTag(R.id.hchat_encrypted_badge_message_id) === this &&
                message.account == WeChatApis.account()?.selfWxId().orEmpty() &&
                number(native, "field_msgId") == message.id && string(native, "field_talker") == message.talker &&
                string(native, "field_content") == message.content && number(native, "field_msgSvrId") == message.serverId &&
                number(native, "field_type").toInt() == message.type &&
                string(native, "field_imgPath") == message.path && (number(native, "field_isSend") == 1L) == message.outgoing
        }
        fun rebind(nextHolder: Any?, next: ZdyMediaSource.Message) {
            if (message.native !== next.native) invalidateCheck()
            message = next
            holder = WeakReference(nextHolder)
            quoteTarget.clear()
            if (current() && view.get()?.isAttachedToWindow == true) {
                show()
                position()
                requestCheck()
            }
        }
        private fun invalidateCheck() {
            checkEpoch++
            checkTask?.let { worker.remove(it) }
            checkTask = null
            pending = false
        }
        private fun removeObserver(root: View?) {
            val old = observer
            old?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            root?.viewTreeObserver?.takeIf { it !== old && it.isAlive }?.removeOnPreDrawListener(this)
            observer = null
        }
        fun attach() {
            val root = view.get() ?: return
            root.addOnAttachStateChangeListener(this)
            if (root.isAttachedToWindow) onViewAttachedToWindow(root)
        }
        override fun onViewAttachedToWindow(v: View) {
            if (!current()) return
            removeObserver(v)
            observer = v.viewTreeObserver.also { it.addOnPreDrawListener(this) }
            checkedAt = 0L // rescan after reattachment/download instead of retaining negative results
            show()
            position()
            requestCheck()
        }
        override fun onViewDetachedFromWindow(v: View) {
            invalidateCheck()
            removeObserver(v)
            main.removeCallbacks(retry)
            hide()
        }
        override fun onPreDraw(): Boolean {
            if (!current() || !enabled()) hide()
            else {
                show()
                if (!pending && SystemClock.uptimeMillis() - checkedAt >= CHECK_INTERVAL_MS) requestCheck()
                position()
            }
            return true
        }
        fun requestCheck() {
            val root = view.get() ?: return
            if (!current() || !enabled() || !root.isAttachedToWindow || pending) return
            if (checkedAt != 0L && SystemClock.uptimeMillis() - checkedAt < CHECK_INTERVAL_MS) return
            pending = true
            val epoch = ++checkEpoch
            val snapshot = message
            main.removeCallbacks(retry)
            val task = Runnable {
                val result = if (!closed) runCatching { media.inspect(snapshot) }.getOrDefault(ZdyMediaSource.Inspection())
                    else ZdyMediaSource.Inspection()
                if (!closed) main.post {
                    // A detached/recycled view can have a newer request; stale completions own no state.
                    if (epoch != checkEpoch || !current()) return@post
                    pending = false
                    checkTask = null
                    checkedAt = SystemClock.uptimeMillis()
                    if (inspection.quote !== result.quote) quoteTarget.clear()
                    inspection = inspection.merge(result)
                    if (enabled() && view.get()?.isAttachedToWindow == true) {
                        show()
                        position()
                        main.postDelayed(retry, CHECK_INTERVAL_MS)
                    }
                }
            }
            checkTask = task
            runCatching { worker.execute(task) }.onFailure {
                if (epoch == checkEpoch) {
                    pending = false
                    checkTask = null
                    if (!closed) main.postDelayed(retry, CHECK_INTERVAL_MS)
                }
            }
        }
        private fun show() {
            if (!current() || !enabled()) return
            val root = view.get() ?: return
            fun update(drawable: LockBadge?, visible: Boolean): LockBadge? {
                if (!visible) { drawable?.let { root.overlay.remove(it) }; return null }
                return drawable ?: LockBadge(root.resources.displayMetrics.density, markerColor()).also { root.overlay.add(it) }
            }
            badge = update(badge, inspection.current == ZdyMediaSource.Decision.ENCRYPTED)
            quoteBadge = update(quoteBadge, inspection.quoted == ZdyMediaSource.Decision.ENCRYPTED)
            root.setTag(R.id.hchat_encrypted_badge_state, if (badge != null || quoteBadge != null) this else null)
        }
        fun hide() {
            val root = view.get()
            badge?.let { root?.overlay?.remove(it) }
            quoteBadge?.let { root?.overlay?.remove(it) }
            badge = null
            quoteBadge = null
            if (root?.getTag(R.id.hchat_encrypted_badge_state) === this) {
                root.setTag(R.id.hchat_encrypted_badge_state, null)
            }
        }
        fun position() {
            val root = view.get() ?: return
            if (root.width <= 0 || root.height <= 0) return
            badge?.let { position(it, root, anchor(root, holder.get())) }
            quoteBadge?.let { drawable ->
                val target = quoteTarget.get()?.takeIf { it.isShown && it.width > 0 && it.height > 0 && inside(it, root) }
                    ?: quoteAnchor(root, inspection.quote)?.also { quoteTarget = WeakReference(it) }
                position(drawable, root, target)
            }
        }
        private fun position(drawable: LockBadge, root: View, target: View?) {
            val anchor = target?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
                ?: run { drawable.setBounds(0, 0, 0, 0); return }
            root.getLocationOnScreen(rootPosition)
            anchor.getLocationOnScreen(anchorPosition)
            val size = (22f * root.resources.displayMetrics.density).toInt().coerceAtLeast(1)
            if (root.width < size || root.height < size) return
            val edge = if (message.outgoing) -size / 2 else anchor.width - size / 2
            val x = (anchorPosition[0] - rootPosition[0] + edge).coerceIn(0, root.width - size)
            val y = (anchorPosition[1] - rootPosition[1] - size / 3).coerceIn(0, root.height - size)
            if (drawable.bounds.left != x || drawable.bounds.top != y || drawable.bounds.width() != size) {
                drawable.setBounds(x, y, x + size, y + size)
                root.invalidate()
            }
        }
        fun dispose() {
            disposed = true
            invalidateCheck()
            main.removeCallbacks(retry)
            removeObserver(view.get())
            hide()
            view.get()?.let { root ->
                root.removeOnAttachStateChangeListener(this)
                if (root.getTag(R.id.hchat_encrypted_badge_message_id) === this) {
                    root.setTag(R.id.hchat_encrypted_badge_message_id, null)
                }
            }
        }
    }

    /** Use the native holder, and choose only the message body, never the full row/avatar. */
    private fun anchor(root: View, holder: Any?): View? {
        fun valid(view: View?): View? = view?.takeIf { it !== root && it.isShown && inside(it, root) && it.width > 0 && it.height > 0 }
        if (holder != null) {
            valid(KavaReflector.readField(holder, "clickArea") as? View)?.let { return it }
            var type: Class<*>? = holder.javaClass
            while (type != null && type != Any::class.java) {
                val method = KavaReflector.declaredMethods(type).firstOrNull {
                    it.name == "getMainContainerView" && it.parameterTypes.isEmpty() &&
                        View::class.java.isAssignableFrom(it.returnType)
                }
                if (method != null) valid(KavaReflector.invoke(method, holder) as? View)?.let { return it }
                type = type.superclass
            }
        }
        bodyIds.forEach { id -> valid(root.findViewById(id))?.let { return it } }
        return null
    }
    /** Locate the separate quoted preview instead of putting its lock on the ordinary reply. */
    private fun quoteAnchor(root: View, quote: ZdyMessageProtocol.Quote?): View? {
        quote ?: return null
        val candidates = ArrayList<View>()
        fun collect(view: View) {
            if (view !== root && view.isShown && view.width > 0 && view.height > 0 &&
                (view.id in bodyIds || view.background != null || view is android.widget.TextView ||
                    view.javaClass.name.endsWith("MMNeat7extView"))) candidates += view
            if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i))
        }
        collect(root)
        val title = visibleText(quote.title)
        val reply = candidates.firstOrNull { title.isNotEmpty() && visibleText(viewText(it)) == title }
        val previews = candidates.filter { candidate ->
            candidate !== reply && (reply == null || !inside(reply, candidate) && !inside(candidate, reply))
        }
        val expected = visibleText(if (quote.type and 0xFFFF == 1) quote.content
            else ZdyMessageProtocol.attachment(quote.content).title)
        val matching = if (expected.isNotEmpty()) previews.filter { candidate ->
            visibleText(viewText(candidate)).let { it == expected || it.endsWith(":$expected") || it.endsWith("：$expected") }
        } else emptyList()
        val match = matching.minByOrNull { it.width.toLong() * it.height }
        if (match != null) {
            val target = match
            var parent = target.parent as? View
            while (parent != null && parent !== root && parent !== reply &&
                (reply == null || !inside(reply, parent))) {
                if (parent.background != null) return parent
                parent = parent.parent as? View
            }
            return target
        }
        if (reply == null) return null
        val replyPosition = IntArray(2).also(reply::getLocationOnScreen)
        return previews.filter { candidate ->
            if (candidate.background == null || candidate.width < reply.resources.displayMetrics.density * 40) false
            else IntArray(2).also(candidate::getLocationOnScreen)[1] >= replyPosition[1] + reply.height
        }.minByOrNull { it.width.toLong() * it.height }
    }
    private fun viewText(view: View): String {
        (KavaReflector.invokeMethod(view, "a") as? CharSequence)?.let { return it.toString() }
        (view as? android.widget.TextView)?.text?.let { return it.toString() }
        (KavaReflector.readField(view, "x") as? CharSequence)?.let { return it.toString() }
        if (view is ViewGroup) {
            return (0 until view.childCount).joinToString("") { viewText(view.getChildAt(it)) }
        }
        return view.contentDescription?.toString().orEmpty()
    }
    private fun visibleText(value: String): String = buildString(value.length) {
        for (char in value) if (char !in '\u200B'..'\u200F' && char !in '\u2060'..'\u2063' &&
            char != '\uFEFF' && char != '\uFFFC' && !char.isWhitespace()) append(char)
    }
    private fun inside(view: View, root: View): Boolean {
        var parent = view.parent
        var depth = 0
        while (parent is View && depth++ < 24) {
            if (parent === root) return true
            parent = parent.parent
        }
        return false
    }
    private fun root(args: Array<Any?>?): View? = args?.firstNotNullOfOrNull { holder ->
        if (holder == null || holder is View) null
        else rootField(holder.javaClass)?.let { KavaReflector.readField(it, holder) as? View }
    }
    private fun rootField(type: Class<*>): Field? {
        rootFields[type]?.let { return it }
        var current: Class<*>? = type
        while (current != null && current != Any::class.java) {
            KavaReflector.declaredFields(current).firstOrNull {
                !KavaReflector.isStatic(it) && it.name == "itemView" && View::class.java.isAssignableFrom(it.type)
            }?.let { rootFields[type] = it; return it }
            current = current.superclass
        }
        current = type
        while (current != null && current != Any::class.java) {
            KavaReflector.declaredFields(current).firstOrNull {
                !KavaReflector.isStatic(it) && it.type == View::class.java
            }?.let { rootFields[type] = it; return it }
            current = current.superclass
        }
        return null
    }
    private fun resolveMessage(source: Any?, visited: MutableSet<Any>, depth: Int): Any? {
        if (source == null || source is View || source is Collection<*> || source is Map<*, *> ||
            depth > 4 || !visited.add(source)) return null
        val type = source.javaClass
        if (nativeClasses.getOrPut(type) {
                listOf("field_msgId", "field_msgSvrId", "field_type", "field_isSend", "field_content", "field_talker")
                    .all { KavaReflector.findFieldRecursive(type, it) != null }
            }) return source
        if (type.name.startsWith("java.") || type.name.startsWith("android.") ||
            type.name.startsWith("androidx.") || rootField(type) != null) return null
        val fields = nestedFields.getOrPut(type) {
            val result = ArrayList<Field>()
            var current: Class<*>? = type
            while (current != null && current != Any::class.java) {
                result += KavaReflector.declaredFields(current).filter {
                    !KavaReflector.isStatic(it) && !it.type.isPrimitive && !it.type.isArray &&
                        it.type != String::class.java && !Number::class.java.isAssignableFrom(it.type) &&
                        !View::class.java.isAssignableFrom(it.type)
                }
                current = current.superclass
            }
            result
        }
        return fields.firstNotNullOfOrNull { resolveMessage(KavaReflector.readField(it, source), visited, depth + 1) }
    }
    private fun locateBindMethod(): Method? {
        val prefs = DexMethodCache.prefs(feature.hostContext(), "Hchat_encrypted_badge_methods")
        val runtime = DexMethodCache.runtimeKey(feature.hostContext(), feature.hostClassLoader())
        fun candidate(method: Method): Boolean = method.parameterTypes.size >= 3 &&
            method.parameterTypes.any { it == Integer.TYPE } && method.parameterTypes.any { rootField(it) != null }
        DexMethodCache.load(prefs, runtime, feature.hostClassLoader(), "bind")?.takeIf(::candidate)?.let { return it }
        return runCatching {
            feature.dexKitManager().withCurrentBridge { bridge ->
                bridge.findMethod(FindMethod().apply {
                    matcher(MethodMatcher().apply { usingStrings(listOf("MicroMsg.MvvmChattingItem", "[onBindView]")) })
                }).mapNotNull { runCatching { it.getMethodInstance(feature.hostClassLoader()) }.getOrNull() }
                    .firstOrNull(::candidate)
            }?.also { DexMethodCache.save(prefs, runtime, "bind", it) }
        }.getOrElse { HLog.e("[Hchat:EncryptedBadge] 定位消息绑定失败", it); null }
    }
    private fun string(source: Any, name: String): String = (KavaReflector.readField(source, name) as? String).orEmpty()
    private fun number(source: Any, name: String): Long = (KavaReflector.readField(source, name) as? Number)?.toLong() ?: 0
    private fun markerColor(): Int = runCatching {
        Color.parseColor(prefs.getString(EncryptedMessageBadgeSettings.KEY_COLOR, EncryptedMessageBadgeSettings.DEFAULT_COLOR))
    }.getOrDefault(0xFF303238.toInt())

    @Synchronized fun close() {
        if (closed) return
        closed = true
        bindHook?.let { HookRegistry.get().unhook(it) }
        bindHook = null
        if (listening) prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        listening = false
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        val clean = Runnable { rows.values.toList().forEach { it.dispose() }; rows.clear() }
        if (Looper.myLooper() == Looper.getMainLooper()) clean.run() else main.post(clean)
    }

    private class LockBadge(private val density: Float, color: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var badgeColor: Int = color
            set(value) { field = value; invalidateSelf() }
        override fun draw(canvas: Canvas) {
            if (bounds.isEmpty) return
            val cx = bounds.exactCenterX(); val cy = bounds.exactCenterY()
            paint.style = Paint.Style.FILL; paint.color = badgeColor
            canvas.drawCircle(cx, cy, bounds.width() * .48f, paint)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = density; paint.color = 0xCCFFFFFF.toInt()
            canvas.drawCircle(cx, cy, bounds.width() * .48f - density / 2, paint)
            paint.color = Color.WHITE; paint.strokeWidth = 1.8f * density
            canvas.drawArc(RectF(cx - 3.2f * density, cy - 5f * density, cx + 3.2f * density, cy + 1.3f * density),
                180f, 180f, false, paint)
            paint.style = Paint.Style.FILL
            canvas.drawRoundRect(RectF(cx - 4.8f * density, cy - .5f * density, cx + 4.8f * density, cy + 5.7f * density),
                density, density, paint)
            paint.color = badgeColor
            canvas.drawCircle(cx, cy + 2f * density, .8f * density, paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
    private companion object { const val CHECK_INTERVAL_MS = 5_000L }
}
