/*
 * Adapted from Ujhhgtg/WeKit commit b51532bf3427348af824d7d704e55081fac9ca55.
 * Licensed under GPL-3.0; see docs/third_party/monet-engine-module-generator-GPL-3.0.txt.
 */
package t.mma.hooks.items.monetengine

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.BaseFeature
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.OwnedHooks
import t.mma.hooks.items.monetgenerator.MonetModuleGeneratorSettings
import t.mma.utils.KavaReflector
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** 仅负责微信原生控件；RRO 模块生成器和设置界面着色有各自的生命周期。 */
class MonetEngineFeature : BaseFeature() {
    override fun featureId() = ID
    override fun name() = "莫奈引擎"

    override fun onFeatureInit(context: FeatureContext) {
        registerSettingsProvider(MonetEngineSettingsProvider()) {
            MonetEngineSettings.isEnabled(context.hostContext())
        }
    }

    override fun onFeatureInstall(context: FeatureContext) {
        if (context.loadPackageParam().processName != context.loadPackageParam().packageName) return
        val app = context.hostContext().applicationContext ?: context.hostContext()
        val options = MonetEngineSettings.read(MonetEngineSettings.preferences(app))
        if (!options.applyToWechat || MonetModuleGeneratorSettings.isEnabled(app)) return

        // 宿主不跟随模块设置页的强制深浅模式；固定启动时的配色，绘制回调不读配置。
        val dark = app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val scheme = MonetEngineSettings.materialScheme(app, dark, options) ?: return
        val runtime = Runtime(scheme.primary.toArgb(), scheme.onPrimary.toArgb())
        trackResource { runtime.close() }
        runtime.install(context.hostClassLoader())
    }

    private inner class Runtime(private val primary: Int, private val onPrimary: Int) {
        private val hooks = OwnedHooks { logError("莫奈引擎挂载或卸载失败", it) }
        private val primaryTint = ColorStateList.valueOf(primary)
        private val reported = AtomicBoolean(false)
        @Volatile private var active = true

        // View 构造期间可能先写入 ColorDrawable，稍后的 inflate 回调仍要认出原来的绿色按钮。
        // 只记实际替换过的 drawable，不能用“碰巧与新主色相等”来判断普通/取消按钮。
        private val recoloredButtons = Collections.synchronizedMap(WeakHashMap<ColorDrawable, Boolean>())

        fun install(loader: ClassLoader) {
            installSwitches(loader)
            hook(Paint::class.java, "setColor", Integer.TYPE, callback = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (active && param.args[0] as Int == BRAND_GREEN) param.args[0] = primary
                }
            })
            hook(View::class.java, "setBackgroundDrawable", Drawable::class.java, callback = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val fill = param.args[0] as? ColorDrawable ?: return
                    if (!active || fill.color != BRAND_GREEN) return
                    recolor {
                        if (param.thisObject is Button) recoloredButtons[fill] = true
                        fill.mutate()
                        fill.color = primary
                    }
                }
            })
            hook(View::class.java, "onFinishInflate", callback = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val button = param.thisObject as? Button ?: return
                    if (!active || param.hasThrowable()) return
                    recolor {
                        if (button.background?.hasBrandGreen() == true) {
                            button.setTextColor(onPrimary)
                            button.backgroundTintList = primaryTint
                        }
                    }
                }
            })
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                hook(TextView::class.java, "onAttachedToWindow", callback = object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val input = param.thisObject as? EditText ?: return
                        if (!active || param.hasThrowable()) return
                        recolor {
                            input.textCursorDrawable?.mutate()?.let {
                                it.setTint(primary)
                                input.textCursorDrawable = it
                            }
                            input.textSelectHandle?.mutate()?.let {
                                input.setTextSelectHandle(it)
                                input.textSelectHandle?.setTint(primary)
                            }
                        }
                    }
                })
            }
        }

        private fun installSwitches(loader: ClassLoader) {
            val type = KavaReflector.loadClass("com.tencent.mm.ui.widget.MMSwitchBtn", loader)
            if (type == null || !View::class.java.isAssignableFrom(type)) {
                logIneffective("微信开关控件未找到，跳过开关着色")
                return
            }
            val fields = generateSequence<Class<*>>(type) { it.superclass }
                .takeWhile { it != View::class.java }
                .flatMap { KavaReflector.declaredFields(it) }
                .filter { it.type == Integer.TYPE && !KavaReflector.isStatic(it) }
                .toList()
            val constructors = KavaReflector.declaredConstructors(type).filter { Modifier.isPublic(it.modifiers) }
            if (fields.isEmpty() || constructors.isEmpty()) {
                logIneffective("微信开关控件缺少实例颜色字段或公开构造方法")
                return
            }
            val callback = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!active || param.hasThrowable()) return
                    val button = param.thisObject
                    for (field in fields) {
                        if (KavaReflector.readField(field, button) == BRAND_GREEN) {
                            KavaReflector.writeField(field, button, primary)
                        }
                    }
                }
            }
            constructors.forEach { hooks.hook(it, callback) }
        }

        private fun hook(owner: Class<*>, name: String, vararg types: Class<*>, callback: XC_MethodHook) {
            val method = KavaReflector.findDeclaredMethod(owner, name, *types)
            if (method == null || method.returnType != Void.TYPE || KavaReflector.isAbstract(method) ||
                KavaReflector.isStatic(method) || !method.parameterTypes.contentEquals(types)) {
                logIneffective("缺少预期的 ${owner.simpleName}.$name 签名")
                return
            }
            hooks.hook(method, callback)
        }

        private fun Drawable.hasBrandGreen(): Boolean = when (this) {
            is ColorDrawable -> color == BRAND_GREEN || (color == primary && recoloredButtons.remove(this) == true)
            is GradientDrawable -> color?.defaultColor == BRAND_GREEN
            is StateListDrawable -> current.takeIf { it !== this }?.hasBrandGreen() == true
            else -> false
        }

        private inline fun recolor(action: () -> Unit) {
            try {
                action()
            } catch (error: Throwable) {
                if (reported.compareAndSet(false, true)) logError("控件着色异常", error)
            }
        }

        fun close() {
            active = false
            hooks.close()
            recoloredButtons.clear()
        }
    }

    companion object {
        const val ID = "monet_engine"
        private const val BRAND_GREEN = 0xFF07C160.toInt()
    }
}
