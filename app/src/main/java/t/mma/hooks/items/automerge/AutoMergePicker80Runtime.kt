package t.mma.hooks.items.automerge

import android.content.SharedPreferences
import android.os.Looper
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.FeatureResourceScope
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Verified classes5 DEX contract for 8.0.80/3220's session-based chatting picker. */
internal class AutoMergePicker80Runtime(
    private val context: FeatureContext,
    private val prefs: SharedPreferences,
    private val scope: FeatureResourceScope
) {
    private var reportedFailure = false

    fun install() {
        val reducer = requiredClass("tx3.w2")
        val state = requiredClass("tx3.r2")
        val baseState = requiredClass("eg5.a")
        val baseAction = requiredClass("eg5.d")
        val selection = requiredClass("tx3.e")
        val click = requiredClass("tx3.c")
        val transition = requiredClass("com.tencent.mm.sdk.statecenter.enhanced.l")
        val arguments = requiredClass("com.tencent.mm.plugin.picker.scene.chatting.ChattingLocalMediaPickerFeatureArguments")
        val reduce = requiredMethod(reducer, "d", baseState, baseAction).also {
            check(it.returnType == transition && !Modifier.isAbstract(it.modifiers) && !Modifier.isStatic(it.modifiers))
        }
        val reducerArguments = requiredField(reducer, "a", arguments)
        val toUser = requiredMethod(arguments, "getToUser").also { check(it.returnType == String::class.java) }
        val transitionState = requiredField(transition, "a", baseState)
        val availableCount = requiredField(state, "h", Int::class.javaPrimitiveType!!)
        val visible = requiredField(state, "i", Boolean::class.javaPrimitiveType!!)
        val checked = requiredField(state, "m", Boolean::class.javaPrimitiveType!!)
        val originalPhase = requiredField(state, "n", requiredClass("tx3.e1"))
        val sendPhase = requiredField(state, "o", requiredClass("tx3.j2"))
        // JADX restores enum labels; the real DEX members for IDLE are both named d.
        val originalIdle = requiredField(originalPhase.type, "d", originalPhase.type)
        val sendIdle = requiredField(sendPhase.type, "d", sendPhase.type)
        val clickInstance = requiredField(click, "b", click).also { check(Modifier.isStatic(it.modifiers)) }
        // Use the host's copy$default to retain the original transition's effects unchanged.
        val copy = requiredMethod(transition, "a", transition, baseState, List::class.java,
            Int::class.javaPrimitiveType!!, Any::class.java).also {
            check(it.returnType == transition && Modifier.isStatic(it.modifiers))
        }
        check(baseState.isAssignableFrom(state) && baseAction.isAssignableFrom(selection) &&
            baseAction.isAssignableFrom(click))
        val nativeClick = KavaReflector.readField(clickInstance, null as Any?) ?: error("缺少 tx3.c.b")
        val originalIdleValue = KavaReflector.readField(originalIdle, null as Any?) ?: error("缺少 tx3.e1.d(IDLE)")
        val sendIdleValue = KavaReflector.readField(sendIdle, null as Any?) ?: error("缺少 tx3.j2.d(IDLE)")

        val handle = HookRegistry.get().hook(reduce, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (scope.isClosed() || param.hasThrowable() ||
                    !prefs.getBoolean(AutoMergeSettings.KEY_ENABLE, false) ||
                    Looper.myLooper() != Looper.getMainLooper() ||
                    !selection.isInstance(param.args.getOrNull(1))) return
                try {
                    val args = KavaReflector.readField(reducerArguments, param.thisObject) ?: return
                    if ((KavaReflector.invokeOrThrow(toUser, args) as? String).isNullOrBlank()) return
                    val result = param.result ?: return
                    val next = KavaReflector.readField(transitionState, result) ?: return
                    if (!state.isInstance(next) ||
                        (KavaReflector.readField(availableCount, next) as? Int ?: 0) < 3 ||
                        KavaReflector.readField(visible, next) != true ||
                        KavaReflector.readField(checked, next) != false ||
                        KavaReflector.readField(originalPhase, next) != originalIdleValue ||
                        KavaReflector.readField(sendPhase, next) != sendIdleValue) return
                    // Native MediaGroupClicked enforces visibility/validation/send restrictions again.
                    // The nested hook sees a click, not SelectionChanged, so manual uncheck stays manual.
                    val clicked = KavaReflector.invokeOrThrow(reduce, param.thisObject, next, nativeClick) ?: return
                    val clickedState = KavaReflector.readField(transitionState, clicked) ?: return
                    if (KavaReflector.readField(checked, clickedState) != true) return
                    param.result = KavaReflector.invokeOrThrow(copy, null, result, clickedState, null, 2, null)
                        ?: error("新相册 transition copy 返回空")
                } catch (error: Throwable) {
                    if (!reportedFailure) {
                        reportedFailure = true
                        HLog.e("[Hchat:AutoMerge] 微信8.0.80/3220 新相册刷新失败: ${reduce.toGenericString()}", error)
                    }
                }
            }
        })
        scope.register { HookRegistry.get().unhook(handle) }
    }

    private fun requiredClass(name: String): Class<*> =
        KavaReflector.loadClass(name, context.hostClassLoader()) ?: error("缺少微信类 $name")

    private fun requiredField(owner: Class<*>, name: String, type: Class<*>): Field =
        (KavaReflector.findDeclaredField(owner, name) ?: error("缺少微信字段 ${owner.name}.$name"))
            .also { check(it.type == type) { "微信字段类型不匹配 ${owner.name}.$name" } }

    private fun requiredMethod(owner: Class<*>, name: String, vararg args: Class<*>): Method =
        KavaReflector.findDeclaredMethod(owner, name, *args) ?: error("缺少微信方法 ${owner.name}.$name")
}
