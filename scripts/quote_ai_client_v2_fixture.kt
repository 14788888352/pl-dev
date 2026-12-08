package t.mma.hooks.items.quoteai

import android.content.Context
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import t.mma.preferences.HchatStorage
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import javax.imageio.ImageIO
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

private const val IMAGE_SECRET = "sk-image-v2-SEPARATE-PRIVATE"

private fun query(request: Seen, name: String): String = request.path.substringAfter('?', "").split('&')
    .firstOrNull { it.substringBefore('=') == name }?.substringAfter('=')?.let { URLDecoder.decode(it, "UTF-8") }.orEmpty()

private fun catalog(protocol: String, ids: List<String>, next: String = ""): String {
    if (protocol == "gemini") return JSONObject().put("models", JSONArray().also { array ->
        ids.forEach { array.put(JSONObject().put("name", "models/$it").put("supportedGenerationMethods", JSONArray().put("generateContent"))) }
    }).also { if (next.isNotBlank()) it.put("nextPageToken", next) }.toString()
    return JSONObject().put("data", JSONArray().also { array -> ids.forEach { array.put(JSONObject().put("id", it)) } })
        .put("has_more", next.isNotBlank()).also { if (next.isNotBlank()) it.put("last_id", next) }.toString()
}

private fun modelAuth(request: Seen, protocol: String, secret: String = SECRET) {
    eq(request.method, "GET", "model listing HTTP GET")
    expect(request.bytes.isEmpty(), "model listing sends no inference body")
    when (protocol) {
        "gemini" -> {
            eq(request.header("x-goog-api-key"), secret, "Gemini models auth")
            eq(request.header("Authorization"), "", "Gemini bearer omitted")
        }
        "anthropic" -> {
            eq(request.header("x-api-key"), secret, "Anthropic models auth")
            eq(request.header("anthropic-version"), "2023-06-01", "Anthropic models version")
            eq(request.header("Authorization"), "", "Anthropic bearer omitted")
        }
        else -> eq(request.header("Authorization"), "Bearer $secret", "OpenAI models auth")
    }
    expect(!request.path.contains(secret), "model list key absent from URL")
}

private fun expectCancelled(error: Throwable?, cfg: QuoteAiConfig) {
    expect(error != null, "cancelled task must fail")
    expect(QuoteAiClient.failureReason(error!!, cfg).contains("取消"), "cancelled task has a truthful short error")
}

private val originalPng: ByteArray by lazy {
    val image = BufferedImage(3072, 2048, BufferedImage.TYPE_INT_RGB)
    try {
        for (y in 0 until image.height) {
            val row = IntArray(image.width) { x ->
                (((x * 13 + y * 7) and 255) shl 16) or (((x / 5 + y * 11) and 255) shl 8) or ((x * 3 xor y * 17) and 255)
            }
            image.setRGB(0, y, image.width, 1, row, 0, image.width)
        }
        ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    } finally { image.flush() }
}

private fun originalInput(): QuoteAiInput = input().copy(imageFile = File(root, "full-resolution-original.png").also {
    it.writeBytes(originalPng)
})

private fun assertOriginalBody(body: JSONObject, protocol: String) {
    val actual = when (protocol) {
        QuoteAiProtocols.ARK_IMAGES -> Base64.getDecoder().decode(body.getString("image").substringAfter(','))
        "openai_chat" -> {
            val image = body.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
                .getJSONObject(1).getJSONObject("image_url")
            eq(image.getString("detail"), "high", "Chat explicitly requests high detail")
            Base64.getDecoder().decode(image.getString("url").substringAfter(','))
        }
        "openai_responses" -> {
            val image = body.getJSONArray("input").getJSONObject(0).getJSONArray("content").getJSONObject(1)
            eq(image.getString("detail"), "high", "Responses explicitly requests high detail")
            Base64.getDecoder().decode(image.getString("image_url").substringAfter(','))
        }
        "anthropic" -> {
            val image = body.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
                .getJSONObject(0).getJSONObject("source")
            eq(image.getString("media_type"), "image/png", "Anthropic full-resolution MIME")
            Base64.getDecoder().decode(image.getString("data"))
        }
        else -> {
            val image = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
                .getJSONObject(1).getJSONObject("inlineData")
            eq(image.getString("mimeType"), "image/png", "Gemini full-resolution MIME")
            Base64.getDecoder().decode(image.getString("data"))
        }
    }
    expect(actual.contentEquals(originalPng), "$protocol sends every original encoded byte unchanged")
    ImageIO.read(actual.inputStream()).let { decoded ->
        expect(decoded != null && decoded.width == 3072 && decoded.height == 2048, "$protocol HTTP body retains full source resolution")
        decoded?.flush()
    }
    val validation = BitmapFactory.decodes.filter { !it.boundsOnly && it.width == 3072 && it.height == 2048 }
    expect(validation.any { it.sample > 1 }, "real sampled decode validates high-resolution input")
    expect(validation.all { it.sample > 1 }, "validation stays memory-bounded instead of decoding a transmitted thumbnail")
}

private fun arkEndpoint(base: String, suffix: String): String {
    val method = QuoteAiClient::class.java.getDeclaredMethod("endpoint", String::class.java, String::class.java, String::class.java)
    method.isAccessible = true
    return method.invoke(QuoteAiClient(), base, suffix, "/api/v3").toString()
}

