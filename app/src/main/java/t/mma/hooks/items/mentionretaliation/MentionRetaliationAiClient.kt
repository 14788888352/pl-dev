package t.mma.hooks.items.mentionretaliation

import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/** Independent, stateless OpenAI-compatible connection. Never shares chat histories or credentials. */
internal class MentionRetaliationAiClient : AutoCloseable {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS).retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false).build()
    @Volatile private var closed = false
    private val stateLock = Any()
    private val calls = HashSet<Call>()

    fun generate(config: MentionRetaliationConfig, content: String): String {
        if (closed) return ""
        try {
            val url = endpoint(config.aiBaseUrl)
            require(config.aiModel.isNotBlank())
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", config.aiPrompt.ifBlank {
                    MentionRetaliationSettings.DEFAULT_AI_PROMPT
                }))
                .put(JSONObject().put("role", "user").put("content", content.take(8_000)))
            val body = JSONObject().put("model", config.aiModel).put("messages", messages)
                .put("stream", false).put("max_tokens", 600)
            val request = Request.Builder().url(url).header("Content-Type", "application/json")
                .apply { if (config.aiApiKey.isNotBlank()) header("Authorization", "Bearer ${config.aiApiKey}") }
                .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
            val call = client.newCall(request)
            synchronized(stateLock) {
                if (closed) { call.cancel(); return "" }
                calls.add(call)
            }
            try { return call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("AI接口HTTP ${response.code}")
                val source = response.body ?: throw IOException("AI接口响应为空")
                if (source.contentLength() > MAX_RESPONSE_BYTES) throw IOException("AI接口响应过大")
                val output = ByteArrayOutputStream()
                source.byteStream().use { input ->
                    val buffer = ByteArray(8_192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (closed) return ""
                        if (output.size() + count > MAX_RESPONSE_BYTES) throw IOException("AI接口响应过大")
                        output.write(buffer, 0, count)
                    }
                }
                val message = JSONObject(output.toString("UTF-8")).optJSONArray("choices")
                    ?.optJSONObject(0)?.optJSONObject("message") ?: return ""
                when (val text = message.opt("content")) {
                    is String -> text
                    is JSONArray -> (0 until text.length()).mapNotNull { index ->
                        text.optJSONObject(index)?.takeIf { it.optString("type") == "text" }?.optString("text")
                    }.joinToString("")
                    else -> ""
                }.trim().take(2_000)
            } } finally { synchronized(stateLock) { calls.remove(call) } }
        } catch (error: Exception) {
            // HTTP libraries can include URLs, auth data or remote bodies in their messages.
            // Log only a fixed local reason and exception class, never the original request/body.
            throw IOException("AI请求失败（${error.javaClass.simpleName}）")
        }
    }

    override fun close() {
        synchronized(stateLock) {
            closed = true
            calls.forEach { it.cancel() }
        }
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 1_048_576
        internal fun endpoint(base: String): HttpUrl {
            val raw = URI(base.trim())
            require(raw.rawUserInfo == null && raw.rawQuery == null && raw.rawFragment == null)
            val url = base.trim().toHttpUrl()
            require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
            val path = url.encodedPath.trimEnd('/')
            val endpoint = when {
                path.endsWith("/chat/completions") -> path
                path.isEmpty() -> "/v1/chat/completions"
                else -> "$path/chat/completions"
            }
            return url.newBuilder().encodedPath(endpoint).build()
        }
    }
}
