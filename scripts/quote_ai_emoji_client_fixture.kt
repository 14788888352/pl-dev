package t.mma.hooks.items.quoteai

import android.graphics.BitmapFactory
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO

private fun decode(value: String) = Base64.getDecoder().decode(value)
// Real 6x4, two-frame, transparent GIF/WebP: red first frame, blue second frame.
// Generated and independently decoded by Pillow; WebP decoding alone uses the explicit Android fixture.
private val EMOJI_GIF = decode("R0lGODlhBgAEAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQJCgABACwAAAAABgAEAAAIDAADABhIsKDBgwMDAgAh+QQJDAABACwAAAAABgAEAIEAAP8AAAAAAAAAAAAIDAADABhIsKDBgwMDAgA7")
private val EMOJI_WEBP = decode("UklGRogAAABXRUJQVlA4WAoAAAASAAAABQAAAwAAQU5JTQYAAAAAAAAAAABBTk1GKgAAAAAAAAAAAAUAAAMAAGQAAAJWUDhMEgAAAC8FwAAQDxDzH/MfjPv8RPQ/HEFOTUYqAAAAAAAAAAAABQAAAwAAeAAAAFZQOEwSAAAALwXAABAPEDH/8x+M+/xE9D8c")
private val EMOJI_PNG = decode("iVBORw0KGgoAAAANSUhEUgAAAAYAAAAECAYAAACtBE5DAAAAGklEQVR4nGNkYGBg+A9GqIAJmyBYApsgXgkATLcEBFbbipoAAAAASUVORK5CYII=")
private val EMOJI_JPEG: ByteArray by lazy {
    val image = BufferedImage(6, 4, BufferedImage.TYPE_INT_RGB)
    try { ByteArrayOutputStream().also { ImageIO.write(image, "jpeg", it) }.toByteArray() }
    finally { image.flush() }
}
private val emojiProtocols = listOf("openai_images", "ark_images", "openai_chat", "openai_responses", "gemini")
private fun emojiInput(bytes: ByteArray = EMOJI_GIF, enabled: Boolean = true) = input().copy(
    imageFile = File(root, "emoji-${System.nanoTime()}.bin").also { it.writeBytes(bytes) },
    editImage = true, emojiSource = enabled
)
private fun imageReply() = json("""{"data":[{"b64_json":"$b64"}]}""")
private fun formatError(message: String = "Unsupported input image format: image/gif", status: Int = 415) =
    json(org.json.JSONObject().put("error", org.json.JSONObject().put("message", message).put("param", "image")).toString(), status)
private fun uploaded(request: Seen, protocol: String): Pair<String, ByteArray> {
    if (protocol == "openai_images") {
        val boundary = request.header("Content-Type").substringAfter("boundary=").trim('"')
        val part = request.bytes.toString(Charsets.ISO_8859_1).split("--$boundary")
            .single { it.contains("name=\"image\"") }
        val mime = Regex("Content-Type: ([^\\r\\n]+)").find(part)!!.groupValues[1]
        expect(part.contains("filename=\"quoted.${mime.substringAfter('/').replace("jpeg", "jpg")}\""), "matching multipart filename")
        return mime to part.substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1)
    }
    val body = request.json()
    val url = when (protocol) {
        "ark_images" -> body.getString("image")
        "openai_chat" -> body.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
            .getJSONObject(1).getJSONObject("image_url").getString("url")
        "openai_responses" -> body.getJSONArray("input").getJSONObject(0).getJSONArray("content")
            .getJSONObject(1).getString("image_url")
        "anthropic" -> body.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
            .getJSONObject(0).getJSONObject("source").let {
                "data:${it.getString("media_type")};base64,${it.getString("data")}"
            }
        else -> body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
            .getJSONObject(1).getJSONObject("inlineData").let {
                "data:${it.getString("mimeType")};base64,${it.getString("data")}"
            }
    }
    return url.substringAfter("data:").substringBefore(';') to decode(url.substringAfter(','))
}
private fun assertFrame(bytes: ByteArray, transparent: Boolean = true) {
    ImageIO.read(bytes.inputStream()).let {
        expect(it != null && it.width == 6 && it.height == 4, "full source first-frame dimensions, not preview")
        try {
            if (transparent) {
                expect((it.getRGB(0, 0) ushr 24) == 0, "PNG preserves source transparency")
                expect(it.getRGB(1, 0) == 0xffff0000.toInt(), "first red frame selected, never later blue frame")
            }
        } finally { it?.flush() }
    }
}
private fun assertRecycled() = expect(BitmapFactory.bitmaps.all { it.isRecycled }, "all validation/conversion bitmaps recycled")

