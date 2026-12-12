package t.mma.hooks.items.mentionretaliation

import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

// No remote addresses: every listener is explicitly IPv4 loopback and every
// generate() URL comes from one of these ephemeral local servers.
private const val SECRET = "sk-mention-fixture-private"
private var assertions = 0
private var cases = 0
private val failures = mutableListOf<String>()
private fun expect(value: Boolean, label: String) { assertions++; check(value) { label } }
private fun eq(actual: Any?, expected: Any?, label: String) = expect(actual == expected, "$label: expected=$expected actual=$actual")
private fun test(name: String, body: () -> Unit) {
    cases++
    try { body(); println("PASS $name") }
    catch (error: Throwable) {
        val detail = "${error.javaClass.simpleName}: ${error.message}".replace(SECRET, "[REDACTED]")
        failures += "$name: $detail"
        println("FAIL $name: $detail")
        error.stackTrace.take(4).forEach { println("  at $it") }
    }
}
private data class Seen(val method: String, val path: String, val authorization: String?, val contentType: String?, val body: String)
private data class Reply(val status: Int = 200, val body: String = success("本地回复"), val chunked: Boolean = false,
                         val headers: Map<String, String> = emptyMap(), val await: CountDownLatch? = null,
                         val streamGate: CountDownLatch? = null, val streamStarted: CountDownLatch? = null)
private fun success(content: String) = JSONObject().put("choices", JSONArray().put(
    JSONObject().put("message", JSONObject().put("content", content)))).toString()
private class LocalHttp(private val responder: (Seen) -> Reply) : AutoCloseable {
    private val executor = Executors.newCachedThreadPool { task -> Thread(task, "mention-http-fixture").apply { isDaemon = true } }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val requests = CopyOnWriteArrayList<Seen>()
    val arrived = CountDownLatch(1)
    val url: String get() = "http://127.0.0.1:${server.address.port}"
    init {
        eq(server.address.address.hostAddress, "127.0.0.1", "listener is loopback only")
        server.executor = executor
        server.createContext("/") { exchange ->
            try {
                val request = Seen(exchange.requestMethod, exchange.requestURI.toString(),
                    exchange.requestHeaders.getFirst("Authorization"), exchange.requestHeaders.getFirst("Content-Type"),
                    exchange.requestBody.use { it.readBytes().toString(Charsets.UTF_8) })
                requests += request
                arrived.countDown()
                val response = responder(request)
                if (response.await != null && !response.await.await(8, TimeUnit.SECONDS)) throw IOException("fixture gate timeout")
                response.headers.forEach { (key, value) -> exchange.responseHeaders.set(key, value) }
                exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
                val bytes = response.body.toByteArray(Charsets.UTF_8)
                // HttpServer uses 0 for chunked and -1 for an empty body.
                exchange.sendResponseHeaders(response.status, if (response.chunked) 0 else if (bytes.isEmpty()) -1 else bytes.size.toLong())
                exchange.responseBody.use { output ->
                    if (response.streamGate != null) {
                        val split = minOf(bytes.size, 128)
                        output.write(bytes, 0, split)
                        output.flush()
                        response.streamStarted?.countDown()
                        if (!response.streamGate.await(8, TimeUnit.SECONDS)) throw IOException("fixture stream gate timeout")
                        output.write(bytes, split, bytes.size - split)
                    } else output.write(bytes)
                }
            } catch (_: Exception) { exchange.close() }
        }
        server.start()
    }
    override fun close() { server.stop(0); executor.shutdownNow() }
}
private fun config(url: String, key: String = SECRET, prompt: String = "仅回复一句", model: String = "fixture-model") =
    MentionRetaliationConfig(aiEnabled = true, aiBaseUrl = url, aiApiKey = key, aiModel = model, aiPrompt = prompt)
private fun only(server: LocalHttp): Seen {
    eq(server.requests.size, 1, "single HTTP request, no retry")
    return server.requests.single()
}
private fun noLeak(error: Throwable) {
    val diagnostic = error.stackTraceToString()
    expect(!diagnostic.contains(SECRET), "diagnostics omit secret")
    expect(!diagnostic.contains("remote-sensitive-body"), "diagnostics omit remote response")
    eq(error.cause, null, "sanitized exception has no raw request cause")
}
private fun failure(client: MentionRetaliationAiClient, cfg: MentionRetaliationConfig): Throwable {
    val error = runCatching { client.generate(cfg, "触发消息") }.exceptionOrNull()
    expect(error is IOException, "failure returns IOException")
    return requireNotNull(error).also(::noLeak)
}

