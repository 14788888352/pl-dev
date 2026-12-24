package t.mma.hooks.items.encryptedbadge

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import com.tencent.mm.ui.chatting.viewitems.TestHolder
import de.robv.android.xposed.XC_MethodHook
import t.mma.R
import t.mma.hooks.api.core.*
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.HookRegistry
import t.mma.preferences.HchatStorage
import java.io.File
import java.nio.ByteBuffer
import java.util.Base64
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private typealias Decision = ZdyMediaSource.Decision
private var assertions = 0
private var cases = 0
private val failures = mutableListOf<String>()
private lateinit var directory: File
private var verbose = false
private fun expect(value: Boolean, label: String) { assertions++; check(value) { label } }
private fun equal(actual: Any?, expected: Any?, label: String) = expect(actual == expected, "$label: expected=$expected actual=$actual")
private fun value(source: Any, name: String): Any? {
    var type: Class<*>? = source.javaClass
    while (type != null) {
        type.declaredFields.firstOrNull { it.name == name }?.let { return it.apply { isAccessible = true }.get(source) }
        type = type.superclass
    }
    error("Missing actual production field $name on ${source.javaClass.name}")
}
private fun call(source: Any, name: String) = source.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(source)
private fun compact(size: Int = 219) = ByteArray(size).also {
    Random(99).nextBytes(it); "HCBIN1\n".toByteArray(Charsets.US_ASCII).copyInto(it); it[7] = 0
}
private fun encryptedText(): String = buildString {
    append("加密展示\u2063\u2063\u2060\u2063")
    for (byte in compact()) for (bit in 7 downTo 0) append(if ((byte.toInt() ushr bit) and 1 == 0) '\u200B' else '\u200C')
    append("\u2063\u2060\u2063\u2063")
}
private fun escapedCipher(size: Int = 30_000): String {
    val bytes = ByteArray(size); Random(77).nextBytes(bytes)
    return Base64.getEncoder().encodeToString(bytes).replace("+", "%2B").replace("=", "%3D")
}
private fun file(name: String, bytes: ByteArray) = File(directory, name).also { it.writeBytes(bytes) }
private fun cover(payload: ByteArray = compact()): ByteArray =
    byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xd9.toByte()) +
        "WMKCOVER1\u0000".toByteArray(Charsets.US_ASCII) + payload +
        ByteBuffer.allocate(8).putLong(payload.size.toLong()).array() + "HCHATCOVER2".toByteArray(Charsets.US_ASCII)
private fun attachmentXml(size: Int, name: String = "20261222_120000.jpg", metadata: String = "") =
    "<msg><appmsg><title>$name</title><type>6</type><appattach><totallen>$size</totallen>" +
        "<attachid>selected-file</attachid></appattach>$metadata</appmsg></msg>"
private fun modernHost() { WeChatApis.hostVersion.name = "8.0.80"; WeChatApis.hostVersion.code = 3220L }
private fun image(id: Long = 1) = NativeRecord(id, "room@chatroom", 3, "<img/>", "image-token-$id")
private fun text(id: Long = 1, body: String = encryptedText()) = NativeRecord(id, "room@chatroom", 1, body)
private fun copy(record: NativeRecord) = NativeRecord(record.field_msgId, record.field_talker, record.field_type,
    record.field_content, record.field_imgPath, record.field_isSend, record.field_msgSvrId)
private fun message(record: NativeRecord) = ZdyMediaSource.Message(WeChatApis.current.id, record.field_msgId,
    record.field_msgSvrId, record.field_talker, record.field_type, record.field_content, record.field_imgPath,
    record.field_isSend == 1, record)
