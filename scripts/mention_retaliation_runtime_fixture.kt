package t.mma.hooks.items.mentionretaliation

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import t.mma.hooks.api.model.WeChatMessage

private const val NOW = 1_800_000_000_000L
private const val GROUP = "room@chatroom"
private const val SELF = "wxid_self"
private const val ALICE = "wxid_alice"
private var assertions = 0
private var category = ""
private val counts = linkedMapOf<String, Int>()
private fun expect(value: Boolean, label: String) {
    assertions++
    counts[category] = (counts[category] ?: 0) + 1
    check(value) { "$category: $label" }
}
private fun source(vararg users: String) = "<msgsource><atuserlist><![CDATA[${users.joinToString(",")}]]></atuserlist></msgsource>"
private fun incoming(
    id: Long = 101L, sender: String = ALICE, group: String = GROUP,
    body: String = "@本人\u2005请说一句", msgSource: String = source(SELF),
    time: Long = NOW, outgoing: Boolean = false, eventSelf: String = SELF, type: Int = 1,
): WeChatMessage = WeChatMessage.fromTransient(group, sender, body, time, outgoing, type, id, msgSource, eventSelf)
private fun stored(
    id: Long = 101L, local: Long = 7L, group: String = GROUP,
    body: String = "$ALICE:\n@本人\u2005请说一句", msgSource: String = source(SELF),
    time: Long = NOW, direction: Int = 0, eventSelf: String = SELF,
    reserved: String = "", type: Int = 1,
) = WeChatMessage(local, id, type, 0, direction, time, group, body, "", reserved, "", 0, msgSource, eventSelf)

private data class Sent(val group: String, val sender: String, val text: String, val hidden: Boolean)
private class Host(
    @Volatile var settings: MentionRetaliationConfig = MentionRetaliationConfig(enabled = true),
    val ledger: MutableSet<String> = ConcurrentHashMap.newKeySet<String>(),
) : MentionRetaliationEngine.Ports {
    @Volatile var clock = NOW
    @Volatile var account = SELF
    @Volatile var generateError: Throwable? = null
    @Volatile var sendError: Throwable? = null
    @Volatile var seenError: Throwable? = null
    @Volatile var reserveError: Throwable? = null
    @Volatile var reportError: Throwable? = null
    @Volatile var accepted = true
    @Volatile var reservationAccepted = true
    @Volatile var generated = "AI 回复"
    @Volatile var duringGenerate: (() -> Unit)? = null
    @Volatile var duringReserve: (() -> Unit)? = null
    val generatedInputs = CopyOnWriteArrayList<Pair<MentionRetaliationConfig, String>>()
    val sent = CopyOnWriteArrayList<Sent>()
    val reservations = CopyOnWriteArrayList<Pair<String, Long>>()
    val reports = CopyOnWriteArrayList<Pair<String, Throwable?>>()
    override fun now() = clock
    override fun selfId() = account
    override fun config() = settings
    override fun seen(key: String): Boolean { seenError?.let { throw it }; return ledger.contains(key) }
    override fun reserve(key: String, at: Long): Boolean {
        reserveError?.let { throw it }
        reservations += key to at
        duringReserve?.let { duringReserve = null; it() }
        return reservationAccepted && ledger.add(key)
    }
    override fun generate(config: MentionRetaliationConfig, content: String): String {
        generatedInputs += config to content
        duringGenerate?.let { duringGenerate = null; it() }
        generateError?.let { throw it }
        return generated
    }
    override fun send(group: String, sender: String, text: String, hidden: Boolean): Boolean {
        sent += Sent(group, sender, text, hidden)
        sendError?.let { throw it }
        return accepted
    }
    override fun report(stage: String, error: Throwable?) { reports += stage to error; reportError?.let { throw it } }
    fun engine(startedAt: Long = NOW - 1_000) = MentionRetaliationEngine(this, startedAt)
}

