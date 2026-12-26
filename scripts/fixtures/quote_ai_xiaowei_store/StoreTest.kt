package t.mma.hooks.items.quoteai.xiaowei

import com.tencent.mm.vfs.t7
import storefixture.FixtureDb as db
import java.io.File
import java.io.IOException

private var assertions = 0
private var cases = 0
private var active = true
private val stores = mutableListOf<XiaoweiMessageStore>()
private const val MARKER = "[请求编号 8a196fbb-7346-492e-95dc-e332ac5fe4e5]"
private fun expect(value: Boolean, message: String) { assertions++; check(value) { message } }
private fun expectError(message: String, action: () -> Unit) {
    try { action(); error("Expected IOException: $message") }
    catch (error: IOException) { assertions++ }
}
private fun store(): XiaoweiMessageStore = XiaoweiMessageStore(db.javaClass.classLoader) { active }.also { stores += it }
private fun databaseFile(): File = File(db.root, "ChatBot/chatbot_message.sqlite3")
private fun present() { databaseFile().parentFile.mkdirs(); databaseFile().writeText("synthetic-file-not-a-database") }
private fun request(id: Long = 1, dialogue: Long = 77, trace: String = "trace-a", sequence: Long? = 0,
                    type: Int = 1, blob: Any? = "{\"question\":\"$MARKER\"}".toByteArray()) {
    db.add(id, dialogue, trace, sequence, direction = 1, type = type, server = 900 + id, blob = blob)
}
private fun started(): XiaoweiMessageStore = store().also { it.begin(MARKER) }
private fun expectStep(step: XiaoweiStoreStep, action: () -> Unit): XiaoweiStoreFailure {
    try { action(); error("Expected Store failure at $step") }
    catch (error: IOException) {
        val detail = generateSequence(error as Throwable?) { it.cause }
            .filterIsInstance<XiaoweiStoreFailure>().firstOrNull()
        expect(detail?.step == step, "exact diagnostic step $step survives the complete cause chain")
        val panel = XiaoweiFailure(XiaoweiFailureStage.STORE_OPEN, error).panelMessage
        expect(panel.contains("XW-D1-${step.code}") && panel.contains(step.label), "fixed detail reaches local panel")
        expect(!panel.contains("secret") && !panel.contains("private") && !panel.contains(MARKER), "panel excludes host data")
        return checkNotNull(detail)
    }
}

