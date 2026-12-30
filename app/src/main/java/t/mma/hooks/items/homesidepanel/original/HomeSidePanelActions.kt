package t.mma.hooks.items.homesidepanel.original

import android.app.Activity
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlinedfilled.Camera
import com.composables.icons.materialsymbols.outlinedfilled.Cancel
import com.composables.icons.materialsymbols.outlinedfilled.Extension
import com.composables.icons.materialsymbols.outlinedfilled.Favorite
import com.composables.icons.materialsymbols.outlinedfilled.Mark_chat_read
import com.composables.icons.materialsymbols.outlinedfilled.Movie
import com.composables.icons.materialsymbols.outlinedfilled.Person_add
import com.composables.icons.materialsymbols.outlinedfilled.Qr_code_scanner
import com.composables.icons.materialsymbols.outlinedfilled.Settings
import com.composables.icons.materialsymbols.outlinedfilled.Update
import com.composables.icons.materialsymbols.outlinedfilled.Wallet
import t.mma.R
import t.mma.hooks.items.homesidepanel.HomeSidePanelPageLauncher
import t.mma.hooks.items.homesidepanel.HomeSidePanelSettings
import t.mma.hooks.items.homesidepanel.panel.PanelActionKind
import t.mma.hooks.items.homesidepanel.panel.PanelActions
import kotlinx.coroutines.CoroutineScope

data class HomeSidePanelActionSpec(
    val kind: HomeSidePanelActionKind,
    @StringRes val labelRes: Int,
    val icon: ImageVector,
)

fun homeSidePanelActionSpec(kind: HomeSidePanelActionKind): HomeSidePanelActionSpec = when (kind) {
    HomeSidePanelActionKind.ADD_FRIEND -> HomeSidePanelActionSpec(
        kind,
        R.string.home_side_panel_action_add_friend,
        MaterialSymbols.OutlinedFilled.Person_add,
    )

    HomeSidePanelActionKind.SCAN -> HomeSidePanelActionSpec(
        kind,
        R.string.fab_default_scan,
        MaterialSymbols.OutlinedFilled.Qr_code_scanner,
    )

    HomeSidePanelActionKind.MOMENTS -> HomeSidePanelActionSpec(
        kind,
        R.string.fab_default_moments,
        MaterialSymbols.OutlinedFilled.Camera,
    )

    HomeSidePanelActionKind.WALLET -> HomeSidePanelActionSpec(
        kind,
        R.string.fab_default_wallet,
        MaterialSymbols.OutlinedFilled.Wallet,
    )

    HomeSidePanelActionKind.CHANNELS -> HomeSidePanelActionSpec(
        kind,
        R.string.fab_default_channels,
        MaterialSymbols.OutlinedFilled.Movie,
    )

    HomeSidePanelActionKind.WECHAT_SETTINGS -> HomeSidePanelActionSpec(
        kind,
        R.string.fab_default_settings,
        MaterialSymbols.OutlinedFilled.Settings,
    )

    HomeSidePanelActionKind.FAVORITES -> HomeSidePanelActionSpec(
        kind,
        R.string.fab_default_favorites,
        MaterialSymbols.OutlinedFilled.Favorite,
    )

    HomeSidePanelActionKind.WEKIT_SETTINGS -> HomeSidePanelActionSpec(
        kind,
        R.string.fab_default_module_settings,
        MaterialSymbols.OutlinedFilled.Extension,
    )

    HomeSidePanelActionKind.RESTART_WECHAT -> HomeSidePanelActionSpec(
        kind,
        R.string.fab_default_restart_wechat,
        MaterialSymbols.OutlinedFilled.Update,
    )

    HomeSidePanelActionKind.FORCE_STOP_WECHAT -> HomeSidePanelActionSpec(
        kind,
        R.string.fab_default_force_stop,
        MaterialSymbols.OutlinedFilled.Cancel,
    )

    HomeSidePanelActionKind.MARK_ALL_READ -> HomeSidePanelActionSpec(
        kind,
        R.string.fab_default_mark_all_read,
        MaterialSymbols.OutlinedFilled.Mark_chat_read,
    )
}

class HomeSidePanelActionExecutor(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val closePanel: ((() -> Unit)?) -> Unit,
    private val publishMessage: (BeautifyText) -> Unit,
) {

    fun execute(kind: HomeSidePanelActionKind) {
        // Keep HChat's verified routes, mark-read preparation and restart implementation.
        closePanel { PanelActions.run(activity, PanelActionKind.valueOf(kind.name)) {} }
    }

    fun openPaymentCode() {
        closePanel {
            val opened = HomeSidePanelPageLauncher.openShortcut(activity, HomeSidePanelSettings.Shortcut.PAY)
            if (!opened) {
                showToast(activity, activity.localizedBeautifyString(R.string.home_side_panel_action_launch_failed))
            }
        }
    }

}
