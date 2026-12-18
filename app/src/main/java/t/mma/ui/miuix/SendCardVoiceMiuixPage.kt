package t.mma.ui.miuix

import android.app.Activity
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.model.WeChatContact
import t.mma.hooks.items.sendcardvoice.SendCardVoiceSettings
import t.mma.ui.FeatureSettingsProvider
import java.util.concurrent.atomic.AtomicBoolean
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle

/** Settings page and dialog entry helpers for the chat card/voice sender. */
@Composable
internal fun SendCardVoiceMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val preferences = remember { SendCardVoiceSettings.preferences(context) }
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()
    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scrollBehavior,
        onBack = onBack,
        bottomBar = { BottomActionBar("返回", onBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            state = listState,
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 12.dp
            )
        ) {
            item { SmallTitle(text = "聊天发送入口") }
            item {
                SettingsCard {
                    SwitchRow(
                        preferences,
                        SendCardVoiceSettings.KEY_ENABLE,
                        "显示工具栏入口",
                        "在聊天输入框上方显示“名片”和“语音文件”按钮",
                        SendCardVoiceSettings.DEFAULT_ENABLE
                    )
                    InsetDivider()
                    InfoRow(
                        "前置条件",
                        "需要同时开启“聊天工具栏”；关闭聊天工具栏时不会显示这两个按钮。"
                    )
                }
            }
            item { Spacer(modifier = Modifier.height(10.dp)) }
            item {
                SettingsCard {
                    ActionRow(
                        "使用方法",
                        "进入聊天页后点击工具栏按钮，名片使用联系人选择器，语音文件使用系统文件选择器",
                        onClick = {}
                    )
                }
            }
        }
    }
}

/** Miuix contact selector bridge used by the toolbar runtime. */
object SendCardVoiceMiuixActions {
    private class CardPickerRequest(
        private val isAllowed: () -> Boolean
    ) : AutoCloseable {
        private val cancelled = AtomicBoolean(false)
        private val confirmationPending = AtomicBoolean(false)
        @Volatile private var loadingCompleted = false
        private var dialog: VoiceForwardMiuixDialog.DialogHandle? = null

        fun isActive(): Boolean = !cancelled.get() && runCatching(isAllowed).getOrDefault(false)

        @Synchronized
        fun setDialog(next: VoiceForwardMiuixDialog.DialogHandle?) {
            if (cancelled.get()) {
                runCatching { next?.close() }
            } else {
                dialog = next
            }
        }

        fun completeLoading(loading: VoiceForwardMiuixDialog.DialogHandle?) {
            loadingCompleted = true
            synchronized(this) {
                if (dialog === loading) dialog = null
            }
            runCatching { loading?.close() }
        }

        fun loadingDismissed() {
            if (!loadingCompleted) close()
        }

        fun dialogDismissed() {
            synchronized(this) {
                dialog = null
            }
            // showContacts closes its surface before posting onConfirm. Keep
            // only that confirmed transition alive; an ordinary dismissal cancels.
            if (!confirmationPending.get()) cancelled.set(true)
        }

        fun beginConfirmation() {
            if (isActive()) confirmationPending.set(true)
        }

        fun consumeConfirmation(): Boolean {
            val confirmed = confirmationPending.compareAndSet(true, false) && isActive()
            cancelled.set(true)
            return confirmed
        }

        override fun close() {
            if (!cancelled.compareAndSet(false, true)) return
            confirmationPending.set(false)
            val current = synchronized(this) { dialog.also { dialog = null } }
            runCatching { current?.close() }
        }
    }

    fun showCardPicker(
        activity: Activity,
        talker: String,
        isAllowed: () -> Boolean = { true },
        onSelected: (String) -> Unit
    ): AutoCloseable? {
        if (talker.isBlank() || !runCatching(isAllowed).getOrDefault(false) || !isAlive(activity)) {
            if (isAlive(activity)) Toast.makeText(activity, "当前不在聊天页", Toast.LENGTH_SHORT).show()
            return null
        }
        val request = CardPickerRequest(isAllowed)
        val loading = runCatching {
            VoiceForwardMiuixDialog.showLoading(
                activity = activity,
                onDismiss = { request.loadingDismissed() },
                title = "选择名片",
                message = "正在载入联系人…"
            )
        }.getOrNull()
        request.setDialog(loading)
        Thread({
            val contacts = runCatching {
                WeChatApis.contacts()?.getPickerContacts().orEmpty()
                    .asSequence()
                    .filter { it.wxId.isNotBlank() && !it.isGroup() }
                    .map(::toContactItem)
                    .toList()
            }.getOrElse { emptyList() }
            activity.runOnUiThread {
                request.completeLoading(loading)
                if (!request.isActive() || !isAlive(activity) || !matchesTalker(talker)) {
                    request.close()
                    return@runOnUiThread
                }
                if (contacts.isEmpty()) {
                    val handle = VoiceForwardMiuixDialog.showMessage(
                        activity,
                        "选择名片",
                        "没有可发送的联系人名片",
                        onDismiss = { request.dialogDismissed() }
                    )
                    request.setDialog(handle)
                    return@runOnUiThread
                }
                val decor = activity.window?.decorView ?: run {
                    request.close()
                    return@runOnUiThread
                }
                decor.postOnAnimation {
                    if (!request.isActive() || !isAlive(activity) || !matchesTalker(talker)) {
                        request.close()
                        return@postOnAnimation
                    }
                    val handle = VoiceForwardMiuixDialog.showContacts(
                        activity = activity,
                        contacts = contacts,
                        onConfirm = { selected ->
                            if (request.consumeConfirmation() && isAlive(activity) && matchesTalker(talker)) {
                                selected.firstOrNull()?.id?.takeIf { it.isNotBlank() }?.let(onSelected)
                            }
                        },
                        onConfirmRequest = { request.beginConfirmation() },
                        onDismiss = { request.dialogDismissed() },
                        title = "选择要发送的名片",
                        confirmText = "发送",
                        showGroupFilter = false,
                        singleSelection = true
                    )
                    request.setDialog(handle)
                }
            }
        }, "Hchat-SendCardVoiceContacts").start()
        return request
    }

    private fun toContactItem(contact: WeChatContact): VoiceForwardMiuixDialog.ContactItem {
        return VoiceForwardMiuixDialog.ContactItem(
            id = contact.wxId,
            label = contact.displayName(),
            group = contact.isGroup(),
            avatarUrl = contact.avatarUrl,
            avatarBackupUrl = contact.avatarBackupUrl,
            official = contact.isOfficialAccount(),
            searchAliases = listOf(contact.nickname, contact.remarkName, contact.customWxId)
                .filter { it.isNotBlank() }
                .distinct()
        )
    }

    private fun matchesTalker(talker: String): Boolean = runCatching {
        WeChatApis.chatPage()?.currentTalker()?.trim() == talker
    }.getOrDefault(false)

    private fun isAlive(activity: Activity): Boolean =
        !activity.isFinishing && (android.os.Build.VERSION.SDK_INT < 17 || !activity.isDestroyed)
}
