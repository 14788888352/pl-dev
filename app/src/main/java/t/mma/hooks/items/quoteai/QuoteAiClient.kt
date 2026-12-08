package t.mma.hooks.items.quoteai

import android.graphics.BitmapFactory
import android.util.Base64
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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

/** One explicit request, with bounded bodies and native provider protocols. */
class QuoteAiClient {
    companion object {
        const val MAX_IMAGE_BYTES = 20L * 1024 * 1024
        const val MAX_RESPONSE_BYTES = 32L * 1024 * 1024
        private const val MAX_IMAGES = 4
        private val JSON = "application/json; charset=utf-8".toMediaType()

        @JvmStatic
        fun failureReason(error: Throwable, config: QuoteAiConfig): String {
            if (error is QuoteAiException) return error.message.orEmpty().take(90)
            if (error is java.io.InterruptedIOException) return "请求超时或已中断"
            if (error is UnknownHostException || error is ConnectException) return "连接站点失败"
            if (error is IOException) return "网络请求失败"
            // Only our own validation messages are eligible for display.
            val message = error.message.orEmpty()
            if (error !is IllegalArgumentException && error !is IllegalStateException) return "接口响应解析失败"
            var safe = message
            if (config.apiKey.isNotBlank()) safe = safe.replace(config.apiKey, "[密钥]")
            return if (safe.length in 1..90 && !safe.contains(Regex("https?://|[<>\\r\\n]"))) safe else "接口请求失败"
        }
    }

