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
                    root(param.args)?.let { view -> rows.remove(view)?.dispose() }
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (closed || param.hasThrowable()) return
                    runCatching { bind(param.args) }.onFailure {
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

    private fun bind(args: Array<Any?>?) {
        val root = root(args) ?: return
        val native = args?.firstNotNullOfOrNull { resolveMessage(it,
            Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()), 0) } ?: return
        val snapshot = snapshot(native) ?: return
        if (snapshot.type and 0xFFFF !in setOf(1, 3, 34, 43, 49, 62)) return
        val holder = root.tag?.takeIf { it.javaClass.name.startsWith("com.tencent.mm.ui.chatting.viewitems.") }
        val binding = Binding(root, holder, snapshot)
        rows.put(root, binding)?.dispose()
        root.setTag(R.id.hchat_encrypted_badge_message_id, binding) // unique generation, not just msgId
        binding.attach()
    }

    private fun snapshot(native: Any): ZdyMediaSource.Message? {
        val id = number(native, "field_msgId")
        val talker = string(native, "field_talker")
        if (id <= 0 || talker.isBlank()) return null
        return ZdyMediaSource.Message(WeChatApis.account()?.selfWxId().orEmpty(), id,
            number(native, "field_msgSvrId"), talker, number(native, "field_type").toInt(),
            string(native, "field_content"), string(native, "field_imgPath"), native)
    }

    private inner class Binding(root: View, holder: Any?, val message: ZdyMediaSource.Message) :
        View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        val view = WeakReference(root)
        val holder = WeakReference(holder)
        var badge: LockBadge? = null
        var encrypted = false
        var checkedAt = 0L
        var pending = false
        var disposed = false
        private var observer: ViewTreeObserver? = null
        private val rootPosition = IntArray(2)
        private val anchorPosition = IntArray(2)
        private val retry = Runnable { requestCheck() }

        fun current(): Boolean {
            val root = view.get() ?: return false
            return !closed && !disposed && root.getTag(R.id.hchat_encrypted_badge_message_id) === this &&
                message.account == WeChatApis.account()?.selfWxId().orEmpty()
        }
        fun attach() {
            val root = view.get() ?: return
            root.addOnAttachStateChangeListener(this)
            if (root.isAttachedToWindow) onViewAttachedToWindow(root)
        }
        override fun onViewAttachedToWindow(v: View) {
            if (!current()) return
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            observer = v.viewTreeObserver.also { it.addOnPreDrawListener(this) }
            checkedAt = 0L // rescan after reattachment/download instead of retaining negative results
            requestCheck()
        }
        override fun onViewDetachedFromWindow(v: View) {
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            observer = null
            main.removeCallbacks(retry)
            hide()
        }
        override fun onPreDraw(): Boolean {
            if (!current() || !enabled()) hide()
            else {
                if (encrypted) show()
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
            main.removeCallbacks(retry)
            runCatching {
                worker.execute {
                    val result = if (!closed) runCatching { media.inspect(message) }.getOrDefault(false) else false
                    if (closed) return@execute
                    main.post {
                        pending = false
                        if (!current()) return@post
                        checkedAt = SystemClock.uptimeMillis()
                        encrypted = result
                        if (enabled() && view.get()?.isAttachedToWindow == true) {
                            if (result) show() else hide()
                            position()
                            main.postDelayed(retry, CHECK_INTERVAL_MS)
                        }
                    }
                }
            }.onFailure {
                pending = false
                if (!closed) main.postDelayed(retry, CHECK_INTERVAL_MS)
            }
        }
        private fun show() {
            if (badge != null || !current() || !enabled()) return
            val root = view.get() ?: return
            badge = LockBadge(root.resources.displayMetrics.density, markerColor()).also { root.overlay.add(it) }
            root.setTag(R.id.hchat_encrypted_badge_state, this)
        }
        fun hide() {
            val root = view.get()
            badge?.let { root?.overlay?.remove(it) }
            badge = null
            root?.setTag(R.id.hchat_encrypted_badge_state, null)
        }
        fun position() {
            val drawable = badge ?: return
            val root = view.get() ?: return
            val anchor = anchor(root, holder.get()) ?: run { drawable.setBounds(0, 0, 0, 0); return }
            if (!anchor.isShown || root.width <= 0 || root.height <= 0) return
            root.getLocationOnScreen(rootPosition)
            anchor.getLocationOnScreen(anchorPosition)
            val size = (22f * root.resources.displayMetrics.density).toInt().coerceAtLeast(1)
            if (root.width < size || root.height < size) return
            val x = (anchorPosition[0] - rootPosition[0] + anchor.width - size / 2).coerceIn(0, root.width - size)
            val y = (anchorPosition[1] - rootPosition[1] - size / 3).coerceIn(0, root.height - size)
            if (drawable.bounds.left != x || drawable.bounds.top != y || drawable.bounds.width() != size) {
                drawable.setBounds(x, y, x + size, y + size)
                root.invalidate()
            }
        }
        fun dispose() {
            disposed = true
            main.removeCallbacks(retry)
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            observer = null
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
        fun valid(view: View?): View? = view?.takeIf { it !== root && inside(it, root) && it.width > 0 && it.height > 0 }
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
        if (source == null || source is View || depth > 4 || !visited.add(source)) return null
        val type = source.javaClass
        if (nativeClasses.getOrPut(type) {
                KavaReflector.findFieldRecursive(type, "field_msgId") != null &&
                    KavaReflector.findFieldRecursive(type, "field_content") != null &&
                    KavaReflector.findFieldRecursive(type, "field_talker") != null
            }) return source
        if (source is Collection<*>) return source.firstNotNullOfOrNull { resolveMessage(it, visited, depth + 1) }
        if (type.name.startsWith("java.") || type.name.startsWith("android.")) return null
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
