package t.mma.hooks.items.globalbackground

import android.app.Activity
import android.app.Application
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.widget.ImageView
import java.io.File
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.core.Queue
import t.mma.preferences.HchatStorage

private val settings = GlobalBackgroundSettings
private fun assertThat(value: Boolean, message: String) { check(value) { message } }
private fun delayed() {
    val tasks = Queue.delayed.toList(); Queue.delayed.clear()
    tasks.forEach { it.run() }; Queue.drain()
}
private fun Activity.layers() = window.decorView.children.filterIsInstance<ImageView>()
private fun Activity.image() = (layers().single().drawable as BitmapDrawable).bitmap

private class Scene(val attached: Boolean = true) {
    val app = Application()
    val prefs = settings.preferences(app)
    val context = FeatureContext(app)
    val activity = Activity().apply { window.decorView.isAttachedToWindow = attached }
    val runtime = GlobalBackgroundRuntime(context)
    init {
        prefs.edit().putBoolean(settings.KEY_ENABLE, true).putString(settings.KEY_IMAGE, settings.FILE_NAME)
            .putInt(settings.KEY_REVISION, 1).apply()
        File(settings.DIRECTORY).mkdirs()
        File(settings.DIRECTORY, settings.FILE_NAME).writeBytes(byteArrayOf(1, 2, 3))
        runtime.start()
        runtime.onActivityCreated(activity, null)
        runtime.onActivityStarted(activity)
        assertThat(Queue.workers.isEmpty(), "created/started must not decode an unresumed image")
        runtime.onActivityResumed(activity)
    }
    fun close() {
        runtime.close(); runtime.close()
        assertThat(activity.layers().isEmpty(), "close removes owned overlay")
        assertThat(app.callbacks.isEmpty() && app.components.isEmpty(), "close releases lifecycle owners")
        assertThat(prefs.listeners.isEmpty(), "close releases preference owner")
        assertThat(activity.window.decorView.viewTreeObserver.callbacks.isEmpty(), "close releases window owner")
        // Complete worker jobs left behind by executor shutdown; callbacks must be harmless.
        while (Queue.workers.isNotEmpty()) Queue.decode()
        delayed()
        assertThat(activity.layers().isEmpty(), "late owner callbacks must not resurrect overlay")
    }
}

private fun reset(name: String = "8.0.80", code: Long = 3220L) {
    Queue.workers.clear(); Queue.ui.clear(); Queue.delayed.clear()
    Queue.rejectSubmits = 0
    HchatStorage.stores.clear(); BackgroundEntry.active.clear()
    BitmapFactory.invalid = false; BitmapFactory.throwDecode = false
    BitmapFactory.afterPixel = null; BitmapFactory.results.clear(); BitmapFactory.pixels = 0
    WeChatApis.name = name; WeChatApis.code = code
}

private fun recovery() {
    reset()
    val s = Scene()
    val second = Activity().apply { window.decorView.isAttachedToWindow = true }
    s.runtime.onActivityResumed(second)
    assertThat(Queue.workers.size == 1, "shared cold singleflight")
    BitmapFactory.invalid = true; Queue.decode()
    assertThat(s.activity.layers().isEmpty() && Queue.delayed.size == 1, "first null schedules one 80ms retry")
    repeat(20) { s.runtime.onConfigurationChanged(android.content.res.Configuration()) }
    assertThat(Queue.workers.isEmpty() && Queue.delayed.size == 1, "refresh cannot race retry")
    BitmapFactory.invalid = false; delayed()
    assertThat(Queue.workers.size == 1, "retry works without another resume")
    Queue.decode()
    val image = s.activity.image()
    assertThat(second.image() === image && !image.recycled, "same live image shared across Activities")
    assertThat(Queue.workers.isEmpty() && Queue.delayed.isEmpty(), "success stops retry")
    s.runtime.onActivityStopped(second); s.runtime.onActivityDestroyed(second)
    assertThat(!image.recycled && s.activity.image() === image, "stopping one owner preserves shared bitmap")
    s.close()
    assertThat(!image.recycled, "published bitmap is never explicitly recycled")
    println("PASS cold runtime: first null -> same-Activity 80ms recovery, singleflight and shared resource ownership")
}

