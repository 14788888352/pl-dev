// Host doubles surround complete extracted production functions; no dispatch
// or subscription algorithm is mirrored here. The Python runner replaces the
// four markers below and compiles that generated file in a temporary directory.
import bsh.Interpreter
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

class ControlledExecutor {
    private val tasks = ArrayDeque<Runnable>()
    var reject = false
    val size: Int get() = tasks.size
    fun execute(task: Runnable) {
        if (reject) throw RejectedExecutionException("fixture queue is full")
        tasks.addLast(task)
    }
    fun runNext() { tasks.removeFirst().run() }
    fun drain() { while (tasks.isNotEmpty()) runNext() }
    fun clear() { tasks.clear(); reject = false }
}

class CallbackProbe {
    val paths = mutableListOf<String>()
    val arguments = mutableListOf<List<Any?>>()
    var throwAfterAccept = false
    var duringAccept: (() -> Unit)? = null
    fun accept(message: Any?, path: String, talker: String, sender: String) {
        check(File(path).isFile) { "callback received missing media file" }
        paths += path
        arguments += listOf(message, talker, sender)
        duringAccept?.invoke()
        if (throwAfterAccept) error("fixture callback failure after accepting path")
    }
    // Reading later models a script's independent asynchronous consumer.
    fun consumeLater(): List<String> = paths.map { File(it).readText() }
}

class ScriptMessageBean(val id: Long = 101L, val kind: String = "image") {
    var throwImage = false
    var throwTalker = false
    fun isImage() = kind == "image"
    fun isVideo() = kind == "video"
    fun isAppMsg() = kind == "finder"
    fun isVideoNumberVideo() = kind == "finder"
    fun getImageMsg(): Any { if (throwImage) error("bad image payload"); return this }
    fun getTalker(): String { if (throwTalker) error("talker lookup failed"); return "room@chatroom" }
    fun getSendTalker() = "sender/wxid"
    fun getSender() = "fallback-wxid"
    fun getMsgId() = id
    fun getMsgSvrId() = 0L
    fun getCreateTime() = 123456L
    fun getContent() = "fixture-media"
}

class ScriptPluginBridge(val scriptDir: File) {
    val hostContext = Any()
    val downloads = mutableListOf<File>()
    var downloadMode = "ok"
    var duringDownload: (() -> Unit)? = null
    val logs = mutableListOf<String>()
    fun download(path: String) {
        val file = File(path)
        downloads += file
        when (downloadMode) {
            "empty" -> file.writeBytes(byteArrayOf())
            "missing" -> Unit
            else -> file.writeText("shared-media-${downloads.size}")
        }
        duringDownload?.invoke()
        if (downloadMode == "throw") error("download failed after partial write")
    }
    fun log(name: String, directory: File, message: String) { logs += "$name:$message" }
}

class ScriptWaBridge(private val bridge: ScriptPluginBridge) {
    fun downloadImg(image: Any, path: String) { bridge.download(path) }
    fun downloadVideoForListener(message: ScriptMessageBean, path: String): File? {
        bridge.download(path)
        return File(path).takeIf { it.isFile && it.length() > 0 }
    }
}

object FinderMediaDownloadSupport {
    const val MEDIA_TYPE_IMAGE = 1
    const val MEDIA_TYPE_VIDEO = 2
    data class FinderMedia(val type: Int = MEDIA_TYPE_IMAGE, val items: List<Int> = listOf(1, 2))
    fun extractMedia(content: String): FinderMedia? = FinderMedia()
    fun extractMedia(message: ScriptMessageBean): FinderMedia? = FinderMedia()
    fun downloadItem(context: Any, media: FinderMedia, index: Int, path: String): File? {
        ScriptPluginRuntime.currentBridge().download(path)
        return File(path).takeIf { it.isFile && it.length() > 0 }
    }
}

object HLog {
    val errors = mutableListOf<String>()
    fun e(message: String, error: Throwable? = null) { errors += message }
}

