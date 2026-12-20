package t.mma.hooks.items.groupautomute

import android.content.SharedPreferences
import t.mma.hooks.api.contact.WeChatAccountApi
import t.mma.hooks.api.contact.WeChatChatroomChangeApi
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatVersionInfo
import t.mma.hooks.core.FeatureContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Applies native group notification mute only to groups observed after enablement.
 *
 * The baseline and processed set are deliberately persisted separately: a baseline
 * group is ignored without changing its existing notification state, while a group
 * successfully handed to the native mute API is marked processed to avoid duplicate
 * requests. Account changes discard both sets and build a fresh baseline. The baseline is
 * captured once per enabled runtime; after subscription, a serialized catch-up scan closes
 * the gap between that snapshot and listener registration.
 */
class GroupAutoMuteRuntime internal constructor(
    context: FeatureContext,
    private val logger: (String, Throwable?) -> Unit,
    private val executor: ExecutorService
) {
    constructor(context: FeatureContext, logger: (String, Throwable?) -> Unit) : this(
        context,
        logger,
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "Hchat-GroupAutoMute").apply { isDaemon = true }
        }
    )

    private val hostContext = context.hostContext()
    private val preferences: SharedPreferences =
        GroupAutoMuteSettings.statePreferences(hostContext)

    @Volatile private var closed = false
    private var subscription: WeChatChatroomChangeApi.Subscription? = null
    private var subscriptionAccountId = ""
    private var subscriptionGeneration = -1L
    private var observedAccountId = ""
    @Volatile private var accountGeneration = 0L
    private var accountId = ""
    private var baselineGroups = linkedSetOf<String>()
    private var processedGroups = linkedSetOf<String>()
    private var baselineReady = false
    private var activationBaselineCaptured = false
    private var subscriptionCatchUpPending = false
    private var subscriptionCatchUpScheduled = false
    private var hostFailureLogged = false

    @Synchronized
    fun install(): Boolean {
        if (closed) return false

        val version = WeChatApis.runtime().version()?.current()
        if (!isHostSupported(version)) {
            logHostFailure(version)
            return false
        }
        if (!apiReady()) {
            // A shared listener can miss writes while its upstream database API
            // is temporarily unavailable. Keep the same activation baseline,
            // but request a catch-up when API-ready/lifecycle retries install.
            if (subscription != null) subscriptionCatchUpPending = true
            logger("群聊自动免打扰 API/群聊变更事件尚未就绪", null)
            return false
        }

        val currentAccount = currentAccountId()
        if (currentAccount.isBlank()) {
            if (subscription != null) subscriptionCatchUpPending = true
            logger("群聊自动免打扰等待当前微信账号就绪", null)
            return false
        }
        val generation = observeAccount(currentAccount)
        if (subscription?.isActive() == true && subscriptionAccountId == currentAccount &&
            subscriptionGeneration == generation
        ) {
            scheduleSubscriptionCatchUp(currentAccount, generation)
            return true
        }
        subscription?.let { old ->
            runCatching { old.unsubscribe() }
                .onFailure { logger("账号切换时释放旧群聊变更订阅失败", it) }
        }
        subscription = null
        subscriptionAccountId = ""
        subscriptionGeneration = -1L
        subscriptionCatchUpPending = false
        if (!ensureAccountState(currentAccount, seedCurrentGroups = !activationBaselineCaptured)) return false
        activationBaselineCaptured = true

        val changes = WeChatApis.contact().chatroomChanges() ?: WeChatApis.chatroomChanges()
        if (changes == null || !changes.isAvailable()) {
            logger("群聊变更事件不可用，自动免打扰保持关闭", null)
            return false
        }
        val subscribedAccount = currentAccount
        val subscribedGeneration = generation
        subscriptionAccountId = subscribedAccount
        subscriptionGeneration = subscribedGeneration
        val next = changes.subscribe { change ->
            if (!closed && change != null) {
                runCatching {
                    executor.execute {
                        runCatching { handleChatroomChange(change, subscribedAccount, subscribedGeneration) }
                            .onFailure {
                                synchronized(this@GroupAutoMuteRuntime) {
                                    if (subscriptionAccountId == subscribedAccount &&
                                        subscriptionGeneration == subscribedGeneration
                                    ) subscriptionCatchUpPending = true
                                }
                                logger("处理群聊变更失败", it)
                            }
                    }
                }.onFailure {
                    if (!closed) logger("提交群聊变更任务失败", it)
                }
            }
        }
        if (next == null) {
            subscriptionAccountId = ""
            subscriptionGeneration = -1L
            logger("群聊变更事件订阅失败，自动免打扰保持关闭", null)
            return false
        }
        subscription = next
        subscriptionCatchUpPending = true
        scheduleSubscriptionCatchUp(subscribedAccount, subscribedGeneration)
        return true
    }

    @Synchronized
    private fun scheduleSubscriptionCatchUp(expectedAccount: String, expectedGeneration: Long) {
        if (closed || !subscriptionCatchUpPending || subscriptionCatchUpScheduled ||
            subscriptionAccountId != expectedAccount || subscriptionGeneration != expectedGeneration
        ) {
            return
        }
        subscriptionCatchUpScheduled = true
        try {
            executor.execute {
                val completed = runCatching {
                    reconcileSubscribedGroups(expectedAccount, expectedGeneration)
                }.onFailure {
                    logger("群聊自动免打扰补扫失败", it)
                }.getOrDefault(false)

                var nextAccount = ""
                var nextGeneration = -1L
                synchronized(this) {
                    subscriptionCatchUpScheduled = false
                    if (subscriptionAccountId == expectedAccount &&
                        subscriptionGeneration == expectedGeneration
                    ) {
                        subscriptionCatchUpPending = !completed
                    }
                    if (!closed && subscriptionCatchUpPending && subscriptionAccountId.isNotBlank() &&
                        (subscriptionAccountId != expectedAccount || subscriptionGeneration != expectedGeneration)
                    ) {
                        nextAccount = subscriptionAccountId
                        nextGeneration = subscriptionGeneration
                    }
                }
                if (nextAccount.isNotBlank()) {
                    scheduleSubscriptionCatchUp(nextAccount, nextGeneration)
                }
            }
        } catch (error: Throwable) {
            subscriptionCatchUpScheduled = false
            subscriptionCatchUpPending = true
            if (!closed) logger("提交群聊自动免打扰补扫失败", error)
        }
    }

    private fun reconcileSubscribedGroups(expectedAccount: String, expectedGeneration: Long): Boolean {
        if (closed || !GroupAutoMuteSettings.isEnabled(hostContext)) return true
        val currentAccount = currentAccountId()
        if (currentAccount.isBlank()) return false
        if (currentAccount != expectedAccount) {
            install()
            return true
        }

        synchronized(this) {
            if (closed || !GroupAutoMuteSettings.isEnabled(hostContext)) return true
            val confirmedAccount = currentAccountId()
            if (confirmedAccount.isBlank()) return false
            if (confirmedAccount != expectedAccount) {
                install()
                return true
            }
            if (observeAccount(confirmedAccount) != expectedGeneration ||
                subscriptionAccountId != expectedAccount || subscriptionGeneration != expectedGeneration
            ) {
                return true
            }
            if (!ensureAccountState(expectedAccount, seedCurrentGroups = false)) return false
            val currentGroups = snapshotGroupIds(expectedAccount) ?: return false
            var completed = true
            currentGroups.forEach { groupId ->
                if (!muteNewGroupLocked(groupId, expectedAccount, expectedGeneration)) {
                    completed = false
                }
            }
            return completed
        }
    }

    @Synchronized
    fun destroy() {
        if (closed) return
        closed = true
        try {
            subscription?.unsubscribe()
        } finally {
            subscription = null
            subscriptionAccountId = ""
            subscriptionGeneration = -1L
            subscriptionCatchUpPending = false
            accountGeneration += 1L
            executor.shutdownNow()
            baselineGroups.clear()
            processedGroups.clear()
        }
    }

    private fun apiReady(): Boolean {
        return WeChatApis.hasAccount() &&
            WeChatApis.hasContacts() &&
            WeChatApis.hasChatrooms() &&
            WeChatApis.hasConversations() &&
            WeChatApis.hasChatroomChanges()
    }

    /**
     * Uses only the live userinfo field. An empty result means the account is
     * not ready, rather than permission to reuse selfWxId()'s cached identity.
     */
    private fun currentAccountId(): String {
        val account = WeChatApis.contact().account() ?: return ""
        return runCatching {
            account.getSelfProfileField(WeChatAccountApi.FIELD_WXID).trim()
        }.getOrElse {
            logger("读取当前微信账号失败", it)
            ""
        }
    }

    @Synchronized
    private fun observeAccount(currentAccount: String): Long {
        if (currentAccount.isBlank()) return accountGeneration
        if (observedAccountId != currentAccount) {
            observedAccountId = currentAccount
            accountGeneration += 1L
        }
        return accountGeneration
    }

    @Synchronized
    private fun ensureAccountState(currentAccount: String, seedCurrentGroups: Boolean): Boolean {
        if (currentAccount.isBlank() || currentAccountId() != currentAccount) return false
        val storedAccount = preferences.getString(GroupAutoMuteSettings.KEY_ACCOUNT, "").orEmpty()
        if (storedAccount != currentAccount) {
            accountId = currentAccount
            baselineGroups = linkedSetOf()
            processedGroups = linkedSetOf()
            baselineReady = false
            persistState()
            logger("检测到账号切换，已重建群聊自动免打扰基线", null)
        } else if (accountId != currentAccount) {
            accountId = currentAccount
            baselineGroups = GroupAutoMuteSettings.loadIds(
                preferences,
                GroupAutoMuteSettings.KEY_BASELINE_GROUPS
            )
            processedGroups = GroupAutoMuteSettings.loadIds(
                preferences,
                GroupAutoMuteSettings.KEY_PROCESSED_GROUPS
            )
            baselineReady = preferences.getBoolean(GroupAutoMuteSettings.KEY_BASELINE_READY, false)
        }

        if (!baselineReady) {
            val snapshot = snapshotGroupIds(currentAccount) ?: return false
            baselineGroups = LinkedHashSet(snapshot)
            processedGroups.clear()
            baselineReady = true
            persistState()
            logger("首次启用仅记录已有群聊，已建立 ${snapshot.size} 个群的基线", null)
            return true
        }
        if (seedCurrentGroups) {
            val snapshot = snapshotGroupIds(currentAccount) ?: return false
            // Re-enabling starts a new baseline. Subscription recovery keeps the
            // existing baseline so groups added during an API gap remain detectable.
            if (baselineGroups != snapshot || processedGroups.isNotEmpty()) {
                baselineGroups = LinkedHashSet(snapshot)
                processedGroups.clear()
                persistState()
            }
        }
        return true
    }

    private fun snapshotGroupIds(expectedAccount: String): Set<String>? {
        if (currentAccountId() != expectedAccount) return null
        val chatrooms = WeChatApis.contact().chatrooms() ?: return null
        return runCatching<Set<String>?> {
            val snapshot = chatrooms.getChatroomIdsSnapshot() ?: return@runCatching null
            if (currentAccountId() != expectedAccount) return@runCatching null
            snapshot
                .asSequence()
                .map(String::trim)
                .filter(::isGroupId)
                .toCollection(LinkedHashSet())
        }.getOrElse {
            logger("读取已有群聊失败，未更新自动免打扰基线", it)
            null
        }
    }

    private fun handleChatroomChange(
        change: WeChatChatroomChangeApi.ChatroomChange,
        eventAccount: String,
        eventGeneration: Long
    ) {
        if (closed || !GroupAutoMuteSettings.isEnabled(hostContext) ||
            change.operation().equals("delete", ignoreCase = true)) return
        val currentAccount = currentAccountId()
        if (currentAccount.isBlank()) {
            synchronized(this) {
                if (subscriptionAccountId == eventAccount && subscriptionGeneration == eventGeneration) {
                    subscriptionCatchUpPending = true
                }
            }
            return
        }
        if (currentAccount != eventAccount) {
            // The API event has no account field. Rebind to the current account,
            // but never apply this ambiguous event across accounts.
            install()
            return
        }

        synchronized(this) {
            if (closed || currentAccountId() != eventAccount) return
            if (observeAccount(currentAccountId()) != eventGeneration) return
            if (subscriptionAccountId != eventAccount || subscriptionGeneration != eventGeneration) return
            if (!ensureAccountState(eventAccount, seedCurrentGroups = false)) return
            if (closed || currentAccountId() != eventAccount || accountGeneration != eventGeneration) return
            val groupId = change.chatroomId().trim()
            if (!muteNewGroupLocked(groupId, eventAccount, eventGeneration)) {
                // A failed event may never be followed by another member update.
                // The next lifecycle/API-ready install call must catch it up too.
                subscriptionCatchUpPending = true
            }
        }
    }

    private fun muteNewGroupLocked(groupId: String, eventAccount: String, eventGeneration: Long): Boolean {
        if (closed || !GroupAutoMuteSettings.isEnabled(hostContext)) return true
        if (currentAccountId() != eventAccount || accountGeneration != eventGeneration ||
            subscriptionAccountId != eventAccount || subscriptionGeneration != eventGeneration
        ) {
            return true
        }
        if (!isGroupId(groupId) || !baselineReady || groupId in baselineGroups || groupId in processedGroups) {
            return true
        }
        val conversations = WeChatApis.message().conversations() ?: return false
        // The native notifyMsg=0 setter is idempotent. Submit it directly;
        // rcontact.lvbuff is not needed to decide whether to mute a new room.
        if (closed || !GroupAutoMuteSettings.isEnabled(hostContext) ||
            currentAccountId() != eventAccount || accountGeneration != eventGeneration
        ) {
            return true
        }
        if (conversations.setWechatDoNotDisturb(groupId, true)) {
            processedGroups.add(groupId)
            persistState()
            logger("已为新加入群聊开启微信原生免打扰: $groupId", null)
            return true
        }
        logger("新群聊免打扰设置失败，将在后续群聊变更或页面恢复时重试: $groupId", null)
        return false
    }

    private fun persistState() {
        preferences.edit()
            .putString(GroupAutoMuteSettings.KEY_ACCOUNT, accountId)
            .putString(
                GroupAutoMuteSettings.KEY_BASELINE_GROUPS,
                GroupAutoMuteSettings.encodeIds(baselineGroups)
            )
            .putString(
                GroupAutoMuteSettings.KEY_PROCESSED_GROUPS,
                GroupAutoMuteSettings.encodeIds(processedGroups)
            )
            .putBoolean(GroupAutoMuteSettings.KEY_BASELINE_READY, baselineReady)
            .apply()
    }

    private fun logHostFailure(version: WeChatVersionInfo?) {
        if (hostFailureLogged) return
        hostFailureLogged = true
        val display = version?.displayVersion()?.takeIf { it.isNotBlank() } ?: "未知宿主"
        logger("宿主 $display 未通过群聊自动免打扰兼容证据检查，功能保持关闭", null)
    }

    companion object {
        /** Older profiles use version names; the two newer builds require exact matches. */
        private val VERIFIED_VERSION_NAMES = setOf(
            "8.0.49", "8.0.58", "8.0.66", "8.0.68",
            "8.0.72", "8.0.74", "8.0.76"
        )
        private const val WX_8078_VERSION_CODE = 3180L
        private const val WX_8080_VERSION_CODE = 3220L

        @JvmStatic
        fun isHostSupported(version: WeChatVersionInfo?): Boolean {
            if (version == null) return false
            return version.versionName in VERIFIED_VERSION_NAMES ||
                (version.versionName == "8.0.78" && version.versionCode == WX_8078_VERSION_CODE) ||
                (version.versionName == "8.0.80" && version.versionCode == WX_8080_VERSION_CODE)
        }

        @JvmStatic
        fun hostStatus(version: WeChatVersionInfo?): String {
            if (version == null) return "宿主版本未知，功能保持关闭"
            if (isHostSupported(version)) return "已核验微信 ${version.displayVersion()}"
            if (version.versionName == "8.0.78") {
                return "微信 8.0.78 版本号不匹配已核验的 3180，功能保持关闭"
            }
            if (version.versionName == "8.0.80") {
                return "微信 8.0.80 版本号不匹配已核验的 3220，功能保持关闭"
            }
            return "微信 ${version.displayVersion()} 未纳入已核验宿主，功能保持关闭"
        }

        private fun isGroupId(value: String): Boolean =
            value.endsWith("@chatroom") || value.endsWith("@im.chatroom")
    }
}
