package t.mma.hooks.items.moments

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import de.robv.android.xposed.XC_MethodHook
import t.mma.event.Events
import t.mma.hooks.core.*
import t.mma.hooks.api.runtime.WeChatVersionApi
import t.mma.hooks.items.antirecall.DynamicRecallGradient
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.util.WeakHashMap

class MomentsCardFeature : BaseFeature() {
    override fun featureId() = ID
    override fun name() = "朋友圈卡片模式"
    override fun isEnabled(context: FeatureContext) = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(object : SimpleFeatureSettingsProvider(
            ID, name(), "独立动态卡片、6dp 间距与三色渐变描边",
            FeatureSettingsProvider.CATEGORY_PRACTICAL, true
        ) {}, enabledCheck = {
            HchatStorage.preferences(context.hostContext(), MomentsCardSettings.PREFS_NAME)
                .getBoolean(MomentsCardSettings.ENABLE, false)
        })
    }

    override fun onFeatureInstall(context: FeatureContext) {
        if (context.loadPackageParam().processName != context.loadPackageParam().packageName) return
        val prefs = HchatStorage.preferences(context.hostContext(), MomentsCardSettings.PREFS_NAME)
        val current = java.util.concurrent.atomic.AtomicReference<MomentsCardRuntime?>()
        val owner = PreferenceRuntimeOwner(
            prefs, setOf(MomentsCardSettings.ENABLE, MomentsCardSettings.BORDER, MomentsCardSettings.COLORS),
            enabled = { prefs.getBoolean(MomentsCardSettings.ENABLE, false) },
            create = { resources ->
                // Parse once per enabled/settings interval, never during scroll or draw.
                val colors = DynamicRecallGradient.parts(
                    prefs.getString(MomentsCardSettings.COLORS, MomentsCardSettings.DEFAULT_COLORS).orEmpty()
                ).map(Color::parseColor).toIntArray()
                val runtime = MomentsCardRuntime(
                    context, prefs.getBoolean(MomentsCardSettings.BORDER, false), colors
                ) { logError("朋友圈卡片模式", it) }
                current.set(runtime)
                resources.register {
                    try { runtime.close() } finally { current.compareAndSet(runtime, null) }
                }
                if (!runtime.install()) {
                    logError(
                        "朋友圈卡片模式未完整安装，将在 DexReady 时重试",
                        IllegalStateException("one or more confirmed MomentsCard targets are still missing")
                    )
                }
            },
            onError = { logError("朋友圈卡片启停失败", it) }, restartOnChange = true
        )
        trackResource { owner.close() }
        owner.start()
        subscribe(Events.DexReady::class.java) { current.get()?.install() }
    }

    companion object { const val ID = "moments_card_mode" }
}

internal data class MomentsCardHostProfile(
    val versionName: String,
    val versionCode: Long,
    val legacyMediaClass: String,
    val legacyAuxiliaryClass: String,
    val improveTargetClass: String,
    val improveDispatchOwner: String,
    val improveHolderClass: String,
    val improveItemClass: String
) {
    companion object {
        fun resolve(versionName: String?, versionCode: Long): MomentsCardHostProfile? = when {
            versionName == "8.0.78" && versionCode == 3180L -> MomentsCardHostProfile(
                versionName, versionCode,
                "com.tencent.mm.plugin.sns.ui.et", "com.tencent.mm.plugin.sns.ui.rt",
                "fk4.m2", "fk4.m2", "vv5.s0", "lk4.b"
            )
            versionName == "8.0.80" && versionCode == 3220L -> MomentsCardHostProfile(
                versionName, versionCode,
                "com.tencent.mm.plugin.sns.ui.bu", "com.tencent.mm.plugin.sns.ui.ou",
                "yk4.o2", "yk4.f2", "qw5.s0", "el4.b"
            )
            else -> null
        }
    }
}