    fun execute(config: QuoteAiConfig, input: QuoteAiInput, outputDirectory: File): QuoteAiResult {
        val generated = ArrayList<File>()
        try {
            require(config.baseUrl.isNotBlank()) { "请配置API站点" }
            require(config.model.isNotBlank()) { "请配置聊天模型" }
            require(config.apiKey.isNotBlank()) { "请配置API密钥" }
            require(input.question.isNotBlank()) { "问题或改图要求为空" }
            require(outputDirectory.isDirectory || outputDirectory.mkdirs()) { "图片输出目录创建失败" }
            val image = input.imageFile?.let(::readImage)
            val timeout = config.timeoutSeconds.coerceIn(1, 900).toLong()
            val client = OkHttpClient.Builder().connectTimeout(timeout, TimeUnit.SECONDS)
                .readTimeout(timeout, TimeUnit.SECONDS).writeTimeout(timeout, TimeUnit.SECONDS)
                .callTimeout(timeout, TimeUnit.SECONDS).retryOnConnectionFailure(false)
                .followRedirects(false).followSslRedirects(false)
                // OkHttp's 503 Retry-After: 0 follow-up is independent of connection retry.
                .addNetworkInterceptor { chain ->
                    val response = chain.proceed(chain.request())
                    if (response.code == 503) response.newBuilder().header("Retry-After", "1").build()
                    else response
                }.build()
            val model = if (input.editImage) config.imageModel.ifBlank { config.model } else config.model
            val protocol = if (input.editImage) config.imageProtocol else config.protocol
            val request = when (protocol) {
                "openai_images" -> {
                    require(input.editImage && image != null) { "改图需要引用图片" }
                    val form = MultipartBody.Builder().setType(MultipartBody.FORM)
                        .addFormDataPart("model", model)
                        .addFormDataPart("prompt", prompt(input))
                        .addFormDataPart("image", "quoted.${image.extension}",
                            image.bytes.toRequestBody(image.mime.toMediaType())).build()
                    Request.Builder().url(endpoint(config.baseUrl, "/images/edits"))
                        .header("Authorization", "Bearer ${config.apiKey}").post(form).build()
                }
                "openai_chat" -> {
                    val parts = JSONArray().put(JSONObject().put("type", "text").put("text", prompt(input)))
                    if (image != null) parts.put(JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", image.dataUrl())))
                    val messages = JSONArray()
                    if (config.systemPrompt.isNotBlank()) messages.put(JSONObject().put("role", "system").put("content", config.systemPrompt))
                    messages.put(JSONObject().put("role", "user").put("content", if (image == null) prompt(input) else parts))
                    jsonRequest(endpoint(config.baseUrl, "/chat/completions"), "Authorization", "Bearer ${config.apiKey}",
                        JSONObject().put("model", model).put("messages", messages))
                }
                "openai_responses" -> {
                    val parts = JSONArray().put(JSONObject().put("type", "input_text").put("text", prompt(input)))
                    if (image != null) parts.put(JSONObject().put("type", "input_image").put("image_url", image.dataUrl()))
                    val body = JSONObject().put("model", model).put("input", JSONArray()
                        .put(JSONObject().put("role", "user").put("content", parts)))
                    if (config.systemPrompt.isNotBlank()) body.put("instructions", config.systemPrompt)
                    jsonRequest(endpoint(config.baseUrl, "/responses"), "Authorization", "Bearer ${config.apiKey}", body)
                }
                "anthropic" -> {
                    val parts = JSONArray()
                    if (image != null) parts.put(JSONObject().put("type", "image").put("source", JSONObject()
                        .put("type", "base64").put("media_type", image.mime).put("data", image.base64())))
                    parts.put(JSONObject().put("type", "text").put("text", prompt(input)))
                    val body = JSONObject().put("model", model).put("max_tokens", 4096)
                        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", parts)))
                    if (config.systemPrompt.isNotBlank()) body.put("system", config.systemPrompt)
                    jsonRequest(endpoint(config.baseUrl, "/messages"), "x-api-key", config.apiKey, body)
                        .newBuilder().header("anthropic-version", "2023-06-01").build()
                }
                "gemini" -> {
                    val parts = JSONArray().put(JSONObject().put("text", prompt(input)))
                    if (image != null) parts.put(JSONObject().put("inlineData", JSONObject()
                        .put("mimeType", image.mime).put("data", image.base64())))
                    val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                    if (config.systemPrompt.isNotBlank()) body.put("systemInstruction", JSONObject()
                        .put("parts", JSONArray().put(JSONObject().put("text", config.systemPrompt))))
                    if (input.editImage) {
                        require(image != null) { "改图需要引用图片" }
                        body.put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE")))
                    }
                    jsonRequest(geminiEndpoint(config.baseUrl, model), "x-goog-api-key", config.apiKey, body)
                }
                else -> error("所选协议暂未支持")
            }
            val json = call(client, request)
            if (json.has("error")) throw QuoteAiException("模型返回接口错误")
            if (json.optString("status") in setOf("failed", "cancelled", "incomplete", "queued", "in_progress")) {
                throw QuoteAiException("模型任务未完成：${json.optString("status")}")
            }
            val text = resultText(json).trim()
            collectImages(json, client, outputDirectory, generated)
            if (input.editImage && generated.isEmpty()) throw QuoteAiException("模型未返回编辑后的图片")
            if (text.isBlank() && generated.isEmpty()) throw QuoteAiException("模型没有返回结果")
            return QuoteAiResult(text, generated.toList())
        } catch (error: Exception) {
            generated.forEach { it.delete() }
            throw QuoteAiException(failureReason(error, config))
        }
    }

    private fun jsonRequest(url: HttpUrl, header: String, key: String, body: JSONObject): Request =
        Request.Builder().url(url).header(header, key).post(body.toString().toRequestBody(JSON)).build()

    private fun call(client: OkHttpClient, request: Request): JSONObject {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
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
            return try { JSONObject(String(bytes, Charsets.UTF_8)) }
            catch (_: Exception) { throw QuoteAiException("模型响应格式错误") }
        }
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

    private fun collectImages(json: JSONObject, client: OkHttpClient, directory: File, output: MutableList<File>) {
        fun save(encoded: String? = null, url: String? = null) {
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
                    // Downloads have no provider credentials; redirect handling never forwards API headers.
                    client.newBuilder().followRedirects(true).followSslRedirects(false).build()
                        .newCall(Request.Builder().url(parsed).get().build()).execute().use { response ->
                            if (!response.isSuccessful) throw QuoteAiException("结果图片下载失败：HTTP ${response.code}")
                            bounded(response.body ?: throw QuoteAiException("结果图片为空"), MAX_IMAGE_BYTES, "模型返回图片超过20MB")
                        }
                }
            }
            val mime = imageMime(bytes)
            val file = File(directory, "result-${UUID.randomUUID()}.${extension(mime)}")
            output += file
            file.outputStream().use { it.write(bytes) }
        }
        fun imagePart(part: JSONObject) {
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
    }

