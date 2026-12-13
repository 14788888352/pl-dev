package t.mma.hooks.items.quoteai

internal fun runWatermarkCases(filter: String) {
    val reply = """{"data":[{"b64_json":"$b64"}]}"""
    for (enabled in listOf(false, true)) for (edit in listOf(false, true)) {
        test("watermark Ark ${if (edit) "edit" else "generate"} enabled=$enabled JSON exact fields", filter) {
            LocalHttp { json(reply) }.use { server ->
                val cfg = config(server.url).copy(imageProtocol = QuoteAiProtocols.ARK_IMAGES, imageRemoveWatermark = enabled)
                val value = if (edit) input(true, true) else input().copy(generateImage = true)
                images(QuoteAiClient().execute(cfg, value, output()))
                val request = only(server)
                eq(request.path, "/api/v3/images/generations", "watermark Ark endpoint unchanged")
                val body = request.json()
                val expected = mutableSetOf("model", "prompt")
                if (edit) expected += "image"
                if (enabled) expected += "watermark"
                eq(body.keySet(), expected, "only documented optional field changes")
                if (enabled) {
                    expect(body.get("watermark") is Boolean, "watermark is JSON Boolean rather than string")
                    eq(body.getBoolean("watermark"), false, "visible provider watermark opted out")
                } else expect(!body.has("watermark"), "default/off keeps provider defaults byte-for-field")
                if (edit) dataUrl(body.getString("image")) else expect(!body.has("image"), "generation remains source-free")
                expect(sourceImage.isFile, "source image never overwritten by watermark option")
            }
        }
    }
    for (protocol in listOf("openai_images", "openai_chat", "openai_responses", "gemini")) {
        for (edit in listOf(false, true)) test("watermark unrelated $protocol ${if (edit) "edit" else "generate"} unchanged request", filter) {
            val captured = mutableListOf<Seen>()
            LocalHttp { json(reply) }.use { server ->
                for (enabled in listOf(false, true)) {
                    val cfg = config(server.url).copy(imageProtocol = protocol, imageRemoveWatermark = enabled)
                    val value = if (edit) input(true, true) else input().copy(generateImage = true)
                    images(QuoteAiClient().execute(cfg, value, output()))
                }
                eq(server.requests.size, 2, "one request per explicitly executed comparison")
                captured += server.requests
            }
            val (off, on) = captured
            eq(on.path, off.path, "unrelated protocol endpoint preserved")
            expect(!on.bytes.toString(Charsets.UTF_8).contains("watermark"), "no guessed watermark field in unrelated protocol")
            if (protocol == "openai_images" && edit) {
                fun normalized(request: Seen): String = request.bytes.toString(Charsets.ISO_8859_1)
                    .replace(request.header("Content-Type").substringAfter("boundary=").trim('"'), "FIXED-BOUNDARY")
                eq(normalized(on), normalized(off), "OpenAI multipart identical after random boundary normalization")
            } else expect(on.json().similar(off.json()), "unrelated JSON request structure unchanged")
        }
    }
    for (protocol in listOf("openai_chat", "openai_responses", "gemini", "anthropic")) {
        test("watermark chat/vision $protocol unchanged with image switch on", filter) {
            LocalHttp { json(success(protocol)) }.use { server ->
                for (enabled in listOf(false, true)) {
                    QuoteAiClient().execute(config(server.url, protocol).copy(imageRemoveWatermark = enabled), input(true), output())
                }
                eq(server.requests.size, 2, "one chat request per explicit call")
                expect(server.requests[0].json().similar(server.requests[1].json()), "chat/vision body unchanged")
                expect(!server.requests[1].bytes.toString(Charsets.UTF_8).contains("watermark"), "image setting absent in chat/vision")
            }
        }
    }
    for (protocol in listOf(QuoteAiProtocols.ARK_IMAGES, "openai_images", "openai_chat", "openai_responses", "gemini")) {
        test("watermark image model catalog $protocol remains body-free GET", filter) {
            LocalHttp {
                json(if (protocol == "gemini") """{"models":[{"name":"models/edit-model","supportedGenerationMethods":["generateContent"]}]}"""
                    else """{"data":[{"id":"edit-model"}]}""")
            }.use { server ->
                val cfg = config(server.url).copy(imageProtocol = protocol, imageRemoveWatermark = true)
                eq(QuoteAiClient().fetchModels(cfg, true), listOf("edit-model"), "catalog still parses selected model")
                expect(QuoteAiClient().testConnection(cfg, true).contains("连接成功"), "test connection remains catalog only")
                eq(server.requests.size, 2, "fetch plus explicit connection test only")
                for (request in server.requests) {
                    eq(request.method, "GET", "catalog uses GET")
                    expect(request.bytes.isEmpty() && !request.path.contains("watermark"), "catalog has no option/body")
                    expect(!request.path.contains("generations") && !request.path.contains("edits"), "catalog never infers")
                }
            }
        }
    }
    for (enabled in listOf(false, true)) {
        test("watermark Ark sticker PNG fallback preserves setting enabled=$enabled", filter) {
            val gif = Base64.getDecoder().decode("R0lGODlhBgAEAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQJCgABACwAAAAABgAEAAAIDAADABhIsKDBgwMDAgAh+QQJDAABACwAAAAABgAEAIEAAP8AAAAAAAAAAAAIDAADABhIsKDBgwMDAgA7")
            val attempts = java.util.concurrent.atomic.AtomicInteger()
            LocalHttp {
                if (attempts.incrementAndGet() == 1) json("""{"error":{"message":"Unsupported input image format: image/gif","param":"image"}}""", 415)
                else json(reply)
            }.use { server ->
                val source = File(root, "watermark-original-$enabled.gif").also { it.writeBytes(gif) }
                val cfg = config(server.url).copy(imageProtocol = QuoteAiProtocols.ARK_IMAGES, imageRemoveWatermark = enabled)
                val value = input(true, true).copy(imageFile = source, emojiSource = true)
                images(QuoteAiClient().execute(cfg, value, output()))
                eq(server.requests.size, 2, "only permitted original-format and PNG attempts")
                for (request in server.requests) {
                    val body = request.json()
                    if (enabled) eq(body.get("watermark"), false, "both requests retain documented Boolean opt-out")
                    else expect(!body.has("watermark"), "off keeps original omission on both requests")
                    eq(request.path, "/api/v3/images/generations", "same Ark generations route")
                }
                expect(server.requests[0].json().getString("image").startsWith("data:image/gif;"), "first request sends original GIF")
                expect(server.requests[1].json().getString("image").startsWith("data:image/png;"), "fallback sends same-source PNG")
                expect(source.readBytes().contentEquals(gif), "watermark option never mutates input pixels")
            }
        }
    }
    for (status in listOf(400, 403, 429, 503)) test("watermark Ark HTTP $status no replay", filter) {
        LocalHttp { json("""{"error":{"message":"request rejected"}}""", status) }.use { server ->
            val cfg = config(server.url).copy(imageProtocol = QuoteAiProtocols.ARK_IMAGES, imageRemoveWatermark = true)
            failure(cfg, input().copy(generateImage = true))
            eq(only(server).json().get("watermark"), false, "failure uses selected setting without fallback/retry")
        }
    }
}
