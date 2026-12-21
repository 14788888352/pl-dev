package t.mma.hooks.items.quoteai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** One active task per instance. Cancellation also covers result downloads and local output. */
class QuoteAiClient {
    companion object {
        const val MAX_IMAGE_BYTES = 20L * 1024 * 1024
        const val MAX_RESPONSE_BYTES = 32L * 1024 * 1024
        private const val MAX_IMAGES = 4
        private const val MAX_MODEL_PAGES = 5
        private const val MAX_MODELS = 500
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val MARKDOWN_IMAGE = Regex("!\\[[^\\]\\r\\n]*\\]\\(\\s*(<?(?:https?://|data:image/)[^\\s)]+>?)\\s*(?:\\\"[^\\\"\\r\\n]*\\\")?\\s*\\)")
        private val INLINE_IMAGE = Regex("data:image/[A-Za-z0-9.+-]+;base64,[A-Za-z0-9+/=]+")

        @JvmStatic
        fun failureReason(error: Throwable, config: QuoteAiConfig): String {
            if (error is java.io.InterruptedIOException) return "请求超时或已中断"
            if (error is UnknownHostException || error is ConnectException) return "连接站点失败"
            if (error !is QuoteAiException && error is IOException) return "网络请求失败"
            if (error !is QuoteAiException && error !is IllegalArgumentException && error !is IllegalStateException) {
                return "接口响应解析失败"
            }
            var safe = error.message.orEmpty()
            // Redact before truncation, including messages already wrapped by this client.
            listOf(config.apiKey, config.imageApiKey, config.apiKey.trim(), config.imageApiKey.trim())
                .filter(String::isNotBlank).distinct().sortedByDescending(String::length)
                .forEach { safe = safe.replace(it, "[密钥]") }
            return if (safe.isNotBlank() && !safe.contains(Regex("https?://|[<>\\r\\n]"))) safe.take(90) else "接口请求失败"
        }
    }

    private val stateLock = Any()
    @Volatile private var cancelled = false
    private var busy = false
    private var currentCall: Call? = null

    /** A cancelled instance stays cancelled; use a new instance for a new runtime task. */
    fun cancel() {
        synchronized(stateLock) {
            cancelled = true
            currentCall?.cancel()
        }
    }

