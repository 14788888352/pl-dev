package t.mma.ui.miuix

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import t.mma.utils.HLog

/** Its own Dialog window keeps Settings' back hooks and chat overlays untouched. */
@Composable
internal fun BranchAuthorsDialog(onDismiss: () -> Unit) {
    val application = LocalContext.current.applicationContext
    var surface by remember { mutableStateOf<BranchAuthorsView?>(null) }
    var members by remember { mutableStateOf<List<BranchAuthor>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(application) {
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
    Dialog(
        onDismissRequest = { if (surface?.handleBack() != true) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false,
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(Modifier.fillMaxSize().background(Color(0xFF09090B)).windowInsetsPadding(WindowInsets.safeDrawing)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context -> BranchAuthorsView(context).also { surface = it } },
                update = { view ->
                    view.onExit = onDismiss
                    members?.let { view.setMembers(it) }
                    if (failed) view.showError()
                }
            )
        }
    }
}
