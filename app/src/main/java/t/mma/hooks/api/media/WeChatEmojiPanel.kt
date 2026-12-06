package t.mma.hooks.api.media

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/** A separate, owned native SmileyPanel: selection callbacks never reach ChatFooter's sender. */
internal class WeChatEmojiPanel {
    private var contract: Contract? = null
    private var contractLoader: ClassLoader? = null

    internal data class Contract(
        val panelClass: Class<*>,
        val setCallback: Method,
        val callbackClass: Class<*>,
        val selectMethod: Method,
        val setCustomTab: Method,
        val destroy: Method
    )

    internal class Binding internal constructor(
        val view: View,
        private val release: () -> Unit
    ) : AutoCloseable {
        private var closed = false
        override fun close() {
            if (closed) return
            closed = true
            release()
        }
    }

    fun create(context: Context, talker: String, selected: (String) -> Unit): Binding {
        val loader = context.classLoader
        val abi = contract?.takeIf { contractLoader === loader }
            ?: resolve(loader).also { contract = it; contractLoader = loader }
        val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val panel = newPanel(abi.panelClass, context, dark)
        var active = true
        val callback = Proxy.newProxyInstance(abi.callbackClass.classLoader, arrayOf(abi.callbackClass)) { proxy, method, arguments ->
            when {
                method.declaringClass == Any::class.java -> when (method.name) {
                    "equals" -> proxy === arguments?.firstOrNull()
                    "hashCode" -> System.identityHashCode(proxy)
                    "toString" -> "HchatEmojiSelectionCallback"
                    else -> null
                }
                method.name == abi.selectMethod.name && method.parameterTypes.contentEquals(abi.selectMethod.parameterTypes) -> {
                    if (active) try {
                        val info = arguments?.singleOrNull() ?: error("微信表情回调为空")
                        val getter = KavaReflector.findMethodRecursive(info.javaClass, "getMd5")
                            ?: error("微信表情缺少 getMd5")
                        val md5 = KavaReflector.invokeOrThrow(getter, info) as? String
                            ?: error("微信表情标识为空")
                        require(md5.matches(Regex("[0-9a-fA-F]{32}"))) { "微信表情标识无效" }
                        // Merely return the identity. Sending stays behind the explicit Send button.
                        selected(md5.lowercase(java.util.Locale.ROOT))
                    } catch (error: Throwable) {
                        report("选择回调失败", error)
                    }
                    defaultValue(method.returnType)
                }
                else -> defaultValue(method.returnType)
            }
        }
        val view = panel as View
        lateinit var binding: Binding
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                runCatching { KavaReflector.invokeOrThrow(abi.setCustomTab, panel, "custom") }
                    .onFailure { report("定位单个表情分组", it) }
            }
            override fun onViewDetachedFromWindow(v: View) { binding.close() }
        }
        binding = Binding(view) {
            active = false
            view.removeOnAttachStateChangeListener(detach)
            runCatching { KavaReflector.invokeOrThrow(abi.setCallback, panel, null) }
                .onFailure { report("释放选择回调失败", it) }
            runCatching { KavaReflector.invokeOrThrow(abi.destroy, panel) }
                .onFailure { report("释放原生面板失败", it) }
            // The native constructor registers itself with FragmentActivity's
            // lifecycle. Remove our owned instance when its dialog ends as well.
            runCatching {
                val getter = KavaReflector.findMethodRecursive(context.javaClass, "getLifecycle")
                val lifecycle = getter?.let { KavaReflector.invokeOrThrow(it, context) }
                if (lifecycle != null) {
                    val remove = lifecycle.javaClass.methods.singleOrNull {
                        it.name == "removeObserver" && it.parameterTypes.size == 1 &&
                            it.parameterTypes[0].isInstance(panel)
                    }
                    if (remove != null) KavaReflector.invokeOrThrow(remove, lifecycle, panel)
                }
            }.onFailure { report("解除表情生命周期订阅", it) }
        }
        try {
            KavaReflector.invokeOrThrow(abi.setCallback, panel, callback)
            setBoolean(panel, "setShowSmiley", false)
            setBoolean(panel, "setShowSend", false)
            setBoolean(panel, "setShowStore", false)
            setBoolean(panel, "setShowSearch", false)
            setBoolean(panel, "setShowClose", false)
            setBoolean(panel, "setSmileyPanelExpandable", false)
            KavaReflector.findMethodRecursive(panel.javaClass, "setTalkerName", String::class.java)?.let {
                KavaReflector.invokeOrThrow(it, panel, talker)
            }
            KavaReflector.findMethodRecursive(panel.javaClass, "setEntranceScene", Int::class.javaPrimitiveType!!)?.let {
                KavaReflector.invokeOrThrow(it, panel, 1)
            }
            // "custom" is the native SmileyPanelManager group for 添加的单个表情.
            KavaReflector.invokeOrThrow(abi.setCustomTab, panel, "custom")
            // On current native panels this changed flag also schedules their data
            // refresh; setTalkerName above may have enabled it for this recipient.
            setBoolean(panel, "setShowGame", false)
            view.visibility = View.VISIBLE
            view.addOnAttachStateChangeListener(detach)
            return binding
        } catch (error: Throwable) {
            binding.close()
            throw error
        }
    }

    private fun newPanel(type: Class<*>, context: Context, dark: Boolean): Any {
        KavaReflector.findConstructor(type, Context::class.java, Boolean::class.javaPrimitiveType!!)?.let {
            return KavaReflector.newInstance(it, context, dark) ?: error("创建微信表情面板失败")
        }
        KavaReflector.findConstructor(type, Context::class.java, AttributeSet::class.java, Boolean::class.javaPrimitiveType!!)?.let {
            return KavaReflector.newInstance(it, context, null, dark) ?: error("创建微信表情面板失败")
        }
        error("当前微信表情面板构造签名未匹配")
    }

    private fun setBoolean(panel: Any, name: String, value: Boolean) {
        KavaReflector.findMethodRecursive(panel.javaClass, name, Boolean::class.javaPrimitiveType!!)?.let {
            KavaReflector.invokeOrThrow(it, panel, value)
        }
    }

    internal fun resolve(loader: ClassLoader): Contract {
        val panel = KavaReflector.loadClass("com.tencent.mm.view.SmileyPanelImpl", loader)
            ?: error("当前微信没有原生表情面板")
        require(View::class.java.isAssignableFrom(panel))
        val setter = KavaReflector.declaredMethods(panel).singleOrNull {
            it.name == "setCallback" && it.parameterTypes.size == 1 && it.parameterTypes[0].isInterface
        } ?: error("微信表情选择回调签名未匹配")
        val base = setter.parameterTypes.single()
        // The setter's parameter can be a parent interface while its body casts to the
        // manager's more specific callback. Resolve that actual interface by its ABI,
        // not by an obfuscated class name or by proxying only the parent interface.
        val types = mutableListOf<Class<*>>(base)
        var current: Class<*>? = panel
        while (current != null && current != View::class.java) {
            for (field in KavaReflector.declaredFields(current)) {
                types.add(field.type)
                val typeName = field.type.name
                if (!field.type.isPrimitive && !field.type.isArray && !field.type.isInterface &&
                    !typeName.startsWith("android.") && !typeName.startsWith("androidx.") &&
                    !typeName.startsWith("java.") && !typeName.startsWith("kotlin.")) {
                    // Newer releases can rename the manager package. Inspect its field
                    // signatures one level deep instead of guessing that package/name.
                    types.addAll(KavaReflector.declaredFields(field.type).map { it.type })
                }
            }
            current = current.superclass
        }
        val callbacks = types.distinct().filter { type ->
            type.isInterface && base.isAssignableFrom(type) && type.methods.any(::isEmojiSelection)
        }
        val callback = callbacks.singleOrNull { type -> callbacks.none { other -> other != type && type.isAssignableFrom(other) } }
            ?: error("微信原生表情专用回调接口未匹配")
        val select = callback.methods.singleOrNull(::isEmojiSelection)
            ?: error("微信原生表情选择方法不唯一")
        val custom = KavaReflector.findMethodRecursive(panel, "setDefaultEmojiByDetail", String::class.java)
            ?: error("微信表情分组入口未匹配")
        val destroy = KavaReflector.findMethodRecursive(panel, "onActivityDestroy")
            ?: KavaReflector.findMethodRecursive(panel, "destroy")
            ?: error("微信表情面板释放入口未匹配")
        return Contract(panel, setter, callback, select, custom, destroy)
    }

    private fun isEmojiSelection(method: Method): Boolean = method.returnType == Void.TYPE &&
        method.parameterTypes.size == 1 && method.parameterTypes[0].name in setOf(
            "com.tencent.mm.api.IEmojiInfo", "com.tencent.mm.storage.emotion.EmojiInfo")

    private fun report(stage: String, error: Throwable) {
        runCatching { HLog.e("[Hchat:微信表情] $stage", error) }
    }

    private fun defaultValue(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Byte.TYPE -> 0.toByte()
        java.lang.Character.TYPE -> '\u0000'
        else -> null
    }
}
