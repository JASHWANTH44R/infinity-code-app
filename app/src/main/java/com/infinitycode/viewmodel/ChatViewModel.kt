package com.infinitycode.viewmodel

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.announcements.AnnouncementRefreshSignal
import com.infinitycode.announcements.AnnouncementRepository
import com.infinitycode.announcements.AnnouncementUiState
import com.infinitycode.automation.AutomationRuntimeBridge
import com.infinitycode.data.ActiveModelTarget
import com.infinitycode.data.ChatHistoryFilter
import com.infinitycode.data.ChatRepository
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.ProviderInput
import com.infinitycode.data.ProviderRepository
import com.infinitycode.data.db.ChatSessionEntity
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.MessageRole
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.OpenCodeSessionLookup
import com.infinitycode.engine.OpenCodeStreamEvent
import com.infinitycode.engine.ProotRunner
import com.infinitycode.floatingchat.FloatingChatBridge
import com.infinitycode.floatingchat.FloatingChatCommandHandler
import com.infinitycode.floatingchat.FloatingChatSnapshot
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.service.EnvironmentCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import com.infinitycode.data.checkpoint.CheckpointMeta
import com.infinitycode.data.checkpoint.ProjectCheckpointManager
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Stall-watchdog policy for a chat turn. While a turn waits on the model itself (no tool
 * running, nothing waiting for the user), a long silence means the provider never answered
 * and OpenCode would wait forever. Thresholds follow AntiGem's OpenCode backend: show a
 * "waiting" notice after 20s of silence, interrupt and fail the turn after 90s; give up
 * after [MAX_RETRIES] provider retries instead of retrying indefinitely.
 */
internal object StallWatchdogPolicy {
    const val NOTICE_MS = 20_000L
    const val LIMIT_MS = 90_000L
    const val MAX_RETRIES = 3

    enum class Verdict { NONE, NOTICE, TIMEOUT }

    fun decide(quietMs: Long, waitingOnModel: Boolean, limitMs: Long = LIMIT_MS): Verdict = when {
        !waitingOnModel || limitMs <= 0L -> Verdict.NONE
        quietMs >= limitMs -> Verdict.TIMEOUT
        quietMs >= minOf(NOTICE_MS, limitMs / 2) -> Verdict.NOTICE
        else -> Verdict.NONE
    }

