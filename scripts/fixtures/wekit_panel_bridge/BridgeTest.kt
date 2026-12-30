@file:JvmName("WekitPanelBridgeTest")
package t.mma.hooks.items.homesidepanel.original

import android.app.Activity
import android.content.FixturePreferences
import android.content.Intent
import android.net.Uri
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.items.homesidepanel.panel.PanelCard
import t.mma.hooks.items.homesidepanel.panel.PanelCardType
import t.mma.hooks.items.homesidepanel.panel.PanelLayout
import t.mma.hooks.items.homesidepanel.panel.data.PanelWeatherCity
import t.mma.preferences.HchatStorage

private var passed = 0
private inline fun case(name: String, body: () -> Unit) {
    body()
    passed++
    println("PASS bridge $name")
}
private fun rejected(block: () -> Unit) = check(runCatching(block).isFailure)
private fun id() = UUID.randomUUID().toString()
private val layoutKey = HomeSidePanelPreferenceKeys.LAYOUT
private lateinit var base: Path
private fun setup(name: String): Pair<Activity, FixturePreferences> {
    val activity = Activity(base.resolve(name).toFile().apply { mkdirs() })
    val prefs = FixturePreferences()
    HchatStorage.fixturePreferences = prefs
    HomeSidePanelPreferences.install(activity)
    return activity to prefs
}
private fun weatherLegacy(name: String) = PanelLayout.encode(listOf(
    PanelCard(PanelCardType.WEATHER, city = PanelWeatherCity(name, 30.0, 110.0)),
))
private fun loadedCity(raw: String): WeatherCity =
    (HomeSidePanelLayoutStore.load(raw).layout.cards.single() as WeatherCardConfig).city
private fun png(): ByteArray = ByteArrayOutputStream().also {
    ImageIO.write(BufferedImage(16, 24, BufferedImage.TYPE_INT_RGB), "png", it)
}.toByteArray()

private class StateFixture(val activity: Activity, val assets: HomeSidePanelImageAssetStore, val ids: HomeSidePanelIdGenerator = UuidHomeSidePanelIdGenerator) {
    val requests = AtomicInteger()
    val client = OkHttpClient.Builder().dns(object : okhttp3.Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> = error("Bridge tests must never resolve DNS")
    })
        .addInterceptor { requests.incrementAndGet(); error("Inactive bridge must never request network") }.build()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val cityIndex = HomeSidePanelCityIndex()
    val weather = HomeSidePanelWeather(cityIndex, client)
    val hitokoto = HomeSidePanelHitokoto(client)
    val runtime = HomeSidePanelRuntimeStore(weather, hitokoto, HomeSidePanelWalletBalanceSource, scope).apply { setActive(false) }
    val state = HomeSidePanelState(activity, HomeSidePanelProfileLoader(cityIndex) { HomeSidePanelStatusUiState.NoStatus },
        weather, hitokoto, runtime, HomeSidePanelLocation(cityIndex), scope, {}, idGenerator = ids, imageAssets = assets)
        .apply { setActive(false); start() }
    fun close() { state.close(); client.dispatcher.cancelAll(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdownNow() }
    suspend fun awaitSave() {
        val field = HomeSidePanelState::class.java.getDeclaredField("savingJob").apply { isAccessible = true }
        val job = field.get(state) as Job?
        try {
            withTimeout(5_000) { job?.join() }
        } catch (failure: Throwable) {
            Thread.getAllStackTraces().forEach { (thread, stack) ->
                System.err.println("THREAD ${thread.name}: ${stack.joinToString("\n")}")
            }
            throw failure
        }
        check(field.get(state) == null)
        val session = HomeSidePanelState::class.java.getDeclaredField("savingSession").apply { isAccessible = true }
        check(session.get(state) == null)
    }
    fun importImage(cardId: String): String {
        state.setActive(true)
        state.selectImage(cardId)
        state.setActive(false)
        check(activity.fixtureRequestCode >= 0)
        check(state.onActivityResult(activity.fixtureRequestCode, Activity.RESULT_OK, Intent().apply { data = Uri(png()) }))
        runBlocking { withTimeout(5_000) { while (state.uiState.value.imageImportingCardIds.isNotEmpty()) delay(5) } }
        return checkNotNull((state.uiState.value.renderedLayout.cards.single { it.id == cardId } as ImageCardConfig).imageAssetId)
    }
}