private fun quoteXml(type: Int, content: String, id: Long = 500): String =
    "<msg><appmsg><title>普通回复</title><type>57</type><refermsg><type>$type</type><svrid>$id</svrid>" +
        "<content><![CDATA[${content.replace("]]>", "]]]]><![CDATA[>")}]]></content></refermsg></appmsg></msg>"
private class Surface : Drawable() {
    override fun draw(c: Canvas) {}
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    override fun getOpacity() = 0
}
private class Gate(private val worker: ThreadPoolExecutor) : AutoCloseable {
    private val entered = CountDownLatch(1)
    private val release = CountDownLatch(1)
    init {
        worker.execute {
            entered.countDown()
            try { check(release.await(8, TimeUnit.SECONDS)) { "Test gate expired" } }
            catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        check(entered.await(5, TimeUnit.SECONDS)) { "Real worker did not reach gate" }
    }
    override fun close() { release.countDown() }
}
private class Environment : AutoCloseable {
    val context = Context()
    val root = ViewGroup(context)
    val body = View(context).also { it.id = 101; it.x = 35; it.y = 35; it.width = 180; it.height = 65 }
    val holder = TestHolder(root, body)
    val renderer: EncryptedMessageBadgeRenderer
    val worker: ThreadPoolExecutor
    val handler: Handler
    private var closed = false
    init {
        Looper.getMainLooper()
        SystemClock.now = 10_000
        WeChatApis.reset(); HchatStorage.reset()
        WeChatApis.hostVersion.name = "8.0.78"; WeChatApis.hostVersion.code = 3180L
        ph5.n0.service.storage.reset(); fi5.n0.service.storage.reset()
        HchatStorage.preferences.values[EncryptedMessageBadgeSettings.KEY_ENABLE] = true
        root.addView(body); root.tag = holder
        renderer = EncryptedMessageBadgeRenderer(FeatureContext(context))
        expect(renderer.install(), "production install accepted real reflected test binder")
        worker = value(renderer, "worker") as ThreadPoolExecutor
        handler = value(renderer, "main") as Handler
    }
    fun bind(record: NativeRecord, host: () -> Unit = {}) {
        val hook = HookRegistry.get().callback ?: error("Missing installed production hook")
        val parameter = XC_MethodHook.MethodHookParam(arrayOf(holder, 0, record))
        hook.beforeHookedMethod(parameter)
        host(); holder.message = record; root.tag = holder
        hook.afterHookedMethod(parameter)
    }
    fun binding(): Any = root.getTag(R.id.hchat_encrypted_badge_message_id) ?: error("No active actual Binding")
    fun inspection() = value(binding(), "inspection") as ZdyMediaSource.Inspection
    fun workerDone() { worker.submit {}.get(8, TimeUnit.SECONDS) }
    fun settle() { workerDone(); handler.dispatch(); root.viewTreeObserver.dispatch() }
    fun completion(): List<Runnable> { workerDone(); return handler.takeDue() }
    fun periodic() {
        SystemClock.now += 5_000
        handler.dispatch(); root.viewTreeObserver.dispatch(); settle()
    }
    fun inspect(record: NativeRecord): ZdyMediaSource.Inspection = worker.submit<ZdyMediaSource.Inspection> {
        ZdyMediaSource(FeatureContext(context)).inspect(message(record))
    }.get(8, TimeUnit.SECONDS)
    fun visibleLocks() = root.overlay.drawables.count { !it.bounds.isEmpty }
    fun preview(text: String? = null): View {
        val reply = TextView(context).also { it.text = "普通回复"; it.x = 35; it.y = 10; it.width = 160; it.height = 20 }
        root.addView(reply)
        val preview: View = if (text == null) View(context) else TextView(context).also { it.text = text }
        preview.x = 35; preview.y = 65; preview.width = 190; preview.height = 65; preview.background = Surface()
        root.addView(preview)
        return preview
    }
    override fun close() {
        if (closed) return
        renderer.close(); closed = true
        expect(worker.awaitTermination(8, TimeUnit.SECONDS), "real bounded worker terminates after close")
        equal(root.overlay.drawables.size, 0, "close removes all actual lock drawables")
        equal(root.attaches.size, 0, "close removes attach listener")
        equal(root.viewTreeObserver.listeners.size, 0, "close removes current-window observer")
        equal(HchatStorage.preferences.listeners.size, 0, "close removes preference observer")
        equal(IoGuard.violations.get(), 0, "production host reads stay off the main thread")
    }
}
private fun test(name: String, filter: String, block: () -> Unit) {
    if (!name.contains(filter, true)) return
    cases++
    try { block(); println("PASS $name") }
    catch (error: Throwable) {
        failures += "$name: ${error.javaClass.simpleName}: ${error.message}"
        println("FAIL ${failures.last()}")
        if (verbose) error.printStackTrace()
    }
}

fun main(args: Array<String>) {
    directory = File(args[0]).also { it.mkdirs() }
    val filter = args.getOrNull(1).orEmpty(); verbose = args.getOrNull(2) == "verbose"
    Looper.getMainLooper()
    val encrypted = file("cipher.bin", compact())
    val plain = file("plain.jpg", byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xd9.toByte()))

    test("same-message payload binds retain drawable and refresh native/holder", filter) {
        Environment().use { env ->
            val record = text(); env.bind(record); env.settle()
            equal(env.visibleLocks(), 1, "known encrypted text shows lock")
            val original = env.binding(); val drawable = env.root.overlay.drawables.single()
            val reads = IoGuard.calls.get()
            repeat(100) {
                val replacement = copy(record)
                env.bind(replacement) {
                    expect(env.root.overlay.drawables.singleOrNull() === drawable, "before same bind retains lock")
                    expect(env.root.getTag(R.id.hchat_encrypted_badge_message_id) === original, "same bind retains generation")
                }
                expect(env.binding() === original, "same snapshot reuses actual production Binding")
                expect(env.root.overlay.drawables.singleOrNull() === drawable, "after same bind retains drawable")
                expect((value(original, "message") as ZdyMediaSource.Message).native === replacement, "rebind refreshes native")
            }
            equal(env.root.overlay.removes, 0, "no remove/recreate loop across payload binds")
            equal(IoGuard.calls.get(), reads, "payload bind introduces zero host I/O")
            env.settle()
        }
    }
    test("recycled encrypted A to ordinary B rejects queued old completion", filter) {
        Environment().use { env ->
            env.bind(text(1)); val oldBinding = env.binding(); val old = env.completion()
            expect(old.isNotEmpty(), "actual worker posted A completion")
            Gate(env.worker).use {
                env.bind(text(2, "ordinary message"))
                val current = env.binding(); expect(current !== oldBinding, "B has distinct generation")
                expect(value(current, "pending") == true, "B has its own pending request")
                old.forEach { it.run() }
                expect(value(current, "pending") == true, "A completion never clears B pending")
                equal(env.root.overlay.drawables.size, 0, "A completion never paints B")
            }
            env.settle(); equal(env.visibleLocks(), 0, "ordinary B remains unmarked")
            equal(env.inspection().current, Decision.PLAIN, "B plain decision applied")
            env.bind(text(3)); env.settle(); val newest = env.binding()
            equal(env.visibleLocks(), 1, "new encrypted C has its own lock")
            (oldBinding as ViewTreeObserver.OnPreDrawListener).onPreDraw()
            expect(env.root.getTag(R.id.hchat_encrypted_badge_state) === newest, "old preDraw snapshot cannot clear C state tag")
            equal(env.visibleLocks(), 1, "old preDraw snapshot cannot remove C drawable")
        }
    }
    test("unknown media preserves known encrypted and definitive plain removes it", filter) {
        Environment().use { env ->
            val record = image(); WeChatApis.media.image.paths[record.field_msgId] = encrypted.path
            env.bind(record); env.settle(); equal(env.visibleLocks(), 1, "file header detected by actual MediaSource")
            val drawable = env.root.overlay.drawables.single()
            WeChatApis.media.image.paths.remove(record.field_msgId)
            env.periodic()
            equal(env.inspection().current, Decision.ENCRYPTED, "UNKNOWN merged with known ENCRYPTED")
            expect(env.root.overlay.drawables.singleOrNull() === drawable, "unknown preserves same actual drawable")
            WeChatApis.media.image.beforeResolve = { throw java.io.IOException("transient unavailable") }
            env.periodic(); equal(env.visibleLocks(), 1, "read exception does not erase known lock")
            WeChatApis.media.image.beforeResolve = null; WeChatApis.media.image.paths[record.field_msgId] = plain.path
            env.periodic(); equal(env.visibleLocks(), 0, "complete ordinary bytes remove lock")
            equal(env.inspection().current, Decision.PLAIN, "authoritative ordinary file is PLAIN")
            WeChatApis.media.image.paths[record.field_msgId] = encrypted.path
            env.periodic(); equal(env.visibleLocks(), 1, "PLAIN is rechecked rather than permanent negative cache")
        }
    }
    test("initial unavailable attachment and incomplete bytes recover without bind", filter) {
        Environment().use { env ->
            val xml = "<msg><appmsg><title>附件.bin</title><type>6</type><appattach><totallen>300</totallen><attachid>a</attachid></appattach></appmsg></msg>"
            val record = NativeRecord(31, "room@chatroom", 49, xml)
            env.bind(record); env.settle(); equal(env.visibleLocks(), 0, "unavailable initial attachment has no invented lock")
            equal(env.inspection().current, Decision.UNKNOWN, "missing attachment is UNKNOWN")
            val attachment = file("attachment.bin", compact(219))
            ph5.n0.service.storage.rows[31] = ph5.AttachmentRow(31, record.field_talker, attachment.path)
            env.periodic(); equal(env.inspection().current, Decision.UNKNOWN, "incomplete size remains UNKNOWN")
            attachment.writeBytes(compact(300))
            env.periodic(); equal(env.visibleLocks(), 1, "completed attachment is discovered by retry")
            attachment.writeBytes(byteArrayOf())
            env.periodic(); equal(env.visibleLocks(), 1, "zero-length transient preserves known attachment lock")
        }
    }
    test("8.0.80 disguised attachment uses modern storage with legacy classes still present", filter) {
        for (outgoing in listOf(false, true)) for (password in listOf(false, true)) Environment().use { env ->
            modernHost()
            val bytes = cover(compact().also { it[7] = if (password) 1 else 0 })
            val attachment = file("disguised-$outgoing-$password.jpg", bytes)
            val ordinary = file("same-title-ordinary.jpg", ByteArray(bytes.size).also { plain.readBytes().copyInto(it) })
            val record = NativeRecord(101, "room@chatroom", 49, attachmentXml(bytes.size), field_isSend = if (outgoing) 1 else 0)
            expect(ZdyMessageProtocol.attachment(record.field_content).token == null, "disguised file has no exact token")
            fi5.n0.service.storage.rows[101] = ph5.AttachmentRow(101, record.field_talker, attachment.path)
            env.bind(record); env.settle()
            equal(env.inspection().current, Decision.ENCRYPTED, "modern read reaches valid cover envelope")
            equal(env.visibleLocks(), 1, "disguised attachment gets a visible lock in both directions and password modes")
            equal(fi5.n0.service.storage.localReads, 1, "M1 reads the bound message")
            equal(fi5.n0.service.storage.wrongOverloads, 0, "lookup uses exact signatures")
            equal(ph5.n0.service.storage.localReads, 0, "reused legacy classes cannot steal modern lookups")
            expect(attachment.readBytes().contentEquals(bytes), "badge leaves original envelope byte-for-byte unchanged")
            val plainRecord = NativeRecord(108, record.field_talker, 49, attachmentXml(ordinary.length().toInt()))
            fi5.n0.service.storage.rows[108] = ph5.AttachmentRow(108, plainRecord.field_talker, ordinary.path)
            equal(env.inspect(plainRecord).current, Decision.PLAIN, "ordinary JPG with identical display name stays plain")
        }
    }
    test("8.0.80 missing and partial cover retries after download without legacy fallback", filter) {
        Environment().use { env ->
            modernHost()
            val bytes = cover(); val attachment = file("downloaded-cover.jpg", bytes.copyOf(80))
            val record = NativeRecord(102, "room@chatroom", 49, attachmentXml(bytes.size))
            ph5.n0.service.storage.rows[102] = ph5.AttachmentRow(102, record.field_talker, encrypted.path)
            env.bind(record); env.settle()
            equal(env.inspection().current, Decision.UNKNOWN, "absent modern row stays unknown")
            equal(env.visibleLocks(), 0, "missing local bytes never invent a lock")
            fi5.n0.service.storage.rows[102] = ph5.AttachmentRow(102, record.field_talker, attachment.path)
            env.periodic(); equal(env.inspection().current, Decision.UNKNOWN, "partial cover stays unknown")
            attachment.writeBytes(bytes)
            env.periodic(); equal(env.visibleLocks(), 1, "native download completion gets a lock without a new bind")
            attachment.writeBytes(ByteArray(bytes.size).also { plain.readBytes().copyInto(it) })
            env.periodic(); equal(env.inspection().current, Decision.PLAIN, "same-size ordinary JPG remains ordinary")
            equal(env.visibleLocks(), 0, "ordinary JPG is unmarked")
            equal(ph5.n0.service.storage.localReads, 0, "modern failures never fall through to legacy")
        }
    }
    test("8.0.80 attachment ID fallback still requires the selected message and account", filter) {
        Environment().use { env ->
            modernHost()
            val bytes = cover(); val attachment = file("fallback-cover.jpg", bytes)
            val record = NativeRecord(103, "room@chatroom", 49, attachmentXml(bytes.size))
            val storage = fi5.n0.service.storage
            storage.rows[103] = ph5.AttachmentRow(999, record.field_talker, attachment.path)
            storage.mediaIds["selected-file"] = ph5.AttachmentRow(103, "other-room", attachment.path)
            equal(env.inspect(record).current, Decision.UNKNOWN, "wrong message and talker rows are rejected")
            storage.mediaIds["selected-file"] = ph5.AttachmentRow(999, record.field_talker, attachment.path)
            equal(env.inspect(record).current, Decision.UNKNOWN, "attachment ID never overrides message identity")
            storage.mediaIds["selected-file"] = ph5.AttachmentRow(103, record.field_talker, attachment.path)
            equal(env.inspect(record).current, Decision.ENCRYPTED, "K1 may recover a same-message attachment")
            equal(storage.mediaReads, 3, "all fallbacks use K1")
            val reads = storage.localReads
            val snapshot = message(record)
            WeChatApis.current.id = "account-B"
            val decision = env.worker.submit<ZdyMediaSource.Inspection> { ZdyMediaSource(FeatureContext(env.context)).inspect(snapshot) }.get(8, TimeUnit.SECONDS)
            equal(decision.current, Decision.UNKNOWN, "old account snapshot is rejected")
            equal(storage.localReads, reads, "account mismatch performs no storage read")
        }
    }
    test("modern attachment profile is isolated by exact version and build", filter) {
        for ((name, code) in listOf("8.0.78" to 3180L, "8.0.80" to 3221L, "8.0.81" to 3220L)) Environment().use { env ->
            WeChatApis.hostVersion.name = name; WeChatApis.hostVersion.code = code
            val bytes = cover(); val attachment = file("legacy-$name-$code.jpg", bytes)
            val record = NativeRecord(104, "room@chatroom", 49, attachmentXml(bytes.size))
            ph5.n0.service.storage.rows[104] = ph5.AttachmentRow(104, record.field_talker, attachment.path)
            equal(env.inspect(record).current, Decision.ENCRYPTED, "existing legacy path retained for $name/$code")
            equal(ph5.n0.service.storage.localReads, 1, "existing lookup retained")
            equal(fi5.n0.service.storage.localReads, 0, "new profile is not enabled for an unverified build")
        }
    }
    test("8.0.80 text exact attachment and voice keep their independent lock paths", filter) {
        Environment().use { env ->
            modernHost()
            env.bind(text(105)); env.settle(); equal(env.visibleLocks(), 1, "text still shows its lock")
            for (password in listOf(false, true)) {
                val meta = ByteArray(65).also { Random(44).nextBytes(it); it[0] = if (password) 1 else 0 }
                val token = ".hce1_" + Base64.getUrlEncoder().withoutPadding().encodeToString(meta)
                env.bind(NativeRecord(106, "room@chatroom", 49, attachmentXml(219, metadata = "<messageext>$token</messageext>")))
                env.settle(); equal(env.visibleLocks(), 1, "exact attachment metadata still shows lock password=$password")
            }
            val payload = compact()
            val voice = file("unchanged.voice", byteArrayOf(2) + "#!SILK_V3".toByteArray() + ByteArray(30) +
                byteArrayOf(0xff.toByte(), 0xff.toByte()) + payload + ByteBuffer.allocate(8).putLong(payload.size.toLong()).array() +
                "HCHATVOICE1".toByteArray())
            WeChatApis.media.voice.paths["voice-token"] = voice.path
            env.bind(NativeRecord(107, "room@chatroom", 34, "voice", "voice-token")); env.settle()
            equal(env.visibleLocks(), 1, "voice still shows its lock")
            equal(fi5.n0.service.storage.localReads, 0, "the other three methods do not depend on attachment storage")
        }
    }
    test("detach attach rejects prior-window completion without clearing newer pending", filter) {
        Environment().use { env ->
            val record = image(); WeChatApis.media.image.paths[1] = encrypted.path
            env.bind(record); env.settle(); equal(env.visibleLocks(), 1, "initial lock")
            WeChatApis.media.image.paths[1] = plain.path
            SystemClock.now += 5_000; env.handler.dispatch(); val old = env.completion()
            expect(old.isNotEmpty(), "prior-window plain callback captured")
            env.root.detach(); equal(env.visibleLocks(), 0, "detached row has no painted lock")
            env.root.viewTreeObserver = ViewTreeObserver()
            WeChatApis.media.image.paths[1] = encrypted.path
            Gate(env.worker).use {
                env.root.attach()
                equal(env.visibleLocks(), 1, "attach immediately restores known positive")
                expect(value(env.binding(), "pending") == true, "attach owns fresh request")
                old.forEach { it.run() }
                equal(env.visibleLocks(), 1, "old plain result cannot erase restored lock")
                expect(value(env.binding(), "pending") == true, "old callback cannot clear fresh pending")
                equal(env.inspection().current, Decision.ENCRYPTED, "old result owns no state")
            }
            env.settle(); equal(env.visibleLocks(), 1, "new attach request applies")
        }
    }
    test("equivalent replacement native rejects old completion within reused binding", filter) {
        Environment().use { env ->
            val original = image(); WeChatApis.media.image.paths[1] = encrypted.path
            env.bind(original); env.settle(); val binding = env.binding()
            WeChatApis.media.image.paths[1] = plain.path
            SystemClock.now += 5_000; env.handler.dispatch(); val old = env.completion()
            WeChatApis.media.image.paths[1] = encrypted.path
            Gate(env.worker).use {
                env.bind(copy(original)); expect(env.binding() === binding, "equivalent object retains binding")
                old.forEach { it.run() }
                equal(env.visibleLocks(), 1, "old native's plain callback discarded")
                expect(value(binding, "pending") == true, "fresh native request stays pending")
            }
            env.settle(); equal(env.visibleLocks(), 1, "new native's successful request wins")
        }
    }
    test("all scalar identity changes clear old lock before host bind", filter) {
        val changes: List<Pair<String, (NativeRecord) -> Unit>> = listOf(
            "id" to { it.field_msgId++ }, "serverId" to { it.field_msgSvrId++ },
            "talker" to { it.field_talker = "other-room" }, "type" to { it.field_type = 3 },
            "content" to { it.field_content = "ordinary" }, "path" to { it.field_imgPath = "other" },
            "outgoing" to { it.field_isSend = 1 }
        )
        for ((name, change) in changes) Environment().use { env ->
            val original = text(); env.bind(original); env.settle(); val old = env.binding()
            val replacement = copy(original); change(replacement)
            env.bind(replacement) {
                equal(env.root.overlay.drawables.size, 0, "$name clears old lock before native host changes")
                expect(env.root.getTag(R.id.hchat_encrypted_badge_message_id) == null, "$name clears generation before host bind")
            }
            expect(env.binding() !== old, "$name uses new generation")
            env.settle()
        }
        Environment().use { env ->
            val record = text(); env.bind(record); env.settle(); val old = env.binding()
            WeChatApis.current.id = "account-B"
            env.bind(copy(record)) { equal(env.root.overlay.drawables.size, 0, "account change clears old lock") }
            expect(env.binding() !== old, "account uses separate generation")
            env.settle()
        }
    }
    test("hidden body anchor selects visible fallback and missing geometry recovers", filter) {
        Environment().use { env ->
            val hidden = View(env.context).also { it.width = 120; it.height = 80; it.visibility = View.GONE }
            env.root.addView(hidden); env.holder.clickArea = hidden
            env.bind(text()); env.settle()
            equal(env.visibleLocks(), 1, "hidden nonzero clickArea does not defeat visible body fallback")
            val drawable = env.root.overlay.drawables.single()
            equal(drawable.bounds.left, env.body.x + env.body.width - 11, "bounds belong to visible message body")
            env.body.visibility = View.GONE; env.root.viewTreeObserver.dispatch()
            expect(drawable.bounds.isEmpty, "no valid anchor clears only geometry")
            equal(env.inspection().current, Decision.ENCRYPTED, "anchor absence retains positive inspection")
            env.body.visibility = View.VISIBLE; env.root.viewTreeObserver.dispatch()
            equal(env.visibleLocks(), 1, "layout recovery restores lock without media retry")
        }
    }
    test("quoted preview is independent and survives temporarily missing original", filter) {
        Environment().use { env ->
            val original = image(50)
            WeChatApis.messages.source.byServer[500] = StoredMessage(50, 500, original.field_talker, 3, original.field_content, original.field_imgPath)
            WeChatApis.database.natives[50] = original
            WeChatApis.media.image.paths[50] = encrypted.path
            val preview = env.preview()
            val reply = NativeRecord(60, original.field_talker, 49, quoteXml(3, "[图片]"))
            env.bind(reply); env.settle()
            equal(env.inspection().current, Decision.PLAIN, "ordinary reply never inherits quoted encryption")
            equal(env.inspection().quoted, Decision.ENCRYPTED, "original quoted media detected")
            equal(env.visibleLocks(), 1, "only preview lock shown")
            val drawable = env.root.overlay.drawables.single()
            expect(drawable.bounds.top >= preview.y - 8, "quote lock follows preview rather than reply")
            WeChatApis.messages.source.byServer.clear(); env.periodic()
            equal(env.inspection().quoted, Decision.ENCRYPTED, "temporarily missing original preserves quote lock")
            WeChatApis.messages.source.fail = true; env.periodic()
            equal(env.inspection().current, Decision.PLAIN, "quoted exception does not change current decision")
            equal(env.visibleLocks(), 1, "quoted I/O exception preserves proven preview lock")
            val replacement = View(env.context).also { it.x = 50; it.y = 70; it.width = 170; it.height = 60; it.background = Surface() }
            preview.width = 0; env.root.addView(replacement); env.root.viewTreeObserver.dispatch()
            expect(!drawable.bounds.isEmpty, "zero-size cached preview is replaced by valid preview")
        }
    }
    test("inline encrypted quote avoids DB while ordinary or truncated quotes resolve originals", filter) {
        Environment().use { env ->
            val preview = env.preview("加密展示")
            val reply = NativeRecord(70, "room@chatroom", 49, quoteXml(1, encryptedText()))
            env.bind(reply); env.settle()
            equal(env.inspection().current, Decision.PLAIN, "reply stays ordinary")
            equal(env.inspection().quoted, Decision.ENCRYPTED, "inline quoted encrypted text detected")
            equal(env.visibleLocks(), 1, "inline quote preview lock is visible")
            equal(IoGuard.calls.get(), 0, "inline ciphertext quote does no host I/O")
            env.bind(NativeRecord(70, reply.field_talker, 49, quoteXml(1, "ordinary quoted text"))); env.settle()
            equal(env.visibleLocks(), 0, "changed quote identity never inherits old lock")
            equal(env.inspection().quoted, Decision.UNKNOWN, "ordinary preview with missing original remains UNKNOWN")
            equal(IoGuard.calls.get(), 1, "ordinary preview checks original rather than treating display as definitive plaintext")
            val original = NativeRecord(91, reply.field_talker, 1, encryptedText(), field_msgSvrId = 900)
            WeChatApis.messages.source.byServer[900] = StoredMessage(91, 900, original.field_talker, 1, original.field_content, "")
            WeChatApis.database.natives[91] = original
            (preview as TextView).text = "加密展…"
            env.bind(NativeRecord(71, reply.field_talker, 49, quoteXml(1, "加密展…", 900))); env.settle()
            equal(env.inspection().current, Decision.PLAIN, "truncated-preview reply stays ordinary")
            equal(env.inspection().quoted, Decision.ENCRYPTED, "complete stored ciphertext identifies truncated preview")
            equal(env.visibleLocks(), 1, "truncated quoted text receives preview lock via real MediaSource")
            equal(IoGuard.calls.get(), 3, "fallback reads original store and native record on worker")
        }
    }
    test("escaped ciphertext image File traverses real bounded RandomAccessFile reads", filter) {
        Environment().use { env ->
            val escaped = escapedCipher()
            expect(escaped.length > 4096 && escaped.contains("%2B"), "fixture spans multiple 4KiB reads")
            val payload = file("escaped-image.bin", escaped.toByteArray(Charsets.US_ASCII))
            val record = image(81); WeChatApis.media.image.paths[81] = payload.path
            env.bind(record); env.settle()
            equal(env.inspection().current, Decision.ENCRYPTED, "real MediaSource and Protocol accept >4096 escaped envelope")
            equal(env.visibleLocks(), 1, "escaped file actually yields a renderer lock")
            payload.writeText(escaped.dropLast(1) + "!", Charsets.US_ASCII)
            env.periodic(); equal(env.inspection().current, Decision.PLAIN, "invalid tail at later chunk rejects full envelope")
            equal(env.visibleLocks(), 0, "malformed escaped file clears lock")
        }
    }
    test("dead window migration and close leave no old observer or callback resurrection", filter) {
        Environment().use { env ->
            env.bind(text()); env.settle(); val binding = env.binding()
            val oldObserver = env.root.viewTreeObserver
            val migrated = ViewTreeObserver(); oldObserver.mergeInto(migrated); env.root.viewTreeObserver = migrated
            env.root.detach(); equal(migrated.listeners.size, 0, "detach cleans observer moved from dead window")
            env.root.attach(); env.settle(); equal(migrated.listeners.size, 1, "reattach has exactly one active observer")
            val oldListeners = migrated.listeners.toList()
            SystemClock.now += 5_000; env.handler.dispatch(); val completions = env.completion()
            val retry = value(binding, "retry") as Runnable
            val hook = HookRegistry.get().callback!!
            env.close()
            completions.forEach { it.run() }; retry.run(); oldListeners.forEach { it.onPreDraw() }
            hook.afterHookedMethod(XC_MethodHook.MethodHookParam(arrayOf(env.holder, 0, text())))
            equal(env.root.overlay.drawables.size, 0, "closed renderer never resurrects locks")
            equal(env.handler.count(), 0, "closed stale callbacks never reschedule")
            expect(env.root.getTag(R.id.hchat_encrypted_badge_message_id) == null, "close clears generation tag")
        }
    }
    expect(cases > 0, "case filter selected at least one behavior case")
    println("RESULT encrypted badge real production runtime: $cases cases, $assertions assertions, ${failures.size} failures")
    if (failures.isNotEmpty()) throw AssertionError(failures.joinToString("\n"))
}
