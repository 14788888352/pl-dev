package test

import android.content.Context
import android.os.Handler
import com.tencent.mm.plugin.wxpay.g
import com.tencent.mm.storage.u3
import com.tencent.mm.wallet_core.model.j1
import de.robv.android.xposed.XposedBridge
import kotlinx.coroutines.runBlocking
import t.mma.hooks.api.core.WeChatApis
import t.mma.hooks.api.media.WeChatInternalServices
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.homesidepanel.original.*
import t.mma.utils.HLog
import kotlin.system.exitProcess

private var checks = 0
private fun verify(value: Boolean, message: String) {
    if (!value) { System.err.println("HOME_STATUS_ASSERT42: $message"); exitProcess(42) }
    checks++
}
private fun drive(count: Int = 12) { repeat(count) { DexInstallScheduler.drain(); Handler.drain() } }
private fun write(cache: j1, value: Any?) {
    val method = j1::class.java.getDeclaredMethod("j", u3::class.java, Any::class.java)
    XposedBridge.fire(method, cache, arrayOf(u3.USERINFO_NEW_BALANCE_LONG_SYNC, value)) {
        cache.j(u3.USERINFO_NEW_BALANCE_LONG_SYNC, value)
    }
}

fun main(args: Array<String>) = runBlocking {
    val host = Context()
    val loader = Thread.currentThread().contextClassLoader
    val feature = FeatureContext(host, loader)
    val plugin = g()
    WeChatInternalServices.service = plugin
    val scenario = args.single()
    when (scenario) {
        "status-pending" -> {
            verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Loading,
                "runtime may ask before first Native install")
            feature.onHostContext = {
                feature.onHostContext = null
                verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Loading,
                    "first install before owner publication stays Loading")
            }
            val owner = HomeSidePanelNative8080.install(feature)
            verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Loading,
                "queued ABI must be Loading, not a terminal Error")
            drive()
            verify(HomeSidePanelNative8080.readStatus("wxid_a") is HomeSidePanelStatusUiState.Ready, "late status ABI recovers")
            WeChatApis.accountApi.id = ""
            verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Loading, "pending live account is Loading")
            val profiles = HomeSidePanelProfileLoader(HomeSidePanelCityIndex())
            verify(profiles.loadIdentity().status == HomeSidePanelStatusUiState.Loading, "profile preserves account readiness")
            verify(profiles.refreshStatus() == HomeSidePanelStatusUiState.Loading, "refresh preserves account readiness")
            WeChatApis.accountApi.id = "wxid_a"
            verify(profiles.loadIdentity().status is HomeSidePanelStatusUiState.Ready, "profile reads current native status after ready")
            owner.close()
            verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Error, "explicitly closed owner is Error")
            feature.onHostContext = {
                feature.onHostContext = null
                verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Loading,
                    "replacement install before owner publication retires the closed terminal state")
            }
            val next = HomeSidePanelNative8080.install(feature)
            verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Loading, "new owner has fresh pending state")
            drive()
            verify(HomeSidePanelNative8080.readStatus("wxid_a") is HomeSidePanelStatusUiState.Ready, "new owner recovers without old terminal state")
            next.close()
        }
        "wallet-late" -> {
            WeChatInternalServices.ready = true
            plugin.current.value = null
            HomeSidePanelWalletBalanceSource.refresh()
            val owner = HomeSidePanelNative8080.install(feature)
            mn3.q.afterQuery = { write(plugin.current, 7654L) }
            drive()
            verify(mn3.q.count == 1, "wallet refresh before native install must be replayed exactly once")
            verify(HomeSidePanelWalletBalanceSource.updates.value == 7654L, "native cache write reaches already-open card")
            drive()
            verify(mn3.q.count == 1 && Handler.count() == 0 && DexInstallScheduler.count() == 0, "no perpetual wallet polling")
            owner.close()
        }
        "wallet-service" -> {
            val owner = HomeSidePanelNative8080.install(feature)
            drive()
            verify(HomeSidePanelWalletBalanceSource.read() == 12345L, "exact native service must work before unrelated shared DexFinder warmup")
            verify(fi5.n0.lookups > 0 && WeChatInternalServices.calls == 0, "use APK-proven fi5.n0.c through real Kava")
            HomeSidePanelWalletBalanceSource.refresh()
            drive()
            verify(mn3.q.count == 1, "real-time refresh enters native query")
            write(plugin.current, 54321L)
            verify(HomeSidePanelWalletBalanceSource.updates.value == 54321L, "native cache change publishes actual reread")
            HomeSidePanelWalletBalanceSource.refresh()
            HomeSidePanelWalletBalanceSource.refresh()
            drive()
            verify(mn3.q.count == 2, "second explicit refresh works and concurrent requests coalesce")
            mn3.q.a = true
            HomeSidePanelWalletBalanceSource.refresh()
            drive()
            verify(mn3.q.count == 2, "native in-flight query is reused without another invocation")
            mn3.q.a = false
            val lifecycle = g::class.java.getDeclaredMethod("onAccountInitialized", Context::class.java)
            XposedBridge.fire(lifecycle, plugin, arrayOf(host))
            plugin.current.value = null
            HomeSidePanelWalletBalanceSource.refresh()
            drive()
            verify(mn3.q.count == 3, "post-account-lifecycle explicit refresh still queries after epoch retirement")
            owner.close()
        }
        "wallet-readiness" -> {
            WeChatInternalServices.ready = true
            g.nativeReady = false
            HomeSidePanelWalletBalanceSource.refresh()
            val owner = HomeSidePanelNative8080.install(feature)
            drive(2)
            verify(mn3.q.count == 0, "account-unready native service starts no query")
            g.nativeReady = true
            drive()
            verify(mn3.q.count == 1, "bounded demand retries recover late native account")
            WeChatApis.accountApi.id = ""
            HomeSidePanelWalletBalanceSource.refresh()
            drive()
            verify(mn3.q.count == 1 && DexInstallScheduler.count() == 0 && Handler.count() == 0, "unready demand exhausts finite scheduler")
            verify(HomeSidePanelWalletBalanceSource.updates.value == null, "unknown account clears balance")
            owner.close()
        }
        "wallet-cancel" -> {
            WeChatInternalServices.ready = true
            val consumer = Any()
            HomeSidePanelWalletBalanceSource.setActive(consumer, true)
            HomeSidePanelWalletBalanceSource.refresh()
            HomeSidePanelWalletBalanceSource.setActive(consumer, false)
            val owner = HomeSidePanelNative8080.install(feature)
            drive()
            verify(mn3.q.count == 0, "pause cancels pre-install refresh")
            HomeSidePanelWalletBalanceSource.setActive(consumer, true)
            HomeSidePanelWalletBalanceSource.refresh()
            DexInstallScheduler.drain()
            HomeSidePanelWalletBalanceSource.setActive(consumer, false)
            HomeSidePanelWalletBalanceSource.setActive(consumer, true)
            HomeSidePanelWalletBalanceSource.refresh()
            Handler.drain()
            verify(mn3.q.count == 0, "old queued request stays cancelled across pause-resume ABA")
            drive()
            verify(mn3.q.count == 1, "resume accepts one fresh current-owner demand")
            HomeSidePanelWalletBalanceSource.setActive(consumer, false)
            HomeSidePanelWalletBalanceSource.refresh()
            drive()
            verify(mn3.q.count == 1, "inactive consumers request no network")
            HomeSidePanelWalletBalanceSource.removeConsumer(consumer)
            owner.close()
        }
        "wallet-switch" -> {
            WeChatInternalServices.ready = true
            HomeSidePanelWalletBalanceSource.refresh()
            WeChatApis.accountApi.id = "wxid_b"
            val owner = HomeSidePanelNative8080.install(feature)
            drive()
            verify(mn3.q.count == 0, "pre-install demand never replays for a different known account")
            owner.close()
            WeChatApis.accountApi.id = "wxid_a"
            HomeSidePanelWalletBalanceSource.refresh()
            val cancelled = HomeSidePanelNative8080.install(feature)
            cancelled.close()
            val replacement = HomeSidePanelNative8080.install(feature)
            drive()
            verify(mn3.q.count == 0, "close before ABI finishes retires pending demand")
            replacement.close()
        }
        "wallet-service-error" -> {
            WeChatInternalServices.ready = true
            val original = IllegalStateException("exact native service original failure")
            fi5.n0.failure = original
            val owner = HomeSidePanelNative8080.install(feature)
            drive()
            repeat(3) { verify(HomeSidePanelWalletBalanceSource.read() == null, "native getter failure never fabricates balance") }
            verify(HLog.errors.any { "exact native service original failure" in it && "stage=wallet.read " in it }, "service original cause retained in limited native log")
            verify(HLog.errors.count { "stage=wallet.read " in it } == 1, "native service failure rate limit")
            fi5.n0.failure = null
            verify(HomeSidePanelWalletBalanceSource.read() == 12345L, "native getter recovers without shared warmup")
            owner.close()
        }
        "no-demand" -> {
            WeChatInternalServices.ready = true
            plugin.current.value = null
            val owner = HomeSidePanelNative8080.install(feature)
            drive()
            verify(mn3.q.count == 0, "metadata install without visible card demand issues no network query")
            verify(HomeSidePanelWalletBalanceSource.updates.value == null, "missing cache remains unknown, not zero")
            val masked = HomeSidePanelWalletUiState(0L)
            verify(masked.displayBalance == "******", "mask default unchanged")
            verify(masked.copy(displayState = masked.displayState.toggleFromCard()).displayBalance == "¥ 0.00", "zero is an actual balance, visibility toggles unchanged")
            verify(formatHomeSidePanelWalletBalance(null) == "¥ --", "unknown is not zero")
            verify(formatHomeSidePanelWalletBalance(12345L) == "¥ 123.45", "native cents format preserved")
            owner.close()
        }
        "semantics" -> {
            WeChatInternalServices.ready = true
            val owner = HomeSidePanelNative8080.install(feature)
            drive()
            val storage = jq4.m0.backing
            val valid = storage.current as vr4.k
            storage.current = null
            verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.NoStatus, "verified native empty only")
            storage.current = valid
            val expiry = valid.b.field_ExpireTime
            valid.b.field_ExpireTime = 1
            verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.NoStatus, "verified expiry is no status")
            valid.b.field_ExpireTime = expiry
            storage.fail = true
            repeat(3) { verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Error, "native failure remains true Error") }
            verify(HLog.errors.any { "native read failure" in it && "status.read" in it }, "native original Throwable retained")
            verify(HLog.errors.count { "stage=status.read " in it } <= 1, "status errors are rate limited")
            storage.fail = false
            valid.b.field_UserName = "foreign"
            verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Error, "foreign record never displayed")
            valid.b.field_UserName = "wxid_a"
            storage.afterRead = { WeChatApis.accountApi.id = "wxid_b" }
            verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Error, "account race fails closed")
            storage.afterRead = null
            WeChatApis.accountApi.id = "wxid_a"
            val original = IllegalStateException("contact original cause")
            WeChatApis.contactsApi.failure = original
            val failure = runCatching { HomeSidePanelProfileLoader(HomeSidePanelCityIndex()).loadIdentity() }.exceptionOrNull()
            verify(failure === original, "profile original Throwable remains intact")
            verify(HLog.errors.any { "contact original cause" in it && "PanelProfile3220" in it }, "profile failure is observable before State catch")
            WeChatApis.contactsApi.failure = null
            write(plugin.current, 100L)
            verify(HomeSidePanelWalletBalanceSource.updates.value == 100L, "valid native write")
            write(j1(), 99999L)
            verify(HomeSidePanelWalletBalanceSource.updates.value == 100L, "foreign cache write excluded")
            HomeSidePanelWalletBalanceSource.refresh()
            val before = mn3.q.count
            WeChatApis.accountApi.id = "wxid_b"
            drive()
            verify(mn3.q.count == before, "queued old-account request discarded")
            owner.close()
        }
        "failed-abi" -> {
            var events = 0
            var observed: HomeSidePanelStatusUiState? = null
            val subscription = HomeSidePanelNative8080.addStatusListener {
                events++
                observed = HomeSidePanelNative8080.readStatus("wxid_a")
            }
            val missing = object : ClassLoader(loader) {
                override fun loadClass(name: String, resolve: Boolean): Class<*> {
                    if (name == "ks4.q") throw ClassNotFoundException("explicit fixture missing ks4.q")
                    return super.loadClass(name, resolve)
                }
            }
            val owner = HomeSidePanelNative8080.install(FeatureContext(host, missing))
            repeat(6) { DexInstallScheduler.drain(); Handler.drain() }
            verify(events == 0 && HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Loading,
                "six failed attempts have no premature terminal event")
            DexInstallScheduler.drain()
            verify(events == 0, "seventh terminal event is queued to main, not called on installer thread")
            Handler.drain()
            verify(events == 1 && observed == HomeSidePanelStatusUiState.Error,
                "94-second-equivalent final failure notifies an existing UI once after its retry budget")
            verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Error, "actual ABI failure is Error, never indefinite Loading")
            verify(HLog.errors.any { "stage=status.install " in it && "ks4.q" in it }, "ABI failure names stage and class")
            verify(DexInstallScheduler.count() == 0, "failed ABI exhausts bounded installer")
            drive()
            verify(events == 1, "terminal notification introduces no repeating ticker")
            subscription.close()
            owner.close()
        }
        "status-retry" -> {
            var failOnce = true
            var events = 0
            var observed: HomeSidePanelStatusUiState? = null
            val subscription = HomeSidePanelNative8080.addStatusListener {
                events++
                observed = HomeSidePanelNative8080.readStatus("wxid_a")
            }
            val delayed = object : ClassLoader(loader) {
                override fun loadClass(name: String, resolve: Boolean): Class<*> {
                    if (name == "ks4.q" && failOnce) throw ClassNotFoundException("transient fixture ks4.q")
                    return super.loadClass(name, resolve)
                }
            }
            val owner = HomeSidePanelNative8080.install(FeatureContext(host, delayed))
            repeat(5) { DexInstallScheduler.drain(); Handler.drain() }
            verify(HomeSidePanelNative8080.readStatus("wxid_a") == HomeSidePanelStatusUiState.Loading, "first failed ABI attempt is still pending until finite retries finish")
            verify(events == 0, "UI retry budget can expire before status becomes ready without a premature event")
            failOnce = false
            DexInstallScheduler.drain()
            verify(events == 0, "ready event is posted to main rather than invoked inside installer")
            Handler.drain()
            verify(HomeSidePanelNative8080.readStatus("wxid_a") is HomeSidePanelStatusUiState.Ready, "sixth ABI attempt succeeds without layout or resume event")
            verify(events == 1 && observed is HomeSidePanelStatusUiState.Ready,
                "46-second-equivalent ready event reaches listener registered before owner existed")
            verify(HLog.errors.any { "stage=status.install " in it }, "transient ABI cause remains logged")
            owner.close()
            val next = HomeSidePanelNative8080.install(feature)
            drive()
            verify(events == 2, "UI subscription survives native owner replacement")
            next.close()
            val queued = HomeSidePanelNative8080.install(feature)
            DexInstallScheduler.drain()
            val replacement = HomeSidePanelNative8080.install(feature)
            Handler.drain()
            verify(events == 2, "retired owner cannot deliver its queued event")
            DexInstallScheduler.drain()
            subscription.close()
            Handler.drain()
            verify(events == 2, "subscription close retires an already queued current-owner event")
            verify(mn3.q.count == 0, "status notifications alone issue no wallet query")
            queued.close()
            replacement.close()
        }
        "wallet-publish-race" -> {
            val owner = Any()
            HomeSidePanelWalletBalanceSource.install(owner, {
                HomeSidePanelWalletBalanceSource.invalidate(owner)
                99999L
            }, {})
            HomeSidePanelWalletBalanceSource.refresh()
            verify(HomeSidePanelWalletBalanceSource.updates.value == null, "refresh never republishes completed old-account read after invalidation")
            HomeSidePanelWalletBalanceSource.readAndPublish(owner)
            verify(HomeSidePanelWalletBalanceSource.updates.value == null, "install/write publication never resurrects stale account result")
            verify(HomeSidePanelWalletBalanceSource.read() == null, "synchronous read rejects account invalidation")
            HomeSidePanelWalletBalanceSource.clear(owner)
        }
        "close" -> {
            WeChatInternalServices.ready = true
            val owner = HomeSidePanelNative8080.install(feature)
            drive()
            HomeSidePanelWalletBalanceSource.refresh()
            owner.close()
            drive()
            verify(mn3.q.count == 0 && XposedBridge.hooks.isEmpty() && Handler.count() == 0, "owner close cancels demand tasks and all hooks")
            val next = HomeSidePanelNative8080.install(feature)
            drive()
            owner.close()
            verify(HomeSidePanelWalletBalanceSource.read() == 12345L, "obsolete owner close preserves current source")
            next.close()
        }
        else -> error("unknown scenario $scenario")
    }
    println("PASS home-status-3220 $scenario: $checks checks; real Native/Wallet/Profile/Cache/Kava + explicit scheduler/platform/native doubles")
}
