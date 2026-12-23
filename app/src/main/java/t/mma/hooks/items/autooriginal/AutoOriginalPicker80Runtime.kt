package t.mma.hooks.items.autooriginal

import android.content.SharedPreferences
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.FeatureResourceScope
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Modifier

/** 8.0.80/3220 only; the legacy gallery's Intent contract remains independent. */
internal class AutoOriginalPicker80Runtime(
    private val context: FeatureContext,
    private val prefs: SharedPreferences
) : AutoCloseable {
    private val scope = FeatureResourceScope { HLog.e("$TAG 释放新相册 Hook 失败", it) }
    private var reportedFailure = false

    fun install() {
        val type = KavaReflector.loadClass(ARGUMENTS, context.hostClassLoader())
            ?: error("缺少 $ARGUMENTS")
        val initial = KavaReflector.findDeclaredMethod(type, "getInitialSendOriginal")
            ?: error("缺少 $ARGUMENTS.getInitialSendOriginal()Z")
        val toUser = KavaReflector.findDeclaredMethod(type, "getToUser")
            ?: error("缺少 $ARGUMENTS.getToUser()Ljava/lang/String;")
        check(initial.returnType == Boolean::class.javaPrimitiveType &&
            toUser.returnType == String::class.java &&
            !Modifier.isAbstract(initial.modifiers) && !Modifier.isStatic(initial.modifiers))
        val handle = HookRegistry.get().hook(initial, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (scope.isClosed() || param.hasThrowable() || !prefs.getBoolean(
                        AutoOriginalImageSettings.KEY_ENABLE, AutoOriginalImageSettings.DEFAULT_ENABLE)) return
                try {
                    // Only the chatting feature's typed arguments; never force UI or send actions.
                    val talker = KavaReflector.invokeOrThrow(toUser, param.thisObject) as? String
                    if (!talker.isNullOrBlank()) param.result = true
                } catch (error: Throwable) {
                    if (!reportedFailure) {
                        reportedFailure = true
                        HLog.e("$TAG 微信8.0.80/3220 新相册初值失败: ${initial.toGenericString()}", error)
                    }
                }
            }
        })
        scope.register { HookRegistry.get().unhook(handle) }
    }

    override fun close() = scope.close()

    private companion object {
        const val TAG = "[Hchat:AutoOriginalImage]"
        const val ARGUMENTS = "com.tencent.mm.plugin.picker.scene.chatting.ChattingLocalMediaPickerFeatureArguments"
    }
}
