package t.mma.hooks.items.automerge

import android.content.SharedPreferences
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
    private val attaching = ThreadLocal<ArrayDeque<Any>>()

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
        val attach = requiredMethod(reducer, "f", requiredClass("fx3.o0"), requiredClass("eb6.l"))
        val publish = requiredMethod(reducer, "q", state)
        check(attach.returnType == Void.TYPE && publish.returnType == Void.TYPE &&
            !Modifier.isAbstract(attach.modifiers) && !Modifier.isStatic(attach.modifiers) &&
            !Modifier.isAbstract(publish.modifiers) && !Modifier.isStatic(publish.modifiers))

        fun enabled() = !scope.isClosed() && prefs.getBoolean(AutoMergeSettings.KEY_ENABLE, false)
        fun autoChecked(receiver: Any, next: Any): Any? {
            if (!enabled()) return null
            val args = KavaReflector.readField(reducerArguments, receiver) ?: return null
            if ((KavaReflector.invokeOrThrow(toUser, args) as? String).isNullOrBlank()) return null
            if (!state.isInstance(next) ||
                (KavaReflector.readField(availableCount, next) as? Int ?: 0) < 3 ||
                KavaReflector.readField(visible, next) != true ||
                KavaReflector.readField(checked, next) != false ||
                KavaReflector.readField(originalPhase, next) != originalIdleValue ||
                KavaReflector.readField(sendPhase, next) != sendIdleValue) return null
            // This is a pure state reducer. The host calls it on its LifecycleScope
            // worker, then publishes UI observers on Main; never move it to Main.
            val clicked = KavaReflector.invokeOrThrow(reduce, receiver, next, nativeClick) ?: return null
            val clickedState = KavaReflector.readField(transitionState, clicked) ?: return null
            return clickedState.takeIf { enabled() && KavaReflector.readField(checked, it) == true }
        }
        fun report(stage: String, error: Throwable) {
            if (!reportedFailure) {
                reportedFailure = true
                HLog.e("[Hchat:AutoMerge] 微信8.0.80/3220 新相册 $stage 失败: ${reduce.toGenericString()}", error)
            }
        }
        val releases = ArrayList<() -> Unit>()
        fun hook(method: Method, callback: XC_MethodHook) {
            val handle = HookRegistry.get().hook(method, callback)
            releases.add { HookRegistry.get().unhook(handle) }
        }
        try {
            hook(reduce, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!enabled() || param.hasThrowable() ||
                        !selection.isInstance(param.args.getOrNull(1))) return
                    try {
                        val result = param.result ?: return
                        val next = KavaReflector.readField(transitionState, result) ?: return
                        // Native MediaGroupClicked enforces visibility/validation/send restrictions again.
                        // The nested hook sees a click, not SelectionChanged, so manual uncheck stays manual.
                        val clickedState = autoChecked(param.thisObject ?: return, next) ?: return
                        val replacement = KavaReflector.invokeOrThrow(copy, null, result, clickedState, null, 2, null)
                            ?: error("新相册 transition copy 返回空")
                        if (enabled()) param.result = replacement
                    } catch (error: Throwable) {
                        report("选择刷新", error)
                    }
                }
            })
            // Surface attach restores the current selection with q(q.d(...)) directly,
            // bypassing d(). Limit this second path to that exact synchronous call frame;
            // ordinary cross-surface publication/manual uncheck must remain untouched.
            hook(attach, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!enabled()) return
                    val receiver = param.thisObject ?: return
                    val stack = attaching.get() ?: ArrayDeque<Any>().also(attaching::set)
                    stack.addLast(receiver)
                    param.setObjectExtra("Hchat:AutoMerge:attach", true)
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.getObjectExtra("Hchat:AutoMerge:attach") != true) return
                    val stack = attaching.get() ?: return
                    stack.removeLastOrNull()
                    if (stack.isEmpty()) attaching.remove()
                }
            })
            hook(publish, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val receiver = param.thisObject ?: return
                    if (!enabled() || attaching.get()?.lastOrNull() !== receiver) return
                    try {
                        val next = param.args.getOrNull(0) ?: return
                        autoChecked(receiver, next)?.let { if (enabled()) param.args[0] = it }
                    } catch (error: Throwable) {
                        report("恢复选择", error)
                    }
                }
            })
        } catch (error: Throwable) {
            releases.asReversed().forEach { release -> runCatching(release).onFailure { report("安装回滚", it) } }
            throw error
        }
        releases.forEach(scope::register)
    }

    private fun requiredClass(name: String): Class<*> =
        KavaReflector.loadClass(name, context.hostClassLoader()) ?: error("缺少微信类 $name")

    private fun requiredField(owner: Class<*>, name: String, type: Class<*>): Field =
        (KavaReflector.findDeclaredField(owner, name) ?: error("缺少微信字段 ${owner.name}.$name"))
            .also { check(it.type == type) { "微信字段类型不匹配 ${owner.name}.$name" } }

    private fun requiredMethod(owner: Class<*>, name: String, vararg args: Class<*>): Method =
        KavaReflector.findDeclaredMethod(owner, name, *args) ?: error("缺少微信方法 ${owner.name}.$name")
}