/** Hooks only the DEX-confirmed legacy and Improve row bindings for supported builds. */
internal class MomentsCardRuntime(
    private val context: FeatureContext,
    private val border: Boolean,
    private val colors: IntArray,
    private val report: (Throwable) -> Unit
) : AutoCloseable {
    private val hooks = OwnedHooks(report)
    private val main = Handler(Looper.getMainLooper())
    // State is owned by a keyed row tag; the index never owns host View/Drawable cycles.
    // A replaced drawable must not lose the baseline and compound padding at next bind.
    private val originals = WeakHashMap<View, WeakReference<Original>>()
    private val ownerToken = Any()
    // Weak index; the installed drawable owns the original background, not the runtime.
    private val listBackgrounds = WeakHashMap<View, WeakReference<TimelineBackground>>()
    private class TimelineBackground(val original: Drawable?, private val resources: Resources) :
        android.graphics.drawable.ColorDrawable(timelineColor(resources)) {
        override fun draw(canvas: Canvas) {
            val next = timelineColor(resources)
            if (color != next) color = next
            super.draw(canvas)
        }
    }
    private val rowAttachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) { styleTimeline(view) }
        override fun onViewDetachedFromWindow(view: View) {}
    }
    private fun styleTimeline(row: View) {
        if (closed) return
        var ancestor = row.parent
        repeat(12) {
            val view = ancestor as? View ?: return
            // 8.0.78 emh/bl3.xml names ImproveRecyclerView; legacy rows use AbsListView.
            if (view is android.widget.AbsListView ||
                view.javaClass.name == "com.tencent.mm.plugin.sns.ui.improve.view.ImproveRecyclerView") {
                if (listBackgrounds[view]?.get() != null || listBackgrounds.size >= 16) return
                val background = TimelineBackground(view.background, view.resources)
                listBackgrounds[view] = WeakReference(background)
                view.background = background
                return
            }
            ancestor = view.parent
        }
    }
    @Volatile private var closed = false
    private var hostProfileResolved = false
    private var resolvedProfile: MomentsCardHostProfile? = null
    private var hostVersionSummary = "unknown"
    private val reportedInstallFailures = mutableSetOf<String>()
    private var legacyCreateInstalled = false
    private var legacyBindInstalled = false
    private var improveInstalled = false

    @Synchronized fun install(): Boolean {
        if (closed) return false
        val loader = context.loadPackageParam().classLoader
        val profile = resolveHostProfile(loader) ?: return false
        if (!legacyCreateInstalled || !legacyBindInstalled) installLegacy(loader, profile)
        if (!improveInstalled) installImprove(loader, profile)
        val complete = legacyCreateInstalled && legacyBindInstalled && improveInstalled
        if (!complete) {
            reportInstallFailure(
                "incomplete-hook-set",
                IllegalStateException(
                    "confirmed target set incomplete: legacyCreate=$legacyCreateInstalled " +
                        "legacyBind=$legacyBindInstalled improve=$improveInstalled"
                )
            )
        }
        return complete
    }

    private fun resolveHostProfile(loader: ClassLoader): MomentsCardHostProfile? {
        if (hostProfileResolved) return resolvedProfile
        val info = runCatching { WeChatVersionApi.build(context.hostContext(), loader) }
            .onFailure { reportInstallFailure("version", it) }
            .getOrNull() ?: return null
        hostVersionSummary = "${info.versionName}/code=${info.versionCode}"
        hostProfileResolved = true
        return MomentsCardHostProfile.resolve(info.versionName, info.versionCode).also { profile ->
            resolvedProfile = profile
            if (profile == null) {
                reportInstallFailure(
                    "unsupported-version",
                    IllegalStateException("unsupported exact version pair $hostVersionSummary")
                )
            }
        }
    }

    private fun installLegacy(loader: ClassLoader, profile: MomentsCardHostProfile) {
        try {
            val owner = requireHostClass(loader, LEGACY, "legacy-owner")
            val holder = requireHostClass(loader, HOLDER, "legacy-holder")
            val media = requireHostClass(loader, profile.legacyMediaClass, "legacy-media")
            val auxiliary = requireHostClass(loader, profile.legacyAuxiliaryClass, "legacy-auxiliary")
            val snsInfo = requireHostClass(loader, SNS_INFO, "legacy-sns-info")
            val timeLineObject = requireHostClass(loader, TIMELINE_OBJECT, "legacy-timeline-object")
            val rootField = KavaReflector.findDeclaredField(holder, "h")
                ?.takeIf { it.type == View::class.java }
                ?: throw NoSuchFieldException("$HOLDER.h: android.view.View")
            val create = KavaReflector.declaredMethods(owner).singleOrNull { method ->
                method.declaringClass == owner && method.name == "t" &&
                    method.returnType == View::class.java && !KavaReflector.isStatic(method) &&
                    !KavaReflector.isAbstract(method) && method.parameterTypes.toList() == listOf(
                        android.app.Activity::class.java, holder, Integer.TYPE, media, snsInfo
                    )
            } ?: throw NoSuchMethodException(
                "$LEGACY.t(Activity,$HOLDER,int,${profile.legacyMediaClass},$SNS_INFO):View"
            )
            val bind = KavaReflector.declaredMethods(owner).singleOrNull { method ->
                method.declaringClass == owner && method.name == "n" &&
                    method.returnType == Void.TYPE && !KavaReflector.isStatic(method) &&
                    !KavaReflector.isAbstract(method) && method.parameterTypes.toList() == listOf(
                        holder, Integer.TYPE, snsInfo, timeLineObject, Integer.TYPE, media, auxiliary
                    )
            } ?: throw NoSuchMethodException(
                "$LEGACY.n($HOLDER,int,$SNS_INFO,$TIMELINE_OBJECT,int,${profile.legacyMediaClass},${profile.legacyAuxiliaryClass}):void"
            )
            if (!legacyCreateInstalled) {
                val createHandle = hooks.hook(create, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!closed && !param.hasThrowable()) (param.result as? View)?.let { style(it) }
                    }
                })
                if (createHandle == null) {
                    reportInstallFailure(
                        "legacy-create-hook",
                        IllegalStateException("OwnedHooks.hook returned null for ${create.toGenericString()}")
                    )
                } else {
                    legacyCreateInstalled = true
                }
            }
            if (!legacyBindInstalled) {
                val bindHandle = hooks.hook(bind, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (closed || param.hasThrowable()) return
                        runCatching {
                            (KavaReflector.readField(rootField, param.args[0]) as? View)?.let { style(it) }
                        }.onFailure(report)
                    }
                })
                if (bindHandle == null) {
                    reportInstallFailure(
                        "legacy-bind-hook",
                        IllegalStateException("OwnedHooks.hook returned null for ${bind.toGenericString()}")
                    )
                } else {
                    legacyBindInstalled = true
                }
            }
        } catch (error: Throwable) {
            reportInstallFailure("legacy-resolve", error)
        }
    }

    private fun installImprove(loader: ClassLoader, profile: MomentsCardHostProfile) {
        try {
            val target = requireHostClass(loader, profile.improveTargetClass, "improve-target")
            check(ViewGroup::class.java.isAssignableFrom(target)) {
                "${profile.improveTargetClass} is not a ViewGroup subclass"
            }
            val dispatchOwner = requireHostClass(loader, profile.improveDispatchOwner, "improve-dispatch-owner")
            check(target.isAssignableFrom(dispatchOwner) && ViewGroup::class.java.isAssignableFrom(dispatchOwner)) {
                "${profile.improveDispatchOwner} is outside ViewGroup target ${profile.improveTargetClass}"
            }
            val holder = requireHostClass(loader, profile.improveHolderClass, "improve-holder")
            val item = requireHostClass(loader, profile.improveItemClass, "improve-item")
            val divider = KavaReflector.findMethod(target, "getDivider")
                ?.takeIf {
                    it.returnType == View::class.java && !KavaReflector.isStatic(it) &&
                        !KavaReflector.isAbstract(it) && it.declaringClass.isAssignableFrom(target)
                }
                ?: throw NoSuchMethodException(
                    "${profile.improveTargetClass}.getDivider():View (including inherited public method)"
                )
            val bind = KavaReflector.declaredMethods(dispatchOwner).singleOrNull { method ->
                method.declaringClass == dispatchOwner && method.name == "h" &&
                    method.returnType == java.lang.Boolean.TYPE && !KavaReflector.isStatic(method) &&
                    !KavaReflector.isAbstract(method) && method.parameterTypes.toList() == listOf(
                        holder, item, Integer.TYPE
                    )
            } ?: throw NoSuchMethodException(
                "${profile.improveDispatchOwner}.h(${profile.improveHolderClass},${profile.improveItemClass},int):boolean"
            )
            val bindHandle = hooks.hook(bind, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (closed || param.hasThrowable()) return
                    val view = param.thisObject as? ViewGroup ?: return
                    if (!target.isInstance(view) || !dispatchOwner.isInstance(view)) return
                    runCatching {
                        val dividerView = KavaReflector.invokeOrThrow(divider, view) as? View
                        style(view, dividerView)
                    }.onFailure(report)
                }
            })
            if (bindHandle == null) {
                reportInstallFailure(
                    "improve-hook",
                    IllegalStateException("OwnedHooks.hook returned null for ${bind.toGenericString()}")
                )
            } else {
                improveInstalled = true
            }
        } catch (error: Throwable) {
            reportInstallFailure("improve-resolve", error)
        }
    }

    private fun requireHostClass(loader: ClassLoader, className: String, stage: String): Class<*> =
        KavaReflector.loadClass(className, loader)
            ?: throw ClassNotFoundException("$stage class $className missing for $hostVersionSummary")

    private fun reportInstallFailure(stage: String, error: Throwable) {
        if (!reportedInstallFailures.add(stage)) return
        runCatching {
            report(IllegalStateException("朋友圈卡片模式安装失败: version=$hostVersionSummary stage=$stage", error))
        }
    }

    private fun style(view: View, divider: View? = null) {
        if (closed || Looper.myLooper() != Looper.getMainLooper()) return
        val tagged = view.getTag(t.mma.R.id.hchat_moments_card_state) as? Original
        if (tagged != null && tagged.owner === ownerToken) {
            applyStyle(view, tagged)
            return
        }
        if (originals.size >= MAX_VIEWS) return
        // A retired generation may still be awaiting its main-thread cleanup.
        if (tagged != null) restore(view, tagged)
        styleTimeline(view)
        val density = view.resources.displayMetrics.density
        val side = (6 * density + .5f).toInt()
        val gap = (MomentsCardSettings.GAP_DP * density + .5f).toInt()
        val original = Original(
            view.background, view.foreground?.let { java.lang.ref.WeakReference(it) },
            view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom,
            divider?.let { java.lang.ref.WeakReference(it) }, divider?.visibility ?: View.GONE,
            view.elevation, view.translationZ, ownerToken
        )
        originals[view] = WeakReference(original)
        // The row, not a replaceable background, owns its baseline for its full lifetime.
        view.setTag(t.mma.R.id.hchat_moments_card_state, original)
        view.addOnAttachStateChangeListener(rowAttachListener)
        original.installedBackground = WeakReference(MomentsCardDrawable(
            density, gap, side, MomentsCardSettings.CARD_BACKGROUND, null, original,
            surround = Color.WHITE, themeResources = view.resources
        ))
        applyStyle(view, original)
    }
    private fun applyStyle(view: View, original: Original) {
        val density = view.resources.displayMetrics.density
        val side = (6 * density + .5f).toInt()
        val gap = (MomentsCardSettings.GAP_DP * density + .5f).toInt()
        val inset = (MomentsCardSettings.CONTENT_INSET_DP * density + .5f).toInt()
        val fill = original.installedBackground?.get() ?: MomentsCardDrawable(
            density, gap, side, MomentsCardSettings.CARD_BACKGROUND, null, original,
            surround = Color.WHITE, themeResources = view.resources
        ).also { original.installedBackground = WeakReference(it) }
        if (view.background !== fill) view.background = fill
        if (border) {
            val foreground = original.installedForeground?.get() ?: run {
                val stroke = MomentsCardDrawable(density, gap, side, Color.TRANSPARENT, colors)
                (original.foreground?.get()?.let { LayerDrawable(arrayOf(it, stroke)) } ?: stroke)
                    .also { original.installedForeground = WeakReference(it) }
            }
            if (view.foreground !== foreground) view.foreground = foreground
        }
        if (view.elevation != 0f) view.elevation = 0f
        if (view.translationZ != 0f) view.translationZ = 0f
        // Absolute baseline + one inset; never read the already styled padding as baseline.
        val left = original.left + side + inset
        val top = original.top + inset
        val right = original.right + side + inset
        val bottom = original.bottom + gap + inset
        if (view.paddingLeft != left || view.paddingTop != top ||
            view.paddingRight != right || view.paddingBottom != bottom) {
            view.setPadding(left, top, right, bottom)
        }
        original.divider?.get()?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
    }
    private fun restore(view: View, old: Original) {
        if (view.getTag(t.mma.R.id.hchat_moments_card_state) !== old) return
        if (view.background === old.installedBackground?.get()) view.background = old.background
        if (view.foreground === old.installedForeground?.get()) view.foreground = old.foreground?.get()
        // Background replacement must not prevent releasing our content inset.
        view.setPadding(old.left, old.top, old.right, old.bottom)
        view.elevation = old.elevation
        view.translationZ = old.translationZ
        old.divider?.get()?.visibility = old.dividerVisibility
        view.setTag(t.mma.R.id.hchat_moments_card_state, null)
    }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        hooks.close()
        // A single main-thread release; never post per row or retain an Activity globally.
        val restore = Runnable {
            originals.entries.toList().forEach { (view, reference) ->
                view.removeOnAttachStateChangeListener(rowAttachListener)
                val old = reference.get() ?: return@forEach
                runCatching { restore(view, old) }.onFailure(report)
            }
            originals.clear()
            listBackgrounds.entries.toList().forEach { (view, reference) ->
                val installed = reference.get() ?: return@forEach
                runCatching {
                    if (view.background === installed) view.background = installed.original
                }.onFailure(report)
            }
            listBackgrounds.clear()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) restore.run() else main.post(restore)
    }

    private data class Original(
        val background: Drawable?, val foreground: java.lang.ref.WeakReference<Drawable>?,
        val left: Int, val top: Int, val right: Int, val bottom: Int,
        val divider: java.lang.ref.WeakReference<View>?, val dividerVisibility: Int,
        val elevation: Float, val translationZ: Float, val owner: Any,
        var installedBackground: WeakReference<MomentsCardDrawable>? = null,
        var installedForeground: WeakReference<Drawable>? = null
    )

    companion object {
        private const val LEGACY = "com.tencent.mm.plugin.sns.ui.item.BaseTimeLineItem"
        private const val HOLDER = "com.tencent.mm.plugin.sns.ui.item.BaseTimeLineItem\$BaseViewHolder"
        private const val SNS_INFO = "com.tencent.mm.plugin.sns.storage.SnsInfo"
        private const val TIMELINE_OBJECT = "com.tencent.mm.protocal.protobuf.TimeLineObject"
        private const val MAX_VIEWS = 192
    }
}

