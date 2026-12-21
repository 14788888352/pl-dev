// Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
// Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
package t.mma.hooks.items.globalbackground

import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.PreferenceRuntimeOwner
import t.mma.ui.FeatureSettingsProvider
import t.mma.ui.SimpleFeatureSettingsProvider
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.ref.WeakReference
import java.util.WeakHashMap

class DisableChatBackgroundDimmingSettingsProvider : SimpleFeatureSettingsProvider(
    DisableChatBackgroundDimmingFeature.ID, "禁用聊天背景压暗", "暗色模式下不再压暗聊天背景图片",
    FeatureSettingsProvider.CATEGORY_PRACTICAL, true
)

class DisableChatBackgroundDimmingFeature : BaseFeature() {
    companion object { const val ID = "disable_chat_background_dimming" }
    override fun featureId() = ID
    override fun name() = "禁用聊天背景压暗"
    override fun isEnabled(context: FeatureContext) = true

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(DisableChatBackgroundDimmingSettingsProvider())
    }

    override fun onFeatureInstall(context: FeatureContext) {
        if (context.loadPackageParam().processName != context.loadPackageParam().packageName) return
        val settings = GlobalBackgroundSettings
        val prefs = settings.preferences(context.hostContext())
        val owner = PreferenceRuntimeOwner(
            prefs = prefs,
            keys = setOf(settings.KEY_DIMMING),
            enabled = { prefs.getBoolean(settings.KEY_DIMMING, false) },
            create = { scope ->
                val masks = ChatDimmingMasks()
                scope.register { masks.close() }
                val subscription = ChatBackgroundInit.observe(context, masks::onInit)
                scope.register { subscription.close() }
            },
            onError = { logError("禁用聊天背景压暗启停失败", it) }
        )
        trackResource { owner.close() }
        owner.start()
    }
}

internal class ChatDimmingMasks : AutoCloseable {
    private class Mask(val visibility: Int, val drawable: WeakReference<ColorDrawable>)
    private val hidden = WeakHashMap<ImageView, Mask>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false

    fun onInit(component: Any) {
        if (closed) return
        if (Looper.myLooper() !== main.looper) {
            main.post { onInit(component) }
            return
        }
        for (field in KavaReflector.declaredFields(component.javaClass)) {
            if (field.type != ImageView::class.java || KavaReflector.isStatic(field)) continue
            val view = KavaReflector.readField(field, component) as? ImageView ?: continue
            val drawable = view.background as? ColorDrawable
            if (drawable == null || drawable.color != BackgroundPolicy.DIM_OVERLAY_COLOR) {
                hidden.remove(view)
                continue
            }
            // Native initialization may reset visibility. Remember the new value, never our own GONE.
            if (view.visibility == View.GONE) continue
            hidden[view] = Mask(view.visibility, WeakReference(drawable))
            view.visibility = View.GONE
        }
    }

    override fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        val restore = Runnable {
            for ((view, mask) in hidden.entries.toList()) {
                val drawable = mask.drawable.get() ?: continue
                if (view.visibility == View.GONE && view.background === drawable &&
                    drawable.color == BackgroundPolicy.DIM_OVERLAY_COLOR
                ) runCatching { view.visibility = mask.visibility }
                    .onFailure { HLog.e("[Hchat:聊天背景] 恢复遮罩失败", it) }
            }
            hidden.clear()
        }
        if (Looper.myLooper() === main.looper) restore.run() else main.post(restore)
    }
}