object ScriptPluginRuntime {
    private const val TAG = "fixture"
    private val SCRIPT_FUNCTION_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    data class ScriptPlugin(val id: String, val name: String, val dir: File)
    private val loadedPlugins = ConcurrentHashMap<String, LoadedPlugin>()
    private var bridge: ScriptPluginBridge? = null
    private var runtimeGeneration = 1L
    private val lifecycleClosed = AtomicBoolean(false)
    private val imageDownloadTasks = ConcurrentHashMap<String, Long>()
    private val videoDownloadTasks = ConcurrentHashMap<String, Long>()
    private val finderMediaDownloadTasks = ConcurrentHashMap<String, Long>()
    val imageDownloadCallbackExecutor = ControlledExecutor()
    val videoDownloadCallbackExecutor = ControlledExecutor()
    val finderMediaDownloadCallbackExecutor = ControlledExecutor()
    private var beforeLock: (() -> Unit)? = null
    var drops = 0
    private var scenario = 0
    private lateinit var root: File
    private val locks = java.util.IdentityHashMap<Interpreter, Any>()
    fun initialize(root: File) { this.root = root; root.mkdirs() }
    fun currentBridge() = requireNotNull(bridge)
    fun reset() {
        MessageHookFixture.reset()
        loadedPlugins.clear()
        imageDownloadTasks.clear(); videoDownloadTasks.clear(); finderMediaDownloadTasks.clear()
        imageDownloadCallbackExecutor.clear(); videoDownloadCallbackExecutor.clear(); finderMediaDownloadCallbackExecutor.clear()
        runtimeGeneration++
        lifecycleClosed.set(false)
        beforeLock = null; drops = 0; HLog.errors.clear()
        val directory = File(root, "scenario-${++scenario}/Script").apply { mkdirs() }
        bridge = ScriptPluginBridge(directory)
    }
    fun nextGeneration() {
        runtimeGeneration++
        loadedPlugins.clear()
        imageDownloadTasks.clear(); videoDownloadTasks.clear(); finderMediaDownloadTasks.clear()
    }
    fun close() { lifecycleClosed.set(true) }
    private fun <T> withInterpreterLock(interpreter: Interpreter, block: () -> T): T {
        val hook = beforeLock
        beforeLock = null
        hook?.invoke()
        return synchronized(locks.getOrPut(interpreter) { Any() }, block)
    }
    fun onNextLock(block: () -> Unit) { beforeLock = block }
    private fun updateProtobufPacketListener() = Unit
    private fun logDroppedImageDownload() { drops++ }
    private fun logDroppedVideoDownload() { drops++ }
    private fun logDroppedFinderMediaDownload() { drops++ }

    /* PRODUCTION_MEMBERS */

