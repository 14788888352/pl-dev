package t.mma.hooks.items.groupautomute

import de.robv.android.xposed.XC_MethodHook
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.MethodMatcher
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import java.lang.reflect.Method
import java.security.MessageDigest
import java.util.IdentityHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Only a transition in the host's own member sync is evidence of a join. */
internal class GroupAutoMuteRuntime(
    private val context: FeatureContext,
    private val logger: (String, Throwable?) -> Unit,
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Hchat-GroupAutoMute").apply { isDaemon = true }
    }
) {
    private class Account(val id: String)
    private class Snapshot(val room: String, val account: Account)
    private class Members(val ids: Set<String>, val version: Int?) {
        fun key(room: String): String {
            if (version != null) return "$room:$version"
            val normalized = ids.sorted().joinToString("\u0000").toByteArray()
            val digest = MessageDigest.getInstance("SHA-256").digest(normalized)
            return "$room:" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }

    private val lock = Any()
    private val snapshots = IdentityHashMap<XC_MethodHook.MethodHookParam, Snapshot>()
    private val dedup = linkedSetOf<String>()
    private var account: Account? = null
    private var hook: XC_MethodHook.Unhook? = null
    @Volatile private var closed = false

    fun install(): Boolean = runCatching {
        synchronized(lock) { if (closed || hook != null) return true }
        val method = findSyncMethod() ?: error("群成员同步入口缺失或不唯一")
        synchronized(lock) {
            if (closed || hook != null) return true
            hook = HookRegistry.get().hook(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    runCatching { beforeSync(param) }.onFailure { logger("读取群成员同步前状态失败", it) }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching { afterSync(param) }.onFailure { logger("处理群成员同步结果失败", it) }
                }
            })
        }
        true
    }.getOrElse {
        logger("安装群成员同步监听失败", it)
        false
    }

    fun destroy() {
        val registration = synchronized(lock) {
            if (closed) return
            closed = true
            snapshots.clear()
            dedup.clear()
            account = null
            hook.also { hook = null }
        }
        executor.shutdownNow()
        HookRegistry.get().unhook(registration)
    }

    private fun findSyncMethod(): Method? {
        val loader = context.hostClassLoader()
        val prefs = DexMethodCache.prefs(context.hostContext(), "Hchat_group_auto_mute_dex")
        val key = DexMethodCache.runtimeKey(context.hostContext(), loader)
        DexMethodCache.load(prefs, key, loader, SYNC)?.takeIf(::validMethod)?.let { return it }
        val method = context.dexKitManager().withCurrentBridge { bridge ->
            bridge.findMethod(FindMethod().apply {
                matcher(MethodMatcher().apply {
                    returnType("boolean")
                    paramCount(10, 11)
                    usingStrings("MicroMsg.ChatroomMembersLogic", "SyncAddChatroomMember")
                })
            }).singleOrNull { validParameters(it.paramTypeNames) }?.getMethodInstance(loader)
        }?.takeIf(::validMethod) ?: return null
        DexMethodCache.save(prefs, key, SYNC, method)
        return method
    }

    private fun validMethod(method: Method): Boolean =
        method.returnType == Boolean::class.javaPrimitiveType && validParameters(method.parameterTypes.map { it.name })

    private fun validParameters(p: List<String>): Boolean =
        p.size in 10..11 && p[0] == STRING && p[1] == STRING && p[2] !in NON_OBJECTS &&
            p[3] == "int" && p[4] == "int" && p[5] == "int" && p[6] == STRING && p[7] !in NON_OBJECTS &&
            p[8] == "boolean" && p[9] == "boolean" && (p.size == 10 || p[10] == "int")

    private fun beforeSync(param: XC_MethodHook.MethodHookParam) {
        val room = param.args.firstOrNull() as? String ?: return
        if (!room.endsWith("@chatroom") && !room.endsWith("@im.chatroom")) return
        val self = currentAccount() ?: return
        // A missing row can become a join; a failed read can never establish absence.
        val old = readMembers(room) ?: return
        if (self.id in old.ids) return
        synchronized(lock) {
            if (closed || account !== self) return
            if (snapshots.size >= MAX_SNAPSHOTS) snapshots.entries.iterator().run { next(); remove() }
            snapshots[param] = Snapshot(room, self)
        }
    }

    private fun afterSync(param: XC_MethodHook.MethodHookParam) {
        val snapshot = synchronized(lock) { snapshots.remove(param) } ?: return
        if (param.throwable != null || currentAccount() !== snapshot.account) return
        val updated = readMembers(snapshot.room) ?: return
        if (snapshot.account.id !in updated.ids) return
        val key = updated.key(snapshot.room)
        synchronized(lock) {
            if (closed || account !== snapshot.account || !dedup.add(key)) return
            if (dedup.size > MAX_DEDUP) dedup.iterator().run { next(); remove() }
            executor.execute { submit(snapshot) }
        }
    }

    private fun submit(snapshot: Snapshot) {
        runCatching {
            if (currentAccount() !== snapshot.account) return
            val api = WeChatApis.message().conversations() ?: error("微信会话接口未就绪")
            if (api.getWechatDoNotDisturbState(snapshot.room) == true) return
            if (currentAccount() !== snapshot.account) return
            if (!api.setWechatDoNotDisturb(snapshot.room, true)) logger("提交群聊免打扰失败", null)
        }.onFailure { logger("提交群聊免打扰异常", it) }
    }

    // Read the live userinfo field, not selfWxId()'s process cache. An account object is
    // also a generation token so queued work cannot survive an observed A -> B -> A switch.
    private fun currentAccount(): Account? {
        if (closed || !GroupAutoMuteSettings.isEnabled(context.hostContext())) return null
        val id = WeChatApis.contact().account()?.getSelfProfileField(WeChatAccountApi.FIELD_WXID)?.trim().orEmpty()
        return synchronized(lock) {
            if (closed) return null
            if (account?.id != id) {
                snapshots.clear()
                dedup.clear()
                account = if (id.isEmpty()) null else Account(id)
            }
            account
        }
    }

    // Missing row = empty membership (also fails the required post-sync presence test).
    // Unavailable cursor or exception = unknown membership, never an empty list.
    private fun readMembers(room: String): Members? =
        WeChatApis.runtime().database()?.rawQuery(READ_MEMBERS, arrayOf(room))?.use { cursor ->
            if (!cursor.moveToFirst()) return@use Members(emptySet(), null)
            val ids = cursor.getString(0).orEmpty().splitToSequence(';')
                .map(String::trim).filter(String::isNotEmpty).toSet()
            Members(ids, if (cursor.isNull(1)) null else cursor.getInt(1))
        }

    private companion object {
        const val READ_MEMBERS = "SELECT memberlist, chatroomVersion FROM chatroom WHERE chatroomname = ?"
        const val SYNC = "sync_members"
        const val MAX_SNAPSHOTS = 128
        const val MAX_DEDUP = 256
        const val STRING = "java.lang.String"
        val NON_OBJECTS = setOf(STRING, "boolean", "byte", "char", "double", "float", "int", "long", "short", "void")
    }
}
