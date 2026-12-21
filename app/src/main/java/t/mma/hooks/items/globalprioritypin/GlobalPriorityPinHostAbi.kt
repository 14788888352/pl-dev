/* Adapted from Ujhhgtg/WeKit SuperConversationPinning.kt, e09e52aabbfbf8370c1b149371821c76258c6c5d (GPL-3.0). */
package t.mma.hooks.items.globalprioritypin

import android.app.Activity
import android.view.MenuItem
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.FieldMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Both the menu listener and the MVVM item must hold the same concrete conversation class. */
internal class GlobalPriorityPinHostAbi private constructor(
    val compare: Method?,
    private val conversation: Field?,
    private val username: Field,
    private val flag: Field?,
    private val menuActivity: Field,
    private val menuName: Field,
    private val menuConversation: Field,
    private val menuCallback: Field
) {
    fun order(current: Any?, other: Any?, priorities: Map<String, Int>): Int? {
        val compare = compare ?: return null
        val conversation = conversation ?: return null
        val flag = flag ?: return null
        if (priorities.isEmpty() || !compare.declaringClass.isInstance(other)) return null
        val left = KavaReflector.readField(conversation, current) ?: return null
        val right = KavaReflector.readField(conversation, other) ?: return null
        return SuperPinOrdering.compare(
            priorities,
            KavaReflector.readField(username, left) as? String,
            KavaReflector.readField(flag, left) as? Long ?: return null,
            KavaReflector.readField(username, right) as? String,
            KavaReflector.readField(flag, right) as? Long ?: return null
        )
    }

    data class MenuTarget(val activity: Activity, val talker: String, val click: Method)

    fun target(listener: Any): MenuTarget? {
        val activity = KavaReflector.readField(menuActivity, listener) as? Activity ?: return null
        if (activity.isFinishing || activity.isDestroyed) return null
        val name = (KavaReflector.readField(menuName, listener) as? String)?.trim() ?: return null
        if (!GlobalPriorityPinSettings.validTalker(name)) return null
        val row = KavaReflector.readField(menuConversation, listener) ?: return null
        if (KavaReflector.readField(username, row) != name) return null
        val callback = KavaReflector.readField(menuCallback, listener) ?: return null
        val click = selection(callback.javaClass)?.takeIf {
            it.concrete() && it.declaringClass.name.startsWith("com.tencent.mm.ui.conversation.")
        } ?: return null
        return MenuTarget(activity, name, click)
    }

    /** Use the concrete storage member solely to resolve its owner, never invoke it. */
    class Refresh(private val storageMember: Method, private val notifyChanged: Method) {
        fun reload() {
            val storage = WeChatApis.database()?.storageObjectForMethod(storageMember) ?: return
            // Event 5 with a real username means deletion to MVVM. Only publish the empty reload.
            KavaReflector.invokeOrThrow(notifyChanged, storage, 5, storage, "")
        }
    }

    companion object {
        private const val CACHE = "Hchat_super_conversation_pinning_method_cache"
        private const val MVVM = "mvvm_compare_v1"
        private const val STORAGE = "conversation_storage_v1"

        fun resolve(context: FeatureContext, create: Method): GlobalPriorityPinHostAbi? {
            if (!create.concrete()) return null
            val fields = KavaReflector.declaredFields(create.declaringClass).filterNot { KavaReflector.isStatic(it) }
            val activity = fields.singleOrNull { it.type == Activity::class.java } ?: return null
            val name = fields.singleOrNull { it.type == String::class.java && !Modifier.isFinal(it.modifiers) }
                ?: return null
            val row = fields.singleOrNull { it.type.name.startsWith("com.tencent.mm.storage.") } ?: return null
            val username = KavaReflector.findFieldRecursive(row.type, "field_username")
                ?.takeIf { !KavaReflector.isStatic(it) && it.type == String::class.java } ?: return null
            val flag = KavaReflector.findFieldRecursive(row.type, "field_flag")
                ?.takeIf { !KavaReflector.isStatic(it) && it.type == java.lang.Long.TYPE }
            val callback = fields.singleOrNull { it.type.isInterface && selection(it.type) != null } ?: return null
            // Ordering is an optional capability. Dex/ART/cache failures here must not
            // discard the independently verified native menu ABI above.
            val ordering: Pair<Method, Field>? = runCatching { locate(context, MVVM, {
                name("compareTo")
                returnType("int")
                paramTypes("java.lang.Object")
                declaredClass(ClassMatcher().apply {
                    superClass(ClassMatcher().apply {
                        usingEqStrings("null cannot be cast to non-null type T of com.tencent.mm.plugin.mvvmlist.BaseMvvmListItem")
                    })
                    addField(FieldMatcher().apply {
                        type(ClassMatcher().apply {
                            className(row.type.name)
                            usingEqStrings("MicroMsg.Conversation", "[%s}]get mmkv editmsg is [%s],get conv editmsg is [%s]")
                        })
                    })
                })
            }) { method ->
                if (method.name != "compareTo" || method.returnType != Integer.TYPE ||
                    !method.parameterTypes.contentEquals(arrayOf(Any::class.java)) ||
                    method.declaringClass.superclass == Any::class.java
                ) return@locate null
                val modelRow = KavaReflector.declaredFields(method.declaringClass).singleOrNull {
                    !KavaReflector.isStatic(it) && it.type == row.type
                } ?: return@locate null
                method to modelRow
            } }.onFailure { HLog.e("[Hchat:SuperPin] 定位首页排序比较器失败，保留优先级菜单入口", it) }
                .getOrNull()
            return GlobalPriorityPinHostAbi(
                ordering?.first, ordering?.second, username, flag, activity, name, row, callback
            )
        }

        fun refresh(context: FeatureContext): Refresh? = locate(context, STORAGE, {
            usingEqStrings("isPlacedTop failed")
            returnType("boolean")
            paramTypes("java.lang.String")
        }) { member ->
            if (member.returnType != java.lang.Boolean.TYPE ||
                !member.parameterTypes.contentEquals(arrayOf(String::class.java)) ||
                !member.declaringClass.name.startsWith("com.tencent.mm.storage.")
            ) return@locate null
            val base = member.declaringClass.superclass ?: return@locate null
            val notify = KavaReflector.declaredMethods(base).singleOrNull {
                it.concrete() && it.returnType == Void.TYPE &&
                    it.parameterTypes.contentEquals(arrayOf(Integer.TYPE, base, Any::class.java))
            } ?: return@locate null
            Refresh(member, notify)
        }

        private fun selection(owner: Class<*>): Method? = KavaReflector.findDeclaredMethod(
            owner, "onMMMenuItemSelected", MenuItem::class.java, Integer.TYPE
        )?.takeIf { it.returnType == Void.TYPE && !KavaReflector.isStatic(it) }

        private fun Method.concrete() = !declaringClass.isInterface && !KavaReflector.isStatic(this) &&
            !KavaReflector.isAbstract(this) && !Modifier.isNative(modifiers)

        private fun <T : Any> locate(
            context: FeatureContext,
            key: String,
            configureMatcher: MethodMatcher.() -> Unit,
            validate: (Method) -> T?
        ): T? = DexInstallScheduler.queryDexKit {
            val loader = context.hostClassLoader()
            val host = context.hostContext()
            val prefs = DexMethodCache.prefs(host, CACHE)
            val runtimeKey = DexMethodCache.runtimeKey(host, loader)
            val cached = DexMethodCache.load(prefs, runtimeKey, loader, key)
            if (cached != null) {
                if (cached.concrete()) validate(cached)?.let { return@queryDexKit it }
                DexMethodCache.clear(prefs, DexMethodCache.runtimeKey(host, loader), key)
            }
            val query = FindMethod().apply { matcher(MethodMatcher().apply(configureMatcher)) }
            val located = context.dexKitManager().withCurrentBridge { bridge ->
                bridge.findMethod(query).mapNotNull { data ->
                    val method = data.getMethodInstance(loader).takeIf { it.concrete() } ?: return@mapNotNull null
                    validate(method)?.let { method to it }
                }.singleOrNull()
            } ?: return@queryDexKit null
            val currentKey = DexMethodCache.runtimeKey(host, loader)
            if (currentKey != runtimeKey) return@queryDexKit null
            DexMethodCache.save(prefs, currentKey, key, located.first)
            located.second
        }
    }
}