    fun isRetryLabel(label: String): Boolean =
        label.startsWith("Retrying") || label.startsWith("Provider asked to retry")
}

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val db = InfinityDatabase.getInstance(application)
    private val chatRepo = ChatRepository(db.chatDao())
    private val providerRepo = ProviderRepository(db.providerDao())
    private val prefsRepo = InstallPreferencesRepository(application)
    private val openCodeClient = OpenCodeClient()
    private val modelCatalogRepo = ModelCatalogRepository(db.modelCatalogDao(), openCodeClient)
    private val prootRunner = ProotRunner(application)
    private val checkpointManager = ProjectCheckpointManager(application, prootRunner)
    private val announcementRepo = AnnouncementRepository(
        announcementDao = db.announcementDao(),
        prefsRepo = prefsRepo,
    )

    val announcementUiState: StateFlow<AnnouncementUiState> = announcementRepo.uiState

    private val _activeChatId = MutableStateFlow<String?>(null)
    private val _chatUiState = MutableStateFlow(ChatScreenUiState())
    val chatUiState: StateFlow<ChatScreenUiState> = _chatUiState.asStateFlow()

    private val _providerUiState = MutableStateFlow(ProviderUiState())
    val providerUiState: StateFlow<ProviderUiState> = _providerUiState.asStateFlow()

    private val _modelCatalogUiState = MutableStateFlow(ModelCatalogUiState())
    val modelCatalogUiState: StateFlow<ModelCatalogUiState> = _modelCatalogUiState.asStateFlow()

    private val _historyFilter = MutableStateFlow(ChatHistoryFilter.ALL)
    private val _searchQuery = MutableStateFlow("")
    private val _selectedProjectFilter = MutableStateFlow<String?>(null)
    private val _historyError = MutableStateFlow<String?>(null)
    private val _historyReloadNonce = MutableStateFlow(0)

    private var activeStreamJob: Job? = null
    private var olderMessages: List<com.infinitycode.data.db.ChatMessageEntity> = emptyList()
    private var olderMessagesChatId: String? = null
    private var hasOlderKnown = false

    @Volatile
    private var loadingOlder = false

    /** Loads the next older page of messages into the chat window (AntiGem-style paging). */
    fun loadOlderMessages() {
        val chatId = _activeChatId.value ?: return
        if (loadingOlder) return
        val oldest = _chatUiState.value.messages.firstOrNull() ?: return
        loadingOlder = true
        viewModelScope.launch(Dispatchers.IO) {
            val page = chatRepo.getOlderMessages(chatId, oldest.createdAtMs, MESSAGE_WINDOW)
            withContext(Dispatchers.Main) {
                loadingOlder = false
                if (_activeChatId.value != chatId) return@withContext
                hasOlderKnown = page.size >= MESSAGE_WINDOW
                if (page.isNotEmpty()) {
                    olderMessages = (page + olderMessages).distinctBy { it.id }.sortedBy { it.createdAtMs }
                }
                _chatUiState.update { state ->
                    val merged = (olderMessages + state.messages).distinctBy { it.id }.sortedBy { it.createdAtMs }
                    state.copy(
                        messages = merged,
                        hasOlderMessages = hasOlderKnown,
                        sessionUsage = computeSessionUsage(merged, state.activeModelContextWindow),
                    )
                }
            }
        }
    }
    private var lastFailedPromptText: String? = null
    private var lastFailedAttachments: List<ComposerAttachment> = emptyList()
    private var restoredActiveChatOnce = false
    private var activeProjectDirectory: String? = null
    private var activeProjectId: String? = null
    private var wasServerAliveForCatalog = false
    private var registeredNetworkCallback: ConnectivityManager.NetworkCallback? = null

    private val providerSyncDelegate: ChatProviderSyncDelegate = ChatProviderSyncDelegate(
        application = application,
        providerRepo = providerRepo,
        prefsRepo = prefsRepo,
        openCodeClient = openCodeClient,
        modelCatalogRepo = modelCatalogRepo,
        prootRunner = prootRunner,
        providerUiState = _providerUiState,
        chatUiState = _chatUiState,
        modelCatalogUiState = _modelCatalogUiState,
        recomputeActiveModelBadge = { catalogDelegate.recomputeActiveModelBadge() },
        refreshModelCatalog = ::refreshModelCatalog,
    )

    private val catalogDelegate: ChatModelCatalogDelegate = ChatModelCatalogDelegate(
        chatRepo = chatRepo,
        providerRepo = providerRepo,
        prefsRepo = prefsRepo,
        openCodeClient = openCodeClient,
        modelCatalogRepo = modelCatalogRepo,
        prootRunner = prootRunner,
        chatUiState = _chatUiState,
        providerUiState = _providerUiState,
        modelCatalogUiState = _modelCatalogUiState,
        refreshConnectivity = ::refreshConnectivity,
        syncProviderToOpenCode = { provider, password ->
            providerSyncDelegate.syncProviderToOpenCode(provider, password)
        },
    )

    val historyUiState: StateFlow<HistoryScreenUiState> = combine(
        _historyFilter,
        _searchQuery.debounce(200L),
        _selectedProjectFilter,
        _historyReloadNonce,
    ) { filter, query, project, _ ->
        Triple(filter, query, project)
    }.flatMapLatest { (filter, debouncedQuery, project) ->
        combine(
            chatRepo.observeHistory(filter, debouncedQuery, project)
                .catch { t ->
                    _historyError.value = t.message ?: "Failed to load chat history."
                    emit(emptyList())
                },
            chatRepo.observeDistinctProjects().catch { emit(emptyList()) },
            _searchQuery,
            _historyError,
            _chatUiState.map { it.runningChatIds },
        ) { hits, projects, liveQuery, err, runningIds ->
            HistoryScreenUiState(
                filter = filter,
                searchQuery = liveQuery,
                selectedProjectFilter = project,
                distinctProjects = projects,
                items = hits,
                isLoading = false,
                errorMessage = err,
                runningChatIds = runningIds,
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HistoryScreenUiState(isLoading = true),
    )

    init {
        refreshConnectivity()
        announcementRepo.bindPreferences(viewModelScope)
        viewModelScope.launch(Dispatchers.IO) {
            prefsRepo.ensureBundledAgentsSeeded()
        }
        // Fetch public announcements on app launch and every few hours (4h).
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                refreshConnectivity()
                announcementRepo.refreshAnnouncements(force = false)
                delay(AnnouncementRepository.REFRESH_INTERVAL_MS)
            }
        }
        // Immediately re-fetch public notices when an active foreground push notification arrives.
        viewModelScope.launch(Dispatchers.IO) {
            AnnouncementRefreshSignal.events.collect {
                refreshConnectivity()
                announcementRepo.refreshAnnouncements(force = true)
            }
        }
        // Automatically re-fetch announcements when connectivity transitions back online (e.g. disabling Airplane mode).
        registerAnnouncementConnectivityCallback()

        // Observe cached/live OpenCode catalog models and per-project overrides from Room.
        viewModelScope.launch {
            combine(
                modelCatalogRepo.catalogModelsFlow,
                modelCatalogRepo.projectOverridesFlow,
            ) { models, overrides -> models to overrides }.collect { (models, overrides) ->
                _modelCatalogUiState.update { state ->
                    state.copy(
                        models = models,
                        projectOverrides = overrides,
                        isShowingCached = models.isNotEmpty() && state.lastRefreshedAtMs == 0L,
                        emptyReason = if (models.isEmpty()) {
                            val h = EnvironmentCoordinator.runtimeHealthFlow.value
                            ModelCatalogRepository.emptyCatalogReason(
                                isOnline = _chatUiState.value.isOnline,
                                lifecyclePhase = h.lifecyclePhase,
                                isServerAlive = h.isServerAlive,
                                lastCatalogError = state.catalogError,
                                isRefreshing = state.isRefreshing,
                            )
                        } else null,
                    )
                }
                recomputeActiveModelBadge()
            }
        }

        // Auto-sync any pending providers (with backoff) and refresh OpenCode models whenever OpenCode becomes healthy!
        viewModelScope.launch {
            EnvironmentCoordinator.runtimeHealthFlow.collect { health ->
                val becameAlive = health.isServerAlive && !wasServerAliveForCatalog
                wasServerAliveForCatalog = health.isServerAlive
                if (becameAlive) {
                    launch {
                        providerSyncDelegate.syncPendingProvidersWithBackoff()
                        refreshModelCatalog()
                        refreshSlashCommands()
                        probeWebSearchAvailability()
                    }
                } else if (_modelCatalogUiState.value.models.isEmpty()) {
                    _modelCatalogUiState.update { st ->
                        val nextReason = ModelCatalogRepository.emptyCatalogReason(
                            isOnline = _chatUiState.value.isOnline,
                            lifecyclePhase = health.lifecyclePhase,
                            isServerAlive = health.isServerAlive,
                            lastCatalogError = st.catalogError,
                            isRefreshing = st.isRefreshing,
                        )
                        if (nextReason == st.emptyReason) st else st.copy(emptyReason = nextReason)
                    }
                }
            }
        }

        // Observe saved providers and keep default selection synchronized.
        viewModelScope.launch {
            providerRepo.providersFlow.collect { list ->
                _providerUiState.update { it.copy(providers = list) }
                val currentSelected = _chatUiState.value.selectedProviderId
                val validSelected = list.firstOrNull { it.id == currentSelected }
                if (validSelected == null && _chatUiState.value.selectedCatalogModelId.isNullOrBlank()) {
                    val defaultId = list.firstOrNull { it.isDefault }?.id ?: list.firstOrNull()?.id
                    _chatUiState.update { it.copy(selectedProviderId = defaultId) }
                }
                recomputeActiveModelBadge()
            }
        }

        // Restore last active chat after app restart if one was saved in Room, and sync active project workspace root.
        viewModelScope.launch {
            combine(
                prefsRepo.stateFlow,
                db.projectDao().observeAll(),
            ) { prefs, projects -> prefs to projects }.collect { (prefs, projects) ->
                if (prefs.isLoaded) {
                    val activeProj = projects.firstOrNull { it.id == prefs.activeProjectId } ?: projects.firstOrNull()
                    activeProjectDirectory = activeProj?.linuxGuestPath
                    activeProjectId = activeProj?.id
                    _modelCatalogUiState.update {
                        it.copy(
                            activeProjectId = activeProj?.id,
                            activeProjectName = activeProj?.name,
                            defaultCatalogProviderId = prefs.defaultCatalogProviderId,
                            defaultCatalogModelId = prefs.defaultCatalogModelId,
                        )
                    }
                    if (_activeChatId.value.isNullOrBlank() && activeProj != null) {
                        _chatUiState.update { state ->
                            if (state.pendingProjectName.isNullOrBlank()) state.copy(pendingProjectName = activeProj.name) else state
                        }
                    }
                    if (!restoredActiveChatOnce) {
                        restoredActiveChatOnce = true
                        if (prefs.activeChatLocalId.isNotBlank()) {
                            val existing = chatRepo.getSession(prefs.activeChatLocalId)
                            if (existing != null && !existing.isArchived) {
                                openChat(existing.localId)
                            }
                        }
                    }
                    val persistedMode = ChatAgentMode.fromId(prefs.chatAgentModeId)
                    val persistedPolicy = ChatPermissionPolicy.fromId(prefs.chatPermissionPolicyId)
                    val validCustomAgentId = prefs.selectedCustomAgentId
                        .takeIf { id -> id.isNotBlank() && prefs.customAgents.any { it.id == id } }
                    _chatUiState.update { state ->
                        if (
                            state.agentMode == persistedMode &&
                            state.permissionPolicy == persistedPolicy &&
                            state.customAgents == prefs.customAgents &&
                            state.selectedCustomAgentId == validCustomAgentId
                        ) {
                            state
                        } else {
                            state.copy(
                                agentMode = persistedMode,
                                permissionPolicy = persistedPolicy,
                                customAgents = prefs.customAgents,
                                selectedCustomAgentId = validCustomAgentId,
                            )
                        }
                    }
                    recomputeActiveModelBadge()
                }
            }
        }

        // Observe active session metadata from Room.
        viewModelScope.launch {
            _activeChatId.flatMapLatest { localId ->
                if (localId.isNullOrBlank()) flowOf(null) else chatRepo.observeSession(localId)
            }.collect { session ->
                AutomationRuntimeBridge.setActiveChatScope(
                    chatLocalId = session?.localId,
                    automationEnabled = session?.automationEnabled == true,
                )
                _chatUiState.update { state ->
                    val switchedSession = state.activeSession?.localId != session?.localId
                    if (switchedSession) {
                        applySessionModelSelection(state, session)
                    } else {
                        state.copy(
                            activeSession = session,
                            selectedProviderId = session?.providerId ?: state.selectedProviderId,
                            selectedReasoningVariant = state.selectedReasoningVariant ?: session?.reasoningVariant,
                        )
                    }
                }
                recomputeActiveModelBadge()
            }
        }

        // Observe the latest window of messages for the active chat (AntiGem-style paging):
        // older pages loaded via loadOlderMessages() are merged in front of the window.
        viewModelScope.launch {
            _activeChatId.flatMapLatest { localId ->
                if (localId.isNullOrBlank()) {
                    flowOf(emptyList())
                } else {
                    chatRepo.observeLatestMessages(localId, MESSAGE_WINDOW)
                }
            }.collect { msgs ->
                val chatId = _activeChatId.value
                if (chatId != olderMessagesChatId) {
                    olderMessages = emptyList()
                    olderMessagesChatId = chatId
                    hasOlderKnown = msgs.size >= MESSAGE_WINDOW
                    refreshCheckpoints()
                }
                val windowStart = msgs.firstOrNull()?.createdAtMs ?: Long.MAX_VALUE
                val merged = (olderMessages.filter { it.createdAtMs < windowStart } + msgs)
                    .distinctBy { it.id }
                    .sortedBy { it.createdAtMs }
                _chatUiState.update { state ->
                    state.copy(
                        messages = merged,
                        hasOlderMessages = hasOlderKnown,
                        sessionUsage = computeSessionUsage(merged, state.activeModelContextWindow),
                    )
                }
            }
        }

        // Publish event-driven snapshots & command handler for the Floating Chat Bubble (zero idle polling).
        FloatingChatBridge.registerCommandHandler(
            object : FloatingChatCommandHandler {
                override fun sendFromFloatingBubble(prompt: String) {
                    sendMessageFromFloatingBubble(prompt)
                }

                override fun stopFromFloatingBubble() {
                    stopStreaming()
                }
            },
        )
        viewModelScope.launch {
            combine(
                _chatUiState,
                EnvironmentCoordinator.runtimeHealthFlow,
            ) { chatState, health ->
                FloatingChatSnapshot(
                    chatLocalId = chatState.activeSession?.localId ?: chatState.activeChatId,
                    title = chatState.activeSession?.title ?: "Infinity Code",
                    messages = chatState.messages,
                    isStreaming = chatState.isStreaming,
                    streamingText = chatState.streamingText,
                    streamingStatus = chatState.streamingStatus,
                    activeModelLabel = chatState.activeModelDisplayLabel.orEmpty(),
                    errorMessage = chatState.errorMessage,
                    isServerAlive = health.isServerAlive,
                )
            }.distinctUntilChanged().collect { snapshot ->
                FloatingChatBridge.publishSnapshot(snapshot)
                // A streaming chat counts as one live session in the service notification.
                EnvironmentCoordinator.updateChatWorking(snapshot.isStreaming)
            }
        }
        // "Exit" from the notification: stop any in-flight agent work.
        viewModelScope.launch {
            EnvironmentCoordinator.exitRequests.collect {
                if (_chatUiState.value.isStreaming) stopStreaming()
            }
        }
    }

    private fun recomputeActiveModelBadge() {
        catalogDelegate.recomputeActiveModelBadge()
    }

    /**
     * Restores per-chat provider, catalog model, and reasoning variant when switching to [session]
     * (via `openChat`, `forkChat`, or Room session restoration), preventing stale model overrides
     * from a previously viewed chat from leaking into the newly active chat.
     */
    private fun applySessionModelSelection(
        state: ChatScreenUiState,
        session: ChatSessionEntity?,
    ): ChatScreenUiState {
        if (session == null) {
            return state.copy(
                activeSession = null,
                selectedReasoningVariant = null,
            )
        }
        val rawProvider = session.providerId?.trim()?.ifBlank { null }
        val rawModel = session.modelId?.trim()?.ifBlank { null }
        val savedMatch = rawProvider?.let { pid ->
            _providerUiState.value.providers.firstOrNull {
                it.id == pid || it.openCodeProviderId.equals(pid, ignoreCase = true)
            }
        }
        val resolvedCatalogProviderId = if (rawModel != null) {
            savedMatch?.openCodeProviderId ?: rawProvider
        } else {
            null
        }
        return state.copy(
            activeSession = session,
            pendingProjectName = session.projectName ?: state.pendingProjectName,
            selectedProviderId = savedMatch?.id ?: rawProvider ?: state.selectedProviderId,
            selectedCatalogProviderId = resolvedCatalogProviderId,
            selectedCatalogModelId = if (resolvedCatalogProviderId != null) rawModel else null,
            selectedReasoningVariant = session.reasoningVariant,
        )
    }

    fun refreshModelCatalog() {
        viewModelScope.launch {
            catalogDelegate.refreshModelCatalog()
        }
    }

    fun selectCatalogModelForChat(providerId: String, modelId: String) {
        val matchingSaved = _providerUiState.value.providers.firstOrNull {
            it.openCodeProviderId.equals(providerId, ignoreCase = true)
        }
        _chatUiState.update {
            it.copy(
                selectedCatalogProviderId = providerId,
                selectedCatalogModelId = modelId,
                selectedProviderId = matchingSaved?.id,
                errorMessage = null,
            )
        }
        recomputeActiveModelBadge()
        val revalidatedVariant = _chatUiState.value.selectedReasoningVariant
        val activeSession = _chatUiState.value.activeSession
        viewModelScope.launch {
            if (activeSession != null && activeSession.reasoningVariant != revalidatedVariant) {
                chatRepo.setReasoningVariant(activeSession.localId, revalidatedVariant)
            }
            catalogDelegate.selectCatalogModelForActiveSession(providerId, modelId)
        }
    }

    fun setGlobalDefaultModel(providerId: String, modelId: String) {
        viewModelScope.launch {
            catalogDelegate.setGlobalDefaultModel(providerId, modelId)
        }
    }

    fun setProjectModelOverride(projectId: String, providerId: String, modelId: String, label: String) {
        viewModelScope.launch {
            catalogDelegate.setProjectModelOverride(projectId, providerId, modelId, label)
        }
    }

    fun clearProjectModelOverride(projectId: String) {
        viewModelScope.launch {
            catalogDelegate.clearProjectModelOverride(projectId)
        }
    }

    fun clearModelValidation() {
        _modelCatalogUiState.update { it.copy(validationResult = null) }
    }

    fun validateAndSaveTypedModel(providerId: String, modelId: String, applyToProjectId: String?) {
        viewModelScope.launch {
            catalogDelegate.validateAndSaveTypedModel(providerId, modelId, applyToProjectId)
        }
    }

    fun refreshConnectivity() {
        val online = runCatching {
            val ctx = getApplication<Application>()
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm == null) {
                true
            } else {
                val caps = cm.getNetworkCapabilities(cm.activeNetwork)
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            }
        }.getOrDefault(true)
        _chatUiState.update { it.copy(isOnline = online) }
        announcementRepo.setOnlineState(online)
    }

    fun refreshAnnouncements(force: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            refreshConnectivity()
            announcementRepo.refreshAnnouncements(force = force)
        }
    }

    fun dismissAnnouncementBanner(noticeId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            announcementRepo.dismissBannerNotice(noticeId)
        }
    }

    fun tickAnnouncementTimeWindow() {
        announcementRepo.tickTimeWindowCheck()
    }

    private fun registerAnnouncementConnectivityCallback() {
        runCatching {
            val ctx = getApplication<Application>()
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val wasOffline = !_chatUiState.value.isOnline
                    _chatUiState.update { it.copy(isOnline = true) }
                    announcementRepo.setOnlineState(true)
                    if (wasOffline) {
                        refreshAnnouncements(force = true)
                    }
                }

                override fun onLost(network: Network) {
                    refreshConnectivity()
                }
            }
            cm.registerDefaultNetworkCallback(callback)
            registeredNetworkCallback = callback
        }
    }

    override fun onCleared() {
        EnvironmentCoordinator.updateChatWorking(false)
        super.onCleared()
        val callback = registeredNetworkCallback
        registeredNetworkCallback = null
        if (callback != null) {
            runCatching {
                val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(callback)
            }
        }
    }

    fun updateComposerText(text: String) {
        _chatUiState.update { it.copy(composerText = text) }
    }

    fun appendVoiceTranscript(transcript: String) {
        val cleaned = transcript.trim()
        if (cleaned.isEmpty()) return
        _chatUiState.update { state ->
            val prefix = state.composerText.trimEnd()
            val combined = if (prefix.isEmpty()) cleaned else "$prefix $cleaned"
            state.copy(composerText = combined)
        }
    }

    fun setPendingProjectTag(projectName: String?) {
        val cleaned = projectName?.trim()?.ifBlank { null }
        _chatUiState.update { it.copy(pendingProjectName = cleaned) }
        val activeId = _activeChatId.value
        if (!activeId.isNullOrBlank()) {
            viewModelScope.launch {
                chatRepo.updateProject(activeId, cleaned, null)
            }
        }
    }

    fun selectProviderForChat(providerId: String) {
        _chatUiState.update {
            it.copy(
                selectedProviderId = providerId,
                selectedCatalogProviderId = null,
                selectedCatalogModelId = null,
                errorMessage = null,
            )
        }
        recomputeActiveModelBadge()
        val revalidatedVariant = _chatUiState.value.selectedReasoningVariant
        val activeSession = _chatUiState.value.activeSession
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val provider = providerRepo.getById(providerId) ?: return@runCatching
                prefsRepo.setDefaultCatalogModel(provider.openCodeProviderId, provider.modelId)
                if (activeSession != null) {
                    chatRepo.updateProviderAndModel(activeSession.localId, provider.id, provider.modelId)
                    if (activeSession.reasoningVariant != revalidatedVariant) {
                        chatRepo.setReasoningVariant(activeSession.localId, revalidatedVariant)
                    }
                    val remoteId = activeSession.openCodeSessionId
                    val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
                    if (!remoteId.isNullOrBlank() && health.isServerAlive) {
                        val password = prefsRepo.ensureServerPassword()
                        providerSyncDelegate.syncProviderToOpenCode(provider, password)
                        openCodeClient.switchSessionModel(
                            sessionId = remoteId,
                            openCodeProviderId = provider.openCodeProviderId,
                            modelId = provider.modelId,
                            port = health.port,
                            password = password,
                        )
                    }
                }
            }
        }
    }

    /**
     * Per-chat opt-in toggle ("Allow this chat to control my phone").
     * Strictly scoped to the active chat (default OFF, never global).
     */
    fun setActiveChatAutomationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            var session = _chatUiState.value.activeSession
            if (session == null) {
                if (!enabled) {
                    AutomationRuntimeBridge.setActiveChatScope(null, false)
                    return@launch
                }
                val target = resolveActiveModelTarget()
                session = chatRepo.createSession(
                    openCodeSessionId = null,
                    title = "New chat",
                    projectName = _chatUiState.value.pendingProjectName,
                    providerId = target?.savedProvider?.id ?: target?.openCodeProviderId,
                    modelId = target?.modelId,
                    reasoningVariant = _chatUiState.value.selectedReasoningVariant,
                )
                _activeChatId.value = session.localId
                prefsRepo.setActiveChatLocalId(session.localId)
            }
            chatRepo.setAutomationEnabled(session.localId, enabled)
            AutomationRuntimeBridge.setActiveChatScope(session.localId, enabled)
        }
    }

    fun addAttachment(uri: Uri) {
        val ctx = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "attachment"
            var size = 0L
            runCatching {
                ctx.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                        if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                    }
                }
            }
            val rawMime = ctx.contentResolver.getType(uri)
            val mime = when {
                !rawMime.isNullOrBlank() -> rawMime
                name.endsWith(".jpg", ignoreCase = true) || name.endsWith(".jpeg", ignoreCase = true) -> "image/jpeg"
                name.endsWith(".png", ignoreCase = true) -> "image/png"
                name.endsWith(".webp", ignoreCase = true) -> "image/webp"
                else -> "application/octet-stream"
            }
            val item = ComposerAttachment(
                uriString = uri.toString(),
                name = name,
                mimeType = mime,
                sizeBytes = size,
            )
            _chatUiState.update { state ->
                if (state.attachments.any { it.uriString == item.uriString }) state
                else state.copy(attachments = state.attachments + item, errorMessage = null)
            }
        }
    }

    fun removeAttachment(uriString: String) {
        _chatUiState.update { state ->
            state.copy(attachments = state.attachments.filterNot { it.uriString == uriString })
        }
    }

    fun setAgentMode(mode: ChatAgentMode) {
        if (mode == _chatUiState.value.agentMode) return
        _chatUiState.update { it.copy(agentMode = mode, selectedCustomAgentId = null) }
        viewModelScope.launch {
            prefsRepo.setChatAgentModeId(mode.id)
            prefsRepo.setSelectedCustomAgentId("")
            pushSessionPermissions(
                sessionId = _chatUiState.value.activeSession?.openCodeSessionId,
                mode = _chatUiState.value.permissionPolicy,
                agent = mode,
            )
        }
    }

    fun setPermissionPolicy(policy: ChatPermissionPolicy) {
        if (policy == _chatUiState.value.permissionPolicy) return
        _chatUiState.update { it.copy(permissionPolicy = policy) }
        viewModelScope.launch {
            prefsRepo.setChatPermissionPolicyId(policy.id)
            pushSessionPermissions(
                sessionId = _chatUiState.value.activeSession?.openCodeSessionId,
                mode = policy,
                agent = _chatUiState.value.agentMode,
            )
        }
    }

    /** Rules for the current mode/agent, or null for OpenCode rules (send nothing). */
    private fun currentSessionRules(): List<com.infinitycode.engine.OpenCodePermissionRule>? =
        OpenCodeSessionRules.rulesFor(_chatUiState.value.permissionPolicy, _chatUiState.value.agentMode)

    /**
     * Best-effort: sends the mode/agent rules to a live session. The mode is always stored locally
     * (the page and chip agree immediately) and is sent again when the next session starts; a
     * failure while OpenCode is starting or briefly unreachable is only logged, never shown as an
     * error, so changing the mode never blocks or alarms the user.
     */
    private suspend fun pushSessionPermissions(
        sessionId: String?,
        mode: ChatPermissionPolicy,
        agent: ChatAgentMode,
    ) {
        if (sessionId.isNullOrBlank()) return
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (!health.isServerAlive) return
        val result = withContext(Dispatchers.IO) {
            val password = runCatching { prefsRepo.ensureServerPassword() }.getOrDefault("")
            openCodeClient.updateSessionPermissions(
                sessionId = sessionId,
                permissions = OpenCodeSessionRules.rulesFor(mode, agent),
                port = health.port,
                password = password,
            )
        }
        result.onFailure { error ->
            EnvironmentCoordinator.appendLog(
                "PERMISSIONS",
                "Could not update session permissions (will apply to the next session): " +
                    "${error.message ?: error.javaClass.simpleName}",
                isError = false,
            )
        }
    }

    fun selectReasoningVariant(variant: String?) {
        val cleaned = variant?.trim()?.ifBlank { null }
        val allowed = _chatUiState.value.activeModelVariants
        val valid = cleaned?.let { v -> allowed.firstOrNull { it.equals(v, ignoreCase = true) } }
        _chatUiState.update { it.copy(selectedReasoningVariant = valid) }
        val activeId = _chatUiState.value.activeSession?.localId ?: _activeChatId.value
        if (!activeId.isNullOrBlank()) {
            viewModelScope.launch(Dispatchers.IO) {
                chatRepo.setReasoningVariant(activeId, valid)
            }
        }
    }

    fun deleteMessage(messageId: String) {
        val chatId = _activeChatId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            chatRepo.deleteMessage(chatId, messageId)
        }
    }

    fun buildChatExportMarkdown(): String {
        val state = _chatUiState.value
        val title = state.activeSession?.title?.ifBlank { "Infinity Code Chat" } ?: "Infinity Code Chat"
        return buildString {
            appendLine("# $title")
            appendLine()
            for (msg in state.messages) {
                val heading = if (msg.messageRole == MessageRole.USER) "User" else (msg.agentLabel ?: "Assistant")
                appendLine("## $heading")
                if (!msg.reasoningText.isNullOrBlank()) {
                    appendLine("<details><summary>Thought</summary>")
                    appendLine()
                    appendLine(msg.reasoningText)
                    appendLine("</details>")
                    appendLine()
                }
                appendLine(msg.content)
                appendLine()
            }
        }.trim()
    }

    fun refreshSlashCommands() {
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (!health.isServerAlive) {
            _chatUiState.update {
                it.copy(
                    isLoadingCommands = false,
                    commandsError = "OpenCode server is not running yet.",
                )
            }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _chatUiState.update { it.copy(isLoadingCommands = true, commandsError = null) }
            val password = runCatching { prefsRepo.ensureServerPassword() }.getOrDefault("")
            val res = openCodeClient.fetchCommands(port = health.port, password = password)
            res.onSuccess { cmds ->
                _chatUiState.update {
                    it.copy(
                        availableCommands = cmds,
                        isLoadingCommands = false,
                        commandsError = null,
                    )
                }
            }.onFailure { err ->
                _chatUiState.update {
                    it.copy(
                        isLoadingCommands = false,
                        commandsError = err.message ?: "Unable to fetch OpenCode commands.",
                    )
                }
            }
        }
    }

    private fun probeWebSearchAvailability() {
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (!health.isServerAlive) return
        viewModelScope.launch(Dispatchers.IO) {
            val password = runCatching { prefsRepo.ensureServerPassword() }.getOrDefault("")
            val supported = openCodeClient.probeWebSearchTool(port = health.port, password = password)
            _chatUiState.update { it.copy(hasWebSearchTool = supported) }
        }
    }

    fun executeSlashCommand(command: com.infinitycode.engine.OpenCodeCommand, arguments: String = "") {
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (!health.isServerAlive) {
            _chatUiState.update {
                it.copy(errorMessage = "Cannot run /${command.name}: OpenCode server is not ready.")
            }
            return
        }
        viewModelScope.launch {
            val password = runCatching { prefsRepo.ensureServerPassword() }.getOrDefault("")
            var remoteSessionId = _chatUiState.value.activeSession?.openCodeSessionId
            if (remoteSessionId.isNullOrBlank()) {
                val target = resolveActiveModelTarget()
                val created = openCodeClient.createSession(
                    title = "/${command.name}",
                    openCodeProviderId = target?.openCodeProviderId,
                    modelId = target?.modelId,
                    directory = activeProjectDirectory,
                    permissions = currentSessionRules(),
                    port = health.port,
                    password = password,
                )
                if (!created.success || created.sessionId == null) {
                    _chatUiState.update {
                        it.copy(errorMessage = created.error ?: "Failed creating session for /${command.name}.")
                    }
                    return@launch
                }
                val local = chatRepo.createSession(
                    openCodeSessionId = created.sessionId,
                    title = "/${command.name}",
                    projectName = _chatUiState.value.pendingProjectName,
                    providerId = target?.savedProvider?.id ?: target?.openCodeProviderId,
                    modelId = target?.modelId,
                    reasoningVariant = _chatUiState.value.selectedReasoningVariant,
                )
                _activeChatId.value = local.localId
                _chatUiState.update { it.copy(activeChatId = local.localId, activeSession = local) }
                prefsRepo.setActiveChatLocalId(local.localId)
                remoteSessionId = created.sessionId
            }

            val result = openCodeClient.runSessionCommand(
                sessionId = remoteSessionId,
                commandName = command.name,
                arguments = arguments,
                port = health.port,
                password = password,
            )
            result.onSuccess {
                _chatUiState.update { it.copy(errorMessage = null) }
            }.onFailure { err ->
                _chatUiState.update {
                    it.copy(
                        errorMessage = err.message ?: "Failed running /${command.name}.",
                        canRetryLastPrompt = false,
                    )
                }
            }
        }
    }

    fun selectCustomAgent(agentId: String?) {
        val cleanId = agentId?.trim()?.ifBlank { null }
        _chatUiState.update { it.copy(selectedCustomAgentId = cleanId) }
        viewModelScope.launch {
            prefsRepo.setSelectedCustomAgentId(cleanId.orEmpty())
        }
    }

    fun saveCustomAgent(agent: CustomAgentConfig, selectImmediately: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            val updatedList = prefsRepo.saveCustomAgent(agent)
            val savedEntry = updatedList.firstOrNull { it.id == agent.id }
                ?: updatedList.firstOrNull { it.name.equals(agent.name.trim(), ignoreCase = true) }
            val activeId = if (selectImmediately) {
                savedEntry?.id
            } else {
                _chatUiState.value.selectedCustomAgentId?.takeIf { id -> updatedList.any { it.id == id } }
            }
            if (selectImmediately && savedEntry != null) {
                prefsRepo.setSelectedCustomAgentId(savedEntry.id)
            }
            _chatUiState.update {
                it.copy(
                    customAgents = updatedList,
                    selectedCustomAgentId = activeId,
                )
            }
            syncCustomAgentsToOpenCode(updatedList)
        }
    }

    fun deleteCustomAgent(agentId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val updatedList = prefsRepo.deleteCustomAgent(agentId)
            val remainingSelected = _chatUiState.value.selectedCustomAgentId
                ?.takeIf { id -> id != agentId && updatedList.any { it.id == id } }
            _chatUiState.update {
                it.copy(
                    customAgents = updatedList,
                    selectedCustomAgentId = remainingSelected,
                )
            }
            syncCustomAgentsToOpenCode(updatedList)
        }
    }

    private suspend fun syncCustomAgentsToOpenCode(updatedAgents: List<CustomAgentConfig>) {
        val prefs = prefsRepo.getSnapshot()
        val rootfs = prootRunner.rootfsDir(prefs.selectedDistro)
        if (!rootfs.exists()) return
        openCodeClient.writeOpenCodeConfig(
            rootfsDir = rootfs,
            providers = providerRepo.getAll(),
            customAgents = updatedAgents,
        )
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (health.isServerAlive) {
            val password = prefsRepo.ensureServerPassword()
            openCodeClient.reloadConfig(port = health.port, password = password)
        }
    }

    fun reportUiError(message: String) {
        _chatUiState.update { it.copy(errorMessage = message, canRetryLastPrompt = false) }
    }

    /**
     * Starts a fresh chat view. If OpenCode is currently healthy, also eagerly prepares a real
     * OpenCode session when requested; otherwise clears to the Home empty composer and binds a
     * real OpenCode session on first message send.
     */
    fun startNewChat(eagerCreateRemoteSession: Boolean = false) {
        // A turn running in the previous chat keeps going in the background.
        _activeChatId.value = null
        lastFailedPromptText = null
        lastFailedAttachments = emptyList()
        _chatUiState.update { state ->
            state.copy(
                activeChatId = null,
                activeSession = null,
                messages = emptyList(),
                composerText = "",
                attachments = emptyList(),
                // isStreaming/streaming* intentionally untouched: a turn running in the
                // previous chat continues in the background and finishes into its history.
                selectedCatalogProviderId = null,
                selectedCatalogModelId = null,
                selectedReasoningVariant = null,
                sessionUsage = SessionUsageSummary(contextWindowTokens = state.activeModelContextWindow),
                errorMessage = null,
                canRetryLastPrompt = false,
                isSessionMissingOnServer = false,
                missingSessionMessage = null,
            )
        }
        recomputeActiveModelBadge()
        viewModelScope.launch {
            prefsRepo.setActiveChatLocalId("")
            if (eagerCreateRemoteSession) {
                val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
                if (health.isServerAlive) {
                    val provider = resolveSelectedProvider()
                    val password = prefsRepo.ensureServerPassword()
                    if (provider != null) {
                        providerSyncDelegate.syncProviderToOpenCode(provider, password)
                    }
                    val created = openCodeClient.createSession(
                        title = "New chat",
                        openCodeProviderId = provider?.openCodeProviderId,
                        modelId = provider?.modelId,
                        directory = activeProjectDirectory,
                        permissions = currentSessionRules(),
                        port = health.port,
                        password = password,
                    )
                    if (created.success && created.sessionId != null) {
                        val local = chatRepo.createSession(
                            openCodeSessionId = created.sessionId,
                            title = "New chat",
                            projectName = _chatUiState.value.pendingProjectName,
                            providerId = provider?.id,
                            modelId = provider?.modelId,
                        )
                        _activeChatId.value = local.localId
                        _chatUiState.update { it.copy(activeChatId = local.localId) }
                        prefsRepo.setActiveChatLocalId(local.localId)
                    }
                }
            }
        }
    }

    /**
     * Opens an existing chat from Room and checks whether its OpenCode server session still exists.
     * If missing (HTTP 404), surfaces a clear banner offering "Continue in a new session" while
     * preserving every previously saved Room message (never faking restored context).
     */
    fun openChat(localId: String) {
        // Switching chats must not kill a turn running in the previous chat: it keeps
        // streaming into its own session in the background (AntiGem-style per-chat turns).
        _activeChatId.value = localId
        _chatUiState.update {
            it.copy(
                activeChatId = localId,
                errorMessage = null,
                canRetryLastPrompt = false,
                isSessionMissingOnServer = false,
                missingSessionMessage = null,
                streamingText = "",
                streamingStatus = "",
            )
        }
        viewModelScope.launch {
            prefsRepo.setActiveChatLocalId(localId)
            val session = chatRepo.getSession(localId) ?: return@launch
            _chatUiState.update { state ->
                applySessionModelSelection(state, session)
            }
            recomputeActiveModelBadge()
            val remoteId = session.openCodeSessionId
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (remoteId.isNullOrBlank()) {
                _chatUiState.update {
                    it.copy(
                        isSessionMissingOnServer = true,
                        missingSessionMessage = "This chat does not have an active OpenCode session yet. Continue in a new session to keep messaging with your previous messages preserved.",
                    )
                }
                return@launch
            }
            if (!health.isServerAlive) return@launch

            val password = prefsRepo.ensureServerPassword()
            when (val lookup = openCodeClient.getSession(remoteId, port = health.port, password = password)) {
                is OpenCodeSessionLookup.Found -> {
                    _chatUiState.update {
                        it.copy(isSessionMissingOnServer = false, missingSessionMessage = null)
                    }
                    reconcileChatFromServer(session)
                    if (!_chatUiState.value.isStreaming) drainQueuedPrompt()
                }
                is OpenCodeSessionLookup.Missing -> {
                    _chatUiState.update {
                        it.copy(
                            isSessionMissingOnServer = true,
                            missingSessionMessage = "OpenCode session ($remoteId) is no longer on the local server. Your previous messages are preserved here — continue in a new session to send new messages.",
                        )
                    }
                }
                is OpenCodeSessionLookup.Unreachable -> {
                    // Server might be restarting or offline; do not falsely claim session is deleted.
                }
            }
        }
    }

    /**
     * Creates a fresh real OpenCode session and binds it to the current Room chat,
     * keeping all historical messages visible without fabricating restored server memory.
     */
    fun continueInNewSession() {
        val currentSession = _chatUiState.value.activeSession ?: return
        viewModelScope.launch {
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (!health.isServerAlive) {
                _chatUiState.update {
                    it.copy(errorMessage = "OpenCode server is stopped. Start it before creating a new session.")
                }
                return@launch
            }
            _chatUiState.update { it.copy(isCreatingSession = true, errorMessage = null) }
            val provider = resolveSelectedProvider()
            val password = prefsRepo.ensureServerPassword()
            if (provider != null) {
                providerSyncDelegate.syncProviderToOpenCode(provider, password)
            }
            val created = openCodeClient.createSession(
                title = currentSession.title,
                openCodeProviderId = provider?.openCodeProviderId,
                modelId = provider?.modelId,
                directory = activeProjectDirectory,
                permissions = currentSessionRules(),
                port = health.port,
                password = password,
            )
            if (created.success && created.sessionId != null) {
                chatRepo.updateOpenCodeSessionId(currentSession.localId, created.sessionId)
                _chatUiState.update {
                    it.copy(
                        isCreatingSession = false,
                        isSessionMissingOnServer = false,
                        missingSessionMessage = null,
                    )
                }
            } else {
                _chatUiState.update {
                    it.copy(
                        isCreatingSession = false,
                        errorMessage = created.error ?: "Failed to create a new OpenCode session.",
                    )
                }
            }
        }
    }

    fun sendMessage() {
        val prompt = _chatUiState.value.composerText.trim()
        val pendingAttachments = _chatUiState.value.attachments
        if (prompt.isEmpty() && pendingAttachments.isEmpty()) return
        if (_chatUiState.value.isStreaming) {
            enqueuePrompt(prompt, pendingAttachments)
            _chatUiState.update { it.copy(composerText = "", attachments = emptyList(), errorMessage = null) }
            return
        }
        dispatchPrompt(prompt, pendingAttachments, persistUserMessage = true, clearComposer = true)
    }

    fun sendMessageFromFloatingBubble(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return
        if (_chatUiState.value.isStreaming) {
            enqueuePrompt(prompt, emptyList())
            return
        }
        dispatchPrompt(prompt, emptyList(), persistUserMessage = true, clearComposer = false)
    }

    /** Queues a prompt typed while a turn is running; it is sent when the turn finishes. */
    private fun enqueuePrompt(text: String, attachments: List<ComposerAttachment>) {
        if (text.isBlank() && attachments.isEmpty()) return
        _chatUiState.update {
            it.copy(
                queuedPrompts = it.queuedPrompts + QueuedPrompt(text, attachments, chatLocalId = _activeChatId.value),
                errorMessage = null,
            )
        }
    }

    fun removeQueuedPrompt(index: Int) {
        _chatUiState.update { state ->
            if (index in state.queuedPrompts.indices) {
                state.copy(queuedPrompts = state.queuedPrompts.filterIndexed { i, _ -> i != index })
            } else {
                state
            }
        }
    }

    private fun drainQueuedPrompt() {
        val next = _chatUiState.value.queuedPrompts.firstOrNull() ?: return
        // Queued prompts belong to their chat: never dispatch one into a different chat.
        val targetChatId = next.chatLocalId
        if (targetChatId != null && targetChatId != _activeChatId.value) return
        _chatUiState.update { it.copy(queuedPrompts = it.queuedPrompts.drop(1)) }
        dispatchPrompt(next.text, next.attachments, persistUserMessage = true, clearComposer = false)
    }

    private fun dispatchPrompt(
        prompt: String,
        attachments: List<ComposerAttachment>,
        persistUserMessage: Boolean,
        clearComposer: Boolean,
    ) {
        refreshConnectivity()
        if (!_chatUiState.value.isOnline) {
            _chatUiState.update {
                it.copy(
                    errorMessage = "Device is offline. Reconnect to the internet so OpenCode can reach your AI provider.",
                    canRetryLastPrompt = false,
                )
            }
            return
        }

        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (!health.isServerAlive) {
            _chatUiState.update {
                it.copy(
                    errorMessage = "OpenCode is not ready yet (${health.lifecyclePhase.name.lowercase()}). Wait for startup or open OpenCode Manager to retry/repair.",
                    canRetryLastPrompt = false,
                )
            }
            return
        }

        viewModelScope.launch {
            val target = resolveActiveModelTarget()
            if (target == null) {
                _chatUiState.update {
                    it.copy(
                        errorMessage = "No model selected yet. Pick a free OpenCode model or connect an AI provider key.",
                        canRetryLastPrompt = false,
                    )
                }
                return@launch
            }

            _chatUiState.update { state ->
                state.copy(
                    composerText = if (clearComposer) "" else state.composerText,
                    attachments = if (clearComposer) emptyList() else state.attachments,
                    errorMessage = null,
                    canRetryLastPrompt = false,
                    isStreaming = true,
                    streamingText = "",
                    streamingReasoning = "",
                    reasoningStartedAtMs = null,
                    streamingStatus = "Connecting to OpenCode…",
                )
            }

            executeRealOpenCodeTurn(
                prompt = prompt,
                attachments = attachments,
                target = target,
                persistUserMessage = persistUserMessage,
            )
        }
    }

    fun retryLastFailedPrompt() {
        val prompt = lastFailedPromptText ?: return
        val atts = lastFailedAttachments
        if (_chatUiState.value.isStreaming) return
        viewModelScope.launch {
            val target = resolveActiveModelTarget() ?: return@launch
            _chatUiState.update {
                it.copy(
                    errorMessage = null,
                    canRetryLastPrompt = false,
                    isStreaming = true,
                    streamingText = "",
                    streamingStatus = "Retrying via OpenCode…",
                )
            }
            executeRealOpenCodeTurn(
                prompt = prompt,
                attachments = atts,
                target = target,
                persistUserMessage = false,
            )
        }
    }

    fun regenerateLastReply() {
        if (_chatUiState.value.isStreaming) return
        val msgs = _chatUiState.value.messages
        val lastUser = msgs.lastOrNull { it.messageRole == MessageRole.USER } ?: return
        val lastAssistant = msgs.lastOrNull { it.messageRole == MessageRole.ASSISTANT }

        viewModelScope.launch {
            val target = resolveActiveModelTarget()
            if (target == null) {
                _chatUiState.update { it.copy(errorMessage = "Select a model or configure a provider before regenerating.") }
                return@launch
            }
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (!health.isServerAlive) {
                _chatUiState.update { it.copy(errorMessage = "OpenCode server is not ready yet.") }
                return@launch
            }
            if (lastAssistant != null) {
                chatRepo.deleteMessage(lastAssistant.chatLocalId, lastAssistant.id)
            }
            _chatUiState.update {
                it.copy(
                    errorMessage = null,
                    canRetryLastPrompt = false,
                    isStreaming = true,
                    streamingText = "",
                    streamingStatus = "Regenerating reply…",
                )
            }
            executeRealOpenCodeTurn(
                prompt = lastUser.content,
                attachments = emptyList(),
                target = target,
                persistUserMessage = false,
            )
        }
    }

    /**
     * Regenerates the reply to the user prompt preceding [assistantLocalId]: that reply and
     * everything after it is removed locally and the prompt is sent again (mirrors
     * [regenerateLastReply], generalized to any assistant message).
     */
    fun regenerateFromMessage(assistantLocalId: String) {
        if (_chatUiState.value.isStreaming) return
        val msgs = _chatUiState.value.messages
        val idx = msgs.indexOfFirst { it.id == assistantLocalId }
        if (idx < 0) return
        val userMsg = msgs.take(idx).lastOrNull { it.messageRole == MessageRole.USER } ?: return
        val session = _chatUiState.value.activeSession ?: return

        viewModelScope.launch {
            val target = resolveActiveModelTarget()
            if (target == null) {
                _chatUiState.update { it.copy(errorMessage = "Select a model or configure a provider before regenerating.") }
                return@launch
            }
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (!health.isServerAlive) {
                _chatUiState.update { it.copy(errorMessage = "OpenCode server is not ready yet.") }
                return@launch
            }
            msgs.drop(idx).forEach { chatRepo.deleteMessage(session.localId, it.id) }
            _chatUiState.update {
                it.copy(
                    errorMessage = null,
                    canRetryLastPrompt = false,
                    isStreaming = true,
                    streamingText = "",
                    streamingStatus = "Regenerating reply…",
                )
            }
            executeRealOpenCodeTurn(
                prompt = userMsg.content,
                attachments = emptyList(),
                target = target,
                persistUserMessage = false,
            )
        }
    }

    /**
     * Starts editing [userLocalId]: that message and everything after it is removed locally
     * and its text is loaded into the composer for the user to send again.
     */
    fun editUserMessage(userLocalId: String) {
        if (_chatUiState.value.isStreaming) return
        val msgs = _chatUiState.value.messages
        val idx = msgs.indexOfFirst { it.id == userLocalId && it.messageRole == MessageRole.USER }
        if (idx < 0) return
        val session = _chatUiState.value.activeSession ?: return
        val original = msgs[idx]
        viewModelScope.launch {
            msgs.drop(idx).forEach { chatRepo.deleteMessage(session.localId, it.id) }
            _chatUiState.update {
                it.copy(
                    composerText = original.content,
                    attachments = emptyList(),
                    errorMessage = null,
                    canRetryLastPrompt = false,
                )
            }
        }
    }

    fun stopStreaming() {
        val session = _chatUiState.value.activeSession
        val turnChatId = _chatUiState.value.activeTurnChatId
        val stopTools = _chatUiState.value.activeToolCards
        val partialText = _chatUiState.value.streamingText
        val partialReasoning = _chatUiState.value.streamingReasoning
        val reasoningStart = _chatUiState.value.reasoningStartedAtMs
        activeStreamJob?.cancel()
        activeStreamJob = null

        if (_chatUiState.value.isStreaming) {
            _chatUiState.update { state ->
                state.copy(
                    isStreaming = false,
                    streamingText = "",
                    streamingReasoning = "",
                    reasoningStartedAtMs = null,
                    streamingStatus = "",
                    pendingPermission = null,
                    pendingForm = null,
                    // Only the stopped turn's queue is cleared; other chats keep theirs.
                    queuedPrompts = if (turnChatId != null) {
                        state.queuedPrompts.filter { it.chatLocalId != turnChatId }
                    } else {
                        state.queuedPrompts
                    },
                    activeToolCards = emptyList(),
                    activeTurnChatId = null,
                    runningChatIds = if (turnChatId != null) state.runningChatIds - turnChatId else state.runningChatIds,
                )
            }
            viewModelScope.launch {
                val targetChatId = turnChatId ?: session?.localId
                val remoteId = targetChatId?.let { chatRepo.getSession(it)?.openCodeSessionId }
                    ?: session?.openCodeSessionId
                val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
                if (!remoteId.isNullOrBlank() && health.isServerAlive) {
                    val password = prefsRepo.ensureServerPassword()
                    openCodeClient.interruptSession(remoteId, port = health.port, password = password)
                }
                // Persist tool-only turns too: a stopped turn with tool calls but no text
                // must leave its tool cards in history instead of vanishing entirely.
                if (targetChatId != null && (partialText.isNotBlank() || stopTools.isNotEmpty())) {
                    chatRepo.appendMessage(
                        chatLocalId = targetChatId,
                        role = MessageRole.ASSISTANT,
                        content = partialText.ifBlank { "Stopped." },
                        reasoningText = partialReasoning.takeIf { it.isNotBlank() },
                        reasoningDurationMs = reasoningStart?.let { (System.currentTimeMillis() - it).coerceAtLeast(1L) },
                        agentLabel = currentAgentHeaderLabel(),
                        toolsJson = serializeToolCards(stopTools.associateBy { it.id }),
                    )
                }
            }
        }
    }

    /**
     * Answers the permission the agent is paused on (`permission.asked`).
     * [decision] is `"once"`, `"always"`, or `"reject"` (see [OpenCodeClient.PERMISSION_DECISIONS]).
     * Without this reply the server never resumes the turn, so the chat would show
     * "Running …" forever. The pending prompt is cleared optimistically (double-tap safe)
     * and restored if the reply itself fails to reach the server.
     */
    fun replyToPendingPermission(decision: String) {
        if (decision !in OpenCodeClient.PERMISSION_DECISIONS) return
        val pending = _chatUiState.value.pendingPermission ?: return
        val remoteId = pending.sessionId.ifBlank {
            _chatUiState.value.activeSession?.openCodeSessionId.orEmpty()
        }
        if (remoteId.isBlank()) {
            _chatUiState.update { it.copy(pendingPermission = null, streamingStatus = "") }
            return
        }
        _chatUiState.update {
            it.copy(
                pendingPermission = null,
                streamingStatus = if (decision == "reject") "Permission denied…" else "Permission granted…",
            )
        }
        viewModelScope.launch {
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            val password = prefsRepo.ensureServerPassword()
            val result = openCodeClient.replyPermission(
                sessionId = remoteId,
                requestId = pending.requestId,
                decision = decision,
                message = if (decision == "reject") {
                    "Rejected by the user in Infinity Code. Continue without this action and explain the limitation."
                } else {
                    null
                },
                port = health.port,
                password = password,
            )
            result.onFailure { error ->
                _chatUiState.update { state ->
                    state.copy(
                        pendingPermission = pending,
                        streamingStatus = "Waiting for your approval…",
                        errorMessage = "Could not send permission reply: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /**
     * Submits answers for the form the agent is paused on (`form.created`). Cleared
     * optimistically and restored if the reply fails, like [replyToPendingPermission].
     */
    fun submitPendingForm(values: Map<String, FormAnswerValue>) {
        val form = _chatUiState.value.pendingForm ?: return
        _chatUiState.update { it.copy(pendingForm = null, streamingStatus = "Answer sent…") }
        viewModelScope.launch {
            val answer = JSONObject()
            values.forEach { (key, value) ->
                answer.put(
                    key,
                    when (value) {
                        is FormAnswerValue.Text -> value.value
                        is FormAnswerValue.Bool -> value.value
                        is FormAnswerValue.Number -> value.value
                        is FormAnswerValue.Integer -> value.value
                        is FormAnswerValue.Multi -> JSONArray(value.values)
                    },
                )
            }
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            val password = prefsRepo.ensureServerPassword()
            val result = openCodeClient.submitForm(
                sessionId = form.sessionId,
                formId = form.formId,
                answer = answer,
                port = health.port,
                password = password,
            )
            result.onFailure { error ->
                _chatUiState.update { state ->
                    state.copy(
                        pendingForm = form,
                        streamingStatus = "Waiting for your answer…",
                        errorMessage = "Could not send answer: ${error.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /** Cancels the pending form so the agent continues without an answer. */
    fun cancelPendingForm() {
        val form = _chatUiState.value.pendingForm ?: return
        _chatUiState.update { it.copy(pendingForm = null, streamingStatus = "Question cancelled…") }
        viewModelScope.launch {
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            val password = prefsRepo.ensureServerPassword()
            openCodeClient.cancelForm(
                sessionId = form.sessionId,
                formId = form.formId,
                port = health.port,
                password = password,
            )
        }
    }

    private val reconciledChatIds = mutableSetOf<String>()

    /**
     * Reconciles local history with the server-stored messages of [session] (once per chat
     * per process): replies that finished while the app was away or the stream dropped are
     * appended locally, mirroring AntiGem's reload-on-attach. Assistant messages only.
     */
    private suspend fun reconcileChatFromServer(session: ChatSessionEntity) {
        val remoteId = session.openCodeSessionId?.takeIf { it.isNotBlank() } ?: return
        if (!reconciledChatIds.add(session.localId)) return
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (!health.isServerAlive) {
            reconciledChatIds.remove(session.localId)
            return
        }
        val password = prefsRepo.ensureServerPassword()
        val serverMessages = openCodeClient.fetchSessionMessages(
            sessionId = remoteId,
            port = health.port,
            password = password,
        ).getOrNull() ?: return
        val knownIds = chatRepo.getMessages(session.localId).mapNotNull { it.openCodeMessageId }.toSet()
        serverMessages
            .filter { it.role == "assistant" && it.id !in knownIds && it.text.isNotBlank() }
            .forEach { msg ->
                chatRepo.appendMessage(
                    chatLocalId = session.localId,
                    role = MessageRole.ASSISTANT,
                    content = msg.text,
                    openCodeMessageId = msg.id,
                    reasoningText = msg.reasoning.takeIf { it.isNotBlank() },
                    agentLabel = currentAgentHeaderLabel(),
                )
            }
    }

    // ------------------------------------------------------------------ checkpoints

    private fun refreshCheckpoints() {
        val chatId = _activeChatId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val metas = checkpointManager.list(chatId)
            withContext(Dispatchers.Main) {
                if (_activeChatId.value == chatId) {
                    _chatUiState.update { state ->
                        state.copy(
                            checkpoints = metas.map { meta ->
                                CheckpointUiState(
                                    id = meta.id,
                                    createdAtMs = meta.createdAtMs,
                                    promptPreview = meta.promptPreview,
                                    isPreRestore = meta.isPreRestore,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    fun previewCheckpoint(checkpointId: String) {
        val chatId = _activeChatId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val meta = checkpointManager.list(chatId).firstOrNull { it.id == checkpointId }
            if (meta == null) {
                withContext(Dispatchers.Main) {
                    _chatUiState.update { it.copy(errorMessage = "Checkpoint no longer exists.") }
                }
                return@launch
            }
            val preview = checkpointManager.preview(prefsRepo.getSnapshot().selectedDistro, meta)
            withContext(Dispatchers.Main) {
                _chatUiState.update { state ->
                    state.copy(
                        checkpointPreview = CheckpointPreviewUiState(
                            checkpointId = preview.checkpointId,
                            modified = preview.modified,
                            deleted = preview.deleted,
                            recreated = preview.recreated,
                            warnings = preview.warnings,
                        ),
                    )
                }
            }
        }
    }

    fun dismissCheckpointPreview() {
        _chatUiState.update { it.copy(checkpointPreview = null) }
    }

    /**
     * Restores [checkpointId]: files are put back from the snapshot (a pre-restore
     * checkpoint is taken first, so the restore can itself be undone), and the local
     * chat is rewound to before that checkpoint's message.
     */
    fun restoreCheckpoint(checkpointId: String) {
        if (_chatUiState.value.isStreaming) return
        val chatId = _activeChatId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val meta = checkpointManager.list(chatId).firstOrNull { it.id == checkpointId }
            if (meta == null) {
                withContext(Dispatchers.Main) {
                    _chatUiState.update { it.copy(checkpointPreview = null, errorMessage = "Checkpoint no longer exists.") }
                }
                return@launch
            }
            val result = checkpointManager.restore(prefsRepo.getSnapshot().selectedDistro, meta)
            withContext(Dispatchers.Main) {
                result.onSuccess {
                    val userId = meta.userMessageId
                    if (userId != null) {
                        val msgs = _chatUiState.value.messages
                        val idx = msgs.indexOfFirst { it.id == userId }
                        if (idx >= 0) {
                            viewModelScope.launch(Dispatchers.IO) {
                                msgs.drop(idx).forEach { chatRepo.deleteMessage(chatId, it.id) }
                            }
                        }
                    }
                    _chatUiState.update { it.copy(checkpointPreview = null, errorMessage = null) }
                    refreshCheckpoints()
                }.onFailure { error ->
                    _chatUiState.update { state ->
                        state.copy(
                            checkpointPreview = null,
                            errorMessage = "Restore failed: ${error.message ?: "unknown error"}",
                        )
                    }
                }
            }
        }
    }

    fun deleteCheckpoint(checkpointId: String) {
        val chatId = _activeChatId.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val meta = checkpointManager.list(chatId).firstOrNull { it.id == checkpointId } ?: return@launch
            checkpointManager.delete(prefsRepo.getSnapshot().selectedDistro, meta)
            withContext(Dispatchers.Main) {
                _chatUiState.update { state ->
                    state.copy(
                        checkpoints = state.checkpoints.filterNot { it.id == checkpointId },
                        checkpointPreview = if (state.checkpointPreview?.checkpointId == checkpointId) null else state.checkpointPreview,
                    )
                }
            }
        }
    }

    private suspend fun executeRealOpenCodeTurn(
        prompt: String,
        attachments: List<ComposerAttachment>,
        target: ActiveModelTarget,
        persistUserMessage: Boolean,
    ) {
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        val password = prefsRepo.ensureServerPassword()

        // 1. If backed by a user-saved Room provider, sync config & encrypted credential to OpenCode.
        if (target.savedProvider != null) {
            val syncResult = providerSyncDelegate.syncProviderToOpenCode(target.savedProvider, password)
            if (syncResult.isFailure) {
                lastFailedPromptText = prompt
                lastFailedAttachments = attachments
                _chatUiState.update {
                    it.copy(
                        isStreaming = false,
                        streamingStatus = "",
                        errorMessage = syncResult.exceptionOrNull()?.message
                            ?: "Failed to configure provider in OpenCode.",
                        canRetryLastPrompt = true,
                    )
                }
                return
            }
        }

        // 2. Ensure a real OpenCode session exists and is linked to a Room ChatSessionEntity.
        var localSession = _chatUiState.value.activeSession
        if (localSession == null) {
            val remote = openCodeClient.createSession(
                title = ChatRepository.deriveAutoTitle(prompt),
                openCodeProviderId = target.openCodeProviderId,
                modelId = target.modelId,
                directory = activeProjectDirectory,
                permissions = currentSessionRules(),
                port = health.port,
                password = password,
            )
            if (!remote.success || remote.sessionId == null) {
                lastFailedPromptText = prompt
                lastFailedAttachments = attachments
                _chatUiState.update {
                    it.copy(
                        isStreaming = false,
                        streamingStatus = "",
                        errorMessage = remote.error ?: "Could not create OpenCode session.",
                        canRetryLastPrompt = true,
                    )
                }
                return
            }
            localSession = chatRepo.createSession(
                openCodeSessionId = remote.sessionId,
                title = ChatRepository.deriveAutoTitle(prompt),
                projectName = _chatUiState.value.pendingProjectName,
                providerId = target.savedProvider?.id ?: target.openCodeProviderId,
                modelId = target.modelId,
                reasoningVariant = _chatUiState.value.selectedReasoningVariant,
            )
            _activeChatId.value = localSession.localId
            _chatUiState.update { it.copy(activeChatId = localSession.localId, activeSession = localSession) }
            prefsRepo.setActiveChatLocalId(localSession.localId)
        } else if (localSession.openCodeSessionId.isNullOrBlank()) {
            val remote = openCodeClient.createSession(
                title = localSession.title,
                openCodeProviderId = target.openCodeProviderId,
                modelId = target.modelId,
                directory = activeProjectDirectory,
                permissions = currentSessionRules(),
                port = health.port,
                password = password,
            )
            if (!remote.success || remote.sessionId == null) {
                lastFailedPromptText = prompt
                lastFailedAttachments = attachments
                _chatUiState.update {
                    it.copy(
                        isStreaming = false,
                        streamingStatus = "",
                        errorMessage = remote.error ?: "Could not attach OpenCode session.",
                        canRetryLastPrompt = true,
                    )
                }
                return
            }
            chatRepo.updateOpenCodeSessionId(localSession.localId, remote.sessionId)
            localSession = localSession.copy(openCodeSessionId = remote.sessionId)
            _chatUiState.update {
                it.copy(
                    activeSession = localSession,
                    isSessionMissingOnServer = false,
                    missingSessionMessage = null,
                )
            }
        } else {
            // Ensure active session uses the currently selected model.
            openCodeClient.switchSessionModel(
                sessionId = localSession.openCodeSessionId,
                openCodeProviderId = target.openCodeProviderId,
                modelId = target.modelId,
                port = health.port,
                password = password,
            )
        }

        val remoteSessionId = localSession.openCodeSessionId ?: return

        // 3. Persist the user message in Room before streaming begins.
        if (persistUserMessage) {
            chatRepo.appendMessage(
                chatLocalId = localSession.localId,
                role = MessageRole.USER,
                content = prompt,
                attachmentNames = attachments.joinToString(", ") { it.name },
            )
        }

        // 4. Read attachment bytes on IO dispatcher (bounded to 4 MB per file to protect memory).
        val openCodeAttachments = providerSyncDelegate.readAttachmentsSafely(attachments)

        // 5. Subscribe to real OpenCode SSE event stream and send prompt.
        lastFailedPromptText = prompt
        lastFailedAttachments = attachments

        // Recover a permission an earlier interrupted/dead turn left pending on this
        // session: the live stream only reports asks that happen from now on, and an
        // unanswered ask would hang this turn behind the old one forever.
        val recovered = openCodeClient.fetchPendingPermissions(
            sessionId = remoteSessionId,
            port = health.port,
            password = password,
        ).getOrNull().orEmpty().firstOrNull()
        if (recovered != null) {
            when (_chatUiState.value.permissionPolicy) {
                ChatPermissionPolicy.AUTO_APPROVE -> viewModelScope.launch {
                    openCodeClient.replyPermission(
                        sessionId = remoteSessionId,
                        requestId = recovered.requestId,
                        decision = "once",
                        port = health.port,
                        password = password,
                    )
                }
                ChatPermissionPolicy.READ_ONLY -> viewModelScope.launch {
                    openCodeClient.replyPermission(
                        sessionId = remoteSessionId,
                        requestId = recovered.requestId,
                        decision = "reject",
                        message = "Denied by the Read-only permission mode in Infinity Code. Continue without this action.",
                        port = health.port,
                        password = password,
                    )
                }
                else -> _chatUiState.update {
                    it.copy(
                        pendingPermission = PendingPermission(
                            requestId = recovered.requestId,
                            sessionId = recovered.sessionId.ifBlank { remoteSessionId },
                            action = recovered.action,
                            resources = recovered.resources,
                            message = recovered.message,
                        ),
                        streamingStatus = "Waiting for your approval…",
                    )
                }
            }
        }

        // Project checkpoint before the agent touches files (AntiGem-style): bounded wait,
        // skipped silently for chats without a project or when the guest copy fails.
        if (persistUserMessage && !activeProjectDirectory.isNullOrBlank()) {
            val lastUserId = chatRepo.getMessages(localSession.localId)
                .lastOrNull { it.messageRole == MessageRole.USER }?.id
            withTimeoutOrNull(30_000L) {
                checkpointManager.createBeforeTurn(
                    distro = prefsRepo.getSnapshot().selectedDistro,
                    chatLocalId = localSession.localId,
                    projectGuestPath = activeProjectDirectory!!,
                    promptPreview = prompt,
                    userMessageId = lastUserId,
                )
            }
            refreshCheckpoints()
        }

        activeStreamJob?.cancel()
        val capturedLocalId = localSession.localId
        val capturedAgentLabel = currentAgentHeaderLabel()
        val selectedVariant = _chatUiState.value.selectedReasoningVariant
        _chatUiState.update {
            it.copy(activeTurnChatId = capturedLocalId, runningChatIds = it.runningChatIds + capturedLocalId)
        }
        activeStreamJob = viewModelScope.launch {
            val segments = LinkedHashMap<String, StringBuilder>()
            val reasoningSegments = LinkedHashMap<String, StringBuilder>()
            var lastMessageId: String? = null
            var reasoningStartMs: Long? = null
            var explicitReasoningDurationMs: Long? = null
            var turnUsage: com.infinitycode.engine.OpenCodeUsage? = null
            var terminalHandled = false

            fun combinedText(): String =
                segments.values.joinToString("\n\n") { it.toString() }.trim()

            fun combinedReasoning(): String =
                reasoningSegments.values.joinToString("\n\n") { it.toString() }.trim()

            fun resolvedReasoningDurationMs(): Long? {
                if (explicitReasoningDurationMs != null && explicitReasoningDurationMs!! > 0L) {
                    return explicitReasoningDurationMs
                }
                val started = reasoningStartMs ?: return null
                return (System.currentTimeMillis() - started).takeIf { it > 0L }
            }

            val activeCustomAgent = _chatUiState.value.customAgents.firstOrNull {
                it.id == _chatUiState.value.selectedCustomAgentId
            }
            val effectivePrompt = buildPromptWithModeAndPermissions(
                prompt = prompt,
                mode = _chatUiState.value.agentMode,
                policy = _chatUiState.value.permissionPolicy,
                customAgent = activeCustomAgent,
            )

            EnvironmentCoordinator.appendLog(
                "CHAT",
                "Dispatching prompt -> model=${target.openCodeProviderId}/${target.modelId}, variant=${selectedVariant ?: "default"}",
            )

            // Stall-watchdog state, updated by the collector below (same Main-confined
            // coroutine, so plain vars need no locking). See StallWatchdogPolicy.
            var lastActivityMs = System.currentTimeMillis()
            var waitingOnModel = true
            var retryCount = 0
            var forcedFailureMessage: String? = null
            var stallNoticeText: String? = null
            var collectorFailed = false
            val prefsSnapshot = prefsRepo.getSnapshot()
            val stallLimitMs = prefsSnapshot.responseTimeoutSec.toLong() * 1000L
            val completionHapticsOn = prefsSnapshot.hapticsEnabled
            _chatUiState.update { it.copy(activeToolCards = emptyList(), pendingForm = null) }
            val toolCards = LinkedHashMap<String, ToolCardUiState>()
            val permissionToolByRequest = LinkedHashMap<String, String>()
            fun publishToolCards() {
                _chatUiState.update { it.copy(activeToolCards = toolCards.values.toList()) }
            }

            launch {
                while (isActive) {
                    delay(5_000L)
                    if (terminalHandled || forcedFailureMessage != null) break
                    val quietMs = System.currentTimeMillis() - lastActivityMs
                    when (StallWatchdogPolicy.decide(quietMs, waitingOnModel, stallLimitMs)) {
                        StallWatchdogPolicy.Verdict.TIMEOUT -> {
                            forcedFailureMessage =
                                "The model stopped responding for ${stallLimitMs / 1000}s. " +
                                    "Try again later or pick another model."
                            openCodeClient.interruptSession(
                                sessionId = remoteSessionId,
                                port = health.port,
                                password = password,
                            )
                            // Grace for the server's interrupted event to finalize the turn;
                            // if it never comes, cancel the collector and finalize below.
                            delay(15_000L)
                            if (!terminalHandled) activeStreamJob?.cancel()
                            break
                        }
                        StallWatchdogPolicy.Verdict.NOTICE -> {
                            val notice = "Waiting for the model to answer… (${quietMs / 1000}s)"
                            stallNoticeText = notice
                            _chatUiState.update { it.copy(streamingStatus = notice) }
                        }
                        StallWatchdogPolicy.Verdict.NONE -> {
                            val shown = stallNoticeText
                            if (shown != null) {
                                stallNoticeText = null
                                _chatUiState.update { state ->
                                    if (state.streamingStatus == shown) {
                                        state.copy(streamingStatus = "")
                                    } else {
                                        state
                                    }
                                }
                            }
                        }
                    }
                }
            }

            try {
            openCodeClient.streamPrompt(
                sessionId = remoteSessionId,
                promptText = effectivePrompt,
                attachments = openCodeAttachments,
                variant = selectedVariant,
                port = health.port,
                password = password,
            ).collect { event ->
                lastActivityMs = System.currentTimeMillis()
                waitingOnModel = true
                when (event) {
                    is OpenCodeStreamEvent.Connected -> {
                        _chatUiState.update { it.copy(streamingStatus = "Waiting for ${target.modelId}…") }
                    }
                    is OpenCodeStreamEvent.Status -> {
                        when {
                            event.label.startsWith("Running ") ||
                                event.label == "Compacting conversation…" -> {
                                // A tool (or compaction) is working: silence is legitimate.
                                waitingOnModel = false
                                _chatUiState.update { it.copy(streamingStatus = event.label) }
                            }
                            StallWatchdogPolicy.isRetryLabel(event.label) -> {
                                retryCount++
                                val detail = event.label.removePrefix("Retrying").trim()
                                    .trim(':').trim().trim('…').trim()
                                val retryText = "Retrying (attempt $retryCount/${StallWatchdogPolicy.MAX_RETRIES})" +
                                    if (detail.isBlank()) "…" else ": $detail"
                                _chatUiState.update { it.copy(streamingStatus = retryText) }
                                if (retryCount > StallWatchdogPolicy.MAX_RETRIES) {
                                    forcedFailureMessage =
                                        "Gave up after ${StallWatchdogPolicy.MAX_RETRIES} retries — the provider kept failing. " +
                                            "Try again later or pick another model."
                                    openCodeClient.interruptSession(
                                        sessionId = remoteSessionId,
                                        port = health.port,
                                        password = password,
                                    )
                                    activeStreamJob?.cancel()
                                }
                            }
                            else -> {
                                _chatUiState.update { it.copy(streamingStatus = event.label) }
                            }
                        }
                    }
                    is OpenCodeStreamEvent.ToolStarted -> {
                        waitingOnModel = false
                        if (event.toolCallId.isNotBlank()) {
                            toolCards[event.toolCallId] = ToolCardUiState(
                                id = event.toolCallId,
                                name = event.name.ifBlank { "tool" },
                            )
                            publishToolCards()
                        }
                        _chatUiState.update {
                            it.copy(streamingStatus = "Running ${event.name.ifBlank { "tool" }}…")
                        }
                    }
                    is OpenCodeStreamEvent.ToolCalled -> {
                        waitingOnModel = false
                        if (event.toolCallId.isNotBlank()) {
                            val existing = toolCards[event.toolCallId]
                                ?: ToolCardUiState(id = event.toolCallId, name = "tool")
                            toolCards[event.toolCallId] = existing.copy(input = event.inputJson.take(1_000))
                            publishToolCards()
                            _chatUiState.update {
                                it.copy(streamingStatus = "Running ${toolCards[event.toolCallId]?.name ?: "tool"}…")
                            }
                        }
                    }
                    is OpenCodeStreamEvent.ToolFinished -> {
                        if (event.toolCallId.isNotBlank()) {
                            val existing = toolCards[event.toolCallId]
                                ?: ToolCardUiState(id = event.toolCallId, name = "tool")
                            toolCards[event.toolCallId] = existing.copy(
                                status = if (event.success) ToolCardStatus.SUCCESS else ToolCardStatus.FAILED,
                                output = event.detail.take(800),
                            )
                            publishToolCards()
                        }
                    }
                    is OpenCodeStreamEvent.PermissionAsked -> {
                        waitingOnModel = false
                        if (event.toolCallId.isNotBlank()) {
                            permissionToolByRequest[event.requestId] = event.toolCallId
                            toolCards[event.toolCallId]?.let { card ->
                                toolCards[event.toolCallId] =
                                    card.copy(status = ToolCardStatus.WAITING_PERMISSION)
                                publishToolCards()
                            }
                        }
                        // The turn is paused on the server until someone replies. Never leave
                        // it unanswered: auto-reply for the hands-off modes, otherwise surface
                        // Allow/Deny in chat (replyToPendingPermission) instead of spinning forever.
                        when (_chatUiState.value.permissionPolicy) {
                            ChatPermissionPolicy.AUTO_APPROVE -> {
                                _chatUiState.update { it.copy(streamingStatus = "Approved: ${event.action}…") }
                                viewModelScope.launch {
                                    val result = openCodeClient.replyPermission(
                                        sessionId = remoteSessionId,
                                        requestId = event.requestId,
                                        decision = "once",
                                        port = health.port,
                                        password = password,
                                    )
                                    result.onSuccess {
                                        waitingOnModel = true
                                        lastActivityMs = System.currentTimeMillis()
                                    }
                                    // If the auto-reply never reached the server, hand the
                                    // decision to the user instead of hanging the turn.
                                    result.onFailure {
                                        _chatUiState.update { state ->
                                            state.copy(
                                                pendingPermission = PendingPermission(
                                                    requestId = event.requestId,
                                                    sessionId = event.sessionId.ifBlank { remoteSessionId },
                                                    action = event.action,
                                                    resources = event.resources,
                                                    message = event.message,
                                                ),
                                                streamingStatus = "Waiting for your approval…",
                                            )
                                        }
                                    }
                                }
                            }
                            ChatPermissionPolicy.READ_ONLY -> {
                                _chatUiState.update { it.copy(streamingStatus = "Denied by Read-only mode: ${event.action}…") }
                                viewModelScope.launch {
                                    val result = openCodeClient.replyPermission(
                                        sessionId = remoteSessionId,
                                        requestId = event.requestId,
                                        decision = "reject",
                                        message = "Denied by the Read-only permission mode in Infinity Code. Continue without this action.",
                                        port = health.port,
                                        password = password,
                                    )
                                    result.onSuccess {
                                        waitingOnModel = true
                                        lastActivityMs = System.currentTimeMillis()
                                    }
                                    result.onFailure {
                                        _chatUiState.update { state ->
                                            state.copy(
                                                pendingPermission = PendingPermission(
                                                    requestId = event.requestId,
                                                    sessionId = event.sessionId.ifBlank { remoteSessionId },
                                                    action = event.action,
                                                    resources = event.resources,
                                                    message = event.message,
                                                ),
                                                streamingStatus = "Waiting for your approval…",
                                            )
                                        }
                                    }
                                }
                            }
                            else -> {
                                _chatUiState.update {
                                    it.copy(
                                        pendingPermission = PendingPermission(
                                            requestId = event.requestId,
                                            sessionId = event.sessionId.ifBlank { remoteSessionId },
                                            action = event.action,
                                            resources = event.resources,
                                            message = event.message,
                                        ),
                                        streamingStatus = "Waiting for your approval…",
                                    )
                                }
                            }
                        }
                    }
                    is OpenCodeStreamEvent.FormCreated -> {
                        // A form (the question tool) pauses the turn until answered; show it
                        // as a dialog (submitPendingForm/cancelPendingForm) instead of
                        // stalling the turn — or silently cancelling the question.
                        waitingOnModel = false
                        _chatUiState.update {
                            it.copy(
                                pendingForm = PendingForm(
                                    formId = event.formId,
                                    sessionId = event.sessionId.ifBlank { remoteSessionId },
                                    title = event.title,
                                    fields = event.fields,
                                ),
                                streamingStatus = "Waiting for your answer…",
                            )
                        }
                    }
                    is OpenCodeStreamEvent.PermissionReplied -> {
                        waitingOnModel = true
                        permissionToolByRequest.remove(event.requestId)?.let { tid ->
                            toolCards[tid]
                                ?.takeIf { it.status == ToolCardStatus.WAITING_PERMISSION }
                                ?.let { card ->
                                    toolCards[tid] = card.copy(status = ToolCardStatus.RUNNING)
                                    publishToolCards()
                                }
                        }
                        _chatUiState.update { state ->
                            if (state.pendingPermission?.requestId == event.requestId) {
                                state.copy(pendingPermission = null)
                            } else {
                                state
                            }
                        }
                    }
                    is OpenCodeStreamEvent.ReasoningStarted -> {
                        lastMessageId = event.messageId.ifBlank { lastMessageId }
                        if (reasoningStartMs == null) {
                            reasoningStartMs = System.currentTimeMillis()
                        }
                        _chatUiState.update {
                            it.copy(
                                reasoningStartedAtMs = reasoningStartMs,
                                streamingStatus = "Thinking…",
                            )
                        }
                    }
                    is OpenCodeStreamEvent.ReasoningDelta -> {
                        lastMessageId = event.messageId.ifBlank { lastMessageId }
                        if (reasoningStartMs == null) {
                            reasoningStartMs = System.currentTimeMillis()
                        }
                        val key = "${event.messageId}#${event.ordinal}"
                        val buf = reasoningSegments.getOrPut(key) { StringBuilder() }
                        buf.append(event.delta)
                        _chatUiState.update {
                            it.copy(
                                streamingReasoning = combinedReasoning(),
                                reasoningStartedAtMs = reasoningStartMs,
                                streamingStatus = "Thinking…",
                            )
                        }
                    }
                    is OpenCodeStreamEvent.ReasoningEnded -> {
                        lastMessageId = event.messageId.ifBlank { lastMessageId }
                        val key = "${event.messageId}#${event.ordinal}"
                        if (event.text.isNotBlank()) {
                            reasoningSegments[key] = StringBuilder(event.text)
                        }
                        if (event.durationMs != null && event.durationMs > 0L) {
                            explicitReasoningDurationMs = event.durationMs
                        } else {
                            val startMs = reasoningStartMs
                            if (startMs != null && explicitReasoningDurationMs == null) {
                                explicitReasoningDurationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                            }
                        }
                        _chatUiState.update {
                            it.copy(streamingReasoning = combinedReasoning())
                        }
                    }
                    is OpenCodeStreamEvent.UsageUpdated -> {
                        turnUsage = event.usage
                    }
                    is OpenCodeStreamEvent.TextDelta -> {
                        lastMessageId = event.messageId.ifBlank { lastMessageId }
                        val startMs = reasoningStartMs
                        if (startMs != null && explicitReasoningDurationMs == null) {
                            explicitReasoningDurationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                        }
                        val key = "${event.messageId}#${event.ordinal}"
                        val buf = segments.getOrPut(key) { StringBuilder() }
                        buf.append(event.delta)
                        _chatUiState.update {
                            it.copy(
                                streamingText = combinedText(),
                                streamingStatus = "Streaming…",
                            )
                        }
                    }
                    is OpenCodeStreamEvent.TextEnded -> {
                        lastMessageId = event.messageId.ifBlank { lastMessageId }
                        val key = "${event.messageId}#${event.ordinal}"
                        segments[key] = StringBuilder(event.text)
                        _chatUiState.update {
                            it.copy(streamingText = combinedText())
                        }
                    }
                    is OpenCodeStreamEvent.Completed -> {
                        terminalHandled = true
                        val finalReply = combinedText()
                        val finalReasoning = combinedReasoning().takeIf { it.isNotBlank() }
                        if (finalReply.isNotBlank() || toolCards.isNotEmpty()) {
                            chatRepo.appendMessage(
                                chatLocalId = capturedLocalId,
                                role = MessageRole.ASSISTANT,
                                content = finalReply,
                                openCodeMessageId = lastMessageId,
                                reasoningText = finalReasoning,
                                reasoningDurationMs = if (finalReasoning != null) resolvedReasoningDurationMs() else null,
                                agentLabel = capturedAgentLabel,
                                inputTokens = turnUsage?.inputTokens,
                                outputTokens = turnUsage?.outputTokens,
                                reasoningTokens = turnUsage?.reasoningTokens,
                                cacheReadTokens = turnUsage?.cacheReadTokens,
                                costUsd = turnUsage?.costUsd,
                                toolsJson = serializeToolCards(toolCards),
                            )
                        }
                        if (completionHapticsOn) buzzTurnComplete()
                        lastFailedPromptText = null
                        lastFailedAttachments = emptyList()
                        _chatUiState.update {
                            it.copy(
                                isStreaming = false,
                                streamingText = "",
                                streamingReasoning = "",
                                reasoningStartedAtMs = null,
                                streamingStatus = "",
                                pendingPermission = null,
                                errorMessage = null,
                                canRetryLastPrompt = false,
                            )
                        }
                    }
                    is OpenCodeStreamEvent.Interrupted -> {
                        terminalHandled = true
                        val partial = combinedText()
                        val finalReasoning = combinedReasoning().takeIf { it.isNotBlank() }
                        if (partial.isNotBlank() || toolCards.isNotEmpty()) {
                            chatRepo.appendMessage(
                                chatLocalId = capturedLocalId,
                                role = MessageRole.ASSISTANT,
                                content = partial,
                                openCodeMessageId = lastMessageId,
                                reasoningText = finalReasoning,
                                reasoningDurationMs = if (finalReasoning != null) resolvedReasoningDurationMs() else null,
                                agentLabel = capturedAgentLabel,
                                inputTokens = turnUsage?.inputTokens,
                                outputTokens = turnUsage?.outputTokens,
                                reasoningTokens = turnUsage?.reasoningTokens,
                                cacheReadTokens = turnUsage?.cacheReadTokens,
                                costUsd = turnUsage?.costUsd,
                                toolsJson = serializeToolCards(toolCards),
                            )
                        }
                        _chatUiState.update {
                            it.copy(
                                isStreaming = false,
                                streamingText = "",
                                streamingReasoning = "",
                                reasoningStartedAtMs = null,
                                streamingStatus = "",
                                pendingPermission = null,
                                errorMessage = forcedFailureMessage ?: it.errorMessage,
                                canRetryLastPrompt = forcedFailureMessage != null || it.canRetryLastPrompt,
                            )
                        }
                    }
                    is OpenCodeStreamEvent.Failed -> {
                        terminalHandled = true
                        if (completionHapticsOn) buzzTurnComplete()
                        val partial = combinedText()
                        val finalReasoning = combinedReasoning().takeIf { it.isNotBlank() }
                        if (partial.isNotBlank() || toolCards.isNotEmpty()) {
                            chatRepo.appendMessage(
                                chatLocalId = capturedLocalId,
                                role = MessageRole.ASSISTANT,
                                content = partial,
                                openCodeMessageId = lastMessageId,
                                reasoningText = finalReasoning,
                                reasoningDurationMs = if (finalReasoning != null) resolvedReasoningDurationMs() else null,
                                agentLabel = capturedAgentLabel,
                                inputTokens = turnUsage?.inputTokens,
                                outputTokens = turnUsage?.outputTokens,
                                reasoningTokens = turnUsage?.reasoningTokens,
                                cacheReadTokens = turnUsage?.cacheReadTokens,
                                costUsd = turnUsage?.costUsd,
                                toolsJson = serializeToolCards(toolCards),
                            )
                        }
                        _chatUiState.update {
                            it.copy(
                                isStreaming = false,
                                streamingText = "",
                                streamingReasoning = "",
                                reasoningStartedAtMs = null,
                                streamingStatus = "",
                                pendingPermission = null,
                                errorMessage = event.message,
                                canRetryLastPrompt = !event.sessionNotFound,
                                isSessionMissingOnServer = event.sessionNotFound,
                                missingSessionMessage = if (event.sessionNotFound) {
                                    "OpenCode session ($remoteSessionId) was not found on the server. Continue in a new session to keep messaging."
                                } else {
                                    it.missingSessionMessage
                                },
                            )
                        }
                    }
                }
            }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Swallow only when the turn was already finalized or was force-failed by the
                // stall/retry watchdog: the block below then finishes exactly once. A user
                // Stop still propagates (stopStreaming already finalized the UI).
                if (!terminalHandled && forcedFailureMessage == null) throw e
            } catch (t: Throwable) {
                // A collector failure must never strand the UI on "Running …" with
                // isStreaming stuck true (which also blocks every next message).
                if (!terminalHandled) {
                    collectorFailed = true
                    _chatUiState.update {
                        it.copy(
                            isStreaming = false,
                            streamingText = "",
                            streamingReasoning = "",
                            reasoningStartedAtMs = null,
                            streamingStatus = "",
                            pendingPermission = null,
                            errorMessage = t.message ?: "Chat stream failed. Please retry.",
                            canRetryLastPrompt = true,
                        )
                    }
                } else {
                    _chatUiState.update {
                        it.copy(
                            isStreaming = false,
                            streamingStatus = "",
                            pendingPermission = null,
                        )
                    }
                }
            }

            if (!terminalHandled) {
                val partial = combinedText()
                val finalReasoning = combinedReasoning().takeIf { it.isNotBlank() }
                // isStreaming guard: a user Stop already persisted the partial and cleared
                // the flag, so never append twice (collector failures still persist once).
                // Forced (stall/retry) finalization runs in a cancelled collector, so shield
                // the Room write with NonCancellable.
                if ((partial.isNotBlank() || toolCards.isNotEmpty()) &&
                    (collectorFailed || forcedFailureMessage != null || _chatUiState.value.isStreaming)
                ) {
                    val persistPartial = suspend {
                    chatRepo.appendMessage(
                        chatLocalId = capturedLocalId,
                        role = MessageRole.ASSISTANT,
                        content = partial,
                        openCodeMessageId = lastMessageId,
                        reasoningText = finalReasoning,
                        reasoningDurationMs = if (finalReasoning != null) resolvedReasoningDurationMs() else null,
                        agentLabel = capturedAgentLabel,
                        inputTokens = turnUsage?.inputTokens,
                        outputTokens = turnUsage?.outputTokens,
                        reasoningTokens = turnUsage?.reasoningTokens,
                        cacheReadTokens = turnUsage?.cacheReadTokens,
                        costUsd = turnUsage?.costUsd,
                                toolsJson = serializeToolCards(toolCards),
                    )
                    }
                    if (forcedFailureMessage != null) {
                        withContext(NonCancellable) { persistPartial() }
                    } else {
                        persistPartial()
                    }
                }
                _chatUiState.update { state ->
                    state.copy(
                        isStreaming = false,
                        streamingText = "",
                        streamingReasoning = "",
                        reasoningStartedAtMs = null,
                        streamingStatus = "",
                        pendingPermission = null,
                        errorMessage = forcedFailureMessage ?: state.errorMessage,
                        canRetryLastPrompt = forcedFailureMessage != null || state.canRetryLastPrompt,
                    )
                }
            }
            _chatUiState.update { state ->
                state.copy(
                    activeTurnChatId = if (state.activeTurnChatId == capturedLocalId) null else state.activeTurnChatId,
                    runningChatIds = state.runningChatIds - capturedLocalId,
                )
            }
            if (!collectorFailed) drainQueuedPrompt()
        }
    }

    /** Light buzz when a turn finishes (AntiGem's completion signal), honoring the haptics pref. */
    private fun buzzTurnComplete() {
        runCatching {
            val vibrator = getApplication<Application>().getSystemService(Vibrator::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(30L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(30L)
            }
        }
    }

    private fun serializeToolCards(cards: Map<String, ToolCardUiState>): String? {
        if (cards.isEmpty()) return null
        val arr = JSONArray()
        cards.values.forEach { card ->
            arr.put(
                JSONObject().apply {
                    put("id", card.id)
                    put("name", card.name)
                    put("status", card.status.name)
                    put("input", card.input)
                    put("output", card.output)
                },
            )
        }
        return arr.toString()
    }

    private fun currentAgentHeaderLabel(): String {
        val state = _chatUiState.value
        val custom = state.customAgents.firstOrNull { it.id == state.selectedCustomAgentId }
        if (custom != null) return custom.name
        return when (state.agentMode) {
            ChatAgentMode.AGENT -> "Build"
            ChatAgentMode.ASK -> "Chat"
            ChatAgentMode.PLAN -> "Plan"
        }
    }


    // -------------------------------------------------------------------------
    // Chat History Actions (Milestone 2b)
    // -------------------------------------------------------------------------

    fun setHistoryFilter(filter: ChatHistoryFilter) {
        _historyFilter.value = filter
        if (filter != ChatHistoryFilter.PROJECTS) {
            _selectedProjectFilter.value = null
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setProjectFilter(projectName: String?) {
        _selectedProjectFilter.value = projectName?.ifBlank { null }
    }

    fun retryHistoryLoad() {
        _historyError.value = null
        _historyReloadNonce.update { it + 1 }
    }

    fun renameChat(localId: String, newTitle: String) {
        val cleaned = newTitle.trim()
        if (cleaned.isEmpty()) return
        viewModelScope.launch {
            val existing = chatRepo.getSession(localId)
            chatRepo.renameSession(localId, cleaned)
            val remoteId = existing?.openCodeSessionId
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (!remoteId.isNullOrBlank() && health.isServerAlive) {
                val password = prefsRepo.ensureServerPassword()
                openCodeClient.updateSession(remoteId, title = cleaned, port = health.port, password = password)
            }
        }
    }

    fun setChatArchived(localId: String, archived: Boolean) {
        viewModelScope.launch {
            val existing = chatRepo.getSession(localId)
            chatRepo.setArchived(localId, archived)
            val remoteId = existing?.openCodeSessionId
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (!remoteId.isNullOrBlank() && health.isServerAlive) {
                val password = prefsRepo.ensureServerPassword()
                openCodeClient.updateSession(remoteId, archived = archived, port = health.port, password = password)
            }
            if (archived && _activeChatId.value == localId) {
                startNewChat(eagerCreateRemoteSession = false)
            }
        }
    }

    fun deleteChat(localId: String) {
        viewModelScope.launch {
            val existing = chatRepo.getSession(localId)
            val remoteId = existing?.openCodeSessionId
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (!remoteId.isNullOrBlank() && health.isServerAlive) {
                val password = prefsRepo.ensureServerPassword()
                openCodeClient.deleteSession(remoteId, port = health.port, password = password)
            }
            chatRepo.deleteSession(localId)
            if (_activeChatId.value == localId) {
                startNewChat(eagerCreateRemoteSession = false)
            }
        }
    }

    /**
     * Forks [sourceLocalId] (either from the latest message when [upToMessageId] is null,
     * or up to and including [upToMessageId]) into a brand-new independent chat with a NEW
     * OpenCode session, leaving the original chat untouched and opening the new fork immediately.
     */
    fun forkChat(
        sourceLocalId: String,
        upToMessageId: String? = null,
        customTitle: String? = null,
        onForkOpened: (() -> Unit)? = null,
    ) {
        stopStreaming()
        viewModelScope.launch {
            val source = chatRepo.getSession(sourceLocalId) ?: return@launch
            val resolvedTitle = customTitle
                ?.trim()
                ?.take(80)
                ?.ifBlank { null }
                ?: ChatRepository.defaultForkTitle(source.title)

            // Always create a BRAND-NEW OpenCode session when the server is alive; NEVER reuse source.openCodeSessionId.
            var freshRemoteSessionId: String? = null
            val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
            if (health.isServerAlive) {
                val provider = resolveSelectedProvider()
                val password = prefsRepo.ensureServerPassword()
                if (provider != null) {
                    providerSyncDelegate.syncProviderToOpenCode(provider, password)
                }
                val created = openCodeClient.createSession(
                    title = resolvedTitle,
                    openCodeProviderId = provider?.openCodeProviderId,
                    modelId = source.modelId ?: provider?.modelId,
                    directory = source.projectPath ?: activeProjectDirectory,
                    port = health.port,
                    password = password,
                )
                if (created.success && !created.sessionId.isNullOrBlank() && created.sessionId != source.openCodeSessionId) {
                    freshRemoteSessionId = created.sessionId
                }
            }

            val forked = chatRepo.forkSession(
                sourceLocalId = sourceLocalId,
                upToMessageId = upToMessageId,
                customTitle = resolvedTitle,
                newOpenCodeSessionId = freshRemoteSessionId,
            ) ?: return@launch

            _activeChatId.value = forked.localId
            prefsRepo.setActiveChatLocalId(forked.localId)
            lastFailedPromptText = null
            lastFailedAttachments = emptyList()
            _chatUiState.update { state ->
                applySessionModelSelection(state, forked).copy(
                    activeChatId = forked.localId,
                    pendingProjectName = forked.projectName,
                    composerText = "",
                    attachments = emptyList(),
                    errorMessage = null,
                    canRetryLastPrompt = false,
                    isSessionMissingOnServer = false,
                    missingSessionMessage = null,
                    streamingText = "",
                    streamingReasoning = "",
                    streamingStatus = "",
                )
            }
            recomputeActiveModelBadge()
            onForkOpened?.invoke()
        }
    }

    fun forkActiveChatFromMessage(
        messageId: String?,
        customTitle: String? = null,
    ) {
        val activeLocalId = _chatUiState.value.activeSession?.localId ?: _activeChatId.value ?: return
        forkChat(
            sourceLocalId = activeLocalId,
            upToMessageId = messageId,
            customTitle = customTitle,
        )
    }

    // -------------------------------------------------------------------------
    // Provider Setup Actions (delegated to ChatProviderSyncDelegate)
    // -------------------------------------------------------------------------

    fun clearProviderTestResult() {
        _providerUiState.update { it.copy(testResult = null, errorMessage = null, statusBanner = null) }
    }

    fun testProviderConnection(input: ProviderInput) {
        viewModelScope.launch {
            providerSyncDelegate.testProviderConnection(input)
        }
    }

    fun fetchProviderModels(input: ProviderInput) {
        viewModelScope.launch {
            providerSyncDelegate.fetchProviderModels(input)
        }
    }

    fun saveProvider(input: ProviderInput, onSaved: () -> Unit = {}) {
        viewModelScope.launch {
            providerSyncDelegate.saveProvider(input, onSaved)
        }
    }

    fun retrySyncProvider(providerId: String) {
        viewModelScope.launch {
            providerSyncDelegate.retrySyncProvider(providerId)
        }
    }

    fun setDefaultProvider(providerId: String) {
        viewModelScope.launch {
            providerSyncDelegate.setDefaultProvider(providerId)
        }
    }

    fun deleteProvider(providerId: String) {
        viewModelScope.launch {
            providerSyncDelegate.deleteProvider(providerId)
        }
    }

    private suspend fun resolveActiveModelTarget() =
        catalogDelegate.resolveActiveModelTarget(activeProjectId)

    private suspend fun resolveSelectedProvider(): ProviderConfigEntity? {
        val selectedId = _chatUiState.value.selectedProviderId
        return if (!selectedId.isNullOrBlank()) {
            providerRepo.getById(selectedId) ?: providerRepo.getDefaultOrFirst()
        } else {
            providerRepo.getDefaultOrFirst()
        }
    }

    companion object {
        private const val MESSAGE_WINDOW = 200

        internal fun computeSessionUsage(
            messages: List<com.infinitycode.data.db.ChatMessageEntity>,
            contextWindowTokens: Long?,
        ): SessionUsageSummary {
            var input = 0L
            var output = 0L
            var reasoning = 0L
            var cacheRead = 0L
            var costSum = 0.0
            var hasCost = false
            for (msg in messages) {
                msg.inputTokens?.let { if (it > 0L) input += it }
                msg.outputTokens?.let { if (it > 0L) output += it }
                msg.reasoningTokens?.let { if (it > 0L) reasoning += it }
                msg.cacheReadTokens?.let { if (it > 0L) cacheRead += it }
                msg.costUsd?.let {
                    if (it > 0.0) {
                        costSum += it
                        hasCost = true
                    }
                }
            }
            return SessionUsageSummary(
                inputTokens = input,
                outputTokens = output,
                reasoningTokens = reasoning,
                cacheReadTokens = cacheRead,
                totalCostUsd = if (hasCost) costSum else null,
                contextWindowTokens = contextWindowTokens,
            )
        }

        internal fun buildPromptWithModeAndPermissions(
            prompt: String,
            mode: ChatAgentMode,
            policy: ChatPermissionPolicy,
            customAgent: CustomAgentConfig? = null,
        ): String {
            val directives = buildList {
                if (customAgent != null) {
                    add("Custom Agent: ${customAgent.name} (${customAgent.slug}, mode=${customAgent.scopeMode.id})")
                    if (customAgent.systemPrompt.isNotBlank()) {
                        add("Agent instructions: ${customAgent.systemPrompt.trim()}")
                    }
                    if (customAgent.modelOverride.isNotBlank()) {
                        add("Preferred model: ${customAgent.modelOverride.trim()}")
                    }
                } else {
                    when (mode) {
                        ChatAgentMode.AGENT -> Unit
                        ChatAgentMode.PLAN -> add("Mode: Plan — provide a clear step-by-step plan and do not modify files yet.")
                        ChatAgentMode.ASK -> add("Mode: Ask — answer and explain without modifying workspace files.")
                    }
                }
                when (policy) {
                    ChatPermissionPolicy.APPROVE_FOR_ME -> Unit
                    ChatPermissionPolicy.AUTO_APPROVE -> add("Permissions: Auto-approve safe workspace operations.")
                    ChatPermissionPolicy.READ_ONLY -> add("Permissions: Read-only — do not write files or execute mutating shell commands.")
                    ChatPermissionPolicy.OPENCODE_RULES -> Unit
                }
            }
            if (directives.isEmpty()) return prompt
            val header = directives.joinToString("\n", prefix = "[", postfix = "]")
            return if (prompt.isBlank()) header else "$header\n\n$prompt"
        }
    }
}
