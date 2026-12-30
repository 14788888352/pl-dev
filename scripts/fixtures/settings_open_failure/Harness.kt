package t.mma.ui.miuix

import android.R
import android.app.Activity
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.ui.platform.ComposeView
import t.mma.utils.HLog
import kotlin.system.exitProcess

private class MissingToastMutation : RuntimeException()

private fun probe(): SettingsOpenFailureProbe {
    val activity = Activity()
    val decor = FrameLayout(activity)
    val page = FrameLayout(activity)
    val owner = EmbeddedComposeOwner()
    val compose = ComposeView(activity).apply { id = R.id.content }
    page.addView(compose)
    decor.addView(page)
    return SettingsOpenFailureProbe(activity, decor, page, owner)
}

private fun baselineStages() {
    for (stage in listOf("Owner", "资源", "ComposeView", "Composition")) {
        Toast.reset()
        HLog.reset()
        val current = probe()
        val original = IllegalStateException("$stage failure")
        current.openFailure(stage, original)
        check(current.closed) { "$stage: closePage did not close" }
        check(current.page.parent == null) { "$stage: transparent page remains attached" }
        check(current.owner.destroyCalls == 1) { "$stage: owner was not destroyed" }
        check(current.page.findViewById<ComposeView>(R.id.content)!!.disposeCount == 1) {
            "$stage: composition was not disposed"
        }
        check(HLog.errors.contains(original)) { "$stage: original Throwable was not logged" }
        if (Toast.lastText == null) throw MissingToastMutation()
        check(Toast.lastText?.contains(stage) == true) { "$stage: fixed stage missing from Toast" }
        check(Toast.lastText?.contains(original.javaClass.simpleName) == true) {
            "$stage: exception class missing from Toast"
        }
    }
}

private fun toastFailureIsolated() {
    Toast.reset()
    HLog.reset()
    val current = probe()
    val original = IllegalArgumentException("resource failure")
    Toast.failOnShow = true
    current.openFailure("资源", original)
    check(HLog.errors.contains(original)) { "Toast failure replaced original Throwable" }
    check(HLog.messages.any { it.contains("显示打开失败提示失败") }) {
        "Toast failure was not independently logged"
    }
    check(current.page.parent == null) { "Toast failure left transparent page attached" }
}

private fun cleanupFailureIsSuppressed() {
    Toast.reset()
    HLog.reset()
    val current = probe()
    val original = IllegalStateException("owner failure")
    current.settingsBackHandlers.throwOnClear = true
    current.openFailure("Owner", original)
    check(original.suppressed.any { it.message == "fixture cleanup failure" }) {
        "cleanup Throwable was not suppressed onto original"
    }
    check(HLog.errors.any { it.message == "fixture cleanup failure" }) {
        "cleanup Throwable was not independently logged"
    }
    check(HLog.errors.contains(original)) { "original Throwable disappeared after cleanup failure" }
}

fun main() {
    try {
        baselineStages()
        toastFailureIsolated()
        cleanupFailureIsSuppressed()
        println("PASS fixture behavior")
    } catch (missing: MissingToastMutation) {
        println("MUTANT_REJECTED_TOAST")
        exitProcess(42)
    } catch (error: Throwable) {
        // A Toast-removal mutant reaches this branch only if the explicit
        // contract assertion below is missing, which is itself a test bug.
        error.printStackTrace()
        exitProcess(1)
    }
}