internal fun runEmojiCases(filter: String) {
    BitmapFactory.webpFixture = EMOJI_WEBP to EMOJI_PNG
    for ((mime, bytes) in listOf("image/gif" to EMOJI_GIF, "image/webp" to EMOJI_WEBP,
        "image/png" to EMOJI_PNG, "image/jpeg" to EMOJI_JPEG)) for (protocol in emojiProtocols) {
        test("emoji original $mime $protocol byte-exact first request", filter) {
            BitmapFactory.reset()
            LocalHttp { imageReply() }.use { server ->
                val source = emojiInput(bytes)
                images(QuoteAiClient().execute(config(server.url).copy(imageProtocol = protocol), source, output()))
                val (actualMime, actual) = uploaded(only(server), protocol)
                eq(actualMime, mime, "actual encoded input MIME")
                expect(actual.contentEquals(bytes), "complete original encoded bytes untouched, including all animation frames")
                expect(source.imageFile!!.readBytes().contentEquals(bytes), "source snapshot unchanged")
                assertRecycled()
            }
        }
    }
    for ((mime, bytes) in listOf("image/gif" to EMOJI_GIF, "image/webp" to EMOJI_WEBP, "image/jpeg" to EMOJI_JPEG))
        for (protocol in emojiProtocols) test("emoji fallback $mime $protocol same-source PNG once", filter) {
            BitmapFactory.reset()
            val attempts = AtomicInteger()
            val stages = mutableListOf<String>()
            LocalHttp { if (attempts.incrementAndGet() == 1) formatError("Unsupported input image MIME type: $mime") else imageReply() }.use { server ->
                val source = emojiInput(bytes)
                images(QuoteAiClient().execute(config(server.url).copy(imageProtocol = protocol), source, output(), stages::add))
                eq(server.requests.size, 2, "one original inference plus one explicit format compatibility attempt")
                val (originalMime, original) = uploaded(server.requests[0], protocol)
                eq(originalMime, mime, "first request original MIME")
                expect(original.contentEquals(bytes), "first request original bytes")
                val (compatibleMime, compatible) = uploaded(server.requests[1], protocol)
                eq(compatibleMime, "image/png", "retry MIME PNG")
                assertFrame(compatible, mime != "image/jpeg")
                expect(stages.any { it.contains("同一表情首帧PNG") }, "truthful visible static-frame compatibility stage")
                expect(source.imageFile!!.readBytes().contentEquals(bytes), "fallback never overwrites the original")
                eq(server.requests[0].path, server.requests[1].path, "same endpoint and model connection")
                assertRecycled()
            }
        }
    for (status in listOf(400, 415, 422)) test("emoji explicit JSON format rejection HTTP $status admits fallback", filter) {
        val count = AtomicInteger()
        LocalHttp { if (count.incrementAndGet() == 1) formatError(status = status) else imageReply() }.use { server ->
            images(QuoteAiClient().execute(config(server.url), emojiInput(), output()))
            eq(server.requests.size, 2, "accepted explicit format status")
        }
    }
    for (message in listOf("Image MIME type not supported", "Animated image input is not supported",
        "Only PNG image formats are supported", "invalid_image_format")) test("emoji explicit format reason $message", filter) {
        val count = AtomicInteger()
        LocalHttp { if (count.incrementAndGet() == 1) formatError(message) else imageReply() }.use { server ->
            images(QuoteAiClient().execute(config(server.url), emojiInput(), output()))
            eq(server.requests.size, 2, "specific format reason only")
        }
    }
    test("emoji explicit animation JSON without param admits fallback", filter) {
        val count = AtomicInteger()
        LocalHttp { if (count.incrementAndGet() == 1) json("""{"error":{"message":"Animated GIFs are not supported"}}""", 422) else imageReply() }.use { server ->
            images(QuoteAiClient().execute(config(server.url), emojiInput(), output()))
            eq(server.requests.size, 2, "animation is unambiguously an input image format")
        }
    }
    val negatives = listOf(
        "generic400" to json("""{"error":{"message":"invalid request"}}""", 400),
        "empty-body-400" to Reply(ByteArray(0), 400),
        "empty-error-400" to json("""{"error":{}}""", 400),
        "empty-error-message-400" to json("""{"error":{"message":""}}""", 400),
        "size" to formatError("Unsupported image dimensions; reduce size", 400),
        "model" to formatError("Unsupported model for image format", 400),
        "policy" to formatError("Image format unsupported by safety policy", 400),
        "moderation" to formatError("Unsupported image format: moderation rejection", 422),
        "response-format" to formatError("Unsupported response_format for image generation", 400),
        "output-format" to formatError("Unsupported output format for image", 400),
        "prompt-format" to formatError("Unsupported prompt format for image generation", 400),
        "unrelated-format" to json("""{"error":{"message":"Unsupported format","param":"model"}}""", 400),
        "nonjson" to Reply("unsupported image format".toByteArray(), 415, "text/plain"),
        "html" to Reply("<html>unsupported image format</html>".toByteArray(), 415, "text/html"),
        "missing-error" to json("""{"message":"unsupported image format"}""", 415),
        "string-error" to json("""{"error":"unsupported image format"}""", 415),
        "success-error" to formatError(status = 200),
        "empty-result" to json("{}"),
        "text-only-result" to json(success("openai_chat")),
        "business-failure" to json("""{"status":"failed","error":{"message":"Unsupported image format"}}""")
    ) + listOf(401, 403, 408, 429, 500, 503).map { "HTTP$it" to formatError(status = it) }
    for ((name, reply) in negatives) test("emoji no false retry $name", filter) {
        BitmapFactory.reset()
        LocalHttp { reply }.use { server ->
            val dir = output()
            val error = runCatching { QuoteAiClient().execute(config(server.url), emojiInput(), dir) }.exceptionOrNull()
            expect(error != null, "service rejection/empty result remains a failure")
            eq(server.requests.size, if (name == "generic400") 2 else 1,
                if (name == "generic400") "generic invalid-request 400 gets one PNG compatibility retry"
                else "non-format failure remains a single request")
            expect(dir.listFiles().orEmpty().isEmpty(), "failure has no successful result files")
            assertRecycled()
        }
    }
    test("emoji repeated format rejection stops after single PNG fallback", filter) {
        LocalHttp { formatError() }.use { server ->
            expect(runCatching { QuoteAiClient().execute(config(server.url), emojiInput(), output()) }.isFailure, "PNG rejection remains failure")
            eq(server.requests.size, 2, "no third inference")
        }
    }
    for (protocol in listOf("openai_chat", "openai_responses", "anthropic", "gemini")) {
        for ((mime, bytes) in listOf("image/gif" to EMOJI_GIF, "image/webp" to EMOJI_WEBP)) {
            test("emoji recognition $protocol $mime keeps chat model across one fallback", filter) {
                BitmapFactory.reset()
                val attempts = AtomicInteger()
                LocalHttp {
                    if (attempts.incrementAndGet() == 1) formatError("Unsupported input image MIME type: $mime")
                    else json(success(protocol))
                }.use { server ->
                    val input = emojiInput(bytes).copy(editImage = false)
                    val result = QuoteAiClient().execute(config(server.url, protocol), input, output())
                    eq(result.text, "第一段第二段", "vision returns reviewed text")
                    expect(result.images.isEmpty(), "no generated image")
                    eq(server.requests.size, 2, "one original and one PNG")
                    for (request in server.requests) {
                        eq(request.path, nativeSuffix(protocol), "chat endpoint")
                        val body = request.json()
                        if (protocol != "gemini") eq(body.getString("model"), "test-model", "chat model")
                        expect(!body.has("tools") && !body.has("generationConfig"), "no image generation tools")
                    }
                    val (firstMime, original) = uploaded(server.requests.first(), protocol)
                    eq(firstMime, mime, "original sticker format")
                    expect(original.contentEquals(bytes), "full sticker uploaded for recognition")
                    val (secondMime, png) = uploaded(server.requests.last(), protocol)
                    eq(secondMime, "image/png", "recognition retry format")
                    assertFrame(png)
                    assertRecycled()
                }
            }
        }
        test("emoji recognition $protocol never retries auth failure", filter) {
            LocalHttp { formatError(status = 401) }.use { server ->
                val input = emojiInput().copy(editImage = false)
                expect(runCatching { QuoteAiClient().execute(config(server.url, protocol), input, output()) }.isFailure, "auth fails")
                only(server)
            }
        }
    }
    for (mode in listOf("ordinary-image", "ordinary-chat", "generate", "png")) test("emoji unchanged scope $mode", filter) {
        BitmapFactory.reset()
        val source = when (mode) {
            "ordinary-image" -> emojiInput(enabled = false)
            "ordinary-chat" -> emojiInput(enabled = false).copy(editImage = false)
            "generate" -> emojiInput().copy(generateImage = true)
            else -> emojiInput(EMOJI_PNG)
        }
        LocalHttp { formatError() }.use { server ->
            expect(runCatching { QuoteAiClient().execute(config(server.url), source, output()) }.isFailure, "original failure semantics retained")
            only(server)
            expect(BitmapFactory.decodes.none { !it.boundsOnly && it.sample == 1 && it.width == 6 && it.height == 4 } || mode != "generate", "pure generation ignores input")
            assertRecycled()
        }
    }
    test("emoji timeout never retries format compatibility", filter) {
        LocalHttp { formatError().copy(delayMs = 2400) }.use { server ->
            expect(runCatching { QuoteAiClient().execute(config(server.url, timeout = 1), emojiInput(), output()) }.isFailure, "timeout fails")
            only(server)
        }
    }
    for (cancelAt in listOf("progress", "decode", "compress", "retry-progress")) test("emoji cancellation at $cancelAt blocks second request and recycles", filter) {
        BitmapFactory.reset()
        val active = QuoteAiClient()
        when (cancelAt) {
            "decode" -> BitmapFactory.beforeDecodeByteArray = { if (it?.inPreferredConfig != null) active.cancel() }
            "compress" -> BitmapFactory.beforeCompress = { active.cancel() }
        }
        try {
            LocalHttp { formatError() }.use { server ->
                val dir = output()
                val error = runCatching { active.execute(config(server.url), emojiInput(), dir) { stage ->
                    if (cancelAt == "progress" && stage.contains("正在转换") || cancelAt == "retry-progress" && stage.contains("连接模型（")) active.cancel()
                } }.exceptionOrNull()
                expect(error?.message?.contains("取消") == true, "cancellation preserved")
                only(server)
                expect(dir.listFiles().orEmpty().isEmpty(), "cancel leaves no generated output")
                assertRecycled()
            }
        } finally { BitmapFactory.reset() }
    }
    for (interruptAt in listOf("decode", "compress")) test("emoji thread interruption during $interruptAt blocks fallback and recycles", filter) {
        BitmapFactory.reset()
        if (interruptAt == "decode") BitmapFactory.beforeDecodeByteArray = { if (it?.inPreferredConfig != null) Thread.currentThread().interrupt() }
        else BitmapFactory.beforeCompress = { Thread.currentThread().interrupt() }
        try {
            LocalHttp { formatError() }.use { server ->
                val error = runCatching { QuoteAiClient().execute(config(server.url), emojiInput(), output()) }.exceptionOrNull()
                val interrupted = Thread.interrupted() // Clear for subsequent tests, after capturing preservation.
                expect(interrupted && error?.message?.contains("取消") == true, "thread interrupt remains set and cancels conversion")
                only(server)
                assertRecycled()
            }
        } finally { Thread.interrupted(); BitmapFactory.reset() }
    }
    test("emoji cancellation closes pending fallback HTTP call", filter) {
        BitmapFactory.reset()
        val active = QuoteAiClient()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val count = AtomicInteger()
        LocalHttp {
            if (count.incrementAndGet() == 1) formatError()
            else { entered.countDown(); release.await(5, TimeUnit.SECONDS); imageReply() }
        }.use { server ->
            val cfg = config(server.url)
            val dir = output()
            val error = AtomicReference<Throwable?>()
            val worker = Thread { try { active.execute(cfg, emojiInput(), dir) } catch (e: Throwable) { error.set(e) } }
            worker.start()
            try {
                expect(entered.await(4, TimeUnit.SECONDS), "second real HTTP request entered")
                active.cancel(); worker.join(1500)
                expect(!worker.isAlive && error.get()?.message?.contains("取消") == true, "fallback call cancelled promptly")
                eq(server.requests.size, 2, "cancel never creates a third request")
                expect(dir.listFiles().orEmpty().isEmpty(), "no cancelled result output")
                assertRecycled()
            } finally { release.countDown(); active.cancel(); worker.join(2000) }
        }
    }
    for (failure in listOf("pixels", "allocation", "output-cap", "compress-oom", "compress-error")) test("emoji bounded conversion $failure fails before second request", filter) {
        BitmapFactory.reset()
        var source = emojiInput()
        if (failure == "pixels") {
            val large = BufferedImage(2100, 2100, BufferedImage.TYPE_BYTE_INDEXED)
            try {
                source = emojiInput(ByteArrayOutputStream().also { ImageIO.write(large, "gif", it) }.toByteArray())
            } finally { large.flush() }
        }
        when (failure) {
            "allocation" -> BitmapFactory.allocationOverride = 17 * 1024 * 1024
            "output-cap" -> BitmapFactory.beforeCompress = { stream ->
                val buffer = ByteArray(8192)
                repeat(2561) { stream.write(buffer) }
            }
            "compress-oom" -> BitmapFactory.beforeCompress = { throw OutOfMemoryError("fixture OOM") }
            "compress-error" -> BitmapFactory.beforeCompress = { throw java.io.IOException("fixture encoder failure") }
        }
        try {
            LocalHttp { formatError() }.use { server ->
                val dir = output()
                expect(runCatching { QuoteAiClient().execute(config(server.url), source, dir) }.isFailure, "bounded conversion stops")
                only(server)
                expect(dir.listFiles().orEmpty().isEmpty(), "conversion failure creates no result")
                assertRecycled()
                if (failure == "pixels") expect(BitmapFactory.decodes.none { !it.boundsOnly && it.width == 2100 && it.sample == 1 }, "pixel bound checked before full-frame allocation")
            }
        } finally { BitmapFactory.reset() }
    }
    BitmapFactory.webpFixture = null
}