private fun defaultsAndRouting() {
    category = "defaults and one-recipient routing"
    val defaults = MentionRetaliationConfig()
    expect(!defaults.enabled && !defaults.aiEnabled && !defaults.hiddenAt, "all side-effect switches default off")
    expect(defaults.replyText == "收到，请直接说事。", "fixed reply default is stable")
    expect(defaults.excludedGroups.isEmpty() && defaults.excludedFriends.isEmpty(), "exclusions default empty")
    val off = Host(defaults)
    off.engine().handle(incoming())
    expect(off.sent.isEmpty() && off.generatedInputs.isEmpty() && off.reservations.isEmpty(), "default off performs no side effect")

    val host = Host(defaults.copy(enabled = true, replyText = "仅回复这条"))
    val message = incoming()
    expect(message.getSendTalker() == ALICE && message.bodyContent() == "@本人\u2005请说一句", "real PB model reconstructs group sender prefix")
    val original = message.content
    host.engine().handle(message)
    expect(host.sent == listOf(Sent(GROUP, ALICE, "仅回复这条", false)), "one incoming message yields one reply to original sender only")
    expect(message.content == original && message.msgSource == source(SELF), "source message and metadata remain unchanged")
    expect(host.reservations.size == 1 && host.ledger.size == 1, "one stable source identity reserved exactly once")
    expect(host.reservations.single().second == NOW, "reservation uses injected clock")
    expect(host.generatedInputs.isEmpty(), "fixed mode never calls AI")

    val hidden = Host(defaults.copy(enabled = true, hiddenAt = true, replyText = "纯正文，不显示名单"))
    hidden.engine().handle(incoming())
    expect(hidden.sent == listOf(Sent(GROUP, ALICE, "纯正文，不显示名单", true)), "hidden mode sends exact reply body and singleton sender separately")
    expect('@' !in hidden.sent.single().text, "hidden response contains no synthetic visible mention")

    for (blank in listOf("", " ", "\n\t")) {
        val fallback = Host(defaults.copy(enabled = true, replyText = blank))
        fallback.engine().handle(incoming())
        expect(fallback.sent.single().text == defaults.replyText, "blank fixed content falls back to stable default")
    }
}

