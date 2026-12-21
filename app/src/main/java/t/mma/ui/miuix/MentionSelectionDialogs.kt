package t.mma.ui.miuix

import android.app.Activity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import t.mma.utils.HLog
import t.mma.hooks.items.mentionextension.MentionSelectionMemory
import android.widget.Toast
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.extra.WindowDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Dedicated surfaces: no styling or behavior changes to shared dialog call sites. */
object MentionSelectionDialogs {
    private const val MAX_SELECTED = 499
    data class Member(val id: String, val nickname: String, val avatarUrl: String = "", val avatarBackupUrl: String = "")

    fun showComposer(activity: Activity, initialMembers: List<Member>, loadMembers: () -> List<Member>,
        isValid: () -> Boolean, onSend: (String, List<Member>) -> Boolean, onDismiss: () -> Unit = {},
        memoryAccount: String = "", memoryTalker: String = "",
        memoryKind: String = "anonymous", composerTitle: String = "匿名艾特",
        onNativeSelection: ((List<Member>) -> Unit)? = null
    ): VoiceForwardMiuixDialog.DialogHandle {
        val anchor = MentionDialogAnchor(activity)
        return VoiceForwardMiuixDialog.show(activity, onDismiss) { close ->
            Composer(activity, initialMembers, loadMembers, isValid, onSend, close,
                memoryAccount, memoryTalker, memoryKind, composerTitle, anchor, onNativeSelection)
        }
    }

    fun showMembers(activity: Activity, initialMembers: List<Member> = emptyList(), loadMembers: () -> List<Member>,
        isValid: () -> Boolean, confirmText: String = "发送", onSelected: (List<Member>) -> Unit, onDismiss: () -> Unit = {},
        memoryAccount: String = "", memoryTalker: String = ""
    ): VoiceForwardMiuixDialog.DialogHandle {
        val anchor = MentionDialogAnchor(activity)
        return VoiceForwardMiuixDialog.show(activity, onDismiss) { close ->
            MemberDialog(activity, initialMembers, loadMembers, isValid, confirmText, onSelected, close, memoryAccount, memoryTalker, anchor)
        }
    }

