/* Adapted from Ujhhgtg/WeKit, FloatingChatFooter.kt and FloatingChatPagination.kt
 * @ e09e52aabbfbf8370c1b149371821c76258c6c5d. GPL-3.0;
 * see docs/third_party/monet-engine-module-generator-GPL-3.0.txt. */
package t.mma.hooks.items.floatingfooter

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.OwnedHooks
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import java.util.WeakHashMap

internal fun footerError(error: Throwable) = HLog.e("[Hchat:悬浮输入框] 处理失败", error)

/** No DexKit work and no UI hooks while off. Each re-enable has an independent installation owner. */
internal class FooterRuntime(private val context: FeatureContext) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val prefs = FloatingFooterSettings.preferences(context.hostContext())
    @Volatile private var closed = false
    private var session: Session? = null
    private val apply = Runnable {
        if (closed) return@Runnable
        val config = FooterConfig.read(prefs.all)
        val active = session
        if (!config.enabled) {
            session = null
            active?.close()
        } else if (active == null) {
            session = Session(config).also { it.start() }
        } else {
            active.update(config)
        }
    }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        main.removeCallbacks(apply)
        main.post(apply)
    }

    fun start() {
        prefs.registerOnSharedPreferenceChangeListener(listener)
        main.post(apply)
    }

    override fun close() {
        closed = true
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        main.removeCallbacks(apply)
        val dispose = Runnable { session?.close(); session = null }
        if (Looper.myLooper() === Looper.getMainLooper()) dispose.run() else main.post(dispose)
    }

    private inner class Session(private var config: FooterConfig) : AutoCloseable {
        private val installation = DexInstallScheduler.installation(FloatingFooterFeature.ID, "悬浮输入框")
        private val mounts = IdentityHashMap<View, FooterMount>()
        private val natural = WeakHashMap<View, Int>()
        private var resizing = false
        @Volatile private var stopped = false
        @Volatile private var ready: OwnedHooks? = null
        private lateinit var methods: FooterMethods
        private lateinit var pagination: Pagination

        fun start() = installation.schedule {
            if (stopped || closed || ready != null) return@schedule true
            val hooks = OwnedHooks(::footerError)
            try {
                methods = FooterMethods.resolve(context)
                if (stopped || closed) return@schedule true
                install(hooks)
                ready = hooks
                if (stopped || closed) hooks.close() else main.post {
                    if (active()) runCatching { attachVisible() }.onFailure(::footerError)
                }
                true
            } catch (error: Throwable) {
                hooks.close()
                footerError(error)
                false
            }
        }

        private fun active() = ready != null && !closed && !stopped

        fun update(next: FooterConfig) {
            if (config == next) return
            val move = config.above != next.above
            config = next
            if (!active()) return
            mounts.keys.toList().forEach { view ->
                safely {
                    if (move) {
                        detach(view)
                        if (view.isAttachedToWindow) attach(view)
                    } else mounts[view]?.update(config)
                }
            }
        }

        private fun attachVisible() {
            fun visit(view: View) {
                if (view !is ViewGroup || !view.isAttachedToWindow) return
                if (methods.footer.isInstance(view)) { attach(view); return }
                if (view is AbsListView || methods.recyclerClass?.isInstance(view) == true) return
                for (i in 0 until view.childCount) visit(view.getChildAt(i))
            }
            WeChatApis.currentActivity()?.currentActivity()?.window?.decorView?.let(::visit)
        }

        private fun attach(view: View) {
            if (!active() || view !is ViewGroup || mounts.containsKey(view)) return
            val mount = FooterMount.create(
                view, methods, config, natural, ::detach, pagination::bind,
            ) { panel, target ->
                resizing = true
                try { KavaReflector.invokeOrThrow(methods.setPort, panel, target) } finally { resizing = false }
            } ?: return
            mounts[view] = mount
            try { mount.install() } catch (error: Throwable) {
                detach(view)
                footerError(error)
            }
        }

        private fun detach(view: View) { mounts.remove(view)?.close() }

        private fun hook(
            hooks: OwnedHooks, method: Method, before: ((MethodHookParam) -> Unit)? = null,
            after: ((MethodHookParam) -> Unit)? = null,
        ) {
            val handle = hooks.hook(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (before == null || !active() || Looper.myLooper() !== Looper.getMainLooper()) return
                    try { before(param) } catch (error: Throwable) { footerError(error) }
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (after == null || !active() || Looper.myLooper() !== Looper.getMainLooper()) return
                    try { after(param) } catch (error: Throwable) { footerError(error) }
                }
            })
            checkNotNull(handle) { "安装 ${method.name} 失败" }
        }

        private fun install(hooks: OwnedHooks) {
            pagination = Pagination(hooks)
            pagination.install()
            hook(hooks, methods.attach) { p -> if (!p.hasThrowable()) attach(p.thisObject as View) }
            hook(hooks, methods.setPort, before = { p ->
                val height = p.args[0] as Int
                if (!resizing && height > 0) {
                    val app = p.thisObject as View
                    natural[app] = height
                    mounts[app.ancestor(FOOTER)]?.onNaturalHeight()
                }
            })
            hook(hooks, methods.refresh) { p -> mounts[p.thisObject as View]?.refreshBottom() }
            hook(hooks, methods.switch, before = { p ->
                mounts[p.thisObject as View]?.switching(p.args[0] as Int)
            }, after = { p -> mounts[p.thisObject as View]?.switched() })
            hook(hooks, methods.scroll, before = { p ->
                val scroll = p.thisObject as ViewGroup
                val mount = mounts.values.firstOrNull { it.scroll === scroll && it.above } ?: return@hook
                p.args[0] = mount.scrollY(p.args[0] as Int)
            })
            hook(hooks, methods.config, before = { p ->
                val mount = mounts[p.thisObject as View] ?: return@hook
                if (mount.above && mount.imeHeight() > 0 && FooterPolicy.isMenu(p.args[0] as Int)) {
                    // WeChat normally waits for hideVKB before running switchPanel. Keep the keyboard here.
                    KavaReflector.invokeOrThrow(methods.switch, p.thisObject, *p.args)
                    p.result = null
                }
            })
            hook(hooks, methods.keyboard, before = { p ->
                val mount = mounts[p.thisObject as View] ?: return@hook
                if (mount.menuVisible && mount.imeHeight() == 0) {
                    KavaReflector.invokeOrThrow(methods.config, p.thisObject, FooterPolicy.CLOSED, true, -1)
                    p.result = null
                }
            })
            hook(hooks, methods.getY) { p ->
                val mount = mounts[p.thisObject as View] ?: return@hook
                if (mount.menuVisible && !p.hasThrowable()) p.result = ((p.result as Int) - mount.menuHeight()).coerceAtLeast(0)
            }
            hook(hooks, methods.extent, before = { p ->
                val view = KavaReflector.readField(methods.dragView, p.thisObject) as? View ?: return@hook
                // The native drag expands off the bottom of the screen. Only disable it for a moved panel.
                if (mounts[view.ancestor(FOOTER)]?.above == true) p.args[0] = 0
            })
            hook(hooks, methods.fullscreen, before = { p ->
                val footer = KavaReflector.readField(methods.editorOwner, p.thisObject) as? View ?: return@hook
                mounts[footer]?.temporaryEditorAnchor()?.let { p.setObjectExtra(EDITOR, it) }
            }, after = { p ->
                // Per-call storage also handles re-entry and host exceptions.
                (p.getObjectExtra(EDITOR) as? Runnable)?.run()
            })
        }

        private inner class Pagination(private val hooks: OwnedHooks) {
            private val stack = ArrayDeque<View>()
            private val installed = mutableSetOf<Method>()
            private val listClass = methods.listClass
            private val setter = KavaReflector.declaredMethods(listClass).singleOrNull {
                it.name == "setLoadExecutor" && it.parameterCount == 1 && it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers)
            }
            private val executor = setter?.let { listClass?.singleField(it.parameterTypes[0]) }
            private val listGetter = KavaReflector.findDeclaredMethod(listClass, "getListView")

            fun install() {
                val bottom = KavaReflector.findMethodRecursive(listClass, "getBottomHeight") ?: return
                if (setter == null || listGetter == null || bottom.returnType != Integer.TYPE ||
                    !bottom.declaringClass.name.startsWith("com.tencent.mm.")) return
                hook(hooks, setter) { p -> p.args[0]?.let(::bindPresenter) }
                hook(hooks, bottom) { p ->
                    if (stack.lastOrNull() !== p.thisObject || p.hasThrowable()) return@hook
                    val recycler = KavaReflector.invoke(listGetter, p.thisObject) as? View ?: return@hook
                    val mount = mounts.values.firstOrNull { it.recycler === recycler } ?: return@hook
                    p.result = (p.result as Int) + mount.extraBottom()
                }
            }

            // The current chat may have set its presenter before hot enable.
            fun bind(list: View) { KavaReflector.readField(executor, list)?.let(::bindPresenter) }

            private fun bindPresenter(presenter: Any) {
                var type: Class<*>? = presenter.javaClass
                while (type != null && type != Any::class.java) {
                    val update = KavaReflector.declaredMethods(type).singleOrNull {
                        it.parameterCount == 2 && it.parameterTypes[0] == listClass && !it.parameterTypes[1].isPrimitive &&
                            it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers)
                    }
                    if (update != null && update !in installed) {
                        hook(hooks, update, before = { p ->
                            val list = p.args[0] as? View ?: return@hook
                            stack.addLast(list)
                            p.setObjectExtra(UPDATE, list)
                        }, after = { p ->
                            val list = p.getObjectExtra(UPDATE) as? View ?: return@hook
                            if (stack.lastOrNull() === list) stack.removeLast()
                        })
                        installed.add(update)
                    }
                    type = type.superclass
                }
            }
        }

        override fun close() {
            stopped = true
            installation.close()
            ready?.close()
            mounts.keys.toList().forEach(::detach)
            natural.clear()
        }
    }

    private companion object {
        const val EDITOR = "Hchat:floating_footer_editor"
        const val UPDATE = "Hchat:floating_footer_update"
    }
}

internal fun View.ancestor(name: String): View? {
    var view: View? = this
    while (view != null) {
        if (view.javaClass.name == name) return view
        view = view.parent as? View
    }
    return null
}