    // Evaluate with the production alias API and initial flags expression.
    // Registration remains separate from refresh so source-only false positives
    // are visible even when production's final load-time refresh corrects them.
    fun load(id: String, scriptText: String, probe: CallbackProbe = CallbackProbe(), refresh: Boolean = true): Interpreter {
        val interpreter = Interpreter()
        interpreter.set("__hchat_runtime", this)
        interpreter.set("__hchat_interpreter", interpreter)
        interpreter.set("pluginId", id)
        interpreter.set("probe", probe)
        interpreter.eval("""
            /* PRODUCTION_ALIASES */
        """.trimIndent())
        interpreter.eval(scriptText)
        if (interpreter.nameSpace.methods.any { it.name == "onLoad" }) interpreter.eval("onLoad();")
        val interpreterFlags = detectCallbacks(interpreter)
        val sourceFlags = detectCallbacks(scriptText)
        /* PRODUCTION_LOAD_FLAGS */
        val plugin = ScriptPlugin(id, id, currentBridge().scriptDir)
        loadedPlugins[id] = LoadedPlugin(plugin, interpreter, ScriptWaBridge(currentBridge()),
            callbackFlags.hasSendButton, callbackFlags.hasLongSendButton, callbackFlags.hasHandleMsg,
            callbackFlags.hasOpenSettings, callbackFlags.hasMemberChange, callbackFlags.hasNewFriend,
            callbackFlags.hasProtobufPacket, callbackFlags.hasImageDownload, callbackFlags.hasVideoDownload,
            callbackFlags.hasFinderMediaDownload)
        if (refresh) refreshCallbacks(id, interpreter)
        return interpreter
    }
    fun mediaFlags(id: String): List<Boolean> = loadedPlugins.getValue(id).let {
        listOf(it.hasImageDownloadCallback, it.hasVideoDownloadCallback, it.hasFinderMediaDownloadCallback)
    }
    fun flags(id: String) = loadedPlugins.getValue(id).let {
        listOf(it.hasSendButtonCallback, it.hasLongSendButtonCallback, it.hasHandleMsgCallback,
            it.hasOpenSettingsCallback, it.hasMemberChangeCallback, it.hasNewFriendCallback,
            it.hasProtobufPacketCallback) + mediaFlags(id)
    }
    fun setMediaHints(id: String) { loadedPlugins.getValue(id).let {
        it.hasImageDownloadCallback = true; it.hasVideoDownloadCallback = true; it.hasFinderMediaDownloadCallback = true
    } }
    fun unload(id: String) { loadedPlugins.remove(id) }
    fun imageState(message: ScriptMessageBean) = imageDownloadTasks[imageDownloadTaskKey(message)]
    fun setImageState(message: ScriptMessageBean, timestamp: Long) { imageDownloadTasks[imageDownloadTaskKey(message)] = timestamp }
    fun drain() { imageDownloadCallbackExecutor.drain(); videoDownloadCallbackExecutor.drain(); finderMediaDownloadCallbackExecutor.drain() }
    fun noMedia() = !hasImageDownloadCallback() && !hasVideoDownloadCallback() && !hasFinderMediaDownloadCallback()
}

// The actual production dispatchMedia method is compiled here without edits.
// Only the host database lookup is controlled to make queue timing deterministic.
object MessageHookFixture {
    val mediaDispatchExecutor = ControlledExecutor()
    var duringResolve: (() -> Unit)? = null
    fun reset() { mediaDispatchExecutor.clear(); duringResolve = null }
    private fun resolveStableMediaMessage(message: ScriptMessageBean, finder: Boolean): ScriptMessageBean {
        duringResolve?.invoke()
        return message
    }
    /* PRODUCTION_HOOK_DISPATCH */
    fun dispatch(message: ScriptMessageBean = ScriptMessageBean(), image: Boolean = true,
                 video: Boolean = false, finder: Boolean = false) { dispatchMedia(message, image, video, finder) }
    fun drain() { mediaDispatchExecutor.drain() }
}

private val rt = ScriptPluginRuntime
private var passed = 0
private val failures = mutableListOf<String>()
private fun case(name: String, body: () -> Unit) {
    rt.reset()
    try { body(); passed++; println("PASS $name") }
    catch (error: Throwable) {
        failures += name
        System.err.println("FAIL $name: ${error.message}")
        error.printStackTrace(System.err)
    }
}
private fun expect(value: Boolean, message: String) { check(value) { message } }
private fun imageDeclaration(name: String = "onImageDownload") =
    "void $name(Object msg, String path, String talker, String sender) { probe.accept(msg, path, talker, sender); }"
private fun mediaDeclarations() = listOf("onImageDownload", "onVideoDownload", "onFinderMediaDownload")
    .joinToString("\n") { imageDeclaration(it) }
private fun noDownload(message: ScriptMessageBean = ScriptMessageBean()) {
    rt.dispatchOnImageDownload(message); rt.drain()
    expect(rt.currentBridge().downloads.isEmpty(), "unexpected image download")
}
private fun cacheFiles() = File(rt.currentBridge().scriptDir.parentFile, "Cache").listFiles()?.toList().orEmpty()
private fun keepUnrelated(): File = File(rt.currentBridge().scriptDir.parentFile, "Cache/user-owned.jpg").apply {
    parentFile.mkdirs(); writeText("keep-me")
}