    fun execute(
        config: QuoteAiConfig,
        input: QuoteAiInput,
        outputDirectory: File,
        onProgress: (String) -> Unit = {}
    ): QuoteAiResult {
        val generated = ArrayList<File>()
        try {
            return task(config) {
                val imageTask = input.editImage || input.generateImage
                val editImage = input.editImage && !input.generateImage
                val connection = connection(config, imageTask)
                require(input.question.isNotBlank()) { "问题或改图要求为空" }
                require(outputDirectory.isDirectory || outputDirectory.mkdirs()) { "图片输出目录创建失败" }
                // Generate is explicitly text-to-image, even when a quoted image was supplied.
                val image = if (input.generateImage) null else input.imageFile?.let(::readImage)
                if (editImage) require(image != null) { "改图需要引用图片" }
                fun progress(stage: String) {
                    checkCancelled()
                    onProgress(stage)
                    checkCancelled()
                }
                val client = newClient(config) { progress("模型处理中") }
                fun request(image: ImageData?): Request = when (connection.protocol) {
                    QuoteAiProtocols.ARK_IMAGES -> {
                        require(imageTask) { "图像协议需要生成或编辑任务" }
                        // Ark uses one JSON generations endpoint for both text-to-image and editing.
                        // Source bytes are sent as a data URL; there is no edits capability probe.
                        val body = JSONObject().put("model", connection.model).put("prompt", prompt(input))
                        // Ark's documented visible-watermark switch applies to generations/editing
                        // and this same request builder's one permitted sticker PNG fallback.
                        // Off preserves the original provider defaults; other protocols get no field.
                        if (config.imageRemoveWatermark) body.put("watermark", false)
                        if (editImage) body.put("image", requireNotNull(image) { "改图需要引用图片" }.dataUrl())
                        jsonRequest(connection, endpoint(connection.baseUrl, "/images/generations", "/api/v3"), body)
                    }
                    "openai_images" -> {
                        require(imageTask) { "图像协议需要生成或编辑任务" }
                        if (editImage) {
                            val source = requireNotNull(image) { "改图需要引用图片" }
                            val form = MultipartBody.Builder().setType(MultipartBody.FORM)
                                .addFormDataPart("model", connection.model)
                                .addFormDataPart("prompt", prompt(input))
                                .addFormDataPart("image", "quoted.${source.extension}",
                                    source.bytes.toRequestBody(source.mime.toMediaType())).build()
                            authenticated(connection, endpoint(connection.baseUrl, "/images/edits")).post(form).build()
                        } else {
                            jsonRequest(connection, endpoint(connection.baseUrl, "/images/generations"),
                                JSONObject().put("model", connection.model).put("prompt", prompt(input)))
                        }
                    }
                    "openai_chat" -> {
                        val parts = JSONArray().put(JSONObject().put("type", "text").put("text", prompt(input)))
                        if (image != null) parts.put(JSONObject().put("type", "image_url")
                            .put("image_url", JSONObject().put("url", image.dataUrl()).put("detail", "high")))
                        val messages = JSONArray()
                        if (config.systemPrompt.isNotBlank()) messages.put(JSONObject().put("role", "system").put("content", config.systemPrompt))
                        messages.put(JSONObject().put("role", "user").put("content", if (image == null) prompt(input) else parts))
                        jsonRequest(connection, endpoint(connection.baseUrl, "/chat/completions"),
                            JSONObject().put("model", connection.model).put("messages", messages))
                    }
                    "openai_responses" -> {
                        val parts = JSONArray().put(JSONObject().put("type", "input_text").put("text", prompt(input)))
                        if (image != null) parts.put(JSONObject().put("type", "input_image").put("image_url", image.dataUrl()).put("detail", "high"))
                        val body = JSONObject().put("model", connection.model).put("input", JSONArray()
                            .put(JSONObject().put("role", "user").put("content", parts)))
                        if (config.systemPrompt.isNotBlank()) body.put("instructions", config.systemPrompt)
                        if (imageTask) body.put("tools", JSONArray().put(JSONObject().put("type", "image_generation")))
                        jsonRequest(connection, endpoint(connection.baseUrl, "/responses"), body)
                    }
                    "anthropic" -> {
                        // Anthropic supports reading an image in a chat, but has no image-output protocol here.
                        require(!imageTask) { "Anthropic协议仅支持正文与识图" }
                        val parts = JSONArray()
                        if (image != null) parts.put(JSONObject().put("type", "image").put("source", JSONObject()
                            .put("type", "base64").put("media_type", image.mime).put("data", image.base64())))
                        parts.put(JSONObject().put("type", "text").put("text", prompt(input)))
                        val body = JSONObject().put("model", connection.model).put("max_tokens", 4096)
                            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", parts)))
                        if (config.systemPrompt.isNotBlank()) body.put("system", config.systemPrompt)
                        jsonRequest(connection, endpoint(connection.baseUrl, "/messages"), body)
                    }
                    "gemini" -> {
                        val parts = JSONArray().put(JSONObject().put("text", prompt(input)))
                        if (image != null) parts.put(JSONObject().put("inlineData", JSONObject()
                            .put("mimeType", image.mime).put("data", image.base64())))
                        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                        if (config.systemPrompt.isNotBlank()) body.put("systemInstruction", JSONObject()
                            .put("parts", JSONArray().put(JSONObject().put("text", config.systemPrompt))))
                        if (imageTask) body.put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE")))
                        jsonRequest(connection, geminiEndpoint(connection.baseUrl, connection.model), body)
                    }
                    else -> error("所选协议暂未支持")
                }
                progress("连接模型")
                // Protocol names do not establish a model's animation capability. Preserve the
                // complete sticker first; only an explicit input-format rejection admits one PNG try.
                val fallback = input.emojiSource && !input.generateImage && image?.mime in setOf("image/gif", "image/webp", "image/jpeg")
                val genericEmojiFallback = input.emojiSource && !input.generateImage &&
                    image?.mime in setOf("image/gif", "image/webp")
                val json = try {
                    call(client, request(image), allowImageFormatFallback = fallback,
                        allowGenericEmojiFallback = genericEmojiFallback)
                } catch (_: ImageFormatRejectedException) {
                    checkCancelled()
                    progress("服务不支持原表情格式，正在转换同一表情首帧PNG")
                    val compatible = emojiFirstFramePng(requireNotNull(image))
                    checkCancelled()
                    progress("连接模型（表情首帧PNG）")
                    call(client, request(compatible)) // Deliberately no further format fallback.
                }
                validateResult(json)
                val rawText = resultText(json).trim()
                val textImages = if (imageTask && connection.protocol in setOf("openai_chat", "openai_responses")) {
                    imageText(rawText)
                } else ImageText(rawText, emptyList())
                collectImages(json, client, outputDirectory, generated, textImages.urls) { progress("下载结果图片") }
                val text = textImages.text
                checkCancelled()
                progress("整理结果")
                if (imageTask && generated.isEmpty()) throw QuoteAiException("模型未返回生成或编辑后的图片")
                if (text.isBlank() && generated.isEmpty()) throw QuoteAiException("模型没有返回结果")
                QuoteAiResult(text, generated.toList())
            }
        } catch (error: Exception) {
            generated.forEach { it.delete() }
            throw error
        }
    }