private fun budget() {
    reset()
    val s = Scene()
    BitmapFactory.invalid = true; Queue.decode(); delayed(); Queue.decode()
    repeat(30) {
        s.runtime.onConfigurationChanged(android.content.res.Configuration())
        s.activity.window.decorView.viewTreeObserver.callbacks.toList().forEach { it.onWindowFocusChanged(true) }
        delayed()
    }
    assertThat(BitmapFactory.pixels == 2 && Queue.workers.isEmpty() && Queue.delayed.isEmpty(),
        "two nulls must not retry every frame/configuration/focus")
    s.runtime.onActivityResumed(s.activity)
    assertThat(Queue.workers.size == 1, "new real resume reopens a finite retry budget")
    Queue.decode(); delayed()
    assertThat(Queue.workers.size <= 1, "resume retry remains singleflight")
    if (Queue.workers.isNotEmpty()) Queue.decode()
    delayed()
    assertThat(Queue.workers.isEmpty() && Queue.delayed.isEmpty(), "new resume budget terminates")
    repeat(50) {
        s.runtime.onActivityResumed(s.activity); Queue.drain()
        if (Queue.workers.isNotEmpty()) Queue.decode()
        delayed()
        if (Queue.workers.isNotEmpty()) Queue.decode()
        delayed()
    }
    assertThat(BitmapFactory.pixels <= 6 && Queue.workers.isEmpty() && Queue.delayed.isEmpty(),
        "repeated resumes must exhaust the per-revision retry budget")
    s.close()
    println("PASS cold runtime: two-null bound, no frame loop, fresh resume budget")
}

private fun revisionsAndLateResults() {
    reset()
    val s = Scene()
    BitmapFactory.invalid = true; Queue.decode()
    val oldRetry = Queue.delayed.single()
    s.prefs.edit().putInt(settings.KEY_REVISION, 2).apply(); Queue.drain()
    assertThat(Queue.workers.size == 1, "revision change requests a fresh image")
    BitmapFactory.invalid = false; Queue.decode()
    val newest = s.activity.image()
    oldRetry.run(); Queue.drain()
    assertThat(Queue.workers.isEmpty() && s.activity.image() === newest, "stale retry generation is inert")
    s.prefs.edit().putInt(settings.KEY_REVISION, 3).apply(); Queue.drain()
    // Change preferences during decoder return, before its main-thread receipt.
    BitmapFactory.afterPixel = {
        BitmapFactory.afterPixel = null
        s.prefs.edit().putInt(settings.KEY_REVISION, 4).apply()
    }
    Queue.decode()
    val stale = BitmapFactory.results.last()
    assertThat(s.activity.layers().none { (it.drawable as BitmapDrawable).bitmap === stale }, "old worker result never paints")
    assertThat(Queue.workers.size == 1, "new revision resumes after stale worker receipt")
    Queue.decode()
    assertThat(s.activity.image() !== stale && !stale.recycled, "newest revision owns its bitmap without recycling published resources")
    s.prefs.edit().remove(settings.KEY_IMAGE).putInt(settings.KEY_REVISION, 5).apply(); Queue.drain()
    oldRetry.run(); Queue.drain()
    assertThat(s.activity.layers().isEmpty() && Queue.workers.isEmpty(), "clear rejects stale retry and clears overlay")
    s.close()
    println("PASS cold runtime: revision reset, stale retry, old decode receipt and clear")
}

private fun generationAba() {
    reset()
    val s = Scene()
    BitmapFactory.invalid = true; Queue.decode()
    val firstGenerationRetry = Queue.delayed.single()
    // Restore/import may reuse a revision number. Numerical equality is weaker
    // than generation identity, so an old 1 -> 2 -> 1 retry must stay inert.
    s.prefs.edit().putInt(settings.KEY_REVISION, 2).apply(); Queue.drain(); Queue.decode()
    s.prefs.edit().putInt(settings.KEY_REVISION, 1).apply(); Queue.drain(); Queue.decode()
    assertThat(Queue.workers.isEmpty(), "ABA baseline remains failed awaiting current retry")
    firstGenerationRetry.run(); Queue.drain()
    assertThat(Queue.workers.isEmpty(), "old retry with same numeric revision must reject obsolete generation")
    s.close()
    println("PASS cold runtime: ABA revision reuse rejects an obsolete generation retry")
}

private fun GlobalBackgroundRuntime.state(name: String): Any? = javaClass.getDeclaredField(name).let {
    it.isAccessible = true; it.get(this)
}

