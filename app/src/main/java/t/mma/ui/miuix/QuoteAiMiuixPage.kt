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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import t.mma.hooks.items.quoteai.QuoteAiClient
import t.mma.hooks.items.quoteai.QuoteAiConfig
import t.mma.hooks.items.quoteai.QuoteAiProtocols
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
    PopupChoice("OpenAI Images（生图 / 改图）", "openai_images"),
    PopupChoice("火山方舟 Images（豆包 Seedream）", QuoteAiProtocols.ARK_IMAGES),
    PopupChoice("Gemini 图片", "gemini"),
    PopupChoice("OpenAI Chat 图片", "openai_chat"),
    PopupChoice("OpenAI Responses 图片", "openai_responses")
)

/** Model IDs deliberately stay outside this identity: editing one must retain the model list. */
internal data class QuoteAiConnectionKey(val baseUrl: String, val apiKey: String, val protocol: String)

internal fun quoteAiConnectionKey(config: QuoteAiConfig, image: Boolean) = if (image) {
    QuoteAiConnectionKey(config.imageBaseUrl.trim(), config.imageApiKey.trim(),
        QuoteAiProtocols.imageProtocol(config.imageProtocol, config.imageBaseUrl))
} else {
    QuoteAiConnectionKey(config.baseUrl.trim(), config.apiKey.trim(), config.protocol)
}

internal fun quoteAiConnectionValidationError(config: QuoteAiConfig, image: Boolean, requireModel: Boolean): String? {
    val label = if (image) "图片" else "聊天"
    val key = quoteAiConnectionKey(config, image)
    val uri = runCatching { URI(key.baseUrl) }.getOrNull()
    if (uri == null || uri.scheme?.lowercase() !in setOf("https", "http") ||
        uri.host.isNullOrBlank() || uri.port !in -1..65535 || uri.rawUserInfo != null || uri.rawFragment != null) {
        return "${label}站点请填写完整的 HTTP(S) 地址，例如 https://api.example.com/v1"
    }
    if (key.apiKey.isBlank()) return "请填写${label} API 密钥"
    val protocols = if (image) quoteAiImageProtocols else quoteAiProtocols
    if (key.protocol !in protocols.map { it.value }) return "请选择支持的${label}协议"
    if (requireModel && (if (image) config.imageModel else config.model).isBlank()) return "请填写${label}模型"
    return null
}

/** A text-only setup is valid; a partially entered image setup must be completed independently. */
internal fun quoteAiSettingsValidationError(chatKeyword: String, imageKeyword: String, config: QuoteAiConfig, timeoutText: String): String? {
    QuoteAiSettings.keywordsValidationError(chatKeyword, imageKeyword)?.let { return it }
    quoteAiConnectionValidationError(config, image = false, requireModel = true)?.let { return it }
    if (config.imageBaseUrl.isNotBlank() || config.imageApiKey.isNotBlank() || config.imageModel.isNotBlank()) {
        quoteAiConnectionValidationError(config, image = true, requireModel = true)?.let { return it }
    } else if (config.imageProtocol !in quoteAiImageProtocols.map { it.value }) {
        return "请选择支持的图片协议"
    }
    val seconds = timeoutText.trim().toIntOrNull()
    if (seconds == null || seconds !in 1..900) return "请求超时请填写 1–900 秒的整数"
    return null
}

/** One page-owned request pair per connection; all mutable UI state is written on the UI scope. */
internal class QuoteAiConnectionUiState(initialKey: QuoteAiConnectionKey) {
    var key by mutableStateOf(initialKey)
        private set
    var models by mutableStateOf<List<String>>(emptyList())
        private set
    var modelLoading by mutableStateOf(false)
        private set
    var modelMessage by mutableStateOf("")
        private set
    var testing by mutableStateOf(false)
        private set
    var testMessage by mutableStateOf("")
        private set
    private var active = true
    private var modelVersion = 0L
    private var testVersion = 0L
    private var modelAttempted = false
    private var modelJob: Job? = null
    private var testJob: Job? = null
    private var modelClient: QuoteAiClient? = null
    private var testClient: QuoteAiClient? = null

    fun activate(enabled: Boolean) { active = enabled }

    fun bind(next: QuoteAiConnectionKey) {
        if (key == next) return
        cancelRequests()
        key = next
        models = emptyList()
        modelMessage = ""
        testMessage = ""
        modelAttempted = false
    }

    fun invalidateTest() {
        testVersion++
        testJob?.cancel()
        testClient?.cancel()
        testJob = null
        testClient = null
        testing = false
        testMessage = ""
    }

