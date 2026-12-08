package t.mma.ui.miuix

import android.content.Context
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
import t.mma.hooks.items.quoteai.QuoteAiConfig
import t.mma.hooks.items.quoteai.QuoteAiSettings
import t.mma.preferences.HchatStorage
import t.mma.ui.FeatureSettingsProvider
import t.mma.utils.HLog
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val quoteAiProtocols = listOf(
    PopupChoice("OpenAI 兼容聊天", "openai_chat"),
    PopupChoice("OpenAI Responses", "openai_responses"),
    PopupChoice("Anthropic", "anthropic"),
    PopupChoice("Gemini", "gemini")
)

private val quoteAiImageProtocols = listOf(
    PopupChoice("OpenAI 图片编辑", "openai_images"),
    PopupChoice("Gemini 图片编辑", "gemini")
)

/** Validate the whole draft before replacing the active connection settings. */
internal fun quoteAiSettingsValidationError(
    keyword: String,
    config: QuoteAiConfig,
    timeoutText: String
): String? {
    val trigger = keyword.trim()
    if (trigger.isEmpty() || trigger.any { it.isWhitespace() }) {
        return "触发关键词请填写为一段连续文字，例如 #豆包"
    }
    val address = config.baseUrl.trim()
    val uri = runCatching { URI(address) }.getOrNull()
    if (uri == null || uri.scheme?.lowercase() !in setOf("https", "http") ||
        uri.host.isNullOrBlank() || uri.port !in -1..65535 || uri.rawUserInfo != null || uri.rawFragment != null) {
        return "站点请填写完整的 HTTP(S) 地址，例如 https://api.example.com/v1"
    }
    if (config.apiKey.isBlank()) return "请填写 API 密钥"
    if (config.protocol !in quoteAiProtocols.map { it.value }) return "请选择支持的聊天协议"
    if (config.model.isBlank()) return "请填写聊天模型"
    if (config.imageProtocol !in quoteAiImageProtocols.map { it.value }) return "请选择支持的图片协议"
    val seconds = timeoutText.trim().toIntOrNull()
    if (seconds == null || seconds !in 1..900) return "请求超时请填写 1–900 秒的整数"
    return null
}

