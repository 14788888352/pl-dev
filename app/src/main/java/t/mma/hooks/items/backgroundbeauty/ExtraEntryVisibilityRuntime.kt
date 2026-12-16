package t.mma.hooks.items.backgroundbeauty

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Member
import java.util.Collections
import java.util.WeakHashMap

/** Exact 8.0.78/3180 and 8.0.80/3220 profiles; no global View hook or polling. */
internal class ExtraEntryVisibilityRuntime(private val context: FeatureContext) {
    private val prefs = HchatStorage.preferences(context.hostContext(), BackgroundBeautySettings.PREFS_NAME)
    private val main = Handler(Looper.getMainLooper())
    private val voice = Ownership()
    private val computer = Ownership()
    private val bannerHelpers = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private var listening = false
    @Volatile private var destroyed = false
    private var voiceRequested = false
    private var computerRequested = false
    private val failures = HashSet<String>()
    private var activeProfile: ExtraEntryVisibility.Profile? = null
    private var voiceProfile: ExtraEntryVisibility.Profile? = null
    private var computerProfile: ExtraEntryVisibility.Profile? = null
    private val refresh = Runnable { if (!destroyed) update() }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!destroyed && (key == null || key in ExtraEntryVisibility.keys)) {
            main.removeCallbacks(refresh)
            main.post(refresh)
        }
    }

    fun install() {
        if (destroyed || listening) return
        // Register cleanup ownership before registration: a partially registered listener
        // must still be removed when a storage implementation throws.
        listening = true
        try {
            prefs.registerOnSharedPreferenceChangeListener(listener)
            onMain { if (!destroyed) update() }
        } catch (error: Throwable) {
            report("preferences/install", error)
            destroy()
        }
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        main.removeCallbacksAndMessages(null)
        if (listening) {
            listening = false
            runCatching { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
                .onFailure { report("preferences/release", it) }
        }
        onMain {
            voiceRequested = false
            computerRequested = false
            voice.close()
            closeComputer()
        }
    }
    private fun update() {
        voiceRequested = prefs.getBoolean(ExtraEntryVisibility.VOICE, false)
        computerRequested = prefs.getBoolean(ExtraEntryVisibility.COMPUTER, false)
        val version = WeChatApis.version()
        val profile = version?.let { ExtraEntryVisibility.profile(it.versionName(), it.versionCode()) }
        activeProfile = profile
        if (profile == null) {
            voice.close()
            voiceProfile = null
            closeComputer()
            return
        }
        if (voiceProfile != null && voiceProfile != profile) {
            voice.close()
            voiceProfile = null
        }
        if (computerProfile != null && computerProfile != profile) closeComputer()
        if (voiceRequested) {
            if (!voice.installed) installVoice(profile)
            voice.owners.toList().forEach { safe("SpeechInputLayout/refresh") { applyVoice(it, profile) } }
        } else {
            voice.close()
            voiceProfile = null
        }
        if (computerRequested) {
            if (!computer.installed) installComputer(profile)
            computer.owners.toList().forEach { safe("OtherOnlineBanner/refresh") { applyComputer(it, profile) } }
        } else closeComputer()
    }

    private fun installVoice(profile: ExtraEntryVisibility.Profile) {
        val attempt = ArrayList<XC_MethodHook.Unhook>()
        try {
            val footerClass = requireNotNull(KavaReflector.loadClass(FOOTER, context.hostClassLoader()))
            val speechClass = requireNotNull(KavaReflector.loadClass(SPEECH_INPUT, context.hostClassLoader()))
            val initialize = requireNotNull(KavaReflector.findMethod(footerClass, profile.voiceInitialize,
                android.content.Context::class.java, android.util.AttributeSet::class.java))
            val attached = requireNotNull(KavaReflector.findMethod(footerClass, "onAttachedToWindow"))
            val status = requireNotNull(KavaReflector.findMethod(speechClass, profile.voiceStatus, Int::class.javaPrimitiveType!!))
            val window = requireNotNull(KavaReflector.findMethod(speechClass, "onWindowVisibilityChanged",
                Int::class.javaPrimitiveType!!))
            for (method in listOf(initialize, attached, status, window)) {
                require(method.returnType == Void.TYPE && !java.lang.reflect.Modifier.isStatic(method.modifiers) &&
                    !java.lang.reflect.Modifier.isAbstract(method.modifiers)) { "语音控件入口签名变化: ${method.toGenericString()}" }
            }
            require(initialize.declaringClass == footerClass && attached.declaringClass == footerClass &&
                status.declaringClass == speechClass && window.declaringClass == speechClass) {
                "语音控件入口声明类变化: ${profile.versionName}/${profile.versionCode}"
            }
            val callback = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (destroyed || !voiceRequested) return
                    safe("SpeechInputLayout/before") {
                        rightVoiceView(param.thisObject, profile)?.let(voice::restore)
                    }
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (destroyed || !voiceRequested || param.hasThrowable()) return
                    safe("SpeechInputLayout/after") { applyVoice(param.thisObject, profile) }
                }
            }
            listOf(initialize, attached, status, window).forEach { attempt.add(hook(it, callback)) }
            voice.hooks.addAll(attempt)
            voice.installed = true
            voiceProfile = profile
            // One bounded lookup on enable; never inspect the scrolling message list repeatedly.
            WeChatApis.currentActivity()?.currentActivity()?.window?.decorView?.let { root ->
                findFooter(root)?.let { applyVoice(it, profile) }
            }
        } catch (error: Throwable) {
            if (!voice.installed) attempt.forEach { unhook(it) }
            voice.close()
            voiceProfile = null
            report("ChatFooter.${profile.voiceInitialize}/attach/SpeechInputLayout.${profile.voiceStatus}/window/install", error)
        }
    }

    /** Only the right-hand speech-input node owned by ChatFooter, never shared search inputs. */
    private fun rightVoiceView(owner: Any, profile: ExtraEntryVisibility.Profile): View? {
        val view = owner as? View ?: return null
        if (view.javaClass.name == FOOTER) {
            return view.findViewById<View>(profile.rightVoiceId)
                ?.takeIf { it.javaClass.name == SPEECH_INPUT }
        }
        if (view.javaClass.name != SPEECH_INPUT || view.id != profile.rightVoiceId) return null
        var parent = view.parent
        while (parent is View) {
            if (parent.javaClass.name == FOOTER) return view
            parent = parent.parent
        }
        return null
    }

    private fun applyVoice(owner: Any, profile: ExtraEntryVisibility.Profile) {
        val button = rightVoiceView(owner, profile) ?: return
        voice.owners.add(owner)
        if (voiceRequested && !destroyed) voice.hide(button) else voice.restore(button)
    }

    private fun installComputer(profile: ExtraEntryVisibility.Profile) {
        val attempt = ArrayList<XC_MethodHook.Unhook>()
        try {
            val clazz = requireNotNull(KavaReflector.loadClass(BANNER, context.hostClassLoader()))
            val refreshMethod = requireNotNull(KavaReflector.findMethod(clazz, "i"))
            val visibility = requireNotNull(KavaReflector.findMethod(clazz, "k", Int::class.javaPrimitiveType!!))
            val baseClass = requireNotNull(clazz.superclass)
            require(baseClass.name == profile.bannerBaseClass) {
                "OtherOnlineBanner 父类变化: ${profile.versionName}/${profile.versionCode} ${baseClass.name}"
            }
            val bind = requireNotNull(KavaReflector.findDeclaredMethod(clazz, "h", View::class.java))
            val rowField = requireNotNull(KavaReflector.findDeclaredField(clazz, "n"))
            val iconField = requireNotNull(KavaReflector.findDeclaredField(clazz, "p"))
            val contentField = requireNotNull(KavaReflector.findDeclaredField(baseClass, "f"))
            val wrapperField = requireNotNull(KavaReflector.findDeclaredField(baseClass, "h"))
            require(refreshMethod.declaringClass == clazz && refreshMethod.returnType == java.lang.Boolean.TYPE &&
                !java.lang.reflect.Modifier.isStatic(refreshMethod.modifiers) && !java.lang.reflect.Modifier.isAbstract(refreshMethod.modifiers)) {
                "OtherOnlineBanner.i() 签名变化: ${refreshMethod.toGenericString()}"
            }
            require(visibility.declaringClass == clazz && visibility.returnType == Void.TYPE &&
                !java.lang.reflect.Modifier.isStatic(visibility.modifiers) && !java.lang.reflect.Modifier.isAbstract(visibility.modifiers)) {
                "OtherOnlineBanner.k(int) 签名变化: ${visibility.toGenericString()}"
            }
            require(bind.declaringClass == clazz && bind.returnType == Void.TYPE &&
                !java.lang.reflect.Modifier.isStatic(bind.modifiers) && !java.lang.reflect.Modifier.isAbstract(bind.modifiers)) {
                "OtherOnlineBanner.h(View) 签名变化: ${bind.toGenericString()}"
            }
            require(listOf(rowField, iconField).all { it.declaringClass == clazz } &&
                listOf(contentField, wrapperField).all { it.declaringClass == baseClass } &&
                rowField.type == View::class.java &&
                iconField.type.name == "com.tencent.mm.ui.widget.imageview.WeImageView" &&
                contentField.type == View::class.java && wrapperField.type == LinearLayout::class.java) {
                "OtherOnlineBanner view 字段类型变化: ${profile.versionName}/${profile.versionCode}"
            }
            val callback = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (destroyed || !computerRequested) return
                    safe("OtherOnlineBanner/before") { restoreComputer(param.thisObject) }
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (destroyed || !computerRequested || param.hasThrowable()) return
                    safe("OtherOnlineBanner/after") {
                        computer.owners.add(param.thisObject)
                        if (applyComputer(param.thisObject, profile) && param.method == refreshMethod) param.result = false
                    }
                }
            }
            listOf(refreshMethod, visibility).forEach { attempt.add(hook(it, callback)) }
            // MainUI.x/w is its BannerHelper; resume refreshes existing rows after settings.
            val mainClass = requireNotNull(KavaReflector.loadClass(
                "com.tencent.mm.ui.conversation.MainUI", context.hostClassLoader()))
            val resume = requireNotNull(KavaReflector.findMethod(mainClass, "onResume"))
            val helperField = requireNotNull(KavaReflector.findFieldRecursive(mainClass, profile.bannerHelperField))
            val helperRefresh = requireNotNull(KavaReflector.findMethod(helperField.type, "h"))
            require(!java.lang.reflect.Modifier.isStatic(helperField.modifiers) &&
                helperField.type.name == "com.tencent.mm.ui.conversation.r" && helperRefresh.declaringClass == helperField.type &&
                !java.lang.reflect.Modifier.isStatic(helperRefresh.modifiers) && !java.lang.reflect.Modifier.isAbstract(helperRefresh.modifiers) &&
                helperRefresh.parameterCount == 0 && helperRefresh.returnType == Void.TYPE) {
                "MainUI.${profile.bannerHelperField}.h() 签名变化: ${helperField.type.name}"
            }
            require(resume.declaringClass == mainClass && resume.returnType == Void.TYPE && resume.parameterCount == 0 &&
                !java.lang.reflect.Modifier.isStatic(resume.modifiers) &&
                !java.lang.reflect.Modifier.isAbstract(resume.modifiers)) { "MainUI.onResume() 签名变化: ${resume.toGenericString()}" }
            attempt.add(hook(resume, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (destroyed || !computerRequested || param.hasThrowable() || !mainClass.isInstance(param.thisObject)) return
                    safe("MainUI.${profile.bannerHelperField}.h/resume") {
                        val helper = KavaReflector.readField(helperField, param.thisObject) ?: return@safe
                        bannerHelpers.add(helper)
                        refreshBannerHelper(helper)
                    }
                }
            }))
            computer.hooks.addAll(attempt)
            computer.installed = true
            computerProfile = profile
        } catch (error: Throwable) {
            attempt.forEach { unhook(it) }
            computer.close()
            computerProfile = null
            report("OtherOnlineBanner.i/k/${profile.bannerHelperField}/install", error)
        }
    }

    private fun refreshBannerHelper(helper: Any) {
        val rebuild = KavaReflector.findMethod(helper.javaClass, "h") ?: return
        require(rebuild.returnType == Void.TYPE && !java.lang.reflect.Modifier.isStatic(rebuild.modifiers) &&
            !java.lang.reflect.Modifier.isAbstract(rebuild.modifiers) && rebuild.parameterCount == 0) {
            "BannerHelper.h() 签名变化: ${rebuild.toGenericString()}"
        }
        KavaReflector.invokeOrThrow(rebuild, helper)
    }
    private fun closeComputer() {
        val helpers = bannerHelpers.toList()
        bannerHelpers.clear()
        computer.close()
        computerProfile = null
        // i() participates in BannerHelper's shared header/group visibility. Restoring
        // only n/f/h cannot repair that state; rebuild after removing our hooks.
        helpers.forEach { helper -> safe("BannerHelper.h/restore") { refreshBannerHelper(helper) } }
    }
    private fun applyComputer(owner: Any, profile: ExtraEntryVisibility.Profile): Boolean {
        val icon = KavaReflector.readField(owner, "p") as? View
        if (destroyed || !computerRequested || !profile.isComputerIcon(icon?.tag)) {
            restoreComputer(owner)
            return false
        }
        // n is the visible status row. f/h are its dedicated wrap-content containers.
        listOf("n", "f", "h").forEach { name ->
            (KavaReflector.readField(owner, name) as? View)?.let(computer::hide)
        }
        return true
    }

    private fun restoreComputer(owner: Any) {
        listOf("n", "f", "h").forEach { name ->
            (KavaReflector.readField(owner, name) as? View)?.let(computer::restore)
        }
    }

    private fun findFooter(root: View): View? {
        val pending = java.util.ArrayDeque<View>()
        pending.add(root)
        var remaining = 4096
        while (pending.isNotEmpty() && remaining-- > 0) {
            val view = pending.removeLast()
            if (view.javaClass.name == FOOTER) return view
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    if (pending.size >= remaining) break
                    pending.add(view.getChildAt(i))
                }
            }
        }
        return null
    }

    private fun hook(member: Member, callback: XC_MethodHook) = HookRegistry.get().hook(member, callback)
    private fun unhook(handle: XC_MethodHook.Unhook) {
        runCatching { HookRegistry.get().unhook(handle) }.onFailure { report("unhook", it) }
    }
    private inline fun safe(stage: String, action: () -> Unit) {
        try { action() } catch (error: Throwable) { report(stage, error) }
    }
    private fun report(stage: String, error: Throwable) {
        if (failures.add(stage)) {
            val host = activeProfile?.let { "微信${it.versionName}/${it.versionCode}" } ?: "微信未知版本"
            HLog.e("隐藏条目 $host $stage", error)
        }
    }
    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post { action() }
    }

    private inner class Ownership {
        var installed = false
        val hooks = ArrayList<XC_MethodHook.Unhook>()
        val owners = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
        // Weak keys, scalar values: never retain an Activity through its views.
        val originals = WeakHashMap<View, Int>()
        fun hide(view: View) {
            if (!originals.containsKey(view)) originals[view] = view.visibility
            if (view.visibility != View.GONE) view.visibility = View.GONE
        }
        fun restore(view: View) {
            val original = originals.remove(view) ?: return
            // Do not undo an independent native/other-feature write.
            if (view.visibility == View.GONE) view.visibility = original
        }
        fun close() {
            hooks.toList().forEach(::unhook)
            hooks.clear()
            originals.keys.toList().forEach { view -> safe("restore") { restore(view) } }
            originals.clear()
            owners.clear()
            installed = false
        }
    }

    companion object {
        private const val SPEECH_INPUT = "com.tencent.mm.pluginsdk.ui.SpeechInputLayout"
        private const val FOOTER = "com.tencent.mm.pluginsdk.ui.chat.ChatFooter"
        private const val BANNER = "com.tencent.mm.ui.conversation.banner.l0"
    }
}