    private fun bounded(body: ResponseBody, limit: Long, reason: String): ByteArray {
        if (body.contentLength() > limit) throw QuoteAiException(reason)
        val output = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buffer = ByteArray(8192)
            var count = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                count += read
                if (count > limit) throw QuoteAiException(reason)
                output.write(buffer, 0, read)
            }
        }
        return output.toByteArray()
    }

    private fun readImage(file: File): ImageData {
        require(file.isFile && file.length() in 1..MAX_IMAGE_BYTES) { "引用图片为空或超过20MB" }
        val bytes = file.inputStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                require(total <= MAX_IMAGE_BYTES) { "引用图片超过20MB" }
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        }
        return ImageData(file, bytes, imageMime(bytes))
    }

    private fun imageMime(bytes: ByteArray): String {
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) throw QuoteAiException("图片为空或超过20MB")
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth !in 1..16384 || options.outHeight !in 1..16384 ||
            options.outWidth.toLong() * options.outHeight > 80_000_000) throw QuoteAiException("图片内容无效或尺寸过大")
        val mime = options.outMimeType?.takeIf { it.startsWith("image/") } ?: throw QuoteAiException("图片格式无效")
        val sample = BitmapFactory.Options()
        sample.inSampleSize = 1
        while (options.outWidth / sample.inSampleSize > 512 || options.outHeight / sample.inSampleSize > 512) sample.inSampleSize *= 2
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, sample)
            ?: throw QuoteAiException("图片内容损坏")
        decoded.recycle()
        return mime
    }

    private fun prompt(input: QuoteAiInput): String = input.question.removePrefix("/edit").trim() +
        if (input.quotedText.isBlank()) "" else "\n\n引用内容：\n${input.quotedText}"

    private fun cleanPrefix(base: String): Pair<HttpUrl, String> {
        val parsed = try { base.trim().toHttpUrl() } catch (_: Exception) { throw QuoteAiException("API站点地址无效") }
        require(parsed.username.isBlank() && parsed.password.isBlank() && parsed.fragment == null) { "API站点地址无效" }
        val path = parsed.encodedPath.trimEnd('/')
        val known = listOf("/chat/completions", "/responses", "/images/edits", "/messages")
        var prefix = path
        for (leaf in known) if (path.endsWith(leaf)) { prefix = path.removeSuffix(leaf); break }
        val models = prefix.indexOf("/models/")
        if (models >= 0 && prefix.substring(models).contains(":generateContent")) prefix = prefix.substring(0, models)
        if (prefix.endsWith("/models")) prefix = prefix.removeSuffix("/models")
        return parsed to prefix
    }

    private fun endpoint(base: String, suffix: String): HttpUrl {
        val (parsed, path) = cleanPrefix(base)
        val prefix = path.ifBlank { "/v1" }
        return parsed.newBuilder().encodedPath(prefix + suffix).fragment(null).build()
    }

    private fun geminiEndpoint(base: String, model: String): HttpUrl {
        val (parsed, path) = cleanPrefix(base)
        val prefix = path.ifBlank { "/v1beta" }
        return parsed.newBuilder().encodedPath("$prefix/models")
            .addPathSegment(model.removePrefix("models/") + ":generateContent").fragment(null).build()
    }

    private fun extension(mime: String): String = when (mime) {
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> "png"
    }

    private data class ImageData(val file: File, val bytes: ByteArray, val mime: String) {
        val extension: String get() = when (mime) { "image/jpeg" -> "jpg"; "image/webp" -> "webp"; "image/gif" -> "gif"; else -> "png" }
        fun base64(): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
        fun dataUrl(): String = "data:$mime;base64,${base64()}"
    }
}