private fun layouts() {
    case("load never writes; first run uses original defaults") {
        val (_, prefs) = setup("first")
        val first = HomeSidePanelLayoutStore.load().layout
        check(first.cards.map { it.type } == defaultHomeSidePanelLayout().cards.map { it.type })
        check(first.cards.map { it.id } != PanelLayout.defaults().map { it.id })
        check(prefs.writes == 0 && prefs.values.isEmpty())
        prefs.values.putAll(mapOf("weather_city" to "invalid", "weather_lat" to "NaN", "weather_lon" to "180"))
        check((HomeSidePanelLayoutStore.load().layout.cards.filterIsInstance<WeatherCardConfig>().single()).city == DEFAULT_WEATHER_CITY)
        check(prefs.writes == 0)
    }
    case("invalid and future raw retained byte-for-byte") {
        val (_, prefs) = setup("invalid")
        for (raw in listOf("{", "", "{}", "{\"version\":2,\"cards\":[]}",
                "{\"version\":\"1\",\"cards\":[]}", "{\"version\":1.0,\"cards\":[]}",
                "{\"cards\":[]} trailing", "{\"cards\":[{\"id\":\"x\",\"cardType\":\"unknown\"}]}")) {
            prefs.values[layoutKey] = raw
            val loaded = HomeSidePanelLayoutStore.load()
            check(loaded is HomeSidePanelLayoutLoad.Fallback && loaded.invalidRaw == raw)
            check(prefs.values[layoutKey] == raw && prefs.writes == 0)
        }
        val badImage = "{\"cards\":[{\"id\":\"x\",\"cardType\":\"image\",\"imageAssetId\":\"../x\",\"heightDp\":801}]}"
        prefs.values[layoutKey] = badImage
        check(HomeSidePanelLayoutStore.load() is HomeSidePanelLayoutLoad.Fallback && prefs.values[layoutKey] == badImage && prefs.writes == 0)
    }
    case("legacy county unique migration; ambiguous name and wrong province stay unmatched") {
        setup("legacy")
        val counties = WEATHER_CITIES.filter { it.district != null }.groupBy { it.district!! }
        val unique = counties.values.first { it.map(WeatherCity::cityNum).distinct().size == 1 }.first()
        val migrated = loadedCity(weatherLegacy(unique.district!!))
        check(migrated.cityNum == unique.cityNum && migrated.displayName == unique.district)
        val ambiguous = counties.values.first { it.map(WeatherCity::cityNum).distinct().size > 1 }
        check(loadedCity(weatherLegacy(ambiguous.first().district!!)).cityNum.isBlank())
        val scoped = loadedCity(weatherLegacy(unique.district + "·" + unique.province))
        check(scoped.cityNum == unique.cityNum)
        check(loadedCity(weatherLegacy(unique.district + "·不存在的省份")).cityNum.isBlank())
    }
    case("stale baseline save rejected across owners; failed commit rolls raw back") {
        val (_, prefs) = setup("stale")
        val first = HomeSidePanelLayout(cards = listOf(WalletCardConfig("first")))
        val second = HomeSidePanelLayout(cards = listOf(WalletCardConfig("second")))
        check(HomeSidePanelLayoutStore.saveIfUnchanged(first, null).isSuccess)
        val raw = prefs.values[layoutKey]
        check(HomeSidePanelLayoutStore.saveIfUnchanged(second, null).isFailure && prefs.values[layoutKey] == raw)
        prefs.successful = false
        check(HomeSidePanelLayoutStore.save(second).isFailure && prefs.values[layoutKey] == raw)
    }
    case("wallet previous owner cannot publish or clear current account") {
        val old = Any(); val fresh = Any(); var value = 123L
        HomeSidePanelWalletBalanceSource.install(old, { 1L }, {})
        check(HomeSidePanelWalletBalanceSource.read() == 1L)
        HomeSidePanelWalletBalanceSource.install(fresh, { value }, {})
        HomeSidePanelWalletBalanceSource.publish(old, 999L)
        HomeSidePanelWalletBalanceSource.clear(old)
        check(HomeSidePanelWalletBalanceSource.read() == 123L)
        value = 456L; HomeSidePanelWalletBalanceSource.refresh()
        check(HomeSidePanelWalletBalanceSource.updates.value == 456L)
        HomeSidePanelWalletBalanceSource.clear(fresh)
        check(HomeSidePanelWalletBalanceSource.read() == null && HomeSidePanelWalletBalanceSource.updates.value == null)
    }
}

