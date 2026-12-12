package t.mma.ui.miuix

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.net.URI
import t.mma.hooks.items.mentionretaliation.MentionRetaliationSettings
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import t.mma.utils.HLog
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun mentionRetaliationAiValidationError(baseUrl: String, model: String): String? {
    val uri = runCatching { URI(baseUrl.trim()) }.getOrNull()
    if (uri == null || uri.scheme?.lowercase() !in setOf("http", "https") ||
        uri.host.isNullOrBlank() || uri.port !in -1..65535 ||
        uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null
    ) {
        return "AI API 地址请填写完整的 HTTP(S) 地址，例如 https://api.example.com/v1"
    }
    if (model.isBlank()) return "请填写 AI 模型"
    return null
}

@Composable
internal fun MentionRetaliationMiuixPage(
    context: Context,
    provider: FeatureSettingsProvider,
    onBack: () -> Unit
) {
    val prefs = remember(context) { HchatStorage.preferences(context, MentionRetaliationSettings.PREFS) }
    var enabled by remember(prefs) { mutableStateOf(prefs.getBoolean(MentionRetaliationSettings.ENABLE, false)) }
    var replyText by remember(prefs) {
        mutableStateOf(prefs.getString(MentionRetaliationSettings.REPLY_TEXT,
            MentionRetaliationSettings.DEFAULT_REPLY_TEXT).orEmpty())
    }
    var aiEnabled by remember(prefs) { mutableStateOf(prefs.getBoolean(MentionRetaliationSettings.AI_ENABLE, false)) }
    var aiBaseUrl by remember(prefs) { mutableStateOf(prefs.getString(MentionRetaliationSettings.AI_BASE_URL, "").orEmpty()) }
    var aiApiKey by remember(prefs) { mutableStateOf(prefs.getString(MentionRetaliationSettings.AI_API_KEY, "").orEmpty()) }
    var aiModel by remember(prefs) { mutableStateOf(prefs.getString(MentionRetaliationSettings.AI_MODEL, "").orEmpty()) }
    var aiPrompt by remember(prefs) {
        mutableStateOf(prefs.getString(MentionRetaliationSettings.AI_PROMPT,
            MentionRetaliationSettings.DEFAULT_AI_PROMPT).orEmpty())
    }
    var hiddenAt by remember(prefs) { mutableStateOf(prefs.getBoolean(MentionRetaliationSettings.HIDDEN_AT, false)) }
    var excludedGroups by remember(prefs) {
        mutableStateOf(prefs.getStringSet(MentionRetaliationSettings.EXCLUDED_GROUPS, emptySet()).orEmpty().toSet())
    }
    var excludedFriends by remember(prefs) {
        mutableStateOf(prefs.getStringSet(MentionRetaliationSettings.EXCLUDED_FRIENDS, emptySet()).orEmpty().toSet())
    }
    var showApiKey by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf<ContactPickerRequest?>(null) }
    // Keep this state outside the route so returning from either picker retains the scroll position.
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

    fun persist(editor: SharedPreferences.Editor): Boolean {
        return try {
            editor.commit().also { saved ->
                if (!saved) Toast.makeText(context, "保存失败，请重试", Toast.LENGTH_SHORT).show()
            }
        } catch (error: Throwable) {
            HLog.e("[Hchat:MentionRetaliation] 保存设置失败", error)
            Toast.makeText(context, "保存失败，请重试", Toast.LENGTH_SHORT).show()
            false
        }
    }

    fun saveTextSettings() {
        if (aiEnabled) {
            mentionRetaliationAiValidationError(aiBaseUrl, aiModel)?.let { error ->
                Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
                return
            }
        }
        val normalizedReply = replyText.trim().ifEmpty { MentionRetaliationSettings.DEFAULT_REPLY_TEXT }
        val normalizedPrompt = aiPrompt.trim().ifEmpty { MentionRetaliationSettings.DEFAULT_AI_PROMPT }
        if (persist(prefs.edit()
                .putString(MentionRetaliationSettings.REPLY_TEXT, normalizedReply)
                .putString(MentionRetaliationSettings.AI_BASE_URL, aiBaseUrl.trim())
                .putString(MentionRetaliationSettings.AI_API_KEY, aiApiKey.trim())
                .putString(MentionRetaliationSettings.AI_MODEL, aiModel.trim())
                .putString(MentionRetaliationSettings.AI_PROMPT, normalizedPrompt))) {
            replyText = normalizedReply
            aiBaseUrl = aiBaseUrl.trim()
            aiApiKey = aiApiKey.trim()
            aiModel = aiModel.trim()
            aiPrompt = normalizedPrompt
            Toast.makeText(context, "设置已保存", Toast.LENGTH_SHORT).show()
        }
    }

    fun openPicker(groups: Boolean) {
        picker = ContactPickerRequest(
            title = if (groups) "排除群聊" else "排除好友",
            mode = if (groups) ContactPickerMode.GROUPS else ContactPickerMode.FRIENDS,
            multiSelect = true,
            existingValue = formatIds(if (groups) excludedGroups else excludedFriends),
            onValue = {},
            enableLabels = !groups
        )
    }

    SettingsRouteTransition(
        targetState = picker,
        label = "MentionRetaliationContacts",
        depthOf = { if (it == null) 0 else 1 }
    ) { request ->
        if (request != null) {
            ContactPickerPage(
                context = context,
                request = request,
                onBack = { picker = null },
                onConfirm = { selected ->
                    val ids = selected.map { it.id }.toSet()
                    val groups = request.mode == ContactPickerMode.GROUPS
                    val key = if (groups) MentionRetaliationSettings.EXCLUDED_GROUPS
                        else MentionRetaliationSettings.EXCLUDED_FRIENDS
                    if (persist(prefs.edit().putStringSet(key, ids))) {
                        if (groups) excludedGroups = ids else excludedFriends = ids
                        // Saving is explicit and keeps the picker open; only Back returns to settings.
                        Toast.makeText(context, "选择已保存，点击返回继续设置", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        } else {
            PageScaffold(
                title = provider.title(),
                largeTitle = provider.title(),
                scrollBehavior = scrollBehavior,
                onBack = onBack,
                bottomBar = {
                    if (enabled) {
                        BottomActionBar(
                            primaryText = "保存设置",
                            onPrimaryClick = ::saveTextSettings,
                            secondaryText = "返回",
                            onSecondaryClick = onBack
                        )
                    } else {
                        BottomActionBar("返回", onBack)
                    }
                }
            ) { padding ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
                    state = listState,
                    contentPadding = PaddingValues(
                        top = padding.calculateTopPadding() + 8.dp,
                        bottom = padding.calculateBottomPadding() + 12.dp
                    )
                ) {
                    item { SmallTitle(text = "功能开关") }
                    item {
                        SettingsCard {
                            SwitchRow(enabled, "恶意艾特反击", "收到群聊中针对自己的艾特后自动回复；开关立即生效") { checked ->
                                if (persist(prefs.edit().putBoolean(MentionRetaliationSettings.ENABLE, checked))) {
                                    enabled = checked
                                    if (!checked) showApiKey = false
                                }
                            }
                        }
                    }
                    if (enabled) {
                        item { SmallTitle(text = "回复设置") }
                        item {
                            SettingsCard {
                                InputRow(
                                    title = "固定回复内容",
                                    summary = "AI 关闭或生成失败时使用；留空保存恢复默认内容，修改后点击保存设置",
                                    value = replyText,
                                    minLines = 2,
                                    onValueChange = { replyText = it }
                                )
                                InsetDivider()
                                SwitchRow(aiEnabled, "启用 AI 回复", "使用独立配置的 OpenAI 兼容接口生成回复；开关立即生效") { checked ->
                                    if (persist(prefs.edit().putBoolean(MentionRetaliationSettings.AI_ENABLE, checked))) {
                                        aiEnabled = checked
                                        if (!checked) showApiKey = false
                                    }
                                }
                            }
                        }
                        if (aiEnabled) {
                            item { SmallTitle(text = "AI 配置 · OpenAI 兼容") }
                            item {
                                SettingsCard {
                                    InputRow("AI API 地址", "独立配置，支持站点根地址、/v1 或完整 /chat/completions 地址；修改后保存", aiBaseUrl) {
                                        aiBaseUrl = it
                                    }
                                    InsetDivider()
                                    MentionRetaliationApiKeyRow(aiApiKey, showApiKey) { aiApiKey = it }
                                    SwitchRow(showApiKey, "显示 API 密钥", "仅控制本页密钥显示") { showApiKey = it }
                                    InsetDivider()
                                    InputRow("AI 模型", "填写此接口提供的模型名称；修改后保存", aiModel) { aiModel = it }
                                    InsetDivider()
                                    InputRow(
                                        title = "AI 提示词",
                                        summary = "独立控制回复风格；留空保存恢复默认提示词",
                                        value = aiPrompt,
                                        minLines = 3,
                                        onValueChange = { aiPrompt = it }
                                    )
                                }
                            }
                        }
                        item { SmallTitle(text = "运行设置") }
                        item {
                            SettingsCard {
                                SwitchRow(hiddenAt, "隐藏艾特", "仅本功能自动回复隐藏艾特对方，手动发送消息与全局艾特设置保持原样") { checked ->
                                    if (persist(prefs.edit().putBoolean(MentionRetaliationSettings.HIDDEN_AT, checked))) {
                                        hiddenAt = checked
                                    }
                                }
                            }
                        }
                        item { SmallTitle(text = "排除名单") }
                        item {
                            SettingsCard {
                                ActionRow("排除群聊", if (excludedGroups.isEmpty()) "未排除群聊" else "已排除 ${excludedGroups.size} 个群聊") {
                                    openPicker(groups = true)
                                }
                                InsetDivider()
                                ActionRow("排除好友", if (excludedFriends.isEmpty()) "未排除好友；选择后忽略这些好友在群内的艾特" else "已排除 ${excludedFriends.size} 位好友的群内艾特") {
                                    openPicker(groups = false)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MentionRetaliationApiKeyRow(value: String, visible: Boolean, onValueChange: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(text = "AI API 密钥", color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
        Text(text = "仅用于此功能；接口无需密钥时可留空，修改后保存", color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 12.sp)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 14.sp),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(10.dp))
                .background(MiuixTheme.colorScheme.secondaryVariant).padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}
