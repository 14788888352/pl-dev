package test

import android.content.Context
import android.os.Handler
import de.robv.android.xposed.XposedBridge
import io.fastkv.FastKV
import java.io.File
import t.mma.dexkit.DexMethodCache
import t.mma.hooks.core.DexInstallScheduler
import t.mma.hooks.core.FeatureContext
import t.mma.hooks.items.homesidepanel.original.HomeSidePanelNative8080
import t.mma.hooks.items.homesidepanel.original.HomeSidePanelStatusUiState
import t.mma.hooks.items.homesidepanel.original.HomeSidePanelWalletBalanceSource
import t.mma.preferences.HchatStorage
import t.mma.utils.HLog
import t.mma.utils.KavaReflector
import kotlin.system.exitProcess

private const val NATIVE_STORE = "Hchat_home_side_panel_native_8080_v1"
private const val PLAIN_RUNTIME = "Hchat_startup_contract_plain"
private const val USER_SETTINGS = "Hchat_startup_user_settings"
private class Failure42(message: String) : AssertionError(message)
private var checks = 0
private fun verify(value: Boolean, label: String) {
    if (!value) throw Failure42(label)
    checks++
}
private fun current(): Any? = KavaReflector.readField(HomeSidePanelNative8080, "current")
private fun marker(host: Context, name: String) = File(File(HchatStorage.storageDir(host), ".runtime_stores"), name)

private fun backupControl(host: Context) {
    val prefs = HchatStorage.preferences(host, USER_SETTINGS)
    verify(prefs.edit().putString("control", "user-setting").commit(), "ordinary preference edit commits in explicit backend")
    verify(HchatStorage.isBackupPreference(host, USER_SETTINGS), "ordinary Hchat user preferences remain backup eligible")
    verify(USER_SETTINGS in HchatStorage.backupPreferenceNames(host), "backup enumeration has an actual eligible positive control")
}

private fun startup(host: Context) {
    verify(HomeSidePanelNative8080.readStatus("wxid_startup") == HomeSidePanelStatusUiState.Loading,
        "fresh process starts Loading before installation")
    val loader = Thread.currentThread().contextClassLoader
    val feature = FeatureContext(host, loader)
    val result = runCatching { HomeSidePanelNative8080.install(feature) }
    val failure = result.exceptionOrNull()
    verify(result.isSuccess,
        "Native.install must create/publish live Owner before installers: exception=${failure?.javaClass?.simpleName}:${failure?.message}; " +
            "current=${current()}; status=${HomeSidePanelNative8080.readStatus("wxid_startup")}; " +
            "scheduled=${DexInstallScheduler.pendingKeys().size}; backendOpens=${FastKV.opened.size}")
    val first = result.getOrThrow()
    verify(current() === first, "returned closeable is the actual published Owner (real KavaReflector reads private current)")
    val alive = KavaReflector.findDeclaredMethod(first.javaClass, "alive")
    verify(KavaReflector.invokeOrThrow(alive, first) == true, "published Owner reports alive before native installer execution")
    verify(HomeSidePanelNative8080.readStatus("wxid_startup") == HomeSidePanelStatusUiState.Loading,
        "pending status ABI is Loading, not Error/NoStatus")
    val jobs = DexInstallScheduler.created.toList()
    val keys = DexInstallScheduler.pendingKeys()
    verify(jobs.size == 2 && keys.size == 2 && keys.distinct().size == 2,
        "exactly two distinct native installers must be created and scheduled: $keys; logs=${HLog.errors}")
    verify(keys.count { it.startsWith("panel-native-status-") } == 1 &&
        keys.count { it.startsWith("panel-native-wallet-") } == 1,
        "status and wallet each own one pending installer")
    verify(jobs.all { it.task != null && !it.closed }, "both installer callbacks are retained and live")
    verify(DexInstallScheduler.installerExecutions == 0 && XposedBridge.hooks.isEmpty(),
        "startup proof occurs before any native installer or Xposed hook executes")
    verify(FastKV.opened.map { it.name } == listOf("$NATIVE_STORE.kva"), "real Owner selected only its legal runtime store")
    verify(marker(host, NATIVE_STORE).isFile, "real runtimePreferences creates actual filesystem marker for Native store")
    verify(!HchatStorage.isBackupPreference(host, NATIVE_STORE), "Native store is classified runtime, never user settings")
    backupControl(host)
    verify(NATIVE_STORE !in HchatStorage.backupPreferenceNames(host), "Native runtime data is excluded from backup enumeration")
    verify(HomeSidePanelWalletBalanceSource.read() == null && HomeSidePanelWalletBalanceSource.updates.value == null,
        "wallet source stays empty before queued wallet installer executes")
    first.close()
    verify(current() == null && KavaReflector.invokeOrThrow(alive, first) == false, "close retires the current Owner")
    verify(jobs.all { it.closed } && DexInstallScheduler.pendingKeys().isEmpty(), "close cancels both owned pending installers")
    verify(Handler.pendingCount() == 0 && XposedBridge.hooks.isEmpty(), "close leaves no queued main callback or hook")
    verify(HomeSidePanelNative8080.readStatus("wxid_startup") == HomeSidePanelStatusUiState.Error,
        "completed installation attempt with no active Owner reports Error, not fake readiness")
    val secondResult = runCatching { HomeSidePanelNative8080.install(feature) }
    verify(secondResult.isSuccess, "close -> reinstall keeps real storage initialization usable: ${secondResult.exceptionOrNull()}")
    val second = secondResult.getOrThrow()
    verify(second !== first && current() === second, "reinstall publishes a new actual Owner")
    verify(HomeSidePanelNative8080.readStatus("wxid_startup") == HomeSidePanelStatusUiState.Loading &&
        DexInstallScheduler.pendingKeys().size == 2, "reinstall returns Loading with both new installers scheduled")
    verify(DexInstallScheduler.pendingKeys().none { it in keys }, "replacement scheduler keys are generation-owned")
    first.close()
    verify(current() === second && DexInstallScheduler.pendingKeys().size == 2, "idempotent old close preserves replacement Owner/jobs")
    verify(FastKV.opened.count { it.name == "$NATIVE_STORE.kva" } == 1,
        "real HchatStorage reuses initialized runtime preferences across Owner reinstall")
    second.close()
    verify(current() == null && DexInstallScheduler.pendingKeys().isEmpty(), "replacement close cleans its current and jobs")
    verify(DexInstallScheduler.installerExecutions == 0 && HLog.errors.isEmpty(),
        "no installer ran and no swallowed startup error was accepted: ${HLog.errors}")
    println("PASS startup: live Owner/Loading, 2 queued installers, real runtime marker+backup exclusion, close/reinstall; $checks checks")
}