private fun mentionSemantics() {
    category = "real source and explicit mention semantics"
    val rejected = listOf(
        "plain visual @me" to incoming(msgSource = ""),
        "other recipient" to incoming(msgSource = source("wxid_other")),
        "notify all" to incoming(msgSource = source("notify@all")),
        "announcement all" to incoming(msgSource = source("announcement@all")),
        "mixed all and me" to incoming(msgSource = source(SELF, "notify@all")),
        "expanded all" to incoming(body = "@所有人\u2005注意", msgSource = source(SELF)),
        "positive atall flag" to incoming(msgSource = "<msgsource><atuserlist>$SELF</atuserlist><atall>1</atall></msgsource>"),
        "quoted-only source" to incoming(body = "<msg><appmsg><type>57</type><refermsg><msgsource><atuserlist>$SELF</atuserlist></msgsource></refermsg></appmsg></msg>", msgSource = "", type = 49),
        "escaped quoted source" to incoming(body = "<msg><appmsg><type>57</type><refermsg><msgsource><atuserlist>$SELF</atuserlist></msgsource></refermsg></appmsg></msg>".replace("<", "&lt;").replace(">", "&gt;"), msgSource = "", type = 49),
        "reserved quoted source" to stored(msgSource = "", reserved = "<refermsg><msgsource><atuserlist>$SELF</atuserlist></msgsource></refermsg>"),
    )
    for ((label, message) in rejected) {
        val host = Host()
        host.engine().handle(message)
        expect(host.sent.isEmpty() && host.reservations.isEmpty(), "$label never triggers")
    }
    val accepted = listOf(
        "explicit ordinary" to source(SELF),
        "raw CDATA" to "<msgsource><atuserlist><![CDATA[$SELF]]></atuserlist></msgsource>",
        "encoded source" to source(SELF).replace("<", "&lt;").replace(">", "&gt;"),
        "multi recipient" to source("wxid_other", SELF),
        "key value source" to ".msgsource.atuserlist=$SELF",
    )
    for ((label, raw) in accepted) {
        val host = Host()
        val message = incoming(body = "正文可完全没有艾特显示", msgSource = raw)
        expect(message.isAtMe(SELF), "$label recognized by real model")
        host.engine().handle(message)
        expect(host.sent.size == 1 && host.sent.single().sender == ALICE, "$label triggers one reply")
    }
    val inline = stored(msgSource = "", body = "$ALICE:\n正文<msgsource><atuserlist>$SELF</atuserlist></msgsource>")
    val host = Host()
    expect(inline.getMsgSource().contains(SELF) && inline.isAtMe(SELF), "stored content source fallback is real")
    host.engine().handle(inline)
    expect(host.sent.isEmpty() && host.reservations.isEmpty(), "content-only source text is never real native mention metadata")
    for (fakeBody in listOf(
        "<msgsource><atuserlist>$SELF</atuserlist></msgsource>",
        "<MSGSOURCE x='1'><atuserlist>$SELF</atuserlist></MSGSOURCE>",
        "&lt;msgsource&gt;&lt;atuserlist&gt;$SELF&lt;/atuserlist&gt;&lt;/msgsource&gt;",
        "前文< msgsource data='fake'>后文",
    )) {
        val spoofed = Host()
        spoofed.engine().handle(incoming(body = fakeBody, msgSource = source(SELF)))
        expect(spoofed.sent.isEmpty() && spoofed.reservations.isEmpty(), "PB content-promoted source in text is rejected: $fakeBody")
    }
    val quotedNative = Host()
    quotedNative.engine().handle(incoming(msgSource = "<msgsource><refermsg><atuserlist>$SELF</atuserlist></refermsg></msgsource>"))
    expect(quotedNative.sent.isEmpty(), "quoted recipient inside real native metadata is isolated")
}

private fun inboundIdentityAndExclusions() {
    category = "inbound account and exclusions"
    val rejected = listOf(
        "outgoing PB" to incoming(outgoing = true),
        "outgoing DB" to stored(direction = 1),
        "non-inbound direction" to stored(direction = 2),
        "own sender" to incoming(sender = SELF),
        "private message" to incoming(group = ALICE),
        "official account" to incoming(group = "gh_service"),
        "missing group sender" to incoming(sender = ""),
        "sender is group" to incoming(sender = GROUP),
        "event belongs to old account" to incoming(eventSelf = "wxid_previous"),
        "missing server id" to incoming(id = 0),
        "negative server id" to incoming(id = -1),
        "local-only record" to stored(id = 0, local = 88),
    )
    for ((label, message) in rejected) {
        val host = Host()
        host.engine().handle(message)
        expect(host.sent.isEmpty() && host.reservations.isEmpty(), "$label fails closed")
    }
    val unready = Host().also { it.account = "" }
    unready.engine().handle(incoming())
    expect(unready.sent.isEmpty() && unready.generatedInputs.isEmpty(), "unknown current account has no side effects")
    val emptyEventSelf = Host()
    emptyEventSelf.engine().handle(incoming(eventSelf = ""))
    expect(emptyEventSelf.sent.size == 1, "empty legacy event account can use live current account")

    val excludedGroup = Host(MentionRetaliationConfig(enabled = true, excludedGroups = setOf(GROUP)))
    excludedGroup.engine().handle(incoming())
    expect(excludedGroup.sent.isEmpty() && excludedGroup.reservations.isEmpty(), "excluded group is skipped")
    val excludedFriend = Host(MentionRetaliationConfig(enabled = true, excludedFriends = setOf(ALICE)))
    excludedFriend.engine().handle(incoming())
    expect(excludedFriend.sent.isEmpty() && excludedFriend.reservations.isEmpty(), "excluded friend also excluded as group sender")
    val allowed = Host(MentionRetaliationConfig(enabled = true, excludedGroups = setOf("other@chatroom"), excludedFriends = setOf("wxid_bob")))
    allowed.engine().handle(incoming())
    expect(allowed.sent.size == 1, "unrelated exclusions do not suppress eligible message")
}