private fun workerAbaAndReceiptOwnership() {
    reset()
    val s = Scene()
    val oldWorker = Queue.workers.removeAt(0)
    s.prefs.edit().putInt(settings.KEY_REVISION, 2).apply(); Queue.drain()
    s.prefs.edit().putInt(settings.KEY_REVISION, 1).apply(); Queue.drain()
    oldWorker.run()
    val oldReceipt = Queue.ui.removeAt(0)
    val oldImage = BitmapFactory.results.last()
    oldReceipt.run(); Queue.drain()
    assertThat(s.activity.layers().isEmpty(), "ABA worker image must not publish into a newer generation")
    assertThat(Queue.workers.size == 1 && s.runtime.state("loading") == true,
        "ABA stale receipt must dispatch exactly one current decode")
    oldReceipt.run(); Queue.drain()
    assertThat(Queue.workers.size == 1 && s.runtime.state("loading") == true,
        "duplicate old receipt must not clear the current loading token")
    Queue.decode()
    assertThat(s.activity.image() !== oldImage, "current generation paints its own worker image")
    s.close()
    println("PASS cold runtime: worker ABA image rejection and duplicate receipt loading ownership")
}

private fun staleRetryFlagOwnership() {
    reset()
    val s = Scene()
    BitmapFactory.invalid = true; Queue.decode()
    val old = Queue.delayed.single()
    s.prefs.edit().putInt(settings.KEY_REVISION, 2).apply(); Queue.drain(); Queue.decode()
    assertThat(s.runtime.state("retryScheduled") == true, "current generation retry is scheduled")
    old.run(); Queue.drain()
    assertThat(s.runtime.state("retryScheduled") == true && Queue.workers.isEmpty(),
        "old retry must not clear a new generation retry flag")
    s.close()
    println("PASS cold runtime: obsolete retry cannot clear current scheduled ownership")
}

private fun staleProbeGeneration() {
    reset()
    val s = Scene()
    BitmapFactory.invalid = true; Queue.decode(); delayed(); Queue.decode()
    Queue.rejectSubmits = 1; s.runtime.onActivityResumed(s.activity)
    val oldProbe = Queue.ui.removeAt(0)
    Queue.rejectSubmits = 1
    s.prefs.edit().putInt(settings.KEY_REVISION, 2).apply(); Queue.drain()
    assertThat(Queue.workers.isEmpty(), "new generation immediate submission rejected at boundary")
    // An old probe would otherwise consume a fresh-generation executor attempt.
    Queue.rejectSubmits = 1
    oldProbe.run(); Queue.drain()
    assertThat(Queue.rejectSubmits == 1 && Queue.workers.isEmpty(),
        "old window probe must remain inert across revision generation")
    s.close()
    println("PASS cold runtime: old window probe cannot affect a newer host generation")
}

private fun closeAndHostSafety() {
    reset()
    val s = Scene()
    // Decoder invokes close before posting its result: the actual runtime callback is late.
    BitmapFactory.afterPixel = { BitmapFactory.afterPixel = null; s.runtime.close() }
    Queue.decode()
    assertThat(s.activity.layers().isEmpty(), "close during decode rejects late image")
    assertThat(Queue.ui.isEmpty() && Queue.delayed.isEmpty(), "closed OwnedHandler rejects receipt")
    s.close()
    reset()
    val stopped = Scene()
    stopped.runtime.onActivityStopped(stopped.activity)
    Queue.decode()
    assertThat(stopped.activity.layers().isEmpty() && Queue.delayed.isEmpty(), "stopped host cannot paint or retry")
    stopped.close()
    reset()
    val destroyed = Scene()
    destroyed.activity.isDestroyed = true
    Queue.decode()
    assertThat(destroyed.activity.layers().isEmpty(), "destroyed Activity cannot receive image")
    destroyed.close()
    println("PASS cold runtime: close/late receipt, stopped host and destroyed Activity safety")
}