@Composable
internal fun QuoteAiMiuixPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
    val prefs = remember(context) { HchatStorage.preferences(context, QuoteAiSettings.PREFS_NAME) }
    var enabled by remember(context) { mutableStateOf(QuoteAiSettings.isEnabled(context)) }
    var keyword by remember(context) { mutableStateOf(QuoteAiSettings.keyword(context)) }
    var config by remember(context) { mutableStateOf(QuoteAiSettings.load(context)) }
    var timeoutText by remember(context) { mutableStateOf(config.timeoutSeconds.toString()) }
    var keyVisible by remember(context) { mutableStateOf(false) }
    var validationError by remember(context) { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()

    fun saveDraft() {
        val draft = config.copy(
            baseUrl = config.baseUrl.trim(),
            apiKey = config.apiKey.trim(),
            model = config.model.trim(),
            imageModel = config.imageModel.trim(),
            timeoutSeconds = timeoutText.trim().toIntOrNull() ?: config.timeoutSeconds
        )
        val error = quoteAiSettingsValidationError(keyword, draft, timeoutText)
        validationError = error
        if (error != null) {
            Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            QuoteAiSettings.save(context, draft)
            check(prefs.edit().putString(QuoteAiSettings.KEY_KEYWORD, keyword.trim()).commit())
            check(QuoteAiSettings.load(context) == draft && QuoteAiSettings.keyword(context) == keyword.trim())
            config = draft
            keyword = keyword.trim()
            timeoutText = draft.timeoutSeconds.toString()
            Toast.makeText(context, "设置已保存，下次引用提问生效", Toast.LENGTH_SHORT).show()
        } catch (error: Throwable) {
            HLog.e("[Hchat:QuoteAi] 保存设置失败", error)
            validationError = "保存失败，请重试"
            Toast.makeText(context, validationError, Toast.LENGTH_SHORT).show()
        }
    }

    PageScaffold(
        title = provider.title(),
        largeTitle = provider.title(),
        scrollBehavior = scrollBehavior,
        bottomBar = {
            if (enabled) BottomActionBar("保存设置", ::saveDraft, "返回", onBack)
            else BottomActionBar("返回", onBack)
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
                    SwitchRow(
                        checked = enabled,
                        title = "引用问 AI",
                        summary = "引用消息后发送 ${QuoteAiSettings.keyword(context)} 问题/改图要求；开关立即生效"
                    ) { checked ->
                        try {
                            check(prefs.edit().putBoolean(QuoteAiSettings.KEY_ENABLE, checked).commit())
                            enabled = checked
                            if (!checked) keyVisible = false
                        } catch (error: Throwable) {
                            HLog.e("[Hchat:QuoteAi] 保存开关失败", error)
                            Toast.makeText(context, "开关保存失败，请重试", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            if (enabled) {
                item { SmallTitle(text = "触发方式") }
                item {
                    SettingsCard {
                        Column {
                            InputRow(
                                title = "触发关键词",
                                summary = "默认 ${QuoteAiSettings.DEFAULT_KEYWORD}；关键词后留空格，再填写问题或改图要求",
                                value = keyword,
                                onValueChange = { keyword = it; validationError = null }
                            )
                            Text(
                                text = "先引用一条消息，再发送“${keyword.trim().ifBlank { QuoteAiSettings.DEFAULT_KEYWORD }} 请解释这条消息”。引用图片时可提问，也可填写改图要求。",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
                            )
                        }
                    }
                }
                item { SmallTitle(text = "站点与密钥") }
                item {
                    SettingsCard {
                        Column {
                            InputRow(
                                title = "API 站点",
                                summary = "填写服务商的 HTTP(S) 站点或接口地址，聊天与图片共用；按所选协议补全路径",
                                value = config.baseUrl,
                                onValueChange = { config = config.copy(baseUrl = it); validationError = null }
                            )
                            QuoteAiApiKeyRow(
                                value = config.apiKey,
                                visible = keyVisible,
                                onValueChange = { config = config.copy(apiKey = it); validationError = null }
                            )
                            SwitchRow(keyVisible, "显示密钥", "输入时默认隐藏密钥内容") { keyVisible = it }
                        }
                    }
                }
                item { SmallTitle(text = "聊天与识图") }
                item {
                    SettingsCard {
                        Column {
                            PopupChoiceRow(
                                title = "聊天协议",
                                summary = quoteAiProtocols.firstOrNull { it.value == config.protocol }?.label ?: "请选择协议",
                                options = quoteAiProtocols,
                                currentValue = config.protocol,
                                onValueChanged = { config = config.copy(protocol = it); validationError = null }
                            )
                            InputRow(
                                title = "聊天模型",
                                summary = "填写服务商提供的模型 ID；询问图片时使用支持图像输入的模型",
                                value = config.model,
                                onValueChange = { config = config.copy(model = it); validationError = null }
                            )
                            InputRow(
                                title = "系统提示词",
                                summary = "设定回答风格，可留空",
                                value = config.systemPrompt,
                                minLines = 3,
                                onValueChange = { config = config.copy(systemPrompt = it); validationError = null }
                            )
                        }
                    }
                }
                item { SmallTitle(text = "图片编辑") }
                item {
                    SettingsCard {
                        Column {
                            PopupChoiceRow(
                                title = "图片协议",
                                summary = quoteAiImageProtocols.firstOrNull { it.value == config.imageProtocol }?.label ?: "请选择图片协议",
                                options = quoteAiImageProtocols,
                                currentValue = config.imageProtocol,
                                onValueChanged = { config = config.copy(imageProtocol = it); validationError = null }
                            )
                            InputRow(
                                title = "图片模型",
                                summary = "填写支持图片编辑的模型 ID；留空时使用聊天模型",
                                value = config.imageModel,
                                onValueChange = { config = config.copy(imageModel = it); validationError = null }
                            )
                        }
                    }
                }
                item { SmallTitle(text = "请求设置") }
                item {
                    SettingsCard {
                        InputRow(
                            title = "请求超时（秒）",
                            summary = "1–900 秒，默认 120 秒",
                            value = timeoutText,
                            onValueChange = { timeoutText = it; validationError = null }
                        )
                    }
                }
                if (validationError != null) {
                    item {
                        Text(
                            text = validationError.orEmpty(),
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
                        )
                    }
                }
            }
        }
    }
}

/** Keep the existing InputRow spacing and field surface while masking the credential. */
@Composable
private fun QuoteAiApiKeyRow(value: String, visible: Boolean, onValueChange: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(text = "API 密钥", color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
        Text(text = "填写站点提供的密钥", color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 12.sp)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 14.sp),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MiuixTheme.colorScheme.secondaryVariant)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}