    fun dispose() {
        active = false
        cancelRequests()
    }

    private fun cancelRequests() {
        modelVersion++
        modelJob?.cancel()
        modelClient?.cancel()
        modelJob = null
        modelClient = null
        modelLoading = false
        invalidateTest()
    }

    fun loadModels(scope: CoroutineScope, config: QuoteAiConfig, image: Boolean, automatic: Boolean = false) {
        val snapshot = quoteAiConnectionKey(config, image)
        if (!active || key != snapshot || modelLoading || (automatic && modelAttempted)) return
        quoteAiConnectionValidationError(config, image, requireModel = false)?.let {
            modelMessage = it
            return
        }
        modelAttempted = true
        val version = ++modelVersion
        val client = QuoteAiClient()
        modelClient = client
        modelLoading = true
        modelMessage = "正在拉取模型…"
        modelJob = scope.launch {
            fun current() = active && key == snapshot && modelVersion == version
            try {
                val fetched = withContext(Dispatchers.IO) { client.fetchModels(config, image) }
                if (current()) {
                    models = fetched.filter { it.isNotBlank() }.distinct()
                    modelMessage = if (models.isEmpty()) "服务未返回模型，可手动填写模型 ID" else "已获取 ${models.size} 个模型，可搜索选择或手动填写 ID"
                }
            } catch (_: CancellationException) {
                // Disposal and a changed connection invalidate this request before cancellation.
            } catch (error: Throwable) {
                if (current()) modelMessage = "拉取失败：${QuoteAiClient.failureReason(error, config)}"
            } finally {
                client.cancel()
                if (current()) {
                    modelLoading = false
                    modelClient = null
                    modelJob = null
                }
            }
        }
    }

    fun testConnection(scope: CoroutineScope, config: QuoteAiConfig, image: Boolean) {
        val snapshot = quoteAiConnectionKey(config, image)
        if (!active || key != snapshot || testing) return
        quoteAiConnectionValidationError(config, image, requireModel = true)?.let {
            testMessage = it
            return
        }
        val version = ++testVersion
        val client = QuoteAiClient()
        testClient = client
        testing = true
        testMessage = "正在测试连接…"
        testJob = scope.launch {
            fun current() = active && key == snapshot && testVersion == version
            try {
                val result = withContext(Dispatchers.IO) { client.testConnection(config, image) }
                if (current()) testMessage = result
            } catch (_: CancellationException) {
                // A cancelled result must never be applied to another connection or draft.
            } catch (error: Throwable) {
                if (current()) testMessage = "连接失败：${QuoteAiClient.failureReason(error, config)}"
            } finally {
                client.cancel()
                if (current()) {
                    testing = false
                    testClient = null
                    testJob = null
                }
            }
        }
    }
}

