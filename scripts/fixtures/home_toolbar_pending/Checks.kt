@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package t.mma.hooks.items.homesidepanel.original

import android.app.Activity
import android.view.View
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import t.mma.hooks.api.core.AccountPort
import t.mma.hooks.api.core.WeChatApis
import t.mma.utils.HLog
import kotlin.system.exitProcess

private class BehaviorFailure(message: String) : AssertionError(message)
private fun demand(value: Boolean, marker: String) { if (!value) throw BehaviorFailure(marker) }
private inline fun <reified T> Any.field(name: String): T =
    javaClass.getDeclaredField(name).let { it.isAccessible = true; it.get(this) as T }
private fun OriginalHomeSidePanelToolbar.profile(): HomeSidePanelProfile =
    field<StatePort<HomeSidePanelProfile>>("profile\$delegate").value
private fun OriginalHomeSidePanelToolbar.pending(): Job? = field("profileJob")
private fun OriginalHomeSidePanelToolbar.owner(): OwnerPort = field("owner")
private fun OriginalHomeSidePanelToolbar.attach() =
    field<View.OnAttachStateChangeListener>("attachListener").onViewAttachedToWindow(view)
private fun OriginalHomeSidePanelToolbar.detach() =
    field<View.OnAttachStateChangeListener>("attachListener").onViewDetachedFromWindow(view)

private class Environment {
    val scheduler = TestCoroutineScheduler()
    val account = AccountPort()
    val activity = Activity()
    val toolbar: OriginalHomeSidePanelToolbar
    init {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        RuntimeProbe.now = { scheduler.currentTime }
        RuntimeProbe.reset(); ProfileReads.reset(); HLog.errors.clear(); HomeSidePanelNative8080.reset()
        WeChatApis.accountPort = account
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.Ready(TextStatus("ready", "ready", "icon"))) }
        toolbar = OriginalHomeSidePanelToolbar(activity)
    }
    fun profile(status: HomeSidePanelStatusUiState, id: String = account.identity, nickname: String = id) =
        HomeSidePanelProfile(id, nickname, "avatar:$id", status)
    fun start() { toolbar.attach(); toolbar.refresh(true); scheduler.runCurrent() }
    fun advance(ms: Long) { scheduler.advanceTimeBy(ms); scheduler.runCurrent() }
    fun stop() {
        toolbar.close(); scheduler.advanceUntilIdle()
        demand(ProfileReads.active == 0 && toolbar.pending() == null, "CLEANUP_NO_OWNED_PROFILE_JOB")
        Dispatchers.resetMain()
    }
}

