package t.mma.ui.miuix

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ColorFilter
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
import t.mma.hooks.items.quoteai.QuoteAiFiles
import t.mma.hooks.items.quoteai.QuoteAiPreset
import t.mma.hooks.items.quoteai.QuoteAiPresetState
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

private data class QuoteAiModelRoute(val image: Boolean, val epoch: Long)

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

    fun activate(enabled: Boolean) {
        if (active == enabled) return
        active = enabled
        if (!enabled) {
            // A suspended in-flight fetch may retry when the same draft is resumed.
            if (modelLoading) modelAttempted = false
            cancelRequests()
        }
    }

    fun bind(next: QuoteAiConnectionKey) {
        if (key == next) return
        cancelRequests()
        key = next
        models = emptyList()
        modelMessage = ""
        testMessage = ""
        modelAttempted = false
    }

    fun reset(next: QuoteAiConnectionKey) {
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
        activate(false)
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
    var longPressEnabled by remember(context) { mutableStateOf(QuoteAiSettings.longPressEnabled(context)) }
    val xiaoweiSupported = remember(context) { runCatching {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo("com.tencent.mm", 0)
        @Suppress("DEPRECATION")
        info.versionName == "8.0.80" && info.versionCode == 3220
    }.getOrDefault(false) }
    var xiaoweiTakeover by remember(context) {
        mutableStateOf(xiaoweiSupported && QuoteAiSettings.isXiaoweiTakeover(context))
    }
    var savedXiaoweiKeyword by remember(context) { mutableStateOf(QuoteAiSettings.xiaoweiKeyword(context)) }
    var xiaoweiKeyword by remember(context) { mutableStateOf(savedXiaoweiKeyword) }
    // In native mode even reading legacy model settings can migrate them. Defer ALL model
    // and keyword initialization until this page actually resumes the external-model mode.
    val initialPresets = remember(context) {
        if (xiaoweiTakeover) null else runCatching { QuoteAiSettings.loadPresets(context) }
    }
    var modelInitialized by remember(context) { mutableStateOf(initialPresets != null) }
    var keyword by remember(context) { mutableStateOf(if (initialPresets == null) "" else QuoteAiSettings.keyword(context)) }
    var imageKeyword by remember(context) { mutableStateOf(if (initialPresets == null) "" else QuoteAiSettings.imageKeyword(context)) }
    var config by remember(context) { mutableStateOf(if (initialPresets == null) QuoteAiConfig() else QuoteAiSettings.load(context)) }
    var timeoutText by remember(context) { mutableStateOf(config.timeoutSeconds.toString()) }
    var chatKeyVisible by remember(context) { mutableStateOf(false) }
    var imageKeyVisible by remember(context) { mutableStateOf(false) }
    var validationError by remember(context) { mutableStateOf(if (initialPresets?.isFailure == true) "方案读取失败，原配置已保留，请重试" else null) }
    var pickerImage by remember(context) { mutableStateOf<QuoteAiModelRoute?>(null) }
    var presetEpoch by remember(context) { mutableStateOf(0L) }
    var presetState by remember(context) { mutableStateOf(initialPresets?.getOrNull() ?: QuoteAiPresetState(emptyList(), null)) }
    var presetsReady by remember(context) { mutableStateOf(initialPresets?.isSuccess == true) }
    var editingPresetId by remember(context) { mutableStateOf(presetState.activeId) }
    var presetName by remember(context) { mutableStateOf(presetState.presets.firstOrNull { it.id == presetState.activeId }?.name ?: "方案 1") }
    var deletePreset by remember(context) { mutableStateOf<QuoteAiPreset?>(null) }
    var cacheBusy by remember(context) { mutableStateOf(false) }
    var cacheMessage by remember(context) { mutableStateOf("正在读取缓存…") }
    var clearCacheConfirm by remember(context) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scrollBehavior = MiuixScrollBehavior()
    val scope = rememberCoroutineScope()
    val chat = remember(context) { QuoteAiConnectionUiState(quoteAiConnectionKey(config, false)) }
    val image = remember(context) { QuoteAiConnectionUiState(quoteAiConnectionKey(config, true)) }
    val chatKey = quoteAiConnectionKey(config, false)
    val imageKey = quoteAiConnectionKey(config, true)
    val modelConnectionsEnabled = enabled && !xiaoweiTakeover && presetsReady
    val modelUiEpoch = presetEpoch
    fun modelUiCurrent() = enabled && !xiaoweiTakeover && modelUiEpoch == presetEpoch
    fun modelUiActive() = modelUiCurrent() && presetsReady

    // Read current state in callbacks so shutdown cancels clients before recomposition.
    fun syncConnectionActivity() {
        val active = enabled && !xiaoweiTakeover && presetsReady
        chat.activate(active); image.activate(active)
    }

    fun updateConfig(next: QuoteAiConfig) {
        if (!enabled || xiaoweiTakeover) return
        chat.bind(quoteAiConnectionKey(next, false))
        image.bind(quoteAiConnectionKey(next, true))
        if (config.model != next.model) chat.invalidateTest()
        if (config.imageModel != next.imageModel) image.invalidateTest()
        config = next
        validationError = null
    }

    fun requestConfig() = config.copy(timeoutSeconds = timeoutText.trim().toIntOrNull()?.takeIf { it in 1..900 } ?: config.timeoutSeconds)

    fun applyPresetState(next: QuoteAiPresetState) {
        presetEpoch++
        presetState = next
        editingPresetId = next.activeId
        val active = next.presets.firstOrNull { it.id == next.activeId }
        // Cancel even equal-connection requests: results from the retired plan stay retired.
        val nextConfig = active?.config ?: QuoteAiSettings.load(context)
        chat.reset(quoteAiConnectionKey(nextConfig, false)); image.reset(quoteAiConnectionKey(nextConfig, true))
        syncConnectionActivity()
        updateConfig(nextConfig)
        timeoutText = config.timeoutSeconds.toString()
        presetName = active?.name ?: "方案 ${next.presets.size + 1}"
        chatKeyVisible = false; imageKeyVisible = false; pickerImage = null
    }

    fun loadPresets() {
        if (!enabled || xiaoweiTakeover) return
        try {
            applyPresetState(QuoteAiSettings.loadPresets(context))
            if (!modelInitialized) {
                keyword = QuoteAiSettings.keyword(context)
                imageKeyword = QuoteAiSettings.imageKeyword(context)
                modelInitialized = true
            }
            presetsReady = true
        } catch (error: Throwable) {
            HLog.e("[Hchat:QuoteAi] 读取方案失败")
            presetsReady = false
            validationError = "方案读取失败，原配置已保留，请重试"
        }
        syncConnectionActivity()
    }

    fun selectPreset(preset: QuoteAiPreset) {
        if (!enabled || xiaoweiTakeover || !presetsReady) return
        try {
            applyPresetState(QuoteAiSettings.selectPreset(context, preset.id))
            Toast.makeText(context, "已切换方案：${preset.name}", Toast.LENGTH_SHORT).show()
        } catch (error: Throwable) {
            HLog.e("[Hchat:QuoteAi] 切换方案失败")
            validationError = "切换失败，原方案保持，请重试"
        }
    }

    fun removePreset(preset: QuoteAiPreset) {
        if (!enabled || xiaoweiTakeover || !presetsReady) return
        try {
            val next = QuoteAiSettings.deletePreset(context, preset.id)
            if (presetState.activeId == preset.id) applyPresetState(next) else presetState = next
            Toast.makeText(context, "方案已整套删除", Toast.LENGTH_SHORT).show()
        } catch (error: Throwable) {
            HLog.e("[Hchat:QuoteAi] 删除方案失败")
            validationError = "删除失败，请重试"
        }
    }

    fun refreshCache(clear: Boolean) {
        if (cacheBusy) return
        cacheBusy = true
        scope.launch {
            try {
                val (info, result) = withContext(Dispatchers.IO) {
                    val result = if (clear) QuoteAiFiles.clearCache(context) else null
                    QuoteAiFiles.cacheInfo(context) to result
                }
                cacheMessage = quoteAiCacheSummary(info)
                if (result != null) {
                    Toast.makeText(context, quoteAiCacheClearFeedback(result, info), Toast.LENGTH_SHORT).show()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                HLog.e("[Hchat:QuoteAi] 缓存操作失败", error)
                cacheMessage = "缓存操作失败，请重试"
            } finally {
                cacheBusy = false
            }
        }
    }

    LaunchedEffect(context) { refreshCache(clear = false) }

    DisposableEffect(context, modelConnectionsEnabled) {
        chat.activate(modelConnectionsEnabled)
        image.activate(modelConnectionsEnabled)
        onDispose { chat.dispose(); image.dispose() }
    }
    LaunchedEffect(modelConnectionsEnabled, chatKey, presetEpoch) {
        if (modelConnectionsEnabled && quoteAiConnectionValidationError(config, false, requireModel = false) == null) {
            delay(700)
            chat.loadModels(scope, requestConfig(), image = false, automatic = true)
        }
    }
    LaunchedEffect(modelConnectionsEnabled, imageKey, presetEpoch) {
        if (modelConnectionsEnabled && quoteAiConnectionValidationError(config, true, requireModel = false) == null) {
            delay(700)
            image.loadModels(scope, requestConfig(), image = true, automatic = true)
        }
    }

    fun saveKeywords(value: String, forImage: Boolean) {
        if (!enabled || xiaoweiTakeover) return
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
        if (!enabled || xiaoweiTakeover) return
        if (!presetsReady) {
            validationError = "请先重试读取方案，原配置保持"
            return
        }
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
        if (presetName.trim().isBlank() || presetName.trim().length > 40) {
            validationError = "方案名称请填写 1–40 个字符"
            return
        }
        if (editingPresetId == null && presetState.presets.size >= QuoteAiSettings.MAX_PRESETS) {
            validationError = "最多保存五套方案，请先删除一套"
            return
        }
        try {
            QuoteAiSettings.saveKeywords(context, keyword, imageKeyword)
            presetState = QuoteAiSettings.savePreset(context, editingPresetId, presetName.trim(), draft)
            editingPresetId = presetState.activeId
            presetName = presetState.presets.first { it.id == presetState.activeId }.name
            check(QuoteAiSettings.load(context) == draft)
            updateConfig(draft)
            timeoutText = draft.timeoutSeconds.toString()
            check(QuoteAiSettings.keyword(context) == keyword.trim() && QuoteAiSettings.imageKeyword(context) == imageKeyword.trim())
            keyword = keyword.trim()
            imageKeyword = imageKeyword.trim()
            Toast.makeText(context, "设置已保存，下次提问生效", Toast.LENGTH_SHORT).show()
        } catch (error: Throwable) {
            HLog.e("[Hchat:QuoteAi] 保存设置失败")
            validationError = "保存失败，请重试"
            Toast.makeText(context, validationError, Toast.LENGTH_SHORT).show()
        }
    }

    SettingsRouteTransition(targetState = pickerImage, label = "QuoteAiModelPicker", depthOf = { if (it == null) 0 else 1 }) { route ->
        if (route != null && modelConnectionsEnabled) {
            val state = if (route.image) image else chat
            QuoteAiModelPickerPage(
                image = route.image,
                models = state.models,
                currentModel = if (route.image) config.imageModel else config.model,
                loading = state.modelLoading,
                status = state.modelMessage,
                onReload = { if (enabled && !xiaoweiTakeover && presetsReady && route.epoch == presetEpoch && pickerImage == route) state.loadModels(scope, requestConfig(), route.image) },
                onSelected = { model ->
                    if (enabled && !xiaoweiTakeover && presetsReady && route.epoch == presetEpoch && pickerImage == route) {
                        updateConfig(if (route.image) config.copy(imageModel = model) else config.copy(model = model))
                    }
                },
                onBack = { if (pickerImage == route) pickerImage = null }
            )
        } else {
            PageScaffold(
                title = provider.title(), largeTitle = provider.title(), scrollBehavior = scrollBehavior, onBack = onBack,
                bottomBar = {
                    if (enabled && !xiaoweiTakeover) BottomActionBar("保存设置", { if (modelUiCurrent()) saveDraft() }, "返回", onBack)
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
                            SwitchRow(enabled, "引用问 AI",
                                if (xiaoweiTakeover) "引用内容后发送 $savedXiaoweiKeyword+问题或图片要求；任务保留在本模块面板，后台回答接口正在适配；长按问豆包仍使用已保存模型"
                                else if (!modelInitialized) "模型方案尚未载入，请先重试读取方案；原配置保持，长按问豆包独立使用已保存模型"
                                else "引用消息后，${QuoteAiSettings.keyword(context)} 用于文字回答/识图，${QuoteAiSettings.imageKeyword(context)} 用于生图/改图；开关立即生效") { checked ->
                                try {
                                    check(prefs.edit().putBoolean(QuoteAiSettings.KEY_ENABLE, checked).commit())
                                    enabled = checked
                                    xiaoweiKeyword = savedXiaoweiKeyword
                                    if (xiaoweiTakeover) validationError = null
                                    syncConnectionActivity()
                                    if (!checked) {
                                        presetEpoch++
                                        chatKeyVisible = false
                                        imageKeyVisible = false
                                        pickerImage = null
                                        deletePreset = null
                                    }
                                } catch (error: Throwable) {
                                    HLog.e("[Hchat:QuoteAi] 保存开关失败", error)
                                    Toast.makeText(context, "开关保存失败，请重试", Toast.LENGTH_SHORT).show()
                                }
                            }
                            if (enabled) {
                                InsetDivider()
                                SwitchRow(longPressEnabled, "长按问豆包",
                                    "长按文字、图片或表情，点“问豆包”后输入问题或要求，不用发关键词。" +
                                        "独立使用当前方案的已保存模型：提问、识图用聊天模型，改图、生图用图片模型；与小微接管开关互不影响。") { checked ->
                                    if (!enabled) return@SwitchRow
                                    try {
                                        QuoteAiSettings.setLongPressEnabled(context, checked)
                                        longPressEnabled = checked
                                    } catch (error: Exception) {
                                        HLog.e("[Hchat:QuoteAi] 保存长按问豆包开关失败")
                                        Toast.makeText(context, "长按问豆包开关保存失败，请重试", Toast.LENGTH_SHORT).show()
                                    }
                                }
                                if (xiaoweiSupported) {
                                    InsetDivider()
                                    SwitchRow(xiaoweiTakeover, "小微接管（实验）",
                                        "仅微信 8.0.80 / 3220；使用下方自定义指令发起引用提问。通过微信小微后台处理引用文字或图片，结果在本地预览，确认后发送。开启后暂停引用模型方案与关键词，保留已保存配置和本页草稿；关闭恢复。长按问豆包仍独立使用已保存模型。") { checked ->
                                        if (!enabled) return@SwitchRow
                                        try {
                                            QuoteAiSettings.setXiaoweiTakeover(context, checked)
                                            xiaoweiTakeover = checked
                                            xiaoweiKeyword = savedXiaoweiKeyword
                                            presetEpoch++
                                            // Invalidate network ownership before recomposition; a same-key
                                            // off/on cycle must not revive a retired fetch, test or picker.
                                            syncConnectionActivity()
                                            pickerImage = null
                                            deletePreset = null
                                            chatKeyVisible = false; imageKeyVisible = false
                                            validationError = null
                                            if (!checked && !modelInitialized) loadPresets()
                                        } catch (error: Exception) {
                                            HLog.e("[Hchat:QuoteAi] 保存小微接管开关失败")
                                            Toast.makeText(context, "小微接管开关保存失败，请重试", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                    if (xiaoweiTakeover) {
                                        InsetDivider()
                                        val nativeInputEpoch = presetEpoch
                                        InputRow("小微触发指令", "当前生效：$savedXiaoweiKeyword；引用文字、图片或表情后发送 $savedXiaoweiKeyword+问题或要求；支持直接接正文，有效修改立即保存", xiaoweiKeyword) { value ->
                                            if (enabled && xiaoweiTakeover && nativeInputEpoch == presetEpoch) {
                                                xiaoweiKeyword = value
                                                validationError = QuoteAiSettings.xiaoweiKeywordValidationError(value)
                                                if (validationError == null) {
                                                    try {
                                                        QuoteAiSettings.saveXiaoweiKeyword(context, value)
                                                        savedXiaoweiKeyword = value.trim()
                                                    } catch (error: Exception) {
                                                        HLog.e("[Hchat:QuoteAi] 保存小微指令失败", error)
                                                        validationError = "小微指令保存失败，请重试"
                                                        Toast.makeText(context, validationError, Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (enabled && !xiaoweiTakeover) {
                        item { SmallTitle(text = "模型方案（${presetState.presets.size} / ${QuoteAiSettings.MAX_PRESETS}）") }
                        item {
                            SettingsCard {
                                QuoteAiNote("每套保存聊天与图片连接、系统提示词、超时和去水印设置；开关与触发关键词全局共用。切换使用已保存内容，当前未保存的修改会被替换。")
                                if (!presetsReady) {
                                    ActionRow("重试读取方案", "读取失败时保留原始配置，点击重试", { if (modelUiCurrent()) loadPresets() })
                                } else {
                                    presetState.presets.forEach { preset ->
                                        QuoteAiPresetRow(preset, preset.id == presetState.activeId,
                                            onSelect = { if (modelUiActive()) selectPreset(preset) }, onDelete = { if (modelUiActive()) deletePreset = preset })
                                        InsetDivider()
                                    }
                                    if (presetState.presets.isEmpty()) QuoteAiNote("暂无保存方案，填写连接并保存即可建立第一套。")
                                    InputRow("方案名称", "当前编辑的方案；最多五套，名称 1–40 字", presetName) { if (modelUiActive()) { presetName = it; validationError = null } }
                                    ActionRow("另存为新方案", if (presetState.presets.size < QuoteAiSettings.MAX_PRESETS) {
                                        "复制当前草稿，修改名称后点底部保存；原方案保留"
                                    } else "已满五套，先用删除图标删除一套") {
                                        if (!modelUiActive()) return@ActionRow
                                        if (presetState.presets.size >= QuoteAiSettings.MAX_PRESETS) {
                                            validationError = "最多保存五套方案，请先删除一套"
                                        } else {
                                            editingPresetId = null
                                            presetName = "方案 ${presetState.presets.size + 1}"
                                            chatKeyVisible = false; imageKeyVisible = false
                                            validationError = null
                                        }
                                    }
                                    QuoteAiNote(if (editingPresetId == null) "当前为新方案草稿，点击底部保存后生效。" else "底部保存会更新当前方案；另存为新方案可保留原方案。")
                                }
                            }
                        }
                        deletePreset?.let { target ->
                            item {
                                SettingsCard {
                                    QuoteAiNote("删除“${target.name}”的整套连接与密钥；删除当前方案会切换下一套，全部删除后清空连接。")
                                    ActionRow("确认删除整套方案", target.name) { if (modelUiActive()) { deletePreset = null; removePreset(target) } }
                                    ActionRow("取消删除", "保留该方案") { if (modelUiActive()) deletePreset = null }
                                }
                            }
                        }
                        item { QuoteAiModelTitle(image = false) }
                        item {
                            SettingsCard {
                                QuoteAiConnectionCard(
                                    image = false, keyword = keyword, config = config, keyVisible = chatKeyVisible, state = chat,
                                    onKeywordChange = { if (modelUiActive()) saveKeywords(it, forImage = false) },
                                    onKeyVisible = { if (modelUiActive()) chatKeyVisible = it }, onConfigChange = { if (modelUiActive()) updateConfig(it) },
                                    onSelectModel = { if (modelUiActive()) pickerImage = QuoteAiModelRoute(false, presetEpoch) },
                                    onLoad = { if (modelUiActive()) chat.loadModels(scope, requestConfig(), false) },
                                    onTest = { if (modelUiActive()) chat.testConnection(scope, requestConfig(), false) }
                                )
                            }
                        }
                        item { QuoteAiModelTitle(image = true) }
                        item {
                            SettingsCard {
                                QuoteAiConnectionCard(
                                    image = true, keyword = imageKeyword, config = config, keyVisible = imageKeyVisible, state = image,
                                    onKeywordChange = { if (modelUiActive()) saveKeywords(it, forImage = true) },
                                    onKeyVisible = { if (modelUiActive()) imageKeyVisible = it }, onConfigChange = { if (modelUiActive()) updateConfig(it) },
                                    onSelectModel = { if (modelUiActive()) pickerImage = QuoteAiModelRoute(true, presetEpoch) },
                                    onLoad = { if (modelUiActive()) image.loadModels(scope, requestConfig(), true) },
                                    onTest = { if (modelUiActive()) image.testConnection(scope, requestConfig(), true) }
                                )
                            }
                        }
                        item { SmallTitle(text = "请求设置") }
                        item {
                            SettingsCard {
                                InputRow("系统提示词", "设定聊天回答风格，可留空", config.systemPrompt, minLines = 3) { if (modelUiActive()) updateConfig(config.copy(systemPrompt = it)) }
                                InsetDivider()
                                InputRow("请求超时（秒）", "1–900 秒，默认 120 秒", timeoutText) { if (modelUiActive()) { timeoutText = it; validationError = null } }
                                QuoteAiNote("站点、密钥、协议、模型及请求设置为草稿，点击底部“保存设置”后生效。")
                            }
                        }
                    }
                    item { SmallTitle(text = "本地缓存") }
                    item {
                        SettingsCard {
                            QuoteAiNote("仅清理引用问 AI 的闲置图片，保留处理中、待确认及发送保护图片。")
                            ActionRow("清理本地缓存", if (cacheBusy) "正在处理缓存…" else cacheMessage) {
                                if (!cacheBusy) clearCacheConfirm = true
                            }
                            InsetDivider()
                            ActionRow("刷新缓存用量", "重新统计用量", { refreshCache(clear = false) })
                            if (clearCacheConfirm) {
                                QuoteAiNote("立即清理闲置缓存；处理中、待确认及交给微信发送未满 24 小时的图片保留，相册和设置保持。")
                                ActionRow("确认清理缓存", "清理后显示实际释放空间") {
                                    clearCacheConfirm = false; refreshCache(clear = true)
                                }
                                ActionRow("取消清理", "保留本地缓存") { clearCacheConfirm = false }
                            }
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

@Composable
private fun QuoteAiPresetRow(preset: QuoteAiPreset, active: Boolean, onSelect: () -> Unit, onDelete: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            ActionRow(preset.name, if (active) "当前启用 · 点击重新载入已保存内容" else "点击切换到此方案", onSelect)
        }
        Image(
            imageVector = NavIcons.Delete,
            contentDescription = "删除方案：${preset.name}",
            colorFilter = ColorFilter.tint(Color(0xFFD93025)),
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onDelete).padding(horizontal = 12.dp, vertical = 12.dp)
        )
    }
}

internal fun quoteAiCacheSize(bytes: Long): String {
    val size = bytes.coerceAtLeast(0)
    return when {
        size >= 1024L * 1024 -> String.format(java.util.Locale.ROOT, "%.1f MiB", size / (1024.0 * 1024.0))
        size >= 1024 -> String.format(java.util.Locale.ROOT, "%.1f KiB", size / 1024.0)
        else -> "$size B"
    }
}

internal fun quoteAiCacheSummary(info: QuoteAiFiles.CacheInfo): String {
    val message = if (info.totalBytes > 0) {
        "用量 ${quoteAiCacheSize(info.totalBytes)} · 可清理 ${quoteAiCacheSize(info.reclaimableBytes)}"
    } else if (info.failedFiles > 0 || info.skippedFiles > 0) {
        "用量读取异常"
    } else {
        "暂无缓存"
    }
    val protection = if (info.protectedBytes > 0) " · 含受保护图片" else ""
    val warning = when {
        info.failedFiles > 0 && info.skippedFiles > 0 -> " · 部分读取失败或跳过，可重试"
        info.failedFiles > 0 -> " · 部分读取失败，可重试"
        info.skippedFiles > 0 -> " · 部分已跳过，可重试"
        else -> ""
    }
    return message + protection + warning
}

internal fun quoteAiCacheClearFeedback(result: QuoteAiFiles.CacheClearResult, info: QuoteAiFiles.CacheInfo): String {
    val message = "已释放 ${quoteAiCacheSize(result.deletedBytes)}"
    val warning = when {
        result.failedFiles > 0 && result.skippedFiles > 0 -> "部分清理失败或跳过，可重试"
        result.failedFiles > 0 -> "部分清理失败，可重试"
        result.skippedFiles > 0 -> "部分已跳过，可重试"
        info.failedFiles > 0 || info.skippedFiles > 0 -> "用量读取异常，可刷新"
        else -> ""
    }
    return if (warning.isEmpty()) message else "$message；$warning"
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
            "引用图片或微信表情后发送“$trigger 改成水彩画”，默认修改原图或原表情；明确要求生成新图或引用文字时生成新图。图片服务单独配置；仅用聊天识图时可留空。"
        } else {
            "引用消息后发送“$trigger 请解释这条消息”；引用图片或微信表情时，请选择支持识图的模型。识图用文字回答，始终走聊天模型，不自动生图。"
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
        if (image) {
            InsetDivider()
            val watermarkSupported = key.protocol == QuoteAiProtocols.ARK_IMAGES
            SwitchRow(
                checked = config.imageRemoveWatermark,
                title = "生成图片去水印",
                summary = if (watermarkSupported) "生图、改图均请求关闭服务端可见水印；关闭时沿用服务默认设置，保存方案后生效"
                    else "仅火山方舟 / Seedream 协议支持此参数；当前协议保持原请求，已保存开关值保留",
                enabled = watermarkSupported,
                onCheckedChange = { if (watermarkSupported) onConfigChange(config.copy(imageRemoveWatermark = it)) }
            )
        }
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
