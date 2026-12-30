package t.mma.hooks.items.homesidepanel.original

import android.Manifest
import android.app.Activity
import android.content.Intent
import t.mma.R
import t.mma.hooks.items.homesidepanel.HomeSidePanelPageLauncher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class HomeSidePanelUiState(
    val profile: HomeSidePanelProfile,
    val formalLayout: HomeSidePanelLayout,
    val renderedLayout: HomeSidePanelLayout,
    val runtimeStates: Map<HomeSidePanelRuntimeKey, HomeSidePanelCardRuntimeState>,
    val route: HomeSidePanelRoute,
    val editing: Boolean,
    val initialized: Boolean,
    val showToolbarProfile: Boolean,
    val hideWeChatTitle: Boolean,
    val imageImportingCardIds: Set<String> = emptySet(),
)

class HomeSidePanelState(
    private val activity: Activity,
    private val profile: HomeSidePanelProfileLoader,
    private val weather: HomeSidePanelWeather,
    private val hitokoto: HomeSidePanelHitokoto,
    private val runtimeStore: HomeSidePanelRuntimeStore,
    private val location: HomeSidePanelLocation,
    private val scope: CoroutineScope,
    private val closePanel: ((() -> Unit)?) -> Unit,
    private val layoutStore: HomeSidePanelLayoutStore = HomeSidePanelLayoutStore,
    private val idGenerator: HomeSidePanelIdGenerator = UuidHomeSidePanelIdGenerator,
    private val imageAssets: HomeSidePanelImageAssetStore = HomeSidePanelImageAssetStore(),
) {

    private data class ActiveEditing(
        val sessionId: String,
        val editor: HomeSidePanelEditSession,
    )

    private data class ActiveImageImport(
        val token: String,
        val sessionId: String,
        val cardId: String,
        var job: Job? = null,
    )

    private val started = AtomicBoolean()
    private var editing: ActiveEditing? = null
    private var cancelDrag: (() -> Unit)? = null
    private var pendingLocationCardId: String? = null
    private val weatherActionJobs = mutableMapOf<String, Job>()
    private val imageImports = linkedMapOf<String, ActiveImageImport>()
    private var statusSyncJob: Job? = null
    private var hostActive = true
    private var layoutBaselineRaw: String? = null
    @Volatile private var closed = false
    private var savingJob: Job? = null
    private var savingSession: String? = null
    private val inputBlocked: Boolean get() = closed || savingSession != null
    private val pendingImagePickers = mutableMapOf<Int, String>()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private val _addCandidates = MutableSharedFlow<HomeSidePanelAddCandidate>(extraBufferCapacity = 8)
    private val _weatherSettings = MutableStateFlow<Map<String, WeatherSettingsUiState>>(emptyMap())
    private val actionExecutor = HomeSidePanelActionExecutor(
        activity = activity,
        scope = scope,
        closePanel = closePanel,
        publishMessage = ::publishMessage,
    )
    private val emptyLayout = HomeSidePanelLayout(cards = emptyList())
    private val _uiState = MutableStateFlow(
        HomeSidePanelUiState(
            profile = HomeSidePanelProfile(
                wxId = "",
                nickname = "",
                avatarUrl = "",
                status = HomeSidePanelStatusUiState.Loading,
            ),
            formalLayout = emptyLayout,
            renderedLayout = emptyLayout,
            runtimeStates = emptyMap(),
            route = HomeSidePanelRoute.Home,
            editing = false,
            initialized = false,
            showToolbarProfile = HomeSidePanelPreferences.showToolbarProfile,
            hideWeChatTitle = HomeSidePanelPreferences.hideWeChatTitle,
            imageImportingCardIds = emptySet(),
        ),
    )

    val uiState: StateFlow<HomeSidePanelUiState> = _uiState.asStateFlow()
    val weatherSettings: StateFlow<Map<String, WeatherSettingsUiState>> = _weatherSettings.asStateFlow()
    val messages: SharedFlow<String> = _messages.asSharedFlow()
    val addCandidates: SharedFlow<HomeSidePanelAddCandidate> = _addCandidates.asSharedFlow()

    fun start() {
        if (closed) return
        if (!started.compareAndSet(false, true)) return
        runCatching { imageAssets.cleanupStaleDrafts() }.onFailure {
            WeLogger.w(TAG, "failed to clean stale image drafts", it)
        }
        scope.launch {
            runtimeStore.states.collect { runtimeStates ->
                _uiState.update { it.copy(runtimeStates = runtimeStates) }
            }
        }
        layoutBaselineRaw = HomeSidePanelPreferences.layoutRaw
        val loaded = layoutStore.load(layoutBaselineRaw)
        val layout = loaded.layout
        runtimeStore.initializeLive(loaded)
        _uiState.update {
            it.copy(
                formalLayout = layout,
                renderedLayout = layout,
                runtimeStates = runtimeStore.states.value,
                initialized = true,
            )
        }
        scheduleIdentitySync(
            waitForChange = false,
            maxAttempts = INITIAL_STATUS_SYNC_ATTEMPTS,
        )
    }

    fun onPanelOpened() {
        runtimeStore.resetWallets(renderedNamespace())
        runtimeStore.refreshWallets(renderedNamespace())
        scheduleIdentitySync(
            waitForChange = false,
            maxAttempts = PANEL_OPEN_STATUS_SYNC_ATTEMPTS,
        )
    }

    fun onPanelClosed() {
        runtimeStore.resetWallets(renderedNamespace())
    }

    fun refreshStatus() {
        scheduleStatusSync(
            baseline = null,
            waitForChange = false,
            maxAttempts = MANUAL_STATUS_SYNC_ATTEMPTS,
        )
    }

    fun onLauncherResumed() {
        resumePendingLocationDetection()
        scheduleIdentitySync(
            waitForChange = true,
            maxAttempts = RESUME_STATUS_SYNC_ATTEMPTS,
        )
    }

    /** Pausing a host retires requests, never its draft or pending system document result. */
    fun setActive(active: Boolean) {
        if (closed) return
        if (hostActive == active) return
        hostActive = active
        runtimeStore.setActive(active)
        if (!active) {
            statusSyncJob?.cancel()
            cancelWeatherActionJobs()
        }
    }

    fun openPanelSettings() {
        if (inputBlocked) return
        check(editing == null) { "Panel settings cannot open during layout editing" }
        setRoute(HomeSidePanelRoute.PanelSettings)
    }

    fun enterEditMode() {
        if (inputBlocked) return
        if (editing != null) {
            setRoute(HomeSidePanelRoute.EditHome)
            return
        }
        val formal = _uiState.value.formalLayout
        val active = ActiveEditing(
            sessionId = idGenerator.nextId(),
            editor = HomeSidePanelEditSession(formal, idGenerator),
        )
        imageAssets.beginSession(active.sessionId)
        editing = active
        _uiState.update { it.copy(initialized = false) }
        runtimeStore.reconcileDraft(active.sessionId, old = null, new = active.editor.draft)
        _uiState.update {
            it.copy(
                renderedLayout = active.editor.draft,
                runtimeStates = runtimeStore.states.value,
                route = HomeSidePanelRoute.EditHome,
                editing = true,
                initialized = true,
            )
        }
    }

    fun discardEditing() {
        if (inputBlocked) return
        cancelDrag?.invoke()
        val active = requireEditing()
        _uiState.update { it.copy(initialized = false) }
        runtimeStore.discardDraft(active.sessionId)
        cancelImageImports(active.sessionId)
        imageAssets.discardSession(active.sessionId)
        editing = null
        pendingLocationCardId = null
        cancelWeatherActionJobs()
        _weatherSettings.value = emptyMap()
        _uiState.update {
            it.copy(
                renderedLayout = it.formalLayout,
                runtimeStates = runtimeStore.states.value,
                route = HomeSidePanelRoute.Home,
                editing = false,
                initialized = true,
            )
        }
    }

    fun saveEditing() {
        if (inputBlocked) return
        cancelDrag?.invoke()
        val active = requireEditing()
        check(_uiState.value.imageImportingCardIds.isEmpty()) {
            "Side panel image imports must finish before saving"
        }
        val snapshot = runCatching(active.editor::committedLayout).getOrElse { failure ->
            WeLogger.w(TAG, "invalid side panel draft", failure)
            publishMessage(beautifyText(R.string.home_side_panel_save_failed))
            return
        }
        val oldAssetIds = _uiState.value.formalLayout.imageAssetIds()
        val expectedRaw = layoutBaselineRaw
        cancelWeatherActionJobs()
        savingSession = active.sessionId
        _uiState.update { it.copy(initialized = false) }
        savingJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val persisted = withContext(NonCancellable + Dispatchers.IO) {
                    runCatching {
                        val prepared = imageAssets.prepareCommit(active.sessionId, oldAssetIds,
                            snapshot.imageAssetIds()).getOrThrow()
                        try {
                            layoutStore.saveIfUnchanged(snapshot, expectedRaw).getOrThrow()
                        } catch (failure: Throwable) {
                            runCatching { imageAssets.rollbackCommit(prepared) }.onFailure {
                                WeLogger.w(TAG, "failed to roll back side panel images", it)
                            }
                            throw failure
                        }
                        // Durable success owns the new images even if the host closes meanwhile.
                        runCatching { imageAssets.finalizeCommit(prepared) }.onFailure {
                            WeLogger.w(TAG, "failed to finalize side panel image assets", it)
                        }
                        HomeSidePanelLayoutCodec.encode(snapshot)
                    }
                }
                if (closed) return@launch
                val failure = persisted.exceptionOrNull()
                if (failure != null) {
                    WeLogger.w(TAG, "failed to save side panel layout", failure)
                    _uiState.update { it.copy(initialized = true) }
                    publishMessage(beautifyText(R.string.home_side_panel_save_failed))
                    return@launch
                }
                runCatching { runtimeStore.promoteDraft(active.sessionId, snapshot) }.onFailure {
                    WeLogger.w(TAG, "failed to promote side panel runtime", it)
                    runtimeStore.recoverCommittedLayout(active.sessionId, snapshot)
                }
                layoutBaselineRaw = persisted.getOrThrow()
                editing = null
                pendingLocationCardId = null
                _weatherSettings.value = emptyMap()
                _uiState.update {
                    it.copy(formalLayout = snapshot, renderedLayout = snapshot,
                        runtimeStates = runtimeStore.states.value, route = HomeSidePanelRoute.Home,
                        editing = false, initialized = true, imageImportingCardIds = emptySet())
                }
            } finally {
                try {
                    if (closed) withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { imageAssets.discardSession(active.sessionId) }.onFailure {
                            WeLogger.w(TAG, "failed to release closed side panel save session", it)
                        }
                    }
                } finally {
                    savingSession = null
                    savingJob = null
                }
            }
        }
    }

    fun openAddCard() {
        if (inputBlocked) return
        cancelDrag?.invoke()
        requireEditing()
        setRoute(HomeSidePanelRoute.AddCard)
    }

    fun addCard(type: HomeSidePanelCardType) {
        mutateDraft { addCard(type) }
        setRoute(HomeSidePanelRoute.EditHome)
    }

    fun emitAddCardCandidate(
        type: HomeSidePanelCardType,
        pointer: HomeSidePanelCandidatePointer,
    ) {
        if (inputBlocked) return
        requireEditing()
        _addCandidates.tryEmit(HomeSidePanelAddCandidate.Card(type, pointer))
    }

    fun openEditHomeForDrag() {
        if (inputBlocked) return
        requireEditing()
        setRoute(HomeSidePanelRoute.EditHome)
    }

    fun commitDrag(commit: HomeSidePanelDragCommit) {
        mutateDraft { applyHomeSidePanelDragCommit(commit) }
    }

    fun setDragCancellation(cancel: (() -> Unit)?) {
        cancelDrag = cancel
    }

    fun removeCard(cardId: String) {
        if (inputBlocked) return
        editing?.let { cancelImageImports(it.sessionId, cardId) }
        weatherActionJobs.remove(cardId)?.cancel()
        if (pendingLocationCardId == cardId) pendingLocationCardId = null
        _weatherSettings.update { it - cardId }
        mutateDraft { removeCard(cardId) }
    }

    @Suppress("DEPRECATION")
    fun selectImage(cardId: String) {
        if (inputBlocked) return
        val active = requireEditing()
        requireDraftImageCard(cardId)
        if (!hostActive || pendingImagePickers.isNotEmpty() || cardId in _uiState.value.imageImportingCardIds) return
        val sessionId = active.sessionId
        val token = UUID.randomUUID().toString()
        imageImports[token] = ActiveImageImport(token, sessionId, cardId)
        refreshImageImportingCards()
        val requestCode = 0x6b00 + (nextPicker.getAndIncrement() and 0xff)
        pendingImagePickers[requestCode] = token
        runCatching {
            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                type = "image/*"
            }, requestCode)
        }.onFailure { failure ->
            pendingImagePickers.remove(requestCode)
            completeImageImport(token)
            WeLogger.w(TAG, "failed to open side panel image picker", failure)
            publishMessage(beautifyText(R.string.home_side_panel_image_import_failed))
        }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        val token = pendingImagePickers.remove(requestCode) ?: return false
        val request = imageImports[token] ?: return true
        val uri = data?.data
        if (resultCode != Activity.RESULT_OK || uri == null) {
            completeImageImport(token)
            return true
        }
        val job = scope.launch {
                        try {
                            val result = imageAssets.importDraft(request.sessionId) {
                                activity.contentResolver.openInputStream(uri)
                                    ?: throw IllegalStateException("Failed to open selected image")
                            }
                            val current = editing
                            val currentCardExists = current?.sessionId == request.sessionId &&
                                current.editor.draft.cards.any {
                                    it.id == request.cardId && it is ImageCardConfig
                                }
                            if (currentCardExists) {
                                when (result) {
                                    is HomeSidePanelImageImportResult.Success -> mutateImageDraft {
                                        updateImage(request.cardId) {
                                            it.copy(
                                                imageAssetId = result.assetId,
                                                imageWidthPx = result.widthPx,
                                                imageHeightPx = result.heightPx,
                                            )
                                        }
                                    }

                                    HomeSidePanelImageImportResult.TooLarge -> publishMessage(
                                        beautifyText(R.string.home_side_panel_image_too_large),
                                    )

                                    HomeSidePanelImageImportResult.TooManyPixels -> publishMessage(
                                        beautifyText(R.string.home_side_panel_image_dimensions_too_large),
                                    )

                                    HomeSidePanelImageImportResult.UnsupportedAspectRatio -> publishMessage(
                                        beautifyText(R.string.home_side_panel_image_aspect_ratio_unsupported),
                                    )

                                    HomeSidePanelImageImportResult.InvalidImage -> publishMessage(
                                        beautifyText(R.string.home_side_panel_image_invalid),
                                    )

                                    is HomeSidePanelImageImportResult.Failure -> {
                                        WeLogger.w(TAG, "failed to import side panel image", result.error)
                                        publishMessage(beautifyText(R.string.home_side_panel_image_import_failed))
                                    }
                                }
                            } else if (result is HomeSidePanelImageImportResult.Success) {
                                imageAssets.deleteDraftAsset(request.sessionId, result.assetId)
                            }
                        } finally {
                            completeImageImport(token)
                        }
        }
        request.job = job
        return true
    }

    fun updateImageScaleMode(cardId: String, mode: HomeSidePanelImageScaleMode) {
        mutateImageDraft { updateImage(cardId) { it.copy(scaleMode = mode) } }
    }

    fun updateImageHeight(cardId: String, heightDp: Int) {
        mutateImageDraft { updateImage(cardId) { it.copy(heightDp = heightDp) } }
    }

    fun updateImageDimensions(cardId: String, widthPx: Int, heightPx: Int) {
        mutateImageDraft {
            updateImage(cardId) { it.copy(imageWidthPx = widthPx, imageHeightPx = heightPx) }
        }
    }

    fun imageFile(cardId: String): Path? {
        val card = renderedCard(cardId)
        require(card is ImageCardConfig) { "Card '$cardId' is ${card.type}; expected Image card" }
        val assetId = card.imageAssetId ?: return null
        return imageAssets.resolve(editing?.sessionId, assetId)
    }

    fun openAddAction(cardId: String) {
        if (inputBlocked) return
        requireDraftActionCard(cardId)
        setRoute(HomeSidePanelRoute.AddAction(cardId))
    }

    fun addAction(cardId: String, kind: HomeSidePanelActionKind) {
        mutateDraft { addAction(cardId, kind) }
        setRoute(HomeSidePanelRoute.EditHome)
    }

    fun emitAddActionCandidate(
        cardId: String,
        kind: HomeSidePanelActionKind,
        pointer: HomeSidePanelCandidatePointer,
    ) {
        if (inputBlocked) return
        requireDraftActionCard(cardId)
        _addCandidates.tryEmit(HomeSidePanelAddCandidate.Action(cardId, kind, pointer))
    }

    fun removeAction(cardId: String, actionId: String) {
        mutateDraft { removeAction(cardId, actionId) }
    }

    fun openDateTimeSettings(cardId: String) {
        if (inputBlocked) return
        requireDraftDateTimeCard(cardId)
        setRoute(HomeSidePanelRoute.DateTimeSettings(cardId))
    }

    fun updateDateTimeLunarCalendar(cardId: String, show: Boolean) {
        mutateDraft { updateDateTime(cardId) { it.copy(showLunarCalendar = show) } }
    }

    fun openWeatherSettings(cardId: String) {
        if (inputBlocked) return
        val card = requireDraftWeatherCard(cardId)
        _weatherSettings.update { current ->
            current + (cardId to (current[cardId] ?: WeatherSettingsUiState(selectedCity = card.city)))
        }
        setRoute(HomeSidePanelRoute.WeatherSettings(cardId))
    }

    fun updateWeatherCity(cardId: String, city: WeatherCity) {
        if (inputBlocked) return
        mutateDraft { updateWeather(cardId) { it.copy(city = city) } }
        updateWeatherSettings(
            cardId = cardId,
            selectedCity = city,
            searchResults = emptyList(),
        )
    }

    fun searchWeatherCities(cardId: String, query: String) {
        if (inputBlocked) return
        requireDraftWeatherCard(cardId)
        _weatherSettings.update { current ->
            current + (cardId to weatherSettingsFor(cardId).copy(searchQuery = query))
        }
        scope.launch {
            val results = weather.searchCities(query)
            if (_weatherSettings.value[cardId]?.searchQuery == query) {
                updateWeatherSettings(cardId, searchResults = results)
            }
        }
    }

    fun detectWeatherLocation(cardId: String) {
        if (!hostActive || inputBlocked) return
        requireDraftWeatherCard(cardId)
        if (weatherSettingsFor(cardId).actionInProgress) return
        pendingLocationCardId = cardId
        setWeatherSettingsProgress(cardId, true)
        replaceWeatherActionJob(cardId) {
            when (val resolution = location.resolve(activity)) {
                LocationResolution.NeedPermission -> activity.requestPermissions(
                    arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION),
                    HOME_SIDE_PANEL_LOCATION_REQUEST_CODE,
                )

                else -> applyLocationResolution(cardId, resolution)
            }
        }
    }

    fun readWeatherFromProfile(cardId: String) {
        if (!hostActive || inputBlocked) return
        requireDraftWeatherCard(cardId)
        if (weatherSettingsFor(cardId).actionInProgress) return
        replaceWeatherActionJob(cardId) {
            val result = try {
                profile.readWeatherCityFromProfile()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                WeLogger.w(TAG, "failed to read weather city from profile", failure)
                WeatherCityMatchResult.Error(WeatherCityMatchFailure.READ_ERROR)
            }
            when (result) {
                is WeatherCityMatchResult.Success -> {
                    updateWeatherCity(cardId, result.city)
                    setWeatherSettingsProgress(cardId, false)
                }

                is WeatherCityMatchResult.Error -> {
                    setWeatherSettingsProgress(cardId, false)
                    publishMessage(beautifyText(result.reason.messageRes))
                }
            }
        }
    }

    fun openWalletSettings(cardId: String) {
        if (inputBlocked) return
        requireDraftWalletCard(cardId)
        setRoute(HomeSidePanelRoute.WalletSettings(cardId))
    }

    fun updateWalletMask(cardId: String, hide: Boolean) {
        mutateDraft { updateWallet(cardId) { it.copy(hideBalanceByDefault = hide) } }
    }

    fun openHitokotoSettings(cardId: String) {
        if (inputBlocked) return
        requireDraftHitokotoCard(cardId)
        setRoute(HomeSidePanelRoute.HitokotoSettings(cardId))
    }

    fun updateHitokotoSettings(cardId: String, settings: HitokotoSettings) {
        if (inputBlocked) return
        val validationError = hitokoto.validate(settings)
        if (validationError != null) {
            publishMessage(validationError)
            return
        }
        mutateDraft { updateHitokoto(cardId) { it.copy(settings = settings) } }
        setRoute(HomeSidePanelRoute.EditHome)
    }

    fun closeCardSettings() {
        if (inputBlocked) return
        when (_uiState.value.route) {
            HomeSidePanelRoute.PanelSettings -> setRoute(HomeSidePanelRoute.Home)
            is HomeSidePanelRoute.DateTimeSettings,
            is HomeSidePanelRoute.WeatherSettings,
            is HomeSidePanelRoute.WalletSettings,
            is HomeSidePanelRoute.HitokotoSettings,
            HomeSidePanelRoute.AddCard,
            is HomeSidePanelRoute.AddAction,
            -> {
                requireEditing()
                setRoute(HomeSidePanelRoute.EditHome)
            }

            HomeSidePanelRoute.Home,
            HomeSidePanelRoute.EditHome,
            -> error("Route ${_uiState.value.route} is not a secondary settings route")
        }
    }

    fun consumeSettingsBack(): Boolean = if (inputBlocked) true else when (_uiState.value.route) {
        HomeSidePanelRoute.Home -> false
        HomeSidePanelRoute.PanelSettings -> {
            setRoute(HomeSidePanelRoute.Home)
            true
        }

        HomeSidePanelRoute.EditHome -> {
            discardEditing()
            true
        }

        is HomeSidePanelRoute.DateTimeSettings,
        is HomeSidePanelRoute.WeatherSettings,
        is HomeSidePanelRoute.WalletSettings,
        is HomeSidePanelRoute.HitokotoSettings,
        HomeSidePanelRoute.AddCard,
        is HomeSidePanelRoute.AddAction,
        -> {
            requireEditing()
            setRoute(HomeSidePanelRoute.EditHome)
            true
        }
    }

    fun refreshWeather(cardId: String) {
        val card = renderedCard(cardId)
        require(card is WeatherCardConfig) { "Card '$cardId' is ${card.type}; expected Weather card" }
        runtimeStore.refreshWeather(renderedNamespace(), card)
    }

    fun toggleWallet(cardId: String) {
        val card = renderedCard(cardId)
        require(card is WalletCardConfig) { "Card '$cardId' is ${card.type}; expected Wallet card" }
        runtimeStore.toggleWallet(renderedNamespace(), card)
    }

    fun refreshHitokoto(cardId: String) {
        val card = renderedCard(cardId)
        require(card is HitokotoCardConfig) { "Card '$cardId' is ${card.type}; expected Hitokoto card" }
        runtimeStore.refreshHitokoto(renderedNamespace(), card)
    }

    fun runtimeState(cardId: String): HomeSidePanelCardRuntimeState? =
        _uiState.value.runtimeStates[HomeSidePanelRuntimeKey(renderedNamespace(), cardId)]

    fun runAction(kind: HomeSidePanelActionKind) {
        if (inputBlocked) return
        actionExecutor.execute(kind)
    }

    fun openPaymentCode() {
        if (inputBlocked) return
        actionExecutor.openPaymentCode()
    }

    fun setShowToolbarProfile(show: Boolean) {
        if (inputBlocked) return
        HomeSidePanelPreferences.showToolbarProfile = show
        _uiState.update { it.copy(showToolbarProfile = show) }
    }

    fun setHideWeChatTitle(hide: Boolean) {
        if (inputBlocked) return
        HomeSidePanelPreferences.hideWeChatTitle = hide
        _uiState.update { it.copy(hideWeChatTitle = hide) }
    }

    fun openPersonalProfile() {
        if (inputBlocked) return
        closePanel { openPersonalProfileActivity() }
    }

    fun openStatusEditor() {
        if (inputBlocked) return
        closePanel { openStatusDestination() }
    }

    fun openStatusEditorFromToolbar() {
        if (inputBlocked) return
        openStatusDestination()
    }

    fun close() {
        if (closed) return
        closed = true
        hostActive = false
        try {
            runCatching { cancelDrag?.invoke() }.onFailure { WeLogger.w(TAG, "failed to cancel side-panel drag", it) }
            cancelDrag = null
            val active = editing
            active?.let {
                cancelImageImports(it.sessionId)
                runCatching { runtimeStore.discardDraft(it.sessionId) }.onFailure { failure ->
                    WeLogger.w(TAG, "failed to discard side-panel runtime session", failure)
                }
                if (savingSession != it.sessionId) {
                    runCatching { imageAssets.discardSession(it.sessionId) }.onFailure { failure ->
                        WeLogger.w(TAG, "failed to discard side-panel image session", failure)
                    }
                }
            }
            editing = null
            pendingImagePickers.clear()
            pendingLocationCardId = null
            cancelWeatherActionJobs()
        } finally {
            try {
                runtimeStore.close()
            } finally {
                scope.coroutineContext.cancel()
            }
        }
    }

    private fun resumePendingLocationDetection() {
        val cardId = pendingLocationCardId ?: return
        if (editing == null) {
            pendingLocationCardId = null
            return
        }
        if (location.hasCoarsePermission(activity)) {
            pendingLocationCardId = null
            setWeatherSettingsProgress(cardId, false)
            detectWeatherLocation(cardId)
        } else {
            pendingLocationCardId = null
            setWeatherSettingsProgress(cardId, false)
            publishMessage(beautifyText(R.string.home_side_panel_location_permission_denied))
        }
    }

    private suspend fun applyLocationResolution(cardId: String, resolution: LocationResolution) {
        pendingLocationCardId = null
        when (resolution) {
            is LocationResolution.Success -> {
                updateWeatherCity(cardId, resolution.city)
                setWeatherSettingsProgress(cardId, false)
            }

            LocationResolution.NeedPermission -> Unit
            else -> {
                setWeatherSettingsProgress(cardId, false)
                publishMessage(locationResolutionMessage(resolution))
            }
        }
    }

    private fun weatherSettingsFor(cardId: String): WeatherSettingsUiState {
        val card = requireDraftWeatherCard(cardId)
        return _weatherSettings.value[cardId] ?: WeatherSettingsUiState(selectedCity = card.city)
    }

    private fun setWeatherSettingsProgress(cardId: String, progress: Boolean) {
        updateWeatherSettings(cardId, actionInProgress = progress)
    }

    private fun replaceWeatherActionJob(cardId: String, block: suspend () -> Unit) {
        val sessionId = requireEditing().sessionId
        weatherActionJobs.remove(cardId)?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                setWeatherSettingsProgress(cardId, true)
                block()
            } finally {
                if (weatherActionJobs[cardId] === currentCoroutineContext()[Job] &&
                    editing?.sessionId == sessionId &&
                    editing?.editor?.draft?.cards?.any { it.id == cardId && it is WeatherCardConfig } == true
                ) setWeatherSettingsProgress(cardId, false)
            }
        }
        weatherActionJobs[cardId] = job
        job.invokeOnCompletion { weatherActionJobs.remove(cardId, job) }
        job.start()
    }

    private fun cancelWeatherActionJobs() {
        weatherActionJobs.values.toList().forEach(Job::cancel)
        weatherActionJobs.clear()
        _weatherSettings.update { states -> states.mapValues { (_, state) -> state.copy(actionInProgress = false) } }
    }

    private fun cancelImageImports(sessionId: String, cardId: String? = null) {
        val matching = imageImports.values.filter {
            it.sessionId == sessionId && (cardId == null || it.cardId == cardId)
        }
        matching.forEach { request ->
            imageImports.remove(request.token)
            request.job?.cancel()
        }
        refreshImageImportingCards()
    }

    private fun completeImageImport(token: String) {
        if (imageImports.remove(token) != null) refreshImageImportingCards()
    }

    private fun refreshImageImportingCards() {
        val sessionId = editing?.sessionId
        val cardIds = if (sessionId == null) emptySet() else imageImports.values
            .filter { it.sessionId == sessionId }
            .mapTo(linkedSetOf(), ActiveImageImport::cardId)
        _uiState.update { it.copy(imageImportingCardIds = cardIds) }
    }

    private fun updateWeatherSettings(
        cardId: String,
        selectedCity: WeatherCity? = null,
        searchResults: List<WeatherCity>? = null,
        actionInProgress: Boolean? = null,
    ) {
        _weatherSettings.update { current ->
            val state = weatherSettingsFor(cardId)
            current + (cardId to state.copy(
                selectedCity = selectedCity ?: state.selectedCity,
                searchResults = searchResults ?: state.searchResults,
                actionInProgress = actionInProgress ?: state.actionInProgress,
            ))
        }
    }

    private inline fun mutateDraft(block: HomeSidePanelEditSession.() -> Unit) {
        if (inputBlocked) return
        val active = requireEditing()
        val old = active.editor.draft
        active.editor.block()
        val new = active.editor.draft
        _uiState.update { it.copy(initialized = false) }
        runtimeStore.reconcileDraft(active.sessionId, old, new)
        _uiState.update {
            it.copy(
                renderedLayout = new,
                runtimeStates = runtimeStore.states.value,
                initialized = true,
            )
        }
    }

    private inline fun mutateImageDraft(block: HomeSidePanelEditSession.() -> Unit) {
        if (inputBlocked) return
        val active = requireEditing()
        active.editor.block()
        _uiState.update { it.copy(renderedLayout = active.editor.draft) }
    }

    private fun requireEditing(): ActiveEditing = checkNotNull(editing) {
        "No HomeSidePanel edit session is active"
    }

    private fun requireDraftWeatherCard(cardId: String): WeatherCardConfig {
        val card = requireDraftCard(cardId)
        require(card is WeatherCardConfig) { "Card '$cardId' is ${card.type}; expected Weather card" }
        return card
    }

    private fun requireDraftDateTimeCard(cardId: String): DateTimeCardConfig {
        val card = requireDraftCard(cardId)
        require(card is DateTimeCardConfig) {
            "Card '$cardId' is ${card.type}; expected Date & time card"
        }
        return card
    }

    private fun requireDraftWalletCard(cardId: String): WalletCardConfig {
        val card = requireDraftCard(cardId)
        require(card is WalletCardConfig) { "Card '$cardId' is ${card.type}; expected Wallet card" }
        return card
    }

    private fun requireDraftHitokotoCard(cardId: String): HitokotoCardConfig {
        val card = requireDraftCard(cardId)
        require(card is HitokotoCardConfig) { "Card '$cardId' is ${card.type}; expected Hitokoto card" }
        return card
    }

    private fun requireDraftImageCard(cardId: String): ImageCardConfig {
        val card = requireDraftCard(cardId)
        require(card is ImageCardConfig) { "Card '$cardId' is ${card.type}; expected Image card" }
        return card
    }

    private fun requireDraftActionCard(cardId: String): HomeSidePanelCardConfig {
        val card = requireDraftCard(cardId)
        require(card is HorizontalActionsCardConfig || card is VerticalActionsCardConfig) {
            "Card '$cardId' is ${card.type}; expected an action card"
        }
        return card
    }

    private fun requireDraftCard(cardId: String): HomeSidePanelCardConfig =
        requireEditing().editor.draft.cards.firstOrNull { it.id == cardId }
            ?: throw IllegalArgumentException("Card '$cardId' does not exist in the draft layout")

    private fun renderedCard(cardId: String): HomeSidePanelCardConfig =
        _uiState.value.renderedLayout.cards.firstOrNull { it.id == cardId }
            ?: throw IllegalArgumentException("Card '$cardId' does not exist in the rendered layout")

    private fun renderedNamespace(): HomeSidePanelRuntimeNamespace = editing?.let {
        HomeSidePanelRuntimeNamespace.Draft(it.sessionId)
    } ?: HomeSidePanelRuntimeNamespace.Live

    private fun setRoute(route: HomeSidePanelRoute) {
        if (inputBlocked) return
        _uiState.update { it.copy(route = route) }
    }

    private suspend fun loadIdentity() {
        repeat(2) { attempt ->
            val loadedProfile = try {
                profile.loadIdentity()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            }
            // IO completion can be queued behind an account switch on the main thread.
            val currentId = runCatching(profile::currentAccountId).getOrDefault("")
            if (loadedProfile != null && loadedProfile.wxId == currentId) {
                _uiState.update { it.copy(profile = loadedProfile) }
                return
            }
            _uiState.update { state ->
                state.copy(profile = emptyProfile(currentId).let {
                    if (loadedProfile == null) it.copy(status = HomeSidePanelStatusUiState.Error) else it
                })
            }
            if (attempt == 0) delay(STATUS_SYNC_INTERVAL_MS)
        }
    }

    private fun scheduleStatusSync(
        baseline: StatusFingerprint?,
        waitForChange: Boolean,
        maxAttempts: Int,
    ) {
        statusSyncJob?.cancel()
        if (!hostActive) return
        clearChangedIdentity()
        statusSyncJob = scope.launch {
            synchronizeStatus(baseline, waitForChange, maxAttempts)
        }
    }

    private fun scheduleIdentitySync(
        waitForChange: Boolean,
        maxAttempts: Int,
    ) {
        val baseline = statusFingerprint(_uiState.value.profile.status)
        statusSyncJob?.cancel()
        if (!hostActive) return
        clearChangedIdentity()
        statusSyncJob = scope.launch {
            loadIdentity()
            val loadedStatus = _uiState.value.profile.status
            if (statusSyncSatisfied(loadedStatus, baseline, waitForChange)) return@launch
            synchronizeStatus(
                baseline = baseline,
                waitForChange = waitForChange,
                maxAttempts = maxAttempts - 1,
                delayFirst = true,
            )
        }
    }

    private suspend fun synchronizeStatus(
        baseline: StatusFingerprint?,
        waitForChange: Boolean,
        maxAttempts: Int,
        delayFirst: Boolean = false,
    ) {
        repeat(maxAttempts) { attempt ->
            if (delayFirst || attempt > 0) delay(STATUS_SYNC_INTERVAL_MS)
            clearChangedIdentity()
            val expectedId = _uiState.value.profile.wxId
            val status = profile.refreshStatus()
            val currentId = runCatching(profile::currentAccountId).getOrDefault("")
            _uiState.update { state ->
                state.copy(profile = if (currentId == expectedId && state.profile.wxId == currentId) {
                    state.profile.copy(status = status)
                } else emptyProfile(currentId))
            }
            if (statusSyncSatisfied(status, baseline, waitForChange)) return
        }
    }

    private fun clearChangedIdentity() {
        val currentId = runCatching(profile::currentAccountId).getOrDefault("")
        _uiState.update { state ->
            if (state.profile.wxId == currentId) state else state.copy(profile = emptyProfile(currentId))
        }
    }

    private fun emptyProfile(wxId: String) = HomeSidePanelProfile(
        wxId = wxId, nickname = "", avatarUrl = "",
        status = if (wxId.isBlank()) HomeSidePanelStatusUiState.Error else HomeSidePanelStatusUiState.Loading,
    )

    private fun statusSyncSatisfied(
        status: HomeSidePanelStatusUiState,
        baseline: StatusFingerprint?,
        waitForChange: Boolean,
    ): Boolean = isSettledStatus(status) &&
        (!waitForChange || statusFingerprint(status) != baseline)

    private fun isSettledStatus(status: HomeSidePanelStatusUiState): Boolean = when (status) {
        HomeSidePanelStatusUiState.Loading -> false
        is HomeSidePanelStatusUiState.Ready -> status.status.description.isNotBlank()
        HomeSidePanelStatusUiState.NoStatus,
        HomeSidePanelStatusUiState.Error,
        -> true
    }

    private fun statusFingerprint(status: HomeSidePanelStatusUiState): StatusFingerprint = when (status) {
        HomeSidePanelStatusUiState.Loading -> StatusFingerprint.Loading
        HomeSidePanelStatusUiState.NoStatus -> StatusFingerprint.NoStatus
        HomeSidePanelStatusUiState.Error -> StatusFingerprint.Error
        is HomeSidePanelStatusUiState.Ready -> StatusFingerprint.Ready(
            statusId = status.status.statusId,
            description = status.status.description,
            iconId = status.status.iconId,
            userText = status.status.userText,
        )
    }

    private fun publishMessage(message: String) {
        _messages.tryEmit(message)
    }

    private fun publishMessage(message: BeautifyText) {
        publishMessage(activity.resolveBeautifyText(message))
    }

    private fun openPersonalProfileActivity() {
        val opened = HomeSidePanelPageLauncher.openPersonalProfile(activity)
        if (!opened) showToast(activity, activity.localizedBeautifyString(R.string.home_side_panel_open_profile_failed))
    }

    private fun openStatusDestination() {
        val baseline = statusFingerprint(_uiState.value.profile.status)
        val currentWxId = runCatching { profile.currentAccountId() }.getOrDefault("")
        if (WeTextStatusApi.openCurrentStatusActions(activity, currentWxId) || openStatusEditorActivity()) {
            scheduleStatusSync(
                baseline = baseline,
                waitForChange = true,
                maxAttempts = STATUS_ACTION_SYNC_ATTEMPTS,
            )
        }
    }

    private fun openStatusEditorActivity(): Boolean {
        val opened = HomeSidePanelPageLauncher.openStatus(activity)
        if (!opened) showToast(activity, activity.localizedBeautifyString(R.string.home_side_panel_open_status_failed))
        return opened
    }

    private companion object {
        const val TAG = "HomeSidePanelState"
        val nextPicker = AtomicInteger()
        const val STATUS_SYNC_INTERVAL_MS = 350L
        const val INITIAL_STATUS_SYNC_ATTEMPTS = 24
        const val PANEL_OPEN_STATUS_SYNC_ATTEMPTS = 8
        const val MANUAL_STATUS_SYNC_ATTEMPTS = 12
        const val RESUME_STATUS_SYNC_ATTEMPTS = 8
        const val STATUS_ACTION_SYNC_ATTEMPTS = 48
    }

    private sealed interface StatusFingerprint {
        data object Loading : StatusFingerprint
        data object NoStatus : StatusFingerprint
        data object Error : StatusFingerprint
        data class Ready(
            val statusId: String,
            val description: String,
            val iconId: String,
            val userText: String,
        ) : StatusFingerprint
    }
}

const val HOME_SIDE_PANEL_LOCATION_REQUEST_CODE = 0x574B
