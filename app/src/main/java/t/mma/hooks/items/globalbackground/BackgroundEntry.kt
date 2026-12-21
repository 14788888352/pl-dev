// Adapted from Ujhhgtg/WeKit commit e09e52aabbfbf8370c1b149371821c76258c6c5d.
// Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
package t.mma.hooks.items.globalbackground

import android.widget.ImageView
import de.robv.android.xposed.XC_MethodHook
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.OwnedHooks
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal class BackgroundEntry(
    private val context: FeatureContext,
    private val target: Target,
    private val dispatch: (Any) -> Unit
) : AutoCloseable {
    enum class Target(val cache: String, val key: String) {
        CHAT("Hchat_background_beauty_method_cache", "chat_background_component_init"),
        PREVIEW("Hchat_global_background_method_cache", "multi_touch_image_init")
    }

    private val loader = context.hostClassLoader()
    private val prefs = DexMethodCache.prefs(context.hostContext(), target.cache)
    private val hooks = OwnedHooks { report("注册/释放", it) }
    private val ticket = DexInstallScheduler.installation(
        "background:${target.key}:${System.identityHashCode(loader)}", "背景/${target.key}"
    )

    fun start() {
        if (!install(allowSearch = false)) ticket.schedule { install(allowSearch = true) }
    }

    private fun key() = DexMethodCache.runtimeKey(context.hostContext(), loader)

    private fun install(allowSearch: Boolean): Boolean {
        if (hooks.isClosed()) return false
        return runCatching {
            val runtime = key()
            val method = DexMethodCache.load(prefs, runtime, loader, target.key)?.takeIf(::matches) ?: run {
                if (!allowSearch || hooks.isClosed()) return false
                if (prefs.contains(target.key)) DexMethodCache.clear(prefs, runtime, target.key)
                val found = context.dexKitManager().withCurrentBridge { bridge ->
                    val candidates = bridge.findMethod(FindMethod().apply { matcher(matcherForTarget()) })
                        .mapNotNull { runCatching { it.getMethodInstance(loader) }.getOrNull() }
                        .filter(::matches).distinct()
                    check(candidates.size == 1) { "候选数=${candidates.size}" }
                    candidates.single()
                }
                if (hooks.isClosed() || runtime != key()) return false
                DexMethodCache.save(prefs, runtime, target.key, found)
                found
            }
            if (hooks.isClosed() || runtime != key()) return false
            hooks.hook(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (target == Target.PREVIEW) deliver(param.thisObject)
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (target == Target.CHAT && !param.hasThrowable()) deliver(param.thisObject)
                }
                private fun deliver(receiver: Any?) {
                    if (receiver == null || hooks.isClosed()) return
                    runCatching { dispatch(receiver) }.onFailure { report("分发 $method", it) }
                }
            }) != null
        }.getOrElse {
            report(if (allowSearch) "定位/安装 ()V" else "恢复缓存 ()V", it)
            false
        }
    }

    private fun matcherForTarget() = MethodMatcher().apply {
        returnType = "void"
        paramCount = 0
        when (target) {
            Target.CHAT -> usingEqStrings(
                "MicroMsg.ChattingUI.ChattingBackgroundComponent", "initBackground: info:%s bgId:%s"
            )
            Target.PREVIEW -> {
                declaredClass = MULTI_TOUCH_IMAGE_VIEW
                modifiers = Modifier.FINAL
                addInvoke(MethodMatcher().apply {
                    declaredClass = "android.widget.ImageView"
                    name = "setScaleType"
                })
            }
        }
    }

    private fun matches(method: Method): Boolean {
        if (method.returnType != Void.TYPE || method.parameterCount != 0 || !KavaReflector.isPublic(method) ||
            KavaReflector.isStatic(method) || KavaReflector.isAbstract(method) || Modifier.isNative(method.modifiers)
        ) return false
        return when (target) {
            Target.CHAT -> KavaReflector.declaredFields(method.declaringClass).any {
                !KavaReflector.isStatic(it) && it.type == ImageView::class.java
            }
            Target.PREVIEW -> method.declaringClass.name == MULTI_TOUCH_IMAGE_VIEW &&
                Modifier.isFinal(method.modifiers) && ImageView::class.java.isAssignableFrom(method.declaringClass)
        }
    }

    private fun report(stage: String, error: Throwable) {
        HLog.e("[Hchat:背景] ${target.key} $stage runtime=${runCatching { key() }.getOrNull()}", error)
    }

    override fun close() {
        ticket.close()
        hooks.close()
    }

    companion object {
        const val MULTI_TOUCH_IMAGE_VIEW = "com.tencent.mm.ui.base.MultiTouchImageView"
    }
}