fun main(args: Array<String>) {
    rt.initialize(File(args.single()))
    case("initial merge: comment-only media declarations never subscribe") {
        rt.load("p", "/*\n${mediaDeclarations()}\n*/", refresh = false)
        expect(rt.noMedia(), "source comments subscribed media in initial merge")
        noDownload()
    }
    case("initial merge: quoted callback and alias examples never subscribe") {
        val script = "String docs = \"onImageDownload(msg); useOnVideoDownload(\\\"save\\\"); " +
            "useCallback(\\\"onFinderMediaDownload\\\", \\\"save\\\");\";"
        rt.load("p", script, refresh = false)
        expect(rt.noMedia(), "source string subscribed media in initial merge")
        noDownload()
    }
    case("initial merge: nonexecuted aliases never subscribe") {
        rt.load("p", imageDeclaration("save") + "\nvoid later() { useOnImageDownload(\"save\"); " +
            "useOnVideoDownload(\"save\"); useOnFinderMediaDownload(\"save\"); }", refresh = false)
        expect(rt.noMedia(), "nonexecuted alias subscribed media")
        noDownload()
    }
    case("normal load: comment, string and dead alias remain unsubscribed") {
        rt.load("p", "// onImageDownload(msg)\nString docs = \"useOnVideoDownload(x)\";\n" +
            "void later() { useOnFinderMediaDownload(\"save\"); }")
        expect(rt.noMedia(), "false media subscription survived load refresh")
        noDownload()
    }
    case("real typed and untyped declarations subscribe all media") {
        rt.load("p", mediaDeclarations(), refresh = false)
        expect(rt.mediaFlags("p").all { it }, "typed declaration was missed")
        rt.load("q", "onImageDownload(msg, path, talker, sender) { probe.accept(msg,path,talker,sender); }", refresh = false)
        expect(rt.mediaFlags("q")[0], "untyped BeanShell declaration was missed")
    }
    case("production executed aliases and generic useCallback subscribe") {
        rt.load("p", imageDeclaration("save") + "\nuseOnImageDownload(\"save\"); " +
            "useCallback(\"onVideoDownload\", \"save\"); useOnFinderMediaDownload(\"save\");", refresh = false)
        expect(rt.mediaFlags("p").all { it }, "executed wrapper alias was missed")
    }
    case("onLoad alias is included in initial subscription") {
        val probe = CallbackProbe()
        rt.load("p", imageDeclaration("save") + "\nvoid onLoad() { useOnImageDownload(\"save\"); }", probe)
        rt.dispatchOnImageDownload(ScriptMessageBean()); rt.drain()
        expect(probe.paths.size == 1, "onLoad-installed callback did not run")
    }
    case("nonmedia source flags preserve their existing merge behavior") {
        rt.load("p", "// onClickSendBtn(x) onLongClickSendBtn(x) onHandleMsg(x) openSettings() " +
            "onMemberChange(x) onNewFriend(x) onProtobufPacket(x)", refresh = false)
        expect(rt.flags("p").take(7).all { it }, "unrelated callback flags changed")
        expect(rt.mediaFlags("p").none { it }, "unrelated flags enabled media")
    }
    case("refresh replaces all media hints and preserves real methods") {
        val interpreter = rt.load("p", "")
        rt.setMediaHints("p"); rt.refreshCallbacks("p", interpreter)
        expect(rt.noMedia(), "refresh retained stale OR-ed media hints")
        interpreter.eval(mediaDeclarations()); rt.refreshCallbacks("p", interpreter)
        expect(rt.mediaFlags("p").all { it }, "external methods did not refresh")
        interpreter.nameSpace.clear(); rt.refreshCallbacks("p", interpreter)
        expect(rt.noMedia(), "removed methods retained subscriptions")
    }
    case("external evalCode refreshes real declarations and aliases") {
        val interpreter = rt.load("p", "")
        rt.evalCode("p", interpreter, imageDeclaration("save") + "\nuseOnImageDownload(\"save\");")
        expect(rt.mediaFlags("p")[0], "external eval alias did not refresh")
        rt.dispatchOnImageDownload(ScriptMessageBean()); rt.drain()
        expect(rt.currentBridge().downloads.size == 1, "external callback did not download")
    }
    case("external loadJava refreshes all media methods") {
        val interpreter = rt.load("p", "")
        val library = File(rt.currentBridge().scriptDir, "callbacks.java").apply { writeText(mediaDeclarations()) }
        rt.loadJava("p", library.parentFile, interpreter, library.name)
        expect(rt.mediaFlags("p").all { it }, "external library did not refresh media methods")
    }
    case("old interpreter refresh cannot mutate replacement instance") {
        val old = rt.load("p", mediaDeclarations())
        rt.load("p", "")
        rt.refreshCallbacks("p", old)
        expect(rt.noMedia(), "old interpreter changed new instance subscriptions")
    }
    case("auto cache disabled: valid script downloads once and retains shared file") {
        val first = CallbackProbe(); val second = CallbackProbe(); val message = ScriptMessageBean()
        rt.load("a", imageDeclaration(), first); rt.load("b", imageDeclaration(), second)
        val unrelated = keepUnrelated()
        rt.dispatchOnImageDownload(message); rt.dispatchOnImageDownload(message)
        expect(rt.imageDownloadCallbackExecutor.size == 1, "duplicate running task entered queue")
        rt.drain(); rt.dispatchOnImageDownload(message); rt.drain()
        expect(rt.currentBridge().downloads.size == 1, "shared media downloaded more than once")
        expect(first.paths.size == 1 && second.paths == first.paths, "consumers did not share one image")
        expect(first.consumeLater().single().startsWith("shared-media"), "script asynchronous consumption lost its file")
        expect(first.arguments.single() == listOf(message, "room@chatroom", "sender/wxid"), "callback arguments changed")
        expect(rt.imageState(message) != null && rt.imageState(message)!! > 0L, "successful dedup timestamp missing")
        expect(unrelated.readText() == "keep-me", "unrelated cache file changed")
    }
    case("queued image task unloaded before worker performs zero downloads") {
        val message = ScriptMessageBean(); rt.load("p", imageDeclaration())
        rt.dispatchOnImageDownload(message); rt.unload("p"); rt.drain()
        expect(rt.currentBridge().downloads.isEmpty(), "unloaded queued image still downloaded")
        expect(rt.imageState(message) == null, "unloaded task left running dedup marker")
        val probe = CallbackProbe(); rt.load("p", imageDeclaration(), probe)
        rt.dispatchOnImageDownload(message); rt.drain()
        expect(probe.paths.size == 1, "cancelled task blocked later valid retry")
    }
    case("queued image reload never downloads for or invokes replacement") {
        val old = CallbackProbe(); val replacement = CallbackProbe()
        rt.load("p", imageDeclaration(), old); rt.dispatchOnImageDownload(ScriptMessageBean())
        rt.load("p", imageDeclaration(), replacement); rt.drain()
        expect(rt.currentBridge().downloads.isEmpty(), "stale queue task downloaded after reload")
        expect(old.paths.isEmpty() && replacement.paths.isEmpty(), "old task reached a plugin instance")
    }
    case("queued callback removal before worker prevents image download") {
        val interpreter = rt.load("p", imageDeclaration()); val message = ScriptMessageBean()
        rt.dispatchOnImageDownload(message)
        interpreter.nameSpace.clear(); rt.refreshCallbacks("p", interpreter); rt.drain()
        expect(rt.currentBridge().downloads.isEmpty(), "removed callback still downloaded")
        expect(rt.imageState(message) == null, "removed callback left running marker")
    }
    case("captured database-stability task survives unload/re-enable without new delivery") {
        val old = CallbackProbe(); val replacement = CallbackProbe()
        rt.load("p", imageDeclaration(), old)
        MessageHookFixture.dispatch()
        rt.unload("p"); rt.load("p", imageDeclaration(), replacement)
        MessageHookFixture.drain(); rt.drain()
        expect(rt.currentBridge().downloads.isEmpty(), "deferred DB task subscribed replacement")
        expect(old.paths.isEmpty() && replacement.paths.isEmpty(), "deferred task reached replacement")
    }
    case("captured database-stability task rejects a later generation") {
        rt.load("p", imageDeclaration()); MessageHookFixture.dispatch()
        rt.nextGeneration(); val probe = CallbackProbe(); rt.load("p", imageDeclaration(), probe)
        MessageHookFixture.drain(); rt.drain()
        expect(rt.currentBridge().downloads.isEmpty() && probe.paths.isEmpty(), "old DB capture reached new generation")
    }
    case("captured empty and closed runtime do not subscribe") {
        MessageHookFixture.dispatch()
        expect(MessageHookFixture.mediaDispatchExecutor.size == 0, "empty runtime queued database lookup")
        rt.load("p", imageDeclaration()); rt.close()
        MessageHookFixture.dispatch()
        expect(MessageHookFixture.mediaDispatchExecutor.size == 0, "closed runtime queued database lookup")
        noDownload()
    }
    case("download unload removes only this task orphan and allows retry") {
        val probe = CallbackProbe(); val message = ScriptMessageBean(); rt.load("p", imageDeclaration(), probe)
        val unrelated = keepUnrelated()
        rt.currentBridge().duringDownload = { rt.unload("p") }
        rt.dispatchOnImageDownload(message); rt.drain()
        expect(probe.paths.isEmpty(), "unloaded consumer received downloaded path")
        expect(rt.currentBridge().downloads.single().exists().not(), "unconsumed downloaded image leaked")
        expect(cacheFiles() == listOf(unrelated), "orphan cleanup touched other files")
        expect(rt.imageState(message) == null, "orphan image retained dedup marker")
        rt.currentBridge().duringDownload = null; rt.load("p", imageDeclaration(), probe)
        rt.dispatchOnImageDownload(message); rt.drain()
        expect(probe.paths.size == 1, "orphan image task blocked a valid retry")
    }
    case("download reload skips replacement and removes orphan") {
        val old = CallbackProbe(); val replacement = CallbackProbe(); rt.load("p", imageDeclaration(), old)
        rt.currentBridge().duringDownload = { rt.load("p", imageDeclaration(), replacement) }
        rt.dispatchOnImageDownload(ScriptMessageBean()); rt.drain()
        expect(old.paths.isEmpty() && replacement.paths.isEmpty(), "download crossed instance identity")
        expect(cacheFiles().isEmpty(), "reload orphan remained")
    }
    case("under-lock invalidation suppresses callback and cleans image") {
        val probe = CallbackProbe(); rt.load("p", imageDeclaration(), probe)
        rt.currentBridge().duringDownload = { rt.onNextLock { rt.unload("p") } }
        rt.dispatchOnImageDownload(ScriptMessageBean()); rt.drain()
        expect(probe.paths.isEmpty() && cacheFiles().isEmpty(), "under-lock invalidation delivered or leaked image")
    }
    case("one surviving subscriber still receives shared image") {
        val old = CallbackProbe(); val survivor = CallbackProbe()
        rt.load("a", imageDeclaration(), old); rt.load("b", imageDeclaration(), survivor)
        rt.dispatchOnImageDownload(ScriptMessageBean()); rt.unload("a"); rt.drain()
        expect(rt.currentBridge().downloads.size == 1, "survivor download missing")
        expect(old.paths.isEmpty() && survivor.paths.size == 1, "survivor dispatch incorrect")
        expect(survivor.consumeLater().size == 1, "survivor image removed")
    }
    case("newly enabled plugin cannot join an already queued image") {
        val original = CallbackProbe(); val late = CallbackProbe()
        rt.load("a", imageDeclaration(), original); rt.dispatchOnImageDownload(ScriptMessageBean())
        rt.load("b", imageDeclaration(), late); rt.drain()
        expect(original.paths.size == 1 && late.paths.isEmpty(), "late subscriber received historical queued image")
    }
    case("callback failure preserves handed-off file and continues other plugins") {
        val broken = CallbackProbe().apply { throwAfterAccept = true }; val healthy = CallbackProbe()
        rt.load("a", imageDeclaration(), broken); rt.load("b", imageDeclaration(), healthy)
        rt.dispatchOnImageDownload(ScriptMessageBean()); rt.drain()
        expect(broken.paths.size == 1 && healthy.paths == broken.paths, "callback failure blocked next consumer")
        expect(broken.consumeLater().size == 1 && HLog.errors.isNotEmpty(), "callback failure file or log contract changed")
    }
    case("consumer unloading itself retains asynchronous image path") {
        val probe = CallbackProbe().apply { duringAccept = { rt.unload("p") } }
        rt.load("p", imageDeclaration(), probe); rt.dispatchOnImageDownload(ScriptMessageBean()); rt.drain()
        expect(probe.consumeLater().size == 1, "consumer-owned async image removed on unload")
    }
    for (mode in listOf("throw", "empty", "missing")) case("download $mode cleans fragment and running dedup then retries") {
        val message = ScriptMessageBean(); val probe = CallbackProbe(); rt.load("p", imageDeclaration(), probe)
        val unrelated = keepUnrelated(); rt.currentBridge().downloadMode = mode
        rt.dispatchOnImageDownload(message); rt.drain()
        expect(probe.paths.isEmpty(), "failed download invoked script")
        expect(cacheFiles() == listOf(unrelated), "failed download left fragment or removed unrelated file")
        expect(rt.imageState(message) == null, "failed download retained dedup marker")
        rt.currentBridge().downloadMode = "ok"; rt.dispatchOnImageDownload(message); rt.drain()
        expect(probe.paths.size == 1, "failed download blocked retry")
    }
    case("queue rejection releases running dedup marker and retries") {
        val probe = CallbackProbe(); val message = ScriptMessageBean(); rt.load("p", imageDeclaration(), probe)
        rt.imageDownloadCallbackExecutor.reject = true; rt.dispatchOnImageDownload(message)
        expect(rt.imageState(message) == null && rt.drops == 1, "queue rejection did not release marker/log drop")
        rt.imageDownloadCallbackExecutor.reject = false; rt.dispatchOnImageDownload(message); rt.drain()
        expect(probe.paths.size == 1, "queue rejection blocked retry")
    }
    case("old queued generation leaves the new running marker intact") {
        val message = ScriptMessageBean(); val old = CallbackProbe(); val next = CallbackProbe()
        rt.load("p", imageDeclaration(), old); rt.dispatchOnImageDownload(message)
        rt.nextGeneration(); rt.load("p", imageDeclaration(), next); rt.dispatchOnImageDownload(message)
        rt.imageDownloadCallbackExecutor.runNext()
        expect(rt.imageState(message) == Long.MIN_VALUE, "old finally removed new generation running marker")
        expect(rt.currentBridge().downloads.isEmpty(), "old queued generation downloaded")
        rt.drain(); expect(next.paths.size == 1 && old.paths.isEmpty(), "new generation did not receive its task")
    }
    case("generation switch during download cleans orphan without deleting next marker") {
        val message = ScriptMessageBean(); val old = CallbackProbe(); val next = CallbackProbe()
        rt.load("p", imageDeclaration(), old)
        rt.currentBridge().duringDownload = {
            rt.currentBridge().duringDownload = null
            rt.nextGeneration(); rt.load("p", imageDeclaration(), next); rt.dispatchOnImageDownload(message)
        }
        rt.dispatchOnImageDownload(message); rt.imageDownloadCallbackExecutor.runNext()
        expect(rt.currentBridge().downloads.first().exists().not(), "old generation orphan leaked")
        expect(rt.imageState(message) == Long.MIN_VALUE, "old generation cleared next task marker")
        expect(old.paths.isEmpty() && next.paths.isEmpty(), "old download crossed generation")
        rt.drain(); expect(next.consumeLater().size == 1, "new task failed after old generation cleanup")
    }
    case("generation switch after handoff preserves consumed async path") {
        val probe = CallbackProbe().apply { duringAccept = { rt.nextGeneration() } }
        rt.load("p", imageDeclaration(), probe); rt.dispatchOnImageDownload(ScriptMessageBean()); rt.drain()
        expect(probe.consumeLater().size == 1, "already handed-off image lost on generation switch")
    }
    case("expired successful dedup permits download and fresh running dedup suppresses") {
        val message = ScriptMessageBean(); val probe = CallbackProbe(); rt.load("p", imageDeclaration(), probe)
        rt.setImageState(message, System.currentTimeMillis() - 600001L)
        rt.dispatchOnImageDownload(message); rt.dispatchOnImageDownload(message); rt.drain()
        expect(rt.currentBridge().downloads.size == 1 && probe.paths.size == 1, "expired/running dedup behavior changed")
    }
    for (kind in listOf("video", "finder")) case("$kind capture rejects replacement; valid subscribers still share downloads") {
        val old = CallbackProbe(); val replacement = CallbackProbe()
        rt.load("p", mediaDeclarations(), old)
        MessageHookFixture.dispatch(ScriptMessageBean(kind = kind), image = false, video = kind == "video", finder = kind == "finder")
        rt.load("p", mediaDeclarations(), replacement); MessageHookFixture.drain(); rt.drain()
        expect(rt.currentBridge().downloads.isEmpty() && replacement.paths.isEmpty(), "$kind capture crossed replacement")
        val other = CallbackProbe(); rt.load("q", mediaDeclarations(), other)
        val message = ScriptMessageBean(id = 202L, kind = kind)
        if (kind == "video") rt.dispatchOnVideoDownload(message) else rt.dispatchOnFinderMediaDownload(message)
        rt.drain()
        val count = if (kind == "finder") 2 else 1
        expect(replacement.paths.size == count && other.paths == replacement.paths, "$kind valid sharing changed")
        expect(rt.currentBridge().downloads.size == count && cacheFiles().isEmpty(), "$kind lifecycle changed")
    }
    for (kind in listOf("video", "finder")) case("$kind callback removed before worker prevents download") {
        val interpreter = rt.load("p", mediaDeclarations())
        val message = ScriptMessageBean(kind = kind)
        if (kind == "video") rt.dispatchOnVideoDownload(message) else rt.dispatchOnFinderMediaDownload(message)
        interpreter.nameSpace.clear(); rt.refreshCallbacks("p", interpreter); rt.drain()
        expect(rt.currentBridge().downloads.isEmpty(), "$kind removed callback still downloaded")
    }
    for (kind in listOf("video", "finder")) case("$kind generation switch after download deletes temporary files") {
        val probe = CallbackProbe(); rt.load("p", mediaDeclarations(), probe)
        val unrelated = keepUnrelated()
        rt.currentBridge().duringDownload = { rt.nextGeneration() }
        val message = ScriptMessageBean(kind = kind)
        if (kind == "video") rt.dispatchOnVideoDownload(message) else rt.dispatchOnFinderMediaDownload(message)
        rt.drain()
        expect(probe.paths.isEmpty(), "$kind delivered old-generation result")
        expect(rt.currentBridge().downloads.all { !it.exists() }, "$kind leaked old-generation temporary media")
        expect(cacheFiles() == listOf(unrelated), "$kind cleanup altered unrelated file")
    }
    println("Media subscription regression: $passed passed, ${failures.size} failed")
    check(failures.isEmpty()) { "Failed: ${failures.joinToString()}" }
}
