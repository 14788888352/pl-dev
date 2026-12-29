package t.mma.hooks.items.quoteai

import android.content.Context
import android.content.HostVersion
import com.tencent.wechat.aff.chatbot.Initialization
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import t.mma.hooks.api.contact.AccountState
import t.mma.hooks.items.quoteai.xiaowei.*
import t.mma.utils.HLog
import t.mma.utils.KavaReflector

private lateinit var root: File
private var assertions = 0
private var cases = 0
private fun verify(value: Boolean, label: String) {
    assertions++
    check(value) { label }
}
private inline fun <reified T : Throwable> expect(label: String, action: () -> Unit): T {
    try { action() } catch (error: Throwable) {
        verify(error is T, "$label expected ${T::class.java.name}, got $error")
        return error as T
    }
    error("$label expected ${T::class.java.name}")
}
private fun await(latch: CountDownLatch, label: String) {
    verify(latch.await(4, TimeUnit.SECONDS), "timed out: $label")
}
private fun eventually(label: String, action: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
    while (!action()) {
        check(System.nanoTime() < deadline) { "timed out: $label" }
        Thread.sleep(2)
    }
    assertions++
}
@Suppress("UNCHECKED_CAST")
private fun lease() = (QuoteAiXiaoweiBackend::class.java.getDeclaredField("inFlight").also {
    it.isAccessible = true
}.get(null) as AtomicReference<Any?>).get()
private fun context() = Context(root)
private fun backend() = QuoteAiXiaoweiBackend(context())
private fun output() = File(root, "output-${cases}").also { it.mkdirs() }
private fun row(text: String? = "answer", id: Long = 700, image: XiaoweiImage? = null,
                dialogue: Long = 17, trace: String = "trace") =
    XiaoweiStoreUpdate(dialogue, trace, text, if (text == null) 0 else id, image, true)
private fun image(dialogue: Long = 17, id: Long = 701) =
    XiaoweiImage("https://example.invalid/result", "file", "key", "2", dialogue, id)
private const val GENERATED_URL = "http://wxapp.tc.qq.com/285/20304/stodownload?m=&filekey=fixture%2Bkey&is_aigc=1&task_id=fixture"
private fun markdownRow(body: String): XiaoweiStoreUpdate {
    fun number(value: Long): ByteArray {
        var remaining = value
        val output = java.io.ByteArrayOutputStream()
        while (remaining >= 128) { output.write((remaining.toInt() and 127) or 128); remaining = remaining ushr 7 }
        output.write(remaining.toInt())
        return output.toByteArray()
    }
    fun field(tag: Long, bytes: ByteArray) = number((tag shl 3) or 2) + number(bytes.size.toLong()) + bytes
    val metadata = number(5L shl 3) + number(17) + number(6L shl 3) + number(700)
    val wrap = number(1L shl 3) + number(30) + field(12, metadata) + field(16, field(2, body.toByteArray(Charsets.UTF_8)))
    val card = checkNotNull(XiaoweiWire.card(field(1, wrap), 17, 700))
    return row(card.text, 700, card.image)
}
private fun reset() {
    eventually("previous single-flight released") { lease() == null }
    Plan.reset(); HLog.entries.clear(); KavaReflector.fault = ""
    AccountState.value = "account-A"; AccountState.beforeRead = null
    HostVersion.name = "8.0.80"; HostVersion.code = 3220L
    android.os.Build.VERSION.SDK_INT = 36
}
private fun case(name: String, body: () -> Unit) {
    reset()
    body()
    eventually("case lease released: $name") { lease() == null }
    cases++
    println("PASS $name")
}
private class Running(action: () -> QuoteAiResult) {
    val done = CountDownLatch(1)
    val result = AtomicReference<QuoteAiResult?>()
    val error = AtomicReference<Throwable?>()
    val interrupted = AtomicBoolean()
    val thread = Thread({
        try { result.set(action()) } catch (failure: Throwable) { error.set(failure) }
        finally { interrupted.set(Thread.currentThread().isInterrupted); done.countDown() }
    }, "coordinator-test-worker").apply { isDaemon = true; start() }
    fun finish() { await(done, "worker exit"); thread.join(1000); verify(!thread.isAlive, "worker still alive") }
}

