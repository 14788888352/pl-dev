package t.mma.ui.miuix

import android.graphics.drawable.ColorDrawable
import android.view.WindowManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import t.mma.utils.HLog
import kotlin.math.min

/** Pure dp policy: near-square, about half the usable height, including short landscape windows. */
internal object BranchAuthorsDialogSizePolicy {
    data class CardSize(val widthDp: Float, val heightDp: Float)

    fun fit(availableWidthDp: Float, availableHeightDp: Float): CardSize {
        if (!availableWidthDp.isFinite() || !availableHeightDp.isFinite() ||
            availableWidthDp <= 0f || availableHeightDp <= 0f) return CardSize(0f, 0f)
        val sideInset = min(18f, availableWidthDp * .1f)
        val widthLimit = min(420f, (availableWidthDp - sideInset * 2f).coerceAtLeast(0f))
        val height = min(widthLimit * 1.05f, availableHeightDp * .55f)
        val width = if (availableWidthDp > availableHeightDp) min(widthLimit, height / 1.05f) else widthLimit
        return CardSize(width, height)
    }
}

/** Transparent author-only window: the centered card never replaces the Settings background. */
@Composable
internal fun BranchAuthorsDialog(onDismiss: () -> Unit) {
    val application = LocalContext.current.applicationContext
    var surface by remember { mutableStateOf<BranchAuthorsView?>(null) }
    var members by remember { mutableStateOf<List<BranchAuthor>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var loadAttempt by remember { mutableStateOf(0L) }
    LaunchedEffect(application, loadAttempt) {
        members = null
        failed = false
        try {
            val loaded = runInterruptible(Dispatchers.IO) { BranchAuthorCatalog.load(application) }
            ensureActive()
            members = loaded
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (cause: Exception) {
            HLog.e("[Hchat:分支作者] 加载合影失败", cause)
            failed = true
        }
    }
    DisposableEffect(Unit) {
        onDispose { surface?.release(); surface = null; members = null }
    }
    val dismissLayerOrDialog = { if (surface?.handleBack() != true) onDismiss() }
    Dialog(
        onDismissRequest = dismissLayerOrDialog,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = true,
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val dialogView = LocalView.current
        val window = (dialogView.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setDimAmount(.55f)
            onDispose { }
        }
        BoxWithConstraints(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.Center
        ) {
            val cardSize = BranchAuthorsDialogSizePolicy.fit(maxWidth.value, maxHeight.value)
            // This transparent hit layer leaves the dimmed Settings visible and owns only outside taps.
            Box(Modifier.fillMaxSize().clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                onClickLabel = "关闭作者合影", onClick = dismissLayerOrDialog
            ))
            AndroidView(
                modifier = Modifier.size(cardSize.widthDp.dp, cardSize.heightDp.dp),
                factory = { context -> BranchAuthorsView(context).also { surface = it } },
                update = { view ->
                    view.onExit = dismissLayerOrDialog
                    view.onRetry = {
                        if (failed) { failed = false; members = null; loadAttempt++ }
                    }
                    val loaded = members
                    when {
                        failed -> view.showError()
                        loaded != null -> view.setMembers(loaded)
                        else -> view.showLoading()
                    }
                }
            )
        }
    }
}