private fun freshnessAndDedupe() {
    category = "history boundary stable identity and cooldown"
    for ((label, time) in listOf(
        "zero time" to 0L, "negative time" to -1L,
        "before start grace" to NOW - 2_001L,
        "old history" to NOW - 300_001L,
        "future outside tolerance" to NOW + 300_001L,
    )) {
        val host = Host()
        host.engine().handle(incoming(time = time))
        expect(host.sent.isEmpty() && host.reservations.isEmpty(), "$label ignored")
    }
    for (time in listOf(NOW - 2_000L, NOW, NOW + 299_999L)) {
        val host = Host()
        host.engine().handle(incoming(time = time))
        expect(host.sent.size == 1, "valid boundary time $time accepted")
    }
    val host = Host()
    val engine = host.engine()
    engine.handle(incoming())
    host.clock += 10_000
    engine.handle(incoming())
    engine.handle(stored(local = 999))
    expect(host.sent.size == 1, "PB, DB and repeated notifications share stable server identity")
    expect(host.reservations.size == 1, "already seen server identity never reserves twice")
    val restarted = host.engine(startedAt = NOW - 1_000)
    restarted.handle(incoming())
    expect(host.sent.size == 1, "recreated engine honors injected durable seen ledger")
    val otherAccount = Host(ledger = host.ledger).also { it.account = "wxid_second" }
    otherAccount.engine().handle(incoming(msgSource = source("wxid_second"), eventSelf = "wxid_second"))
    expect(otherAccount.sent.size == 1, "durable seen namespace is account scoped")
    val otherGroup = host.engine()
    otherGroup.handle(incoming(group = "second@chatroom"))
    expect(host.sent.last().group == "second@chatroom" && host.sent.size == 2, "same server id in distinct group uses separate identity")

    val throttle = Host()
    val guard = throttle.engine()
    guard.handle(incoming(id = 201))
    guard.handle(incoming(id = 202))
    expect(throttle.sent.size == 1, "same group/sender rapid follow-up suppressed, no timer")
    guard.handle(incoming(id = 203, sender = "wxid_bob"))
    expect(throttle.sent.size == 2, "another sender is independent")
    guard.handle(incoming(id = 204, group = "other@chatroom"))
    expect(throttle.sent.size == 3, "another group is independent")
    throttle.clock += 3_001
    val claimsBeforeReplay = throttle.reservations.size
    guard.handle(incoming(id = 202))
    expect(throttle.sent.size == 3 && throttle.reservations.size == claimsBeforeReplay,
        "burst-suppressed source identity is consumed and replay after cooldown stays silent")
    guard.handle(incoming(id = 205, time = throttle.clock))
    expect(throttle.sent.size == 4, "after short protection window a genuinely new event responds immediately")

    val refusedReserve = Host().also { it.reservationAccepted = false }
    refusedReserve.engine().handle(incoming())
    expect(refusedReserve.sent.isEmpty() && refusedReserve.reservations.size == 1, "failed reservation prevents send")
    val seconds = Host()
    seconds.engine().handle(incoming(time = NOW / 1000))
    expect(seconds.sent.size == 1, "PB seconds timestamp is normalized once")
    for ((clock, start) in listOf(0L to NOW, -1L to NOW, NOW to 0L, NOW to -1L)) {
        val invalid = Host().also { it.clock = clock }
        invalid.engine(startedAt = start).handle(incoming())
        expect(invalid.sent.isEmpty(), "invalid injected clock/start boundary fails closed")
    }
    val window = Host()
    window.engine(startedAt = NOW - 600_000).handle(incoming(time = NOW - 300_000))
    expect(window.sent.size == 1, "exact five-minute lower edge is included")
    val future = Host()
    future.engine().handle(incoming(time = NOW + 300_000))
    expect(future.sent.size == 1, "exact five-minute upper edge is included")
    val otherIdentity = Host()
    val otherEngine = otherIdentity.engine()
    otherEngine.handle(incoming())
    otherIdentity.clock += 3_001
    otherEngine.handle(incoming(id = 999L, time = otherIdentity.clock))
    expect(otherIdentity.sent.size == 2, "same visible content with different stable id is a different message")
}

