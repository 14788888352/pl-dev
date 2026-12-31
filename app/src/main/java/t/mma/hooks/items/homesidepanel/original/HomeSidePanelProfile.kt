package t.mma.hooks.items.homesidepanel.original

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import t.mma.hooks.api.core.WeChatApis
import android.os.SystemClock
import t.mma.utils.HLog

sealed interface HomeSidePanelStatusUiState {
    data object Loading : HomeSidePanelStatusUiState
    data class Ready(val status: TextStatus) : HomeSidePanelStatusUiState
    data object NoStatus : HomeSidePanelStatusUiState
    data object Error : HomeSidePanelStatusUiState
}

data class HomeSidePanelProfile(
    val wxId: String,
    val nickname: String,
    val avatarUrl: String,
    val status: HomeSidePanelStatusUiState,
)

/** Account/contact reads use the existing HChat API; a signature is never a text status. */
class HomeSidePanelProfileLoader(
    private val cityIndex: HomeSidePanelCityIndex,
    private val readStatus: suspend (String) -> HomeSidePanelStatusUiState = HomeSidePanelNative8080::readStatus,
) {
    private var lastErrorAt: Long? = null
    fun currentAccountId(): String = WeChatApis.account()?.refreshSelfWxId().orEmpty()

    suspend fun loadIdentity(): HomeSidePanelProfile = withContext(Dispatchers.IO) { diagnose("identity") {
        val account = WeChatApis.account()
        val wxId = account?.refreshSelfWxId().orEmpty()
        val contact = if (wxId.isBlank()) null else WeChatApis.contacts()?.getContact(wxId)
        val profile = HomeSidePanelProfile(
            wxId = wxId,
            nickname = account?.selfName().orEmpty().ifBlank { contact?.nickname.orEmpty() },
            avatarUrl = contact?.avatarUrl.orEmpty(),
            status = if (wxId.isBlank()) HomeSidePanelStatusUiState.Loading else readStatus(wxId),
        )
        currentCoroutineContext().ensureActive()
        check(WeChatApis.account()?.refreshSelfWxId().orEmpty() == wxId) { "WeChat account changed while reading the profile" }
        profile
    } }

    suspend fun refreshStatus(): HomeSidePanelStatusUiState = withContext(Dispatchers.IO) { diagnose("status") {
        val wxId = WeChatApis.account()?.refreshSelfWxId().orEmpty()
        val status = if (wxId.isBlank()) HomeSidePanelStatusUiState.Loading else readStatus(wxId)
        currentCoroutineContext().ensureActive()
        if (WeChatApis.account()?.refreshSelfWxId().orEmpty() == wxId) status else HomeSidePanelStatusUiState.Error
    } }

    private suspend fun <T> diagnose(stage: String, action: suspend () -> T): T = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        val now = SystemClock.elapsedRealtime()
        val report = synchronized(this) {
            val previous = lastErrorAt
            if (previous == null || now - previous >= 30_000L) { lastErrorAt = now; true } else false
        }
        if (report) HLog.e("[Hchat:PanelProfile3220] 微信8.0.80/3220 stage=$stage", error)
        throw error
    }

    suspend fun readWeatherCityFromProfile(): WeatherCityMatchResult = withContext(Dispatchers.IO) {
        val account = WeChatApis.account()
        val wxId = account?.refreshSelfWxId().orEmpty()
        // HChat exposes province/city, not a verified country field; do not invent one.
        val city = cityIndex.matchLocation(account?.province().orEmpty(), account?.city().orEmpty())
        currentCoroutineContext().ensureActive()
        check(WeChatApis.account()?.refreshSelfWxId().orEmpty() == wxId) { "WeChat account changed while reading its region" }
        city
    }
}