fun main() {
    test("root, /v1, arbitrary prefix and complete endpoints preserve path") {
        for ((suffix, path) in listOf(
            "" to "/v1/chat/completions", "/" to "/v1/chat/completions",
            "/v1" to "/v1/chat/completions", "/v1/" to "/v1/chat/completions",
            "/proxy/tenant" to "/proxy/tenant/chat/completions",
            "/proxy/tenant/" to "/proxy/tenant/chat/completions",
            "/chat/completions" to "/chat/completions",
            "/api/v1/chat/completions/" to "/api/v1/chat/completions")) {
            LocalHttp { Reply() }.use { server ->
                MentionRetaliationAiClient().use { client ->
                    eq(client.generate(config("  ${server.url}$suffix  "), "你好"), "本地回复", "response")
                }
                eq(only(server).path, path, "normalized endpoint $suffix")
            }
        }
    }
    test("userinfo, password, query, fragment and non-HTTP reject before HTTP") {
        LocalHttp { Reply() }.use { server ->
            val authority = server.url.removePrefix("http://")
            for (url in listOf("http://user@$authority", "http://user:pass@$authority", "http://@$authority", "http://:@$authority", "${server.url}?x=$SECRET",
                "${server.url}?", "${server.url}#sensitive", "${server.url}#", "ftp://$authority", "", "://broken")) {
                MentionRetaliationAiClient().use { client -> failure(client, config(url)) }
            }
            eq(server.requests.size, 0, "rejected URLs send zero requests")
        }
    }
    test("Bearer optional, POST JSON messages/model/stream/max_tokens") {
        for (key in listOf(SECRET, "", "   ")) {
            LocalHttp { Reply() }.use { server ->
                MentionRetaliationAiClient().use { client -> client.generate(config(server.url, key), "群内触发内容") }
                val seen = only(server)
                eq(seen.method, "POST", "HTTP method")
                eq(seen.authorization, if (key.isBlank()) null else "Bearer $SECRET", "Authorization")
                expect(seen.contentType.orEmpty().startsWith("application/json"), "JSON content type")
                expect(!seen.path.contains(SECRET) && !seen.body.contains(SECRET), "key exists only in auth header")
                val json = JSONObject(seen.body)
                eq(json.keySet(), setOf("model", "messages", "stream", "max_tokens"), "request fields")
                eq(json.getString("model"), "fixture-model", "model")
                eq(json.getBoolean("stream"), false, "non-streaming")
                eq(json.getInt("max_tokens"), 600, "token limit")
                val messages = json.getJSONArray("messages")
                eq(messages.length(), 2, "fresh request contains only two messages")
                eq(messages.getJSONObject(0).getString("role"), "system", "system role")
                eq(messages.getJSONObject(0).getString("content"), "仅回复一句", "custom prompt")
                eq(messages.getJSONObject(1).getString("role"), "user", "user role")
                eq(messages.getJSONObject(1).getString("content"), "群内触发内容", "user content")
            }
        }
    }
    test("default prompt, bounded input/output and stateless conversation") {
        LocalHttp { Reply(body = success(" \n" + "回".repeat(2100) + "  ")) }.use { server ->
            MentionRetaliationAiClient().use { client ->
                eq(client.generate(config(server.url, prompt = " \t"), "入".repeat(9000)), "回".repeat(2000), "trimmed bounded output")
                client.generate(config(server.url), "第二条")
            }
            eq(server.requests.size, 2, "two direct requests")
            val first = JSONObject(server.requests[0].body).getJSONArray("messages")
            eq(first.getJSONObject(0).getString("content"), MentionRetaliationSettings.DEFAULT_AI_PROMPT, "real settings default prompt")
            eq(first.getJSONObject(1).getString("content").length, 8000, "bounded input")
            val second = JSONObject(server.requests[1].body).getJSONArray("messages")
            eq(second.length(), 2, "history never appended")
            eq(second.getJSONObject(1).getString("content"), "第二条", "second request independent")
        }
    }
    test("blank model rejects before request") {
        LocalHttp { Reply() }.use { server ->
            MentionRetaliationAiClient().use { client -> failure(client, config(server.url, model = " \t")) }
            eq(server.requests.size, 0, "blank model sends zero requests")
        }
    }
    test("string and text-parts response parsing ignores other parts") {
        val parts = JSONArray().put(JSONObject().put("type", "text").put("text", " 甲"))
            .put(JSONObject().put("type", "image_url").put("text", "忽略"))
            .put("invalid part").put(JSONObject().put("type", "text").put("text", "乙 "))
        val body = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", parts)))).toString()
        LocalHttp { Reply(body = body) }.use { server ->
            MentionRetaliationAiClient().use { client -> eq(client.generate(config(server.url), "触发"), "甲乙", "text parts") }
            only(server)
        }
    }
    test("HTTP failures redact response/key and never retry") {
        for (status in listOf(400, 401, 403, 429, 500, 503)) {
            LocalHttp { Reply(status, "remote-sensitive-body $SECRET") }.use { server ->
                MentionRetaliationAiClient().use { client -> failure(client, config(server.url)) }
                only(server)
            }
        }
    }
    test("empty HTTP body and malformed JSON fail, missing/empty content yields empty") {
        for (body in listOf("", "not-json $SECRET remote-sensitive-body")) {
            LocalHttp { Reply(body = body) }.use { server ->
                MentionRetaliationAiClient().use { client -> failure(client, config(server.url)) }
                only(server)
            }
        }
        for (body in listOf("{}", "{\"choices\":[]}", "{\"choices\":[{}]}", success(" \n\t"),
            "{\"choices\":[{\"message\":{\"content\":null}}]}", "{\"choices\":[{\"message\":{\"content\":[]}}]}")) {
            LocalHttp { Reply(body = body) }.use { server ->
                MentionRetaliationAiClient().use { client -> eq(client.generate(config(server.url), "触发"), "", "empty semantic content") }
                only(server)
            }
        }
    }
    test("oversized known-length and chunked responses rejected") {
        for (chunked in listOf(false, true)) {
            LocalHttp { Reply(body = success("大".repeat(400_000)), chunked = chunked) }.use { server ->
                MentionRetaliationAiClient().use { client -> failure(client, config(server.url)) }
                only(server)
            }
        }
    }
    test("cross-origin redirects 301/302/303/307/308 never forward key or request") {
        for (status in listOf(301, 302, 303, 307, 308)) {
            LocalHttp { Reply() }.use { destination ->
                LocalHttp { Reply(status, "redirect", headers = mapOf("Location" to "${destination.url}/sink")) }.use { source ->
                    MentionRetaliationAiClient().use { client -> failure(client, config(source.url)) }
                    eq(only(source).authorization, "Bearer $SECRET", "source has auth")
                    eq(destination.requests.size, 0, "redirect target received no request or key")
                }
            }
        }
    }
    test("same-origin redirect also disabled") {
        lateinit var origin: LocalHttp
        origin = LocalHttp { seen -> if (seen.path == "/sink") Reply() else Reply(307, "redirect", headers = mapOf("Location" to "${origin.url}/sink")) }
        origin.use { server ->
            MentionRetaliationAiClient().use { client -> failure(client, config(server.url)) }
            eq(only(server).path, "/v1/chat/completions", "same-origin not followed")
        }
    }
    test("close cancels active request promptly and closed client issues no requests") {
        val release = CountDownLatch(1)
        LocalHttp { Reply(await = release) }.use { server ->
            val client = MentionRetaliationAiClient()
            val result = AtomicReference<Result<String>>()
            val done = CountDownLatch(1)
            val thread = Thread({ result.set(runCatching { client.generate(config(server.url), "待取消") }); done.countDown() }, "mention-cancel-fixture").apply { isDaemon = true }
            try {
                thread.start()
                expect(server.arrived.await(5, TimeUnit.SECONDS), "active request reached loopback")
                client.close()
                expect(done.await(3, TimeUnit.SECONDS), "cancellation completes before normal 30s timeout")
                val outcome = result.get()
                expect(outcome != null && (outcome.isFailure || outcome.getOrNull() == ""), "cancel yields no generated text")
                outcome?.exceptionOrNull()?.let(::noLeak)
                eq(client.generate(config(server.url), "关闭后"), "", "closed client returns empty")
                eq(only(server).authorization, "Bearer $SECRET", "only original request carries auth")
                client.close()
            } finally { release.countDown(); client.close() }
        }
    }
    test("close cancels streaming body read without returning partial text") {
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        LocalHttp { Reply(body = success("分片".repeat(2000)), chunked = true, streamGate = release, streamStarted = started) }.use { server ->
            val client = MentionRetaliationAiClient()
            val result = AtomicReference<Result<String>>()
            val done = CountDownLatch(1)
            val thread = Thread({ result.set(runCatching { client.generate(config(server.url), "流式取消") }); done.countDown() }, "mention-body-cancel-fixture").apply { isDaemon = true }
            try {
                thread.start()
                expect(started.await(5, TimeUnit.SECONDS), "response headers and first body bytes arrived")
                client.close()
                expect(done.await(3, TimeUnit.SECONDS), "body read cancelled promptly")
                val outcome = result.get()
                expect(outcome != null && (outcome.isFailure || outcome.getOrNull() == ""), "cancel never exposes partial text")
                outcome?.exceptionOrNull()?.let(::noLeak)
                only(server)
            } finally { release.countDown(); client.close() }
        }
    }
    println("RESULT mention retaliation real AI client: $cases cases, $assertions assertions, ${failures.size} failures")
    if (failures.isNotEmpty()) throw AssertionError(failures.joinToString("\n"))
}