private fun aiAndInvalidation() {
    category = "AI output fallback and late invalidation"
    val config = MentionRetaliationConfig(enabled = true, aiEnabled = true, aiBaseUrl = "https://example.invalid/v1",
        aiApiKey = "unit-test-key", aiModel = "unit-model", aiPrompt = "只输出一句话", replyText = "固定兜底")
    val host = Host(config)
    host.engine().handle(incoming(body = "@本人\u2005问题 <正文>"))
    expect(host.generatedInputs.size == 1 && host.generatedInputs.single().first == config, "exact AI configuration reaches injected client")
    expect(host.generatedInputs.single().second.contains("问题 <正文>"), "source message content reaches AI")
    expect(host.sent.single().text == host.generated, "AI reply replaces fixed reply once")

    for (blank in listOf("", " ", "\n\t")) {
        val fallback = Host(config).also { it.generated = blank }
        fallback.engine().handle(incoming())
        expect(fallback.sent.single().text == "固定兜底", "empty AI response uses custom fixed fallback")
    }
    val failed = Host(config).also { it.generateError = IOException("synthetic client failure") }
    failed.engine().handle(incoming())
    expect(failed.sent.single().text == "固定兜底", "AI exception uses fixed fallback")
    expect(failed.reports.isNotEmpty(), "AI failure is reported")
    val allBlank = Host(config.copy(replyText = "  ")).also { it.generateError = IOException("failed") }
    allBlank.engine().handle(incoming())
    expect(allBlank.sent.single().text == MentionRetaliationConfig().replyText, "empty AI plus empty fixed reply uses stable default")

    val changes: List<Pair<String, (Host, MentionRetaliationEngine) -> Unit>> = listOf(
        "closed" to { _, engine -> engine.close() },
        "disabled" to { changed, _ -> changed.settings = changed.settings.copy(enabled = false) },
        "account changed" to { changed, _ -> changed.account = "wxid_other_account" },
        "group excluded" to { changed, _ -> changed.settings = changed.settings.copy(excludedGroups = setOf(GROUP)) },
        "sender excluded" to { changed, _ -> changed.settings = changed.settings.copy(excludedFriends = setOf(ALICE)) },
        "reply edited" to { changed, _ -> changed.settings = changed.settings.copy(replyText = "新配置") },
        "hidden mode changed" to { changed, _ -> changed.settings = changed.settings.copy(hiddenAt = true) },
        "AI model changed" to { changed, _ -> changed.settings = changed.settings.copy(aiModel = "new-model") },
    )
    for ((label, change) in changes) {
        val changed = Host(config)
        val engine = changed.engine()
        changed.duringGenerate = { change(changed, engine) }
        engine.handle(incoming())
        expect(changed.sent.isEmpty() && changed.reservations.isEmpty(), "$label during AI invalidates pending reply before reserve/send")
    }
    for ((label, change) in changes) {
        val changed = Host(config)
        val engine = changed.engine()
        changed.duringReserve = { change(changed, engine) }
        engine.handle(incoming())
        expect(changed.sent.isEmpty() && changed.reservations.size == 1 && changed.ledger.size == 1,
            "$label while reserve is committing retains claim and suppresses send")
    }
    val closed = Host(config)
    val engine = closed.engine()
    engine.close(); engine.close(); engine.handle(incoming())
    expect(closed.generatedInputs.isEmpty() && closed.sent.isEmpty(), "closed engine is idempotent and never starts new work")

    val reentrant = Host(config)
    val owner = reentrant.engine()
    reentrant.duringGenerate = { owner.handle(incoming()) }
    owner.handle(incoming())
    expect(reentrant.generatedInputs.size == 1 && reentrant.sent.size == 1, "pending claim blocks recursive duplicate before AI completes")
    val expired = Host(config)
    expired.duringGenerate = { expired.clock += 300_001 }
    expired.engine().handle(incoming())
    expect(expired.sent.isEmpty() && expired.reservations.isEmpty(), "source expires while AI is running")
    val boundedInput = Host(config)
    boundedInput.engine().handle(incoming(body = "输入".repeat(10_000)))
    expect(boundedInput.generatedInputs.single().second.length <= 8_000, "AI input bounded independently of received message length")
    val boundedOutput = Host(config).also { it.generated = "回答".repeat(10_000) }
    boundedOutput.engine().handle(incoming())
    expect(boundedOutput.sent.single().text.length <= 2_000, "AI reply is bounded to one compact text send")
    val nul = Host(config).also { it.generated = "前\u0000后" }
    nul.engine().handle(incoming())
    expect(nul.sent.single().text == "前后", "transport strips NUL without inserting visible mentions")
    val reportFails = Host(config).also { it.generateError = IOException("client failure"); it.reportError = IOException("logger failure") }
    reportFails.engine().handle(incoming())
    expect(reportFails.sent.single().text == "固定兜底", "diagnostic failure never prevents single fixed fallback")
}