private fun resolvedImageProtocol(cfg: QuoteAiConfig): String {
    val method = QuoteAiClient::class.java.getDeclaredMethod("connection", QuoteAiConfig::class.java,
        Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
    method.isAccessible = true
    val connection = method.invoke(QuoteAiClient(), cfg, true, false)
    val field = connection.javaClass.getDeclaredField("protocol")
    field.isAccessible = true
    return field.get(connection) as String
}

private fun runArkCases(filter: String) {
    val bases = listOf(
        "" to "/api/v3/images/generations", "/" to "/api/v3/images/generations",
        "/api/v3" to "/api/v3/images/generations", "/api/v3/" to "/api/v3/images/generations",
        "/api/v3/images/generations" to "/api/v3/images/generations",
        "/api/v3/images/edits" to "/api/v3/images/generations",
        "/gateway/api/v3/images/generations?tenant=one" to "/gateway/api/v3/images/generations?tenant=one",
        "/v1/images/generations" to "/v1/images/generations"
    )
    for ((base, expected) in bases) for (edit in listOf(false, true)) {
        test("ark JSON ${if (edit) "edit" else "generate"} actual HTTP $base", filter) {
            LocalHttp { json("""{"data":[{"b64_json":"$b64"}]}""") }.use { server ->
                val cfg = config(server.url).copy(imageBaseUrl = server.url + base,
                    imageProtocol = QuoteAiProtocols.ARK_IMAGES, imageApiKey = IMAGE_SECRET)
                val value = if (edit) input(true, true) else input().copy(generateImage = true,
                    imageFile = File(root, "ark-quoted-source-that-does-not-exist.png"))
                images(QuoteAiClient().execute(cfg, value, output()))
                val request = only(server)
                eq(request.method, "POST", "Ark inference HTTP method")
                eq(request.path, expected, "Ark normalized generations path")
                expect(!request.path.substringBefore('?').endsWith("/images/edits"), "Ark never probes edits")
                eq(request.header("Authorization"), "Bearer $IMAGE_SECRET", "independent Ark image bearer")
                expect(request.header("Content-Type").startsWith("application/json"), "Ark always sends JSON, never multipart")
                val body = request.json()
                eq(body.getString("model"), "edit-model", "Ark selected image model")
                prompt(body.getString("prompt"))
                expect(!body.has("response_format"), "Ark provider-default output format preserved")
                if (edit) dataUrl(body.getString("image")) else expect(!body.has("image"), "new image omits every quoted source")
                expect(!body.has("messages") && !body.has("tools") && !body.has("n"), "Ark uses only supported generations fields")
            }
        }
    }
    for (host in listOf("ark.cn-beijing.volces.com", "ARK.CN-BEIJING.VOLCES.COM", "ark.ap-southeast.bytepluses.com")) {
        test("ark legacy official Images protocol $host", filter) {
            val base = "https://$host"
            val cfg = config(base).copy(imageProtocol = "openai_images")
            eq(QuoteAiProtocols.imageProtocol("openai_images", base), QuoteAiProtocols.ARK_IMAGES, "official legacy selection resolves before inference")
            eq(resolvedImageProtocol(cfg), QuoteAiProtocols.ARK_IMAGES, "production connection selects the Ark JSON branch")
            eq(cfg.imageProtocol, "openai_images", "runtime compatibility leaves existing stored configuration unchanged")
            for (path in listOf("", "/", "/v1", "/v1/images/edits", "/api/v3", "/api/v3/images/generations", "/api/v3/images/edits")) {
                eq(arkEndpoint(base + path, "/images/generations"), "https://${host.lowercase()}/api/v3/images/generations", "official bare/root/full endpoint normalization")
                eq(arkEndpoint(base + path, "/models"), "https://${host.lowercase()}/api/v3/models", "official model list shares the API v3 root")
            }
        }
    }
    test("ark official URL query and exact host boundary", filter) {
        eq(arkEndpoint("https://ark.cn-beijing.volces.com/api/v3/images/edits?tenant=one", "/images/generations"),
            "https://ark.cn-beijing.volces.com/api/v3/images/generations?tenant=one", "existing endpoint query preserved")
        for (base in listOf("https://ark.cn-beijing.volces.com.evil.invalid/api/v3", "https://notark.cn-beijing.volces.com",
            "https://relay.example/?upstream=ark.cn-beijing.volces.com", "https://relay.example/ark.cn-beijing.volces.com",
            "https://ark.cn-beijing.volcengineapi.com")) {
            eq(QuoteAiProtocols.imageProtocol("openai_images", base), "openai_images", "only official data-plane host triggers compatibility")
            eq(resolvedImageProtocol(config(base)), "openai_images", "similar URLs retain OpenAI multipart semantics")
        }
        eq(QuoteAiProtocols.imageProtocol("gemini", "https://ark.cn-beijing.volces.com"), "gemini", "explicit unrelated protocol stays explicit")
    }
    test("ark path alone never converts a third-party OpenAI edit", filter) {
        LocalHttp { json("""{"data":[{"b64_json":"$b64"}]}""") }.use { server ->
            images(QuoteAiClient().execute(config(server.url).copy(imageBaseUrl = server.url + "/api/v3"), input(true, true), output()))
            val request = only(server)
            eq(request.path, "/api/v3/images/edits", "third-party explicit prefix preserved")
            expect(request.header("Content-Type").startsWith("multipart/form-data"), "genuine OpenAI multipart edit preserved")
        }
    }
    test("ark missing edit image fails before HTTP and generate flag wins", filter) {
        LocalHttp { json("""{"data":[{"b64_json":"$b64"}]}""") }.use { server ->
            val cfg = config(server.url).copy(imageProtocol = QuoteAiProtocols.ARK_IMAGES)
            failure(cfg, input(false, true))
            eq(server.requests.size, 0, "Ark missing edit source makes zero inference calls")
            images(QuoteAiClient().execute(cfg, QuoteAiInput("/generate 新图片", "", File(root, "missing-ark.png"), true, true), output()))
            val request = only(server)
            eq(request.path, "/api/v3/images/generations", "explicit generate takes precedence")
            expect(!request.json().has("image"), "generate never reads the missing quote source")
        }
    }
    for (status in listOf(400, 404, 408, 503, 307)) test("ark HTTP $status never falls back retries or duplicates inference", filter) {
        LocalHttp { json("""{"data":[{"b64_json":"$b64"}]}""") }.use { target ->
            LocalHttp { json("""{"error":{"message":"temporary"}}""", status)
                .copy(headers = mapOf("Retry-After" to "0", "Location" to target.url + "/images/edits")) }.use { server ->
                val cfg = config(server.url).copy(imageProtocol = QuoteAiProtocols.ARK_IMAGES)
                expect(failure(cfg, input(true, true)).contains(status.toString()), "Ark HTTP status remains truthful")
                eq(only(server).path, "/api/v3/images/generations", "one generations request even on failure")
                eq(target.requests.size, 0, "no redirected or fallback inference")
            }
        }
    }
    test("ark disconnect never repeats generation", filter) {
        LocalHttp { Reply(disconnect = true) }.use { server ->
            failure(config(server.url).copy(imageProtocol = QuoteAiProtocols.ARK_IMAGES), input(true, true))
            eq(only(server).path, "/api/v3/images/generations", "disconnected Ark inference occurs once")
        }
    }
    for ((base, expected) in listOf("" to "/api/v3/models", "/api/v3" to "/api/v3/models",
        "/api/v3/images/generations" to "/api/v3/models", "/api/v3/images/edits" to "/api/v3/models",
        "/gateway/api/v3/images/generations?tenant=one" to "/gateway/api/v3/models?tenant=one",
        "/v1/images/generations" to "/v1/models")) {
        test("ark actual model discovery and test GET only $base", filter) {
            LocalHttp { json(catalog("ark_images", listOf("edit-model", "second-image", "edit-model"))) }.use { server ->
                val cfg = config(server.url).copy(imageProtocol = QuoteAiProtocols.ARK_IMAGES,
                    imageBaseUrl = server.url + base, imageApiKey = IMAGE_SECRET)
                eq(QuoteAiClient().fetchModels(cfg.copy(imageModel = ""), true), listOf("edit-model", "second-image"), "Ark models normalize and deduplicate")
                expect(QuoteAiClient().testConnection(cfg, true).contains("连接成功"), "Ark test validates selected catalog model")
                eq(server.requests.size, 2, "only fetch and test catalog requests")
                server.requests.forEach { request ->
                    eq(request.path, expected, "same Ark model-list root")
                    modelAuth(request, "ark_images", IMAGE_SECRET)
                }
            }
        }
    }
    test("ark settings save load preserve explicit and legacy image protocol", filter) {
        HchatStorage.reset()
        val context = Context()
        for (protocol in listOf("openai_images", QuoteAiProtocols.ARK_IMAGES)) {
            val cfg = config("https://chat.example/v1").copy(imageBaseUrl = "https://ark.cn-beijing.volces.com/api/v3",
                imageProtocol = protocol, imageApiKey = IMAGE_SECRET)
            QuoteAiSettings.save(context, cfg)
            QuoteAiSettings.saveKeywords(context, "#问", "#画")
            val before = HchatStorage.preferences(context, QuoteAiSettings.PREFS_NAME).commits
            eq(QuoteAiSettings.load(context), cfg, "all saved fields and raw image protocol survive")
            eq(resolvedImageProtocol(cfg), QuoteAiProtocols.ARK_IMAGES, "both new and legacy Ark configuration execute the JSON branch")
            eq(HchatStorage.preferences(context, QuoteAiSettings.PREFS_NAME).commits, before, "runtime alias resolution makes no silent persistent migration")
        }
        HchatStorage.reset()
    }
}

internal fun runV2Cases(filter: String) {
    runArkCases(filter)
    for (protocol in listOf("openai_chat", "openai_responses", "anthropic", "gemini")) {
        test("original full-resolution $protocol HTTP input preserves every byte", filter) {
            BitmapFactory.reset()
            LocalHttp { json(success(protocol)) }.use { server ->
                hasTexts(QuoteAiClient().execute(config(server.url, protocol), originalInput(), output()).text)
                val request = only(server)
                eq(request.path, nativeSuffix(protocol), "original input native endpoint")
                assertOriginalBody(request.json(), protocol)
            }
        }
    }
    for (protocol in listOf("openai_chat", "openai_responses", "gemini", "openai_images", QuoteAiProtocols.ARK_IMAGES)) {
        test("original full-resolution $protocol edit input preserves every byte", filter) {
            BitmapFactory.reset()
            LocalHttp { json("""{"data":[{"b64_json":"$b64"}]}""") }.use { server ->
                val cfg = config(server.url).copy(imageProtocol = protocol)
                images(QuoteAiClient().execute(cfg, originalInput().copy(editImage = true), output()))
                val request = only(server)
                if (protocol == "openai_images") {
                    val boundary = request.header("Content-Type").substringAfter("boundary=").trim('"')
                    val part = request.bytes.toString(Charsets.ISO_8859_1).split("--$boundary")
                        .single { it.contains("name=\"image\"") }.substringAfter("\r\n\r\n").removeSuffix("\r\n")
                    expect(part.toByteArray(Charsets.ISO_8859_1).contentEquals(originalPng), "image edit multipart preserves every original byte")
                } else assertOriginalBody(request.json(), protocol)
            }
        }
    }
    test("v2 config positional source compatibility", filter) {
        val cfg = QuoteAiConfig("url", "key", "openai_chat", "chat", "gemini", "image", "system", 7)
        eq(cfg.timeoutSeconds, 7, "original eighth config argument")
        eq(cfg.imageBaseUrl, "", "new image URL defaults blank")
        eq(cfg.imageApiKey, "", "new image key defaults blank")
        expect(!QuoteAiInput("q", "quoted", null, false).generateImage, "old four-input constructor")
    }
    test("v2 settings legacy blank image model migrates once", filter) {
        HchatStorage.reset()
        val context = Context()
        val prefs = HchatStorage.preferences(context, QuoteAiSettings.PREFS_NAME)
        prefs.edit().putString("base_url", "https://old.example/v1").putString("api_key", SECRET)
            .putString("model", "legacy-chat").putString("image_model", "").putBoolean("enabled", true)
            .putString("keyword", "#旧词").commit()
        val before = prefs.commits
        val cfg = QuoteAiSettings.load(context)
        eq(cfg.imageBaseUrl, "https://old.example/v1", "legacy image URL migrated")
        eq(cfg.imageApiKey, SECRET, "legacy image key migrated")
        eq(cfg.imageModel, "legacy-chat", "legacy blank image model migrated")
        eq(prefs.commits, before + 2, "keyword and image-connection migrations commit synchronously")
        eq(QuoteAiSettings.imageKeyword(context), QuoteAiSettings.DEFAULT_IMAGE_KEYWORD, "legacy image keyword initialized once")
        expect(prefs.contains("image_base_url") && prefs.contains("image_api_key"), "new key presence persisted")
        expect(QuoteAiSettings.isEnabled(context), "enabled preserved")
        eq(QuoteAiSettings.keyword(context), "#旧词", "keyword preserved")
        QuoteAiSettings.load(context)
        eq(prefs.commits, before + 2, "neither keyword nor connection migration repeats")
        QuoteAiSettings.save(context, cfg.copy(imageBaseUrl = "", imageApiKey = "", imageModel = ""))
        val empty = QuoteAiSettings.load(context)
        eq(empty.imageBaseUrl, "", "explicit saved empty image URL preserved")
        eq(empty.imageApiKey, "", "explicit saved empty image key preserved")
        eq(empty.imageModel, "", "explicit cleared image model preserved")
    }
    test("v2 settings legacy selected image model survives migration", filter) {
        HchatStorage.reset()
        val context = Context()
        val prefs = HchatStorage.preferences(context, QuoteAiSettings.PREFS_NAME)
        prefs.edit().putString("base_url", "chat-url").putString("api_key", SECRET).putString("model", "chat-model")
            .putString("image_model", "selected-image").commit()
        eq(QuoteAiSettings.load(context).imageModel, "selected-image", "existing image model retained")
    }
    test("v2 settings partial new prefs preserve intentional blanks", filter) {
        HchatStorage.reset()
        val context = Context()
        val prefs = HchatStorage.preferences(context, QuoteAiSettings.PREFS_NAME)
        prefs.edit().putString("base_url", "chat-url").putString("api_key", SECRET).putString("model", "chat-model")
            .putString("image_base_url", "").putString("image_model", "").commit()
        val cfg = QuoteAiSettings.load(context)
        eq(cfg.imageBaseUrl, "", "existing blank new URL kept")
        eq(cfg.imageApiKey, SECRET, "missing image key migrated individually")
        eq(cfg.imageModel, "", "new schema never refills a cleared model")
    }
    test("v2 settings save all fields and report commit failure", filter) {
        HchatStorage.reset()
        val context = Context()
        val cfg = QuoteAiConfig(" https://chat.example/v1 ", SECRET, "openai_responses", " chat ", "gemini", " image ", "system", 999,
            " https://image.example/v1beta ", IMAGE_SECRET)
        QuoteAiSettings.save(context, cfg)
        val prefs = HchatStorage.preferences(context, QuoteAiSettings.PREFS_NAME)
        eq(prefs.commits, 1, "save uses one synchronous commit")
        eq(QuoteAiSettings.load(context), cfg.copy(baseUrl = cfg.baseUrl.trim(), model = "chat", imageModel = "image", timeoutSeconds = 900,
            imageBaseUrl = cfg.imageBaseUrl.trim()), "save/load all ten config fields")
        prefs.commitResult = false
        expect(runCatching { QuoteAiSettings.save(context, cfg) }.exceptionOrNull() != null, "failed save commit reported")
        HchatStorage.reset()
        val legacy = HchatStorage.preferences(context, QuoteAiSettings.PREFS_NAME)
        legacy.commitResult = false
        expect(runCatching { QuoteAiSettings.load(context) }.exceptionOrNull() != null, "failed migration commit reported")
        HchatStorage.reset()
    }
    test("v2 independent chat image sites models and credentials", filter) {
        LocalHttp { json(success("openai_chat")) }.use { chat ->
            LocalHttp { json("""{"data":[{"b64_json":"$b64"}]}""") }.use { image ->
                val cfg = config(chat.url).copy(imageBaseUrl = image.url, imageApiKey = IMAGE_SECRET)
                hasTexts(QuoteAiClient().execute(cfg, input(), output()).text)
                images(QuoteAiClient().execute(cfg, input(true, true), output()))
                val chatReq = only(chat)
                eq(chatReq.path, "/v1/chat/completions", "chat site path")
                eq(chatReq.header("Authorization"), "Bearer $SECRET", "chat-only key")
                eq(chatReq.json().getString("model"), "test-model", "chat-only model")
                val imageReq = only(image)
                eq(imageReq.path, "/v1/images/edits", "image site path")
                eq(imageReq.header("Authorization"), "Bearer $IMAGE_SECRET", "independent image key")
                expect(imageReq.bytes.toString(Charsets.ISO_8859_1).contains("edit-model"), "independent image model")
                expect(!imageReq.bytes.toString(Charsets.ISO_8859_1).contains(SECRET), "chat key absent from image body")
            }
        }
    }
    for (field in listOf("url", "key", "model")) test("v2 blank independent image $field rejected without chat fallback", filter) {
        LocalHttp { json(success("openai_chat")) }.use { server ->
            val cfg = config(server.url).let { when (field) {
                "url" -> it.copy(imageBaseUrl = "")
                "key" -> it.copy(imageApiKey = "")
                else -> it.copy(imageModel = "")
            } }
            failure(cfg, input(true, true))
            eq(server.requests.size, 0, "incomplete image settings never call chat connection")
        }
    }
    test("v2 image task permits empty chat settings", filter) {
        LocalHttp { json("""{"data":[{"b64_json":"$b64"}]}""") }.use { server ->
            val cfg = config(server.url).copy(baseUrl = "", apiKey = "", model = "", imageApiKey = IMAGE_SECRET)
            images(QuoteAiClient().execute(cfg, input().copy(generateImage = true), output()))
            eq(only(server).header("Authorization"), "Bearer $IMAGE_SECRET", "image task validates only image connection")
        }
    }
    test("v2 openai generate JSON ignores quoted image", filter) {
        LocalHttp { json("""{"data":[{"b64_json":"$b64"}]}""") }.use { server ->
            val cfg = config(server.url).copy(imageApiKey = IMAGE_SECRET)
            val nonexistent = File(root, "quoted-image-that-does-not-exist.png")
            val value = QuoteAiInput("/generate 新图片", "", nonexistent, generateImage = true)
            images(QuoteAiClient().execute(cfg, value, output()))
            val request = only(server)
            eq(request.path, "/v1/images/generations", "text-to-image endpoint")
            expect(request.header("Content-Type").startsWith("application/json"), "generation JSON instead of multipart")
            eq(request.header("Authorization"), "Bearer $IMAGE_SECRET", "generation image auth")
            val body = request.json()
            eq(body.getString("model"), "edit-model", "generation image model")
            eq(body.getString("prompt"), "新图片", "generation command removed")
            expect(!body.has("image") && !body.has("response_format"), "source image and unsupported response format omitted")
        }
    }
    for (protocol in listOf("gemini", "openai_chat", "openai_responses")) {
        for (edit in listOf(false, true)) test("v2 image $protocol ${if (edit) "edit" else "generate"} native body", filter) {
            val response = when (protocol) {
                "gemini" -> """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"image/png","data":"$b64"}}]}}]}"""
                "openai_chat" -> """{"choices":[{"message":{"images":[{"type":"image_url","image_url":{"url":"data:image/png;base64,$b64"}}]}}]}"""
                else -> """{"output":[{"type":"image_generation_call","result":"$b64"}]}"""
            }
            LocalHttp { json(response) }.use { server ->
                val cfg = config(server.url).copy(imageProtocol = protocol, imageApiKey = IMAGE_SECRET)
                val value = input(edit, edit).copy(generateImage = !edit, imageFile = if (edit) sourceImage else File(root, "missing.png"))
                images(QuoteAiClient().execute(cfg, value, output()))
                val request = only(server)
                eq(request.header(if (protocol == "gemini") "x-goog-api-key" else "Authorization"),
                    if (protocol == "gemini") IMAGE_SECRET else "Bearer $IMAGE_SECRET", "native image connection auth")
                val body = request.json()
                when (protocol) {
                    "gemini" -> {
                        eq(request.path, "/v1beta/models/edit-model:generateContent", "image Gemini native endpoint")
                        val modalities = body.getJSONObject("generationConfig").getJSONArray("responseModalities")
                        expect((0 until modalities.length()).map { modalities.getString(it) }.containsAll(listOf("TEXT", "IMAGE")), "image Gemini modalities")
                        eq(body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").length(), if (edit) 2 else 1, "generation omits reference image")
                    }
                    "openai_chat" -> {
                        eq(request.path, "/v1/chat/completions", "image chat endpoint")
                        eq(body.getString("model"), "edit-model", "image chat model")
                        val user = body.getJSONArray("messages").getJSONObject(1)
                        if (edit) eq(user.getJSONArray("content").length(), 2, "image chat edit includes source")
                        else expect(user.get("content") is String, "image chat generation text-only")
                    }
                    else -> {
                        eq(request.path, "/v1/responses", "image responses endpoint")
                        eq(body.getString("model"), "edit-model", "image responses model")
                        eq(body.getJSONArray("tools").getJSONObject(0).getString("type"), "image_generation", "Responses image-generation tool required")
                        eq(body.getJSONArray("input").getJSONObject(0).getJSONArray("content").length(), if (edit) 2 else 1, "Responses source parts")
                    }
                }
            }
        }
    }
    test("v2 anthropic image protocol rejected before HTTP", filter) {
        LocalHttp { json(success("anthropic")) }.use { server ->
            failure(config(server.url).copy(imageProtocol = "anthropic"), input().copy(generateImage = true))
            eq(server.requests.size, 0, "Anthropic excluded from image protocols")
        }
    }
    test("v2 generate text-only result rejected", filter) {
        LocalHttp { json(success("openai_chat")) }.use { server ->
            failure(config(server.url), input().copy(generateImage = true))
            only(server)
        }
    }
    test("v2 progress follows actual request download and final assembly", filter) {
        val stages = CopyOnWriteArrayList<String>()
        LocalHttp { request ->
            eq(stages.lastOrNull(), "下载结果图片", "download callback before image GET")
            expect(request.header("Authorization").isEmpty(), "download no auth")
            Reply(png, contentType = "image/png")
        }.use { image ->
            LocalHttp {
                expect(stages.contains("连接模型") && stages.contains("模型处理中"), "processing after request written before server reply")
                expect(!stages.contains("整理结果") && !stages.contains("下载结果图片"), "future stages withheld")
                json("""{"data":[{"url":"${image.url}/result.png"}]}""")
            }.use { server ->
                images(QuoteAiClient().execute(config(server.url), input().copy(generateImage = true), output()) { stages += it })
                eq(stages.toList(), listOf("连接模型", "模型处理中", "下载结果图片", "整理结果"), "truthful progress sequence")
                only(server); only(image)
            }
        }
    }
    test("v2 inline image does not invent network download stage", filter) {
        val stages = mutableListOf<String>()
        LocalHttp { json("""{"data":[{"b64_json":"$b64"}]}""") }.use { server ->
            images(QuoteAiClient().execute(config(server.url), input().copy(generateImage = true), output()) { stages += it })
            eq(stages, listOf("连接模型", "模型处理中", "整理结果"), "inline images avoid fabricated download progress")
        }
    }
    test("v2 cancellation closes pending real HTTP call", filter) {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        LocalHttp { started.countDown(); release.await(4, TimeUnit.SECONDS); json(success("openai_chat")) }.use { server ->
            val active = QuoteAiClient()
            val cfg = config(server.url, timeout = 8)
            val error = AtomicReference<Throwable?>()
            val result = AtomicReference<QuoteAiResult?>()
            val dir = output()
            val worker = Thread { try { result.set(active.execute(cfg, input(), dir)) } catch (e: Throwable) { error.set(e) } }
            worker.start()
            try {
                expect(started.await(2, TimeUnit.SECONDS), "real request reached HTTP server")
                val start = System.nanoTime()
                active.cancel()
                worker.join(1500)
                expect(!worker.isAlive, "cancel aborts socket without waiting for response")
                expect((System.nanoTime() - start) / 1_000_000 < 1500, "bounded real cancellation time")
                expectCancelled(error.get(), cfg)
                expect(result.get() == null, "cancelled task produces no result")
                expect(dir.listFiles().orEmpty().isEmpty(), "cancelled output directory empty")
                only(server)
            } finally { release.countDown(); active.cancel(); worker.join(2000) }
        }
    }
    test("v2 cancellation prevents future downloads", filter) {
        LocalHttp { Reply(png, contentType = "image/png") }.use { image ->
            LocalHttp { json("""{"data":[{"url":"${image.url}/result.png"}]}""") }.use { server ->
                val active = QuoteAiClient()
                val cfg = config(server.url)
                val dir = output()
                val error = runCatching { active.execute(cfg, input().copy(generateImage = true), dir) { stage -> if (stage == "下载结果图片") active.cancel() } }.exceptionOrNull()
                expectCancelled(error, cfg)
                eq(image.requests.size, 0, "cancel prevents image GET")
                expect(dir.listFiles().orEmpty().isEmpty(), "no stale downloaded image")
                only(server)
            }
        }
    }
    test("v2 cancellation closes pending real image download", filter) {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        LocalHttp { started.countDown(); release.await(4, TimeUnit.SECONDS); Reply(png, contentType = "image/png") }.use { image ->
            LocalHttp { json("""{"data":[{"url":"${image.url}/result.png"}]}""") }.use { server ->
                val active = QuoteAiClient()
                val cfg = config(server.url, timeout = 8)
                val error = AtomicReference<Throwable?>()
                val dir = output()
                val worker = Thread { try { active.execute(cfg, input().copy(generateImage = true), dir) } catch (e: Throwable) { error.set(e) } }
                worker.start()
                try {
                    expect(started.await(2, TimeUnit.SECONDS), "result image GET reached server")
                    active.cancel(); worker.join(1500)
                    expect(!worker.isAlive, "cancel aborts current download socket")
                    expectCancelled(error.get(), cfg)
                    expect(dir.listFiles().orEmpty().isEmpty(), "cancelled download leaves no output")
                    only(server); only(image)
                } finally { release.countDown(); active.cancel(); worker.join(2000) }
            }
        }
    }
    for (interrupt in listOf(false, true)) test("v2 ${if (interrupt) "interrupt" else "cancel"} at final assembly cleans generated files", filter) {
        LocalHttp { json("""{"data":[{"b64_json":"$b64"}]}""") }.use { server ->
            val active = QuoteAiClient()
            val cfg = config(server.url)
            val dir = output()
            val error = AtomicReference<Throwable?>()
            val result = AtomicReference<QuoteAiResult?>()
            val worker = Thread {
                try {
                    result.set(active.execute(cfg, input().copy(generateImage = true), dir) { stage ->
                        if (stage == "整理结果") {
                            if (interrupt) Thread.currentThread().interrupt() else active.cancel()
                        }
                    })
                } catch (e: Throwable) { error.set(e) }
            }
            worker.start(); worker.join(3000)
            expect(!worker.isAlive, "final-stage worker finishes")
            expectCancelled(error.get(), cfg)
            expect(result.get() == null, "no old-generation final result")
            expect(dir.listFiles().orEmpty().isEmpty(), "cancel removes already written output files")
            only(server)
        }
    }
    test("v2 pre-cancel and pre-interrupt produce zero requests", filter) {
        LocalHttp { json(success("openai_chat")) }.use { server ->
            val active = QuoteAiClient().also { it.cancel() }
            val cfg = config(server.url)
            expectCancelled(runCatching { active.execute(cfg, input(), output()) }.exceptionOrNull(), cfg)
            val error = AtomicReference<Throwable?>()
            val worker = Thread {
                Thread.currentThread().interrupt()
                try { QuoteAiClient().execute(cfg, input(), output()) } catch (e: Throwable) { error.set(e) }
            }
            worker.start(); worker.join(2000)
            expectCancelled(error.get(), cfg)
            eq(server.requests.size, 0, "pre-cancelled operations never connect")
        }
    }
    test("v2 one client rejects concurrent task without cancelling active request", filter) {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        LocalHttp { started.countDown(); release.await(4, TimeUnit.SECONDS); json(success("openai_chat")) }.use { server ->
            val active = QuoteAiClient()
            val cfg = config(server.url)
            val error = AtomicReference<Throwable?>()
            val result = AtomicReference<QuoteAiResult?>()
            val worker = Thread { try { result.set(active.execute(cfg, input(), output())) } catch (e: Throwable) { error.set(e) } }
            worker.start()
            try {
                expect(started.await(2, TimeUnit.SECONDS), "first real request started")
                expect(runCatching { active.fetchModels(cfg) }.exceptionOrNull()?.message?.contains("进行中") == true, "concurrent operation rejected")
                release.countDown(); worker.join(2500)
                expect(error.get() == null && result.get() != null, "active request unaffected by second operation")
                only(server)
            } finally { release.countDown(); active.cancel(); worker.join(1500) }
        }
    }
    for (protocol in listOf("openai_chat", "openai_responses", "openai_images", "anthropic", "gemini")) test("v2 fetch models native $protocol auth path", filter) {
        LocalHttp { json(catalog(protocol, listOf("test-model", "second-model", "test-model"))) }.use { server ->
            val cfg = config(server.url, protocol).copy(model = "")
            eq(QuoteAiClient().fetchModels(cfg), listOf("test-model", "second-model"), "model list normalized and deduplicated")
            val request = only(server)
            eq(request.path.substringBefore('?'), if (protocol == "gemini") "/v1beta/models" else "/v1/models", "native list endpoint")
            modelAuth(request, protocol)
            if (protocol == "gemini") eq(query(request, "pageSize"), "100", "Gemini bounded page size")
            if (protocol == "anthropic") eq(query(request, "limit"), "100", "Anthropic bounded page size")
        }
    }
    for ((protocol, base, expected) in listOf(
        Triple("openai_chat", "/gateway/chat/completions", "/gateway/models"),
        Triple("openai_responses", "/v1/responses", "/v1/models"),
        Triple("openai_images", "/v1/images/generations", "/v1/models"),
        Triple("openai_images", "/v1/images/edits", "/v1/models"),
        Triple("anthropic", "/v1/messages", "/v1/models"),
        Triple("gemini", "/v1beta/models/old:generateContent", "/v1beta/models"),
        Triple("gemini", "/gateway/models", "/gateway/models")
    )) test("v2 model catalog endpoint normalization $protocol $base", filter) {
        LocalHttp { json(catalog(protocol, listOf("test-model"))) }.use { server ->
            QuoteAiClient().fetchModels(config(server.url + base, protocol))
            eq(only(server).path.substringBefore('?'), expected, "normalized catalog path")
        }
    }
    for (protocol in listOf("openai_chat", "anthropic", "gemini")) test("v2 native $protocol model pagination", filter) {
        LocalHttp { request ->
            val cursor = query(request, if (protocol == "gemini") "pageToken" else "after_id")
            if (cursor.isBlank()) json(catalog(protocol, listOf("first-model"), "page-two"))
            else { eq(cursor, "page-two", "native next cursor"); json(catalog(protocol, listOf("test-model"))) }
        }.use { server ->
            eq(QuoteAiClient().fetchModels(config(server.url, protocol)), listOf("first-model", "test-model"), "both catalog pages merged")
            eq(server.requests.size, 2, "two catalog pages")
            server.requests.forEach { modelAuth(it, protocol) }
        }
    }
    test("v2 model pagination bounds five pages and repeated cursors", filter) {
        var page = 0
        LocalHttp { page++; json(catalog("gemini", listOf("model-$page"), "token-$page")) }.use { server ->
            eq(QuoteAiClient().fetchModels(config(server.url, "gemini")).size, 5, "at most five pages")
            eq(server.requests.size, 5, "pagination request cap")
        }
        LocalHttp { json(catalog("gemini", listOf("test-model"), "same-cursor")) }.use { server ->
            QuoteAiClient().fetchModels(config(server.url, "gemini"))
            eq(server.requests.size, 2, "repeated next token stops pagination")
        }
    }
    test("v2 model catalog cap and Gemini callable filtering", filter) {
        val ids = (1..600).map { "model-$it" }
        LocalHttp { json(catalog("openai_chat", ids)) }.use { server ->
            eq(QuoteAiClient().fetchModels(config(server.url)).size, 500, "model count cap")
            only(server)
        }
        LocalHttp { json("""{"models":[{"name":"models/embedding","supportedGenerationMethods":["embedContent"]},{"name":"models/test-model","supportedGenerationMethods":["generateContent"]}]}""") }.use { server ->
            eq(QuoteAiClient().fetchModels(config(server.url, "gemini")), listOf("test-model"), "non-generation Gemini models filtered")
        }
    }
    test("v2 image catalog and connection probe use independent site key and model", filter) {
        LocalHttp { json(catalog("openai_chat", listOf("test-model"))) }.use { chat ->
            LocalHttp { json(catalog("openai_chat", listOf("edit-model"))) }.use { image ->
                val cfg = config(chat.url).copy(imageBaseUrl = image.url + "/v1/images/generations", imageApiKey = IMAGE_SECRET)
                eq(QuoteAiClient().fetchModels(cfg, true), listOf("edit-model"), "independent image catalog")
                expect(QuoteAiClient().testConnection(cfg, true).contains("连接成功"), "independent configured image model found")
                eq(chat.requests.size, 0, "image discovery never contacts chat site")
                eq(image.requests.size, 2, "only two GET catalog operations")
                image.requests.forEach { eq(it.path, "/v1/models", "image discovery normalized path"); modelAuth(it, "openai_images", IMAGE_SECRET) }
            }
        }
    }
    for (protocol in listOf("openai_chat", "anthropic", "gemini")) test("v2 test connection verifies selected $protocol model with GET only", filter) {
        LocalHttp { json(catalog(protocol, listOf("test-model"))) }.use { server ->
            val cfg = config(server.url, protocol).let { if (protocol == "gemini") it.copy(model = "models/test-model") else it }
            expect(QuoteAiClient().testConnection(cfg).contains("连接成功"), "true catalog/model conclusion")
            modelAuth(only(server), protocol)
        }
    }
    test("v2 test connection missing model and malformed catalog fail truthfully", filter) {
        LocalHttp { json(catalog("openai_chat", listOf("other-model"))) }.use { server ->
            val error = runCatching { QuoteAiClient().testConnection(config(server.url)) }.exceptionOrNull()
            expect(error?.message?.contains("未找到") == true, "unavailable selected model never reports success")
            modelAuth(only(server), "openai_chat")
        }
        LocalHttp { json("{}") }.use { server ->
            expect(runCatching { QuoteAiClient().testConnection(config(server.url)) }.exceptionOrNull() != null, "malformed catalog never reports success")
        }
    }
    for (status in listOf(401, 429, 503, 307)) test("v2 model HTTP $status no hidden retry redirect or secrets", filter) {
        LocalHttp { json(catalog("openai_chat", listOf("test-model"))) }.use { target ->
            LocalHttp { json("""{"error":{"message":"$SECRET $IMAGE_SECRET"}}""", status).copy(headers = mapOf("Retry-After" to "0", "Location" to target.url + "/next")) }.use { server ->
                val cfg = config(server.url).copy(imageApiKey = IMAGE_SECRET)
                val error = runCatching { QuoteAiClient().testConnection(cfg) }.exceptionOrNull()
                expect(error != null, "catalog HTTP failure")
                val reason = QuoteAiClient.failureReason(error!!, cfg)
                expect(reason.contains(status.toString()), "catalog HTTP status retained")
                expect(!reason.contains(SECRET) && !reason.contains(IMAGE_SECRET), "both secrets redacted")
                only(server); eq(target.requests.size, 0, "catalog redirect not followed")
            }
        }
    }
    test("v2 failureReason redacts both keys before short truncation", filter) {
        val cfg = config("https://example.invalid").copy(imageApiKey = IMAGE_SECRET)
        for (error in listOf(QuoteAiException("校验错误 $SECRET $IMAGE_SECRET"), IllegalArgumentException("参数 $IMAGE_SECRET $SECRET"),
            QuoteAiException("x".repeat(85) + SECRET), QuoteAiException("x".repeat(85) + IMAGE_SECRET))) {
            val reason = QuoteAiClient.failureReason(error, cfg)
            expect(!reason.contains(SECRET) && !reason.contains(IMAGE_SECRET), "redacts both complete keys")
            expect(!reason.contains("sk-image-v2") && !reason.contains("sk-regression"), "no truncated secret prefix")
            expect(reason.length <= 90, "short redacted error")
        }
    }
    test("v2 generate flag wins over edit and ignores missing source", filter) {
        LocalHttp { json("""{"data":[{"b64_json":"$b64"}]}""") }.use { server ->
            images(QuoteAiClient().execute(config(server.url), QuoteAiInput("/generate 新图片", "", File(root, "missing.png"), true, true), output()))
            eq(only(server).path, "/v1/images/generations", "explicit generation takes precedence")
        }
    }
    for (protocol in listOf("openai_chat", "openai_responses")) {
        for (edit in listOf(false, true)) test("v2 $protocol ${if (edit) "edit" else "generate"} markdown image URL download", filter) {
            LocalHttp { Reply(png, contentType = "image/png") }.use { image ->
                val text = "已完成\n![结果图](<${image.url}/result.png> \"图像\")\n结果说明"
                val response = if (protocol == "openai_chat") JSONObject().put("choices", JSONArray().put(JSONObject()
                    .put("message", JSONObject().put("content", text))))
                else JSONObject().put("output", JSONArray().put(JSONObject().put("type", "message").put("content", JSONArray()
                    .put(JSONObject().put("type", "output_text").put("text", text)))))
                LocalHttp { json(response.toString()) }.use { server ->
                    val cfg = config(server.url).copy(imageProtocol = protocol, imageApiKey = IMAGE_SECRET)
                    val result = QuoteAiClient().execute(cfg, input(edit, edit).copy(generateImage = !edit), output())
                    images(result)
                    expect(result.text.contains("已完成") && result.text.contains("结果说明"), "markdown surrounding text preserved")
                    expect(!result.text.contains("result.png") && !result.text.contains("!["), "markdown image reference removed from result text")
                    val download = only(image)
                    for (header in listOf("Authorization", "x-api-key", "x-goog-api-key")) eq(download.header(header), "", "Markdown download omits $header")
                    only(server)
                }
            }
        }
    }
    for (markdown in listOf(false, true)) test("v2 chat image ${if (markdown) "markdown" else "raw"} data URI removed from text", filter) {
        val address = "data:image/png;base64,$b64"
        val text = "生成完成\n" + if (markdown) "![结果图]($address)" else address
        LocalHttp { json(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", text)))).toString()) }.use { server ->
            val result = QuoteAiClient().execute(config(server.url).copy(imageProtocol = "openai_chat"), input().copy(generateImage = true), output())
            images(result)
            eq(result.text, "生成完成", "large image data excluded from returned text")
            only(server)
        }
    }
    test("v2 ordinary links never turn into generated images", filter) {
        LocalHttp { Reply(png, contentType = "image/png") }.use { image ->
            val text = "查看 [普通链接](${image.url}/result.png) 或 ${image.url}/other.png"
            LocalHttp { json(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", text)))).toString()) }.use { server ->
                failure(config(server.url).copy(imageProtocol = "openai_chat"), input().copy(generateImage = true))
                eq(image.requests.size, 0, "only explicit image syntax is downloaded")
                only(server)
            }
        }
    }
    test("v2 duplicate JSON and markdown image URL downloaded once", filter) {
        LocalHttp { Reply(png, contentType = "image/png") }.use { image ->
            val address = image.url + "/result.png"
            val response = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject()
                .put("content", "![图]($address)").put("images", JSONArray().put(JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", address)))))))
            LocalHttp { json(response.toString()) }.use { server ->
                images(QuoteAiClient().execute(config(server.url).copy(imageProtocol = "openai_chat"), input().copy(generateImage = true), output()))
                only(image); only(server)
            }
        }
    }
    test("v2 markdown image cap rejects fifth URL and cleans files", filter) {
        LocalHttp { Reply(png, contentType = "image/png") }.use { image ->
            val text = (1..5).joinToString("\n") { "![图$it](${image.url}/$it.png)" }
            LocalHttp { json(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", text)))).toString()) }.use { server ->
                val dir = output()
                val error = runCatching { QuoteAiClient().execute(config(server.url).copy(imageProtocol = "openai_chat"), input().copy(generateImage = true), dir) }.exceptionOrNull()
                expect(error != null, "five Markdown images rejected")
                eq(image.requests.size, 4, "fifth image never downloaded")
                expect(dir.listFiles().orEmpty().isEmpty(), "partial Markdown image files removed")
                only(server)
            }
        }
    }
    test("v2 model fetch can cancel a real pending catalog request", filter) {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        LocalHttp { started.countDown(); release.await(4, TimeUnit.SECONDS); json(catalog("openai_chat", listOf("test-model"))) }.use { server ->
            val active = QuoteAiClient()
            val cfg = config(server.url, timeout = 8)
            val error = AtomicReference<Throwable?>()
            val worker = Thread { try { active.fetchModels(cfg) } catch (e: Throwable) { error.set(e) } }
            worker.start()
            try {
                expect(started.await(2, TimeUnit.SECONDS), "catalog real request started")
                active.cancel(); worker.join(1500)
                expect(!worker.isAlive, "catalog cancel aborts socket")
                expectCancelled(error.get(), cfg)
                only(server)
            } finally { release.countDown(); active.cancel(); worker.join(1500) }
        }
    }
}
