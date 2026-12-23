package t.mma.hooks.items.automerge

import android.app.Activity
import android.content.SharedPreferences
import android.os.Looper
import android.view.View
import android.widget.CheckBox
import de.robv.android.xposed.XC_MethodHook
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.FeatureResourceScope
import t.mma.hooks.core.HookRegistry
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Field
import java.lang.reflect.Method

/** Version-scoped bindings: never reuse obfuscated fields on an unverified host. */
internal class AutoMergeRuntime(
    private val context: FeatureContext,
    private val prefs: SharedPreferences,
    private val scope: FeatureResourceScope
) {
    private var reportedFailure = false

    fun install() {
        val host = context.hostContext()
        val packageInfo = host.packageManager.getPackageInfo(host.packageName, 0)
        val version = packageInfo.versionName
        val versionCode = packageInfo.versionCode.toLong()
        val profile = PROFILE_BY_VERSION["$version/$versionCode"]
            ?: error("自动勾选合并尚未适配微信 $version/$versionCode（已核实8.0.78/3180、8.0.80/3220）")
        if (profile === PROFILE_8080) {
            // All three entries are independently reachable. A changed/absent legacy
            // binding must not prevent the verified modern reducer from installing.
            var installed = 0
            for (preview in listOf(false, true)) {
                try {
                    installLegacy(resolve(preview, profile), "$version/$versionCode")
                    installed++
                } catch (error: Throwable) {
                    val entry = if (preview) "ImagePreviewUI" else "AlbumPreviewUI"
                    HLog.e("[Hchat:AutoMerge] 微信8.0.80/3220 $entry 合并 Hook 安装失败", error)
                }
            }
            try {
                AutoMergePicker80Runtime(context, prefs, scope).install()
                installed++
            } catch (error: Throwable) {
                HLog.e("[Hchat:AutoMerge] 微信8.0.80/3220 新相册 reducer Hook 安装失败", error)
            }
            check(installed > 0) { "微信8.0.80/3220 自动合并三个入口均未安装" }
        } else {
            // Retain the pre-existing 8.0.78 all-or-nothing binding contract.
            val bindings = listOf(resolve(false, profile), resolve(true, profile))
            bindings.forEach { installLegacy(it, "$version/$versionCode") }
        }
    }

    private fun installLegacy(binding: Binding, version: String) {
        val handle = HookRegistry.get().hook(binding.refresh, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (scope.isClosed() || param.hasThrowable()) return
                try {
                    val task = param.thisObject ?: return
                    val activity = KavaReflector.readField(binding.activity, task) as? Activity
                        ?: return
                    applySelection(binding, activity, task)
                } catch (error: Throwable) {
                    if (!reportedFailure) {
                        reportedFailure = true
                        HLog.e("[Hchat:AutoMerge] 微信 $version 刷新失败: ${binding.refresh.toGenericString()}", error)
                    }
                }
            }
        })
        scope.register { HookRegistry.get().unhook(handle) }
    }

    private fun applySelection(binding: Binding, activity: Activity, task: Any) {
        if (scope.isClosed() || !prefs.getBoolean(AutoMergeSettings.KEY_ENABLE, false)) return
        if (Looper.myLooper() != Looper.getMainLooper() || activity.isFinishing || activity.isDestroyed) return
        val intent = activity.intent ?: return
        // 8080 Album's onCreate defaults to source=3, or restores R1 from Bundle.
        // Reading Intent(-1) loses both cases; use the host's initialized business state.
        val source = if (binding.source != null) {
            KavaReflector.readField(binding.source, activity) as? Int
                ?: error("无法读取 ${binding.source.toGenericString()}")
        } else intent.getIntExtra("query_source_type", -1)
        if (source != 3 ||
            intent.getStringExtra("GalleryUI_ToUser").isNullOrBlank()) return
        if (binding.revision != null) {
            val revision = KavaReflector.readField(binding.revision, activity) as? Int
                ?: error("无法读取 ${binding.revision.toGenericString()}")
            val taskRevision = KavaReflector.readField(binding.taskRevision, task) as? Int
                ?: error("无法读取 ${binding.taskRevision?.toGenericString()}")
            if (revision != taskRevision) return
        }
        if (binding.availableCount != null) {
            val availableCount = KavaReflector.readField(binding.availableCount, task) as? Int
                ?: error("无法读取 ${binding.availableCount.toGenericString()}")
            if (availableCount < MIN_MEDIA) return
        }
        val container = KavaReflector.readField(binding.container, activity) as? View ?: return
        val checkbox = KavaReflector.readField(binding.checkbox, activity) as? CheckBox ?: return
        val selected = KavaReflector.readField(binding.state, activity) as? Boolean ?: return
        if (container.visibility != View.VISIBLE || !container.isEnabled ||
            !checkbox.isEnabled || selected || checkbox.isChecked) return
        val items = if (binding.preview) {
            KavaReflector.readField(binding.media, activity) as? List<*> ?: return
        } else {
            val adapter = KavaReflector.readField(binding.adapter, activity) ?: return
            KavaReflector.readField(binding.media, adapter) as? List<*> ?: return
        }
        val selectedPaths = if (binding.preview) {
            val paths = KavaReflector.readField(binding.selectedPaths, activity) as? List<*> ?: return
            paths.filterIsInstance<String>().toHashSet()
        } else null
        val mediaCount = items.count { item ->
            val type = item?.let { KavaReflector.invokeOrThrow(binding.mediaType, it) }
            (type == 1 || type == 2) &&
                (selectedPaths == null || KavaReflector.readField(binding.mediaPath, item) in selectedPaths)
        }
        if (mediaCount < MIN_MEDIA) return
        // The host listener flips the sending boolean and updates the checkbox together.
        // Do not setChecked alone, reveal a hidden option, or invoke the send button.
        if (!scope.isClosed() && prefs.getBoolean(AutoMergeSettings.KEY_ENABLE, false)) {
            check(container.performClick()) { "合并选项缺少原生点击监听" }
            check(KavaReflector.readField(binding.state, activity) == true && checkbox.isChecked) {
                "合并选项显示与发送状态未同步"
            }
        }
    }

    private fun resolve(preview: Boolean, profile: AbiProfile): Binding {
        val page = requiredClass("com.tencent.mm.plugin.gallery.ui." +
            if (preview) "ImagePreviewUI" else "AlbumPreviewUI")
        val task = requiredClass(if (preview) profile.previewTask else profile.albumTask)
        val media = requiredClass("com.tencent.mm.plugin.gallery.model.GalleryItem\$MediaItem")
        val adapter = if (preview) null else requiredField(page, "m")
        val listOwner = adapter?.type ?: page
        return Binding(
            preview,
            KavaReflector.findDeclaredMethod(task, "run") ?: error("缺少 ${task.name}.run()"),
            requiredField(task, "d").also { check(it.type == page) },
            requiredField(page, if (preview) profile.previewContainer else profile.albumContainer)
                .also { check(View::class.java.isAssignableFrom(it.type)) },
            requiredField(page, if (preview) profile.previewCheckbox else profile.albumCheckbox)
                .also { check(CheckBox::class.java.isAssignableFrom(it.type)) },
            requiredField(page, if (preview) profile.previewState else profile.albumState)
                .also { check(it.type == Boolean::class.javaPrimitiveType) },
            adapter,
            requiredField(listOwner, if (preview) "n" else "g").also { check(List::class.java.isAssignableFrom(it.type)) },
            if (preview) requiredField(page, "m").also { check(List::class.java.isAssignableFrom(it.type)) } else null,
            KavaReflector.findMethodRecursive(media, "getType") ?: error("缺少媒体类型方法"),
            requiredField(media, "e"),
            source = if (profile === PROFILE_8080 && !preview) requiredIntField(page, "R1") else null,
            revision = if (profile === PROFILE_8080) requiredIntField(page, if (preview) "x2" else "v2") else null,
            taskRevision = if (profile === PROFILE_8080) requiredIntField(task, "e") else null,
            availableCount = if (profile === PROFILE_8080) requiredIntField(task, "f") else null
        )
    }

    private fun requiredClass(name: String): Class<*> =
        KavaReflector.loadClass(name, context.hostClassLoader()) ?: error("缺少微信类 $name")

    private fun requiredField(type: Class<*>, name: String): Field =
        KavaReflector.findDeclaredField(type, name) ?: error("缺少微信字段 ${type.name}.$name")

    private fun requiredIntField(type: Class<*>, name: String): Field =
        requiredField(type, name).also { check(it.type == Int::class.javaPrimitiveType) }

    private data class Binding(
        val preview: Boolean,
        val refresh: Method,
        val activity: Field,
        val container: Field,
        val checkbox: Field,
        val state: Field,
        val adapter: Field?,
        val media: Field,
        val selectedPaths: Field?,
        val mediaType: Method,
        val mediaPath: Field,
        val source: Field?,
        val revision: Field?,
        val taskRevision: Field?,
        val availableCount: Field?
    )

    private data class AbiProfile(
        val albumTask: String,
        val albumContainer: String,
        val albumCheckbox: String,
        val albumState: String,
        val previewTask: String,
        val previewContainer: String,
        val previewCheckbox: String,
        val previewState: String
    )

    companion object {
        private const val MIN_MEDIA = 3

        private val PROFILE_8078 = AbiProfile(
            albumTask = "l93.c0\$\$f",
            albumContainer = "j2",
            albumCheckbox = "k2",
            albumState = "i2",
            previewTask = "l93.q3\$\$k",
            previewContainer = "U1",
            previewCheckbox = "V1",
            previewState = "T1"
        )

        private val PROFILE_8080 = AbiProfile(
            albumTask = "db3.e0\$\$e",
            albumContainer = "l2",
            albumCheckbox = "m2",
            albumState = "k2",
            previewTask = "db3.s3\$\$k",
            previewContainer = "V1",
            previewCheckbox = "W1",
            previewState = "U1"
        )

        private val PROFILE_BY_VERSION = mapOf(
            "8.0.78/3180" to PROFILE_8078,
            "8.0.80/3220" to PROFILE_8080
        )
    }
}