private val cases = linkedMapOf<String, Environment.() -> Unit>(
    "loading-ready-no-layout" to {
        ProfileReads.body = { n -> profile(if (n == 1) HomeSidePanelStatusUiState.Loading else
            HomeSidePanelStatusUiState.Ready(TextStatus("ready", "native became ready", "icon"))) }
        start()
        demand(ProfileReads.started == listOf(0L), "PENDING_FIRST_READ_ONCE")
        demand(toolbar.profile().status == HomeSidePanelStatusUiState.Loading, "PENDING_FIRST_IS_LOADING")
        advance(1499)
        demand(ProfileReads.started.size == 1, "PENDING_THROTTLE_1500")
        advance(1)
        demand(ProfileReads.started == listOf(0L, 1500L) && toolbar.profile().status is HomeSidePanelStatusUiState.Ready,
            "PENDING_READY_WITHOUT_LAYOUT")
        advance(60000)
        demand(ProfileReads.started.size == 2 && toolbar.pending() == null, "READY_STOPS_REPLAY")
    },
    "blank-identity-late-ready" to {
        account.identity = "  "
        start()
        demand(ProfileReads.started.isEmpty(), "BLANK_ACCOUNT_ZERO_PROFILE_IO")
        advance(100); account.identity = "account-B"
        advance(1399)
        demand(ProfileReads.started.isEmpty(), "BLANK_THROTTLE_1500")
        advance(1)
        demand(ProfileReads.started == listOf(1500L) && toolbar.profile().wxId == "account-B" &&
            toolbar.profile().status is HomeSidePanelStatusUiState.Ready, "BLANK_RECOVERS_WITHOUT_LAYOUT")
    },
    "single-pending" to {
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.Loading) }
        start()
        val pending = toolbar.pending()
        repeat(1000) { toolbar.refresh(true) }
        scheduler.runCurrent()
        demand(ProfileReads.started.size == 1 && toolbar.pending() === pending, "SINGLE_PENDING_LAYOUT_STORM")
        advance(1500)
        demand(ProfileReads.started.size == 2 && ProfileReads.maximumActive == 1, "SINGLE_PENDING_RETRY_OWNER")
    },
    "bounded-loading-budget" to {
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.Loading) }
        start(); scheduler.advanceUntilIdle()
        demand(ProfileReads.started == (0L until 24L).map { it * 1500L }, "PENDING_EXACTLY_24_THROTTLED_ATTEMPTS")
        demand(toolbar.pending() == null && scheduler.currentTime == 34500L, "BUDGET_RELEASES_OWNER")
        advance(90000)
        demand(ProfileReads.started.size == 24, "BUDGET_NO_INFINITE_REPLAY")
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.NoStatus) }
        toolbar.refresh(true); scheduler.runCurrent()
        demand(ProfileReads.started.size == 25 && toolbar.profile().status == HomeSidePanelStatusUiState.NoStatus,
            "EXPLICIT_LAYOUT_AFTER_BUDGET_ALLOWED")
    },
    "bounded-blank-budget" to {
        account.identity = ""
        start(); scheduler.advanceUntilIdle()
        demand(ProfileReads.started.isEmpty() && scheduler.currentTime == 34500L && toolbar.pending() == null,
            "BLANK_BUDGET_24_NO_IO")
        val reads = account.reads
        advance(90000)
        demand(account.reads == reads, "BLANK_BUDGET_NO_ACCOUNT_POLL_FOREVER")
        account.identity = "account-B"
        toolbar.refresh(true); scheduler.runCurrent()
        demand(ProfileReads.started.size == 1 && toolbar.profile().wxId == "account-B", "BLANK_EXPLICIT_REFRESH_REARMS")
    },
    "terminal-ready" to {
        start(); advance(90000)
        demand(ProfileReads.started.size == 1 && toolbar.pending() == null && toolbar.profile().status is HomeSidePanelStatusUiState.Ready,
            "TERMINAL_READY_SETTLES")
    },
    "terminal-no-status" to {
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.NoStatus) }
        start(); advance(90000)
        demand(ProfileReads.started.size == 1 && toolbar.pending() == null && toolbar.profile().status == HomeSidePanelStatusUiState.NoStatus,
            "TERMINAL_NO_STATUS_SETTLES")
    },
    "terminal-error" to {
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.Error) }
        start(); advance(90000)
        demand(ProfileReads.started.size == 1 && toolbar.pending() == null && toolbar.profile().status == HomeSidePanelStatusUiState.Error,
            "TERMINAL_ERROR_SETTLES")
    },
    "throwable-log-throttle" to {
        val error = IllegalStateException("native unavailable")
        ProfileReads.body = { throw error }
        start()
        demand(toolbar.profile().status == HomeSidePanelStatusUiState.Error && HLog.errors.single() === error,
            "THROWABLE_ORIGINAL_AND_ERROR")
        toolbar.refresh(true); advance(1500)
        demand(ProfileReads.started.size == 2 && HLog.errors.size == 1, "ERROR_LOG_30S_THROTTLE")
        advance(28500); toolbar.refresh(true); scheduler.runCurrent()
        demand(ProfileReads.started.size == 3 && HLog.errors.size == 2 && HLog.errors.last() === error,
            "ERROR_LOG_RECOVERS_AFTER_30S")
    },
    "pause-cancels-throttle" to {
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.Loading) }
        start()
        val job = toolbar.pending()!!
        toolbar.setActive(false); scheduler.runCurrent()
        demand(job.isCancelled && job.isCompleted && toolbar.pending() == null && toolbar.owner().active.last() == false,
            "PAUSE_CANCELS_OWNED_PENDING")
        advance(90000)
        demand(ProfileReads.started.size == 1, "PAUSE_ZERO_LATE_READ")
    },
    "resume-old-finally-owner" to {
        ProfileReads.body = { n ->
            if (n == 1) withContext(NonCancellable) {
                delay(5000); profile(HomeSidePanelStatusUiState.Ready(TextStatus("stale", "stale", "icon")), nickname = "stale")
            } else profile(if (n == 2) HomeSidePanelStatusUiState.Loading else HomeSidePanelStatusUiState.NoStatus)
        }
        start(); val old = toolbar.pending()!!
        advance(100); toolbar.setActive(false); scheduler.runCurrent()
        advance(100); toolbar.setActive(true); repeat(100) { toolbar.refresh(true) }; scheduler.runCurrent()
        demand(old.isCancelled && !old.isCompleted && toolbar.pending() === old && ProfileReads.started.size == 1,
            "RESUME_WAIT_FOR_CANCELLED_OWNER_FINALLY")
        advance(4800)
        demand(old.isCompleted && ProfileReads.started == listOf(0L, 5000L) && toolbar.pending() !== old && toolbar.pending() != null,
            "RESUME_OLD_FINALLY_REARMS_NEW_OWNER")
        demand(RuntimeProbe.writes.none { it.nickname == "stale" }, "RESUME_STALE_IO_NEVER_APPLIED")
        repeat(100) { toolbar.refresh(true) }; advance(1499)
        demand(ProfileReads.started.size == 2, "NEW_OWNER_KEEPS_SINGLE_PENDING_GATE")
        advance(1)
        demand(ProfileReads.started == listOf(0L, 5000L, 6500L) && ProfileReads.maximumActive == 1 &&
            toolbar.profile().status == HomeSidePanelStatusUiState.NoStatus && toolbar.pending() == null,
            "RESUME_NEW_OWNER_COMPLETES_ONCE")
    },
    "account-switch-in-flight" to {
        ProfileReads.body = { n ->
            if (n == 1) { delay(3000); profile(HomeSidePanelStatusUiState.Ready(TextStatus("A", "old", "icon")), "account-A", "old-A") }
            else profile(HomeSidePanelStatusUiState.NoStatus)
        }
        start(); advance(100); account.identity = "account-B"; advance(2900)
        demand(ProfileReads.started == listOf(0L, 3000L) && toolbar.profile().wxId == "account-B" &&
            toolbar.profile().status == HomeSidePanelStatusUiState.NoStatus, "ACCOUNT_SWITCH_REARMS_NEW_IDENTITY")
        demand(RuntimeProbe.writes.none { it.nickname == "old-A" }, "ACCOUNT_SWITCH_NO_OLD_RESULT")
    },
    "account-retired-before-delay" to {
        start()
        val client = toolbar.field<ImageClientPort>("imageClient")
        val loader = toolbar.field<ImageLoaderPort>("imageLoader")
        val clears = loader.memoryCache!!.clears
        val cancellations = client.dispatcher.cancellations
        account.identity = "account-B"
        toolbar.refresh(true)
        demand(toolbar.profile().wxId == "account-B" && toolbar.profile().nickname.isEmpty() && toolbar.profile().avatarUrl.isEmpty() &&
            toolbar.profile().status == HomeSidePanelStatusUiState.Loading, "ACCOUNT_RETIRED_BEFORE_ASYNC_THROTTLE")
        demand(loader.memoryCache!!.clears == clears + 1 && client.dispatcher.cancellations == cancellations + 1,
            "ACCOUNT_IMAGE_CACHE_RETIRED")
        scheduler.runCurrent(); advance(1499)
        demand(ProfileReads.started.size == 1, "NEW_ACCOUNT_RETAINS_GLOBAL_1500_THROTTLE")
        advance(1)
        demand(toolbar.profile().wxId == "account-B" && toolbar.profile().status is HomeSidePanelStatusUiState.Ready,
            "NEW_ACCOUNT_LOADS_AFTER_THROTTLE")
    },
    "wrong-loaded-account" to {
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.Ready(TextStatus("wrong", "wrong", "icon")), "other-account") }
        start(); advance(60000)
        demand(toolbar.profile().wxId == "account-A" && toolbar.profile().status == HomeSidePanelStatusUiState.Error &&
            ProfileReads.started.size == 1, "WRONG_LOADED_ACCOUNT_NEVER_APPLIED")
    },
    "destroy-in-flight" to {
        ProfileReads.body = { withContext(NonCancellable) { delay(5000); profile(HomeSidePanelStatusUiState.NoStatus, nickname = "late-destroy") } }
        start(); val pending = toolbar.pending()!!
        toolbar.close(); toolbar.close(); toolbar.refresh(true); toolbar.attach(); scheduler.advanceUntilIdle()
        demand(pending.isCancelled && pending.isCompleted && ProfileReads.started.size == 1 && toolbar.pending() == null &&
            RuntimeProbe.writes.none { it.nickname == "late-destroy" }, "DESTROY_ZERO_LATE_TASK_OR_WRITE")
        val owner = toolbar.owner()
        demand(owner.clears == 1 && owner.destroys == 1 && toolbar.field<ImageLoaderPort>("imageLoader").shutdowns == 1 &&
            toolbar.field<ImageClientPort>("imageClient").dispatcher.executorService.stops == 1 && viewRemovals(toolbar) == 1,
            "DESTROY_OWNED_RESOURCES_EXACTLY_ONCE")
    },
    "detach-reattach" to {
        ProfileReads.body = { profile(if (it == 1) HomeSidePanelStatusUiState.Loading else HomeSidePanelStatusUiState.NoStatus) }
        start(); toolbar.detach(); scheduler.runCurrent(); advance(5000)
        demand(ProfileReads.started.size == 1 && toolbar.pending() == null, "DETACH_CANCELS_PENDING")
        toolbar.attach(); scheduler.runCurrent()
        demand(ProfileReads.started == listOf(0L, 5000L) && toolbar.profile().status == HomeSidePanelStatusUiState.NoStatus,
            "REATTACH_RECOVERS")
    },
    "activity-finishing" to {
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.Loading) }
        start(); activity.isFinishing = true; toolbar.refresh(true); scheduler.runCurrent(); advance(90000)
        demand(ProfileReads.started.size == 1 && toolbar.pending() == null && toolbar.owner().active.last() == false,
            "FINISHING_ACTIVITY_STOPS")
    },
    "activity-destroyed" to {
        activity.isDestroyed = true; start(); advance(90000)
        demand(ProfileReads.started.isEmpty() && toolbar.pending() == null, "DESTROYED_ACTIVITY_ZERO_START")
    },
    "active-reader-cancellation" to {
        ProfileReads.body = { throw CancellationException("read failed while owner remains active") }
        start(); advance(90000)
        demand(ProfileReads.started.size == 1 && toolbar.profile().status == HomeSidePanelStatusUiState.Error && HLog.errors.isEmpty(),
            "ACTIVE_READER_CANCELLATION_SETTLES_ERROR")
    },
    "account-read-failure-bounded" to {
        account.failure = IllegalStateException("account not installed yet")
        start(); scheduler.advanceUntilIdle()
        demand(ProfileReads.started.isEmpty() && toolbar.pending() == null && scheduler.currentTime == 34500L,
            "ACCOUNT_FAILURE_BOUNDED_NO_FAKE_STATUS")
        account.failure = null
        toolbar.refresh(true); scheduler.runCurrent(); advance(1500)
        demand(ProfileReads.started.size == 1 && toolbar.profile().wxId == "account-A", "ACCOUNT_FAILURE_EXPLICIT_RECOVERY")
    },
    "native-late-46s" to {
        var ready = false
        ProfileReads.body = { profile(if (ready) HomeSidePanelStatusUiState.Ready(TextStatus("late", "late install", "icon"))
            else HomeSidePanelStatusUiState.Loading) }
        start(); scheduler.advanceUntilIdle(); advance(11500)
        demand(ProfileReads.started.size == 24 && scheduler.currentTime == 46000L && toolbar.pending() == null,
            "NATIVE_46S_AFTER_BUDGET_QUIET")
        ready = true; HomeSidePanelNative8080.emitStatusChanged(); scheduler.runCurrent()
        demand(ProfileReads.started.size == 25 && ProfileReads.started.last() == 46000L && toolbar.profile().status is HomeSidePanelStatusUiState.Ready,
            "NATIVE_46S_EVENT_RECOVERS_NO_LAYOUT")
        advance(90000)
        demand(ProfileReads.started.size == 25 && toolbar.pending() == null, "NATIVE_46S_NO_UNBOUNDED_REPLAY")
    },
    "native-late-94s" to {
        var ready = false
        ProfileReads.body = { profile(if (ready) HomeSidePanelStatusUiState.NoStatus else HomeSidePanelStatusUiState.Loading) }
        start(); scheduler.advanceUntilIdle(); advance(59500)
        demand(ProfileReads.started.size == 24 && scheduler.currentTime == 94000L && toolbar.pending() == null,
            "NATIVE_94S_AFTER_BUDGET_QUIET")
        ready = true; HomeSidePanelNative8080.emitStatusChanged(); scheduler.runCurrent()
        demand(ProfileReads.started.size == 25 && ProfileReads.started.last() == 94000L && toolbar.profile().status == HomeSidePanelStatusUiState.NoStatus,
            "NATIVE_94S_EVENT_RECOVERS_NO_LAYOUT")
        advance(90000)
        demand(ProfileReads.started.size == 25 && toolbar.pending() == null, "NATIVE_94S_NO_UNBOUNDED_REPLAY")
    },
    "native-event-during-io" to {
        ProfileReads.body = { n ->
            if (n == 1) { delay(10000); profile(HomeSidePanelStatusUiState.NoStatus) }
            else profile(HomeSidePanelStatusUiState.Ready(TextStatus("event", "changed during read", "icon")))
        }
        start(); val old = toolbar.pending()!!; advance(1000)
        repeat(1000) { HomeSidePanelNative8080.emitStatusChanged() }; scheduler.runCurrent()
        demand(ProfileReads.started.size == 1 && toolbar.pending() === old && ProfileReads.maximumActive == 1,
            "NATIVE_EVENT_IO_SINGLE_PENDING")
        advance(9000)
        demand(ProfileReads.started == listOf(0L, 10000L) && ProfileReads.maximumActive == 1 &&
            toolbar.profile().status is HomeSidePanelStatusUiState.Ready && toolbar.pending() == null,
            "NATIVE_EVENT_FINALLY_CONSUMES_PENDING_ONCE")
        advance(90000)
        demand(ProfileReads.started.size == 2, "NATIVE_EVENT_FLAG_CLEARED_ON_TRUE_START")
    },
    "native-event-terminal-throttled" to {
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.Error) }
        start(); advance(100)
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.NoStatus) }
        repeat(1000) { HomeSidePanelNative8080.emitStatusChanged() }; scheduler.runCurrent(); advance(1399)
        demand(ProfileReads.started.size == 1, "NATIVE_EVENT_RETAINS_1500_THROTTLE")
        advance(1); advance(1500)
        demand(ProfileReads.started.take(2) == listOf(0L, 1500L) && ProfileReads.maximumActive == 1 &&
            toolbar.profile().status == HomeSidePanelStatusUiState.NoStatus && ProfileReads.started.size <= 3,
            "NATIVE_EVENT_TERMINAL_RECOVERS_WITH_BOUNDED_COALESCE")
        val reads = ProfileReads.started.size; advance(90000)
        demand(ProfileReads.started.size == reads && toolbar.pending() == null, "NATIVE_EVENT_NO_STICKY_FLAG_REPLAY")
    },
    "native-paused-event" to {
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.Loading) }
        start(); HomeSidePanelNative8080.emitStatusChanged()
        toolbar.setActive(false); scheduler.runCurrent()
        demand(!toolbar.field<Boolean>("statusRefreshPending"), "NATIVE_PAUSE_CLEARS_PENDING_FLAG")
        repeat(100) { HomeSidePanelNative8080.emitStatusChanged() }; advance(94000)
        demand(ProfileReads.started.size == 1 && toolbar.pending() == null && !toolbar.field<Boolean>("statusRefreshPending"),
            "NATIVE_PAUSED_EVENT_ZERO_TASK")
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.NoStatus) }
        toolbar.setActive(true); scheduler.runCurrent()
        demand(ProfileReads.started == listOf(0L, 94000L) && toolbar.profile().status == HomeSidePanelStatusUiState.NoStatus,
            "NATIVE_PAUSED_EVENT_RESUME_NORMAL")
    },
    "native-close-queued-event" to {
        ProfileReads.body = { profile(HomeSidePanelStatusUiState.Loading) }
        start(); scheduler.advanceUntilIdle(); advance(59500)
        demand(HomeSidePanelNative8080.registrations == 1 && HomeSidePanelNative8080.listenerCount == 1,
            "NATIVE_SUBSCRIPTION_REGISTERED_ONCE")
        HomeSidePanelNative8080.queueStatusChanged()
        toolbar.close(); toolbar.close()
        val writes = RuntimeProbe.writes.size
        scheduler.runCurrent(); advance(90000)
        demand(HomeSidePanelNative8080.listenerCount == 0 && HomeSidePanelNative8080.unregistrations == 1 &&
            ProfileReads.started.size == 24 && toolbar.pending() == null && RuntimeProbe.writes.size == writes &&
            !toolbar.field<Boolean>("statusRefreshPending"), "NATIVE_CLOSE_UNREGISTERS_AND_DROPS_QUEUED_EVENT")
    },
    "native-close-pending-io" to {
        ProfileReads.body = { withContext(NonCancellable) { delay(10000); profile(HomeSidePanelStatusUiState.NoStatus, nickname = "late-event-close") } }
        start(); advance(1000); HomeSidePanelNative8080.emitStatusChanged()
        demand(toolbar.field<Boolean>("statusRefreshPending"), "NATIVE_EVENT_FLAG_DEFERRED_DURING_IO")
        HomeSidePanelNative8080.queueStatusChanged(); toolbar.close(); scheduler.advanceUntilIdle()
        demand(ProfileReads.started.size == 1 && ProfileReads.maximumActive == 1 && toolbar.pending() == null &&
            RuntimeProbe.writes.none { it.nickname == "late-event-close" } && HomeSidePanelNative8080.listenerCount == 0 &&
            !toolbar.field<Boolean>("statusRefreshPending"), "NATIVE_CLOSE_PENDING_IO_NO_RELAUNCH")
    },
)

private fun viewRemovals(toolbar: OriginalHomeSidePanelToolbar): Int = toolbar.view.removedListeners

fun main(args: Array<String>) {
    val selected = if (args.isEmpty()) cases else linkedMapOf(args.single() to (cases[args.single()] ?: error("unknown case")))
    var passed = 0
    for ((name, body) in selected) {
        val environment = Environment()
        try {
            environment.body()
            environment.stop()
            passed++
            println("PASS TOOLBAR_PENDING $name")
        } catch (failure: BehaviorFailure) {
            System.err.println("TOOLBAR_PENDING_BEHAVIOR_42 case=$name marker=${failure.message}")
            failure.printStackTrace()
            exitProcess(42)
        }
    }
    println("TOOLBAR_PENDING_SUMMARY passed=$passed total=${selected.size} real-coroutines-test=1.10.2")
}