private fun failureAndDisable() {
    reset()
    val s = Scene()
    BitmapFactory.throwDecode = true
    Queue.decode()
    assertThat(t.mma.utils.HLog.errors.isNotEmpty() && Queue.delayed.size == 1,
        "real Store decoder exception must be reported and receive finite retry")
    val alreadyQueued = Queue.delayed.single()
    s.close()
    alreadyQueued.run(); Queue.drain()
    assertThat(Queue.workers.isEmpty() && s.activity.layers().isEmpty(), "saved retry after close must remain inert")

    reset()
    val app = Application()
    val prefs = settings.preferences(app)
    prefs.edit().putBoolean(settings.KEY_ENABLE, true).putString(settings.KEY_IMAGE, settings.FILE_NAME)
        .putInt(settings.KEY_REVISION, 1).apply()
    val feature = GlobalBackgroundFeature()
    feature.onFeatureInstall(FeatureContext(app))
    val lifecycle = app.callbacks.single()
    val activity = Activity()
    lifecycle.onActivityResumed(activity)
    BitmapFactory.invalid = true; Queue.decode()
    val staleRetry = Queue.delayed.single()
    prefs.edit().putBoolean(settings.KEY_ENABLE, false).apply(); Queue.drain()
    staleRetry.run(); lifecycle.onActivityResumed(activity); Queue.drain()
    assertThat(app.callbacks.isEmpty() && app.components.isEmpty() && Queue.workers.isEmpty() && activity.layers().isEmpty(),
        "real PreferenceRuntimeOwner disable must close runtime and reject saved callbacks")
    feature.close()
    assertThat(prefs.listeners.isEmpty(), "feature owner must release preference listener")
    println("PASS cold runtime: real Store failure reporting, close stale retry and real feature disable owner")
}

private fun windowProbe() {
    reset()
    val s = Scene()
    BitmapFactory.invalid = true; Queue.decode(); delayed(); Queue.decode()
    assertThat(Queue.workers.isEmpty(), "exhausted initial budget")
    // Model a transient bounded OwnedExecutor submission rejection. The attached
    // window compensation must perform a real second submission on main, once.
    Queue.rejectSubmits = 1
    s.runtime.onActivityResumed(s.activity)
    assertThat(Queue.workers.isEmpty() && Queue.ui.size == 1, "attached resume queues one main compensation")
    BitmapFactory.invalid = false; Queue.drain()
    assertThat(Queue.workers.size == 1, "window probe compensates rejected immediate submission")
    Queue.decode()
    assertThat(s.activity.layers().size == 1 && Queue.ui.isEmpty() && Queue.delayed.isEmpty(), "window probe restores overlay once")
    s.close()

    reset()
    val stopped = Scene()
    BitmapFactory.invalid = true; Queue.decode(); delayed(); Queue.decode()
    Queue.rejectSubmits = 1
    stopped.runtime.onActivityResumed(stopped.activity)
    val saved = Queue.ui.single()
    stopped.runtime.onActivityStopped(stopped.activity)
    saved.run(); Queue.drain()
    assertThat(Queue.workers.isEmpty(), "window probe rejects removed host owner")
    stopped.close()
    println("PASS cold runtime: attached-window main compensation, bounded submission recovery and removed-host rejection")
}

private fun negative() {
    for ((name, code) in listOf("8.0.78" to 3180L, "8.0.80" to 3180L)) {
        reset(name, code)
        val s = Scene()
        BitmapFactory.invalid = true; Queue.decode()
        assertThat(Queue.delayed.isEmpty(), "negative host $name/$code gained 3220 retry")
        repeat(5) { s.runtime.onConfigurationChanged(android.content.res.Configuration()); delayed() }
        assertThat(BitmapFactory.pixels == 1 && Queue.workers.isEmpty(), "negative host gained automatic decode")
        s.close()
    }
    println("PASS cold runtime: 8.0.78/3180 and wrong-code 8.0.80 retain no automatic retry")
}

fun main(args: Array<String>) {
    try {
        when (args.firstOrNull()) {
            "recovery" -> recovery()
            "negative" -> negative()
            "generation" -> generationAba()
            else -> { recovery(); budget(); revisionsAndLateResults(); generationAba(); workerAbaAndReceiptOwnership(); staleRetryFlagOwnership(); staleProbeGeneration(); closeAndHostSafety(); failureAndDisable(); windowProbe(); negative() }
        }
    } catch (assertion: IllegalStateException) {
        if (args.isEmpty()) throw assertion
        System.err.println("EXPECTED MUTANT ASSERTION: ${assertion.message}")
        kotlin.system.exitProcess(42)
    }
}