fun main(args: Array<String>) {
    val root = File(args[0])
    db.start(args[1], args[2])
    fun test(name: String, block: () -> Unit) {
        cases++
        stores.clear(); active = true
        db.reset(File(root, "case-$cases")); present()
        t7.overridePath = null; XiaoweiWire.forceWrongCard = false; XiaoweiWire.forceWrongImage = false
        try {
            block()
            stores.forEach { it.close(); it.close() }
            expect(db.cursorOpened == db.cursorClosed, "all request-local cursors close")
            expect(db.coreClosed == 0, "host path-wide pool is never closed")
            expect(db.readOnlyOpened == db.readOnlyClosed, "private read-only baseline handles close")
            expect(db.queries.all { it.first.startsWith("SELECT ") }, "production queries are read-only SELECT")
            println("PASS $name")
        } catch (error: Throwable) {
            throw AssertionError("$name: ${error.message}", error)
        }
    }
    try {
        test("host isOpened zero-argument instance signature cannot resolve to its static JNI overload") {
            val type = com.tencent.wcdb.core.Database::class.java
            val methods = type.declaredMethods.filter { it.name == "isOpened" }
            expect(methods.any { it.parameterCount == 1 && it.parameterTypes.single() == Long::class.javaPrimitiveType &&
                java.lang.reflect.Modifier.isPrivate(it.modifiers) && java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                java.lang.reflect.Modifier.isNative(it.modifiers) }, "fixture retains real private static native isOpened(long)")
            val opened = t.mma.utils.KavaReflector.findMethod(type, "isOpened")
            expect(opened != null && opened.parameterCount == 0 && !t.mma.utils.KavaReflector.isStatic(opened),
                "exact zero-argument instance method selected among real overloads")
            started()
            expect(db.nativeQueries == 2 && db.readOnlyOpened == 0, "native schema and watermark complete with the resolved instance method")
        }
        test("interface resolution, document path and file validation have distinct diagnostic steps") {
            val loader = object : ClassLoader(db.javaClass.classLoader) {
                override fun loadClass(name: String): Class<*> {
                    if (name == "com.tencent.wcdb.core.Database") throw ClassNotFoundException("private descriptor secret")
                    return super.loadClass(name)
                }
            }
            expectStep(XiaoweiStoreStep.INTERFACE) { XiaoweiMessageStore(loader) { active } }
            db.pathFailure = IOException("private VFS secret")
            val pathError = expectStep(XiaoweiStoreStep.DIRECTORY) { store().begin(MARKER) }
            expect(generateSequence(pathError as Throwable?) { it.cause }.any { it === db.pathFailure }, "VFS cause retained")
            db.pathFailure = null
            expect(databaseFile().delete(), "replace fixture with directory")
            expect(databaseFile().mkdir(), "fixture directory created")
            expectStep(XiaoweiStoreStep.FILE) { store().begin(MARKER) }
        }
        test("construction and connection-state diagnostics preserve native linkage failures") {
            for (step in listOf(XiaoweiStoreStep.CORE, XiaoweiStoreStep.WRAPPER, XiaoweiStoreStep.STATE)) {
                val original = UnsatisfiedLinkError("private JNI secret $MARKER")
                db.constructorFailure = if (step == XiaoweiStoreStep.CORE) original else null
                db.wrapperFailure = if (step == XiaoweiStoreStep.WRAPPER) original else null
                db.stateFailure = if (step == XiaoweiStoreStep.STATE) original else null
                val detail = expectStep(step) { store().begin(MARKER) }
                expect(generateSequence(detail as Throwable?) { it.cause }.any { it === original }, "original linkage cause retained")
                expect(XiaoweiFailure(XiaoweiFailureStage.STORE_OPEN, detail).panelMessage.contains("原生库链接"), "known type uses fixed category")
            }
            expect(db.readOnlyOpened == 0 && db.queries.isEmpty(), "constructor/state errors never switch connections")
        }
        test("native schema and baseline diagnostics remain distinct with no query-error fallback") {
            db.queryError = true
            expectStep(XiaoweiStoreStep.NATIVE_SCHEMA) { store().begin(MARKER) }
            db.queryError = false
            db.beforeQuery = { sql -> if (sql.contains("MAX(localId)")) throw IOException("private baseline secret") }
            expectStep(XiaoweiStoreStep.NATIVE_BASELINE) { store().begin(MARKER) }
            expect(db.readOnlyOpened == 0, "native query failures do not enter private read-only path")
        }
        test("read-only open schema baseline and close failures keep their precise steps") {
            db.opened = false; db.failReadOnlyOpen = true
            expectStep(XiaoweiStoreStep.READONLY_OPEN) { store().begin(MARKER) }
            db.failReadOnlyOpen = false; db.queryError = true
            expectStep(XiaoweiStoreStep.READONLY_SCHEMA) { store().begin(MARKER) }
            db.queryError = false
            db.beforeQuery = { sql -> if (sql.contains("MAX(localId)")) throw IOException("private read-only baseline secret") }
            expectStep(XiaoweiStoreStep.READONLY_BASELINE) { store().begin(MARKER) }
            db.beforeQuery = null
            val closeError = IOException("private close secret")
            db.readOnlyCloseFailure = closeError
            val detail = expectStep(XiaoweiStoreStep.READONLY_CLOSE) { store().begin(MARKER) }
            expect(detail.cause === closeError, "close failure retained without changing result into success")
            db.queryError = true
            val primary = expectStep(XiaoweiStoreStep.READONLY_SCHEMA) { store().begin(MARKER) }
            expect(primary.suppressed.any { it === closeError }, "close failure cannot overwrite original query step")
            db.readOnlyCloseFailure = null
            expect(db.nativeQueries == 0, "private connection failure never changes native query routing")
        }
        test("thread interruption from native watermark is never converted into XW-D1") {
            val interrupted = InterruptedException("synthetic native baseline interruption")
            db.beforeQuery = { sql -> if (sql.contains("MAX(localId)")) throw interrupted }
            val observed = try {
                store().begin(MARKER)
                error("expected interrupted baseline")
            } catch (error: InterruptedException) { error }
            expect(observed === interrupted, "begin preserves the interruption object")
            expect(db.coreClosed == 0 && db.readOnlyOpened == 0, "interruption does not close or reroute host pool")

            db.beforeQuery = null
            val reader = started()
            val readInterruption = java.io.InterruptedIOException("synthetic answer interruption")
            db.beforeQuery = { sql -> if (sql.startsWith("SELECT DISTINCT dialogueId")) throw readInterruption }
            val readObserved = try {
                reader.read()
                error("expected interrupted answer read")
            } catch (error: java.io.InterruptedIOException) { error }
            expect(readObserved === readInterruption, "read preserves the interrupted IO object")
            db.beforeQuery = null
        }
        test("unopened native pool reads the pre-submit watermark through a private read-only handle") {
            request(1)
            db.add(2, blob = db.text(text = "old cached answer"))
            db.opened = false
            val s = started()
            expect(db.nativeQueries == 0, "unopened native pool receives no schema or baseline query")
            expect(db.readOnlyOpened == 1 && db.readOnlyClosed == 1 && db.readOnlyFlags == 17,
                "reference READONLY|NO_LOCALIZED_COLLATORS route is scoped and closed before submit")
            expect(s.read() == null && db.nativeQueries == 0, "unopened pool waits for host instead of issuing a query")
            db.opened = true
            expect(s.read() == null, "old marker and cached answer are excluded by the read-only watermark")
            request(3); db.add(4, server = 504, blob = db.text(server = 504, text = "new answer"))
            expect(s.read()?.text == "new answer", "native reader resumes with post-watermark ownership once opened")
        }
        test("private read-only watermark failures stop submission and release their handles") {
            db.opened = false; db.failReadOnlyOpen = true
            expectError("read-only open fails") { store().begin(MARKER) }
            expect(db.nativeQueries == 0 && db.readOnlyOpened == 0, "failed read-only open has no native query fallback")
            db.failReadOnlyOpen = false; db.queryError = true
            expectError("read-only query fails") { store().begin(MARKER) }
            expect(db.readOnlyOpened == 1 && db.readOnlyClosed == 1, "read-only query failure closes its private handle")
            expect(db.nativeQueries == 0, "failed query is never interpreted as a zero baseline")
        }
        test("read-only schema and baseline Cursor failures preserve ownership and close resources") {
            db.opened = false; db.nullCursor = true
            expectError("read-only schema cursor missing") { store().begin(MARKER) }
            db.nullCursor = false
            db.beforeQuery = { sql -> if (sql.contains("MAX(localId)")) db.nullCursor = true }
            expectError("read-only baseline cursor missing") { store().begin(MARKER) }
            db.beforeQuery = null; db.nullCursor = false; db.cursorFailure = "getLong"
            expectError("read-only baseline value access failed") { store().begin(MARKER) }
            expect(db.readOnlyOpened == 3 && db.readOnlyClosed == 3,
                "every failed private connection is closed")
            expect(db.nativeQueries == 0, "private query errors do not retry against the native pool")
        }
        test("read-only schema mismatch remains a hard pre-submit failure") {
            db.opened = false
            db.execute("DROP TABLE chatbot_message")
            db.execute("CREATE TABLE chatbot_message(localId INTEGER)")
            expectError("read-only fixed schema missing") { store().begin(MARKER) }
            expect(db.readOnlyOpened == 1 && db.readOnlyClosed == 1 && db.nativeQueries == 0,
                "schema mismatch closes private handle and cannot silently use baseline zero")
        }
        test("cancellation between read-only schema and watermark stops the request") {
            db.opened = false
            db.beforeQuery = { sql -> if (sql.contains("LIMIT 0")) active = false }
            expectError("cancelled during read-only schema") { store().begin(MARKER) }
            expect(db.queries.size == 1 && db.queries.single().first.endsWith("LIMIT 0"),
                "cancelled request never runs the watermark query")
            expect(db.readOnlyOpened == 1 && db.readOnlyClosed == 1,
                "cancellation releases the private connection")
            expect(store().read() == null, "cancelled owner never yields output")
        }
        test("both WCDB constructors retain the original cause instead of converting it to null") {
            for (wrapper in listOf(false, true)) {
                val original = IOException(if (wrapper) "fixture wrapper cause" else "fixture core cause")
                db.constructorFailure = if (wrapper) null else original
                db.wrapperFailure = if (wrapper) original else null
                try { store().begin(MARKER); error("expected constructor error") }
                catch (error: IOException) {
                    expect(generateSequence(error as Throwable?) { it.cause }.any { it === original },
                        "original constructor cause remains available to XW-D1 logs")
                }
            }
            expect(db.readOnlyOpened == 0, "constructor failures never switch to another reader")
        }
        test("begin validates a single-use request and marker") {
            val s = store()
            expectError("read before begin") { s.read() }
            for (bad in listOf("", "short", " ".repeat(20), "a".repeat(129), "0123456789abcde\n")) {
                expectError("invalid marker") { s.begin(bad) }
            }
            s.begin(MARKER)
            expectError("begin twice") { s.begin(MARKER) }
            expect(s.read() == null, "no output without marker row")
        }
        test("exact post-baseline marker binds plain text input") {
            val s = started()
            request()
            db.add(2, blob = db.text(text = "first snapshot"))
            val first = s.read()!!
            expect(first.dialogueId == 77L && first.trace == "trace-a", "identity comes from marker row")
            expect(first.text == "first snapshot" && first.textServerId == 501L && first.newText, "first complete snapshot")
            expect(s.read()!!.let { it.text == first.text && !it.newText }, "repeated complete snapshot is not appended")
            db.add(3, server = 502, blob = db.text(server = 502, text = "second snapshot"))
            expect(s.read()!!.let { it.text == "second snapshot" && it.textServerId == 502L && it.newText }, "latest snapshot replaces earlier body")
        }
        test("freshness excludes old marker and old matching answers") {
            request(1)
            db.add(2, blob = db.text(text = "old answer"))
            val s = started()
            expect(s.read() == null, "pre-baseline marker never binds")
            request(3)
            expect(s.read() == null, "pre-baseline same identity answer never leaks")
            db.add(4, server = 504, blob = db.text(server = 504, text = "fresh"))
            expect(s.read()!!.text == "fresh", "fresh post-baseline answer is visible")
        }
        test("raw BLOB marker matching handles UTF-8 and NUL-prefixed PB") {
            val s = started()
            request(blob = byteArrayOf(0, 10, 0, 127) + MARKER.toByteArray(Charsets.UTF_8) + byteArrayOf(0))
            db.add(2)
            expect(s.read()!!.text == "answer", "marker found after embedded NUL without text coercion")
        }
        test("JSON TEXT storage marker is compared as raw UTF-8 bytes") {
            val s = started()
            request(blob = "{\"prompt\":\"$MARKER\"}")
            db.add(2)
            expect(s.read()!!.text == "answer", "TEXT column stores marker consistently")
        }
        test("partial marker other direction and wrong identity never bind") {
            val s = started()
            request(blob = MARKER.dropLast(1).toByteArray())
            db.add(2, direction = 0, blob = MARKER.toByteArray())
            request(3, dialogue = 0)
            request(4, trace = "x".repeat(257))
            expect(s.read() == null, "only complete valid post-baseline outbound marker is eligible")
        }
        test("duplicate physical rows with identical triple are unambiguous") {
            val s = started(); request(1); request(2); db.add(3)
            expect(s.read()!!.text == "answer", "DISTINCT identities not row count")
        }
        test("two dialogues or sequences for one marker are rejected") {
            val s = started(); request(1); request(2, dialogue = 78)
            expectError("ambiguous marker dialogue") { s.read() }
            db.execute("DELETE FROM chatbot_message")
            request(1, sequence = 1); request(2, sequence = 2)
            expectError("ambiguous marker sequence") { s.read() }
        }
        test("bound identity mutation is rejected on later poll") {
            val s = started(); request(); db.add(2); s.read()
            db.execute("UPDATE chatbot_message SET traceMsgid='trace-changed' WHERE direction=1")
            expectError("trace changes after binding") { s.read() }
        }
        test("bound marker disappearing is rejected") {
            val s = started(); request(); db.add(2); s.read()
            db.execute("DELETE FROM chatbot_message WHERE direction=1")
            expectError("marker vanished") { s.read() }
        }
        test("invalid bounded identity values are explicit failures") {
            val s = started(); request(sequence = -1)
            expectError("negative sequence") { s.read() }
            db.execute("DELETE FROM chatbot_message"); request(trace = "   ")
            expectError("blank trace") { s.read() }
        }
        test("null sequence is normalized to zero without report identifiers") {
            val s = started(); request(sequence = null); db.add(2)
            expect(s.read()!!.dialogueId == 77L, "NULL sequence still binds marker dialogue")
        }
        test("unrelated incoming dialogue trace direction and type are excluded") {
            val s = started(); request()
            db.add(2, dialogue = 88, blob = db.text(88, text = "wrong dialogue"))
            db.add(3, trace = "wrong", blob = db.text(text = "wrong trace"))
            db.add(4, direction = 1, blob = db.text(text = "outbound"))
            db.add(5, type = 99, blob = db.text(text = "wrong type"))
            expect(s.read() == null, "no unrelated result")
            db.add(6, blob = db.text(text = "right"))
            expect(s.read()!!.text == "right", "correct row only")
        }
        test("latest text and image are selected separately with at most two rows") {
            val s = started(); request()
            db.add(2, server = 500, blob = db.text(server = 500, text = "old"))
            db.add(3, type = 1, server = 600, blob = db.image(server = 600))
            db.add(4, server = 502, blob = db.text(server = 502, text = "new"))
            val result = s.read()!!
            expect(result.text == "new" && result.image?.serverId == 600L, "independent latest rows")
            expect(result.image?.queryId == 77L && result.newText, "image double identity preserved")
            expect(db.queries.last().first.endsWith("ORDER BY type LIMIT 2"), "answer candidates bounded")
        }
        test("a different image result on later poll is explicit ambiguity") {
            val s = started(); request()
            db.add(2, type = 1, server = 600, blob = db.image(server = 600))
            expect(s.read()!!.image?.serverId == 600L, "first image candidate")
            expect(s.read()!!.image?.serverId == 600L, "same candidate may be polled again")
            db.add(3, type = 1, server = 601, blob = db.image(server = 601))
            expectError("a later image must not silently replace request output") { s.read() }
        }
        test("sequence fallback requires matching answer sequence") {
            val s = started(); request(sequence = 5, type = 30)
            db.add(2, sequence = 5, trace = "trace-fallback", direction = 1, type = 1)
            db.add(3, sequence = 6, trace = "trace-fallback", blob = db.text(text = "wrong sequence"))
            expect(s.read() == null, "fallback does not match by trace alone")
            db.add(4, sequence = 5, trace = "trace-fallback", blob = db.text(text = "same sequence"))
            expect(s.read()!!.text == "same sequence", "one observed outbound sequence trace fallback")
        }
        test("sequence ambiguity is rejected before returning exact trace output") {
            val s = started(); request(sequence = 5)
            db.add(2, sequence = 5, trace = "other", direction = 1, type = 1)
            db.add(3, sequence = 5)
            expectError("two outbound sequence traces") { s.read() }
        }
        test("two permitted incoming trace identities cannot be merged") {
            val s = started(); request(sequence = 5, type = 30)
            db.add(2, sequence = 5, trace = "fallback", direction = 1, type = 1)
            db.add(3, sequence = 5, blob = db.text(text = "exact"))
            db.add(4, sequence = 5, trace = "fallback", type = 1, server = 600, blob = db.image(server = 600))
            expectError("cross-trace result mixture") { s.read() }
        }
        test("answer trace cannot change across polls") {
            val s = started(); request(sequence = 5, type = 30)
            db.add(2, sequence = 5, trace = "fallback", direction = 1, type = 1)
            db.add(3, sequence = 5, blob = db.text(text = "exact"))
            expect(s.read()!!.text == "exact", "initial exact answer trace")
            db.execute("DELETE FROM chatbot_message WHERE direction=0")
            db.add(4, sequence = 5, trace = "fallback", blob = db.text(text = "other trace"))
            expectError("later fallback cannot change answer identity") { s.read() }
        }
        test("an image-only newer card preserves earlier text source row ID") {
            val s = started(); request(); db.add(2)
            expect(s.read()!!.textServerId == 501L, "initial text source")
            db.add(3, type = 30, server = 602, blob = db.image(server = 602))
            val update = s.read()!!
            expect(update.text == "answer" && update.textServerId == 501L && !update.newText, "image must not claim earlier text")
            expect(update.image?.serverId == 602L, "new image source retained separately")
        }
        test("wrong card meta identifiers never return output") {
            val s = started(); request()
            db.add(2, blob = db.text(dialogue = 78))
            expect(s.read() == null, "wrong query meta filtered")
            db.add(3, server = 502, blob = db.text(server = 503))
            expect(s.read() == null, "wrong server meta filtered")
        }
        test("Store independently checks codec output identities") {
            val s = started(); request(); db.add(2)
            XiaoweiWire.forceWrongCard = true
            expectError("codec server mismatch") { s.read() }
            XiaoweiWire.forceWrongCard = false
            db.add(3, type = 1, server = 601, blob = db.image())
            XiaoweiWire.forceWrongImage = true
            expectError("codec image query mismatch") { s.read() }
        }
        test("oversized BLOB result fails instead of silently returning no answer") {
            val s = started(); request(); db.add(2, blob = ByteArray(65537) { 65 })
            expectError("oversized card") { s.read() }
        }
        test("byte bound applies to TEXT storage, not Unicode character count") {
            val s = started(); request(); db.add(2, blob = "薇".repeat(30000))
            expectError("oversized UTF-8 bytes") { s.read() }
        }
        test("oversized outbound marker BLOB cannot bind") {
            val s = started(); request(blob = MARKER.toByteArray() + ByteArray(65536))
            db.add(2)
            expect(s.read() == null, "over-capacity outbound candidate is ineligible")
        }
        test("truncated empty malformed and non-positive server cards fail explicitly") {
            val s = started(); request(); db.add(2)
            db.alterBlob = true
            expectError("truncated blob") { s.read() }
            db.alterBlob = false
            db.add(3, blob = byteArrayOf())
            expectError("empty blob") { s.read() }
            db.add(4, blob = "malformed".toByteArray())
            expectError("codec malformed") { s.read() }
            db.add(5, server = 0, blob = db.text(server = 0))
            expectError("zero server") { s.read() }
        }
        test("missing file begins baseline zero then lazily opens") {
            expect(databaseFile().delete(), "remove synthetic file")
            val s = started()
            expect(s.read() == null && db.coreCreated == 0, "no DB open or creation before file exists")
            present(); db.add(1, blob = db.text(text = "unowned existing result"))
            expect(s.read() == null, "new database with unmarked answers does not bind")
            request(2); db.add(3)
            expect(s.read()!!.text == "answer", "later DB appears with zero baseline")
        }
        test("file or directory disappearing after binding is rejected") {
            val s = started(); request(); db.add(2); s.read()
            expect(databaseFile().delete(), "remove bound file")
            expectError("bound DB vanished") { s.read() }
        }
        test("non-file target and path changes are explicit failures") {
            expect(databaseFile().delete(), "remove target"); databaseFile().mkdirs()
            expectError("directory instead of database") { store().begin(MARKER) }
            databaseFile().delete(); present()
            val s = started(); t7.overridePath = File(db.root, "other-account").absolutePath
            expectError("path switched") { s.read() }
        }
        test("relative or invalid document path is rejected") {
            for (path in listOf("relative", " ", "/root\u0000bad", "x".repeat(4097))) {
                t7.overridePath = path
                expectError("invalid path") { store().begin(MARKER) }
            }
        }
        test("ordinary open and query failures stay explicit") {
            db.failConstructor = true
            expectError("ordinary constructor failure") { store().begin(MARKER) }
            db.failConstructor = false; db.queryError = true
            expectError("ordinary schema query failure") { store().begin(MARKER) }
            db.queryError = false
            expect(db.readOnlyOpened == 0, "native query failures never trigger the read-only route")
            val s = started(); db.opened = false
            expectError("lost reader") { s.read() }
        }
        test("schema mismatch and missing Cursor fail at begin") {
            db.execute("DROP TABLE chatbot_message")
            db.execute("CREATE TABLE chatbot_message(localId INTEGER)")
            expectError("fixed schema missing") { store().begin(MARKER) }
        }
        test("null cursor is not mistaken for an empty result") {
            val s = started(); request(); db.nullCursor = true
            expectError("query returned null") { s.read() }
        }
        test("cursor failure still closes every successful query cursor") {
            val s = started(); request(); db.add(2); db.cursorFailure = "getBlob"
            expectError("cursor getBlob failure") { s.read() }
        }
        test("task cancellation during parsing discards late snapshot") {
            val s = started(); request(); db.add(2); db.flipCurrent = { active = false }
            expect(s.read() == null, "late data not published")
            expect(s.read() == null, "retired request remains quiet")
        }
        test("close is idempotent and prevents later reads or restart") {
            val s = started(); request(); db.add(2); s.close(); s.close()
            val before = db.queries.size
            expect(s.read() == null && db.queries.size == before, "closed task performs zero queries")
            expectError("closed begin") { s.begin(MARKER) }
        }
        println("RESULT XiaoweiMessageStore: $cases cases, $assertions assertions, 0 failures; real in-memory SQLite SQL and unchanged production Store/KavaReflector")
    } finally {
        stores.forEach { it.close() }
        db.stop()
    }
}