    /** Fetches native model catalogs using the selected connection, bounded to five pages / 500 models. */
    fun fetchModels(config: QuoteAiConfig, image: Boolean = false): List<String> = task(config) {
        fetchModels(newClient(config), connection(config, image, requireModel = false))
    }

    /** Only GET model catalogs: this never sends an inference or image-generation request. */
    fun testConnection(config: QuoteAiConfig, image: Boolean = false): String = task(config) {
        val selected = connection(config, image)
        val models = fetchModels(newClient(config), selected)
        val expected = if (selected.protocol == "gemini") selected.model.removePrefix("models/") else selected.model
        if (expected !in models) throw QuoteAiException("已连接，模型列表未找到所选模型")
        "连接成功，模型列表包含所选模型"
    }

    private fun connection(config: QuoteAiConfig, image: Boolean, requireModel: Boolean = true): Connection {
        val result = if (image) Connection(config.imageBaseUrl.trim(), config.imageApiKey,
            QuoteAiProtocols.imageProtocol(config.imageProtocol, config.imageBaseUrl), config.imageModel.trim())
        else Connection(config.baseUrl.trim(), config.apiKey, config.protocol, config.model.trim())
        require(result.baseUrl.isNotBlank()) { if (image) "请配置图像API站点" else "请配置API站点" }
        require(result.key.isNotBlank()) { if (image) "请配置图像API密钥" else "请配置API密钥" }
        if (requireModel) require(result.model.isNotBlank()) { if (image) "请配置图像模型" else "请配置聊天模型" }
        require(result.protocol in setOf("openai_chat", "openai_responses", "gemini", "openai_images", QuoteAiProtocols.ARK_IMAGES, "anthropic")) { "所选协议暂未支持" }
        require(!image || result.protocol != "anthropic") { "Anthropic协议仅支持正文与识图" }
        return result
    }