private fun coordinatorCases() {
    case("coordinator early final stays pending until independently marker-bound row") {
        val c = XiaoweiRequestCoordinator()
        c.report(XiaoweiReport(99, 700, "trace"))
        verify(!c.snapshot().textEnded, "report alone completed")
        c.update(row())
        val s = c.snapshot()
        verify(s.textEnded && s.newText && s.text == "answer", "early-final merge")
        verify(!c.snapshot().newText, "same snapshot repeated")
        c.report(XiaoweiReport(99, 0, "trace"))
        verify(c.snapshot().textEnded, "late type1 erased final")
    }
    case("coordinator row before report emits read-only snapshot and a single final transition") {
        val c = XiaoweiRequestCoordinator()
        c.update(row())
        verify(c.snapshot().let { it.newText && !it.textEnded }, "row became final")
        c.report(XiaoweiReport(99, 699, "trace"))
        verify(!c.snapshot().textEnded, "different SVRID completed")
        val d = XiaoweiRequestCoordinator()
        d.update(row()); d.snapshot(); d.report(XiaoweiReport(99, 700, "trace"))
        verify(d.snapshot().let { it.newText && it.textEnded }, "unchanged final not delivered")
        verify(!d.snapshot().newText, "final repeated")
    }
    case("coordinator whole-text replacement including empty; ignores Store newText hints") {
        val c = XiaoweiRequestCoordinator()
        for (text in listOf("old full", "", "replacement full")) {
            c.update(row(text).copy(newText = false))
            verify(c.snapshot().let { it.newText && it.text == text && !it.textEnded }, "replacement $text")
        }
        c.update(row("replacement full").copy(newText = true))
        verify(!c.snapshot().newText, "Store hint duplicated text")
    }
    case("coordinator rejects report/row trace and same-channel identity conflicts") {
        for (rowFirst in listOf(false, true)) {
            val c = XiaoweiRequestCoordinator()
            if (rowFirst) c.update(row(trace = "different"))
            c.report(XiaoweiReport(99, 700, "trace"))
            if (!rowFirst) c.update(row(trace = "different"))
            expect<IOException>("cross trace") { c.snapshot() }
        }
        for (changed in listOf(XiaoweiReport(100, 0, "trace"), XiaoweiReport(99, 701, "trace"),
                               XiaoweiReport(99, 700, "other"))) {
            val c = XiaoweiRequestCoordinator(); c.report(XiaoweiReport(99, 700, "trace")); c.report(changed)
            expect<IOException>("report conflict") { c.snapshot() }
        }
        val c = XiaoweiRequestCoordinator(); c.update(row()); c.update(row(dialogue = 18))
        expect<IOException>("dialogue conflict") { c.snapshot() }
    }
    case("coordinator validates both image IDs; image may be ready without report final") {
        val c = XiaoweiRequestCoordinator(); val resource = image()
        c.update(row(null, image = resource))
        verify(c.snapshot().let { it.image == resource && !it.textEnded }, "image needs text final")
        for (bad in listOf(image(18), image(id = 0))) {
            val d = XiaoweiRequestCoordinator(); d.update(row(null, image = bad))
            expect<IOException>("image IDs") { d.snapshot() }
        }
    }
    case("coordinator cancellation fences late callbacks and preserves first failure") {
        val c = XiaoweiRequestCoordinator(); val original = IllegalStateException("original")
        c.fail(original); c.fail(IOException("later"))
        verify(expect<IOException>("first failure") { c.snapshot() }.cause === original, "cause changed")
        c.close(); c.update(row()); c.report(XiaoweiReport(99, 700, "trace")); c.fail(original)
        expect<InterruptedException>("late delivery") { c.snapshot() }
        val d = XiaoweiRequestCoordinator(); d.report(XiaoweiReport(99, 0, "bad\u0000trace"))
        expect<IOException>("invalid report") { d.snapshot() }
    }
}