private fun images() {
    case("neighbor active draft survives stale cleanup; old immutable UUID paths remain") {
        setup("neighbors")
        val root = HomeSidePanelPreferences.imageRoot
        val one = HomeSidePanelImageAssetStore(root); val two = HomeSidePanelImageAssetStore(root)
        val active = id(); val stale = id(); val asset = id()
        one.beginSession(active)
        val activeFile = root.resolve(".draft/$active/$asset")
        Files.createDirectories(activeFile.parent); Files.write(activeFile, png())
        val staleFile = root.resolve(".draft/$stale/${id()}")
        Files.createDirectories(staleFile.parent); Files.write(staleFile, png())
        val legacy = root.resolve(id()); Files.write(legacy, png())
        two.cleanupStaleDrafts()
        check(Files.exists(activeFile) && !Files.exists(staleFile) && one.resolve(null, legacy.fileName.toString()) == legacy)
        one.discardSession(active); one.discardSession(active)
        check(!Files.exists(activeFile) && Files.exists(legacy))
    }
    case("prepare commit and rollback preserve draft; finalize cleans only owned assets") {
        setup("transactions")
        val root = HomeSidePanelPreferences.imageRoot; val store = HomeSidePanelImageAssetStore(root)
        val session = id(); store.beginSession(session)
        val asset = id(); val old = id()
        val draft = root.resolve(".draft/$session/$asset")
        Files.createDirectories(draft.parent); Files.write(draft, png()); Files.write(root.resolve(old), png())
        val prepared = store.prepareCommit(session, setOf(old), setOf(asset)).getOrThrow()
        check(Files.exists(root.resolve(asset)) && Files.exists(draft))
        store.rollbackCommit(prepared)
        check(!Files.exists(root.resolve(asset)) && Files.exists(draft) && Files.exists(root.resolve(old)))
        store.finalizeCommit(store.prepareCommit(session, setOf(old), setOf(asset)).getOrThrow())
        check(Files.exists(root.resolve(asset)) && !Files.exists(draft) && !Files.exists(root.resolve(old)))
    }
    case("image traversal, symbolic files and symbolic draft directories never followed") {
        setup("nofollow")
        val root = HomeSidePanelPreferences.imageRoot; val store = HomeSidePanelImageAssetStore(root)
        val outside = root.parent.resolve("sentinel"); Files.write(outside, png())
        for (bad in listOf("../sentinel", outside.toString(), "0-0-0-0-0", id().uppercase())) {
            rejected { store.resolve(null, bad) }
            check(Files.exists(outside))
        }
        val link = root.resolve(id())
        try {
            Files.createSymbolicLink(link, outside)
        } catch (failure: java.nio.file.FileSystemException) {
            if (System.getProperty("os.name", "")?.startsWith("Windows") != true) throw failure
            println("SKIP symbolic-link creation: Windows process lacks SeCreateSymbolicLinkPrivilege; traversal checks executed; Linux CI executes full no-follow checks")
            return@case
        }
        check(store.resolve(null, link.fileName.toString()) == null && Files.exists(outside))
        val externalDir = Files.createDirectories(root.parent.resolve("external"))
        val session = id(); Files.createDirectories(root.resolve(".draft"))
        val directoryLink = root.resolve(".draft/$session"); Files.createSymbolicLink(directoryLink, externalDir)
        rejected { store.beginSession(session) }
        rejected { store.resolve(session, id()) }
        check(Files.exists(outside) && Files.isSymbolicLink(directoryLink))
        store.cleanupStaleDrafts()
        check(!Files.exists(directoryLink, NOFOLLOW_LINKS) && Files.isDirectory(externalDir) && Files.exists(outside))
    }
}