/** Static GPU-friendly round-rect: no animation, allocation, IO or invalidation loop in draw. */
internal class MomentsCardDrawable(
    private val density: Float, private val gap: Int, private val side: Int,
    fill: Int, private val colors: IntArray?,
    // Keeps restoration state alive exactly as long as the host owns this drawable.
    @Suppress("unused") private val restorationState: Any? = null,
    private val surround: Int = Color.TRANSPARENT,
    private val themeResources: Resources? = null
) : Drawable() {
    private val rect = RectF()
    private val surroundRect = RectF()
    private val surroundPaint = if (surround == Color.TRANSPARENT) null else
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = surround; style = Paint.Style.FILL }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        // Paint alpha modulates shader colors: a transparent unused fill hides the stroke.
        color = if (colors == null) fill else Color.WHITE
        style = if (colors == null) Paint.Style.FILL else Paint.Style.STROKE
        strokeWidth = MomentsCardSettings.STROKE_DP * density
    }
    private val radius = MomentsCardSettings.CORNER_RADIUS_DP * density
    private var drawRadius = radius
    override fun onBoundsChange(bounds: Rect) {
        surroundRect.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat())
        val half = if (colors == null) 0f else paint.strokeWidth / 2
        rect.set(bounds.left + side + half, bounds.top + half, bounds.right - side - half, bounds.bottom - gap - half)
        // Match the inner stroke curve to the fill; clamp short rows to a capsule.
        drawRadius = minOf((radius - half).coerceAtLeast(0f),
            rect.width().coerceAtLeast(0f) / 2, rect.height().coerceAtLeast(0f) / 2)
        if (colors != null && rect.width() > 0) {
            paint.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, colors, null, Shader.TileMode.CLAMP)
        }
    }
    override fun draw(canvas: Canvas) {
        // Constant-time host configuration read; already-bound rows follow theme changes.
        themeResources?.let { resources ->
            val nextFill = cardColor(resources)
            if (colors == null && paint.color != nextFill) {
                val alpha = paint.alpha
                paint.color = nextFill
                paint.alpha = alpha
            }
            val nextSurround = timelineColor(resources)
            surroundPaint?.let {
                if (it.color != nextSurround) {
                    val alpha = it.alpha
                    it.color = nextSurround
                    it.alpha = alpha
                }
            }
        }
        surroundPaint?.let { canvas.drawRect(surroundRect, it) }
        if (!rect.isEmpty) canvas.drawRoundRect(rect, drawRadius, drawRadius, paint)
    }
    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha; surroundPaint?.alpha = alpha; invalidateSelf()
    }
    override fun setColorFilter(filter: ColorFilter?) {
        paint.colorFilter = filter; surroundPaint?.colorFilter = filter; invalidateSelf()
    }
    @Deprecated("Drawable opacity is deprecated")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

// Read the row's host configuration, not the module/application configuration.
private fun isNight(resources: Resources): Boolean =
    resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

private fun cardColor(resources: Resources): Int =
    if (isNight(resources)) MomentsCardSettings.CARD_BACKGROUND_DARK else MomentsCardSettings.CARD_BACKGROUND

private fun timelineColor(resources: Resources): Int =
    if (isNight(resources)) MomentsCardSettings.TIMELINE_BACKGROUND_DARK else Color.WHITE