    fun showEmojiChoices(activity: Activity, onSelected: (Int) -> Unit, onDismiss: () -> Unit = {}
    ): VoiceForwardMiuixDialog.DialogHandle = VoiceForwardMiuixDialog.show(activity, onDismiss) { close ->
        var dispatched by remember { mutableStateOf(false) }
        fun choose(index: Int) {
            if (dispatched) return
            dispatched = true
            close()
            onSelected(index)
        }
        WindowDialog(show = true, title = "发送表情", onDismissRequest = close) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("艾特发送为表情附带所选成员名单，不额外发送文字。", fontSize = 14.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Pill("普通发送", { choose(0) }, primary = true, modifier = Modifier.fillMaxWidth(), enabled = !dispatched)
                Pill("艾特发送", { choose(1) }, modifier = Modifier.fillMaxWidth(), enabled = !dispatched)
                Pill("取消", close, modifier = Modifier.fillMaxWidth(), enabled = !dispatched)
            }
        }
    }

    @Composable private fun Composer(activity: Activity, initial: List<Member>, load: () -> List<Member>,
        valid: () -> Boolean, send: (String, List<Member>) -> Boolean, close: () -> Unit,
        memoryAccount: String, memoryTalker: String, memoryKind: String, composerTitle: String,
        anchor: MentionDialogAnchor, onNativeSelection: ((List<Member>) -> Unit)? = null) {
        var members by remember { mutableStateOf(emptyList<Member>()) }
        var selected by remember { mutableStateOf(emptyList<Member>()) }
        var pending by remember { mutableStateOf(emptyList<Member>()) }
        var loading by remember { mutableStateOf(true) }
        var failed by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf("") }
        var draft by remember { mutableStateOf("") }
        var choosing by remember { mutableStateOf(onNativeSelection != null) }
        var sending by remember { mutableStateOf(false) }
        var saving by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        LaunchedEffect(Unit) {
            try {
                val (snapshot, remembered) = withContext(Dispatchers.IO) {
                    load() to MentionSelectionMemory.load(activity, memoryKind, memoryAccount, memoryTalker)
                }
                ensureActive()
                if (activity.isFinishing || activity.isDestroyed || !runCatching { valid() }.getOrDefault(false)) return@LaunchedEffect
                // A text-mode avatar press is an explicit current target, even after an empty saved selection.
                // Resolve against the fresh roster; seed first so it survives the 499-member cap.
                val restored = if (memoryKind == "text_hidden")
                    resolveSelection(initial + remembered.orEmpty().map { Member(it, "") }, snapshot)
                else restoreSelection(initial, snapshot, remembered)
                members = orderedMembers(restored, snapshot)
                selected = restored
                if (onNativeSelection != null) pending = restored
                loading = false
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (cause: Throwable) {
                HLog.e("[Hchat:${composerTitle}] 成员加载失败", cause)
                loading = false; failed = true; error = "成员加载失败，请关闭后重试"
            }
        }
        fun back() {
            if (saving || sending) return
            if (choosing && onNativeSelection == null) { choosing = false; pending = emptyList(); error = "" } else close()
        }
        NavigationBackHandler(state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
            isBackEnabled = true, onBackCompleted = { back() })
        AnchoredMentionDialog(activity, anchor, title = if (choosing) "选择群成员" else composerTitle, onDismissRequest = { back() }) {
            if (choosing) {
                MemberPage(members, pending, loading, failed, error, "选择", confirmEnabled = !loading && !failed && !saving,
                    onToggle = { if (!saving) pending = toggle(pending, it) { message -> error = message } },
                    onAll = { visible -> if (!saving) pending = all(visible, pending) { error = it } },
                    onConfirm = {
                        if (!saving && !loading && !failed && runCatching { valid() }.getOrDefault(false)) {
                            val confirmed = pending.toList()
                            saving = true
                            scope.launch {
                                try {
                                    persistSelection(activity, memoryKind, memoryAccount, memoryTalker, confirmed)
                                    ensureActive()
                                    if (!activity.isFinishing && !activity.isDestroyed && runCatching { valid() }.getOrDefault(false)) {
                                        if (onNativeSelection != null) {
                                            if (confirmed.isNotEmpty()) onNativeSelection(confirmed)
                                            close()
                                        } else {
                                            selected = confirmed; choosing = false; error = ""
                                        }
                                    }
                                } finally { saving = false }
                            }
                        }
                    }, onBack = { back() })
            } else {
                val height = LocalMentionDialogMaxHeight.current
                Column(Modifier.fillMaxWidth().heightIn(max = height), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill("取消", close, enabled = !sending)
                    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        BasicTextField(value = draft, onValueChange = { draft = it; if (!failed) error = "" },
                            textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 16.sp),
                            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp, max = 180.dp)
                                .clip(RoundedCornerShape(18.dp)).background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)).padding(14.dp),
                            decorationBox = { inner ->
                                Box {
                                    if (draft.isEmpty()) Text(if (memoryKind == "text_hidden") "可留空，仅文本隐藏艾特已选成员" else "可留空，仅匿名艾特已选成员", color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 15.sp)
                                    inner()
                                }
                            })
                        Pill("选择其他群成员", {
                            if (!loading && !failed) { pending = selected.toList(); members = orderedMembers(selected, members); choosing = true; error = "" }
                        }, enabled = !loading && !failed && !sending, prominent = true)
                        if (loading) Text("正在加载成员…", fontSize = 13.sp)
                        else SelectedMembers(selected)
                        Error(error)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        Pill("发送", {
                            if (!sending && !loading && !failed) {
                                when {
                                    selected.isEmpty() -> error = "至少选择1位成员"
                                    !runCatching { valid() }.getOrDefault(false) -> error = "当前群聊或账号已变化"
                                    else -> {
                                        val confirmed = selected.toList()
                                        val content = draft
                                        sending = true
                                        scope.launch {
                                            var submitted = false
                                            try {
                                                persistSelection(activity, memoryKind, memoryAccount, memoryTalker, confirmed)
                                                ensureActive()
                                                if (activity.isFinishing || activity.isDestroyed || !runCatching { valid() }.getOrDefault(false)) return@launch
                                                val sent = try { send(content, confirmed) } catch (cause: Throwable) {
                                                    HLog.e("[Hchat:${composerTitle}] 发送回调失败", cause); false
                                                }
                                                if (sent) { submitted = true; close() }
                                                else error = "发送失败，请确认当前聊天后重试"
                                            } finally { if (!submitted) sending = false }
                                        }
                                    }
                                }
                            }
                        }, primary = true, enabled = !loading && !failed && !sending)
                    }
                }
            }
        }
    }

    @Composable private fun MemberDialog(activity: Activity, initial: List<Member>, load: () -> List<Member>,
        valid: () -> Boolean, confirmText: String, selectedCallback: (List<Member>) -> Unit, close: () -> Unit,
        memoryAccount: String, memoryTalker: String, anchor: MentionDialogAnchor) {
        var members by remember { mutableStateOf(emptyList<Member>()) }
        var selected by remember { mutableStateOf(emptyList<Member>()) }
        var loading by remember { mutableStateOf(true) }
        var failed by remember { mutableStateOf(false) }
        var dispatched by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        LaunchedEffect(Unit) {
            try {
                val (snapshot, remembered) = withContext(Dispatchers.IO) {
                    load() to MentionSelectionMemory.load(activity, "emoji", memoryAccount, memoryTalker)
                }
                ensureActive()
                if (activity.isFinishing || activity.isDestroyed || !runCatching { valid() }.getOrDefault(false)) return@LaunchedEffect
                val restored = restoreSelection(initial, snapshot, remembered)
                members = orderedMembers(restored, snapshot)
                selected = restored
                loading = false
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (cause: Throwable) {
                HLog.e("[Hchat:表情艾特] 成员加载失败", cause)
                loading = false; failed = true; error = "成员加载失败，请关闭后重试"
            }
        }
        NavigationBackHandler(state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
            isBackEnabled = true, onBackCompleted = close)
        AnchoredMentionDialog(activity, anchor, title = "选择群成员", onDismissRequest = close) {
            MemberPage(members, selected, loading, failed, error, confirmText,
                confirmEnabled = !loading && !failed && !dispatched && selected.isNotEmpty(),
                onToggle = { if (!dispatched) selected = toggle(selected, it) { message -> error = message } },
                onAll = { visible -> if (!dispatched) selected = all(visible, selected) { error = it } },
                onConfirm = {
                    if (!loading && !failed && !dispatched && selected.isNotEmpty()) {
                        if (!runCatching { valid() }.getOrDefault(false)) error = "当前群聊或账号已变化"
                        else {
                            val result = selected.toList()
                            dispatched = true
                            scope.launch {
                                var submitted = false
                                try {
                                    persistSelection(activity, "emoji", memoryAccount, memoryTalker, result)
                                    ensureActive()
                                    if (!activity.isFinishing && !activity.isDestroyed && runCatching { valid() }.getOrDefault(false)) {
                                        submitted = true
                                        close()
                                        selectedCallback(result)
                                    }
                                } finally { if (!submitted) dispatched = false }
                            }
                        }
                    }
                }, onBack = close)
        }
    }

    @Composable private fun MemberPage(members: List<Member>, selected: List<Member>, loading: Boolean, failed: Boolean,
        error: String, confirmText: String, confirmEnabled: Boolean, onToggle: (Member) -> Unit, onAll: (List<Member>) -> Unit,
        onConfirm: () -> Unit, onBack: () -> Unit) {
        var query by remember { mutableStateOf("") }
        val maxHeight = LocalMentionDialogMaxHeight.current
        val selectedIds = remember(selected) { selected.mapTo(HashSet()) { it.id } }
        val visibleMembers = remember(members, query) { filterMembers(members, query) }
        val allSelected = canClearAll(visibleMembers, selected)
        val listState = rememberLazyListState()
        LaunchedEffect(query) { listState.scrollToItem(0) }
        Column(Modifier.fillMaxWidth().heightIn(max = maxHeight), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("返回", onBack)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(value = query, onValueChange = { query = it }, singleLine = true,
                    textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 15.sp),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(50))
                        .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)).padding(horizontal = 14.dp, vertical = 12.dp),
                    decorationBox = { inner ->
                        Box {
                            if (query.isEmpty()) Text("搜索群昵称或成员 ID", color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 15.sp)
                            inner()
                        }
                    })
                if (query.isNotEmpty()) Pill("清空", { query = "" })
            }
            Text("已选择 ${selected.size} / $MAX_SELECTED · 当前 ${visibleMembers.size} / ${members.size}",
                fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            if (loading) Text("正在加载成员…", fontSize = 14.sp)
            else if (members.isEmpty() && !failed) Text("暂无可选群成员", fontSize = 14.sp)
            else if (visibleMembers.isEmpty() && !failed) Text("未找到匹配成员", fontSize = 14.sp)
            else LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = listState) {
                items(visibleMembers, key = { it.id }) { member ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { onToggle(member) }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Avatar(member)
                        Text(member.nickname.ifBlank { member.id }, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Checkbox(state = if (member.id in selectedIds) androidx.compose.ui.state.ToggleableState.On else androidx.compose.ui.state.ToggleableState.Off,
                            onClick = null, modifier = Modifier.size(24.dp))
                    }
                }
            }
            Error(error)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Pill(if (allSelected) "取消全选" else "全选", { onAll(visibleMembers) },
                    enabled = !loading && !failed && visibleMembers.isNotEmpty())
                Pill(confirmText, onConfirm, primary = true, enabled = confirmEnabled)
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable private fun SelectedMembers(selected: List<Member>) {
        Text(buildAnnotatedString {
            append("已选择 ")
            withStyle(SpanStyle(color = Color(0xFFE53935))) { append(selected.size.toString()) }
            append(" 位")
        }, fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        if (selected.isEmpty()) return
        FlowRow(Modifier.fillMaxWidth().heightIn(max = 120.dp).verticalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            selected.forEach { member ->
                key(member.id) {
                    Text(member.nickname.ifBlank { member.id }, fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSecondaryVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 180.dp).clip(RoundedCornerShape(50))
                            .background(MiuixTheme.colorScheme.secondaryVariant)
                            .padding(horizontal = 12.dp, vertical = 7.dp))
                }
            }
        }
    }

    @Composable private fun Avatar(member: Member) {
        val context = LocalContext.current
        var bitmap by remember(member.id, member.avatarUrl, member.avatarBackupUrl) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(member.id, member.avatarUrl, member.avatarBackupUrl) {
            try { bitmap = loadAvatarBitmap(member.id, member.avatarUrl, member.avatarBackupUrl) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (cause: Throwable) { HLog.e("[Hchat:艾特] 头像加载失败", cause) }
        }
        val radius = if (t.mma.hooks.items.roundavatar.RoundAvatarSettings.enabled(context))
            (42f * t.mma.hooks.items.roundavatar.RoundAvatarSettings.radiusFactor(context)).dp else 12.dp
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(radius)).background(MiuixTheme.colorScheme.secondaryVariant), contentAlignment = Alignment.Center) {
            val image = bitmap
            if (image != null) Image(image, contentDescription = null, modifier = Modifier.fillMaxSize())
            else Text(member.nickname.take(1).ifBlank { "群" }, color = MiuixTheme.colorScheme.onSecondaryVariant)
        }
    }

    @Composable private fun Pill(text: String, click: () -> Unit, primary: Boolean = false,
        modifier: Modifier = Modifier, enabled: Boolean = true, prominent: Boolean = false) {
        val background = when {
            primary -> MiuixTheme.colorScheme.primary
            prominent -> Color(0xFF2E7D32)
            else -> MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)
        }
        val foreground = when {
            primary -> Color.White
            prominent -> Color.White
            else -> MiuixTheme.colorScheme.onSurface
        }
        Box(modifier.clip(RoundedCornerShape(50)).background(if (enabled) background else background.copy(alpha = 0.2f))
            .clickable(enabled = enabled, onClick = click).padding(horizontal = 17.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
            Text(text, color = foreground.copy(alpha = if (enabled) 1f else 0.45f),
                fontSize = 14.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
        }
    }
    @Composable private fun Error(error: String) {
        if (error.isNotBlank()) Text(error, fontSize = 12.sp, color = MiuixTheme.colorScheme.primary)
    }

    private suspend fun persistSelection(activity: Activity, kind: String, account: String, talker: String, members: List<Member>) {
        // Legacy callers may omit scope. Runtime callers always capture account + room before opening.
        if (account.isBlank() || talker.isBlank()) return
        val saved = withContext(Dispatchers.IO) {
            MentionSelectionMemory.save(activity.applicationContext, kind, account, talker, members.map { it.id })
        }
        if (!saved && !activity.isFinishing && !activity.isDestroyed) {
            runCatching { Toast.makeText(activity, "选人记忆保存失败，本次选择仍可使用", Toast.LENGTH_SHORT).show() }
                .onFailure { HLog.e("[Hchat:艾特] 选人记忆反馈失败", it) }
        }
    }

    /** Null means first use; an explicit empty memory must not reselect the avatar seed. */
    internal fun restoreSelection(initial: List<Member>, loaded: List<Member>, remembered: List<String>?): List<Member> {
        val seed = remembered?.map { Member(it, "") } ?: initial
        return resolveSelection(seed, loaded)
    }

    /** Fresh roster is authoritative: no stale seed IDs or seed placeholder names. */
    internal fun orderedMembers(initial: List<Member>, loaded: List<Member>): List<Member> {
        val initialIds = initial.mapTo(HashSet()) { it.id }
        val unique = loaded.filter { it.id.isNotBlank() }.distinctBy { it.id }
        return unique.filter { it.id in initialIds } + unique.filterNot { it.id in initialIds }
    }
    internal fun resolveSelection(initial: List<Member>, loaded: List<Member>): List<Member> {
        val byId = loaded.associateBy { it.id }
        return initial.mapNotNull { byId[it.id] }.distinctBy { it.id }.take(MAX_SELECTED)
    }
    internal fun toggle(current: List<Member>, member: Member, report: (String) -> Unit): List<Member> {
        report("")
        return if (current.any { it.id == member.id }) current.filterNot { it.id == member.id }
        else if (current.size >= MAX_SELECTED) { report("最多选择${MAX_SELECTED}位成员"); current }
        else current + member
    }
    /** Filtering changes visibility only; the session-wide selection and roster order stay intact. */
    internal fun filterMembers(members: List<Member>, query: String): List<Member> {
        val term = query.trim()
        if (term.isEmpty()) return members
        return members.filter { it.nickname.contains(term, ignoreCase = true) || it.id.contains(term, ignoreCase = true) }
    }
    internal fun canClearAll(members: List<Member>, current: List<Member>): Boolean {
        val ids = current.mapTo(HashSet()) { it.id }
        return members.isNotEmpty() && (members.all { it.id in ids } ||
            current.size == MAX_SELECTED && members.any { it.id in ids })
    }
    internal fun all(members: List<Member>, current: List<Member>, report: (String) -> Unit): List<Member> {
        report("")
        if (members.isEmpty()) return current
        if (canClearAll(members, current)) {
            val visibleIds = members.mapTo(HashSet()) { it.id }
            return current.filterNot { it.id in visibleIds }
        }
        val combined = (current + members).distinctBy { it.id }
        if (combined.size > MAX_SELECTED) report("最多选择${MAX_SELECTED}位成员，可取消后按需勾选")
        return combined.take(MAX_SELECTED)
    }
}