private fun states() = runBlocking {
    case("save failure retains editor and rolls promoted image back; retry commits once") {
        val (activity, prefs) = setup("state-save")
        val imageId = "image-card"
        val initial = HomeSidePanelLayout(cards = listOf(ImageCardConfig(imageId)))
        prefs.values[layoutKey] = HomeSidePanelLayoutCodec.encode(initial)
        val before = prefs.values[layoutKey]
        val session = id(); val fixture = StateFixture(activity, HomeSidePanelImageAssetStore(), HomeSidePanelIdGenerator { session })
        try {
            fixture.state.enterEditMode()
            // Real picker + image import + dimensions, without replacing any State code.
            fixture.state.setActive(true)
            fixture.state.selectImage(imageId)
            fixture.state.setActive(false)
            check(activity.fixtureRequestCode >= 0)
            check(fixture.state.onActivityResult(activity.fixtureRequestCode, Activity.RESULT_OK, Intent().apply { data = Uri(png()) }))
            runBlocking { withTimeout(5_000) { while (fixture.state.uiState.value.imageImportingCardIds.isNotEmpty()) delay(5) } }
            val card = fixture.state.uiState.value.renderedLayout.cards.single() as ImageCardConfig
            val imported = checkNotNull(card.imageAssetId)
            check(card.imageWidthPx == 16 && card.imageHeightPx == 24)
            val root = HomeSidePanelPreferences.imageRoot
            prefs.successful = false; fixture.state.saveEditing(); fixture.awaitSave()
            check(fixture.state.uiState.value.editing && prefs.values[layoutKey] == before)
            check(!Files.exists(root.resolve(imported)) && Files.exists(root.resolve(".draft/$session/$imported")))
            prefs.successful = true; fixture.state.saveEditing(); fixture.awaitSave()
            check(!fixture.state.uiState.value.editing && Files.exists(root.resolve(imported)))
            check(!Files.exists(root.resolve(".draft/$session")))
            check((HomeSidePanelLayoutStore.load().layout.cards.single() as ImageCardConfig).imageAssetId == imported)
        } finally { fixture.close() }
    }
    case("inactive start is offline; close twice cancels scope, clients and owned drafts") {
        val (activity, prefs) = setup("state-close")
        prefs.values[layoutKey] = HomeSidePanelLayoutCodec.encode(HomeSidePanelLayout(cards = listOf(
            WeatherCardConfig("weather", DEFAULT_WEATHER_CITY), HitokotoCardConfig("hitokoto"), ImageCardConfig("image"),
        )))
        val session = id(); val fixture = StateFixture(activity, HomeSidePanelImageAssetStore(), HomeSidePanelIdGenerator { session })
        check(fixture.requests.get() == 0)
        fixture.state.enterEditMode()
        val owned = HomeSidePanelPreferences.imageRoot.resolve(".draft/$session/${id()}")
        Files.createDirectories(owned.parent); Files.write(owned, png())
        fixture.close(); fixture.close()
        check(!Files.exists(owned) && fixture.runtime.states.value.isEmpty())
        check(fixture.scope.coroutineContext[Job]?.isCancelled == true)
        check(fixture.client.dispatcher.runningCallsCount() == 0 && fixture.client.dispatcher.queuedCallsCount() == 0)
        check(fixture.client.dispatcher.executorService.isShutdown)
    }
    case("actual host bridge inactive lifecycle and idempotent close release instance resources") {
        val (activity, prefs) = setup("host-close")
        prefs.values[layoutKey] = HomeSidePanelLayoutCodec.encode(HomeSidePanelLayout(cards = listOf(ImageCardConfig("image"))))
        val host = HomeSidePanelHostBridge(activity, {})
        host.start()
        check(host.canSwipeClose())
        host.state.openPanelSettings(); check(!host.canSwipeClose()); check(host.handleBack())
        host.close(); host.close(); check(!host.canSwipeClose())
        val field = HomeSidePanelHostBridge::class.java.getDeclaredField("client").apply { isAccessible = true }
        val client = field.get(host) as OkHttpClient
        check(client.dispatcher.runningCallsCount() == 0 && client.dispatcher.queuedCallsCount() == 0 && client.dispatcher.executorService.isShutdown)
    }
    case("blocked IO save returns immediately; close preserves in-flight draft and durable image") {
        val (activity, prefs) = setup("blocked-save")
        prefs.values[layoutKey] = HomeSidePanelLayoutCodec.encode(HomeSidePanelLayout(cards = listOf(ImageCardConfig("image"))))
        val session = id(); val fixture = StateFixture(activity, HomeSidePanelImageAssetStore(), HomeSidePanelIdGenerator { session })
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        try {
            fixture.state.enterEditMode()
            val imported = fixture.importImage("image")
            val root = HomeSidePanelPreferences.imageRoot
            val caller = Thread.currentThread()
            prefs.beforeCommit = {
                check(Thread.currentThread() !== caller)
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
            val start = System.nanoTime(); fixture.state.saveEditing()
            check((System.nanoTime() - start) / 1_000_000 < 500)
            check(entered.await(5, TimeUnit.SECONDS) && !fixture.state.uiState.value.initialized)
            val snapshot = fixture.state.uiState.value.renderedLayout
            fixture.state.saveEditing(); fixture.state.removeCard("image"); fixture.state.discardEditing()
            check(fixture.state.consumeSettingsBack() && fixture.state.uiState.value.renderedLayout == snapshot)
            fixture.close()
            check(Files.exists(root.resolve(".draft/$session/$imported")))
            release.countDown(); fixture.awaitSave()
            check(!Files.exists(root.resolve(".draft/$session")) && Files.exists(root.resolve(imported)))
            check((HomeSidePanelLayoutStore.load().layout.cards.single() as ImageCardConfig).imageAssetId == imported)
            check(prefs.writes == 1)
        } finally { release.countDown(); fixture.close() }
    }
    case("weather cancellation and read failure restore controls; old job cannot clear new progress") {
        val (activity, prefs) = setup("weather-progress")
        prefs.values[layoutKey] = HomeSidePanelLayoutCodec.encode(HomeSidePanelLayout(cards = listOf(WeatherCardConfig("weather", DEFAULT_WEATHER_CITY.copy(cityNum = "")))))
        val fixture = StateFixture(activity, HomeSidePanelImageAssetStore())
        val account = WeChatApis.fixtureAccount
        val oldEntered = CountDownLatch(1); val oldRelease = CountDownLatch(1)
        val newEntered = CountDownLatch(1); val newRelease = CountDownLatch(1)
        try {
            fixture.state.enterEditMode(); fixture.state.openWeatherSettings("weather"); fixture.state.setActive(true)
            account.fixtureProvinceStarted = oldEntered; account.fixtureProvinceContinue = oldRelease
            fixture.state.readWeatherFromProfile("weather")
            check(oldEntered.await(5, TimeUnit.SECONDS) && fixture.state.weatherSettings.value.getValue("weather").actionInProgress)
            fixture.state.setActive(false)
            check(!fixture.state.weatherSettings.value.getValue("weather").actionInProgress)
            account.fixtureProvinceStarted = newEntered; account.fixtureProvinceContinue = newRelease
            fixture.state.setActive(true); fixture.state.readWeatherFromProfile("weather")
            check(newEntered.await(5, TimeUnit.SECONDS))
            oldRelease.countDown()
            runBlocking { delay(25) }
            check(fixture.state.weatherSettings.value.getValue("weather").actionInProgress)
            val failure = java.io.IOException("fixture profile read failure")
            account.fixtureProvinceFailure = failure; newRelease.countDown()
            runBlocking { withTimeout(5_000) { while (fixture.state.weatherSettings.value.getValue("weather").actionInProgress) delay(5) } }
            // Coroutine debug stack recovery may copy an exception and attach
            // the original as its cause when it crosses the IO boundary.
            check(WeLogger.errors.any { logged ->
                generateSequence(logged) { it.cause }.any { it === failure }
            } && fixture.requests.get() == 0)
        } finally {
            oldRelease.countDown(); newRelease.countDown()
            account.fixtureProvinceFailure = null; account.fixtureProvinceStarted = null; account.fixtureProvinceContinue = null
            fixture.close()
        }
    }
}

fun main(args: Array<String>) {
    base = Files.createDirectories(Path.of(args.single()))
    ImageIO.setUseCache(false)
    layouts(); images(); states()
    println("PASS $passed executable production bridge transaction cases; real SDK bytecode, no network")
}