@Composable
internal fun QuoteAiMiuixPage(context: Context, provider: FeatureSettingsProvider, onBack: () -> Unit) {
    val prefs = remember(context) { HchatStorage.preferences(context, QuoteAiSettings.PREFS_NAME) }
    var enabled by remember(context) { mutableStateOf(QuoteAiSettings.isEnabled(context)) }
    var keyword by remember(context) { mutableStateOf(QuoteAiSettings.keyword(context)) }
    var imageKeyword by remember(context) { mutableStateOf(QuoteAiSettings.imageKeyword(context)) }
    var config by remember(context) { mutableStateOf(QuoteAiSettings.load(context)) }
    var timeoutText by remember(context) { mutableStateOf(config.timeoutSeconds.toString()) }
    var chatKeyVisible by remember(context) { mutableStateOf(false) }
    var imageKeyVisible by remember(context) { mutableStateOf(false) }
    var validationError by remember(context) { mutableStateOf<String?>(null) }
    var pickerImage by remember(context) { mutableStateOf<Boolean?>(null) }
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()
    val scope = rememberCoroutineScope()
    val chat = remember(context) { QuoteAiConnectionUiState(quoteAiConnectionKey(config, false)) }
    val image = remember(context) { QuoteAiConnectionUiState(quoteAiConnectionKey(config, true)) }
    val chatKey = quoteAiConnectionKey(config, false)
    val imageKey = quoteAiConnectionKey(config, true)

    fun updateConfig(next: QuoteAiConfig) {
        chat.bind(quoteAiConnectionKey(next, false))
        image.bind(quoteAiConnectionKey(next, true))
        if (config.model != next.model) chat.invalidateTest()
        if (config.imageModel != next.imageModel) image.invalidateTest()
        config = next
        validationError = null
    }

    fun requestConfig() = config.copy(timeoutSeconds = timeoutText.trim().toIntOrNull()?.takeIf { it in 1..900 } ?: config.timeoutSeconds)

    DisposableEffect(context, enabled) {
        chat.activate(enabled)
        image.activate(enabled)
        onDispose { chat.dispose(); image.dispose() }
    }
    LaunchedEffect(enabled, chatKey) {
        if (enabled && quoteAiConnectionValidationError(config, false, requireModel = false) == null) {
            delay(700)
            chat.loadModels(scope, requestConfig(), image = false, automatic = true)
        }
    }
    LaunchedEffect(enabled, imageKey) {
        if (enabled && quoteAiConnectionValidationError(config, true, requireModel = false) == null) {
            delay(700)
            image.loadModels(scope, requestConfig(), image = true, automatic = true)
        }
    }

    fun saveKeywords(value: String, forImage: Boolean) {
        if (forImage) imageKeyword = value else keyword = value
        validationError = QuoteAiSettings.keywordsValidationError(keyword, imageKeyword)
        if (validationError != null) return
        try {
            QuoteAiSettings.saveKeywords(context, keyword, imageKeyword)
        } catch (error: Throwable) {
            HLog.e("[Hchat:QuoteAi] 保存关键词失败", error)
            validationError = "关键词保存失败，请重试"
            Toast.makeText(context, validationError, Toast.LENGTH_SHORT).show()
        }
    }

    fun saveDraft() {
        val draft = config.copy(
            baseUrl = config.baseUrl.trim(), apiKey = config.apiKey.trim(), model = config.model.trim(),
            imageBaseUrl = config.imageBaseUrl.trim(), imageApiKey = config.imageApiKey.trim(), imageModel = config.imageModel.trim(),
            timeoutSeconds = timeoutText.trim().toIntOrNull() ?: config.timeoutSeconds
        )
        val error = quoteAiSettingsValidationError(keyword, imageKeyword, draft, timeoutText)
        validationError = error
        if (error != null) {
            Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            QuoteAiSettings.save(context, draft)
            QuoteAiSettings.saveKeywords(context, keyword, imageKeyword)
            check(QuoteAiSettings.load(context) == draft && QuoteAiSettings.keyword(context) == keyword.trim() &&
                QuoteAiSettings.imageKeyword(context) == imageKeyword.trim())
            updateConfig(draft)
            keyword = keyword.trim()
            imageKeyword = imageKeyword.trim()
            timeoutText = draft.timeoutSeconds.toString()
            Toast.makeText(context, "设置已保存，下次引用提问生效", Toast.LENGTH_SHORT).show()
        } catch (error: Throwable) {
            HLog.e("[Hchat:QuoteAi] 保存设置失败", error)
            validationError = "保存失败，请重试"
            Toast.makeText(context, validationError, Toast.LENGTH_SHORT).show()
        }
    }

    SettingsRouteTransition(targetState = pickerImage, label = "QuoteAiModelPicker", depthOf = { if (it == null) 0 else 1 }) { route ->
        if (route != null) {
            val state = if (route) image else chat
            QuoteAiModelPickerPage(
                image = route,
                models = state.models,
                currentModel = if (route) config.imageModel else config.model,
                loading = state.modelLoading,
                status = state.modelMessage,
                onReload = { state.loadModels(scope, requestConfig(), route) },
                onSelected = { model -> updateConfig(if (route) config.copy(imageModel = model) else config.copy(model = model)) },
                onBack = { pickerImage = null }
            )
        } else {
            PageScaffold(
                title = provider.title(), largeTitle = provider.title(), scrollBehavior = scrollBehavior, onBack = onBack,
                bottomBar = {
                    if (enabled) BottomActionBar("保存设置", ::saveDraft, "返回", onBack)
                    else BottomActionBar("返回", onBack)
                }
            ) { padding ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
                    state = listState,
                    contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 12.dp)
                ) {
                    item { SmallTitle(text = "功能开关") }
                    item {
                        SettingsCard {
                            SwitchRow(enabled, "引用问 AI", "引用消息后，${QuoteAiSettings.keyword(context)} 用于文字回答/识图，${QuoteAiSettings.imageKeyword(context)} 用于生图/改图；开关立即生效") { checked ->
                                try {
                                    check(prefs.edit().putBoolean(QuoteAiSettings.KEY_ENABLE, checked).commit())
                                    enabled = checked
                                    if (!checked) {
                                        chatKeyVisible = false
                                        imageKeyVisible = false
                                        pickerImage = null
                                        chat.dispose()
                                        image.dispose()
                                    }
                                } catch (error: Throwable) {
                                    HLog.e("[Hchat:QuoteAi] 保存开关失败", error)
                                    Toast.makeText(context, "开关保存失败，请重试", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    if (enabled) {
                        item { QuoteAiModelTitle(image = false) }
                        item {
                            SettingsCard {
                                QuoteAiConnectionCard(
                                    image = false, keyword = keyword, config = config, keyVisible = chatKeyVisible, state = chat,
                                    onKeywordChange = { saveKeywords(it, forImage = false) },
                                    onKeyVisible = { chatKeyVisible = it }, onConfigChange = ::updateConfig,
                                    onSelectModel = { pickerImage = false },
                                    onLoad = { chat.loadModels(scope, requestConfig(), false) },
                                    onTest = { chat.testConnection(scope, requestConfig(), false) }
                                )
                            }
                        }
                        item { QuoteAiModelTitle(image = true) }
                        item {
                            SettingsCard {
                                QuoteAiConnectionCard(
                                    image = true, keyword = imageKeyword, config = config, keyVisible = imageKeyVisible, state = image,
                                    onKeywordChange = { saveKeywords(it, forImage = true) },
                                    onKeyVisible = { imageKeyVisible = it }, onConfigChange = ::updateConfig,
                                    onSelectModel = { pickerImage = true },
                                    onLoad = { image.loadModels(scope, requestConfig(), true) },
                                    onTest = { image.testConnection(scope, requestConfig(), true) }
                                )
                            }
                        }
                        item { SmallTitle(text = "请求设置") }
                        item {
                            SettingsCard {
                                InputRow("系统提示词", "设定聊天回答风格，可留空", config.systemPrompt, minLines = 3) { updateConfig(config.copy(systemPrompt = it)) }
                                InsetDivider()
                                InputRow("请求超时（秒）", "1–900 秒，默认 120 秒", timeoutText) { timeoutText = it; validationError = null }
                                QuoteAiNote("站点、密钥、协议、模型及请求设置为草稿，点击底部“保存设置”后生效。")
                            }
                        }
                        if (validationError != null) {
                            item { Text(text = validationError.orEmpty(), color = MiuixTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuoteAiModelTitle(image: Boolean) {
    val dark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    Text(
        text = if (image) "图片模型设置" else "聊天模型设置",
        color = if (image) {
            if (dark) Color(0xFFFFAB91) else Color(0xFFB53D00)
        } else {
            if (dark) Color(0xFF90CAF9) else Color(0xFF1565C0)
        },
        fontSize = 22.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp)
    )
}

@Composable
private fun QuoteAiConnectionCard(
    image: Boolean,
    keyword: String,
    config: QuoteAiConfig,
    keyVisible: Boolean,
    state: QuoteAiConnectionUiState,
    onKeywordChange: (String) -> Unit,
    onKeyVisible: (Boolean) -> Unit,
    onConfigChange: (QuoteAiConfig) -> Unit,
    onSelectModel: () -> Unit,
    onLoad: () -> Unit,
    onTest: () -> Unit
) {
    val label = if (image) "图片" else "聊天"
    val key = quoteAiConnectionKey(config, image)
    val protocols = if (image) quoteAiImageProtocols else quoteAiProtocols
    val defaultKeyword = if (image) QuoteAiSettings.DEFAULT_IMAGE_KEYWORD else QuoteAiSettings.DEFAULT_KEYWORD
    val trigger = keyword.trim().ifBlank { defaultKeyword }
    Column {
        InputRow("${label}触发关键词", "默认 $defaultKeyword；两组关键词需独立，有效组合立即保存", keyword, onValueChange = onKeywordChange)
        QuoteAiNote(if (image) {
            "引用图片后发送“$trigger 改成水彩画”，默认修改原图；明确要求生成新图或引用文字时生成新图。独立填写图片服务；仅用聊天时可将图片配置全部留空。"
        } else {
            "引用消息后发送“$trigger 请解释这条消息”；引用图片时识图并用文字回答，始终走聊天模型，不自动生图。"
        })
        InsetDivider()
        InputRow("${label} API 站点", "填写此服务的 HTTP(S) 站点或接口地址，按协议补全路径", if (image) config.imageBaseUrl else config.baseUrl) {
            onConfigChange(if (image) config.copy(imageBaseUrl = it) else config.copy(baseUrl = it))
        }
        InsetDivider()
        QuoteAiApiKeyRow("${label} API 密钥", if (image) config.imageApiKey else config.apiKey, keyVisible) {
            onConfigChange(if (image) config.copy(imageApiKey = it) else config.copy(apiKey = it))
        }
        SwitchRow(keyVisible, "显示${label}密钥", "默认隐藏，仅控制本卡片的密钥显示", onCheckedChange = onKeyVisible)
        InsetDivider()
        PopupChoiceRow(
            title = "${label}协议", summary = protocols.firstOrNull { it.value == key.protocol }?.label ?: "请选择协议",
            options = protocols, currentValue = key.protocol,
            onValueChanged = { onConfigChange(if (image) config.copy(imageProtocol = it) else config.copy(protocol = it)) }
        )
        if (image) QuoteAiNote(if (key.protocol == QuoteAiProtocols.ARK_IMAGES) {
            "方舟生图与改图均发送 JSON 到 /images/generations；改图携带引用原图。官方站点自动使用 /api/v3，旧 OpenAI Images 配置自动兼容；完整接口或网关前缀也可填写。"
        } else {
            "方舟 / 豆包 Seedream 服务请选择“火山方舟 Images”；OpenAI 原生改图使用 multipart /images/edits，两种协议分别处理。"
        })
        InsetDivider()
        InputRow("${label}模型", if (image) "填写图片服务模型 ID，需支持所选协议的生图或改图能力" else "可手动填写模型 ID；询问图片时需支持图像输入", if (image) config.imageModel else config.model) {
            onConfigChange(if (image) config.copy(imageModel = it) else config.copy(model = it))
        }
        ActionRow("选择${label}模型", "从已拉取的 ${state.models.size} 个模型中搜索选择；选择保留为草稿", onSelectModel)
        InsetDivider()
        ActionRow("拉取${label}模型", state.modelMessage.ifBlank { "站点、密钥与协议有效后自动拉取；点击可再次拉取" }, onLoad)
        InsetDivider()
        ActionRow("测试${label}连接", "${label}连接：" + state.testMessage.ifBlank { "按当前草稿检查模型列表与所选模型" }, onTest)
        if (image) QuoteAiNote("测试连接只检查服务和模型可用性；生图、改图能力请根据服务商说明选择。")
    }
}

@Composable
private fun QuoteAiModelPickerPage(
    image: Boolean,
    models: List<String>,
    currentModel: String,
    loading: Boolean,
    status: String,
    onReload: () -> Unit,
    onSelected: (String) -> Unit,
    onBack: () -> Unit
) {
    val label = if (image) "图片" else "聊天"
    var query by remember(image) { mutableStateOf("") }
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()
    val visible = remember(models, query) { models.filter { it.contains(query.trim(), ignoreCase = true) } }
    PageScaffold(
        title = "${label}模型选择", largeTitle = "${label}模型选择", scrollBehavior = scrollBehavior, onBack = onBack,
        bottomBar = { BottomActionBar("返回设置", onBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection), state = listState,
            contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 12.dp)
        ) {
            item {
                SettingsCard {
                    InputRow("${label}模型", "允许手动填写模型 ID；选择后点击返回，再保存设置", currentModel, onValueChange = onSelected)
                    InsetDivider()
                    ActionRow("拉取${label}模型", if (loading) "正在拉取模型…" else status.ifBlank { "点击拉取模型列表" }, onReload)
                    InsetDivider()
                    InputRow("搜索模型", "按模型 ID 搜索", query) { query = it }
                }
            }
            item { SmallTitle(text = "${label}模型（${visible.size}）") }
            if (visible.isEmpty()) {
                item { SettingsCard { QuoteAiNote(if (models.isEmpty()) "可先拉取模型，也可在上方手动填写 ID。" else "没有匹配的模型，可修改搜索或手动填写 ID。") } }
            }
            visible.forEach { model ->
                item(key = model) {
                    SettingsCard {
                        ActionRow(model, if (model == currentModel) "已选择" else "点击选择") { onSelected(model) }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuoteAiNote(text: String) {
    Text(text = text, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 12.sp,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 14.dp))
}

/** Keep InputRow spacing and themed surfaces while masking each credential independently. */
@Composable
private fun QuoteAiApiKeyRow(title: String, value: String, visible: Boolean, onValueChange: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(text = title, color = MiuixTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
        Text(text = "填写此站点提供的密钥", color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 12.sp)
        BasicTextField(
            value = value, onValueChange = onValueChange, singleLine = true,
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            textStyle = TextStyle(color = MiuixTheme.colorScheme.onSurface, fontSize = 14.sp),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(10.dp))
                .background(MiuixTheme.colorScheme.secondaryVariant).padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}