private fun backendCases() {
    case("available exact version/build/package and descriptor admission is zero initialization/JNI") {
        KavaReflector.loads.clear(); KavaReflector.lookups.clear(); AccountState.reads = 0
        repeat(3) { verify(backend().available, "valid build unavailable") }
        verify(Initialization.initialized.isEmpty(), "available initialized vendor class")
        verify(Initialization.invoked.isEmpty(), "available invoked vendor method/constructor")
        verify(Plan.sessions.isEmpty() && Plan.storeConstructions.get() == 0, "available constructed service")
        verify(AccountState.reads == 0, "available queried account")
        verify(KavaReflector.lookups.any { it.contains("ZIDL__nzUsqdwB.ZIDL_A([B, long, int, [B)") }, "launch int missing")
        HostVersion.code = 3221; verify(!backend().available, "wrong versionCode")
        HostVersion.code = 3220; HostVersion.name = "8.0.81"; verify(!backend().available, "wrong versionName")
        HostVersion.name = "8.0.80"
        for (name in listOf("com.tencent.mm", "com.tencent.mm.clone", "com.tencent.mm2")) {
            verify(QuoteAiXiaoweiBackend(Context(root, packageName = name)).available, "supported host prefix $name")
        }
        for (name in listOf("other", "org.example.com.tencent.mm", "com.tencent.m", "")) {
            verify(!QuoteAiXiaoweiBackend(Context(root, packageName = name)).available, "wrong package $name")
        }
        verify(Initialization.initialized.isEmpty() && Initialization.invoked.isEmpty() &&
            Plan.sessions.isEmpty() && Plan.storeConstructions.get() == 0 && AccountState.reads == 0,
            "clone admission must retain zero-initialization/account/host side effects")
        for (fault in listOf("no-launch", "wrong-launch", "static-launch", "abstract-launch", "no-marker",
                             "missing:com.tencent.wechat.aff.chatbot.j3")) {
            KavaReflector.fault = fault; verify(!backend().available, "admitted descriptor $fault")
        }
        KavaReflector.fault = ""; android.os.Build.VERSION.SDK_INT = 27
        verify(backend().available, "legacy API version code path")
    }
    case("resolved host loader overrides blocked Context loader for admission and all request components") {
        val parent = Context::class.java.classLoader
        val blocked = object : ClassLoader(parent) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name.startsWith("com.tencent.wechat.") || name.startsWith("ia3.")) {
                    throw ClassNotFoundException("base loader has no host ABI")
                }
                return super.loadClass(name, resolve)
            }
        }
        val resolved = object : ClassLoader(parent) {}
        val host = Context(root, classLoader = blocked)
        verify(!QuoteAiXiaoweiBackend(host).available, "negative control: base Context loader must fail admission")
        val constructor = QuoteAiXiaoweiBackend::class.java.declaredConstructors.firstOrNull {
            it.parameterTypes.contentEquals(arrayOf(Context::class.java, ClassLoader::class.java))
        }
        verify(constructor != null, "backend must accept the framework-resolved host loader")
        val actual = constructor!!.also { it.isAccessible = true }.newInstance(host, resolved) as QuoteAiXiaoweiBackend
        KavaReflector.loaders.clear()
        verify(actual.available && KavaReflector.loaders.isNotEmpty() && KavaReflector.loaders.all { it === resolved },
            "descriptor checks must use only the resolved host loader")
        Plan.onRead = { row(null, image = image()) }
        val request = actual.createRequest()
        val result = request.execute(QuoteAiInput("question"), output()) {}
        verify(result.images.size == 1 && Plan.loaders.map { it.first } == listOf("store", "session", "media") &&
            Plan.loaders.all { it.second === resolved }, "Store/Session/Media must share admission's exact loader")
        request.close()
    }
    case("close-before-execute and cancel-before-execute are terminal and release single flight") {
        for (cancel in listOf(false, true)) {
            val request = backend().createRequest()
            if (cancel) request.cancel() else request.close()
            expect<InterruptedException>("closed execute") { request.execute(QuoteAiInput("question"), output()) {} }
            request.close()
            eventually("unstarted request released") { lease() == null }
        }
        verify(Plan.sessions.isEmpty() && Plan.storeConstructions.get() == 0, "closed request prepared host")
    }
    case("actual backend early final/query != dialogue returns marker-bound text") {
        Plan.onStart = { host, _ -> host.report(answer = 700) }
        Plan.onRead = { row() }
        val request = backend().createRequest()
        val updates = mutableListOf<Pair<String, Boolean>>()
        val result = request.executeWithUpdates(QuoteAiInput("question", "quote"), output(), {}, { t, e -> updates += t to e })
        verify(result.text == "answer" && result.images.isEmpty(), "backend result")
        verify(updates == listOf("answer" to true), "duplicate final delivery $updates")
        verify(Plan.events == listOf("baseline", "submit"), "submission before baseline")
        expect<IllegalStateException>("execute once") { request.execute(QuoteAiInput("again"), output()) {} }
        request.close()
    }
    case("actual backend full snapshots remain read-only until exact reference final") {
        lateinit var host: XiaoweiHostSession
        Plan.onStart = { value, _ -> host = value }
        val ready = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        Plan.onRead = {
            when (Plan.reads.get()) {
                1 -> row("old")
                2 -> row("")
                3 -> row("new")
                4 -> { ready.countDown(); await(proceed, "final allowed"); host.report(answer = 700); row("new") }
                else -> row("new")
            }
        }
        val updates = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val request = backend().createRequest()
        val run = Running { request.executeWithUpdates(QuoteAiInput("question"), output(), {}, { t, e -> updates += t to e }) }
        await(ready, "stream snapshots")
        verify(run.result.get() == null && run.done.count == 1L, "stream made result ready")
        verify(updates.toList() == listOf("old" to false, "" to false, "new" to false), "snapshot append/empty failure $updates")
        proceed.countDown(); run.finish()
        verify(run.result.get()?.text == "new" && run.error.get() == null, "final result")
        verify(updates.last() == "new" to true && updates.size == 4, "final transition")
        request.close()
    }
    case("actual backend image ready without text final downloads to caller output") {
        val expected = image()
        Plan.onRead = { row(null, image = expected) }
        val request = backend().createRequest(); val directory = output()
        val result = request.execute(QuoteAiInput("edit", imageFile = File(root, "original").also { it.writeText("original") }), directory) {}
        verify(result.images.single().parentFile == directory && result.images.single().readText() == "result", "image result")
        verify(Plan.downloadConstructions.get() == 1, "image download count")
        request.close()
    }
    case("actual Markdown edit result uses host download and returns shared image-review files") {
        val body = "衣服已换成黑色，其余保留。\n\n![]($GENERATED_URL)"
        val parsed = markdownRow(body)
        verify(parsed.text == "衣服已换成黑色，其余保留。" && parsed.image?.url == GENERATED_URL, "production wire did not extract resource")
        verify(parsed.image?.queryId == 17L && parsed.image?.serverId == 700L, "resource lost matching card IDs")
        Plan.onRead = { parsed }
        Plan.onDownload = { resource, directory ->
            verify(resource.url == GENERATED_URL && resource.fileId == null && resource.key == null, "signed URL changed or credentials invented")
            File(directory, "edited.image").also { it.writeText("downloaded validated image") }
        }
        val progress = mutableListOf<String>()
        val updates = mutableListOf<Pair<String, Boolean>>()
        val request = backend().createRequest(); val directory = output()
        val result = request.executeWithUpdates(QuoteAiInput("把她衣服换成黑色"), directory, { progress += it }, { text, end -> updates += text to end })
        verify(result.text == "衣服已换成黑色，其余保留。" && result.images.single().parentFile == directory, "image stayed a text/link result")
        verify(result.images.single().readText() == "downloaded validated image" && Plan.downloadConstructions.get() == 1, "image was not downloaded")
        verify(updates == listOf("衣服已换成黑色，其余保留。" to false), "raw Markdown credentials exposed to editor")
        verify(progress.last() == "下载小微生成图片", "image download stage missing")
        request.close()
    }
    case("Markdown image-only result bypasses text final without fabricating text") {
        val parsed = markdownRow("![]($GENERATED_URL)")
        Plan.onRead = { parsed }
        val request = backend().createRequest()
        val result = request.execute(QuoteAiInput("生成图片"), output()) {}
        verify(result.text.isEmpty() && result.images.single().isFile, "empty caption stalled or became fake text")
        request.close()
    }
    case("Markdown download failure remains media-stage failure and never a link-only success") {
        Plan.onRead = { markdownRow("完成\n![]($GENERATED_URL)") }
        val cause = IOException("fixture media failure")
        Plan.onDownload = { _, _ -> throw cause }
        val request = backend().createRequest()
        val error = expect<XiaoweiFailure>("download failure") { request.execute(QuoteAiInput("改图"), output()) {} }
        verify(error.stage == XiaoweiFailureStage.DOWNLOAD && error.cause === cause, "download failed as text success or wrong stage")
        request.close()
    }
    case("cancel during constructor retains handle until cleanup; late callbacks ignored") {
        Plan.autoClean = false
        val constructed = CountDownLatch(1); val proceed = CountDownLatch(1)
        Plan.onConstruct = { constructed.countDown(); await(proceed, "constructor release") }
        val request = backend().createRequest()
        val run = Running { request.execute(QuoteAiInput("question"), output()) {} }
        await(constructed, "constructor entered"); request.cancel(); proceed.countDown(); run.finish()
        val host = Plan.sessions.single()
        verify(host.closeCalls > 0 && Plan.prepared.isEmpty(), "unpublished host leak/submission")
        verify(run.error.get() is InterruptedException, "cancellation result")
        expect<IllegalStateException>("cleanup blocks admission") { backend().createRequest() }
        host.notifyCleanWithoutProof(); verify(lease() != null, "notification bypassed proof")
        host.report(answer = 700); host.error(IOException("late")); verify(run.result.get() == null, "late result")
        host.clean(); request.close()
    }
    case("cleanupComplete and workerExited both required; input copy retained and UI callback does no IO") {
        Plan.autoClean = false
        val source = File(root, "independent-source").also { it.writeText("source bytes") }
        val atStart = CountDownLatch(1); val proceed = CountDownLatch(1)
        Plan.onStart = { _, _ -> atStart.countDown(); await(proceed, "start release") }
        val request = backend().createRequest()
        val run = Running { request.execute(QuoteAiInput("edit", imageFile = source), output()) {} }
        await(atStart, "copied input/start")
        val copy = Plan.prepared.single().image!!
        verify(copy != source && copy.readText() == "source bytes", "no independent input")
        source.writeText("source changed")
        verify(copy.readText() == "source bytes", "copy mutated with source")
        val host = Plan.sessions.single(); request.cancel(); host.clean()
        verify(copy.exists() && lease() != null, "cleanup before worker exit")
        proceed.countDown(); run.finish()
        eventually("independent copy deleted") { !copy.exists() && lease() == null }
        verify(source.readText() == "source changed", "deleted or changed source")
        request.close()
    }
    case("worker exit waits for host cleanup and callback schedules deletion off UI") {
        Plan.autoClean = false
        Plan.onStart = { host, _ -> host.report(answer = 700) }
        Plan.onRead = { row() }
        val source = File(root, "off-ui-source").also { it.writeText("image") }
        val request = backend().createRequest()
        request.execute(QuoteAiInput("question", imageFile = source), output()) {}
        val host = Plan.sessions.single(); val copy = Plan.prepared.single().image!!
        verify(copy.exists() && lease() != null, "worker alone released")
        val field = QuoteAiXiaoweiBackend::class.java.getDeclaredField("cleanupWorkers\$delegate").also { it.isAccessible = true }
        val cleanup = (field.get(null) as Lazy<*>).value as ThreadPoolExecutor
        val blocked = CountDownLatch(1); val release = CountDownLatch(1)
        cleanup.execute { blocked.countDown(); release.await(4, TimeUnit.SECONDS) }
        await(blocked, "cleanup blocker")
        try {
            val ui = Thread({ host.clean() }, "synthetic-main").apply { start() }
            ui.join(1000); verify(!ui.isAlive, "cleaned blocked UI")
            verify(copy.exists() && lease() != null, "cleaned performed inline file IO")
        } finally { release.countDown() }
        eventually("async cleanup released") { !copy.exists() && lease() == null }
        request.close()
    }
    case("constructor failure and source mutation release admission without starting host") {
        Plan.constructorFailure = IOException("constructor failure")
        val request = backend().createRequest()
        expect<IOException>("constructor throws") { request.execute(QuoteAiInput("question"), output()) {} }
        request.close(); eventually("constructor failure release") { lease() == null }
        verify(Plan.sessions.isEmpty() && Plan.prepared.isEmpty(), "constructor created host")
        Plan.constructorFailure = null
        val actual = File(root, "mutated-metadata").also { it.writeText("input") }
        val source = object : File(actual.path) {
            var calls = 0
            override fun lastModified(): Long = super.lastModified() + calls++
        }
        val second = backend().createRequest()
        expect<IllegalStateException>("source changed while reading") { second.execute(QuoteAiInput("edit", imageFile = source), output()) {} }
        second.close(); eventually("mutation release") { lease() == null }
        verify(Plan.prepared.isEmpty(), "mutated source submitted")
        verify(File(root, "Hchat_xiaowei_inputs").listFiles().orEmpty().isEmpty(), "partial input leaked")
    }
    case("copy cancellation never submits and source stays intact") {
        val actual = File(root, "cancel-copy").also { it.writeBytes(ByteArray(70_000) { 1 }) }
        val request = backend().createRequest()
        val source = object : File(actual.path) {
            override fun lastModified(): Long { request.cancel(); return super.lastModified() }
        }
        expect<InterruptedException>("copy cancellation") { request.execute(QuoteAiInput("edit", imageFile = source), output()) {} }
        Thread.interrupted() // execute deliberately preserves cancellation interruption.
        request.close(); eventually("copy cancellation cleanup") { lease() == null }
        verify(actual.length() == 70_000L && Plan.sessions.isEmpty(), "copy cancellation changed source/constructed host")
    }
    case("witnessed account ABA and callback interruption permanently retire request") {
        for (interrupt in listOf(false, true)) {
            val started = CountDownLatch(1); val proceed = CountDownLatch(1)
            Plan.onStart = { _, _ -> started.countDown(); await(proceed, "ABA start release") }
            val request = backend().createRequest()
            val run = Running { request.execute(QuoteAiInput("question"), output()) {} }
            await(started, "ABA host started"); val host = Plan.sessions.last()
            if (interrupt) {
                Thread.currentThread().interrupt()
                verify(!host.active(), "interrupted callback active")
                Thread.interrupted()
            } else {
                AccountState.value = "account-B"; verify(!host.active(), "other account active")
                AccountState.value = "account-A"
            }
            verify(!host.active(), "ABA revived request")
            proceed.countDown(); run.finish()
            verify(run.error.get() is InterruptedException && run.result.get() == null, "ABA delivered")
            request.close(); eventually("ABA released") { lease() == null }
            Plan.onStart = null
        }
    }
    case("callback Throwable retains original identity, rate-limited; progress is not completion") {
        val original = IllegalArgumentException("original callback")
        val reached = CountDownLatch(1); val proceed = CountDownLatch(1)
        Plan.onRead = { reached.countDown(); await(proceed, "callback error release"); null }
        val request = backend().createRequest()
        val progress = CopyOnWriteArrayList<String>()
        val run = Running { request.execute(QuoteAiInput("question"), output(), progress::add) }
        await(reached, "progress-only stage")
        verify(progress.size >= 2 && run.result.get() == null, "progress became final")
        val host = Plan.sessions.single(); repeat(4) { host.error(original) }; proceed.countDown(); run.finish()
        val failure = run.error.get() as? XiaoweiFailure
        verify(failure?.stage == XiaoweiFailureStage.REPORT && failure.cause === original, "callback stage/cause wrapped away")
        verify(HLog.entries.size == 1 && HLog.entries.single().error === original, "callback log not original/limited")
        request.close()
    }
    case("transport timeout is failure rather than a ready answer") {
        Plan.onStart = { host, _ -> host.report(answer = 700) }
        val timeout = SocketTimeoutException("synthetic transport deadline")
        Plan.onRead = { throw timeout }
        val request = backend().createRequest()
        val snapshots = mutableListOf<String>()
        val observed = expect<SocketTimeoutException>("timeout outcome") {
            request.executeWithUpdates(QuoteAiInput("question"), output(), {}, { text, _ -> snapshots += text })
        }
        verify(observed === timeout && snapshots.isEmpty(), "timeout delivered as answer")
        request.close()
    }
    case("every precise store failure stops before Session construction or submission") {
        for (step in XiaoweiStoreStep.entries) {
            val original = IOException("private source path, SQL and secret")
            val detail = XiaoweiStoreFailure(step, original)
            Plan.onBegin = { throw detail }
            val request = backend().createRequest()
            val observed = expect<XiaoweiFailure>("typed pre-submit store failure") {
                request.execute(QuoteAiInput("question"), output()) {}
            }
            verify(observed.stage == XiaoweiFailureStage.STORE_OPEN && observed.cause === detail,
                "store step/original cause replaced by backend")
            verify(observed.panelMessage.contains("XW-D1-${step.code}") && !observed.panelMessage.contains("secret"),
                "fixed subcode missing or sensitive host data exposed")
            verify(Plan.sessions.isEmpty() && Plan.prepared.isEmpty() && !Plan.events.contains("submit"),
                "failed initial watermark constructed/submitted native session")
            request.close(); eventually("failed store released") { lease() == null }
        }
        Plan.onBegin = null
    }
    case("cancellation inside staged operations stays interruption rather than stage failure") {
        for (stage in listOf("begin", "read", "download")) {
            val request = backend().createRequest()
            val original = IOException("cancelled inside $stage")
            when (stage) {
                "begin" -> Plan.onBegin = { request.cancel(); throw original }
                "read" -> Plan.onRead = { request.cancel(); throw original }
                "download" -> {
                    Plan.onRead = { row(text = null, image = image()) }
                    Plan.onDownload = { _, _ -> request.cancel(); throw original }
                }
            }
            try {
                val observed = expect<InterruptedException>("cancelled $stage outcome") {
                    request.execute(QuoteAiInput("question"), output()) {}
                }
                verify(observed.cause === original, "cancelled $stage loses original guard failure")
                verify(Thread.currentThread().isInterrupted, "cancelled $stage clears interruption")
            } finally {
                Thread.interrupted()
                request.close()
            }
            eventually("cancelled $stage released") { lease() == null }
            if (stage == "begin") verify(Plan.sessions.isEmpty(), "cancelled baseline constructed host")
            Plan.onBegin = null; Plan.onRead = null; Plan.onDownload = null
        }
    }
    case("cancel/execute entry races never submit after closed entry or duplicate execute") {
        repeat(20) {
            val request = backend().createRequest(); val go = CountDownLatch(1)
            Plan.onStart = { host, _ -> host.report(answer = 700) }; Plan.onRead = { row() }
            val run = Running { go.await(); request.execute(QuoteAiInput("question"), output()) {} }
            val close = Thread({ go.await(); request.close() }, "close-racer").apply { start() }
            go.countDown(); run.finish(); close.join(1000)
            verify(!close.isAlive, "close deadlocked")
            verify(run.result.get() != null || run.error.get() is InterruptedException || run.error.get() is IllegalStateException,
                "entry-race outcome ${run.error.get()}")
            expect<Throwable>("terminal repeated execute") { request.execute(QuoteAiInput("again"), output()) {} }
            request.close(); eventually("entry-race lease") { lease() == null }
        }
    }
}

fun main(args: Array<String>) {
    root = File(args[0]).also { it.mkdirs() }
    coordinatorCases()
    backendCases()
    println("PASS $cases coordinator/backend JVM scenarios, $assertions assertions")
    println("BOUNDARY reference completion assumption only; no vendor JNI, service, Gradle or APK execution")
}