    private fun newClient(config: QuoteAiConfig, onRequestSent: (() -> Unit)? = null): OkHttpClient {
        val timeout = config.timeoutSeconds.coerceIn(1, 900).toLong()
        return OkHttpClient.Builder().connectTimeout(timeout, TimeUnit.SECONDS)
            .readTimeout(timeout, TimeUnit.SECONDS).writeTimeout(timeout, TimeUnit.SECONDS)
            .callTimeout(timeout, TimeUnit.SECONDS).retryOnConnectionFailure(false)
            .followRedirects(false).followSslRedirects(false)
            // OkHttp's 503 Retry-After: 0 follow-up is independent of connection retry.
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (response.code == 503) response.newBuilder().header("Retry-After", "1").build() else response
            }
            .eventListener(object : EventListener() {
                override fun requestBodyEnd(call: Call, byteCount: Long) { onRequestSent?.invoke() }
            }).build()
    }

    private fun <T> task(config: QuoteAiConfig, action: () -> T): T {
        synchronized(stateLock) {
            if (busy) throw QuoteAiException("该客户端已有进行中的任务")
            checkCancelled()
            busy = true
        }
        try {
            val result = action()
            checkCancelled()
            return result
        } catch (error: Exception) {
            throw QuoteAiException(if (cancelled || Thread.currentThread().isInterrupted) "请求已取消" else failureReason(error, config))
        } finally {
            synchronized(stateLock) { currentCall = null; busy = false }
        }
    }

    private fun checkCancelled() {
        if (cancelled || Thread.currentThread().isInterrupted) throw QuoteAiException("请求已取消")
    }

    private fun authenticated(connection: Connection, url: HttpUrl): Request.Builder {
        val builder = Request.Builder().url(url)
        return when (connection.protocol) {
            "anthropic" -> builder.header("x-api-key", connection.key).header("anthropic-version", "2023-06-01")
            "gemini" -> builder.header("x-goog-api-key", connection.key)
            else -> builder.header("Authorization", "Bearer ${connection.key}")
        }
    }

    private fun jsonRequest(connection: Connection, url: HttpUrl, body: JSONObject): Request =
        authenticated(connection, url).post(body.toString().toRequestBody(JSON)).build()

    private fun <T> http(client: OkHttpClient, request: Request, consume: (Response) -> T): T {
        checkCancelled()
        val call = client.newCall(request)
        synchronized(stateLock) { checkCancelled(); currentCall = call }
        try {
            return call.execute().use { response ->
                checkCancelled()
                val result = consume(response)
                checkCancelled()
                result
            }
        } finally {
            synchronized(stateLock) { if (currentCall === call) currentCall = null }
        }
    }

    private fun call(
        client: OkHttpClient,
        request: Request,
        allowImageFormatFallback: Boolean = false,
        allowGenericEmojiFallback: Boolean = false,
    ): JSONObject = http(client, request) { response ->
        if (!response.isSuccessful) {
            if ((allowImageFormatFallback || allowGenericEmojiFallback) && response.code in setOf(400, 415, 422)) {
                val bytes = response.body?.let { bounded(it, 64 * 1024L, "接口错误响应过大") }
                checkCancelled()
                if (bytes != null && (isImageFormatRejection(bytes) ||
                        allowGenericEmojiFallback && response.code == 400 && isGenericEmojiFormatCandidate(bytes))) {
                    throw ImageFormatRejectedException()
                }
            }
            val detail = when (response.code) {
                401, 403 -> "密钥或访问权限错误"
                404 -> "接口或模型不存在"
                429 -> "额度不足或请求过于频繁"
                in 500..599 -> "模型服务暂时异常"
                in 300..399 -> "站点发生跳转，请填写最终API地址"
                else -> "请检查协议、模型和请求参数"
            }
            throw QuoteAiException("HTTP ${response.code}：$detail")
        }
        val body = response.body ?: throw QuoteAiException("模型响应为空")
        val bytes = bounded(body, MAX_RESPONSE_BYTES, "模型响应过大")
        if (bytes.isEmpty()) throw QuoteAiException("模型响应为空")
        try { JSONObject(String(bytes, Charsets.UTF_8)) }
        catch (_: Exception) { throw QuoteAiException("模型响应格式错误") }
    }

    /** Inspect only structured error fields, never a success body or arbitrary HTML/text. */
    private fun isImageFormatRejection(bytes: ByteArray): Boolean {
        val error = try { JSONObject(String(bytes, Charsets.UTF_8)).optJSONObject("error") } catch (_: Exception) { null }
            ?: return false
        val fields = listOf("message", "code", "type", "param").mapNotNull { error.opt(it) as? String }
        val text = fields.joinToString(" ").lowercase()
        if (text.isBlank() || text.length > 4096) return false
        // Safety/business/model/output errors are never a license to replay an inference.
        if (Regex("policy|safety|moderation|content.?filter|quota|rate.?limit|billing|permission|auth|response[_ .-]?format|output|prompt.{0,16}format|format.{0,16}prompt|unsupported[_ .-]?model|model.{0,20}(unsupported|not supported)").containsMatchIn(text)) return false
        val param = error.optString("param").lowercase()
        val imageParam = Regex("^(images?|input_image|image_url)([\\[._-]|$)|inline[_-]?data").containsMatchIn(param)
        val imageFormat = Regex("image[_ .-]*(format|mime)|image.{0,16}media[_ .-]?type|(format|mime|media[_ .-]?type).{0,24}image|image/(gif|webp|jpeg)|animated[_ .-]+(image|gif|webp)|image.{0,16}animat(ed|ion)").containsMatchIn(text)
        val format = Regex("format|mime|media[_ .-]?type|image/(gif|webp|jpeg)|animat(ed|ion)").containsMatchIn(text)
        val rejected = Regex("unsupported|not[ _-]+supported|does[ _-]+not[ _-]+support|only.{0,64}(support|accept)|invalid[_ .-]+image[_ .-]+format|invalid[_ .-]+(mime|media[_ .-]?type)|unrecogni[sz]ed.{0,20}format").containsMatchIn(text)
        return (imageParam || imageFormat) && format && rejected
    }

    /** Some gateways collapse an unsupported GIF/WebP into a bare "invalid request" 400. */
    private fun isGenericEmojiFormatCandidate(bytes: ByteArray): Boolean {
        val raw = String(bytes, Charsets.UTF_8).trim().lowercase()
        if (raw.isBlank()) return false
        val error = try { JSONObject(raw).optJSONObject("error") } catch (_: Exception) { null }
        val text = if (error != null) {
            listOf("message", "code", "type", "param").mapNotNull { error.opt(it) as? String }
                .joinToString(" ").lowercase()
        } else raw
        if (text.isBlank()) return false
        if (Regex("dimension|size|model|safety|policy|moderation|response[_ .-]?format|output[_ .-]?format|prompt[_ .-]?format|quota|rate.?limit|billing|permission|auth|content.?filter").containsMatchIn(text)) {
            return false
        }
        return Regex("invalid[ _-]+request|bad[ _-]+request|request[ _-]+parameter|请求参数|请检查协议").containsMatchIn(text)
    }

    private class ImageFormatRejectedException : IOException()

    /** Full-size first frame only: no preview input, scaling, JPEG matte or host-file mutation. */
    private fun emojiFirstFramePng(source: ImageData): ImageData {
        checkCancelled()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(source.bytes, 0, source.bytes.size, bounds)
        checkCancelled()
        // ARGB_8888 is bounded to 16 MiB, in addition to encoded input/output limits.
        if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192 ||
            bounds.outWidth.toLong() * bounds.outHeight > 4_194_304L) {
            throw QuoteAiException("表情首帧尺寸过大，格式兼容转换已停止")
        }
        var bitmap: Bitmap? = null
        try {
            bitmap = BitmapFactory.decodeByteArray(source.bytes, 0, source.bytes.size,
                BitmapFactory.Options().apply { inSampleSize = 1; inPreferredConfig = Bitmap.Config.ARGB_8888 })
                ?: throw QuoteAiException("表情首帧解码失败")
            checkCancelled()
            if (bitmap.width != bounds.outWidth || bitmap.height != bounds.outHeight || bitmap.allocationByteCount > 16 * 1024 * 1024) {
                throw QuoteAiException("表情首帧内存超过转换上限")
            }
            val output = object : ByteArrayOutputStream() {
                override fun write(value: Int) {
                    checkCancelled()
                    if (count.toLong() + 1 > MAX_IMAGE_BYTES) throw QuoteAiException("表情PNG超过20MB")
                    super.write(value)
                }
                override fun write(buffer: ByteArray, offset: Int, length: Int) {
                    checkCancelled()
                    if (count.toLong() + length > MAX_IMAGE_BYTES) throw QuoteAiException("表情PNG超过20MB")
                    super.write(buffer, offset, length)
                }
            }
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw QuoteAiException("表情首帧PNG转换失败")
            checkCancelled()
            val bytes = output.toByteArray()
            if (imageMime(bytes) != "image/png") throw QuoteAiException("表情首帧PNG校验失败")
            checkCancelled()
            return ImageData(bytes, "image/png")
        } catch (_: OutOfMemoryError) {
            throw QuoteAiException("表情首帧转换内存不足")
        } finally {
            bitmap?.recycle()
        }
    }

    private fun validateResult(json: JSONObject) {
        if (json.has("error")) throw QuoteAiException("模型返回接口错误")
        if (json.optString("status") in setOf("failed", "cancelled", "incomplete", "queued", "in_progress")) {
            throw QuoteAiException("模型任务尚未完成")
        }
    }

    private fun fetchModels(client: OkHttpClient, connection: Connection): List<String> {
        val result = LinkedHashSet<String>()
        val cursors = HashSet<String>()
        var cursor = ""
        repeat(MAX_MODEL_PAGES) {
            checkCancelled()
            val gemini = connection.protocol == "gemini"
            val anthropic = connection.protocol == "anthropic"
            val url = modelsEndpoint(connection.baseUrl, gemini, connection.protocol == QuoteAiProtocols.ARK_IMAGES).newBuilder().apply {
                if (gemini) {
                    setQueryParameter("pageSize", "100")
                    if (cursor.isNotBlank()) setQueryParameter("pageToken", cursor)
                } else {
                    if (anthropic) setQueryParameter("limit", "100")
                    if (cursor.isNotBlank()) setQueryParameter("after_id", cursor)
                }
            }.build()
            val json = call(client, authenticated(connection, url).get().build())
            if (json.has("error")) throw QuoteAiException("模型列表接口返回错误")
            val entries = json.optJSONArray(if (gemini) "models" else "data")
                ?: throw QuoteAiException("模型列表格式错误")
            for (index in 0 until entries.length()) {
                checkCancelled()
                val entry = entries.optJSONObject(index) ?: continue
                val methods = entry.optJSONArray("supportedGenerationMethods")
                if (gemini && methods != null && (0 until methods.length()).none { methods.optString(it) == "generateContent" }) continue
                val id = entry.optString(if (gemini) "name" else "id").trim().let { if (gemini) it.removePrefix("models/") else it }
                if (id.isNotBlank()) result.add(id)
                if (result.size >= MAX_MODELS) return result.toList()
            }
            val next = if (gemini) json.optString("nextPageToken") else {
                if (!json.optBoolean("has_more")) "" else json.optString("last_id").ifBlank {
                    entries.optJSONObject(entries.length() - 1)?.optString("id").orEmpty()
                }
            }
            if (next.isBlank() || !cursors.add(next)) return result.toList()
            cursor = next
        }
        return result.toList()
    }

    private fun resultText(json: JSONObject): String {
        val choices = json.optJSONArray("choices")
        if (choices != null) {
            val message = choices.optJSONObject(0)?.optJSONObject("message") ?: return ""
            return textParts(message.opt("content"))
        }
        if (json.has("output_text")) return json.optString("output_text")
        json.optJSONArray("output")?.let { array ->
            return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
                .filter { it.optString("type") == "message" }
                .joinToString("\n") { textParts(it.opt("content")) }
        }
        json.optJSONArray("content")?.let { return textParts(it) }
        json.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.let { return textParts(it.opt("parts")) }
        return ""
    }

    private fun textParts(value: Any?): String = when (value) {
        is String -> value
        is JSONArray -> (0 until value.length()).mapNotNull { value.optJSONObject(it) }
            .filter { it.optString("type") in setOf("", "text", "output_text") && !it.optBoolean("thought") }
            .mapNotNull { (it.opt("text") as? String)?.takeIf(String::isNotBlank) }.joinToString("\n")
        else -> ""
    }

    private fun imageText(text: String): ImageText {
        val urls = ArrayList<String>()
        val markdown = MARKDOWN_IMAGE.replace(text) { match ->
            urls += match.groupValues[1].removeSurrounding("<", ">")
            ""
        }
        val clean = INLINE_IMAGE.replace(markdown) { match -> urls += match.value; "" }.trim()
        return ImageText(clean, urls.distinct())
    }

    private fun collectImages(
        json: JSONObject, client: OkHttpClient, directory: File, output: MutableList<File>,
        textUrls: List<String>, onDownload: () -> Unit
    ) {
        val savedUrls = HashSet<String>()
        fun save(encoded: String? = null, url: String? = null) {
            checkCancelled()
            if (url != null && !savedUrls.add(url)) return
            if (output.size >= MAX_IMAGES) throw QuoteAiException("模型返回图片数量超过4张")
            val bytes = if (encoded != null) {
                if (encoded.length.toLong() > MAX_IMAGE_BYTES * 4 / 3 + 4096) throw QuoteAiException("模型返回图片超过20MB")
                try { Base64.decode(encoded.substringAfter("base64,", encoded), Base64.DEFAULT) }
                catch (_: Exception) { throw QuoteAiException("模型返回图片编码错误") }
            } else {
                val address = url.orEmpty()
                if (address.startsWith("data:image/")) {
                    val data = address.substringAfter("base64,", "")
                    if (data.isBlank() || data.length.toLong() > MAX_IMAGE_BYTES * 4 / 3 + 4096) throw QuoteAiException("模型返回图片编码错误")
                    try { Base64.decode(data, Base64.DEFAULT) } catch (_: Exception) { throw QuoteAiException("模型返回图片编码错误") }
                } else {
                    val parsed = try { address.toHttpUrl() } catch (_: Exception) { throw QuoteAiException("模型返回图片地址无效") }
                    if (parsed.username.isNotBlank() || parsed.password.isNotBlank()) throw QuoteAiException("模型返回图片地址无效")
                    onDownload()
                    checkCancelled()
                    // Result downloads never carry either provider's API credentials.
                    val downloadClient = client.newBuilder().followRedirects(true).followSslRedirects(false).build()
                    http(downloadClient, Request.Builder().url(parsed).get().build()) { response ->
                        if (!response.isSuccessful) throw QuoteAiException("结果图片下载失败：HTTP ${response.code}")
                        bounded(response.body ?: throw QuoteAiException("结果图片为空"), MAX_IMAGE_BYTES, "模型返回图片超过20MB")
                    }
                }
            }
            checkCancelled()
            val mime = imageMime(bytes)
            checkCancelled()
            val file = File(directory, "result-${UUID.randomUUID()}.${extension(mime)}")
            output += file
            file.outputStream().use { stream ->
                var offset = 0
                while (offset < bytes.size) {
                    checkCancelled()
                    val count = minOf(8192, bytes.size - offset)
                    stream.write(bytes, offset, count)
                    offset += count
                }
            }
            checkCancelled()
        }
        fun imagePart(part: JSONObject) {
            checkCancelled()
            if (part.optString("b64_json").isNotBlank()) { save(encoded = part.getString("b64_json")); return }
            if (part.optString("url").isNotBlank()) { save(url = part.getString("url")); return }
            val inline = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
            if (inline != null && inline.optString("data").isNotBlank()) { save(encoded = inline.getString("data")); return }
            if (part.optString("type") == "image_generation_call" && part.optString("result").isNotBlank()) {
                save(encoded = part.getString("result")); return
            }
            if (part.optString("type") in setOf("image_url", "output_image")) {
                val address = part.optJSONObject("image_url")?.optString("url") ?: part.optString("image_url")
                if (address.isNotBlank()) save(url = address)
            }
        }
        fun parts(array: JSONArray?) {
            if (array != null) for (index in 0 until array.length()) array.optJSONObject(index)?.let(::imagePart)
        }
        parts(json.optJSONArray("data"))
        val outputArray = json.optJSONArray("output")
        if (outputArray != null) for (index in 0 until outputArray.length()) {
            outputArray.optJSONObject(index)?.let { imagePart(it); parts(it.optJSONArray("content")) }
        }
        val message = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
        if (message != null) { parts(message.optJSONArray("images")); parts(message.optJSONArray("content")) }
        parts(json.optJSONArray("content"))
        parts(json.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts"))
        textUrls.forEach { save(url = it) }
    }

    private fun bounded(body: ResponseBody, limit: Long, reason: String): ByteArray {
        checkCancelled()
        if (body.contentLength() > limit) throw QuoteAiException(reason)
        val output = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buffer = ByteArray(8192)
            var count = 0L
            while (true) {
                checkCancelled()
                val read = input.read(buffer)
                if (read < 0) break
                count += read
                if (count > limit) throw QuoteAiException(reason)
                output.write(buffer, 0, read)
            }
        }
        checkCancelled()
        return output.toByteArray()
    }

    private fun readImage(file: File): ImageData {
        checkCancelled()
        require(file.isFile && file.length() in 1..MAX_IMAGE_BYTES) { "引用图片为空或超过20MB" }
        val bytes = file.inputStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0L
            while (true) {
                checkCancelled()
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                require(total <= MAX_IMAGE_BYTES) { "引用图片超过20MB" }
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        }
        return ImageData(bytes, imageMime(bytes))
    }

    private fun imageMime(bytes: ByteArray): String {
        checkCancelled()
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) throw QuoteAiException("图片为空或超过20MB")
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth !in 1..16384 || options.outHeight !in 1..16384 ||
            options.outWidth.toLong() * options.outHeight > 80_000_000) throw QuoteAiException("图片内容无效或尺寸过大")
        val mime = options.outMimeType?.takeIf { it.startsWith("image/") } ?: throw QuoteAiException("图片格式无效")
        // Sampling bounds validation memory only; every protocol sends the original encoded bytes.
        val sample = BitmapFactory.Options()
        sample.inSampleSize = 1
        while (options.outWidth / sample.inSampleSize > 512 || options.outHeight / sample.inSampleSize > 512) sample.inSampleSize *= 2
        checkCancelled()
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, sample)
            ?: throw QuoteAiException("图片内容损坏")
        decoded.recycle()
        checkCancelled()
        return mime
    }

    private fun prompt(input: QuoteAiInput): String = input.question.removePrefix("/edit").removePrefix("/generate").trim() +
        if (input.quotedText.isBlank()) "" else "\n\n引用内容：\n${input.quotedText}"

    private fun cleanPrefix(base: String): Pair<HttpUrl, String> {
        val parsed = try { base.trim().toHttpUrl() } catch (_: Exception) { throw QuoteAiException("API站点地址无效") }
        require(parsed.username.isBlank() && parsed.password.isBlank() && parsed.fragment == null) { "API站点地址无效" }
        val path = parsed.encodedPath.trimEnd('/')
        val known = listOf("/chat/completions", "/responses", "/images/edits", "/images/generations", "/messages")
        var prefix = path
        for (leaf in known) if (path.endsWith(leaf)) { prefix = path.removeSuffix(leaf); break }
        val models = prefix.indexOf("/models/")
        if (models >= 0 && (prefix.substring(models).contains(":generateContent") || prefix.substring(models).contains(":streamGenerateContent"))) {
            prefix = prefix.substring(0, models)
        }
        if (prefix.endsWith("/models")) prefix = prefix.removeSuffix("/models")
        return parsed to prefix
    }

    private fun apiPrefix(parsed: HttpUrl, path: String, defaultPrefix: String): String {
        // Official Ark hosts have no /v1 data-plane root. Preserve explicit gateway prefixes
        // on all other hosts, including gateways exposing Ark JSON at /v1.
        if (defaultPrefix != "/v1beta" && QuoteAiProtocols.isOfficialArkHost(parsed.host) &&
            path in setOf("", "/v1")) return "/api/v3"
        return path.ifBlank { defaultPrefix }
    }

    private fun endpoint(base: String, suffix: String, defaultPrefix: String = "/v1"): HttpUrl {
        val (parsed, path) = cleanPrefix(base)
        return parsed.newBuilder().encodedPath(apiPrefix(parsed, path, defaultPrefix) + suffix).fragment(null).build()
    }

    private fun modelsEndpoint(base: String, gemini: Boolean, ark: Boolean): HttpUrl {
        val defaultPrefix = when { gemini -> "/v1beta"; ark -> "/api/v3"; else -> "/v1" }
        return endpoint(base, "/models", defaultPrefix)
    }

    private fun geminiEndpoint(base: String, model: String): HttpUrl {
        val (parsed, path) = cleanPrefix(base)
        return parsed.newBuilder().encodedPath("${path.ifBlank { "/v1beta" }}/models")
            .addPathSegment(model.removePrefix("models/") + ":generateContent").fragment(null).build()
    }

    private fun extension(mime: String): String = when (mime) {
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> "png"
    }

    private data class ImageText(val text: String, val urls: List<String>)
    private data class Connection(val baseUrl: String, val key: String, val protocol: String, val model: String)
    private data class ImageData(val bytes: ByteArray, val mime: String) {
        val extension: String get() = when (mime) { "image/jpeg" -> "jpg"; "image/webp" -> "webp"; "image/gif" -> "gif"; else -> "png" }
        fun base64(): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
        fun dataUrl(): String = "data:$mime;base64,${base64()}"
    }
}
