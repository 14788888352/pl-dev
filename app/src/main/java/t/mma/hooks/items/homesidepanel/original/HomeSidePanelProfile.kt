package t.mma.hooks.items.homesidepanel.original

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import t.mma.hooks.api.core.WeChatApis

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
    fun currentAccountId(): String = WeChatApis.account()?.refreshSelfWxId().orEmpty()

    suspend fun loadIdentity(): HomeSidePanelProfile = withContext(Dispatchers.IO) {
        val account = WeChatApis.account()
        val wxId = account?.refreshSelfWxId().orEmpty()
        val contact = if (wxId.isBlank()) null else WeChatApis.contacts()?.getContact(wxId)
        val profile = HomeSidePanelProfile(
            wxId = wxId,
            nickname = account?.selfName().orEmpty().ifBlank { contact?.nickname.orEmpty() },
            avatarUrl = contact?.avatarUrl.orEmpty(),
            status = if (wxId.isBlank()) HomeSidePanelStatusUiState.Error else readStatus(wxId),
        )
        currentCoroutineContext().ensureActive()
        check(WeChatApis.account()?.refreshSelfWxId().orEmpty() == wxId) { "WeChat account changed while reading the profile" }
        profile
    }

    suspend fun refreshStatus(): HomeSidePanelStatusUiState = withContext(Dispatchers.IO) {
        val wxId = WeChatApis.account()?.refreshSelfWxId().orEmpty()
        val status = if (wxId.isBlank()) HomeSidePanelStatusUiState.Error else readStatus(wxId)
        currentCoroutineContext().ensureActive()
        if (WeChatApis.account()?.refreshSelfWxId().orEmpty() == wxId) status else HomeSidePanelStatusUiState.Error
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