private fun failedSendAndParallelClose() {
    category = "single-attempt send and concurrent close"
    for (throwSend in listOf(false, true)) {
        val host = Host().also { it.accepted = false; if (throwSend) it.sendError = IOException("uncertain host send") }
        val engine = host.engine()
        engine.handle(incoming())
        host.clock += 10_000
        engine.handle(incoming())
        expect(host.sent.size == 1 && host.reservations.size == 1, "send ${if (throwSend) "exception" else "false"} retains source reservation and never retries")
    }
    val seenFails = Host().also { it.seenError = IOException("ledger read failed") }
    seenFails.engine().handle(incoming())
    expect(seenFails.sent.isEmpty() && seenFails.reservations.isEmpty(), "ledger read failure never sends")
    val reserveFails = Host().also { it.reserveError = IOException("ledger write failed") }
    reserveFails.engine().handle(incoming())
    expect(reserveFails.sent.isEmpty(), "ledger write failure never sends")
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val done = CountDownLatch(1)
    val errors = CopyOnWriteArrayList<Throwable>()
    val host = Host(MentionRetaliationConfig(enabled = true, aiEnabled = true))
    val engine = host.engine()
    host.duringGenerate = {
        entered.countDown()
        check(release.await(5, TimeUnit.SECONDS)) { "test release timeout" }
    }
    val thread = Thread({
        try { engine.handle(incoming()) } catch (error: Throwable) { errors += error } finally { done.countDown() }
    }, "mention-test-ai").also { it.isDaemon = true; it.start() }
    try {
        expect(entered.await(5, TimeUnit.SECONDS), "AI entered before concurrent close")
        engine.close()
    } finally { release.countDown() }
    expect(done.await(5, TimeUnit.SECONDS), "in-flight AI returns after concurrent close")
    thread.join(1_000)
    expect(errors.isEmpty() && host.sent.isEmpty() && host.reservations.isEmpty(), "volatile close prevents late asynchronous side effect")
}

fun main() {
    defaultsAndRouting()
    mentionSemantics()
    inboundIdentityAndExclusions()
    freshnessAndDedupe()
    aiAndInvalidation()
    failedSendAndParallelClose()
    println("PASS mention retaliation production Engine/Config/WeChatMessage: $assertions assertions")
    counts.forEach { (name, count) -> println("  $name: $count") }
    println("Boundary: real unmodified Kotlin production sources; injected clock/AI/ledger/sender only; no Gradle/Android/network/live sends")
}