private fun storage(host: Context) {
    verify(HchatStorage.validBackupName(PLAIN_RUNTIME) && HchatStorage.validBackupName(NATIVE_STORE), "legal Hchat runtime names accepted")
    verify(HchatStorage.validBackupName("floating_shortcut_menu"), "documented legacy namespace exception remains accepted")
    val prefs = DexMethodCache.prefs(host, PLAIN_RUNTIME)
    verify(prefs === HchatStorage.runtimePreferences(host, PLAIN_RUNTIME), "real DexMethodCache delegates to real runtimePreferences")
    verify(marker(host, PLAIN_RUNTIME).isFile, "runtime marker is a real file, not an in-memory fixture flag")
    verify(!HchatStorage.isBackupPreference(host, PLAIN_RUNTIME), "plain runtime name is excluded without cache-suffix heuristics")
    verify(PLAIN_RUNTIME !in HchatStorage.backupPreferenceNames(host), "runtime name does not leak into backups")
    backupControl(host)
    val opened = FastKV.opened.toList()
    val markers = marker(host, PLAIN_RUNTIME).parentFile.list()!!.toSet()
    val invalid = listOf("home_side_panel_native_8080_v1", "other_plain_name", "", "Hchat../escape", "../Hchat_escape",
        "Hchat.name", "Hchat name", "Hchat" + "x".repeat(200))
    for (name in invalid) {
        verify(!HchatStorage.validBackupName(name), "public namespace validation still rejects [$name]")
        val error = runCatching { HchatStorage.runtimePreferences(host, name) }.exceptionOrNull()
        verify(error is IllegalArgumentException && error.message == "Invalid runtime store name",
            "illegal runtime name [$name] must be rejected before backend open/marker creation; got $error")
        verify(!HchatStorage.isBackupPreference(host, name), "illegal name [$name] is never backup eligible")
    }
    verify(FastKV.opened == opened, "invalid names never reach FastKV backend")
    verify(marker(host, PLAIN_RUNTIME).parentFile.list()!!.toSet() == markers, "invalid names create no runtime markers")
    verify(HLog.errors.isEmpty(), "storage contract has no hidden error: ${HLog.errors}")
    println("PASS storage: legal runtime marker, backup positive control/exclusion, ${invalid.size} illegal names still rejected; $checks checks")
}

private fun markerRestart(host: Context, name: String) {
    verify(FastKV.opened.isEmpty(), "fresh JVM has no opened FastKV stores")
    verify(marker(host, name).isFile, "persisted marker exists on actual filesystem after previous JVM exits: $name")
    verify(File(HchatStorage.storageDir(host), "$name.kva").isFile, "backend sentinel is discoverable without reopening store")
    verify(HchatStorage.validBackupName(name), "marker exclusion is not explained by an illegal namespace")
    verify(!HchatStorage.isBackupPreference(host, name), "persisted marker excludes unopened runtime store after JVM restart")
    val backup = HchatStorage.backupPreferenceNames(host)
    verify(name !in backup && USER_SETTINGS in backup, "fresh JVM enumerates user settings and excludes persisted runtime: $backup")
    verify(FastKV.opened.isEmpty(), "classification/enumeration did not reopen runtime data")
    println("PASS marker-restart: unopened $name excluded by real persisted runtime marker; $checks checks")
}

fun main(args: Array<String>) {
    require(args.size >= 2)
    val host = Context(File(args[1]))
    try {
        when (args[0]) {
            "startup" -> startup(host)
            "storage" -> storage(host)
            "marker-restart" -> markerRestart(host, args[2])
            else -> error("Unknown startup-storage case: ${args[0]}")
        }
        println("DATA " + host.dataDir.absolutePath)
    } catch (failure: Failure42) {
        System.err.println("HOME_NATIVE_STARTUP_ASSERT42 ${args[0]}: ${failure.message}")
        failure.printStackTrace()
        exitProcess(42)
    }
}
